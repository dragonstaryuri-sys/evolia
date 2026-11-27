package me.rerere.rikkahub.data.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 工具活动展示信息提取（extractToolActivityInfo）的行为验证：
 * 只做安全的字段读取，取不到值一律返回 null，文案渲染交给 UI 层。
 */
class ToolActivityInfoTest {

    private fun info(toolName: String, vararg fields: Pair<String, String>) =
        extractToolActivityInfo(toolName, buildJsonObject { fields.forEach { (k, v) -> put(k, v) } })

    @Test
    fun `mcp gateway exposes inner tool name as param`() {
        val info = info("call_mcp_tool", "server_id" to "srv-1", "tool_name" to "get_weather")
        assertEquals("get_weather", info.param)
        assertNull(info.detail)
    }

    @Test
    fun `extension gateway accepts short and full tool id`() {
        // 模型可能只传拆开的 tool_id
        assertEquals(
            "pomodoro_start",
            info("call_extension_tool", "app_id" to "focus", "tool_id" to "pomodoro_start").param
        )
        // 也可能传目录里的 fullId `app_id:tool_id`
        assertEquals(
            "pomodoro_start",
            info("call_extension_tool", "tool_id" to "focus:pomodoro_start").param
        )
    }

    @Test
    fun `gateway without inner tool name yields no param`() {
        assertNull(info("call_mcp_tool").param)
        assertNull(info("call_extension_tool", "app_id" to "focus").param)
        // 「:」后为空不是合法的内层工具名
        assertNull(info("call_extension_tool", "tool_id" to "focus:").param)
    }

    @Test
    fun `search and fetch expose query and url as detail`() {
        assertEquals("kotlin coroutines", info("search_web", "query" to "  kotlin coroutines ").detail)
        assertEquals("https://example.com/a", info("fetch_url_content", "url" to "https://example.com/a").detail)
        // detail 与 param 互不串用
        assertNull(info("search_web", "query" to "x").param)
    }

    @Test
    fun `sandbox file tools expose path and image tool exposes prompt`() {
        for (tool in listOf("write_sandbox_file", "read_sandbox_file", "delete_sandbox_file")) {
            assertEquals("notes/a.txt", info(tool, "path" to "notes/a.txt").detail)
        }
        assertEquals("a cat", info("generate_image", "prompt" to "a cat").detail)
    }

    @Test
    fun `values are trimmed and truncated so the pill never overflows`() {
        val longName = "t".repeat(80)
        assertEquals(60, info("call_mcp_tool", "tool_name" to longName).param!!.length)

        val longQuery = "q".repeat(100)
        assertEquals(40, info("search_web", "query" to longQuery).detail!!.length)

        val longPrompt = "p".repeat(100)
        assertEquals(24, info("generate_image", "prompt" to longPrompt).detail!!.length)
    }

    @Test
    fun `blank, non-string and missing fields yield null`() {
        // 空白值
        assertNull(info("search_web", "query" to "   ").detail)
        // 非字符串（数字 / 布尔 / null / 嵌套对象）
        assertNull(extractToolActivityInfo("search_web", buildJsonObject { put("query", 42) }).detail)
        assertNull(extractToolActivityInfo("search_web", buildJsonObject { put("query", true) }).detail)
        assertNull(
            extractToolActivityInfo("search_web", buildJsonObject { put("query", JsonNull) }).detail
        )
        assertNull(
            extractToolActivityInfo(
                "call_mcp_tool",
                buildJsonObject { put("tool_name", buildJsonObject { put("x", "y") }) }
            ).param
        )
        // 字段名写错（模型幻觉出别的字段）时不乱取值
        assertNull(info("search_web", "q" to "kotlin").detail)
    }

    @Test
    fun `unknown tool or non-object args yield empty info`() {
        val empty = ToolActivityInfo()
        assertEquals(empty, info("some_future_tool", "query" to "x"))
        assertEquals(empty, extractToolActivityInfo("search_web", null))
        assertEquals(empty, extractToolActivityInfo("search_web", JsonNull))
        assertEquals(empty, extractToolActivityInfo("call_mcp_tool", JsonPrimitive("tool_name")))
        assertEquals(empty, extractToolActivityInfo("call_mcp_tool", JsonArray(emptyList())))
    }

    @Test
    fun `raw overload parses gateway args and tolerates broken json`() {
        val parsed = extractToolActivityInfoFromRaw(
            "call_mcp_tool",
            """{"server_id":"srv-1","tool_name":"get_weather","arguments":{"city":"北京"}}"""
        )
        assertEquals("get_weather", parsed.param)

        assertEquals(emptyInfo(), extractToolActivityInfoFromRaw("call_mcp_tool", "{not json"))
        assertEquals(emptyInfo(), extractToolActivityInfoFromRaw("call_extension_tool", ""))
    }

    @Test
    fun `raw overload skips parsing for non-gateway tools`() {
        // 非网关类工具即使参数是坏 JSON 也不解析（推导态胶囊每次重组都会调用）
        assertEquals(emptyInfo(), extractToolActivityInfoFromRaw("search_web", "{not json"))
        assertEquals(emptyInfo(), extractToolActivityInfoFromRaw("eval_python", ""))
    }

    private fun emptyInfo() = ToolActivityInfo()
}
