package me.rerere.rikkahub.ui.hooks

import me.rerere.rikkahub.common.JsonInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QuotedMessage.messageId 扩展的序列化兼容性固化：
 * - 旧版本保存的引用数据（无 messageId 字段）必须能正常反序列化（messageId 回退 null）；
 * - 新数据序列化/反序列化往返不丢失 messageId，为未来「点击引用定位原消息」保留扩展能力；
 * - ChatInputStateSaver 的旧格式（quotedMessage 单值 / quotedMessages 列表）恢复路径不受影响。
 */
class QuotedMessageSerializationTest {

    @Test
    fun `旧格式引用数据(无 messageId 字段)反序列化回退 null`() {
        val legacyJson = """
            {"senderName":"User","content":"你好","isUser":true,"displayContent":null}
        """.trimIndent()

        val quote = JsonInstant.decodeFromString<QuotedMessage>(legacyJson)

        assertEquals("User", quote.senderName)
        assertEquals("你好", quote.content)
        assertTrue(quote.isUser)
        assertNull(quote.displayContent)
        assertNull(quote.messageId)
    }

    @Test
    fun `新格式带 messageId 往返序列化不丢失`() {
        val quote = QuotedMessage(
            senderName = "Assistant",
            content = "这是历史回复",
            isUser = false,
            displayContent = "这是历史回复",
            messageId = "0198b3a2-7c1d-7000-8000-000000000000"
        )

        val json = JsonInstant.encodeToString(QuotedMessage.serializer(), quote)
        val restored = JsonInstant.decodeFromString(QuotedMessage.serializer(), json)

        assertEquals(quote, restored)
        assertEquals("0198b3a2-7c1d-7000-8000-000000000000", restored.messageId)
    }

    @Test
    fun `ChatInputStateSaver 兼容旧格式 quotedMessages 列表恢复`() {
        val legacySaverJson = """
            {"textContent":"回复内容",
             "messageContent":null,
             "editingMessage":null,
             "quotedMessages":[{"senderName":"User","content":"被引用消息","isUser":true,"displayContent":"被引用消息"}]}
        """.trimIndent()

        val state = ChatInputStateSaver.restore(legacySaverJson)

        assertTrue(state != null)
        assertEquals("回复内容", state!!.textContent.text.toString())
        assertEquals(1, state.quotedMessages.size)
        assertEquals("被引用消息", state.quotedMessages[0].content)
        assertNull(state.quotedMessages[0].messageId)
    }

    @Test
    fun `ChatInputStateSaver 恢复带 messageId 的新格式引用数据`() {
        // 模拟新版本保存的 Saver JSON：quotedMessages 列表项携带 messageId
        val saverJson = """
            {"textContent":"测试正文",
             "messageContent":null,
             "editingMessage":null,
             "quotedMessages":[{"senderName":"User","content":"原始消息","isUser":true,"displayContent":null,
                                "messageId":"0198b3a2-7c1d-7000-8000-000000000001"}]}
        """.trimIndent()

        val restored = ChatInputStateSaver.restore(saverJson)!!

        assertEquals("测试正文", restored.textContent.text.toString())
        assertEquals(1, restored.quotedMessages.size)
        assertEquals(
            "0198b3a2-7c1d-7000-8000-000000000001",
            restored.quotedMessages[0].messageId
        )
    }

    @Test
    fun `addQuotedMessage 去重逻辑不受 messageId 影响`() {
        // 同 senderName+content 重复引用必须被忽略（与旧行为一致），
        // 即使新引用携带 messageId 而旧引用没有
        val state = ChatInputState()
        state.addQuotedMessage(
            QuotedMessage(senderName = "User", content = "同一条", isUser = true)
        )
        state.addQuotedMessage(
            QuotedMessage(
                senderName = "User",
                content = "同一条",
                isUser = true,
                messageId = "0198b3a2-7c1d-7000-8000-000000000002"
            )
        )

        assertEquals(1, state.quotedMessages.size)
        // 首次添加的引用保持不变（不带 messageId）
        assertNull(state.quotedMessages[0].messageId)
    }

    @Test
    fun `getSendContents 将引用转换为 Quote part 且不影响正文`() {
        val state = ChatInputState().apply {
            setMessageText("新消息正文")
            addQuotedMessage(
                QuotedMessage(
                    senderName = "User",
                    content = "引用内容",
                    isUser = true,
                    messageId = "0198b3a2-7c1d-7000-8000-000000000003"
                )
            )
        }

        val contents = state.getSendContents()

        assertEquals(2, contents.size)
        // Quote part 位于正文之前
        assertTrue(contents[0] is me.rerere.ai.ui.UIMessagePart.Quote)
        assertTrue(contents[1] is me.rerere.ai.ui.UIMessagePart.Text)
        assertEquals("新消息正文", (contents[1] as me.rerere.ai.ui.UIMessagePart.Text).text)
    }
}
