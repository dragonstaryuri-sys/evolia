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
        check(!grant.enabled)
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
        val conversation = Uuid.random()
        val step = AtomicInteger()
        val wire = mutableListOf<JsonObject>()
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "delivery-$conversation")
        check(root.mkdir())
        var draft = ""
        var target = ""
        val name = "Converter" + conversation.toString().take(6)
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            check(chain.request().url.host == "fixture.invalid")
            val buffer = Buffer()
            checkNotNull(chain.request().body).writeTo(buffer)
            val body = Json.parseToJsonElement(buffer.readUtf8()).jsonObject
            val functions = body["tools"]?.jsonArray.orEmpty().map { it.jsonObject["function"]?.jsonObject }
            val dev = functions.singleOrNull { it?.get("name") == JsonPrimitive("ext_dev") }
            // Title/summary requests, if enabled, do not run tools or advance the script.
            val n = if (dev == null) 0 else step.incrementAndGet()
            val messages = body.getValue("messages").jsonArray
            val last = messages.last().jsonObject
            val reply = if (last["role"] == JsonPrimitive("tool")) {
                Json.parseToJsonElement(last.getValue("content").jsonPrimitive.content).jsonObject
            } else buildJsonObject {}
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
                7 -> operation("discover",""""name":"$name"""")
                8 -> operation("open",ref)
                9 -> operation("patch","""$ref,"rev":3,"path":"tools/my_tool.js","old":"v*9/5+32","new":"Math.round((v*9/5+32)*10)/10"""")
                10 -> operation("check","""$ref,"rev":4""")
                11 -> test(4)
                12 -> operation("request_install","""$ref,"rev":4,"candidate_id":${reply.getValue("candidate_id")}""")
                14 -> operation("status",ref)
                15 -> """{"app_id":"$target","tool_id":"my_tool","arguments":{"c":12.34}}"""
                16 -> operation("request_export",""""app_id":"$target","version":"1.0.0"""")
                18 -> operation("status",""""app_id":"$target","version":"1.0.0"""")
                else -> null
            }
            val tool = if (n == 15) "call_extension_tool" else "ext_dev"
            if (n != 0) {
                wire += reply
            }
            if (measure && n != 0) {
                // Capture only fixture operations and their responses, never prompts, headers or user settings.
                val frame = buildJsonObject {
                    put("step",n)
                    if (args != null) put("call",args)
                    put("result",reply)
                    put("definition",checkNotNull(dev))
                    put("tool_history",JsonArray(messages.filter { it.jsonObject["role"] == JsonPrimitive("tool") }))
                }
                File(root.parentFile,"ext-dev-cost-$n.json").writeText(frame.toString())
            }
            val message = if (args == null) """"content":"done"""" else
                """"tool_calls":[{"index":0,"type":"function","id":"call_$n","function":{"name":"$tool","arguments":${JsonPrimitive(args)}}}]"""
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
        suspend fun turn(prompt: String, expectedStep: Int) = coroutineScope {
            val end = async(start = CoroutineStart.UNDISPATCHED) { chat.generationDoneFlow.first { it == conversation } }
            val errors = launch(start = CoroutineStart.UNDISPATCHED) { throw chat.errorFlow.first() }
            chat.sendMessage(conversation, listOf(UIMessagePart.Text(prompt)),devOrigin = DevOrigin.USER_CHAT)
            withTimeout(60_000) { end.await() }
            errors.cancelAndJoin()
            assertEquals("Turn $prompt, last received ${wire.lastOrNull()?.keys}",expectedStep,step.get())
        }
        try {
            store.update { before.copy(providers = listOf(provider), chatModelId = model.id,
                assistants = listOf(assistant), mcpServers = emptyList()) }
            access.setEnabled(main,grant.epoch,true)
            chat.addConversationReference(conversation)
            chat.initializeConversation(conversation,main,skipAutoArchive = true,skipMemoryReload = true)
            turn("Create a Celsius converter and test valid, missing and impossible temperatures.",6)
            assertEquals(JsonPrimitive("PASS"), wire[5]["result"])
            turn("Please round the result to one decimal, repeat tests and request installation.",13)
            assertEquals(JsonPrimitive("PASS"),wire[10]["level"])
            assertEquals(JsonPrimitive("PASS"),wire[11]["result"])
            val review = ws.reviews.value.getValue(draft)
            assertTrue(review.install)
            assertEquals(conversation.toString(),review.task.owner.conversation)
            assertTrue(review.acknowledgements.isEmpty())
            assertEquals("READY",ws.deliver(review,installer,registry,store,false,false,false,true,null,emptySet()) {
                access.grant.value.enabled && access.grant.value.epoch == review.epoch
            })
            turn("Convert 12.34 degrees and export this version.",17)
            assertEquals(JsonPrimitive("installed"),wire[14].getValue("review").jsonObject["state"])
            assertEquals(JsonPrimitive(54.2),wire[15].getValue("data").jsonObject["f"])
            val export = ws.exports.value.getValue(review.task.owner)
            val installed = checkNotNull(registry.getInstalled(target))
            assertTrue(export.matches(installed))
            val inventory = installer.exportInventory(installed)
            assertEquals(export.digest,inventory.digest())
            val archive = File(root,"converter.evolia")
            installer.export(installed,false,ExtensionPackageExport.sensitiveValues(store.settingsFlow.value),inventory) {
                it.copyTo(archive)
            }
            val imported = ZipPackageReader().extractTo(archive,File(root,"unpacked").apply { mkdir() })
            assertEquals(target,imported.manifest.appId)
            assertFalse(imported.manifest.isModificationAllowed)
            ws.finishExport(export,"exported")
            turn("Check whether the archive was saved.",19)
            assertEquals(JsonPrimitive("exported"),wire.last()["state"])
            InstrumentationRegistry.getInstrumentation().sendStatus(2,Bundle().apply {putInt("deliverySteps",wire.size)})
        } finally {
            if (access.grant.value.enabled) access.setEnabled(main,access.grant.value.epoch,false)
            chat.removeConversationReference(conversation)
            val repository = koin.get<ConversationRepository>()
            repository.getConversationById(conversation)?.let { repository.deleteConversation(it) }
            if (target.isNotEmpty() && registry.getInstalled(target)?.name == name) installer.uninstall(target)
            ws.list().singleOrNull { it.draftId == draft && it.name == name }?.let { ws.deleteDraft(draft,it.rev) }
            store.update(before)
            root.deleteRecursively()
        }
    }
}
