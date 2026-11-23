package me.rerere.rikkahub.data.ai

import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * materializeQuoteParts（历史轮次 Quote Part 物化）的格式固化：
 * Quote Part 不是标准 API 内容类型，历史上下文构建时物化为
 * 「引用{发送者}在{时间}说的内容：」提示词文本，与当轮锚点消息（buildLastUserMessageParts）文案一致，
 * 保证 AI 在后续轮次仍能看到历史引用内容。
 */
class BuildQuotedMessageContentTest {

    private fun quote(
        senderName: String = "楼西",
        content: String = "引用内容",
        timestampText: String? = "2026/9/26 12:12",
        messageId: String? = "msg-001"
    ) = UIMessagePart.Quote(
        senderName = senderName,
        content = content,
        isUser = false,
        timestampText = timestampText,
        messageId = messageId
    )

    @Test
    fun `无引用时原样返回不做拷贝`() {
        val parts = listOf(UIMessagePart.Text("普通消息"))

        val result = materializeQuoteParts(parts)

        // 同一实例：无 Quote 时零拷贝短路
        assertEquals(parts, result)
    }

    @Test
    fun `单条引用与正文合并为新格式`() {
        val result = materializeQuoteParts(
            listOf(
                quote(senderName = "楼西", content = "北京今天多少度？", timestampText = "2026/9/26 12:12"),
                UIMessagePart.Text("那明天呢")
            )
        )

        assertEquals(1, result.size)
        assertEquals(
            "引用楼西在2026/9/26 12:12说的内容：\n> 北京今天多少度？\n用户本轮问题：那明天呢",
            (result[0] as UIMessagePart.Text).text
        )
    }

    @Test
    fun `多条引用依次展开后与正文合并`() {
        val result = materializeQuoteParts(
            listOf(
                quote(senderName = "楼西", content = "第一条", timestampText = "2026/9/26 12:12"),
                quote(senderName = "小明", content = "第二条", timestampText = "2026/9/25 20:01"),
                UIMessagePart.Text("帮我对比")
            )
        )

        assertEquals(1, result.size)
        assertEquals(
            "引用楼西在2026/9/26 12:12说的内容：\n> 第一条\n" +
                "引用小明在2026/9/25 20:01说的内容：\n> 第二条\n" +
                "用户本轮问题：帮我对比",
            (result[0] as UIMessagePart.Text).text
        )
    }

    @Test
    fun `旧数据无时间戳时退化为不带时间的格式`() {
        val result = materializeQuoteParts(
            listOf(
                quote(timestampText = null),
                UIMessagePart.Text("正文")
            )
        )

        assertEquals(
            "引用楼西说的内容：\n> 引用内容\n用户本轮问题：正文",
            (result[0] as UIMessagePart.Text).text
        )
    }

    @Test
    fun `引用内容多行时逐行加引用前缀`() {
        val result = materializeQuoteParts(
            listOf(
                quote(content = "第一行\n第二行"),
                UIMessagePart.Text("正文")
            )
        )

        assertEquals(
            "引用楼西在2026/9/26 12:12说的内容：\n> 第一行\n> 第二行\n用户本轮问题：正文",
            (result[0] as UIMessagePart.Text).text
        )
    }

    @Test
    fun `引用后无正文时引用头部单独成文本且其余part保留`() {
        // 语音消息场景：[Quote, Audio] → [Text(引用头部), Audio]
        val audio = UIMessagePart.Audio(url = "file:///voice/a.m4a")
        val result = materializeQuoteParts(
            listOf(quote(), audio)
        )

        assertEquals(2, result.size)
        assertEquals(
            "引用楼西在2026/9/26 12:12说的内容：\n> 引用内容",
            (result[0] as UIMessagePart.Text).text
        )
        assertEquals(audio, result[1])
    }

    @Test
    fun `非引用part原样保留`() {
        val image = UIMessagePart.Image(url = "file:///img/a.png")
        val result = materializeQuoteParts(
            listOf(image, UIMessagePart.Text("看图"))
        )

        assertEquals(2, result.size)
        assertEquals(image, result[0])
        assertEquals("看图", (result[1] as UIMessagePart.Text).text)
    }
}
