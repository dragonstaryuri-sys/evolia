package me.rerere.rikkahub.data.ai

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.data.extensions.development.DevOperationCatalog
import me.rerere.rikkahub.data.extensions.development.ExtensionDevTools
import me.rerere.rikkahub.data.extensions.development.parseDevArguments

/**
 * 工具执行活动的结构化展示信息（纯数据，不含文案）。
 *
 * 文案渲染统一由 UI 层（ToolActivityCopy.kt）按语言完成；本类只负责从
 * 工具名 + 参数 JSON 中提取「副标题信息」与「参数化文案的操作对象」。
 *
 * @param detail 副标题展示信息（如搜索词、URL、文件路径、生图 prompt），null 表示无
 * @param param 操作对象（如 MCP / 扩展的内层工具名），供 UI 层填充「调用「%s」…」句式
 */
data class ToolActivityInfo(
    val detail: String? = null,
    val param: String? = null,
)

/** 需要从参数里提取内层工具名的网关类工具。 */
private val GATEWAY_TOOL_NAMES = setOf("call_mcp_tool", "call_extension_tool", ExtensionDevTools.NAME)

/**
 * 从工具参数中提取活动展示信息（纯函数，不依赖 Android API，可 JVM 单测）。
 *
 * 仅做安全的字段读取：参数对象缺失 / 字段类型不符 / 空白值均返回 null，
 * 文本统一 trim 并截断，避免超长参数撑爆 ActivityPill 副标题行。
 */
fun extractToolActivityInfo(toolName: String, args: JsonElement?): ToolActivityInfo {
    val obj = args as? JsonObject ?: return ToolActivityInfo()
    return when (toolName) {
        ExtensionDevTools.NAME -> ToolActivityInfo(param = DevOperationCatalog.activityOperation(obj["op"]))
        // MCP / 扩展网关：展示模型实际调用的内层工具名
        "call_mcp_tool" -> ToolActivityInfo(param = obj.readTruncatedString("tool_name", 60))
        // 扩展 Tool ID 统一 `app_id:tool_id`；模型可能传 fullId 或拆开的 tool_id，
        // 取「:」后段两种情况都能得到内层工具标识
        "call_extension_tool" -> ToolActivityInfo(
            param = obj.readTruncatedString("tool_id", 60)
                ?.substringAfterLast(':')
                ?.takeIf { it.isNotBlank() }
        )
        "search_web" -> ToolActivityInfo(detail = obj.readTruncatedString("query", 40))
        "fetch_url_content" -> ToolActivityInfo(detail = obj.readTruncatedString("url", 40))
        "write_sandbox_file", "read_sandbox_file", "delete_sandbox_file" ->
            ToolActivityInfo(detail = obj.readTruncatedString("path", 40))
        // 统一沙盒命令工具：detail = 命令原文（截断），param = 子命令名（ls/find/rg/...）
        // 供 UI 层参数化文案「在沙盒中执行 %s…」使用
        "sandbox_command" -> {
            val command = obj.readTruncatedString("command", 40)
            ToolActivityInfo(
                detail = command,
                param = command?.split(Regex("\\s+"))?.firstOrNull { it.isNotBlank() && it != "help" && !it.startsWith("-") },
            )
        }
        "generate_image" -> ToolActivityInfo(detail = obj.readTruncatedString("prompt", 24))
        else -> ToolActivityInfo()
    }
}

/**
 * [extractToolActivityInfo] 的原始参数字符串版本，供只拿得到 ToolCall.arguments 的调用方使用。
 *
 * 非网关类工具不做 JSON 解析：推导态胶囊每次重组都会调用，避免无谓开销。
 * 参数不是合法 JSON 时静默返回空信息（真实执行入口会走各自的参数修复逻辑）。
 */
fun extractToolActivityInfoFromRaw(toolName: String, rawArguments: String): ToolActivityInfo {
    if (toolName !in GATEWAY_TOOL_NAMES) return ToolActivityInfo()
    if (toolName == ExtensionDevTools.NAME) return extractToolActivityInfo(toolName, parseDevArguments(rawArguments))
    val args = runCatching {
        JsonInstant.parseToJsonElement(rawArguments.ifBlank { "{}" })
    }.getOrNull()
    return extractToolActivityInfo(toolName, args)
}

/** 读取 JsonObject 中的字符串字段；非字符串 / 空白返回 null，并按 [maxLen] 截断。 */
private fun JsonObject.readTruncatedString(name: String, maxLen: Int): String? {
    val primitive = this[name] as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return primitive.content.trim().takeIf { it.isNotBlank() }?.take(maxLen)
}
