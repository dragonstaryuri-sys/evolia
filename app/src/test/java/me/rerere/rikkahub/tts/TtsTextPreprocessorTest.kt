package me.rerere.rikkahub.tts

import me.rerere.rikkahub.data.datastore.TtsFilterMode
import me.rerere.rikkahub.data.datastore.TtsTextFilterRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TTS 统一预处理测试（对应优化方案测试用例 9.1 / 9.2 / 9.12 / 9.13 / 9.14 / 9.15 等）。
 */
class TtsTextPreprocessorTest {

    private fun preprocess(text: String, filterEmojis: Boolean = false): String =
        TtsTextPreprocessor.preprocess(text, TtsTextPreprocessor.Config(filterEmojis = filterEmojis))

    @Test
    fun `普通中文不发生变化`() {
        val text = "你好呀，今天过得怎么样？我很想你。"
        assertEquals(text, preprocess(text))
    }

    @Test
    fun `普通英文不发生变化且保留句点`() {
        val text = "Hello. How are you? I am fine."
        assertEquals(text, preprocess(text))
    }

    @Test
    fun `Markdown 加粗与链接保留可读文字过滤地址`() {
        val out = preprocess(
            "请查看 **配置说明**。\n\n[点击下载](https://example.com/report.pdf)\n\n![图片](https://example.com/image.png)"
        )
        assertTrue(out.contains("配置说明"))
        assertTrue(out.contains("点击下载"))
        assertTrue(out.contains("图片"))
        assertTrue(!out.contains("https://"))
        assertTrue(!out.contains("**"))
        assertTrue(!out.contains("["))
    }

    @Test
    fun `代码块默认不朗读`() {
        val out = preprocess(
            "请参考下面的代码：\n\n```kotlin\nfun main() {\n    println(\"Hello\")\n}\n```"
        )
        assertTrue(out.contains("请参考下面的代码"))
        assertTrue(!out.contains("println"))
        assertTrue(!out.contains("```"))
    }

    @Test
    fun `行内代码保留有意义的技术信息`() {
        val out = preprocess("请修改 `config.json` 中的配置。")
        assertTrue(out.contains("config.json"))
        assertTrue(!out.contains("`"))
    }

    @Test
    fun `Emoji 过滤开启时移除且不产生异常空白`() {
        assertEquals(
            "你好呀！今天过得怎么样？",
            preprocess("你好呀！😊😊 今天过得怎么样？❤️", filterEmojis = true)
        )
    }

    @Test
    fun `Emoji 过滤关闭时保留`() {
        assertEquals("好的 😊", preprocess("好的 😊"))
    }

    @Test
    fun `仅剩链接时返回空跳过合成`() {
        assertEquals("", preprocess("https://example.com"))
        // 链接无可读文字 → 清洗后为空，跳过合成
        assertEquals("", preprocess("[](https://example.com/file.zip)"))
        // 链接有可读文字 → 保留文字，不判空
        assertEquals("下载", preprocess("[下载](https://example.com/file.zip)"))
    }

    @Test
    fun `文件生成场景过滤文件名`() {
        assertEquals(
            "我已经帮你生成了文件，你可以点击下面的链接下载。",
            preprocess("我已经帮你生成了文件 report.pdf，你可以点击下面的链接下载。")
        )
    }

    @Test
    fun `技术讨论场景保留文件名`() {
        assertEquals(
            "请检查 config.json 中的 api_key 字段。",
            preprocess("请检查 config.json 中的 api_key 字段。")
        )
    }

    @Test
    fun `UUID 与路径过滤`() {
        assertTrue(
            !preprocess("任务 ID 是 550e8400-e29b-41d4-a716-446655440000，处理完成。").contains("550e8400")
        )
        assertTrue(
            !preprocess("已保存到 /storage/emulated/0/Download/report.pdf，请查看。").contains("/storage/")
        )
    }

    @Test
    fun `ONLY_READ 规则只朗读括号内内容`() {
        val config = TtsTextPreprocessor.Config(
            filterRules = listOf(TtsTextFilterRule(pattern = "()", mode = TtsFilterMode.ONLY_READ))
        )
        assertEquals(
            "重要",
            TtsTextPreprocessor.preprocess("（重要）普通内容", config)
        )
    }

    @Test
    fun `SKIP 规则删除括号内内容`() {
        val config = TtsTextPreprocessor.Config(
            filterRules = listOf(TtsTextFilterRule(pattern = "[]", mode = TtsFilterMode.SKIP))
        )
        assertEquals(
            "请忽略说明。",
            TtsTextPreprocessor.preprocess("请忽略【内部】说明。", config)
        )
    }

    @Test
    fun `预处理幂等`() {
        val text = "访问 https://example.com/docs 查看说明。已生成文件 report.pdf。版本 v1.2.3。"
        val once = preprocess(text)
        val twice = preprocess(once)
        assertEquals(once, twice)
    }

    @Test
    fun `空白输入返回空`() {
        assertEquals("", preprocess("   "))
        assertEquals("", preprocess(""))
    }
}
