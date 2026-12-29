package me.rerere.rikkahub.data.extensions

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.extensions.development.DevOperationCatalog
import me.rerere.rikkahub.data.extensions.development.executeWorkspaceOp
import me.rerere.rikkahub.data.extensions.runtime.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceReviewTest {
    @get:Rule val temp = TemporaryFolder()
    private val owner = Assistant(isMain = true)
    private var now = 100L
    private fun actor(call: String = "read", chat: String = "one") =
        WorkspaceRequest(WorkspaceOwner(owner.id.toString(), chat), "turn", call, 7) { true }
    private val engine = DraftScriptEngine { _, args, authorize, _ ->
        authorize()
        if (args == null) ScriptResult() else ScriptResult(uid = 123, output = buildJsonObject { put("ok", true) })
    }
    private var viewed = false
    private val page = object : DraftPageEngine {
        override suspend fun run(candidate: FrozenCandidate, entry: String, steps: JsonArray,
            sdk: ScriptSdk, count: suspend (String) -> Int, authorize: () -> Unit): List<CaseResult> {
            authorize()
            check(steps.isEmpty())
            viewed = true
            return emptyList()
        }
    }
    private val cases = Json.parseToJsonElement("""[{"input":{},"expect":{"path":"ok","equals":true}}]""").jsonArray
    private val exemptions = setOf("tool:my_tool:invalid", "tool:my_tool:exception")
    private fun service() = WorkspaceService(File(temp.root, "drafts"), File(temp.root, "local"),
        { null }, engine = engine, pageEngine = page, nowMs = { now })
    private val ws by lazy { service() }
    private suspend fun fails(expected: WorkspaceError, block: suspend () -> Any?) {
        try { block(); fail("expected $expected") } catch (e: WorkspaceException) { assertEquals(expected, e.code) }
    }
    private suspend fun setup(warn: Boolean = false): WorkspaceReview {
        val id = ws.create("Budget", "tool", agent = actor("new")).id
        val rev = if (warn) ws.write(id, "tests/fixture.json", "{}", 1, actor("write")).rev else 1L
        val check = ws.checkCandidate(id, rev, actor())
        fails(WorkspaceError.TEST_REQUIRED) { ws.requestReview(id, rev, check.index.id, actor()) }
        ws.testTool(id, rev, "my_tool", cases, actor("test"))
        fails(WorkspaceError.TEST_REQUIRED) { ws.requestReview(id, rev, check.index.id, actor()) }
        return ws.requestReview(id, rev, check.index.id, actor(), exemptions = exemptions)
    }

    @Test fun migrationMustRetainTheOriginalLiveReviewAndCleanWorkspace() = runBlocking {
        val review = setup()
        assertTrue(ws.migrationPermitted(review) { true })
        assertFalse(ws.migrationPermitted(review) { false })
        assertFalse(ws.migrationPermitted(review.copy(epoch = review.epoch + 1)) { true })
        ws.editor(review.draft).use { editor ->
            editor.dirty()
            assertFalse(ws.migrationPermitted(review) { true })
        }
        assertTrue(ws.migrationPermitted(review) { true })
        ws.decline(review)
        assertFalse(ws.migrationPermitted(review) { true })
        val next = ws.requestReview(review.draft, review.index.rev, review.index.id, actor(), exemptions = exemptions)
        assertTrue(ws.migrationPermitted(next) { true })
        assertFalse(ws.migrationPermitted(review) { true })
        now = next.expires
        assertFalse(ws.migrationPermitted(next) { true })
    }

    @Test fun reviewRequiresCompleteChecksAndCannotGrantThroughArguments() = runBlocking {
        val r = setup(true)
        val args = buildJsonObject {
            put("draft", r.draft)
            put("rev", r.index.rev)
            put("candidate_id", r.index.id)
            put("exemptions", JsonArray(exemptions.map { JsonPrimitive(it) }))
        }
        val output = executeWorkspaceOp(ws, actor(), "request_install", args)
        assertEquals(JsonPrimitive("pending"), output["status"])
        assertEquals(JsonPrimitive(r.id), output["request_id"])
        val injected = buildJsonObject {
            put("op", "request_install")
            put("args", JsonObject(args + ("approve" to JsonPrimitive(true))))
        }
        assertNotNull(DevOperationCatalog.validate(injected, true, true))
        fails(WorkspaceError.REVIEW_REQUIRED) { ws.install(r.draft, r.index.rev) { error("manual bypass") } }
        fails(WorkspaceError.DENIED) { ws.publish(r, false, { true }) { _, _ -> error("unconfirmed WARN") } }
        fails(WorkspaceError.DENIED) { ws.publish(r, true, { true }) { _, _ -> error("unconfirmed exception") } }
        assertEquals("READY", ws.publish(r, true, { true }, r.changes.toSet()) { dir, guard ->
            assertEquals(r.index.files, packageTree(dir))
            assertFalse(File(dir, "workspace.json").exists())
            assertFalse(File(dir, "tests/fixture.json").exists())
            guard.checkBase()
            "READY"
        })
        fails(WorkspaceError.DENIED) { ws.publish(r, true, { true }) { _, _ -> error("replay") } }
        val restart = service()
        assertEquals("installed", restart.lastReview(r.draft, actor(chat = "two"))?.state)
        assertNull(restart.lastReview(r.draft, WorkspaceRequest(WorkspaceOwner("other", "two"), "turn", "call", 7) { true }))
        val status = executeWorkspaceOp(restart, actor(), "status", buildJsonObject { put("draft", r.draft) })
        assertEquals(JsonPrimitive("installed"), status.getValue("review").jsonObject["state"])
    }

    @Test fun rejectionRevocationExpiryAndEditsInvalidateOldClicks() = runBlocking {
        val r = setup()
        suspend fun cannotInstall(review: WorkspaceReview, enabled: Boolean) {
            fails(WorkspaceError.DENIED) { ws.publish(review, true, { enabled }, review.acknowledgements.toSet()) { _, _ -> error("stale") } }
        }
        cannotInstall(r, false)
        assertEquals("revoked", ws.lastReview(r.draft, actor())?.state)
        val rejected = ws.requestReview(r.draft, 1, r.index.id, actor(), exemptions = exemptions)
        ws.decline(rejected)
        assertEquals("declined", ws.lastReview(r.draft, actor())?.state)
        cannotInstall(r, true)
        val renewed = ws.requestReview(r.draft, 1, r.index.id, actor(), exemptions = exemptions)
        now = renewed.expires
        cannotInstall(renewed, true)
        assertEquals("expired", ws.lastReview(r.draft, actor())?.state)
        val latest = ws.requestReview(r.draft, 1, r.index.id, actor(), exemptions = exemptions)
        ws.write(r.draft, "README.md", "change", 1, actor("edit"))
        cannotInstall(latest, true)
        assertTrue(ws.reviews.value.isEmpty())
    }

    @Test fun retryingTestsRequiresFreshReviewAndFrozenFilesAreRechecked() = runBlocking {
        val r = setup()
        ws.testTool(r.draft, 1, "my_tool", cases, actor("again"))
        fails(WorkspaceError.DENIED) { ws.publish(r, true, { true }) { _, _ -> error("old tests") } }
        val next = ws.requestReview(r.draft, 1, r.index.id, actor(), exemptions = exemptions)
        val file = File(temp.root, "local/candidates/${r.draft}/${r.index.id}/package/manifest.json")
        check(file.setWritable(true))
        file.writeText("{}")
        fails(WorkspaceError.CONTENT_CHANGED) {
            ws.publish(next, true, { true }, next.changes.toSet()) { _, _ -> error("changed") }
        }
        assertEquals("invalidated",ws.lastReview(r.draft, actor())?.state)
    }

    @Test fun defaultsAndAssistantChoicesDoNotChangeOtherAssistants() = runBlocking {
        val r = setup()
        val other = Assistant(enabledToolExtensionIds = setOf("elsewhere"))
        val settings = Settings(assistants = listOf(owner, other))
        val selected = settings.selectForOwner(r, false, true)
        assertTrue(selected.assistants[0].selected(r.index))
        assertEquals(other, selected.assistants[1])
        assertEquals(settings, selected.selectForOwner(r, true, false))
        assertTrue(runCatching { selected.selectForOwner(r, false, true) }.isFailure)
    }

    @Test fun exportDoesNotGrantEditingAndOnlyTheOwnerCanReadItsOutcome() = runBlocking {
        val dir = File(temp.root, "installed").apply { mkdirs() }
        ExtensionTemplates.scaffold("Echo", "fixture.echo", "tool", ExtensionTemplates.TEMPLATE_EMPTY_TOOL)
            .forEach { (path, content) -> File(dir, path).apply { parentFile!!.mkdirs() }.writeText(content) }
        val export = WorkspaceService(File(temp.root, "drafts"), File(temp.root, "local"),
            { WorkspaceBase(dir, "1.0.0", "tool", "stamp") }, engine = engine)
        val request = export.exportRequest("fixture.echo", "1.0.0", actor(), true)
        assertEquals("pending", request.second)
        assertEquals(request, export.exportRequest("fixture.echo", "1.0.0", actor(), true))
        export.finishExport(request.first, "declined")
        export.finishExport(request.first, "exported")
        assertEquals("declined", export.exportRequest("fixture.echo", "1.0.0", actor(), false).second)
        fails(WorkspaceError.NOT_FOUND) { export.exportRequest("fixture.echo", "1.0.0", actor(chat = "two"), false) }
        fails(WorkspaceError.BASE_CHANGED) { export.exportRequest("fixture.echo", "1.0.1", actor(), true) }
        assertTrue(export.list().isEmpty())
    }

    @Test fun unchangedToolProofIsRecheckedAtInstallAndNeverRenamesTheOldRun() = runBlocking {
        val first = setup()
        val id = first.draft
        val next = ws.write(id, "README.md", "Documentation", first.index.rev, actor("doc"))
        assertFalse(id in ws.reviews.value)
        val checked = ws.checkCandidate(id, next.rev, actor())
        val review = ws.requestReview(id, next.rev, checked.index.id, actor("review"), exemptions = exemptions)
        assertNotEquals(first.index.id, review.index.id)
        assertEquals(first.runs, review.runs)
        assertEquals(first.index.id, ws.report(id, first.runs.single(), actor()).second.candidate)
        assertEquals(first.runs.single(), ws.status(id, actor()).tests!!.reused.values.single())
        fails(WorkspaceError.DENIED) { ws.publish(first, true, { true }, first.acknowledgements.toSet()) { _, _ -> error("stale") } }
        ws.publish(review, true, { true }, review.acknowledgements.toSet()) { _, guard ->
            assertEquals(checked.index, guard.index)
            guard.authorize()
            "READY"
        }
        assertEquals("installed", ws.lastReview(id, actor())?.state)
    }

    @Test fun decisionNotificationIsScopedOneShotAndDoesNotSurviveRestart() = runBlocking {
        val review = setup()
        assertTrue(ws.notices.value.isEmpty())
        now = 12345
        ws.decline(review)
        ws.decline(review)
        val notice = ws.notices.value.single()
        assertEquals(review.task.owner, notice.owner)
        assertEquals(review.id, notice.request)
        assertEquals(review.epoch, notice.epoch)
        assertEquals("declined", notice.state)
        assertEquals(now, notice.atMs)
        assertEquals(now, ws.lastReview(review.draft, actor())!!.completedAtMs)
        assertEquals("declined", ws.lastReview(review.draft, actor(chat = "other"))?.state)
        assertFalse(notice.payload().contains(review.task.owner.assistant))
        assertFalse(ws.takeNotice(notice.copy(), notice.owner, notice.epoch))
        assertTrue(ws.takeNotice(notice, notice.owner, notice.epoch))
        assertFalse(ws.takeNotice(notice, notice.owner, notice.epoch))
        assertTrue(service().notices.value.isEmpty())
    }

    @Test fun sharedDraftKeepsReviewStatusSharedButOnlyRequestingChatCanClaimTheNotice() = runBlocking {
        val creator = actor("create", "original")
        val requester = actor("preview", "second")
        val id = ws.create("Budget", "mini_app", ExtensionTemplates.TEMPLATE_MIXED, creator).id
        ws.checkCandidate(id, 1, requester)
        val review = ws.requestReview(id, 1, null, requester)
        assertEquals(creator.owner, review.task.owner)
        assertEquals(requester.owner, review.requester)
        assertSame(review, ws.requestReview(id, 1, null, actor("again", "third")))
        ws.preview(review) { true }
        assertEquals("viewed", ws.lastReview(id, creator)?.state)
        assertEquals("viewed", ws.lastReview(id, actor(chat = "third"))?.state)
        val notice = ws.notices.value.single()
        assertEquals(requester.owner, notice.owner)
        assertFalse(ws.takeNotice(notice, creator.owner, requester.epoch))
        assertFalse(ws.takeNotice(notice, requester.owner.copy(assistant = "other"), requester.epoch))
        assertFalse(ws.takeNotice(notice, requester.owner, requester.epoch + 1))
        assertTrue(ws.takeNotice(notice, requester.owner, requester.epoch))
        assertTrue(ws.notices.value.isEmpty())
    }

    @Test fun installedReceiptSurvivesRemovalOfDraftButCannotBeSentAfterExpiry() = runBlocking {
        val review = setup()
        ws.publish(review, true, { true }, review.acknowledgements.toSet()) { _, _ -> "NOT_SELECTED" }
        val notice = ws.notices.value.single()
        assertEquals("installed", notice.state)
        assertEquals("NOT_SELECTED", notice.availability)
        assertTrue(notice.canAutoSend)
        assertFalse(notice.copy(state = "outcome_unknown").canAutoSend)
        now += 600_000L
        assertFalse(ws.takeNotice(notice, notice.owner, notice.epoch))
        assertTrue(ws.notices.value.isEmpty())
    }

    @Test fun userPreviewIsNotATest() = runBlocking {
        val id = ws.create("Budget", "mini_app", ExtensionTemplates.TEMPLATE_MIXED, actor("new")).id
        val result = ws.checkCandidate(id, 1, actor())
        val request = ws.requestReview(id, 1, null, actor())
        assertFalse(viewed)
        ws.preview(request) { true }
        assertTrue(viewed)
        assertEquals("viewed", ws.lastReview(id, actor())?.state)
        fails(WorkspaceError.TEST_REQUIRED) { ws.requestReview(id, 1, result.index.id, actor()) }
    }
}
