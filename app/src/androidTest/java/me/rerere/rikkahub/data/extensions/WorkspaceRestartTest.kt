package me.rerere.rikkahub.data.extensions

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Only the dedicated host runner passes a restart step. The default suite never kills a process. */
class WorkspaceRestartTest {
    @Test fun resumeBudgetDraft() = runBlocking(Dispatchers.IO) {
        val options = InstrumentationRegistry.getArguments()
        val mode = options.getString("workspaceStep") ?: "normal"
        val token = options.getString("workspaceFixture") ?: UUID.randomUUID().toString()
        require(UUID.fromString(token).toString() == token)
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(app.noBackupFilesDir, "restart-fixture-$token")
        val marker = File(root, "checkpoint")
        val workspace = File(root, "workspaces")
        val local = File(root, "local")
        val owner = WorkspaceOwner("synthetic-main", "synthetic-conversation")
        fun call(id: String) = WorkspaceRequest(owner, "budget", id, 1) { true }
        fun service(point: String? = null) = WorkspaceService(workspace, local, { null }, checkpoint = {
            if (point != null && point == it) {
                check(mode.startsWith("stop-") && options.containsKey("workspaceFixture"))
                marker.outputStream().use { out -> out.write(mode.encodeToByteArray()); out.fd.sync() }
                android.os.Process.killProcess(android.os.Process.myPid())
                error("stop failed")
            }
        }, syntax = ExtensionDraftValidator.QuickJsSyntaxChecker)
        suspend fun create(ws: WorkspaceService) =
            ws.create("记账", "mini_app", ExtensionTemplates.TEMPLATE_MIXED, call("create"))
        val bad = "function total( {"
        val fixed = "({total: Number(arguments.amount || 0)})"
        val file = "tools/my_tool.js"
        val html = """<!doctype html><input id="amount"><button id="save">Save</button><output id="total"></output>
            <script>document.getElementById('save').onclick = function(){
            document.getElementById('total').textContent = document.getElementById('amount').value; };</script>"""
        if (mode == "normal" || mode == "stop-prepared") {
            check(root.mkdir())
            if (mode != "normal") { create(service("prepared")); fail("missing stop") }
        } else {
            val order = listOf("stop-prepared", "stop-intent", "stop-files", "stop-metadata", "verify")
            check(mode in order && marker.readText() == order[order.indexOf(mode) - 1])
        }
        val ws = service()
        if (mode in listOf("normal", "stop-intent", "stop-files")) {
            val start = create(ws)
            assertEquals(1L, start.rev)
            assertEquals(start.id, create(ws).id)
            assertEquals(1, ws.list().size)
            val write = if (mode == "normal") ws else service(mode.removePrefix("stop-"))
            write.write(start.id, file, bad, 1, call("broken"))
            check(mode == "normal")
        }
        val id = ws.list().single().draftId
        if (mode != "verify") {
            assertEquals(2L, ws.write(id, file, bad, 1, call("broken")).rev)
            assertEquals(bad, ws.read(id, file, call("read")).text)
            val report = ws.checkCandidate(id, 2, call("check-fail"))
            assertEquals(CheckLevel.FAIL, report.level)
            assertTrue(report.issues.any { it.path == file && it.code == "JS_SYNTAX" })
            val write = if (mode == "normal") ws else service("metadata")
            write.write(id, file, fixed, 2, call("repair"))
            check(mode == "normal")
        }
        val restored = service()
        assertEquals(3L, restored.status(id, call("resume")).snapshot.rev)
        assertNull(restored.status(id, call("resume")).checked)
        assertEquals(3L, restored.write(id, file, fixed, 2, call("repair")).rev)
        assertEquals(fixed, restored.read(id, file, call("read")).text)
        assertEquals(4L, restored.write(id, "web/index.html", html, 3, call("page")).rev)
        val passed = restored.checkCandidate(id, 4, call("check-pass"))
        assertEquals(CheckLevel.PASS, passed.level)
        assertEquals(2, passed.requiredTests.size)
        assertEquals(4L, service().open(id, call("resume")).rev)
        assertTrue(File(local, "intents").listFiles().orEmpty().isEmpty())
        assertTrue(File(local, "staging").listFiles().orEmpty().isEmpty())
        assertTrue(root.deleteRecursively())
    }
}
