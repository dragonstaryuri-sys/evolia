package me.rerere.tts.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TTS 机器信息过滤规则测试（对应优化方案测试用例 9.3 / 9.5 / 9.6 / 9.7 / 9.8 / 9.9 / 9.15 / 9.16）。
 */
class TtsMachineTextFilterTest {

    @Test
    fun `URL 过滤保留自然语言`() {
        assertEquals(
            "你可以访问查看相关说明。",
            TtsMachineTextFilter.filterForSpeech("你可以访问 https://example.com/docs 查看相关说明。")
        )
    }

    @Test
    fun `带查询参数的 URL 过滤`() {
        val out = TtsMachineTextFilter.filterForSpeech("配置页是 https://example.com/settings?page=2，进去看看。")
        assertTrue(!out.contains("https://") && !out.contains("page=2"))
        assertTrue(out.contains("配置页是") && out.contains("进去看看"))
    }

    @Test
    fun `www 链接过滤`() {
        val out = TtsMachineTextFilter.filterForSpeech("官网 www.example.com 欢迎访问。")
        assertTrue(!out.contains("www."))
        assertTrue(out.contains("欢迎访问"))
    }

    @Test
    fun `文件生成场景过滤文件名`() {
        assertEquals(
            "我已经帮你生成了文件，你可以点击下面的链接下载。",
            TtsMachineTextFilter.filterForSpeech("我已经帮你生成了文件 report.pdf，你可以点击下面的链接下载。")
        )
    }

    @Test
    fun `附件与上传场景过滤文件名`() {
        assertTrue(!TtsMachineTextFilter.filterForSpeech("请查看附件 notes.txt。").contains("notes.txt"))
        assertTrue(!TtsMachineTextFilter.filterForSpeech("文件已上传 data.zip，请查收。").contains("data.zip"))
    }

    @Test
    fun `技术讨论场景保留文件名`() {
        assertEquals(
            "请检查 config.json 中的 api_key 字段。",
            TtsMachineTextFilter.filterForSpeech("请检查 config.json 中的 api_key 字段。")
        )
        assertEquals(
            "问题可能出现在 TTS.kt 的 startAutoRead 方法中。",
            TtsMachineTextFilter.filterForSpeech("问题可能出现在 TTS.kt 的 startAutoRead 方法中。")
        )
        assertEquals(
            "检查 AndroidManifest.xml 中的权限声明。",
            TtsMachineTextFilter.filterForSpeech("检查 AndroidManifest.xml 中的权限声明。")
        )
    }

    @Test
    fun `技术讨论中含弱词文件但无传输语境时保留`() {
        assertEquals(
            "请修改 app/build.gradle.kts 中的依赖配置。",
            TtsMachineTextFilter.filterForSpeech("请修改 app/build.gradle.kts 中的依赖配置。")
        )
    }

    @Test
    fun `绝对路径过滤`() {
        assertEquals(
            "文件已经保存到，请查看。",
            TtsMachineTextFilter.filterForSpeech("文件已经保存到 /storage/emulated/0/Download/report.pdf，请查看。")
        )
        val win = TtsMachineTextFilter.filterForSpeech("日志在 C:\\Users\\Alice\\Downloads\\a.log 下。")
        assertTrue(!win.contains("C:\\"))
        val home = TtsMachineTextFilter.filterForSpeech("配置位于 /home/user/project/config.json 中。")
        assertTrue(!home.contains("/home/"))
    }

    @Test
    fun `UUID 过滤保留前后自然语言`() {
        assertEquals(
            "本次任务 ID 是，已经处理完成。",
            TtsMachineTextFilter.filterForSpeech("本次任务 ID 是 550e8400-e29b-41d4-a716-446655440000，已经处理完成。")
        )
    }

    @Test
    fun `版本号与日期不被过滤`() {
        assertEquals(
            "当前版本是 v1.2.3，请继续测试。",
            TtsMachineTextFilter.filterForSpeech("当前版本是 v1.2.3，请继续测试。")
        )
        assertEquals(
            "发布日期是 2026.12.25，请确认。",
            TtsMachineTextFilter.filterForSpeech("发布日期是 2026.12.25，请确认。")
        )
    }

    @Test
    fun `仅剩链接时清洗为空`() {
        assertEquals("", TtsMachineTextFilter.filterForSpeech("https://example.com").trim())
        assertEquals("", TtsMachineTextFilter.filterForSpeech("https://example.com\nwww.example.com").trim())
    }

    @Test
    fun `过滤后不产生异常连续标点`() {
        val out = TtsMachineTextFilter.filterForSpeech("文件是 report.pdf，，，请查看！！！")
        assertEquals("文件是 report.pdf，请查看！", out)
    }

    @Test
    fun `清洗合并多余空白与中文间空格`() {
        assertEquals("你好，世界。", TtsMachineTextFilter.cleanup("你好，  世界。"))
        assertEquals(
            "你可以访问查看说明。",
            TtsMachineTextFilter.cleanup("你可以访问  查看说明。")
        )
    }

    @Test
    fun `尾部悬空逗号补句号`() {
        assertEquals("点击下面的链接下载。", TtsMachineTextFilter.cleanup("点击下面的链接下载，"))
    }

    @Test
    fun `空括号残留清理`() {
        assertEquals("附件如下。", TtsMachineTextFilter.filterForSpeech("附件（report.pdf）如下。"))
    }

    @Test
    fun `过滤幂等`() {
        val text = "访问 https://example.com/docs 查看说明。已生成文件 report.pdf。"
        val once = TtsMachineTextFilter.filterForSpeech(text)
        val twice = TtsMachineTextFilter.filterForSpeech(once)
        assertEquals(once, twice)
    }

    @Test
    fun `正常中文标点不被无差别删除`() {
        val text = "你好呀，今天过得怎么样？我很想你。"
        assertEquals(text, TtsMachineTextFilter.filterForSpeech(text))
    }
}
