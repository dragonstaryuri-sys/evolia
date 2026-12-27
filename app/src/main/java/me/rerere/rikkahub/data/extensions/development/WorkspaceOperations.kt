package me.rerere.rikkahub.data.extensions.development

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.extensions.CheckLevel
import me.rerere.rikkahub.data.extensions.ExtensionManifest
import me.rerere.rikkahub.data.extensions.ExtensionTemplates
import me.rerere.rikkahub.data.extensions.ManifestValidator
import me.rerere.rikkahub.data.extensions.ReviewReceipt
import me.rerere.rikkahub.data.extensions.TestCoverage
import me.rerere.rikkahub.data.extensions.WorkspaceStatus
import me.rerere.rikkahub.data.extensions.workspaceCheck
import me.rerere.rikkahub.data.extensions.workspaceKey
import me.rerere.rikkahub.data.extensions.trialEvidence
import me.rerere.rikkahub.data.extensions.WorkspaceError
import me.rerere.rikkahub.data.extensions.WorkspaceException
import me.rerere.rikkahub.data.extensions.CandidateResult
import me.rerere.rikkahub.data.extensions.runtime.DraftTestAccess
import me.rerere.rikkahub.data.extensions.runtime.PrivateToolTest
import me.rerere.rikkahub.data.extensions.FileAction
import me.rerere.rikkahub.data.extensions.WorkspaceFile
import me.rerere.rikkahub.data.extensions.WorkspaceRequest
import me.rerere.rikkahub.data.extensions.WorkspaceService
import me.rerere.rikkahub.data.extensions.mediaType
import me.rerere.rikkahub.data.extensions.development.DevOperationCatalog as Ops

private fun JsonObjectBuilder.permissionDiagnostics(manifest: ExtensionManifest) {
    val limit = 5
    val issues = ManifestValidator.permissionIssues(manifest).take(limit + 1).toList()
    if (issues.isEmpty()) return
    put("issues", buildJsonArray {
        for (issue in issues.take(limit)) add(buildJsonObject {
            put("field", issue.field)
            put("expected", issue.expected)
        })
    })
    if (issues.size > limit) put("truncated", true)
    put("hint", "Manifest saved. Fix unsupported permissions using the returned rev, then check.")
}

private fun WorkspaceFile.info(path: String) = buildJsonObject {
    put("path", path)
    put("media_type", mediaType(path))
    put("bytes", size)
    put("sha256", hash)
}

internal fun pageStart(cursor: String?, key: String, total: Int): Int {
    if (cursor == null) return 0
    val n = cursor.substringBefore(".").toIntOrNull() ?: -1
    workspaceCheck(n in 1 until total && cursor == nextPage(n, key), WorkspaceError.INVALID_CURSOR)
    return n
}

internal fun nextPage(n: Int, key: String) = "$n." + workspaceKey(key, n.toString())

private fun JsonObjectBuilder.evidence(result: CandidateResult, details: Boolean, cursor: String? = null) {
    put("candidate_id", result.index.id)
    put("level", result.level.name)
    put("file_digest", result.index.fileDigest)
    put("file_count", result.index.files.size)
    if (!details) return
    put("policy", result.index.policy)
    put("checks", buildJsonObject {
        result.checks.entries.take(32).forEach { (section, value) -> put(section, value.name) }
    })
    val start = pageStart(cursor, result.index.id, result.issues.size)
    put("issue_count", result.issueCount)
    if (start + 12 < result.issues.size) put("cursor", nextPage(start + 12, result.index.id))
    put("issues", buildJsonArray {
        for (item in result.issues.drop(start).take(12)) add(buildJsonObject {
            put("level", item.level.name)
            put("code", item.code)
            put("path", item.path)
            item.detail?.let { put("detail", it) }
            if (item.code == "IGNORED_COLLECTION_FIELDS") {
                put("expected", "Use schema with type:object and properties instead of fields. See help(topic=manifest).")
            }
        })
    })
    put("required_tests", JsonArray(result.requiredTests.take(32).map { JsonPrimitive(it) }))
    put("truncated", start + 12 < result.issueCount || result.checks.size > 32 || result.requiredTests.size > 32)
}

// Only machine codes and 1-based positions from the original failure. No input, actual,
// expected, selectors or raw assertions. The detailed report is separately authorized.
private fun TestCoverage.failureSummary(suite: String) = buildJsonObject {
    put("suite_id", suite)
    history[suite]?.let { put("run_id", it) }
    val original = failures[suite] ?: return@buildJsonObject
    val report = original.report
    obsoleteHints[suite]?.let {
        put("suspected_obsolete", true)
        put("reason", it)
    }
    put("rev", original.rev)
    if (report.frontend) put("frontend", true)
    if (report.tool.isNotEmpty()) put("tool_id", report.tool)
    val i = report.cases.indexOfFirst { !it.passed }
    if (i < 0) return@buildJsonObject
    if (i < report.pageSize) put("step_number", i + 1) else put("case_number", i - report.pageSize + 1)
    val item = report.cases[i]
    item.scenario?.let { put("scenario", it) }
    item.error?.let { put("code", it) }
}

/** Advice only. The service still checks ownership, current candidate, runs and exact approvals. */
internal fun WorkspaceStatus.progress(receipt: ReviewReceipt?, runtime: Boolean) = buildJsonObject {
    val decision = receipt?.takeIf { it.rev == snapshot.rev && it.candidate == checked?.index?.id }
    val tests = this@progress.tests
    val hardFailure = trials.any { it.state == "assertion_failed" }
    val (state, next) = when {
        decision?.state in setOf("pending", "awaiting_data_decision") -> "review_pending" to "wait_for_user"
        receipt?.state == "outcome_unknown" -> "outcome_unknown" to "verify_manually_do_not_retry"
        decision?.state in setOf("declined", "expired", "interrupted", "revoked") ->
            "review_stopped" to "ask_user_before_retry"
        checked == null -> "editing" to "check"
        checked.level !in setOf(CheckLevel.PASS, CheckLevel.WARN) -> "check_failed" to "fix_then_check"
        !runtime -> "checked" to "inspect_check"
        hardFailure -> "trial_failed" to "fix_then_retest"
        tests == null || !tests.canProposeReview -> "testing" to "test"
        tests.missingSuites.isNotEmpty() || tests.missingScenarios.isNotEmpty() ->
            "missing_evidence" to "retest_or_propose_only_inapplicable_items"
        else -> "ready_for_review" to "request_install"
    }
    put("state", state)
    put("next", next)
    if (tests != null && runtime) {
        put("missing_count", tests.missingSuites.size + tests.missingScenarios.size)
        if (tests.reviewChanges.isNotEmpty()) put("replacements_for_user", tests.reviewChanges.size)
        if (tests.reused.isNotEmpty()) put("reused_suite_count", tests.reused.size)
        if (tests.pendingTrials) put("trials_for_user", true)
        if (state == "testing" || state == "missing_evidence") {
            tests.missingSuites.firstOrNull()?.let { suite ->
                put("missing_suite_count", tests.missingSuites.size)
                put("first_failed_suite", tests.failureSummary(suite))
            }
        }
        if (state == "testing") {
            val required = (tests.missingScenarios - tests.exemptible).sorted().take(8)
            put("required", JsonArray(required.map(::JsonPrimitive)))
            put("hint", buildString {
                if (tests.missingSuites.isNotEmpty()) append("Fix first_failed_suite first. Use its exact suite_id, same tool and page mode. New suites cannot replace it. ")
                append("Test required paths. ")
                if (required.any { it.endsWith(":invalid") }) append(DevSdkHelp.invalidInput)
                if (required.any { it.endsWith(":shared") }) append(DevSdkHelp.sharedRead)
            }.trimEnd())
        }
        if (state == "ready_for_review") {
            put("hint", (if (snapshot.manifest?.frontend != null) "If requested, preview(draft,rev) first. " else "") +
                "With user intent: request_install(draft,rev,candidate_id).")
        }
        if (state == "missing_evidence" && checked != null) {
            val missing = tests.missingScenarios
            when {
                tests.missingSuites.isNotEmpty() && tests.obsoleteHints.keys == tests.missingSuites &&
                    tests.missingSuites.size <= 8 && missing.size <= 8 -> {
                    put("hint", "Inspect suspected_obsolete reasons. Only if every failure is obsolete and every gap inapplicable, propose this list for individual user review. Otherwise fix and rerun.")
                    put("proposal_if_obsolete", buildJsonObject {
                        put("op", Ops.INSTALL)
                        put("args", buildJsonObject {
                            put("draft", snapshot.id)
                            put("rev", snapshot.rev)
                            put("candidate_id", checked.index.id)
                            put("retire_suites", JsonArray(tests.missingSuites.sorted().map(::JsonPrimitive)))
                            if (missing.isNotEmpty()) put("exemptions", JsonArray(missing.sorted().map(::JsonPrimitive)))
                        })
                    })
                }
                tests.missingSuites.isNotEmpty() -> {
                    put("hint", "Fix first_failed_suite. Inspect report(draft,run_id), then test with its exact suite_id, same tool and page mode. " +
                        "New suites and scenario exemptions cannot replace failures. See status(draft).tests.failed_suites. " +
                        "Only obsolete failures may go in retire_suites for individual user review.")
                }
                missing.size <= 8 -> {
                    put("hint", "Basic paths passed. Re-test gaps where applicable. Shared requires READING a page row before writing. " +
                        "If all listed scenarios are inapplicable (e.g. write-only tool or no script exception), explain why and use this exact proposal. " +
                        "User reviews every exemption. Do not introduce artificial failures.")
                    put("proposal_if_inapplicable", buildJsonObject {
                        put("op", Ops.INSTALL)
                        put("args", buildJsonObject {
                            put("draft", snapshot.id)
                            put("rev", snapshot.rev)
                            put("candidate_id", checked.index.id)
                            put("exemptions", JsonArray(missing.sorted().map(::JsonPrimitive)))
                        })
                    })
                }
                else -> put("hint", "Page all missing_scenarios before proposing exceptions.")
            }
        }
    }
}

internal suspend fun executeWorkspaceOp(
    service: WorkspaceService, agent: WorkspaceRequest, op: String, args: JsonObject,
    history: List<UIMessage> = emptyList(),
): JsonObject {
    fun field(name: String) = args.getValue(name).jsonPrimitive.content
    fun optional(name: String) = args[name]?.jsonPrimitive?.content
    fun rev() = args.getValue("rev").jsonPrimitive.long
    fun answer(id: String, rev: Long, fields: JsonObjectBuilder.() -> Unit) = buildJsonObject {
        put("status", "ok")
        put("api_version", 1)
        put("draft", id)
        put("rev", rev)
        fields()
    }
    if (op == Ops.STATUS && "request_id" in args) {
        val state = service.takeoverState(field("request_id"), agent)
        return buildJsonObject {
            put("status", if (state == "pending") "pending" else "ok")
            put("api_version", 1)
            put("op", "takeover")
            put("request_id", field("request_id"))
            put("state", state)
        }
    }
    if (op == Ops.EXPORT || op == Ops.STATUS && "app_id" in args) {
        val (request, state) = service.exportRequest(field("app_id"), field("version"), agent, op == Ops.EXPORT)
        return buildJsonObject {
            put("status", if (state == "pending") "pending" else "ok")
            put("api_version", 1)
            put("op", Ops.EXPORT)
            put("app_id", request.appId)
            put("version", request.version)
            put("request_id", request.id)
            put("state", state)
            if (state == "pending") put("next", "wait_for_user")
        }
    }
    if (op == Ops.DISCOVER) {
        val page = service.discover(optional("name"), optional("cursor"), agent,
            exportOnly = optional("scope") == "export")
        return buildJsonObject {
            put("status", "ok")
            put("api_version", 1)
            if (optional("scope") != "export") put("hint", "Use open(app_id) for an installed target, open(draft) for a draft. Ask if ambiguous.")
            put("targets", buildJsonArray {
                for (entry in page.items) add(buildJsonObject {
                    put("name", entry.name)
                    put("kind", if (entry.draft == null) "installed" else "draft")
                    if (entry.editable || entry.draft != null) put("type", entry.type)
                    put("editable", entry.editable)
                    put("version", entry.version)
                    put("app_id", entry.appId)
                    entry.draft?.let {
                        put("draft", it)
                        put("owned", entry.owned)
                        put("stale", !entry.editable)
                        entry.baseVersion?.let { base -> put("base_version", base) }
                    }
                })
            })
            page.cursor?.let { put("cursor", it) }
        }
    }
    val draft = optional("draft").orEmpty()
    if (op == Ops.PREVIEW || op == Ops.INSTALL || op == Ops.TEST && "access" in args) {
        val privateTest = (args["access"] as? JsonObject)?.let {
            PrivateToolTest(field("tool_id"), args.getValue("cases") as JsonArray, DraftTestAccess.parse(it))
        }
        fun values(key: String) = (args[key] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet().orEmpty()
        val request = service.requestReview(draft, rev(), optional("candidate_id"), agent, privateTest,
            values("retire_suites"), values("exemptions"), optional("review_ref"))
        return answer(draft, rev()) {
            put("status", "pending")
            put("op", op)
            put("request_id", request.id)
            if (privateTest != null) put("scope_id", request.trialEvidence("pending").scopeId)
            put("candidate_id", request.index.id)
            put("next", "wait_for_user")
            put("resume", "status(draft)")
            put("hint", "End the turn. The user may send a host receipt. Do not poll. Use status(draft) to verify current state if needed.")
        }
    }
    val outcome = if (op == Ops.STATUS) service.lastReview(draft, agent) else null
    fun JsonObjectBuilder.review() {
        outcome?.let { r -> put("review", buildJsonObject {
            put("request_id", r.request)
            put("op", r.op)
            put("rev", r.rev)
            put("candidate_id", r.candidate)
            put("state", r.state)
            r.completedAtMs?.let { put("completed_at_ms", it) }
            r.availability?.let {
                put("availability_at_install", it)
                if (it == "NOT_SELECTED") put("hint", DevSdkHelp.notSelected)
            }
        }) }
    }
    if (outcome?.state == "installed") return answer(draft, outcome.rev) {
        put("app_id", outcome.appId)
        put("version", outcome.version)
        review()
    }
    if (op == Ops.REPORT) {
        val (revision, report) = service.report(draft, field("run_id"), agent)
        return answer(draft, revision) { testReceipt(report, details = true, cursor = optional("cursor")) }
    }
    if (op == Ops.TEST) {
        val batch = args["suites"] as? JsonArray
        val reports = runTestPlan(service, draft, rev(), agent, args, history)
        val now = service.status(draft, agent)
        now.snapshot.expect(rev())
        workspaceCheck(reports.all { it.candidate == now.checked?.index?.id }, WorkspaceError.CONTENT_CHANGED)
        val receipt = service.lastReview(draft, agent)
        return answer(draft, rev()) {
            if (batch == null) testReceipt(reports.single())
            else {
                put("candidate_id", reports.first().candidate)
                put("reports", buildJsonArray {
                    reports.forEach { report -> add(buildJsonObject { testReceipt(report, compact = true) }) }
                })
            }
            put("progress", now.progress(receipt, service.supportsTests))
        }
    }
    if (op == Ops.CHECK) {
        val cursor = optional("cursor")
        val result = if (cursor == null) service.checkCandidate(draft, rev(), agent)
            else service.status(draft, agent).let {
                it.snapshot.expect(rev())
                it.checked ?: throw WorkspaceException(WorkspaceError.CHECK_REQUIRED)
            }
        return answer(draft, result.index.rev) {
            evidence(result, true, cursor)
            if (result.level in setOf(CheckLevel.PASS, CheckLevel.WARN) && service.supportsTests) {
                put("next", "test")
                val page = "frontend" in result.requiredTests
                val tools = result.requiredTests.any { it.startsWith("tool:") }
                put("hint", buildString {
                    if (tools && result.index.rev > 1) append("Check status(draft).tests.reused_suites before retesting. Only rerun missing scenarios and failures. ")
                    if (page) append("steps: click/input then assert(selector,equals:string). count(collection,equals:number) verifies writes. ")
                    if (tools) append("tool_id + cases[{input,expect:{path?,equals}}]. " + DevSdkHelp.caseIsolation +
                        DevSdkHelp.invalidInput + "exception: expect {code:EXECUTION_FAILED} only for real thrown exceptions. Do not add throws for coverage. ")
                    if (page && tools) append("For shared reads: save on page, assert a DOM change, then ONE case reading that row in the same suite. Offline suites:[{...},...] max 6. ")
                    append("Omit suite_id only for new tests. After fixes, retry previous failures with their original suite_id from status(draft).")
                })
            }
        }
    }
    if (op == Ops.READ || op == Ops.LIST || op == Ops.SEARCH) {
        val cursor = optional("cursor")
        val range = args["range"] as? JsonObject
        val page = if (op == Ops.READ) service.readPage(draft, agent, field("path"),
            range?.get("start")?.jsonPrimitive?.int ?: 1, range?.get("end")?.jsonPrimitive?.int, cursor)
        else service.browse(draft, agent, optional("path"), optional("query"), cursor)
        return answer(draft, page.rev) {
            if (op == Ops.SEARCH) put("matches", buildJsonArray {
                page.matches.forEach { match -> add(buildJsonObject {
                    put("path", match.path)
                    put("line", match.line)
                    put("snippet", match.snippet)
                }) }
            }) else put("files", JsonArray(page.files.map { (path, file) -> file.info(path) }))
            if (op == Ops.READ) {
                put("binary", page.content == null)
                page.firstLine?.let { put("start_line", it) }
                page.content?.let { put("content", it) }
            }
            page.cursor?.let { put("cursor", it) }
        }
    }

    val status = if (op != Ops.STATUS) null else try {
        service.status(draft, agent)
    } catch (e: WorkspaceException) {
        // A transaction may have switched the installed base before its caller observed the result.
        // Only return the original owner's receipt. Never expose the changed draft or infer success.
        agent.check()
        if (outcome == null || e.code !in setOf(WorkspaceError.BASE_CHANGED, WorkspaceError.NOT_FOUND,
                WorkspaceError.CONTENT_CHANGED, WorkspaceError.RECOVERY_REQUIRED)) throw e
        return answer(draft, outcome.rev) {
            put("app_id", outcome.appId)
            put("version", outcome.version)
            put("draft_state", e.code.name)
            review()
        }
    }
    if (status != null && optional("cursor") != null) {
        workspaceCheck(status.tests != null, WorkspaceError.INVALID_CURSOR)
    }
    val snapshot = when (op) {
        Ops.OPEN -> when {
            "draft" in args -> service.open(draft, agent, requestAccess = true)
            "app_id" in args -> service.fromInstalled(field("app_id"), agent, optional("version"))
            else -> service.create(field("name"), field("type"), optional("template"), agent)
        }
        Ops.STATUS -> checkNotNull(status).snapshot
        Ops.WRITE -> if (args["append"] == JsonPrimitive(true)) {
            service.append(draft, field("path"), rev(), field("content"), agent)
        } else service.write(draft, field("path"), field("content"), rev(), agent)
        Ops.PATCH -> service.patch(draft, field("path"), rev(), field("old"), field("new"), agent)
        Ops.COPY, Ops.MOVE, Ops.DELETE, Ops.ASSET -> service.changeFile(
            draft, FileAction.valueOf(op.uppercase()), field("path"), rev(), agent, optional("to"), optional("source_ref"))
        else -> return devError(DevError.UNKNOWN_OP, "op")
    }
    val starter = if (op == Ops.OPEN && args["type"] == JsonPrimitive("mini_app") && "template" !in args) {
        val source = service.read(snapshot.id, "manifest.json", agent)
        source.snapshot.expect(snapshot.rev)
        Json.parseToJsonElement(source.text)
    } else null
    val options = if (status?.tests != null && service.supportsTests && history.isNotEmpty() &&
        status.tests.history.isNotEmpty() && optional("cursor") == null) {
        service.rerunOptions(snapshot.id, snapshot.rev, agent)
            .filter { originalSpec(history, draft, it.runId) != null }.take(6)
    } else emptyList()
    return answer(snapshot.id, snapshot.rev) {
        if (op == Ops.OPEN || op == Ops.STATUS) {
            review()
            put("app_id", snapshot.meta.appId)
            put("type", snapshot.meta.extensionType)
            put("version", snapshot.meta.version)
            put("file_count", snapshot.tree.size)
            put("files", JsonArray(snapshot.tree.keys.sorted().take(16).map { JsonPrimitive(it) }))
            if (op == Ops.OPEN && "draft" in args) put("next", "status(draft)")
            if (op == Ops.OPEN && "draft" !in args) {
                val page = snapshot.meta.extensionType == "mini_app"
                if (starter != null) {
                    put("manifest", starter)
                    put("starter", "Keep web/index.html. Render #app in deferred web/app.js, style in web/style.css. Add optional tools[] with your own entry paths. " +
                        "Declare storage.collections:[{name:'records'}]. await Evolia.storage.listEntries('records',1,100) returns {items:[{id,data}],total}.")
                } else if (optional("template") == ExtensionTemplates.TEMPLATE_MIXED) {
                    put("starter", "Reuse tools/my_tool.js as entry even if you change tool_id. For a custom filename, move it to the new path before writing, then update tools[].entry. No deletion needed.")
                } else if ("type" in args && !page) {
                    put("starter", "Read manifest.json. Reuse its existing entry path; no template cleanup needed. Synchronous QuickJS ends in run(globalThis.arguments).")
                }
                put("usage", "Keep app_id/version. Serial writes <=8192 UTF-8 bytes. Continue with append:true and returned rev. " +
                    if (service.supportsTests) "check → test → preview if requested → request_install with user intent."
                    else "check(draft,rev)")
                put("help", buildJsonObject {
                    put("topics", buildJsonArray {
                        add(JsonPrimitive("manifest"))
                        if (page) add(JsonPrimitive("mini_app.sdk"))
                        if (!page || "app_id" in args || snapshot.manifest?.tools?.isNotEmpty() == true) add(JsonPrimitive("tool.sdk"))
                        add(JsonPrimitive("storage"))
                        if (service.supportsTests) {
                            add(JsonPrimitive("test"))
                            if (page) add(JsonPrimitive("mixed"))
                        }
                    })
                    put("brief", true)
                })
            }
            if (status != null) put("progress", status.progress(outcome, service.supportsTests))
            status?.checked?.let { put("check", buildJsonObject { evidence(it, false) }) }
            status?.tests?.let { tests ->
                val total = maxOf(tests.missingScenarios.size, tests.exemptible.size, tests.reviewChanges.size,
                    tests.history.size, tests.sections.size, tests.missingSuites.size, status.trials.size, tests.reused.size)
                val key = workspaceKey(snapshot.id, snapshot.rev.toString(), status.checked?.index?.id.orEmpty(),
                    tests.history.toString(), tests.sections.toString(), tests.missingSuites.toString(),
                    tests.reviewChanges.toString(), tests.exemptible.toString(), tests.missingScenarios.toString(),
                    status.trials.toString(), tests.reused.toString(), tests.obsoleteHints.toString())
                val offset = pageStart(optional("cursor"), key, total)
                fun <T> Iterable<T>.page() = drop(offset).take(8)
                if (offset + 8 < total) put("cursor", nextPage(offset + 8, key))
                put("tests", buildJsonObject {
                    put("complete", tests.complete)
                    if (tests.reused.isNotEmpty()) {
                        put("reused_suites", JsonObject(tests.reused.entries.page().associate { it.key to JsonPrimitive(it.value) }))
                    }
                    if (options.isNotEmpty()) {
                        put("rerun_options", buildJsonArray {
                            for (run in options) add(buildJsonObject {
                                put("rerun_id", run.runId)
                                put("sections", JsonObject(run.sections.mapValues { JsonPrimitive(it.value) }))
                            })
                        })
                        put("rerun_hint", "After check, use test(draft,rev,suites:[{rerun_id},...]) to run applicable old plans on current code. Unchanged isolated tool suites in reused_suites already count. Archived reports alone never count.")
                    }
                    put("can_propose_review", tests.canProposeReview && status.trials.none { it.state == "assertion_failed" })
                    if (tests.reviewChanges.isNotEmpty()) put("hint", "Replacements are included automatically. Do not retire them.")
                    put("missing_scenarios", JsonArray(tests.missingScenarios.page().map(::JsonPrimitive)))
                    put("exemptible", JsonArray(tests.exemptible.page().map(::JsonPrimitive)))
                    put("review_changes", JsonArray(tests.reviewChanges.page().map(::JsonPrimitive)))
                    status.checked?.let { checked ->
                        tests.reviewRef(checked.index.id)?.let { put("review_ref", it) }
                    }
                    put("history", JsonObject(tests.history.entries.page().associate { it.key to JsonPrimitive(it.value) }))
                    if (status.trials.isNotEmpty()) put("trials", buildJsonArray {
                        for (trial in status.trials.page()) add(buildJsonObject {
                            put("scope_id", trial.scopeId)
                            if (trial.changed) put("expectation_changed", true)
                            put("tool_id", trial.tool)
                            put("rows", trial.rows)
                            put("credential", trial.credential)
                            put("state", trial.state)
                        })
                    })
                    put("sections", JsonObject(tests.sections.entries.page().associate { it.key to JsonPrimitive(it.value) }))
                    val gaps = tests.missingSuites.page()
                    put("missing_suites", JsonArray(gaps.map { JsonPrimitive(it) }))
                    if (gaps.isNotEmpty()) put("failed_suites", JsonArray(gaps.map(tests::failureSummary)))
                    put("truncated", offset + 8 < total)
                })
            }
            if (status != null) put("assets", buildJsonArray {
                status.assets.forEach { source -> add(buildJsonObject {
                    put("source_ref", source.ref)
                    put("alias", source.alias)
                    put("bytes", source.file.size)
                    put("sha256", source.file.hash)
                    put("expires_at_ms", source.expires)
                }) }
            })
        } else {
            val path = optional("to") ?: field("path")
            put("path", path)
            if (args["append"] == JsonPrimitive(true)) put("appended", true)
            snapshot.tree[path]?.let { put("file", it.info(path)) }
            if (path == "manifest.json" && (op == Ops.WRITE || op == Ops.PATCH)) {
                snapshot.manifest?.let { permissionDiagnostics(it) }
            }
        }
    }
}
