package me.rerere.rikkahub.data.extensions

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation.compose.rememberNavController
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.RouteActivity
import me.rerere.rikkahub.core.data.repository.ExtensionRepository
import me.rerere.rikkahub.data.ai.tools.ExtensionAgentTools
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.extensions.development.*
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.pages.miniapp.MiniAppPage
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/**
 * Disposable emulator only. Run create, force-stop, then upgrade. Fixed tool calls test
 * the business outcome independently of the model. No account, model or network requests.
 */
class ExtensionBusinessFlowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val host = instrumentation.targetContext
    private val koin by lazy { GlobalContext.get() }
    private val store by lazy { koin.get<SettingsStore>() }
    private val registry by lazy { koin.get<ExtensionRegistry>() }
    private val workspace by lazy { koin.get<ExtensionCreator>().workspace }
    private val repository by lazy { koin.get<ExtensionRepository>() }
    private val saved by lazy { File(host.cacheDir, "ledger-fixture.json") }
    private lateinit var activity: RouteActivity
    private lateinit var session: ExtensionDevTools
    private var operations = 0
    private val tests = mutableListOf<JsonObject>()
    private val flags = InstrumentationRegistry.getArguments()
    private val recovery = flags.getString("exerciseRecovery") == "true"

    @Test fun offlineBusinessFlow() = runBlocking(Dispatchers.IO) {
        val phase = flags.getString("businessFixture")
        assumeTrue(phase == "create" || phase == "upgrade")
        val access = store.extensionDevAccess
        val before = withTimeout(5000) { store.settingsFlow.first { !it.init } }
        val main = before.assistants.single { it.isMain }.id
        val grant = withTimeout(5000) { access.grant.first { it.mainId == main } }
        check(!grant.enabled)
        activity = instrumentation.startActivitySync(Intent(host, RouteActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as RouteActivity
        try {
            access.setEnabled(main, grant.epoch, true)
            session = checkNotNull(ExtensionDevTools.beginWithWorkspace(workspace,
                DevTurn(main, Uuid.random(), "fixture", DevRequest(DevOrigin.USER_CHAT, access.grant.value)),
                { access.grant.value }) { DevEnvironment(main, main, false, false, true, true) })
            if (phase == "create") {
                check(!saved.exists())
                createLedger()
                dateTool()
            } else upgradeLedger()
        } finally {
            access.setEnabled(main, access.grant.value.epoch, false)
            withContext(Dispatchers.Main) { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private fun report(key: String, value: String) =
        instrumentation.sendStatus(2, Bundle().apply { putString(key, value) })

    private fun asset(path: String) =
        instrumentation.context.assets.open("extension-flow/$path").bufferedReader().use { it.readText() }
    private fun obj(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun array(text: String) = Json.parseToJsonElement(text).jsonArray

    private suspend fun call(
        op: String, args: JsonObject, pending: Boolean = false, rejected: String? = null,
    ): JsonObject {
        val body = buildJsonObject { put("op", op); put("args", args) }
        val tool = UIMessagePart.ToolCall("fixture_${++operations}", "ext_dev", body.toString())
        val reply = handleDevCall(session, tool, false, null).content.jsonObject
        if (rejected != null) {
            assertEquals(JsonPrimitive("error"), reply["status"])
            assertEquals(reply.toString(), JsonPrimitive(rejected), reply["code"])
            return reply
        }
        assertEquals("$op $reply", JsonPrimitive(if (pending) "pending" else "ok"), reply["status"])
        // Capture only successful offline fixture tests, never real settings, prompts or business records.
        if (!recovery && op == "test" && flags.getString("measureBusiness") == "true") {
            tests += buildJsonObject { put("call", body); put("result", reply) }
        }
        return reply
    }

    private inner class Draft(opened: JsonObject) {
        val id = opened.getValue("draft").jsonPrimitive.content
        val app = opened.getValue("app_id").jsonPrimitive.content
        var rev = opened.getValue("rev").jsonPrimitive.long
        lateinit var candidate: JsonElement

        fun args(fields: JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
            put("draft", id); put("rev", rev); fields()
        }

        suspend fun write(path: String, text: String) {
            val reply = call("write", args { put("path", path); put("content", text) })
            rev = reply.getValue("rev").jsonPrimitive.long
        }

        suspend fun check() {
            val checked = call("check", args())
            assertEquals(checked.toString(), JsonPrimitive("PASS"), checked["level"])
            candidate = checked.getValue("candidate_id")
        }

        suspend fun install(upgrade: Boolean = false, exemptions: Set<String> = emptySet()) {
            call("request_install", args {
                put("candidate_id", candidate)
                if (exemptions.isNotEmpty()) put("exemptions", JsonArray(exemptions.map(::JsonPrimitive)))
            }, pending = true)
            val review = workspace.reviews.value.getValue(id)
            assertEquals(app, review.index.appId)
            if (recovery && review.index.type == ExtensionType.TOOL) {
                val invalid = call("test", args {
                    put("tool_id", "missing_tool")
                    put("cases", array("""[{"input":{},"expect":{"code":"INVALID_ARGUMENTS"}}]"""))
                }, rejected = "NOT_FOUND")
                assertEquals(JsonPrimitive("tool_id"), invalid["field"])
                assertEquals(JsonPrimitive(false), invalid["started"])
                assertSame(review, workspace.reviews.value[id])
                report("rejectedTarget", "tool_id, not started, pending review preserved")
            }
            assertEquals(exemptions.map { "exempt:$it" }.toSet(), review.acknowledgements.toSet())
            assertTrue(review.permissions.all { it == "storage.read" || it == "storage.write" })
            assertEquals("READY", workspace.deliver(review, koin.get(), registry, store,
                acceptWarnings = false, grantNew = true, wasSelected = upgrade, enable = true, approval = null,
                acceptedChanges = review.acknowledgements.toSet(), permitted = session::permitted))
            assertEquals(JsonPrimitive("installed"), state().getValue("review").jsonObject["state"])
        }

        suspend fun state() = call("status", buildJsonObject { put("draft", id) })
    }

    private suspend fun invoke(app: String, toolId: String, input: JsonObject, error: String? = null): JsonElement {
        val owner = store.settingsFlow.value.assistants.single { it.isMain }
        val gateway = ExtensionAgentTools.buildExtensionAgentTools(registry, koin.get(), owner)
            .single { it.name == ExtensionAgentTools.TOOL_CALL_EXTENSION_TOOL }
        val reply = gateway.execute(buildJsonObject {
            put("app_id", app); put("tool_id", toolId); put("arguments", input)
        }).jsonObject
        assertEquals(reply.toString(), JsonPrimitive(error == null), reply["success"])
        if (error != null) {
            assertEquals(JsonPrimitive(error), reply.getValue("error").jsonObject["code"])
            assertFalse(reply.toString().contains("fixture-date-detail"))
        }
        return reply["data"] ?: JsonNull
    }

    private fun tool(id: String, vararg keys: String): ManifestTool {
        val properties = buildJsonObject {
            keys.forEach { key -> put(key, buildJsonObject { put("type", if (key == "amount") "number" else "string") }) }
        }
        val schema = buildJsonObject {
            put("type", "object"); put("properties", properties); put("required", JsonArray(keys.map(::JsonPrimitive)))
        }
        return ManifestTool(id, id, "Offline $id", schema, "tools/$id.js")
    }

    private suspend fun dateTool() {
        val draft = Draft(call("open", obj("""{"type":"tool","name":"Fixture dates"}""")))
        val manifest = ExtensionManifest(1, draft.app, "Fixture dates", "Calendar", "tool", "1.0.0",
            tools = listOf(tool("days", "start", "end")))
        draft.write("manifest.json", Json.encodeToString(manifest))
        draft.write("tools/days.js", asset("days.js"))
        draft.check()
        val tests = array("""[
            {"input":{"start":"2024-02-28","end":"2024-03-01"},"expect":{"path":"days","equals":2}},
            {"input":{},"expect":{"code":"INVALID_ARGUMENTS"}},
            {"input":{"start":"2023-02-29","end":"2023-03-01"},"expect":{"code":"EXECUTION_FAILED"}}
        ]""")
        val run = call("test", draft.args { put("tool_id", "days"); put("cases", tests) })
        assertEquals(run.toString(), JsonPrimitive("PASS"), run["result"])
        draft.install()
        fun dates(start: String, end: String) = buildJsonObject { put("start", start); put("end", end) }
        suspend fun difference(start: String, end: String, days: Int, weeks: Double) {
            val value = invoke(draft.app, "days", dates(start, end)).jsonObject
            assertEquals(days, value.getValue("days").jsonPrimitive.int)
            assertEquals(weeks, value.getValue("weeks").jsonPrimitive.double, 0.0)
        }
        difference("2024-02-28", "2024-03-01", 2, 0.29)
        difference("2023-02-28", "2023-03-01", 1, 0.14)
        difference("2025-12-29", "2026-01-05", 7, 1.0)
        invoke(draft.app, "days", dates("2026-02-29", "2026-03-01"), "EXECUTION_FAILED")
        report("dates", "4/4")
    }

    private suspend fun show(app: String) = withContext(Dispatchers.Main) {
        activity.setContent {
            val nav = rememberNavController()
            CompositionLocalProvider(LocalNavController provides nav) { MiniAppPage(app, nav) }
        }
    }

    private suspend fun js(code: String): String = withTimeout(5000) {
        val result = CompletableDeferred<String>()
        withContext(Dispatchers.Main) {
            findAppWebView(activity.window.decorView)?.evaluateJavascript(code) { result.complete(it) }
                ?: result.complete("null")
        }
        result.await()
    }

    private suspend fun waitFor(code: String) {
        withTimeout(12_000) { while (js(code) != "true") delay(100) }
    }

    private val pageTest = array("""[
        {"action":"wait","selector":"#amount"},
        {"action":"select","selector":"#type","value":"out"},
        {"action":"input","selector":"#amount","value":"35"},
        {"action":"input","selector":"#category","value":"餐饮"},
        {"action":"input","selector":"#date","value":"2026-12-02"},
        {"action":"input","selector":"#note","value":"fixture"},
        {"action":"click","selector":"#save"},
        {"action":"assert","selector":"#totals","equals":"0.00/35.00/-35.00"},
        {"action":"count","collection":"records","equals":1}
    ]""")

    private fun row(type: String, amount: Number, category: String, date: String, note: String) = buildJsonObject {
        put("type", type); put("amount", amount); put("category", category); put("date", date); put("note", note)
    }
    private val original = listOf(
        row("in", 5000, "工资", "2026-12-01", "fixture0"),
        row("out", 35, "餐饮", "2026-12-02", "fixture1"),
        row("out", 15, "交通", "2026-12-03", "fixture2"),
    )

    private suspend fun saveRow(row: JsonObject, count: Int) {
        val fill = row.entries.joinToString(";") { (key, value) -> "document.getElementById('$key').value=$value" }
        js("$fill;document.getElementById('save').click()")
        waitFor("document.querySelectorAll('#history li').length===$count")
    }

    private suspend fun rows(app: String) = buildJsonObject {
        for (row in repository.listMiniAppData(app, "records", 100, 0)) put(row.recordId, obj(row.data))
    }

    private suspend fun createLedger() {
        val opened = call("open", obj("""{"type":"mini_app","name":"Fixture ledger"}"""))
        val draft = Draft(opened)
        val manifest = Json.decodeFromJsonElement<ExtensionManifest>(opened.getValue("manifest"))
            .copy(storage = ManifestStorage(collections = listOf(ManifestCollection("records"))))
        draft.write("manifest.json", Json.encodeToString(manifest))
        for (file in listOf("style.css", "app.js")) draft.write("web/$file", asset(file))
        draft.check()
        val run = call("test", draft.args { put("steps", pageTest) })
        assertEquals(run.toString(), JsonPrimitive("PASS"), run["result"])
        call("preview", draft.args(), pending = true)
        coroutineScope {
            val preview = async { workspace.preview(workspace.reviews.value.getValue(draft.id), session::permitted) }
            clickReviewAction(host.getString(R.string.extension_dev_end_preview))
            preview.await()
        }
        assertEquals(JsonPrimitive("viewed"), draft.state().getValue("review").jsonObject["state"])
        draft.install()
        val app = draft.app
        assertEquals("1.0.0", registry.getInstalled(app)?.version)
        assertEquals(0, repository.countMiniAppData(app, "records"))
        show(app)
        waitFor("document.querySelector('#totals')?.textContent==='0.00/0.00/0.00'")
        original.forEachIndexed { i, record -> saveRow(record, i + 1) }
        val first = rows(app)
        assertEquals(original.toSet(), first.values.toSet())
        assertEquals(3, first.size)
        saveRow(row("out", 90, "其他", "2026-11-30", "past"), 4)
        assertEquals("\"5000.00/50.00/4950.00\"", js("document.querySelector('#totals').textContent"))
        js("document.querySelector('#history li button').click()")
        waitFor("document.querySelectorAll('#history li').length===3")
        assertEquals(first, rows(app))
        assertEquals("true", js("document.documentElement.scrollWidth<=innerWidth"))
        val viewport = js("[innerWidth,matchMedia('(prefers-color-scheme: dark)').matches]")
        report("viewport", viewport)
        flags.getString("expectedViewport")?.let { assertEquals(it, viewport) }
        saved.writeText(buildJsonObject { put("app", app); put("rows", first) }.toString())
        report("ledger", "viewed installed seeded=3 deleted=1")
    }

    private suspend fun recoverMissingTests(draft: Draft, plan: List<JsonObject>, before: JsonObject): JsonObject {
        val denial = call("request_install", draft.args { put("candidate_id", draft.candidate) },
            rejected = "TEST_REQUIRED")
        val progress = denial.getValue("progress").jsonObject
        val proposed = progress.getValue("proposal_if_inapplicable").jsonObject.getValue("args").jsonObject
        assertEquals(draft.candidate, proposed["candidate_id"])
        val missing = proposed.getValue("exemptions").jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(setOf("tool:add:shared", "tool:add:exception", "tool:range:exception", "tool:expenses:exception"), missing)
        assertNull(workspace.reviews.value[draft.id])
        assertEquals("1.0.0", registry.getInstalled(draft.app)?.version)
        assertEquals(before, rows(draft.app))

        // Only the write-only tool's read scenario is inapplicable. Test the rest
        // instead of asking the reviewer to waive all four items.
        val repairs = plan.filter { "tool:${it.getValue("tool_id").jsonPrimitive.content}:exception" in missing &&
            "steps" !in it }.map { spec ->
            val exception = spec.getValue("cases").jsonArray.last()
            JsonObject(spec + ("cases" to JsonArray(listOf(exception))))
        }
        val repaired = call("test", draft.args { put("suites", JsonArray(repairs)) })
        val results = repaired.getValue("reports").jsonArray
        assertEquals(3, results.size)
        results.forEach {
            val result = it.jsonObject
            assertEquals(JsonPrimitive(1), result["executed"])
            assertEquals(JsonPrimitive(1), result["matched"])
            assertEquals(JsonPrimitive("NOT_RUN"), result["result"]) // negative-only adds no normal path
        }
        report("repair", "TEST_REQUIRED, 4 gaps, 3 matched exceptions, pending=0")
        return repaired
    }

    private suspend fun upgradeLedger() {
        val prior = obj(saved.readText())
        val app = prior.getValue("app").jsonPrimitive.content
        val before = prior.getValue("rows").jsonObject
        assertEquals(original.toSet(), before.values.toSet())
        assertEquals(before, rows(app))
        withTimeout(5000) { registry.installedExtensions.first { installed -> installed.any { it.appId == app } } }
        assertEquals("1.0.0", registry.getInstalled(app)?.version)
        show(app)
        waitFor("document.querySelector('#totals')?.textContent==='5000.00/50.00/4950.00'")
        assertEquals("3", js("document.querySelectorAll('#history li').length"))
        withContext(Dispatchers.Main) { activity.setContent {} }
        withTimeout(5000) {
            while (true) {
                val lease = ExtensionUse.write(app)
                if (lease != null) { lease.close(); break }
                delay(50)
            }
        }
        val result = call("discover", obj("""{"name":"Fixture ledger"}"""))
        val target = result.getValue("targets").jsonArray.map { it.jsonObject }.single {
            it["kind"] == JsonPrimitive("installed") && it["app_id"] == JsonPrimitive(app)
        }
        val draft = Draft(call("open", buildJsonObject {
            put("app_id", target.getValue("app_id")); put("version", target.getValue("version"))
        }))
        suspend fun read(path: String) = call("read", buildJsonObject {
            put("draft", draft.id); put("path", path)
        }).getValue("content").jsonPrimitive.content
        val previous = Json.decodeFromString<ExtensionManifest>(read("manifest.json"))
        assertEquals("1.0.1", previous.version)
        assertTrue("listEntries" in read("web/app.js"))
        val tools = listOf(
            tool("add", "type", "amount", "category", "date", "note"),
            tool("range", "start", "end"),
            tool("expenses", "month"),
        )
        draft.write("manifest.json", Json.encodeToString(previous.copy(tools = tools)))
        for (tool in tools) draft.write(tool.entry, asset(tool.entry.substringAfter('/')))
        draft.check()
        val period = obj("""{"start":"2026-12-02","end":"2026-12-03"}""")
        val month = obj("""{"month":"2026-12"}""")
        val added = row("out", 12.5, "餐饮", "2026-12-03", "chat")
        fun group(tool: String, valid: JsonObject, expected: String, negative: JsonObject? = null) = buildJsonObject {
            put("tool_id", tool)
            val ok = """{"input":$valid,"expect":{$expected}}"""
            if (negative == null) {
                put("steps", pageTest)
                put("cases", array("[$ok]"))
            } else {
                put("cases", array("""[$ok,{"input":{},"expect":{"code":"INVALID_ARGUMENTS"}},
                    {"input":$negative,"expect":{"code":"EXECUTION_FAILED"}}]"""))
            }
        }
        val plan = listOf(
            group("add", added, """ "path":"created","equals":true """, row("out", -1, "a", "2026-12-01", "bad")),
            group("range", period, """ "equals":[] """, obj("""{"start":"2026-12-31","end":"2026-12-01"}""")),
            group("expenses", month, """ "path":"total","equals":0 """, obj("""{"month":""}""")),
            group("range", period, """ "path":"0.data.amount","equals":35 """),
            group("expenses", month, """ "path":"amounts.餐饮","equals":35 """),
        )
        val grouped = flags.getString("individual") != "true"
        // Replay the Flash stop point. All basic paths passed, but three exception
        // paths and the write-only tool's shared-read scenario are still missing.
        val first = if (!recovery) plan else plan.map { spec ->
            val cases = spec.getValue("cases").jsonArray
            if (cases.size == 1) spec else JsonObject(spec + ("cases" to JsonArray(cases.take(2))))
        }
        val replies = if (grouped) {
            listOf(call("test", draft.args { put("suites", JsonArray(first)) }))
        } else {
            first.map { spec -> call("test", JsonObject(draft.args() + spec)) }
        }
        val runs = if (grouped) replies.single().getValue("reports").jsonArray.map { it.jsonObject } else replies
        assertEquals(5, runs.size)
        assertEquals(5, runs.map { it.getValue("run_id") }.distinct().size)
        assertTrue(replies.toString(), runs.all { it["result"] == JsonPrimitive("PASS") })
        assertEquals(before, rows(app))
        val feedback = if (!recovery) replies.last() else recoverMissingTests(draft, plan, before)
        val proposal = feedback.getValue("progress").jsonObject.getValue("proposal_if_inapplicable").jsonObject
        val exemptions = proposal.getValue("args").jsonObject.getValue("exemptions").jsonArray
        // add only writes. Both readers must have passed real shared-storage tests.
        assertEquals(listOf(JsonPrimitive("tool:add:shared")), exemptions.toList())
        draft.install(upgrade = true, exemptions = exemptions.map { it.jsonPrimitive.content }.toSet())
        // Exclude post-approval lookup. Recovery adds a rejected proposal and one repair batch.
        val count = operations - 1
        assertEquals((if (grouped) 11 else 15) + (if (recovery) 2 else 0), count)
        assertEquals("1.0.1", registry.getInstalled(app)?.version)
        assertEquals(before, rows(app))

        // Use the installed gateway for one write, then read it in the real MiniAppPage.
        val id = invoke(app, "add", added).jsonObject.getValue("id").jsonPrimitive.content
        assertEquals(added, rows(app)[id])
        show(app)
        waitFor("document.querySelector('#totals')?.textContent==='5000.00/62.50/4937.50'")
        assertEquals("true", js("document.querySelector('[data-key=\"$id\"]').textContent.includes('餐饮 12.5 chat')"))
        saveRow(row("out", 5, "交通", "2026-12-31", "page"), 5)
        saveRow(row("out", 40, "交通", "2027-01-01", "january"), 6)
        assertEquals("\"5000.00/67.50/4932.50\"", js("document.querySelector('#totals').textContent"))
        val range = invoke(app, "range", period).jsonArray
        val wanted = before.filterValues { it.jsonObject["type"] == JsonPrimitive("out") } + (id to added)
        assertEquals(wanted.size, range.size)
        assertEquals(wanted, range.associate { it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject.getValue("data") })
        val end = invoke(app, "range", obj("""{"start":"2026-12-31","end":"2026-12-31"}""")).jsonArray
        assertEquals(JsonPrimitive("page"), end.single().jsonObject.getValue("data").jsonObject["note"])
        val summary = invoke(app, "expenses", month).jsonObject
        assertEquals(obj("""{"amounts":{"交通":20,"餐饮":47.5},"total":67.5}"""), summary)
        val finalRows = rows(app)
        assertEquals(6, finalRows.size)
        assertEquals(before, finalRows.filterKeys { it in before })
        report("upgrade", "1.0.0 -> 1.0.1, operations=$count, preserved=3, count=6, inclusive=3, total=67.5")
        if (tests.isNotEmpty()) {
            assertEquals(replies.size, tests.size)
            File(host.cacheDir, "ledger-tests.json").writeText(JsonArray(tests).toString())
        }
    }
}
