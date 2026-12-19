package me.rerere.rikkahub.data.extensions.runtime

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.extensions.*
import me.rerere.rikkahub.data.extensions.development.DevOperationCatalog
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DraftPageTestsTest {
    @get:Rule val temp = TemporaryFolder()
    private val assertion = """{"action":"assert","selector":"#total","equals":"20.00"}"""

    private fun valid(steps: String, tool: String = ""): Boolean {
        val request = Json.parseToJsonElement(
            """{"op":"test","args":{"draft":"d","rev":1,"steps":[$steps]$tool}}"""
        ).jsonObject
        return DevOperationCatalog.validate(request, workspace = true, runtime = true) == null
    }

    @Test fun requiresBoundedStructuredPageAssertionsAndOneMixedCase() {
        assertTrue(valid(assertion))
        assertTrue(valid("""{"action":"input","selector":"#a","value":"12.50"},$assertion"""))
        assertTrue(valid("""{"action":"count","collection":"items","equals":2},$assertion"""))
        assertTrue(valid("""{"action":"click","selector":"#save"},{"action":"reload"},$assertion"""))
        assertFalse(valid("""{"action":"reload"},$assertion"""))
        assertFalse(valid("""$assertion,{"action":"reload"}"""))
        assertFalse(valid("""$assertion,{"action":"reload","url":"https://example.invalid/"},$assertion"""))
        assertFalse(valid("""{"action":"count","collection":"items","equals":2}"""))
        assertFalse(valid("""{"action":"click","selector":"#submit"}"""))
        assertFalse(valid("""{"action":"assert","selector":"#a","equals":true}"""))
        assertFalse(valid("""{"action":"eval","selector":"x"},$assertion"""))
        assertFalse(valid("""{"action":"click","selector":"#a","script":"x"},$assertion"""))
        assertFalse(valid(List(25) { assertion }.joinToString(",")))
        val case = """{"input":{},"expect":{"equals":20}}"""
        assertTrue(valid(assertion, ""","tool_id":"total","cases":[$case]"""))
        assertFalse(valid(assertion, ""","tool_id":"total","cases":[$case,$case]"""))
        assertFalse(valid(assertion, ""","tool_id":"total""""))
    }

    @Test fun pagePassDoesNotReplaceToolSuccessOrPermissionFailure() {
        val page = CaseResult(true, true, null, "20", false, "frontend:1:assert", "a")
        val rejected = CaseResult(true, false, "INVALID_ARGUMENTS", null, false, "INVALID_ARGUMENTS", "b")
        val mixed = ToolRun("candidate", "total", listOf(page, rejected), frontend = true)
        assertEquals("NOT_RUN", mixed.result)
        assertEquals("PASS", mixed.copy(tool = "").result)
        assertEquals("BLOCKED", mixed.copy(cases = listOf(DraftPageTests.failed("NEEDS_FOREGROUND"))).result)
        assertEquals("CANCELLED", mixed.copy(cases = listOf(DraftPageTests.failed("CANCELLED"))).result)
    }

    @Test fun scriptedDialogsAndCloseMustMatchTheActualOrderedBridgeEvents() {
        val click = """{"action":"click","selector":"#save"}"""
        val dialog = """{"action":"dialog","title":"Save","message":"Continue?","confirm":false}"""
        val close = """{"action":"close","equals":true}"""
        assertTrue(valid("$click,$dialog,$assertion,$close"))
        assertFalse(valid("$dialog,$close"))
        assertFalse(valid("$assertion,$close,$click"))
        assertFalse(valid("$assertion,${close.replace("true","false")}"))
        assertFalse(valid("$assertion,${dialog.replace("false", "\"true\"")}"))
        assertFalse(valid("$assertion,${dialog.replace("Continue?", "x".repeat(257))}"))
        val signals = DraftPageSignals(Json.parseToJsonElement("[$click,$dialog,$assertion,$close]").jsonArray)
        val params = Json.parseToJsonElement("""{"title":"Save","message":"Continue?"}""").jsonObject
        val empty = JsonObject(emptyMap())
        assertNull(signals.match("dialog", params))
        signals.begin(0)
        assertNull(signals.match("dialog", empty))
        assertEquals(false, signals.match("dialog", params))
        assertNull(signals.match("dialog", params))
        assertEquals(false, signals.value(1))
        assertNull(signals.match("close", empty))
        signals.begin(3)
        assertNull(signals.match("close", params))
        assertEquals(true, signals.match("close", empty))
        assertNull(signals.match("close", empty))
    }

    @Test fun dialogPermissionCheckCannotSupplyAnAnswerOrGrantHostAccess() = runBlocking {
        val params = Json.parseToJsonElement("""{"title":"Save","message":"Continue?"}""").jsonObject
        val store = InMemoryMiniAppStorage(emptyList())
        fun sdk(vararg permissions: String) = DraftCapabilities("app", permissions.toSet(), store, {})
        assertEquals(JsonPrimitive("PERMISSION_DENIED"), sdk().invoke("__evoliaDialog", params)["code"])
        val allowed = sdk("ui.dialog")
        assertEquals(JsonNull, allowed.invoke("__evoliaDialog", params)["value"])
        val forged = JsonObject(params + ("approve" to JsonPrimitive(true)))
        assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), allowed.invoke("__evoliaDialog", forged)["code"])
    }

    @Test fun staticHeadingIsNeverEnoughAndOnlyObservedReadOnlyPagesCanAskForExemption() = runBlocking {
        for (readOnly in listOf(true, false, null)) {
            val page = object : DraftPageEngine {
                override suspend fun run(candidate: FrozenCandidate, entry: String, steps: JsonArray,
                    sdk: ScriptSdk, count: suspend (String) -> Int, authorize: () -> Unit) = listOf(
                    CaseResult(true, true, null, "Demo", false, "frontend:1:assert", "id", readOnlyPage = readOnly)
                )
            }
            val ws = WorkspaceService(File(temp.root, "drafts-$readOnly"), File(temp.root, "local-$readOnly"),
                { null }, engine = DraftScriptEngine { _, _, _, _ -> ScriptResult() }, pageEngine = page)
            fun actor(key: String) = WorkspaceRequest(WorkspaceOwner("main", "example"), "turn", key, 1) { true }
            val id = ws.create("Demo", "mini_app", agent = actor("create")).id
            val checked = ws.checkCandidate(id, 1, actor("check"))
            val steps = Json.parseToJsonElement("""[{"action":"assert","selector":"h1","equals":"Demo"}]""").jsonArray
            ws.testTool(id, 1, null, null, actor("test"), steps)
            val coverage = ws.status(id, actor("status")).tests!!
            assertFalse(coverage.complete)
            assertEquals(setOf("frontend:interaction"), coverage.missingScenarios)
            val proposed = runCatching {
                ws.requestReview(id, 1, checked.index.id, actor("install"), exemptions = coverage.missingScenarios)
            }
            if (readOnly == true) {
                assertEquals(listOf("exempt:frontend:interaction"), proposed.getOrThrow().changes)
            } else {
                assertEquals(WorkspaceError.TEST_REQUIRED, (proposed.exceptionOrNull() as? WorkspaceException)?.code)
            }
        }
    }
}
