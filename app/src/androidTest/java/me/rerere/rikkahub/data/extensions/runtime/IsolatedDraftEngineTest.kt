package me.rerere.rikkahub.data.extensions.runtime

import android.os.Process
import java.io.File
import java.util.UUID
import me.rerere.rikkahub.data.extensions.*
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.extensions.WorkspaceError
import me.rerere.rikkahub.data.extensions.WorkspaceException
import org.junit.Assert.*
import org.junit.Test

class IsolatedDraftEngineTest {
    private val host get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val empty = buildJsonObject {}
    private suspend fun smoke(): ScriptResult {
        val result = IsolatedDraftEngine(host).run("6*7", empty, {}, null)
        assertNull(result.toString(), result.error)
        assertEquals(42, result.output!!.jsonPrimitive.int)
        assertTrue(result.uid > 0 && result.uid != Process.myUid())
        assertTrue(result.pid > 0 && result.pid != Process.myPid())
        return result
    }

    @Test fun compileDoesNotRunAndScriptGetsOnlyExplicitArguments() = runBlocking(Dispatchers.IO) {
        val engine = IsolatedDraftEngine(host)
        assertNull(engine.run("throw Error('no execution')", null, {}, null).error)
        assertEquals("JS_SYNTAX", engine.run("function broken(", null, {}, null).error)
        val result = engine.run("/*" + "x".repeat(400_000) + "*/ ({total: arguments.n * 2})",
            buildJsonObject { put("n", 21) }, {}, null)
        assertNull(result.toString(), result.error)
        assertEquals(42, result.output!!.jsonObject.getValue("total").jsonPrimitive.int)
        assertEquals("EXECUTION_FAILED", engine.run("throw Error('private')", empty, {}, null).error)
        assertEquals("OUTPUT_LIMIT", engine.run("'z'.repeat(52000)", empty, {}, null).error)
    }

    @Test fun timeoutReapsBusyNativeThreadAndAllowsANewProcess() = runBlocking(Dispatchers.IO) {
        val previous = smoke()
        val engine = IsolatedDraftEngine(host, 1500)
        val busy = "var end=Date.now()+10000;while(Date.now()<end){};1"
        repeat(2) { assertEquals("EXECUTION_TIMEOUT", engine.run(busy, empty, {}, null).error) }
        assertNotEquals(previous.pid, smoke().pid)
    }

    @Test fun sdkReplyRevocationAndCancellationAreBoundToTheLiveWorker() = runBlocking(Dispatchers.IO) {
        val engine = IsolatedDraftEngine(host)
        val success = engine.run("evolia.storage.list('items').total", empty, {}, { method, args ->
            check(method == "__evoliaStorageList" && args["collection"] == JsonPrimitive("items"))
            Json.parseToJsonElement("""{"ok":true,"value":{"total":2}}""").jsonObject
        })
        assertNull(success.toString(), success.error)
        assertEquals(2, success.output!!.jsonPrimitive.int)
        for (cancel in listOf(false, true)) {
            val entered = CompletableDeferred<Unit>()
            val allowed = AtomicBoolean(true)
            val task = async {
                try {
                    engine.run("evolia.ui.toast('test');var t=Date.now()+10000;while(Date.now()<t){}",
                        empty, { if (!allowed.get()) throw WorkspaceException(WorkspaceError.DENIED) }) { _, _ ->
                        entered.complete(Unit)
                        buildJsonObject { put("ok", true) }
                    }
                    null
                } catch (failure: WorkspaceException) { failure.code }
            }
            withTimeout(10_000) { entered.await() }
            if (cancel) task.cancelAndJoin()
            else {
                allowed.set(false)
                assertEquals(WorkspaceError.DENIED, withTimeout(4_000) { task.await() })
            }
            smoke()
        }
    }

    @Test fun candidateConversionStorageAndPermissionChecks() = runBlocking(Dispatchers.IO) {
        val root = File(host.noBackupFilesDir, "candidate-" + UUID.randomUUID())
        val ws = WorkspaceService(File(root, "source"), File(root, "local"), { null }, engine = IsolatedDraftEngine(host))
        fun actor() = WorkspaceRequest(WorkspaceOwner("one", "two"), "turn", UUID.randomUUID().toString(), 1) { true }
        try {
            val id = ws.create("Convert", "tool", agent = actor()).id
            var rev = 1L
            suspend fun save(path: String, text: String) { rev = ws.write(id, path, text, rev, actor()).rev }
            val pkg = ws.read(id, "manifest.json", actor()).text
            val base = Json.parseToJsonElement(pkg).jsonObject
            val tool = base.getValue("tools").jsonArray.single().jsonObject
            val schema = Json.parseToJsonElement("""{"type":"object","properties":{
                "c":{"type":"number"}, "unit":{"type":"string","enum":["F"]}
            },"required":["c"]}""")
            val changed = JsonObject(base + mapOf("tools" to JsonArray(listOf(JsonObject(tool + ("schema" to schema)))),
                "permissions" to Json.parseToJsonElement("""["storage.read","storage.write"]"""),
                "storage" to Json.parseToJsonElement("""{"collections":[{"name":"items"}]}""")))
            save("manifest.json", changed.toString())
            suspend fun run(source: String, cases: String): ToolRun {
                save("tools/my_tool.js", source)
                val report = ws.checkCandidate(id, rev, actor())
                assertTrue(report.level in setOf(CheckLevel.PASS, CheckLevel.WARN))
                return ws.testTool(id, rev, "my_tool", Json.parseToJsonElement(cases).jsonArray, actor())
            }
            val cases = """[
                {"input":{"c":20},"expect":{"path":"f","equals":68}},
                {"input":{"c":-274},"expect":{"code":"EXECUTION_FAILED"}},
                {"input":{"c":20,"unit":"unknown"},"expect":{"code":"INVALID_ARGUMENTS"}},
                {"input":{},"expect":{"code":"INVALID_ARGUMENTS"}}
            ]"""
            val guard = "if (arguments.c < -273.15) throw Error('Below absolute zero');"
            assertEquals("FAIL", run(guard + "({f:arguments.c + 32})", cases).result)
            val fixed = run(guard + "({f:arguments.c*9/5 + 32})", cases)
            assertEquals("PASS", fixed.result)
            assertTrue("tool:my_tool:normal" in checkNotNull(fixed.delta).satisfied)
            assertTrue(fixed.delta!!.missing.isEmpty())
            assertTrue(fixed.cases.first().executed)
            assertTrue(fixed.cases[1].executed)
            assertEquals(listOf("normal", "exception", "invalid", "invalid"), fixed.cases.map { it.scenario })
            assertFalse(fixed.cases[2].executed)
            assertFalse(fixed.cases.last().executed)
            assertTrue(ws.status(id, actor()).tests!!.complete)
            val structures = run("arguments.c === 1 ? [] : arguments.c === 2 ? ({}) : ({rows:[], meta:{}})", """[
                {"input":{"c":1},"expect":{"equals":[]}},
                {"input":{"c":2},"expect":{"equals":{}}},
                {"input":{"c":3},"expect":{"path":"rows","equals":[]}},
                {"input":{"c":3},"expect":{"path":"meta","equals":{}}},
                {"input":{"c":3},"expect":{"equals":{"meta":{},"rows":[]}}}
            ]""")
            assertEquals("PASS", structures.result)
            val different = run("[]", """[{"input":{"c":1},"expect":{"equals":{}}}]""")
            assertEquals("ASSERTION_FAILED", different.cases.single().error)
            val storage = run("""
                evolia.storage.insert("items", {x:arguments.c});
                evolia.storage.list("items")
            """, """[{"input":{"c":1},"expect":{"path":"total","equals":1}},{"input":{"c":2},"expect":{"path":"total","equals":1}}]""")
            assertEquals("PASS", storage.result)
            val denied = run("evolia.network.get('https://example.invalid')",
                """[{"input":{"c":0},"expect":{"code":"PERMISSION_DENIED"}}]""")
            assertEquals("NOT_RUN", denied.result)
            assertTrue(denied.cases.single().passed)
            assertEquals("PERMISSION_DENIED", denied.cases.single().error)
            val caught = "try { evolia.network.get('https://example.invalid') } catch (ignored) {};"
            val unrelated = run(caught + "throw Error('private')",
                """[{"input":{"c":0},"expect":{"code":"EXECUTION_FAILED"}}]""").cases.single()
            assertTrue(unrelated.passed)
            assertEquals("exception", unrelated.scenario)
            assertEquals("PERMISSION_DENIED", unrelated.observedCode)
            val recovered = run(caught + "42", """[{"input":{"c":0},"expect":{"equals":42}}]""").cases.single()
            assertTrue(recovered.passed)
            assertNull(recovered.error)
            assertEquals("network.request", recovered.observedSdk)
            val network = JsonObject(changed + ("permissions" to Json.parseToJsonElement("""["network.request"]""")))
            save("manifest.json", network.toString())
            save("tools/my_tool.js", """
                if (arguments.c < 0 && evolia.network.get('https://service.invalid/convert').status >= 500) {
                   throw Error('unavailable');
                }
                ({f:arguments.c*9/5 + 32})
            """.trimIndent())
            val candidate = ws.checkCandidate(id, rev, actor())
            assertTrue(candidate.level in setOf(CheckLevel.PASS, CheckLevel.WARN))
            val simulated = ws.testTool(id, rev, "my_tool", Json.parseToJsonElement(cases).jsonArray, actor(),
                synthetic = Json.parseToJsonElement("""{
                    "url":"https://service.invalid/convert","status":503,"body":{"error":"fixture"}
                }""").jsonObject)
            assertTrue(simulated.simulated)
            assertEquals("PASS", simulated.result)
            assertEquals("exception", simulated.cases[1].scenario)
            assertNotEquals(fixed.suite, simulated.suite)
        } finally { root.deleteRecursively() }
    }
}
