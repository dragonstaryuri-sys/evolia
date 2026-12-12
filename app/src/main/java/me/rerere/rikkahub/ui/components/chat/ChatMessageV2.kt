package me.rerere.rikkahub.ui.components.chat

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.time.Duration.Companion.minutes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.activity.ActivityEvent
import me.rerere.ai.activity.ActivitySource
import me.rerere.ai.activity.AgentActivityType
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.model.AssistantAffectScope
import me.rerere.rikkahub.core.data.model.MessageNode
import me.rerere.rikkahub.core.data.model.replaceRegexes
import me.rerere.rikkahub.ui.components.message.ChatMessageActionButtons
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.ui.components.message.ChatMessageActionsSheet
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.common.jsonPrimitiveOrNull
import me.rerere.rikkahub.data.ai.extractToolActivityInfo
import me.rerere.rikkahub.data.ai.extractToolActivityInfoFromRaw
import me.rerere.rikkahub.data.ai.tools.extractRadioShareEpisodeId
import me.rerere.rikkahub.data.backgroundtask.BackgroundTaskRules
import me.rerere.rikkahub.data.ai.transformers.AudioToTextTransformer
import me.rerere.rikkahub.service.removeVoiceMessageMarkerForDisplay
import me.rerere.rikkahub.ui.components.message.ChatMessageCopySheet
import me.rerere.rikkahub.ui.components.richtext.LocalMarkdownImageMaxWidth
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.SheetActionCard
import me.rerere.rikkahub.core.data.model.Avatar
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.utils.formatNumber
import me.rerere.rikkahub.utils.copyMessageToClipboard
import me.rerere.rikkahub.data.datastore.getEffectiveDisplaySetting
import me.rerere.rikkahub.BuildConfig
import kotlin.uuid.Uuid

// WeChat Colors (Light)
private val WeChatUserGreen = Color(0xFF95EC69)
private val WeChatAiWhite = Color(0xFFFFFFFF)
private val WeChatTextBlack = Color(0xFF191919)
// WeChat Colors (Dark)：用户气泡深绿、AI 气泡深灰，文字改为浅色
private val WeChatUserGreenDark = Color(0xFF3E6B2E)
private val WeChatAiDark = Color(0xFF2C2C2C)
private val WeChatTextDark = Color(0xFFE6E6E6)

/**
 * 语音消息长按操作表的目标：定位到具体消息节点 + 其中的 Audio Part。
 * 因为一个 MessageNode 里可能有多个 Audio Part，所以需要同时存 node 和 audio。
 */
data class VoiceActionTarget(
    val node: MessageNode,
    val audio: UIMessagePart.Audio
)

/**
 * Represents a group of consecutive messages from the same role.
 * For assistant messages, this groups all consecutive assistant nodes together.
 */
data class MessageTurnGroup(
    val nodes: List<MessageNode>,
    val role: MessageRole
) {
    val firstNode get() = nodes.first()
    val lastNode get() = nodes.last()

    /** Node with the most message versions - used for version switching controls */
    val nodeWithMostVersions get() = nodes.maxByOrNull { it.messages.size } ?: lastNode

    /** The active versionTag from the first node's current message */
    val activeVersionTag: String? get() = firstNode.currentMessage.versionTag

    /**
     * Nodes filtered to only include those with a message matching the active versionTag.
     *
     * Fallback strategy (critical for long conversations):
     * 1. Prefer exact versionTag match → switch selectIndex to that version
     * 2. Else find the latest untagged (versionTag == null) version → switch to it
     * 3. **Fallback: keep the node's currently selected (or last) version**
     *    This prevents historical nodes from being silently dropped when every
     *    message version has a tag (common after multiple regenerates in long
     *    chats). Without this fallback we show only the avatar with no content.
     */
    val filteredNodes: List<MessageNode>
        get() {
            val tag = activeVersionTag
            return nodes.mapNotNull { node ->
                if (node.messages.isEmpty()) {
                    return@mapNotNull null
                }
                if (node.currentMessage.versionTag == tag) {
                    return@mapNotNull node
                }
                val matchingIndex = node.messages.indexOfLast { it.versionTag == tag }
                if (matchingIndex != -1) {
                    return@mapNotNull node.copy(selectIndex = matchingIndex)
                }
                val lastUntaggedIndex = node.messages.indexOfLast { it.versionTag == null }
                if (lastUntaggedIndex != -1) {
                    return@mapNotNull node.copy(selectIndex = lastUntaggedIndex)
                }
                // 兜底：历史节点在多次 regenerate 后，所有版本都可能有不同的 versionTag。
                // 此时不能丢弃节点，否则 UI 只显示头像不显示内容。
                // 使用节点当前选择的版本（若 selectIndex 越界则用最后一个版本）。
                val safeIndex = node.selectIndex.coerceIn(node.messages.indices)
                if (safeIndex == node.selectIndex) {
                    node
                } else {
                    node.copy(selectIndex = safeIndex)
                }
            }
        }
    /** All message parts from filtered nodes in the group */
    val allParts: List<UIMessagePart> get() = filteredNodes.flatMap { it.currentMessage.parts }

    /** Combined token usage for filtered messages in the group */
    val combinedUsage: TokenUsage?
        get() {
            val usages = filteredNodes.mapNotNull { it.currentMessage.usage }
            if (usages.isEmpty()) return null
            return TokenUsage(
                promptTokens = usages.sumOf { it.promptTokens },
                completionTokens = usages.sumOf { it.completionTokens },
                totalTokens = usages.sumOf { it.totalTokens },
                cachedTokens = usages.sumOf { it.cachedTokens }
            )
        }

    /** Combined generation duration for filtered messages */
    val combinedGenerationDurationMs: Long?
        get() {
            val durations = filteredNodes.mapNotNull { it.currentMessage.generationDurationMs }
            return if (durations.isNotEmpty()) durations.sum() else null
        }
}

/**
 * 节点的时间线排序键：优先用 [MessageNode.timelineCreatedAt]（节点创建时间，
 * 创建后不再随会话更新而改变，持久化于 chat_message_nodes.created_at，与分页
 * 查询的排序字段同源），异常数据（<= 0）时回退当前显示消息的时间。
 *
 * UI 分组 / 排序统一使用此键，而不是 currentMessage.createdAt：编辑消息会向节点
 * 追加一条以编辑时刻为 createdAt 的新 version，若按消息时间排序，修改过旧消息的
 * 节点会被拆组并"跑"到时间线最新位置。
 */
fun MessageNode.timelineSortKey(zone: TimeZone): Long =
    if (timelineCreatedAt > 0L) {
        timelineCreatedAt
    } else {
        currentMessage.createdAt.toInstant(zone).toEpochMilliseconds()
    }

/**
 * Group consecutive messages by role into MessageTurnGroups.
 * TOOL messages are treated as part of the ASSISTANT turn (they're tool results).
 */
fun List<MessageNode>.groupIntoTurns(): List<MessageTurnGroup> {
    if (isEmpty()) return emptyList()
    val visibleNodes = this.filter { !it.currentMessage.skipContext }
    if (visibleNodes.isEmpty()) return emptyList()
    val chronologicalNodes = visibleNodes.reversed()
    val groups = mutableListOf<MessageTurnGroup>()
    var currentGroup = mutableListOf<MessageNode>()
    var currentGroupRole: MessageRole? = null

    fun getGroupingRole(role: MessageRole): MessageRole = when (role) {
        MessageRole.TOOL -> MessageRole.ASSISTANT
        else -> role
    }

    chronologicalNodes.forEach { node ->
            val nodeRole = node.currentMessage.role
            val logicalRole = getGroupingRole(nodeRole)
            val isTimeBreak = if (currentGroup.isNotEmpty()) {
                val lastNodeMs = currentGroup.last().timelineSortKey(TimeZone.currentSystemDefault())
                val currentNodeMs = node.timelineSortKey(TimeZone.currentSystemDefault())
                // chronologicalNodes 按 新→旧 遍历，lastNode 比 current 更新，
                // 时间差 = lastNodeMs - currentNodeMs（正数）。
                // 用节点创建时间而非消息时间：编辑旧消息会追加新 version（createdAt = 编辑时刻），
                // 按消息时间判断会把编辑过的节点错误拆成独立 turn。
                (lastNodeMs - currentNodeMs) > 5.minutes.inWholeMilliseconds
            } else false

        if ((logicalRole != currentGroupRole || isTimeBreak) && currentGroup.isNotEmpty()) {
            groups.add(MessageTurnGroup(currentGroup.toList(), currentGroupRole!!))
            currentGroup = mutableListOf()
        }
        currentGroup.add(node)
        currentGroupRole = logicalRole
    }


    if (currentGroup.isNotEmpty() && currentGroupRole != null) {
        groups.add(MessageTurnGroup(currentGroup.toList(), currentGroupRole!!))
    }

    return groups.asReversed()
}

/**
 * 将 Harness / Provider 的实时活动事件合并进时间线。
 *
 * 工具调用（TOOL_EXECUTING / TOOL_PROCESSING）与思考内容（REASONING）已由
 * [buildTimelineEntries] 从消息 part 推导并承载（带有参数/结果/正文），此处不再重复生成，
 * 仅补充消息中没有的阶段：上下文整理、上下文压缩、等待模型响应、模型进度更新、
 * 组织最终回答，以及失败 / 取消。
 *
 * 排序：早期阶段（上下文/等待/进度）前置，最终阶段（组织回答/失败/取消）后置，
 * 中间保留消息推导的工具与思考顺序，从而呈现近似真实的执行时间线。
 */
/**
 * Merge harness activity phases into timeline entries built from message parts.
 *
 * 合并规则：
 * - 早期阶段（上下文整理/压缩、等待模型、Provider 进度）前置，最终阶段（组织回答、失败、取消）
 *   后置，中间保留消息推导的工具与思考顺序；
 * - 工具调用与思考内容由消息 part 承载，[AgentActivityType.TOOL_EXECUTING] 等不重复生成 Phase 行；
 * - **首个工具执行之后**的 WAITING_MODEL 不单独成行：工具循环内每轮等待都会产生一条，
 *   会在时间线顶部堆叠多条「等待响应」造成困惑；胶囊上已延续为工具展示，时间线只保留
 *   首段等待（首个工具之前的那次）。仅影响展示，activityEvents 原始数据不动。
 *
 * internal 以便纯 JVM 单测（TimelineMergeTest）。
 */
internal fun mergeTimelineEntries(
    partEntries: List<TimelineEntry>,
    activityEvents: List<ActivityEvent>
): List<TimelineEntry> {
    if (activityEvents.isEmpty()) return partEntries

    // 这些类型已由消息 part 承载或无独立展示价值，跳过以避免重复
    val skipped = setOf(
        AgentActivityType.TOOL_EXECUTING,
        AgentActivityType.TOOL_PROCESSING,
        AgentActivityType.REASONING,
        AgentActivityType.COMPLETED
    )
    // 这些阶段发生在工具/思考之后，置于时间线末尾
    val lateTypes = setOf(
        AgentActivityType.REPLYING,
        AgentActivityType.FAILED,
        AgentActivityType.CANCELLED
    )

    fun convert(e: ActivityEvent): TimelineEntry.Phase = TimelineEntry.Phase(
        id = "phase_${e.eventId}",
        phaseType = e.activityType,
        title = e.title,
        detail = e.detail?.takeIf { it.isNotBlank() && it != e.title },
        // 已结束事件用记录耗时；仍在运行的事件用「当前时间 - 开始时间」近似已耗时
        durationMs = e.durationMs
            ?: (System.currentTimeMillis() - e.startTimeMs).coerceAtLeast(0L),
        status = e.status
    )

    // 首个 Harness 工具执行事件的位置（按列表顺序 = 发生顺序）；-1 表示本回合尚无工具
    val firstToolIdx = activityEvents.indexOfFirst {
        it.activityType == AgentActivityType.TOOL_EXECUTING && it.source == ActivitySource.HARNESS
    }
    val relevant = activityEvents.filterIndexed { idx, e ->
        e.activityType !in skipped &&
            !(e.activityType == AgentActivityType.WAITING_MODEL && firstToolIdx >= 0 && idx > firstToolIdx)
    }
    val early = relevant.filter { it.activityType !in lateTypes }.map(::convert)
    val late = relevant.filter { it.activityType in lateTypes }.map(::convert)
    return early + partEntries + late
}

/**
 * Build timeline entries from message parts.
 * 工具行 displayName 走 [toolActionLabel] 的本地化中性标签（需 Composable 上下文读取 stringResource）。
 */
@Composable
private fun buildTimelineEntries(parts: List<UIMessagePart>): List<TimelineEntry> {
    val entries = mutableListOf<TimelineEntry>()
    val memoryTools = setOf("create_memory", "edit_memory", "delete_memory")

    val toolResults = parts.filterIsInstance<UIMessagePart.ToolResult>()
        .associateBy { it.toolCallId }

    // 同一 toolCallId 在一个轮次内可能因微信分句同步 / regenerate / 上游 provider 重复返回
    // 而出现在多个 node 中。这里按 toolCallId 去重，避免 LazyColumn key 冲突崩溃，
    // 同时语义上同一次工具调用也只应在时间线出现一次。
    val seenToolCallIds = mutableSetOf<String>()

    parts.forEach { part ->
        when (part) {
            is UIMessagePart.Reasoning -> {
                val durationMs = if (part.finishedAt != null) {
                    (part.finishedAt!! - part.createdAt).inWholeMilliseconds
                } else 0L

                entries.add(
                    TimelineEntry.Reasoning(
                        id = "reasoning_${entries.size}",
                        content = part.reasoning,
                        durationMs = durationMs,
                        title = null
                    )
                )
            }

            is UIMessagePart.ToolCall -> {
                if (!seenToolCallIds.add(part.toolCallId)) return@forEach

                val result = toolResults[part.toolCallId]
                if (part.toolName in memoryTools) {
                    entries.add(buildMemoryTimelineEntry(part, result))
                } else {
                    val argumentsJson = result?.arguments ?: parseJsonObjectOrNull(part.arguments)
                    val resultJson = result?.content
                    entries.add(
                        TimelineEntry.ToolCall(
                            id = "tool_${part.toolCallId}",
                            toolName = part.toolName,
                            // 网关类工具带上内层工具名，时间线里多次调用才能区分
                            displayName = toolActionLabel(
                                part.toolName,
                                extractToolActivityInfo(part.toolName, argumentsJson).param
                            ),
                            argumentsText = part.arguments.take(200),
                            resultText = result?.content?.toString()?.take(500),
                            argumentsJson = argumentsJson,
                            resultJson = resultJson,
                            isLoading = result == null
                        )
                    )
                }
            }

            else -> {}
        }
    }

    return entries
}

private fun buildMemoryTimelineEntry(
    call: UIMessagePart.ToolCall,
    result: UIMessagePart.ToolResult?
): TimelineEntry.MemoryAction {
    val operation = when (call.toolName) {
        "create_memory" -> MemoryOperation.CREATE
        "edit_memory" -> MemoryOperation.EDIT
        "delete_memory" -> MemoryOperation.DELETE
        else -> MemoryOperation.CREATE
    }
    val resultObj = result?.content as? JsonObject
    val argsObj = (result?.arguments as? JsonObject) ?: parseJsonObjectOrNull(call.arguments)

    val memoryId = resultObj?.get("id")?.jsonPrimitiveOrNull?.intOrNull
        ?: argsObj?.get("id")?.jsonPrimitiveOrNull?.intOrNull
    val content = resultObj?.get("content")?.jsonPrimitiveOrNull?.contentOrNull
        ?: argsObj?.get("content")?.jsonPrimitiveOrNull?.contentOrNull
    val previousContent = resultObj?.get("before_content")?.jsonPrimitiveOrNull?.contentOrNull
    val memoryType = resultObj?.get("type")?.jsonPrimitiveOrNull?.intOrNull
    val timestamp = resultObj?.get("timestamp")?.jsonPrimitiveOrNull?.longOrNull

    return TimelineEntry.MemoryAction(
        id = "memory_${call.toolCallId}",
        toolName = call.toolName,
        operation = operation,
        memoryId = memoryId,
        content = content,
        previousContent = previousContent,
        memoryType = memoryType,
        timestamp = timestamp,
        isLoading = result == null
    )
}

private fun parseJsonObjectOrNull(raw: String): JsonObject? {
    return runCatching { JsonInstant.parseToJsonElement(raw).jsonObject }.getOrNull()
}

/**
 * 内部通话控制工具名。它只驱动通话状态机，不代表用户可见的「活动」，
 * 也不产生正文气泡，因此不参与活动胶囊统计、也不单独占位渲染。
 */
private const val CALL_CONTROL_TOOL_NAME = "call_control"

/**
 * Determine the current activity state from message parts.
 */
@Composable
private fun deriveActivityState(
    parts: List<UIMessagePart>,
    loading: Boolean,
    autoCollapseReasoning: Boolean
): ActivityState {
    val toolResults = parts.filterIsInstance<UIMessagePart.ToolResult>()
        .associateBy { it.toolCallId }

    val reasoningParts = parts.filterIsInstance<UIMessagePart.Reasoning>()
    val toolCalls = parts.filterIsInstance<UIMessagePart.ToolCall>()

    val lastToolIndex = parts.indexOfLast { it is UIMessagePart.ToolCall || it is UIMessagePart.ToolResult }
    val hasRecentText = parts.drop(lastToolIndex + 1)
        .filterIsInstance<UIMessagePart.Text>()
        .any { it.text.isNotBlank() }

    if (!loading) {
        val totalReasoningMs = reasoningParts.sumOf { r ->
            if (r.finishedAt != null) {
                (r.finishedAt!! - r.createdAt).inWholeMilliseconds
            } else 0L
        }

        // call_control 属于内部通话控制，不计入用户可见的活动胶囊。
        // 否则 AI 主动拨号的那一轮（前导文本为空 + 仅一次 call_control 调用 + 工具结果）
        // 会渲染成「只有头像 + 活动胶囊、没有正文气泡」的空 AI 消息。
        val visibleToolCalls = toolCalls.filter { it.toolName != CALL_CONTROL_TOOL_NAME }
        val toolCategories = visibleToolCalls.map { categorizeToolName(it.toolName) }.distinct()

        // ✨ Reasoning only contributes to activity pill if auto-collapse is enabled
        // If auto-collapse is OFF, we hide the finished pill because it's shown in message flow
        val hasReasoning = totalReasoningMs > 0 && autoCollapseReasoning
        val hasTools = toolCategories.isNotEmpty()

        val activityCount = (if (hasReasoning) 1 else 0) + toolCategories.size

        return when {
            activityCount == 0 -> ActivityState.Hidden
            activityCount == 1 && hasReasoning -> ActivityState.CompletedSingle(
                type = ActivityType.REASONING,
                durationMs = totalReasoningMs
            )

            activityCount == 1 && hasTools -> ActivityState.CompletedSingle(
                type = toolCategories.first(),
                toolName = visibleToolCalls.first().toolName,
                displayName = toolActionLabel(visibleToolCalls.first().toolName),
                count = visibleToolCalls.size
            )

            else -> ActivityState.CompletedMultiple(
                reasoningDurationMs = if (hasReasoning) totalReasoningMs else null,
                toolsUsed = visibleToolCalls.map { it.toolName }.distinct()
            )
        }
    }

    val activeReasoning = reasoningParts.lastOrNull { it.finishedAt == null }
    if (activeReasoning != null) {
        return ActivityState.Reasoning(startTimeMs = activeReasoning.createdAt.toEpochMilliseconds())
    }

    val activeTool = toolCalls.lastOrNull { toolResults[it.toolCallId] == null }
    if (activeTool != null) {
        return ActivityState.ToolUse(
            toolName = activeTool.toolName,
            displayName = toolActionLabel(
                activeTool.toolName,
                extractToolActivityInfoFromRaw(activeTool.toolName, activeTool.arguments).param
            ),
            startTimeMs = System.currentTimeMillis()
        )
    }

    if (hasRecentText) {
        return ActivityState.Replying
    }

    return ActivityState.Waiting
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatMessageTurn(
    group: MessageTurnGroup,
    isLastTurn: Boolean,
    onCitationClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    model: Model? = null,
    assistant: Assistant? = null,
    onRegenerate: (MessageNode) -> Unit = {},
    onEdit: (MessageNode) -> Unit = {},
    onShare: (MessageNode) -> Unit = {},
    onQuote: (MessageNode) -> Unit = {},
    onDelete: (MessageNode) -> Unit = {},
    onUpdate: (MessageNode) -> Unit = {},
    showRegenerate: Boolean,
    onEditLorebookEntry: ((me.rerere.ai.ui.UsedLorebookEntry) -> Unit)? = null,
    onModeClick: ((me.rerere.ai.ui.UsedMode) -> Unit)? = null,
    onMemoryClick: ((me.rerere.ai.ui.UsedMemory) -> Unit)? = null,
    onTypingStateChange: (Boolean) -> Unit = {},
    selecting: Boolean = false,
    selectedItems: MutableList<Uuid> = mutableStateListOf(),
    shownTranscriptions: MutableSet<String>,
    // 手动为指定 Audio 重新发起 ASR（首次 ASR 失败时长按菜单"转文字"使用）
    onManualTranscribe: (nodeId: Uuid, audioUrl: String) -> Unit = { _, _ -> },
    /** 点击用户消息中的引用卡片跳转被引用的原消息（messageId） */
    onJumpToMessage: (String) -> Unit = {},
    /** 当前回合实时活动状态（Harness 事件优先 > Provider 进度）；为 null 时完全由消息推导 */
    liveActivity: ActivityEvent? = null,
    /** 当前回合完整活动事件列表（时间线） */
    activityEvents: List<ActivityEvent> = emptyList(),
) {
    val settings = LocalSettings.current
    val navController = LocalNavController.current
    val effectiveDisplay = settings.getEffectiveDisplaySetting(assistant)
    val textStyle = LocalTextStyle.current.copy(
        fontSize = LocalTextStyle.current.fontSize * effectiveDisplay.fontSizeRatio,
        lineHeight = LocalTextStyle.current.lineHeight * effectiveDisplay.fontSizeRatio
    )
    val configuration = LocalConfiguration.current
    val wechatMode = effectiveDisplay.wechatMode

    // WeChat mode: max width is screen width minus avatar(40) and margins
    val maxBubbleWidth = if (wechatMode) {
        (configuration.screenWidthDp - 88).dp
    } else {
        (configuration.screenWidthDp * 0.85f).dp
    }

    var showActionsSheet by remember { mutableStateOf(false) }
    var showSelectCopySheet by remember { mutableStateOf(false) }
    var showTimelineSheet by remember { mutableStateOf(false) }
    var initialTimelineExpandedType by remember { mutableStateOf<ActivityType?>(null) }
    var actionsExpanded by remember { mutableStateOf(false) }
    var showUserToolbar by remember { mutableStateOf(false) }

    // ✨ 语音消息长按操作表：当前目标（按 audioUrl 定位 Audio Part）
    var voiceActionTarget by remember(group) { mutableStateOf<VoiceActionTarget?>(null) }

    // ✨ Pass autoCloseThinking to activity state derivation
    val derivedState = deriveActivityState(
        group.allParts,
        loading && isLastTurn,
        effectiveDisplay.autoCloseThinking
    )
    // 实时活动优先级：存在可展示的 Harness/Provider 活动事件时覆盖消息推导结果。
    // 这样思考胶囊（由 ReasoningContent 单独渲染）与工具/思考的已完成聚合逻辑均不受影响；
    // 展示流变 null 后自动回退到 derivedState。
    // 注意 liveActivity 来自 ActivityTracker.displayActivity，事件不一定仍在运行——快速工具会在
    // 最短展示时长内继续留在胶囊上（状态已是 COMPLETED），所以这里只判非空，不再判 isRunning。
    val activityState = if (loading && isLastTurn && liveActivity != null) {
        ActivityState.LiveActivity(liveActivity)
    } else {
        derivedState
    }
    val timelineEntries = mergeTimelineEntries(buildTimelineEntries(group.allParts), activityEvents)

    // Current focused/clicked node for actions
    var selectedNode by remember(group) { mutableStateOf<MessageNode?>(null) }

    val actionTargetNode = selectedNode ?: remember(group) {
        group.filteredNodes
            .asReversed()
            .firstOrNull { node ->
                node.currentMessage.parts.any { part ->
                    part is UIMessagePart.Text || part is UIMessagePart.Reasoning || part is UIMessagePart.Thinking
                }
            }
            ?: group.filteredNodes.lastOrNull()
            ?: group.lastNode
    }

    val onAvatarClick = {
        assistant?.id?.let { id ->
            navController.navigate(Screen.AssistantDetail(id = id.toString()))
        }
        Unit
    }

    ProvideTextStyle(textStyle) {
        when (group.role) {
            MessageRole.USER -> {
                // camera_capture 工具注入的 user 图片消息（用于让 AI 看到照片）不在用户侧渲染，
                // 照片会在 AI 的工具结果区域展示。
                val isCameraCaptureInjected = group.nodes.any { node ->
                    node.currentMessage.parts.any { part ->
                        part is UIMessagePart.Text &&
                            (part.metadata?.get("camera_capture_injected")?.jsonPrimitiveOrNull?.contentOrNull == "true")
                    }
                }
                if (isCameraCaptureInjected) return@ProvideTextStyle

                val context = androidx.compose.ui.platform.LocalContext.current
                UserMessageTurn(
                    group = group,
                    assistant = assistant,
                    isLastTurn = isLastTurn,
                    maxWidth = maxBubbleWidth,
                    showToolbar = showUserToolbar,
                    onToggleToolbar = {
                        selectedNode = it
                        showUserToolbar = !showUserToolbar
                    },
                    onBubbleClick = { node ->
                        selectedNode = node
                        if (wechatMode) {
                            showActionsSheet = true
                        } else {
                            showUserToolbar = !showUserToolbar
                        }
                    },
                    onCopy = {
                        val node = selectedNode ?: group.lastNode
                        context.copyMessageToClipboard(node.currentMessage)
                    },
                    onRegenerate = {
                        val node = selectedNode ?: group.lastNode
                        onRegenerate(node)
                    },
                    onOpenMenu = { showActionsSheet = true },
                    showRegenerate = showRegenerate,
                    wechatMode = wechatMode,
                    userAvatar = effectiveDisplay.userAvatar,
                    userNickname = effectiveDisplay.userNickname,
                    selecting = selecting,
                    selectedItems = selectedItems,
                    shownTranscriptions = shownTranscriptions,
                    onAudioLongClick = { node, audio ->
                        voiceActionTarget = VoiceActionTarget(node, audio)
                    },
                    onJumpToMessage = onJumpToMessage,
                    modifier = modifier
                )
            }

            MessageRole.ASSISTANT -> {
                AssistantMessageTurn(
                    group = group,
                    assistant = assistant,
                    model = model,
                    activityState = activityState,
                    loading = loading && isLastTurn,
                    isLastTurn = isLastTurn,
                    actionsExpanded = actionsExpanded,
                    maxWidth = maxBubbleWidth,
                    showTokenUsage = effectiveDisplay.showTokenUsage,
                    showAssistantBubbles = effectiveDisplay.showAssistantBubbles,
                    onCitationClick = onCitationClick,
                    onActivityPillClick = { type ->
                        initialTimelineExpandedType = type
                        showTimelineSheet = true
                    },
                    onBubbleClick = { node ->
                        selectedNode = node
                        if (wechatMode || isLastTurn) {
                            showActionsSheet = true
                        } else {
                            actionsExpanded = !actionsExpanded
                        }
                    },
                    onAvatarClick = onAvatarClick,
                    onRegenerate = { onRegenerate(group.lastNode) },
                    onUpdate = onUpdate,
                    onOpenActionSheet = { showActionsSheet = true },
                    showRegenerate = showRegenerate,
                    onEditLorebookEntry = onEditLorebookEntry,
                    onModeClick = onModeClick,
                    onMemoryClick = onMemoryClick,
                    wechatMode = wechatMode,
                    onTypingStateChange = onTypingStateChange,
                    selecting = selecting,
                    selectedItems = selectedItems,
                    shownTranscriptions = shownTranscriptions,
                    onAudioLongClick = { node, audio ->
                        voiceActionTarget = VoiceActionTarget(node, audio)
                    },
                    modifier = modifier
                )
            }

            else -> { /* System messages not rendered */
            }
        }
    }

    // Sheets
    if (showTimelineSheet) {
        ActivityTimelineSheet(
            entries = timelineEntries,
            onDismissRequest = { showTimelineSheet = false },
            initialExpandedType = initialTimelineExpandedType,
            assistantId = assistant?.id?.toString()
        )
    }

    if (showActionsSheet) {
        ChatMessageActionsSheet(
            message = actionTargetNode.currentMessage,
            onEdit = { onEdit(actionTargetNode) },
            onDelete = { onDelete(actionTargetNode) },
            onShare = { onShare(actionTargetNode) },
            onQuote = { onQuote(actionTargetNode) },
            model = model,
            onSelectAndCopy = { showSelectCopySheet = true },
            onDismissRequest = { showActionsSheet = false }
        )
    }

    if (showSelectCopySheet) {
        ChatMessageCopySheet(
            message = actionTargetNode.currentMessage,
            onDismissRequest = { showSelectCopySheet = false }
        )
    }

    // ✨ 语音消息长按操作表
    val voiceTarget = voiceActionTarget
    if (voiceTarget != null) {
        val transcription = voiceTarget.audio.metadata?.get(AudioToTextTransformer.METADATA_TRANSCRIPTION)
            ?.jsonPrimitiveOrNull
            ?.contentOrNull
            ?.takeIf { it.isNotBlank() }
        val isTranscriptionShown = voiceTarget.audio.url in shownTranscriptions
        VoiceMessageActionsSheet(
            target = voiceTarget,
            showTranscription = isTranscriptionShown,
            onSelectMode = { node ->
                voiceActionTarget = null
                selectedItems.clear()
                selectedItems.add(node.id)
                // 通知父组件进入多选模式：复用 onShare 语义（ChatList 里 onShare 实现就是进入多选）
                onShare(node)
            },
            onDelete = { node ->
                voiceActionTarget = null
                onDelete(node)
            },
            onQuote = { node ->
                voiceActionTarget = null
                onQuote(node)
            },
            onToggleTranscription = {
                if (transcription == null) {
                    // 优化1：首次 ASR 失败时（metadata 无转写）手动重新发起一次 ASR
                    onManualTranscribe(voiceTarget.node.id, voiceTarget.audio.url)
                } else if (isTranscriptionShown) {
                    shownTranscriptions.remove(voiceTarget.audio.url)
                } else {
                    shownTranscriptions.add(voiceTarget.audio.url)
                }
                voiceActionTarget = null
            },
            onDismiss = { voiceActionTarget = null }
        )
    }
}

@Composable
private fun WeChatRegenerateButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(androidx.compose.foundation.shape.CircleShape)
            .clickable(onClick = onClick)
            .padding(8.dp),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = "Regenerate",
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
        )
    }
}

/**
 * 用户消息 turn 内部的单个渲染条目：文本 或 语音，统一按顺序混排。
 */
private sealed class UserRenderItem {
    abstract val node: MessageNode
    /** 是否是 turn 内的首个渲染条目（用于 BubblePosition.FIRST） */
    abstract val isFirstInTurn: Boolean
    /** 是否是 turn 内的最后个渲染条目（用于 BubblePosition.LAST / regenerate 按钮） */
    abstract val isLastInTurn: Boolean
    /** turn 内总条目数（用于判断 SINGLE） */
    abstract val totalInTurn: Int

    data class TextItem(
        override val node: MessageNode,
        val part: UIMessagePart.Text,
        /** 该 node 携带的引用（旧数据/未引用为 null）；渲染为可点击跳转的引用卡片 */
        val quotePart: UIMessagePart.Quote?,
        override val isFirstInTurn: Boolean,
        override val isLastInTurn: Boolean,
        override val totalInTurn: Int,
    ) : UserRenderItem()

    data class AudioItem(
        override val node: MessageNode,
        val part: UIMessagePart.Audio,
        /** 该 node 携带的引用（旧数据/未引用为 null）；渲染为可点击跳转的引用卡片 */
        val quotePart: UIMessagePart.Quote?,
        override val isFirstInTurn: Boolean,
        override val isLastInTurn: Boolean,
        override val totalInTurn: Int,
    ) : UserRenderItem()
}

/**
 * 引用卡片（微信样式）：左竖线 + 发送者名 + 内容预览。
 * 长内容仅显示前 2 行（省略号截断），点击跳转被引用的原消息。
 * 使用主题语义色，深浅色模式自动适配。
 */
@Composable
private fun QuoteRefCard(
    quote: UIMessagePart.Quote,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
    ) {
        Row {
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .fillMaxHeight()
                    .padding(vertical = 6.dp)
                    .background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small)
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Text(
                    text = quote.senderName,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = quote.displayContent ?: quote.content,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * User message turn - right-aligned stacked bubbles.
 * 同一 turn 内的 Text / Audio 按 node 顺序 + part 原始顺序混合渲染，不再文字和语音分离。
 */
@Composable
private fun UserMessageTurn(
    group: MessageTurnGroup,
    assistant: Assistant?,
    isLastTurn: Boolean,
    maxWidth: androidx.compose.ui.unit.Dp,
    showToolbar: Boolean,
    onToggleToolbar: (MessageNode) -> Unit,
    onBubbleClick: (MessageNode) -> Unit,
    onCopy: () -> Unit,
    onRegenerate: () -> Unit,
    onOpenMenu: () -> Unit,
    showRegenerate: Boolean,
    wechatMode: Boolean,
    userAvatar: Avatar,
    userNickname: String,
    selecting: Boolean,
    selectedItems: MutableList<Uuid>,
    shownTranscriptions: MutableSet<String>,
    onAudioLongClick: (node: MessageNode, audio: UIMessagePart.Audio) -> Unit,
    /** 点击引用卡片跳转被引用的原消息（messageId），由 ChatPage 触发分页窗口切换与定位滚动 */
    onJumpToMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val navController = LocalNavController.current
    // 微信模式气泡：浅色沿用微信原生配色，深色切换为对应的深色配色，避免白底黑字在深色主题下刺眼
    val isDarkMode = me.rerere.rikkahub.ui.theme.LocalDarkMode.current
    val wechatBubbleColor = if (wechatMode) {
        if (isDarkMode) WeChatUserGreenDark else WeChatUserGreen
    } else null
    val wechatBubbleContentColor = if (wechatMode) {
        if (isDarkMode) WeChatTextDark else WeChatTextBlack
    } else null

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.Top
    ) {
        Column(
            modifier = Modifier.weight(1f, fill = false),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(if (wechatMode) 12.dp else 2.dp)
        ) {
            // 用户发的图片不再单独铺 FlowRow：附件 md 链接（![image](file://...)）已拼进 Text part，
            // 由下方 MarkdownBlock 统一渲染成气泡内大图。用户消息通过 LocalMarkdownImageMaxWidth 约束宽度。

            // 用户发送的附件（Document part）——按现有 Image 的同款模式在文字气泡之上铺一行，
            // 用现成 DocumentChip 只读展示（不传 onRemove），让用户能在对话列表里看到自己刚发的文件。
            val allDocuments = group.nodes.flatMap { node ->
                node.currentMessage.parts.filterIsInstance<UIMessagePart.Document>()
            }
            if (allDocuments.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    allDocuments.fastForEach { doc ->
                        me.rerere.rikkahub.ui.components.ui.DocumentChip(
                            fileName = doc.fileName,
                            mimeType = doc.mime
                        )
                    }
                }
            }

            // ✨ 混合渲染：按 node 顺序 + part 原始顺序，把 Text 和 Audio 展平成统一的渲染条目列表
            val renderItems = remember(group.filteredNodes, assistant) {
                val flat = mutableListOf<UserRenderItem>()
                group.filteredNodes.forEachIndexed { _, node ->
                    val quotePart = node.currentMessage.parts
                        .filterIsInstance<UIMessagePart.Quote>()
                        .firstOrNull()
                    var firstPartInNode = true
                    node.currentMessage.parts.forEach { part ->
                        when (part) {
                            is UIMessagePart.Text -> {
                                // 每个 node 的首个渲染项前显示该 node 自己的引用卡片
                                val quote = if (firstPartInNode) quotePart else null
                                firstPartInNode = false
                                flat += UserRenderItem.TextItem(
                                    node = node,
                                    part = part,
                                    quotePart = quote,
                                    isFirstInTurn = false,
                                    isLastInTurn = false,
                                    totalInTurn = 0
                                )
                            }
                            is UIMessagePart.Audio -> {
                                // 语音消息同样支持引用卡片显示
                                val quote = if (firstPartInNode) quotePart else null
                                firstPartInNode = false
                                flat += UserRenderItem.AudioItem(
                                    node = node,
                                    part = part,
                                    quotePart = quote,
                                    isFirstInTurn = false,
                                    isLastInTurn = false,
                                    totalInTurn = 0
                                )
                            }
                            else -> Unit
                        }
                    }
                }
                val total = flat.size
                flat.mapIndexed { index, item ->
                    val first = index == 0
                    val last = index == flat.lastIndex
                    when (item) {
                        is UserRenderItem.TextItem -> item.copy(
                            isFirstInTurn = first,
                            isLastInTurn = last,
                            totalInTurn = total
                        )
                        is UserRenderItem.AudioItem -> item.copy(
                            isFirstInTurn = first,
                            isLastInTurn = last,
                            totalInTurn = total
                        )
                    }
                }
            }

            renderItems.forEach { item ->
                val node = item.node
                val position = if (wechatMode) BubblePosition.SINGLE else when {
                    item.totalInTurn == 1 -> BubblePosition.SINGLE
                    item.isFirstInTurn -> BubblePosition.FIRST
                    item.isLastInTurn -> BubblePosition.LAST
                    else -> BubblePosition.MIDDLE
                }
                Row(
                    verticalAlignment = if (wechatMode) Alignment.Top else Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.End
                ) {
                    // 微信模式：turn 内最后一个条目（任何类型）都显示刷新按钮
                    // 普通模式：仅 turn 内最后一个条目是语音消息时才显示刷新按钮（其他消息类型点气泡会从底部弹出刷新按钮）
                    val showSideRegenerate = when {
                        wechatMode -> item.isLastInTurn && showRegenerate
                        item is UserRenderItem.AudioItem -> item.isLastInTurn && showRegenerate
                        else -> false
                    }
                    if (showSideRegenerate) {
                        WeChatRegenerateButton(
                            onClick = onRegenerate,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }

                    when (item) {
                        is UserRenderItem.TextItem -> {
                            GroupedMessageBubble(
                                position = position,
                                role = BubbleRole.USER,
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .widthIn(max = maxWidth),
                                containerColor = if (wechatMode) wechatBubbleColor else null,
                                contentColor = if (wechatMode) wechatBubbleContentColor else null,
                                onClick = {
                                    if (selecting) {
                                        if (node.id in selectedItems) selectedItems.remove(node.id)
                                        else selectedItems.add(node.id)
                                    } else {
                                        onBubbleClick(node)
                                    }
                                }
                            ) {
                                // 引用卡片（微信样式）：长内容截断省略，点击跳转原消息
                                item.quotePart?.let { q ->
                                    QuoteRefCard(
                                        quote = q,
                                        onClick = {
                                            val targetId = q.messageId
                                            if (!targetId.isNullOrBlank()) onJumpToMessage(targetId)
                                        },
                                        modifier = Modifier
                                            .widthIn(max = maxWidth)
                                            .padding(bottom = 4.dp)
                                    )
                                }
                                // 用户消息里拼接的附件 md 图（![image](file://...)）按微信发图宽度约束，
                                // 与 wechatMode 无关——普通模式同样要避免撑满气泡的超大图。
                                CompositionLocalProvider(LocalMarkdownImageMaxWidth provides 200.dp) {
                                    MarkdownBlock(
                                        content = item.part.text.replaceRegexes(
                                            assistant = assistant,
                                            scope = AssistantAffectScope.USER,
                                            visual = true,
                                        ),
                                        onClickCitation = {}
                                    )
                                }
                            }
                        }

                        is UserRenderItem.AudioItem -> {
                            val audio = item.part
                            val durationMs = audio.metadata?.get(AudioToTextTransformer.METADATA_DURATION_MS)
                                ?.jsonPrimitiveOrNull?.longOrNull ?: 0L
                            val transcription = audio.metadata?.get(AudioToTextTransformer.METADATA_TRANSCRIPTION)
                                ?.jsonPrimitiveOrNull?.contentOrNull
                               ?.let { removeVoiceMessageMarkerForDisplay(it) }
                                ?.takeIf { it.isNotBlank() }
                            val audioBubble = @Composable {
                                VoiceMessageBubble(
                                    audioUrl = audio.url,
                                    durationMs = durationMs,
                                    isUser = true,
                                    selecting = selecting,
                                    onClick = {
                                        if (selecting) {
                                            if (node.id in selectedItems) selectedItems.remove(node.id)
                                            else selectedItems.add(node.id)
                                        }
                                    },
                                    onLongClick = {
                                        onAudioLongClick(node, audio)
                                    },
                                    showTranscription = audio.url in shownTranscriptions,
                                    transcription = transcription,
                                    containerColor = (wechatBubbleColor ?: MaterialTheme.colorScheme.primaryContainer),
                                    contentColor = (wechatBubbleContentColor ?: MaterialTheme.colorScheme.onPrimaryContainer),
                                    modifier = Modifier
                                        .widthIn(max = maxWidth)
                                )
                            }
                            if (item.quotePart != null) {
                                Column(
                                    modifier = Modifier.weight(1f, fill = false),
                                    horizontalAlignment = Alignment.End
                                ) {
                                    QuoteRefCard(
                                        quote = item.quotePart,
                                        onClick = {
                                            val targetId = item.quotePart.messageId
                                            if (!targetId.isNullOrBlank()) onJumpToMessage(targetId)
                                        },
                                        modifier = Modifier
                                            .widthIn(max = maxWidth)
                                            .padding(bottom = 4.dp)
                                    )
                                    audioBubble()
                                }
                            } else {
                                audioBubble()
                            }
                        }
                    }

                    if (wechatMode) {
                        Spacer(Modifier.width(8.dp))
                        UIAvatar(
                            name = userNickname,
                            value = userAvatar,
                            modifier = Modifier
                                .size(40.dp)
                                .padding(top = 2.dp),
                            onClick = {
                                navController.navigate(Screen.SettingUserProfile)
                            }
                        )
                    }

                    if (selecting) {
                        Checkbox(
                            checked = node.id in selectedItems,
                            onCheckedChange = {
                                if (it) selectedItems.add(node.id)
                                else selectedItems.remove(node.id)
                            },
                            colors = CheckboxDefaults.colors(
                                checkedColor = MaterialTheme.colorScheme.primary,
                                uncheckedColor = MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                }
            }

            // Toolbar
            AnimatedVisibility(
                visible = showToolbar,
                enter = expandVertically(animationSpec = spring(dampingRatio = 0.8f, stiffness = 400f)) + fadeIn(),
                exit = shrinkVertically(animationSpec = spring(dampingRatio = 0.8f, stiffness = 400f)) + fadeOut()
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .clickable { onCopy() }
                            .padding(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (showRegenerate) {
                        Box(
                            modifier = Modifier
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .clickable { onRegenerate() }
                                .padding(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Regenerate",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .clickable { onOpenMenu() }
                            .padding(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreHoriz,
                            contentDescription = "More Options",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

/**
 * Assistant 消息 turn 内部的单个渲染条目：Text / Reasoning / Audio，统一按顺序混排。
 */
private sealed class AssistantRenderItem {
    abstract val node: MessageNode
    abstract val isFirstInTurn: Boolean
    abstract val isLastInTurn: Boolean
    abstract val totalInTurn: Int

    data class TextItem(
        override val node: MessageNode,
        val part: UIMessagePart.Text,
        override val isFirstInTurn: Boolean,
        override val isLastInTurn: Boolean,
        override val totalInTurn: Int,
    ) : AssistantRenderItem()

    data class ReasoningItem(
        override val node: MessageNode,
        val part: UIMessagePart.Reasoning,
        override val isFirstInTurn: Boolean,
        override val isLastInTurn: Boolean,
        override val totalInTurn: Int,
        // B 方案：true 表示这是工具循环之后产生的补充思考，展平时保留在原位（不提到队首）
        var isPostToolReasoning: Boolean = false,
    ) : AssistantRenderItem()

    data class AudioItem(
        override val node: MessageNode,
        val part: UIMessagePart.Audio,
        override val isFirstInTurn: Boolean,
        override val isLastInTurn: Boolean,
        override val totalInTurn: Int,
    ) : AssistantRenderItem()

    /** camera_capture 工具拍摄的照片，直接在 AI 回复气泡中展示 */
    data class CameraCaptureImageItem(
        override val node: MessageNode,
        val imagePath: String,
        override val isFirstInTurn: Boolean,
        override val isLastInTurn: Boolean,
        override val totalInTurn: Int,
    ) : AssistantRenderItem()

    /** print_content 打印任务卡片：实时状态 + 确认/取消操作 */
    data class PrintTaskItem(
        override val node: MessageNode,
        val taskId: String,
        override val isFirstInTurn: Boolean,
        override val isLastInTurn: Boolean,
        override val totalInTurn: Int,
    ) : AssistantRenderItem()

    /** share_episode 电台分享卡片：挂在 AI 消息的 ToolCall 上（必渲染），播放/暂停 + 跳转节目详情 */
    data class RadioShareItem(
        override val node: MessageNode,
        val episodeId: String,
        override val isFirstInTurn: Boolean,
        override val isLastInTurn: Boolean,
        override val totalInTurn: Int,
    ) : AssistantRenderItem()

    /** 通用后台任务卡片：挂在 ToolResult（task_id）上，状态唯一来源 background_tasks 表 */
    data class BackgroundTaskItem(
        override val node: MessageNode,
        val taskId: String,
        override val isFirstInTurn: Boolean,
        override val isLastInTurn: Boolean,
        override val totalInTurn: Int,
    ) : AssistantRenderItem()

    /** 中断提示：流式生成被用户中断的最后一条 ASSISTANT 消息（interrupted 标记）显示「已停止」 */
    data class InterruptedHintItem(
        override val node: MessageNode,
        override val isFirstInTurn: Boolean,
        override val isLastInTurn: Boolean,
        override val totalInTurn: Int,
    ) : AssistantRenderItem()
}

/**
 * Assistant message turn - name + avatar at top, activity pill, stacked bubbles.
 * 同一 turn 内的 Text / Reasoning / Audio 按 node 顺序 + part 原始顺序混合渲染。
 */
@Composable
private fun AssistantMessageTurn(
    group: MessageTurnGroup,
    assistant: Assistant?,
    model: Model?,
    activityState: ActivityState,
    loading: Boolean,
    isLastTurn: Boolean,
    actionsExpanded: Boolean,
    maxWidth: androidx.compose.ui.unit.Dp,
    showTokenUsage: Boolean,
    showAssistantBubbles: Boolean,
    onCitationClick: (String) -> Unit,
    onActivityPillClick: (ActivityType?) -> Unit,
    onBubbleClick: (MessageNode) -> Unit,
    onAvatarClick: () -> Unit,
    onRegenerate: () -> Unit,
    onUpdate: (MessageNode) -> Unit,
    onOpenActionSheet: () -> Unit,
    showRegenerate: Boolean,
    onEditLorebookEntry: ((me.rerere.ai.ui.UsedLorebookEntry) -> Unit)?,
    onModeClick: ((me.rerere.ai.ui.UsedMode) -> Unit)?,
    onMemoryClick: ((me.rerere.ai.ui.UsedMemory) -> Unit)?,
    wechatMode: Boolean,
    onTypingStateChange: (Boolean) -> Unit = {},
    selecting: Boolean = false,
    selectedItems: MutableList<Uuid> = mutableStateListOf(),
    shownTranscriptions: MutableSet<String>,
    onAudioLongClick: (node: MessageNode, audio: UIMessagePart.Audio) -> Unit,
    modifier: Modifier = Modifier
) {
    val settings = LocalSettings.current
    val effectiveDisplay = settings.getEffectiveDisplaySetting(assistant)
    val showIcon = effectiveDisplay.showModelIcon
    val showModelName = effectiveDisplay.showModelName
    val showName = showModelName && (!isLastTurn || !loading) && !wechatMode
    val nameAlpha by animateFloatAsState(
        targetValue = if (showName) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 350f),
        label = "assistant_name_alpha"
    )

    val avatarName = assistant?.name?.ifEmpty { null } ?: model?.displayName ?: "Assistant"
    val avatarValue = assistant?.avatar ?: Avatar.Dummy
    val hasInterestingActivity = activityState !is ActivityState.Hidden && !wechatMode

    // 微信模式气泡：浅色为微信白底黑字，深色切换为深灰底浅色字
    val isDarkMode = me.rerere.rikkahub.ui.theme.LocalDarkMode.current
    val wechatBubbleColor = if (wechatMode) {
        if (isDarkMode) WeChatAiDark else WeChatAiWhite
    } else null
    val wechatBubbleContentColor = if (wechatMode) {
        if (isDarkMode) WeChatTextDark else WeChatTextBlack
    } else null

    // ✨ 混合渲染：按 node 顺序 + part 原始顺序，展平 Text / Reasoning / Audio
    val renderItems: List<AssistantRenderItem> = remember(
        group.filteredNodes,
        wechatMode,
        effectiveDisplay.autoCloseThinking
    ) {
        var flat = mutableListOf<AssistantRenderItem>()
        // 后台任务卡片按 taskId 去重（turn 内）：任务创建返回与后续 get_background_task 查询结果
        // 都携带 task_id，卡片本身订阅 DB 实时状态，同一任务只保留首张（即创建时那张）即可，
        // 避免多次查询渲染出重复卡片。
        val seenBackgroundTaskIds = mutableSetOf<String>()
        // B 方案：标记「已出现过工具」。工具循环之后模型产生的补充思考属于真实执行时间线，
        // 保留在原位（下方）；只有「工具之前的开头思考」才在展平后统一提到队首，
        // 修正 <think> 落在文本中后段被挤到正文下方的情况。
        var seenToolCallOrResult = false
        group.filteredNodes.forEach { node ->
            node.currentMessage.parts.forEach { part ->
                when (part) {
                    is UIMessagePart.Text -> {
                        if (part.text.isNotBlank()) {
                            flat += AssistantRenderItem.TextItem(
                                node = node, part = part,
                                isFirstInTurn = false, isLastInTurn = false, totalInTurn = 0
                            )
                        }
                    }
                    is UIMessagePart.Reasoning -> {
                        if (!effectiveDisplay.autoCloseThinking && !wechatMode && part.reasoning.isNotBlank()) {
                            flat += AssistantRenderItem.ReasoningItem(
                                node = node, part = part,
                                isFirstInTurn = false, isLastInTurn = false, totalInTurn = 0
                            ).also {
                                // 工具之后才出现的思考属于补充思考，展平时不提到队首（保留真实时间线）
                                it.isPostToolReasoning = seenToolCallOrResult
                            }
                        }
                    }
                    is UIMessagePart.Audio -> {
                        flat += AssistantRenderItem.AudioItem(
                            node = node, part = part,
                            isFirstInTurn = false, isLastInTurn = false, totalInTurn = 0
                        )
                    }
                    is UIMessagePart.ToolCall -> {
                        seenToolCallOrResult = true
                        // share_episode 工具：电台分享卡片挂在 AI 消息的 ToolCall 上（assistant 消息必然渲染，
                        // 不依赖 TOOL 结果消息的可见性）；卡片自行校验节目与音频可用性。
                        // Radio 工具经 call_radio_tool 二段式执行（见 RadioAgentTools.kt），需同时识别两种挂载形式
                        val shareEpisodeId = extractRadioShareEpisodeId(part.toolName, part.arguments)
                        if (!shareEpisodeId.isNullOrBlank()) {
                            flat += AssistantRenderItem.RadioShareItem(
                                node = node,
                                episodeId = shareEpisodeId,
                                isFirstInTurn = false, isLastInTurn = false, totalInTurn = 0
                            )
                        }
                    }
                    is UIMessagePart.ToolResult -> {
                        seenToolCallOrResult = true
                        // camera_capture 工具：把拍下来的照片直接渲染在 AI 回复气泡里
                        if (part.toolName == "camera_capture") {
                            val contentObj = part.content as? JsonObject
                            val success = contentObj?.get("success")?.jsonPrimitiveOrNull?.contentOrNull == "true"
                            val imagePath = contentObj?.get("image_path")?.jsonPrimitiveOrNull?.contentOrNull
                            if (success && !imagePath.isNullOrBlank()) {
                                flat += AssistantRenderItem.CameraCaptureImageItem(
                                    node = node,
                                    imagePath = imagePath,
                                    isFirstInTurn = false, isLastInTurn = false, totalInTurn = 0
                                )
                            }
                        }
                        // print_content 工具：渲染打印任务卡片（状态实时来自 PrintTaskManager）
                        if (part.toolName == "print_content") {
                            val contentObj = part.content as? JsonObject
                            val taskId = contentObj?.get("task_id")?.jsonPrimitiveOrNull?.contentOrNull
                            if (!taskId.isNullOrBlank()) {
                                flat += AssistantRenderItem.PrintTaskItem(
                                    node = node,
                                    taskId = taskId,
                                    isFirstInTurn = false, isLastInTurn = false, totalInTurn = 0
                                )
                            }
                        }
                        // 通用后台任务卡片：create 类工具返回顶层 task_id（call_radio_tool 二段式）；
                        // get_background_task 返回嵌套 task 摘要。print_content 有专属卡片故跳过。
                        // 状态唯一来源 background_tasks 表（与 Agent 查询同源，UI 与 Agent 不矛盾）。
                        // task_id 必须是 UUID 才挂载：agent_task_manager 等工具返回的数字型
                        // task_id 属于其他任务体系，查不到记录会渲染出误导性的占位卡片。
                        // turn 内按 taskId 去重：同一任务只渲染首张卡片，重复查询不再追加。
                        if (part.toolName != "print_content" && part.toolName != "camera_capture") {
                            val contentObj = part.content as? JsonObject
                            val nestedTask = contentObj?.get("task") as? JsonObject
                            val backgroundTaskId =
                                contentObj?.get("task_id")?.jsonPrimitiveOrNull?.contentOrNull
                                    ?: nestedTask?.get("task_id")?.jsonPrimitiveOrNull?.contentOrNull
                            val validTaskId = backgroundTaskId
                                ?.takeIf { BackgroundTaskRules.isBackgroundTaskId(it) }
                            if (validTaskId != null && seenBackgroundTaskIds.add(validTaskId)) {
                                flat += AssistantRenderItem.BackgroundTaskItem(
                                    node = node,
                                    taskId = validTaskId,
                                    isFirstInTurn = false, isLastInTurn = false, totalInTurn = 0
                                )
                            }
                        }
                    }
                    else -> Unit
                }
            }
            // 中断提示：该节点的当前消息被用户中断（interrupted 标记随消息持久化，重进会话仍显示）
            if (node.currentMessage.role == me.rerere.ai.core.MessageRole.ASSISTANT &&
                node.currentMessage.interrupted
            ) {
                flat += AssistantRenderItem.InterruptedHintItem(
                    node = node,
                    isFirstInTurn = false, isLastInTurn = false, totalInTurn = 0
                )
            }
        }
        // B 方案：把「开头思考」（非补充思考）统一提到队首，修正 <think> 落在正文之后被挤到下方的情况；
        // 补充思考（isPostToolReasoning）保持在原位，保留工具循环的真实执行时间线。
        val leadingReasoning =
            flat.filterIsInstance<AssistantRenderItem.ReasoningItem>().filter { !it.isPostToolReasoning }
        if (leadingReasoning.isNotEmpty()) {
            val rest = flat.filter { it !is AssistantRenderItem.ReasoningItem || it.isPostToolReasoning }
            flat = (leadingReasoning + rest).toMutableList()
        }
        val total = flat.size
        flat.mapIndexed { index, item ->
            val first = index == 0
            val last = index == flat.lastIndex
            when (item) {
                is AssistantRenderItem.TextItem -> item.copy(isFirstInTurn = first, isLastInTurn = last, totalInTurn = total)
                is AssistantRenderItem.ReasoningItem -> item.copy(isFirstInTurn = first, isLastInTurn = last, totalInTurn = total)
                is AssistantRenderItem.AudioItem -> item.copy(isFirstInTurn = first, isLastInTurn = last, totalInTurn = total)
                is AssistantRenderItem.CameraCaptureImageItem -> item.copy(isFirstInTurn = first, isLastInTurn = last, totalInTurn = total)
                is AssistantRenderItem.PrintTaskItem -> item.copy(isFirstInTurn = first, isLastInTurn = last, totalInTurn = total)
                is AssistantRenderItem.RadioShareItem -> item.copy(isFirstInTurn = first, isLastInTurn = last, totalInTurn = total)
                is AssistantRenderItem.BackgroundTaskItem -> item.copy(isFirstInTurn = first, isLastInTurn = last, totalInTurn = total)
                is AssistantRenderItem.InterruptedHintItem -> item.copy(isFirstInTurn = first, isLastInTurn = last, totalInTurn = total)
            }
        }
    }

    // --- WeChat Mode Dynamics ---
    LaunchedEffect(loading, wechatMode) {
        if (wechatMode) {
            onTypingStateChange(loading)
        } else {
            onTypingStateChange(false)
        }
    }

    val elementSpacing = 4.dp

    @Composable
    fun RenderBubbles(withBubbleContainer: Boolean) {
        renderItems.forEach { item ->
            val node = item.node
            val position = if (wechatMode) BubblePosition.SINGLE else when {
                item.totalInTurn == 1 -> BubblePosition.SINGLE
                item.isFirstInTurn -> BubblePosition.FIRST
                item.isLastInTurn -> BubblePosition.LAST
                else -> BubblePosition.MIDDLE
            }
            Row(
                verticalAlignment = if (wechatMode) Alignment.Top else Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start
            ) {
                if (selecting) {
                    Checkbox(
                        checked = node.id in selectedItems,
                        onCheckedChange = {
                            if (it) selectedItems.add(node.id)
                            else selectedItems.remove(node.id)
                        },
                        colors = CheckboxDefaults.colors(
                            checkedColor = MaterialTheme.colorScheme.primary,
                            uncheckedColor = MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }

                if (wechatMode) {
                    UIAvatar(
                        name = avatarName,
                        modifier = Modifier
                            .size(40.dp)
                            .padding(top = 2.dp),
                        value = avatarValue,
                        onClick = onAvatarClick
                    )
                    Spacer(Modifier.width(8.dp))
                }

                when (item) {
                    is AssistantRenderItem.ReasoningItem -> {
                        ReasoningFlowBlock(
                            content = item.part.reasoning,
                            modifier = if (withBubbleContainer) Modifier
                                .widthIn(max = maxWidth)
                                .padding(vertical = 4.dp)
                            else Modifier.padding(vertical = 4.dp),
                            onClick = {
                                if (selecting) {
                                    if (node.id in selectedItems) selectedItems.remove(node.id)
                                    else selectedItems.add(node.id)
                                } else {
                                    onBubbleClick(node)
                                }
                            }
                        )
                    }

                    is AssistantRenderItem.TextItem -> {
                        val onClickBubble: () -> Unit = {
                            if (selecting) {
                                if (node.id in selectedItems) selectedItems.remove(node.id)
                                else selectedItems.add(node.id)
                            } else {
                                onBubbleClick(node)
                            }
                        }
                        if (withBubbleContainer) {
                            GroupedMessageBubble(
                                position = position,
                                role = BubbleRole.ASSISTANT,
                                modifier = Modifier.widthIn(max = maxWidth),
                                containerColor = if (wechatMode) wechatBubbleColor else null,
                                contentColor = if (wechatMode) wechatBubbleContentColor else null,
                                onClick = onClickBubble
                            ) {
                                MarkdownBlock(
                                    content = item.part.text.replaceRegexes(
                                        assistant = assistant,
                                        scope = AssistantAffectScope.ASSISTANT,
                                        visual = true
                                    ),
                                    onClickCitation = { onCitationClick(it) }
                                )
                            }
                        } else {
                            MarkdownBlock(
                                content = item.part.text.replaceRegexes(
                                    assistant = assistant,
                                    scope = AssistantAffectScope.ASSISTANT,
                                    visual = true
                                ),
                                onClickCitation = { id -> onCitationClick(id) },
                                modifier = Modifier.clickable(onClick = onClickBubble)
                            )
                        }
                    }

                    is AssistantRenderItem.AudioItem -> {
                        val audio = item.part
                        val durationMs = audio.metadata?.get(AudioToTextTransformer.METADATA_DURATION_MS)
                            ?.jsonPrimitiveOrNull?.longOrNull ?: 0L
                        val transcription = audio.metadata?.get(AudioToTextTransformer.METADATA_TRANSCRIPTION)
                            ?.jsonPrimitiveOrNull?.contentOrNull
                            ?.let { removeVoiceMessageMarkerForDisplay(it) }
                            ?.takeIf { it.isNotBlank() }
                        VoiceMessageBubble(
                            audioUrl = audio.url,
                            durationMs = durationMs,
                            isUser = false,
                            selecting = selecting,
                            onClick = {
                                if (selecting) {
                                    if (node.id in selectedItems) selectedItems.remove(node.id)
                                    else selectedItems.add(node.id)
                                }
                            },
                            onLongClick = {
                                onAudioLongClick(node, audio)
                            },
                            showTranscription = audio.url in shownTranscriptions,
                            transcription = transcription,
                            containerColor = (wechatBubbleColor ?: MaterialTheme.colorScheme.surfaceContainerHigh),
                            contentColor = (wechatBubbleContentColor ?: MaterialTheme.colorScheme.onSurface),
                            modifier = Modifier.widthIn(max = maxWidth)
                        )
                    }

                    is AssistantRenderItem.CameraCaptureImageItem -> {
                        // camera_capture 工具拍的照片：用文件路径渲染，支持点击放大
                        if (withBubbleContainer) {
                            GroupedMessageBubble(
                                position = position,
                                role = BubbleRole.ASSISTANT,
                                modifier = Modifier.widthIn(max = maxWidth),
                                containerColor = (wechatBubbleColor ?: MaterialTheme.colorScheme.surfaceContainerHigh),
                                contentColor = (wechatBubbleContentColor ?: MaterialTheme.colorScheme.onSurface),
                                onClick = {
                                    if (!selecting) onBubbleClick(node)
                                }
                            ) {
                                ZoomableAsyncImage(
                                    model = "file://${item.imagePath}",
                                    contentDescription = "AI 拍摄的照片",
                                    modifier = Modifier
                                        .clip(MaterialTheme.shapes.medium)
                                        .height(200.dp)
                                )
                            }
                        } else {
                            ZoomableAsyncImage(
                                model = item.imagePath,
                                contentDescription = "AI 拍摄的照片",
                                modifier = Modifier
                                    .clip(MaterialTheme.shapes.medium)
                                    .height(200.dp)
                                    .clickable { if (!selecting) onBubbleClick(node) }
                            )
                        }
                    }

                    is AssistantRenderItem.PrintTaskItem -> {
                        // 打印任务卡片：自带容器与配色（主题语义色），确认/取消不触发 AI 轮次
                        if (selecting) {
                            // 多选模式下不渲染交互卡片
                        } else {
                            PrintTaskCard(
                                taskId = item.taskId,
                                modifier = Modifier.widthIn(max = maxWidth)
                            )
                        }
                    }

                    is AssistantRenderItem.RadioShareItem -> {
                        // 电台分享卡片：播放/暂停 + 点击跳节目详情（不触发 AI 轮次）
                        if (!selecting) {
                            RadioShareCard(
                                episodeId = item.episodeId,
                                modifier = Modifier.widthIn(max = maxWidth)
                            )
                        }
                    }

                    is AssistantRenderItem.BackgroundTaskItem -> {
                        // 通用后台任务卡片：五态 + 逐句进度，状态来自 DB（不触发 AI 轮次）
                        if (!selecting) {
                            BackgroundTaskCard(
                                taskId = item.taskId,
                                modifier = Modifier.widthIn(max = maxWidth)
                            )
                        }
                    }

                    is AssistantRenderItem.InterruptedHintItem -> {
                        // 中断提示：已生成内容保留，仅停止继续生成
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 2.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Stop,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "已停止生成，以上内容已保留",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    // 整轮没有任何可渲染内容时（例如 AI 主动拨号的那一轮只有一段空白文本 +
    // 内部 call_control 工具调用/结果）整轮不渲染，避免对话列表出现
    // 「只有 AI 头像、没有消息气泡」的空消息。
    if (!loading && renderItems.isEmpty() && activityState is ActivityState.Hidden) {
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = spring(dampingRatio = 0.7f, stiffness = 320f)),
        verticalArrangement = Arrangement.spacedBy(if (wechatMode) 12.dp else if (showAssistantBubbles) elementSpacing else 3.dp)
    ) {
        if (showAssistantBubbles) {
            if (hasInterestingActivity) {
                if (showModelName) {
                    Text(
                        text = avatarName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .graphicsLayer { alpha = nameAlpha }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onAvatarClick
                            )
                    )
                }
                Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(elementSpacing)) {
                    if (showIcon) {
                        UIAvatar(
                            name = avatarName,
                            modifier = Modifier.size(36.dp),
                            value = avatarValue,
                            loading = loading,
                            onClick = onAvatarClick
                        )
                    }
                    ActivityPillRow(
                        state = activityState,
                        onClick = { onActivityPillClick(it) },
                        connectsToBubbleBelow = false,
                        modifier = Modifier.height(36.dp)
                    )
                }
            } else if (!wechatMode) {
                if (showIcon || showModelName) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (showIcon) {
                            UIAvatar(
                                name = avatarName,
                                modifier = Modifier.size(36.dp),
                                value = avatarValue,
                                loading = loading,
                                onClick = onAvatarClick
                            )
                        }
                        if (showModelName) {
                            Text(
                                text = avatarName,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .graphicsLayer { alpha = nameAlpha }
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = onAvatarClick
                                    )
                            )
                        }
                    }
                }
            }

            RenderBubbles(withBubbleContainer = true)
        } else {
            // Non-bubble mode
            if (!wechatMode) {
                if (showIcon || showModelName) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (showIcon) {
                            UIAvatar(
                                name = avatarName,
                                modifier = Modifier.size(36.dp),
                                value = avatarValue,
                                loading = loading,
                                onClick = onAvatarClick
                            )
                        }
                        if (showModelName) {
                            Text(
                                text = avatarName,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .graphicsLayer { alpha = nameAlpha }
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = onAvatarClick
                                    )
                            )
                        }
                    }
                }
                if (activityState !is ActivityState.Hidden) {
                    ActivityPillRow(
                        state = activityState,
                        onClick = { onActivityPillClick(it) },
                        connectsToBubbleBelow = false,
                        modifier = Modifier.height(36.dp)
                    )
                }
            }

            RenderBubbles(withBubbleContainer = false)
        }

        if (showTokenUsage && group.combinedUsage != null && !loading && (!wechatMode || BuildConfig.DEBUG)) {
            TokenStatisticsInline(
                usage = group.combinedUsage!!,
                generationDurationMs = group.combinedGenerationDurationMs
            )
        }

        // 操作按钮（复制/刷新/更多）只有在 AI 正文内容存在时才显示。
        // 仅含思考过程（ReasoningItem）或完全为空时不显示，避免"气泡还没出来按钮先出来了"。
        val hasMainContent = renderItems.any {
            it is AssistantRenderItem.TextItem || it is AssistantRenderItem.AudioItem
        }
        val showActions = !loading && hasMainContent && (isLastTurn || actionsExpanded || (wechatMode && BuildConfig.DEBUG))
        AnimatedVisibility(
            visible = showActions,
            enter = expandVertically(spring(dampingRatio = 0.7f, stiffness = 300f)) + slideInVertically(
                spring(
                    dampingRatio = 0.6f,
                    stiffness = 300f
                )
            ) { -it } + fadeIn(spring(dampingRatio = 0.8f, stiffness = 400f)),
            exit = shrinkVertically(spring(dampingRatio = 0.8f, stiffness = 400f)) + slideOutVertically(
                spring(
                    dampingRatio = 0.8f, stiffness = 500f
                )
            ) { -it } + fadeOut()) {
            val turnTtsText = remember(group) {
                group.filteredNodes
                    .map { it.currentMessage.toContentText() }
                    .filter { it.isNotBlank() }
                    .joinToString(separator = "\n")
            }
            ChatMessageActionButtons(
                message = group.lastNode.currentMessage,
                onRegenerate = onRegenerate,
                node = group.nodeWithMostVersions,
                onUpdate = onUpdate,
                showRegenerate = showRegenerate,
                onOpenActionSheet = onOpenActionSheet,
                onEditLorebookEntry = if (wechatMode && !BuildConfig.DEBUG) null else onEditLorebookEntry,
                onModeClick = if (wechatMode && !BuildConfig.DEBUG) null else onModeClick,
                onMemoryClick = if (wechatMode && !BuildConfig.DEBUG) null else onMemoryClick,
                ttsText = turnTtsText
            )
        }
    }
}

/**
 * ✨ A styled block to show reasoning inline when auto-collapse is disabled.
 */
@Composable
private fun ReasoningFlowBlock(
    content: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {}
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClick = onClick)
            .padding(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Lightbulb,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.secondary
            )
            Text(
                text = stringResource(R.string.chat_activity_thinking), // ✨ Internationalized
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary
            )
        }
        Spacer(Modifier.height(8.dp))
        MarkdownBlock(
            content = content,
            style = LocalTextStyle.current.copy(
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                fontSize = MaterialTheme.typography.bodyMedium.fontSize
            )
        )
    }
}

/**
 * Inline token statistics display.
 */
@Composable
private fun TokenStatisticsInline(
    usage: TokenUsage,
    generationDurationMs: Long?,
    modifier: Modifier = Modifier
) {
    val grayColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
    val tokensPerSecond: Float? =
        generationDurationMs?.let { if (it > 0) (usage.completionTokens / (it / 1000.0)).toFloat() else null }

    Row(
        modifier = modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.ArrowUpward,
                contentDescription = "Sent",
                modifier = Modifier.size(14.dp),
                tint = grayColor
            )
            Text(text = buildString {
                append("${usage.promptTokens.formatNumber()} tokens"); if (usage.cachedTokens > 0) append(
                " (${usage.cachedTokens.formatNumber()} cached)"
            )
            }, style = MaterialTheme.typography.labelSmall, color = grayColor)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Rounded.ArrowDownward,
                contentDescription = "Received",
                modifier = Modifier.size(14.dp),
                tint = grayColor
            )
            Text(
                text = "${usage.completionTokens.formatNumber()} tokens",
                style = MaterialTheme.typography.labelSmall,
                color = grayColor
            )
        }
        if (tokensPerSecond != null && tokensPerSecond > 0) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Bolt,
                    contentDescription = "Speed",
                    modifier = Modifier.size(14.dp),
                    tint = grayColor
                )
                Text(
                    text = "%.1f tok/s".format(tokensPerSecond),
                    style = MaterialTheme.typography.labelSmall,
                    color = grayColor
                )
            }
        }
    }
}

/**
 * 语音消息长按弹出的操作表：多选 / 删除 / 转文字 或 取消转文字
 *
 * @param target 长按的语音消息目标
 * @param showTranscription 当前是否已显示转写文字（决定按钮文字：转文字 vs 取消转文字）
 * @param onSelectMode 开启多选模式
 * @param onDelete 删除该消息
 * @param onToggleTranscription 切换转写显示状态
 * @param onDismiss 关闭弹层
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceMessageActionsSheet(
    target: VoiceActionTarget?,
    showTranscription: Boolean,
    onSelectMode: (MessageNode) -> Unit,
    onDelete: (MessageNode) -> Unit,
    onQuote: (MessageNode) -> Unit,
    onToggleTranscription: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (target == null) return
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = AppShapes.BottomSheet,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 1. 引用回复
            SheetActionCard(
                icon = Icons.Rounded.FormatQuote,
                label = stringResource(R.string.quote),
                onClick = {
                    onQuote(target.node)
                    onDismiss()
                },
                iconTint = MaterialTheme.colorScheme.primary,
                labelColor = MaterialTheme.colorScheme.onSurface
            )

            // 2. 多选
            SheetActionCard(
                icon = Icons.Rounded.SelectAll,
                label = stringResource(R.string.chat_page_multi_select),
                onClick = {
                    onSelectMode(target.node)
                    onDismiss()
                },
                iconTint = MaterialTheme.colorScheme.primary,
                labelColor = MaterialTheme.colorScheme.onSurface
            )

            // 3. 删除
            SheetActionCard(
                icon = Icons.Rounded.DeleteOutline,
                label = stringResource(R.string.delete),
                onClick = {
                    onDelete(target.node)
                    onDismiss()
                },
                destructive = true,
                iconTint = MaterialTheme.colorScheme.error,
                labelColor = MaterialTheme.colorScheme.error
            )

            // 4. 转文字 / 取消转文字
            val hasTranscription = (target.audio.metadata?.get(AudioToTextTransformer.METADATA_TRANSCRIPTION)
                ?.jsonPrimitiveOrNull?.contentOrNull?.isNotBlank() == true)
            if (hasTranscription) {
                val icon = if (showTranscription) Icons.Rounded.VisibilityOff else Icons.Rounded.TextFields
                val labelId = if (showTranscription) R.string.chat_voice_hide_transcription else R.string.chat_voice_transcribe
                SheetActionCard(
                    icon = icon,
                    label = stringResource(labelId),
                    onClick = {
                        onToggleTranscription()
                        onDismiss()
                    },
                    iconTint = if (showTranscription) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.primary,
                    labelColor = if (showTranscription) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.primary
                )
            } else {
                // 无转写内容时 = 首次 ASR 失败 / 尚未完成。允许用户点"转文字"手动重新发起 ASR。
                SheetActionCard(
                    icon = Icons.Rounded.TextFields,
                    label = stringResource(R.string.chat_voice_transcribe),
                    onClick = {
                        onToggleTranscription()
                        onDismiss()
                    },
                    iconTint = MaterialTheme.colorScheme.primary,
                    labelColor = MaterialTheme.colorScheme.primary
                )
            }

            // 底部留白
            Spacer(Modifier.height(8.dp))
        }
    }
}
