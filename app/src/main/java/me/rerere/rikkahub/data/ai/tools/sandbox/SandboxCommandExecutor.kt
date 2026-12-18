package me.rerere.rikkahub.data.ai.tools.sandbox

import java.io.File

/**
 * 单条命令执行结果。
 *
 * @param success 是否成功（失败时 [output] 含错误说明与修正建议）
 * @param output 面向模型的文本结果
 * @param writtenPath write/append 成功时被写入文件的沙盒内相对路径（供工具层生成下载链接）
 */
data class CommandResult(
    val success: Boolean,
    val output: String,
    val writtenPath: String? = null,
)

/**
 * sandbox_command 命令执行器（纯 JVM 文件操作，无 Android / Shell 依赖，可单测）。
 *
 * - 所有路径一律先经 [SandboxPathSecurity.resolve] 校验，统一沙盒边界与符号链接策略；
 * - 不执行任何 Shell / 外部进程，不实现管道、重定向与命令串联（解析层已拒绝）；
 * - 所有输出设上限，超限明确截断并提示继续定位的方式，不静默截断；
 * - 输出中的路径均为沙盒内相对路径。
 *
 * @param rootDir 沙盒根目录；构造时即规范化（canonical）。resolve 返回的是 canonical 路径，
 *   而 Android 上 filesDir 的原始路径与 canonical 路径可能写法不同（/data/user/0 与
 *   /data/data 是同一目录的符号链接两种形态），若混用，relativeTo 会产出 `../..` 垃圾前缀。
 */
class SandboxCommandExecutor(rawRootDir: File, private val imageConverter: ImageConverter? = null) {
    private val rootDir: File = rawRootDir.canonicalFile

    /**
     * 图片格式转换回调（由工具层注入 Android BitmapFactory 实现，保持 Executor 纯 JVM 可单测）。
     * 实现应解码 [src] 并编码为 [dst]（先写 .tmp 再 rename），返回是否成功；失败不得留下半成品 dst。
     */
    fun interface ImageConverter {
        fun convert(src: File, dst: File): Boolean
    }

    companion object {
        /** ls 单次列出的最大条目数（递归模式）。 */
        const val LS_MAX_ENTRIES = 2000

        /** find 返回的最大结果数。 */
        const val FIND_MAX_RESULTS = 200

        /** rg 返回的最大命中数。 */
        const val RG_MAX_MATCHES = 60

        /** rg 单侧上下文行数上限。 */
        const val RG_CONTEXT_MAX = 5

        /** rg 跳过的超大文件阈值（字节）。 */
        const val RG_MAX_FILE_BYTES = 1L * 1024 * 1024

        /** rg 单次搜索的时间预算（毫秒），防止恶意正则长时间占用线程。 */
        const val RG_TIME_BUDGET_MS = 5_000L

        /** cat 全文 / 行范围 / 章节读取的字符上限。 */
        const val CAT_MAX_CHARS = 20_000

        /** cat --lines 单次最大行数。 */
        const val CAT_MAX_LINES = 500

        /** 拒绝整读的超大文件阈值（字节）。 */
        const val CAT_MAX_FILE_BYTES = 2L * 1024 * 1024

        /** write/append 内容长度上限（字符），超限明确报错而非截断。 */
        const val WRITE_MAX_CONTENT_CHARS = 300_000

        /** mv 通配展开单参数匹配上限，超出要求缩小范围，防意外批量移动。 */
        const val MV_MAX_SOURCES = 200

        /** 二进制嗅探字节数。 */
        const val BINARY_SNIFF_BYTES = 8192

        /** batch 单次最多子命令数。 */
        const val BATCH_MAX_SUBCOMMANDS = 20

        /** batch 每条子命令输出截断字符数。 */
        const val BATCH_LINE_OUTPUT_LIMIT = 500

        /** batch 允许的子命令白名单（不允许 write/append/replace/convert，因 --content= 含换行会被按行切碎）。 */
        val BATCH_ALLOWED = setOf("mkdir", "cp", "mv", "rm", "find", "stat")

        /** cat 唯一文件名匹配的 walk 节点上限。 */
        const val CAT_FUZZY_WALK_LIMIT = 2000
    }

    /** 入口：解析并执行一条命令。 */
    fun execute(raw: String): CommandResult = try {
        val cmd = SandboxCommandParser.parse(raw)
        dispatch(cmd)
    } catch (e: SandboxCommandException) {
        CommandResult(success = false, output = "错误：${e.message}")
    } catch (e: SecurityException) {
        CommandResult(success = false, output = "错误：${e.message}")
    } catch (e: Exception) {
        CommandResult(success = false, output = "错误：命令执行失败（${e.javaClass.simpleName}: ${e.message?.take(200)}）。")
    }

    // ---------------------------------------------------------------- dispatch

    private fun dispatch(cmd: ParsedCommand): CommandResult = when (cmd.name) {
        "help" -> execHelp(cmd)
        "ls" -> execLs(cmd)
        "find" -> execFind(cmd)
        "rg" -> execRg(cmd)
        "cat" -> execCat(cmd)
        "mkdir" -> execMkdir(cmd)
        "mv" -> execMv(cmd)
        "rm" -> execRm(cmd)
        "stat" -> execStat(cmd)
        "tree" -> execTree(cmd)
        "cp" -> execCp(cmd)
        "replace" -> execReplace(cmd)
        "batch" -> execBatch(cmd)
        "write" -> execWrite(cmd, append = false)
        "append" -> execWrite(cmd, append = true)
        "convert" -> execConvert(cmd)
        else -> CommandResult(
            success = false,
            output = "错误：未知命令「${cmd.name}」。可用命令：${SandboxCommandParser.supportedCommands.joinToString(" / ")}",
        )
    }

    // ------------------------------------------------------------------- help

    private fun execHelp(cmd: ParsedCommand): CommandResult {
        val target = cmd.args.singleOrNull()
        if (target == null) {
            return CommandResult(success = true, output = SandboxCommandHelp.overview())
        }
        val detail = SandboxCommandHelp.forCommand(target)
        return if (detail != null) {
            CommandResult(success = true, output = detail)
        } else {
            CommandResult(
                success = false,
                output = "错误：未知命令「$target」。输入 help 查看全部支持的命令。",
            )
        }
    }

    // -------------------------------------------------------------------- ls

    private fun execLs(cmd: ParsedCommand): CommandResult {
        val recursive = cmd.options.containsKey("-R")
        val pathArg = cmd.args.singleOrNull() ?: cmd.args.firstOrNull() ?: "."
        if (cmd.args.size > 1) {
            return CommandResult(success = false, output = "错误：ls 最多接受 1 个目录参数。用法：ls [目录] [-R]")
        }
        val dir = SandboxPathSecurity.resolve(rootDir, pathArg)
        if (!dir.exists()) {
            return CommandResult(success = false, output = "错误：目录不存在：${rel(dir)}")
        }
        if (!dir.isDirectory) {
            return CommandResult(success = false, output = "错误：${rel(dir)} 不是目录。读取文件请用 cat。")
        }

        val entries = if (recursive) {
            dir.walkTopDown().filter { it != dir }.toList()
        } else {
            dir.listFiles()?.toList() ?: emptyList()
        }
        if (entries.isEmpty()) {
            return CommandResult(success = true, output = "${rel(dir)} 为空目录。")
        }

        val sorted = entries.sortedWith(
            compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() }
        )
        val truncated = sorted.size > LS_MAX_ENTRIES
        val shown = sorted.take(LS_MAX_ENTRIES)
        val baseForRel = if (recursive) rootDir else dir

        val lines = shown.map { file ->
            val displayPath = file.relativeTo(baseForRel).path.replace('\\', '/')
            if (file.isDirectory) "[DIR]  $displayPath/"
            else "       $displayPath  ${humanizeSize(file.length())}"
        }
        val dirCount = sorted.count { it.isDirectory }
        val fileCount = sorted.size - dirCount
        val summary = "共 ${sorted.size} 项（目录 $dirCount，文件 $fileCount）"
        val output = buildString {
            lines.forEach { appendLine(it) }
            if (truncated) appendLine("…（结果已截断：仅显示前 ${LS_MAX_ENTRIES} 项，可用更具体的子目录缩小范围）")
            append(summary)
        }
        return CommandResult(success = true, output = output)
    }

    // ------------------------------------------------------------------ find

    private fun execFind(cmd: ParsedCommand): CommandResult {
        val type = cmd.options["-type"]
        if (type != null && type !in setOf("f", "d")) {
            return CommandResult(success = false, output = "错误：-type 仅支持 f（文件）或 d（目录）。")
        }
        val positional = cmd.args
        if (positional.size > 1) {
            return CommandResult(success = false, output = "错误：find 最多接受 1 个路径参数。用法：find [路径] [-name 模式] [-type f|d] [-o ...]")
        }
        val start = SandboxPathSecurity.resolve(rootDir, positional.firstOrNull() ?: ".")
        if (!start.exists() || !start.isDirectory) {
            return CommandResult(success = false, output = "错误：目录不存在：${rel(start)}")
        }

        // 解析教科书写法 `find [path] [-name A] [-o -name B] [-type f|d]`：
        // - 顺序扫描 optionTokens，按 -o 切分成多个 name 组；
        // - 同一组内多个 -name 视为 AND（虽然 find 实际是 AND），跨组是 OR；
        // - -type 作用于整组（最后出现者生效）；简单实现够用，模型常见写法是
        //   `-name A -o -name B`，不需要括号语义。
        val nameGroups = mutableListOf<MutableList<String>>()
        var currentGroup = mutableListOf<String>()
        cmd.optionTokens.forEach { (name, value) ->
            when (name) {
                "-name" -> {
                    val v = value
                    if (!v.isNullOrEmpty()) currentGroup += v
                }
                "-o" -> {
                    if (currentGroup.isNotEmpty()) {
                        nameGroups += currentGroup
                        currentGroup = mutableListOf()
                    }
                }
                "-type" -> Unit // 已在上方统一校验
            }
        }
        if (currentGroup.isNotEmpty()) nameGroups += currentGroup
        val groupRegexes = nameGroups.map { patterns ->
            patterns.map { globToRegex(it) }
        }
        val anyNameFilter = groupRegexes.isNotEmpty()

        val matches = mutableListOf<File>()
        start.walkTopDown().filter { it != start }.forEach { file ->
            if (type == "f" && !file.isFile) return@forEach
            if (type == "d" && !file.isDirectory) return@forEach
            if (anyNameFilter) {
                val matched = groupRegexes.any { group ->
                    group.all { it.matches(file.name) }
                }
                if (!matched) return@forEach
            }
            matches.add(file)
        }
        if (matches.isEmpty()) {
            val nameDesc = if (anyNameFilter) {
                val flat = groupRegexes.flatten().map { it.toString() }.distinct().joinToString(" | ")
                "，-name 模式：$flat"
            } else ""
            val typeDesc = type?.let { "，-type $it" } ?: ""
            return CommandResult(success = true, output = "未找到匹配项（路径：${rel(start)}$nameDesc$typeDesc）。")
        }

        val sorted = matches.sortedBy { it.relativeTo(rootDir).path }
        val truncated = sorted.size > FIND_MAX_RESULTS
        val lines = sorted.take(FIND_MAX_RESULTS).map { file ->
            val displayPath = file.relativeTo(rootDir).path.replace('\\', '/')
            if (file.isDirectory) "$displayPath/"
            else "$displayPath (${humanizeSize(file.length())})"
        }
        val output = buildString {
            lines.forEach { appendLine(it) }
            if (truncated) appendLine("…（结果已截断：共 ${sorted.size} 项，仅显示前 ${FIND_MAX_RESULTS} 条，请用 -name / 更具体路径缩小范围）")
        }
        return CommandResult(success = true, output = output.trimEnd())
    }

    // -------------------------------------------------------------------- rg

    private data class RgMatch(
        val file: File,
        val lineNo: Int,
        val heading: String?,
        val contextLines: List<String>,
    )

    private fun execRg(cmd: ParsedCommand): CommandResult {
        if (cmd.args.isEmpty()) {
            return CommandResult(success = false, output = "错误：rg 缺少搜索模式。用法：rg [选项] <模式> [路径]")
        }
        if (cmd.args.size > 2) {
            return CommandResult(success = false, output = "错误：rg 最多接受 模式 + 路径 两个位置参数。用法：rg [选项] <模式> [路径]")
        }
        val pattern = cmd.args[0]
        val pathArg = cmd.args.getOrElse(1) { "." }
        val ignoreCase = cmd.options.containsKey("-i")
        val onlyFiles = cmd.options.containsKey("-l")
        val glob = cmd.options["-g"]
        if (pattern.length > 500) {
            return CommandResult(success = false, output = "错误：搜索模式过长（>500 字符），请缩短模式或改用更具体的路径。")
        }
        val regex = try {
            Regex(pattern, if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet())
        } catch (e: Exception) {
            return CommandResult(
                success = false,
                output = "错误：无效的正则表达式（${e.message?.take(160)}）。普通关键词可直接搜索；特殊字符需要转义。",
            )
        }
        val before = (cmd.options["-B"]?.toIntOrNull() ?: 0).coerceIn(0, RG_CONTEXT_MAX)
        val after = (cmd.options["-A"]?.toIntOrNull() ?: 0).coerceIn(0, RG_CONTEXT_MAX)
        val both = cmd.options["-C"]?.toIntOrNull()?.coerceIn(0, RG_CONTEXT_MAX)
        val ctxBefore = both ?: before
        val ctxAfter = both ?: after
        val globRegex = glob?.let { globToRegex(it) }

        val start = SandboxPathSecurity.resolve(rootDir, pathArg)
        if (!start.exists()) {
            return CommandResult(success = false, output = "错误：搜索路径不存在：${rel(start)}")
        }

        val deadline = System.currentTimeMillis() + RG_TIME_BUDGET_MS
        val matches = mutableListOf<RgMatch>()
        var scannedFiles = 0
        var timedOut = false

        fun scanFile(file: File) {
            if (matches.size >= RG_MAX_MATCHES) return
            if (System.currentTimeMillis() > deadline) {
                timedOut = true
                return
            }
            if (file.length() == 0L || file.length() > RG_MAX_FILE_BYTES) return
            if (globRegex != null && !globRegex.matches(file.name)) return
            if (isBinary(file)) return
            scannedFiles++
            val lines = readTextLines(file)
            val isMarkdown = file.extension.lowercase() == "md"
            var lastHeading: String? = null
            lines.forEachIndexed { idx, line ->
                if (isMarkdown) parseMdHeading(line)?.let { lastHeading = it }
                if (regex.containsMatchIn(line)) {
                    val lo = (idx - ctxBefore).coerceAtLeast(0)
                    val hi = (idx + ctxAfter).coerceAtMost(lines.size - 1)
                    matches.add(
                        RgMatch(
                            file = file,
                            lineNo = idx + 1,
                            heading = lastHeading?.takeIf { isMarkdown },
                            contextLines = lines.subList(lo, hi + 1),
                        )
                    )
                    if (matches.size >= RG_MAX_MATCHES) return@forEachIndexed
                }
            }
        }

        if (start.isFile) {
            // 支持对单个文件直接搜索（显式指定，隐藏文件过滤不适用）
            scanFile(start)
        } else {
            start.walkTopDown()
                .filter { it.isFile }
                // 跳过隐藏目录/文件（相对 start 之下以 . 开头的段，如 .matplotlib 缓存）；
                // start 自身位于隐藏目录内时不受影响（显式指定的搜索范围）
                .filter { file -> file.relativeTo(start).path.split('/').none { it.startsWith(".") } }
                .sortedBy { it.relativeTo(rootDir).path }
                .forEach { scanFile(it) }
        }

        if (matches.isEmpty()) {
            val hint = buildString {
                append("无匹配结果（模式：${pattern.take(60)}，扫描文件 $scannedFiles 个）。")
                append("可尝试：扩大搜索路径、检查关键词拼写、用 -i 忽略大小写。")
            }
            return CommandResult(success = true, output = hint)
        }

        // `-l` (files-with-matches)：只输出命中的文件路径，不展示行内容/上下文，
        // 与 ripgrep 真实 flag 对齐。上下文参数在 -l 模式下无意义，直接忽略。
        if (onlyFiles) {
            val files = matches.map { it.file }.distinctBy { it.canonicalPath }
            val truncated = timedOut || files.size >= RG_MAX_MATCHES
            val output = buildString {
                appendLine("${files.size} files match${if (truncated) " (已截断)" else ""}")
                files.forEach { f ->
                    appendLine(f.relativeTo(rootDir).path.replace('\\', '/'))
                }
                if (truncated) {
                    appendLine("…（达到上限 $RG_MAX_MATCHES 个文件，可缩小路径或用 -g 过滤）")
                }
            }
            return CommandResult(success = true, output = output.trimEnd())
        }

        val truncated = timedOut || matches.size >= RG_MAX_MATCHES
        val output = buildString {
            appendLine("Search results: ${matches.size} matches${if (truncated) " (已截断)" else ""}")
            appendLine()
            matches.forEachIndexed { i, m ->
                appendLine("File: ${m.file.relativeTo(rootDir).path.replace('\\', '/')}")
                m.heading?.let { appendLine("Heading: $it") }
                appendLine("Line: ${m.lineNo}")
                appendLine()
                m.contextLines.forEach { appendLine(it.trimEnd('\r')) }
                if (i != matches.size - 1) {
                    appendLine()
                    appendLine("---")
                    appendLine()
                }
            }
            if (timedOut) {
                appendLine("…（搜索超时截断，仅保留前 ${matches.size} 条命中；请缩小路径或用 -g 过滤文件）")
            } else if (matches.size >= RG_MAX_MATCHES) {
                appendLine("…（命中数达到上限 ${RG_MAX_MATCHES}，已截断；建议：更具体的关键词、缩小搜索路径或用 -g 过滤文件）")
            }
            appendLine()
            append("提示：搜索结果仅用于定位，修改原文或理解完整内容前请用 cat 精读相关文件 / 章节。")
        }
        return CommandResult(success = true, output = output)
    }

    // ------------------------------------------------------------------- cat

    private fun execCat(cmd: ParsedCommand): CommandResult {
        val linesOpt = cmd.options["--lines"]
        val sectionOpt = cmd.options["--section"]
        if (linesOpt != null && sectionOpt != null) {
            return CommandResult(success = false, output = "错误：--lines 与 --section 一次只能使用一种。")
        }
        val pathArg = cmd.args.singleOrNull()
            ?: return CommandResult(success = false, output = "错误：cat 需要 1 个文件路径参数。用法：cat <文件> [--lines a:b] [--section \"标题\"]")
        var file = SandboxPathSecurity.resolve(rootDir, pathArg)
        var resolvedViaFuzzy = false
        if (!file.exists()) {
            // 唯一文件名匹配：basename 精确相等，仅 1 个结果时自动读取
            val candidates = fuzzyBasenameSearch(file.name)
                ?: return CommandResult(success = false, output = "错误：路径不存在且搜索超限（> $CAT_FUZZY_WALK_LIMIT 节点）：${rel(file)}。请用 find 定位。")
            return when (candidates.size) {
                0 -> CommandResult(success = false, output = "错误：文件不存在：${rel(file)}。可用 find / ls 确认路径。")
                1 -> {
                    file = candidates[0]
                    resolvedViaFuzzy = true
                    // 继续走下面的常规读取流程
                    catDispatch(file, linesOpt, sectionOpt, resolvedViaFuzzy = true)
                }
                else -> {
                    val list = candidates.joinToString("\n") { "  - ${rel(it)}" }
                    CommandResult(
                        success = false,
                        output = "路径不存在：${rel(file)}。找到 ${candidates.size} 个同名文件，请指定完整路径：\n$list",
                    )
                }
            }
        }
        return catDispatch(file, linesOpt, sectionOpt, resolvedViaFuzzy = resolvedViaFuzzy)
    }

    private fun catDispatch(
        file: File,
        linesOpt: String?,
        sectionOpt: String?,
        resolvedViaFuzzy: Boolean,
    ): CommandResult {
        if (!file.isFile) {
            return CommandResult(success = false, output = "错误：${rel(file)} 是目录，cat 只能读取文件。列出目录请用 ls 或 tree。")
        }
        if (file.length() > CAT_MAX_FILE_BYTES) {
            return CommandResult(
                success = false,
                output = "错误：文件过大（${humanizeSize(file.length())}），请用 --lines 分段读取。",
            )
        }
        if (isBinary(file)) {
            return CommandResult(success = false, output = "错误：${rel(file)} 是二进制文件，仅支持文本读取。")
        }
        val lines = readTextLines(file)
        val result = when {
            sectionOpt != null -> catSection(file, lines, sectionOpt)
            linesOpt != null -> catLineRange(file, lines, linesOpt)
            else -> catFull(file, lines)
        }
        // 唯一匹配自动读取时，在结果首行追加「实际读取路径」标注，避免模型误以为它给的路径生效了
        return if (resolvedViaFuzzy) {
            result.copy(output = "（通过文件名匹配读取）实际路径：${rel(file)}\n${result.output}")
        } else {
            result
        }
    }

    /** basename 精确相等搜索（不递归超过 [CAT_FUZZY_WALK_LIMIT] 节点）。 */
    private fun fuzzyBasenameSearch(basename: String): List<File>? {
        val matches = mutableListOf<File>()
        var nodes = 0
        var truncated = false
        rootDir.walkTopDown().forEach { f ->
            if (truncated) return@forEach
            nodes++
            if (nodes > CAT_FUZZY_WALK_LIMIT) {
                truncated = true
                return@forEach
            }
            if (f.isFile && f.name == basename) matches += f
        }
        if (truncated) return null
        return matches
    }

    private fun catFull(file: File, lines: List<String>): CommandResult {
        val text = lines.joinToString("\n")
        val totalChars = text.length
        if (totalChars <= CAT_MAX_CHARS) {
            return CommandResult(
                success = true,
                output = "File: ${rel(file)} (${lines.size} 行)\n\n$text",
            )
        }
        // 不静默截断：明确标注截断位置与后续读取方式
        var acc = 0
        var cutLines = 0
        for (line in lines) {
            if (acc + line.length + 1 > CAT_MAX_CHARS) break
            acc += line.length + 1
            cutLines++
        }
        val shown = lines.take(cutLines).joinToString("\n")
        return CommandResult(
            success = true,
            output = "File: ${rel(file)} (${lines.size} 行，${humanizeSize(file.length())})\n\n" +
                "$shown\n\n…（已截断：仅显示前 $cutLines 行 / $CAT_MAX_CHARS 字符，共 ${lines.size} 行）" +
                "\n请用 --lines 起始:结束 或 --section \"标题\" 继续读取。",
        )
    }

    private fun catLineRange(file: File, lines: List<String>, spec: String): CommandResult {
        val m = Regex("""^(\d+):(\d+)$""").matchEntire(spec.trim())
            ?: return CommandResult(
                success = false,
                output = "错误：--lines 格式应为 起始:结束（如 --lines 20:50，行号从 1 开始且含端点）。",
            )
        val from = m.groupValues[1].toInt()
        val to = m.groupValues[2].toInt()
        if (from < 1 || to < from) {
            return CommandResult(success = false, output = "错误：--lines 行范围无效（要求 1 ≤ 起始 ≤ 结束）。")
        }
        val total = lines.size
        if (from > total) {
            return CommandResult(
                success = false,
                output = "错误：行范围超出文件（文件共 $total 行，请求从第 $from 行开始）。可用 cat 全文查看总行数。",
            )
        }
        val end = to.coerceAtMost(total)
        if (end - from + 1 > CAT_MAX_LINES) {
            return CommandResult(
                success = false,
                output = "错误：单次最多读取 $CAT_MAX_LINES 行（请求 ${end - from + 1} 行），请缩小范围分次读取。",
            )
        }
        val body = lines.subList(from - 1, end).joinToString("\n")
        val truncatedNote = if (body.length > CAT_MAX_CHARS) {
            val cut = body.take(CAT_MAX_CHARS)
            "\n\n…（内容超过 $CAT_MAX_CHARS 字符已截断，请进一步缩小行范围）"
        } else body
        val note = if (to > total) "（文件共 $total 行，结束行已调整为 $total）" else ""
        return CommandResult(
            success = true,
            output = "File: ${rel(file)}\nLines: $from-$end $note\n\n$truncatedNote",
        )
    }

    private fun catSection(file: File, lines: List<String>, title: String): CommandResult {
        return when (val match = SandboxMarkdownSection.locate(lines, title)) {
            is SandboxMarkdownSection.Match.Found -> {
                val body = match.content.joinToString("\n")
                val truncatedBody = if (body.length > CAT_MAX_CHARS) {
                    body.take(CAT_MAX_CHARS) + "\n\n…（章节内容超过 $CAT_MAX_CHARS 字符已截断，可用 --lines 读取该章节剩余部分）"
                } else body
                CommandResult(
                    success = true,
                    output = "File: ${rel(file)}\n" +
                        "Section: ${match.heading.text} (level ${match.heading.level}, 第 ${match.heading.lineNo}-${match.endLineNo} 行)\n\n" +
                        truncatedBody,
                )
            }
            is SandboxMarkdownSection.Match.Ambiguous -> CommandResult(
                success = true,
                output = buildString {
                    appendLine("标题「${title.trim()}」出现 ${match.candidates.size} 次：")
                    match.candidates.forEach {
                        appendLine("  - 第 ${it.lineNo} 行 (level ${it.level})")
                    }
                    append("请结合上下文确认目标章节；不同章节内容相同时可改用 --lines 行范围读取。")
                },
            )
            SandboxMarkdownSection.Match.NotFound -> CommandResult(
                success = false,
                output = "错误：未找到标题「${title.trim()}」。可先 cat 全文或用 rg 搜索标题关键词确认标题文本。",
            )
        }
    }

    // ----------------------------------------------------------------- mkdir

    private fun execMkdir(cmd: ParsedCommand): CommandResult {
        if (cmd.args.isEmpty()) {
            return CommandResult(
                success = false,
                output = "错误：mkdir 需要至少 1 个目录路径参数，多个目录用空格分隔。用法：mkdir <目录1> [目录2] ...",
            )
        }
        val lines = mutableListOf<String>()
        var failed = false
        cmd.args.forEach { raw ->
            val dir = runCatching {
                val d = SandboxPathSecurity.resolve(rootDir, raw)
                // 新建目录名遵循 ASCII 命名规范；已存在的段（历史中文目录）不受影响
                SandboxFileNameRule.validateNewSegments(rootDir, d)
                d
            }.getOrElse { e ->
                failed = true
                lines += "错误：${e.message}"
                return@forEach
            }
            when {
                dir.isDirectory -> lines += "已存在：${rel(dir)}"
                dir.exists() -> {
                    failed = true
                    lines += "错误：${rel(dir)} 已存在且是文件，无法创建同名目录。"
                }
                dir.mkdirs() && dir.isDirectory -> lines += "已创建：${rel(dir)}（含必要父目录）"
                else -> {
                    failed = true
                    lines += "错误：目录创建失败：${rel(dir)}"
                }
            }
        }
        return CommandResult(success = !failed, output = lines.joinToString("\n"))
    }

    // -------------------------------------------------------------------- mv

    /**
     * mv 语义（对齐标准 CLI）：
     * - `mv a b`：b 不存在 → 重命名；b 是目录 → 并入该目录（b/a）；b 是文件 → 拒绝覆盖；
     * - `mv a b c dir/`（多源）：dir 必须是已存在目录，逐个并入；
     * - 源参数支持 basename 通配符（`*` / `?`，仅匹配所在目录一层，不支持 `**` 递归）；
     * - 源只能是文件（不支持移动目录），单个失败不阻断其余移动。
     */
    private fun execMv(cmd: ParsedCommand): CommandResult {
        if (cmd.args.size < 2) {
            return CommandResult(
                success = false,
                output = "错误：mv 需要至少源路径与目标路径 2 个参数。用法：mv <源文件...> <目标路径>（支持通配符与多源）",
            )
        }
        val sourceRaws = cmd.args.dropLast(1)
        val dstRaw = cmd.args.last()
        val hasGlob = sourceRaws.any { '*' in it || '?' in it }

        // 单个字面量源：重命名 / 并入目录 / 拒绝覆盖
        if (cmd.args.size == 2 && !hasGlob) {
            return execMvSingle(sourceRaws.first(), dstRaw)
        }

        // 多源 / 通配：目标必须是已存在目录
        val dst = SandboxPathSecurity.resolve(rootDir, dstRaw)
        if (!dst.isDirectory) {
            val reason = if (dst.exists()) {
                "目标不是目录"
            } else {
                "目标目录不存在（可先 mkdir）"
            }
            return CommandResult(
                success = false,
                output = "错误：多文件移动要求目标为已存在的目录：${rel(dst)}（$reason）。",
            )
        }

        val lines = mutableListOf<String>()
        var failed = false
        val moves = expandMvSources(sourceRaws, onIssue = { issue ->
            failed = true
            lines += issue
        })
        moves.forEach { src ->
            if (!src.exists()) {
                failed = true
                lines += "错误：源文件不存在：${rel(src)}"
                return@forEach
            }
            if (src.isDirectory) {
                failed = true
                lines += "错误：跳过目录（仅支持移动文件）：${rel(src)}"
                return@forEach
            }
            val target = File(dst, src.name)
            if (target.exists()) {
                failed = true
                lines += "错误：目标已存在，拒绝覆盖：${rel(target)}"
                return@forEach
            }
            if (src.canonicalPath == target.canonicalPath) {
                lines += "跳过（源与目标相同）：${rel(src)}"
                return@forEach
            }
            val (ok, message) = doMove(src, target)
            lines += message
            if (!ok) failed = true
        }
        val movedCount = lines.count { it.startsWith("已移动") || it.startsWith("已重命名") }
        val summary = "共移动 ${movedCount}/${moves.size} 个文件到 ${rel(dst)}"
        return CommandResult(success = !failed, output = "$summary\n${lines.joinToString("\n")}")
    }

    /** 单源移动：目标不存在 → 重命名；目标是目录 → 并入；目标是文件 → 拒绝覆盖。 */
    private fun execMvSingle(srcRaw: String, dstRaw: String): CommandResult {
        // 路径安全校验先行：源/目标任一非法（越界、绝对路径、..）都优先报路径错误
        val src = SandboxPathSecurity.resolve(rootDir, srcRaw)
        val dst = SandboxPathSecurity.resolve(rootDir, dstRaw)
        if (!src.exists()) {
            return CommandResult(success = false, output = "错误：源文件不存在：${rel(src)}")
        }
        if (src.isDirectory) {
            return CommandResult(success = false, output = "错误：仅支持移动/重命名文件，不支持目录：${rel(src)}")
        }
        if (dst.exists() && !dst.isDirectory) {
            return CommandResult(
                success = false,
                output = "错误：目标已存在，拒绝覆盖：${rel(dst)}。请先确认或改用其他目标名。",
            )
        }
        val finalDst = if (dst.isDirectory) {
            // 标准 CLI 行为：目标是目录时并入该目录
            File(dst, src.name)
        } else {
            dst
        }
        if (!dst.isDirectory) {
            // 重命名：目标路径中新出现的段须符合 ASCII 命名规范
            // （中文改英文/拼音合法；英文改中文拒绝；并入已有目录沿用源名，不校验）
            SandboxFileNameRule.validateNewSegments(rootDir, finalDst)
        }
        if (src.canonicalPath == finalDst.canonicalPath) {
            return CommandResult(success = true, output = "源与目标相同，无需移动：${rel(src)}")
        }
        if (finalDst.exists()) {
            return CommandResult(
                success = false,
                output = "错误：目标已存在，拒绝覆盖：${rel(finalDst)}。请先确认或改用其他目标名。",
            )
        }
        val (ok, message) = doMove(src, finalDst)
        return CommandResult(success = ok, output = message)
    }

    /**
     * 展开源参数为待移动文件列表：字面量路径直接解析；含 `*` / `?` 的参数按所在目录
     * 做 basename 通配匹配（仅文件、按名称排序、单参数上限 [MV_MAX_SOURCES]）。
     * 展开过程中的问题（路径非法 / 无匹配 / 超上限）通过 [onIssue] 上报，不中断整体。
     */
    private fun expandMvSources(
        sourceRaws: List<String>,
        onIssue: (String) -> Unit
    ): List<File> {
        val moves = mutableListOf<File>()
        sourceRaws.forEach { raw ->
            if ('*' in raw || '?' in raw) {
                val matches = expandGlobFiles(raw)
                when {
                    matches.isEmpty() -> onIssue("错误：未找到匹配文件：$raw")
                    matches.size > MV_MAX_SOURCES -> onIssue(
                        "错误：「$raw」匹配 ${matches.size} 个文件，超出单次上限 $MV_MAX_SOURCES，请缩小匹配范围。"
                    )
                    else -> moves += matches
                }
            } else {
                val file = runCatching { SandboxPathSecurity.resolve(rootDir, raw) }.getOrElse { e ->
                    onIssue("错误：${e.message}")
                    return@forEach
                }
                moves += file
            }
        }
        return moves
    }

    /** basename 通配展开：仅匹配一层目录内的文件，按名称排序并截断到上限。 */
    private fun expandGlobFiles(pattern: String): List<File> {
        if ("**" in pattern) return emptyList()
        val dirPart = pattern.substringBeforeLast('/', missingDelimiterValue = "")
        val basePattern = pattern.substringAfterLast('/')
        val parent = if (dirPart.isEmpty() || dirPart == "." || dirPart == "./") {
            rootDir
        } else {
            runCatching { SandboxPathSecurity.resolve(rootDir, dirPart.trimEnd('/')) }.getOrNull()
                ?: return emptyList()
        }
        if (!parent.isDirectory) return emptyList()
        val regex = globToRegex(basePattern)
        return parent.listFiles()
            ?.filter { it.isFile && regex.matches(it.name) }
            ?.sortedBy { it.name }
            ?.take(MV_MAX_SOURCES)
            ?: emptyList()
    }

    /** 执行移动：renameTo 优先，跨文件系统等情况复制后删除源；任一步失败清理目标。 */
    private fun doMove(src: File, dst: File): Pair<Boolean, String> {
        dst.parentFile?.let { parent ->
            SandboxPathSecurity.ensureInside(rootDir, parent)
            parent.mkdirs()
        }
        val moved = src.renameTo(dst)
        if (!moved) {
            // renameTo 跨文件系统等情况的兜底：复制后删除源
            try {
                src.copyTo(dst, overwrite = false)
                if (!src.delete()) {
                    dst.delete()
                    return false to "错误：移动失败（目标已清理，源文件保留）：${rel(src)}"
                }
            } catch (e: Exception) {
                dst.delete()
                return false to "错误：移动失败（${errDetail(e)}），源文件保留：${rel(src)}"
            }
        }
        val action = if (src.parent == dst.parent) "已重命名" else "已移动"
        return true to "$action：${rel(src)} → ${rel(dst)}"
    }

    // -------------------------------------------------------------------- rm

    private fun execRm(cmd: ParsedCommand): CommandResult {
        val pathArg = cmd.args.singleOrNull()
            ?: return CommandResult(success = false, output = "错误：rm 需要 1 个文件路径参数（第一阶段不支持删除目录）。用法：rm <文件>")
        val file = SandboxPathSecurity.resolve(rootDir, pathArg)
        SandboxPathSecurity.ensureNotRoot(rootDir, file)
        if (!file.exists()) {
            return CommandResult(success = false, output = "错误：文件不存在：${rel(file)}")
        }
        if (file.isDirectory) {
            return CommandResult(success = false, output = "错误：${rel(file)} 是目录，第一阶段仅支持删除文件，不支持递归删除。")
        }
        val ok = file.delete()
        return if (ok) {
            CommandResult(success = true, output = "已删除：${rel(file)}")
        } else {
            CommandResult(success = false, output = "错误：删除失败：${rel(file)}")
        }
    }

    // ---------------------------------------------------------- write/append

    private fun execWrite(cmd: ParsedCommand, append: Boolean): CommandResult {
        val pathArg = cmd.args.singleOrNull()
            ?: return CommandResult(
                success = false,
                output = "错误：${cmd.name} 需要 1 个文件路径参数。用法：${cmd.name} <文件> --content=正文",
            )
        val content = cmd.contentRest ?: cmd.options["--content"]
        if (content.isNullOrEmpty()) {
            return CommandResult(
                success = false,
                output = "错误：${cmd.name} 缺少内容。请使用 ${cmd.name} <文件> --content=正文（边界后的全部文本作为内容，支持多行）。",
            )
        }
        if (content.length > WRITE_MAX_CONTENT_CHARS) {
            return CommandResult(
                success = false,
                output = "错误：内容过长（${content.length} 字符，上限 $WRITE_MAX_CONTENT_CHARS）。请分段写入或先写入骨架再 append 补充。",
            )
        }
        val file = SandboxPathSecurity.resolve(rootDir, pathArg)
        // 新建文件（含父目录）遵循 ASCII 命名规范；覆盖/追加历史中文文件不受影响
        SandboxFileNameRule.validateNewSegments(rootDir, file)
        val existed = file.exists()
        if (existed && file.isDirectory) {
            return CommandResult(success = false, output = "错误：${rel(file)} 是目录，无法写入文件。")
        }
        file.parentFile?.let { parent ->
            SandboxPathSecurity.ensureInside(rootDir, parent)
            parent.mkdirs()
        }
        try {
            if (append) {
                if (existed) file.appendText(content) else file.writeText(content)
            } else {
                file.writeText(content)
            }
        } catch (e: Exception) {
            return CommandResult(success = false, output = "错误：写入失败（${errDetail(e)}）：${rel(file)}")
        }
        val action = when {
            append && existed -> "已追加 ${content.length} 字符到 ${rel(file)}（现 ${file.length()} 字节）"
            append -> "已创建 ${rel(file)}（${content.length} 字符）"
            existed -> "已覆盖写入 ${rel(file)}（${content.length} 字符）"
            else -> "已创建 ${rel(file)}（${content.length} 字符）"
        }
        return CommandResult(success = true, output = action, writtenPath = rel(file))
    }

    // ----------------------------------------------------------------- convert

    private fun execConvert(cmd: ParsedCommand): CommandResult {
        val srcArg = cmd.args.singleOrNull()
            ?: return CommandResult(
                success = false,
                output = "错误：convert 需要 1 个文件路径参数。用法：convert <源文件> [--format png]",
            )
        val format = cmd.options["--format"]?.lowercase() ?: "png"
        if (format != "png") {
            return CommandResult(
                success = false,
                output = "错误：目前 convert 仅支持 --format png（webp → png）。请求的格式「$format」暂不支持。",
            )
        }
        val converter = imageConverter
            ?: return CommandResult(
                success = false,
                output = "错误：当前环境不支持图片转换（未注入 ImageConverter）。",
            )
        val src = SandboxPathSecurity.resolve(rootDir, srcArg)
        if (!src.exists() || !src.isFile) {
            return CommandResult(success = false, output = "错误：源文件不存在：${rel(src)}")
        }
        // 源已是 png → 跳过
        if (src.extension.lowercase() == "png") {
            return CommandResult(
                success = true,
                output = "${rel(src)} 已是 png 格式，无需转换。",
            )
        }
        // 输出文件名：<stem>_converted.png，重名追加序号
        val stem = src.nameWithoutExtension
        val desiredName = "${stem}_converted.png"
        if (!SandboxFileNameRule.isValidSegment(desiredName)) {
            // 转换产物是新文件名，须符合 ASCII 命名规范（源文件名含非 ASCII 时产物名同样不合法）
            return CommandResult(
                success = false,
                output = "错误：转换产物「$desiredName」命名不合法（源文件名含中文或非 ASCII 字符）。\n" +
                    SandboxFileNameRule.ERROR_HINT +
                    "\n可先用 mv 将源文件重命名为英文/拼音后再转换，例如：mv ${rel(src)} converted.webp",
            )
        }
        val target = nextUniqueFile(src.parentFile, desiredName)
        val ok = try {
            converter.convert(src, target)
        } catch (e: Exception) {
            target.delete()
            return CommandResult(
                success = false,
                output = "错误：转换失败（${errDetail(e)}）：${rel(src)}",
            )
        }
        if (!ok) {
            target.delete()
            return CommandResult(
                success = false,
                output = "错误：转换失败，可能源文件不是有效图片或文件已损坏：${rel(src)}",
            )
        }
        return CommandResult(
            success = true,
            output = "已转换：${rel(src)} → ${rel(target)}（${humanizeSize(target.length())}）",
            writtenPath = rel(target),
        )
    }

    // ------------------------------------------------------------------ stat

    private fun execStat(cmd: ParsedCommand): CommandResult {
        val pathArg = cmd.args.singleOrNull()
            ?: return CommandResult(success = false, output = "错误：stat 需要 1 个路径参数。用法：stat [路径]")
        val file = SandboxPathSecurity.resolve(rootDir, pathArg)
        if (!file.exists()) {
            return CommandResult(success = false, output = "错误：路径不存在：${rel(file)}")
        }
        val type = if (file.isDirectory) "目录" else if (file.isFile) "文件" else "其他"
        val sizeLine = if (file.isFile) "大小：${humanizeSize(file.length())}（${file.length()} 字节）" else "大小：（目录，未递归统计）"
        val modified = java.time.Instant.ofEpochMilli(file.lastModified())
            .atZone(java.time.ZoneId.systemDefault())
            .toLocalDateTime()
            .toString()
        val output = buildString {
            appendLine("路径：${rel(file)}")
            appendLine("类型：$type")
            appendLine(sizeLine)
            appendLine("修改时间：$modified")
        }
        return CommandResult(success = true, output = output.trimEnd())
    }

    // ------------------------------------------------------------------ tree

    private fun execTree(cmd: ParsedCommand): CommandResult {
        val pathArg = cmd.args.singleOrNull() ?: "."
        val maxDepth = cmd.options["-L"]?.toIntOrNull()
            ?: 0
        if (cmd.args.size > 1) {
            return CommandResult(success = false, output = "错误：tree 最多接受 1 个路径参数。用法：tree [路径] [-L N] [--dirs-only]")
        }
        if (maxDepth < 0) {
            return CommandResult(success = false, output = "错误：-L 必须为非负整数。")
        }
        val dirsOnly = cmd.options.containsKey("--dirs-only")
        val root = SandboxPathSecurity.resolve(rootDir, pathArg)
        if (!root.exists()) {
            return CommandResult(success = false, output = "错误：路径不存在：${rel(root)}")
        }
        if (!root.isDirectory) {
            return CommandResult(success = false, output = "错误：${rel(root)} 不是目录。查看文件信息请用 stat。")
        }

        val lines = mutableListOf<String>()
        var nodeCount = 0
        var truncated = false
        val MAX_NODES = 500

        fun walk(dir: File, prefix: String, depth: Int) {
            if (truncated) return
            if (maxDepth > 0 && depth > maxDepth) return
            val entries = dir.listFiles()?.toList() ?: return
            val sorted = entries.sortedWith(
                compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() }
            ).filter { !dirsOnly || it.isDirectory }
            sorted.forEachIndexed { idx, child ->
                if (nodeCount >= MAX_NODES) {
                    truncated = true
                    return
                }
                val isLast = idx == sorted.size - 1
                val connector = if (isLast) "└── " else "├── "
                val suffix = if (child.isDirectory) "/" else ""
                lines.add("$prefix$connector${child.name}$suffix")
                nodeCount++
                if (child.isDirectory) {
                    val newPrefix = prefix + if (isLast) "    " else "│   "
                    walk(child, newPrefix, depth + 1)
                }
            }
        }

        val rootLabel = rel(root) + "/"
        lines.add(rootLabel)
        nodeCount++
        walk(root, "", 1)

        val output = buildString {
            appendLine("目录结构（${if (maxDepth > 0) "深度 ≤ $maxDepth" else "全深度"}${if (dirsOnly) "，仅目录" else ""}）：")
            lines.forEach { appendLine(it) }
            if (truncated) {
                appendLine("…（节点数达到上限 $MAX_NODES，已截断；请用 -L 限制深度或更具体路径）")
            }
        }
        return CommandResult(success = true, output = output.trimEnd())
    }

    // ------------------------------------------------------------------- cp

    private fun execCp(cmd: ParsedCommand): CommandResult {
        if (cmd.args.size != 2) {
            return CommandResult(
                success = false,
                output = "错误：cp 需要源与目标 2 个参数。用法：cp <源文件> <目标路径>",
            )
        }
        val srcRaw = cmd.args[0]
        val dstRaw = cmd.args[1]
        val src = SandboxPathSecurity.resolve(rootDir, srcRaw)
        val dst = SandboxPathSecurity.resolve(rootDir, dstRaw)
        if (!src.exists()) {
            return CommandResult(success = false, output = "错误：源文件不存在：${rel(src)}")
        }
        if (src.isDirectory) {
            return CommandResult(success = false, output = "错误：cp 第一版只支持普通文件，不支持目录复制：${rel(src)}")
        }
        // 目标是已存在目录 → 并入 dst/src.name（与 mv 语义一致）
        val finalDst = if (dst.isDirectory) File(dst, src.name) else dst
        if (!dst.isDirectory) {
            // 复制到新路径：目标中新出现的段须符合 ASCII 命名规范（并入已有目录沿用源名，不校验）
            SandboxFileNameRule.validateNewSegments(rootDir, finalDst)
        }
        if (finalDst.exists() && finalDst.isFile) {
            return CommandResult(
                success = false,
                output = "错误：目标已存在，拒绝覆盖：${rel(finalDst)}。请先确认或改用其他目标名。",
            )
        }
        finalDst.parentFile?.let { parent ->
            SandboxPathSecurity.ensureInside(rootDir, parent)
            parent.mkdirs()
        }
        return try {
            src.copyTo(finalDst, overwrite = false)
            CommandResult(
                success = true,
                output = "已复制：${rel(src)} → ${rel(finalDst)}（${humanizeSize(finalDst.length())}）",
                writtenPath = rel(finalDst),
            )
        } catch (e: Exception) {
            finalDst.delete()
            CommandResult(success = false, output = "错误：复制失败（${errDetail(e)}）：${rel(src)}")
        }
    }

    // --------------------------------------------------------------- replace

    private fun execReplace(cmd: ParsedCommand): CommandResult {
        val pathArg = cmd.args.singleOrNull()
            ?: return CommandResult(
                success = false,
                output = "错误：replace 需要 1 个文件路径参数。用法：replace <文件> --old=旧内容 --new=新内容",
            )
        val old = cmd.options["--old"]
            ?: return CommandResult(success = false, output = "错误：replace 缺少 --old= 旧内容。用法：replace <文件> --old=旧内容 --new=新内容")
        val new = cmd.options["--new"]
            ?: return CommandResult(success = false, output = "错误：replace 缺少 --new= 新内容。用法：replace <文件> --old=旧内容 --new=新内容")
        if (old.isEmpty()) {
            return CommandResult(success = false, output = "错误：--old 内容不能为空。")
        }
        val file = SandboxPathSecurity.resolve(rootDir, pathArg)
        if (!file.exists()) {
            return CommandResult(success = false, output = "错误：文件不存在：${rel(file)}")
        }
        if (file.isDirectory) {
            return CommandResult(success = false, output = "错误：${rel(file)} 是目录，replace 只能操作文件。")
        }
        if (file.length() > CAT_MAX_FILE_BYTES) {
            return CommandResult(success = false, output = "错误：文件过大（${humanizeSize(file.length())}），请用 --lines 分段读取后再 replace。")
        }
        if (isBinary(file)) {
            return CommandResult(success = false, output = "错误：${rel(file)} 是二进制文件，仅支持文本替换。")
        }
        val text = file.readText(Charsets.UTF_8)
        val occurrences = Regex.escape(old).toRegex().findAll(text).count()
        when {
            occurrences == 0 -> {
                return CommandResult(success = true, output = "未找到匹配内容（${rel(file)}）。请确认旧内容拼写，或用 rg 先定位。")
            }
            occurrences > 1 -> {
                return CommandResult(
                    success = false,
                    output = "错误：匹配到 $occurrences 处，默认只允许唯一替换。请缩小 --old 范围使其唯一，或先 rg 定位。",
                )
            }
        }
        val newText = text.replaceFirst(old, new)
        return try {
            file.writeText(newText, Charsets.UTF_8)
            CommandResult(
                success = true,
                output = "已替换 1 处：${rel(file)}（${old.length} 字符 → ${new.length} 字符）",
                writtenPath = rel(file),
            )
        } catch (e: Exception) {
            CommandResult(success = false, output = "错误：写入失败（${errDetail(e)}）：${rel(file)}")
        }
    }

    // --------------------------------------------------------------- batch

    private fun execBatch(cmd: ParsedCommand): CommandResult {
        // batch 正文：args 是按行切分的子命令；边界规则复用 --content= 机制，
        // 但 parser 未把 batch 加入 contentRest 列表，所以我们从原始 head + 整行参数读取。
        val body = cmd.contentRest
            ?: return CommandResult(
                success = false,
                output = "错误：batch 需要正文。用法：batch\\n  mkdir <目录>\\n  cp <源> <目标>\\n（白名单：${BATCH_ALLOWED.joinToString(" / ")}）",
            )
        val lines = body.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
        if (lines.isEmpty()) {
            return CommandResult(success = false, output = "错误：batch 正文为空。白名单：${BATCH_ALLOWED.joinToString(" / ")}")
        }
        if (lines.size > BATCH_MAX_SUBCOMMANDS) {
            return CommandResult(
                success = false,
                output = "错误：batch 子命令数 ${lines.size} 超过上限 $BATCH_MAX_SUBCOMMANDS，请分批执行。",
            )
        }

        val results = mutableListOf<String>()
        var failed = false
        lines.forEachIndexed { idx, line ->
            if (failed) {
                results.add("…  未执行（前序失败）：$line")
                return@forEachIndexed
            }
            val subCmdName = line.split(Regex("\\s+")).firstOrNull()?.lowercase()
            if (subCmdName == "batch") {
                failed = true
                results.add("✗  [${idx + 1}] 错误：不允许嵌套 batch。")
                return@forEachIndexed
            }
            if (subCmdName == null || subCmdName !in BATCH_ALLOWED) {
                failed = true
                results.add("✗  [${idx + 1}] 错误：不在 batch 白名单：${subCmdName ?: "(空)"}。允许：${BATCH_ALLOWED.joinToString(" / ")}")
                return@forEachIndexed
            }
            val subResult = runCatching { this.execute(line) }.getOrElse { e ->
                failed = true
                results.add("✗  [${idx + 1}] 错误：${e.message?.take(160)}")
                return@forEachIndexed
            }
            val tag = if (subResult.success) "✓" else "✗"
            val truncatedOutput = subResult.output.take(BATCH_LINE_OUTPUT_LIMIT)
                .let { if (subResult.output.length > BATCH_LINE_OUTPUT_LIMIT) "$it…（已截断，单独执行该命令查看完整输出）" else it }
            results.add("$tag [${idx + 1}] $line → $truncatedOutput")
            if (!subResult.success) failed = true
        }

        val summary = when {
            !failed -> "全部 ${lines.size} 条子命令执行成功。"
            results.count { it.startsWith("✓") } == 0 -> "全部失败。"
            else -> "执行中断：${results.count { it.startsWith("✓") }} 条成功，${results.count { it.startsWith("✗") }} 条失败，${results.count { it.startsWith("…") }} 条未执行。已成功的操作保留，未自动回滚。"
        }
        return CommandResult(success = !failed, output = "$summary\n${results.joinToString("\n")}")
    }

    // --------------------------------------------------------------- helpers

    /** 沙盒内相对路径展示（canonical 口径，规避符号链接导致的相对化失败）。 */
    private fun rel(file: File): String = runCatching {
        file.canonicalFile.relativeTo(rootDir.canonicalFile).path.replace('\\', '/')
    }.getOrElse { file.name }

    /** 目标目录下不覆盖的唯一文件名（重名追加 -1/-2…）。 */
    private fun nextUniqueFile(targetDir: File, desiredName: String): File {
        var candidate = File(targetDir, desiredName)
        if (!candidate.exists()) return candidate
        val stem = desiredName.substringBeforeLast('.', "")
        val ext = desiredName.substringAfterLast('.', "")
        var i = 1
        while (candidate.exists()) {
            candidate = if (ext.isEmpty()) File(targetDir, "$stem-$i") else File(targetDir, "$stem-$i.$ext")
            i++
        }
        return candidate
    }

    /** 异常详情透传前清洗：剥离沙盒绝对路径前缀，避免报错里出现长串系统路径。 */
    private fun errDetail(e: Exception): String {
        val canonicalPrefix = rootDir.canonicalPath + File.separator
        val rawPrefix = rootDir.absolutePath + File.separator
        return (e.message ?: e.javaClass.simpleName)
            .replace(canonicalPrefix, "")
            .replace(rawPrefix, "")
            .take(160)
    }

    /** 读 UTF-8 文本并按行拆分（剥离行尾 \r；文件以换行结尾时不产生幻影空行）。 */
    private fun readTextLines(file: File): List<String> {
        val text = file.readText(Charsets.UTF_8)
        val lines = text.split('\n').map { it.trimEnd('\r') }.toMutableList()
        if (lines.size > 1 && lines.last().isEmpty() && text.endsWith("\n")) {
            lines.removeAt(lines.size - 1)
        }
        return lines
    }

    /** 二进制嗅探：头部含 NUL 字节视为二进制。 */
    private fun isBinary(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val buffer = ByteArray(BINARY_SNIFF_BYTES)
            var read = 0
            while (read < buffer.size) {
                val n = input.read(buffer, read, buffer.size - read)
                if (n < 0) break
                read += n
            }
            (0 until read).any { buffer[it] == 0.toByte() }
        }
    }.getOrDefault(true)

    /** Glob（*、?）→ 正则。 */
    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder()
        glob.forEach { c ->
            when (c) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                else -> sb.append(Regex.escape(c.toString()))
            }
        }
        return Regex(sb.toString())
    }

    /** rg 用的 Markdown 标题文本提取。 */
    private fun parseMdHeading(line: String): String? =
        SandboxMarkdownSection.parseHeading(line)?.text

    private fun humanizeSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
        else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    }
}
