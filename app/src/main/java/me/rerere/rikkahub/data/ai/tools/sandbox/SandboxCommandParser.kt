package me.rerere.rikkahub.data.ai.tools.sandbox

/**
 * sandbox_command 命令解析异常：message 直接面向模型，需包含原因与修正建议。
 */
class SandboxCommandException(message: String) : Exception(message)

/**
 * 解析后的沙盒命令。
 *
 * @param name 命令名（白名单命令，小写）
 * @param args 位置参数（引号已展开、转义已还原）
 * @param options 选项表：选项名（如 "-n" / "--lines"）→ 值；布尔选项值为空字符串。
 *   同一个选项多次出现时只保留最后一次（兼容单写选项用例）；需要区分顺序或重复
 *   出现的语义（如 find -o 多组 -name）请使用 [optionTokens]。
 * @param optionTokens 按出现顺序记录所有选项（名 → 值，布尔选项值为 null）。
 *   解析器不做去重，让执行器按教科书 CLI 语义自行解释（例如 find 的 `-name A -o -name B`）。
 * @param contentRest `--content=` 之后的原始剩余文本（write/append 专用，未做任何拆分）
 */
data class ParsedCommand(
    val name: String,
    val args: List<String>,
    val options: Map<String, String>,
    val optionTokens: List<Pair<String, String?>> = emptyList(),
    val contentRest: String? = null,
)

/**
 * sandbox_command 受控命令解析器（纯 Kotlin，无 Android / Shell 依赖，可 JVM 单测）。
 *
 * 设计原则（AGENTS.md 沙盒命令规范）：
 * - 只识别白名单命令与各命令声明的选项，未知命令 / 未知选项 / 缺值返回明确错误；
 * - 支持 '…' / "…" 引号与反斜杠转义，多行文本在引号内完整保留；
 * - write/append 的正文采用 `--content=` 边界：首次出现 `--content=` 之后的全部文本
 *   原样作为内容（含空格、引号、换行、Markdown），不再进入选项解析，避免长正文被
 *   Shell 式引号解析破坏；也兼容 `--content "…"`（单个 token）写法；
 * - 明确拒绝管道 / 重定向 / 命令串联 / 反引号 / 命令替换等 Shell 语法；
 * - 绝不把命令字符串拼接为 Shell 语句，解析结果只用于内部分发的结构化数据。
 */
object SandboxCommandParser {

    private data class OptionSpec(val takesValue: Boolean)

    /** 各命令支持的选项表（选项名 → 是否带值）。 */
    private val COMMAND_OPTIONS: Map<String, Map<String, OptionSpec>> = mapOf(
        "help" to emptyMap(),
        "ls" to mapOf("-R" to OptionSpec(false)),
        "find" to mapOf(
            "-name" to OptionSpec(true),
            "-type" to OptionSpec(true),
            "-o" to OptionSpec(false),
        ),
        "rg" to mapOf(
            "-n" to OptionSpec(false),
            "-i" to OptionSpec(false),
            "-l" to OptionSpec(false),
            "-A" to OptionSpec(true),
            "-B" to OptionSpec(true),
            "-C" to OptionSpec(true),
            "-g" to OptionSpec(true),
        ),
        "cat" to mapOf(
            "--lines" to OptionSpec(true),
            "--section" to OptionSpec(true),
        ),
        "mkdir" to emptyMap(),
        "mv" to emptyMap(),
        "rm" to emptyMap(),
        "stat" to emptyMap(),
        "tree" to mapOf(
            "-L" to OptionSpec(true),
            "--dirs-only" to OptionSpec(false),
        ),
        "cp" to emptyMap(),
        "replace" to mapOf(
            "--old" to OptionSpec(true),
            "--new" to OptionSpec(true),
        ),
        "write" to mapOf("--content" to OptionSpec(true)),
        "append" to mapOf("--content" to OptionSpec(true)),
        "convert" to mapOf("--format" to OptionSpec(true)),
        "batch" to emptyMap(),
    )

    /** 保留命令集合（供执行器 / help 校验）。 */
    val supportedCommands: Set<String> = COMMAND_OPTIONS.keys

    /** `--content=` 边界标记：write/append 内容参数的起点。 */
    private const val CONTENT_BOUNDARY = "--content="

    /**
     * 解析命令字符串。
     *
     * @throws SandboxCommandException 语法错误 / 未知命令 / 未知选项 / Shell 语法
     */
    fun parse(raw: String): ParsedCommand {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            throw SandboxCommandException("命令为空。可用命令：${supportedCommands.joinToString(" / ")}；输入 help 查看用法。")
        }
        val firstWord = trimmed.split(Regex("\\s+")).first().lowercase()
        if (firstWord == "help") {
            // help 特例：help、help rg 都是合法形式，无选项
            val tokens = tokenize(trimmed)
            if (tokens.size > 2) throw SandboxCommandException("help 只接受 0 或 1 个参数：help [命令名]")
            return ParsedCommand(
                name = "help",
                args = tokens.drop(1),
                options = emptyMap(),
            )
        }

        val name = trimmed.substringBefore(' ').substringBefore('\n').lowercase()
        val spec = COMMAND_OPTIONS[name]
            ?: throw SandboxCommandException(
                "未知命令「${name.take(40)}」。可用命令：${supportedCommands.joinToString(" / ")}；输入 help 查看用法。"
            )

        // write/append：优先按 `--content=` 边界切分（首次出现），边界后的文本原样作为内容
        val contentRest = if (name == "write" || name == "append") extractContentRest(trimmed) else null
        val head = if (contentRest != null) {
            trimmed.substring(0, trimmed.indexOf(CONTENT_BOUNDARY))
        } else {
            trimmed
        }

        // batch 特殊处理：首行是命令名，换行之后的所有内容作为子命令正文。
        // 不走 --content= 边界；多行子命令按行分隔，由执行器自行解析。
        if (name == "batch") {
            val newlineIdx = trimmed.indexOf('\n')
            val body = if (newlineIdx >= 0) {
                trimmed.substring(newlineIdx + 1).trim()
            } else {
                ""
            }
            return ParsedCommand(
                name = "batch",
                args = emptyList(),
                options = emptyMap(),
                optionTokens = emptyList(),
                contentRest = body.ifEmpty { null },
            )
        }

        val tokens = tokenize(head)
        if (tokens.isEmpty() || tokens[0].lowercase() != name) {
            // tokenize 后首 token 理论上与 name 一致；防御性校验（例如命令名本身含引号）
            throw SandboxCommandException("命令解析失败：无法识别命令名。")
        }

        val args = mutableListOf<String>()
        val options = mutableMapOf<String, String>()
        val optionTokens = mutableListOf<Pair<String, String?>>()
        var index = 1
        while (index < tokens.size) {
            val token = tokens[index]
            if (token.startsWith("-") && token.length > 1 && spec.containsKey(token)) {
                val optionSpec = spec[token]!!
                if (optionSpec.takesValue) {
                    if (token == "--content" && contentRest != null) {
                        // `--content=` 边界模式：值已在 contentRest，不消费后续 token
                        optionTokens += token to contentRest
                        index++
                        continue
                    }
                    val value = tokens.getOrNull(index + 1)
                        ?: throw SandboxCommandException("选项 $token 缺少参数值。输入 help ${name} 查看用法。")
                    options[token] = value
                    optionTokens += token to value
                    index += 2
                } else {
                    options[token] = ""
                    optionTokens += token to null
                    index++
                }
            } else if (token.startsWith("-") && token.length > 1) {
                if (token.contains("=")) {
                    // `--lines=20:50` 内联赋值形式
                    val inlineName = token.substringBefore("=")
                    val inlineSpec = spec[inlineName]
                    if (inlineSpec != null && inlineSpec.takesValue) {
                        val value = token.substringAfter("=")
                        options[inlineName] = value
                        optionTokens += inlineName to value
                        index++
                    } else {
                        throw unknownOption(token, name)
                    }
                } else if (token.startsWith("--")) {
                    // 长选项缺分隔符（如 --lines180:200）：明确报错并给出正确示例，
                    // 不做模糊长选项前缀匹配；剩余部分以 - 开头的视为独立未知选项
                    val known = spec.keys.firstOrNull {
                        it.startsWith("--") && token.startsWith(it) &&
                            token.length > it.length && !token.removePrefix(it).startsWith("-")
                    }
                    if (known != null) {
                        val rest = token.removePrefix(known)
                        throw SandboxCommandException(
                            "选项「${token.take(40)}」缺少分隔符：长选项与值之间需要空格或等号。" +
                                "正确写法：$known $rest 或 $known=$rest。"
                        )
                    }
                    throw unknownOption(token, name)
                } else {
                    // 未声明的短选项：按组合旗标 / 附值短选项解析（如 rg 的 -ni、-A6、-nA6）
                    val parts = splitShortCluster(token.drop(1), spec, name, token)
                    parts.forEach { part ->
                        when {
                            part.needsNextToken -> {
                                val value = tokens.getOrNull(index + 1)
                                    ?: throw SandboxCommandException("选项 ${part.option} 缺少参数值。输入 help $name 查看用法。")
                                options[part.option] = value
                                optionTokens += part.option to value
                            }
                            part.attachedValue != null -> {
                                options[part.option] = part.attachedValue
                                optionTokens += part.option to part.attachedValue
                            }
                            else -> {
                                options[part.option] = ""
                                optionTokens += part.option to null
                            }
                        }
                    }
                    index += if (parts.last().needsNextToken) 2 else 1
                }
            } else {
                args.add(token)
                index++
            }
        }

        return ParsedCommand(
            name = name,
            args = args,
            options = options,
            optionTokens = optionTokens,
            contentRest = contentRest,
        )
    }

    private fun unknownOption(token: String, command: String): SandboxCommandException =
        SandboxCommandException("未知选项「${token.take(40)}」。输入 help $command 查看该命令支持的选项。")

    /** 短选项组合解析结果中的一项：附值见 [attachedValue]；值在下一个 token 时 [needsNextToken] 为 true。 */
    private data class ShortClusterPart(
        val option: String,
        val attachedValue: String?,
        val needsNextToken: Boolean,
    )

    /**
     * 把短选项组合串（如 "nA6"）拆成声明的选项序列：
     * - 布尔选项逐个连写（-ni → -n、-i），不会被误判为带值选项；
     * - 带值选项吃掉组合串中剩余字符作为附值（-A6 → -A="6"，-nA6 → -n、-A="6"）；
     *   若带值选项位于末尾且无剩余字符，则值取下一个 token（等价分离写法）；
     * - 未声明的字符直接报错，不静默忽略。
     */
    private fun splitShortCluster(
        cluster: String,
        spec: Map<String, OptionSpec>,
        command: String,
        fullToken: String,
    ): List<ShortClusterPart> {
        val parts = mutableListOf<ShortClusterPart>()
        var i = 0
        while (i < cluster.length) {
            val option = "-${cluster[i]}"
            val optionSpec = spec[option]
            if (optionSpec == null) {
                throw SandboxCommandException(
                    "无法识别的选项「${fullToken.take(40)}」（短选项「$option」未声明或不支持组合）。" +
                        "布尔选项可连写（如 -ni），带值选项支持附值（如 -A6 等价 -A 6）。输入 help $command 查看该命令支持的选项。"
                )
            }
            if (optionSpec.takesValue) {
                val rest = cluster.substring(i + 1)
                return if (rest.isEmpty()) {
                    parts + ShortClusterPart(option, null, needsNextToken = true)
                } else {
                    parts + ShortClusterPart(option, rest, needsNextToken = false)
                }
            }
            parts += ShortClusterPart(option, null, needsNextToken = false)
            i++
        }
        return parts
    }

    /**
     * 提取 `--content=` 之后的原始内容（含换行 / 引号 / Markdown，只做末尾空白清理）。
     * 不存在边界标记时返回 null（由调用方决定是否回退到 token 形式 `--content "…"`）。
     */
    private fun extractContentRest(raw: String): String? {
        val idx = raw.indexOf(CONTENT_BOUNDARY)
        if (idx < 0) return null
        return raw.substring(idx + CONTENT_BOUNDARY.length).trimEnd().ifEmpty { null }
    }

    /**
     * 词法分析：空白分隔 token，支持 '…' / "…" 引号与反斜杠转义。
     * 拒绝未加引号的 Shell 控制字符（管道、重定向、串联、反引号、命令替换）。
     */
    private fun tokenize(raw: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var hasToken = false
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                inSingle -> {
                    if (c == '\'') inSingle = false else current.append(c)
                }
                inDouble -> {
                    when {
                        c == '\\' && i + 1 < raw.length -> {
                            // 双引号内仅转义 " \ $ 等特殊字符，其余反斜杠原样保留（贴近常见 Shell 语义）
                            val next = raw[i + 1]
                            if (next == '"' || next == '\\' || next == '$' || next == '`') {
                                current.append(next)
                                i++
                            } else {
                                current.append(c)
                            }
                        }
                        c == '"' -> inDouble = false
                        else -> current.append(c)
                    }
                }
                c == '\'' -> {
                    inSingle = true
                    hasToken = true
                }
                c == '"' -> {
                    inDouble = true
                    hasToken = true
                }
                c == '\\' && i + 1 < raw.length -> {
                    current.append(raw[i + 1])
                    hasToken = true
                    i++
                }
                c.isWhitespace() -> {
                    if (hasToken) {
                        tokens.add(current.toString())
                        current.setLength(0)
                        hasToken = false
                    }
                }
                c == '|' || c == ';' || c == '&' || c == '>' || c == '<' ->
                    throw SandboxCommandException(
                        "不支持管道、重定向或命令串联（「$c」）。sandbox_command 只执行单条命令，输入 help 查看支持的语法。"
                    )
                c == '`' ->
                    throw SandboxCommandException("不支持反引号命令替换。sandbox_command 只执行单条受控命令。")
                c == '$' && i + 1 < raw.length && raw[i + 1] == '(' ->
                    throw SandboxCommandException("不支持 $() 命令替换。sandbox_command 只执行单条受控命令。")
                else -> {
                    current.append(c)
                    hasToken = true
                }
            }
            i++
        }
        if (inSingle || inDouble) {
            throw SandboxCommandException("引号未闭合，请检查命令语法。")
        }
        if (hasToken) tokens.add(current.toString())
        return tokens
    }
}
