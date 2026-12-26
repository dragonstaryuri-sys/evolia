package me.rerere.rikkahub.data.extensions.development

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.activity.ActivityStatus
import me.rerere.ai.activity.ActivityTracker
import me.rerere.ai.activity.AgentActivityType
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.extractToolActivityInfoFromRaw
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class ExtensionDevToolsTest {
    private val main = Uuid.random()
    private var grant = DevGrant(main, true, 9)
    private val turn = DevTurn(main, Uuid.random(), "turn", DevRequest(DevOrigin.USER_CHAT, grant))
    private val dev = checkNotNull(ExtensionDevTools.begin(turn, { grant }) {
        DevEnvironment(main, main, temporary = false, inCall = false, supportsTools = true, runtimeReady = true)
    })
    private val tracker = ActivityTracker(turn.turnId)
    private val example = """{"op":"help","args":{"topic":"protocol"}}"""
    private val metadata = buildJsonObject { put("fixture", true) }

    private suspend fun call(
        raw: String = example,
        tools: ExtensionDevTools? = dev,
        blocked: Boolean = false,
        id: String = "call_1",
    ): JsonObject {
        val request = UIMessagePart.ToolCall(id, "ext_dev", raw, metadata)
        val result = handleDevCall(tools, request, blocked, tracker)
        assertEquals(request.toolCallId, result.toolCallId)
        assertEquals(request.toolName, result.toolName)
        assertEquals(request.metadata, result.metadata)
        val content = result.content.jsonObject
        // Whatever the dispatcher could parse stays paired with the result, accepted or not.
        assertEquals(
            if (id.isBlank()) JsonObject(emptyMap()) else parseDevArguments(raw) ?: JsonObject(emptyMap()),
            result.arguments,
        )
        return content
    }

    @Test fun rejectionKeepsParsedArgumentsSoTheModelSeesWhatItSent() = runBlocking {
        val raw = """{"op":"open","args":{"type":"mini_app","name":"x","confirmed":true}}"""
        val request = UIMessagePart.ToolCall("call_1", "ext_dev", raw, metadata)
        val expected = listOf(
            handleDevCall(dev, request, blocked = false, tracker) to "UNKNOWN_OP",
            handleDevCall(dev, request, blocked = true, tracker) to "LOOP_BLOCKED",
            handleDevCall(null, request, blocked = false, tracker) to "DENIED",
        )
        for ((result, code) in expected) {
            assertEquals(JsonPrimitive(code), result.content.jsonObject["code"])
            assertEquals(Json.parseToJsonElement(raw), result.arguments)
            assertEquals(metadata, result.metadata)
        }
        assertTrue(tracker.events.value.isEmpty())
    }

    @Test fun helpIsTheOnlyPublishedOperationAndExamplesRoundTrip() = runBlocking {
        val definition = ExtensionDevTools.declaration
        assertEquals("ext_dev", definition.name)
        assertEquals("", definition.systemPrompt(me.rerere.ai.provider.Model(), emptyList()))
        assertFalse(definition.description.contains("open("))
        assertFalse(definition.description.contains("install"))
        assertEquals(listOf("op", "args"), DevOperationCatalog.schema.required)
        assertEquals(JsonPrimitive("DENIED"), definition.execute(JsonObject(emptyMap())).jsonObject["code"])
        val answer = call("""{"op":"help","args":{"topics":["protocol","help"],"api_version":1}}""")
        assertEquals(JsonPrimitive("ok"), answer["status"])
        val topics = answer.getValue("topics").jsonArray
        assertEquals(2, topics.size)
        assertEquals(DevOperationCatalog.schema.properties, topics.first().jsonObject["properties"])
        val demo = topics.last().jsonObject.getValue("example")
        assertEquals(JsonPrimitive("ok"), call(demo.toString(), id = "call_2")["status"])
        val events = tracker.events.value
        assertEquals(2, events.size)
        assertTrue(events.all { it.activityType == AgentActivityType.TOOL_EXECUTING &&
            it.toolName == "ext_dev" && it.param == "help" && it.detail == null &&
            it.status == ActivityStatus.COMPLETED })
    }

    @Test fun noRepairNoUnknownFieldsAndNoAuthorityFromModel() = runBlocking {
        val invalid = listOf(
            "", "null", "[]", "{}", "{op:help}", example.dropLast(1), "$example trailing",
            """{"op":"help","op":"help","args":{"topic":"help"}}""",
            """{"op":"help","args":{"topic":"help","top\u0069c":"protocol"}}""",
            """{"op":"help","args":{"topic":"help"},"confirmed":true}""",
            """{"op":"help","args":{"topic":"help","grantedPermissions":[]}}""",
            """{"op":"help","args":{"topics":["help","help"]}}""",
            """{"op":"help","args":{"topic":"help","topics":["help"]}}""",
            """{"op":"help","args":{"topic":"unknown"}}""",
            """{"op":"help","args":{"topic":"help","api_version":"1"}}""",
            """{"op":"help","args":{"topics":[]}}""",
            """{"op":"help","args":{"topics":[1]}}""",
            """{"op":"help","args":{"topic":"help","api_version":2}}""",
            """{"op":"help","args":{"topic":"help","secret":"PRIVATE"}}""",
            """{"op":"help","args":null}""", """{"op":false,"args":{}}""",
            " ".repeat(16_384) + example, "[".repeat(2000) + "]".repeat(2000),
        )
        invalid.forEachIndexed { index, raw ->
            val error = call(raw)
            assertEquals("case $index", JsonPrimitive("INVALID_ARGUMENTS"), error["code"])
            assertFalse("PRIVATE" in error.toString())
        }
        assertEquals(JsonPrimitive("INVALID_ARGUMENTS"), call(id = "")["code"])
        assertEquals(JsonPrimitive("UNKNOWN_OP"), call("""{"op":"open","args":{}}""")["code"])
        assertTrue(tracker.events.value.isEmpty())
    }

    @Test fun denialAndLoopBlocksArePairedAndHaveNoFakeActivity() = runBlocking {
        assertEquals(JsonPrimitive("LOOP_BLOCKED"), call(blocked = true)["code"])
        assertEquals(JsonPrimitive("DENIED"), call(tools = null)["code"])
        grant = grant.copy(epoch = grant.epoch + 2) // off and back on while provider was running
        val answer = call()
        assertEquals(JsonPrimitive("DENIED"), answer["code"])
        assertEquals(setOf("status", "code"), answer.keys)
        assertTrue(tracker.events.value.isEmpty())
    }

    @Test fun activityOnlyAcceptsKnownOperationsAndDoesNotEchoRawValues() {
        fun extract(raw: String) = extractToolActivityInfoFromRaw("ext_dev", raw)
        assertEquals("help", extract(example).param)
        assertNull(extract("""{"op":"PRIVATE","args":{"path":"SECRET"}}""").param)
        assertNull(extract("""{"op":"help","op":"PRIVATE"}""").param)
        assertNull(extract("""{"op":"help","args":{"path":"SECRET"}}""").detail)
        assertNull(extract("bad").param)
    }

    @Test fun googlePairsParallelCallsWithoutRewritingHistoryOrSignatures() {
        val blank = UIMessagePart.ToolCall("", "ext_dev", example, metadata)
        val old = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(blank))
        val known = blank.copy(toolCallId = "provider_id")
        val other = blank.copy(toolName = "call_mcp_tool")
        val fresh = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(blank, other, blank.copy(), known))
        val paired = listOf(old, fresh).pairGoogleDevCalls()
        val calls = paired.last().getToolCalls()
        assertSame(old, paired.first())
        assertSame(other, calls[1])
        assertSame(known, calls[3])
        assertTrue(calls[0].toolCallId.isNotBlank())
        assertNotEquals(calls[0].toolCallId, calls[2].toolCallId)
        assertEquals(metadata, calls[2].metadata)
        assertSame(paired, paired.pairGoogleDevCalls())
        assertTrue(dev.belongsTo(main, turn.conversationId))
        assertFalse(dev.belongsTo(main, Uuid.random()))
        assertFalse(dev.belongsTo(Uuid.random(), turn.conversationId))
    }
}
