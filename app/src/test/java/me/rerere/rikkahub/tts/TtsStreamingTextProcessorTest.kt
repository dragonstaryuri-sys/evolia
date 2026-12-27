package me.rerere.rikkahub.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 流式安全分句测试（对应优化方案测试用例 9.4 / 9.10 / 9.11 / 9.17 / 9.18 及
 * 五.5 英文句点判断规则）。
 */
class TtsStreamingTextProcessorTest {

    // ------------------------------------------------------------------
    // 9.4 URL 流式拆分：三轮更新，前两轮不提前提交，不重复朗读
    // ------------------------------------------------------------------

    @Test
    fun `URL 流式三轮不提前提交且不重复`() {
        val processor = TtsStreamingTextProcessor()

        assertTrue(processor.process("请访问 https://exam").isEmpty())
        assertTrue(processor.process("请访问 https://example.com/docs").isEmpty())

        val third = processor.process("请访问 https://example.com/docs 查看说明。")
        assertEquals(1, third.size)
        assertEquals("请访问 https://example.com/docs 查看说明。", third[0])
        assertEquals("请访问 https://example.com/docs 查看说明。".length, processor.committedIndex)
    }

    @Test
    fun `URL 查询串中的问号不触发分句`() {
        val processor = TtsStreamingTextProcessor()
        val out = processor.process("详情见 https://example.com/docs?page=1。")
        assertEquals(listOf("详情见 https://example.com/docs?page=1。"), out)
    }

    @Test
    fun `URL 结束后直接跟中文句号可正确分句`() {
        val processor = TtsStreamingTextProcessor()
        val out = processor.process("请访问 example.com。下一句。")
        assertEquals(2, out.size)
        assertEquals("请访问 example.com。", out[0])
        assertEquals("下一句。", out[1])
    }

    // ------------------------------------------------------------------
    // 文件名 / 版本号 / 日期：内部句点不触发分句（9.6 / 9.7 / 9.10 / 9.11）
    // ------------------------------------------------------------------

    @Test
    fun `文件名内部句点不触发分句`() {
        val processor = TtsStreamingTextProcessor()
        val out = processor.process("请检查 config.json 中的 api_key 字段。")
        assertEquals(listOf("请检查 config.json 中的 api_key 字段。"), out)
    }

    @Test
    fun `代码文件名保留且不触发分句`() {
        val processor = TtsStreamingTextProcessor()
        val out = processor.process("问题可能出现在 TTS.kt 的 startAutoRead 方法中。")
        assertEquals(listOf("问题可能出现在 TTS.kt 的 startAutoRead 方法中。"), out)
    }

    @Test
    fun `版本号流式增长不提前提交`() {
        val processor = TtsStreamingTextProcessor()
        assertTrue(processor.process("当前版本是 v1").isEmpty())
        assertTrue(processor.process("当前版本是 v1.2").isEmpty())
        assertTrue(processor.process("当前版本是 v1.2").isEmpty()) // 重复更新不重复提交
        val final = processor.process("当前版本是 v1.2.3，请继续测试。")
        assertEquals(listOf("当前版本是 v1.2.3，请继续测试。"), final)
    }

    @Test
    fun `日期内部句点不触发分句`() {
        val processor = TtsStreamingTextProcessor()
        val out = processor.process("发布日期是 2026.12.25，请确认。")
        assertEquals(listOf("发布日期是 2026.12.25，请确认。"), out)
    }

    // ------------------------------------------------------------------
    // 普通中英文分句（9.1 / 9.2）
    // ------------------------------------------------------------------

    @Test
    fun `普通中文正常分句`() {
        val processor = TtsStreamingTextProcessor()
        // ？是终止符（与既有自动朗读行为一致），单轮更新内逐句提交
        assertEquals(
            listOf("你好呀，今天过得怎么样？", "我很想你。"),
            processor.process("你好呀，今天过得怎么样？我很想你。")
        )
    }

    @Test
    fun `普通英文按句点问号分句`() {
        val processor = TtsStreamingTextProcessor()
        assertEquals(
            listOf("Hello.", "How are you?"),
            processor.process("Hello. How are you?")
        )
    }

    @Test
    fun `英文句点位于流式末尾时暂缓提交`() {
        val processor = TtsStreamingTextProcessor()
        assertTrue(processor.process("I am fine").isEmpty())
        // 句点在本轮末尾且生成未结束：下一轮可能是 v1.2 / Hello.js，暂缓
        assertTrue(processor.process("I am fine.").isEmpty())
        // 生成结束后（generationDone）允许最终判断
        assertEquals(listOf("I am fine."), processor.process("I am fine.", generationDone = true))
    }

    @Test
    fun `文件名句点保护后的句子终止符正常提交`() {
        val processor = TtsStreamingTextProcessor()
        // Node.js 的句点在文件名区间内被保护；句子终止符（js 后的句点+空格）正常分句
        assertEquals(
            listOf("I use Node.js."),
            processor.process("I use Node.js. It is great.")
        )
    }

    // ------------------------------------------------------------------
    // Flush / 重复更新 / 消息切换 / 重新生成
    // ------------------------------------------------------------------

    @Test
    fun `flush 提交剩余文本并推进游标`() {
        val processor = TtsStreamingTextProcessor()
        assertTrue(processor.process("请访问 https://example.com/docs").isEmpty())
        val remaining = processor.flush("请访问 https://example.com/docs")
        assertEquals("请访问 https://example.com/docs", remaining)
        // flush 后再次 flush 为空，不重复朗读
        assertEquals("", processor.flush("请访问 https://example.com/docs"))
    }

    @Test
    fun `同一消息重复 Flow 更新不重复提交`() {
        val processor = TtsStreamingTextProcessor()
        val text = "你好。今天天气不错。"
        val first = processor.process(text)
        assertEquals(2, first.size)
        val second = processor.process(text)
        assertTrue(second.isEmpty())
        val third = processor.process(text, generationDone = true)
        assertTrue(third.isEmpty())
    }

    @Test
    fun `不同消息使用独立实例实现状态隔离`() {
        val p1 = TtsStreamingTextProcessor()
        val p2 = TtsStreamingTextProcessor()
        val out1 = p1.process("消息一的句子。")
        val out2 = p2.process("消息二的另一句话。")
        assertEquals(listOf("消息一的句子。"), out1)
        assertEquals(listOf("消息二的另一句话。"), out2)
        assertEquals(7, p1.committedIndex)
        assertEquals(9, p2.committedIndex)
    }

    @Test
    fun `历史消息可通过 reset 直接跳过`() {
        val processor = TtsStreamingTextProcessor()
        val text = "这是历史消息的最后一句话。"
        processor.reset(text.length)
        assertTrue(processor.process(text).isEmpty())
        assertEquals("", processor.flush(text))
    }

    @Test
    fun `同 ID 文本缩短视为重新生成并从头重读`() {
        val processor = TtsStreamingTextProcessor()
        processor.process("旧的完整回答。内容较长一些。")
        assertEquals(listOf("新的回答。"), processor.process("新的回答。"))
    }

    @Test
    fun `多句混合内容逐句提交`() {
        val processor = TtsStreamingTextProcessor()
        val out = processor.process("第一句。Hello. 第三句？")
        assertEquals(listOf("第一句。", "Hello.", "第三句？"), out)
    }
}
