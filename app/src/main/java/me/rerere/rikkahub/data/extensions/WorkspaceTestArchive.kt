package me.rerere.rikkahub.data.extensions

import kotlinx.serialization.Serializable
import me.rerere.rikkahub.data.extensions.runtime.ToolRun

/** Only short numeric measurements and booleans survive. Never persist text, requests or response bodies. */
internal fun testSummary(value: String?): String? = when {
    value == null -> null
    value in setOf("true", "false", "null") || value.matches(Regex("-?[0-9]{1,6}(\\.[0-9]{1,4})?")) -> value
    else -> "[redacted]"
}

@Serializable
internal data class ArchivedRun(val rev: Long, val report: ToolRun)

/** Machine labels and redacted comparisons only. Never interpolate raw DOM text, selectors or input. */
internal fun ToolRun.summary(index: Int): String? {
    val item = cases.getOrNull(index) ?: return null
    val target = if (index < pageSize) "frontend" else "tool:$tool"
    val actual = item.error?.takeUnless { it == "ASSERTION_FAILED" } ?: testSummary(item.actual)
    val compared = listOfNotNull(item.expected, actual).joinToString(if (item.passed) " = " else " ≠ ")
    return listOfNotNull(target, "#${index + 1}/${cases.size}", item.action, item.scenario, compared,
        item.error?.takeIf { it != actual }).joinToString(" · ")
}

/** No entries here can satisfy an installation check. Only fresh, live evidence can do that. */
@Serializable
internal data class WorkspaceTestArchive(
    val required: Set<String> = emptySet(),
    val failures: Map<String, ArchivedRun> = emptyMap(),
    val recent: List<ArchivedRun> = emptyList(),
) {
    fun find(run: String): ArchivedRun? = (recent + failures.values).firstOrNull { it.report.runId == run }
    val history get() = (recent + failures.values).associate { it.report.suite to it.report.runId }

    fun pending(): TestCoverage? = if (required.isEmpty() && recent.isEmpty()) null else
        TestCoverage(emptyMap(), required, emptySet(), emptySet(), history, emptyList(), emptyMap(), failures = failures)

    fun append(rev: Long, result: ToolRun): WorkspaceTestArchive {
        val safe = ArchivedRun(rev, result.copy(cases = result.cases.map { item ->
            item.copy(
                actual = testSummary(item.actual),
                assertion = when {
                    item.action != "invoke" -> item.action
                    item.assertion.isEmpty() -> "equals"
                    item.error != null && item.assertion == item.error -> item.error
                    else -> "path"
                },
                testKey = "",
            )
        }))
        // Pin the original failed expectation even if a later replacement itself fails.
        // Environmental failure takes precedence in the displayed outcome only. Pin genuine
        // failures from earlier steps even when this run later lost its worker or was cancelled.
        val failed = result.cases.any { item ->
            !item.passed && item.error != "CANCELLED" && item.error != "NEEDS_FOREGROUND" &&
                item.error?.startsWith("WORKER_") != true
        }
        return copy(
            required = if (failed) required + result.suite else required,
            failures = if (failed && result.suite !in failures) failures + (result.suite to safe) else failures,
            recent = (recent + safe).takeLast(64),
        )
    }
}
