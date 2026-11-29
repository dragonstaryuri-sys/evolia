package me.rerere.rikkahub.data.ai.tools

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.whl.quickjs.wrapper.QuickJSContext
import com.whl.quickjs.wrapper.QuickJSObject
import kotlinx.serialization.json.*
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import kotlin.uuid.Uuid
import me.rerere.rikkahub.core.data.model.LocalToolOption
import me.rerere.rikkahub.discover.repo.ScheduleRepository
import me.rerere.rikkahub.core.data.db.entity.ScheduleEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import me.rerere.rikkahub.core.data.repository.AgentTaskRepository
import me.rerere.rikkahub.core.data.repository.AssistantExtendedStateRepository
import me.rerere.rikkahub.core.data.repository.MilestoneRepository
import me.rerere.rikkahub.core.data.repository.ProfileHistoryRepository
import me.rerere.rikkahub.core.data.db.entity.ProfileHistoryEntity
import me.rerere.rikkahub.core.data.db.entity.MilestoneEntity
import me.rerere.rikkahub.data.datastore.SecretKeyManager
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getEffectiveDisplaySetting
import me.rerere.rikkahub.data.planner.PlannerFacade
import me.rerere.rikkahub.data.print.PrintTaskManager
import me.rerere.rikkahub.service.AgentTaskScheduler
import org.koin.compose.koinInject
import java.util.Properties
import javax.mail.*
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeMessage
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedStateEntity
import me.rerere.rikkahub.core.data.db.entity.AgentTaskEntity
import java.text.SimpleDateFormat
import java.util.Locale
import me.rerere.rikkahub.core.data.repository.AgentMonitorTaskRepository
import me.rerere.rikkahub.core.data.repository.AppLockRepository
import me.rerere.rikkahub.applock.AppLockOverlayGenerator
import me.rerere.rikkahub.core.data.db.entity.AppLockEntity
import me.rerere.rikkahub.core.data.repository.UserDeviceStateRepository
import me.rerere.rikkahub.core.data.db.entity.AgentMonitorTaskEntity
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.core.data.db.repository.GenMediaRepository
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.ai.provider.ImageGenerationParams
import me.rerere.ai.ui.ImageAspectRatio
import me.rerere.ai.ui.ImageGenerationItem
import me.rerere.rikkahub.utils.getImagesDir
import me.rerere.rikkahub.utils.createCompressedImageFromBase64
import me.rerere.rikkahub.core.data.db.entity.GenMediaEntity
import java.io.File
import me.rerere.ai.provider.ImageGenerationMethod
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Modality
import me.rerere.rikkahub.common.JsonInstant

// 用于在 Tool 和 AccessibilityService 之间传递即时控制指令
object DeviceCommandHub {
    val commands = MutableSharedFlow<String>(extraBufferCapacity = 10)
}

/**
 * AI 工具调用 ↔ VoiceCallManager / 来电 UI 之间的通话控制总线。
 *
 * 为什么不直接注入 VoiceCallManager / ChatService 到 LocalTools？
 * 因为 ChatService 构造时已经依赖了 LocalTools，直接注入会形成构造器循环依赖。
 * 使用 object 单例 + Flow/CompletableDeferred 可以优雅地解耦：
 *   - 工具侧 (AI)：requestAgentCall(...) 发起来电并**挂起等待真实结果**；
 *                  sendHangup() 发起挂断。
 *   - VoiceCallManager：collect incomingRequests 启动响铃 / 收音；
 *                       accept / reject / timeout / failed 时通过 deliverResult 回传终态。
 *
 * 幂等保证：同一 callId 的**第一个合法终态**获胜（CONNECTED/REJECTED/MISSED/FAILED），
 * 后到事件被忽略并记录日志，避免同一通电话既返回“接通”又返回“超时/拒绝”。
 */
object CallCommandHub {

    /** Agent 来电请求（VoiceCallManager / UI 侧 collect）。 */
    data class IncomingCallRequest(
        val callId: String,
        val conversationId: Uuid,
        val assistantId: Uuid,
    )

    /** 通话终态结果。 */
    data class CallResult(
        val callId: String,
        val status: CallEndStatus,
        val error: String? = null,
    )

    enum class CallEndStatus { CONNECTED, REJECTED, MISSED, FAILED }

    private const val TAG = "CallCommandHub"

    // ===== 控制命令（保留既有语义：hangup） =====
    data class CallCommand(val action: String, val conversationId: Uuid)

    private val _commands = MutableSharedFlow<CallCommand>(extraBufferCapacity = 10)
    val commands = _commands.asSharedFlow()

    private val _isCallActive = MutableStateFlow(false)
    val isCallActive = _isCallActive.asStateFlow()

    /** 是否已收到 AI 的挂断请求（幂等：同一通通话只处理一次 hangup 命令，避免 AI 反复调用）。 */
    private val _hangupRequested = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 由 VoiceCallManager 更新，不要在工具侧写。 */
    internal fun setCallActive(active: Boolean) {
        _isCallActive.value = active
        // 通话开始或结束时重置挂断标记，保证下一次挂断请求能正常处理
        _hangupRequested.set(false)
    }

    /**
     * AI 主动挂断：仅首次调用会真正发出命令，后续重复调用直接返回 false，
     * 避免 AI 因挂断延迟期间通话仍处于 active 状态而反复调用工具。
     *
     * @return true 表示本次是首次请求（已下发挂断命令）；false 表示已请求过，无需重复。
     */
    suspend fun sendHangup(conversationId: Uuid): Boolean {
        val wasRequested = _hangupRequested.getAndSet(true)
        if (wasRequested) {
            android.util.Log.i(TAG, "sendHangup ignored: already requested for this call")
            return false
        }
        _commands.emit(CallCommand(action = "hangup", conversationId = conversationId))
        return true
    }

    /**
     * 重置挂断请求标记（由 VoiceCallManager 在「延迟挂断被取消」时调用，
     * 例如用户在宽限期内开口说话导致放弃挂断，此时 AI 应可再次请求挂断）。
     */
    internal fun resetHangupRequest() {
        _hangupRequested.set(false)
    }

    // ===== Agent 来电请求 / 结果桥接 =====
    private val _incomingRequests = MutableSharedFlow<IncomingCallRequest>(extraBufferCapacity = 1)
    val incomingRequests = _incomingRequests.asSharedFlow()

    /** UI 关闭来电页事件（超时/收尾时由 VoiceCallManager 通知 UI 停止铃声并收起来电页）。 */
    private val _incomingDismiss = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val incomingDismiss = _incomingDismiss.asSharedFlow()

    private val pendingResults = ConcurrentHashMap<String, CompletableDeferred<CallResult>>()

    /** 终态认领表：某 callId 一旦被认领即不可再写终态，保证幂等。 */
    private val claimedTerminals = ConcurrentHashMap<String, CallResult>()

    /**
     * 工具侧：Agent 发起呼叫并**挂起等待真实结果**。
     *
     * 默认等 120 秒（响铃超时）。若超时仍无终态，则工具侧认领 MISSED 作为兜底
     * （正常情况下 VoiceCallManager 会在 120 秒时先认领 MISSED 并通知 UI 关闭来电页）。
     */
    suspend fun requestAgentCall(
        conversationId: Uuid,
        assistantId: Uuid,
        timeoutMs: Long = 125_000L
    ): CallResult {
        // 已有通话进行中：明确失败，不覆写现有会话。
        if (_isCallActive.value || claimedTerminals.values.any { it.status == CallEndStatus.CONNECTED }) {
            android.util.Log.w(TAG, "requestAgentCall rejected: another call is active")
            return CallResult(callId = "", status = CallEndStatus.FAILED, error = "already_in_call")
        }

        val callId = "call_" + Uuid.random().toString().substring(0, 12)
        val deferred = CompletableDeferred<CallResult>()
        pendingResults[callId] = deferred
        android.util.Log.i(TAG, "requestAgentCall: emit incoming request callId=$callId conv=$conversationId")
        _incomingRequests.emit(IncomingCallRequest(callId, conversationId, assistantId))

        val delivered = withTimeoutOrNull(timeoutMs) { deferred.await() }
        if (delivered != null) {
            pendingResults.remove(callId)
            claimedTerminals.remove(callId)
            return delivered
        }

        // 工具侧兜底超时：认领 MISSED，通知 UI 关闭来电页
        android.util.Log.w(TAG, "requestAgentCall: tool-side timeout, claim MISSED callId=$callId")
        val missed = CallResult(callId, CallEndStatus.MISSED)
        val claimed = claimTerminal(callId, missed)
        _incomingDismiss.tryEmit(callId)
        pendingResults.remove(callId)
        return if (claimed) missed else (claimedTerminals[callId] ?: missed)
    }

    /**
     * 认领某 callId 的终态。返回 true 表示本次调用是第一个合法终态（获胜）；
     * false 表示已有终态，本次事件被忽略。
     */
    fun claimTerminal(callId: String, result: CallResult): Boolean {
        val existing = claimedTerminals.putIfAbsent(callId, result)
        if (existing != null) {
            android.util.Log.w(TAG, "claimTerminal ignored (already ${existing.status}) callId=$callId incoming=${result.status}")
            return false
        }
        pendingResults.remove(callId)?.complete(result)
        return true
    }

    /** 是否已有该 callId 的终态（供 UI 判定是否还要响应接听/拒绝）。 */
    fun isTerminated(callId: String): Boolean = claimedTerminals.containsKey(callId)

    /** VoiceCallManager 收尾后调用：清理认领表（保留到工具读取完结果后再清）。 */
    internal fun cleanup(callId: String) {
        claimedTerminals.remove(callId)
        pendingResults.remove(callId)
    }

    /** 通知 UI 收起来电页（不产生终态）。 */
    fun dismissIncomingUi(callId: String) {
        _incomingDismiss.tryEmit(callId)
    }
}

/**
 * AI 工具调用 ↔ 相机拍照 UI 之间的双向通信总线。
 *
 * 复用 CallCommandHub 的解耦思路：工具侧 emit 请求 + 挂起等待结果，
 * UI 侧（ChatPage）collect 请求，启动相机 overlay 拍照，拍完把结果回传。
 * 60 秒超时保护，避免工具侧永久挂起。
 */
object CameraCaptureHub {
    data class CaptureRequest(
        val requestId: String,
        val facing: String, // "front" / "back"
    )

    data class CaptureResult(
        val requestId: String,
        val success: Boolean,
        val imagePath: String? = null,
        val error: String? = null,
    )

    private val _requests = MutableSharedFlow<CaptureRequest>(extraBufferCapacity = 1)
    val requests = _requests.asSharedFlow()

    private val pendingResults = ConcurrentHashMap<String, CompletableDeferred<CaptureResult>>()

    /** 工具侧调用：发起拍照请求并等待结果（60s 超时）。 */
    suspend fun requestCapture(facing: String): CaptureResult {
        val requestId = Uuid.random().toString()
        val deferred = CompletableDeferred<CaptureResult>()
        pendingResults[requestId] = deferred
        _requests.emit(CaptureRequest(requestId, facing))
        return withTimeoutOrNull(60_000) { deferred.await() }
            ?: CaptureResult(requestId, success = false, error = "拍照超时（60s 内未收到结果）").also {
                pendingResults.remove(requestId)
            }
    }

    /** UI 侧调用：拍照完成后回传结果。 */
    fun deliverResult(result: CaptureResult) {
        pendingResults.remove(result.requestId)?.complete(result)
    }
}

@Composable
fun rememberLocalTools(): LocalTools {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext as Application
    val scheduleRepository = koinInject<ScheduleRepository>()
    val settingsStore = koinInject<SettingsStore>()
    val agentTaskRepository = koinInject<AgentTaskRepository>()
    val agentTaskScheduler = koinInject<AgentTaskScheduler>()
    val secretKeyManager = koinInject<SecretKeyManager>()
    val extendedStateRepo = koinInject<AssistantExtendedStateRepository>()
    val milestoneRepo = koinInject<MilestoneRepository>()
    val monitorTaskRepo = koinInject<AgentMonitorTaskRepository>()
    val userDeviceStateRepo = koinInject<UserDeviceStateRepository>()
    val okHttpClient = koinInject<OkHttpClient>()
    val providerManager = koinInject<ProviderManager>()
    val genMediaRepository = koinInject<GenMediaRepository>()
    val profileHistoryRepo = koinInject<ProfileHistoryRepository>()
    val appLockRepository = koinInject<AppLockRepository>()
    val plannerFacade = koinInject<PlannerFacade>()
    val printTaskManager = koinInject<PrintTaskManager>()

    return remember {
        LocalTools(
            context,
            scheduleRepository,
            settingsStore,
            secretKeyManager,
            agentTaskRepository,
            agentTaskScheduler,
            extendedStateRepo,
            milestoneRepo,
            monitorTaskRepo,
            userDeviceStateRepo,
            okHttpClient,
            providerManager,
            genMediaRepository,
            profileHistoryRepo,
            appLockRepository,
            plannerFacade,
            printTaskManager
        )
    }
}

class LocalTools(
    private val context: Context,
    private val scheduleRepository: ScheduleRepository,
    private val settingsStore: SettingsStore,
    private val secretKeyManager: SecretKeyManager,
    private val agentTaskRepository: AgentTaskRepository,
    private val agentTaskScheduler: AgentTaskScheduler,
    private val extendedStateRepo: AssistantExtendedStateRepository,
    private val milestoneRepo: MilestoneRepository,
    private val monitorTaskRepo: AgentMonitorTaskRepository,
    private val userDeviceStateRepo: UserDeviceStateRepository,
    private val okHttpClient: OkHttpClient,
    private val providerManager: ProviderManager,
    private val genMediaRepository: GenMediaRepository,
    private val profileHistoryRepo: ProfileHistoryRepository,
    private val appLockRepository: AppLockRepository,
    private val plannerFacade: PlannerFacade,
    private val printTaskManager: PrintTaskManager
) {
    val javascriptTool by lazy {
        Tool(
            name = "eval_javascript",
            description = "使用 QuickJS 执行 JavaScript 代码。如果使用此工具进行数学计算，建议在代码中添加 `toFixed` 以确保精度。",
            parameters = {
                InputSchema.Obj(
                    properties = buildJsonObject {
                        put("code", buildJsonObject {
                            put("type", "string")
                            put("description", "要执行的 JavaScript 代码")
                        })
                    },
                )
            },
            execute = {
                // Context 生命周期修复（Extensions 详设 9.2）：普通执行结束后必须
                // destroy 释放；Highlighter 的持久 Context 不走此路径，不受影响
                val context = QuickJSContext.create()
                try {
                    val code = it.jsonObject["code"]?.jsonPrimitive?.contentOrNull
                    val result = context.evaluate(code)
                    buildJsonObject {
                        put(
                            "result", when (result) {
                                is QuickJSObject -> JsonPrimitive(result.stringify())
                                else -> JsonPrimitive(result.toString())
                            }
                        )
                    }
                } finally {
                    runCatching { context.destroy() }
                }
            }
        )
    }

    private val pythonSandbox by lazy { PythonSandbox(context) }

    // 沙箱以助手为边界（2026-11-18 起新文件按 <assistantId> 组织，旧会话目录不迁移）：
    // 同一助手的 list/read/write/delete/import 工具跨会话共享同一目录
    fun getPythonTools(assistantId: Uuid, userImageUrls: List<String> = emptyList()): List<Tool> {
        val workingDir = pythonSandbox.getWorkDir(assistantId).absolutePath

        val preloadedFiles = mutableListOf<String>()
        userImageUrls.forEachIndexed { index, url ->
            runCatching {
                val filename = "attachment_$index.png"
                val importResult = pythonSandbox.importFile(assistantId, android.net.Uri.parse(url), filename)
                // WebP 源附件在沙盒内自动生成 PNG 副本（Pillow 可读）；
                // 预加载清单指向模型实际可读的那份，转换失败时回退原始路径
                preloadedFiles.add(importResult.convertedRelativePath ?: importResult.relativePath)
            }.onFailure { e ->
                android.util.Log.w("LocalTools", "Failed to auto-import attachment $index: ${e.message}")
            }
        }

        val preloadedInfo = if (preloadedFiles.isNotEmpty()) {
            " 用户附件已预加载到沙盒中：${preloadedFiles.joinToString { it }}。可通过 Image.open(\"${"$"}{filename}\") 访问。"
        } else ""

        return listOf(
            Tool(
                name = "eval_python",
                description = "执行 Python 代码。支持数据分析 (numpy, pandas)、图表生成 (matplotlib)、图像处理 (Pillow)、网络请求 (requests) 以及多种文档处理 (Word, Excel, PPT, PDF)。环境已内置多款中文字体，绘图时可直接显示中文。$preloadedInfo 执行后，请检查 `generated_files` 并在回复中包含任何 `markdown_link` (对于图像，优先使用 Markdown 图像语法如 `![chart](...)`)。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("code", buildJsonObject {
                                put("type", "string")
                                put("description", "要执行的 Python 代码")
                            })
                        },
                        required = listOf("code")
                    )
                },
                execute = {
                    val code = it.jsonObject["code"]?.jsonPrimitive?.contentOrNull ?: ""
                    try {
                        val filesBefore = pythonSandbox.listFiles(assistantId)
                        val beforeMap = filesBefore.associateBy { it.name }

                        val python = com.chaquo.python.Python.getInstance()
                        val executor = python.getModule("executor")
                        val resultJson = executor.callAttr("execute", code, workingDir).toString()
                        val baseResultObj = kotlinx.serialization.json.Json.parseToJsonElement(resultJson).jsonObject

                        val filesAfter = pythonSandbox.listFiles(assistantId)
                        val generatedFiles = filesAfter
                            .filter { file ->
                                val before = beforeMap[file.name]
                                // 只有新创建的文件或内容被修改过的文件才被视为生成文件
                                before == null || file.lastModified > (before.lastModified + 500) // 容差 500ms
                            }
                            .map { file ->
                                val uri = pythonSandbox.getFileUri(assistantId, file.name)
                                buildJsonObject {
                                    put("name", file.name)
                                    put("size", file.size)
                                    put("is_image", file.isImage)
                                    put("mime", file.mimeType)
                                    put("uri", uri.toString())
                                    put(
                                        "markdown_link",
                                        if (file.isImage) "![${file.name}]($uri)" else "[${file.name}]($uri)"
                                    )
                                }
                            }

                        val finalResultObj = buildJsonObject {
                            baseResultObj.forEach { (k, v) -> put(k, v) }
                            if (preloadedFiles.isNotEmpty()) {
                                put("preloaded_attachments", JsonArray(preloadedFiles.map { JsonPrimitive(it) }))
                            }
                            if (generatedFiles.isNotEmpty()) {
                                put("generated_files", JsonArray(generatedFiles))
                                put(
                                    "note",
                                    "在你的回复中使用 generated_files[].markdown_link，以便用户直接在聊天中查看或下载输出。"
                                )
                            }
                        }

                        val output = finalResultObj.toString()
                        if (output.length > 2000) {
                            buildJsonObject {
                                put("output", output.take(2000) + "... (内容过长，已截断)")
                                put(
                                    "note",
                                    "输出内容已被截断以节省上下文窗口。请尽量少用 print() 或保存到文件，并使用 list_sandbox_files 查看文件。"
                                )
                            }
                        } else {
                            finalResultObj
                        }
                    } catch (e: Exception) {
                        buildJsonObject { put("error", e.message ?: "未知错误") }
                    }
                }
            ),
            Tool(
                name = "list_sandbox_files",
                description = "列出此助手的 Python 沙盒中的所有文件（沙盒以助手为边界，跨会话共享），或列出本助手生成的图片。type=file（默认）时返回文件名、大小、是否为图像以及可以直接包含在回复中的 markdown 链接；type=image 时列出全局生图目录中的图片（含本助手生成的图片与历史/图库图片），返回文件名、相对路径、大小、生成提示词与 markdown 链接。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("type", buildJsonObject {
                                put("type", "string")
                                put("description", "要列出的内容类型：file = 沙盒文件（默认），image = 生图产物")
                                put("enum", JsonArray(listOf(JsonPrimitive("file"), JsonPrimitive("image"))))
                            })
                        },
                        required = emptyList()
                    )
                },
                execute = {
                    val listType = it.jsonObject["type"]?.jsonPrimitive?.contentOrNull ?: "file"
                    try {
                        if (listType == "image") {
                            // 生图目录：本助手子目录 + 历史平铺图片（旧布局与生图页产物），按修改时间倒序限量
                            val imagesRoot = context.getImagesDir()
                            val imageFiles = imagesRoot.walkTopDown()
                                .filter { it.isFile && it.extension.lowercase() in listOf("png", "jpg", "jpeg", "webp") }
                                .sortedByDescending { it.lastModified() }
                                .take(50)
                                .toList()
                            val promptByPath = genMediaRepository.getAllMediaList().associate { it.path to it.prompt }
                            buildJsonObject {
                                put(
                                    "images", kotlinx.serialization.json.JsonArray(
                                        imageFiles.map { file ->
                                            buildJsonObject {
                                                val uri = android.net.Uri.fromFile(file)
                                                val relPath = file.relativeTo(imagesRoot).path
                                                put("name", file.name)
                                                put("relative_path", relPath)
                                                put("size", file.length())
                                                // genmedia 库记录的 path = "images/<相对路径>"，匹配上则透出提示词供模型识别图片
                                                promptByPath["images/$relPath"]?.takeIf { it.isNotBlank() }?.let { put("prompt", it) }
                                                put("uri", uri.toString())
                                                put("markdown_link", "![${file.name}]($uri)")
                                            }
                                        }
                                    )
                                )
                            }
                        } else {
                            val files = pythonSandbox.listFiles(assistantId)
                            buildJsonObject {
                                put(
                                    "files", kotlinx.serialization.json.JsonArray(
                                        files.map { file ->
                                            buildJsonObject {
                                                val uri = pythonSandbox.getFileUri(assistantId, file.name)
                                                put("name", file.name)
                                                put("size", file.size)
                                                put("is_image", file.isImage)
                                                put("mime", file.mimeType)
                                                put("uri", uri.toString())
                                                put(
                                                    "markdown_link",
                                                    if (file.isImage) "![${file.name}]($uri)" else "[${file.name}]($uri)"
                                                )
                                            }
                                        }
                                    )
                                )
                            }
                        }
                    } catch (e: Exception) {
                        buildJsonObject { put("error", e.message ?: "列出文件失败") }
                    }
                }
            ),
            Tool(
                name = "read_sandbox_file",
                description = "从此助手的 Python 沙盒中读取文本文件的具体内容（沙盒以助手为边界，跨会话共享）。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("path", buildJsonObject {
                                put("type", "string")
                                put("description", "沙盒中文件的相对路径")
                            })
                        },
                        required = listOf("path")
                    )
                },
                execute = {
                    val path = it.jsonObject["path"]?.jsonPrimitive?.contentOrNull ?: ""
                    try {
                        val python = com.chaquo.python.Python.getInstance()
                        val executor = python.getModule("executor")
                        val resultJson = executor.callAttr("read_file", path, workingDir).toString()
                        Json.parseToJsonElement(resultJson).jsonObject
                    } catch (e: Exception) {
                        buildJsonObject { put("error", e.message ?: "读取文件失败") }
                    }
                }
            ),
            Tool(
                name = "write_sandbox_file",
                description = "向此助手的 Python 沙盒中的文件写入内容（跨会话共享）。返回 `markdown_link`，你必须将其包含在回复中，以便用户下载该文件。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("path", buildJsonObject {
                                put("type", "string")
                                put("description", "文件的相对路径")
                            })
                            put("content", buildJsonObject {
                                put("type", "string")
                                put("description", "要写入文件的内容")
                            })
                        },
                        required = listOf("path", "content")
                    )
                },
                execute = {
                    val path = it.jsonObject["path"]?.jsonPrimitive?.contentOrNull ?: ""
                    val content = it.jsonObject["content"]?.jsonPrimitive?.contentOrNull ?: ""
                    try {
                        val python = com.chaquo.python.Python.getInstance()
                        val executor = python.getModule("executor")
                        val resultJson = executor.callAttr("write_file", path, content, workingDir).toString()
                        val resultObj = kotlinx.serialization.json.Json.parseToJsonElement(resultJson).jsonObject

                        if (resultObj["success"]?.jsonPrimitive?.booleanOrNull == true) {
                            val relativePath = resultObj["path"]?.jsonPrimitive?.contentOrNull ?: path
                            val uri = pythonSandbox.getFileUri(assistantId, relativePath)
                            kotlinx.serialization.json.buildJsonObject {
                                resultObj.forEach { (k, v) -> put(k, v) }
                                put("uri", uri.toString())
                                put("markdown_link", "[$relativePath]($uri)")
                            }
                        } else {
                            resultObj
                        }
                    } catch (e: Exception) {
                        buildJsonObject { put("error", e.message ?: "写入文件失败") }
                    }
                }
            ),
            Tool(
                name = "delete_sandbox_file",
                description = "从 Python 沙盒中物理删除指定文件。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("path", buildJsonObject {
                                put("type", "string")
                                put("description", "要删除的文件的相对路径")
                            })
                        },
                        required = listOf("path")
                    )
                },
                execute = {
                    val path = it.jsonObject["path"]?.jsonPrimitive?.contentOrNull ?: ""
                    try {
                        val deleted = pythonSandbox.deleteFile(assistantId, path)
                        buildJsonObject {
                            put("success", deleted)
                            put("path", path)
                        }
                    } catch (e: Exception) {
                        buildJsonObject { put("error", e.message ?: "删除文件失败") }
                    }
                }
            ),
            Tool(
                name = "import_attachment",
                description = "将用户在消息中上传的附件文件导入到此助手的 Python 沙盒中以便后续处理（跨会话共享）。返回文件在沙盒中的相对路径。WebP 图片会自动生成 PNG 副本（converted_path），Pillow 等图像库请优先使用该副本。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("url", buildJsonObject {
                                put("type", "string")
                                put("description", "附件文件的 URL")
                            })
                            put("filename", buildJsonObject {
                                put("type", "string")
                                put("description", "在沙盒中保存的文件名，需要带上格式后缀，如:.md")
                            })
                        },
                        required = listOf("url", "filename")
                    )
                },
                execute = {
                    val url = it.jsonObject["url"]?.jsonPrimitive?.contentOrNull ?: ""
                    val filename = it.jsonObject["filename"]?.jsonPrimitive?.contentOrNull ?: ""
                    try {
                        val uriArg = android.net.Uri.parse(url)
                        val importResult = pythonSandbox.importFile(assistantId, uriArg, filename)
                        val relativePath = importResult.relativePath
                        val fileUri = pythonSandbox.getFileUri(assistantId, relativePath)
                        buildJsonObject {
                            put("success", true)
                            put("path", relativePath)
                            put("filename", filename)
                            put("uri", fileUri.toString())
                            put("markdown_link", "[$filename]($fileUri)")
                            // WebP 源文件：额外透出 PNG 副本，引导 Pillow 使用可解码的那份
                            importResult.convertedRelativePath?.let { converted ->
                                val convertedUri = pythonSandbox.getFileUri(assistantId, converted)
                                put("converted_path", converted)
                                put("converted_uri", convertedUri.toString())
                                put("converted_markdown_link", "![$converted]($convertedUri)")
                                put(
                                    "note",
                                    "源文件为 WebP，已自动生成 PNG 副本。Pillow 等图像库处理时请使用 converted_path 对应的文件。"
                                )
                            }
                        }
                    } catch (e: Exception) {
                        buildJsonObject {
                            put("success", false)
                            put("error", e.message ?: "导入文件失败")
                        }
                    }
                }
            )
        )
    }

    fun getDeviceControlTools(assistantId: Uuid, conversationId: Uuid): List<Tool> {
        return listOf(
            Tool(
                name = "list_apps",
                description = "列出用户手机上安装的所有应用及其包名。当需要调用 'device_control' 中的 'OPEN_APP' 操作但不知道包名时使用。",
                parameters = { InputSchema.Obj(properties = buildJsonObject {}) },
                execute = {
                    try {
                        val pm = context.packageManager
                        val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                        val appList = apps.mapNotNull { app ->
                            val name = pm.getApplicationLabel(app).toString()
                            if (pm.getLaunchIntentForPackage(app.packageName) != null) {
                                buildJsonObject {
                                    put("name", name)
                                    put("package_name", app.packageName)
                                }
                            } else null
                        }
                        buildJsonObject {
                            put("apps", JsonArray(appList))
                        }
                    } catch (e: Exception) {
                        buildJsonObject { put("error", e.message ?: "获取应用列表失败") }
                    }
                }
            ),
            Tool(
                name = "list_app_locks",
                description = "查询当前所有应用锁定记录。返回每个被锁应用的包名、应用名、锁定时间窗口、解锁条件、提示语以及当前是否生效。使用场景：1) 新话题开始时回顾之前的锁定状态；2) 用户说自己完成了某事要解锁应用但你不记得锁定条件；3) 需要检查当前有哪些应用被锁定；4) 跟用户讨论锁定条件或修改锁定时。",
                parameters = { InputSchema.Obj(properties = buildJsonObject {}) },
                execute = {
                    try {
                        val locks = appLockRepository.getAllLocksOnce()
                        if (locks.isEmpty()) {
                            return@Tool buildJsonObject {
                                put("locks", JsonArray(emptyList()))
                                put("message", "当前没有任何应用锁定记录")
                            }
                        }
                        val lockArray = locks.map { lock ->
                            val periods = AppLockEntity.parseValidTimePeriods(lock.validTime)
                            buildJsonObject {
                                put("package_name", lock.packageName)
                                put("app_name", lock.appName ?: lock.packageName)
                                // time_periods：解析 validTime 后的时段数组（空数组表示无时间窗口）
                                put("time_periods", JsonArray(periods))
                                put("unlock_condition", lock.unlockCondition ?: "")
                                put("prompt_message", lock.promptMessage)
                                put("emoji", lock.emoji ?: "")
                                // is_active_now：当前是否处于锁定生效状态（暂停中或不在时段内 → false）
                                put("is_active_now", AppLockEntity.isLockedNow(lock))
                                // 锁定类型：time_window（仅时间窗口）/ unlock_condition（仅解锁条件）/ both（两者都有）
                                val hasTimeWindow = periods.isNotEmpty()
                                val hasUnlockCondition = !lock.unlockCondition.isNullOrBlank()
                                val lockType = when {
                                    hasTimeWindow && hasUnlockCondition -> "both"
                                    hasTimeWindow -> "time_window"
                                    else -> "unlock_condition"
                                }
                                put("lock_type", lockType)
                                // 临时暂停状态：pause_until > now 表示暂停中
                                val nowMs = System.currentTimeMillis()
                                if (lock.pauseUntil > 0L && nowMs < lock.pauseUntil) {
                                    put("pause_until", lock.pauseUntil)
                                    put("pause_remaining_minutes", ((lock.pauseUntil - nowMs) / 60_000L).toInt())
                                } else {
                                    put("pause_remaining_minutes", 0)
                                }
                            }
                        }
                        buildJsonObject {
                            put("locks", JsonArray(lockArray))
                            put("total", locks.size)
                            put("active_count", locks.count { AppLockEntity.isLockedNow(it) })
                        }
                    } catch (e: Exception) {
                        buildJsonObject { put("error", e.message ?: "查询应用锁定记录失败") }
                    }
                }
            ),
            Tool(
                name = "device_alarm_timer_manager",
                description = "管理设备上的闹钟 and 定时器。操作 'set_alarm' 需要 'hour' 和 'minutes'。操作 'set_timer' 需要 'seconds'。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("action", buildJsonObject {
                                put("type", "string")
                                put("description", "要执行的操作：set_alarm（设置闹钟）或 set_timer（设置定时器）")
                                put("enum", JsonArray(listOf(JsonPrimitive("set_alarm"), JsonPrimitive("set_timer"))))
                            })
                            put("hour", buildJsonObject {
                                put("type", "integer")
                                put("description", "闹钟小时 (0-23)")
                            })
                            put("minutes", buildJsonObject {
                                put("type", "integer")
                                put("description", "闹钟分钟 (0-59)")
                            })
                            put("seconds", buildJsonObject {
                                put("type", "integer")
                                put("description", "定时器时长（秒）")
                            })
                            put("label", buildJsonObject {
                                put("type", "string")
                                put("description", "闹钟或定时器的描述标签")
                            })
                        },
                        required = listOf("action")
                    )
                },
                execute = {
                    val json = it.jsonObject
                    val action = json["action"]?.jsonPrimitive?.contentOrNull ?: ""
                    try {
                        when (action) {
                            "set_alarm" -> {
                                val hour = json["hour"]?.jsonPrimitive?.intOrNull ?: 0
                                val minutes = json["minutes"]?.jsonPrimitive?.intOrNull ?: 0
                                val label = json["label"]?.jsonPrimitive?.contentOrNull ?: "小机闹钟"
                                val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                                    putExtra(AlarmClock.EXTRA_MINUTES, minutes)
                                    putExtra(AlarmClock.EXTRA_MESSAGE, label)
                                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                                buildJsonObject { put("success", true); put("message", "闹钟已设置为 $hour:$minutes") }
                            }

                            "set_timer" -> {
                                val seconds = json["seconds"]?.jsonPrimitive?.intOrNull ?: 0
                                val label = json["label"]?.jsonPrimitive?.contentOrNull ?: "小机定时器"
                                val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                                    putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                                    putExtra(AlarmClock.EXTRA_MESSAGE, label)
                                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                                buildJsonObject {
                                    put("success", true); put(
                                    "message",
                                    "定时器已设置为 $seconds 秒"
                                )
                                }
                            }

                            else -> buildJsonObject { put("error", "未知操作") }
                        }
                    } catch (e: Exception) {
                        buildJsonObject { put("error", e.message ?: "操作失败") }
                    }
                }
            ),
            Tool(
                name = "device_control",
                description = "在用户的手机上执行系统级全局操作。当需要主动干预时（例如：为睡眠管理锁定屏幕、返回主屏幕以停止使用、打开特定 App、锁定某个应用让用户暂时无法使用）使用。部分操作需要开启无障碍服务。支持的命令：LOCK_SCREEN（锁屏）, GO_HOME（回主页）, BACK（返回）, OPEN_APP（打开应用）, APP_LOCK（锁定应用，时间范围内打开会显示遮罩）, APP_UNLOCK（解锁应用，删除整条锁记录）, APP_LOCK_PAUSE（临时暂停某应用的锁 N 分钟，到期自动恢复，不删除锁）, APP_LOCK_UPDATE_TIME（仅修改锁定时间窗口，不动 prompt_message/emoji/遮罩图/解锁条件）。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("command", buildJsonObject {
                                put("type", "string")
                                put("description", "要执行的系统命令")
                                put(
                                    "enum", JsonArray(
                                        listOf(
                                            JsonPrimitive("LOCK_SCREEN"),
                                            JsonPrimitive("GO_HOME"),
                                            JsonPrimitive("BACK"),
                                            JsonPrimitive("OPEN_APP"),
                                            JsonPrimitive("APP_LOCK"),
                                            JsonPrimitive("APP_UNLOCK"),
                                            JsonPrimitive("APP_LOCK_PAUSE"),
                                            JsonPrimitive("APP_LOCK_UPDATE_TIME")
                                        )
                                    )
                                )
                            })
                            put("package_name", buildJsonObject {
                                put("type", "string")
                                put("description", "在 command=OPEN_APP/APP_LOCK/APP_UNLOCK/APP_LOCK_PAUSE/APP_LOCK_UPDATE_TIME 时必填，指定目标应用包名（可先通过 list_apps 获取）")
                            })
                            put("time_periods", buildJsonObject {
                                put("type", "array")
                                put("description", "仅在 command=APP_LOCK / APP_LOCK_UPDATE_TIME 时使用。锁定时间窗口数组，每个元素形如 {\"start\":\"HH:mm\",\"end\":\"HH:mm\"}（24 小时制）。支持多个时段（如 [{\"start\":\"13:00\",\"end\":\"14:00\"},{\"start\":\"20:00\",\"end\":\"23:00\"}]），单时段也用数组传。每个时段支持跨夜（start > end 表示跨越零点，如 22:00-07:00）。APP_LOCK_UPDATE_TIME 不传此参数表示清除时间窗口（要求该锁仍保留 unlock_condition，否则拒绝）。")
                                put("items", buildJsonObject {
                                    put("type", "object")
                                    put("properties", buildJsonObject {
                                        put("start", buildJsonObject {
                                            put("type", "string")
                                            put("description", "时段开始时间，格式 HH:mm")
                                        })
                                        put("end", buildJsonObject {
                                            put("type", "string")
                                            put("description", "时段结束时间，格式 HH:mm")
                                        })
                                    })
                                })
                            })
                            put("duration_minutes", buildJsonObject {
                                put("type", "integer")
                                put("description", "仅在 command=APP_LOCK_PAUSE 时必填。临时暂停时长（分钟），范围 1-60。超过 60 会返回错误，提示该用 APP_UNLOCK。到期后锁自动恢复生效。")
                            })
                            put("unlock_condition", buildJsonObject {
                                put("type", "string")
                                put("description", "仅在 command=APP_LOCK 时使用。解锁条件的文字描述（如：完成今天的深蹲训练），仅作为你判断何时调用 APP_UNLOCK 的依据，不会被程序自动判定。APP_LOCK 时 time_periods 与 unlock_condition 至少填写一个。")
                            })
                            put("prompt_message", buildJsonObject {
                                put("type", "string")
                                put("description", "仅在 command=APP_LOCK 时必填。锁定遮罩上显示的提示语，会以白色文字显示在灰绿色背景上。")
                            })
                            put("emoji", buildJsonObject {
                                put("type", "string")
                                put("description", "仅在 command=APP_LOCK 时可选。显示在遮罩上的一个 emoji 或颜文字（只能放一个）。不填则不显示。")
                            })
                        },
                        required = listOf("command")
                    )
                },
                execute = {
                    val command = it.jsonObject["command"]?.jsonPrimitive?.contentOrNull ?: ""
                    val packageName = it.jsonObject["package_name"]?.jsonPrimitive?.contentOrNull

                    // APP_LOCK / APP_UNLOCK / APP_LOCK_PAUSE / APP_LOCK_UPDATE_TIME 直接处理，不依赖无障碍服务
                    if (command == "APP_LOCK") {
                        return@Tool handleAppLock(it.jsonObject, assistantId.toString())
                    }
                    if (command == "APP_UNLOCK") {
                        return@Tool handleAppUnlock(packageName)
                    }
                    if (command == "APP_LOCK_PAUSE") {
                        return@Tool handleAppLockPause(it.jsonObject)
                    }
                    if (command == "APP_LOCK_UPDATE_TIME") {
                        return@Tool handleAppLockUpdateTime(it.jsonObject)
                    }

                    // 对于简单的打开 App，如果不在无障碍服务中也能尝试直接执行
                    if (command == "OPEN_APP" && !packageName.isNullOrBlank()) {
                        try {
                            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
                            if (launchIntent != null) {
                                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(launchIntent)
                                return@Tool buildJsonObject { put("success", true); put("message", "正在打开 $packageName") }
                            } else {
                                return@Tool buildJsonObject { put("error", "无法找到该应用的启动入口") }
                            }
                        } catch (e: Exception) {
                            return@Tool buildJsonObject { put("error", "打开应用失败: ${e.message}") }
                        }
                    }

                    // 其它命令通过 DeviceCommandHub 发送给 EvoliaMonitorService
                    if (DeviceCommandHub.commands.subscriptionCount.value == 0) {
                        return@Tool buildJsonObject {
                            put(
                                "error",
                                "无障碍服务未开启。涉及系统控制（如锁屏、返回键等）的操作需要该服务权限。请请示用户开启。"
                            )
                        }
                    }

                    val finalCommand = if (command == "OPEN_APP") "OPEN_APP:$packageName" else command
                    val success = DeviceCommandHub.commands.tryEmit(finalCommand)
                    buildJsonObject {
                        put("success", success)
                        if (success) put("message", "命令 $command 已下发执行。")
                        else put("error", "无障碍服务未响应。")
                    }
                }
            )
        )
    }

    /**
     * 处理 APP_LOCK 命令：校验参数、生成遮罩图片、写入数据库。
     * @param assistantId 锁定该应用的 Assistant 的 Uuid 字符串，
     *   用于后续用户打开被锁应用时向其发送 skipContext 系统消息。
     */
    private suspend fun handleAppLock(args: JsonObject, assistantId: String): JsonObject {
        val packageName = args["package_name"]?.jsonPrimitive?.contentOrNull
        val unlockCondition = args["unlock_condition"]?.jsonPrimitive?.contentOrNull
        val promptMessage = args["prompt_message"]?.jsonPrimitive?.contentOrNull
        val emoji = args["emoji"]?.jsonPrimitive?.contentOrNull

        // 校验 package_name
        if (packageName.isNullOrBlank()) {
            return buildJsonObject { put("error", "缺少 package_name 参数") }
        }
        // 排除 Evolia 自身
        if (packageName == context.packageName) {
            return buildJsonObject { put("error", "不能锁定 Evolia 自身应用") }
        }
        // 校验 prompt_message
        if (promptMessage.isNullOrBlank()) {
            return buildJsonObject { put("error", "缺少 prompt_message（遮罩提示语）参数") }
        }

        // 归一化 time_periods：支持数组形式、单对象形式，兼容 AI 传顶层 start_time/end_time
        val periods = normalizeTimePeriods(args)
        val hasTimeWindow = periods.isNotEmpty()
        val hasUnlockCondition = !unlockCondition.isNullOrBlank()

        // 校验：时间窗口 与 解锁条件 至少填一个
        if (!hasTimeWindow && !hasUnlockCondition) {
            return buildJsonObject {
                put("error", "必须提供锁定时间窗口（time_periods）或解锁条件（unlock_condition），至少其一")
            }
        }

        // 校验时段格式
        if (hasTimeWindow) {
            val formatError = validateTimePeriods(periods)
            if (formatError != null) {
                return buildJsonObject { put("error", formatError) }
            }
        }

        // 尝试获取应用名称
        val appName = runCatching {
            val appInfo = context.packageManager.getApplicationInfo(packageName, 0)
            context.packageManager.getApplicationLabel(appInfo).toString()
        }.getOrNull()

        // 生成遮罩图片
        val overlayPath = withContext(Dispatchers.IO) {
            AppLockOverlayGenerator.generate(
                context = context,
                packageName = packageName,
                promptMessage = promptMessage,
                emoji = emoji
            )
        }

        // 序列化 time_periods 为 JSON 字符串存入 validTime
        val validTimeJson = if (hasTimeWindow) {
            JsonInstant.encodeToString(JsonElement.serializer(), JsonArray(periods))
        } else null

        // 写入数据库（同包名重复锁定会覆盖）
        val lock = AppLockEntity(
            packageName = packageName,
            appName = appName,
            validTime = validTimeJson,
            unlockCondition = unlockCondition,
            overlayImagePath = overlayPath,
            emoji = emoji,
            promptMessage = promptMessage,
            assistantId = assistantId
        )
        appLockRepository.upsertLock(lock)

        return buildJsonObject {
            put("success", true)
            put("message", "已锁定应用 ${appName ?: packageName}")
            if (hasTimeWindow) put("time_periods", JsonArray(periods))
            if (hasUnlockCondition) put("unlock_condition", unlockCondition)
            // 遮罩检测依赖无障碍服务，若未开启则锁定不会生效
            if (DeviceCommandHub.commands.subscriptionCount.value == 0) {
                put("warning", "无障碍服务未开启，应用锁定的遮罩功能无法生效。请提示用户开启 Evolia 的无障碍服务。")
            }
        }
    }

    /**
     * 处理 APP_UNLOCK 命令：从数据库删除锁定记录。
     */
    private suspend fun handleAppUnlock(packageName: String?): JsonObject {
        if (packageName.isNullOrBlank()) {
            return buildJsonObject { put("error", "缺少 package_name 参数") }
        }
        val existing = appLockRepository.getByPackageName(packageName)
            ?: return buildJsonObject { put("error", "该应用未被锁定") }

        appLockRepository.unlockByPackageName(packageName)
        return buildJsonObject {
            put("success", true)
            put("message", "已解锁应用 ${existing.appName ?: packageName}")
        }
    }

    /**
     * 处理 APP_LOCK_PAUSE 命令：临时暂停某应用的锁 N 分钟，到期自动恢复。
     * 不删除锁记录本身，仅设置 pause_until 字段。暂停期间 isLockedNow 返回 false，
     * 遮罩不显示也不向 AI 发 APP_LOCK_TRIGGER 消息。
     */
    private suspend fun handleAppLockPause(args: JsonObject): JsonObject {
        val packageName = args["package_name"]?.jsonPrimitive?.contentOrNull
        val durationMinutes = args["duration_minutes"]?.jsonPrimitive?.intOrNull

        if (packageName.isNullOrBlank()) {
            return buildJsonObject { put("error", "缺少 package_name 参数") }
        }
        if (durationMinutes == null || durationMinutes <= 0) {
            return buildJsonObject { put("error", "缺少或无效的 duration_minutes 参数") }
        }
        if (durationMinutes > 60) {
            return buildJsonObject {
                put("error", "暂停时长不能超过 60 分钟（当前请求 $durationMinutes 分钟），过长建议和用户重新协商，或直接调用 APP_UNLOCK 删除锁")
            }
        }

        val pauseUntil = appLockRepository.pauseLock(packageName, durationMinutes)
            ?: return buildJsonObject { put("error", "该应用未被锁定") }

        val now = System.currentTimeMillis()
        val remainingMinutes = ((pauseUntil - now) / 60_000L).toInt()
        return buildJsonObject {
            put("success", true)
            put("message", "已临时暂停 $packageName 的锁 $durationMinutes 分钟，期间不会显示遮罩，到期后自动恢复")
            put("pause_until", pauseUntil)
            put("pause_remaining_minutes", remainingMinutes)
        }
    }

    /**
     * 处理 APP_LOCK_UPDATE_TIME 命令：仅修改某应用的锁定时间窗口（valid_time），
     * 不动 prompt_message/emoji/遮罩图/解锁条件/assistant_id。
     * 适合 AI 在不重新生成遮罩图的前提下调整时间窗口。
     */
    private suspend fun handleAppLockUpdateTime(args: JsonObject): JsonObject {
        val packageName = args["package_name"]?.jsonPrimitive?.contentOrNull
        if (packageName.isNullOrBlank()) {
            return buildJsonObject { put("error", "缺少 package_name 参数") }
        }

        val existing = appLockRepository.getByPackageName(packageName)
            ?: return buildJsonObject { put("error", "该应用未被锁定") }

        // 归一化 time_periods：支持数组形式、单对象形式，兼容 AI 传顶层 start_time/end_time
        val newPeriods = normalizeTimePeriods(args)
        val hasNewTimeWindow = newPeriods.isNotEmpty()

        // 关键边界：若要清除时间窗口（newPeriods 为空），现有 lock 必须有 unlock_condition
        // 否则会生成一个既无时间窗口又无解锁条件的无效锁
        if (!hasNewTimeWindow && existing.unlockCondition.isNullOrBlank()) {
            return buildJsonObject {
                put("error", "清除时间窗口后该锁将没有任何生效条件，请先调用 APP_LOCK 添加 unlock_condition，或直接 APP_UNLOCK 删除锁")
            }
        }

        // 校验时段格式
        if (hasNewTimeWindow) {
            val formatError = validateTimePeriods(newPeriods)
            if (formatError != null) {
                return buildJsonObject { put("error", formatError) }
            }
        }

        val newValidTime = if (hasNewTimeWindow) {
            JsonInstant.encodeToString(JsonElement.serializer(), JsonArray(newPeriods))
        } else null

        appLockRepository.updateValidTime(packageName, newValidTime)

        return buildJsonObject {
            put("success", true)
            put("message", "已更新 $packageName 的锁定时间窗口（其他字段保持不变）")
            put("time_periods", JsonArray(newPeriods))
        }
    }

    /**
     * 归一化 time_periods 参数：
     * - 数组形式 [{start, end}, ...]：直接取每个对象
     * - 单对象形式 {start, end}：包成单元素列表
     * - 兼容 AI 传顶层 start_time/end_time（旧格式）：归一成 [{start, end}]
     *   参考与 [agent_monitor_tasks 处理逻辑] 保持一致。
     * 空则返回空列表（表示无时间窗口）。
     */
    private fun normalizeTimePeriods(args: JsonObject): List<JsonObject> {
        val timePeriodsElement = args["time_periods"]
        val fromArray: List<JsonObject> = when {
            timePeriodsElement is JsonArray -> timePeriodsElement.mapNotNull { it as? JsonObject }
            timePeriodsElement is JsonObject -> listOf(timePeriodsElement)
            else -> emptyList()
        }
        if (fromArray.isNotEmpty()) return fromArray

        // 兼容 AI 传顶层 start_time + end_time
        val flatStart = (args["start_time"] as? JsonPrimitive)?.contentOrNull
        val flatEnd = (args["end_time"] as? JsonPrimitive)?.contentOrNull
        return if (!flatStart.isNullOrBlank() && !flatEnd.isNullOrBlank()) {
            listOf(buildJsonObject {
                put("start", flatStart)
                put("end", flatEnd)
            })
        } else {
            emptyList()
        }
    }

    /**
     * 校验时段格式：每个 period 的 start/end 都必填且 HH:mm。
     * 返回 null 表示通过；返回字符串表示错误描述。
     */
    private fun validateTimePeriods(periods: List<JsonObject>): String? {
        val timeRegex = Regex("""^([01]\d|2[0-3]):([0-5]\d)$""")
        for ((index, p) in periods.withIndex()) {
            val start = (p["start"] as? JsonPrimitive)?.contentOrNull
            val end = (p["end"] as? JsonPrimitive)?.contentOrNull
            if (start.isNullOrBlank() || end.isNullOrBlank()) {
                return "time_periods[$index] 的 start 和 end 都必须填写"
            }
            if (!timeRegex.matches(start) || !timeRegex.matches(end)) {
                return "time_periods[$index] 时间格式错误，应为 HH:mm（24 小时制），如 22:00"
            }
        }
        return null
    }

    fun getScheduleTools(
        assistantId: Uuid
    ): List<Tool> {
        // 截止时间的示例日期随当前日期生成，避免模型照抄过期示例
        val exampleDay = java.time.LocalDate.now().plusDays(3)
        // 已完成列表的返回上限：防止几百条已办撑爆上下文
        val completedListLimit = 50

        /** 统一的失败返回：success=false + error，与成功结构对齐（部分模型只认 success 字段） */
        fun scheduleError(error: String): JsonObject = buildJsonObject {
            put("success", false)
            put("error", error)
        }

        /** 读重要度/紧急度/难度：缺省取 [defaultValue]，越界值归一到 0~2 并记入 [warnings] */
        fun parseLevel(name: String, value: Int?, defaultValue: Int, warnings: MutableList<String>): Int {
            val level = ScheduleToolArgs.coerceLevel(value, defaultValue)
            if (value != null && level != value) warnings.add("$name 取值 $value 超出 0~2，已按 $level 保存")
            return level
        }

        /** 解析 end_time：空白（"" / null）表示「没有截止时间」，格式无效返回 error 文案 */
        fun parseEndTimeOrNull(raw: String?): Pair<Long?, String?> {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null to null
            val time = ScheduleToolArgs.parseDeadline(text)
                ?: return null to "end_time 格式无效：请用 yyyy-MM-dd（仅日期）或 yyyy-MM-ddTHH:mm:ss（例如 $exampleDay、${exampleDay}T18:00:00）"
            return time to null
        }

        /** 截止时间早于当前时间时给出提示：提醒任务会立即触发，避免模型误用过去的日期而不自知 */
        fun pastDeadlineWarning(endTime: Long?): String? {
            if (endTime == null || endTime >= System.currentTimeMillis()) return null
            val text = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).format(java.util.Date(endTime))
            return "截止时间 $text 早于当前时间，提醒任务会立即触发；如非本意请用 edit 修正 end_time"
        }

        /** 切换单条待办完成状态并联动提醒任务（标记完成时删除提醒，取消完成时不重建），返回切换后的实体 */
        suspend fun toggleOne(schedule: ScheduleEntity): ScheduleEntity {
            val nowCompleted = !schedule.isCompleted
            val finalAgentTaskId = if (nowCompleted) {
                val existingTaskId = schedule.agentTaskId
                if (existingTaskId != null) {
                    val existingTask = agentTaskRepository.getTaskById(existingTaskId)
                    if (existingTask != null) {
                        agentTaskRepository.deleteTask(existingTask)
                    }
                    agentTaskScheduler.cancelTask(existingTaskId)
                }
                null
            } else {
                schedule.agentTaskId
            }
            val updated = schedule.copy(
                isCompleted = nowCompleted,
                agentTaskId = finalAgentTaskId,
                updatedAt = System.currentTimeMillis()
            )
            scheduleRepository.updateSchedule(updated)
            return updated
        }

        return listOf(
            Tool(
                name = "schedule_manager",
                description = "管理你或用户的待办。重要原则：凡是你向用户承诺的事、两人共同的约定、你答应要提醒的事或你自己的计划，必须归类为 'assistant'；仅用户纯粹的个人私事（如用户自己去取快递）才记为 'user'。支持操作：add, list, edit, toggle, delete；toggle 可用 ids 数组一次切换多条。list 默认返回未完成待办，status=completed 查询已完成待办（按完成时间倒序，最多 50 条）。add 成功后会返回新增待办的 id（如同时设置了截止时间还会返回自动创建的提醒任务 reminder_task_id），后续 edit/toggle/delete 直接使用该 id。" +
                    "注意分工：本工具增删改的是「待办」本身，delete 会连同它的全部日程安排与提醒一起删除；只删除某天某个时间段的安排而保留待办时，用 schedule_planner 的 delete。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("action", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "要执行的操作：add（新增待办）, list（获取待办列表）, edit（修改现有待办）, toggle（切换完成状态，可用 ids 批量）, delete（删除待办及其全部日程与提醒）"
                                )
                                put(
                                    "enum", JsonArray(
                                        listOf(
                                            JsonPrimitive("add"),
                                            JsonPrimitive("list"),
                                            JsonPrimitive("edit"),
                                            JsonPrimitive("toggle"),
                                            JsonPrimitive("delete")
                                        )
                                    )
                                )
                            })
                            put("id", buildJsonObject {
                                put("type", "integer")
                                put("description", "待办 ID，编辑、切换状态和删除时必填；add 操作成功后会返回该 ID")
                            })
                            put("ids", buildJsonObject {
                                put("type", "array")
                                put("items", buildJsonObject { put("type", "integer") })
                                put("description", "toggle 批量切换：待办 ID 数组（如 [1,2,3]，也接受单个数字）；未传时回退到 id 参数")
                            })
                            put("title", buildJsonObject {
                                put("type", "string")
                                put("description", "待办标题，添加时必填")
                            })
                            put("priority", buildJsonObject {
                                put("type", "integer")
                                put("description", "优先级 (0: 不重要, 1: 普通, 2: 重要)")
                            })
                            put("urgency", buildJsonObject {
                                put("type", "integer")
                                put("description", "紧急程度 (0: 不紧急, 1: 普通, 2: 非常紧急)")
                            })
                            put("difficulty", buildJsonObject {
                                put("type", "integer")
                                put("description", "难度 (0: 简单, 1: 普通, 2: 困难)")
                            })
                            put("end_time", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "截止时间。只知道日期时可只填日期（如 $exampleDay，按当天 12:00 提醒），需要精确到点时用 yyyy-MM-ddTHH:mm:ss（如 ${exampleDay}T18:00:00），也可带时区偏移。" +
                                        "该字段可选，仅在待办有明确截止时间时填写，填写后系统会自动创建到期提醒任务。edit 时传空字符串 \"\" 表示清除截止时间（同时取消提醒）"
                                )
                            })
                            put("category", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "待办类型：user（用户个人待办）, assistant（你的待办项）。注意：执行 list 操作时此参数必填。"
                                )
                                put(
                                    "enum", JsonArray(
                                        listOf(
                                            JsonPrimitive("user"),
                                            JsonPrimitive("assistant")
                                        )
                                    )
                                )
                            })
                            put("status", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "list：pending（默认）=未完成待办；completed=已完成待办（按完成时间倒序，最多返回 $completedListLimit 条）"
                                )
                                put(
                                    "enum", JsonArray(
                                        listOf(
                                            JsonPrimitive("pending"),
                                            JsonPrimitive("completed")
                                        )
                                    )
                                )
                            })
                        },
                        required = listOf("action")
                    )
                },
                execute = {
                    val json = it.jsonObject
                    val action = json["action"]?.jsonPrimitive?.contentOrNull ?: ""
                    try {
                        when (action) {
                            "add" -> {
                                val title = json["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                if (title.isEmpty()) return@Tool scheduleError("title 不能为空（待办需要一个标题）")
                                // 分类白名单：其他取值会造出日程页两个 Tab 都看不到、list 也查不到的待办
                                val rawCategory = json["category"]?.jsonPrimitive?.contentOrNull
                                val category = ScheduleToolArgs.normalizeCategory(rawCategory) ?: "user"
                                if (category !in ScheduleToolArgs.CATEGORIES) {
                                    return@Tool scheduleError("category 只能是 user 或 assistant（收到：$rawCategory）")
                                }
                                val warnings = mutableListOf<String>()
                                val priority = parseLevel("priority", json["priority"]?.jsonPrimitive?.intOrNull, 1, warnings)
                                val urgency = parseLevel("urgency", json["urgency"]?.jsonPrimitive?.intOrNull, 1, warnings)
                                val difficulty = parseLevel("difficulty", json["difficulty"]?.jsonPrimitive?.intOrNull, 0, warnings)

                                val (endTime, endTimeError) = parseEndTimeOrNull(json["end_time"]?.jsonPrimitive?.contentOrNull)
                                if (endTimeError != null) return@Tool scheduleError(endTimeError)
                                pastDeadlineWarning(endTime)?.let { warnings.add(it) }

                                val scheduleId = scheduleRepository.addSchedule(
                                    ScheduleEntity(
                                        title = title,
                                        content = "",
                                        priority = priority,
                                        urgency = urgency,
                                        difficulty = difficulty,
                                        startTime = System.currentTimeMillis(),
                                        endTime = endTime,
                                        category = category
                                    )
                                )

                                // 自动同步到系统日历 (仅限 user 分类且有结束时间)
                                if (category == "user" && endTime != null) {
                                    openSystemCalendar(
                                        title = title,
                                        startTime = System.currentTimeMillis(),
                                        endTime = endTime,
                                        description = "由你的小机创建"
                                    )
                                }

                                // 自动创建的截止提醒任务 ID（仅有截止时间时才会创建）
                                var reminderTaskId: Long? = null

                                // 如果有截止时间，自动创建 agent_task 用于到期提醒
                                if (endTime != null) {
                                    try {
                                        val instruction = if (category == "assistant") {
                                            "你的待办${title}到了截止时间，若未完成请即时完成后更新日程状态哦"
                                        } else {
                                            "user的待办${title}到了截止时间，若未完成请督促她即时完成并帮她更新日程状态哦"
                                        }
                                        val taskData = buildJsonObject {
                                            put("task_name", title)
                                            put("instruction", instruction)
                                            put("title", title)
                                        }.toString()

                                        val taskEntity = AgentTaskEntity(
                                            assistantId = assistantId.toString(),
                                            taskType = "NOTIFICATION",
                                            taskData = taskData,
                                            scheduledTime = endTime,
                                            repeatInterval = 0L
                                        )
                                        val newTaskId = agentTaskRepository.addTask(taskEntity)
                                        agentTaskScheduler.scheduleTask(taskEntity.copy(id = newTaskId))
                                        reminderTaskId = newTaskId

                                        // 回写 agentTaskId 到 schedule
                                        scheduleRepository.getScheduleById(scheduleId)?.let { saved ->
                                            scheduleRepository.updateSchedule(
                                                saved.copy(agentTaskId = newTaskId)
                                            )
                                        }
                                    } catch (e: Exception) {
                                        android.util.Log.w("LocalTools", "自动创建 agent_task 失败，日程已保留: ${e.message}", e)
                                    }
                                }

                                buildJsonObject {
                                    put("success", true)
                                    put("action", "add")
                                    put("id", scheduleId)
                                    reminderTaskId?.let { put("reminder_task_id", it) }
                                    put("message", "待办已创建")
                                    if (warnings.isNotEmpty()) {
                                        put("warnings", JsonArray(warnings.map { JsonPrimitive(it) }))
                                    }
                                }
                            }

                            "list" -> {
                                // 1. 获取并校验 category 参数（大小写不敏感）
                                val category = ScheduleToolArgs.normalizeCategory(json["category"]?.jsonPrimitive?.contentOrNull)
                                when {
                                    category == null -> return@Tool scheduleError("list 操作必须提供 category 参数 (user 或 assistant)")
                                    category !in ScheduleToolArgs.CATEGORIES -> return@Tool scheduleError("category 只能是 user 或 assistant")
                                }

                                // 2. status：pending（默认）= 未完成；completed = 已完成（按完成时间倒序，限量返回防上下文膨胀）
                                val status = when (val rawStatus = json["status"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase()) {
                                    null, "", "pending" -> "pending"
                                    "completed", "done", "finished" -> "completed"
                                    else -> return@Tool scheduleError("status 只能是 pending 或 completed（收到：$rawStatus）")
                                }
                                val df = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)

                                if (status == "completed") {
                                    // 已完成列表：completed_time 取最后更新时间（完成时 toggle 会刷新，通常即完成时间），
                                    // 只回最小字段集，总量超限时提示 agent 不再展开
                                    val total = scheduleRepository.countCompleted(category)
                                    val completed = scheduleRepository.getCompleted(category, completedListLimit)
                                    return@Tool buildJsonObject {
                                        put("status", "completed")
                                        put("total_completed", total)
                                        put("schedules", JsonArray(completed.map { s ->
                                            buildJsonObject {
                                                put("id", s.id)
                                                put("title", s.title)
                                                put("completed_time", df.format(java.util.Date(s.updatedAt)))
                                                s.endTime?.let { put("end_time", df.format(java.util.Date(it))) }
                                            }
                                        }))
                                        put(
                                            "note",
                                            if (total > completed.size) {
                                                "已完成待办共 $total 条，已按完成时间倒序返回最近 ${completed.size} 条；更早的记录请建议用户在日程页查看"
                                            } else {
                                                "已完成待办共 $total 条，已全部返回"
                                            }
                                        )
                                    }
                                }

                                // 3. 从仓库获取数据，并过滤：匹配分类 且 未完成
                                val schedules = scheduleRepository.getPendingAndTodayCompleted().first()
                                    .filter { it.category == category && !it.isCompleted }

                                // 4. 已排程状态实时推导自 schedule_events（存在关联日程即已排程），
                                //    不在待办表冗余存储，保证与实际日程数据一致
                                val scheduledIds = plannerFacade.scheduledTaskIds()

                                buildJsonObject {
                                    put("schedules", JsonArray(schedules.map { s ->
                                        buildJsonObject {
                                            put("id", s.id)
                                            put("title", s.title)
                                            put("priority", s.priority)
                                            put("urgency", s.urgency)
                                            put("difficulty", s.difficulty)
                                            // 截止时间是排程的核心输入，随列表返回
                                            s.endTime?.let { put("end_time", df.format(java.util.Date(it))) }
                                            put("is_completed", s.isCompleted)
                                            put("scheduled", scheduledIds.contains(s.id))
                                        }
                                    }))
                                    put(
                                        "note",
                                        "scheduled=true 表示该待办已有至少一条日程安排；同一待办仍可被再次排程（用 schedule_planner 的 draft/save）。"
                                    )
                                }
                            }

                            "edit" -> {
                                val id = ScheduleToolArgs.parseLong(json["id"])
                                    ?: return@Tool scheduleError("缺少有效的 id（edit 需要待办 ID，来自 add 的返回值或 list）")
                                val schedule = scheduleRepository.getScheduleById(id)
                                if (schedule != null) {
                                    // 标题传空白视为不修改，避免把待办改成空标题
                                    val newTitle = json["title"]?.jsonPrimitive?.contentOrNull?.trim()
                                        ?.takeIf { it.isNotEmpty() } ?: schedule.title
                                    val rawCategory = json["category"]?.jsonPrimitive?.contentOrNull
                                    val newCategory = ScheduleToolArgs.normalizeCategory(rawCategory) ?: schedule.category
                                    if (!rawCategory.isNullOrBlank() && newCategory !in ScheduleToolArgs.CATEGORIES) {
                                        return@Tool scheduleError("category 只能是 user 或 assistant（收到：$rawCategory）")
                                    }
                                    val warnings = mutableListOf<String>()
                                    val newPriority = parseLevel("priority", json["priority"]?.jsonPrimitive?.intOrNull, schedule.priority, warnings)
                                    val newUrgency = parseLevel("urgency", json["urgency"]?.jsonPrimitive?.intOrNull, schedule.urgency, warnings)
                                    val newDifficulty = parseLevel("difficulty", json["difficulty"]?.jsonPrimitive?.intOrNull, schedule.difficulty, warnings)

                                    // 未传 end_time 保持原值；显式传空白（"" / null）表示清除截止时间
                                    //（下方「无截止时间」分支会连带删除提醒任务）
                                    val hasEndTime = json.containsKey("end_time")
                                    val (newEndTime, endTimeError) = if (hasEndTime) {
                                        parseEndTimeOrNull(json["end_time"]?.jsonPrimitive?.contentOrNull)
                                    } else {
                                        schedule.endTime to null
                                    }
                                    if (endTimeError != null) return@Tool scheduleError(endTimeError)
                                    if (hasEndTime) pastDeadlineWarning(newEndTime)?.let { warnings.add(it) }

                                    // 同步处理关联的 agent_task
                                    val finalAgentTaskId = when {
                                        // 日程已完成：不创建/更新 task
                                        schedule.isCompleted -> schedule.agentTaskId
                                        // 有截止时间：创建或更新 task
                                        newEndTime != null -> {
                                            val instruction = if (newCategory == "assistant") {
                                                "你的待办${newTitle}到了截止时间，若未完成请即时完成后更新日程状态哦"
                                            } else {
                                                "user的待办${newTitle}到了截止时间，若未完成请督促她即时完成并帮她更新日程状态哦"
                                            }
                                            val taskData = buildJsonObject {
                                                put("task_name", newTitle)
                                                put("instruction", instruction)
                                                put("title", newTitle)
                                            }.toString()

                                            val existingTask = schedule.agentTaskId?.let {
                                                agentTaskRepository.getTaskById(it)
                                            }
                                            if (existingTask != null) {
                                                // 更新现有 task
                                                val updatedTask = existingTask.copy(
                                                    taskData = taskData,
                                                    scheduledTime = newEndTime
                                                )
                                                agentTaskRepository.updateTask(updatedTask)
                                                agentTaskScheduler.scheduleTask(updatedTask)
                                                existingTask.id
                                            } else {
                                                // 创建新 task
                                                val newEntity = AgentTaskEntity(
                                                    assistantId = assistantId.toString(),
                                                    taskType = "NOTIFICATION",
                                                    taskData = taskData,
                                                    scheduledTime = newEndTime,
                                                    repeatInterval = 0L
                                                )
                                                val newId = agentTaskRepository.addTask(newEntity)
                                                agentTaskScheduler.scheduleTask(newEntity.copy(id = newId))
                                                newId
                                            }
                                        }
                                        // 无截止时间：删除关联 task（如果有）
                                        else -> {
                                            val existingTaskId = schedule.agentTaskId
                                            if (existingTaskId != null) {
                                                val existingTask = agentTaskRepository.getTaskById(existingTaskId)
                                                if (existingTask != null) {
                                                    agentTaskRepository.deleteTask(existingTask)
                                                }
                                                agentTaskScheduler.cancelTask(existingTaskId)
                                            }
                                            null
                                        }
                                    }

                                    scheduleRepository.updateSchedule(
                                        schedule.copy(
                                            title = newTitle,
                                            priority = newPriority,
                                            urgency = newUrgency,
                                            difficulty = newDifficulty,
                                            endTime = newEndTime,
                                            category = newCategory,
                                            agentTaskId = finalAgentTaskId,
                                            updatedAt = System.currentTimeMillis()
                                        )
                                    )

                                    // 自动同步到系统日历 (仅限 user 分类且有结束时间)。
                                    // 只在标题或截止时间确实变化时弹出：仅改优先级等字段时系统日历里没有需要更新的内容
                                    val calendarEntryChanged = newTitle != schedule.title || newEndTime != schedule.endTime
                                    if (newCategory == "user" && newEndTime != null && calendarEntryChanged) {
                                        openSystemCalendar(
                                            title = newTitle,
                                            startTime = System.currentTimeMillis(),
                                            endTime = newEndTime,
                                            description = "由小机更新"
                                        )
                                    }

                                    buildJsonObject {
                                        put("success", true)
                                        put("action", "edit")
                                        put("id", id)
                                        put("title", newTitle)
                                        if (warnings.isNotEmpty()) {
                                            put("warnings", JsonArray(warnings.map { JsonPrimitive(it) }))
                                        }
                                    }
                                } else {
                                    scheduleError("未找到待办（id=$id 可能已被删除，可用 list 重新获取）")
                                }
                            }

                            "toggle" -> {
                                // 批量切换：ids 数组优先（也接受单个数字/逗号分隔），未传时回退到 id 参数
                                val ids = ScheduleToolArgs.parseIdList(json["ids"]).ifEmpty {
                                    listOfNotNull(ScheduleToolArgs.parseLong(json["id"]))
                                }
                                if (ids.isEmpty()) {
                                    return@Tool scheduleError("缺少有效的 id（toggle 需要待办 ID，可用 ids 数组一次切换多条）")
                                }
                                val toggled = mutableListOf<JsonObject>()
                                val failed = mutableListOf<JsonObject>()
                                ids.forEach { id ->
                                    val schedule = scheduleRepository.getScheduleById(id)
                                    if (schedule == null) {
                                        failed += buildJsonObject {
                                            put("id", id)
                                            put("error", "未找到待办（可能已被删除，可用 list 重新获取）")
                                        }
                                    } else {
                                        val updated = toggleOne(schedule)
                                        toggled += buildJsonObject {
                                            put("id", id)
                                            put("title", updated.title)
                                            put("is_completed", updated.isCompleted)
                                        }
                                    }
                                }
                                buildJsonObject {
                                    put("success", toggled.isNotEmpty())
                                    put("action", "toggle")
                                    put("toggled", JsonArray(toggled))
                                    if (failed.isNotEmpty()) put("failed", JsonArray(failed))
                                    // 单条切换时保留顶层字段，兼容旧返回结构（list 只含未完成待办，
                                    // 模型未必知道切换前是哪种状态，is_completed 为切换后的值）
                                    toggled.singleOrNull()?.let { item ->
                                        put("id", item["id"] ?: JsonPrimitive(0))
                                        put("title", item["title"] ?: JsonPrimitive(""))
                                        put("is_completed", item["is_completed"] ?: JsonPrimitive(false))
                                    }
                                    put(
                                        "note",
                                        when {
                                            toggled.isEmpty() ->
                                                "没有待办被切换，请根据 failed 里的说明处理"
                                            failed.isEmpty() && toggled.size > 1 ->
                                                "已切换 ${toggled.size} 条待办状态，请把 toggled 逐条转述给用户"
                                            failed.isEmpty() ->
                                                "is_completed 为切换后的状态（true=已完成，false=未完成）"
                                            else ->
                                                "部分成功：${toggled.size} 条已切换、${failed.size} 条失败（见 failed），请分别转述"
                                        }
                                    )
                                }
                            }

                            "delete" -> {
                                val id = ScheduleToolArgs.parseLong(json["id"])
                                    ?: return@Tool scheduleError("缺少有效的 id（delete 需要待办 ID）")
                                // 不存在的 id 不能回报成功：模型可能拿错了 id，静默成功会让它向用户谎报「已删除」
                                val schedule = scheduleRepository.getScheduleById(id)
                                    ?: return@Tool scheduleError("未找到待办（id=$id 可能已被删除）")
                                // 待办删除时关联日程被外键 CASCADE 一并删除，先取条数用于回报
                                val removedEvents = plannerFacade.countEventsForTask(id)
                                // 删除关联的 agent_task
                                val existingTaskId = schedule.agentTaskId
                                if (existingTaskId != null) {
                                    val existingTask = agentTaskRepository.getTaskById(existingTaskId)
                                    if (existingTask != null) {
                                        agentTaskRepository.deleteTask(existingTask)
                                    }
                                    agentTaskScheduler.cancelTask(existingTaskId)
                                }
                                scheduleRepository.deleteSchedule(id)
                                buildJsonObject {
                                    put("success", true)
                                    put("action", "delete")
                                    put("id", id)
                                    put("title", schedule.title)
                                    put("removed_events", removedEvents)
                                    put(
                                        "message",
                                        if (removedEvents > 0) "待办已删除，它的 $removedEvents 条日程安排已一并移除" else "待办已删除"
                                    )
                                }
                            }

                            else -> scheduleError("未知操作：$action（支持 add / list / edit / toggle / delete）")
                        }
                    } catch (e: Exception) {
                        scheduleError(e.message ?: "待办操作失败")
                    }
                }
            ),
            getSchedulePlannerTool(plannerFacade)
        )
    }

    private fun openSystemCalendar(title: String, startTime: Long, endTime: Long?, description: String?) {
        try {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startTime)
                if (endTime != null) {
                    putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endTime)
                }
                if (description != null) {
                    putExtra(CalendarContract.Events.DESCRIPTION, description)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            android.util.Log.e("LocalTools", "无法打开系统日历", e)
        }
    }

    fun getEmailTools(): List<Tool> {
        return listOf(
            Tool(
                name = "qq_email_service",
                description = "使用 QQ 邮箱发送或获取邮件。发送邮件时，收件人 'to' 参数是可选的；如果省略，邮件将自动发送到用户在个人设置中定义的默认邮箱。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("action", buildJsonObject {
                                put("type", "string")
                                put("description", "操作类型：send 表示发送邮件，fetch 表示获取邮件列表")
                                put("enum", JsonArray(listOf(JsonPrimitive("send"), JsonPrimitive("fetch"))))
                            })
                            put("to", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "收件人邮箱地址。可选：如果不提供，邮件将发送到用户保存的默认邮箱。"
                                )
                            })
                            put("subject", buildJsonObject {
                                put("type", "string")
                                put("description", "邮件主题，action=send 时必填")
                            })
                            put("content", buildJsonObject {
                                put("type", "string")
                                put("description", "邮件正文内容，action=send 时必填")
                            })
                            put("limit", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    "获取邮件的数量，最小 1，最大 3，默认为 1，仅在 action=fetch 时有效"
                                )
                            })
                        },
                        required = listOf("action")
                    )
                },
                execute = {
                    val settings = settingsStore.settingsFlow.value
                    val emailAccount = settings.emailConfig.account
                    val authCode = secretKeyManager.getEmailPassword("")

                    if (emailAccount.isBlank() || authCode.isBlank()) {
                        return@Tool buildJsonObject { put("error", "邮件服务未配置（缺少账号或授权码）。") }
                    }

                    val json = it.jsonObject
                    val action = json["action"]?.jsonPrimitive?.contentOrNull ?: ""

                    withContext(Dispatchers.IO) {
                        try {
                            when (action) {
                                "send" -> {
                                    val toParam = json["to"]?.jsonPrimitive?.contentOrNull
                                    val to = if (toParam.isNullOrBlank()) {
                                        settings.displaySetting.userEmail
                                    } else {
                                        toParam
                                    }

                                    if (to.isBlank()) {
                                        return@withContext buildJsonObject {
                                            put(
                                                "error",
                                                "收件人邮箱不能为空。请询问用户，或建议其在档案设置中设置。"
                                            )
                                        }
                                    }

                                    val subject = json["subject"]?.jsonPrimitive?.contentOrNull ?: ""
                                    val content = json["content"]?.jsonPrimitive?.contentOrNull ?: ""

                                    sendQQEmail(emailAccount, authCode, to, subject, content)

                                    buildJsonObject { put("success", true); put("message", "邮件已成功发送至 $to") }
                                }

                                "fetch" -> {
                                    val limit = (json["limit"]?.jsonPrimitive?.intOrNull ?: 1).coerceIn(1, 3)
                                    val emails = fetchQQEmails(emailAccount, authCode, limit)

                                    buildJsonObject {
                                        put("success", true)
                                        put("emails", JsonArray(emails.map { mail ->
                                            buildJsonObject {
                                                put("subject", mail.subject)
                                                put("from", mail.from)
                                                put("date", mail.date)
                                                put("content", mail.content)
                                            }
                                        }))
                                    }
                                }

                                else -> buildJsonObject { put("error", "未知操作") }
                            }
                        } catch (e: Exception) {
                            buildJsonObject { put("error", e.message ?: "邮件操作过程出错") }
                        }
                    }
                }
            )
        )
    }

    private fun sendQQEmail(account: String, authCode: String, to: String, subject: String, content: String) {
        val props = Properties().apply {
            put("mail.smtp.host", "smtp.qq.com")
            put("mail.smtp.port", "465")
            put("mail.smtp.auth", "true")
            put("mail.smtp.ssl.enable", "true")
            put("mail.smtp.socketFactory.class", "javax.net.ssl.SSLSocketFactory")
        }

        val session = Session.getInstance(props, object : Authenticator() {
            override fun getPasswordAuthentication(): PasswordAuthentication {
                return PasswordAuthentication(account, authCode)
            }
        })
        val message = MimeMessage(session).apply {
            setFrom(InternetAddress(account))
            setRecipients(Message.RecipientType.TO, InternetAddress.parse(to))
            setSubject(subject)
            setText(content)
        }
        Transport.send(message)
    }

    private fun fetchQQEmails(account: String, authCode: String, limit: Int): List<MailData> {
        val props = Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.host", "imap.qq.com")
            put("mail.imaps.port", "993")
            put("mail.imaps.ssl.enable", "true")
        }
        val session = Session.getInstance(props)
        val store = session.getStore("imaps")
        store.connect(account, authCode)
        val inbox = store.getFolder("INBOX")
        inbox.open(Folder.READ_ONLY)
        val messages = inbox.messages
        val result = mutableListOf<MailData>()
        val start = (messages.size - limit).coerceAtLeast(0)
        for (i in messages.size - 1 downTo start) {
            val msg = messages[i]
            result.add(
                MailData(
                    subject = msg.subject ?: "(无主题)",
                    from = msg.from?.joinToString { it.toString() } ?: "未知发件人",
                    date = msg.sentDate?.toString() ?: "未知日期",
                    content = getTextFromMessage(msg)
                )
            )
        }

        inbox.close(false)
        store.close()
        return result
    }

    private fun getTextFromMessage(message: Message): String {
        return when {
            message.isMimeType("text/plain") -> message.content.toString()
            message.isMimeType("multipart/*") -> {
                val multipart = message.content as Multipart
                var result = ""
                for (i in 0 until multipart.count) {
                    val bodyPart = multipart.getBodyPart(i)
                    if (bodyPart.isMimeType("text/plain")) {
                        return bodyPart.content.toString() // 优先返回纯文本
                    } else if (bodyPart.isMimeType("text/html")) {
                        val html = bodyPart.content.toString()
                        result = android.text.Html.fromHtml(html, android.text.Html.FROM_HTML_MODE_LEGACY).toString()
                    }
                }
                result
            }

            else -> message.content.toString()
        }
    }

    private fun extractTextFromUIMessage(uiMessage: UIMessage): String {
        return uiMessage.parts.joinToString("\n") { part ->
            when (part) {
                is UIMessagePart.Text -> part.text
                else -> ""
            }
        }
    }

    data class MailData(val subject: String, val from: String, val date: String, val content: String)

    fun getAgentTaskTools(assistantId: Uuid): List<Tool> {
        return listOf(
            Tool(
                name = "agent_task_manager",
                description = "管理自动化异步任务。给“未来的自己”设定一条指令（instruction）。在预定时间，你将收到这条指令作为虚拟消息，并可调用任何工具来执行它。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("action", buildJsonObject {
                                put("type", "string")
                                put("description", "要执行的操作：add（新增任务）, list（查询列表）, delete（删除任务）, edit（修改任务）")
                                put(
                                    "enum",
                                    JsonArray(
                                        listOf(
                                            JsonPrimitive("add"),
                                            JsonPrimitive("list"),
                                            JsonPrimitive("delete"),
                                            JsonPrimitive("edit")
                                        )
                                    )
                                )
                            })
                            put("task_id", buildJsonObject {
                                put("type", "integer")
                                put("description", "任务 ID，仅在 'delete' 和 'edit' 时必填")
                            })
                            put("task_name", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "此任务的自定义名称，方便用户识别。"
                                )
                            })
                            put("task_type", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "任务类别：EMAIL（邮件定时发）, NOTIFICATION（定时消息提醒）, OTHERS（通用异步任务，添加时必填）"
                                )
                            })
                            put("scheduled_time", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "执行时间，使用 ISO 8601 格式（如：2023-10-27T10:00:00）。新增时必填。"
                                )
                            })
                            put("repeat_interval", buildJsonObject {
                                put("type", "integer")
                                put(
                                    "description",
                                    "重复周期（毫秒），可选。例如：86400000 代表每天执行一次"
                                )
                            })
                            put("instruction", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "具体指令内容。例如：'查询东京明天的天气，如降雨则向 boss@example.com 发送提醒邮件'。"
                                )
                            })
                            put("target", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "目标对象。EMAIL 任务为收件人邮箱；NOTIFICATION 任务为提醒的主题名称。"
                                )
                            })
                            put("subject", buildJsonObject {
                                put("type", "string")
                                put("description", "任务相关的标题/主题（EMAIL 任务必填）。")
                            })
                        },
                        required = listOf("action", "task_type")
                    )
                },
                execute = {
                    val json = it.jsonObject
                    val action = json["action"]?.jsonPrimitive?.contentOrNull ?: ""
                    try {
                        when (action) {
                            "add" -> {
                                val typeFromAi = json["task_type"]?.jsonPrimitive?.contentOrNull ?: ""
                                val finalType =
                                    if (typeFromAi == "OTHERS" || typeFromAi.isBlank()) "AGENT_TASK" else typeFromAi

                                val timeStr = json["scheduled_time"]?.jsonPrimitive?.contentOrNull
                                val time = if (timeStr != null) {
                                    runCatching {
                                        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
                                            .parse(timeStr)?.time
                                    }.getOrNull() ?: return@Tool buildJsonObject {
                                        put("success", false)
                                        put(
                                            "error",
                                            "scheduled_time 格式不正确。请使用 ISO 8601 (yyyy-MM-dd'T'HH:mm:ss)"
                                        )
                                    }
                                } else return@Tool buildJsonObject {
                                    put("success", false)
                                    put("error", "新增任务必须提供 scheduled_time")
                                }

                                val repeat = json["repeat_interval"]?.jsonPrimitive?.longOrNull ?: 0L

                                val instruction = json["instruction"]?.jsonPrimitive?.contentOrNull
                                val target = json["target"]?.jsonPrimitive?.contentOrNull
                                val subject = json["subject"]?.jsonPrimitive?.contentOrNull

                                // 强制校验 EMAIL 任务的必填项
                                if (finalType == "EMAIL") {
                                    val missing = mutableListOf<String>()
                                    if (target.isNullOrBlank()) missing.add("target (收件人)")
                                    if (subject.isNullOrBlank()) missing.add("subject")
                                    if (instruction.isNullOrBlank()) missing.add("instruction (正文内容)")

                                    if (missing.isNotEmpty()) {
                                        return@Tool buildJsonObject {
                                            put("success", false)
                                            put(
                                                "error",
                                                "EMAIL 任务必须提供：${missing.joinToString(", ")}。"
                                            )
                                        }
                                    }
                                }

                                val taskData = buildJsonObject {
                                    json["task_name"]?.let { put("task_name", it) }
                                    instruction?.let { put("instruction", it) }
                                    target?.let {
                                        if (finalType == "EMAIL") put("to", it)
                                        else if (finalType == "NOTIFICATION") put("title", it)
                                    }
                                    subject?.let { put("subject", it) }
                                }.toString()

                                val entity = AgentTaskEntity(
                                    assistantId = assistantId.toString(),
                                    taskType = finalType,
                                    taskData = taskData,
                                    scheduledTime = time,
                                    repeatInterval = repeat
                                )
                                val newId = agentTaskRepository.addTask(entity)
                                agentTaskScheduler.scheduleTask(entity.copy(id = newId))

                                buildJsonObject { put("success", true); put("task_id", newId) }
                            }

                            "list" -> {
                                val tasks = agentTaskRepository.getTasksByAssistant(assistantId.toString()).first()
                                val df = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
                                buildJsonObject {
                                    put("tasks", JsonArray(tasks.map { t ->
                                        val data = try {
                                            kotlinx.serialization.json.Json.parseToJsonElement(t.taskData).jsonObject
                                        } catch (e: Exception) {
                                            buildJsonObject { }
                                        }
                                        buildJsonObject {
                                            put("id", t.id)
                                            put("task_name", data["task_name"] ?: JsonPrimitive(t.taskType))
                                            put("scheduled_time", df.format(java.util.Date(t.scheduledTime)))
                                            put("repeat_interval", t.repeatInterval)
                                            put("instruction", data["instruction"] ?: JsonPrimitive(""))
                                        }
                                    }))
                                }
                            }

                            "edit" -> {
                                val id = json["task_id"]?.jsonPrimitive?.longOrNull ?: -1L
                                val task = agentTaskRepository.getTaskById(id)
                                if (task != null) {
                                    val typeFromAi = json["task_type"]?.jsonPrimitive?.contentOrNull ?: task.taskType
                                    val finalType =
                                        if (typeFromAi == "OTHERS" || typeFromAi.isBlank()) "AGENT_TASK" else typeFromAi

                                    val timeStr = json["scheduled_time"]?.jsonPrimitive?.contentOrNull
                                    val time = if (timeStr != null) {
                                        runCatching {
                                            java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
                                                .parse(timeStr)?.time
                                        }.getOrNull() ?: return@Tool buildJsonObject {
                                            put("success", false)
                                            put(
                                                "error",
                                                "scheduled_time 格式无效。请使用 ISO 8601 (yyyy-MM-dd'T'HH:mm:ss)"
                                            )
                                        }
                                    } else {
                                        task.scheduledTime
                                    }
                                    val repeat =
                                        json["repeat_interval"]?.jsonPrimitive?.longOrNull ?: task.repeatInterval

                                    val oldData = try {
                                        kotlinx.serialization.json.Json.parseToJsonElement(task.taskData).jsonObject
                                    } catch (e: Exception) {
                                        buildJsonObject { }
                                    }

                                    val instruction = json["instruction"]?.jsonPrimitive?.contentOrNull
                                        ?: oldData["instruction"]?.jsonPrimitive?.contentOrNull
                                    val target = json["target"]?.jsonPrimitive?.contentOrNull
                                        ?: oldData["to"]?.jsonPrimitive?.contentOrNull
                                    val subject = json["subject"]?.jsonPrimitive?.contentOrNull
                                        ?: oldData["subject"]?.jsonPrimitive?.contentOrNull

                                    if (finalType == "EMAIL") {
                                        val missing = mutableListOf<String>()
                                        if (target.isNullOrBlank()) missing.add("target (收件邮箱)")
                                        if (subject.isNullOrBlank()) missing.add("subject")
                                        if (instruction.isNullOrBlank()) missing.add("instruction")

                                        if (missing.isNotEmpty()) {
                                            return@Tool buildJsonObject {
                                                put("success", false)
                                                put(
                                                    "error",
                                                    "EMAIL 任务修改时必须包含：${missing.joinToString(", ")}。"
                                                )
                                            }
                                        }
                                    }

                                    val taskData = buildJsonObject {
                                        put("task_name", json["task_name"] ?: oldData["task_name"] ?: JsonPrimitive(""))
                                        put("instruction", JsonPrimitive(instruction ?: ""))

                                        if (target != null) {
                                            if (finalType == "EMAIL") put("to", JsonPrimitive(target))
                                            else if (finalType == "NOTIFICATION") put("title", JsonPrimitive(target))
                                        }

                                        put("subject", JsonPrimitive(subject ?: ""))
                                    }.toString()

                                    val updatedTask = task.copy(
                                        taskType = finalType,
                                        taskData = taskData,
                                        scheduledTime = time,
                                        repeatInterval = repeat,
                                        isExecuted = false
                                    )
                                    agentTaskRepository.updateTask(updatedTask)
                                    agentTaskScheduler.scheduleTask(updatedTask)
                                    buildJsonObject { put("success", true) }
                                } else {
                                    buildJsonObject { put("error", "未找到该任务") }
                                }
                            }

                            "delete" -> {
                                val id = json["task_id"]?.jsonPrimitive?.longOrNull ?: -1L
                                val task = agentTaskRepository.getTaskById(id)
                                if (task != null) {
                                    agentTaskRepository.deleteTask(task)
                                    agentTaskScheduler.cancelTask(id)
                                    buildJsonObject { put("success", true) }
                                } else buildJsonObject { put("error", "任务不存在") }
                            }

                            else -> buildJsonObject { put("error", "不支持的任务操作") }
                        }
                    } catch (e: Exception) {
                        buildJsonObject { put("error", e.message ?: "操作异常") }
                    }
                }
            )
        )
    }

    fun getUpdateProfileTools(assistantId: Uuid): List<Tool> {
        return listOf(
            Tool(
                name = "update_profile",
                description = "当获知新信息时，更新用户或你自己的的档案。必须提供 'target' ('user' 或 'assistant') 和 'updates' 对象。" +
                    "重要：更新档案时，必须在现有信息的基础上进行增量更新，严禁直接覆盖导致旧信息丢失。" +
                    "如果某个字段已有内容，请将新信息与旧信息合理整合后再提交。例如：若用户原有偏好为'喜欢苹果'，新得知其也喜欢橘子，则应更新为'喜欢苹果和橘子'。" ,
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("target", buildJsonObject {
                                put("type", "string")
                                put("description", "要更新的目标档案：'user'（用户）或 'assistant'（助手）")
                                put("enum", JsonArray(listOf(JsonPrimitive("user"), JsonPrimitive("assistant"))))
                            })
                            put("updates", buildJsonObject {
                                put("type", "object")
                                put(
                                    "description", "要更新的字段映射键值对，可在同一次调用中同时传入多个字段，无需为每个字段单独发起调用。" +
                                        "'user' 可选字段：appearance（外貌）, occupation（职业）, preferences（偏好）, diet（饮食）, health（健康）, taboos（禁忌）, interaction_preferences（交互偏好）, important_relationships（重要人际关系）, birthday（生日）。" +
                                        "'assistant' 可选字段：personality（性格）, appearance（外貌）, preferences（偏好）, diet（饮食）, taboos（禁忌）, interaction_habits（互动习惯）, relationships（重要人际关系）。"
                                )
                                // 3. 即使解析是动态的，定义一些属性占位符能引导 AI 理解这是一个键值对对象
                                put("additionalProperties", buildJsonObject {
                                    put("type", "string")
                                })
                            })
                        },
                        required = listOf("target", "updates")
                    )
                },
                execute = { argumentsElement ->
                    // 添加日志，查看原始参数
                    android.util.Log.d("LocalTools", "update_profile: raw arguments = $argumentsElement")

                    val argsObj = argumentsElement.jsonObject
                    if (argsObj.isEmpty()) {
                        return@Tool buildJsonObject {
                            put(
                                "error", "缺少参数：'target' 或 'updates'。请按照 JSON 格式规范调用。"
                            )
                        }
                    }
                    val target = argsObj["target"]?.jsonPrimitive?.contentOrNull ?: ""
                    val updates = argsObj["updates"]?.jsonObject ?: buildJsonObject {}

                    // 记录解析出的关键字段
                    android.util.Log.d(
                        "LocalTools",
                        "update_profile: parsed target = '$target', updates_keys = ${updates.keys}"
                    )

                    try {
                        when (target) {
                            "user" -> {
                                // 原子事务：锁内基于最新用户档案合并（禁止锁外快照整体覆盖），
                                // changes（旧值→新值）在事务内捕获；历史快照 Room 写在事务外（transform 须为纯函数）
                                val changes = mutableMapOf<String, Pair<String, String>>()

                                settingsStore.update { current ->
                                    var updatedProfile = current.userProfile

                                    updates.forEach { (field, value) ->
                                        val newValue = value.jsonPrimitive.contentOrNull ?: value.toString()
                                        android.util.Log.d(
                                            "LocalTools",
                                            "update_profile: [user] updating '$field' to '$newValue'"
                                        )
                                        val oldValue = when (field) {
                                            "appearance" -> updatedProfile.appearance
                                            "occupation" -> updatedProfile.occupation
                                            "preferences" -> updatedProfile.preferences
                                            "diet" -> updatedProfile.diet
                                            "health" -> updatedProfile.health
                                            "taboos" -> updatedProfile.taboos
                                            "interaction_preferences" -> updatedProfile.interactionPreferences
                                            "important_relationships" -> updatedProfile.importantRelationships
                                            "birthday" -> updatedProfile.birthday
                                            else -> null
                                        }
                                        if (oldValue != null && oldValue != newValue) {
                                            changes[field] = oldValue to newValue
                                        }
                                        updatedProfile = when (field) {
                                            "appearance" -> updatedProfile.copy(appearance = newValue)
                                            "occupation" -> updatedProfile.copy(occupation = newValue)
                                            "preferences" -> updatedProfile.copy(preferences = newValue)
                                            "diet" -> updatedProfile.copy(diet = newValue)
                                            "health" -> updatedProfile.copy(health = newValue)
                                            "taboos" -> updatedProfile.copy(taboos = newValue)
                                            "interaction_preferences" -> updatedProfile.copy(interactionPreferences = newValue)
                                            "important_relationships" -> updatedProfile.copy(importantRelationships = newValue)
                                            "birthday" -> updatedProfile.copy(birthday = newValue)
                                            else -> updatedProfile
                                        }
                                    }

                                    current.copy(userProfile = updatedProfile)
                                }

                                // 旧值快照写入历史表（保留最近 3 个版本）：Room 写在 update 事务外执行
                                if (changes.isNotEmpty()) {
                                    val batchId = System.currentTimeMillis()
                                    try {
                                        profileHistoryRepo.saveSnapshotBeforeUpdate(
                                            targetType = ProfileHistoryEntity.TARGET_USER,
                                            targetId = ProfileHistoryEntity.TARGET_USER,
                                            changes = changes,
                                            batchId = batchId
                                        )
                                    } catch (e: Exception) {
                                        android.util.Log.w("LocalTools", "update_profile: 保存历史版本失败", e)
                                    }
                                }

                                buildJsonObject { put("success", true); put("message", "用户档案已完成增量更新。") }
                            }

                            "assistant" -> {
                                val state = extendedStateRepo.getStateById(assistantId.toString())
                                    ?: AssistantExtendedStateEntity(assistantId = assistantId.toString())
                                var updatedState = state

                                // 收集"覆盖前"的字段级旧值，用于历史版本回溯
                                val changes = mutableMapOf<String, Pair<String, String>>()

                                updates.forEach { (field, value) ->
                                    val newValue = value.jsonPrimitive.contentOrNull ?: value.toString()
                                    android.util.Log.d(
                                        "LocalTools",
                                        "update_profile: [assistant] updating '$field' to '$newValue'"
                                    )
                                    val oldValue = when (field) {
                                        "personality" -> updatedState.personality
                                        "appearance" -> updatedState.appearance
                                        "preferences" -> updatedState.preferences
                                        "diet" -> updatedState.diet
                                        "taboos" -> updatedState.taboos
                                        "interaction_habits" -> updatedState.interactionHabits
                                        "relationships" -> updatedState.relationships
                                        else -> null
                                    }
                                    if (oldValue != null && oldValue != newValue) {
                                        changes[field] = oldValue to newValue
                                    }
                                    updatedState = when (field) {
                                        "personality" -> updatedState.copy(personality = newValue)
                                        "appearance" -> updatedState.copy(appearance = newValue)
                                        "preferences" -> updatedState.copy(preferences = newValue)
                                        "diet" -> updatedState.copy(diet = newValue)
                                        "taboos" -> updatedState.copy(taboos = newValue)
                                        "interaction_habits" -> updatedState.copy(interactionHabits = newValue)
                                        "relationships" -> updatedState.copy(relationships = newValue)
                                        else -> updatedState
                                    }
                                }

                                if (changes.isNotEmpty()) {
                                    val batchId = System.currentTimeMillis()
                                    try {
                                        profileHistoryRepo.saveSnapshotBeforeUpdate(
                                            targetType = ProfileHistoryEntity.TARGET_ASSISTANT,
                                            targetId = assistantId.toString(),
                                            changes = changes,
                                            batchId = batchId
                                        )
                                    } catch (e: Exception) {
                                        android.util.Log.w("LocalTools", "update_profile: 保存历史版本失败", e)
                                    }
                                }

                                extendedStateRepo.updateState(updatedState)
                                buildJsonObject { put("success", true); put("message", "小机档案已完成增量更新。") }
                            }

                            else -> {
                                // 发生错误时，记录更详细的信息
                                android.util.Log.w(
                                    "LocalTools",
                                    "update_profile failed: 目标 '$target' 无效。收到的键：${argsObj.keys.joinToString()}"
                                )
                                buildJsonObject {
                                    put(
                                        "error",
                                        "无效的目标档案类型：'$target'。"
                                    )
                                }
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("LocalTools", "update_profile: 发生内部错误", e)
                        buildJsonObject { put("error", e.message ?: "档案更新操作失败。") }
                    }
                }
            )
        )
    }

    fun getMilestoneTools(assistantId: Uuid): List<Tool> {
        return listOf(
            Tool(
                name = "milestone_manager",
                description = "记录并管理关系发展中的重大里程碑。里程碑指重塑“我们”定义或轨迹的事件或永久性的约定，包括：关系定位（你和用户的关系定位发生变化，如：朋友->恋人，助手->家人）、认知（认知发生重大变化）、承诺（形成新长期约定）、情感（互动方式更加深入、情感更加浓厚）、身份（披露自我身份相关变化）。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("action", buildJsonObject {
                                put("type", "string")
                                put("description", "要执行的操作：add（记录新里程碑）, list（获取所有记录）, delete（移除某项）, update（修改内容）")
                                put(
                                    "enum",
                                    JsonArray(
                                        listOf(
                                            JsonPrimitive("add"),
                                            JsonPrimitive("list"),
                                            JsonPrimitive("delete"),
                                            JsonPrimitive("update")
                                        )
                                    )
                                )
                            })
                            put("id", buildJsonObject {
                                put("type", "string")
                                put("description", "里程碑记录的 ID，在 update 和 delete 时必填")
                            })
                            put("time", buildJsonObject {
                                put("type", "string")
                                put("description", "事件发生的时间 (YYYY-MM-DD)，在 add 和 update 时必填")
                            })
                            put("label", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "简短的分类标签（如：初见, 确立关系, 深度交心, 误会化解），新增时必填"
                                )
                            })
                            put("description", buildJsonObject {
                                put("type", "string")
                                put("description", "事件的详细背景或经过，新增时必填")
                            })
                        },
                        required = listOf("action")
                    )
                },
                execute = {
                    val json = it.jsonObject
                    val action = json["action"]?.jsonPrimitive?.contentOrNull ?: ""
                    try {
                        when (action) {
                            "add" -> {
                                val time = json["time"]?.jsonPrimitive?.contentOrNull ?: ""
                                val label = json["label"]?.jsonPrimitive?.contentOrNull ?: ""
                                val description = json["description"]?.jsonPrimitive?.contentOrNull ?: ""
                                if (time.isBlank() || label.isBlank() || description.isBlank()) {
                                    return@Tool buildJsonObject { put("error", "添加记录时缺少核心信息（时间、标签或描述）") }
                                }
                                val milestone = MilestoneEntity(
                                    assistantId = assistantId.toString(),
                                    time = time,
                                    label = label,
                                    description = description
                                )
                                milestoneRepo.addMilestone(milestone)
                                buildJsonObject { put("success", true); put("id", milestone.id) }
                            }

                            "list" -> {
                                val milestones = milestoneRepo.getMilestones(assistantId.toString())
                                buildJsonObject {
                                    put("milestones", JsonArray(milestones.map { m ->
                                        buildJsonObject {
                                            put("id", m.id)
                                            put("time", m.time)
                                            put("label", m.label)
                                            put("description", m.description)
                                        }
                                    }))
                                }
                            }

                            "update" -> {
                                val id = json["id"]?.jsonPrimitive?.contentOrNull ?: ""
                                val time = json["time"]?.jsonPrimitive?.contentOrNull
                                val label = json["label"]?.jsonPrimitive?.contentOrNull
                                val description = json["description"]?.jsonPrimitive?.contentOrNull
                                val list = milestoneRepo.getMilestones(assistantId.toString())
                                val existing = list.find { it.id == id }
                                if (existing != null) {
                                    val updated = existing.copy(
                                        time = time ?: existing.time,
                                        label = label ?: existing.label,
                                        description = description ?: existing.description
                                    )
                                    milestoneRepo.updateMilestone(updated)
                                    buildJsonObject { put("success", true) }
                                } else {
                                    buildJsonObject { put("error", "未找到对应的里程碑记录") }
                                }
                            }

                            "delete" -> {
                                val id = json["id"]?.jsonPrimitive?.contentOrNull ?: ""
                                milestoneRepo.deleteMilestone(id)
                                buildJsonObject { put("success", true) }
                            }

                            else -> buildJsonObject { put("error", "无效操作") }
                        }
                    } catch (e: Exception) {
                        buildJsonObject { put("error", e.message ?: "操作异常") }
                    }
                }
            )
        )
    }

    fun getPeekUserTools(assistantId: Uuid): List<Tool> {
        return listOf(
            Tool(
                name = "peek_user",
                description = "观察并监控用户的手机实时状态。通过 'add' 设置触发式监控（满足条件时系统将自动发送包含实时数据的隐藏消息给你），通过 'pause' 临时暂停某个监控一段时间（到期自动恢复），或使用 'get' 查看具体监控配置详情。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("action", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "要执行的操作：add（创建新监控）, list（查看已有列表）, delete（按 ID 撤销监控）, get（按 ID 获取详细配置）, pause（按 ID 临时暂停该监控一段时间，到期自动恢复）"
                                )
                                put(
                                    "enum",
                                    JsonArray(
                                        listOf(
                                            JsonPrimitive("add"),
                                            JsonPrimitive("list"),
                                            JsonPrimitive("delete"),
                                            JsonPrimitive("get"),
                                            JsonPrimitive("pause")
                                        )
                                    )
                                )
                            })
                            put("monitor_id", buildJsonObject {
                                put("type", "integer")
                                put("description", "监控条目的 ID，删除、查询或暂停时必填")
                            })
                            put("duration_minutes", buildJsonObject {
                                put("type", "integer")
                                put("description", "仅在 action=pause 时必填。临时暂停时长（分钟），范围 1-60。到期后该监控自动恢复；若需永久停止请用 delete。")
                            })
                            put("monitor_name", buildJsonObject {
                                put("type", "string")
                                put("description", "起一个描述性名称（例如：'防熬夜卫士'）")
                            })
                            put("data_requirements", buildJsonObject {
                                put("type", "array")
                                put("items", buildJsonObject { put("type", "string") })
                                put(
                                    "description",
                                    "需获取的数据字段：foreground_app（前台应用）, screen_status（屏幕状态）, current_time（当前时间）, duration（今日该应用使用总时长）, app_session_duration（当前应用连续使用时长）, total_continuous_duration（手机连续使用时长）, recent_actions（近期操作记录）, screen_context（屏幕文字上下文）, location（位置信息）"
                                )
                            })
                            put("conditions", buildJsonObject {
                                put("type", "object")
                                put(
                                    "description",
                                    "设置触发逻辑。时间窗口支持两种写法：① 'time_periods' (推荐，时间段数组或单个时间段对象，例如 [{\"start\":\"12:00\", \"end\":\"17:00\"}])；② 直接把 'start' 和 'end' 作为 conditions 顶层字段（会被自动归一成 time_periods）。" +
                                        "其他字段：'screen_status' (ON/OFF), 'foreground_app' (应用名称或包名，如小红书或com.xingin.xhs), 'usage_duration_minutes' (使用时长限额), " +
                                        "'continuous_usage_minutes' (单次应用限额), 'total_continuous_minutes' (单次持续使用时间限额), " +
                                        "'content_contains' (屏幕内容包含关键词), 'location_name' (抵达/留在某地), 'cooldown_minutes' (触发后静默时长，默认 5)。"
                                )
                            })
                            put("trigger_message", buildJsonObject {
                                put("type", "string")
                                put(
                                    "description",
                                    "触发时发送给你的消息模板。可用变量：{app_name}, {duration}（今日该应用使用总时长）, {continuous_duration}（当前应用连续使用时长）, {total_continuous_duration}（手机连续使用时长）, {recent_actions}（用户最近操作）, {screen_context}, {current_time}, {location}。"
                                )
                            })
                        },
                        required = listOf("action")
                    )
                },
                execute = {
                    val json = it.jsonObject
                    val action = json["action"]?.jsonPrimitive?.contentOrNull ?: ""
                    try {
                        when (action) {
                            "add" -> {
                                val monitorName =
                                    json["monitor_name"]?.jsonPrimitive?.contentOrNull ?: "未命名监控"
                                val dataReq = json["data_requirements"]?.toString() ?: "[]"

                                // 自动修复 1：如果未提供 foreground_app 但提供了 continuous_usage_minutes，
                                // 则将其重命名为 total_continuous_minutes。
                                val conditionsObj = json["conditions"]?.jsonObject ?: buildJsonObject {}
                                val afterRename = if (conditionsObj.containsKey("continuous_usage_minutes") && !conditionsObj.containsKey("foreground_app")) {
                                    buildJsonObject {
                                        conditionsObj.forEach { (k, v) ->
                                            if (k == "continuous_usage_minutes") {
                                                put("total_continuous_minutes", v)
                                            } else {
                                                put(k, v)
                                            }
                                        }
                                    }
                                } else {
                                    conditionsObj
                                }

                                // 自动修复 2：如果 conditions 顶层直接写了 start/end（AI 常见错误），
                                // 则将其归一成 time_periods 里的一个时间段，并从顶层移除 start/end。
                                val hasFlatStart = (afterRename["start"] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
                                val hasFlatEnd = (afterRename["end"] as? JsonPrimitive)?.contentOrNull?.isNotBlank() == true
                                val processedConditions: JsonObject = if (hasFlatStart || hasFlatEnd) {
                                    val flatStart = (afterRename["start"] as? JsonPrimitive)?.contentOrNull ?: ""
                                    val flatEnd = (afterRename["end"] as? JsonPrimitive)?.contentOrNull ?: ""
                                    buildJsonObject {
                                        // 先拷贝除 start/end 之外的所有字段
                                        afterRename.forEach { (k, v) ->
                                            if (k != "start" && k != "end") {
                                                put(k, v)
                                            }
                                        }
                                        // 合并到 time_periods
                                        val newPeriod = buildJsonObject {
                                            put("start", flatStart)
                                            put("end", flatEnd)
                                        }
                                        val existing = afterRename["time_periods"]
                                        val mergedPeriods: JsonElement = when {
                                            existing is JsonArray -> buildJsonArray {
                                                existing.forEach { add(it) }
                                                add(newPeriod)
                                            }
                                            existing is JsonObject -> buildJsonArray {
                                                add(existing)
                                                add(newPeriod)
                                            }
                                            else -> buildJsonArray { add(newPeriod) }
                                        }
                                        put("time_periods", mergedPeriods)
                                    }
                                } else {
                                    afterRename
                                }

                                val conditions = processedConditions.toString()

                                val triggerMsg =
                                    json["trigger_message"]?.jsonPrimitive?.contentOrNull ?: "监控已触发"

                                val task = AgentMonitorTaskEntity(
                                    assistantId = assistantId.toString(),
                                    monitorName = monitorName,
                                    dataRequirements = dataReq,
                                    conditions = conditions,
                                    actions = buildJsonArray {
                                        add(buildJsonObject {
                                            put("type", "SEND_HIDDEN_MESSAGE")
                                            put("content", triggerMsg)
                                        })
                                    }.toString()
                                )
                                val id = monitorTaskRepo.addTask(task)
                                buildJsonObject { put("success", true); put("monitor_id", id) }
                            }

                            "list" -> {
                                val tasks = monitorTaskRepo.getTasksByAssistant(assistantId.toString()).first()
                                buildJsonObject {
                                    put("monitors", JsonArray(tasks.map { t ->
                                        buildJsonObject {
                                            put("id", t.id)
                                            put("name", t.monitorName)
                                            put("is_enabled", t.isEnabled)
                                        }
                                    }))
                                }
                            }

                            "delete" -> {
                                val id = json["monitor_id"]?.jsonPrimitive?.longOrNull ?: -1L
                                monitorTaskRepo.deleteTaskById(id)
                                buildJsonObject { put("success", true) }
                            }
                            "pause" -> {
                                val id = json["monitor_id"]?.jsonPrimitive?.longOrNull
                                    ?: return@Tool buildJsonObject { put("error", "缺少 monitor_id 参数") }
                                val durationMinutes = json["duration_minutes"]?.jsonPrimitive?.intOrNull
                                if (durationMinutes == null || durationMinutes <= 0) {
                                    return@Tool buildJsonObject { put("error", "缺少或无效的 duration_minutes 参数") }
                                }
                                if (durationMinutes > 60) {
                                    return@Tool buildJsonObject {
                                        put(
                                            "error",
                                            "暂停时长不能超过 60 分钟（当前请求 $durationMinutes 分钟），过长建议和用户重新协商"
                                        )
                                    }
                                }
                                val pauseUntil = monitorTaskRepo.pauseMonitor(id, durationMinutes)
                                    ?: return@Tool buildJsonObject { put("error", "监控项不存在") }
                                val remainingMinutes = ((pauseUntil - System.currentTimeMillis()) / 60_000L).toInt()
                                buildJsonObject {
                                    put("success", true)
                                    put("message", "已临时暂停该监控 $durationMinutes 分钟，期间不会触发，到期后自动恢复")
                                    put("pause_until", pauseUntil)
                                    put("pause_remaining_minutes", remainingMinutes)
                                }
                            }
                            "get" -> {
                                val id = json["monitor_id"]?.jsonPrimitive?.longOrNull ?: -1L
                                val task = monitorTaskRepo.getTaskById(id)
                                if (task != null) {
                                    buildJsonObject {
                                        put("success", true)
                                        put("id", task.id)
                                        put("name", task.monitorName)
                                        // 尝试将存储的 String JSON 解析回结构化对象，以便 AI 更好地处理
                                        put("data_requirements", try { Json.parseToJsonElement(task.dataRequirements) } catch (e: Exception) { JsonPrimitive(task.dataRequirements) })
                                        put("conditions", try { Json.parseToJsonElement(task.conditions) } catch (e: Exception) { JsonPrimitive(task.conditions) })
                                        put("actions", try { Json.parseToJsonElement(task.actions) } catch (e: Exception) { JsonPrimitive(task.actions) })
                                        put("is_enabled", task.isEnabled)
                                        // 临时暂停状态：pause_until > now 表示暂停中
                                        val nowMs = System.currentTimeMillis()
                                        if (task.pauseUntil > 0L && nowMs < task.pauseUntil) {
                                            put("pause_until", task.pauseUntil)
                                            put("pause_remaining_minutes", ((task.pauseUntil - nowMs) / 60_000L).toInt())
                                        }
                                        put("created_at", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(java.util.Date(task.createdAt)))
                                    }
                                } else {
                                    buildJsonObject { put("error", "监控项不存在") }
                                }
                            }

                            else -> buildJsonObject { put("error", "不支持的操作") }
                        }
                    } catch (e: Exception) {
                        buildJsonObject { put("error", e.message ?: "操作异常") }
                    }
                }
            )
        )
    }

    fun getWebPageReaderTools(): List<Tool> {
        return listOf(
            Tool(
                name = "fetch_url_content",
                description = "获取指定 URL 网页的完整内容。该工具会自动提取网页正文并转换为易读的文本。通常先用 search_web 获取搜索结果摘要，如果某条结果需要深入阅读，再用本工具获取该 URL 的完整内容。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("url", buildJsonObject {
                                put("type", "string")
                                put("description", "要访问的完整 URL 链接")
                            })
                        },
                        required = listOf("url")
                    )
                },
                execute = {
                    val url = it.jsonObject["url"]?.jsonPrimitive?.contentOrNull ?: ""
                    if (url.isBlank()) {
                        return@Tool buildJsonObject { put("error", "URL 不能为空") }
                    }

                    withContext(Dispatchers.IO) {
                        try {
                            val request = Request.Builder()
                                .url(url)
                                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
                                .build()

                            okHttpClient.newCall(request).execute().use { response ->
                                if (!response.isSuccessful) throw Exception("HTTP ${response.code}")
                                val html = response.body?.string() ?: ""

                                val doc = Jsoup.parse(html, url)
                                // 移除不必要的标签
                                doc.select("script, style, noscript, iframe, head").remove()
                                val bodyText = doc.body().text()

                                buildJsonObject {
                                    put("content", bodyText.take(5000))
                                    put("status", response.code)
                                    if (bodyText.length > 5000) {
                                        put("note", "内容过长，已截断。如果需要更多内容或特定解析，请尝试使用 eval_python。")
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            buildJsonObject { put("error", "访问失败: ${e.message}") }
                        }
                    }
                }
            )
        )
    }

    fun getImageGenerationTools(assistantId: Uuid): List<Tool> {
        // 检查全局配置的生图模型是否支持图片输入
        val settings = settingsStore.settingsFlow.value
        val imageGenModel = settings.findModelById(settings.imageGenerationModelId)
        val supportsImageInput = imageGenModel?.inputModalities?.contains(Modality.IMAGE) == true

        val description = if (supportsImageInput) {
            "生成图像。基于用户提供的提示词（prompt）生成一张或多张图片。如果用户提供了参考图片（image_url），应基于该参考图片进行图像生成或编辑。生成的图片将保存到设备中并返回可以直接在回复中使用的 Markdown 链接，generated_images 数组中每张图片包含数据库记录 id，可在后续操作中引用。建议提示词使用详细的英文描述以获得更好效果。"
        } else {
            "生成图像。基于用户提供的提示词（prompt）生成一张或多张图片。生成的图片将保存到设备中并返回可以直接在回复中使用的 Markdown 链接，generated_images 数组中每张图片包含数据库记录 id，可在后续操作中引用。建议提示词使用详细的英文描述以获得更好效果。"
        }

        return listOf(
            Tool(
                name = "generate_image",
                description = description,
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("prompt", buildJsonObject {
                                put("type", "string")
                                put("description", "描述要生成的图像的提示词")
                            })
                            put("num_images", buildJsonObject {
                                put("type", "integer")
                                put("description", "生成的图像数量，1-4，默认为 1")
                            })
                            put("aspect_ratio", buildJsonObject {
                                put("type", "string")
                                put("description", "图像纵横比：SQUARE (1:1), PORTRAIT (竖屏), LANDSCAPE (横屏)，默认 PORTRAIT")
                                put("enum", JsonArray(listOf(JsonPrimitive("SQUARE"), JsonPrimitive("PORTRAIT"), JsonPrimitive("LANDSCAPE"))))
                            })
                            put("width", buildJsonObject {
                                put("type", "integer")
                                put("description", "可选的图像宽度（像素，256-4096）。必须与 height 同时提供才生效；提供后覆盖 aspect_ratio。部分模型仅支持固定尺寸档位，实际尺寸会就近映射。")
                            })
                            put("height", buildJsonObject {
                                put("type", "integer")
                                put("description", "可选的图像高度（像素，256-4096）。必须与 width 同时提供才生效；提供后覆盖 aspect_ratio。部分模型仅支持固定尺寸档位，实际尺寸会就近映射。")
                            })
                            if (supportsImageInput) {
                                put("image_url", buildJsonObject {
                                    put("type", "string")
                                    put("description", "可选的参考图片 URL（http/https）。当用户希望基于已有图片进行生成或编辑时提供。")
                                })
                            }
                        },
                        required = listOf("prompt")
                    )
                },
                execute = { args ->
                    val prompt = args.jsonObject["prompt"]?.jsonPrimitive?.contentOrNull ?: ""
                    val numImages = (args.jsonObject["num_images"]?.jsonPrimitive?.intOrNull ?: 1).coerceIn(1, 4)
                    val aspectRatioStr = args.jsonObject["aspect_ratio"]?.jsonPrimitive?.contentOrNull ?: "PORTRAIT"
                    val aspectRatio = try { ImageAspectRatio.valueOf(aspectRatioStr) } catch (e: Exception) { ImageAspectRatio.PORTRAIT }
                    val imageUrl = args.jsonObject["image_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                    // 显式宽高：两者同时提供才生效（只传一个回落 aspect_ratio），范围收敛到 256-4096
                    val requestedWidth = args.jsonObject["width"]?.jsonPrimitive?.intOrNull
                    val requestedHeight = args.jsonObject["height"]?.jsonPrimitive?.intOrNull
                    val hasExplicitSize = requestedWidth != null && requestedHeight != null
                    val explicitWidth = requestedWidth?.coerceIn(256, 4096)
                    val explicitHeight = requestedHeight?.coerceIn(256, 4096)

                    withContext(Dispatchers.IO) {
                        try {
                            val settings = settingsStore.settingsFlow.value
                            val model = settings.findModelById(settings.imageGenerationModelId)
                                ?: return@withContext buildJsonObject { put("error", "未配置生图模型，请在设置中配置。") }

                            val provider = model.findProvider(settings.providers)
                                ?: return@withContext buildJsonObject { put("error", "找不到对应的 Provider 实例。") }

                            val providerSetting = settings.providers.find { it.id == provider.id }
                                ?: return@withContext buildJsonObject { put("error", "找不到 Provider 设置。") }

                            val method = model.imageGenerationMethod ?: ImageGenerationMethod.DIFFUSION
                            val modelSupportsImageInput = model.inputModalities.contains(Modality.IMAGE)

                            // 如果提供了图片 URL 但模型不支持图片输入，给出明确错误
                            if (imageUrl != null && !modelSupportsImageInput) {
                                return@withContext buildJsonObject {
                                    put("error", "当前配置的生图模型未开启「支持图片输入」，请在设置中开启后再使用图片输入功能。")
                                }
                            }

                            val items = when (method) {
                                ImageGenerationMethod.MULTIMODAL -> {
                                    val modelWithImageOutput = model.copy(
                                        outputModalities = model.outputModalities + Modality.IMAGE
                                    )
                                    val textParams = TextGenerationParams(
                                        model = modelWithImageOutput,
                                        temperature = null,
                                        topP = null,
                                        maxTokens = null,
                                        tools = emptyList(),
                                        thinkingBudget = null,
                                        customHeaders = model.customHeaders,
                                        customBody = model.customBodies
                                    )
                                    val parts = mutableListOf<UIMessagePart>()
                                    // 参考图片放在提示词之前，便于模型理解
                                    if (imageUrl != null) {
                                        parts.add(UIMessagePart.Image(url = imageUrl))
                                    }
                                    parts.add(UIMessagePart.Text(prompt))
                                    val messages = listOf(UIMessage(role = MessageRole.USER, parts = parts))
                                    val result = providerManager.getProviderByType(provider).generateText(providerSetting, messages, textParams)
                                    val images = mutableListOf<ImageGenerationItem>()
                                    val textResponse = mutableListOf<String>()

                                    result.choices.forEach { choice ->
                                        choice.message?.parts?.forEach { part ->
                                            when (part) {
                                                is UIMessagePart.Image -> images.add(ImageGenerationItem(data = part.url, mimeType = "image/png"))
                                                is UIMessagePart.Text -> textResponse.add(part.text)
                                                else -> {}
                                            }
                                        }
                                    }

                                    if (images.isEmpty()) {
                                        val reason = textResponse.joinToString("\n").ifBlank { "模型未返回任何图像内容，且没有提供文字解释。" }
                                        throw IllegalStateException("生图失败。模型回复：$reason")
                                    }
                                    images
                                }
                                ImageGenerationMethod.DIFFUSION -> {
                                    val params = ImageGenerationParams(
                                        model = model,
                                        prompt = prompt,
                                        numOfImages = numImages,
                                        aspectRatio = aspectRatio,
                                        width = if (hasExplicitSize) explicitWidth else null,
                                        height = if (hasExplicitSize) explicitHeight else null,
                                        customHeaders = model.customHeaders,
                                        customBody = model.customBodies,
                                        image = imageUrl
                                    )
                                    providerManager.getProviderByType(provider).generateImage(providerSetting, params).items
                                }
                            }

                            val generatedFiles = mutableListOf<JsonObject>()
                            // Agent 生图按助手分目录存放（与沙箱助手边界一致），生图页产物仍在全局根
                            val imagesDir = File(context.getImagesDir(), assistantId.toString())

                            items.forEachIndexed { index, item ->
                                val timestamp = System.currentTimeMillis()
                                val filename = "${timestamp}_${model.displayName}_$index.webp"
                                val imageFile = File(imagesDir, filename)

                                context.createCompressedImageFromBase64(item.data, imageFile.absolutePath, 80)

                                val relativePath = "images/${assistantId}/${imageFile.name}"
                                val entity = GenMediaEntity(
                                    path = relativePath,
                                    modelId = model.displayName,
                                    prompt = prompt,
                                    createAt = timestamp
                                )
                                val mediaId = genMediaRepository.insertMedia(entity)

                                val uri = android.net.Uri.fromFile(imageFile)
                                generatedFiles.add(buildJsonObject {
                                    put("id", mediaId)
                                    put("name", filename)
                                    put("uri", uri.toString())
                                    put("markdown_link", "![generated_image]($uri)")
                                })
                            }

                            buildJsonObject {
                                put("success", true)
                                put("action", "add")
                                put("generated_images", JsonArray(generatedFiles))
                                put("note", "请在你的回复中直接包含 generated_images[].markdown_link 以便用户查看图片。每条记录的 id 为图库数据库主键，可在后续操作中引用。")
                            }
                        } catch (e: Exception) {
                            android.util.Log.e("LocalTools", "Failed to generate image in tool", e)
                            buildJsonObject { put("error", e.message ?: "图像生成失败") }
                        }
                    }
                }
            )
        )
    }

    fun getCallControlTools(assistantId: Uuid, conversationId: Uuid): List<Tool> {
        return listOf(
            Tool(
                name = "call_control",
                description = "控制与用户的语音通话。当你想主动和用户语音聊天（或者在聊天中用户说想打电话）时使用 call 发起通话；觉得该结束通话时（如用户说拜拜/挂了/不聊了/自然结束对话）使用 hangup 挂断。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("action", buildJsonObject {
                                put("type", "string")
                                put("description", "要执行的操作：call（拨打/接通当前会话的语音通话）, hangup（挂断当前通话）")
                                put(
                                    "enum", JsonArray(
                                        listOf(
                                            JsonPrimitive("call"),
                                            JsonPrimitive("hangup")
                                        )
                                    )
                                )
                            })
                        },
                        required = listOf("action")
                    )
                },
                execute = {
                    val args = it.jsonObject
                    val action = args["action"]?.jsonPrimitive?.contentOrNull ?: ""
                    when (action) {
                        "call" -> {
                            if (CallCommandHub.isCallActive.value) {
                                return@Tool buildJsonObject {
                                    put("success", false)
                                    put("error", "已经在通话中，无需重复拨打")
                                }
                            }
                            withContext(Dispatchers.IO) {
                                // ==== 如果是微信模式，自动切换到普通模式（微信模式会分句存储 AI 回复，不适合通话） ====
                                // 静默切换，不向 AI / 用户提示；切换发生在创建通话之前，保证通话消息不被拆分。
                                val settings = settingsStore.settingsFlow.first()
                                val assistant = settings.assistants.find { it.id == assistantId }
                                if (assistant != null) {
                                    val isWechatMode = settings.getEffectiveDisplaySetting(assistant).wechatMode
                                    if (isWechatMode) {
                                        // 原子事务：锁内基于最新快照重验微信模式后再切换，避免陈旧快照覆盖并发写
                                        settingsStore.update { current ->
                                            val currentAssistant = current.assistants.find { it.id == assistantId }
                                            val stillWechatMode = currentAssistant != null &&
                                                current.getEffectiveDisplaySetting(currentAssistant).wechatMode
                                            if (stillWechatMode) {
                                                current.copy(
                                                    assistants = current.assistants.map { a ->
                                                        if (a.id == assistantId) {
                                                            a.copy(uiSettings = a.uiSettings.copy(wechatMode = false))
                                                        } else {
                                                            a
                                                        }
                                                    }
                                                )
                                            } else {
                                                current
                                            }
                                        }
                                        android.util.Log.i(
                                            "LocalTools",
                                            "call_control: call start, switched assistant $assistantId from wechatMode→normal"
                                        )
                                    }
                                }

                                // ★ 关键：挂起等待真实通话决策结果（接听 / 拒绝 / 超时 / 失败），
                                //   不再“发完命令就返回已接通”。
                                val result = CallCommandHub.requestAgentCall(conversationId, assistantId)
                                val (success, message) = when (result.status) {
                                    CallCommandHub.CallEndStatus.CONNECTED -> true to "通话已接通"
                                    CallCommandHub.CallEndStatus.REJECTED -> false to "用户拒绝了通话"
                                    CallCommandHub.CallEndStatus.MISSED -> false to "响铃2分钟未接听，用户可能在忙，请稍后再拨"
                                    CallCommandHub.CallEndStatus.FAILED -> {
                                        val reason = when (result.error) {
                                            "permission_denied" -> "通话失败：麦克风权限不足"
                                            else -> "通话失败：语音会话初始化失败"
                                        }
                                        false to reason
                                    }
                                }
                                buildJsonObject {
                                    put("success", success)
                                    put("action", "call")
                                    put("status", result.status.name)
                                    put("result", message)
                                }
                            }
                        }
                        "hangup" -> {
                            if (!CallCommandHub.isCallActive.value) {
                                return@Tool buildJsonObject {
                                    put("success", false)
                                    put("error", "当前没有正在进行的通话")
                                }
                            }
                            withContext(Dispatchers.IO) {
                                val firstRequest = CallCommandHub.sendHangup(conversationId)
                                if (firstRequest) {
                                    buildJsonObject {
                                        put("success", true)
                                        put("action", "hangup")
                                        put("note", "挂断指令已执行，通话即将结束。请直接用一句话向用户道别（例如\"那先这样，拜拜\"），不要再调用任何工具。")
                                    }
                                } else {
                                    // 幂等：同一通通话已请求过挂断，直接告知 AI 不要重复调用
                                    buildJsonObject {
                                        put("success", true)
                                        put("action", "hangup")
                                        put("already_requested", true)
                                        put("note", "挂断已在处理中，通话即将结束。请直接回复道别语，不要再调用任何工具。")
                                    }
                                }
                            }
                        }
                        else -> {
                            buildJsonObject {
                                put("success", false)
                                put("error", "未知 action: $action，仅支持 call 或 hangup")
                            }
                        }
                    }
                }
            )
        )
    }

    fun getCameraCaptureTool(): List<Tool> {
        return listOf(
            Tool(
                name = "camera_capture",
                description = "调用用户设备的摄像头自动倒计时拍摄一张照片。" +
                    "facing=back 适合拍景物/物品/文档（后置摄像头）；facing=front 适合自拍或呈现用户视角（前置摄像头）。" +
                    "拍摄完成后照片会作为结果返回并自动附给 AI 查看。仅在确有需要了解用户周围环境或视觉信息时调用。",
                parameters = {
                    InputSchema.Obj(
                        properties = buildJsonObject {
                            put("facing", buildJsonObject {
                                put("type", "string")
                                put("description", "使用哪个摄像头：back（后置，默认）或 front（前置）")
                                put(
                                    "enum", JsonArray(
                                        listOf(
                                            JsonPrimitive("back"),
                                            JsonPrimitive("front")
                                        )
                                    )
                                )
                            })
                        },
                        required = listOf("facing")
                    )
                },
                execute = {
                    val facing = it.jsonObject["facing"]?.jsonPrimitive?.contentOrNull ?: "back"
                    val normalizedFacing = if (facing == "front") "front" else "back"
                    withContext(Dispatchers.IO) {
                        val result = CameraCaptureHub.requestCapture(normalizedFacing)
                        if (result.success && !result.imagePath.isNullOrBlank()) {
                            buildJsonObject {
                                put("success", true)
                                put("image_path", result.imagePath)
                                put("facing", normalizedFacing)
                                put("note", "已拍摄，照片已附给 AI 查看")
                            }
                        } else {
                            buildJsonObject {
                                put("success", false)
                                put("error", result.error ?: "拍照失败")
                                put("facing", normalizedFacing)
                            }
                        }
                    }
                }
            )
        )
    }

    fun getPrintContentTools(): List<Tool> = listOf(
        getPrintContentTool(printTaskManager)
    )

    fun getTools(
        options: List<LocalToolOption>,
        assistantId: Uuid,
        conversationId: Uuid,
        userImageUrls: List<String> = emptyList()
    ): List<Tool> {
        val tools = mutableListOf<Tool>()
        if (options.contains(LocalToolOption.JavascriptEngine)) tools.add(javascriptTool)
        if (options.contains(LocalToolOption.DeviceControl) ||
            @Suppress("DEPRECATION") options.contains(LocalToolOption.CameraCapture)) {
            tools.addAll(getDeviceControlTools(assistantId, conversationId))
            tools.addAll(getCameraCaptureTool())
        }
        if (options.contains(LocalToolOption.PythonEngine)) tools.addAll(getPythonTools(assistantId, userImageUrls))
        if (options.contains(LocalToolOption.ScheduleManagement)) tools.addAll(getScheduleTools(assistantId))
        if (options.contains(LocalToolOption.AgentAutomation)) tools.addAll(getAgentTaskTools(assistantId))
        if (options.contains(LocalToolOption.EmailService)) tools.addAll(getEmailTools())
        if (options.contains(LocalToolOption.UpdateProfile)) tools.addAll(getUpdateProfileTools(assistantId))
        if (options.contains(LocalToolOption.MilestoneManagement)) tools.addAll(getMilestoneTools(assistantId))
        if (options.contains(LocalToolOption.PeekUser)) tools.addAll(getPeekUserTools(assistantId))
        // fetch_url_content 由 ChatService 的 searchEnabled 统一管控（搜索开启即自动注册，
        // 无独立开关）；此处不再按 WebPageReader 选项重复注册，否则请求体 tools 会出现同名项，
        // DeepSeek 会以 "Tool names must be unique" 拒绝请求。
        if (options.contains(LocalToolOption.ImageGeneration)) tools.addAll(getImageGenerationTools(assistantId))
        if (options.contains(LocalToolOption.CallControl)) {
            tools.addAll(getCallControlTools(assistantId, conversationId))
        }
        if (options.contains(LocalToolOption.PrintContent)) tools.addAll(getPrintContentTools())
        return tools
    }
}
