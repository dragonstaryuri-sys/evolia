package me.rerere.rikkahub.data.ai

import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.*
import org.junit.Test

class DevelopmentHistoryTest {
    private fun group(index: Int, length: Int): List<UIMessage> {
        val fields = buildJsonObject { put("draft", "d"); put("status", if (index == 3) "error" else "ok") }
        val calls = listOf("a", "b").map { UIMessagePart.ToolCall("$index$it", "ext_dev", "a".repeat(length)) }
        val replies = calls.map { UIMessagePart.ToolResult(it.toolCallId, it.toolName, fields, JsonObject(emptyMap())) }
        return listOf(UIMessage(role = MessageRole.ASSISTANT, parts = calls), UIMessage(role = MessageRole.TOOL, parts = replies))
    }

    @Test fun longDraftDoesNotRewriteThePrefixAtEveryStep() {
        val original = UIMessage.user("build")
        val conversation = mutableListOf(original)
        var previous = emptyList<UIMessage>()
        var changed = 0
        repeat(72) { n ->
            conversation.addAll(group(n + 10, 650))
            val selected = checkNotNull(DevelopmentHistory.select(conversation.asReversed(), original.id, 80_000))
                .asReversed()
            if (selected.take(previous.size) != previous) changed++
            assertEquals(original, selected.first())
            assertEquals(conversation.last(), selected.last())
            assertTrue(selected.sumOf { DevelopmentHistory.estimate(it) } <= 16 * 1024)
            assertEquals(selected.flatMap { it.getToolCalls() }.map { it.toolCallId },
                selected.flatMap { it.getToolResults() }.map { it.toolCallId })
            previous = selected
        }
        assertTrue("prefix rebuilt $changed times", changed in 1..10)
    }

    @Test fun recentResumeIsScopedAndOrphanResultsAreNeverSent() {
        val task = listOf(UIMessage.user("create")) + group(1, 10)
        assertTrue(DevelopmentHistory.recentDevelopment(task + UIMessage.user("continue")))
        assertFalse(DevelopmentHistory.recentDevelopment(task + UIMessage.user("unrelated") + UIMessage.user("more")))
        assertNull(DevelopmentHistory.select(listOf(task.last()), null, 1000))
    }

    @Test fun keepsFailedBatchEvenWhenTheNextTestPassesAndOnlyRecentGroupsFit() {
        val request = UIMessage.user("develop")
        val first = group(6, 14)
        val body = Json.parseToJsonElement("""{"draft":"d","reports":[{"result":"PASS"},{"result":"FAIL"}]}""")
        val failed = first.last().copy(parts = first.last().getToolResults().map { it.copy(content = body) })
        val history = listOf(request, first.first(), failed) + group(7, 6000) + group(8, 14)
        val selected = checkNotNull(DevelopmentHistory.select(history.asReversed(), request.id, 650))
        assertTrue(failed in selected)
        assertEquals(setOf("6a", "6b", "8a", "8b"), selected.flatMap { it.getToolCalls() }.map { it.toolCallId }.toSet())
    }

    @Test fun preservesAnchorsFailureAndCompletePairsWithoutChangingHistory() {
        val original = UIMessage.user("make an app")
        val latest = UIMessage.user("continue")
        val turns = listOf(original) + group(1, 60) + group(2, 8000) + latest + group(3, 50) + group(4, 90)
        val before = turns.toString()
        val window = checkNotNull(DevelopmentHistory.select(turns.asReversed(), latest.id, 900)).asReversed()
        assertTrue(original in window && latest in window)
        assertEquals(before, turns.toString())
        val ids = window.flatMap { it.getToolCalls() }.map { it.toolCallId }
        assertEquals(listOf("1a", "1b", "3a", "3b", "4a", "4b"), ids)
        assertEquals(ids, window.flatMap { it.getToolResults() }.map { it.toolCallId })
        assertNull(DevelopmentHistory.select(turns.asReversed(), latest.id, 10))
        assertNull(DevelopmentHistory.select(turns.dropLast(1).asReversed(), latest.id, 900))
    }
}
