package me.rerere.rikkahub

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.ToolLoopFinalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolLoopFinalizerTest {

    @Test fun finalizerHandlesIncrementalEmptyAndDsmlWithoutExecutingOrDamagingExamples() {
        fun response(text: String) = listOf(UIMessage(role = MessageRole.ASSISTANT,
            parts = listOf(UIMessagePart.Text(text))))
        val open = "<｜｜DSML｜｜ calls>"
        val marker = "$open<｜｜DSML｜｜ invoke name=\"ext_dev\"></｜｜DSML｜｜ calls>"
        for (length in 1..open.length) {
            val fragment = open.take(length)
            assertEquals("done", ToolLoopFinalizer.stripForceFinalToolCalls(response("done\n$fragment")).single().toText())
        }
        assertEquals("done <", ToolLoopFinalizer.stripForceFinalToolCalls(response("done <"), true).single().toText())
        val partial = ToolLoopFinalizer.stripForceFinalToolCalls(response("done\n$open"))
        assertEquals("done", partial.single().toText())
        val full = ToolLoopFinalizer.stripForceFinalToolCalls(response("done\n$marker\nnext"), true)
        assertTrue(full.single().toText().contains("next"))
        assertTrue(full.single().getToolCalls().isEmpty())
        val example = response("```xml\n$marker\n```")
        assertEquals(example, ToolLoopFinalizer.stripForceFinalToolCalls(example, true))
        val empty = ToolLoopFinalizer.stripForceFinalToolCalls(response(marker))
        assertEquals(ToolLoopFinalizer.FORCE_FINAL_PLACEHOLDER,
            ToolLoopFinalizer.stripForceFinalToolCalls(empty, true).single().toText())
    }

    private fun toolCall(id: String = "call-1") = UIMessagePart.ToolCall(
        toolCallId = id,
        toolName = "search_web",
        arguments = """{"query":"天气"}"""
    )

    private fun toolResult(id: String = "call-1") = UIMessagePart.ToolResult(
        toolName = "search_web",
        toolCallId = id,
        content = buildJsonObject { put("error", "blocked") },
        arguments = buildJsonObject { put("query", JsonPrimitive("天气")) }
    )

    // ------------------------------------------------------------------
    // stripForceFinalToolCalls：剥离最后一条 ASSISTANT 消息的 Tool Call
    // ------------------------------------------------------------------

    @Test
    fun `strips tool calls from last assistant message keeping text`() {
        val messages = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("你好"))),
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(
                    UIMessagePart.Text("正在查询"),
                    UIMessagePart.Reasoning(reasoning = "用户想问天气"),
                    toolCall()
                )
            )
        )
        val stripped = ToolLoopFinalizer.stripForceFinalToolCalls(messages, injectPlaceholderIfEmpty = true)

        val lastParts = stripped.last().parts
        assertEquals(2, lastParts.size)
        assertTrue(lastParts[0] is UIMessagePart.Text)
        assertTrue(lastParts[1] is UIMessagePart.Reasoning)
        assertTrue("no tool call may remain", lastParts.none { it is UIMessagePart.ToolCall })
        // 除最后一条外的消息原样保留
        assertEquals(messages.first(), stripped.first())
    }

    @Test
    fun `injects placeholder when only tool calls were produced`() {
        val messages = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("你好"))),
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(toolCall("call-a"), toolCall("call-b")))
        )
        val stripped = ToolLoopFinalizer.stripForceFinalToolCalls(messages, injectPlaceholderIfEmpty = true)

        val lastParts = stripped.last().parts
        assertEquals(1, lastParts.size)
        val placeholder = lastParts.single() as UIMessagePart.Text
        assertEquals(ToolLoopFinalizer.FORCE_FINAL_PLACEHOLDER, placeholder.text)
    }

    @Test
    fun `no placeholder injected mid stream`() {
        // 流式增量阶段（injectPlaceholderIfEmpty=false）：后续文本增量仍可能到达，
        // 过早注入会导致占位文本与真实回答重复
        val messages = listOf(
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(toolCall()))
        )
        val stripped = ToolLoopFinalizer.stripForceFinalToolCalls(messages)

        assertTrue(stripped.last().parts.isEmpty())
    }

    @Test
    fun `reasoning only counts as content and no placeholder injected`() {
        val messages = listOf(
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(toolCall(), UIMessagePart.Thinking(thinking = "思考"))
            )
        )
        val stripped = ToolLoopFinalizer.stripForceFinalToolCalls(messages, injectPlaceholderIfEmpty = true)

        val lastParts = stripped.last().parts
        assertEquals(1, lastParts.size)
        assertTrue(lastParts.single() is UIMessagePart.Thinking)
    }

    @Test
    fun `blank text does not count as content`() {
        val messages = listOf(
            UIMessage(
                role = MessageRole.ASSISTANT,
                parts = listOf(UIMessagePart.Text("   "), toolCall())
            )
        )
        val stripped = ToolLoopFinalizer.stripForceFinalToolCalls(messages, injectPlaceholderIfEmpty = true)

        val lastParts = stripped.last().parts
        assertEquals(1, lastParts.size)
        assertEquals(ToolLoopFinalizer.FORCE_FINAL_PLACEHOLDER, (lastParts.single() as UIMessagePart.Text).text)
    }

    @Test
    fun `message without tool calls returned as is`() {
        val messages = listOf(
            UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("你好"))),
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("回答")))
        )
        assertEquals(messages, ToolLoopFinalizer.stripForceFinalToolCalls(messages))
    }

    @Test
    fun `non assistant last message untouched`() {
        // FORCE_FINAL 请求发出前，最后一条消息是 TOOL 结果（非 ASSISTANT），必须原样保留
        val messages = listOf(
            UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("调用工具"))),
            UIMessage(role = MessageRole.TOOL, parts = listOf(toolResult()))
        )
        assertEquals(messages, ToolLoopFinalizer.stripForceFinalToolCalls(messages))
    }

    @Test
    fun `historical tool call pairing untouched only last message processed`() {
        val historical = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("第一步"), toolCall("call-1")))
        val toolMessage = UIMessage(role = MessageRole.TOOL, parts = listOf(toolResult("call-1")))
        val last = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(toolCall("call-2")))
        val messages = listOf(historical, toolMessage, last)

        val stripped = ToolLoopFinalizer.stripForceFinalToolCalls(messages, injectPlaceholderIfEmpty = true)

        // 历史配对（assistant tool call + tool result）不得被动
        assertEquals(historical, stripped[0])
        assertEquals(toolMessage, stripped[1])
        assertTrue("only last message stripped", stripped[2].parts.none { it is UIMessagePart.ToolCall })
    }

    @Test
    fun `empty messages returned as is`() {
        val empty = emptyList<UIMessage>()
        assertEquals(empty, ToolLoopFinalizer.stripForceFinalToolCalls(empty))
    }

    // ------------------------------------------------------------------
    // filterForbiddenCustomBody：FORCE_FINAL 阶段禁止 customBody 覆盖工具字段
    // ------------------------------------------------------------------

    @Test
    fun `filters all forbidden tool keys from custom body`() {
        val bodies = listOf(
            CustomBody("tools", buildJsonObject { put("hack", true) }),
            CustomBody("tool_choice", JsonPrimitive("auto")),
            CustomBody("tool_config", buildJsonObject { }),
            CustomBody("function_call", JsonPrimitive("auto")),
            CustomBody("functions", buildJsonObject { }),
            CustomBody("temperature", JsonPrimitive(0.7)),
            CustomBody("custom_field", JsonPrimitive("keep"))
        )
        val filtered = ToolLoopFinalizer.filterForbiddenCustomBody(bodies)

        assertEquals(setOf("temperature", "custom_field"), filtered.map { it.key }.toSet())
        assertTrue(filtered.none { it.key in ToolLoopFinalizer.FORBIDDEN_CUSTOM_BODY_KEYS })
    }

    @Test
    fun `empty custom body list returns as is`() {
        assertEquals(emptyList<CustomBody>(), ToolLoopFinalizer.filterForbiddenCustomBody(emptyList()))
    }

    @Test
    fun `forbidden keys cover all tool related request fields`() {
        assertEquals(
            setOf("tools", "tool_choice", "tool_config", "function_call", "functions"),
            ToolLoopFinalizer.FORBIDDEN_CUSTOM_BODY_KEYS
        )
    }
}
