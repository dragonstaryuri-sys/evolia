package me.rerere.tts.controller

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TextChunker Token-aware 分块测试：
 * - 保护 Token（URL/文件名/路径/UUID/版本号）内部标点不再触发切分；
 * - 正常中英文句子仍按标点切分；
 * - maxChunkLength 合并逻辑保持不变。
 */
class TextChunkerTest {

    @Test
    fun `文件名不会被英文句点拆碎`() {
        val chunks = TextChunker(maxChunkLength = 5).split("请检查 config.json 中的 api_key 字段。")
        assertEquals(1, chunks.size)
        assertTrue(chunks[0].text.contains("config.json"))
    }

    @Test
    fun `URL 含查询参数不会被拆碎`() {
        val chunks = TextChunker(maxChunkLength = 5).split("访问 https://example.com/docs?page=1 好的。")
        val joined = chunks.joinToString("") { it.text }
        assertTrue(joined.contains("https://example.com/docs?page=1"))
        // ? 不应产生独立分段
        assertTrue(chunks.none { it.text.trim() == "page=1" })
    }

    @Test
    fun `UUID 与版本号不被拆碎`() {
        val chunks = TextChunker(maxChunkLength = 5)
            .split("ID 是 550e8400-e29b-41d4-a716-446655440000，版本 v1.2.3。")
        val joined = chunks.joinToString("") { it.text }
        assertTrue(joined.contains("550e8400-e29b-41d4-a716-446655440000"))
        assertTrue(joined.contains("v1.2.3"))
    }

    @Test
    fun `正常中文按标点分段`() {
        val chunks = TextChunker(maxChunkLength = 5).split("你好呀，今天过得怎么样？")
        val texts = chunks.map { it.text.trim() }
        assertEquals(listOf("你好呀，", "今天过得怎么样？"), texts)
    }

    @Test
    fun `正常英文按句点分段`() {
        val chunks = TextChunker(maxChunkLength = 3).split("Hello. How are you?")
        val texts = chunks.map { it.text.trim() }
        assertEquals(listOf("Hello.", "How are you?"), texts)
    }

    @Test
    fun `maxChunkLength 合并逻辑保持不变`() {
        val sentence = "这是一段用于测试的正常中文句子，"
        val text = sentence.repeat(10)
        val chunks = TextChunker(maxChunkLength = 150).split(text)
        assertTrue(chunks.size > 1)
        for (chunk in chunks) {
            assertTrue("chunk 超长: ${chunk.text.length}", chunk.text.length <= 150 + sentence.length)
        }
        val joined = chunks.joinToString("") { it.text }
        assertEquals(text, joined)
    }

    @Test
    fun `段落与换行切分保持不变`() {
        val chunks = TextChunker(maxChunkLength = 150).split("第一段第一行\n第一段第二行\n\n第二段")
        assertTrue(chunks.size >= 2)
        val joined = chunks.joinToString("\n\n") { it.text }
        assertTrue(joined.contains("第二段"))
    }

    @Test
    fun `空白文本返回空列表`() {
        assertTrue(TextChunker().split("   ").isEmpty())
        assertTrue(TextChunker().split("").isEmpty())
    }

    @Test
    fun `chunk 索引连续`() {
        val chunks = TextChunker(maxChunkLength = 10).split("句子一。句子二。句子三。句子四。句子五。句子六。")
        assertEquals(chunks.indices.toList(), chunks.map { it.index })
    }
}
