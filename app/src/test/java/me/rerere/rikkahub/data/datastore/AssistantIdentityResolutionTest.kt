package me.rerere.rikkahub.data.datastore

import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.model.Conversation
import me.rerere.rikkahub.ui.pages.chat.resolveChatTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

/**
 * 多智能体身份架构（2026-11 取消全局当前助手）纯函数单测：
 * - [electMainAssistant]：主智能体选举（isMain 有且仅有一个，不依赖任何全局指针）
 * - [Settings.getAssistantByIdOrMain]：会话身份缺失兜底链（byId → main）
 * - [Settings.getEffectiveChatModel]：助手专属模型优先，回退全局模型
 * - [resolveChatTarget]：聊天页目标会话与身份解析
 */
class AssistantIdentityResolutionTest {

    // ========================= electMainAssistant =========================

    @Test
    fun `electMain keeps list unchanged when exactly one main`() {
        val mainId = Uuid.random()
        val otherId = Uuid.random()
        val assistants = listOf(
            Assistant(id = mainId, name = "main", isMain = true),
            Assistant(id = otherId, name = "other"),
        )
        assertEquals(assistants, electMainAssistant(assistants))
    }

    @Test
    fun `electMain promotes first assistant when no main`() {
        val a = Assistant(id = Uuid.random(), name = "a")
        val b = Assistant(id = Uuid.random(), name = "b")
        val elected = electMainAssistant(listOf(a, b))
        assertTrue(elected[0].isMain)
        assertFalse(elected[1].isMain)
    }

    @Test
    fun `electMain keeps first main in list order when multiple mains`() {
        val firstMainId = Uuid.random()
        val secondMainId = Uuid.random()
        val assistants = listOf(
            Assistant(id = Uuid.random(), name = "plain"),
            Assistant(id = secondMainId, name = "second-main", isMain = true),
            Assistant(id = firstMainId, name = "first-main", isMain = true),
        )
        val elected = electMainAssistant(assistants)
        // 保留列表顺序中第一个 isMain，其余全部清除
        assertTrue(elected[1].isMain)
        assertFalse(elected[0].isMain)
        assertFalse(elected[2].isMain)
        assertEquals(secondMainId, elected.first { it.isMain }.id)
    }

    @Test
    fun `electMain handles empty list`() {
        assertTrue(electMainAssistant(emptyList()).isEmpty())
    }

    @Test
    fun `electMain single assistant without main becomes main`() {
        val a = Assistant(id = Uuid.random(), name = "a")
        val elected = electMainAssistant(listOf(a))
        assertTrue(elected[0].isMain)
    }

    // ===================== getAssistantByIdOrMain =====================

    @Test
    fun `byIdOrMain returns assistant by id`() {
        val id = Uuid.random()
        val target = Assistant(id = id, name = "target")
        val settings = Settings(assistants = listOf(target))
        assertEquals("target", settings.getAssistantByIdOrMain(id)?.name)
    }

    @Test
    fun `byIdOrMain falls back to main assistant when id missing`() {
        val main = Assistant(id = Uuid.random(), name = "main", isMain = true)
        val settings = Settings(assistants = listOf(main))
        val missingId = Uuid.random()
        assertEquals("main", settings.getAssistantByIdOrMain(missingId)?.name)
    }

    @Test
    fun `byIdOrMain returns null when id missing and no main`() {
        val plain = Assistant(id = Uuid.random(), name = "plain")
        val settings = Settings(assistants = listOf(plain))
        assertNull(settings.getAssistantByIdOrMain(Uuid.random()))
    }

    @Test
    fun `byIdOrMain prefers byId over main`() {
        val main = Assistant(id = Uuid.random(), name = "main", isMain = true)
        val other = Assistant(id = Uuid.random(), name = "other")
        val settings = Settings(assistants = listOf(main, other))
        assertEquals("other", settings.getAssistantByIdOrMain(other.id)?.name)
    }

    // ===================== getEffectiveChatModel =====================

    @Test
    fun `effectiveChatModel prefers assistant model`() {
        val assistantModelId = Uuid.random()
        val globalModelId = Uuid.random()
        val assistant = Assistant(id = Uuid.random(), chatModelId = assistantModelId)
        val settings = Settings(
            chatModelId = globalModelId,
            providers = listOf(
                providerWithModel(globalModelId),
                providerWithModel(assistantModelId),
            ),
        )
        assertEquals(assistantModelId, settings.getEffectiveChatModel(assistant)?.id)
    }

    @Test
    fun `effectiveChatModel falls back to global model`() {
        val globalModelId = Uuid.random()
        val assistant = Assistant(id = Uuid.random(), chatModelId = null)
        val settings = Settings(
            chatModelId = globalModelId,
            providers = listOf(providerWithModel(globalModelId)),
        )
        assertEquals(globalModelId, settings.getEffectiveChatModel(assistant)?.id)
    }

    @Test
    fun `effectiveChatModel returns null when neither configured`() {
        val settings = Settings()
        assertNull(settings.getEffectiveChatModel(Assistant(id = Uuid.random())))
    }

    // ========================= resolveChatTarget =========================

    private val anchorId = Uuid.random()
    private val routeAssistantId = Uuid.random()
    private val mainAssistantId = Uuid.random()

    @Test
    fun `resolveTarget uses anchor conversation identity when hit`() {
        val anchor = Conversation.ofId(id = anchorId, assistantId = routeAssistantId)
        val resolution = resolveChatTarget(
            anchorId = anchorId,
            routeAssistantId = null,
            mainAssistantId = mainAssistantId,
            anchorConversation = anchor,
            fallbackConversation = null,
        )
        assertEquals(anchorId, resolution.conversationId)
        assertEquals(routeAssistantId, resolution.assistantId)
        assertFalse(resolution.isNewConversation)
    }

    @Test
    fun `resolveTarget falls back to latest conversation when anchor missing`() {
        val fallbackId = Uuid.random()
        val fallbackAssistantId = Uuid.random()
        val fallback = Conversation.ofId(id = fallbackId, assistantId = fallbackAssistantId)
        val resolution = resolveChatTarget(
            anchorId = anchorId,
            routeAssistantId = routeAssistantId,
            mainAssistantId = mainAssistantId,
            anchorConversation = null,
            fallbackConversation = fallback,
        )
        assertEquals(fallbackId, resolution.conversationId)
        assertEquals(fallbackAssistantId, resolution.assistantId)
        assertFalse(resolution.isNewConversation)
    }

    @Test
    fun `resolveTarget creates new conversation bound to route assistant`() {
        val resolution = resolveChatTarget(
            anchorId = anchorId,
            routeAssistantId = routeAssistantId,
            mainAssistantId = mainAssistantId,
            anchorConversation = null,
            fallbackConversation = null,
        )
        assertEquals(anchorId, resolution.conversationId)
        assertEquals(routeAssistantId, resolution.assistantId)
        assertTrue(resolution.isNewConversation)
    }

    @Test
    fun `resolveTarget defaults new conversation to main assistant without route param`() {
        val resolution = resolveChatTarget(
            anchorId = anchorId,
            routeAssistantId = null,
            mainAssistantId = mainAssistantId,
            anchorConversation = null,
            fallbackConversation = null,
        )
        assertEquals(anchorId, resolution.conversationId)
        assertEquals(mainAssistantId, resolution.assistantId)
        assertTrue(resolution.isNewConversation)
    }

    // ========================= fixtures =========================

    /** 构造一个挂载指定模型 id 的最小 Provider（模型 id 必须在 providers 中可见才算"已配置"） */
    private fun providerWithModel(modelId: Uuid) = me.rerere.ai.provider.ProviderSetting.OpenAI(
        id = Uuid.random(),
        name = "p",
        apiKey = "",
        baseUrl = "",
        models = listOf(me.rerere.ai.provider.Model(id = modelId, modelId = "m")),
    )
}
