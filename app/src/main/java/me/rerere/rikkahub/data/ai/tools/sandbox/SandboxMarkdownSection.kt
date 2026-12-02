package me.rerere.rikkahub.data.ai.tools.sandbox

/**
 * Markdown 标题定位（纯 JVM，可单测），供 `cat --section` 使用。
 *
 * 规则：
 * - 标题行：`#{1,6}` + 至少一个空格 + 标题文本（允许行首至多 3 个空格的缩进，
 *   允许行尾 ATX 闭合 `#` 与空白）；
 * - 章节内容：从标题行起，直到遇到同级或更高级标题（level <= 目标 level）为止，
 *   包含目标标题行与其下属子标题及正文；
 * - 精确匹配优先（trim 后全等）；无精确命中时回退 ASCII 大小写不敏感匹配；
 * - 多处同名标题返回全部命中位置，由 Agent 根据上下文进一步指定。
 */
object SandboxMarkdownSection {

    /** 单个标题：level 1-6，text 为规范化标题文本，lineNo 为 1-based 行号。 */
    data class Heading(val level: Int, val text: String, val lineNo: Int)

    sealed interface Match {
        /** 唯一命中：[content] 含标题行与下属内容，[endLineNo] 为内容末行（1-based，含）。 */
        data class Found(val heading: Heading, val content: List<String>, val endLineNo: Int) : Match

        /** 同名标题多处出现。 */
        data class Ambiguous(val candidates: List<Heading>) : Match

        /** 未找到。 */
        data object NotFound : Match
    }

    private val HEADING_REGEX = Regex("""^\s{0,3}(#{1,6})\s+(.+?)\s*#*\s*$""")
    private val FENCE_REGEX = Regex("""^\s{0,3}(```+|~~~+)""")

    /** 解析一行是否为 Markdown 标题；非标题返回 null。 */
    fun parseHeading(line: String): Heading? {
        val m = HEADING_REGEX.matchEntire(line) ?: return null
        val level = m.groupValues[1].length
        val text = m.groupValues[2].trim()
        if (text.isEmpty()) return null
        return Heading(level = level, text = text, lineNo = 0)
    }

    /** 是否为代码围栏行（``` 或 ~~~，可带语言标注）；围栏内的 `#` 行不是标题。 */
    private fun isFence(line: String): Boolean = FENCE_REGEX.containsMatchIn(line)

    /**
     * 在行列表（不含行尾换行符）中定位指定标题的章节。
     *
     * @param title 目标标题文本（trim 后匹配）
     */
    fun locate(lines: List<String>, title: String): Match {
        val target = title.trim()
        if (target.isEmpty()) return Match.NotFound

        val headings = mutableListOf<Heading>()
        var inFence = false
        lines.forEachIndexed { idx, line ->
            if (isFence(line)) {
                inFence = !inFence
                return@forEachIndexed
            }
            if (!inFence) {
                parseHeading(line)?.let { headings.add(it.copy(lineNo = idx + 1)) }
            }
        }

        var candidates = headings.filter { it.text == target }
        if (candidates.isEmpty()) {
            // 回退：ASCII 大小写不敏感（中文等不受影响）
            candidates = headings.filter { it.text.equals(target, ignoreCase = true) }
        }
        if (candidates.isEmpty()) return Match.NotFound
        if (candidates.size > 1) return Match.Ambiguous(candidates)

        val heading = candidates.first()
        val content = mutableListOf<String>()
        var endLineNo = heading.lineNo
        inFence = false
        for (i in heading.lineNo..lines.size) {
            val line = lines[i - 1]
            if (i > heading.lineNo) {
                if (isFence(line)) {
                    inFence = !inFence
                } else if (!inFence) {
                    val h = parseHeading(line)
                    if (h != null && h.level <= heading.level) break
                }
            }
            content.add(line)
            endLineNo = i
        }
        return Match.Found(heading = heading, content = content, endLineNo = endLineNo)
    }
}
