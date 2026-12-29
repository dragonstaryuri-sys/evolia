package me.rerere.rikkahub.data.extensions.development

import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.Uuid
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.extensions.*
import me.rerere.rikkahub.data.extensions.runtime.CaseResult
import me.rerere.rikkahub.data.extensions.runtime.DraftPageEngine
import me.rerere.rikkahub.data.extensions.runtime.DraftScriptEngine
import me.rerere.rikkahub.data.extensions.runtime.ScriptSdk
import me.rerere.rikkahub.data.extensions.runtime.ToolRun
import me.rerere.rikkahub.data.extensions.runtime.ScriptResult
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DevTestPlansTest {
    @get:Rule val temp = TemporaryFolder()
    private val calls = AtomicInteger()
    private val pageCalls = AtomicInteger()
    private val pageEngine = object : DraftPageEngine {
        override suspend fun run(
            candidate: FrozenCandidate, entry: String, steps: JsonArray, sdk: ScriptSdk,
            count: suspend (String) -> Int, authorize: () -> Unit,
        ): List<CaseResult> {
            authorize()
            pageCalls.incrementAndGet()
            return listOf(CaseResult(true, true, null, "ok", false, "frontend:1:assert", "example"))
        }
    }
    private val assistant = Uuid.random()
    private val chat = Uuid.random()
    private val engine = DraftScriptEngine { _, args, authorize, _ ->
        authorize()
        if (args == null) ScriptResult() else {
            calls.incrementAndGet()
            ScriptResult(output = JsonPrimitive(42), uid = 100)
        }
    }
    private fun session(epoch: Long = 1, conversation: Uuid = chat): ExtensionDevTools {
        val service = WorkspaceService(File(temp.root, "drafts"), File(temp.root, "local"), { null },
            engine = engine, pageEngine = pageEngine)
        val grant = DevGrant(assistant, true, epoch)
        return checkNotNull(ExtensionDevTools.beginWithWorkspace(service,
            DevTurn(assistant, conversation, Uuid.random().toString(), DevRequest(DevOrigin.USER_CHAT, grant)), { grant },
        ) { DevEnvironment(assistant, assistant, false, false, true, true) })
    }
    private suspend fun ExtensionDevTools.call(op: String, fields: String, history: List<UIMessage> = emptyList(),
        id: String = Uuid.random().toString()) = handleDevCall(this,
        UIMessagePart.ToolCall(id, "ext_dev", """{"op":"$op","args":{$fields}}"""), false, null, history = history)
    private val UIMessagePart.ToolResult.body get() = content.jsonObject
    private fun history(item: UIMessagePart.ToolResult) = listOf(UIMessage(role = MessageRole.TOOL, parts = listOf(item)))
    private fun group(value: Int, input: String = "marker") =
        """{"tool_id":"my_tool","cases":[{"input":{"n":"$input"},"expect":{"equals":$value}}]}"""
    private suspend fun ExtensionDevTools.setup(): String {
        val open = call("open", """"type":"tool","name":"Tool"""")
        val ref = """"draft":${open.body.getValue("draft")}"""
        assertEquals(JsonPrimitive("PASS"), call("check", """$ref,"rev":1""").body["level"])
        return ref
    }

    @Test fun briefAndFullHelpDescribeLineRangesEscapingStorageBridgeAndPermissions() = runBlocking {
        val dev = session()
        for (brief in listOf(true, false)) {
            val reply = dev.call("help",
                """"topics":["read","write","mini_app.sdk","mixed","manifest"],"brief":$brief""").body
            val topics = reply.getValue("topics").jsonArray.map { it.jsonObject }
                .associateBy { it.getValue("topic").jsonPrimitive.content }
            fun text(name: String, key: String) = topics.getValue(name).getValue(key).jsonPrimitive.content
            assertTrue("1-based INCLUSIVE LINE range" in text("read", "limits"))
            assertTrue("as \\n" in text("write", "limits"))
            for (name in listOf("mini_app.sdk", "mixed")) {
                assertTrue("cannot call tools directly" in text(name, "usage"))
                assertTrue("storage as the bridge" in text(name, "usage"))
            }
            for (permission in ExtensionPermissions.KNOWN_PERMISSIONS) {
                assertTrue(permission in text("manifest", "usage"))
                assertFalse(permission in dev.definition.description)
            }
        }
    }

    @Test fun helpDistinguishesStorageShapesAndShowsHowToTestAndProposeExemptions() = runBlocking {
        val dev = session()
        for (brief in listOf(true, false)) {
            val reply = dev.call("help",
                """"topics":["mini_app.sdk","storage","test","request_install","open","status"],"brief":$brief""").body
            val topics = reply.getValue("topics").jsonArray.map { it.jsonObject }
                .associateBy { it.getValue("topic").jsonPrimitive.content }
            fun limits(topic: String) = topics.getValue(topic).getValue("limits").jsonPrimitive.content
            for (name in listOf("storage", "mini_app.sdk")) {
                val usage = topics.getValue(name).getValue("usage").jsonPrimitive.content
                for (signature in listOf("get(collection,id)", "list(collection,page,pageSize)",
                    "listEntries(collection,page,pageSize)", "insert(collection,data)", "update(collection,id,data)",
                    "delete(collection,id)", "items:[data]", "items:[{id,data}]", "entry.id", "UUID", "boolean")) {
                    assertTrue(signature, signature in usage)
                }
            }
            val page = topics.getValue("mini_app.sdk")
            assertTrue("Promises" in page.toString())
            assertTrue("await Evolia.storage.listEntries" in page.getValue("example").jsonPrimitive.content)
            assertTrue("add case cannot seed a summary case" in limits("test"))
            assertTrue("proposal_if_inapplicable.args.exemptions" in limits("request_install"))
            assertTrue("""["tool:ledger:exception"]""" in limits("request_install"))
            assertTrue("without template" in limits("open"))
            assertTrue("NOT_SELECTED" in limits("status"))
        }
    }

    @Test fun collectionFieldsAreNotAnEnforcedSchemaAndTheDocumentedSchemaPasses() = runBlocking {
        val dev = session()
        val created = dev.call("open", """"type":"mini_app","name":"Ledger"""").body
        val ref = """"draft":${created.getValue("draft")}"""
        val manifest = created.getValue("manifest").jsonObject
        val raw = Json.parseToJsonElement("""{"collections":[{"name":"records","fields":{"private_marker":{"type":"number"}}}]}""")
        suspend fun check(storage: JsonElement, rev: Int): JsonObject {
            val body = JsonPrimitive(JsonObject(manifest + ("storage" to storage)).toString())
            val saved = dev.call("write", """$ref,"rev":$rev,"path":"manifest.json","content":$body""").body
            return dev.call("check", """$ref,"rev":${saved.getValue("rev")}""").body
        }
        val warn = check(raw, 1)
        assertEquals(warn.toString(), JsonPrimitive("WARN"), warn["level"])
        val issue = warn.getValue("issues").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("IGNORED_COLLECTION_FIELDS"), issue["code"])
        assertEquals(JsonPrimitive("storage.collections[0].fields"), issue["detail"])
        assertTrue("schema" in issue.getValue("expected").jsonPrimitive.content)
        assertFalse("private_marker" in warn.toString())
        val help = dev.call("help", """"topic":"manifest"""").body.getValue("topics").jsonArray.single().jsonObject
        val storage = Json.parseToJsonElement(help.getValue("example").jsonPrimitive.content).jsonObject.getValue("storage")
        assertEquals(JsonPrimitive("PASS"), check(storage, 2)["level"])
    }

    @Test fun customMiniAppToolsNeedNoPlaceholderOrDeleteConfirmation() = runBlocking {
        val dev = session()
        val created = dev.call("open", """"type":"mini_app","name":"Ledger"""").body
        val ref = """"draft":${created.getValue("draft")}"""
        val manifest = created.getValue("manifest").jsonObject
        val sample = dev.call("help", """"topic":"manifest"""").body.getValue("topics").jsonArray.single().jsonObject
        val custom = Json.parseToJsonElement(sample.getValue("example").jsonPrimitive.content).jsonObject
        val content = JsonPrimitive(JsonObject(manifest + custom).toString())
        val edited = dev.call("write", """$ref,"rev":1,"path":"manifest.json","content":$content""").body
        assertEquals(JsonPrimitive(2), edited["rev"])
        val saved = dev.call("write", """$ref,"rev":2,"path":"tools/total.js","content":"42"""").body
        assertEquals(JsonPrimitive(3), saved["rev"])
        val check = dev.call("check", """$ref,"rev":3""").body
        assertEquals(check.toString(), JsonPrimitive("PASS"), check["level"])
        assertTrue(JsonPrimitive("tool:total") in check.getValue("required_tests").jsonArray)
        assertFalse("my_tool" in dev.call("status", ref).body.toString())
    }

    @Test fun firstUnmatchedAfterPageOneIsVisibleWithoutChangingReportPagination() {
        val ok = CaseResult(true, true, null, null, false, "frontend:1:wait", "key")
        val mismatch = ok.copy(passed = false, error = "ASSERTION_FAILED", action = "assert",
            actual = "private DOM text", expected = "42", assertion = "frontend:18:assert")
        val run = ToolRun("candidate", "", List(17) { ok } + mismatch, frontend = true)
        val initial = buildJsonObject { testReceipt(run) }
        val late = initial["first_unmatched"]?.jsonObject
        assertEquals(JsonPrimitive(18), late?.get("case"))
        assertEquals(JsonPrimitive("ASSERTION_FAILED"), late?.get("code"))
        assertEquals(JsonPrimitive("assert"), late?.get("action"))
        assertEquals(JsonPrimitive("42"), late?.get("expected"))
        assertEquals(JsonPrimitive("[redacted]"), late?.get("actual"))
        assertFalse(initial.toString().contains("private DOM text"))
        assertEquals(8, initial.getValue("cases").jsonArray.size)
        val second = buildJsonObject { testReceipt(run, details = true, cursor = initial.getValue("cursor").jsonPrimitive.content) }
        val last = buildJsonObject { testReceipt(run, details = true, cursor = second.getValue("cursor").jsonPrimitive.content) }
        assertFalse("first_unmatched" in second || "first_unmatched" in last)
        assertEquals((1..18).toList(), listOf(initial, second, last).flatMap { page ->
            page.getValue("cases").jsonArray.map { it.jsonObject.getValue("case").jsonPrimitive.int }
        })
        assertFalse("cursor" in last)
        val compact = buildJsonObject { testReceipt(run, compact = true) }
        assertFalse("first_unmatched" in compact)
        assertEquals(JsonPrimitive(18), compact.getValue("cases").jsonArray.single().jsonObject["case"])
        for (cases in listOf(List(18) { ok }, List(7) { ok } + mismatch + List(10) { ok })) {
            assertFalse("first_unmatched" in buildJsonObject { testReceipt(run.copy(cases = cases)) })
        }
        val ninth = run.copy(cases = List(8) { ok } + mismatch.copy(actual = "41", error = "WORKER_EXIT", executed = false))
        val blocked = buildJsonObject { testReceipt(ninth) }
        assertEquals(JsonPrimitive("BLOCKED"), blocked["result"])
        assertEquals(JsonPrimitive(false), blocked.getValue("first_unmatched").jsonObject["executed"])
    }

    @Test fun repairHintsRespectPageAndToolStorageScope() {
        val entry = CaseResult(false, true, "ASSERTION_FAILED", null, false, "step", "key")
        val page = ToolRun("candidate", "", listOf(entry), frontend = true)
        val mixed = page.copy(tool = "total", cases = listOf(entry.copy(passed = true, error = null), entry))
        val separate = ToolRun("candidate", "add", listOf(entry))
        fun hint(run: ToolRun, compact: Boolean = false) =
            buildJsonObject { testReceipt(run, compact = compact) }.getValue("hint").jsonPrimitive.content
        assertTrue(hint(page).contains("Page steps share"))
        assertTrue(hint(mixed).contains("paired tool"))
        assertEquals(hint(mixed), hint(mixed, compact = true))
        assertTrue(hint(separate).contains("Each tool case starts empty"))
        assertTrue(hint(page.copy(cases = listOf(entry.copy(error = "CLOSE_NOT_OBSERVED"))))
            .contains("host page"))
    }

    @Test fun restartedWorkspaceRequiresFreshExecutionAndAuthenticatesHistory() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        val batch = """$ref,"rev":1,"suites":[${group(41)},${group(42)}]"""
        val result = dev.call("test", batch, id = "original")
        val reports = result.body.getValue("reports").jsonArray.map { it.jsonObject }
        assertEquals(listOf("FAIL", "PASS"), reports.map { it.getValue("result").jsonPrimitive.content })
        assertEquals(JsonPrimitive(1), reports[0].getValue("cases").jsonArray.first().jsonObject["case"])
        assertEquals(result.body, dev.call("test", batch, id = "original").body)
        assertEquals(2, calls.get())
        assertEquals(JsonPrimitive(true), reports[1]["rerunnable"])
        val original = reports[1].getValue("run_id")
        val replay = """$ref,"rev":1,"rerun_id":$original"""
        val history = history(result)
        val archive = File(temp.root, "local/regressions").listFiles()!!.single().readText()
        assertFalse("marker" in archive)
        val restarted = session()
        val status = restarted.call("status", ref, history).body
        assertEquals(JsonPrimitive("editing"), status.getValue("progress").jsonObject["state"])
        assertEquals(2, status.getValue("tests").jsonObject.getValue("rerun_options").jsonArray.size)
        assertEquals(JsonPrimitive("CHECK_REQUIRED"), restarted.call("test", replay, history).body["code"])
        val check = restarted.call("check", """$ref,"rev":1""").body
        assertEquals(JsonPrimitive("TEST_REQUIRED"), restarted.call("request_install",
            """$ref,"rev":1,"candidate_id":${check.getValue("candidate_id")}""").body["code"])
        val tampered = result.copy(arguments = Json.parseToJsonElement(result.arguments.toString().replace("marker", "edited")))
        for (wrong in listOf(emptyList(), history(tampered), listOf(history.single().copy(skipContext = true)),
            listOf(history.single().copy(role = MessageRole.ASSISTANT)))) {
            assertEquals(JsonPrimitive("NOT_FOUND"), restarted.call("test", replay, wrong).body["code"])
        }
        assertEquals(JsonPrimitive("NOT_FOUND"), session(2).call("test", replay, history).body["code"])
        // 归属已是主助手级，但历史回执证明仍绑定原会话的消息范围：另一会话没有该历史，只能 NOT_FOUND。
        assertEquals(JsonPrimitive("NOT_FOUND"), session(conversation = Uuid.random()).call("test", replay, history).body["code"])
        assertEquals(2, calls.get())
        val fresh = restarted.call("test", replay, history).body
        assertEquals(JsonPrimitive("PASS"), fresh["result"])
        assertEquals(original, fresh["rerun_id"])
        assertNotEquals(original, fresh["run_id"])
        assertEquals(JsonPrimitive(1), fresh.getValue("coverage_delta").jsonObject["outstanding_suites"])
        assertEquals(3, calls.get())
    }

    @Test fun repeatedPlanRechecksRevisionNetworkAndPendingReview() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        val original = dev.call("test", """$ref,"rev":1,${group(42).drop(1).dropLast(1)}""")
        val old = original.body.getValue("run_id")
        val history = history(original)
        val js = """$ref,"rev":1,"path":"tools/my_tool.js","content":"42""""
        assertEquals(JsonPrimitive(2), dev.call("write", js).body["rev"])
        assertEquals(JsonPrimitive("REV_CONFLICT"),
            dev.call("test", """$ref,"rev":1,"rerun_id":$old""", history).body["code"])
        dev.call("check", """$ref,"rev":2""")
        val fresh = dev.call("test", """$ref,"rev":2,"suites":[{"rerun_id":$old}]""", history).body
        val progress = fresh.getValue("progress").jsonObject
        val proposal = progress.getValue("proposal_if_inapplicable").jsonObject.getValue("args").jsonObject
        assertEquals(JsonPrimitive("pending"), dev.call("request_install", proposal.toString().drop(1).dropLast(1)).body["status"])
        assertEquals(JsonPrimitive("REVIEW_REQUIRED"),
            dev.call("test", """$ref,"rev":2,"rerun_id":$old""", history).body["code"])
        assertEquals(1, dev.workspace!!.reviews.value.size)
        dev.workspace.decline(dev.workspace.reviews.value.values.single())
        val manifest = dev.call("read", """$ref,"path":"manifest.json"""").body.getValue("content").jsonPrimitive.content
        val changed = JsonObject(Json.parseToJsonElement(manifest).jsonObject +
            ("permissions" to JsonArray(listOf(JsonPrimitive("network.request")))))
        assertEquals(JsonPrimitive(3), dev.call("write",
            """$ref,"rev":2,"path":"manifest.json","content":${JsonPrimitive(changed.toString())}""").body["rev"])
        dev.call("check", """$ref,"rev":3""")
        for (tail in listOf(""""rerun_id":$old""", """"suites":[${group(42)}]""")) {
            assertEquals(JsonPrimitive("DENIED"), dev.call("test", """$ref,"rev":3,$tail""", history).body["code"])
        }
        assertEquals(2, calls.get())
    }

    @Test fun blockedCallsOfferOnlyThisTurnsVerifiedDraftWithoutExecuting() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        val blocked = UIMessagePart.ToolCall("bad", "ext_dev", """{"op":"write","args":{"draft":"wrong"}}""")
        val reply = handleDevCall(dev, blocked, true, null).body
        val next = reply.getValue("on_resume").jsonObject
        assertEquals(JsonPrimitive("status"), next["op"])
        assertEquals(Json.parseToJsonElement("{$ref}"), next["args"])
        assertTrue("on_resume" !in handleDevCall(session(), blocked, true, null).body)
        assertTrue("on_resume" !in handleDevCall(null, blocked, true, null).body)
        assertEquals(0, calls.get())
    }

    @Test fun malformedGroupGetsASafeExecutableExampleBeforeAnyLaunch() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        val bad = mapOf(
            "args" to """{"private-marker":"x"}""",
            "steps" to """{"steps":[{"action":"assert","selector":"#private-marker","equals":1}]}""",
            "cases" to """{"tool_id":"my_tool","cases":[{"input":{},"expect":{"code":"private-marker"}}]}""",
            "rerun_id" to """{"rerun_id":"private-marker"}""",
            "suite_id" to group(42).dropLast(1) + ""","suite_id":"private-marker"}""",
        )
        for ((key, broken) in bad) {
            val receipt = dev.call("test", """$ref,"rev":1,"suites":[${group(42)},$broken]""").body
            assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), receipt["code"])
            assertEquals(JsonPrimitive(2), receipt["suite_number"])
            assertEquals(JsonPrimitive(key), receipt["suite_field"])
            assertEquals(JsonPrimitive(false), receipt["started"])
            assertFalse("private-marker" in receipt.toString())
            val example = receipt.getValue("example").jsonObject
            assertTrue("suites" in example.getValue("args").jsonObject)
            assertNull(DevOperationCatalog.validate(example, true, true))
        }
        assertEquals(0, calls.get())
    }

    @Test fun invalidTestReportsExactStepOrCaseWithoutReflectingUserInput() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        val click = """{"action":"click","selector":"private-marker"}"""
        val assertion = """{"action":"assert","selector":"p","equals":"ok"}"""
        val badStep = """{"action":"count","collection":"private-marker","equals":"2"}"""
        val badCase = """{"input":{},"expect":{"code":"private-marker"}}"""
        suspend fun rejected(fields: String, reason: String): JsonObject {
            val response = dev.call("test", """$ref,"rev":1,$fields""").body
            assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), response["code"])
            assertEquals(JsonPrimitive(reason), response["reason"])
            assertEquals(JsonPrimitive(false), response["started"])
            assertFalse("private-marker" in response.toString())
            return response
        }
        val single = rejected(""""steps":[$click,$badStep,$assertion]""", "COUNT_REQUIRES_INTEGER")
        assertEquals(JsonPrimitive(2), single["step_number"])
        val batch = rejected(""""suites":[${group(42)},{"steps":[$click,$badStep]}]""", "COUNT_REQUIRES_INTEGER")
        assertEquals(JsonPrimitive(2), batch["suite_number"])
        assertEquals(JsonPrimitive(2), batch["step_number"])
        rejected(""""steps":[$click]""", "DOM_ASSERT_REQUIRED")
        val input = rejected(""""tool_id":"my_tool","cases":[{"input":{},"expect":{"equals":1}},$badCase]""",
            "INVALID_TOOL_CASE")
        assertEquals(JsonPrimitive(2), input["case_number"])
        assertEquals(JsonPrimitive("/args/cases/1/expect/code"), input["pointer"])
        assertTrue(JsonPrimitive("INVALID_ARGUMENTS") in input.getValue("allowed_codes").jsonArray)
        val badPath = """{"input":{},"expect":{"path":"private-marker..x","equals":{}}}"""
        val nested = rejected(""""suites":[${group(42)},{"tool_id":"my_tool","cases":[$badPath]}]""",
            "INVALID_TOOL_CASE")
        assertEquals(JsonPrimitive("/args/suites/1/cases/0/expect/path"), nested["pointer"])
        val mixed = """"steps":[$assertion],"tool_id":"my_tool","cases":[$badCase,$badCase]"""
        val singleMixed = rejected(mixed, "MIXED_REQUIRES_ONE_CASE")
        val grouped = rejected(""""suites":[{$mixed}]""", "MIXED_REQUIRES_ONE_CASE")
        for (response in listOf(singleMixed, grouped)) {
            assertTrue("test_forms" in response)
            val example = response.getValue("example").jsonObject
            assertNull(DevOperationCatalog.validate(example, true, true))
            val args = example.getValue("args").jsonObject
            val spec = args["suites"]?.jsonArray?.single()?.jsonObject ?: args
            assertEquals(1, spec.getValue("cases").jsonArray.size)
            assertTrue(spec.getValue("steps").jsonArray.any { it.jsonObject["action"] == JsonPrimitive("assert") })
        }
        assertEquals(0, calls.get())
        assertEquals(0, pageCalls.get())
    }

    @Test fun trustedDraftDeletionAppliesDirectlyAndMissingInstallEvidenceStillReports() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        val workspace = checkNotNull(dev.workspace)
        val deletion = dev.call("delete", """$ref,"rev":1,"path":"README.md"""").body
        assertEquals(JsonPrimitive(2), deletion["rev"])
        val checked = dev.call("check", """$ref,"rev":2""").body
        assertEquals(JsonPrimitive("PASS"), checked["level"])
        val candidate = checked.getValue("candidate_id")
        dev.call("test", """$ref,"rev":2,${group(42).drop(1).dropLast(1)}""")
        val denied = dev.call("request_install", """$ref,"rev":2,"candidate_id":$candidate""").body
        assertEquals(JsonPrimitive("TEST_REQUIRED"), denied["code"])
        val evidence = denied.getValue("progress").jsonObject
        assertEquals(JsonPrimitive("missing_evidence"), evidence["state"])
        assertTrue("proposal_if_inapplicable" in evidence)
        assertEquals(JsonPrimitive(2), dev.call("status", ref).body["rev"])
        assertTrue(workspace.reviews.value.isEmpty())
    }

    @Test fun failedExpectedShapeSurvivesHistoryWithoutLeakingText() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        val cases = """[{"input":{},"expect":{"equals":"私密🎈"}},{"input":{},"expect":{"equals":{"secret":1}}},{"input":{},"expect":{"equals":[1,2]}}]"""
        val answer = dev.call("test", """$ref,"rev":1,"tool_id":"my_tool","cases":$cases""").body
        fun verify(result: JsonObject) {
            val items = result.getValue("cases").jsonArray.map { it.jsonObject }
            assertEquals(listOf("string", "object", "array"), items.map { it.getValue("expected_type").jsonPrimitive.content })
            assertEquals(listOf(3, 1, 2), items.map { it.getValue("expected_length").jsonPrimitive.int })
            assertTrue(items.all { it["expected"] == JsonPrimitive("[redacted]") })
            assertFalse(result.toString().contains("私密") || result.toString().contains("secret"))
        }
        verify(answer)
        val history = session().call("report", """$ref,"run_id":${answer["run_id"]}""").body
        verify(history)
    }

    @Test fun onlyMatchingChangedExpectationOnNewRevisionOffersRetirementForUserReview() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        suspend fun test(rev: Int, n: Int, input: String) =
            dev.call("test", """$ref,"rev":$rev,${group(n, input).drop(1).dropLast(1)}""").body
        val failure = test(1, 41, "before")
        val suite = failure.getValue("suite_id")
        val write = dev.call("write", """$ref,"rev":1,"path":"tools/my_tool.js","content":"42"""").body
        assertEquals(JsonPrimitive(2), write["rev"])
        dev.call("check", """$ref,"rev":2""")
        val other = test(2, 42, "other")
        assertFalse("proposal_if_obsolete" in other.getValue("progress").jsonObject)
        val matched = test(2, 42, "before")
        val progress = matched.getValue("progress").jsonObject
        val hint = progress.getValue("first_failed_suite").jsonObject
        assertEquals(JsonPrimitive(true), hint["suspected_obsolete"])
        assertEquals(JsonPrimitive("EXPECTATION_CHANGED"), hint["reason"])
        val proposal = progress.getValue("proposal_if_obsolete").jsonObject.getValue("args").jsonObject
        assertEquals(JsonArray(listOf(suite)), proposal["retire_suites"])
        assertTrue(dev.workspace!!.reviews.value.isEmpty())
        assertEquals(JsonPrimitive("pending"), dev.call("request_install", proposal.toString().drop(1).dropLast(1)).body["status"])
        val review = dev.workspace.reviews.value.values.single()
        assertTrue("retire:" + suite.jsonPrimitive.content in review.acknowledgements)
        dev.workspace.decline(review)
        val repeated = test(2, 41, "before").getValue("progress").jsonObject
        assertEquals(JsonPrimitive("review_stopped"), repeated["state"])
        assertFalse("proposal_if_obsolete" in repeated)
        val tests = dev.call("status", ref).body.getValue("tests").jsonObject
        val stillFailing = tests.getValue("failed_suites").jsonArray.single().jsonObject
        assertEquals(suite, stillFailing["suite_id"])
        assertFalse("suspected_obsolete" in stillFailing)

        // After restart the original failure is pinned and the repeated failure is only in recent.
        val restarted = session()
        restarted.call("check", """$ref,"rev":2""")
        restarted.call("test", """$ref,"rev":2,${group(42, "before").drop(1).dropLast(1)}""")
        val archived = restarted.call("status", ref).body.getValue("tests").jsonObject
        val failureAfterRestart = archived.getValue("failed_suites").jsonArray.single().jsonObject
        assertEquals(suite, failureAfterRestart["suite_id"])
        assertFalse("suspected_obsolete" in failureAfterRestart)
    }

    @Test fun pageEditGuidesIncrementalRetestAndReturnsOriginalToolRunInStatus() = runBlocking {
        val dev = session()
        val opened = dev.call("open", """"type":"mini_app","name":"Ledger","template":"mixed_miniapp"""").body
        val ref = """"draft":${opened.getValue("draft")}"""
        dev.call("check", """$ref,"rev":1""")
        val passed = dev.call("test", """$ref,"rev":1,${group(42).drop(1).dropLast(1)}""").body
        val write = dev.call("write", """$ref,"rev":1,"path":"web/app.js","content":"const color = 'blue';"""").body
        assertEquals(JsonPrimitive(2), write["rev"])
        val check = dev.call("check", """$ref,"rev":2""").body
        assertTrue("reused_suites" in check.getValue("hint").jsonPrimitive.content)
        val status = dev.call("status", ref).body
        val tests = status.getValue("tests").jsonObject
        val reused = tests.getValue("reused_suites").jsonObject
        assertEquals(passed.getValue("run_id"), reused[passed.getValue("suite_id").jsonPrimitive.content])
        assertEquals(JsonPrimitive(1), status.getValue("progress").jsonObject["reused_suite_count"])
        assertFalse("rerun_options" in tests)
        assertEquals(JsonPrimitive(false), tests["complete"])
        assertEquals(1, calls.get())
    }

    @Test fun newPassingSuiteCannotHideOriginalFailureOrReplaceItWithoutReview() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        val bad = dev.call("test", """$ref,"rev":1,${group(41).drop(1).dropLast(1)}""").body
        val good = dev.call("test", """$ref,"rev":1,${group(42).drop(1).dropLast(1)}""").body
        val progress = good.getValue("progress").jsonObject
        assertEquals(JsonPrimitive("missing_evidence"), progress["state"])
        val diagnosis = progress.getValue("first_failed_suite").jsonObject
        assertEquals(bad["suite_id"], diagnosis["suite_id"])
        assertEquals(bad["run_id"], diagnosis["run_id"])
        assertEquals(JsonPrimitive(1), diagnosis["case_number"])
        assertEquals(JsonPrimitive("my_tool"), diagnosis["tool_id"])
        assertEquals(JsonPrimitive("ASSERTION_FAILED"), diagnosis["code"])
        val status = dev.call("status", ref).body.getValue("tests").jsonObject
        assertEquals(diagnosis, status.getValue("failed_suites").jsonArray.single())
        assertEquals(JsonPrimitive(1), progress["missing_suite_count"])
        assertFalse("proposal_if_inapplicable" in progress || "marker" in diagnosis.toString())
        val details = dev.call("report", """$ref,"run_id":${diagnosis["run_id"]}""").body
        assertEquals(JsonPrimitive("FAIL"), details["result"])
        val fixed = dev.call("test", """$ref,"rev":1,"suite_id":${diagnosis["suite_id"]},${group(42).drop(1).dropLast(1)}""").body
        val after = fixed.getValue("progress").jsonObject
        assertFalse("first_failed_suite" in after)
        assertEquals(JsonPrimitive(1), after["replacements_for_user"])
        assertTrue(dev.workspace!!.reviews.value.isEmpty())
    }

    @Test fun rejectedInstallExplainsCurrentEvidenceWithoutApprovingOrResubmitting() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        val checked = dev.call("status", ref).body.getValue("check").jsonObject
        val fields = """$ref,"rev":1,"candidate_id":${checked.getValue("candidate_id")}"""
        suspend fun rejected(): JsonObject {
            val failure = dev.call("request_install", fields).body
            assertEquals(JsonPrimitive("error"), failure["status"])
            assertEquals(JsonPrimitive("TEST_REQUIRED"), failure["code"])
            assertTrue(dev.workspace!!.reviews.value.isEmpty())
            assertFalse("request_id" in failure)
            return failure.getValue("progress").jsonObject
        }
        val required = rejected()
        assertEquals(JsonPrimitive("testing"), required["state"])
        assertTrue(JsonPrimitive("tool:my_tool:normal") in required.getValue("required").jsonArray)
        assertFalse("proposal_if_inapplicable" in required)
        val tested = dev.call("test", """$ref,"rev":1,${group(42).drop(1).dropLast(1)}""").body
        val gaps = rejected()
        assertEquals(tested.getValue("progress"), gaps)
        val plan = gaps.getValue("proposal_if_inapplicable").jsonObject
        assertNull(DevOperationCatalog.validate(plan, true, true))
        val proposal = plan.getValue("args").jsonObject
        assertEquals(checked["candidate_id"], proposal["candidate_id"])
        // Only explicit resubmission creates a pending review. No approval or automatic retry.
        val accepted = dev.call("request_install", proposal.toString().drop(1).dropLast(1)).body
        assertEquals(JsonPrimitive("pending"), accepted["status"])
        val approval = dev.workspace!!.reviews.value.values.single()
        val waiting = dev.call("request_install", fields).body.getValue("progress").jsonObject
        assertEquals(JsonPrimitive("wait_for_user"), waiting["next"])
        assertFalse("proposal_if_inapplicable" in waiting)
        assertSame(approval, dev.workspace.reviews.value[approval.draft])
        dev.workspace.decline(approval)
        val declined = rejected()
        assertEquals(JsonPrimitive("ask_user_before_retry"), declined["next"])
        assertFalse("proposal_if_inapplicable" in declined)
        assertFalse("progress" in session(conversation = Uuid.random()).call("request_install", fields).body)
        assertEquals(1, calls.get())
    }

    @Test fun badToolInMixedTestMustNotStartThePage() = runBlocking {
        val dev = session()
        val opened = dev.call("open", """"type":"mini_app","name":"Ledger","template":"mixed_miniapp"""").body
        assertTrue("tools/my_tool.js" in opened.getValue("starter").jsonPrimitive.content)
        val ref = """"draft":${opened.getValue("draft")},"rev":1"""
        val checked = dev.call("check", ref).body
        assertTrue("add case cannot seed a summary case" in checked.getValue("hint").jsonPrimitive.content)
        assertEquals(checked.toString(), JsonPrimitive("PASS"), checked["level"])
        val steps = """"steps":[{"action":"assert","selector":"#value","equals":"ok"}]"""
        val valid = """$ref,$steps,${group(42).drop(1).dropLast(1)}"""
        val invalid = dev.call("test", valid.replace("my_tool", "private_marker")).body
        assertEquals("the invalid tool must be rejected before page setup", 0, pageCalls.get())
        assertEquals(JsonPrimitive("NOT_FOUND"), invalid["code"])
        assertEquals(JsonPrimitive("tool_id"), invalid["field"])
        assertEquals(JsonPrimitive(false), invalid["started"])
        assertFalse("private_marker" in invalid.toString())
        assertEquals(JsonPrimitive("PASS"), dev.call("test", valid).body["result"])
        assertEquals(1, pageCalls.get())
        assertEquals(1, calls.get())
    }

    @Test fun invalidStandaloneTargetsLeaveApprovalIntactAndIdentifyOnlyTheBadField() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        val fields = group(42).drop(1).dropLast(1)
        val passed = dev.call("test", """$ref,"rev":1,$fields""").body
        val proposal = passed.getValue("progress").jsonObject.getValue("proposal_if_inapplicable").jsonObject
        val pending = dev.call("request_install", proposal.getValue("args").toString().drop(1).dropLast(1)).body
        val prior = dev.workspace!!.reviews.value.values.single()
        assertEquals(JsonPrimitive(prior.id), pending["request_id"])
        val bad = mapOf(
            "tool_id" to fields.replace("my_tool", "private_marker"),
            "steps" to """"steps":[{"action":"assert","selector":"#value","equals":"ok"}]""",
            "suite_id" to """$fields,"suite_id":"${"x".repeat(43)}"""",
            "rerun_id" to """"rerun_id":"${Uuid.random()}"""",
        )
        for ((key, args) in bad) {
            val result = dev.call("test", """$ref,"rev":1,$args""").body
            assertEquals(JsonPrimitive("NOT_FOUND"), result["code"])
            assertSame(prior, dev.workspace.reviews.value[prior.draft])
            assertEquals(JsonPrimitive(key), result["field"])
            assertEquals(JsonPrimitive(false), result["started"])
            assertFalse("private_marker" in result.toString())
        }
        assertEquals(0, pageCalls.get())
        assertEquals(1, calls.get())
    }

    @Test fun batchRejectsNestedSensitiveOrOversizedPlans() = runBlocking {
        val dev = session()
        val ref = dev.setup()
        val part = group(42).dropLast(1)
        for (bad in listOf("[]", "[{}]", "[1]", """[{"suites":[${group(42)}]}]""",
            """[$part,"access":{}}]""", """[$part,"synthetic":{}}]""", """[$part,"rev":1}]""",
            List(7) { group(42) }.joinToString(",", "[", "]"))) {
            val result = dev.call("test", """$ref,"rev":1,"suites":$bad""")
            assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), result.body["code"])
        }
        val missing = group(42).replace("my_tool", "wrong_tool")
        val invalid = dev.call("test", """$ref,"rev":1,"suites":[${group(42)},$missing]""")
        assertEquals(JsonPrimitive(2), invalid.body["suite_number"])
        assertEquals(JsonPrimitive("tool_id"), invalid.body["suite_field"])
        assertEquals(JsonPrimitive(false), invalid.body["started"])
        assertEquals(JsonPrimitive("NOT_FOUND"), invalid.body["code"])
        val cases = List(8) { """{"input":{},"expect":{"equals":42}}""" }.joinToString(",")
        val tooMany = List(4) { """{"tool_id":"my_tool","cases":[$cases]}""" }.joinToString(",")
        val limited = dev.call("test", """$ref,"rev":1,"suites":[$tooMany]""")
        assertEquals(JsonPrimitive("QUOTA_EXCEEDED"), limited.body["code"])
        assertEquals(0, calls.get())
    }
}
