package me.rerere.ai.ui

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.common.http.jsonPrimitiveOrNull
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.Model
import me.rerere.ai.util.json
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * 消息来源标识：用于区分不同来源的 skipContext 消息在上下文中的处理策略。
 * - NORMAL: 普通对话消息（历史消息截断到前 100 字，当前消息完整）
 * - DIARY_COMMENT: 日记评论指令（完整带入，不截断；存储前已剥离 JSON 决策外壳）
 * - AGENT_TASK: 自动化任务触发指令（完整带入，不截断）
 * - CALL: 通话期间真实的用户转写与 Assistant 回复。skipContext=true，UI/搜索/导出隐藏，
 *   但必须在上下文组装与自动总结/记忆链路中按普通对话内容纳入（不截断）。
 * - CALL_STATE: Assistant 的「（我接通了电话）」/「（我挂断了电话）」通话状态标记。
 *   skipContext=true，UI/搜索/导出/通话转写区隐藏，但必须进入后续 AI 上下文（不截断）。
 * - CALL_REQUEST: 用户拨号时向 AI 发出的隐藏接听决策指令（「回复 0 或 1」）。
 *   skipContext=true，UI/搜索/导出隐藏；仅当轮决策可见，后续对话上下文中必须完全剔除，
 *   否则 AI 会因读到旧指令而错误回复 0/1。
 */
@Serializable
enum class MessageSource {
    NORMAL,
    DIARY_COMMENT,
    AGENT_TASK,
    CALL,
    CALL_STATE,
    CALL_REQUEST
}

/**
 * 用户拨号时发给 AI 的隐藏接听决策指令（固定文案，由代码生成）。
 * 创建与删除兼容匹配共用：历史决策消息（无 callId 的旧数据）凭该前缀在时间窗口内识别。
 */
const val CALL_DECISION_INSTRUCTION =
    "【系统通话决策】用户正在给你打电话，请决定是否接听。只回复数字 1（同意接听）或 0（拒绝接听），不要回复任何其他内容。"

/**
 * 判断此消息是否为用户拨号的隐藏接听决策指令（[MessageSource.CALL_REQUEST] 或
 * 旧版本遗留的「NORMAL + skipContext + 固定前缀」决策消息）。
 * 用于删除通话记录时的关联删除与内存会话同步；正常聊天消息不可能命中该组合条件。
 */
fun UIMessage.isCallDecisionRequest(): Boolean {
    if (role != MessageRole.USER || !skipContext) return false
    if (messageSource == MessageSource.CALL_REQUEST) return true
    val text = parts.filterIsInstance<UIMessagePart.Text>().joinToString("") { it.text }.trim()
    return messageSource == MessageSource.NORMAL && text.startsWith(CALL_DECISION_INSTRUCTION)
}

// 公共消息抽象, 具体的Provider实现会转换为API接口需要的DTO
@Serializable
data class UIMessage(
    val id: Uuid = Uuid.random(),
    val role: MessageRole,
    val parts: List<UIMessagePart>,
    val annotations: List<UIMessageAnnotation> = emptyList(),
    val createdAt: LocalDateTime = Clock.System.now()
        .toLocalDateTime(TimeZone.currentSystemDefault()),
    val modelId: Uuid? = null,
    val usage: TokenUsage? = null,
    val translation: String? = null,
    val generationDurationMs: Long? = null, // Duration of AI generation in milliseconds
    val usedLorebookEntries: List<UsedLorebookEntry>? = null, // Lorebook entries used in this message
    val usedModes: List<UsedMode>? = null, // Modes used in this message
    val usedMemories: List<UsedMemory>? = null, // Memories used in this message
    val versionTag: String? = null, // Links messages from same generation for multi-node turn versioning
    val skipContext: Boolean = false, // 如果为 true，这条消息在后续对话中不会被作为上下文发送给 AI
    val messageSource: MessageSource = MessageSource.NORMAL, // 消息来源标识，控制 skipContext 消息在上下文中的截断策略
    val callId: String? = null, // 归属的通话 ID（=CallRecordEntity.id）；老消息缺省为 null，不做批量改写
    // 流式生成被用户中断时，由取消兜底持久化路径对最后一条流式 ASSISTANT 消息标记（随消息 JSON 持久化，
    // 重新进入会话后 UI 显示「已停止」，不会被误识别为仍在生成——生成中判定走内存态 generationJobs）。
    // 默认 false，旧记录反序列化走默认值，完全兼容。
    val interrupted: Boolean = false,
) {
    /**
     * 标记此消息是否为「损坏消息占位」。
     * - true: 由 [decodeUIMessageSafely] 在 contentJson 损坏时生成的兜底占位，不应被写回数据库（避免覆盖原始损坏数据）。
     * - @Transient: 不参与 JSON 序列化，反序列化时取默认值 false。
     */
    @Transient
    var isPlaceholder: Boolean = false
    private fun appendChunk(chunk: MessageChunk): UIMessage {
        val choice = chunk.choices.getOrNull(0)
        return choice?.delta?.let { delta ->
            // Handle Parts
            var newParts = delta.parts.fold(parts) { acc, deltaPart ->
                when (deltaPart) {
                    is UIMessagePart.Text -> {
                        val existingTextPart =
                            acc.find { it is UIMessagePart.Text } as? UIMessagePart.Text
                        if (existingTextPart != null) {
                            acc.map { part ->
                                if (part is UIMessagePart.Text) {
                                    UIMessagePart.Text(existingTextPart.text + deltaPart.text)
                                } else part
                            }
                        } else {
                            acc + deltaPart
                        }
                    }

                    is UIMessagePart.Image -> {
                        val existingImagePart =
                            acc.find { it is UIMessagePart.Image } as? UIMessagePart.Image
                        if (existingImagePart != null) {
                            acc.map { part ->
                                if (part is UIMessagePart.Image) {
                                    UIMessagePart.Image(
                                        url = existingImagePart.url + deltaPart.url,
                                    )
                                } else part
                            }
                        } else {
                            acc + UIMessagePart.Image(
                                url = "data:image/png;base64,${deltaPart.url}",
                            )
                        }
                    }

                    is UIMessagePart.Reasoning -> {
                        val existingReasoningPart =
                            acc.find { it is UIMessagePart.Reasoning } as? UIMessagePart.Reasoning
                        if (existingReasoningPart != null) {
                            acc.map { part ->
                                if (part is UIMessagePart.Reasoning) {
                                    UIMessagePart.Reasoning(
                                        reasoning = existingReasoningPart.reasoning + deltaPart.reasoning,
                                        createdAt = existingReasoningPart.createdAt,
                                        finishedAt = null,
                                    ).also {
                                        if (deltaPart.metadata != null) {
                                            it.metadata = deltaPart.metadata // 更新metadata
                                            println("更新metadata: ${json.encodeToString(deltaPart)}")
                                        }
                                    }
                                } else part
                            }
                        } else {
                            acc + deltaPart
                        }
                    }

                    is UIMessagePart.ToolCall -> {
                        if (deltaPart.toolCallId.isBlank()) {
                            val lastToolCall =
                                acc.lastOrNull { it is UIMessagePart.ToolCall } as? UIMessagePart.ToolCall
                            when {
                                lastToolCall == null -> {
                                    acc + deltaPart.copy()
                                }
                                // Both have blank id：仅当「名称匹配/为空」且「不是两个都已是完整参数」时才合并。
                                // Gemini 等 provider 的 functionCall 无 id，并行调用靠名称区分：
                                // - 新调用携带不同名称 → 必须作为独立 part 追加（旧逻辑恒真条件会把并行调用错并成一个，
                                //   拼出 "search_webread_url" 这类坏名，导致模型认为工具结果从未返回而反复重调）。
                                // - 两个 part 的 arguments 均已是完整 JSON 对象 → 各自是独立完整的调用（如同名并行调用），
                                //   不能按"参数续传"合并，否则参数被错误拼接。
                                lastToolCall.toolCallId.isBlank() -> {
                                    val nameMatches = deltaPart.toolName.isBlank() ||
                                        deltaPart.toolName == lastToolCall.toolName
                                    val bothCompleteArgs =
                                        lastToolCall.arguments.isNotBlank() && deltaPart.arguments.isNotBlank() &&
                                            isCompleteJsonObject(lastToolCall.arguments) &&
                                            isCompleteJsonObject(deltaPart.arguments)
                                    if (nameMatches && !bothCompleteArgs) {
                                        acc.map { part ->
                                            if (part == lastToolCall && part is UIMessagePart.ToolCall) {
                                                part.merge(deltaPart)
                                            } else part
                                        }
                                    } else {
                                        acc + deltaPart.copy()
                                    }
                                }
                                // Last tool call has an id, merge with it
                                else -> {
                                    acc.map { part ->
                                        if (part == lastToolCall && part is UIMessagePart.ToolCall) {
                                            part.merge(deltaPart)
                                        } else part
                                    }
                                }
                            }
                        } else {
                            // insert or update
                            val existsPart = acc.find {
                                it is UIMessagePart.ToolCall && it.toolCallId == deltaPart.toolCallId
                            } as? UIMessagePart.ToolCall
                            if (existsPart == null) {
                                // insert
                                acc + deltaPart.copy()
                            } else {
                                // update
                                acc.map { part ->
                                    if (part is UIMessagePart.ToolCall && part.toolCallId == deltaPart.toolCallId) {
                                        part.merge(deltaPart)
                                    } else part
                                }
                            }
                        }
                    }

                    else -> {
                        println("delta part append not supported: $deltaPart")
                        acc
                    }
                }
            }
            // Handle Reasoning End
            if (parts.filterIsInstance<UIMessagePart.Reasoning>()
                    .isNotEmpty() && delta.parts.filterIsInstance<UIMessagePart.Reasoning>()
                    .isEmpty()
            ) {
                newParts = newParts.map { part ->
                    if (part is UIMessagePart.Reasoning && part.finishedAt == null) {
                        part.copy(finishedAt = Clock.System.now())
                    } else part
                }
            }
            // Handle annotations
            val newAnnotations = delta.annotations.ifEmpty {
                annotations
            }
            copy(
                parts = newParts,
                annotations = newAnnotations,
            )
        } ?: choice?.message?.let { msg ->
            // Handle non-streaming response (full message)
            copy(
                parts = msg.parts,
                annotations = msg.annotations,
                usage = chunk.usage ?: msg.usage ?: usage,
                modelId = msg.modelId ?: modelId
            )
        } ?: this
    }

    fun summaryAsText(): String {
        return "[${role.name}]: " + parts.joinToString(separator = "\n") { part ->
            when (part) {
                is UIMessagePart.Text -> part.text
                is UIMessagePart.Thinking -> part.thinking
                is UIMessagePart.Reasoning -> part.reasoning
                is UIMessagePart.Audio -> part.transcriptionForSummary()
                else -> ""
            }
        }
    }

    fun toText() = parts.joinToString(separator = "\n") { part ->
        when (part) {
            is UIMessagePart.Text -> part.text
            is UIMessagePart.Thinking -> part.thinking
            is UIMessagePart.Reasoning -> part.reasoning
            is UIMessagePart.Audio -> part.transcriptionForSummary()
            else -> ""
        }
    }

    /**
     * Extract only text content, excluding reasoning/thinking parts.
     * Use this for background tasks where reasoning output should not be included
     * (L1/L2/L3 archiving, diary generation, search, TTS, etc.).
     *
     * Audio parts: prefer the ASR transcription (so archiving/diary/search see the
     * actual spoken content). If no transcription is available, fall back to a
     * duration placeholder like "[语音]2''".
     */
    fun toContentText() = parts.mapNotNull { part ->
        when (part) {
            is UIMessagePart.Text -> part.text
            is UIMessagePart.Audio -> part.transcriptionForDisplay()
            else -> null
        }
    }.joinToString(separator = "\n").trim()

    /**
     * Lightweight preview for notifications and conversation-list previews.
     * - 文本：保留原文，但把 Markdown 图片语法统一替换为 `[图片]`（避免原始链接泄露）
     * - 图片/视频/文件：按类型展示占位符，同类多张只保留一个占位符
     * - 语音：始终使用 "[语音]X''" 占位（不展示转写），保持预览简短一致
     *
     * 仅用于展示预览；[toContentText] 继续负责真实文本提取，AI 上下文与后台业务语义不变。
     */
    fun toPreviewText(): String {
        val chunks = mutableListOf<String>()
        var hasImage = false
        var hasVideo = false
        var hasDocument = false
        parts.forEach { part ->
            when (part) {
                is UIMessagePart.Text -> {
                    val text = markdownImageToPreviewPlaceholder(part.text)
                    if (text.isNotBlank()) chunks.add(text)
                }

                is UIMessagePart.Image -> if (part.url.isNotBlank()) hasImage = true
                is UIMessagePart.Video -> if (part.url.isNotBlank()) hasVideo = true
                is UIMessagePart.Document -> if (part.url.isNotBlank()) hasDocument = true
                is UIMessagePart.Audio -> chunks.add(part.audioPreviewPlaceholder())
                else -> Unit
            }
        }
        if (hasImage) chunks.add("[图片]")
        if (hasVideo) chunks.add("[视频]")
        if (hasDocument) chunks.add("[文件]")
        return chunks.joinToString(separator = "\n").trim()
    }

    fun getToolCalls() = parts.filterIsInstance<UIMessagePart.ToolCall>()

    fun getToolResults() = parts.filterIsInstance<UIMessagePart.ToolResult>()

    /**
     * 判断此消息是否应该被发送给 AI 模型。
     * 只有包含实际有效内容的消息才会被上传，排除纯内部推理过程或完全空的消息。
     */
    fun isValidToUpload() = parts.any {
        (it is UIMessagePart.Text && it.text.isNotBlank()) ||
        it is UIMessagePart.Image ||
        it is UIMessagePart.ToolCall ||
        it is UIMessagePart.ToolResult ||
        it is UIMessagePart.Document ||
        it is UIMessagePart.Video ||
        it is UIMessagePart.Audio ||
        it is UIMessagePart.Reasoning ||
        it is UIMessagePart.Thinking
    }

    inline fun <reified P : UIMessagePart> hasPart(): Boolean {
        return parts.any {
            it is P
        }
    }

    operator fun plus(chunk: MessageChunk): UIMessage {
        return this.appendChunk(chunk)
    }



    companion object {
        fun system(prompt: String) = UIMessage(
            role = MessageRole.SYSTEM,
            parts = listOf(UIMessagePart.Text(prompt))
        )

        fun user(prompt: String, skipContext: Boolean = false) = UIMessage(
            role = MessageRole.USER,
            parts = listOf(UIMessagePart.Text(prompt)),
            skipContext = skipContext
        )

        fun assistant(prompt: String, skipContext: Boolean = false) = UIMessage(
            role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text(prompt)),
            skipContext = skipContext
        )

        fun placeholder(id: Uuid) = UIMessage(
            id = id,
            role = MessageRole.SYSTEM,
            parts = emptyList(),
            skipContext = true // 占位符必须被跳过，不能发送给 AI
        )
    }
}

/**
 * Represents a lorebook entry that was used when generating a message.
 * Stores enough info to display the entry and allow editing.
 */
@Serializable
data class UsedLorebookEntry(
    val lorebookId: String,  // UUID as string for serialization compatibility
    val lorebookName: String,
    val lorebookCover: String? = null,  // Avatar serialized as string or null
    val entryId: String,  // UUID as string
    val entryName: String,
    val entryIndex: Int,  // Position in the lorebook's entry list
    val priority: Int = 0,  // Higher = more priority (for sorting display)
    val activationReason: String? = null // e.g. "Always Active", "Keywords: foo, bar", "RAG (0.85)"
)

/**
 * Represents a mode that was used when generating a message.
 */
@Serializable
data class UsedMode(
    val modeId: String,  // UUID as string for serialization compatibility
    val modeName: String,
    val modeIcon: String? = null,  // Material icon name
    val priority: Int = 0,  // Position in mode list (higher = more priority)
    val activationReason: String? = null  // "Activated by user" or "Default enabled"
)

/**
 * Represents a mode that was used when generating a message.
 */
@Serializable
data class UsedMemory(
    val memoryId: Int,  // Negative IDs for episodic memories
    val memoryContent: String,  // First line/truncated content for display
    val memoryType: Int,  // 0 = CORE, 1 = EPISODIC
    val priority: Int = 0,
    val activationReason: String? = null  // "Contextually relevant", "Always included", "Recent episode boost"
)


/**
 * 处理MessageChunk合并
 *
 * @receiver 已有消息列表
 * @param chunk 消息chunk
 * @param model 模型, 可以不传，如果传了，会把模型id写入到消息，标记是哪个模型输出的消息
 * @return 新消息列表
 */
fun List<UIMessage>.handleMessageChunk(chunk: MessageChunk, model: Model? = null): List<UIMessage> {
    require(this.isNotEmpty()) {
        "messages must not be empty"
    }
    val choice = chunk.choices.getOrNull(0) ?: return this
    val message = choice.delta ?: choice.message ?: throw Exception("delta/message is null")
    if (this.last().role != message.role) {
        return this + message.copy(modelId = model?.id)
    } else {
        val last = this.last() + chunk
        return this.dropLast(1) + last
    }
}

/**
 * 判断这个消息是否有有任何用户**可输入内容**
 *
 * 例如: 文本，图片, 文档
 */
fun List<UIMessagePart>.isEmptyInputMessage(): Boolean {
    if (this.isEmpty()) return true
    return this.all { message ->
        when (message) {
            is UIMessagePart.Text -> message.text.isBlank()
            is UIMessagePart.Image -> message.url.isBlank()
            is UIMessagePart.Document -> message.url.isBlank()
            is UIMessagePart.Video -> message.url.isBlank()
            is UIMessagePart.Audio -> message.url.isBlank()
            else -> true
        }
    }
}

/**
 * 判断这个消息在UI上是否显示任何内容
 */
fun List<UIMessagePart>.isEmptyUIMessage(): Boolean {
    if (this.isEmpty()) return true
    return this.all { message ->
        when (message) {
            is UIMessagePart.Text -> message.text.isBlank()
            is UIMessagePart.Image -> message.url.isBlank()
            is UIMessagePart.Document -> message.url.isBlank()
            is UIMessagePart.Reasoning -> message.reasoning.isBlank()
            is UIMessagePart.Thinking -> message.thinking.isBlank()
            is UIMessagePart.Video -> message.url.isBlank()
            is UIMessagePart.Audio -> message.url.isBlank()
            is UIMessagePart.ToolCall -> false
            is UIMessagePart.ToolResult -> false
            else -> true
        }
    }
}

fun List<UIMessage>.truncate(index: Int): List<UIMessage> {
    if (index <= 0) return this
    if (index >= this.size) return emptyList()
    return this.subList(index, this.size)
}

/**
 * 判断字符串是否已是一个完整可解析的 JSON 对象。
 * 用于流式 ToolCall 合并：若两段 arguments 各自都是完整 JSON，
 * 说明它们是两次独立调用而非同一次调用的参数续传片段。
 */
private fun isCompleteJsonObject(raw: String): Boolean =
    runCatching { json.parseToJsonElement(raw).jsonObject }.isSuccess

fun List<UIMessage>.limitContext(size: Int): List<UIMessage> {
    if (size <= 0 || this.size <= size) return this

    var adjustedStartIndex = this.size - size

    // 循环往前查找，直到满足所有依赖条件
    var needsAdjustment = true
    val visitedIndices = mutableSetOf<Int>()

    while (needsAdjustment && adjustedStartIndex > 0) {
        needsAdjustment = false

        // 防止无限循环
        if (adjustedStartIndex in visitedIndices) break
        visitedIndices.add(adjustedStartIndex)

        val currentMessage = this[adjustedStartIndex]

        // 依赖 1: 如果当前消息包含 tool result，往前查找对应的 assistant tool call
        if (currentMessage.role == MessageRole.TOOL || currentMessage.getToolResults().isNotEmpty()) {
            for (i in adjustedStartIndex - 1 downTo 0) {
                if (this[i].role == MessageRole.ASSISTANT && this[i].getToolCalls().isNotEmpty()) {
                    adjustedStartIndex = i
                    needsAdjustment = true
                    break
                }
            }
        }

        // 依赖 2: 如果当前消息包含 assistant tool call，往前查找对应的用户消息
        if (adjustedStartIndex >= 0 && this[adjustedStartIndex].getToolCalls().isNotEmpty()) {
            for (i in adjustedStartIndex - 1 downTo 0) {
                if (this[i].role == MessageRole.USER) {
                    adjustedStartIndex = i
                    needsAdjustment = true
                    break
                }
            }
        }
    }

    // 最终安全检查：如果裁剪后的列表仍然以 TOOL 角色开头，DeepSeek 会报 400。
    // 这通常发生在历史太短，连对应的 Assistant Call 都没有的情况。
    // 这种情况下，我们必须丢弃开头的孤立 TOOL 消息，直到找到正常的起始点。
    var result = this.subList(adjustedStartIndex, this.size)
    while (result.isNotEmpty() && (result.first().role == MessageRole.TOOL || result.first().getToolResults().isNotEmpty())) {
        result = result.drop(1)
    }

    return result
}

@Serializable
sealed class UIMessagePart {
    abstract val priority: Int
    abstract val metadata: JsonObject?

    @Serializable
    data class Text(
        val text: String,
        override var metadata: JsonObject? = null
    ) : UIMessagePart() {
        override val priority: Int = 0
    }

    /**
     * 引用回复标记。存储被引用消息的发送者名称、文本内容与角色。
     * - UI 渲染时被忽略（toContentText/toText 只提取 Text 部分），用户消息气泡只显示纯用户输入。
     * - 发送给 AI 时由 GenerationHandler.buildMessages 转换为自然语言提示词前缀。
     */
    @Serializable
    data class Quote(
        val senderName: String,
        val content: String,
        val isUser: Boolean,
        // UI 显示内容，null 时回退到 content。
        // 语音消息: content=转写文本(发给AI), displayContent=[语音]X''(UI显示)
        val displayContent: String? = null,
        // 被引用消息的发送时间（已按 "yyyy/M/d HH:mm" 格式化）。构建 AI 上下文时
        // 物化为「引用{senderName}在{时间}说的内容：」前缀；旧数据无此字段回退 null。
        val timestampText: String? = null,
        // 被引用的原始消息 ID。用于 UI 点击引用卡片跳转定位原消息；旧数据回退 null。
        val messageId: String? = null,
        override var metadata: JsonObject? = null
    ) : UIMessagePart() {
        override val priority: Int = 0
    }

    @Serializable
    data class Image(
        val url: String,
        override var metadata: JsonObject? = null
    ) : UIMessagePart() {
        override val priority: Int = 1
    }

    @Serializable
    data class Video(
        val url: String,
        override var metadata: JsonObject? = null
    ) : UIMessagePart() {
        override val priority: Int = 1
    }

    @Serializable
    data class Audio(
        val url: String,
        override var metadata: JsonObject? = null
    ) : UIMessagePart() {
        override val priority: Int = 1
    }

    @Serializable
    data class Document(
        val url: String,
        val fileName: String,
        val mime: String = "text/*",
        override var metadata: JsonObject? = null
    ) : UIMessagePart() {
        override val priority: Int = 1
    }

    @Serializable
    data class Reasoning(
        val reasoning: String,
        val createdAt: Instant = Clock.System.now(),
        val finishedAt: Instant? = Clock.System.now(),
        override var metadata: JsonObject? = null
    ) : UIMessagePart() {
        override val priority: Int = -1
    }

    @Serializable
    data class Thinking(
        val thinking: String,
        val createdAt: Instant = Clock.System.now(),
        val finishedAt: Instant? = Clock.System.now(),
        override var metadata: JsonObject? = null
    ) : UIMessagePart() {
        override val priority: Int = -1
    }

    @Deprecated("Deprecated")
    @Serializable
    data object Search : UIMessagePart() {
        override val priority: Int = 0
        override var metadata: JsonObject? = null
    }

    @Serializable
    data class ToolCall(
        val toolCallId: String,
        val toolName: String,
        val arguments: String,
        override var metadata: JsonObject? = null
    ) : UIMessagePart() {
        fun merge(other: ToolCall): ToolCall {
            val mergedArguments = mergeArguments(arguments, other.arguments)
            // 名称合并防重复：部分 provider 流式续传时会重复下发同名（甚至整段重复对象），
            // 直接拼接会产出 "search_websearch_web" 这类坏名导致工具查找失败。
            val mergedName = when {
                other.toolName.isBlank() -> toolName
                toolName.isBlank() -> other.toolName
                toolName == other.toolName -> toolName
                else -> toolName + other.toolName
            }
            return ToolCall(
                toolCallId = toolCallId,
                toolName = mergedName,
                arguments = mergedArguments,
                metadata = if(other.metadata != null) other.metadata else metadata,
            )
        }

        private fun mergeArguments(base: String, incoming: String): String {
            // If either is blank, just return the non-blank one
            if (base.isBlank()) return incoming
            if (incoming.isBlank()) return base

            // Try to parse both as JSON objects
            val baseObj = runCatching { json.parseToJsonElement(base).jsonObject }.getOrNull()
            val incomingObj = runCatching { json.parseToJsonElement(incoming).jsonObject }.getOrNull()

            return when {
                // Both are valid JSON objects -> merge them
                baseObj != null && incomingObj != null -> {
                    val merged = baseObj.toMutableMap()
                    incomingObj.forEach { (key, value) ->
                        val existing = merged[key]
                        if (existing != null && existing is JsonObject && value is JsonObject) {
                            val nestedMerged = existing.toMutableMap()
                            value.forEach { (k, v) -> nestedMerged[k] = v }
                            merged[key] = JsonObject(nestedMerged)
                        } else {
                            merged[key] = value
                        }
                    }
                    json.encodeToString(JsonObject(merged))
                }

                // Base is valid JSON, incoming is a fragment -> try to merge by concatenating
                baseObj != null -> {
                    val concatenated = base.dropLast(1) + incoming.trim().removePrefix("{")
                    runCatching { json.parseToJsonElement(concatenated) }
                        .getOrNull()
                        ?.let { json.encodeToString(it) }
                        ?: (base + incoming)
                }

                // Incoming is valid JSON, base is a fragment -> try to merge by concatenating
                incomingObj != null -> {
                    val concatenated = incoming.dropLast(1) + base.trim().removePrefix("{")
                    runCatching { json.parseToJsonElement(concatenated) }
                        .getOrNull()
                        ?.let { json.encodeToString(it) }
                        ?: (base + incoming)
                }

                // Neither is valid JSON -> simple concatenation (fragment mode)
                else -> base + incoming
            }
        }

        override val priority: Int = 0
    }

    @Serializable
    data class ToolResult(
        val toolCallId: String,
        val toolName: String,
        val content: JsonElement,
        val arguments: JsonElement,
        override var metadata: JsonObject? = null
    ) : UIMessagePart() {
        override val priority: Int = 0
    }
}

/**
 * 从 Audio Part 的 metadata 中提取 ASR 转写文本。
 * ASSISTANT 语音消息的 transcription 可能带 "(语音消息)" / "（语音消息）" 前缀，
 * 这里统一剥离，保证归档/日记/搜索等场景拿到的是纯说话内容。
 */
private val VOICE_MARKER_HALF = "(语音消息)"
private val VOICE_MARKER_FULL = "（语音消息）"

private fun UIMessagePart.Audio.rawTranscription(): String? =
    metadata?.get("transcription")
        ?.jsonPrimitiveOrNull
        ?.content
        ?.takeIf { it.isNotBlank() }

private fun stripVoiceMarker(text: String): String {
    val s = text.trimStart()
    return when {
        s.startsWith(VOICE_MARKER_HALF) -> s.removePrefix(VOICE_MARKER_HALF).trimStart()
        s.startsWith(VOICE_MARKER_FULL) -> s.removePrefix(VOICE_MARKER_FULL).trimStart()
        else -> text
    }
}

/**
 * 供 toText / summaryAsText 使用：返回剥离标记后的转写文本；无转写时返回空串。
 */
fun UIMessagePart.Audio.transcriptionForSummary(): String =
    rawTranscription()?.let { stripVoiceMarker(it) } ?: ""

/**
 * 供 toContentText 使用：优先返回剥离标记后的转写文本；
 * 无转写时回退到 "[语音]X''" 时长占位，避免纯语音消息显示为空。
 */
fun UIMessagePart.Audio.transcriptionForDisplay(): String {
    val transcription = rawTranscription()
    if (transcription != null) return stripVoiceMarker(transcription)
    val durationMs = metadata?.get("durationMs")
        ?.jsonPrimitiveOrNull?.content?.toIntOrNull()
    return if (durationMs != null && durationMs > 0) {
        val seconds = (durationMs + 500) / 1000
        "[语音]${seconds}''"
    } else {
        "[语音]"
    }
}

/**
 * Markdown 图片语法：`![alt](url)`，允许 alt/url 为空。
 * 只匹配带 `!` 前缀的图片语法，普通链接 `[文本](url)` 不受影响，避免误判网页链接。
 */
private val MARKDOWN_IMAGE_REGEX = Regex("""!\[[^\]]*]\([^)]*\)""")

private fun markdownImageToPreviewPlaceholder(text: String): String =
    if (text.contains("![")) MARKDOWN_IMAGE_REGEX.replace(text, "[图片]") else text

/**
 * 供 toPreviewText 使用：固定时长占位 "[语音]X''"（不展示转写文本）。
 */
private fun UIMessagePart.Audio.audioPreviewPlaceholder(): String {
    val durationMs = metadata?.get("durationMs")
        ?.jsonPrimitiveOrNull?.content?.toIntOrNull()
    return if (durationMs != null && durationMs > 0) {
        val seconds = (durationMs + 500) / 1000
        "[语音]${seconds}''"
    } else {
        "[语音]"
    }
}

fun List<UIMessagePart>.toSortedMessageParts(): List<UIMessagePart> {
    return sortedBy { it.priority }
}

fun UIMessage.finishReasoning(): UIMessage {
    return copy(
        parts = parts.map { part ->
            when (part) {
                is UIMessagePart.Reasoning -> {
                    if (part.finishedAt == null) {
                        part.copy(
                            finishedAt = Clock.System.now()
                        )
                    } else {
                        part
                    }
                }

                else -> part
            }
        }
    )
}

@Serializable
sealed class UIMessageAnnotation {
    @Serializable
    @SerialName("url_citation")
    data class UrlCitation(
        val title: String,
        val url: String
    ) : UIMessageAnnotation()
}

@Serializable
data class MessageChunk(
    val id: String,
    val model: String,
    val choices: List<UIMessageChoice>,
    val usage: TokenUsage? = null,
    /**
     * Provider 返回的进度更新文本（Progress Update），可选。
     * 例如 "正在分析信息"、"准备调用工具"。仅当 Provider 解析到模型主动发送的
     * 进度事件时填充；为 null 时不影响基础 Harness 活动状态。
     * 注意：这是模型自报的活动描述，**不**代表真实工具已开始执行。
     */
    val progress: String? = null,
)

@Serializable
data class UIMessageChoice(
    val index: Int,
    val delta: UIMessage?,
    val message: UIMessage?,
    val finishReason: String?
)
