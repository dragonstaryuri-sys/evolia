package me.rerere.rikkahub.data.sandboxfile

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownInsertRulesTest {

    private fun apply(
        text: String,
        selStart: Int,
        selEnd: Int = selStart,
        kind: MarkdownInsertRules.Kind
    ): MarkdownInsertRules.TextEdit = MarkdownInsertRules.apply(text, selStart, selEnd, kind)

    // ------------------------------------------------------------------
    // 行级语法：插入 / 切换取消 / 前缀替换
    // ------------------------------------------------------------------

    @Test
    fun `line prefix inserts at line start keeping cursor relative`() {
        val edit = apply("hello\nworld", 6, kind = MarkdownInsertRules.Kind.H1)
        // 光标在第 2 行行首（'w'），插入 "# " 到该行行首
        assertEquals(6, edit.replaceStart)
        assertEquals(11, edit.replaceEnd)
        assertEquals("# world", edit.newText)
        // 'w' 原在行内相对 0，随插入整体右移 2
        assertEquals(8, edit.cursorStart)
        assertEquals(8, edit.cursorEnd)
    }

    @Test
    fun `line prefix toggles off on same prefix`() {
        val edit = apply("# hello", 5, kind = MarkdownInsertRules.Kind.H1)
        assertEquals("hello", edit.newText)
        // 光标原在行内 index5（'l'），移除前缀后左移 2 → index3
        assertEquals(3, edit.cursorStart)
    }

    @Test
    fun `cursor inside removed prefix snaps to line start`() {
        val edit = apply("# hello", 1, kind = MarkdownInsertRules.Kind.H1)
        assertEquals("hello", edit.newText)
        assertEquals(0, edit.cursorStart)
    }

    @Test
    fun `longest prefix wins and replaces`() {
        // 行首已是 "## "，点 H1 应整体替换为 "# "，不能被 "# " 短路误判成"无前缀"
        val edit = apply("## title", 4, kind = MarkdownInsertRules.Kind.H1)
        assertEquals("# title", edit.newText)
        // "## "(3) → "# "(2)：光标左移 1
        assertEquals(3, edit.cursorStart)
    }

    @Test
    fun `bullet toggles on empty line`() {
        val edit = apply("a\n\nb", 2, kind = MarkdownInsertRules.Kind.BULLET_LIST)
        // 光标位于空行（index2），插入 "- " 后该行变成 "- "
        assertEquals("- ", edit.newText)
        assertEquals(4, edit.cursorStart)
    }

    @Test
    fun `line edit handles crlf line ending`() {
        val edit = apply("first\r\nsecond\r\n", 8, kind = MarkdownInsertRules.Kind.H2)
        // 第 2 行为 "second"（\r 在 index13 不属于行内容），替换范围 [7,13) 不得吞掉 \r\n
        assertEquals("## second", edit.newText)
        assertEquals(7, edit.replaceStart)
        assertEquals(13, edit.replaceEnd)
    }

    @Test
    fun `quote replaces bullet and vice versa`() {
        val replaced = apply("- item", 3, kind = MarkdownInsertRules.Kind.QUOTE)
        assertEquals("> item", replaced.newText)
        val back = apply("> item", 3, kind = MarkdownInsertRules.Kind.BULLET_LIST)
        assertEquals("- item", back.newText)
    }

    @Test
    fun `cursor at end of text inserts on last line`() {
        val edit = apply("abc", 3, kind = MarkdownInsertRules.Kind.H3)
        assertEquals("### abc", edit.newText)
        assertEquals(7, edit.cursorStart)
    }

    // ------------------------------------------------------------------
    // 包裹语法：选区包裹 / 无选区插入成对符号
    // ------------------------------------------------------------------

    @Test
    fun `wrap keeps selection when marker applied`() {
        val edit = apply("say hi now", 4, 6, kind = MarkdownInsertRules.Kind.BOLD)
        // 替换片段 = "**hi**"（应用到全文为 "say **hi** now"）
        assertEquals("**hi**", edit.newText)
        // 选区保持选中 hi（各让出 2 个 marker 字符）
        assertEquals(6, edit.cursorStart)
        assertEquals(8, edit.cursorEnd)
    }

    @Test
    fun `wrap without selection inserts paired marker`() {
        val edit = apply("abc", 1, kind = MarkdownInsertRules.Kind.INLINE_CODE)
        assertEquals("``", edit.newText)
        assertEquals(2, edit.cursorStart)
        assertEquals(2, edit.cursorEnd)
    }

    @Test
    fun `italic single asterisk wraps`() {
        val edit = apply("x", 0, 1, kind = MarkdownInsertRules.Kind.ITALIC)
        assertEquals("*x*", edit.newText)
        assertEquals(1, edit.cursorStart)
        assertEquals(2, edit.cursorEnd)
    }

    // ------------------------------------------------------------------
    // 链接：url 占位总是被选中
    // ------------------------------------------------------------------

    @Test
    fun `link without selection selects url placeholder`() {
        val edit = apply("ab", 1, kind = MarkdownInsertRules.Kind.LINK)
        assertEquals("[](url)", edit.newText)
        // "[](url)" 的 url 段被选中，键入即替换
        assertEquals(4, edit.cursorStart)
        assertEquals(7, edit.cursorEnd)
    }

    @Test
    fun `link with selection wraps into label`() {
        val edit = apply("go home", 0, 7, kind = MarkdownInsertRules.Kind.LINK)
        assertEquals("[go home](url)", edit.newText)
        assertEquals(10, edit.cursorStart)
        assertEquals(13, edit.cursorEnd)
    }

    // ------------------------------------------------------------------
    // 防御：越界选区收敛
    // ------------------------------------------------------------------

    @Test
    fun `out of range selection is clamped`() {
        val edit = apply("abc", 10, 99, kind = MarkdownInsertRules.Kind.BOLD)
        // 无选区插入成对 marker："**"+"**" = "****"，光标落在中间（**|**）
        assertEquals("****", edit.newText)
        assertEquals(5, edit.cursorStart)
        assertEquals(5, edit.cursorEnd)
    }
}
