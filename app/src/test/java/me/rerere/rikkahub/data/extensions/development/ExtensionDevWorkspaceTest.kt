package me.rerere.rikkahub.data.extensions.development

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.activity.ActivityTracker
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.extensions.ExtensionPermissions
import me.rerere.rikkahub.data.extensions.WorkspaceService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.uuid.Uuid

class ExtensionDevWorkspaceTest {
    @get:Rule val temp = TemporaryFolder()
    private val main = Uuid.random()
    private val chat = Uuid.random()
    private var grant = DevGrant(main, true, 1)
    private val tracker = ActivityTracker("host")
    private val workspace by lazy { WorkspaceService(File(temp.root, "drafts"), File(temp.root, "local"), { null }) }

    private fun session(conversation: Uuid = chat) = checkNotNull(ExtensionDevTools.beginWithWorkspace(
        workspace, DevTurn(main, conversation, "host", DevRequest(DevOrigin.USER_CHAT, grant)), { grant },
    ) { DevEnvironment(main, main, false, false, true, true) })

    private suspend fun call(
        dev: ExtensionDevTools, id: String, op: String, fields: String,
    ): JsonObject {
        val raw = """{"op":"$op","args":{$fields}}"""
        val result = handleDevCall(dev, UIMessagePart.ToolCall(id, "ext_dev", raw), false, tracker)
        assertEquals(id, result.toolCallId)
        return result.content.jsonObject
    }

    @Test fun modelCannotControlOwnershipOrWriteOutsideTheBoundRevision() = runBlocking {
        val dev = session()
        assertTrue("write(" in dev.definition.description)
        assertFalse("install(" in dev.definition.description)
        val created = call(dev, "create", "open", """"name":"Book","type":"mini_app"""")
        val ref = """"draft":${created.getValue("draft")}"""
        assertEquals(JsonPrimitive(1), created["rev"])
        val other = session(Uuid.random())
        assertEquals(JsonPrimitive("DENIED"), call(other, "x", "status", ref)["code"])
        assertEquals(JsonPrimitive("TAKEOVER_REQUIRED"), call(other, "y", "open", ref)["code"])
        assertEquals(JsonPrimitive("DENIED"), call(other, "z", "read", """$ref,"path":"manifest.json"""")["code"])
        val fields = """$ref,"path":"README.md","content":"safe","rev":1"""
        val saved = call(dev, "save", "write", fields)
        assertEquals(JsonPrimitive(2), saved["rev"])
        assertEquals(saved, call(dev, "save", "write", fields))
        val stale = call(dev, "save2", "write", fields)
        assertEquals(JsonPrimitive("REV_CONFLICT"), stale["code"])
        assertEquals(JsonPrimitive(2), stale["current_rev"])
        assertEquals(JsonPrimitive(1), stale["expected_rev"])
        for (path in listOf("workspace.json", "../private.txt", "/absolute")) {
            val response = call(dev, path, "write", """$ref,"rev":2,"path":"$path","content":"don't echo"""")
            assertEquals(JsonPrimitive("INVALID_PATH"), response["code"])
            assertFalse(response.toString().contains("don't echo"))
        }
        grant = grant.copy(epoch = 3)
        assertEquals(JsonPrimitive("DENIED"), call(dev, "late", "write", fields)["code"])
        val read = call(session(), "current", "read", """$ref,"path":"README.md"""")
        assertEquals(JsonPrimitive("safe"), read["content"])
    }

    @Test fun invalidManifestReportsSubmittedFieldWithoutReplacingTheDraft() = runBlocking {
        val dev = session()
        val open = call(dev, "create", "open", """"type":"mini_app","name":"Book"""")
        val file = """"draft":${open.getValue("draft")},"path":"manifest.json""""
        val initial = call(dev, "read", "read", file)
        val original = open.getValue("manifest").jsonObject
        val privateValue = JsonPrimitive("private-marker")
        suspend fun rejected(id: String, content: String, field: String, expected: String) {
            val result = call(dev, id, "write", """$file,"rev":1,"content":${JsonPrimitive(content)}""")
            assertEquals(id, JsonPrimitive("INVALID_MANIFEST"), result["code"])
            assertEquals(id, JsonPrimitive(field), result["field"])
            assertTrue(id, expected in result.getValue("expected").jsonPrimitive.content)
            assertFalse("private-marker" in result.toString())
            assertFalse(open.getValue("app_id").jsonPrimitive.content in result.toString())
        }
        fun replace(key: String, json: String) = JsonObject(original + (key to Json.parseToJsonElement(json))).toString()
        rejected("syntax", """{"private-marker":""", "manifest.json", "JSON object")
        rejected("root", """["private-marker"]""", "manifest.json", "JSON object")
        rejected("identity", replace("app_id", privateValue.toString()), "app_id", "unchanged")
        rejected("type", replace("extension_type", privateValue.toString()), "extension_type", "unchanged")
        rejected("storage", replace("storage", """{"collections":[{},{"name":{"private-marker":0}}]}"""),
            "storage.collections[1].name", "string")
        rejected("permissions", replace("permissions", privateValue.toString()), "permissions", "array")
        rejected("tool", replace("tools", """[{"tool_id":"private-marker","permissions":[false]}]"""),
            "tools[0].permissions[0]", "string")
        rejected("version", replace("manifest_version", privateValue.toString()), "manifest_version", "integer")
        rejected("development", replace("development", """{"allow_modification":"private-marker"}"""),
            "development.allow_modification", "boolean")
        val patch = call(dev, "badpatch", "patch",
            """$file,"rev":1,"old":"\"web/index.html\"","new":"{\"private-marker\":0}"""")
        assertEquals(JsonPrimitive("frontend.entry"), patch["field"])
        assertEquals(JsonPrimitive("INVALID_MANIFEST"), patch["code"])
        assertFalse("private-marker" in patch.toString())
        assertEquals(initial, call(dev, "after", "read", file))
        val corrected = replace("name", """"Corrected"""")
        val saved = call(dev, "fix", "write", """$file,"rev":1,"content":${JsonPrimitive(corrected)}""")
        assertEquals(JsonPrimitive(2), saved["rev"])
        assertFalse("issues" in saved)
    }

    @Test fun savedPermissionsAreDiagnosedByScopeWithoutBlockingUnfinishedDrafts() = runBlocking {
        val dev = session()
        val open = call(dev, "create", "open", """"type":"mini_app","name":"Book"""")
        val file = """"draft":${open.getValue("draft")},"path":"manifest.json""""
        val content = JsonObject(open.getValue("manifest").jsonObject + mapOf(
            "permissions" to Json.parseToJsonElement("""["storage.read","private-marker"]"""),
            "tools" to Json.parseToJsonElement(
                """[{"tool_id":"private-marker","entry":"tools/later.js","permissions":["private-marker"]}]"""),
        ))
        val result = call(dev, "write", "write", """$file,"rev":1,"content":${JsonPrimitive(content.toString())}""")
        assertEquals(JsonPrimitive("ok"), result["status"])
        assertEquals(JsonPrimitive(2), result["rev"])
        assertFalse("private-marker" in result.toString())
        val issues = result.getValue("issues").jsonArray.map { it.jsonObject }
        assertEquals(listOf("permissions[1]", "tools[0].permissions[0]"),
            issues.map { it.getValue("field").jsonPrimitive.content })
        for (issue in issues) {
            assertEquals(setOf("field", "expected"), issue.keys)
            assertTrue(ExtensionPermissions.KNOWN_PERMISSIONS.all {
                it in issue.getValue("expected").jsonPrimitive.content
            })
        }
        assertEquals(JsonPrimitive(content.toString()), call(dev, "after", "read", file)["content"])
        assertFalse("truncated" in result)
        val old = JsonPrimitive(content.getValue("permissions").toString())
        val replacement = JsonPrimitive(JsonArray(List(6) { JsonPrimitive("private-marker") }).toString())
        val patched = call(dev, "many", "patch", """$file,"rev":2,"old":$old,"new":$replacement""")
        assertEquals(JsonPrimitive(3), patched["rev"])
        assertEquals(5, patched.getValue("issues").jsonArray.size)
        assertEquals(JsonPrimitive(true), patched["truncated"])
        assertFalse("private-marker" in patched.toString())
    }

    @Test fun escapedNewlinesAreWrittenVerbatimAndRangesCountInclusiveLines() = runBlocking {
        val dev = session()
        val open = call(dev, "create", "open", """"type":"mini_app","name":"Book"""")
        val file = """"draft":${open.getValue("draft")},"path":"web/app.js""""
        val source = "first\nsecond\nthird\nfourth"
        val bad = call(dev, "literal", "write", """$file,"rev":1,"content":"$source"""")
        assertEquals(JsonPrimitive("INVALID_JSON_OBJECT"), bad["reason"])
        val ok = call(dev, "escaped", "write", """$file,"rev":1,"content":${JsonPrimitive(source)}""")
        assertEquals(JsonPrimitive(2), ok["rev"])
        val read = call(dev, "range", "read", """$file,"range":{"start":2,"end":3}""")
        assertEquals(JsonPrimitive("second\nthird\n"), read["content"])
    }

    @Test fun protocolOnlyDescribesImplementedOperationsAndRejectsAmbiguousFields() = runBlocking {
        val dev = session()
        val help = call(dev, "help", "help", """"topics":["open","read","write","status"]""")
        assertEquals(4, help.getValue("topics").jsonArray.size)
        assertEquals(JsonPrimitive("UNKNOWN_OP"), call(dev, "test", "test", "")["code"])
        for (fields in listOf(
            """"draft":"someone","name":"x","type":"mini_app"""",
            """"type":"mini_app","name":"x","owner":"someone"""",
            """"draft":"someone","confirmed":true""",
            """"type":"mini_app","name":"x","template":"empty_tool"""",
        )) assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), call(dev, "x", "open", fields)["code"])
        val args = """"draft":"d","path":"a","content":"b""""
        for (value in listOf("0", "-1", "1.5", "\"1\"", "null", "true")) {
            val response = call(dev, "y", "write", "$args,\"rev\":$value")
            assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), response["code"])
        }
        assertTrue(workspace.list().isEmpty())
        assertEquals(listOf("help"), tracker.events.value.map { it.param })
    }

    @Test fun rejectedFieldNamesItsExpectedFormAndKeepsTheSentArguments() = runBlocking {
        val dev = session()
        assertTrue(dev.definition.description.contains("\"rev\":1"))
        for (value in listOf("\"PRIVATE\"", "0", "null", "1.5")) {
            val raw = """{"op":"check","args":{"draft":"d1","rev":$value}}"""
            val result = handleDevCall(dev, UIMessagePart.ToolCall("c", "ext_dev", raw), false, tracker)
            val response = result.content.jsonObject
            assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), response["code"])
            assertEquals(JsonPrimitive("rev"), response["field"])
            assertEquals(JsonPrimitive("integer >= 1 as an unquoted JSON number"), response["reason"])
            assertFalse(response.toString().contains("PRIVATE"))
            assertEquals(Json.parseToJsonElement(raw), result.arguments)
        }
        val typed = call(dev, "p", "read", """"draft":"d1","path":1""")
        assertEquals(JsonPrimitive("path"), typed["field"])
        assertEquals(JsonPrimitive("a JSON string"), typed["reason"])
        assertNull(call(dev, "r", "read", """"draft":"d1","path":"a","range":{"start":2,"end":1}""")["reason"])
        assertTrue(tracker.events.value.isEmpty())
    }

    @Test fun helpExamplesValidateAndSdkTopicsStayOutOfTheBaseDeclaration() = runBlocking {
        val dev = session()
        assertFalse("storage.list" in dev.definition.description)
        val topics = listOf("open", "list", "search", "read", "write", "patch", "copy", "move",
            "asset", "delete", "check", "status")
        for (topic in topics) {
            val result = call(dev, topic, "help", """"topic":"$topic"""")
            val info = result.getValue("topics").jsonArray.single().jsonObject
            val example = info.getValue("example").jsonObject
            val schema = info.getValue("args_schema").jsonObject
            if (topic == "open") assertEquals(3, schema.getValue("oneOf").jsonArray.size)
            else if (topic == "status") assertEquals(2, schema.getValue("oneOf").jsonArray.size)
            else assertEquals(JsonPrimitive(false), schema["additionalProperties"])
            assertNull(topic, DevOperationCatalog.validate(example, true))
        }
        val response = call(dev, "sdk", "help", """"topics":["mini_app.sdk","tool.sdk","manifest","assets","storage","network"]""")
        val entries = response.getValue("topics").jsonArray
        assertEquals(6, entries.size)
        assertTrue("window.Evolia" in entries[0].toString())
        assertTrue("only when the app calls navigation.close()" in entries[0].toString())
        assertTrue("DOM modal" in entries[0].toString())
        assertTrue("synchronous lowercase evolia" in entries[1].toString())
        assertTrue(workspace.list().isEmpty())
    }

    @Test fun mixedExampleIsExecutableOnlyWithRuntimeSupport() {
        val example = Json.parseToJsonElement(DevSdkHelp.topics.getValue("mixed").example).jsonObject
        assertNull(DevOperationCatalog.validate(example, true, true))
        val help = Json.parseToJsonElement("""{"op":"help","args":{"topic":"mixed"}}""").jsonObject
        assertNull(DevOperationCatalog.validate(help, true, true))
        assertNotNull(DevOperationCatalog.validate(help, true, false))
    }

    @Test fun testHelpEnumeratesExactlyTheAcceptedErrorCodes() {
        val help = DevOperationCatalog.help(buildJsonObject { put("topic", "test") }, true, true)
        val schema = help.getValue("topics").jsonArray.single().jsonObject.getValue("args_schema").toString()
        val definitions = Json.parseToJsonElement(schema).jsonObject.getValue("\$defs").jsonObject
        assertEquals(setOf("steps", "cases"), definitions.keys)
        assertEquals(1, schema.split("\"const\":\"dialog\"").size - 1)
        assertTrue("#/\$defs/steps" in schema && "#/\$defs/cases" in schema)
        val codes = me.rerere.rikkahub.data.extensions.runtime.DraftToolTests.errorCodes
        assertTrue(schema.contains(""""code":{"type":"string","enum":${JsonArray(codes.map(::JsonPrimitive))}"""))
        fun invalid(code: String) = DevOperationCatalog.validate(Json.parseToJsonElement(
            """{"op":"test","args":{"draft":"d1","rev":1,"tool_id":"total","cases":[{"input":{},"expect":{"code":"$code"}}]}}"""
        ).jsonObject, true, true)
        for (code in codes) assertNull(invalid(code))
        assertNotNull(invalid("INVALID_INPUT"))
    }

    @Test fun recoveryHintsUseValidExamplesWithoutReflectingUnknownInputs() = runBlocking {
        val dev = session()
        val declared = dev.definition.description
        assertTrue("mini_app" in declared && "tool=standalone" in declared && "discover" in declared)
        assertTrue("\"topic\":\"help\"" in declared)
        val unknown = call(dev, "invalid", "help", """"topics":["open","private-value"]""")
        assertEquals(JsonPrimitive(1), unknown["index"])
        assertTrue(JsonPrimitive("storage") in unknown.getValue("supported").jsonArray)
        assertFalse(JsonPrimitive("test") in unknown.getValue("supported").jsonArray)
        assertFalse("private-value" in unknown.toString())
        val range = call(dev, "range", "read", """"draft":"d","path":"a","range":[0,5]""")
        assertEquals("range", range.getValue("field").jsonPrimitive.content)
        assertEquals(JsonPrimitive("EXPECTED_LINE_RANGE"), range["reason"])
        val wrongType = call(dev, "range-type", "read", """"draft":"d","path":"a","range":{"start":"1"}""")
        assertEquals(JsonPrimitive("integer >= 1 as an unquoted JSON number"), wrongType["reason"])
        assertEquals(range["expected"], wrongType["expected"])
        val example = range.getValue("example").jsonObject
        assertEquals(JsonPrimitive(1), example.getValue("args").jsonObject.getValue("range").jsonObject["start"])
        for (result in listOf(unknown, range)) assertNull(DevOperationCatalog.validate(result.getValue("example").jsonObject, true))
        val status = call(dev, "route", "status", """"app_id":"sample"""")
        assertTrue("open(app_id)" in status.getValue("hint").jsonPrimitive.content)
        assertTrue(tracker.events.value.isEmpty())
        val brief = call(dev, "brief", "help", """"topic":"read","brief":true""")
        assertFalse("args_schema" in brief.toString())
        assertTrue("range" in brief.toString())
        assertTrue(workspace.list().isEmpty())
    }

    @Test fun readNamesExcessProtocolFieldsWithoutReflectingArbitraryKeysOrValues() = runBlocking {
        val dev = session()
        val fields = """"draft":"d","path":"manifest.json""""
        val bad = call(dev, "bad", "read", """$fields,"rev":"private-value"""")
        assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), bad["code"])
        assertEquals(JsonPrimitive("rev"), bad["field"])
        assertEquals(JsonPrimitive("UNEXPECTED_FIELD"), bad["reason"])
        assertFalse("private-value" in bad.toString())
        assertNull(DevOperationCatalog.validate(bad.getValue("example").jsonObject, true))
        val unknown = call(dev, "unknown", "read", """$fields,"private-key":"private-value"""")
        assertEquals(JsonPrimitive("args"), unknown["field"])
        assertFalse("private-" in unknown.toString())
        assertTrue(tracker.events.value.isEmpty())
    }

    @Test fun rejectsInvalidRangesSourcesAndApprovalFieldsBeforeExecution() = runBlocking {
        val dev = session()
        val read = """"draft":"x","path":"a","range":"""
        val write = """"draft":"x","path":"a","rev":1"""
        for ((op, args) in listOf(
            "read" to read + """{"start":0}""",
            "read" to read + """{"start":3,"end":2}""",
            "read" to read + """{"start":1,"count":20}""",
            "read" to read + """{"start":"1"}""",
            "move" to """$write,"to":"y","overwrite":true""",
            "delete" to """$write,"confirmed":true""",
            "asset" to """$write,"source_ref":"content://something"""",
            "patch" to """$write,"old":"","new":"new"""",
            "check" to """"draft":"d1","rev":1,"approved":true""",
            "open" to """"app_id":"example","draft":"y"""",
            "search" to """"draft":"x","query":" """",
        )) assertEquals(op, JsonPrimitive("INVALID_ARGUMENTS"), call(dev, op, op, args)["code"])
        assertTrue(tracker.events.value.isEmpty())
    }

    @Test fun newPageSupportsByteBoundedIdempotentAppendWithoutOverwritingConcurrentChanges() = runBlocking {
        val dev = session()
        val opened = call(dev, "open", "open", """"type":"mini_app","name":"Split"""")
        val id = opened.getValue("draft").jsonPrimitive.content
        val ref = """"draft":"$id""""
        val files = opened.getValue("files").jsonArray
        assertFalse(JsonPrimitive("tools/my_tool.js") in files)
        assertFalse("tools" in opened.getValue("manifest").jsonObject)
        assertTrue(listOf("web/style.css", "web/app.js", "web/index.html").all { JsonPrimitive(it) in files })
        assertEquals(opened["app_id"], opened.getValue("manifest").jsonObject["app_id"])
        val patch = """$ref,"rev":1,"path":"web/app.js""""
        val missing = call(dev, "missing", "patch", """$patch,"old":"never-here","new":"x"""")
        assertEquals(JsonPrimitive("NO_MATCH"), missing["reason"])
        assertFalse("never-here" in missing.toString())
        val ambiguous = call(dev, "ambiguous", "patch", """$patch,"old":"document","new":"y"""")
        assertEquals(JsonPrimitive("MULTIPLE_MATCHES"), ambiguous["reason"])
        val first = "x".repeat(8192)
        val start = """$ref,"rev":1,"path":"web/app.js","content":"$first""""
        assertEquals(JsonPrimitive(2), call(dev, "begin", "write", start)["rev"])
        fun fragment(text: String, rev: Int = 2) =
            """$ref,"rev":$rev,"path":"web/app.js","content":"$text","append":true"""
        assertEquals(JsonPrimitive("QUOTA_EXCEEDED"), call(dev, "big", "write", fragment("大".repeat(2731)))["code"])
        val added = call(dev, "add", "write", fragment("结束"))
        assertEquals(JsonPrimitive(3), added["rev"])
        assertEquals(JsonPrimitive(8198), added.getValue("file").jsonObject["bytes"])
        assertEquals(added, call(dev, "add", "write", fragment("结束")))
        assertEquals(JsonPrimitive("INVOCATION_CONFLICT"), call(dev, "add", "write", fragment("mutated"))["code"])
        assertEquals(JsonPrimitive("REV_CONFLICT"), call(dev, "old", "write", fragment("ignored"))["code"])
        assertEquals(first + "结束", File(temp.root, "drafts/$id/web/app.js").readText())
        for (invalid in listOf(fragment("", 3), fragment("x", 3).replace("web/app.js", "manifest.json"),
            fragment("x", 3).replace("true", "1"))) {
            assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), call(dev, "bad", "write", invalid)["code"])
        }
        assertEquals(JsonPrimitive("NOT_FOUND"),
            call(dev, "absent", "write", fragment("x", 3).replace("web/app.js", "missing.js"))["code"])
    }

    @Test fun fileOpsThroughDispatcherReturnPairedResultsAndNeverInlineBinary() = runBlocking {
        val dev = session()
        val draft = call(dev, "o", "open", """"type":"mini_app","name":"test","template":"mixed_miniapp"""")
        val id = draft.getValue("draft").jsonPrimitive.content
        val ref = """"draft":"$id""""
        val target = workspace.assetTarget(id, main.toString(), 1)
        val bytes = byteArrayOf(0, -1, 7)
        val source = workspace.offerAsset(target, grant.epoch, { grant.epoch }) { bytes.inputStream() }
        val status = call(dev, "s", "status", ref)
        assertEquals(JsonPrimitive(source), status.getValue("assets").jsonArray.single().jsonObject["source_ref"])
        val asset = call(dev, "a", "asset", """$ref,"rev":1,"path":"a.png","source_ref":"$source"""")
        assertEquals(JsonPrimitive("NOT_TEXT"),
            call(dev, "append-png", "write", """$ref,"rev":2,"path":"a.png","content":"x","append":true""")["code"])
        assertEquals(JsonPrimitive(2), asset["rev"])
        val read = call(dev, "r", "read", """$ref,"path":"a.png"""")
        assertEquals(JsonPrimitive(true), read["binary"])
        assertNull(read["content"])
        assertEquals(JsonPrimitive(3), call(dev, "c", "copy", """$ref,"rev":2,"path":"a.png","to":"b.png"""")["rev"])
        assertEquals(JsonPrimitive(4), call(dev, "m", "move", """$ref,"rev":3,"path":"b.png","to":"c.png"""")["rev"])
        val pending = call(dev, "d", "delete", """$ref,"rev":4,"path":"c.png"""")
        assertEquals(JsonPrimitive("pending"), pending["status"])
        assertEquals(JsonPrimitive(workspace.decisions.value.getValue(id).id), pending["request_id"])
        val result = call(dev, "check", "check", """$ref,"rev":4""")
        assertEquals(JsonPrimitive("NOT_RUN"), result["level"])
        assertEquals(2, result.getValue("required_tests").jsonArray.size)
        assertTrue(call(dev, "ls", "list", ref).getValue("files").jsonArray.size >= 6)
        val matches = call(dev, "find", "search", """$ref,"query":"my_tool"""")
        assertTrue(matches.getValue("matches").jsonArray.isNotEmpty())
    }
}
