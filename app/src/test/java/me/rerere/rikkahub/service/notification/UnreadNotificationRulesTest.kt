package me.rerere.rikkahub.service.notification

import me.rerere.rikkahub.core.data.db.entity.UnreadNodeDetail
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

/**
 * 外部通知 / 图标角标纯决策单测（UnreadNotificationRules）。
 * 覆盖：主智能体与其他智能体拆分、总数与 App 内未读一致、角标数字归一化。
 */
class UnreadNotificationRulesTest {

    private val mainAssistantId = Uuid.random()
    private val otherAssistantId = Uuid.random()

    private fun row(
        nodeId: String,
        conversationId: String = "conv-$nodeId",
        createdAt: Long = 0L,
        assistantId: Uuid,
    ) = UnreadNodeDetail(
        nodeId = nodeId,
        conversationId = conversationId,
        createdAt = createdAt,
        assistantId = assistantId.toString()
    )

    @Test
    fun `summarize - 主智能体与其他智能体按 isMain 拆分`() {
        val rows = listOf(
            row("n1", createdAt = 100L, assistantId = mainAssistantId),
            row("n2", createdAt = 300L, assistantId = otherAssistantId),
            row("n3", createdAt = 200L, assistantId = mainAssistantId),
            row("n4", createdAt = 400L, assistantId = otherAssistantId)
        )

        val summary = UnreadNotificationRules.summarize(rows, mainAssistantId)

        assertEquals(4, summary.total)
        assertEquals(2, summary.mainRows.size)
        assertEquals(2, summary.otherCount)
        assertEquals(listOf("n3", "n1"), summary.mainRows.map { it.nodeId })
    }

    @Test
    fun `summarize - 全部属于主智能体时其他数量为 0`() {
        val rows = listOf(
            row("n1", createdAt = 1L, assistantId = mainAssistantId),
            row("n2", createdAt = 2L, assistantId = mainAssistantId)
        )

        val summary = UnreadNotificationRules.summarize(rows, mainAssistantId)

        assertEquals(2, summary.total)
        assertEquals(2, summary.mainRows.size)
        assertEquals(0, summary.otherCount)
    }

    @Test
    fun `summarize - 主智能体缺失时全部归入其他汇总`() {
        val rows = listOf(
            row("n1", assistantId = otherAssistantId),
            row("n2", assistantId = otherAssistantId)
        )

        val summary = UnreadNotificationRules.summarize(rows, mainAssistantId = null)

        assertEquals(2, summary.total)
        assertTrue(summary.mainRows.isEmpty())
        assertEquals(2, summary.otherCount)
    }

    @Test
    fun `summarize - 空未读时总数为 0`() {
        val summary = UnreadNotificationRules.summarize(emptyList(), mainAssistantId)

        assertEquals(0, summary.total)
        assertEquals(0, summary.otherCount)
        assertTrue(summary.mainRows.isEmpty())
    }

    @Test
    fun `badgeCount - 与未读总数一致且负数归一为 0`() {
        assertEquals(0, UnreadNotificationRules.badgeCount(0))
        assertEquals(1, UnreadNotificationRules.badgeCount(1))
        assertEquals(120, UnreadNotificationRules.badgeCount(120))
        assertEquals(0, UnreadNotificationRules.badgeCount(-3))
    }
}
