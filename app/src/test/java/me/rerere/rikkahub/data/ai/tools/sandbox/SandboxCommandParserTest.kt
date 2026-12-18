package me.rerere.rikkahub.data.ai.tools.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * sandbox_command 解析器测试（纯 JVM）。
 *
 * 覆盖：正常解析、空格、引号、转义、多参数、特殊字符、多行/长文本内容、
 * 参数缺失、未知命令、未知选项、Shell 语法拒绝、--content= 边界。
 */
class SandboxCommandParserTest {

    /** 断言命令解析失败且错误信息包含指定关键词。 */
    private fun expectParseError(command: String, contains: String) {
        val e = runCatching { SandboxCommandParser.parse(command) }.exceptionOrNull()
        assertTrue("应解析失败：$command", e is SandboxCommandException)
        assertTrue("消息应包含「$contains」，实际：${e?.message}", e?.message?.contains(contains) == true)
    }

    // ------------------------------------------------------------ 正常解析

    @Test
    fun `simple command without args`() {
        val cmd = SandboxCommandParser.parse("ls")
        assertEquals("ls", cmd.name)
        assertEquals(emptyList<String>(), cmd.args)
        assertTrue(cmd.options.isEmpty())
        assertNull(cmd.contentRest)
    }

    @Test
    fun `command with positional args`() {
        val cmd = SandboxCommandParser.parse("mv draft.md chapters/draft.md")
        assertEquals("mv", cmd.name)
        assertEquals(listOf("draft.md", "chapters/draft.md"), cmd.args)
    }

    @Test
    fun `command with space separated args`() {
        val cmd = SandboxCommandParser.parse("rg  隐瞒身份   chapters/")
        assertEquals(listOf("隐瞒身份", "chapters/"), cmd.args)
    }

    @Test
    fun `command name is case insensitive`() {
        val cmd = SandboxCommandParser.parse("LS -R")
        assertEquals("ls", cmd.name)
        assertTrue(cmd.options.containsKey("-R"))
    }

    @Test
    fun `help with command arg`() {
        val cmd = SandboxCommandParser.parse("help rg")
        assertEquals("help", cmd.name)
        assertEquals(listOf("rg"), cmd.args)
    }

    @Test
    fun `helpfoo is not help`() {
        expectParseError("helpfoo", "未知命令")
    }

    // ------------------------------------------------------------ 引号与转义

    @Test
    fun `double quoted arg keeps spaces`() {
        val cmd = SandboxCommandParser.parse("""rg "隐瞒身份 的情节" .""")
        assertEquals(listOf("隐瞒身份 的情节", "."), cmd.args)
    }

    @Test
    fun `single quoted arg keeps spaces`() {
        val cmd = SandboxCommandParser.parse("""cat --section '人物 关系' story.md""")
        assertEquals("人物 关系", cmd.options["--section"])
        assertEquals(listOf("story.md"), cmd.args)
    }

    @Test
    fun `escaped chars inside double quotes`() {
        val cmd = SandboxCommandParser.parse("""rg "quote \" and backslash \\" .""")
        assertEquals("""quote " and backslash \""", cmd.args[0])
    }

    @Test
    fun `escaped space outside quotes joins one token`() {
        val cmd = SandboxCommandParser.parse("""cat my\ file.md""")
        assertEquals(listOf("my file.md"), cmd.args)
    }

    @Test
    fun `shell chars inside quotes are allowed`() {
        val cmd = SandboxCommandParser.parse("""rg "a|b & c > d" .""")
        assertEquals("a|b & c > d", cmd.args[0])
    }

    @Test
    fun `unclosed quote is rejected`() {
        runCatching { SandboxCommandParser.parse("""rg "unclosed .""") }
            .onSuccess { throw AssertionError("应拒绝未闭合引号") }
            .exceptionOrNull()?.let { assertTrue(it.message!!.contains("引号未闭合")) }
    }

    // ---------------------------------------------------------- Shell 语法拒绝

    @Test
    fun `pipe is rejected`() {
        expectParseError("ls | rm -rf /", "不支持")
    }

    @Test
    fun `redirect is rejected`() {
        runCatching { SandboxCommandParser.parse("cat a.md > b.md") }
            .exceptionOrNull()?.let { assertTrue(it.message!!.contains("不支持")) }
    }

    @Test
    fun `chaining is rejected`() {
        runCatching { SandboxCommandParser.parse("ls ; rm a.md") }
            .exceptionOrNull()?.let { assertTrue(it.message!!.contains("不支持")) }
        runCatching { SandboxCommandParser.parse("ls && rm a.md") }
            .exceptionOrNull()?.let { assertTrue(it.message!!.contains("不支持")) }
    }

    @Test
    fun `backtick substitution is rejected`() {
        // 反引号在命令部分被拒绝；但 --content= 边界内是合法正文（Markdown 可含反引号）
        runCatching { SandboxCommandParser.parse("rg `whoami` .") }
            .exceptionOrNull()?.let { assertTrue(it.message!!.contains("反引号")) }
        val ok = SandboxCommandParser.parse("write a.md --content=`code`")
        assertEquals("`code`", ok.contentRest)
    }

    @Test
    fun `command substitution is rejected`() {
        runCatching { SandboxCommandParser.parse("rg $(whoami) .") }
            .exceptionOrNull()?.let { assertTrue(it.message!!.contains("命令替换")) }
    }

    // --------------------------------------------------------------- 选项

    @Test
    fun `rg options parsed`() {
        val cmd = SandboxCommandParser.parse("""rg -n -i -C 3 -g "*.md" "关键词" .""")
        assertTrue(cmd.options.containsKey("-n"))
        assertTrue(cmd.options.containsKey("-i"))
        assertEquals("3", cmd.options["-C"])
        assertEquals("*.md", cmd.options["-g"])
        assertEquals(listOf("关键词", "."), cmd.args)
    }

    @Test
    fun `rg combined short flags`() {
        val cmd = SandboxCommandParser.parse("""rg -ni "x" .""")
        assertTrue(cmd.options.containsKey("-n"))
        assertTrue(cmd.options.containsKey("-i"))
    }

    // --------------------------------------------------- 短选项附值（新增兼容）

    @Test
    fun `rg attached value -A6 equals -A 6`() {
        val cmd = SandboxCommandParser.parse("""rg -n -A6 "关键词" books/""")
        assertEquals("6", cmd.options["-A"])
        assertTrue(cmd.options.containsKey("-n"))
        assertEquals(listOf("关键词", "books/"), cmd.args)
    }

    @Test
    fun `rg attached value -B6 -C6`() {
        val cmd = SandboxCommandParser.parse("""rg -B6 -C6 "x" .""")
        assertEquals("6", cmd.options["-B"])
        assertEquals("6", cmd.options["-C"])
    }

    @Test
    fun `rg attached glob short option`() {
        val cmd = SandboxCommandParser.parse("""rg -n -g*.md "x" .""")
        assertEquals("*.md", cmd.options["-g"])
    }

    @Test
    fun `rg attached glob with quotes after flag`() {
        // -g"*.md"：引号紧跟短选项，等价附值写法
        val cmd = SandboxCommandParser.parse("""rg -n -g"*.md" "x" .""")
        assertEquals("*.md", cmd.options["-g"])
    }

    @Test
    fun `combined short flags with attached value -nA6`() {
        val cmd = SandboxCommandParser.parse("""rg -nA6 "x" .""")
        assertTrue(cmd.options.containsKey("-n"))
        assertEquals("6", cmd.options["-A"])
        assertEquals(listOf("x", "."), cmd.args)
    }

    @Test
    fun `tree attached value -L3`() {
        val cmd = SandboxCommandParser.parse("tree novel/ -L3")
        assertEquals("3", cmd.options["-L"])
    }

    @Test
    fun `boolean flag is not misjudged as taking value`() {
        // -n 是布尔选项：-n6 中的 6 不是 -n 的值，应报未知选项而非静默赋值
        expectParseError("""rg -n6 "x" .""", "无法识别的选项")
    }

    @Test
    fun `trailing value flag consumes next token`() {
        val cmd = SandboxCommandParser.parse("""rg -nA "x" .""")
        assertEquals("x", cmd.options["-A"])
        assertEquals(listOf("."), cmd.args)
    }

    // ------------------------------------------------------- 长选项写法

    @Test
    fun `long option separated by space`() {
        val cmd = SandboxCommandParser.parse("cat test.md --lines 180:200")
        assertEquals("180:200", cmd.options["--lines"])
    }

    @Test
    fun `long option missing separator is rejected with correct example`() {
        val e = runCatching { SandboxCommandParser.parse("cat test.md --lines180:200") }
            .exceptionOrNull()
        assertTrue("应解析失败：--lines180:200", e is SandboxCommandException)
        assertTrue("消息应包含选项名，实际：${e?.message}", e?.message?.contains("--lines") == true)
        assertTrue("消息应给出正确示例，实际：${e?.message}", e?.message?.contains("--lines 180:200") == true)
    }

    @Test
    fun `unknown long option is not mistaken for missing separator`() {
        // --lines-fake-xxx 是独立的未知选项（剩余段以 - 开头），不是 --lines 缺分隔符
        expectParseError("cat test.md --lines-fake-xxx", "未知选项")
    }

    @Test
    fun `filename with space stays one token`() {
        val cmd = SandboxCommandParser.parse("""cat "my file.md" --lines 10:20""")
        assertEquals(listOf("my file.md"), cmd.args)
        assertEquals("10:20", cmd.options["--lines"])
    }

    @Test
    fun `search phrase with space stays one token`() {
        val cmd = SandboxCommandParser.parse("""rg "hello world" .""")
        assertEquals(listOf("hello world", "."), cmd.args)
    }

    @Test
    fun `find options parsed`() {
        val cmd = SandboxCommandParser.parse("""find chapters/ -name "chapter_*.md" -type f""")
        assertEquals("chapter_*.md", cmd.options["-name"])
        assertEquals("f", cmd.options["-type"])
        assertEquals(listOf("chapters/"), cmd.args)
    }

    @Test
    fun `cat inline option value`() {
        val cmd = SandboxCommandParser.parse("cat timeline.md --lines=20:50")
        assertEquals("20:50", cmd.options["--lines"])
    }

    @Test
    fun `unknown option is rejected`() {
        expectParseError("ls --deep", "未知选项")
    }

    @Test
    fun `option missing value is rejected`() {
        expectParseError("cat story.md --section", "缺少参数值")
    }

    @Test
    fun `unknown command is rejected`() {
        expectParseError("curl http://evil.com", "未知命令")
    }

    @Test
    fun `empty command is rejected`() {
        runCatching { SandboxCommandParser.parse("   ") }
            .exceptionOrNull()?.let { assertTrue(it.message!!.contains("命令为空")) }
    }

    // -------------------------------------------------------- --content= 边界

    @Test
    fun `content rest captures everything after boundary`() {
        val cmd = SandboxCommandParser.parse("write story_summary.md --content=当前剧情已经推进到第三章。 --not-an-option")
        assertEquals("当前剧情已经推进到第三章。 --not-an-option", cmd.contentRest)
        assertEquals(listOf("story_summary.md"), cmd.args)
    }

    @Test
    fun `content rest supports multiline and markdown`() {
        val content = "# 第一章\n\n正文第一段，含 \"引号\" 与 --content=假边界。\n\n- 列表项\n"
        val cmd = SandboxCommandParser.parse("write chapters/chapter_001.md --content=$content")
        assertEquals(content.trimEnd(), cmd.contentRest)
    }

    @Test
    fun `content rest keeps quotes verbatim`() {
        val cmd = SandboxCommandParser.parse("""write a.md --content="quoted" text""")
        assertEquals("\"quoted\" text", cmd.contentRest)
    }

    @Test
    fun `content via quoted token also works`() {
        val cmd = SandboxCommandParser.parse("""write a.md --content "多行
正文" """)
        assertEquals("多行\n正文", cmd.options["--content"])
        assertNull(cmd.contentRest)
        assertEquals(listOf("a.md"), cmd.args)
    }

    @Test
    fun `write without content is parsed so executor can error`() {
        val cmd = SandboxCommandParser.parse("write a.md")
        assertNull(cmd.contentRest)
        assertTrue(cmd.options["--content"] == null)
    }

    @Test
    fun `append boundary works same as write`() {
        val cmd = SandboxCommandParser.parse("append log.md --content=新增一行")
        assertEquals("append", cmd.name)
        assertEquals("新增一行", cmd.contentRest)
    }
}
