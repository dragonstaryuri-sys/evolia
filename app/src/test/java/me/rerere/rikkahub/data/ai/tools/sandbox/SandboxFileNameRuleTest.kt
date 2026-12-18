package me.rerere.rikkahub.data.ai.tools.sandbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 沙盒 ASCII 命名规范测试（纯 JVM）。
 *
 * 覆盖：合法段（英文/拼音/数字/下划线/连字符/点号/括号/空格）、
 * 非法段（中文、URL 编码、控制字符、首尾空白、. / ..），
 * 以及 validateNewSegments 的「新建段校验 / 已存在段放行」区分。
 */
class SandboxFileNameRuleTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ------------------------------------------------------------ 单段校验

    @Test
    fun `english pinyin numeric names are valid`() {
        listOf(
            "jinri_shoucang.md",
            "character_settings.md",
            "chapter_001.md",
            "travel_plan.md",
            "ABC-123(x).md",
            "my file.md",
            "a",
            "README.md",
            "data.csv",
        ).forEach {
            assertTrue("应为合法名称：$it", SandboxFileNameRule.isValidSegment(it))
        }
    }

    @Test
    fun `chinese and non-ascii names are invalid`() {
        listOf(
            "今日收藏.md",
            "人物设定.md",
            "第一章.md",
            "旅行计划.md",
            "中文",
            "café.md",
            "画像①.png",
        ).forEach {
            assertFalse("应为非法名称：$it", SandboxFileNameRule.isValidSegment(it))
        }
    }

    @Test
    fun `url encoded and control chars are rejected`() {
        listOf(
            "%E4%BB%8A%E6%97%A5.md",  // URL 编码绕过被 % 拒绝
            "a\u0000b.md",            // 控制字符
            "a\u0007b.md",            // BEL
            "a\tb.md",                // 制表符
            "a\u3000b.md",            // 全角空格（非 ASCII）
        ).forEach {
            assertFalse("应为非法名称：${it.replace("\u0000", "NUL")}", SandboxFileNameRule.isValidSegment(it))
        }
    }

    @Test
    fun `leading trailing whitespace and empty and dot segments are invalid`() {
        listOf("", " ", "a.md ", " a.md", ".", "..").forEach {
            assertFalse("应为非法名称：「$it」", SandboxFileNameRule.isValidSegment(it))
        }
    }

    @Test
    fun `validateSegment throws with actionable message`() {
        val e = assertThrows(SandboxCommandException::class.java) {
            SandboxFileNameRule.validateSegment("今日收藏.md")
        }
        assertTrue(e.message!!.contains("今日收藏.md"))
        assertTrue(e.message!!.contains("jinri_shoucang.md"))
    }

    // -------------------------------------------------------- 完整路径校验

    @Test
    fun `validatePath accepts ascii path`() {
        SandboxFileNameRule.validatePath("books/jinri_shoucang.md")
        SandboxFileNameRule.validatePath("chapter_001.md")
    }

    @Test
    fun `validatePath rejects chinese and traversal segments`() {
        assertThrows(SandboxCommandException::class.java) {
            SandboxFileNameRule.validatePath("books/今日收藏.md")
        }
        assertThrows(SandboxCommandException::class.java) {
            SandboxFileNameRule.validatePath("books/../escape.md")
        }
        assertThrows(SandboxCommandException::class.java) {
            SandboxFileNameRule.validatePath("a/./b.md")
        }
    }

    // -------------------------------------------- 新建段与已存在段的区分

    @Test
    fun `validateNewSegments skips existing chinese segments`() {
        val root = tmp.newFolder("root")
        // 历史中文目录与中文文件已存在
        File(root, "中文目录").mkdirs()
        File(root, "中文目录/旧笔记.md").writeText("内容")
        File(root, "今日收藏.md").writeText("内容")

        // 已存在的中文目录 / 文件不触发校验
        SandboxFileNameRule.validateNewSegments(root, File(root, "中文目录"))
        SandboxFileNameRule.validateNewSegments(root, File(root, "今日收藏.md"))
        // 已存在中文目录下新建 ASCII 文件：仅新段校验，合法
        SandboxFileNameRule.validateNewSegments(root, File(root, "中文目录/new_note.md"))
    }

    @Test
    fun `validateNewSegments rejects new chinese segments`() {
        val root = tmp.newFolder("root")
        assertThrows(SandboxCommandException::class.java) {
            SandboxFileNameRule.validateNewSegments(root, File(root, "新目录/notes.md"))
        }
        assertThrows(SandboxCommandException::class.java) {
            SandboxFileNameRule.validateNewSegments(root, File(root, "今日收藏.md"))
        }
    }

    @Test
    fun `validateNewSegments passes for root and outside targets`() {
        val root = tmp.newFolder("root")
        // 根目录本身
        SandboxFileNameRule.validateNewSegments(root, root)
        // 越界目标交由 SandboxPathSecurity 负责，此处直接放行不校验
        SandboxFileNameRule.validateNewSegments(root, tmp.root)
    }
}
