package me.rerere.rikkahub.data.sandboxfile

/**
 * Markdown 快捷条插入的纯决策逻辑（编辑页用）。
 *
 * 输入当前文本 + 选区 + 按钮类型，输出一段「范围替换」结果与新光标位置；
 * 不依赖 Android/Compose 类型（选区用 Int 传递），可 JVM 单测。
 *
 * 语义约定：
 * - 行级语法（H1/H2/H3/列表/引用）作用于光标所在行的行首，且为切换语义：
 *   行首已有相同前缀 → 取消；已有其他已知前缀 → 替换；否则插入。
 * - 包裹语法（加粗/斜体/行内代码）：有选区 → 包裹选区并保持其选中；
 *   无选区 → 插入成对符号，光标落在中间。
 * - 链接：无选区 → 插入 `[](url)` 并选中 url 占位；有选区 → `[选区](url)` 并选中 url 占位。
 */
object MarkdownInsertRules {

    /** 快捷条按钮类型 */
    enum class Kind { H1, H2, H3, BULLET_LIST, QUOTE, BOLD, ITALIC, INLINE_CODE, LINK }

    /** 行级前缀（切换语义） */
    private val LINE_PREFIXES = mapOf(
        Kind.H1 to "# ",
        Kind.H2 to "## ",
        Kind.H3 to "### ",
        Kind.BULLET_LIST to "- ",
        Kind.QUOTE to "> "
    )

    /** 已知行级前缀，按长度倒序（长前缀优先匹配，防 "## " 被 "# " 短路） */
    private val KNOWN_PREFIXES = LINE_PREFIXES.values.sortedByDescending { it.length }

    /** 包裹类符号 */
    private val WRAPPERS = mapOf(
        Kind.BOLD to "**",
        Kind.ITALIC to "*",
        Kind.INLINE_CODE to "`"
    )

    private const val LINK_PLACEHOLDER = "url"

    /**
     * 范围编辑结果：把 [replaceStart, replaceEnd) 替换为 [newText]，
     * 并把光标/选区设为 [cursorStart, cursorEnd)。
     * UI 层用 TextFieldState.edit 应用，增量替换保证撤销粒度友好。
     */
    data class TextEdit(
        val replaceStart: Int,
        val replaceEnd: Int,
        val newText: String,
        val cursorStart: Int,
        val cursorEnd: Int,
    )

    fun apply(text: String, selectionStart: Int, selectionEnd: Int, kind: Kind): TextEdit {
        val selStart = selectionStart.coerceIn(0, text.length)
        val selEnd = selectionEnd.coerceIn(selStart, text.length)
        LINE_PREFIXES[kind]?.let { return lineEdit(text, selStart, it) }
        WRAPPERS[kind]?.let { return wrapEdit(text, selStart, selEnd, it) }
        return linkEdit(text, selStart, selEnd)
    }

    /**
     * 行级前缀：作用于光标所在行的行首，切换语义。
     * 选区折叠到映射后的光标位置（行级操作不需要保留选区）。
     */
    private fun lineEdit(text: String, cursor: Int, prefix: String): TextEdit {
        val lineStart = if (cursor == 0) 0 else text.lastIndexOf('\n', cursor - 1) + 1
        val lineEndRaw = text.indexOf('\n', cursor).let { if (it == -1) text.length else it }
        // 行尾剥掉 \r（CRLF 文件），替换范围不含换行符
        val lineEnd = if (lineEndRaw > lineStart && text[lineEndRaw - 1] == '\r') {
            lineEndRaw - 1
        } else {
            lineEndRaw
        }
        val line = text.substring(lineStart, lineEnd)

        val newLine = when {
            line.startsWith(prefix) -> line.removePrefix(prefix)
            else -> {
                val existing = KNOWN_PREFIXES.firstOrNull { line.startsWith(it) }
                if (existing != null) prefix + line.drop(existing.length) else prefix + line
            }
        }
        // 光标按行内相对位置随长度差平移；原位于被移除前缀内时贴回行首
        val delta = newLine.length - line.length
        val newCursor = lineStart + (cursor - lineStart + delta).coerceAtLeast(0)
        return TextEdit(lineStart, lineEnd, newLine, newCursor, newCursor)
    }

    /** 包裹语法：有选区包裹并保持选中；无选区插入成对符号、光标落在中间 */
    private fun wrapEdit(text: String, selStart: Int, selEnd: Int, marker: String): TextEdit {
        return if (selStart == selEnd) {
            TextEdit(
                replaceStart = selStart,
                replaceEnd = selEnd,
                newText = marker + marker,
                cursorStart = selStart + marker.length,
                cursorEnd = selStart + marker.length
            )
        } else {
            val inner = text.substring(selStart, selEnd)
            TextEdit(
                replaceStart = selStart,
                replaceEnd = selEnd,
                newText = marker + inner + marker,
                cursorStart = selStart + marker.length,
                cursorEnd = selEnd + marker.length
            )
        }
    }

    /** 链接语法：url 占位总是被选中，键入即替换 */
    private fun linkEdit(text: String, selStart: Int, selEnd: Int): TextEdit {
        return if (selStart == selEnd) {
            // [](url)：url 段 = 插入点 +3 .. +6
            TextEdit(
                replaceStart = selStart,
                replaceEnd = selEnd,
                newText = "[]($LINK_PLACEHOLDER)",
                cursorStart = selStart + 3,
                cursorEnd = selStart + 6
            )
        } else {
            // [选区](url)：url 段 = 选区起点 + 选区长度 +3 .. +6
            val inner = text.substring(selStart, selEnd)
            TextEdit(
                replaceStart = selStart,
                replaceEnd = selEnd,
                newText = "[$inner]($LINK_PLACEHOLDER)",
                cursorStart = selStart + inner.length + 3,
                cursorEnd = selStart + inner.length + 6
            )
        }
    }
}
