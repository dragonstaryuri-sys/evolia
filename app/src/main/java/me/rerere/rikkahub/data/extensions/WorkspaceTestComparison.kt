package me.rerere.rikkahub.data.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.extensions.runtime.ToolRun

@Serializable
internal data class CaseIdentity(val input: String, val target: String, val expectation: String)

@Serializable
internal data class SuiteComparison(
    val scope: String, val setup: String, val page: List<CaseIdentity>, val tools: List<CaseIdentity>,
)

internal enum class CaseChange { INPUT, TARGET, EXPECTATION, ADDED, REMOVED, ORDER, INCOMPARABLE }
internal data class SuiteDifference(val changes: Set<CaseChange>, val lines: String)

private fun JsonElement.canonical(): JsonElement = when (this) {
    is JsonObject -> JsonObject(toSortedMap().mapValues { it.value.canonical() })
    is JsonArray -> JsonArray(map { it.canonical() })
    else -> this
}

/** Compare the resolved contract, independent of object key order and inline versus file storage. */
internal fun ResolvedTool.schemaKey() = workspaceKey("input-schema", schema?.canonical().toString())

/** Only for synthetic candidate tests. Never use with a private access trial. */
internal fun compareInputs(
    cases: JsonArray?, steps: JsonArray?, fixture: JsonObject?, digest: (String) -> String,
): SuiteComparison {
    fun mark(tag: String, obj: JsonElement?) = digest(tag + ":" + obj?.canonical())
    val page = steps.orEmpty().map { raw ->
        val step = raw.jsonObject
        val keys = setOf("equals", "confirm")
        CaseIdentity(mark("page", JsonObject(step.filterKeys { it !in keys && it != "selector" })),
            mark("selector", step["selector"]), mark("check", JsonObject(step.filterKeys { it in keys })))
    }
    val tools = cases.orEmpty().map { raw ->
        val item = raw.jsonObject
        val expect = item.getValue("expect").jsonObject
        CaseIdentity(mark("input", item["input"]), mark("path", expect["path"]),
            mark("expect", JsonObject(expect - "path")))
    }
    return SuiteComparison(digest("scope"), mark("fixture", fixture), page, tools)
}

/** Match identical cases first, then only unambiguous pairs. Keep duplicates and never infer by index. */
internal fun compareSuite(before: ToolRun?, after: ToolRun?): SuiteDifference {
    val a = before?.comparison
    val b = after?.comparison
    if (a == null || b == null || a.scope != b.scope) {
        val lines = before?.let { run ->
            run.cases.indices.filter { !run.cases[it].passed }.joinToString("\n") { run.summary(it).orEmpty() }
        }
        return SuiteDifference(setOf(CaseChange.INCOMPARABLE), lines.orEmpty())
    }
    val changes = linkedSetOf<CaseChange>()
    val lines = mutableListOf<String>()
    if (a.setup != b.setup) changes += CaseChange.INPUT
    fun match(old: List<CaseIdentity>, new: List<CaseIdentity>, from: Int, to: Int) {
        val left = old.indices.toMutableSet()
        val right = new.indices.toMutableSet()
        val matches = sortedMapOf<Int, Int>()
        fun pair(i: Int, j: Int) {
            left.remove(i)
            right.remove(j)
            matches[i] = j
        }
        for (i in old.indices) right.firstOrNull { new[it] == old[i] }?.let { pair(i, it) }
        for (key in listOf<(CaseIdentity) -> Any>({ it.input }, { it.target to it.expectation })) {
            val source = left.groupBy { key(old[it]) }
            val target = right.groupBy { key(new[it]) }
            for ((token, indexes) in source) {
                val i = indexes.singleOrNull() ?: continue
                val j = target[token]?.singleOrNull() ?: continue
                pair(i, j)
            }
        }
        if (matches.values.zipWithNext().any { (i, j) -> i > j }) changes += CaseChange.ORDER
        for ((i, j) in matches) {
            if (old[i].input != new[j].input) changes += CaseChange.INPUT
            if (old[i].target != new[j].target) changes += CaseChange.TARGET
            if (old[i].expectation != new[j].expectation) changes += CaseChange.EXPECTATION
            if (old[i] != new[j] || before.cases.getOrNull(from + i)?.passed != true) {
                lines += (before.summary(from + i) ?: "∅") + " → " + (after.summary(to + j) ?: "∅")
            }
        }
        if (left.isNotEmpty()) changes += CaseChange.REMOVED
        if (right.isNotEmpty()) changes += CaseChange.ADDED
        for (i in left) lines += "− " + (before.summary(from + i) ?: "#${from + i + 1}")
        for (j in right) lines += "+ " + (after.summary(to + j) ?: "#${to + j + 1}")
    }
    match(a.page, b.page, 0, 0)
    match(a.tools, b.tools, a.page.size, b.page.size)
    if (changes.isEmpty()) changes += CaseChange.INCOMPARABLE
    return SuiteDifference(changes, lines.joinToString("\n"))
}
