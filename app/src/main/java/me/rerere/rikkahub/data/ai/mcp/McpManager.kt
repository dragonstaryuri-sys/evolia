package me.rerere.rikkahub.data.ai.mcp

import android.util.Log
import io.modelcontextprotocol.kotlin.sdk.Implementation
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import io.modelcontextprotocol.kotlin.sdk.client.Client
import io.modelcontextprotocol.kotlin.sdk.shared.AbstractTransport
import io.modelcontextprotocol.kotlin.sdk.shared.RequestOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.ClassDiscriminatorMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer
import me.rerere.ai.core.InputSchema
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.ai.mcp.transport.SseClientTransport
import me.rerere.rikkahub.data.ai.mcp.transport.StreamableHttpClientTransport
import me.rerere.rikkahub.utils.checkDifferent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

private const val TAG = "McpManager"

class McpManager(
    private val settingsStore: SettingsStore,
    private val appScope: AppScope,
) {
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(120, TimeUnit.SECONDS)
        .followSslRedirects(true)
        .followRedirects(true)
        .build()

    // clients 被多个协程/调度器并发访问（init 收集、addClient/sync 于 IO、callTool 于聊天流上下文），
    // 必须使用并发容器，避免 ConcurrentModificationException 或写入丢失
    private val clients: MutableMap<McpServerConfig, Client> = java.util.concurrent.ConcurrentHashMap()
    val syncingStatus = MutableStateFlow<Map<Uuid, McpStatus>>(mapOf())

    init {
        appScope.launch {
            settingsStore.settingsFlow
                .map { settings -> settings.mcpServers }
                .collect { mcpServerConfigs ->
                    runCatching {
                        // 只记服务名列表：data class toString 会带出 headers 里的 Authorization 等凭证字段
                        Log.i(TAG, "update configs: ${mcpServerConfigs.map { it.commonOptions.name }}")
                        val newConfigs = mcpServerConfigs.filter { it.commonOptions.enable }
                        val currentConfigs = clients.keys.toList()
                        val (toAdd, toRemove) = currentConfigs.checkDifferent(
                            other = newConfigs,
                            eq = { a, b -> a.id == b.id }
                        )
                        Log.i(TAG, "to_add: $toAdd")
                        Log.i(TAG, "to_remove: $toRemove")
                        toAdd.forEach { cfg ->
                            appScope.launch {
                                runCatching { addClient(cfg) }
                                    .onFailure { it.printStackTrace() }
                            }
                        }
                        toRemove.forEach { cfg ->
                            appScope.launch { removeClient(cfg) }
                        }
                    }.onFailure {
                        it.printStackTrace()
                    }
                }
        }
    }

    fun getClient(config: McpServerConfig): Client? {
        return clients.entries.find { it.key.id == config.id }?.value
    }

    /**
     * 指定助手可见的 MCP 工具列表。可见性由该助手配置的 mcpServers 决定，
     * assistant 由调用方（生成链路）传入当前会话归属助手（2026-11 取消全局当前助手）；
     * assistant 为 null 表示无助手上下文，视为不可见。
     */
    fun getAllAvailableTools(assistant: Assistant?): List<McpTool> {
        val settings = settingsStore.settingsFlow.value
        val allowedServerIds = assistant?.mcpServers ?: emptyList()
        val mcpServers = settings.mcpServers
            .filter {
                it.commonOptions.enable && it.id in allowedServerIds
            }
            .flatMap {
                it.commonOptions.tools.filter { tool -> tool.enable }
            }
        return mcpServers
    }

    /**
     * 与 [getAllAvailableTools] 相同的可见性规则，但保留工具所属服务的标识信息，
     * 供 Agent 工具目录区分不同 MCP 服务中的同名工具。
     */
    fun getAllAvailableToolsWithServer(assistant: Assistant?): List<McpToolRef> {
        val settings = settingsStore.settingsFlow.value
        val allowedServerIds = assistant?.mcpServers ?: emptyList()
        return settings.mcpServers
            .filter {
                it.commonOptions.enable && it.id in allowedServerIds
            }
            .flatMap { serverConfig ->
                serverConfig.commonOptions.tools
                    .filter { it.enable }
                    .map { tool ->
                        McpToolRef(
                            serverId = serverConfig.id,
                            serverName = serverConfig.commonOptions.name,
                            tool = tool
                        )
                    }
            }
    }

    /**
     * 按 server_id + tool_name 精确查找工具，区分不同 MCP 服务中的同名工具。
     * 工具定义来自 DataStore 缓存（sync 时写入），服务短暂离线仍可查询 Schema。
     * 可见性按调用方传入的会话助手判定，assistant 为 null 视为不可见。
     */
    fun findTool(serverId: Uuid, toolName: String, assistant: Assistant?): McpToolRef? {
        val settings = settingsStore.settingsFlow.value
        val allowedServerIds = assistant?.mcpServers ?: emptyList()
        val serverConfig = settings.mcpServers.firstOrNull {
            it.commonOptions.enable && it.id == serverId && it.id in allowedServerIds
        } ?: return null
        val tool = serverConfig.commonOptions.tools.firstOrNull {
            it.name == toolName && it.enable
        } ?: return null
        return McpToolRef(
            serverId = serverConfig.id,
            serverName = serverConfig.commonOptions.name,
            tool = tool
        )
    }

    /**
     * 按服务标识执行 MCP 工具（get_mcp_tool_schema / call_mcp_tool 固定工具的执行后端）。
     * 返回结构化结果：执行层错误（找不到服务/工具、连接失败）返回带 error 字段的对象；
     * 工具自身的执行错误通过 MCP 协议的 isError 标记后原样透传给 Agent 自行纠正。
     */
    suspend fun callTool(serverId: Uuid, toolName: String, args: JsonObject, assistant: Assistant?): JsonElement {
        val ref = findTool(serverId, toolName, assistant)
            ?: return buildJsonObject {
                put("error", JsonPrimitive("MCP tool not found or not enabled for the current assistant: server_id=$serverId, tool_name=$toolName"))
            }
        val config = clients.entries.find { it.key.id == serverId }?.key
            ?: return buildJsonObject {
                put("error", JsonPrimitive("MCP server is not connected: server_id=$serverId (${ref.serverName}). Please retry later."))
            }
        val client = clients[config] ?: return buildJsonObject {
            put("error", JsonPrimitive("MCP client unavailable: server_id=$serverId (${ref.serverName})"))
        }
        Log.i(TAG, "callTool: server=$serverId tool=$toolName / $args")

        runCatching {
            if (client.transport == null) client.connect(getTransport(config))
        }.getOrElse {
            it.printStackTrace()
            return buildJsonObject {
                put("error", JsonPrimitive("Failed to connect MCP server $serverId (${ref.serverName}): ${it.message}"))
            }
        }

        val result = runCatching {
            client.callTool(
                name = ref.tool.name,
                arguments = args,
                options = RequestOptions(timeout = 60.seconds)
            )
        }.getOrElse {
            it.printStackTrace()
            return buildJsonObject {
                put("error", JsonPrimitive("MCP tool execution failed: ${it.message}"))
            }
        }

        val contentJson = McpJson.encodeToJsonElement(result.content)
        // isError=true 表示工具已执行但业务失败，content 中是对 Agent 可读的错误说明，
        // 透传给 Agent 自行判断是否重试或换方案
        if (result.isError == true) {
            return buildJsonObject {
                put("isError", JsonPrimitive(true))
                put("content", contentJson)
            }
        }
        return contentJson
    }

    private fun getTransport(config: McpServerConfig): AbstractTransport = when (config) {
        is McpServerConfig.SseTransportServer -> {
            SseClientTransport(
                urlString = config.url,
                client = okHttpClient,
                headers = config.commonOptions.headers,
            )
        }

        is McpServerConfig.StreamableHTTPServer -> {
            StreamableHttpClientTransport(
                url = config.url,
                client = okHttpClient,
                headers = config.commonOptions.headers.toMap(),
            )
        }
    }

    suspend fun addClient(config: McpServerConfig) = withContext(Dispatchers.IO) {
        removeClient(config) // Remove first
        val transport = getTransport(config)
        val client = Client(
            clientInfo = Implementation(
                name = config.commonOptions.name,
                version = "1.0",
            )
        )
        clients[config] = client
        runCatching {
            setStatus(config = config, status = McpStatus.Connecting)
            client.connect(transport)
            sync(config)
            setStatus(config = config, status = McpStatus.Connected)
            Log.i(TAG, "addClient: connected ${config.commonOptions.name}")
        }.onFailure {
            it.printStackTrace()
            setStatus(config = config, status = McpStatus.Error(it.message ?: it.javaClass.name))
        }
    }

    private suspend fun sync(config: McpServerConfig) {
        val client = clients[config] ?: return

        setStatus(config = config, status = McpStatus.Connecting)

        // Update tools
        if (client.transport == null) {
            client.connect(getTransport(config))
        }
        val serverTools = client.listTools().tools
        Log.i(TAG, "sync: tools count: ${serverTools.size}")
        // 变换事务：锁内基于最新快照合并工具列表。多个服务并发 sync、
        // 或 sync 与用户编辑工具描述并发时，各自基于对方最新结果增量修改，
        // 不会再用陈旧快照整体覆盖导致丢更新
        settingsStore.update { currentSettings ->
            currentSettings.copy(
                mcpServers = currentSettings.mcpServers.map { serverConfig ->
                    if (serverConfig.id != config.id) return@map serverConfig
                    val common = serverConfig.commonOptions
                    val mergedTools = mergeSyncedTools(common.tools, serverTools)

                    // 更新clients
                    clients.remove(config)
                    clients.put(
                        config.clone(
                            commonOptions = common.copy(
                                tools = mergedTools
                            )
                        ), client
                    )

                    // 返回新的serverConfig，更新到settings store
                    serverConfig.clone(
                        commonOptions = common.copy(
                            tools = mergedTools
                        )
                    )
                }
            )
        }

        setStatus(config = config, status = McpStatus.Connected)
    }

    suspend fun syncAll() = withContext(Dispatchers.IO) {
        clients.keys.toList().forEach { config ->
            runCatching {
                sync(config)
            }.onFailure {
                it.printStackTrace()
            }
        }
    }

    suspend fun removeClient(config: McpServerConfig) = withContext(Dispatchers.IO) {
        val toRemove = clients.entries.filter { it.key.id == config.id }
        toRemove.forEach { entry ->
            runCatching {
                entry.value.close()
            }.onFailure {
                it.printStackTrace()
            }
            clients.remove(entry.key)
            syncingStatus.emit(syncingStatus.value.toMutableMap().apply { remove(entry.key.id) })
            Log.i(TAG, "removeClient: ${entry.key} / ${entry.key.commonOptions.name}")
        }
    }

    private suspend fun setStatus(config: McpServerConfig, status: McpStatus) {
        syncingStatus.emit(syncingStatus.value.toMutableMap().apply {
            put(config.id, status)
        })
    }

    fun getStatus(config: McpServerConfig): Flow<McpStatus> {
        return syncingStatus.map { it[config.id] ?: McpStatus.Idle }
    }
}

/**
 * MCP 服务同步的工具列表合并（纯函数，便于单元测试）：
 * - 服务端新增的工具按定义加入（默认启用）；
 * - 已有工具刷新原始描述与 Schema，用户自定义描述（customDescription）与启用状态原样保留；
 * - 服务端已删除的本地工具移除。
 */
internal fun mergeSyncedTools(
    existingTools: List<McpTool>,
    serverTools: List<Tool>
): List<McpTool> {
    val tools = existingTools.toMutableList()
    serverTools.forEach { serverTool ->
        val tool = tools.find { it.name == serverTool.name }
        if (tool == null) {
            tools.add(
                McpTool(
                    name = serverTool.name,
                    description = serverTool.description,
                    enable = true,
                    inputSchema = serverTool.inputSchema.toSchema()
                )
            )
        } else {
            val index = tools.indexOf(tool)
            tools[index] = tool.copy(
                description = serverTool.description,
                inputSchema = serverTool.inputSchema.toSchema(),
                // 原始描述随服务端刷新，但用户自定义描述必须原样保留
                customDescription = tool.customDescription
            )
        }
    }
    // 删除不在server内的
    tools.removeIf { tool -> serverTools.none { it.name == tool.name } }
    return tools
}

internal val McpJson: Json by lazy {
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
        classDiscriminatorMode = ClassDiscriminatorMode.NONE
        explicitNulls = false
    }
}

private fun Any?.toSchema(): InputSchema? {
    if (this == null) return null
    val TAG = "McpManager"

    // 1. 尝试常规序列化方式
    val jsonObject = runCatching {
        val serializer = McpJson.serializersModule.serializer(this::class.java)
        McpJson.encodeToJsonElement(serializer, this).jsonObject
    }.getOrNull() ?: runCatching {
        McpJson.encodeToJsonElement(this).jsonObject
    }.getOrNull() ?: (this as? JsonObject)

    if (jsonObject != null) {
        val props = jsonObject["properties"]?.jsonObject ?: JsonObject(emptyMap())
        val reqs = jsonObject["required"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList()
        return InputSchema.Obj(props, reqs)
    }

    // 2. 反射保底方案 (专门对付 SDK 的 ToolSchema 对象)
    try {
        val cls = this::class.java
        val propsObj = cls.methods.find { it.name == "getProperties" }?.invoke(this)
            ?: cls.declaredFields.find { it.name == "properties" }?.apply { isAccessible = true }?.get(this)

        val reqsObj = cls.methods.find { it.name == "getRequired" }?.invoke(this)
            ?: cls.declaredFields.find { it.name == "required" }?.apply { isAccessible = true }?.get(this)

        if (propsObj != null) {
            val propsJson = when (propsObj) {
                is JsonObject -> propsObj
                is Map<*, *> -> buildJsonObject {
                    propsObj.forEach { (k, v) ->
                        if (k is String) {
                            val value = v // 锁死局部变量
                            if (value != null) {
                                try {
                                    // 修正报错：明确指定非空 Any 类型
                                    val s = McpJson.serializersModule.serializer(value::class.java)
                                    @Suppress("UNCHECKED_CAST")
                                    put(k, McpJson.encodeToJsonElement(s as kotlinx.serialization.SerializationStrategy<Any>, value))
                                } catch (e: Exception) {
                                    put(k, JsonPrimitive(value.toString()))
                                }
                            } else {
                                put(k, JsonPrimitive("null"))
                            }
                        }
                    }
                }
                else -> runCatching { McpJson.encodeToJsonElement(propsObj).jsonObject }.getOrDefault(JsonObject(emptyMap()))
            }

            val reqsList = (reqsObj as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()

            Log.d(TAG, "toSchema: Successfully extracted via reflection for ${cls.simpleName}")
            return InputSchema.Obj(propsJson, reqsList)
        }
    } catch (e: Exception) {
        Log.e(TAG, "toSchema: All conversion strategies failed for ${this::class.java.name}", e)
    }

    return null
}
