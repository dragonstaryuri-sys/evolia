package me.rerere.tts.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TTS Token 识别规则测试：URL / 路径 / 文件名 / 裸域名 / UUID / 版本号 / 日期
 * 的保护区间识别，以及普通自然语言不被误保护。
 */
class TtsTokensTest {

    private fun ranges(text: String) = TtsTokens.findProtectedRanges(text)

    private fun firstRange(text: String): IntRange = ranges(text).first()

    private fun tokenOf(text: String): String {
        val r = firstRange(text)
        return text.substring(r.first, r.last + 1)
    }

    @Test
    fun `URL 含查询参数整体受保护`() {
        val text = "请访问 https://example.com/docs?page=1&lang=zh 查看说明。"
        assertTrue(tokenOf(text).startsWith("https://"))
        val r = firstRange(text)
        // ? 与 & 不应落在保护区间之外
        assertTrue(r.contains(text.indexOf("?")))
        assertTrue(r.contains(text.indexOf("&")))
    }

    @Test
    fun `URL 尾部中文句号不在保护区间内`() {
        val text = "访问 https://example.com/docs。下一句"
        val r = firstRange(text)
        assertFalse(r.contains(text.indexOf("。")))
    }

    @Test
    fun `www 开头的链接受保护`() {
        val text = "详见 www.example.com/docs 说明。"
        assertTrue(tokenOf(text).startsWith("www."))
    }

    @Test
    fun `带已知扩展名的文件名受保护`() {
        for (name in listOf("config.json", "TTS.kt", "AndroidManifest.xml", "report.final.v2.pdf", "数据表.xlsx")) {
            val text = "请检查 $name 中的内容。"
            assertTrue("应保护文件名: $name", ranges(text).isNotEmpty())
            assertTrue(tokenOf(text).contains(name))
        }
    }

    @Test
    fun `裸域名受保护`() {
        val text = "请访问 example.com 查看说明。"
        assertTrue(tokenOf(text) == "example.com")
    }

    @Test
    fun `UUID 受保护`() {
        val text = "任务 ID 是 550e8400-e29b-41d4-a716-446655440000，处理完成。"
        assertEquals("550e8400-e29b-41d4-a716-446655440000", tokenOf(text))
    }

    @Test
    fun `绝对路径受保护`() {
        for (path in listOf(
            "/storage/emulated/0/Download/report.pdf",
            "C:\\Users\\Alice\\Downloads\\report.pdf",
            "/home/user/project/config.json"
        )) {
            val text = "文件在 $path 里。"
            assertTrue("应保护路径: $path", ranges(text).isNotEmpty())
        }
    }

    @Test
    fun `版本号与日期受保护`() {
        assertEquals("v1.2.3", tokenOf("当前版本是 v1.2.3，请继续测试。"))
        assertEquals("2026.12.25", tokenOf("发布日期是 2026.12.25，请确认。"))
        assertEquals("1.2.3", tokenOf("依赖升级到 1.2.3 了。"))
    }

    @Test
    fun `普通英文句点与缩写不受保护`() {
        // Hello. 的句点必须保持「可分句」状态
        val text = "Hello. How are you?"
        val dotIndex = text.indexOf('.')
        assertFalse(TtsTokens.isIndexProtected(ranges(text), dotIndex))
        // e.g 也不应被当作域名保护
        assertFalse(ranges("例如 e.g. this").isNotEmpty())
    }

    @Test
    fun `小数与百分号数字的保护不影响句子结构`() {
        // 3.5 属于数字结构，应受保护（句点不切分）
        assertTrue(ranges("价格是3.5元。").isNotEmpty())
    }

    @Test
    fun `普通中文无任何保护区间`() {
        assertTrue(ranges("你好呀，今天过得怎么样？我很想你。").isEmpty())
    }

    @Test
    fun `相对项目路径具有语义时保留识别但不属于绝对路径`() {
        // app/src/main/java/example/TTS.kt 是相对路径：作为文件名/域名受保护，但不进入绝对路径过滤
        val text = "请修改 app/src/main/java/example/TTS.kt 中的逻辑。"
        assertTrue(ranges(text).isNotEmpty())
    }
}
