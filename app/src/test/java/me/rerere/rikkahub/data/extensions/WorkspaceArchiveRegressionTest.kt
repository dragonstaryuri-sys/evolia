package me.rerere.rikkahub.data.extensions

import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.extensions.runtime.CaseResult
import me.rerere.rikkahub.data.extensions.runtime.ToolRun
import org.junit.Assert.*
import org.junit.Test

class WorkspaceArchiveRegressionTest {
    private fun runWith(input: String, field: String = "total", count: Int = 1, expected: Int = 35): ToolRun {
        val case = Json.parseToJsonElement(
            """{"input":$input,"expect":{"path":"$field","equals":$expected}}"""
        )
        val comparison = compareInputs(JsonArray(List(count) { case }), null, null) { workspaceKey(it) }
        val results = List(count) { CaseResult(true, true, null, "35", false, field, "x", expected = "$expected") }
        return ToolRun("candidate", "query", results, suite = "query-suite", comparison = comparison)
    }

    @Test fun identifiesChangesWithoutRetainingInputAndNeverPairsByIndexAlone() {
        val old = runWith("""{"date":"sensitive","kind":1}""")
        val reordered = runWith("""{"kind":1,"date":"sensitive"}""")
        assertEquals(old.comparison, reordered.comparison)
        assertEquals(setOf(CaseChange.INPUT), compareSuite(old, runWith("""{"kind":1}""")).changes)
        assertEquals(setOf(CaseChange.TARGET),
            compareSuite(old, runWith("""{"kind":1,"date":"sensitive"}""", "expense")).changes)
        assertEquals(setOf(CaseChange.EXPECTATION),
            compareSuite(old, runWith("""{"kind":1,"date":"sensitive"}""", expected = 32)).changes)
        assertEquals(setOf(CaseChange.INCOMPARABLE), compareSuite(old.copy(comparison = null), reordered).changes)
        val shortened = compareSuite(runWith("{}", count = 8), runWith("{}"))
        assertEquals(setOf(CaseChange.REMOVED), shortened.changes)
        assertEquals(7, shortened.lines.lines().size)
        val encoded = Json.encodeToString(WorkspaceTestArchive.serializer(), WorkspaceTestArchive().append(1, old))
        assertFalse("sensitive" in encoded)
        assertFalse("total" in encoded)
    }

    @Test fun blockedWorkerCannotEraseAnEarlierAssertionFailure() {
        val failed = CaseResult(false, true, "ASSERTION_FAILED", "0", false, "total", "x", expected = "1")
        val blocked = failed.copy(executed = false, error = "WORKER_UNAVAILABLE")
        val run = ToolRun("candidate", "query", listOf(failed, blocked), suite = "query-suite")
        assertEquals("BLOCKED", run.result)
        val archive = WorkspaceTestArchive().append(1, run)
        val restored = Json.decodeFromString<WorkspaceTestArchive>(Json.encodeToString(WorkspaceTestArchive.serializer(), archive))
        assertEquals(setOf(run.suite), restored.required)
        assertEquals("ASSERTION_FAILED", restored.failures.getValue(run.suite).report.cases.first().error)
        assertTrue(WorkspaceTestArchive().append(2, run.copy(cases = listOf(blocked))).required.isEmpty())
    }
}
