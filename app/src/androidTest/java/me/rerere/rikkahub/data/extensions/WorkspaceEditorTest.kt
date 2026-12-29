package me.rerere.rikkahub.data.extensions

import android.content.ContextWrapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.ai.tools.ExtensionAgentTools
import me.rerere.rikkahub.data.extensions.runtime.*
import me.rerere.rikkahub.data.extensions.development.executeWorkspaceOp
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity
import me.rerere.rikkahub.core.data.repository.ExtensionRepository
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.ui.pages.extension.DraftEditorState
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

internal class ExtensionTestFixture {
    val id = UUID.randomUUID().toString()
    val host = InstrumentationRegistry.getInstrumentation().targetContext
    val root = File(host.cacheDir, id).apply { check(mkdir()) }
    val context = object : ContextWrapper(host) {
        override fun getFilesDir() = File(root, "files").apply { mkdirs() }
        override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
    }
    val db = Room.databaseBuilder(host, AppDatabase::class.java, "workspace-$id.db").build()
    val repo = ExtensionRepository(db.extensionDao(), db.extensionToolConfigDao(), db.miniAppDataDao(), db.miniAppVersionDao())
    val creator = ExtensionCreator(context, repo)
    val installer = ExtensionInstaller(context, db, repo)
    val observers = SupervisorJob()
    val registry by lazy { ExtensionRegistry(context, repo, CoroutineScope(observers + Dispatchers.IO)) }
}

internal suspend fun withExtensionFixture(body: suspend ExtensionTestFixture.() -> Unit) {
    val f = ExtensionTestFixture()
    try { f.body() } finally {
        // Room observers may still be in a query after cancellation. Join before closing SQLite.
        f.observers.cancelAndJoin()
        f.db.close()
        f.host.deleteDatabase("workspace-${f.id}.db")
        f.root.deleteRecursively()
    }
}

class WorkspaceEditorTest {
    private fun fixture(body: suspend ExtensionTestFixture.() -> Unit) = runBlocking(Dispatchers.IO) {
        withExtensionFixture(body)
    }

    @Test fun verifiedCandidateBecomesACallableToolOnlyForSelectedAssistant() = fixture {
        val runtime = ExtensionToolRuntime(context, MiniAppStorageService(repo, registry), ExtensionNetworkService())
        val ws = creator.workspace
        val owner = Assistant(isMain = true)
        fun agent(call: String) = WorkspaceRequest(WorkspaceOwner(owner.id.toString(), id), "turn", call, 1) { true }
        val draft = ws.create("Echo", "tool", agent = agent("new")).id
        val checked = ws.checkCandidate(draft, 1, agent("check"))
        assertEquals(CheckLevel.PASS, checked.level)
        val cases = Json.parseToJsonElement("""[{"input":{"count":42},"expect":{"path":"received.count","equals":42}}]""").jsonArray
        val report = ws.testTool(draft, 1, "my_tool", cases, agent("test"))
        assertEquals("PASS", report.result)
        val request = ws.requestReview(draft, 1, checked.index.id, agent("install"),
            exemptions = setOf("tool:my_tool:invalid", "tool:my_tool:exception"))
        val appId = checked.index.appId
        val needsDecision = runCatching {
            ws.publish(request, false, { true }, request.changes.toSet()) { _, _ ->
                val identity = UpgradeIdentity(appId, "Echo", checked.index.version, null, null, null,
                    checked.index.fileDigest, null, 2, 1L)
                throw DataUpgradeRequired(DataUpgradeReview(identity, null, emptyList()), "fixture")
            }
        }.exceptionOrNull()
        assertTrue(needsDecision is DataUpgradeRequired)
        assertEquals("awaiting_data_decision", ws.lastReview(draft, agent("wait"))?.state)
        val installed = ws.publish(request, false, { true }, request.changes.toSet()) { dir, guard ->
            val row = installer.installFromDirectory(dir, guard = guard)
            assertEquals(checked.index.files, packageTree(File(context.filesDir, row.installPath)))
            withTimeout(5000) { registry.installedExtensions.first { list -> list.any { it.appId == appId } } }
            "NOT_SELECTED"
        }
        assertEquals("NOT_SELECTED", installed)
        assertTrue(ExtensionAgentTools.buildExtensionAgentTools(registry, runtime, owner).isEmpty())
        assertEquals(ToolCallCheck.ASSISTANT_NOT_ENABLED, registry.checkToolCallable(appId, "my_tool", emptySet()))
        val enabled = owner.copy(enabledToolExtensionIds = setOf(appId))
        val call = ExtensionAgentTools.buildExtensionAgentTools(registry, runtime, enabled)
            .single { it.name == ExtensionAgentTools.TOOL_CALL_EXTENSION_TOOL }
        val response = call.execute(buildJsonObject {
            put("app_id", appId)
            put("tool_id", "my_tool")
            put("arguments", buildJsonObject { put("count", 42) })
        }).jsonObject
        assertEquals(JsonPrimitive(true), response["success"])
        assertEquals(JsonPrimitive(42), response.getValue("data").jsonObject.getValue("received").jsonObject["count"])
        assertTrue(ExtensionAgentTools.buildExtensionAgentTools(registry, runtime, Assistant()).isEmpty())
        assertEquals("installed", ws.lastReview(draft, agent("receipt"))?.state)
    }

    @Test fun sameTurnRevocationAndReinstallCannotReuseAnAssistantSelection() = fixture {
        val draft = creator.createDraft("Selection", ExtensionType.TOOL, ExtensionTemplates.TEMPLATE_EMPTY_TOOL)
        val source = File(ExtensionCreator.workspacesRoot(context), draft.draftId)
        val appId = installer.installFromDirectory(source).appId
        val selected = Assistant(isMain = true, enabledToolExtensionIds = setOf(appId))
        var current: Assistant? = selected
        val secondary = Assistant(enabledToolExtensionIds = setOf(appId))
        var other = secondary
        val live = ExtensionRegistry(context, repo, CoroutineScope(observers + Dispatchers.IO)) { owner ->
            if (owner.id == secondary.id) other else current
        }
        val runtime = ExtensionToolRuntime(context, MiniAppStorageService(repo, live), ExtensionNetworkService())
        withTimeout(5_000) { live.installedExtensions.first { it.singleOrNull()?.toolConfigs?.get("my_tool")?.enable == true } }
        val tools = ExtensionAgentTools.buildExtensionAgentTools(live, runtime, selected)
        val schema = tools.single { it.name == ExtensionAgentTools.TOOL_GET_EXTENSION_TOOL_SCHEMA }
        val call = tools.single { it.name == ExtensionAgentTools.TOOL_CALL_EXTENSION_TOOL }
        val args = buildJsonObject { put("app_id", appId); put("tool_id", "my_tool") }
        val model = me.rerere.ai.provider.Model()
        val secondTools = ExtensionAgentTools.buildExtensionAgentTools(live, runtime, secondary)
        assertTrue(schema.systemPrompt(model, emptyList()).contains(appId))
        assertTrue("input_schema" in schema.execute(args).jsonObject)
        current = selected.copy(enabledToolExtensionIds = emptySet())
        assertTrue(schema.systemPrompt(model, emptyList()).isEmpty())
        assertTrue("input_schema" in secondTools.first().execute(args).jsonObject)
        for (tool in tools) {
            val error = tool.execute(args).jsonObject.getValue("error").jsonObject
            assertEquals(JsonPrimitive(ExtensionToolError.ASSISTANT_NOT_ENABLED), error["code"])
        }
        current = null
        for (tool in tools) {
            val result = tool.execute(args).jsonObject
            assertFalse("input_schema" in result || "data" in result)
            assertEquals(JsonPrimitive(ExtensionToolError.ASSISTANT_NOT_AUTHORIZED), result.getValue("error").jsonObject["code"])
        }
        current = selected
        val managed = ExtensionInstaller(context, db, repo) { removed ->
            check(removed == appId)
            current = selected.copy(enabledToolExtensionIds = emptySet())
            other = secondary.copy(enabledToolExtensionIds = emptySet())
        }
        val manifest = File(source, "manifest.json")
        manifest.writeText(checkNotNull(ExtensionCreator.rewriteManifestVersionJson(manifest.readText(), "1.0.1")))
        managed.installFromDirectory(source)
        assertEquals(selected, current)
        assertEquals(secondary, other)
        val archive = File(root, "reimport.zip")
        ExtensionPackageExport.write(source, archive, ZipPackageReader().parseManifestFromDirectory(source), true, emptySet())
        managed.uninstall(appId)
        assertTrue(checkNotNull(current).enabledToolExtensionIds.isEmpty())
        assertTrue(other.enabledToolExtensionIds.isEmpty())
        current = selected // Simulated stale settings after interruption between the two stores.
        other = secondary
        val fresh = managed.installFromZip(archive, ExtensionSourceType.LOCAL_IMPORT,
            review = managed.reviewZip(archive, null, emptyList()))
        withTimeout(5_000) { live.installedExtensions.first { it.singleOrNull()?.installedAt == fresh.installedAt } }
        assertTrue(checkNotNull(current).enabledToolExtensionIds.isEmpty())
        assertTrue(ExtensionAgentTools.buildExtensionAgentTools(live, runtime, selected).isEmpty())
        assertEquals(JsonPrimitive(false), call.execute(args).jsonObject["success"])
        assertTrue(ExtensionAgentTools.buildExtensionAgentTools(live, runtime, secondary).isEmpty())
        assertEquals(JsonPrimitive(false), secondTools.last().execute(args).jsonObject["success"])
    }

    @Test fun zipUpdateBindsSelectedExtensionContentAndPreviousVersion() = fixture {
        val initial = creator.createDraft("First", ExtensionType.TOOL, ExtensionTemplates.TEMPLATE_EMPTY_TOOL)
        val source = File(ExtensionCreator.workspacesRoot(context), initial.draftId)
        val appId = installer.installFromDirectory(source).appId
        val target = withTimeout(5_000) { registry.installedExtensions.first { it.isNotEmpty() }.single() }
        val other = creator.createDraft("Other", ExtensionType.TOOL, ExtensionTemplates.TEMPLATE_EMPTY_TOOL)
        suspend fun zip(dir: File, name: String): File {
            val file = File(root, name)
            val manifest = ZipPackageReader().parseManifestFromDirectory(dir)
            ExtensionPackageExport.write(dir, file, manifest, true, emptySet())
            return file
        }
        val wrong = zip(File(ExtensionCreator.workspacesRoot(context), other.draftId), "other.zip")
        assertTrue(runCatching { installer.reviewZip(wrong, target, listOf(target)) }.isFailure)
        val same = zip(source, "same.zip")
        val unchanged = installer.reviewZip(same, target, listOf(target))
        assertTrue(runCatching { installer.installFromZip(same, ExtensionSourceType.LOCAL_IMPORT, review = unchanged) }.isFailure)
        val manifest = File(source, "manifest.json")
        fun version(next: String) {
            manifest.writeText(checkNotNull(ExtensionCreator.rewriteManifestVersionJson(manifest.readText(), next)))
        }
        version("1.0.2")
        val proper = zip(source, "proper.zip")
        val review = installer.reviewZip(proper, target, listOf(target))
        assertTrue(review.isUpdate)
        assertTrue(review.permissions.isEmpty())
        suspend fun rejected(file: File) {
            assertTrue(runCatching {
                installer.installFromZip(file, ExtensionSourceType.LOCAL_IMPORT, review = review)
            }.isFailure)
        }
        rejected(wrong)
        assertEquals(listOf(appId), repo.getAllExtensions().map { it.appId })
        version("1.0.1")
        installer.installFromDirectory(source)
        rejected(proper)
        val updated = withTimeout(5_000) {
            registry.installedExtensions.first { it.singleOrNull()?.version == "1.0.1" }.single()
        }
        val approved = installer.reviewZip(proper, updated, listOf(updated))
        installer.installFromZip(proper, ExtensionSourceType.LOCAL_IMPORT, review = approved)
        assertEquals("1.0.2", repo.getExtension(appId)?.version)
    }

    @Test fun installedStorageBindsHostAppAndRejectsCrossAppOverrides() = fixture {
        val draft = creator.createDraft("Stored", ExtensionType.MINI_APP, ExtensionTemplates.TEMPLATE_MIXED)
        val base = File(ExtensionCreator.workspacesRoot(context), draft.draftId)
        val manifest = File(base, "manifest.json")
        val json = Json.parseToJsonElement(manifest.readText()).jsonObject
        manifest.writeText(JsonObject(json + mapOf(
            "permissions" to Json.parseToJsonElement("""["storage.read","storage.write"]"""),
            "storage" to Json.parseToJsonElement("""{"schema_version":1,"collections":[{"name":"items"}]}""")
        )).toString())
        val ext = installer.installFromDirectory(base, grantNewPermissions = true)
        withTimeout(5000) { registry.installedExtensions.first { entries -> entries.any { it.appId == ext.appId } } }
        val runtime = ExtensionToolRuntime(context, MiniAppStorageService(repo, registry), ExtensionNetworkService())
        val result = runtime.execute(ExtensionToolRuntime.ToolExecutionRequest(ext.appId, "my_tool",
            """
            var id = evolia.storage.insert("items",{amount:42,id:"business-id"});
            var rejected = 0;
            for (const bad of [undefined,null,[],1,true,"wrong"]) {
                try { evolia.storage.update("items",id,bad); }
                catch (err) { if (err.code === "INVALID_ARGUMENTS") rejected++; }
            }
            var entry = evolia.storage.listEntries("items").items[0];
            if (rejected !== 6 || entry.id !== id || entry.data.id !== "business-id") throw Error("contract");
            var spoof = JSON.parse(__evoliaStorageList(JSON.stringify({app_id:"foreign", collection:"items"})));
            ({amount:evolia.storage.list("items").items[0].amount, spoof:spoof.ok})
            """.trimIndent(), JsonObject(emptyMap()), setOf("storage.read", "storage.write")))
        assertTrue(result.errorCode, result.success)
        assertEquals(JsonPrimitive(42), result.data?.jsonObject?.get("amount"))
        assertEquals(JsonPrimitive(false), result.data?.jsonObject?.get("spoof"))
        assertEquals(1, repo.countMiniAppData(ext.appId, "items"))
        checkNotNull(ExtensionUse.read(ext.appId)).use {
            assertTrue(runCatching { installer.uninstall(ext.appId) }.exceptionOrNull() is ExtensionInstaller.InstallException)
            assertNotNull(repo.getExtension(ext.appId))
            assertEquals(1, repo.countMiniAppData(ext.appId, "items"))
        }
        installer.uninstall(ext.appId)
        assertNull(repo.getExtension(ext.appId))
    }

    @Test fun isolatedConsentClonesOnlyNamedFieldsWithoutStoringPrivateEvidence() = fixture {
        val appId = "fixture.consent"
        val source = File(root, "source")
        ExtensionTemplates.scaffold("Test", appId, ExtensionType.TOOL,
            ExtensionTemplates.TEMPLATE_EMPTY_TOOL).forEach { (path, text) ->
            File(source, path).apply { parentFile!!.mkdirs() }.writeText(text)
        }
        val manifest = File(source, "manifest.json")
        val fields = Json.parseToJsonElement(manifest.readText()).jsonObject
        manifest.writeText(JsonObject(fields + mapOf(
            "permissions" to Json.parseToJsonElement("""["storage.read","storage.write"]"""),
            "storage" to Json.parseToJsonElement("""{"schema_version":1,"collections":[{"name":"items"}]}""")
        )).toString())
        File(source, "tools/my_tool.js").writeText("""
            var before = evolia.storage.list('items').items;
            evolia.storage.insert('items', {amount:100});
            ({clean:before.length===0 || (before[0].amount===42 && !('memo' in before[0])),
              pre:before.length,private:before})
        """.trimIndent())
        installer.installFromDirectory(source)
        repo.insertMiniAppData(MiniAppDataEntity(appId = appId, collection = "items", recordId = "one",
            data = """{"amount":42,"memo":"unselected-marker"}""", createdAt = 1, updatedAt = 1))
        val ws = creator.workspace
        fun actor() = WorkspaceRequest(WorkspaceOwner("main", id), "turn", UUID.randomUUID().toString(), 9) { true }
        val draft = ws.fromInstalled(appId, actor()).id
        val checked = ws.checkCandidate(draft, 1, actor())
        assertEquals(checked.issues.toString(), CheckLevel.PASS, checked.level)
        val cases = Json.parseToJsonElement("""[{"input":{},"expect":{"path":"clean","equals":true}}]""").jsonArray
        val ordinary = ws.testTool(draft, 1, "my_tool", cases, actor())
        assertEquals("PASS", ordinary.result)
        val operation = buildJsonObject {
            put("draft", draft)
            put("rev", 1)
            put("tool_id", "my_tool")
            put("cases", cases)
            put("access", Json.parseToJsonElement("""{"purpose":"amount check","collection":"items","fields":["amount"]}"""))
        }
        val result = executeWorkspaceOp(ws, actor(), "test", operation)
        assertEquals(JsonPrimitive("pending"), result["status"])
        val review = ws.reviews.value.getValue(draft)
        var reads = 0
        fun session(allow: Boolean) = PrivateTestSession(checkNotNull(review.privateTest), TestConsent(review.id, allow, null),
            rows = { app, collection -> reads++; creator.testRows(app, collection) }, credential = { error("no secret") })
        assertTrue(runCatching { ws.privateTrial(review, session(false)) { true } }.isFailure)
        assertTrue(runCatching { ws.privateTrial(review, session(true)) { false } }.isFailure)
        assertEquals(0, reads)
        val accepted = session(true)
        assertEquals("verified", ws.privateTrial(review, accepted) { true })
        assertTrue(runCatching { ws.privateTrial(review, accepted) { true } }.isFailure)
        assertEquals(1, reads)
        assertEquals(1, repo.countMiniAppData(appId, "items"))
        val status = executeWorkspaceOp(ws, actor(), "status", buildJsonObject { put("draft", draft) })
        assertEquals(JsonPrimitive("verified"), status.getValue("review").jsonObject["state"])
        assertFalse(status.toString().contains("unselected-marker"))
        assertFalse(status.toString().contains("amount"))
        assertEquals(ordinary, ws.report(draft, ordinary.runId, actor()).second)
    }

    @Test fun staleEditorDoesNotReplaceDiskOrContinueNavigation() = fixture {
        val id = creator.createDraft("Book", ExtensionType.MINI_APP).draftId
        withContext(Dispatchers.Main) {
            val first = DraftEditorState(creator, id)
            val second = DraftEditorState(creator, id)
            first.load("README.md")
            second.load("README.md")
            first.edit("saved")
            second.edit("unsaved")
            assertTrue(first.save())
            var continued = false
            second.perform { continued = true }
            assertFalse(continued)
            assertTrue(second.dirty)
            assertEquals(R.string.workspace_conflict, second.failure)
            assertEquals("unsaved", second.text)
            assertEquals("saved", second.latest?.text)
            assertEquals("saved", creator.readFile(id, "README.md"))
            second.perform(flush = false) { second.load("README.md") }
            assertFalse(second.dirty)
            assertEquals("saved", second.text)
            second.edit("manual")
            second.perform { second.create("notes/test.md") }
            assertEquals("manual", creator.readFile(id, "README.md"))
            assertEquals("notes/test.md", second.document?.path)
            assertEquals(4L, second.rev)
        }
    }

    @Test fun cleanRefreshTracksAgentWritesAndPendingTakeoverButKeepsConcurrentTyping() = fixture {
        val ws = creator.workspace
        fun actor(call: String, conversation: String = id, assistant: String = "main") =
            WorkspaceRequest(WorkspaceOwner(assistant, conversation), "turn", call, 3L) { true }
        val draft = ws.create("Ledger", ExtensionType.MINI_APP, agent = actor("create")).id
        withContext(Dispatchers.Main) {
            val editor = DraftEditorState(creator, draft)
            editor.load("README.md")
            ws.write(draft, "README.md", "revised", 1, actor("write"))
            assertTrue(editor.refreshIfClean())
            assertEquals(2L, editor.rev)
            assertEquals("README.md", editor.document?.path)
            assertEquals("revised", editor.text)
            // 同一主助手跨会话删除直接生效，刷新跟进修订与文件回退。
            ws.changeFile(draft, FileAction.DELETE, "README.md", 2, actor("delete", "other"))
            assertTrue(editor.refreshIfClean())
            assertEquals(3L, editor.rev)
            assertEquals("manifest.json", editor.document?.path)
            // 删除后编辑器已在修订 3。先产生尚未显示的新修订，再由另一位主助手请求接管。
            ws.write(draft, "notes.md", "initial", 3, actor("setup"))
            val takeover = runCatching { ws.open(draft, actor("switch", "other", "other"), true) }.exceptionOrNull()
            assertEquals(WorkspaceError.TAKEOVER_REQUIRED, (takeover as? WorkspaceException)?.code)
            val request = ws.requests.value.getValue(draft)
            assertEquals(4L, request.rev)
            assertEquals(3L, editor.rev)
            assertTrue(editor.refreshIfClean())
            assertEquals(request.rev, editor.rev)
            assertFalse(editor.refreshIfClean())
            assertTrue(ws.decide(request, false) { 3L })
            val notice = ws.notices.value.single { it.request == request.requestId }
            assertEquals(request.owner, notice.owner)
            assertEquals("declined", notice.state)
            editor.load("notes.md")
            ws.write(draft, "notes.md", "another update", 4, actor("update"))
            // Start on Main and suspend on IO. The user types before the read can resume on Main.
            val refresh = async(start = CoroutineStart.UNDISPATCHED) { editor.refreshIfClean() }
            editor.edit("local edit")
            assertFalse(refresh.await())
            assertFalse(editor.refreshIfClean())
            assertEquals(4L, editor.rev)
            assertEquals("local edit", editor.text)
            assertTrue(editor.dirty)
            assertFalse(editor.save())
            assertEquals("another update", editor.latest?.text)
            assertEquals("local edit", editor.text)
        }
    }

    @Test fun missingPathAfterMoveOffersCopyOrReloadWithoutClobberingTheNewPath() = fixture {
        val ws = creator.workspace
        fun actor(call: String) = WorkspaceRequest(WorkspaceOwner("main", id), "turn", call, 3L) { true }
        val draft = ws.create("My app", ExtensionType.MINI_APP, agent = actor("create")).id
        withContext(Dispatchers.Main) {
            val copy = DraftEditorState(creator, draft)
            val reload = DraftEditorState(creator, draft)
            copy.load("README.md")
            reload.load("README.md")
            val original = copy.text
            ws.changeFile(draft, FileAction.MOVE, "README.md", 1, actor("move"), to = "docs/README.md")
            copy.edit("my notes")
            reload.edit("not needed")
            assertFalse(copy.save())
            assertNull(copy.latest)
            assertEquals(2L, copy.conflictRev)
            assertFalse(reload.save())
            reload.perform(flush = false) { reload.reload() }
            assertFalse(reload.dirty)
            assertEquals("manifest.json", reload.document?.path)
            copy.perform(flush = false) { copy.saveCopy("docs/README.md", 2) }
            assertTrue(copy.dirty)
            assertEquals(original, creator.readFile(draft, "docs/README.md"))
            copy.perform(flush = false) { copy.saveCopy("notes.md", 2) }
            assertFalse(copy.dirty)
            assertEquals("my notes", creator.readFile(draft, "notes.md"))
            assertEquals(3L, copy.rev)
        }
    }

    @Test fun rebasePreservesInputButOnlyAnExplicitSaveCanReplaceTheOtherText() = fixture {
        val id = creator.createDraft("Budget", ExtensionType.MINI_APP).draftId
        withContext(Dispatchers.Main) {
            val editor = DraftEditorState(creator, id)
            editor.load("README.md")
            creator.saveFile(id, "README.md", "saved", editor.rev)
            editor.edit("input")
            assertFalse(editor.save())
            editor.useLatestRevision()
            assertEquals(2L, editor.rev)
            assertTrue(editor.dirty)
            assertTrue(editor.needsExplicitSave)
            assertEquals("input", editor.text)
            assertFalse(editor.save())
            editor.perform { fail("cannot navigate") }
            assertEquals("saved", creator.readFile(id, "README.md"))
            editor.edit("merged input")
            assertTrue(editor.save(explicit = true))
            assertFalse(editor.needsExplicitSave)
            assertEquals("merged input", creator.readFile(id, "README.md"))
        }
    }

    @Test fun installedCopyIsIndependentAndWorkspaceMetadataIsExcluded() = fixture {
        val draft = creator.createDraft("Expenses", ExtensionType.MINI_APP)
        val validation = creator.validate(draft.draftId, 1)
        assertTrue(validation.errors.toString(), validation.errors.isEmpty())
        val installed = creator.workspace.install(draft.draftId, 1) { installer.installFromDirectory(it) }
        val base = File(context.filesDir, installed.installPath)
        assertFalse(File(base, ExtensionCreator.WORKSPACE_META_FILE).exists())
        assertTrue(creator.listDrafts().isEmpty())
        val next = creator.createDraftFromInstalled(installed.appId)
        assertEquals("1.0.1", next.version)
        val original = File(base, "README.md").readText()
        creator.saveFile(next.draftId, "README.md", "updated", next.rev)
        assertEquals(original, File(base, "README.md").readText())
        installer.uninstall(installed.appId)
        val fail = runCatching { creator.saveFile(next.draftId, "README.md", "bad", 2) }.exceptionOrNull()
        assertEquals(WorkspaceError.BASE_CHANGED, (fail as? WorkspaceException)?.code)
        assertEquals("updated", creator.workspace.read(next.draftId, "README.md", review = true).text)
        withContext(Dispatchers.Main) {
            val editor = DraftEditorState(creator, next.draftId)
            editor.load("README.md")
            assertTrue(editor.review)
            editor.edit("must stay read-only")
            assertEquals("updated", editor.text)
            assertFalse(editor.dirty)
        }
    }

    @Test fun retainedDataAndStaleApprovalCannotBecomeANewInstall() = fixture {
        val draft = creator.createDraft("Expenses", ExtensionType.MINI_APP)
        creator.validate(draft.draftId, 1)
        creator.saveFile(draft.draftId, "README.md", "edited", 1)
        var installed = false
        val failure = runCatching { creator.workspace.install(draft.draftId, 1) { installed = true } }.exceptionOrNull()
        assertEquals(WorkspaceError.REV_CONFLICT, (failure as? WorkspaceException)?.code)
        assertFalse(installed)
        repo.insertMiniAppData(MiniAppDataEntity(appId = draft.appId, collection = "items", recordId = "x",
            data = "{}", createdAt = 1L, updatedAt = 1L))
        val blocked = runCatching { creator.validate(draft.draftId, 2) }.exceptionOrNull()
        assertEquals(WorkspaceError.BASE_CHANGED, (blocked as? WorkspaceException)?.code)
        assertEquals(1, repo.countMiniAppData(draft.appId, "items"))
    }
}
