package me.rerere.rikkahub.data.ai.tools.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Markdown 标题读取测试（cat --section 底层定位逻辑）。
 *
 * 覆盖：一级/二级/多级标题、子标题包含、同级与更高级标题结束边界、
 * 标题不存在、标题重复、空标题、代码块内的 # 不算标题。
 */
class SandboxMarkdownSectionTest {

    private val doc = listOf(
        "# 小说梗概",            // 1
        "整体介绍。",            // 2
        "",                      // 3
        "## 人物关系",           // 4
        "主角与配角对立。",      // 5
        "",                      // 6
        "### 性格与行为特点",    // 7
        "谨慎且多疑。",          // 8
        "### 成长经历",          // 9
        "出身平凡。",            // 10
        "",                      // 11
        "## 时间线",             // 12
        "第三章发生宴会。",      // 13
        "",                      // 14
        "# 附录",                // 15
        "参考资料。",            // 16
    )

    private fun locate(title: String) = SandboxMarkdownSection.locate(doc, title)

    @Test
    fun `level1 section ends at next level1`() {
        val m = locate("附录") as SandboxMarkdownSection.Match.Found
        assertEquals(15, m.heading.lineNo)
        assertEquals(16, m.endLineNo)
        assertEquals(2, m.content.size)
        assertTrue(m.content[0].startsWith("# 附录"))
    }

    @Test
    fun `level2 section includes sub headings and ends at next level2`() {
        val m = locate("人物关系") as SandboxMarkdownSection.Match.Found
        assertEquals(4, m.heading.lineNo)
        assertEquals(11, m.endLineNo)
        // 包含子标题与正文，不含后续无关章节
        assertTrue(m.content.joinToString("\n").contains("### 性格与行为特点"))
        assertTrue(m.content.joinToString("\n").contains("出身平凡。"))
        assertTrue(!m.content.joinToString("\n").contains("时间线"))
        assertTrue(!m.content.joinToString("\n").contains("附录"))
    }

    @Test
    fun `level3 section ends at level3 boundary`() {
        val m = locate("成长经历") as SandboxMarkdownSection.Match.Found
        assertEquals(9, m.heading.lineNo)
        // 内容包含正文与末尾空行，在下一个 ##（level 2 <= 3）处结束
        assertEquals(11, m.endLineNo)
    }

    @Test
    fun `section stops at higher level heading`() {
        // 时间线（##）遇到更高级的 # 附录 应结束
        val m = locate("时间线") as SandboxMarkdownSection.Match.Found
        assertEquals(12, m.heading.lineNo)
        assertEquals(14, m.endLineNo)
        assertTrue(!m.content.joinToString("\n").contains("附录"))
    }

    @Test
    fun `missing title returns NotFound`() {
        assertTrue(locate("不存在的标题") is SandboxMarkdownSection.Match.NotFound)
        assertTrue(locate("") is SandboxMarkdownSection.Match.NotFound)
        assertTrue(locate("   ") is SandboxMarkdownSection.Match.NotFound)
    }

    @Test
    fun `duplicate titles return ambiguous with line numbers`() {
        val doc = listOf(
            "# 人物",
            "第一次",
            "## 性格",
            "内容A",
            "---",
            "# 另一章",
            "## 性格",
            "内容B",
        )
        val m = SandboxMarkdownSection.locate(doc, "性格")
        assertTrue(m is SandboxMarkdownSection.Match.Ambiguous)
        val candidates = (m as SandboxMarkdownSection.Match.Ambiguous).candidates
        assertEquals(listOf(3, 7), candidates.map { it.lineNo })
    }

    @Test
    fun `title with surrounding spaces matches`() {
        val m = locate("  人物关系  ") as SandboxMarkdownSection.Match.Found
        assertEquals(4, m.heading.lineNo)
    }

    @Test
    fun `ascii case insensitive fallback`() {
        val doc = listOf("## Worldbuilding", "content")
        val m = SandboxMarkdownSection.locate(doc, "worldbuilding")
        assertTrue(m is SandboxMarkdownSection.Match.Found)
    }

    @Test
    fun `hash line inside code fence is not a heading`() {
        val doc = listOf(
            "## 代码示例",
            "```kotlin",
            "# 这是注释不是标题",
            "```",
            "## 下一节",
            "正文",
        )
        val m = SandboxMarkdownSection.locate(doc, "代码示例") as SandboxMarkdownSection.Match.Found
        // 内容包含代码围栏（fence 内的 # 不算标题），在 "## 下一节" 处结束
        assertEquals(4, m.endLineNo)
        assertTrue(m.content.joinToString("\n").contains("# 这是注释不是标题"))
    }

    @Test
    fun `closing hashes and indentation are tolerated`() {
        val doc = listOf("   ## 缩进标题 ##", "内容")
        val m = SandboxMarkdownSection.locate(doc, "缩进标题") as SandboxMarkdownSection.Match.Found
        assertEquals(1, m.heading.lineNo)
    }
}
