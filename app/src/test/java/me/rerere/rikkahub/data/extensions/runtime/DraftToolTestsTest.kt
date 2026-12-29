package me.rerere.rikkahub.data.extensions.runtime

import java.io.File
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.extensions.*
import me.rerere.rikkahub.data.extensions.development.DevOperationCatalog
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DraftToolTestsTest {
    @get:Rule val temp = TemporaryFolder()
    private val count = AtomicInteger()
    private val engine = DraftScriptEngine { _, args, authorize, _ ->
        authorize()
        if (args == null) ScriptResult()
        else {
            count.incrementAndGet()
            ScriptResult(output = obj("""{"items":[{"value":42}]}"""), uid = 123)
        }
    }
    private val service by lazy { WorkspaceService(File(temp.root, "drafts"), File(temp.root, "local"), { null }, engine = engine) }
    private fun actor(call: String = "read", chat: String = "chat") =
        WorkspaceRequest(WorkspaceOwner("main", chat), "turn", call, 8) { true }
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun cases(expected: Int) =
        Json.parseToJsonElement("""[{"input":{},"expect":{"path":"items.0.value","equals":$expected}}]""").jsonArray
    private suspend fun denied(code: WorkspaceError, block: suspend () -> Any?) {
        try { block(); fail("expected $code") }
        catch (failure: WorkspaceException) { assertEquals(code, failure.code) }
    }

    @Test fun requiresCheckedBytesAndInvalidatesResultsAfterEdit() = runBlocking {
        val id = service.create("Budget", "tool", agent = actor("new")).id
        suspend fun run(key: String, number: Int) = service.testTool(id, 1, "my_tool", cases(number), actor(key))
        denied(WorkspaceError.CHECK_REQUIRED) { run("case", 42) }
        val checked = service.checkCandidate(id, 1, actor())
        val first = run("case", 0)
        assertEquals("FAIL", first.result)
        assertEquals("42", first.cases.single().actual)
        assertEquals(first, run("case", 0))
        assertEquals(1, count.get())
        denied(WorkspaceError.INVOCATION_CONFLICT) { run("case", 42) }
        val ok = run("corrected", 42)
        assertEquals("PASS", ok.result)
        assertEquals(checked.index.id, ok.candidate)
        val tests = service.status(id, actor()).tests!!
        assertEquals("PASS", tests.sections["tool:my_tool"])
        assertEquals(setOf(first.suite), tests.missingSuites)
        assertFalse(tests.complete)
        assertEquals(ok, service.report(id, ok.runId, actor()).second)
        denied(WorkspaceError.DENIED) {
            service.report(id, ok.runId, WorkspaceRequest(WorkspaceOwner("other", "foreign"), "turn", "report", 8) { true })
        }
        service.write(id, "README.md", "next", 1, actor("edit"))
        assertEquals(first.runId, service.status(id, actor()).tests!!.history[first.suite])
        val past = service.report(id, ok.runId, actor())
        assertEquals(1L, past.first)
        assertEquals(ok.candidate, past.second.candidate)
        denied(WorkspaceError.REV_CONFLICT) { run("stale", 42) }
        val restarted = WorkspaceService(File(temp.root, "drafts"), File(temp.root, "local"), { null }, engine = engine)
        restarted.checkCandidate(id, 2, actor())
        val after = restarted.status(id, actor()).tests!!
        assertEquals("NOT_RUN", after.sections["tool:my_tool"])
        assertEquals(setOf(first.suite), after.missingSuites)
        assertEquals(first.runId, after.history[first.suite])
        val old = restarted.report(id, first.runId, actor()).second.cases.single()
        assertEquals("invoke", old.action)
        assertEquals("0", old.expected)
        assertEquals("42", old.actual)
        assertEquals("ASSERTION_FAILED", old.error)
        val corrected = restarted.testTool(id, 2, "my_tool", cases(42), actor("fix"), suiteId = first.suite)
        assertEquals(first.suite, corrected.suite)
        val pending = restarted.status(id, actor()).tests!!
        assertFalse(pending.complete)
        assertTrue(pending.missingSuites.isEmpty())
        assertEquals(listOf("replace:${first.suite}"), pending.reviewChanges)
        val review = restarted.requestReview(id, 2, corrected.candidate, actor(), exemptions = pending.exemptible)
        assertTrue(review.evidence.getValue(first.suite).contains("0 ≠ 42"))
        assertTrue(review.evidence.getValue(first.suite).contains("42 = 42"))
        denied(WorkspaceError.DENIED) {
            restarted.publish(review, true, { true }, review.changes.filterNot { it.startsWith("replace:") }.toSet()) { _, _ ->
                error("replacement without user approval")
            }
        }
        assertEquals("ok", restarted.publish(review, true, { true }, review.changes.toSet()) { _, _ -> "ok" })
        assertFalse(File(temp.root, "local/regressions/$id.json").exists())
    }

    @Test fun pageEditsReuseOnlyLiveIndependentToolEvidenceOnNewCheckedCandidate() = runBlocking {
        val id = service.create("Budget", "mini_app", ExtensionTemplates.TEMPLATE_MIXED, actor("new")).id
        service.checkCandidate(id, 1, actor())
        val original = service.testTool(id, 1, "my_tool", cases(42), actor("run"))
        service.write(id, "web/app.js", "const color = 'blue';", 1, actor("page"))
        assertNull(service.status(id, actor()).checked)
        val checked = service.checkCandidate(id, 2, actor())
        assertNotEquals(original.candidate, checked.index.id)
        val current = service.status(id, actor()).tests!!
        assertEquals("PASS", current.sections["tool:my_tool"])
        assertEquals("NOT_RUN", current.sections["frontend"])
        assertEquals(mapOf(original.suite to original.runId), current.reused)
        assertEquals(1, count.get())
        assertTrue(service.rerunOptions(id, 2, actor()).isEmpty())
        assertEquals(1L, service.report(id, original.runId, actor()).first)
        denied(WorkspaceError.TEST_REQUIRED) { service.requestReview(id, 2, checked.index.id, actor()) }

        service.write(id, "tools/my_tool.js", "({items: []})", 2, actor("tool"))
        service.checkCandidate(id, 3, actor())
        val changed = service.status(id, actor()).tests!!
        assertTrue(changed.reused.isEmpty())
        assertEquals("NOT_RUN", changed.sections["tool:my_tool"])
        assertEquals(original.runId, service.rerunOptions(id, 3, actor()).single().runId)
    }

    @Test fun toolEvidenceMatchesExactFilesEvenWhenEntryAndSchemasAreInWeb() = runBlocking {
        val id = service.create("Budget", "tool", agent = actor("new")).id
        val index = service.checkCandidate(id, 1, actor()).index
        val run = service.testTool(id, 1, "my_tool", cases(42), actor("run"))
        val tool = ManifestTool("my_tool", entry = "web/code.js", schema = JsonPrimitive("web/input.json"))
        val manifest = ExtensionManifest(tools = listOf(tool), storage = ManifestStorage(
            collections = listOf(ManifestCollection("items", JsonPrimitive("web/rows.json")))))
        val files = listOf("manifest.json", "web/code.js", "web/input.json", "web/rows.json")
            .associateWith { WorkspaceFile(20, it) }
        val base = index.copy(files = files)
        val task = WorkspaceTask(actor().owner, id, 1, "digest")
        fun reused(next: CandidateIndex = base, owner: WorkspaceTask = task, epoch: Long = 8,
            report: ToolRun = run, pkg: ExtensionManifest = manifest): Boolean {
            val evidence = OfflineToolEvidence()
            evidence.remember(base, task, 8, pkg, report)
            return evidence.applicable(next.copy(id = "next"), owner, epoch).isNotEmpty()
        }
        assertTrue(reused())
        for (path in files.keys) {
            assertFalse(path, reused(base.copy(files = files + (path to WorkspaceFile(20, "different")))))
            assertFalse(path, reused(base.copy(files = files - path)))
        }
        assertFalse(reused(base.copy(policy = 8)))
        assertFalse(reused(base.copy(baseFingerprint = "upgraded")))
        assertFalse(reused(owner = task.copy(taskId = "changed")))
        assertFalse(reused(epoch = 9))
        assertFalse(reused(report = run.copy(frontend = true)))
        assertFalse(reused(report = run.copy(simulated = true)))
        assertFalse(reused(pkg = manifest.copy(permissions = listOf(ExtensionPermissions.NETWORK_REQUEST))))
    }

    @Test fun schemaChangesAndRemovedTargetsAreAdvisoryAndRequireANewerRevision() = runBlocking {
        val id = service.create("Budget", "tool", agent = actor("new")).id
        val index = service.checkCandidate(id, 1, actor()).index
        val failed = service.testTool(id, 1, "my_tool", cases(3), actor("failed"))
        val archive = ArchivedRun(1, failed)
        val pkg = service.open(id, actor()).manifest!!
        val original = ManifestValidator.resolveTools(pkg) { null }.single()
        val reordered = original.copy(schema = obj("""{"properties":{},"type":"object"}"""))
        val changed = original.copy(schema = obj("""{"type":"object","required":["value"]}"""))
        fun hint(tool: ResolvedTool?, rev: Long = 2) = suspectedObsolete(archive, index.copy(rev = rev), pkg,
            listOfNotNull(tool).associateBy { it.toolId }, emptyList())
        assertNull(hint(reordered))
        assertNull(hint(changed, 1))
        assertEquals("INPUT_SCHEMA_CHANGED", hint(changed))
        assertEquals("TOOL_REMOVED", hint(null))
        assertEquals(setOf(failed.suite), service.status(id, actor()).tests!!.missingSuites)
    }

    @Test fun sameScopeCannotCarryAnOldFailureOrRevisedAssertionAcrossEdits() = runBlocking {
        val id = service.create("Budget", "tool", agent = actor("new")).id
        service.checkCandidate(id, 1, actor())
        val failed = service.testTool(id, 1, "my_tool", cases(4), actor("failed"))
        service.testTool(id, 1, "my_tool", cases(42), actor("fixed"), suiteId = failed.suite)
        service.write(id, "README.md", "change", 1, actor("edit"))
        service.checkCandidate(id, 2, actor())
        val state = service.status(id, actor()).tests!!
        assertTrue(state.reused.isEmpty())
        assertEquals(setOf(failed.suite), state.missingSuites)
        assertTrue(state.obsoleteHints.isEmpty())
    }

    @Test fun negativeOnlyDoesNotProveSuccessfulExecution() = runBlocking {
        val id = service.create("Weather", "tool", "weather_tool", actor("new")).id
        service.checkCandidate(id, 1, actor())
        val cases = Json.parseToJsonElement("""[{"input":{},"expect":{"code":"INVALID_ARGUMENTS"}}]""").jsonArray
        val report = service.testTool(id, 1, "get_weather", cases, actor("test"))
        assertEquals("NOT_RUN", report.result)
        assertTrue(report.cases.single().passed)
        assertFalse(report.cases.single().executed)
        assertEquals(0, count.get())
    }

    @Test fun independentCasesAccumulateAndCannotWaiveAnApplicableInputCheck() = runBlocking {
        val script = DraftScriptEngine { _, args, _, _ ->
            when {
                args == null -> ScriptResult()
                args["city"] == JsonPrimitive("") -> ScriptResult("EXECUTION_FAILED", uid = 123)
                else -> ScriptResult(output = JsonPrimitive(true), uid = 123)
            }
        }
        val ws = WorkspaceService(File(temp.root, "drafts"), File(temp.root, "local"), { null }, engine = script)
        val id = ws.create("Weather", "tool", "weather_tool", actor("new")).id
        val check = ws.checkCandidate(id, 1, actor())
        suspend fun exercise(input: String, expect: String, key: String): ToolRun = ws.testTool(id, 1, "get_weather",
            Json.parseToJsonElement("""[{"input":$input,"expect":{$expect}}]""").jsonArray, actor(key))
        exercise("""{"city":"test"}""", """"equals":true""", "normal")
        val partial = ws.status(id, actor()).tests!!
        assertFalse(partial.complete)
        assertEquals(setOf("tool:get_weather:invalid", "tool:get_weather:exception"), partial.missingScenarios)
        assertEquals(setOf("tool:get_weather:exception"), partial.exemptible)
        denied(WorkspaceError.TEST_REQUIRED) {
            ws.requestReview(id, 1, check.index.id, actor(), exemptions = partial.missingScenarios)
        }
        val wrong = exercise("{}", """"code":"INVALID_ARGUMENTS"""", "invalid").cases.single()
        assertFalse(wrong.executed)
        assertEquals("invalid", wrong.scenario)
        val thrown = exercise("""{"city":""}""", """"code":"EXECUTION_FAILED"""", "thrown").cases.single()
        assertTrue(thrown.executed)
        assertEquals("exception", thrown.scenario)
        assertTrue(ws.status(id, actor()).tests!!.complete)
    }

    @Test fun retirementRequiresExplicitReviewAndHistoryNeverPersistsRawText() = runBlocking {
        val id = service.create("Echo", "tool", agent = actor("new")).id
        val check = service.checkCandidate(id, 1, actor())
        val bad = Json.parseToJsonElement("""[
            {"input":{"value":"input-marker"},"expect":{"path":"path-marker","equals":"expected-marker"}}
        ]""").jsonArray
        val failed = service.testTool(id, 1, "my_tool", bad, actor("bad"))
        denied(WorkspaceError.NOT_FOUND) {
            service.testTool(id, 1, "my_tool", cases(42), actor("unknown"), suiteId = "x".repeat(43))
        }
        service.testTool(id, 1, "my_tool", cases(42), actor("good"))
        val current = service.status(id, actor()).tests!!
        val text = File(temp.root, "local/regressions/$id.json").readText()
        assertFalse(text.contains("-marker"))
        assertTrue(text.contains("[redacted]"))
        denied(WorkspaceError.TEST_REQUIRED) {
            service.requestReview(id, 1, check.index.id, actor(), exemptions = current.exemptible)
        }
        val review = service.requestReview(id, 1, check.index.id, actor(),
            retireSuites = setOf(failed.suite), exemptions = current.exemptible)
        assertTrue("retire:${failed.suite}" in review.changes)
        denied(WorkspaceError.DENIED) {
            service.publish(review, true, { true }) { _, _ -> error("not approved") }
        }
        service.decline(review)
        assertEquals(setOf(failed.suite), service.status(id, actor()).tests!!.missingSuites)
    }

    @Test fun legacyHashFileRequiresRerunAndOldEvidenceCannotProducePass() = runBlocking {
        val id = service.create("Old", "tool", agent = actor("new")).id
        val key = workspaceKey("my_tool", cases(42).toString(), "null")
        val legacy = File(temp.root, "local/regressions/$id.json")
        legacy.parentFile!!.mkdirs()
        legacy.writeText("""["$key"]""")
        service.checkCandidate(id, 1, actor())
        assertEquals(setOf(key), service.status(id, actor()).tests!!.missingSuites)
        service.testTool(id, 1, "my_tool", cases(42), actor("same"))
        assertTrue(service.status(id, actor()).tests!!.missingSuites.isEmpty())
        assertTrue(legacy.readText().startsWith("{"))
    }

    @Test fun runtimeSchemaAndMalformedCaseRejection() {
        for (op in listOf("test", "report")) {
            val req = obj("""{"op":"help","args":{"topic":"$op"}}""")
            assertNotNull(DevOperationCatalog.validate(req, true, false))
            assertNull(DevOperationCatalog.validate(req, true, true))
            val help = DevOperationCatalog.help(req.getValue("args").jsonObject, true, true)
            val example = help.getValue("topics").jsonArray.single().jsonObject.getValue("example").jsonObject
            assertNull(DevOperationCatalog.validate(example, true, true))
        }
        for (raw in listOf("[]", """[{"input":{},"expect":{}}]""",
            """[{"input":{},"expect":{"code":"INVALID_ARGUMENTS","equals":1}}]""",
            """[{"input":{},"expect":{"equals":1},"granted":true}]""",
            """[{"input":{},"expect":{"path":"x..y","equals":0}}]""")) {
            assertFalse(DraftToolTests.valid(Json.parseToJsonElement(raw).jsonArray))
        }
    }

    @Test fun storageIsScopedAndNetworkCallsRequirePermission() = runBlocking {
        val records = InMemoryMiniAppStorage(listOf(ResolvedCollection("items", 1, null)))
        val denied = DraftCapabilities("budget", emptySet(), records, {}) { _, _ -> error("must not fetch") }
        assertEquals(JsonPrimitive("PERMISSION_DENIED"), denied.invoke("__evoliaRequest", obj("{}"))["code"])
        val sdk = DraftCapabilities("budget", setOf("storage.write", "storage.read", "network.request"),
            records, {}) { _, grant -> grant(); obj("""{"status":200,"body":"fixture"}""") }
        assertEquals(JsonPrimitive("fixture"), sdk.invoke("__evoliaRequest", obj("{}")).getValue("value").jsonObject["body"])
        assertTrue(sdk.external)
        val insert = obj("""{"collection":"items","data":{"amount":42}}""")
        assertEquals(JsonPrimitive(true), sdk.invoke("__evoliaStorageInsert", insert)["ok"])
        val list = obj("""{"collection":"items"}""")
        assertEquals(JsonPrimitive(1), sdk.invoke("__evoliaStorageList", list).getValue("value").jsonObject["total"])
        assertEquals(JsonPrimitive("PERMISSION_DENIED"), denied.invoke("__evoliaStorageList", list)["code"])
        val other = InMemoryMiniAppStorage(listOf(ResolvedCollection("items", 1, null)))
        assertEquals(0, other.list("budget", "items", 1, 10).total)
    }

    @Test fun publicReadPolicyRejectsPrivateDestinationsAndCredentialHeadersWithoutSending() {
        for (address in listOf("127.0.0.1", "10.0.0.1", "169.254.1.2", "172.16.0.1", "192.168.0.1",
            "100.64.0.1", "0.0.0.0", "224.0.0.1", "::1", "fc00::1", "fe80::1", "2001:db8::1")) {
            assertFalse(address, DraftNetwork.publicAddress(InetAddress.getByName(address)))
        }
        for (url in listOf("http://example.invalid", "https://localhost", "https://127.0.0.1", "https://[::1]",
            "https://user:pass@example.invalid", "https://example.invalid:9000")) {
            assertTrue(runCatching { DraftNetwork.request(obj("""{"url":"$url"}""")) }.isFailure)
        }
        for (extra in listOf(""""headers":{"Authorization":"fake"}""", """"method":"POST"""", """"body":"x"""")) {
            assertTrue(runCatching { DraftNetwork.request(obj("""{"url":"https://example.invalid",$extra}""")) }.isFailure)
        }
        assertEquals("GET", DraftNetwork.request(obj("""{"url":"https://example.invalid"}""")).method)
    }
}
