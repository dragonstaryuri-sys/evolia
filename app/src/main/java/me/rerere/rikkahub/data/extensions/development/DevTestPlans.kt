package me.rerere.rikkahub.data.extensions.development

import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.extensions.TestSpec
import me.rerere.rikkahub.data.extensions.WorkspaceError
import me.rerere.rikkahub.data.extensions.WorkspaceException
import me.rerere.rikkahub.data.extensions.WorkspaceRequest
import me.rerere.rikkahub.data.extensions.WorkspaceService
import me.rerere.rikkahub.data.extensions.runtime.CaseResult
import me.rerere.rikkahub.data.extensions.runtime.ToolRun
import me.rerere.rikkahub.data.extensions.testSummary
import me.rerere.rikkahub.data.extensions.workspaceCheck
import me.rerere.rikkahub.data.extensions.development.DevOperationCatalog as Ops

// History is a source of candidate inputs only. The service authenticates the input against
// the original run, current task and grant under its lock before acquiring a fresh candidate.
internal fun originalSpec(history: List<UIMessage>, draft: String, id: String): JsonObject? {
    val target = JsonPrimitive(id)
    val owner = JsonPrimitive(draft)
    for (message in history.asReversed().take(256)) {
        if (message.skipContext || message.role != MessageRole.TOOL) continue
        for (item in message.getToolResults()) {
            if (item.toolName != ExtensionDevTools.NAME) continue
            val call = item.arguments as? JsonObject ?: continue
            val args = call["args"] as? JsonObject ?: continue
            val receipt = item.content as? JsonObject ?: continue
            if (call["op"] != JsonPrimitive(Ops.TEST) || args["draft"] != owner ||
                receipt["draft"] != owner || receipt["status"] != JsonPrimitive("ok")) continue
            val specs = args["suites"] as? JsonArray
            val spec = if (specs == null) {
                if (receipt["run_id"] != target) continue
                JsonObject(args - "draft" - "rev")
            } else {
                val reports = receipt["reports"] as? JsonArray ?: continue
                val index = reports.indexOfFirst { (it as? JsonObject)?.get("run_id") == target }
                specs.getOrNull(index) as? JsonObject ?: continue
            }
            if ("rerun_id" in spec || spec.keys.any { it !in Ops.suiteKeys }) continue
            if (Ops.validate(call, workspace = true, runtime = true) == null) return spec
        }
    }
    return null
}

internal suspend fun runTestPlan(
    service: WorkspaceService, draft: String, rev: Long, agent: WorkspaceRequest, args: JsonObject,
    history: List<UIMessage>,
): List<ToolRun> {
    val batch = args["suites"] as? JsonArray
    val plans = (batch ?: listOf(args)).mapIndexed { index, raw ->
        val fields = raw.jsonObject
        val rerun = fields["rerun_id"]?.jsonPrimitive?.content
        val spec = if (rerun == null) fields else originalSpec(history, draft, rerun)
            ?: throw WorkspaceException(WorkspaceError.NOT_FOUND,
                suiteNumber = batch?.let { index + 1 }, testField = "rerun_id")
        TestSpec(spec["tool_id"]?.jsonPrimitive?.content, spec["cases"] as? JsonArray,
            spec["steps"] as? JsonArray, spec["suite_id"]?.jsonPrimitive?.content,
            spec["synthetic"] as? JsonObject, rerun)
    }
    if (batch != null) {
        // Bound work even when a short request references six long historical plans.
        workspaceCheck(plans.sumOf { it.steps.orEmpty().size } <= 48 &&
            plans.sumOf { it.cases.orEmpty().size } <= 24, WorkspaceError.QUOTA_EXCEEDED)
        service.checkBatch(draft, rev, agent, plans)
    }
    return plans.mapIndexed { i, spec ->
        service.testTool(draft, rev, spec.toolId, spec.cases, if (batch == null) agent else agent.testItem(i),
            spec.steps, spec.suiteId, spec.synthetic, rerunId = spec.rerunId, offlineBatch = batch != null)
    }
}

private const val CASES_PER_PAGE = 8

private fun JsonObjectBuilder.expectedDetails(item: CaseResult) {
    item.expected?.let { put("expected", it) }
    item.expectedShape?.let { shape ->
        put("expected_type", shape.type)
        shape.length?.let { put("expected_length", it) }
    }
}

internal fun JsonObjectBuilder.testReceipt(
    report: ToolRun, details: Boolean = false, cursor: String? = null, compact: Boolean = false,
) {
    put("run_id", report.runId)
    if (!details) {
        if (report.replayKey != null) put("rerunnable", true)
        report.replayOrigin?.let { put("rerun_id", it) }
    }
    put("suite_id", report.suite)
    put("sections", JsonObject(report.sections.mapValues { JsonPrimitive(it.value) }))
    if (!compact) put("candidate_id", report.candidate)
    if (report.tool.isNotEmpty()) put("tool_id", report.tool)
    if (report.frontend) put("frontend", true)
    put("result", report.result)
    if (!details && !compact) report.delta?.let { delta ->
        put("coverage_delta", buildJsonObject {
            put("satisfied", JsonArray(delta.satisfied.take(8).map(::JsonPrimitive)))
            put("missing", JsonArray(delta.missing.take(8).map(::JsonPrimitive)))
            put("missing_count", delta.missing.size)
            put("outstanding_suites", delta.outstandingSuites)
            if (delta.missing.size > 8 || delta.satisfied.size > 8) put("truncated", true)
        })
    }
    if (report.cases.any { it.error == "CLOSE_NOT_OBSERVED" }) {
        put("hint", "close expects the host page to exit. For a DOM modal use click then assert the resulting page change. Retry this suite_id.")
    } else if (report.result == "NOT_RUN" && report.verifiedCases) {
        put("hint", "Negative cases matched. They count toward coverage; check status(draft) for a missing normal case.")
    } else if (report.result == "FAIL") {
        val scope = when {
            !report.frontend -> "Each tool case starts empty."
            report.tool.isEmpty() -> "Page steps share temporary storage within this suite."
            else -> "Page steps and the paired tool share temporary storage within this suite."
        }
        val failure = report.cases.firstOrNull { !it.passed && it.action == "invoke" }
        val why = when {
            failure?.scenario == "invalid" ->
                "Schema rejected input before JS ran. For a negative test expect {code:INVALID_ARGUMENTS}. "
            failure?.expected == "INVALID_ARGUMENTS" ->
                "Schema accepted this input. Use a wrong type or omit a required field for invalid, not a JS throw. "
            failure?.scenario == "exception" ->
                "JS threw after schema validation. Fix unexpected throws. Only deliberate errors expect {code:EXECUTION_FAILED}. "
            else -> ""
        }
        put("hint", "$why$scope Fix the cause and retry the original suite_id. Changed tests require review.")
    }
    put("simulated", report.simulated)
    if (compact) {
        put("case_count", report.cases.size)
        put("matched", report.cases.count { it.passed })
        put("executed", report.cases.count { it.executed })
        if (report.cases.all { it.passed }) return
    }
    val start = pageStart(cursor, report.runId, report.cases.size)
    if (!compact && start + CASES_PER_PAGE < report.cases.size) {
        put("cursor", nextPage(start + CASES_PER_PAGE, report.runId))
        if (!details && start == 0) includeLateMismatch(report)
    }
    put("cases", buildJsonArray {
        val items = report.cases.withIndex().drop(start)
        val page = if (compact) items.filterNot { it.value.passed }.take(2) else items.take(CASES_PER_PAGE)
        for ((i, item) in page) add(buildJsonObject {
            put("case", i + 1)
            item.scenario?.let { put("scenario", it) }
            if (item.sharedRead) put("shared_read", true)
            if (item.observedSdk != null && item.observedCode != null) {
                put("observed_sdk_rejection", buildJsonObject {
                    put("method", item.observedSdk)
                    put("code", item.observedCode)
                })
            }
            put("matched", item.passed)
            put("executed", item.executed)
            item.error?.let { put("code", it) }
            if (!item.passed || details) {
                put("assertion", item.assertion)
                put("action", item.action)
                expectedDetails(item)
                item.actual?.let { put("actual", it) }
                put("truncated", item.truncated)
            }
        })
    })
}

/** A page may pass all eight visible steps before a later assertion or the paired tool fails.
 * Keep the page and cursor intact. Only surface the same limited values as the archive. */
private fun JsonObjectBuilder.includeLateMismatch(report: ToolRun) {
    val index = report.cases.indexOfFirst { !it.passed }
    if (index < CASES_PER_PAGE) return
    val item = report.cases[index]
    put("first_unmatched", buildJsonObject {
        put("case", index + 1)
        put("action", item.action)
        put("executed", item.executed)
        item.error?.let { put("code", it) }
        expectedDetails(item)
        testSummary(item.actual)?.let { put("actual", it) }
        if (item.truncated) put("truncated", true)
    })
}
