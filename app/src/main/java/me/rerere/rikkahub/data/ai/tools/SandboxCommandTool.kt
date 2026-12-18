package me.rerere.rikkahub.data.ai.tools

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.ai.tools.sandbox.SandboxCommandExecutor
import me.rerere.rikkahub.data.ai.tools.sandbox.SandboxCommandParser

/**
 * sandbox_command 的执行逻辑与文件组织策略（Tool 定义内联在 LocalTools.getPythonTools 中）。
 *
 * 设计要点（AGENTS.md 沙盒命令规范）：
 * - 单一入口：模型通过一个工具 + 模拟 CLI 命令字符串完成沙盒文件管理，替代原先
 *   list/read/write/delete 独立沙盒文件工具的文件部分，减少工具数量与常驻上下文占用；
 * - 沙盒绑定在工具内部完成（当前 assistantId → PythonSandbox 工作目录），
 *   模型无法通过命令参数指定其他 Assistant 的沙盒或绝对路径；
 * - 文件 I/O 全部在 Dispatchers.IO 执行；
 * - 命令解析与执行在纯 JVM 模块（data.ai.tools.sandbox 包），可 JVM 单测；
 * - 文件组织策略通过 [Tool.systemPrompt] 注入（见 [SANDBOX_FILE_ORGANIZATION_PROMPT]），
 *   仅在工具注册（PythonEngine 开启）时生效，不额外常驻上下文，不与既有 Prompt 机制重复；
 * - write/append 成功时透出 uri + markdown_link，延续原 write_sandbox_file 的下载能力。
 */
internal fun getSandboxCommandExecute(
    pythonSandbox: PythonSandbox,
    assistantId: Uuid,
): suspend (JsonElement) -> JsonElement = { args ->
    withContext(Dispatchers.IO) {
        val command = (args as? JsonObject)?.get("command")?.jsonPrimitive?.contentOrNull
        if (command.isNullOrBlank()) {
            buildJsonObject {
                put("success", false)
                put("output", "错误：缺少 command 参数。用法：{\"command\": \"ls chapters/\"}，输入 help 查看支持的命令。")
            }
        } else {
            logSandboxCommandDiagnostics(command)
            val converter = SandboxCommandExecutor.ImageConverter { src, dst ->
                pythonSandbox.convertImageToPng(src, dst)
            }
            val result = SandboxCommandExecutor(
                pythonSandbox.getWorkDir(assistantId),
                converter
            ).execute(command)
            buildJsonObject {
                put("success", result.success)
                put("output", result.output)
                result.writtenPath?.let { path ->
                    runCatching {
                        val uri = pythonSandbox.getFileUri(assistantId, path)
                        put("uri", uri.toString())
                        // 图片类产物（如 convert 转出的 png）用 ![](...) 图片语法，
                        // 让 agent 直接以图片预览形式回给用户；其他文件保持普通链接。
                        val isImage = path.substringAfterLast('.', "").lowercase() in
                            setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
                        val mdText = if (isImage) "![${path.substringAfterLast('/')}]($uri)" else "[$path]($uri)"
                        put("markdown_link", mdText)
                    }
                }
            }
        }
    }
}

// ------------------------------------------------------------- 诊断日志（空格缺失等格式问题定位用）

private const val LOG_TAG = "SandboxCommand"

/** 单条日志最大字符数，超出截断。 */
private const val LOG_COMMAND_MAX_CHARS = 300

/**
 * 日志脱敏：隐藏 --content= 之后的正文（不把完整文件内容写进日志），只保留长度信息。
 */
private fun redactContent(raw: String): String {
    val boundary = raw.indexOf("--content=")
    val safe = if (boundary >= 0) {
        raw.substring(0, boundary) + "--content=[正文 ${raw.length - boundary - "--content=".length} 字符已省略]"
    } else {
        raw
    }
    return if (safe.length > LOG_COMMAND_MAX_CHARS) {
        "${safe.take(LOG_COMMAND_MAX_CHARS)}…（共 ${safe.length} 字符）"
    } else {
        safe
    }
}

/**
 * 可视化转义：把换行 / 制表符 / 全角空格显形，便于对比原始输入与解析结果，
 * 定位「命令参数空格缺失」类问题（含模型偶发生成全角空格的情况）。
 */
private fun visualizeCommand(raw: String): String = raw
    .replace("\r\n", "\\r\\n")
    .replace("\r", "\\r")
    .replace("\n", "\\n")
    .replace("\t", "\\t")
    .replace("\u3000", "␣")

/**
 * 工具入口诊断日志（Debug 级）：原始 command → 转义可视化 → 解析结果（命令名/参数/选项）。
 * 通过对比原始输入与解析结果确认「空格缺失」出现在模型生成阶段还是解析阶段；
 * 原始输入已缺空格时不修改解析器猜测原意。
 */
private fun logSandboxCommandDiagnostics(command: String) {
    val safe = redactContent(command)
    Log.d(LOG_TAG, "sandbox_command raw: $safe")
    Log.d(LOG_TAG, "sandbox_command escaped: ${visualizeCommand(safe)}")
    runCatching { SandboxCommandParser.parse(command) }.fold(
        onSuccess = { cmd ->
            Log.d(
                LOG_TAG,
                "sandbox_command parsed: name=${cmd.name} args=${cmd.args} options=${cmd.options}" +
                    (cmd.contentRest?.let { " contentLen=${it.length}" } ?: "")
            )
        },
        onFailure = { e ->
            Log.d(LOG_TAG, "sandbox_command parse failed: ${e.message?.take(200)}")
        },
    )
}

/**
 * Agent 文件组织策略提示词（随 sandbox_command 注册注入，单一定义点）。
 *
 * 内容原则：区分普通文件模式与长期项目模式；先检索再读取；更新后维护索引；
 * 不强制模板、不为小任务过度拆分。
 */
internal const val SANDBOX_FILE_ORGANIZATION_PROMPT = """## 沙盒文件组织策略
你可以用 sandbox_command 在自己的专属沙盒中管理文件（输入 help 查看命令）。组织原则：

1. 先判断任务性质：
   - 普通文件模式（一次性交付、临时记录、简单备忘、规模较小的独立内容）：优先单文件管理，不必建目录，不要为了拆分而拆分。
   - 长期项目模式（长篇小说、持续研究、长期知识整理、多轮迭代且内容关联的项目）：主动规划目录结构，把章节、人物、时间线、设定等有明确边界的内容拆分为独立文件，并维护必要的索引/梗概/状态文件（如 story_index.md、story_summary.md、chapters/、characters/），避免把所有内容不断追加进一个巨大文件。目录结构服务于检索与维护，不要求所有项目套同一模板。
2. 引用、修改或延续已有内容前，先检索再读取：用 ls/find 了解结构 → 用 rg 定位关键词（如 rg -n -C 3 "关键词" chapters/）→ 必要时用 cat（--lines 行范围 / --section 标题）精读相关文件；不要无必要地读取全部文件，也不要仅凭搜索片段推断完整内容。
3. 新增或修改内容后，及时更新受影响的索引/梗概/状态文件；移动、删除文件时检查关联资料是否需要同步。
4. 新建文件或目录时，名称仅使用 ASCII 字符（英文字母、数字、_ - . ( ) 与空格），不要用中文命名——中文文件名生成链接时会产生超长编码导致链接失效。推荐英文语义命名，其次拼音（如 jinri_shoucang.md）；不合法的名称会被直接拒绝，不会自动转换。历史已有的中文文件可正常读取、搜索与管理，无需改名。
5. 搜索结果只是定位信息，不作为完整内容解读；完整理解、修改原文、继续创作时先读取相关原文。"""
