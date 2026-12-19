package me.rerere.rikkahub.data.extensions.runtime

import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewFeature
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.ai.tools.ExtensionAgentTools
import me.rerere.rikkahub.data.extensions.*
import org.junit.Assert.*
import org.junit.Test

class DraftPageEngineTest {
    private val host = InstrumentationRegistry.getInstrumentation().targetContext
    private fun actor() = WorkspaceRequest(WorkspaceOwner("one", "two"), "turn", UUID.randomUUID().toString(), 1) { true }
    private fun array(json: String) = Json.parseToJsonElement(json).jsonArray

    @Test fun selectorAliasesCannotProveSavingButAnIndependentReadAfterReloadCan() = runBlocking(Dispatchers.IO) {
        val root = File(host.noBackupFilesDir, "notes-" + UUID.randomUUID())
        val ws = WorkspaceService(File(root, "source"), File(root, "local"), { null },
            engine = IsolatedDraftEngine(host), pageEngine = AndroidDraftPageEngine(host) { true })
        try {
            val id = ws.create("Notes", "mini_app", agent = actor()).id
            val html = """<!doctype html><html><body><input id="title"><select id="status">
                <option>one</option><option>two</option></select><button id="save">Save</button>"""
            val rev = ws.write(id, "web/index.html", "$html</body></html>", 1, actor()).rev
            val check = ws.checkCandidate(id, rev, actor())
            val input = """{"action":"input","selector":"#title","value":"abc"}"""
            val select = """{"action":"select","selector":"#status","value":"two"}"""
            for ((action, selector, text) in listOf(Triple(input, "#title", "abc"),
                Triple(input, "input", "abc"), Triple(select, "select", "two"))) {
                val report = ws.testTool(id, rev, null, null, actor(),
                    array("""[$action,{"action":"assert","selector":"$selector","equals":"$text"}]"""))
                if (report.cases.singleOrNull()?.error == "WORKER_WEBVIEW_UNSUPPORTED") {
                    assertEquals("BLOCKED", report.result)
                    return@runBlocking
                }
                assertEquals(report.toString(), "PASS", report.result)
                val coverage = ws.status(id, actor()).tests!!
                assertFalse(coverage.complete)
                assertFalse("frontend:interaction" in coverage.exemptible)
                assertEquals(WorkspaceError.TEST_REQUIRED, (runCatching {
                    ws.requestReview(id, rev, check.index.id, actor())
                }.exceptionOrNull() as WorkspaceException).code)
            }
            val base = Json.parseToJsonElement(ws.read(id, "manifest.json", actor()).text).jsonObject
            val manifest = JsonObject(base + ("storage" to Json.parseToJsonElement(
                """{"schema_version":1,"collections":[{"name":"notes"}]}""")))
            val updated = ws.write(id, "manifest.json", manifest.toString(), rev, actor())
            val page = ws.write(id, "web/index.html", """
                $html<span id="summary"></span><script>
                async function refresh() {
                  const rows = (await Evolia.storage.list("notes")).items;
                  document.getElementById("summary").textContent = rows.length ? rows[0].title : "empty";
                }
                document.getElementById("save").onclick = async () => {
                  await Evolia.storage.insert("notes", {title:document.getElementById("title").value});
                  await refresh();
                };
                refresh();
                </script></body></html>
            """.trimIndent(), updated.rev, actor())
            val corrected = ws.checkCandidate(id, page.rev, actor())
            val run = ws.testTool(id, page.rev, null, null, actor(), array("""[
                {"action":"assert","selector":"#summary","equals":"empty"}, $input,
                {"action":"click","selector":"#save"},
                {"action":"assert","selector":"#summary","equals":"abc"},
                {"action":"reload"},
                {"action":"assert","selector":"#title","equals":""},
                {"action":"assert","selector":"#summary","equals":"abc"},
                {"action":"count","collection":"notes","equals":1}
            ]"""))
            assertEquals(run.toString(), "PASS", run.result)
            assertEquals("interaction", run.cases[6].scenario)
            assertTrue(ws.status(id, actor()).tests!!.complete)
            assertTrue(ws.requestReview(id, page.rev, corrected.index.id, actor()).install)
        } finally { root.deleteRecursively() }
    }

    @Test fun pageDialogsNeedScriptedChoicesAndCloseMustBeObserved() = runBlocking(Dispatchers.IO) {
        val root = File(host.noBackupFilesDir, "dialogs-" + UUID.randomUUID())
        val ws = WorkspaceService(File(root, "source"), File(root, "local"), { null },
            engine = IsolatedDraftEngine(host), pageEngine = AndroidDraftPageEngine(host) { true })
        try {
            val id = ws.create("Dialogs", "mini_app", agent = actor()).id
            val initial = Json.parseToJsonElement(ws.read(id, "manifest.json", actor()).text).jsonObject
            val manifest = JsonObject(initial + ("permissions" to array("""["ui.dialog"]""")))
            val rev = ws.write(id, "manifest.json", manifest.toString(), 1, actor()).rev
            val page = ws.write(id, "web/index.html", """
                <!DOCTYPE html><html><body>
                <button id="ask">Ask</button><button id="exit">Exit</button><span id="value">none</span>
                <script>
                  document.querySelector('#ask').onclick = async () => {
                    const ok = await Evolia.ui.dialog({title:'Save',message:'Continue?'});
                    document.querySelector('#value').textContent = ok ? 'saved' : 'ignored';
                  };
                  document.querySelector('#exit').onclick = () => Evolia.navigation.close();
                </script></body></html>
            """.trimIndent(), rev, actor())
            val result = ws.checkCandidate(id, page.rev, actor())
            assertTrue(result.issues.toString(), result.level in setOf(CheckLevel.PASS, CheckLevel.WARN))
            suspend fun test(steps: String) = ws.testTool(id, page.rev, null, null, actor(), array("[$steps]"))
            val ask = """{"action":"click","selector":"#ask"}"""
            val reply = """{"action":"dialog","title":"Save","message":"Continue?","confirm":false}"""
            val close = """{"action":"close","equals":true}"""
            val label = """{"action":"assert","selector":"#value","equals":"none"}"""
            val run = test("""
                $ask,$reply,{"action":"assert","selector":"#value","equals":"ignored"},
                $ask,${reply.replace("false", "true")},{"action":"assert","selector":"#value","equals":"saved"},
                {"action":"click","selector":"#exit"},$close
            """.trimIndent())
            if (run.cases.singleOrNull()?.error == "WORKER_WEBVIEW_UNSUPPORTED") {
                assertEquals("BLOCKED", run.result)
                return@runBlocking
            }
            assertEquals(run.toString(), "PASS", run.result)
            assertTrue(run.simulated)
            assertEquals(listOf("false", "true"), run.cases.filter { it.action == "dialog" }.map { it.actual })
            assertEquals("true", run.cases.last().actual)
            assertTrue(ws.status(id, actor()).tests!!.complete)
            val changed = label.replace("none", "saved")
            assertTrue(test("$ask,$changed").cases.any { it.error == "UNEXPECTED_DIALOG" })
            assertTrue(test("$ask,${reply.replace("Save", "Other")},$label").cases.any { it.error == "UNEXPECTED_DIALOG" })
            assertTrue(test("""{"action":"click","selector":"#exit"},$changed""").cases.any { it.error == "UNEXPECTED_CLOSE" })
            assertEquals("CLOSE_NOT_OBSERVED", test("$label,$close").cases.last().error)
            assertEquals("DIALOG_NOT_OBSERVED", test("$label,$reply").cases.last().error)
        } finally { root.deleteRecursively() }
    }

    private val steps = array("""
        [
          {"action":"wait","selector":"#amount"},
          {"action":"assert","selector":"#clean","equals":"fresh"},
          {"action":"input","selector":"#amount","value":"12.50"},
          {"action":"click","selector":"#save"},
          {"action":"count","collection":"items","equals":1},
          {"action":"select","selector":"#category","value":"B"},
          {"action":"input","selector":"#amount","value":"7.50"},
          {"action":"click","selector":"#save"},
          {"action":"assert","selector":"#total","equals":"20.00"},
          {"action":"select","selector":"#filter","value":"A"},
          {"action":"assert","selector":"#total","equals":"12.50"},
          {"action":"select","selector":"#filter","value":"all"},
          {"action":"assert","selector":"#total","equals":"20.00"},
          {"action":"count","collection":"items","equals":2},
          {"action":"read","selector":"#total"}
        ]
    """)
    private val page = """
        <!DOCTYPE html><html><body>
        <span id="clean"></span><input id="amount" type="number">
        <select id="category"><option>A</option><option>B</option></select>
        <button id="save">Add</button>
        <select id="filter"><option>all</option><option>A</option></select>
        <span id="total"></span><script src="ledger.js"></script></body></html>
    """
    private val script = """
        const el = (id) => document.getElementById(id);
        el("clean").textContent = localStorage.getItem("marker") || "fresh";
        localStorage.setItem("marker","dirty");
        async function render() {
          const list = await Evolia.storage.list("items");
          const category = el("filter").value;
          const sum = list.items.filter(row => category === 'all' || row.category === category)
            .reduce((total, row) => total + row.amount, 0);
          el("total").textContent = sum.toFixed(2);
        }
        el("save").onclick = async () => {
          await Evolia.storage.insert("items", {amount: Number(el("amount").value), category: el("category").value});
          await render();
        };
        el("filter").onchange = render;
    """

    @Test fun ledgerSharesOnlyOneRunWithToolAndFailsClosedOnUnsupportedRenderer() = runBlocking(Dispatchers.IO) {
        val root = File(host.noBackupFilesDir, "ledger-" + UUID.randomUUID())
        var foreground = false
        val engine = AndroidDraftPageEngine(host) { foreground }
        val ws = WorkspaceService(File(root, "source"), File(root, "local"), { null },
            engine = IsolatedDraftEngine(host), pageEngine = engine)
        try {
            val id = ws.create("Budget", "mini_app", "mixed_miniapp", actor()).id
            var rev = 1L
            suspend fun save(path: String, body: String) { rev = ws.write(id, path, body, rev, actor()).rev }
            val base = Json.parseToJsonElement(ws.read(id, "manifest.json", actor()).text).jsonObject
            save("manifest.json", JsonObject(base + ("storage" to
                Json.parseToJsonElement("""{"collections":[{"name":"items"}]}"""))).toString())
            save("web/index.html", page)
            save("web/ledger.js", script)
            val sum = "evolia.storage.list('items',1,20).items.reduce((n,r)=>n+r.amount,0)"
            save("tools/my_tool.js", "1 + " + sum)
            val check = ws.checkCandidate(id, rev, actor())
            assertEquals(check.issues.toString(), CheckLevel.PASS, check.level)
            suspend fun run(expected: Int) = ws.testTool(id, rev, "my_tool",
                array("""[{"input":{},"expect":{"equals":$expected}}]"""), actor(), steps)
            assertEquals("NEEDS_FOREGROUND", run(20).cases.single().error)
            foreground = true
            val first = run(20)
            val supported = withContext(Dispatchers.Main) {
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                    WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            }
            if (!supported) {
                assertEquals(first.toString(), "BLOCKED", first.result)
                assertEquals("WORKER_WEBVIEW_UNSUPPORTED", first.cases.single().error)
                return@runBlocking
            }
            assertEquals(first.toString(), "FAIL", first.result)
            assertEquals(first.toString(), steps.size + 1, first.cases.size)
            assertTrue(first.cases.dropLast(1).all { it.passed })
            // Clicking a control but checking only an unrelated, unchanged label is still insufficient.
            val unchanged = ws.testTool(id, rev, null, null, actor(), array("""[
                {"action":"click","selector":"#save"},
                {"action":"assert","selector":"#clean","equals":"fresh"}
            ]"""))
            assertEquals("PASS", unchanged.result)
            val partial = ws.status(id, actor()).tests!!
            assertTrue("frontend:interaction" in partial.missingScenarios)
            assertFalse("frontend:interaction" in partial.exemptible)
            assertFalse("tool:my_tool:shared" in partial.exemptible)
            assertEquals("21", first.cases.last().actual)
            assertEquals(mapOf("frontend" to "PASS", "tool:my_tool" to "FAIL"), first.sections)
            assertFalse(ws.status(id, actor()).tests!!.complete)
            save("tools/my_tool.js", sum)
            assertEquals(CheckLevel.PASS, ws.checkCandidate(id, rev, actor()).level)
            assertEquals(setOf(first.suite), ws.status(id, actor()).tests!!.missingSuites)
            val second = run(20)
            assertEquals(second.toString(), "PASS", second.result)
            assertEquals("20.00", second.cases[steps.lastIndex].actual)
            assertEquals(first.suite, second.suite)
            val coverage = ws.status(id, actor()).tests!!
            assertEquals(setOf("tool:my_tool:invalid", "tool:my_tool:exception"), coverage.missingScenarios)
            assertTrue(second.cases.last().sharedRead)
            assertTrue(second.cases.any { it.scenario == "interaction" })
            assertFalse(coverage.complete)
            assertFalse(host.cacheDir.listFiles().orEmpty().any { it.name.startsWith("webview_draft_", true) })
            assertFalse(host.dataDir.listFiles().orEmpty().any { it.name.startsWith("app_webview_draft_") })
            val failed = ws.testTool(id, rev, null, null, actor(),
                array("""[{"action":"assert","selector":"#clean","equals":"dirty"}]"""))
            assertEquals(failed.toString(), "ASSERTION_FAILED", failed.cases.single().error)
            assertEquals("fresh", failed.cases.single().actual)
            val corrected = ws.testTool(id, rev, null, null, actor(),
                array("""[{"action":"assert","selector":"#clean","equals":"fresh"}]"""), suiteId = failed.suite)
            assertEquals("PASS", corrected.result)
            val approval = ws.requestReview(id, rev, second.candidate, actor(), exemptions = coverage.exemptible)
            assertTrue("replace:${failed.suite}" in approval.changes)
            // A10. Install the exact mixed candidate. Only records inserted after publication may be visible.
            withExtensionFixture {
                ws.publish(approval, true, { true }, approval.acknowledgements.toSet()) { source, guard ->
                    installer.installFromDirectory(source, grantNewPermissions = true, guard = guard)
                    "NOT_SELECTED"
                }
                val appId = approval.index.appId
                withTimeout(5000) { registry.installedExtensions.first { list -> list.any { it.appId == appId } } }
                val store = MiniAppStorageService(repo, registry)
                val runtime = ExtensionToolRuntime(context, store, ExtensionNetworkService())
                val owner = Assistant(isMain = true, enabledMiniAppIds = setOf(appId))
                val call = ExtensionAgentTools.buildExtensionAgentTools(registry, runtime, owner)
                    .single { it.name == ExtensionAgentTools.TOOL_CALL_EXTENSION_TOOL }
                suspend fun total(): Double {
                    val result = call.execute(buildJsonObject {
                        put("app_id", appId)
                        put("tool_id", "my_tool")
                        put("arguments", JsonObject(emptyMap()))
                    }).jsonObject
                    assertEquals(result.toString(), JsonPrimitive(true), result["success"])
                    return result.getValue("data").jsonPrimitive.double
                }
                assertEquals(0.0, total(), 0.0)
                for (amount in listOf(12.5, 7.5)) {
                    store.insert(appId, "items", buildJsonObject { put("amount", amount) })
                }
                assertEquals(20.0, total(), 0.0)
                assertEquals(2, repo.countMiniAppData(appId, "items"))
            }
        } finally { root.deleteRecursively() }
    }
}
