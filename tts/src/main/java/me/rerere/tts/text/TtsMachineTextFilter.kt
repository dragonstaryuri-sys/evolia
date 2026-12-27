package me.rerere.tts.text

/**
 * TTS 机器信息过滤器（纯 Kotlin，本地规则实现，不调用 AI、不新增网络请求）。
 *
 * 总体原则：过滤纯界面信息、文件传输信息和机器标识（URL、绝对路径、UUID、
 * 传输语境下的文件名），保留自然语言与技术讨论中有实际意义的内容。
 *
 * 识别不到 / 无法确定的情况一律保留，避免误删正常技术讨论内容。
 * Token 识别统一复用 [TtsTokens]，保证「分句保护」与「过滤删除」看到的是同一套 Token。
 */
object TtsMachineTextFilter {

    /**
     * 文件传输语境关键词（文件名过滤用）。
     * 刻意不含单独的「文件」「生成」等弱词：
     * - 「请检查 config.json 文件里的字段」属于技术讨论，应保留；
     * - 「生成了文件 report.pdf」「点击链接下载」「请查看附件」属于传输场景，应过滤。
     */
    private val TRANSFER_CONTEXT_REGEX = Regex(
        "已生成文件|生成了文件|生成文件|已生成的文件|附件|上传|下载|导出|已保存|保存到|保存为|" +
            "点击链接|下面的链接|链接下载|发给你|发我|已上传"
    )

    /** 语境判断窗口：文件名向前看 40 字符、向后看 15 字符。 */
    private const val CONTEXT_BEFORE = 40
    private const val CONTEXT_AFTER = 15

    /** 标点前的孤立空格。 */
    private val SPACE_BEFORE_PUNCT = Regex("[ \\t\\u3000]+(?=[，。！？；、,.!?;:\\n])")

    /**
     * 统一过滤入口：URL → 绝对路径 → UUID → 传输语境文件名 → 标点/空白收尾清理。
     *
     * 幂等：对已过滤文本重复执行不会再产生变化。
     * 仅作用于传入 TTS 的文本，不影响原始消息、聊天记录与上下文。
     */
    fun filterForSpeech(text: String): String {
        if (text.isBlank()) return text
        var result = removeUrls(text)
        result = removeAbsolutePaths(result)
        result = removeUuids(result)
        result = removeFilenamesInTransferContext(result)
        result = cleanup(result)
        return result
    }

    /** 过滤 http(s)://、file:// 等 scheme 链接与 www. 开头链接（含 Markdown 已剥壳后的裸链接）。 */
    fun removeUrls(text: String): String = TtsTokens.URL_REGEX.replace(text, " ")

    /** 过滤绝对路径（Windows 盘符 / UNC / Unix 根路径）。项目相对路径不在过滤范围。 */
    fun removeAbsolutePaths(text: String): String {
        var result = TtsTokens.WIN_PATH_REGEX.replace(text, " ")
        result = TtsTokens.UNC_PATH_REGEX.replace(result, " ")
        result = TtsTokens.UNIX_PATH_REGEX.replace(result, " ")
        return result
    }

    /** 过滤标准 UUID（机器标识，默认过滤）。 */
    fun removeUuids(text: String): String = TtsTokens.UUID_REGEX.replace(text, " ")

    /**
     * 过滤「文件生成 / 附件 / 下载 / 上传 / 导出」语境中的文件名。
     * 技术讨论（请检查 config.json / 修改 TTS.kt / AndroidManifest.xml）不受影响；
     * 无法确定语境时保留文件名（宁可漏过滤，不可误删技术内容）。
     */
    fun removeFilenamesInTransferContext(text: String): String {
        val matches = TtsTokens.findFilenameMatches(text)
        if (matches.isEmpty()) return text

        val removed = mutableListOf<IntRange>()
        for (m in matches) {
            val start = (m.range.first - CONTEXT_BEFORE).coerceAtLeast(0)
            val end = (m.range.last + CONTEXT_AFTER).coerceAtMost(text.length - 1)
            val window = text.substring(start, end + 1)
            if (TRANSFER_CONTEXT_REGEX.containsMatchIn(window)) {
                removed.add(m.range)
            }
        }
        if (removed.isEmpty()) return text

        val sb = StringBuilder()
        var cursor = 0
        for (range in removed) {
            sb.append(text, cursor, range.first)
            cursor = range.last + 1
        }
        sb.append(text, cursor, text.length)
        return sb.toString()
    }

    /**
     * 过滤后的标点与空白收尾：
     * - 合并连续空白，去除 CJK 字符之间多余空格；
     * - 折叠重复标点（！！！→！），清理「，。」等删除内容产生的粘连；
     * - 去除空括号残留、首尾无意义标点；
     * - 保留正常句间停顿，不无差别删除中文标点。
     */
    fun cleanup(text: String): String {
        var result = text

        // 1. 合并连续空白（不含换行，换行是分句信号）
        result = result.replace(Regex("[ \\t\\u3000]{2,}"), " ")
        // 2. CJK 汉字/中文标点之间的空格移除（URL 删除后留下的前后空格）
        result = result.replace(CJK_SPACE_REGEX, "")
        // 3. 空括号残留
        result = result.replace(EMPTY_BRACKET_REGEX, "")
        // 4. 标点前的孤立空格与逗号粘连：「文件是 ，，，」→「文件是，」；「，。」→「。」
        result = result.replace(SPACE_BEFORE_PUNCT, "")
        result = result.replace(Regex("[，、;；,]+(?=[。！？.!?])"), "")
        // 5. 重复标点折叠
        result = result.replace(REPEATED_PUNCT_REGEX, "$1")
        // 6. 重复空白二次合并
        result = result.replace(Regex("[ \\t\\u3000]{2,}"), " ")
        result = result.trim()
        // 7. 首部孤立标点清理
        result = result.replace(Regex("^[，、；,;.。\\s]+"), "")
        // 8. 尾部悬空逗号/分号 → 句号，保证句子完整收尾
        result = result.replace(Regex("[，、;；,]+$"), "。").trim()
        return result
    }

    /** CJK 汉字或中文标点之间的空格。 */
    private val CJK_SPACE_REGEX = Regex(
        "(?<=[\\u4e00-\\u9fff\\u3000-\\u303f\\uff00-\\uffef]) +(?=[\\u4e00-\\u9fff\\u3000-\\u303f\\uff00-\\uffef])"
    )

    /** 成对空括号（中英文）。 */
    private val EMPTY_BRACKET_REGEX = Regex("[（(][ \\t]*[）)]|[\\[【][ \\t]*[\\]】]")

    private val REPEATED_PUNCT_REGEX = Regex("([，。！？；：、,.!?;:])\\1+")
}
