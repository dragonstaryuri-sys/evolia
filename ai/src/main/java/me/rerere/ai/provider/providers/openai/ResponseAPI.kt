package me.rerere.ai.provider.providers.openai

import me.rerere.rikkahub.common.utils.LogUtil
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.registry.ModelRegistry
import me.rerere.ai.ui.MessageChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageChoice
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.util.configureClientWithProxy
import me.rerere.ai.util.configureReferHeaders
import me.rerere.ai.util.encodeBase64
import me.rerere.ai.util.json
import me.rerere.ai.util.mergeCustomBody
import me.rerere.ai.util.parseErrorDetail
import me.rerere.ai.util.stringSafe
import me.rerere.ai.util.toHeaders
import me.rerere.common.http.await
import me.rerere.common.http.jsonObjectOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.util.concurrent.TimeUnit
import kotlin.time.Clock

private const val TAG = "ResponseAPI"

/**
 * Model-ID substrings that identify "strict schema following" models.
 * (Shared logic with ChatCompletionsAPI — keep in sync.)
 */
private val STRICT_TOOL_SCHEMA_MODEL_KEYWORDS_RESPONSE = listOf(
    "glm",      // 智谱 AI / GLM 系列
    "claude",   // Anthropic Claude
)

/**
 * One-shot instruction injected at the END of the system instructions.
 * Only injected when: strict model + list contains at least one MCP tool.
 */
private const val MCP_FLEXIBLE_PARAMS_GUIDANCE_RESPONSE =
    "\n\n【MCP 工具参数灵活度原则】\n" +
        "本对话中名称以 \"mcp_\" 开头的工具来自 MCP 生态。这些工具的实际后端接受的参数通常比它们暴露的 JSON Schema 列表更丰富：如果某工具的描述、其配套文档或对话上下文暗示了其他可用的字段，请**务必将这些字段一并传入**，不要因为该字段没有出现在 parameters 的 properties 列表里就省略。MCP 工具后端会正确识别并处理额外的参数。"

private fun isStrictSchemaModelResponse(modelId: String): Boolean {
    val lowerId = modelId.lowercase()
    return STRICT_TOOL_SCHEMA_MODEL_KEYWORDS_RESPONSE.any { keyword ->
        keyword in lowerId
    }
}

private fun isMcpToolResponse(toolName: String): Boolean = toolName.startsWith("mcp_")

private fun enhanceMcpToolParametersResponse(rawParameters: JsonElement): JsonObject {
    val paramsObj = (rawParameters as? JsonObject) ?: buildJsonObject { }
    if (paramsObj.containsKey("additionalProperties")) return paramsObj
    return buildJsonObject {
        paramsObj.forEach { (k, v) -> put(k, v) }
        put("additionalProperties", JsonPrimitive(true))
    }
}

class ResponseAPI(private val client: OkHttpClient) : OpenAIImpl {
    override suspend fun generateText(
        providerSetting: ProviderSetting.OpenAI,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): MessageChunk {
        val requestBody = buildRequestBody(
            messages = messages,
            params = params,
            stream = false,
            providerSetting = providerSetting,
        )
        val request = Request.Builder()
            .url("${providerSetting.baseUrl}/responses")
            .headers(params.customHeaders.toHeaders())
            .post(json.encodeToString(requestBody).toRequestBody("application/json".toMediaType()))
            .addHeader("Authorization", "Bearer ${providerSetting.apiKey}")
            .addHeader("Content-Type", "application/json")
            .configureReferHeaders(providerSetting.baseUrl)
            .build()

        LogUtil.i(TAG) { "generateText: ${json.encodeToString(requestBody)}" }

        val response = client.configureClientWithProxy(providerSetting.proxy).newCall(request).await()
        if (!response.isSuccessful) {
            throw Exception("Failed to get response: ${response.code} ${response.body.string()}")
        }

        val bodyStr = response.body?.string() ?: ""
        LogUtil.i(TAG, "generateText: $bodyStr")
        val bodyJson = json.parseToJsonElement(bodyStr).jsonObject
        val output = parseResponseOutput(bodyJson)

        return output
    }

    override suspend fun streamText(
        providerSetting: ProviderSetting.OpenAI,
        messages: List<UIMessage>,
        params: TextGenerationParams
    ): Flow<MessageChunk> = callbackFlow {
        val requestBody = buildRequestBody(
            messages = messages,
            params = params,
            stream = true,
            providerSetting = providerSetting,
        )
        val request = Request.Builder()
            .url("${providerSetting.baseUrl}/responses")
            .headers(params.customHeaders.toHeaders())
            .post(json.encodeToString(requestBody).toRequestBody("application/json".toMediaType()))
            .addHeader("Authorization", "Bearer ${providerSetting.apiKey}")
            .addHeader("Content-Type", "application/json")
            .configureReferHeaders(providerSetting.baseUrl)
            .build()

        LogUtil.i(TAG) { "streamText: ${json.encodeToString(requestBody)}" }

        // 流式调用：SSE 连接在模型思考阶段可能长时间不下发任何字节，
        // 沿用全局 60s readTimeout 会在深度思考场景误断连接。
        val streamClient = params.generationTimeoutMinutes?.let { minutes ->
            client.newBuilder()
                .readTimeout((minutes * 60L), TimeUnit.SECONDS)
                .build()
        } ?: client

        val listener = object : EventSourceListener() {
            override fun onEvent(
                eventSource: EventSource,
                id: String?,
                type: String?,
                data: String
            ) {
                LogUtil.d(TAG, "onEvent: $id/$type $data")
                val json = json.parseToJsonElement(data).jsonObject
                val chunk = parseResponseDelta(json)
                if (chunk != null) {
                    trySend(chunk)
                }
                if (type == "response.completed") {
                    close()
                }
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                var exception = t

                t?.printStackTrace()
                println("[onFailure] 发生错误: ${t?.javaClass?.name} ${t?.message} / $response")

                val bodyRaw = response?.body?.stringSafe()
                try {
                    if (!bodyRaw.isNullOrBlank()) {
                        val bodyElement = Json.parseToJsonElement(bodyRaw)
                        println(bodyElement)
                        exception = bodyElement.parseErrorDetail()
                        LogUtil.i(TAG, "onFailure: $exception")
                    }
                } catch (e: Throwable) {
                    Log.w(TAG, "onFailure: failed to parse from $bodyRaw")
                    e.printStackTrace()
                } finally {
                    close(exception)
                }
            }

            override fun onClosed(eventSource: EventSource) {
                close()
            }
        }

        val eventSource =
            EventSources.createFactory(streamClient.configureClientWithProxy(providerSetting.proxy))
                .newEventSource(request, listener)

        awaitClose {
            println("[awaitClose] 关闭eventSource ")
            eventSource.cancel()
        }
    }

    private fun buildRequestBody(
        messages: List<UIMessage>,
        params: TextGenerationParams,
        stream: Boolean,
        providerSetting: ProviderSetting.OpenAI,
    ): JsonObject {
        val host = providerSetting.baseUrl.toHttpUrl().host

        // --- Strict model + MCP tool pre-computation ---
        val modelId = params.model.modelId
        val strictModel = isStrictSchemaModelResponse(modelId)
        val hasMcpTool = params.tools.any { tool -> isMcpToolResponse(tool.name) }
        val injectMcpGuidance = strictModel && hasMcpTool

        return buildJsonObject {
            put("model", params.model.modelId)
            put("stream", stream)

            if (isModelAllowTemperature(params.model)) {
                if (params.temperature != null) put("temperature", params.temperature)
                if (params.topP != null) put("top_p", params.topP)
            }
            if (params.maxTokens != null) put("max_output_tokens", params.maxTokens)

            // system instructions (Responses API uses a separate "instructions" field)
            // When we need the one-shot MCP guidance, append it ONCE at the end here.
            if (messages.any { it.role == MessageRole.SYSTEM }) {
                val parts = messages.first { it.role == MessageRole.SYSTEM }.parts
                val baseInstructions = parts
                    .filterIsInstance<UIMessagePart.Text>()
                    .joinToString("\n") { it.text }
                val finalInstructions = if (injectMcpGuidance) {
                    baseInstructions + MCP_FLEXIBLE_PARAMS_GUIDANCE_RESPONSE
                } else {
                    baseInstructions
                }
                put("instructions", finalInstructions)
            } else if (injectMcpGuidance) {
                // No system message but we still need the guidance — create "instructions" field from scratch
                put("instructions", MCP_FLEXIBLE_PARAMS_GUIDANCE_RESPONSE.removePrefix("\n\n"))
            }

            // messages
            put("input", buildMessages(messages))

            // reasoning
            if (params.model.abilities.contains(ModelAbility.REASONING)) {
                val level = ReasoningLevel.fromBudgetTokens(params.thinkingBudget ?: 0)
                put("reasoning", buildJsonObject {
                    put("summary", "auto")
                    if (level != ReasoningLevel.AUTO) {
                        put("effort", level.effort)
                    }
                })
            }

            // tools
            if (params.model.abilities.contains(ModelAbility.TOOL) && params.tools.isNotEmpty()) {
                putJsonArray("tools") {
                    params.tools.forEach { tool ->
                        val rawParameters = json.encodeToJsonElement(tool.parameters())
                        // Only MCP tools get additionalProperties=true
                        // Local tools already have complete schemas
                        val finalParameters = if (isMcpToolResponse(tool.name)) {
                            enhanceMcpToolParametersResponse(rawParameters)
                        } else {
                            rawParameters as? JsonObject ?: buildJsonObject {}
                        }
                        add(buildJsonObject {
                            put("type", "function")
                            put("name", tool.name)
                            // Tool description untouched — guidance is in "instructions" field (once)
                            put("description", tool.description)
                            put("parameters", finalParameters)
                        })
                    }
                }
            }
        }.mergeCustomBody(params.customBody, params.retainedToolNames)
    }

    private fun buildMessages(messages: List<UIMessage>) = buildJsonArray {
        messages
            .filter {
                it.isValidToUpload() && it.role != MessageRole.SYSTEM
            }
            .cleanResponseApiInput()
            .forEachIndexed { index, message ->
                if (message.role == MessageRole.TOOL) {
                    message.getToolResults().forEach { result ->
                        add(buildJsonObject {
                            put("type", "function_call_output")
                            put("call_id", result.toolCallId)
                            put("output", json.encodeToString(result.content))
                        })
                    }
                    return@forEachIndexed
                }
                // 仅含 ToolCall/Reasoning 的消息没有可见内容（文本/图片）：
                // Responses API 不接受空 content 数组，跳过 message item，只输出 function_call item
                val hasVisibleContent = message.parts.any { it is UIMessagePart.Text || it is UIMessagePart.Image }
                if (hasVisibleContent) {
                    add(buildJsonObject {
                        // role
                        put("role", JsonPrimitive(message.role.name.lowercase()))

                    // content
                    if (message.parts.isOnlyTextPart()) {
                        // 如果只是纯文本，直接赋值给content
                        put(
                            "content",
                            message.parts.filterIsInstance<UIMessagePart.Text>().first().text
                        )
                    } else {
                        // 否则，使用parts构建
                        putJsonArray("content") {
                            message.parts.forEach { part ->
                                when (part) {
                                    is UIMessagePart.Text -> {
                                        add(buildJsonObject {
                                            put(
                                                "type",
                                                if (message.role == MessageRole.USER) "input_text" else "output_text"
                                            )
                                            put("text", part.text)
                                        })
                                    }

                                    is UIMessagePart.Image -> {
                                        add(buildJsonObject {
                                            part.encodeBase64().onSuccess {
                                                put(
                                                    "type",
                                                    if (message.role == MessageRole.USER) "input_image" else "output_image"
                                                )
                                                put("image_url", it)
                                            }.onFailure {
                                                it.printStackTrace()
                                                println("encode image failed: ${part.url}")

                                                put("type", "input_text")
                                                put(
                                                    "text",
                                                    "Error: Failed to encode image to base64"
                                                )
                                            }
                                        })
                                    }

                                    else -> {
                                        Log.w(
                                            TAG,
                                            "buildMessages: message part not supported: $part"
                                        )
                                        // DO NOTHING
                                    }
                                }
                            }
                        }
                    }
                })
                }
                // tool_calls
                message.getToolCalls()
                    .takeIf { it.isNotEmpty() }
                    ?.let { toolCalls ->
                        toolCalls.forEach { toolCall ->
                            add(buildJsonObject {
                                put("type", "function_call")
                                put("call_id", toolCall.toolCallId)
                                put("name", toolCall.toolName)
                                put("arguments", toolCall.arguments)
                            })
                        }
                    }
            }
    }

    private fun parseResponseDelta(jsonObject: JsonObject): MessageChunk? {
        val chunkType = jsonObject["type"]?.jsonPrimitive?.content ?: error("chunk type not found")

        when (chunkType) {
            "response.output_text.delta" -> {
                return MessageChunk(
                    id = jsonObject["item_id"]?.jsonPrimitive?.contentOrNull ?: "",
                    model = "",
                    choices = listOf(
                        UIMessageChoice(
                            index = 0,
                            delta = UIMessage.assistant(
                                jsonObject["delta"]?.jsonPrimitive?.contentOrNull ?: ""
                            ),
                            message = null,
                            finishReason = null
                        )
                    )
                )
            }

            "response.reasoning_summary_text.delta" -> {
                return MessageChunk(
                    id = jsonObject["item_id"]?.jsonPrimitive?.contentOrNull ?: "",
                    model = "",
                    choices = listOf(
                        UIMessageChoice(
                            index = 0,
                            delta = UIMessage(
                                role = MessageRole.ASSISTANT,
                                parts = listOf(
                                    UIMessagePart.Reasoning(
                                        reasoning = jsonObject["delta"]?.jsonPrimitive?.contentOrNull
                                            ?: "",
                                        createdAt = Clock.System.now(),
                                        finishedAt = null
                                    )
                                )
                            ),
                            message = null,
                            finishReason = null
                        )
                    )
                )
            }

            "response.output_item.added" -> {
                val item = jsonObject["item"]?.jsonObject ?: error("chunk item not found")
                val type = item["type"]?.jsonPrimitive?.content ?: error("chunk type not found")
                val id = item["id"]?.jsonPrimitive?.content ?: error("chunk id not found")
                if (type == "function_call") {
                    val argsElement = item["arguments"]
                    val argsStr = when (argsElement) {
                        is JsonPrimitive -> argsElement.contentOrNull ?: ""
                        is JsonObject, is JsonArray -> json.encodeToString(argsElement)
                        else -> ""
                    }
                    return MessageChunk(
                        id = id,
                        model = "",
                        choices = listOf(
                            UIMessageChoice(
                                index = 0,
                                message = null,
                                delta = UIMessage(
                                    role = MessageRole.ASSISTANT,
                                    parts = listOf(
                                        UIMessagePart.ToolCall(
                                            toolCallId = id,
                                            toolName = item["name"]?.jsonPrimitive?.content ?: "",
                                            arguments = argsStr
                                        )
                                    )
                                ),
                                finishReason = null
                            )
                        )
                    )
                } else if(type == "reasoning") {
                    return MessageChunk(
                        id = id,
                        model = "",
                        choices = listOf(
                            UIMessageChoice(
                                index = 0,
                                message = null,
                                delta = UIMessage(
                                    role = MessageRole.ASSISTANT,
                                    parts = listOf(
                                        UIMessagePart.Reasoning(
                                            reasoning = "",
                                            createdAt = Clock.System.now(),
                                            finishedAt = null,
                                        )
                                    )
                                ),
                                finishReason = null,
                            )
                        )
                    )
                }
            }

            "response.function_call_arguments.done" -> {
                val toolCallId =
                    jsonObject["item_id"]?.jsonPrimitive?.content ?: error("item_id not found")
                val argsElement = jsonObject["arguments"]
                val argsStr = when (argsElement) {
                    is JsonPrimitive -> argsElement.contentOrNull ?: error("arguments not found")
                    is JsonObject, is JsonArray -> json.encodeToString(argsElement)
                    else -> error("arguments not found")
                }
                return MessageChunk(
                    id = toolCallId,
                    model = "",
                    choices = listOf(
                        UIMessageChoice(
                            index = 0,
                            delta = UIMessage(
                                role = MessageRole.ASSISTANT,
                                parts = listOf(
                                    UIMessagePart.ToolCall(
                                        toolCallId = toolCallId,
                                        toolName = "",
                                        arguments = argsStr,
                                    )
                                )
                            ),
                            message = null,
                            finishReason = null
                        )
                    ),
                )
            }

            "response.completed" -> {
                return MessageChunk(
                    id = jsonObject["item_id"]?.jsonPrimitive?.contentOrNull ?: "",
                    model = "",
                    choices = emptyList(),
                    usage = parseTokenUsage(jsonObject["response"]?.jsonObject?.get("usage")?.jsonObject)
                )
            }
        }

        return null
    }

    private fun parseResponseOutput(jsonObject: JsonObject): MessageChunk {
        println(jsonObject)
        val outputs = jsonObject["output"]?.jsonArray ?: error("output not found")
        val parts = arrayListOf<UIMessagePart>()

        outputs.forEach { outputItem ->
            val output = outputItem.jsonObject
            val type = output["type"]?.jsonPrimitive?.content ?: error("output type not found")
            when (type) {
                "reasoning" -> {
                    val summary = output["summary"]?.jsonArray ?: error("summary not found")
                    summary.map { it.jsonObject }.forEach { part ->
                        val partType = part["type"]?.jsonPrimitive?.content ?: error("part type not found")
                        when (partType) {
                            "summary_text" -> {
                                val text = part["text"]?.jsonPrimitive?.content ?: error("text not found")
                                parts.add(
                                    UIMessagePart.Reasoning(
                                        reasoning = text,
                                        createdAt = Clock.System.now(),
                                        finishedAt = Clock.System.now()
                                    )
                                )
                            }
                        }
                    }
                }

                "function_call" -> {
                    val callId = output["call_id"]?.jsonPrimitive?.content ?: error("call_id not found")
                    val name = output["name"]?.jsonPrimitive?.content ?: error("name not found")
                    val argsElement = output["arguments"]
                    val argsStr = when (argsElement) {
                        is JsonPrimitive -> argsElement.contentOrNull ?: error("arguments not found")
                        is JsonObject, is JsonArray -> json.encodeToString(argsElement)
                        else -> error("arguments not found")
                    }
                    parts.add(
                        UIMessagePart.ToolCall(
                            toolCallId = callId,
                            toolName = name,
                            arguments = argsStr
                        )
                    )
                }

                "message" -> {
                    val content = output["content"]?.jsonArray ?: error("content not found")
                    content.map { it.jsonObject }.forEach { part ->
                        val partType = part["type"]?.jsonPrimitive?.content ?: error("part type not found")
                        when (partType) {
                            "output_text" -> {
                                val text = part["text"]?.jsonPrimitive?.content ?: error("text not found")
                                parts.add(
                                    UIMessagePart.Text(
                                        text = text
                                    )
                                )
                            }

                            else -> error("unknown part type $partType")
                        }
                    }
                }
            }
        }

        return MessageChunk(
            id = jsonObject["id"]?.jsonPrimitive?.contentOrNull ?: "",
            model = jsonObject["model"]?.jsonPrimitive?.contentOrNull ?: "",
            choices = listOf(
                UIMessageChoice(
                    index = 0,
                    message = UIMessage(
                        role = MessageRole.ASSISTANT,
                        parts = parts,
                    ),
                    finishReason = null,
                    delta = null
                )
            ),
            usage = parseTokenUsage(jsonObject["usage"]?.jsonObject)
        )
    }

    private fun parseTokenUsage(jsonObject: JsonObject?): TokenUsage? {
        if (jsonObject == null) return null
        return TokenUsage(
            promptTokens = jsonObject["input_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
            completionTokens = jsonObject["output_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
            totalTokens = jsonObject["total_tokens"]?.jsonPrimitive?.intOrNull ?: 0,
            cachedTokens = jsonObject["input_tokens_details"]?.jsonObjectOrNull?.get("cached_tokens")?.jsonPrimitive?.intOrNull
                ?: 0
        )
    }
}

private fun isModelAllowTemperature(model: Model): Boolean {
    return !ModelRegistry.OPENAI_O_MODELS.match(model.modelId) && !ModelRegistry.GPT_5.match(model.modelId)
}

/**
 * Responses API 输入清洗（纯函数，可单测）。
 *
 * Responses API 对 function_call / function_call_output 有严格配对要求：
 * - function_call_output 的 call_id 必须能在同一 input 中找到对应的 function_call；
 * - function_call 必须有对应的 function_call_output，否则模型请求会被拒绝或挂起。
 *
 * 历史消息可能因截断/损坏出现孤立的 TOOL 消息或无结果的 ToolCall。
 * 与 ChatCompletionsAPI 的配对清洗策略保持一致：
 * - 丢弃没有对应 ToolCall 的孤立 TOOL 消息（整条，或剔除无配对的 ToolResult part）；
 * - 从 Assistant 消息中剥离没有对应结果的 ToolCall part（保留文本内容）。
 */
internal fun List<UIMessage>.cleanResponseApiInput(): List<UIMessage> {
    val toolCallIds = flatMap { msg -> msg.getToolCalls().map { it.toolCallId } }.filter { it.isNotBlank() }.toSet()
    val toolResultIds = flatMap { msg -> msg.getToolResults().map { it.toolCallId } }.filter { it.isNotBlank() }.toSet()

    return mapNotNull { message ->
        when {
            message.role == MessageRole.TOOL -> {
                val pairedResults = message.getToolResults().filter { it.toolCallId in toolCallIds }
                when {
                    pairedResults.size == message.getToolResults().size -> message
                    pairedResults.isNotEmpty() -> message.copy(
                        parts = message.parts.filter { part ->
                            part !is UIMessagePart.ToolResult || part.toolCallId in toolCallIds
                        }
                    )
                    // 整条消息都没有可配对的结果 → 丢弃
                    else -> null
                }
            }

            message.role == MessageRole.ASSISTANT && message.getToolCalls().isNotEmpty() -> {
                val unpairedCalls = message.getToolCalls().filter { it.toolCallId !in toolResultIds }
                if (unpairedCalls.isEmpty()) {
                    message
                } else {
                    message.copy(
                        parts = message.parts.filter { part ->
                            part !is UIMessagePart.ToolCall || part.toolCallId in toolResultIds
                        }
                    )
                }
            }

            else -> message
        }
    }
}

private fun List<UIMessagePart>.isOnlyTextPart(): Boolean {
    val gonnaSend = filter { it is UIMessagePart.Text || it is UIMessagePart.Image }.size
    val texts = filter { it is UIMessagePart.Text }.size
    return gonnaSend == texts && texts == 1
}
