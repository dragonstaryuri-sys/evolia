package me.rerere.rikkahub.data.ai.tools.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * sandbox_command 执行器测试（纯 JVM，使用临时目录模拟沙盒根目录）。
 *
 * 覆盖：help / ls / find / rg / cat / mkdir / mv / rm / write / append 全部命令，
 * 以及经执行器的安全行为（越界、覆盖限制、目录删除拒绝、Shell 语法拒绝）。
 */
class SandboxCommandExecutorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var root: File
    private lateinit var executor: SandboxCommandExecutor

    @Before
    fun setUp() {
        root = tmp.newFolder("sandbox_root")
        executor = SandboxCommandExecutor(root)
    }

    private fun run(command: String): CommandResult = executor.execute(command)

    private fun writeSandboxFile(relPath: String, content: String) {
        val f = File(root, relPath)
        f.parentFile?.mkdirs()
        f.writeText(content)
    }

    private fun readSandboxFile(relPath: String): String = File(root, relPath).readText()

    @Test
    fun `ls -R shows clean relative paths when root path is non canonical`() {
        // Android 上 filesDir 原始路径（/data/user/0/...）与 canonical 路径（/data/data/...）
        // 是同一目录的两种写法；根路径必须先规范化，否则 relativeTo 产出 ../.. 垃圾前缀
        val rawRoot = File(root.parentFile, root.name + "/nested/..")
        val nonCanonicalExecutor = SandboxCommandExecutor(rawRoot)
        writeSandboxFile("test_dir1/test_file1.txt", "1")
        val r = nonCanonicalExecutor.execute("ls -R")
        assertTrue(r.success)
        assertTrue(r.output.contains("test_dir1/test_file1.txt"))
        assertFalse("输出不应包含 .. 前缀：${r.output}", r.output.contains(".."))
    }

    // ------------------------------------------------------------------- help

    @Test
    fun `help lists all commands`() {
        val r = run("help")
        assertTrue(r.success)
        listOf("ls", "find", "rg", "cat", "mkdir", "mv", "rm", "write", "append").forEach {
            assertTrue("help 应包含 $it", r.output.contains(it))
        }
    }

    @Test
    fun `help for single command`() {
        val r = run("help rg")
        assertTrue(r.success)
        assertTrue(r.output.contains("-C"))
        assertTrue(r.output.contains("示例"))
    }

    @Test
    fun `help unknown command fails clearly`() {
        val r = run("help curl")
        assertFalse(r.success)
        assertTrue(r.output.contains("未知命令"))
    }

    // -------------------------------------------------------------------- ls

    @Test
    fun `ls root directory`() {
        writeSandboxFile("story_summary.md", "内容")
        File(root, "chapters").mkdirs()
        val r = run("ls")
        assertTrue(r.success)
        assertTrue(r.output.contains("[DIR]  chapters/"))
        assertTrue(r.output.contains("story_summary.md"))
    }

    @Test
    fun `ls nested and empty directory`() {
        File(root, "chapters/arc1").mkdirs()
        writeSandboxFile("chapters/a.md", "x")
        assertTrue(run("ls chapters/").output.contains("a.md"))
        val empty = run("ls chapters/arc1/")
        assertTrue(empty.success)
        assertTrue(empty.output.contains("为空目录"))
    }

    @Test
    fun `ls recursive shows nested files`() {
        writeSandboxFile("chapters/arc1/chapter_001.md", "x")
        val r = run("ls -R chapters/")
        assertTrue(r.output.contains("chapters/arc1/chapter_001.md"))
    }

    @Test
    fun `ls missing directory fails`() {
        val r = run("ls no_such_dir/")
        assertFalse(r.success)
        assertTrue(r.output.contains("目录不存在"))
    }

    // ------------------------------------------------------------------ find

    @Test
    fun `find by name glob`() {
        writeSandboxFile("chapters/chapter_001.md", "x")
        writeSandboxFile("chapters/chapter_002.md", "x")
        writeSandboxFile("notes.txt", "x")
        val r = run("""find . -name "*.md"""")
        assertTrue(r.success)
        assertTrue(r.output.contains("chapters/chapter_001.md"))
        assertFalse(r.output.contains("notes.txt"))
    }

    @Test
    fun `find by type file and dir`() {
        writeSandboxFile("a/a1.md", "x")
        val files = run("find . -type f")
        assertTrue(files.output.contains("a/a1.md"))
        val dirs = run("find . -type d")
        assertTrue(dirs.output.contains("a/"))
        assertFalse(dirs.output.contains("a1.md"))
    }

    @Test
    fun `find scoped path`() {
        writeSandboxFile("chapters/chapter_001.md", "x")
        writeSandboxFile("other/note.md", "x")
        val r = run("""find chapters/ -name "*.md"""")
        assertTrue(r.output.contains("chapter_001.md"))
        assertFalse(r.output.contains("note.md"))
    }

    // -------------------------------------------------------------------- rg

    @Test
    fun `rg basic chinese keyword with line number`() {
        writeSandboxFile("chapters/chapter_018.md", "第一行\n她原本只是想确认那份文件的来源\n第三行")
        val r = run("""rg -n "那份文件" .""")
        assertTrue(r.success)
        assertTrue(r.output.contains("chapters/chapter_018.md"))
        assertTrue(r.output.contains("Line: 2"))
        assertTrue(r.output.contains("她原本只是想确认那份文件的来源"))
    }

    @Test
    fun `rg ignore case for ascii`() {
        writeSandboxFile("a.md", "Hello World\n")
        assertTrue(run("""rg -i "hello world" .""").success)
        val cs = run("""rg "hello world" .""")
        assertTrue(cs.output.contains("无匹配结果"))
    }

    @Test
    fun `rg context lines`() {
        writeSandboxFile("a.md", "L1\nL2\nMATCH\nL4\nL5\n")
        val r = run("""rg -C 2 "MATCH" .""")
        assertTrue(r.output.contains("L1"))
        assertTrue(r.output.contains("L5"))
    }

    @Test
    fun `rg glob filter`() {
        writeSandboxFile("a.md", "关键词\n")
        writeSandboxFile("a.txt", "关键词\n")
        val r = run("""rg "关键词" . -g "*.md"""")
        assertTrue(r.output.contains("a.md"))
        assertFalse(r.output.contains("a.txt"))
    }

    @Test
    fun `rg regex alternation`() {
        writeSandboxFile("a.md", "苹果\n香蕉\n")
        val r = run("""rg "苹果|香蕉" .""")
        assertTrue(r.output.contains("苹果"))
        assertTrue(r.output.contains("香蕉"))
    }

    @Test
    fun `rg invalid regex fails clearly`() {
        val r = run("""rg "([unclosed" .""")
        assertFalse(r.success)
        assertTrue(r.output.contains("无效的正则表达式"))
    }

    @Test
    fun `rg returns markdown heading`() {
        writeSandboxFile("story.md", "## 第十八章：宴会\n铺垫\n她发现署名不同。\n")
        val r = run("""rg "署名" story.md""")
        assertTrue(r.output.contains("Heading: 第十八章：宴会"))
    }

    @Test
    fun `rg skips binary files`() {
        writeSandboxFile("a.md", "关键词\n")
        val bin = File(root, "blob.bin")
        bin.writeBytes(byteArrayOf(0x00, 0x01, '关'.code.toByte(), '键'.code.toByte(), '词'.code.toByte()))
        val r = run("""rg "关键词" .""")
        assertTrue(r.output.contains("a.md"))
        assertFalse(r.output.contains("blob.bin"))
    }

    @Test
    fun `rg skips hidden directories like matplotlib cache`() {
        File(root, ".matplotlib/cache").mkdirs()
        writeSandboxFile(".matplotlib/cache/junk.txt", "关键词\n")
        writeSandboxFile("visible.txt", "关键词\n")
        val r = run("""rg "关键词" .""")
        assertTrue(r.output.contains("visible.txt"))
        assertFalse(r.output.contains("junk.txt"))
    }

    @Test
    fun `rg no match in empty sandbox`() {
        val r = run("""rg "任何词" .""")
        assertTrue(r.success)
        assertTrue(r.output.contains("无匹配结果"))
    }

    @Test
    fun `rg scoped directory limits search`() {
        writeSandboxFile("a/a.txt", "关键词\n")
        writeSandboxFile("b/b.txt", "关键词\n")
        val r = run("""rg "关键词" a/""")
        assertTrue(r.output.contains("a.txt"))
        assertFalse(r.output.contains("b.txt"))
    }

    // ------------------------------------------------------------------- cat

    @Test
    fun `cat full file`() {
        writeSandboxFile("story_summary.md", "第一章。\n第二章。\n")
        val r = run("cat story_summary.md")
        assertTrue(r.success)
        assertTrue(r.output.contains("第一章。"))
        assertTrue(r.output.contains("story_summary.md"))
    }

    @Test
    fun `cat nested file`() {
        writeSandboxFile("chapters/chapter_003.md", "正文")
        assertTrue(run("cat chapters/chapter_003.md").output.contains("正文"))
    }

    @Test
    fun `cat line range`() {
        writeSandboxFile("timeline.md", (1..100).joinToString("\n") { "行$it" })
        val r = run("cat timeline.md --lines 20:50")
        assertTrue(r.success)
        assertTrue(r.output.contains("Lines: 20-50"))
        assertTrue(r.output.contains("行20"))
        assertTrue(r.output.contains("行50"))
        assertFalse(r.output.contains("行51"))
    }

    @Test
    fun `cat line range validation`() {
        writeSandboxFile("timeline.md", "一行\n两行\n")
        val bad = run("cat timeline.md --lines 2:1")
        assertFalse(bad.success)
        val oob = run("cat timeline.md --lines 99:100")
        assertFalse(oob.success)
        assertTrue(oob.output.contains("超出文件"))
        val badFormat = run("cat timeline.md --lines 20")
        assertFalse(badFormat.success)
    }

    @Test
    fun `cat line range clamps end to line count`() {
        writeSandboxFile("a.md", "L1\nL2\n")
        val r = run("cat a.md --lines 1:100")
        assertTrue(r.success)
        assertTrue(r.output.contains("Lines: 1-2"))
    }

    @Test
    fun `cat section read`() {
        writeSandboxFile(
            "story.md",
            "# 梗概\n开头\n## 人物关系\nA 与 B。\n### 性格\n谨慎。\n## 时间线\n第三章。\n",
        )
        val r = run("""cat story.md --section "人物关系"""")
        assertTrue(r.success)
        assertTrue(r.output.contains("Section: 人物关系"))
        assertTrue(r.output.contains("A 与 B。"))
        assertTrue(r.output.contains("### 性格"))
        assertTrue(r.output.contains("谨慎。"))
        assertFalse(r.output.contains("第三章。"))
        assertFalse(r.output.contains("# 梗概\n"))
    }

    @Test
    fun `cat section missing title fails clearly`() {
        writeSandboxFile("story.md", "# 唯一标题\n内容\n")
        val r = run("""cat story.md --section "不存在"""")
        assertFalse(r.success)
        assertTrue(r.output.contains("未找到标题"))
    }

    @Test
    fun `cat section duplicate titles reports candidates`() {
        writeSandboxFile("story.md", "## 性格\n内容A\n---\n## 性格\n内容B\n")
        val r = run("""cat story.md --section "性格"""")
        assertTrue(r.success)
        assertTrue(r.output.contains("出现 2 次"))
        assertTrue(r.output.contains("第 1 行"))
        assertTrue(r.output.contains("第 4 行"))
    }

    @Test
    fun `cat missing file fails`() {
        val r = run("cat no_such.md")
        assertFalse(r.success)
        assertTrue(r.output.contains("文件不存在"))
    }

    @Test
    fun `cat binary file refuses`() {
        File(root, "blob.bin").writeBytes(byteArrayOf(0, 1, 2, 3))
        val r = run("cat blob.bin")
        assertFalse(r.success)
        assertTrue(r.output.contains("二进制"))
    }

    @Test
    fun `cat truncated large file with clear notice`() {
        writeSandboxFile("big.md", (1..2000).joinToString("\n") { "第 $it 行：${"内容".repeat(20)}" })
        val r = run("cat big.md")
        assertTrue(r.success)
        assertTrue(r.output.contains("已截断"))
        assertTrue(r.output.contains("--lines"))
    }

    // ----------------------------------------------------------------- mkdir

    @Test
    fun `mkdir creates directory recursively`() {
        val r = run("mkdir novels/characters/")
        assertTrue(r.success)
        assertTrue(File(root, "novels/characters").isDirectory)
    }

    @Test
    fun `mkdir existing directory returns明确 result`() {
        File(root, "characters").mkdirs()
        val r = run("mkdir characters/")
        assertTrue(r.success)
        assertTrue(r.output.contains("已存在"))
    }

    @Test
    fun `mkdir on existing file fails`() {
        writeSandboxFile("a.md", "x")
        val r = run("mkdir a.md")
        assertFalse(r.success)
    }

    // -------------------------------------------------------------------- mv

    @Test
    fun `mv moves file into nested dir`() {
        writeSandboxFile("draft.md", "草稿")
        val r = run("mv draft.md chapters/draft.md")
        assertTrue(r.success)
        assertFalse(File(root, "draft.md").exists())
        assertEquals("草稿", readSandboxFile("chapters/draft.md"))
    }

    @Test
    fun `mv renames file`() {
        writeSandboxFile("chapters/draft.md", "草稿")
        val r = run("mv chapters/draft.md chapters/chapter_001.md")
        assertTrue(r.success)
        assertFalse(File(root, "chapters/draft.md").exists())
        assertTrue(File(root, "chapters/chapter_001.md").exists())
    }

    @Test
    fun `mv refuses to overwrite existing target`() {
        writeSandboxFile("a.md", "A")
        writeSandboxFile("b.md", "B")
        val r = run("mv a.md b.md")
        assertFalse(r.success)
        assertEquals("B", readSandboxFile("b.md"))
        assertEquals("A", readSandboxFile("a.md"))
    }

    @Test
    fun `mv missing source fails`() {
        val r = run("mv no_such.md dst.md")
        assertFalse(r.success)
        assertTrue(r.output.contains("源文件不存在"))
    }

    @Test
    fun `mv directory is rejected in phase 1`() {
        File(root, "dir").mkdirs()
        val r = run("mv dir other/")
        assertFalse(r.success)
        assertTrue(r.output.contains("仅支持移动/重命名文件"))
    }

    // -------------------------------------------------- mv（并入目录 / 多源 / 通配）

    @Test
    fun `mv into existing directory merges by source name`() {
        writeSandboxFile("draft.md", "草稿")
        File(root, "chapters").mkdirs()
        val r = run("mv draft.md chapters/")
        assertTrue(r.success)
        assertFalse(File(root, "draft.md").exists())
        assertEquals("草稿", readSandboxFile("chapters/draft.md"))
    }

    @Test
    fun `mv into directory refuses overwrite of same-name file`() {
        writeSandboxFile("draft.md", "新")
        writeSandboxFile("chapters/draft.md", "旧")
        val r = run("mv draft.md chapters/")
        assertFalse(r.success)
        assertEquals("旧", readSandboxFile("chapters/draft.md"))
        assertEquals("新", readSandboxFile("draft.md"))
    }

    @Test
    fun `mv multi source requires existing target directory`() {
        writeSandboxFile("a.md", "A")
        writeSandboxFile("b.md", "B")
        val r = run("mv a.md b.md missing_dir/")
        assertFalse(r.success)
        assertTrue(r.output.contains("目标目录不存在"))
        assertTrue(File(root, "a.md").exists())
    }

    @Test
    fun `mv multi source moves all into directory`() {
        writeSandboxFile("a.md", "A")
        writeSandboxFile("b.md", "B")
        writeSandboxFile("covers/x.md", "X")
        File(root, "covers").mkdirs()
        val r = run("mv a.md b.md covers/")
        assertTrue(r.success)
        assertEquals("A", readSandboxFile("covers/a.md"))
        assertEquals("B", readSandboxFile("covers/b.md"))
    }

    @Test
    fun `mv multi source partial failure reports and keeps source`() {
        writeSandboxFile("a.md", "A")
        writeSandboxFile("b.md", "B")
        writeSandboxFile("covers/b.md", "已存在")
        File(root, "covers").mkdirs()
        val r = run("mv a.md b.md covers/")
        assertFalse(r.success)
        assertEquals("A", readSandboxFile("covers/a.md"))
        assertEquals("已存在", readSandboxFile("covers/b.md"))
        assertEquals("B", readSandboxFile("b.md"))
        assertTrue(r.output.contains("拒绝覆盖"))
    }

    @Test
    fun `mv glob expands basenames into directory`() {
        File(root, "covers").mkdirs()
        writeSandboxFile("cover1.png", "1")
        writeSandboxFile("cover2.png", "2")
        writeSandboxFile("other.png", "O")
        val r = run("mv cover*.png covers/")
        assertTrue(r.success)
        assertTrue(File(root, "covers/cover1.png").exists())
        assertTrue(File(root, "covers/cover2.png").exists())
        assertTrue(File(root, "other.png").exists())
        assertFalse(File(root, "cover1.png").exists())
    }

    @Test
    fun `mv glob no match fails with clear message`() {
        File(root, "covers").mkdirs()
        val r = run("mv cover*.png covers/")
        assertFalse(r.success)
        assertTrue(r.output.contains("未找到匹配文件"))
    }

    @Test
    fun `mv glob does not recurse into subdirectories`() {
        File(root, "covers").mkdirs()
        File(root, "nested").mkdirs()
        writeSandboxFile("cover1.png", "1")
        writeSandboxFile("nested/cover2.png", "2")
        val r = run("mv cover*.png covers/")
        assertTrue(r.success)
        assertTrue(File(root, "nested/cover2.png").exists())
        assertTrue(r.output.contains("共移动 1/1"))
    }

    @Test
    fun `mv single wildcard with literal target still treats as multi`() {
        File(root, "covers").mkdirs()
        writeSandboxFile("cover1.png", "1")
        // 含通配符时走多源路径：目标必须是目录（即使只匹配到一个文件）
        val r = run("mv cover*.png covers")
        assertTrue(r.success)
        assertTrue(File(root, "covers/cover1.png").exists())
    }

    // ---------------------------------------------------------- mkdir（多目录）

    @Test
    fun `mkdir creates multiple directories at once`() {
        val r = run("mkdir chapters characters outlines")
        assertTrue(r.success)
        assertTrue(File(root, "chapters").isDirectory)
        assertTrue(File(root, "characters").isDirectory)
        assertTrue(File(root, "outlines").isDirectory)
    }

    @Test
    fun `mkdir multi continues when one exists and reports it`() {
        File(root, "characters").mkdirs()
        val r = run("mkdir chapters characters")
        assertTrue(r.success)
        assertTrue(r.output.contains("已创建：chapters"))
        assertTrue(r.output.contains("已存在：characters"))
    }

    @Test
    fun `mkdir multi fails on file conflict but creates others`() {
        writeSandboxFile("a.md", "x")
        val r = run("mkdir a.md b")
        assertFalse(r.success)
        assertTrue(File(root, "b").isDirectory)
        assertTrue(r.output.contains("已存在且是文件"))
    }

    // -------------------------------------------------------------------- rm

    @Test
    fun `rm deletes file`() {
        writeSandboxFile("draft.md", "x")
        val r = run("rm draft.md")
        assertTrue(r.success)
        assertFalse(File(root, "draft.md").exists())
    }

    @Test
    fun `rm missing file fails`() {
        val r = run("rm no_such.md")
        assertFalse(r.success)
        assertTrue(r.output.contains("文件不存在"))
    }

    @Test
    fun `rm directory is rejected`() {
        File(root, "dir/nested.md").let {
            it.parentFile.mkdirs(); it.writeText("x")
        }
        val r = run("rm dir")
        assertFalse(r.success)
        assertTrue(r.output.contains("仅支持删除文件"))
        // 未发生递归删除
        assertTrue(File(root, "dir/nested.md").exists())
    }

    // ---------------------------------------------------------- write/append

    @Test
    fun `write overwrites file`() {
        val r = run("write story_summary.md --content=当前剧情已经推进到第三章。")
        assertTrue(r.success)
        assertEquals("当前剧情已经推进到第三章。", readSandboxFile("story_summary.md"))
        assertEquals("story_summary.md", r.writtenPath)
    }

    @Test
    fun `write creates parent dirs and multiline markdown`() {
        val content = "# 第一章\n\n正文段落，含 \"引号\" 与特殊字符 | < > $。\n\n- 要点一\n- 要点二"
        val r = run("write chapters/chapter_001.md --content=$content")
        assertTrue(r.success)
        assertEquals(content, readSandboxFile("chapters/chapter_001.md"))
    }

    @Test
    fun `write missing content fails clearly`() {
        val r = run("write a.md")
        assertFalse(r.success)
        assertTrue(r.output.contains("缺少内容"))
    }

    @Test
    fun `append adds to end and creates file when missing`() {
        writeSandboxFile("log.md", "第一行\n")
        val r = run("append log.md --content=第二行")
        assertTrue(r.success)
        assertEquals("第一行\n第二行", readSandboxFile("log.md"))

        val r2 = run("append new_log.md --content=新内容")
        assertTrue(r2.success)
        assertEquals("新内容", readSandboxFile("new_log.md"))
    }

    @Test
    fun `append multiline keeps original content`() {
        writeSandboxFile("log.md", "原始\n")
        val r = run("append log.md --content=第一段\n第二段\n第三段")
        assertTrue(r.success)
        assertEquals("原始\n第一段\n第二段\n第三段", readSandboxFile("log.md"))
    }

    // ------------------------------------------------------------ 安全（经执行器）

    @Test
    fun `all commands reject dotdot traversal`() {
        val outside = tmp.newFolder("outside_sandbox")
        File(outside, "secret.md").writeText("机密")
        val rootName = root.name
        val escapePath = "../${tmp.root.name}/outside_sandbox/secret.md"

        listOf(
            "cat $escapePath",
            "rm $escapePath",
            "mkdir $escapePath",
            "ls $escapePath",
            "write $escapePath --content=x",
            """rg "x" $escapePath""",
            "mv secret.md $escapePath",
        ).forEach { cmd ->
            val r = run(cmd)
            assertFalse("应拒绝越界：$cmd", r.success)
            assertTrue("应提示越界或路径非法：$cmd → ${r.output}", r.output.contains("越界") || r.output.contains(".."))
        }
    }

    @Test
    fun `chroot slash paths resolve to sandbox root without escaping`() {
        // 模型按 Unix 直觉写 find / / cat /a/b.md / ls /，应等价于 . / a/b.md / .，
        // 且绝不越出沙盒（即使 /tmp/... 真实存在于文件系统，chroot 会把它解释成沙盒内的相对路径）
        writeSandboxFile("chapters/intro.md", "hi")
        val r1 = run("find / -name \"*.md\"")
        assertTrue(r1.success)
        assertTrue(r1.output.contains("chapters/intro.md"))

        val r2 = run("ls /")
        assertTrue(r2.success)
        assertTrue(r2.output.contains("[DIR]  chapters/"))

        val r3 = run("cat /chapters/intro.md")
        assertTrue(r3.success)
        assertTrue(r3.output.contains("hi"))

        // 越出沙盒的 /tmp/... 不会被当成真实系统 /tmp，而是沙盒内 tmp/...
        val r4 = run("ls /tmp/nonexistent_dir_xxx")
        assertFalse(r4.success)
        assertTrue(r4.output.contains("目录不存在"))
    }

    @Test
    fun `windows drive letters and unc paths are still rejected`() {
        listOf(
            "cat C:/Windows/x.md",
            "ls C:/Windows",
            "write C:/evil.md --content=x",
        ).forEach { cmd ->
            val r = run(cmd)
            assertFalse("应拒绝盘符路径：$cmd", r.success)
        }
    }

    @Test
    fun `find supports -o multi-name OR groups`() {
        writeSandboxFile("radio_topics.md", "x")
        writeSandboxFile("other_topics.md", "x")
        writeSandboxFile("notes/台账.md", "x")
        writeSandboxFile("notes/普通.md", "x")
        val r = run("""find . -name "*radio*" -o -name "*台账*" -o -name "*topics*"""")
        assertTrue(r.success)
        assertTrue(r.output.contains("radio_topics.md"))
        assertTrue(r.output.contains("other_topics.md"))
        assertTrue(r.output.contains("notes/台账.md"))
        assertFalse(r.output.contains("notes/普通.md"))
    }

    @Test
    fun `rg -l lists only matching files`() {
        writeSandboxFile("a.md", "苹果")
        writeSandboxFile("b.md", "香蕉")
        writeSandboxFile("c.md", "苹果和香蕉")
        val r = run("""rg -l "苹果" .""")
        assertTrue(r.success)
        assertTrue(r.output.contains("a.md"))
        assertTrue(r.output.contains("c.md"))
        assertFalse(r.output.contains("b.md"))
        // -l 模式不应包含行内容
        assertFalse(r.output.contains("苹果"))
    }

    @Test
    fun `cannot read or delete outside via prefix confusion`() {
        // 构造兄弟目录 assistant_10，模拟前缀混淆
        val sibling = tmp.newFolder("sandbox_root10")
        val secret = File(sibling, "secret.md")
        secret.writeText("机密")
        val r = run("cat ../sandbox_root10/secret.md")
        assertFalse(r.success)
    }

    @Test
    fun `root directory itself cannot be deleted`() {
        val r = run("rm .")
        assertFalse(r.success)
        assertTrue(root.exists())
    }

    @Test
    fun `pipe redirect and chaining are rejected by executor`() {
        listOf(
            "ls | rm a.md",
            "cat a.md > b.md",
            "ls ; rm a.md",
            "ls && rm a.md",
        ).forEach { cmd ->
            val r = run(cmd)
            assertFalse("应拒绝 Shell 语法：$cmd", r.success)
        }
    }

    @Test
    fun `unknown command via executor gives clear error`() {
        val r = run("curl http://evil.com")
        assertFalse(r.success)
        assertTrue(r.output.contains("未知命令"))
    }

    @Test
    fun `empty command gives clear error`() {
        val r = run("")
        assertFalse(r.success)
    }

    // --------------------------------------------------------------- stat

    @Test
    fun `stat shows file info`() {
        writeSandboxFile("a.md", "hello")
        val r = run("stat a.md")
        assertTrue(r.success)
        assertTrue(r.output.contains("a.md"))
        assertTrue(r.output.contains("文件"))
        assertTrue(r.output.contains("大小"))
        assertTrue(r.output.contains("修改时间"))
    }

    @Test
    fun `stat on directory`() {
        File(root, "chapters").mkdirs()
        val r = run("stat chapters")
        assertTrue(r.success)
        assertTrue(r.output.contains("目录"))
    }

    @Test
    fun `stat on missing path fails`() {
        val r = run("stat no_such.md")
        assertFalse(r.success)
        assertTrue(r.output.contains("不存在"))
    }

    @Test
    fun `stat chroot path works`() {
        writeSandboxFile("chapters/intro.md", "x")
        val r = run("stat /chapters/intro.md")
        assertTrue(r.success)
        assertTrue(r.output.contains("chapters/intro.md"))
    }

    // --------------------------------------------------------------- tree

    @Test
    fun `tree shows directory structure`() {
        File(root, "chapters/arc1").mkdirs()
        writeSandboxFile("chapters/a.md", "x")
        writeSandboxFile("b.md", "x")
        val r = run("tree")
        assertTrue(r.success)
        assertTrue(r.output.contains("chapters/"))
        assertTrue(r.output.contains("a.md"))
        assertTrue(r.output.contains("b.md"))
    }

    @Test
    fun `tree respects max depth`() {
        File(root, "a/b/c").mkdirs()
        val r = run("tree -L 1")
        assertTrue(r.success)
        assertTrue(r.output.contains("a/"))
        // -L 1 不应显示 b / c
        assertFalse(r.output.contains("b/"))
    }

    @Test
    fun `tree dirs only skips files`() {
        File(root, "chapters").mkdirs()
        writeSandboxFile("chapters/a.md", "x")
        val r = run("tree --dirs-only")
        assertTrue(r.success)
        assertTrue(r.output.contains("chapters/"))
        assertFalse(r.output.contains("a.md"))
    }

    // ------------------------------------------------- ASCII 命名规范（2026-12-18）

    /** 断言命名错误信息包含修正示例。 */
    private fun assertNamingError(r: CommandResult, hint: String = "jinri_shoucang.md") {
        assertFalse("应拒绝：${r.output}", r.success)
        assertTrue("错误应含命名提示：${r.output}", r.output.contains(hint))
    }

    @Test
    fun `write new chinese filename is rejected`() {
        val r = run("write 今日收藏.md --content=正文")
        assertNamingError(r)
        assertFalse("文件不应被创建", File(root, "今日收藏.md").exists())
    }

    @Test
    fun `write new ascii names are allowed`() {
        assertTrue(run("write jinri_shoucang.md --content=正文").success)
        assertTrue(run("write character_settings/notes.md --content=正文").success)
        assertTrue(File(root, "character_settings/notes.md").exists())
    }

    @Test
    fun `write new chinese parent dir is rejected`() {
        val r = run("write 新目录/notes.md --content=正文")
        assertNamingError(r)
        assertFalse(File(root, "新目录").exists())
    }

    @Test
    fun `write existing chinese file overwrite is allowed`() {
        writeSandboxFile("今日收藏.md", "旧内容")
        val r = run("write 今日收藏.md --content=新内容")
        assertTrue("覆盖历史中文文件不应被拒绝：${r.output}", r.success)
        assertEquals("新内容", readSandboxFile("今日收藏.md"))
    }

    @Test
    fun `append existing chinese file is allowed and new chinese file rejected`() {
        writeSandboxFile("今日收藏.md", "第一行")
        assertTrue(run("append 今日收藏.md --content=第二行").success)
        assertEquals("第一行第二行", readSandboxFile("今日收藏.md"))
        assertNamingError(run("append 新收藏.md --content=正文"))
    }

    @Test
    fun `mkdir chinese rejected and ascii allowed`() {
        assertNamingError(run("mkdir 人物设定/"))
        assertFalse(File(root, "人物设定").exists())
        assertTrue(run("mkdir characters/ outlines/").success)
    }

    @Test
    fun `existing chinese dir stays accessible and accepts new ascii file`() {
        File(root, "中文目录").mkdirs()
        writeSandboxFile("中文目录/旧笔记.md", "历史内容")
        // 读取 / 搜索 / 删除历史中文文件不受影响
        assertTrue(run("cat 中文目录/旧笔记.md").output.contains("历史内容"))
        assertTrue(run("rg \"历史内容\" .").output.contains("中文目录/旧笔记.md"))
        assertTrue(run("ls 中文目录/").output.contains("旧笔记.md"))
        // 已存在中文目录下新建 ASCII 文件合法
        assertTrue(run("write 中文目录/new_note.md --content=x").success)
        assertTrue(File(root, "中文目录/new_note.md").exists())
        // 已存在中文目录下新建中文文件被拒绝
        assertNamingError(run("write 中文目录/新笔记.md --content=x"))
    }

    @Test
    fun `rm existing chinese file is allowed`() {
        writeSandboxFile("今日收藏.md", "x")
        val r = run("rm 今日收藏.md")
        assertTrue("删除历史中文文件不应被拒绝：${r.output}", r.success)
        assertFalse(File(root, "今日收藏.md").exists())
    }

    @Test
    fun `mv rename chinese to english is allowed`() {
        writeSandboxFile("books/今日收藏.md", "x")
        val r = run("mv books/今日收藏.md books/jinri_shoucang.md")
        assertTrue("中文改英文重命名应合法：${r.output}", r.success)
        assertTrue(File(root, "books/jinri_shoucang.md").exists())
        assertFalse(File(root, "books/今日收藏.md").exists())
    }

    @Test
    fun `mv rename english to chinese is rejected`() {
        writeSandboxFile("books/old.md", "x")
        val r = run("mv books/old.md books/今日收藏.md")
        assertNamingError(r)
        assertTrue("源文件应保留", File(root, "books/old.md").exists())
    }

    @Test
    fun `mv merge into existing dir keeps source name without rename check`() {
        File(root, "books").mkdirs()
        File(root, "归档").mkdirs()
        writeSandboxFile("books/今日收藏.md", "x")
        // 并入已存在目录沿用源文件名，属于移动而非新命名，应放行
        val r = run("mv books/今日收藏.md 归档/")
        assertTrue("移动历史中文文件到已有目录不应被拒绝：${r.output}", r.success)
        assertTrue(File(root, "归档/今日收藏.md").exists())
    }

    @Test
    fun `mv into not-existing chinese dir name is rejected`() {
        writeSandboxFile("a.md", "x")
        assertNamingError(run("mv a.md 新目录/"))
    }

    @Test
    fun `cp to new chinese name is rejected and ascii allowed`() {
        writeSandboxFile("template.md", "内容")
        assertNamingError(run("cp template.md 今日收藏.md"))
        assertTrue(run("cp template.md jinri_shoucang.md").success)
        assertTrue(File(root, "jinri_shoucang.md").exists())
        // 并入已存在目录沿用源名放行
        File(root, "归档").mkdirs()
        writeSandboxFile("books/今日收藏.md", "x")
        assertTrue(run("cp books/今日收藏.md 归档/").success)
        assertTrue(File(root, "归档/今日收藏.md").exists())
    }

    @Test
    fun `url encoded filename is rejected`() {
        val r = run("write %E4%BB%8A%E6%97%A5.md --content=正文")
        assertNamingError(r)
    }

    @Test
    fun `convert chinese source name rejected with rename guidance`() {
        val convertingExecutor = SandboxCommandExecutor(root) { _, _ -> true }
        writeSandboxFile("今日收藏.webp", "fake-image")
        val r = convertingExecutor.execute("convert 今日收藏.webp")
        assertFalse(r.success)
        assertTrue("应给出 mv 重命名引导：${r.output}", r.output.contains("mv"))
        assertFalse("不应产生转换产物", File(root, "今日收藏_converted.png").exists())
    }

    @Test
    fun `convert ascii source name allowed`() {
        val convertingExecutor = SandboxCommandExecutor(root) { _, _ -> true }
        writeSandboxFile("image.webp", "fake-image")
        val r = convertingExecutor.execute("convert image.webp")
        assertTrue("ASCII 源名应正常转换：${r.output}", r.success)
        assertTrue(r.output.contains("image_converted.png"))
    }

    @Test
    fun `batch inherits naming rule for subcommands`() {
        // batch 任一子命令失败立即停止后续：第一条合法（已执行），第二条中文命名失败
        val r = run("batch\n  mkdir characters/\n  mkdir 人物设定/")
        assertFalse("batch 内 mkdir 中文目录应失败：${r.output}", r.success)
        assertTrue(File(root, "characters").exists())
        assertFalse(File(root, "人物设定").exists())
    }

    @Test
    fun `replace content of existing chinese file is allowed`() {
        writeSandboxFile("今日收藏.md", "苹果与梨")
        val r = run("replace 今日收藏.md --old=苹果 --new=橘子")
        assertTrue("replace 不创建新文件，历史中文文件应可编辑：${r.output}", r.success)
        assertEquals("橘子与梨", readSandboxFile("今日收藏.md"))
    }

    @Test
    fun `help mentions ascii naming rule`() {
        val r = run("help")
        assertTrue(r.output.contains("ASCII"))
        assertTrue(r.output.contains("拼音"))
    }

    // --------------------------------------------------------------- cp

    @Test
    fun `cp copies file to new destination`() {
        writeSandboxFile("src.md", "content")
        val r = run("cp src.md dst.md")
        assertTrue(r.success)
        assertEquals("content", readSandboxFile("dst.md"))
    }

    @Test
    fun `cp refuses to overwrite existing file`() {
        writeSandboxFile("src.md", "a")
        writeSandboxFile("dst.md", "b")
        val r = run("cp src.md dst.md")
        assertFalse(r.success)
        assertTrue(r.output.contains("拒绝覆盖"))
    }

    @Test
    fun `cp into existing directory merges`() {
        writeSandboxFile("src.md", "a")
        File(root, "target_dir").mkdirs()
        val r = run("cp src.md target_dir/")
        assertTrue(r.success)
        assertEquals("a", readSandboxFile("target_dir/src.md"))
    }

    @Test
    fun `cp refuses directory source`() {
        File(root, "dir_a").mkdirs()
        val r = run("cp dir_a dir_b")
        assertFalse(r.success)
        assertTrue(r.output.contains("不支持目录复制"))
    }

    // --------------------------------------------------------------- replace

    @Test
    fun `replace unique match succeeds`() {
        writeSandboxFile("a.md", "老内容 和别的")
        val r = run("replace a.md --old=老内容 --new=新内容")
        assertTrue(r.success)
        assertTrue(r.output.contains("已替换"))
        assertEquals("新内容 和别的", readSandboxFile("a.md"))
    }

    @Test
    fun `replace no match is a soft error`() {
        writeSandboxFile("a.md", "内容")
        val r = run("replace a.md --old=不存在的词 --new=x")
        assertTrue(r.success)
        assertTrue(r.output.contains("未找到"))
    }

    @Test
    fun `replace multiple matches is a hard error`() {
        writeSandboxFile("a.md", "苹果 苹果")
        val r = run("replace a.md --old=苹果 --new=梨")
        assertFalse(r.success)
        assertTrue(r.output.contains("匹配到 2 处"))
    }

    // --------------------------------------------------------------- cat fuzzy

    @Test
    fun `cat fuzzy matches unique basename`() {
        writeSandboxFile("chapters/story.md", "正文")
        val r = run("cat story.md")
        assertTrue(r.success)
        assertTrue(r.output.contains("正文"))
        assertTrue(r.output.contains("chapters/story.md"))
    }

    @Test
    fun `cat fuzzy lists multiple candidates`() {
        writeSandboxFile("a/story.md", "x")
        writeSandboxFile("b/story.md", "y")
        val r = run("cat story.md")
        assertFalse(r.success)
        assertTrue(r.output.contains("a/story.md"))
        assertTrue(r.output.contains("b/story.md"))
    }

    @Test
    fun `cat fuzzy no match returns not found`() {
        val r = run("cat definitely_not_exist.md")
        assertFalse(r.success)
        assertTrue(r.output.contains("文件不存在"))
    }

    // --------------------------------------------------------------- batch

    @Test
    fun `batch runs multiple commands in order`() {
        val script = "batch\n  mkdir novel/chapters\n  mkdir novel/characters"
        val r = run(script)
        assertTrue(r.success)
        assertTrue(File(root, "novel/chapters").isDirectory)
        assertTrue(File(root, "novel/characters").isDirectory)
    }

    @Test
    fun `batch stops on first failure`() {
        writeSandboxFile("existing.md", "x")
        val script = "batch\n  mkdir ok_dir\n  rm existing.md\n  cp src.md dst.md\n  mkdir after_fail"
        val r = run(script)
        assertFalse(r.success)
        // 成功的操作保留
        assertTrue(File(root, "ok_dir").isDirectory)
        assertFalse(File(root, "existing.md").exists())
        // 失败后的命令没执行
        assertFalse(File(root, "dst.md").exists())
        assertFalse(File(root, "after_fail").exists())
    }

    @Test
    fun `batch rejects non-whitelist command`() {
        val script = "batch\n  write x.md --content=正文"
        val r = run(script)
        assertFalse(r.success)
        assertTrue(r.output.contains("不在 batch 白名单"))
    }

    @Test
    fun `batch rejects nested batch`() {
        val script = "batch\n  batch\n    mkdir x"
        val r = run(script)
        assertFalse(r.success)
    }
}
