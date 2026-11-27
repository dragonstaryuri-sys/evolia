package me.rerere.rikkahub

import kotlinx.datetime.LocalDateTime
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.core.data.model.MessageNode
import me.rerere.rikkahub.core.data.repository.ChatWindowMode
import me.rerere.rikkahub.core.data.repository.LatestWindowPlan
import me.rerere.rikkahub.core.data.repository.MessageJumpRequest
import me.rerere.rikkahub.core.data.repository.mergeConversationNodesIntoWindow
import me.rerere.rikkahub.core.data.repository.resolveLatestWindowPlan
import me.rerere.rikkahub.ui.pages.chat.ChatBrowseWindow
import me.rerere.rikkahub.ui.pages.chat.resolveBrowseWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

/**
 * 历史消息浏览窗口（Latest / History）纯函数单测。
 *
 * - [resolveLatestWindowPlan]：返回最新窗口的执行计划（何时重载 DB、何时只清定位态）
 * - [mergeConversationNodesIntoWindow]：节点合并规则（内存节点同步与返回最新窗口时的
 *   内存叠加共用；覆盖流式 partial / ToolCall / 多节点回合不丢失）
 * - [resolveBrowseWindow]：分页窗口模式 + 定位请求 → 浏览窗口
 */
class ChatWindowRulesTest {

    private val convId: Uuid = Uuid.random()
    private val otherConvId: Uuid = Uuid.random()

    private fun message(
        role: MessageRole,
        text: String,
        minute: Int = 0
    ): UIMessage = UIMessage(
        role = role,
        parts = listOf(UIMessagePart.Text(text)),
        createdAt = LocalDateTime(2026, 11, 27, 12, minute, 0, 0)
    )

    private fun node(
        id: Uuid = Uuid.random(),
        conversationId: Uuid = convId,
        messages: List<UIMessage>,
        selectIndex: Int = 0,
        timelineCreatedAt: Long
    ): MessageNode = MessageNode(
        id = id,
        messages = messages,
        selectIndex = selectIndex,
        conversationId = conversationId,
        timelineCreatedAt = timelineCreatedAt
    )

    private fun merge(
        window: MutableList<MessageNode>,
        incoming: List<MessageNode>,
        deletedNodeIds: Set<Uuid> = emptySet(),
        jumpTargetMessageId: String? = null,
        allowAppend: Boolean = true,
        windowLimit: Int = 1000
    ) = mergeConversationNodesIntoWindow(
        windowNodes = window,
        conversationId = convId,
        incomingNodes = incoming,
        deletedNodeIds = deletedNodeIds,
        jumpTargetMessageId = jumpTargetMessageId,
        allowAppend = allowAppend,
        windowLimit = windowLimit
    )

    // ========================= resolveLatestWindowPlan =========================

    @Test
    fun `latest window covering newest end needs nothing`() {
        assertEquals(
            LatestWindowPlan.ALREADY_LATEST,
            resolveLatestWindowPlan(ChatWindowMode.LATEST, hasNewer = false)
        )
    }

    @Test
    fun `history window covering newest end only clears locate state`() {
        // 定位目标就在最近节点之内：窗口内容已含最新端，重载 DB 只会闪烁并丢内存节点
        assertEquals(
            LatestWindowPlan.KEEP_WINDOW,
            resolveLatestWindowPlan(ChatWindowMode.HISTORY, hasNewer = false)
        )
    }

    @Test
    fun `history window trimmed at newest end must reload`() {
        assertEquals(
            LatestWindowPlan.RELOAD_FROM_DB,
            resolveLatestWindowPlan(ChatWindowMode.HISTORY, hasNewer = true)
        )
    }

    @Test
    fun `latest window trimmed by deep scroll must reload too`() {
        // 最新窗口内上翻超过窗口上限后 hasNewer=true：不重载则新消息无法注入窗口
        assertEquals(
            LatestWindowPlan.RELOAD_FROM_DB,
            resolveLatestWindowPlan(ChatWindowMode.LATEST, hasNewer = true)
        )
    }

    // ========================= resolveBrowseWindow =========================

    @Test
    fun `history mode without jump falls back to latest`() {
        assertEquals(
            ChatBrowseWindow.Latest,
            resolveBrowseWindow(ChatWindowMode.HISTORY, null)
        )
    }

    @Test
    fun `latest mode ignores leftover jump`() {
        val leftover = ChatBrowseWindow.History(MessageJumpRequest("m1", 1), fromSearch = true)
        assertEquals(
            ChatBrowseWindow.Latest,
            resolveBrowseWindow(ChatWindowMode.LATEST, leftover)
        )
    }

    @Test
    fun `history mode with jump is the history window`() {
        val history = ChatBrowseWindow.History(MessageJumpRequest("m1", 2), fromSearch = true)
        assertSame(history, resolveBrowseWindow(ChatWindowMode.HISTORY, history))
    }

    // ========================= mergeConversationNodesIntoWindow =========================

    @Test
    fun `memory version replaces db version by id`() {
        val nodeId = Uuid.random()
        val window = mutableListOf(
            node(nodeId, messages = listOf(message(MessageRole.ASSISTANT, "db stale")), timelineCreatedAt = 1_000L)
        )
        val result = merge(
            window,
            incoming = listOf(
                node(nodeId, messages = listOf(message(MessageRole.ASSISTANT, "memory newer")), timelineCreatedAt = 1_000L)
            )
        )

        assertTrue(result.changed)
        assertFalse(result.trimmedOldest)
        assertEquals("memory newer", window.single().currentMessage.toContentText())
    }

    @Test
    fun `identical nodes report no change`() {
        val nodeInWindow = node(messages = listOf(message(MessageRole.USER, "hi")), timelineCreatedAt = 1_000L)
        val window = mutableListOf(nodeInWindow)

        val result = merge(window, incoming = listOf(nodeInWindow))

        assertFalse(result.changed)
    }

    @Test
    fun `empty shell never overwrites hydrated node`() {
        // 会话对象对老节点只加载元数据：空壳不能抹掉分页窗口里已加载的消息与选中版本
        val nodeId = Uuid.random()
        val window = mutableListOf(
            node(
                nodeId,
                messages = listOf(message(MessageRole.ASSISTANT, "v0", 0), message(MessageRole.ASSISTANT, "v1", 1)),
                selectIndex = 1,
                timelineCreatedAt = 1_000L
            )
        )
        val result = merge(window, incoming = listOf(node(nodeId, messages = emptyList(), timelineCreatedAt = 1_000L)))

        assertFalse(result.changed)
        assertEquals(2, window.single().messages.size)
        assertEquals(1, window.single().selectIndex)
        assertEquals("v1", window.single().currentMessage.toContentText())
    }

    @Test
    fun `nodes of other conversations are not touched by replacement`() {
        // 同一会话的同步不应改动窗口内其他会话的节点（时间线按助手跨会话展示）
        val foreign = node(conversationId = otherConvId, messages = listOf(message(MessageRole.USER, "other")), timelineCreatedAt = 1_000L)
        val window = mutableListOf(foreign)

        val result = merge(
            window,
            incoming = listOf(node(messages = listOf(message(MessageRole.USER, "mine")), timelineCreatedAt = 2_000L)),
            allowAppend = false
        )

        assertFalse(result.changed)
        assertSame(foreign, window.single())
    }

    @Test
    fun `missing nodes are appended and sorted when window covers newest end`() {
        val userNode = node(messages = listOf(message(MessageRole.USER, "question", 0)), timelineCreatedAt = 1_000L)
        val window = mutableListOf(userNode)

        val toolNode = node(messages = listOf(message(MessageRole.TOOL, "result", 1)), timelineCreatedAt = 2_000L)
        val answerNode = node(messages = listOf(message(MessageRole.ASSISTANT, "answer", 2)), timelineCreatedAt = 3_000L)
        val result = merge(window, incoming = listOf(answerNode, toolNode, userNode))

        assertTrue(result.changed)
        assertFalse(result.trimmedOldest)
        assertEquals(listOf(userNode.id, toolNode.id, answerNode.id), window.map { it.id })
    }

    @Test
    fun `streaming partial and tool nodes are appended to rebuilt window`() {
        // 返回最新窗口：DB 里只有用户消息，内存里已有 ToolCall / ToolResult / 流式 partial
        val userNode = node(messages = listOf(message(MessageRole.USER, "question", 0)), timelineCreatedAt = 1_000L)
        val dbWindow = mutableListOf(userNode)

        val toolCallNode = node(
            messages = listOf(
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    parts = listOf(UIMessagePart.ToolCall(toolCallId = "call_1", toolName = "search_web", arguments = "{}")),
                    createdAt = LocalDateTime(2026, 11, 27, 12, 1, 0, 0)
                )
            ),
            timelineCreatedAt = 2_000L
        )
        val toolResultNode = node(messages = listOf(message(MessageRole.TOOL, "result", 2)), timelineCreatedAt = 3_000L)
        val partialNode = node(messages = listOf(message(MessageRole.ASSISTANT, "partial…", 3)), timelineCreatedAt = 4_000L)

        val result = merge(dbWindow, incoming = listOf(partialNode, toolResultNode, toolCallNode))

        assertTrue(result.changed)
        assertEquals(
            listOf(userNode.id, toolCallNode.id, toolResultNode.id, partialNode.id),
            dbWindow.map { it.id }
        )
    }

    @Test
    fun `missing nodes are not appended while window is trimmed at newest end`() {
        // 浏览历史（hasNewer=true）期间 AI 生成的新节点不得插入历史窗口
        val historyNode = node(messages = listOf(message(MessageRole.USER, "old", 0)), timelineCreatedAt = 1_000L)
        val window = mutableListOf(historyNode)

        val generated = node(messages = listOf(message(MessageRole.ASSISTANT, "new reply", 5)), timelineCreatedAt = 9_000L)
        val result = merge(window, incoming = listOf(historyNode, generated), allowAppend = false)

        assertFalse(result.changed)
        assertEquals(listOf(historyNode.id), window.map { it.id })
    }

    @Test
    fun `empty shells are never appended`() {
        val window = mutableListOf(
            node(messages = listOf(message(MessageRole.USER, "hi", 0)), timelineCreatedAt = 1_000L)
        )
        val shell = node(messages = emptyList(), timelineCreatedAt = 500L)

        val result = merge(window, incoming = listOf(shell))

        assertFalse(result.changed)
        assertEquals(1, window.size)
    }

    @Test
    fun `jump target keeps the hit message version selected`() {
        // 搜索命中的是被引用节点里的旧版本：同步不能用持久化的选中版本把它切走
        val hitVersion = message(MessageRole.ASSISTANT, "hit version", 1)
        val nodeId = Uuid.random()
        val window = mutableListOf(
            node(
                nodeId,
                messages = listOf(message(MessageRole.ASSISTANT, "current version", 0), hitVersion),
                selectIndex = 1,
                timelineCreatedAt = 1_000L
            )
        )
        val persisted = node(
            nodeId,
            messages = listOf(message(MessageRole.ASSISTANT, "current version", 0), hitVersion),
            selectIndex = 0,
            timelineCreatedAt = 1_000L
        )

        merge(window, incoming = listOf(persisted), jumpTargetMessageId = hitVersion.id.toString())

        assertEquals(1, window.single().selectIndex)
        assertEquals("hit version", window.single().currentMessage.toContentText())
    }

    @Test
    fun `after locate state is cleared the selected version follows memory`() {
        val hitVersion = message(MessageRole.ASSISTANT, "hit version", 1)
        val nodeId = Uuid.random()
        val window = mutableListOf(
            node(
                nodeId,
                messages = listOf(message(MessageRole.ASSISTANT, "current version", 0), hitVersion),
                selectIndex = 1,
                timelineCreatedAt = 1_000L
            )
        )
        val current = node(
            nodeId,
            messages = listOf(message(MessageRole.ASSISTANT, "current version", 0), hitVersion),
            selectIndex = 0,
            timelineCreatedAt = 1_000L
        )

        merge(window, incoming = listOf(current), jumpTargetMessageId = null)

        assertEquals(0, window.single().selectIndex)
    }

    @Test
    fun `physically deleted nodes are removed but absent nodes are kept`() {
        val deleted = node(messages = listOf(message(MessageRole.USER, "delete me", 0)), timelineCreatedAt = 1_000L)
        val absent = node(messages = listOf(message(MessageRole.USER, "not in snapshot", 1)), timelineCreatedAt = 2_000L)
        val window = mutableListOf(deleted, absent)

        val result = merge(
            window,
            incoming = emptyList(),
            deletedNodeIds = setOf(deleted.id),
            allowAppend = false
        )

        assertTrue(result.changed)
        assertEquals(listOf(absent.id), window.map { it.id })
    }

    @Test
    fun `deleted nodes of another conversation are kept`() {
        val foreign = node(conversationId = otherConvId, messages = listOf(message(MessageRole.USER, "other", 0)), timelineCreatedAt = 1_000L)
        val window = mutableListOf(foreign)

        val result = merge(window, incoming = emptyList(), deletedNodeIds = setOf(foreign.id), allowAppend = false)

        assertFalse(result.changed)
        assertEquals(listOf(foreign.id), window.map { it.id })
    }

    @Test
    fun `overflow trims oldest nodes and reports it`() {
        val oldest = node(messages = listOf(message(MessageRole.USER, "oldest", 0)), timelineCreatedAt = 1_000L)
        val middle = node(messages = listOf(message(MessageRole.USER, "middle", 1)), timelineCreatedAt = 2_000L)
        val window = mutableListOf(oldest, middle)

        val newer = node(messages = listOf(message(MessageRole.USER, "newer", 2)), timelineCreatedAt = 3_000L)
        val newest = node(messages = listOf(message(MessageRole.USER, "newest", 3)), timelineCreatedAt = 4_000L)
        val result = merge(window, incoming = listOf(newest, newer), windowLimit = 3)

        assertTrue(result.changed)
        assertTrue(result.trimmedOldest)
        assertEquals(listOf(middle.id, newer.id, newest.id), window.map { it.id })
    }

    @Test
    fun `appended nodes without timeline cursor are normalized from message time`() {
        val existing = node(messages = listOf(message(MessageRole.USER, "earlier", 0)), timelineCreatedAt = 1_000L)
        val window = mutableListOf(existing)

        // timelineCreatedAt = 0 的内存节点按最早消息时间补齐游标，再参与排序
        val cursorless = node(messages = listOf(message(MessageRole.ASSISTANT, "later", 30)), timelineCreatedAt = 0L)
        merge(window, incoming = listOf(cursorless))

        assertEquals(2, window.size)
        assertEquals(existing.id, window[0].id)
        assertEquals(cursorless.id, window[1].id)
        assertTrue(window[1].timelineCreatedAt > 1_000L)
    }
}
