package me.rerere.rikkahub.phase0

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.providers.ClaudeProvider
import me.rerere.ai.provider.providers.GoogleProvider
import me.rerere.ai.provider.providers.openai.ChatCompletionsAPI
import me.rerere.ai.provider.providers.openai.ResponseAPI
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.util.KeyRoulette
import me.rerere.rikkahub.data.extensions.JsonSchemaValidator
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Exercise the real non-streaming adapters. The interceptor never calls proceed. */
class ProtocolReplayTest {
    private enum class Api { CHAT, RESPONSES, CLAUDE, GOOGLE }

    @Test fun chat() = replay(Api.CHAT)
    @Test fun responses() = replay(Api.RESPONSES)
    @Test fun claude() = replay(Api.CLAUDE)
    @Test fun google() = replay(Api.GOOGLE)

    private fun obj(value: String) = Json.parseToJsonElement(value).jsonObject

    private val schema = obj("""{"type":"object","properties":{"op":{"type":"string"},"args":{"type":"object"}},"required":["op","args"]}""")
    private val params = TextGenerationParams(
        model = Model(modelId = "fixture", abilities = listOf(ModelAbility.TOOL)),
        tools = listOf(Tool(
            name = "ext_dev",
            description = "仅用于在 Evolia 内创建、修改、自测和交付 Mini App 或工具扩展。新建用 open(type,name)。",
            parameters = { InputSchema.Obj(schema.getValue("properties").jsonObject, listOf("op", "args")) },
            execute = { error("No business operation in phase 0") },
        )),
    )

    private val calls = listOf(
        """{"op":"open","args":{"type":"tool","name":"记账"}}""",
        """{"op":"write","args":{"draft":"d1","rev":1,"path":"main.js","content":"const title = \"午餐\";\nreturn [1,2];\n"}}""",
        """{"op":"check","args":{"draft":"d1","rev":2}}""",
        """{"op":"test","args":{"draft":"d1","rev":2,"tool_id":"add","cases":[{"input":{"tags":["餐饮","午餐"],"amount":12.5}},{"input":{}}]}}""",
        """{"op":"write","args":{"draft":"d1","rev":2,"path":"main.js"}}""",
        """{"op":"write"}""",
    ).map(::obj)

    private fun reply(api: Api, n: Int, args: JsonObject): String {
        val quoted = JsonPrimitive(args.toString())
        return when (api) {
            Api.CHAT -> """{"id":"m$n","choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","tool_calls":[{"type":"function","id":"call_$n","function":{"name":"ext_dev","arguments":$quoted}}]}}]}"""
            Api.RESPONSES -> """{"id":"m$n","output":[{"type":"function_call","call_id":"call_$n","name":"ext_dev","arguments":$quoted}]}"""
            Api.CLAUDE -> """{"id":"m$n","content":[{"type":"tool_use","id":"call_$n","name":"ext_dev","input":$args}],"stop_reason":"tool_use"}"""
            Api.GOOGLE -> """{"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"ext_dev","args":$args}}]}}],"usageMetadata":{}}"""
        }
    }

    private fun declaration(api: Api, request: JsonObject): JsonObject {
        val entry = request.getValue("tools").jsonArray.single().jsonObject
        return when (api) {
            Api.CHAT -> entry.getValue("function").jsonObject
            Api.RESPONSES, Api.CLAUDE -> entry
            Api.GOOGLE -> entry.getValue("functionDeclarations").jsonArray.single().jsonObject
        }
    }

    // Walk only the fixed request bodies, including the four wire formats for past calls.
    private fun history(node: JsonElement): List<JsonObject> = when (node) {
        is JsonArray -> node.flatMap(::history)
        is JsonObject -> {
            val payload = node["arguments"] ?: node["args"] ?: node["input"]
            if (node["name"] == JsonPrimitive("ext_dev") && payload != null) {
                listOf(if (payload is JsonPrimitive) obj(payload.content) else payload.jsonObject)
            } else node.values.flatMap(::history)
        }
        else -> emptyList()
    }

    // A deliberately narrow fixture for the two required-field failures, not the future dispatcher.
    private fun accepted(call: JsonObject): Boolean {
        if (JsonSchemaValidator.validate(call, schema).isNotEmpty()) return false
        if (call["op"] != JsonPrimitive("write")) return true
        val write = obj("""{"type":"object","required":["draft","rev","path","content"]}""")
        return JsonSchemaValidator.validate(call.getValue("args"), write).isEmpty()
    }

    private fun replay(api: Api) = runBlocking {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "phase0")
        dir.mkdirs()
        val url = "https://fixture.invalid/v1"
        val openAi = ProviderSetting.OpenAI(apiKey = "test-only", baseUrl = url)
        val messages = mutableListOf(UIMessage.user("请创建记账工具，并验证午餐记录。"))
        val records = mutableListOf<JsonElement>()
        val file = File(dir, "$api.json")
        calls.forEachIndexed { n, expected ->
            val raw = reply(api, n, expected)
            lateinit var request: JsonObject
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val buffer = Buffer()
                checkNotNull(chain.request().body).writeTo(buffer)
                request = obj(buffer.readUtf8())
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(raw.toResponseBody("application/json".toMediaType())).build()
            }.build()
            val result = when (api) {
                Api.CHAT -> ChatCompletionsAPI(client, KeyRoulette.default()).generateText(openAi, messages, params)
                Api.RESPONSES -> ResponseAPI(client).generateText(openAi, messages, params)
                Api.CLAUDE -> ClaudeProvider(client).generateText(
                    ProviderSetting.Claude(apiKey = "test-only", baseUrl = url), messages, params
                )
                Api.GOOGLE -> GoogleProvider(client).generateText(
                    ProviderSetting.Google(apiKey = "test-only", baseUrl = url), messages, params
                )
            }
            val message = checkNotNull(result.choices.single().message)
            val call = message.getToolCalls().single()
            val received = obj(call.arguments)
            val ok = accepted(received)
            records += buildJsonObject {
                put("request", request)
                put("reply", obj(raw))
                put("parsed", received)
                put("accepted", ok)
            }
            file.writeText(JsonArray(records).toString())
            val entry = declaration(api, request)
            assertEquals(JsonPrimitive("ext_dev"), entry["name"])
            assertEquals(JsonPrimitive(params.tools.single().description), entry["description"])
            assertEquals("$api request $n", schema, entry["parameters"] ?: entry["input_schema"])
            assertEquals("ext_dev", call.toolName)
            assertEquals("$api call $n", expected, received)
            assertEquals("$api validation $n", n < 4, ok)
            assertEquals("$api history $n", calls.take(n), history(request))
            for (i in 0 until n) assertTrue("$api result $i", "step_done_$i" in request.toString())
            messages += message
            val output = buildJsonObject {
                put("ok", ok)
                put("marker", "step_done_$n")
                if (ok) {
                    put("draft", "d1")
                    put("rev", if (n == 0) 1 else 2)
                }
            }
            messages += UIMessage(role = MessageRole.TOOL, parts = listOf(
                UIMessagePart.ToolResult(call.toolCallId, call.toolName, output, received)
            ))
        }
        evidence("$api requests=${calls.size} accepted=4 rejected=2 history=preserved")
    }
}
