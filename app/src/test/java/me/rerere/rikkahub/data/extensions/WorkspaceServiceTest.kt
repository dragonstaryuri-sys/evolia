package me.rerere.rikkahub.data.extensions

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceServiceTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = File(temp.root, "drafts")
    private val privateDir get() = File(temp.root, "local")
    private val legacy get() = File(root, "legacy")
    private val meta get() = File(legacy, "workspace.json")
    private var installed: WorkspaceBase? = null
    private var allowed = true
    private fun service(fault: (String) -> Unit = {}) = WorkspaceService(
        root, privateDir, { installed }, fault,
    )
    private fun actor(id: String = "1", chat: String = "chat", assistant: String = "main") =
        WorkspaceRequest(WorkspaceOwner(assistant, chat), "turn", id, 5, { allowed })

    private fun scaffold(at: File = legacy, version: String = "1.0.0") {
        ExtensionTemplates.scaffold("Old", "demo.app", ExtensionType.MINI_APP,
            ExtensionTemplates.TEMPLATE_EMPTY_MINIAPP).forEach { (path, content) ->
            val text = if (path == "manifest.json") {
                checkNotNull(ExtensionCreator.rewriteManifestVersionJson(content, version))
            } else content
            File(at, path).apply { parentFile!!.mkdirs() }.writeText(text)
        }
    }

    private suspend fun fails(code: WorkspaceError, action: suspend () -> Any?) {
        val failure = runCatching { action() }.exceptionOrNull()
        assertEquals(failure.toString(), code, (failure as? WorkspaceException)?.code)
    }

    @Test fun discoverDoesNotClaimOrModifyAndExactNamesRequirePickingAnId() = runBlocking {
        scaffold()
        val ws = service()
        val old = ws.discover("OLD", null, actor()).items.single()
        assertEquals("legacy", old.draft)
        assertFalse(old.owned)
        assertFalse(meta.exists())
        val first = ws.create("Budget", ExtensionType.MINI_APP)
        val second = ws.create("Budget", ExtensionType.TOOL)
        val active = ws.create("Another", ExtensionType.TOOL, agent = actor("active"))
        val candidates = ws.discover("bud", null, actor()).items
        assertEquals(setOf(first.id, second.id), candidates.map { it.draft }.toSet())
        assertTrue(candidates.none { it.owned })
        assertTrue(ws.requests.value.isEmpty())
        fails(WorkspaceError.AMBIGUOUS_TARGET) {
            ws.create("  Ｂudget ", ExtensionType.MINI_APP, agent = actor("collision"))
        }
        assertEquals(4, ws.list().size)
        assertEquals(active.id, ws.open(active.id, actor()).id)
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.fromInstalled(first.meta.appId!!, actor("pick")) }
        assertTrue(ws.decide(ws.requests.value.getValue(first.id), true) { 5L })
        assertEquals(first.id, ws.discover("budget", null, actor()).items.single { it.owned }.draft)
        assertTrue(ws.discover(null, null, actor(chat = "other")).items.any { it.owned })
        assertTrue(ws.discover(null, null, actor(assistant = "other")).items.none { it.owned })
        fails(WorkspaceError.DENIED) { ws.read(second.id, null, actor()) }
        allowed = false
        fails(WorkspaceError.DENIED) { ws.discover(null, null, actor()) }
    }

    @Test fun discoveryUsesInstalledManifestAndHidesNonModifiableItems() = runBlocking {
        val src = temp.newFolder("installed")
        scaffold(src)
        val base = WorkspaceBase(src, "1.0.0", ExtensionType.MINI_APP, "installed")
        val ws = WorkspaceService(root, privateDir, { appId -> base.takeIf { appId == "demo.app" } },
            installedCatalog = { mapOf("demo.app" to base) })
        val target = ws.discover("old", null, actor()).items.single()
        assertNull(target.draft)
        assertEquals("demo.app", target.appId)
        fails(WorkspaceError.AMBIGUOUS_TARGET) { ws.create("Old", "tool", agent = actor("same")) }
        val draft = ws.fromInstalled(target.appId, actor("copy"))
        val pair = ws.discover(null, null, actor()).items
        assertEquals(2, pair.size)
        assertEquals("1.0.0", pair.single { it.draft == null }.version)
        assertEquals("1.0.1", pair.single { it.draft == draft.id }.version)
        val manifest = File(src, "manifest.json")
        manifest.writeText(manifest.readText().replaceFirst("{", """{"development":{"allow_modification":false},"""))
        assertTrue(ws.discover(null, null, actor()).items.isEmpty())
        val export = ws.discover(null, null, actor(), exportOnly = true).items.single()
        assertEquals(target.appId, export.appId)
        assertFalse(export.editable)
        assertNull(export.draft)
        fails(WorkspaceError.BASE_CHANGED) { ws.fromInstalled(target.appId, actor("blocked"), target.version) }
        fails(WorkspaceError.BASE_CHANGED) { ws.open(draft.id, actor(), true) }
    }

    @Test fun installedIdentityAndExportReceiptSurviveSameNameDraftAndServiceRestart() = runBlocking {
        val src = temp.newFolder("exportable")
        scaffold(src)
        val base = WorkspaceBase(src, "1.0.0", "mini_app", "private-install-stamp")
        fun fresh() = WorkspaceService(root, privateDir, { base }, installedCatalog = { mapOf("demo.app" to base) })
        val ws = fresh()
        val copy = ws.fromInstalled("demo.app", actor("copy"))
        val target = ws.discover("Old", null, actor()).items.single { it.draft == null }
        assertEquals("1.0.0", target.version)
        fails(WorkspaceError.BASE_CHANGED) { ws.exportRequest(target.appId, copy.meta.version, actor(), true) }
        val ticket = ws.exportRequest(target.appId, target.version, actor(), true).first
        ws.finishExport(ticket, "exported")
        val restarted = fresh()
        val (receipt, state) = restarted.exportRequest(target.appId, target.version, actor(), false)
        assertEquals("exported", state)
        assertEquals(ticket.id, receipt.id)
        assertTrue(restarted.exports.value.isEmpty())
        assertFalse(File(privateDir, "host-decisions.json").readText().contains(base.stamp))
        fails(WorkspaceError.NOT_FOUND) {
            restarted.exportRequest(target.appId, target.version, actor(chat = "other"), false)
        }
        fails(WorkspaceError.NOT_FOUND) {
            restarted.exportRequest(target.appId, target.version, actor(assistant = "other"), false)
        }
        val next = restarted.exportRequest(target.appId, target.version, actor(), true).first
        assertNotEquals(ticket.id, next.id)
        assertEquals("outcome_unknown", fresh().exportRequest(target.appId, target.version, actor(), false).second)
        restarted.finishExport(next, "declined")
        assertEquals("declined", fresh().exportRequest(target.appId, target.version, actor(), false).second)
    }

    @Test fun explicitVersionKeepsStaleCopyAndResumesOnlyCurrentBase() = runBlocking {
        val src = temp.newFolder("installed")
        scaffold(src)
        var base = WorkspaceBase(src, "1.0.0", "mini_app", "first")
        fun fresh() = WorkspaceService(root, privateDir, { base }, installedCatalog = { mapOf("demo.app" to base) })
        val ws = fresh()
        val copy = ws.fromInstalled("demo.app", actor("copy"))
        ws.write(copy.id, "README.md", "local changes", copy.rev, actor("edit"))
        scaffold(src, "1.0.2")
        base = base.copy(version = "1.0.2", stamp = "upgrade")
        val pair = ws.discover("Old", null, actor()).items
        assertFalse(pair.single { it.draft == copy.id }.editable)
        val target = pair.single { it.draft == null }
        assertEquals("1.0.2", target.version)
        fails(WorkspaceError.BASE_CHANGED) { ws.fromInstalled(target.appId, actor("implicit")) }
        fails(WorkspaceError.BASE_CHANGED) { ws.fromInstalled(target.appId, actor("old"), "1.0.0") }
        val current = ws.fromInstalled(target.appId, actor("new"), target.version)
        assertNotEquals(copy.id, current.id)
        assertEquals("1.0.3", current.meta.version)
        assertEquals(2, ws.list().size)
        assertEquals(current.id, fresh().fromInstalled(target.appId, actor("again")).id)
        assertEquals("local changes", ws.read(copy.id, "README.md", review = true).text)
        fails(WorkspaceError.BASE_CHANGED) { ws.open(copy.id, actor(), true) }
        // 同一主助手的其他会话可直接续用已绑定草稿；不同主助手才需要接管。
        assertEquals(current.id, ws.fromInstalled(target.appId, actor("other", "other"), target.version).id)
        fails(WorkspaceError.TAKEOVER_REQUIRED) {
            ws.fromInstalled(target.appId, actor("other", "other", assistant = "other"), target.version)
        }
        assertEquals(2, ws.list().size)
        base = base.copy(stamp = "same-version-reinstall")
        assertFalse(ws.discover(null, null, actor()).items.single { it.draft == current.id }.editable)
        val latest = ws.fromInstalled(target.appId, actor("reinstalled"), target.version)
        assertNotEquals(current.id, latest.id)
        assertEquals(3, ws.list().size)
    }

    @Test fun takeoverAnswerSurvivesRestartWithoutGrantingAccess() = runBlocking {
        val ws = service()
        val draft = ws.create("Manual", "tool")
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open(draft.id, actor(), true) }
        val request = ws.requests.value.getValue(draft.id)
        assertEquals("pending", ws.takeoverState(request.requestId, actor()))
        assertTrue(ws.decide(request, false) { 5L })
        val reopened = service()
        assertEquals("declined", reopened.takeoverState(request.requestId, actor()))
        fails(WorkspaceError.NOT_FOUND) { reopened.takeoverState(request.requestId, actor(assistant = "other")) }
        fails(WorkspaceError.DENIED) { reopened.read(draft.id, null, actor()) }
        fails(WorkspaceError.TAKEOVER_REQUIRED) { reopened.open(draft.id, actor(), true) }
        val next = reopened.requests.value.getValue(draft.id)
        assertEquals("expired", service().takeoverState(next.requestId, actor()))
        assertTrue(reopened.decide(next, true) { 5L })
        assertEquals("approved", service().takeoverState(next.requestId, actor()))
        assertEquals("declined", service().takeoverState(request.requestId, actor()))
    }

    @Test fun discoveryCursorCannotCrossConversationsChangeQueryOrReplayAfterAnEdit() = runBlocking {
        val ws = service()
        repeat(13) { ws.create("Ledger-$it", ExtensionType.TOOL) }
        val first = ws.discover("Ledger", null, actor())
        val cursor = checkNotNull(first.cursor)
        assertEquals(12, first.items.size)
        assertEquals(1, ws.discover("Ledger", cursor, actor()).items.size)
        fails(WorkspaceError.INVALID_CURSOR) { ws.discover("Ledger", cursor, actor(chat = "other")) }
        fails(WorkspaceError.INVALID_CURSOR) { ws.discover("L", cursor, actor()) }
        ws.create("Ledger-new", ExtensionType.TOOL)
        fails(WorkspaceError.INVALID_CURSOR) { ws.discover("Ledger", cursor, actor()) }
    }

    @Test fun duplicateLegacyAppIdsRequireExplicitDraftSelection() = runBlocking {
        val ws = service()
        scaffold()
        scaffold(File(root, "other"))
        assertEquals(setOf("legacy", "other"), ws.discover("Old", null, actor()).items.map { it.draft }.toSet())
        fails(WorkspaceError.AMBIGUOUS_TARGET) { ws.fromInstalled("demo.app", actor()) }
        assertTrue(ws.requests.value.isEmpty())
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open("other", actor("select"), true) }
        assertEquals(setOf("other"), ws.requests.value.keys)
    }

    @Test fun editorRevisionsArePublishedOnlyAfterSuccessfulAgentWritesAndRemovedWithDraft() = runBlocking {
        val ws = service()
        val id = ws.create("Ledger", ExtensionType.MINI_APP, agent = actor("create")).id
        assertNull(ws.agentRevisions.value[id])
        ws.write(id, "README.md", "changed", 1, actor("write"))
        assertEquals(2L, ws.agentRevisions.value[id])
        fails(WorkspaceError.REV_CONFLICT) { ws.write(id, "README.md", "stale", 1, actor("stale")) }
        assertEquals(2L, ws.agentRevisions.value[id])
        ws.changeFile(id, FileAction.MOVE, "README.md", 2, actor("move"), to = "notes.md")
        assertEquals(3L, ws.agentRevisions.value[id])
        assertTrue(ws.deleteDraft(id, 3))
        assertNull(ws.agentRevisions.value[id])
    }

    @Test fun pendingTakeoverHasOneRequesterAndExpiresWithoutGranting() = runBlocking {
        var now = 1000L
        val ws = WorkspaceService(root, privateDir, { null }, nowMs = { now })
        val id = ws.create("Manual", ExtensionType.TOOL).id
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open(id, actor(), true) }
        val original = ws.requests.value.getValue(id)
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open(id, actor("retry"), true) }
        // 同一主助手的其他会话共享同一个待决接管请求，不另开请求也不冲突。
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open(id, actor(chat = "second"), true) }
        fails(WorkspaceError.TAKEOVER_BUSY) { ws.open(id, actor(assistant = "other"), true) }
        assertEquals(original, ws.requests.value.getValue(id))
        now = original.expires
        assertFalse(ws.decide(original, true) { 5L })
        fails(WorkspaceError.DENIED) { ws.open(id, actor()) }
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open(id, actor(), true) }
        val expired = ws.requests.value.getValue(id)
        now = expired.expires + 1
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open(id, actor(chat = "second"), true) }
        assertFalse(ws.decide(expired, true) { 5L })
        val fresh = ws.requests.value.getValue(id)
        assertEquals("second", fresh.owner.conversation)
        ws.expireTakeover(expired)
        ws.expireTakeover(fresh)
        assertTrue(ws.decide(fresh, true) { 5L })
        assertEquals(id, ws.open(id, actor(chat = "second")).id)
        // 信任跟随主助手：同一主助手的另一会话无需再次接管。
        assertEquals(id, ws.open(id, actor()).id)
    }

    @Test fun oldFieldsAndUnknownKeysSurviveUpgradeAndEditInvalidatesValidation() = runBlocking {
        scaffold()
        meta.writeText("""{"version":"1.0.0","created_at":9,"updated_at":12,"extra":"keep","last_validation":{"level":"PASS","content_hash":"old","at":11}}""")
        val ws = service()
        val snapshot = ws.open("legacy")
        assertEquals(1L, snapshot.rev)
        assertEquals(9L, snapshot.meta.createdAt)
        assertEquals(12L, snapshot.meta.updatedAt)
        assertEquals("old", snapshot.meta.lastValidation?.contentHash)
        val saved = ws.write("legacy", "README.md", "新内容", 1)
        assertEquals(2L, saved.rev)
        assertNull(saved.meta.lastValidation)
        assertEquals(""""keep"""", Json.parseToJsonElement(meta.readText()).jsonObject["extra"].toString())
        assertEquals("新内容", service().read("legacy", "README.md").text)
        assertEquals(2L, service().open("legacy").rev)
    }

    @Test fun oldDraftWithoutMetadataStaysManualUntilExplicitTakeover() = runBlocking {
        scaffold()
        val ws = service()
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open("legacy", actor(), requestAccess = true) }
        val pending = ws.requests.value.getValue("legacy")
        assertTrue(ws.decide(pending, false) { 5L })
        fails(WorkspaceError.DENIED) { ws.read("legacy", "README.md", actor()) }
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open("legacy", actor(), requestAccess = true) }
        assertFalse(ws.decide(pending, true) { 5L })
        val request = ws.requests.value.getValue("legacy")
        assertTrue(ws.decide(request, true) { 5L })
        assertFalse(ws.decide(request, true) { 5L })
        assertEquals("demo.app", service().open("legacy", actor()).meta.appId)
        // 同一主助手跨会话共享信任；不同主助手仍被拒绝。
        assertEquals("demo.app", ws.read("legacy", "README.md", actor(chat = "other")).snapshot.meta.appId)
        fails(WorkspaceError.DENIED) { ws.read("legacy", "README.md", actor(assistant = "other")) }
        fails(WorkspaceError.DENIED) { ws.open("legacy", actor(assistant = "other")) }
        assertFalse(meta.readText().contains("chat"))
    }

    @Test fun invalidOrNewerMetadataIsNeverSilentlyReplaced() = runBlocking {
        scaffold()
        for (bad in listOf("{", """{"version":"1.0.0","format_version":17}""")) {
            meta.writeText(bad)
            fails(WorkspaceError.RECOVERY_REQUIRED) { service().open("legacy") }
            assertEquals("legacy", service().list().single().draftId)
            assertEquals("demo.app", service().read("legacy", null, review = true).snapshot.meta.appId)
            fails(WorkspaceError.RECOVERY_REQUIRED) { service().write("legacy", "README.md", "x", 1) }
            fails(WorkspaceError.DENIED) { service().read("legacy", "README.md", actor(), review = true) }
            assertEquals(bad, meta.readText())
        }
    }

    @Test fun inFlightEditsBlockAgentAndManualSaveKeepsTheAssistantBinding() = runBlocking {
        val ws = service()
        val draft = ws.create("Book", "mini_app", agent = actor())
        val id = draft.id
        val editor = ws.editor(id)
        editor.dirty()
        fails(WorkspaceError.EDITOR_BUSY) { ws.read(id, "manifest.json", actor()) }
        fails(WorkspaceError.EDITOR_BUSY) { ws.write(id, "README.md", "agent", 1, agent = actor("2")) }
        fails(WorkspaceError.EDITOR_BUSY) { ws.deleteDraft(id, 1) }
        ws.write(id, "README.md", "manual", 1)
        editor.close()
        // 人工保存保留助手绑定并推进修订（2026-12-26 仓库决定），agent 可直接续写，无需重新接管。
        assertEquals("manual", ws.read(id, "README.md", actor()).text)
        ws.write(id, "README.md", "manual2", 2, actor("2"))
        fails(WorkspaceError.REV_CONFLICT) { ws.write(id, "README.md", "stale", 1, actor("3")) }
        assertTrue(ws.requests.value.isEmpty())
        assertEquals("manual2", ws.read(id, "README.md").text)
    }

    @Test fun concurrentWritersCannotShareTheSameRevision() = runBlocking {
        scaffold()
        val ws = service()
        ws.open("legacy")
        val outcomes = (1..12).map { n -> async(Dispatchers.Default) {
            runCatching { ws.write("legacy", "README.md", "save-$n", 1) }
        } }.awaitAll()
        assertEquals(1, outcomes.count { it.isSuccess })
        assertEquals(11, outcomes.count { (it.exceptionOrNull() as? WorkspaceException)?.code == WorkspaceError.REV_CONFLICT })
        assertEquals(2L, service().open("legacy").rev)
        fails(WorkspaceError.REV_CONFLICT) { ws.deleteDraft("legacy", 1) }
    }

    @Test fun appIdTypeVersionAndReservedFilesRemainHostControlled() = runBlocking {
        scaffold()
        val ws = service()
        val original = ws.read("legacy", "manifest.json").text
        for (bad in listOf(original.replace("demo.app", "other.app"), original.replace("mini_app", "tool"), "{")) {
            fails(WorkspaceError.INVALID_MANIFEST) { ws.write("legacy", "manifest.json", bad, 1) }
        }
        for (path in listOf("../outside", "/root", "web//entry", "web/../x", "workspace.json",
            "Workspace.Json", ".evolia-tmp", "web/workspace.json", "web\\entry")) {
            fails(WorkspaceError.INVALID_PATH) { ws.write("legacy", path, "x", 1) }
        }
        fails(WorkspaceError.INVALID_PATH) { ws.deleteFile("legacy", "manifest.json", 1) }
        val secret = File(temp.root, "outside").apply { writeText("sentinel") }
        val link = File(legacy, "link").toPath()
        Files.createSymbolicLink(link, secret.toPath())
        fails(WorkspaceError.INVALID_PATH) { ws.read("legacy", "link") }
        fails(WorkspaceError.INVALID_PATH) { ws.write("legacy", "link", "x", 1) }
        assertEquals("sentinel", secret.readText())
        Files.delete(link)
        assertEquals(1L, ws.open("legacy").rev)
        val normalized = ws.write("legacy", "manifest.json", original.replace("1.0.0", "4.9.0"), 1)
        assertEquals("1.0.0", normalized.manifest?.version)
        assertEquals(2L, normalized.rev)
    }

    @Test fun writeIntentsRecoverBeforeAndAfterAtomicRename() = runBlocking {
        scaffold()
        val original = service().read("legacy", "README.md").text
        class SimulatedDeath : Error()
        for ((index, point) in listOf("intent", "files", "metadata").withIndex()) {
            val ws = service { if (it == point) throw SimulatedDeath() }
            val before = ws.open("legacy")
            val failure = runCatching { ws.write("legacy", "README.md", point, before.rev) }.exceptionOrNull()
            assertTrue(failure is SimulatedDeath)
            repeat(2) {
                val after = service().read("legacy", "README.md")
                assertEquals(if (index == 0) original else point, after.text)
                assertEquals(index + 1L, after.snapshot.rev)
            }
        }
    }

    @Test fun restartingAfterAFileSwapCompletesOwnershipAndReceiptOnlyOnce() = runBlocking {
        class SimulatedDeath : Error()
        val ws = service { if (it == "files") throw SimulatedDeath() }
        val first = runCatching { ws.create("Book", "mini_app", agent = actor("new")) }
        assertTrue(first.exceptionOrNull() is SimulatedDeath)
        val draft = service().create("Book", "mini_app", agent = actor("new"))
        assertEquals(1, service().list().size)
        val write = actor("write")
        val result = runCatching { ws.write(draft.id, "README.md", "after", 1, write) }
        assertTrue(result.exceptionOrNull() is SimulatedDeath)
        repeat(2) {
            assertEquals(2L, service().write(draft.id, "README.md", "after", 1, write).rev)
            assertEquals("after", service().read(draft.id, "README.md", actor()).text)
        }
        assertFalse(privateDir.walk().filter { it.isFile }.any { "after" in it.readText() })
    }

    @Test fun ambiguousRecoveryStopsWithoutDeletingEvidence() = runBlocking {
        scaffold()
        class SimulatedDeath : Error()
        val ws = service { if (it == "files") throw SimulatedDeath() }
        runCatching { ws.write("legacy", "README.md", "write", 1) }
        File(legacy, "README.md").writeText("other")
        fails(WorkspaceError.RECOVERY_REQUIRED) { service().open("legacy") }
        assertTrue(File(privateDir, "intents/legacy.json").isFile)
        assertEquals("other", File(legacy, "README.md").readText())
    }

    @Test fun ioFailureAndRevocationBeforeSwapKeepOriginal() = runBlocking {
        val first = service().create("Budget", "tool", agent = actor("open"))
        val original = service().read(first.id, "README.md").text
        val failing = service { if (it == "intent") throw IOException() }
        fails(WorkspaceError.IO_ERROR) { failing.write(first.id, "README.md", "failed", 1) }
        val revoked = service { if (it == "intent") allowed = false }
        fails(WorkspaceError.DENIED) { revoked.write(first.id, "README.md", "revoked", 1, actor("write")) }
        val after = service().read(first.id, "README.md")
        assertEquals(1L, after.snapshot.rev)
        assertEquals(original, after.text)
    }

    @Test fun repeatedAgentCallIsIdempotentAndDifferentInputIsRejected() = runBlocking {
        val one = service().create("Budget", "mini_app", agent = actor("open"))
        assertEquals(one.id, service().create("Budget", "mini_app", agent = actor("open")).id)
        fails(WorkspaceError.INVOCATION_CONFLICT) { service().create("Other", "mini_app", agent = actor("open")) }
        val write = actor("write")
        repeat(2) { assertEquals(2L, service().write(one.id, "README.md", "value", 1, write).rev) }
        fails(WorkspaceError.INVOCATION_CONFLICT) { service().write(one.id, "README.md", "other", 1, write) }
        fails(WorkspaceError.REV_CONFLICT) { service().write(one.id, "README.md", "other", 1, actor("new")) }
        val two = service().create("Other", "tool", agent = actor("second"))
        fails(WorkspaceError.DENIED) { service().read(one.id, "README.md", actor()) }
        assertEquals(one.id, service().open(one.id, actor(), true).id)
        fails(WorkspaceError.DENIED) { service().read(two.id, "README.md", actor()) }
        assertEquals("value", service().read(one.id, "README.md", actor()).text)
    }

    @Test fun updatingRemovingOrChangingBaseStopsAnExistingDraft() = runBlocking {
        val src = File(temp.root, "base")
        scaffold(src)
        val base = WorkspaceBase(src, "1.0.0", "mini_app", "first")
        installed = base
        val ws = service()
        val draft = ws.fromInstalled("demo.app")
        assertEquals(draft.id, ws.fromInstalled("demo.app").id)
        assertEquals("1.0.1", draft.meta.version)
        assertEquals("1.0.0", draft.meta.baseVersion)
        val content = File(src, "README.md").readText()
        ws.write(draft.id, "README.md", "only draft", 1)
        assertEquals(content, File(src, "README.md").readText())
        for (changed in listOf(null, base.copy(stamp = "reinstalled"), base.copy(version = "1.0.2"))) {
            installed = changed
            fails(WorkspaceError.BASE_CHANGED) { ws.write(draft.id, "README.md", "attempt", 2) }
        }
        installed = base
        val manifestFile = File(src, "manifest.json")
        manifestFile.writeText(manifestFile.readText().replaceFirst("{", """{"development":{"allow_modification":false},"""))
        fails(WorkspaceError.BASE_CHANGED) { ws.fromInstalled("demo.app") }
        fails(WorkspaceError.BASE_CHANGED) { ws.write(draft.id, "README.md", "attempt", 2) }
        assertEquals("only draft", File(root, "${draft.id}/README.md").readText())
    }

    @Test fun takeoverChecksOriginalContentAndCurrentGrantAfterWaiting() = runBlocking {
        scaffold()
        val ws = service()
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open("legacy", actor(), true) }
        val original = ws.requests.value.getValue("legacy")
        assertFalse(meta.exists())
        File(legacy, "README.md").writeText("changed outside editor")
        assertFalse(ws.decide(original, true) { 5L })
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open("legacy", actor(), true) }
        var epoch = 5L
        assertFalse(ws.decide(ws.requests.value.getValue("legacy"), true) { epoch++ })
        fails(WorkspaceError.DENIED) { ws.read("legacy", "README.md", actor()) }
    }

    @Test fun textOnlyAgentCannotReplaceBinaryOrOversizedSourceFiles() = runBlocking {
        scaffold()
        File(legacy, "binary").writeBytes(byteArrayOf(0, -1))
        File(legacy, "large").writeText("a".repeat(WorkspaceService.AGENT_TEXT_BYTES + 1))
        val ws = service()
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open("legacy", actor(), true) }
        assertTrue(ws.decide(ws.requests.value.getValue("legacy"), true) { 5L })
        fails(WorkspaceError.NOT_TEXT) { ws.read("legacy", "binary", actor()) }
        fails(WorkspaceError.NOT_TEXT) { ws.write("legacy", "binary", "text", 1, actor()) }
        fails(WorkspaceError.QUOTA_EXCEEDED) { ws.write("legacy", "large", "text", 1, actor()) }
        assertArrayEquals(byteArrayOf(0, -1), File(legacy, "binary").readBytes())
        assertEquals(1L, ws.open("legacy").rev)
    }

    @Test fun generatedNameCannotChangeTemplateStructure() = runBlocking {
        val name = """123 "<p> &"""
        val draft = service().create(name, "mini_app")
        assertEquals(name, draft.manifest?.name)
        assertTrue(draft.meta.appId!!.matches(Regex(ExtensionConstants.APP_ID_REGEX)))
        val html = service().read(draft.id, "web/index.html").text
        assertTrue(html.contains("&lt;p&gt; &amp;"))
    }

    @Test fun externalContentChangeCannotUseTheEditorBaseline() = runBlocking {
        scaffold()
        val ws = service()
        val rev = ws.open("legacy").rev
        File(legacy, "README.md").writeText("external")
        fails(WorkspaceError.REV_CONFLICT) { ws.write("legacy", "README.md", "stale", rev) }
        assertEquals("external", ws.read("legacy", "README.md").text)
        assertEquals(rev + 1, ws.open("legacy").rev)
    }
}
