package me.rerere.rikkahub.data.ai

import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.extensions.development.ExtensionDevTools

/** Request-only budgeting. Never change the DB, a model signature or one half of a tool pair. */
internal object DevelopmentHistory {
    // Estimate, not billing. JSON punctuation and non-ASCII text need more than length/4.
    fun estimate(text: String) = (text.encodeToByteArray().size + 2) / 3
    fun estimate(message: UIMessage): Int = 6 + estimate(message.toText()) +
        message.getToolCalls().sumOf { 18 + estimate(it.toolName) + estimate(it.toolCallId) + estimate(it.arguments) } +
        message.getToolResults().sumOf { 12 + estimate(it.toolCallId) + estimate(it.content.toString()) }

    fun declarations(tools: List<Tool>): Int = tools.sumOf {
        16 + estimate(it.name) + estimate(it.description) + estimate(it.parameters().toString())
    }

    fun containsDevCall(messages: List<UIMessage>) =
        messages.any { msg -> msg.getToolCalls().any { it.toolName == ExtensionDevTools.NAME } }

    /** A new turn may resume development. Older tool history alone cannot change unrelated chat. */
    fun recentDevelopment(messages: List<UIMessage>): Boolean {
        var users = 0
        for (message in messages.asReversed()) {
            if (message.role == MessageRole.USER && ++users == 2) break
            if (message.getToolCalls().any { it.toolName == ExtensionDevTools.NAME }) return true
        }
        return false
    }

    private class Group(val messages: List<UIMessage>) {
        val cost = messages.sumOf { estimate(it) }
        val user = messages.first().role == MessageRole.USER
        val dev = messages.flatMap { it.getToolResults() }.filter { it.toolName == ExtensionDevTools.NAME }
        fun hasFailedTest(): Boolean = dev.any { result ->
            val body = result.content as? JsonObject ?: return@any false
            fun failed(obj: JsonObject?) = (obj?.get("result") as? JsonPrimitive)?.content in setOf("FAIL", "BLOCKED", "CANCELLED")
            failed(body) || (body["reports"] as? kotlinx.serialization.json.JsonArray)?.any { failed(it as? JsonObject) } == true
        }
        fun has(key: String, values: Set<String>? = null) = dev.any {
            val field = (it.content as? JsonObject)?.get(key) as? JsonPrimitive
            field != null && (values == null || field.content in values)
        }
    }

    /** Input and output are newest first. One assistant response plus all of its results is indivisible. */
    fun select(newest: List<UIMessage>, anchor: Uuid?, available: Int): List<UIMessage>? {
        val history = newest.asReversed()
        val groups = mutableListOf<Group>()
        var i = 0
        while (i < history.size) {
            val first = history[i++]
            val calls = first.getToolCalls()
            if (calls.isEmpty()) {
                if (first.getToolResults().isEmpty()) groups += Group(listOf(first))
                else if (i == history.size) return null
                continue
            }
            val start = i - 1
            while (i < history.size && history[i].getToolResults().isNotEmpty()) i++
            val block = history.subList(start, i)
            val ids = calls.map { it.toolCallId }.sorted()
            if (ids == block.drop(1).flatMap { it.getToolResults() }.map { it.toolCallId }.sorted()) {
                groups += Group(block)
            } else if (i == history.size) return null
        }
        val keep = linkedSetOf<Group>()
        groups.lastOrNull()?.let(keep::add)
        val latestUser = groups.indexOfLast { it.user }
        groups.getOrNull(latestUser)?.let(keep::add)
        groups.find { it.messages.any { msg -> msg.id == anchor } }?.let(keep::add)
        val firstDev = groups.indexOfFirst { it.dev.isNotEmpty() }
        if (firstDev >= 0 && groups.none { it.has("draft") }) {
            groups.take(firstDev).lastOrNull { it.user }?.let(keep::add)
        }
        // Keep the original request for the latest draft and the most recent authoritative checkpoint.
        val draft = groups.indexOfLast { it.has("draft") }
        if (draft >= 0) {
            val id = groups[draft].dev.mapNotNull { (it.content as? JsonObject)?.get("draft") as? JsonPrimitive }.last()
            val opened = groups.indexOfFirst { it.has("draft", setOf(id.content)) }
            groups.take(opened).lastOrNull { it.user }?.let(keep::add)
            val sameDraft = groups.drop(opened).filter { it.has("draft", setOf(id.content)) }
            sameDraft.lastOrNull { it.has("candidate_id") || it.has("check") }?.let(keep::add)
            sameDraft.lastOrNull { it.has("review") || it.has("status", setOf("pending")) }?.let(keep::add)
            keep += groups[draft]
        }
        groups.drop(latestUser.coerceAtLeast(0)).lastOrNull {
            it.has("status", setOf("error", "conflict")) || it.hasFailedTest()
        }?.let(keep::add)
        val required = keep.sumOf { it.cost }
        if (required > available) return null
        // Advance in blocks to keep a reusable prefix across consecutive requests. Once the
        // soft window fills, leave up to a quarter free instead of evicting one group per round.
        // Recompute from the full history, without retaining mutable state across conversations.
        val limit = minOf(available, 16 * 1024)
        val total = groups.sumOf { it.cost.toLong() }
        val stride = (limit / 4).coerceAtLeast(1)
        val excess = (total - limit).coerceAtLeast(0)
        val removed = (excess + stride - 1) / stride * stride
        val target = (total - removed).toInt().coerceAtLeast(required)
        var remaining = target - required
        for (group in groups.asReversed()) {
            if (group in keep) continue
            if (group.cost > remaining) continue
            keep.add(group)
            remaining -= group.cost
        }
        return groups.filter { it in keep }.flatMap { it.messages }.asReversed()
    }
}
