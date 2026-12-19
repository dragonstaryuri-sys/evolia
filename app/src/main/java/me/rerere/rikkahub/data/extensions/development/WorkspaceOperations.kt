package me.rerere.rikkahub.data.extensions.development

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

private fun WorkspaceFile.info(path: String) = buildJsonObject {
    put("path", path)
    put("media_type", mediaType(path))
    put("bytes", size)
    put("sha256", hash)
}

private fun pageStart(cursor: String?, key: String, total: Int): Int {
    if (cursor == null) return 0
    val n = cursor.substringBefore(".").toIntOrNull() ?: -1
    workspaceCheck(n in 1 until total && cursor == nextPage(n, key), WorkspaceError.INVALID_CURSOR)
    return n
}

private fun nextPage(n: Int, key: String) = "$n." + workspaceKey(key, n.toString())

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
        })
    })
    put("required_tests", JsonArray(result.requiredTests.take(32).map { JsonPrimitive(it) }))
    put("truncated", start + 12 < result.issueCount || result.checks.size > 32 || result.requiredTests.size > 32)
}

internal suspend fun executeWorkspaceOp(
    service: WorkspaceService, agent: WorkspaceRequest, op: String, args: JsonObject,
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
            r.availability?.let { put("availability_at_install", it) }
        }) }
    }
    if (outcome?.state == "installed") return answer(draft, outcome.rev) {
        put("app_id", outcome.appId)
        put("version", outcome.version)
        review()
    }
    if (op == Ops.TEST || op == Ops.REPORT) {
        val (revision, report) = if (op == Ops.TEST) rev() to service.testTool(
            draft, rev(), optional("tool_id"), args["cases"] as? JsonArray, agent, args["steps"] as? JsonArray,
            optional("suite_id"), args["synthetic"] as? JsonObject,
        ) else service.report(draft, field("run_id"), agent)
        return answer(draft, revision) {
            put("run_id", report.runId)
            put("suite_id", report.suite)
            put("sections", JsonObject(report.sections.mapValues { JsonPrimitive(it.value) }))
            put("candidate_id", report.candidate)
            if (report.tool.isNotEmpty()) put("tool_id", report.tool)
            if (report.frontend) put("frontend", true)
            put("result", report.result)
            put("simulated", report.simulated)
            val start = pageStart(optional("cursor"), report.runId, report.cases.size)
            if (start + 8 < report.cases.size) put("cursor", nextPage(start + 8, report.runId))
            put("cases", buildJsonArray {
                report.cases.drop(start).take(8).forEachIndexed { i, item -> add(buildJsonObject {
                    put("case", start + i + 1)
                    item.scenario?.let { put("scenario", it) }
                    if (item.sharedRead) put("shared_read", true)
                    put("matched", item.passed)
                    put("executed", item.executed)
                    item.error?.let { put("code", it) }
                    if (!item.passed || op == Ops.REPORT) {
                        put("assertion", item.assertion)
                        put("action", item.action)
                        item.expected?.let { put("expected", it) }
                        item.actual?.let { put("actual", it) }
                        put("truncated", item.truncated)
                    }
                }) }
            })
        }
    }
    if (op == Ops.CHECK) {
        val cursor = optional("cursor")
        val result = if (cursor == null) service.checkCandidate(draft, rev(), agent)
            else service.status(draft, agent).let {
                it.snapshot.expect(rev())
                it.checked ?: throw WorkspaceException(WorkspaceError.CHECK_REQUIRED)
            }
        return answer(draft, result.index.rev) { evidence(result, true, cursor) }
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
        Ops.WRITE -> service.write(draft, field("path"), field("content"), rev(), agent)
        Ops.PATCH -> service.patch(draft, field("path"), rev(), field("old"), field("new"), agent)
        Ops.COPY, Ops.MOVE, Ops.DELETE, Ops.ASSET -> service.changeFile(
            draft, FileAction.valueOf(op.uppercase()), field("path"), rev(), agent, optional("to"), optional("source_ref"))
        else -> return devError(DevError.UNKNOWN_OP, "op")
    }
    return answer(snapshot.id, snapshot.rev) {
        if (op == Ops.OPEN || op == Ops.STATUS) {
            review()
            put("app_id", snapshot.meta.appId)
            put("type", snapshot.meta.extensionType)
            put("version", snapshot.meta.version)
            put("file_count", snapshot.tree.size)
            put("files", JsonArray(snapshot.tree.keys.sorted().take(16).map { JsonPrimitive(it) }))
            if (op == Ops.OPEN) put("usage", if (service.supportsTests)
                "check(draft,rev) → test(draft,rev,steps|tool_id+cases) → request_install(draft,rev,candidate_id)"
                else "check(draft,rev)")
            status?.checked?.let { put("check", buildJsonObject { evidence(it, false) }) }
            status?.tests?.let { tests ->
                val total = maxOf(tests.missingScenarios.size, tests.exemptible.size, tests.reviewChanges.size,
                    tests.history.size, tests.sections.size, tests.missingSuites.size, status.trials.size)
                val key = workspaceKey(snapshot.id, snapshot.rev.toString(), status.checked?.index?.id.orEmpty(),
                    tests.history.toString(), tests.sections.toString(), tests.missingSuites.toString(),
                    tests.reviewChanges.toString(), tests.exemptible.toString(), tests.missingScenarios.toString(),
                    status.trials.toString())
                val offset = pageStart(optional("cursor"), key, total)
                fun <T> Iterable<T>.page() = drop(offset).take(8)
                if (offset + 8 < total) put("cursor", nextPage(offset + 8, key))
                put("tests", buildJsonObject {
                    put("complete", tests.complete)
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
                    put("missing_suites", JsonArray(tests.missingSuites.page().map { JsonPrimitive(it) }))
                    put("truncated", offset + 8 < total)
                })
            }
            status?.decision?.let { request ->
                put("decision", buildJsonObject {
                    put("request_id", request.id)
                    put("state", status.decisionState)
                    put("op", request.action.name.lowercase())
                    put("path", request.path)
                    request.sourceAlias?.let { put("source_alias", it) }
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
            snapshot.tree[path]?.let { put("file", it.info(path)) }
        }
    }
}
