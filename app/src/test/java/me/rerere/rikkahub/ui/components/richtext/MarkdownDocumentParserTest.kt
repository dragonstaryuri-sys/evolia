package me.rerere.rikkahub.ui.components.richtext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MarkdownDocumentParser 单测：标题提取（ATX / Setext / 代码块排除）、
 * 章节父子关系、层级跳跃、全文搜索（大小写不敏感 / 多次命中 / 代码块搜索）。
 *
 * 注意：parse 入参是「preProcess 后文本」。本项目 [preProcess] 只在 LaTeX / <think>
 * 出现时才改写文本，普通文档原样返回；为保持单测独立于私有 preProcess，
 * 这里直接把原始 Markdown 当 preProcess 文本传入（被测样例不含 LaTeX/think）。
 */
class MarkdownDocumentParserTest {

    @Test
    fun `ATX h1 to h6 all detected`() {
        val doc = MarkdownDocumentParser.parse(
            "# H1\n\n## H2\n\n### H3\n\n#### H4\n\n##### H5\n\n###### H6\n"
        )
        assertEquals(listOf(1, 2, 3, 4, 5, 6), doc.headings.map { it.level })
        assertEquals(listOf("H1", "H2", "H3", "H4", "H5", "H6"), doc.headings.map { it.title })
    }

    @Test
    fun `setext headings detected as level 1 and 2`() {
        val doc = MarkdownDocumentParser.parse(
            "一级标题\n=============\n\n二级标题\n-------------\n\n正文段落\n"
        )
        val levels = doc.headings.map { it.level }
        assertTrue("expected setext levels 1 and 2, got=$levels", 1 in levels && 2 in levels)
    }

    @Test
    fun `hash inside code fence is not treated as heading`() {
        val doc = MarkdownDocumentParser.parse(
            "# 真实标题\n\n```\n# 代码块里的井号\n## 也是代码块\n```\n\n段落文本\n"
        )
        assertEquals(1, doc.headings.size)
        assertEquals("真实标题", doc.headings.first().title)
    }

    @Test
    fun `hash in normal paragraph not treated as heading`() {
        val doc = MarkdownDocumentParser.parse(
            "这不是标题 # 因为不在行首\n\n真标题\n=======\n"
        )
        assertEquals(1, doc.headings.size)
        assertEquals("真标题", doc.headings.first().title)
    }

    @Test
    fun `heading level jumps do not lose nodes`() {
        // H1 -> H3 (skip H2)
        val doc = MarkdownDocumentParser.parse(
            "# 第一章\n\n### 1.1.1 直接三级\n\n## 1.2 回到二级\n"
        )
        assertEquals(3, doc.headings.size)
        assertEquals(listOf(1, 3, 2), doc.headings.map { it.level })
    }

    @Test
    fun `parent id follows most recent shallower heading`() {
        val doc = MarkdownDocumentParser.parse(
            "# 第一章\n\n## 1.1 背景\n\n### 1.1.1 业务背景\n\n## 1.2 目标\n\n# 第二章\n\n## 2.1 系统设计\n"
        )
        val byTitle = doc.headings.associateBy { it.title }
        assertNull(byTitle.getValue("第一章").parentId)
        assertEquals(byTitle.getValue("第一章").id, byTitle.getValue("1.1 背景").parentId)
        assertEquals(byTitle.getValue("1.1 背景").id, byTitle.getValue("1.1.1 业务背景").parentId)
        assertEquals(byTitle.getValue("第一章").id, byTitle.getValue("1.2 目标").parentId)
        assertNull(byTitle.getValue("第二章").parentId)
        assertEquals(byTitle.getValue("第二章").id, byTitle.getValue("2.1 系统设计").parentId)
    }

    @Test
    fun `duplicate headings get distinct stable ids`() {
        val doc = MarkdownDocumentParser.parse(
            "# 背景\n\n正文1\n\n# 背景\n\n正文2\n"
        )
        assertEquals(2, doc.headings.size)
        assertFalse(doc.headings[0].id == doc.headings[1].id)
    }

    @Test
    fun `empty document yields no headings`() {
        val doc = MarkdownDocumentParser.parse("只有一段普通文字，没有标题。\n")
        assertEquals(0, doc.headings.size)
    }

    @Test
    fun `search case insensitive on english`() {
        val doc = MarkdownDocumentParser.parse(
            "# Agent Architecture\n\n本段落讨论 agent 的设计。\n"
        )
        val results = MarkdownDocumentParser.search(doc, "agent")
        assertTrue("should match 'Agent' in heading and 'agent' in body, got=$results",
            results.size >= 2)
    }

    @Test
    fun `search matches chinese substring`() {
        val doc = MarkdownDocumentParser.parse(
            "# 背景\n\n系统整体架构设计文档。\n"
        )
        val results = MarkdownDocumentParser.search(doc, "架构")
        assertEquals(1, results.size)
    }

    @Test
    fun `search same paragraph multiple hits produce multiple results`() {
        val doc = MarkdownDocumentParser.parse(
            "apple banana apple cherry apple\n"
        )
        val results = MarkdownDocumentParser.search(doc, "apple")
        assertEquals(3, results.size)
    }

    @Test
    fun `search empty query returns empty`() {
        val doc = MarkdownDocumentParser.parse("# 标题\n\n正文\n")
        assertEquals(emptyList<MarkdownSearchResult>(), MarkdownDocumentParser.search(doc, ""))
        assertEquals(emptyList<MarkdownSearchResult>(), MarkdownDocumentParser.search(doc, "   "))
    }

    @Test
    fun `search hits inside code fence are included`() {
        val doc = MarkdownDocumentParser.parse(
            "# 标题\n\n```kotlin\nval magicKeyword = 42\n```\n"
        )
        val results = MarkdownDocumentParser.search(doc, "magicKeyword")
        assertEquals(1, results.size)
        assertNotNull(results.first().blockStartOffset)
    }

    @Test
    fun `search result carries heading id of enclosing section`() {
        val doc = MarkdownDocumentParser.parse(
            "# 第一章\n\n这是第一章的正文。\n\n# 第二章\n\n这是第二章的正文。\n"
        )
        val inSecondSection = MarkdownDocumentParser.search(doc, "第二章的正文").first()
        val secondHeading = doc.headings.first { it.title == "第二章" }
        assertEquals(secondHeading.id, inSecondSection.headingId)
    }

    @Test
    fun `heading offsets point into preprocessed text`() {
        val text = "# 第一章\n\n正文正文\n"
        val doc = MarkdownDocumentParser.parse(text)
        val h = doc.headings.first()
        // ATX heading node startOffset should be the '#' itself
        assertEquals('#', text[h.startOffset])
        assertTrue(h.endOffset > h.startOffset)
    }
}
