package me.rerere.rikkahub.core.data.repository

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import me.rerere.rikkahub.core.data.model.MessageNode
import kotlin.uuid.Uuid

/**
 * 聊天消息浏览窗口模式（Latest / History）。
 *
 * 只描述分页窗口展示的是时间线的哪一段，与会话、发送目标无关：
 * 浏览历史不改变 ChatService 的会话、生成任务、上下文与记忆，也不改变 ChatVM 的发送目标。
 *
 * - [LATEST]：最新消息窗口（`loadInitial` / `injectNewNode` 维护），
 *   含用户在最新窗口内手动上翻分页的情形。
 * - [HISTORY]：以某条消息为中心定位出来的历史窗口
 *   （搜索命中 / 引用卡片跳转，`loadAroundMessage`）。
 */
enum class ChatWindowMode {
    LATEST,
    HISTORY
}

/** 历史窗口的定位来源：搜索命中或引用卡片跳转。只影响 UI 呈现（标题 / 返回行为），不影响发送 */
enum class ChatWindowSource {
    SEARCH,
    QUOTE
}

/**
 * 一次定位请求。[requestId] 每次跳转递增：
 * 同一条消息被重复命中时，ChatList 仍会重新定位滚动（remember 以本对象为 key）。
 */
data class MessageJumpRequest(
    val messageId: String,
    val requestId: Long
)

/**
 * 「返回最新窗口」的执行计划，由 [resolveLatestWindowPlan] 决定。
 */
enum class LatestWindowPlan {
    /** 已是最新窗口且覆盖最新端：无需任何操作 */
    ALREADY_LATEST,

    /**
     * 历史窗口但未被裁剪过最新端（定位目标就在最近节点之内）：
     * 窗口内容已包含最新端，只需清除定位状态，不重载 DB。
     */
    KEEP_WINDOW,

    /**
     * 窗口被裁剪过最新端（历史定位后、或上翻加载超过窗口上限）：
     * 必须以 DB 重建最新窗口，并在同一把锁内叠加内存节点。
     */
    RELOAD_FROM_DB
}

/**
 * 决定「返回最新窗口」需要做什么（纯函数，可单测）。
 *
 * hasNewer=true 时无论何种模式都必须重载：此时窗口不包含最新端，
 * injectNewNode / syncConversationNodes 的缺节点追加都会被跳过，新消息无法进入窗口。
 */
fun resolveLatestWindowPlan(mode: ChatWindowMode, hasNewer: Boolean): LatestWindowPlan = when {
    hasNewer -> LatestWindowPlan.RELOAD_FROM_DB
    mode == ChatWindowMode.LATEST -> LatestWindowPlan.ALREADY_LATEST
    else -> LatestWindowPlan.KEEP_WINDOW
}

/** [ConversationRepository.MessagePaginationManager.restoreLatestWindow] 的结果 */
sealed class ChatWindowRestoreResult {
    /** 本来就是最新窗口，未做任何改动 */
    data object AlreadyLatest : ChatWindowRestoreResult()

    /** 已回到最新窗口（内容已发布到状态流） */
    data class Restored(val state: ConversationRepository.ChatPaginationState.Success) : ChatWindowRestoreResult()

    /** 恢复失败：窗口与状态流原样保留（仍是历史窗口），调用方不得继续发送 */
    data class Failed(val cause: Throwable) : ChatWindowRestoreResult()
}

/** [mergeConversationNodesIntoWindow] 的结果 */
data class ChatWindowMergeResult(
    /** 窗口内容是否发生变化（false 时调用方不应 publish，避免无意义的列表重组） */
    val changed: Boolean,

    /** 追加节点后超出窗口上限，裁掉过最旧节点（调用方据此把 hasOlder 置为 true） */
    val trimmedOldest: Boolean
)

/**
 * 把一个会话的节点合并进当前分页窗口（原地修改 [windowNodes]）。
 * 内存节点同步（syncConversationNodes）与返回最新窗口时的内存叠加共用这一套规则：
 *
 * 1. 按 id 替换：窗口内属于该会话的节点，用 incoming 中的同 id 节点替换（内存版本永远不旧于 DB）。
 * 2. 空壳不覆盖：incoming 节点没有消息内容（会话对象对老节点只加载了元数据）
 *    而窗口内已有内容时，保留窗口内已加载的消息与选中版本。
 * 3. 定位目标版本保持：[jumpTargetMessageId] 所在节点保留指向目标消息的 selectIndex，
 *    避免持久化的选中版本把搜索命中的版本切走。
 * 4. 物理删除：[deletedNodeIds] 中的节点从窗口移除；不在 incoming 中的节点不视为删除
 *    （调用方可能只持有部分加载的快照）。
 * 5. 缺节点追加：仅当 [allowAppend]（窗口覆盖最新端）时，把 incoming 中窗口缺失且有内容的节点
 *    追加进窗口并整体按时间线游标排序；超出 [windowLimit] 时裁掉最旧的节点。
 *
 * 不依赖 Android API，可在纯 JVM 单测中直接覆盖。
 */
fun mergeConversationNodesIntoWindow(
    windowNodes: MutableList<MessageNode>,
    conversationId: Uuid,
    incomingNodes: List<MessageNode>,
    deletedNodeIds: Set<Uuid>,
    jumpTargetMessageId: String?,
    allowAppend: Boolean,
    windowLimit: Int
): ChatWindowMergeResult {
    val normalizedNodes = incomingNodes.map { node -> normalizeNodeTimelineCursor(node) }
    val incomingById = normalizedNodes.associateBy { it.id }
    var changed = false

    for (index in windowNodes.indices) {
        val cached = windowNodes[index]
        if (cached.conversationId != conversationId) continue
        val replacement = incomingById[cached.id] ?: continue
        if (cached == replacement) continue

        // 会话对象对老节点只加载了元数据（messages 为空），
        // 不能用空壳覆盖分页窗口里已加载好消息的节点（例如 loadAroundMessage 的目标节点）。
        val isEmptyReplacement = replacement.messages.isEmpty() && cached.messages.isNotEmpty()
        val merged = if (isEmptyReplacement) {
            replacement.copy(
                messages = cached.messages,
                selectIndex = cached.selectIndex
            )
        } else {
            replacement
        }

        // 搜索跳转场景：若被替换的节点正是目标消息所在节点，
        // 保留 selectIndex 指向目标消息，避免持久化值把显示切到别的版本。
        val targetIndex = jumpTargetMessageId?.let { targetId ->
            merged.messages.indexOfFirst { it.id.toString() == targetId }.takeIf { it >= 0 }
        }
        val finalReplacement = if (targetIndex != null) {
            merged.copy(selectIndex = targetIndex)
        } else {
            merged
        }
        if (finalReplacement != cached) {
            windowNodes[index] = finalReplacement
            changed = true
        }
    }

    val removed = windowNodes.removeAll { cached ->
        cached.conversationId == conversationId && cached.id in deletedNodeIds
    }
    changed = changed || removed

    var trimmedOldest = false
    if (allowAppend) {
        val cachedIds = windowNodes.mapTo(mutableSetOf()) { it.id }
        normalizedNodes
            .asSequence()
            .filter { it.messages.isNotEmpty() && it.id !in cachedIds }
            .forEach { node ->
                windowNodes.add(node)
                cachedIds += node.id
                changed = true
            }
        windowNodes.sortWith(compareBy<MessageNode> { it.timelineCreatedAt }.thenBy { it.id.toString() })
        while (windowNodes.size > windowLimit) {
            windowNodes.removeAt(0)
            trimmedOldest = true
        }
    }

    return ChatWindowMergeResult(
        changed = changed,
        trimmedOldest = trimmedOldest
    )
}

/**
 * 时间线游标缺失（<= 0）的节点以最早消息时间补齐；分页注入与节点同步共用同一归一化，
 * 保证同一节点在内存态与落库后排序位置一致。
 */
internal fun normalizeNodeTimelineCursor(node: MessageNode): MessageNode {
    if (node.timelineCreatedAt > 0L) return node
    val createdAt = node.messages
        .minOfOrNull {
            it.createdAt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()
        }
        ?: System.currentTimeMillis()
    return node.copy(timelineCreatedAt = createdAt)
}
