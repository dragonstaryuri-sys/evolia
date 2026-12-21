package me.rerere.rikkahub.data.extensions.development

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.UnknownHostException
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import me.rerere.ai.activity.ActivityTracker
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.*
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.ai.GenerationChunk
import me.rerere.rikkahub.data.ai.GenerationHandler
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.extensions.runtime.IsolatedDraftEngine
import me.rerere.rikkahub.data.extensions.WorkspaceService
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Only run on a fresh fixture AVD. GenerationHandler uses the application's context repositories. */
class ExtensionDevGenerationTest {
    private enum class Api { CHAT, RESPONSES, CLAUDE, GOOGLE }
    private enum class Scenario { ALLOWED, SECOND_REVOKED, RETRY, TEMPORARY, OTHER, MALFORMED, SHADOW, CUSTOM, DRAFT, CANDIDATE }

    @Before fun dedicatedDevice() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("phase1Fixture") == "true")
        val access = GlobalContext.get().get<SettingsStore>().extensionDevAccess
        assertTrue(access.runtimeReady)
        assertFalse(access.grant.value.enabled)
    }

    @Test fun dedicatedDebugBuildRequiresExplicitLocalOptIn() = runBlocking(Dispatchers.IO) {
        val store = GlobalContext.get().get<SettingsStore>()
        val access = store.extensionDevAccess
        val before = withTimeout(5000) { access.grant.first { it.mainId != null && it.epoch > 0 } }
        val main = checkNotNull(before.mainId)
        assertFalse(before.enabled)
        try {
            access.setEnabled(main, before.epoch, true)
            val active = access.grant.value
            assertTrue(active.enabled)
            access.setEnabled(main, active.epoch, false)
            assertFalse(access.grant.value.enabled)
            access.setEnabled(main, active.epoch, true)
            assertFalse(access.grant.value.enabled)
        } finally { access.setEnabled(main, access.grant.value.epoch, false) }
    }

    @Test fun allProviderFormatsPreserveHistory() = runBlocking(Dispatchers.IO) {
        for (api in Api.entries) replay(api, Scenario.ALLOWED)
    }

    @Test fun lateCallsCannotRegainAuthority() = runBlocking(Dispatchers.IO) {
        replay(Api.CHAT, Scenario.SECOND_REVOKED)
        replay(Api.CHAT, Scenario.SECOND_REVOKED, stream = true)
    }

    @Test fun retryUsesCurrentAuthorization() = runBlocking(Dispatchers.IO) {
        replay(Api.CHAT, Scenario.RETRY)
        replay(Api.CHAT, Scenario.RETRY, stream = true)
    }

    @Test fun temporaryAndOtherAssistantsRejectUnsolicitedCalls() = runBlocking(Dispatchers.IO) {
        replay(Api.CHAT, Scenario.TEMPORARY)
        replay(Api.CHAT, Scenario.OTHER)
    }

    @Test fun noRepairForMalformedInput() = runBlocking(Dispatchers.IO) {
        replay(Api.CHAT, Scenario.MALFORMED)
    }

    @Test fun customToolListRetainsAuthorizedHostDeclarationInAllAdapters() = runBlocking(Dispatchers.IO) {
        for (api in Api.entries) replay(api, Scenario.CUSTOM)
    }

    @Test fun customBodyCannotRestoreTheReservedEntry() = runBlocking(Dispatchers.IO) {
        for (api in Api.entries) replay(api, Scenario.SHADOW)
    }

    @Test fun realLoopEditsOnlyTheSyntheticWorkspace() = isolatedReplay(Scenario.DRAFT)

    @Test fun mixedDraftFailsThenPassesStaticChecksInAllAdapters() = isolatedReplay(Scenario.CANDIDATE)

    private fun isolatedReplay(scenario: Scenario) = runBlocking(Dispatchers.IO) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (api in Api.entries) {
            val name = "fixture-${Uuid.random()}"
            val root = File(context.filesDir, name)
            val local = File(context.noBackupFilesDir, name)
            check(!root.exists() && !local.exists())
            try {
                replay(api, scenario, workspace = WorkspaceService(root, local, installed = { null },
                    engine = IsolatedDraftEngine(context)))
            } finally {
                root.deleteRecursively()
                local.deleteRecursively()
            }
        }
    }

    private val help = """{"op":"help","args":{"topic":"protocol"}}"""
    private val baseTools = listOf("sandbox_command", "call_mcp_tool", "call_extension_tool").map { name ->
        Tool(name, "fixture-$name", parameters = { InputSchema.Obj(JsonObject(emptyMap())) },
            execute = { error("Unexpected fixture call") })
    }

    private suspend fun replay(api: Api, scenario: Scenario, stream: Boolean = false, workspace: WorkspaceService? = null) {
        val overrides = if (scenario == Scenario.SHADOW || scenario == Scenario.CUSTOM) {
            val declarations = when (api) {
                Api.CHAT -> """[{"type":"function","function":{"name":"ext_dev"}}]"""
                Api.GOOGLE -> """[{"functionDeclarations":[{"name":"ext_dev"}]}]"""
                else -> """[{"name":"ext_dev"}]"""
            }
            val raw = if (scenario == Scenario.CUSTOM) declarations.replace("ext_dev", "other") else declarations
            listOf(CustomBody("tools", Json.parseToJsonElement(raw)))
        } else emptyList()
        val model = Model(modelId = "fixture", abilities = listOf(ModelAbility.TOOL), customBodies = overrides)
        val models = listOf(model)
        val url = "https://fixture.invalid/v1"
        val provider = when (api) {
            Api.CHAT, Api.RESPONSES -> ProviderSetting.OpenAI(
                apiKey = "test-only", baseUrl = url, models = models, useResponseApi = api == Api.RESPONSES
            )
            Api.CLAUDE -> ProviderSetting.Claude(apiKey = "test-only", baseUrl = url, models = models)
            Api.GOOGLE -> ProviderSetting.Google(apiKey = "test-only", baseUrl = url, models = models)
        }
        val assistant = Assistant(
            isMain = scenario != Scenario.OTHER, streamOutput = stream,
            enableMemory = false, enableMasterMemory = false, enableScheduleAccess = false,
            enableRecentChatsReference = false, useRagMemoryRetrieval = false, localTools = emptyList(),
        )
        val temporary = scenario == Scenario.TEMPORARY
        val main = if (assistant.isMain) assistant.id else Uuid.random()
        val grant = kotlinx.coroutines.flow.MutableStateFlow(DevGrant(main, scenario != Scenario.SHADOW, 1))
        val turn = DevTurn(assistant.id, Uuid.random(), "turn", DevRequest(DevOrigin.USER_CHAT, grant.value))
        val environment = { DevEnvironment(main, assistant.id, temporary, false, true, true) }
        val dev = if (workspace == null) ExtensionDevTools.begin(turn, { grant.value }, environment)
            else ExtensionDevTools.beginWithWorkspace(workspace, turn, { grant.value }, environment)
        val requests = mutableListOf<JsonObject>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = Buffer()
            checkNotNull(chain.request().body).writeTo(buffer)
            requests += Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            val n = requests.size
            if (scenario == Scenario.RETRY && n == 1) {
                grant.value = grant.value.copy(enabled = false, epoch = 2)
                throw UnknownHostException("fixture")
            }
            val invoke = scenario != Scenario.RETRY &&
                (n == 1 || scenario == Scenario.SECOND_REVOKED && n == 2 || scenario == Scenario.DRAFT && n <= 6 ||
                    scenario == Scenario.CANDIDATE && n <= 8)
            if (scenario == Scenario.SECOND_REVOKED && n == 2) {
                grant.value = grant.value.copy(enabled = false, epoch = 2)
                grant.value = grant.value.copy(enabled = true, epoch = 3)
            }
            val raw = when (scenario) {
                Scenario.MALFORMED -> help.dropLast(1)
                Scenario.DRAFT, Scenario.CANDIDATE -> {
                    val payload = requests.last().toString().replace("\\\"", "\"")
                    val id = if (n == 1) "" else {
                        checkNotNull(Regex(""""draft"\s*:\s*"([a-zA-Z0-9_-]+)"""").find(payload)).groupValues[1]
                    }
                    if (scenario == Scenario.CANDIDATE) when (n) {
                        1 -> """{"op":"open","args":{"type":"mini_app","name":"记账","template":"mixed_miniapp"}}"""
                        2 -> """{"op":"patch","args":{"draft":"$id","rev":1,"path":"tools/my_tool.js","old":"function run(args)","new":"function run("}}"""
                        3 -> """{"op":"check","args":{"draft":"$id","rev":2}}"""
                        4 -> """{"op":"write","args":{"draft":"$id","rev":2,"path":"tools/my_tool.js","content":"({total:0})"}}"""
                        5 -> """{"op":"check","args":{"draft":"$id","rev":3}}"""
                        6 -> """{"op":"test","args":{"draft":"$id","rev":3,"tool_id":"my_tool","cases":[{"input":{},"expect":{"path":"total","equals":0}}]}}"""
                        7 -> {
                            val run = checkNotNull(Regex(""""run_id"\s*:\s*"([a-z0-9-]+)"""").find(payload)).groupValues[1]
                            """{"op":"report","args":{"draft":"$id","run_id":"$run"}}"""
                        }
                        else -> """{"op":"status","args":{"draft":"$id"}}"""
                    } else when (n) {
                        1 -> """{"op":"open","args":{"type":"mini_app","name":"记账"}}"""
                        2 -> """{"op":"read","args":{"draft":"$id","path":"manifest.json"}}"""
                        3, 4 -> {
                            val appId = checkNotNull(Regex(""""app_id"\s*:\s*"([a-zA-Z0-9_.-]+)"""").find(payload)).groupValues[1]
                            val permission = if (n == 3) """{"private-marker":1}""" else """"storage.read""""
                            val manifest = """{"manifest_version":1,"app_id":"$appId","extension_type":"mini_app","version":"1.0.0","name":"记账","frontend":{"entry":"web/index.html"},"permissions":[$permission]}"""
                            """{"op":"write","args":{"draft":"$id","path":"manifest.json","rev":1,"content":${JsonPrimitive(manifest)}}}"""
                        }
                        5 -> """{"op":"write","args":{"draft":"$id","path":"README.md","rev":2,"content":"记账 test"}}"""
                        else -> """{"op":"status","args":{"draft":"$id"}}"""
                    }
                }
                else -> help
            }
            val body = reply(api, n, invoke, raw, stream)
            val mime = if (stream) "text/event-stream" else "application/json"
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody(mime.toMediaType())).build()
        }.build()
        val handler = with(GlobalContext.get()) {
            GenerationHandler(
                context = get(), providerManager = ProviderManager(client), json = get(),
                memoryRepo = get(), conversationRepo = get(), extendedStateRepo = get(),
                milestoneRepo = get(), aiLoggingManager = get(), embeddingService = get(),
                chatSegmentDAO = get(), diaryRepo = get(), appScope = get(), scheduleRepo = get(),
                plannerFacade = get(),
            )
        }
        val tracker = ActivityTracker(turn.turnId)
        val result = withTimeout(if (scenario == Scenario.CANDIDATE) 60_000L else 20_000L) {
            handler.generateText(
                settings = Settings(providers = listOf(provider), assistants = listOf(assistant), chatModelId = model.id),
                model = model, assistant = assistant, conversationId = turn.conversationId,
                messages = listOf(UIMessage.user("fixture")), tools = baseTools, devTools = dev,
                isTemporarySession = { temporary },
                maxSteps = when (scenario) {
                    Scenario.CANDIDATE -> 11
                    Scenario.DRAFT -> 8
                    else -> 6
                }, activity = tracker,
            ).last() as GenerationChunk.Messages
        }

        val visible = when (scenario) {
            Scenario.CANDIDATE -> List(9) { true }
            Scenario.DRAFT -> List(7) { true }
            Scenario.SECOND_REVOKED -> listOf(true, true, false)
            Scenario.RETRY -> listOf(true, false)
            Scenario.TEMPORARY, Scenario.OTHER, Scenario.SHADOW -> listOf(false, false)
            else -> listOf(true, true)
        }
        assertEquals("$api $scenario count", visible.size, requests.size)
        var firstDefinition: JsonObject? = null
        requests.forEachIndexed { i, request ->
            val tools = request.getValue("tools").jsonArray
            val entries = when (api) {
                Api.GOOGLE -> tools.single().jsonObject.getValue("functionDeclarations").jsonArray
                Api.CHAT -> tools.map { it.jsonObject.getValue("function") }
                else -> tools
            }
            val names = entries.map { it.jsonObject.getValue("name").jsonPrimitive.content }
            val configured = if (scenario == Scenario.CUSTOM) listOf("other") else baseTools.map { it.name }
            assertEquals("$api $scenario request $i", configured +
                if (visible[i]) listOf("ext_dev") else emptyList(), names)
            if (visible[i]) {
                val definition = entries.last().jsonObject
                if (scenario == Scenario.CANDIDATE) {
                    if (firstDefinition == null) firstDefinition = definition else assertEquals(firstDefinition, definition)
                    assertFalse(definition.toString().contains("args_schema"))
                    assertFalse(definition.toString().contains("storage.list"))
                    if (i == 0 && InstrumentationRegistry.getArguments().getString("measureDeclaration") == "true") {
                        // Only the static declaration, never the request body, settings or credentials.
                        val wire = if (api == Api.CHAT) tools.last() else definition
                        InstrumentationRegistry.getInstrumentation().sendStatus(2, android.os.Bundle().apply {
                            putString("extDevDeclaration", "$api $wire")
                        })
                    }
                }
                assertEquals(checkNotNull(dev).definition.description,
                    definition.getValue("description").jsonPrimitive.content)
            }
        }
        val calls = result.messages.flatMap { it.getToolCalls() }
        val answers = result.messages.flatMap { it.getToolResults() }
        assertEquals(calls.map { it.toolCallId }, answers.map { it.toolCallId })
        assertTrue("$api missing host call ID", calls.all { it.toolCallId.isNotBlank() })
        if (api == Api.GOOGLE) calls.forEach { assertFalse(requests.last().toString().contains(it.toolCallId)) }
        val codes = answers.map { (it.content.jsonObject["code"] ?: it.content.jsonObject.getValue("status")).jsonPrimitive.content }
        if (scenario == Scenario.CANDIDATE) {
            val failed = answers[2].content.jsonObject
            val repaired = answers[4].content.jsonObject
            assertEquals("FAIL", failed.getValue("level").jsonPrimitive.content)
            assertTrue(failed.toString().contains("JS_SYNTAX"))
            assertEquals("PASS", repaired.getValue("level").jsonPrimitive.content)
            assertEquals(2, repaired.getValue("required_tests").jsonArray.size)
            assertTrue(failed["candidate_id"] != repaired["candidate_id"])
            val run = answers[5].content.jsonObject
            val evidence = answers[6].content.jsonObject
            assertEquals("PASS", run.getValue("result").jsonPrimitive.content)
            assertEquals(run["run_id"], evidence["run_id"])
            assertEquals(repaired["candidate_id"], evidence["candidate_id"])
            assertEquals(JsonPrimitive(true), evidence.getValue("cases").jsonArray.single().jsonObject["executed"])
            assertEquals(repaired["candidate_id"], answers[7].content.jsonObject.getValue("check").jsonObject["candidate_id"])
            assertEquals(listOf("open", "patch", "check", "write", "check", "test", "report", "status"),
                tracker.events.value.filter { it.toolName == "ext_dev" }.map { it.param })
        } else if (workspace != null) {
            val id = answers.first().content.jsonObject.getValue("draft").jsonPrimitive.content
            val failure = answers[2].content.jsonObject
            assertEquals(JsonPrimitive("permissions[0]"), failure["field"])
            assertEquals(JsonPrimitive("a string"), failure["expected"])
            assertFalse("private-marker" in failure.toString())
            val retry = requests[3].toString()
            assertTrue("$api missing manifest diagnostic", "INVALID_MANIFEST" in retry &&
                "permissions[0]" in retry && "a string" in retry)
            assertEquals(listOf(1, 1, 2, 3, 3), answers.mapNotNull { it.content.jsonObject["rev"]?.jsonPrimitive?.int })
            assertTrue("storage.read" in workspace.read(id, "manifest.json").text)
            assertEquals("记账 test", workspace.read(id, "README.md").text)
            assertEquals(listOf("open", "read", "write", "write", "write", "status"),
                tracker.events.value.filter { it.toolName == "ext_dev" }.map { it.param })
        }
        val expected = when (scenario) {
            Scenario.CANDIDATE -> List(8) { "ok" }
            Scenario.DRAFT -> listOf("ok", "ok", "INVALID_MANIFEST", "ok", "ok", "ok")
            Scenario.ALLOWED, Scenario.CUSTOM -> listOf("ok")
            Scenario.SECOND_REVOKED -> listOf("ok", "DENIED")
            Scenario.RETRY -> emptyList()
            Scenario.TEMPORARY, Scenario.OTHER, Scenario.SHADOW -> listOf("DENIED")
            Scenario.MALFORMED -> listOf("INVALID_ARGUMENTS")
        }
        assertEquals("$api $scenario results", expected, codes)
        val executed = expected.count { it == "ok" || it == "INVALID_MANIFEST" }
        assertEquals(executed, tracker.events.value.count { it.toolName == "ext_dev" })
        val last = requests.last().toString()
        if ("ok" in expected) assertTrue("lost prior help result in $api", "api_version" in last)
        if ("DENIED" in expected) assertTrue("DENIED" in last)
        if (scenario == Scenario.MALFORMED) assertEquals("{}", calls.single().arguments)
    }

    private fun reply(api: Api, n: Int, invoke: Boolean, raw: String, stream: Boolean): String {
        val quoted = JsonPrimitive(raw)
        return when (api) {
            Api.CHAT -> {
                val part = if (invoke) {
                    """"tool_calls":[{"index":0,"type":"function","id":"call_$n","function":{"name":"ext_dev","arguments":$quoted}}]"""
                } else """"content":"done""""
                val key = if (stream) "delta" else "message"
                val finish = if (invoke) "tool_calls" else "stop"
                val body = """{"id":"m$n","model":"fixture","choices":[{"index":0,"finish_reason":"$finish","$key":{"role":"assistant",$part}}]}"""
                if (stream) "data: $body\n\ndata: [DONE]\n\n" else body
            }
            Api.RESPONSES -> if (invoke) {
                """{"id":"m$n","output":[{"type":"function_call","call_id":"call_$n","name":"ext_dev","arguments":$quoted}]}"""
            } else """{"id":"m$n","output":[{"type":"message","content":[{"type":"output_text","text":"done"}]}]}"""
            Api.CLAUDE -> if (invoke) {
                """{"id":"m$n","content":[{"type":"tool_use","id":"call_$n","name":"ext_dev","input":$raw}],"stop_reason":"tool_use"}"""
            } else """{"id":"m$n","content":[{"type":"text","text":"done"}],"stop_reason":"end_turn"}"""
            Api.GOOGLE -> {
                val part = if (invoke) """{"functionCall":{"name":"ext_dev","args":$raw}}""" else """{"text":"done"}"""
                """{"candidates":[{"content":{"role":"model","parts":[$part]}}],"usageMetadata":{}}"""
            }
        }
    }
}
