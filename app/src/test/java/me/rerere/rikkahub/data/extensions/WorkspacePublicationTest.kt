package me.rerere.rikkahub.data.extensions

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.data.extensions.development.DevOperationCatalog
import me.rerere.rikkahub.data.extensions.development.executeWorkspaceOp
import me.rerere.rikkahub.data.extensions.runtime.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** No provider connection. The script fixture exercises the same SDK calls as get(url). */
class WorkspacePublicationTest {
    @get:Rule val temp = TemporaryFolder()
    private val endpoint = "https://service.invalid/v1/total"
    private val provider = ProviderSetting.OpenAI(apiKey = "fixture-marker", baseUrl = "https://service.invalid/v1")
    private fun actor() = WorkspaceRequest(WorkspaceOwner("main", "one"), "turn", java.util.UUID.randomUUID().toString(), 7) { true }
    private val sdkGet = buildJsonObject { put("url", endpoint); put("method", "GET"); put("headers", buildJsonObject {}) }
    private val response = buildJsonObject {
        put("url", endpoint); put("status", 200); put("body", buildJsonObject { put("total", 12) })
    }
    private val engine = DraftScriptEngine { _, input, authorize, sdk ->
        authorize()
        if (input == null) ScriptResult() else {
            val value = checkNotNull(sdk).invoke("__evoliaRequest", sdkGet)
            val body = value["value"]?.jsonObject?.get("body")?.jsonPrimitive?.content
            if (body != null) ScriptResult(output = Json.parseToJsonElement(body), uid = 111)
            else ScriptResult("EXECUTION_FAILED", uid = 111)
        }
    }
    private var installed: WorkspaceBase? = null
    private fun workspace() = WorkspaceService(File(temp.root, "drafts"), File(temp.root, "local"), { installed }, engine = engine)
    private val ws by lazy { workspace() }
    private fun cases(n: Int) =
        Json.parseToJsonElement("""[{"input":{},"expect":{"path":"total","equals":$n}}]""").jsonArray
    private fun privateTest(n: Int) = PrivateToolTest("my_tool",cases(n),
        DraftTestAccess("probe",null,emptySet(),endpoint,setOf("total")))
    private fun session(review: WorkspaceReview) = PrivateTestSession(checkNotNull(review.privateTest),
        TestConsent(review.id,false,provider.id),{_,_->emptyList()},{provider},
        send = { _,_,_-> buildJsonObject { put("status", 200); put("body", """{"total":12,"private":3}""") } })
    private suspend fun prepare(warnings: Int = 0): CandidateIndex {
        val id = ws.create("Fixture","tool",agent = actor()).id
        val path = "manifest.json"
        val raw = Json.parseToJsonElement(File(temp.root,"drafts/$id/$path").readText()).jsonObject
        val changed = JsonObject(raw + ("permissions" to buildJsonArray { add("network.request") }))
        var rev = ws.write(id,path,changed.toString(),1,actor()).rev
        if (warnings != 0) {
            val js = (1..warnings).joinToString("\n") { "if(false) evolia.unknown.m$it();" }
            rev = ws.write(id,"tools/my_tool.js",js,rev,actor()).rev
        }
        val check = ws.checkCandidate(id,rev,actor())
        assertEquals(if (warnings == 0) CheckLevel.PASS else CheckLevel.WARN,check.level)
        val report = ws.testTool(id,rev,"my_tool",cases(12),actor(),synthetic = response)
        assertTrue(report.simulated)
        assertEquals("PASS", report.result)
        return check.index
    }
    private suspend fun request(index: CandidateIndex) = ws.requestReview(index.draft,index.rev,index.id,actor(),
        exemptions = setOf("tool:my_tool:invalid","tool:my_tool:exception"))
    private suspend fun trial(index: CandidateIndex, n: Int) =
        ws.requestReview(index.draft,index.rev,null,actor(),privateTest(n))

    @Test fun agentReviewReportsNewConsumersOfAnAlreadyDeclaredPermission() = runBlocking {
        val base = request(prepare())
        val network = ExtensionPermissions.NETWORK_REQUEST
        val old = base.manifest.copy(extensionType = ExtensionType.MINI_APP, frontend = ManifestFrontend("web/index.html"),
            permissions = emptyList(), tools = base.manifest.tools.map { it.copy(permissions = listOf(network)) })
        val expanded = old.copy(version = "1.0.1", permissions = listOf(network),
            tools = old.tools + ManifestTool(toolId = "second"))
        val review = base.copy(previous = old, manifest = expanded)
        assertEquals(setOf(network), review.added)
        assertEquals(setOf(PermissionUse(network), PermissionUse(network, "second")), review.addedUses)
        assertTrue(review.copy(previous = expanded).addedUses.isEmpty())
    }

    @Test fun sdkAllowsOnlyEmptyHeadersAndCannotFallThroughFromFixtures() = runBlocking {
        val r = trial(prepare(),12)
        val s = session(r)
        val custom = JsonObject(sdkGet + ("headers" to buildJsonObject { put("X-Test","disallowed") }))
        assertTrue(runCatching { s.network(custom) {} }.isFailure)
        assertFalse(s.attemptedNetwork)
        assertEquals("verified", ws.privateTrial(r,s){true})
        val mock = DraftFixtures.network(response)
        assertTrue(runCatching { mock(buildJsonObject{ put("url","https://other.invalid/") }) {} }.isFailure)
        val fields = buildJsonObject {
            put("draft",r.draft); put("rev",1); put("tool_id","my_tool"); put("cases",cases(12)); put("synthetic",response)
        }
        fun accepted(args: JsonObject) = DevOperationCatalog.validate(buildJsonObject {
            put("op","test"); put("args",args)
        },true,true) == null
        assertTrue(accepted(fields))
        assertFalse(accepted(JsonObject(fields + ("access" to buildJsonObject {}))))
        assertFalse(accepted(JsonObject(fields + ("steps" to buildJsonArray {}))))
    }

    @Test fun privateFailureSurvivesDeclineUntilSameInputIsVerified() = runBlocking {
        val index = prepare()
        val r = trial(index,11)
        assertEquals("assertion_failed",ws.privateTrial(r,session(r)){true})
        ws.decline(trial(index,12))
        val failure = runCatching { request(index) }.exceptionOrNull()
        assertEquals(WorkspaceError.TEST_REQUIRED,(failure as WorkspaceException).code)
        val again = trial(index,12)
        assertEquals("verified",ws.privateTrial(again,session(again)){true})
        val approval = request(index)
        val evidence = approval.trials.single()
        assertEquals("verified", evidence.state)
        assertEquals("11", evidence.failed?.summary)
        assertEquals("12", evidence.expectation?.summary)
        assertTrue("trial:${evidence.key}" in approval.acknowledgements)
        assertEquals(WorkspaceError.DENIED, (runCatching {
            ws.publish(approval, true, { true }, approval.changes.toSet()) { _, _ -> error("missing correction") }
        }.exceptionOrNull() as WorkspaceException).code)
        val ledger = File(temp.root,"local/trials/${index.draft}.json").readText()
        assertFalse(ledger.contains("fixture-marker") || ledger.contains("service.invalid") || ledger.contains("private"))
        assertFalse(ledger.contains("total"))
        assertEquals("READY", ws.publish(approval, true, { true }, approval.acknowledgements.toSet()) { _, _ -> "READY" })
    }

    @Test fun excludedTestNotesCannotEraseFailureAfterRestartOrGrantANewPass() = runBlocking {
        val original = prepare()
        val r = trial(original, 11)
        assertEquals("assertion_failed", ws.privateTrial(r, session(r)) { true })
        val id = original.draft
        val rev = ws.write(id, "tests/readme.md", "Only notes", original.rev, actor()).rev
        val fresh = workspace()
        val next = fresh.checkCandidate(id, rev, actor()).index
        assertEquals(original.fileDigest, next.fileDigest)
        assertNotEquals(original.id, next.id)
        assertEquals("PASS", fresh.testTool(id, rev, "my_tool", cases(12), actor(), synthetic = response).result)
        val exemptions = setOf("tool:my_tool:invalid", "tool:my_tool:exception")
        assertEquals(WorkspaceError.TEST_REQUIRED, (runCatching {
            fresh.requestReview(id, rev, next.id, actor(), exemptions = exemptions)
        }.exceptionOrNull() as WorkspaceException).code)
        val retry = fresh.requestReview(id, rev, null, actor(), privateTest(12))
        assertEquals("verified", fresh.privateTrial(retry, session(retry)) { true })
        val revised = fresh.write(id, "tests/readme.md", "More notes", rev, actor()).rev
        val latest = fresh.checkCandidate(id, revised, actor()).index
        assertEquals(next.fileDigest, latest.fileDigest)
        fresh.testTool(id, revised, "my_tool", cases(12), actor(), synthetic = response)
        val approval = fresh.requestReview(id, revised, latest.id, actor(), exemptions = exemptions)
        assertEquals("stale", approval.trials.single().state)
        assertTrue(approval.acknowledgements.any { it.startsWith("trial:") })
        assertTrue(runCatching { fresh.privateTrial(retry, session(retry)) { true } }.isFailure)
    }

    @Test fun revertedPackageKeepsFailureEvenAfterAnotherVersionPassed() = runBlocking {
        val initial = prepare()
        val first = trial(initial, 11)
        assertEquals("assertion_failed", ws.privateTrial(first, session(first)) { true })
        val path = "tools/my_tool.js"
        val source = ws.read(initial.draft, path, actor()).text
        suspend fun edit(index: CandidateIndex, body: String): CandidateIndex {
            val rev = ws.write(index.draft, path, body, index.rev, actor()).rev
            val next = ws.checkCandidate(index.draft, rev, actor()).index
            ws.testTool(index.draft, rev, "my_tool", cases(12), actor(), synthetic = response)
            return next
        }
        val newer = edit(initial, "$source\n// update")
        assertEquals("previous_failure", ws.status(initial.draft, actor()).trials.single().state)
        val retry = trial(newer, 12)
        assertEquals("verified", ws.privateTrial(retry, session(retry)) { true })
        val restored = edit(newer, source)
        assertEquals(initial.fileDigest, restored.fileDigest)
        assertEquals(WorkspaceError.TEST_REQUIRED,
            (runCatching { request(restored) }.exceptionOrNull() as WorkspaceException).code)
    }

    @Test fun twoDeclinedScopesRemainDistinctWithoutStoringPrivateResources() = runBlocking {
        val index = prepare()
        val ids = listOf("total", "average").map { field ->
            val args = buildJsonObject {
                put("draft", index.draft); put("rev", index.rev); put("tool_id", "my_tool"); put("cases", cases(12))
                put("access", buildJsonObject {
                    put("purpose", "sensitive-marker")
                    put("url", "https://service.invalid/v1/$field")
                    put("response_fields", buildJsonArray { add(field) })
                })
            }
            val pending = executeWorkspaceOp(ws, actor(), "test", args)
            val review = ws.reviews.value.getValue(index.draft)
            ws.decline(review)
            pending.getValue("scope_id").jsonPrimitive.content
        }
        assertEquals(2, ids.distinct().size)
        val status = executeWorkspaceOp(ws, actor(), "status", buildJsonObject { put("draft", index.draft) })
        val trials = status.getValue("tests").jsonObject.getValue("trials").jsonArray
        assertEquals(ids, trials.map { it.jsonObject.getValue("scope_id").jsonPrimitive.content })
        val review = request(index)
        assertEquals(ids, review.trials.map { it.scopeId })
        assertEquals(2, review.acknowledgements.count { it.startsWith("trial:") })
        val ledger = File(temp.root, "local/trials/${index.draft}.json").readText()
        for (marker in listOf("average", "service.invalid", "sensitive-marker")) {
            assertFalse(ledger.contains(marker))
            assertFalse(status.toString().contains(marker))
        }
    }

    @Test fun differentTaskCannotInheritPassOrReadPriorAssertionAndScope() = runBlocking {
        val index = prepare()
        val request = trial(index, 11)
        val denied = request.trialEvidence("assertion_failed")
        val nextOwner = WorkspaceTask(WorkspaceOwner("main", "another"), index.draft, index.rev, index.sourceDigest)
        val previous = denied.forCandidate(index, nextOwner)
        assertEquals("assertion_failed", previous.state)
        assertNotEquals(denied.scopeId, previous.scopeId)
        assertNull(previous.expectation)
        assertNull(previous.failed?.summary)
        val pass = request.trialEvidence("verified").forCandidate(index, nextOwner)
        assertEquals("stale", pass.state)
        assertTrue(pass.needsReview)
        assertNull(pass.expectation)
    }

    @Test fun assertionPathChangeIsReviewedEvenWhenTheExpectedNumberIsTheSame() = runBlocking {
        val index = prepare()
        val test = privateTest(12).let { fixture ->
            fixture.copy(cases = Json.parseToJsonElement(
                """[{"input":{},"expect":{"path":"omitted-property","equals":12}}]""").jsonArray)
        }
        val first = ws.requestReview(index.draft, index.rev, null, actor(), test)
        assertEquals("assertion_failed", ws.privateTrial(first, session(first)) { true })
        val retry = trial(index, 12)
        assertTrue(retry.trialEvidence("pending").changed)
        assertEquals("verified", ws.privateTrial(retry, session(retry)) { true })
        val approved = request(index)
        val entry = approved.trials.single()
        assertEquals(entry.failed?.summary, entry.expectation?.summary)
        assertNotEquals(entry.failed?.fingerprint, entry.expectation?.fingerprint)
        assertTrue(entry.needsReview)
        assertTrue("trial:${entry.key}" in approved.acknowledgements)
        val stored = File(temp.root, "local/trials/${index.draft}.json").readText()
        assertFalse(stored.contains("omitted-property"))
    }

    @Test fun optionalOpenMetadataAllowsExplicitInvalidInputExemption() = runBlocking {
        val index = prepare()
        val raw = Json.parseToJsonElement(ws.read(index.draft, "manifest.json", actor()).text).jsonObject
        val schema = Json.parseToJsonElement(
            """{"type":"object","properties":{"metadata":{"additionalProperties":true}}}"""
        ).jsonObject
        val tool = raw.getValue("tools").jsonArray.single().jsonObject
        val manifest = JsonObject(raw + ("tools" to JsonArray(listOf(JsonObject(tool + ("schema" to schema))))))
        val rev = ws.write(index.draft, "manifest.json", manifest.toString(), index.rev, actor()).rev
        val checked = ws.checkCandidate(index.draft, rev, actor())
        assertEquals(CheckLevel.PASS, checked.level)
        for (sample in listOf("{}", """{"metadata":null}""", """{"metadata":{"k":[1]}}""", """{"metadata":"note"}""")) {
            assertTrue(JsonSchemaValidator.validate(Json.parseToJsonElement(sample), schema).isEmpty())
        }
        assertEquals("PASS", ws.testTool(index.draft, rev, "my_tool", cases(12), actor(), synthetic = response).result)
        val coverage = ws.status(index.draft, actor()).tests!!
        assertTrue("tool:my_tool:invalid" in coverage.missingScenarios)
        assertTrue("tool:my_tool:invalid" in coverage.exemptible)
        val status = executeWorkspaceOp(ws, actor(), "status", buildJsonObject { put("draft", index.draft) })
        val suggestion = status.getValue("progress").jsonObject.getValue("proposal_if_inapplicable").jsonObject
        assertNull(me.rerere.rikkahub.data.extensions.development.DevOperationCatalog.validate(suggestion, true, true))
        val args = suggestion.getValue("args").jsonObject
        assertEquals(coverage.missingScenarios, args.getValue("exemptions").jsonArray.map { it.jsonPrimitive.content }.toSet())
        assertEquals(JsonPrimitive(checked.index.id), args["candidate_id"])
        assertTrue(ws.reviews.value.isEmpty())
        assertTrue("exempt:tool:my_tool:invalid" in request(checked.index).acknowledgements)
    }

    @Test fun onlyConstraintsThatCanRejectAnObjectCountAsInvalidCaseRequirements() {
        fun nested(child: String) = canRejectToolInput(Json.parseToJsonElement(
            """{"type":"object","properties":{"metadata":$child}}""").jsonObject)
        for (open in listOf("""{"properties":{}}""", """{"minLength":0,"minItems":0}""",
            """{"items":{"additionalProperties":true}}""")) assertFalse(open, nested(open))
        for (constrained in listOf("""{"type":"object"}""", """{"required":["city"]}""",
            """{"items":{"minimum":0}}""", """{"properties":{"x":{"minLength":1}}}""",
            """{"maxLength":0}""", """{"additionalProperties":false}""")) assertTrue(constrained, nested(constrained))
    }

    @Test fun pagedFailuresAndLargeProposalsStayBoundToTheExactList() = runBlocking {
        val index = prepare()
        suspend fun failCase(n: Int) = ws.testTool(index.draft, index.rev, "my_tool", cases(n),
            actor(), synthetic = response)
        repeat(65) { assertEquals("FAIL", failCase(50 + it).result) }
        suspend fun status(cursor: String?) = executeWorkspaceOp(ws, actor(), "status", buildJsonObject {
            put("draft", index.draft)
            cursor?.let { put("cursor", it) }
        })
        val first = status(null)
        val ref = first.getValue("tests").jsonObject.getValue("review_ref").jsonPrimitive.content
        val next = first.getValue("cursor").jsonPrimitive.content
        val seen = mutableSetOf<JsonElement>()
        var page = first
        for (i in 1..12) {
            val missing = page.getValue("tests").jsonObject.getValue("missing_suites").jsonArray
            assertTrue(missing.size <= 8)
            missing.forEach { assertTrue(seen.add(it)) }
            page = status(page["cursor"]?.jsonPrimitive?.content ?: break)
        }
        assertEquals(65, seen.size)
        failCase(500)
        assertEquals(WorkspaceError.INVALID_CURSOR, (runCatching { status(next) }.exceptionOrNull() as WorkspaceException).code)
        suspend fun propose(key: String) = ws.requestReview(index.draft, index.rev, index.id, actor(), reviewRef = key)
        assertEquals(WorkspaceError.TEST_REQUIRED, (runCatching { propose(ref) }.exceptionOrNull() as WorkspaceException).code)
        val current = status(null).getValue("tests").jsonObject.getValue("review_ref").jsonPrimitive.content
        val review = propose(current)
        assertEquals(66, review.retireSuites.size)
        assertEquals(68, review.acknowledgements.size)
        assertTrue(runCatching {
            ws.publish(review, true, { true }, setOf(current)) { _, _ -> fail("reference is not consent"); "READY" }
        }.exceptionOrNull() is WorkspaceException)
    }

    @Test fun successfulInstallWithoutAssistantSelectionExplainsTheNextStep() = runBlocking {
        val index = prepare()
        val review = request(index)
        ws.publish(review, true, { true }, review.acknowledgements.toSet()) { _, _ -> "NOT_SELECTED" }
        val result = executeWorkspaceOp(ws, actor(), "status", buildJsonObject { put("draft", index.draft) })
        val receipt = result.getValue("review").jsonObject
        assertEquals(JsonPrimitive("installed"), receipt["state"])
        assertEquals(JsonPrimitive("NOT_SELECTED"), receipt["availability_at_install"])
        assertTrue("Tools & Search" in receipt.getValue("hint").jsonPrimitive.content)
    }

    @Test fun ambiguousCommitStillReturnsReceiptToOwnerAfterBaseSwitch() = runBlocking {
        val index = prepare()
        val review = request(index)
        val failure = runCatching {
            ws.publish(review, true, { true }, review.acknowledgements.toSet()) { dir, _ ->
                installed = WorkspaceBase(dir, index.version, index.type, "after")
                error("interrupted after swap")
            }
        }.exceptionOrNull()
        assertEquals("interrupted after swap", failure?.message)
        val args = buildJsonObject { put("draft", index.draft) }
        val result = executeWorkspaceOp(workspace(), actor(), "status", args)
        assertEquals(JsonPrimitive("BASE_CHANGED"), result["draft_state"])
        assertEquals(JsonPrimitive("outcome_unknown"), result.getValue("review").jsonObject["state"])
        assertNull(result["files"])
        val sameAssistant = WorkspaceRequest(WorkspaceOwner("main", "other"), "turn", "call", 7) { true }
        assertEquals("outcome_unknown", ws.lastReview(index.draft, sameAssistant)?.state)
        val otherAssistant = WorkspaceRequest(WorkspaceOwner("other", "one"), "turn", "call", 7) { true }
        assertNull(ws.lastReview(index.draft, otherAssistant))
    }

    @Test fun allWarningsReachUserAndTruncatedDiagnosticsAreRetrievable() = runBlocking {
        val index = prepare(30)
        val diagnostic = mutableSetOf<String>()
        val seen = mutableSetOf<String>()
        var page: String? = null
        do {
            val result = executeWorkspaceOp(ws,actor(),"check",buildJsonObject {
                put("draft",index.draft); put("rev",index.rev); page?.let { put("cursor",it) }
            })
            diagnostic += result.getValue("issues").jsonArray.map { it.jsonObject.getValue("detail").jsonPrimitive.content }
            page = result["cursor"]?.jsonPrimitive?.content
            page?.let { assertTrue("cursor repeated",seen.add(it)) }
        } while (page != null)
        assertEquals(30, diagnostic.size)
        ws.decline(trial(index,12))
        val r = request(index)
        assertEquals(30,r.warnings.size)
        assertEquals("declined", r.trials.single().state)
        assertEquals(setOf("my_tool"), r.simulated)
        assertTrue(runCatching {
            ws.publish(r,true,{true},r.changes.toSet()) { _,_-> fail("missing trial decision"); "READY" }
        }.exceptionOrNull() is WorkspaceException)
        val failed = runCatching {
            ws.publish(r,true,{true},r.acknowledgements.toSet()) { _,_->error("fixture install failure") }
        }.exceptionOrNull()
        assertEquals("fixture install failure",failed?.message)
        assertEquals("failed",workspace().lastReview(index.draft,actor())?.state)
        assertNotNull(ws.status(index.draft,actor()).checked)
        assertNotEquals(r.id,request(index).id)
    }
}
