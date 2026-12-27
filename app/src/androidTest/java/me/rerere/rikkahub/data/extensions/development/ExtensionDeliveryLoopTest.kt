package me.rerere.rikkahub.data.extensions.development

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import me.rerere.ai.provider.*
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.repository.ConversationRepository
import me.rerere.rikkahub.data.ai.GenerationHandler
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.extensions.*
import me.rerere.rikkahub.service.ChatService
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

/** Explicitly opt-in on an empty fixture emulator. All provider replies terminate inside the interceptor. */
class ExtensionDeliveryLoopTest {
    @Test fun userChatToReviewedInstallCallAndArchive() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("deliveryFixture") == "true")
        val measure = InstrumentationRegistry.getArguments().getString("measureDeclaration") == "true"
        val koin = GlobalContext.get()
        val store = koin.get<SettingsStore>()
        val before = withTimeout(10_000) { store.settingsFlow.first { !it.init } }
        val access = store.extensionDevAccess
        val grant = withTimeout(5_000) { access.grant.first { it.mainId != null } }
        val main = checkNotNull(grant.mainId)
        // The optional two-process variant runs only on a disposable fixture emulator.
        // Keep only routing IDs and the old run ID between launches, never the input plan.
        val phase = InstrumentationRegistry.getArguments().getString("restartPhase")
        val useUi = InstrumentationRegistry.getArguments().getString("deliveryUi") == "true"
        require(!useUi || phase == null && !measure)
        require(phase == null || !measure && phase in setOf("save", "resume"))
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val handoff = File(cache, "delivery-resume.json")
        val saved = if (phase == "resume") Json.parseToJsonElement(handoff.readText()).jsonObject else null
        check(grant.enabled == (saved != null))
        var keepFixture = false
        val creator = koin.get<ExtensionCreator>()
        val registry = koin.get<ExtensionRegistry>()
        val installer = koin.get<ExtensionInstaller>()
        val ws = creator.workspace
        val model = Model(modelId = "offline-fixture", abilities = listOf(ModelAbility.TOOL))
        val provider = ProviderSetting.OpenAI(apiKey = "synthetic-only", baseUrl = "https://fixture.invalid/v1",
            models = listOf(model), enabled = true)
        val assistant = Assistant(id = main, isMain = true, streamOutput = false, chatModelId = model.id,
            enableMemory = false, enableMasterMemory = false, enableScheduleAccess = false,
            enableRecentChatsReference = false, useRagMemoryRetrieval = false, localTools = emptyList())
        fun restored(key: String) = saved?.getValue(key)?.jsonPrimitive?.content
        val conversation = restored("conversation")?.let { Uuid.parse(it) } ?: Uuid.random()
        val step = AtomicInteger(if (saved == null) 0 else 6)
        val wire = mutableMapOf<Int, JsonObject>()
        val root = File(cache, "delivery-$conversation")
        check(root.mkdir())
        var draft = restored("draft").orEmpty()
        var target = restored("target").orEmpty()
        fun firstRun(key: String) = (saved ?: wire.getValue(6)).getValue(key)
        val name = "Converter" + conversation.toString().take(6)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            check(chain.request().url.host == "fixture.invalid")
            val buffer = Buffer()
            checkNotNull(chain.request().body).writeTo(buffer)
            val body = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            val functions = body["tools"]?.jsonArray.orEmpty().map { it.jsonObject["function"]?.jsonObject }
            val dev = functions.singleOrNull { it?.get("name") == JsonPrimitive("ext_dev") }
            // Title/summary requests, if enabled, do not run tools or advance the script.
            val messages = body.getValue("messages").jsonArray
            val last = messages.last().jsonObject
            val reply = if (last["role"] == JsonPrimitive("tool")) {
                Json.parseToJsonElement(last.getValue("content").jsonPrimitive.content).jsonObject
            } else buildJsonObject {}
            if (reply["code"] == JsonPrimitive("WAIT_FOR_DECISION")) {
                assertEquals(JsonPrimitive(false), reply["executed"])
                val proposal = messages[messages.lastIndex - 1].jsonObject
                assertEquals(JsonPrimitive("pending"),
                    Json.parseToJsonElement(proposal.getValue("content").jsonPrimitive.content).jsonObject["status"])
                assertEquals(JsonPrimitive("call_12_skip"), last["tool_call_id"])
                val skipped = messages.flatMap { it.jsonObject["tool_calls"]?.jsonArray.orEmpty() }
                    .single { it.jsonObject["id"] == last["tool_call_id"] }.jsonObject
                val original = skipped.getValue("function").jsonObject.getValue("arguments").jsonPrimitive.content
                val envelope = Json.parseToJsonElement(original).jsonObject
                assertEquals(JsonPrimitive("write"), envelope["op"])
                assertEquals(JsonPrimitive(4), envelope.getValue("args").jsonObject["rev"])
            }
            val pending = reply["status"] == JsonPrimitive("pending")
            if (pending) assertTrue("approval must end with no tools", functions.isEmpty())
            val n = if (dev == null && !pending) 0 else step.incrementAndGet()
            if (n == 2) {
                draft = reply.getValue("draft").jsonPrimitive.content
                target = reply.getValue("app_id").jsonPrimitive.content
            }
            fun operation(op: String, args: String) = """{"op":"$op","args":{$args}}"""
            val ref = """"draft":"$draft""""
            val code = """function convert(v){if(v < -273.15)throw Error("range");return v*9/5+32;} ({f:convert(arguments.c)})"""
            fun test(rev: Int) = operation("test", """$ref,"rev":$rev,"tool_id":"my_tool","cases":[{"input":{"c":20},"expect":{"path":"f","equals":68}},{"input":{},"expect":{"code":"INVALID_ARGUMENTS"}},{"input":{"c":-300},"expect":{"code":"EXECUTION_FAILED"}}]""")
            val args = when (n) {
                1 -> operation("open",""""name":"$name","type":"tool"""")
                2 -> {
                    val schema = """{"type":"object","properties":{"c":{"type":"number"}},"required":["c"]}"""
                    val manifest = """{"manifest_version":1,"app_id":"$target","name":"$name","description":"Convert","extension_type":"tool","version":"1.0.0","tools":[{"tool_id":"my_tool","name":"Convert","description":"Convert","entry":"tools/my_tool.js","schema":$schema,"permissions":[]}],"permissions":[]}"""
                    operation("write","""$ref,"rev":1,"path":"manifest.json","content":${JsonPrimitive(manifest)}""")
                }
                3 -> operation("write","""$ref,"rev":2,"path":"tools/my_tool.js","content":${JsonPrimitive(code)}""")
                4 -> operation("check","""$ref,"rev":3""")
                5 -> test(3)
                7 -> if (saved != null) operation("status", ref) else operation("discover",""""name":"$name"""")
                8 -> operation("open",ref)
                9 -> operation("patch","""$ref,"rev":3,"path":"tools/my_tool.js","old":"v*9/5+32","new":"Math.round((v*9/5+32)*10)/10"""")
                10 -> operation("check","""$ref,"rev":4""")
                11 -> if (measure) test(4) else operation("test",
                    """$ref,"rev":4,"rerun_id":${firstRun("run_id")}""")
                12 -> operation("request_install","""$ref,"rev":4,"candidate_id":${reply.getValue("candidate_id")}""")
                14 -> operation("status",ref)
                15 -> """{"app_id":"$target","tool_id":"my_tool","arguments":{"c":12.34}}"""
                16 -> operation("request_export",""""app_id":"$target","version":"1.0.0"""")
                18 -> operation("status",""""app_id":"$target","version":"1.0.0"""")
                else -> null
            }
            val tool = if (n == 15) "call_extension_tool" else "ext_dev"
            if (n != 0) {
                wire[n] = reply
            }
            if (measure && n != 0) {
                // Capture only fixture operations and their responses, never prompts, headers or user settings.
                val frame = buildJsonObject {
                    put("step",n)
                    if (args != null) put("call",args)
                    put("result",reply)
                    if (dev != null) put("definition",dev)
                    put("tool_history",JsonArray(messages.filter { it.jsonObject["role"] == JsonPrimitive("tool") }))
                }
                File(root.parentFile,"ext-dev-cost-$n.json").writeText(frame.toString())
            }
            // A permitted write at the same revision would invalidate the pending review if run.
            val later = if (n == 12 && !measure) {
                val write = operation("write", """$ref,"rev":4,"path":"tools/my_tool.js","content":"false" """)
                """,{"index":1,"type":"function","id":"call_12_skip","function":{"name":"ext_dev","arguments":${JsonPrimitive(write)}}}"""
            } else ""
            val message = if (args == null) """"content":"done"""" else
                """"tool_calls":[{"index":0,"type":"function","id":"call_$n","function":{"name":"$tool","arguments":${JsonPrimitive(args)}}}$later]"""
            val finish = if (args == null) "stop" else "tool_calls"
            val result = """{"id":"m$n","model":"offline-fixture","choices":[{"index":0,"finish_reason":"$finish","message":{"role":"assistant",$message}}]}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(result.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val manager = ProviderManager(client)
        val handler = with(koin) {
            GenerationHandler(context = get(), providerManager = manager, json = get(),
                memoryRepo = get(), conversationRepo = get(), extendedStateRepo = get(),
                milestoneRepo = get(), aiLoggingManager = get(), embeddingService = get(),
                chatSegmentDAO = get(), diaryRepo = get(), appScope = get(), scheduleRepo = get(), plannerFacade = get())
        }
        val chat = withContext(Dispatchers.Main) {
            with(koin) {
                ChatService(get(), get(), store, get(), get(), handler, get(), manager, get(), get(), get(),
                    get(), get(), get(), get(), get(), get(), registry, get(), creator)
            }
        }
        val ui = if (useUi) DeliveryChatUi() else null
        val sent = mutableListOf<String>()
        suspend fun turn(prompt: String?, expectedStep: Int) = coroutineScope {
            val jobs = mutableSetOf<Job>()
            val observeJobs = if (ui == null) null else launch(start = CoroutineStart.UNDISPATCHED) {
                chat.getGenerationJobStateFlow(conversation).collect { job ->
                    if (job != null && job.isActive) jobs.add(job)
                }
            }
            val end = async(start = CoroutineStart.UNDISPATCHED) { chat.generationDoneFlow.first { it == conversation } }
            val errors = launch(start = CoroutineStart.UNDISPATCHED) { throw chat.errorFlow.first() }
            if (prompt == null) {
                checkNotNull(ui).enableAndInstall(assistant.name.ifBlank { main.toString() })
                withTimeout(10_000) { ws.reviews.first { draft !in it } }
                assertNotNull(registry.getInstalled(target))
            } else if (ui != null) ui.send(prompt)
            else chat.sendMessage(conversation, listOf(UIMessagePart.Text(prompt)), devOrigin = DevOrigin.USER_CHAT)
            withTimeout(60_000) { end.await() }
            errors.cancelAndJoin()
            if (ui != null) {
                withTimeout(10_000) { chat.getGenerationJobStateFlow(conversation).first { it == null } }
                observeJobs?.cancelAndJoin()
                assertEquals("Expected one job after step $expectedStep", 1, jobs.size)
                assertFalse("Unexpected job cancellation", jobs.single().isCancelled)
                val messages = chat.getConversationFlow(conversation).value.currentMessages
                assertFalse("Unexpected interrupted message after step $expectedStep", messages.any { it.interrupted })
                val userTexts = messages.filter { it.role == me.rerere.ai.core.MessageRole.USER }
                    .map { it.parts.filterIsInstance<UIMessagePart.Text>().single().text }
                sent += prompt ?: userTexts.last().also {
                    assertTrue(it.contains("completed_at_ms"))
                    assertTrue(it.contains("installed"))
                    assertTrue(it.contains("request_install"))
                }
                assertEquals(sent, userTexts)
                InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                    putInt("chatUiTurn", expectedStep)
                    putInt("generationJobs", jobs.size)
                })
            }
            assertEquals("Turn $prompt, last received ${wire.values.lastOrNull()?.keys}",expectedStep,step.get())
        }
        try {
            store.update { before.copy(providers = listOf(provider), chatModelId = model.id,
                assistants = listOf(assistant), mcpServers = emptyList()) }
            access.setEnabled(main,grant.epoch,true)
            chat.addConversationReference(conversation)
            chat.initializeConversation(conversation,main,skipAutoArchive = true,skipMemoryReload = saved == null)
            ui?.open(conversation, chat)
            if (saved == null) {
                turn("Create a Celsius converter and test valid, missing and impossible temperatures.",6)
                assertEquals(JsonPrimitive("PASS"), firstRun("result"))
                if (phase == "save") {
                    handoff.writeText(buildJsonObject {
                        put("conversation", conversation.toString())
                        put("draft", draft)
                        put("target", target)
                        put("run_id", firstRun("run_id"))
                        put("candidate_id", firstRun("candidate_id"))
                        put("epoch", access.grant.value.epoch)
                    }.toString())
                    keepFixture = true
                    return@runBlocking
                }
            } else {
                assertEquals(saved.getValue("epoch"), JsonPrimitive(grant.epoch))
            }
            turn("Please round the result to one decimal, repeat tests and request installation.",13)
            if (saved != null) {
                val status = wire.getValue(8)
                assertEquals(JsonPrimitive("editing"), status.getValue("progress").jsonObject["state"])
                val options = status.getValue("tests").jsonObject.getValue("rerun_options").jsonArray
                assertEquals(firstRun("run_id"), options.single().jsonObject["rerun_id"])
            }
            assertEquals(JsonPrimitive("PASS"),wire.getValue(11)["level"])
            assertEquals(JsonPrimitive("PASS"),wire.getValue(12)["result"])
            if (!measure) {
                assertEquals(firstRun("run_id"), wire.getValue(12)["rerun_id"])
                assertNotEquals(firstRun("run_id"), wire.getValue(12)["run_id"])
                assertNotEquals(firstRun("candidate_id"), wire.getValue(12)["candidate_id"])
            }
            val review = ws.reviews.value.getValue(draft)
            assertTrue(review.install)
            assertEquals(conversation.toString(),review.task.owner.conversation)
            assertTrue(review.acknowledgements.isEmpty())
            if (ui != null) {
                assertTrue(review.addedUses.isEmpty())
                assertEquals(CheckLevel.PASS, review.checked.level)
            } else {
                assertEquals("READY", ws.deliver(review, installer, registry, store, false, false, false, true, null, emptySet()) {
                    access.grant.value.enabled && access.grant.value.epoch == review.epoch
                })
            }
            // In the UI path the opted-in installation receipt must start exactly one new turn.
            turn(if (ui == null) "Convert 12.34 degrees and export this version." else null, 17)
            assertEquals(JsonPrimitive("installed"),wire.getValue(15).getValue("review").jsonObject["state"])
            assertEquals(JsonPrimitive(54.2),wire.getValue(16).getValue("data").jsonObject["f"])
            val export = ws.exports.value.getValue(review.task.owner)
            val installed = checkNotNull(registry.getInstalled(target))
            assertTrue(export.matches(installed))
            val inventory = installer.exportInventory(installed)
            assertEquals(export.digest,inventory.digest())
            if (ui != null) {
                ui.declineExport()
                withTimeout(10_000) { ws.exports.first { review.task.owner !in it } }
                turn("Check whether the archive was saved.", 19)
                assertEquals(JsonPrimitive("declined"), wire.values.last()["state"])

                // Exercise a real chat send and reply with the manual WebView still alive.
                fun actor(owner: WorkspaceOwner = review.requester) = WorkspaceRequest(owner, "park", Uuid.random().toString(), review.epoch) {
                    access.grant.value.enabled && access.grant.value.epoch == review.epoch
                }
                // The draft belongs to the same assistant but was created in a different chat.
                val author = review.requester.copy(conversation = Uuid.random().toString())
                val page = ws.create("Preview", "mini_app", agent = actor(author))
                try {
                    ws.checkCandidate(page.id, page.rev, actor())
                    val preview = ws.requestReview(page.id, page.rev, null, actor())
                    assertEquals(author, preview.task.owner)
                    assertEquals(conversation.toString(), preview.requester.conversation)
                    ui.parkPreview()
                    turn("What should I check on this screen?", 20)
                    assertEquals(preview.id, ws.reviews.value[page.id]?.id)
                    assertEquals("pending", ws.lastReview(page.id, actor())?.state)
                    ui.finishPreview()
                    withTimeout(10_000) { ws.reviews.first { page.id !in it } }
                    val receipt = withTimeout(10_000) {
                        ws.notices.first { list -> list.any { it.request == preview.id } }.single { it.request == preview.id }
                    }
                    assertEquals(preview.requester, receipt.owner)
                    assertEquals("viewed", ws.lastReview(page.id, actor(author))?.state)
                    assertFalse(ws.status(page.id, actor()).tests?.complete == true)
                } finally {
                    ws.deleteDraft(page.id, page.rev)
                }
            } else {
                val archive = File(root, "converter.evolia")
                installer.export(installed, false, ExtensionPackageExport.sensitiveValues(store.settingsFlow.value), inventory) {
                    it.copyTo(archive)
                }
                val imported = ZipPackageReader().extractTo(archive, File(root, "unpacked").apply { mkdir() })
                assertEquals(target, imported.manifest.appId)
                assertFalse(imported.manifest.isModificationAllowed)
                ws.finishExport(export, "exported")
                turn("Check whether the archive was saved.", 19)
                assertEquals(JsonPrimitive("exported"), wire.values.last()["state"])
            }
            InstrumentationRegistry.getInstrumentation().sendStatus(2,Bundle().apply {putInt("deliverySteps",wire.size)})
        } finally {
            ui?.close()
            chat.removeConversationReference(conversation)
            if (!keepFixture) {
                if (access.grant.value.enabled) access.setEnabled(main,access.grant.value.epoch,false)
                val repository = koin.get<ConversationRepository>()
                repository.getConversationById(conversation)?.let { repository.deleteConversation(it) }
                if (target.isNotEmpty() && registry.getInstalled(target)?.name == name) installer.uninstall(target)
                ws.list().singleOrNull { it.draftId == draft && it.name == name }?.let { ws.deleteDraft(draft,it.rev) }
                if (saved != null) handoff.delete()
            }
            store.update(before)
            root.deleteRecursively()
        }
    }
}
