package me.rerere.rikkahub.ui.pages.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.core.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import kotlin.uuid.Uuid

/**
 * Home 页 / 助手搜索页的轻量 VM。
 *
 * 2026-11 取消全局当前助手：会话列表不再按全局 assistantId 键控
 * （原 conversations 分页流无消费方，已删除）；进入指定智能体会话
 * 经路由 assistantId 参数显式传递，本 VM 仅提供首页展示数据。
 */
class ChatListVM(
    private val settingsStore: SettingsStore,
    private val conversationRepo: ConversationRepository,
    private val chatService: ChatService
) : ViewModel() {
    val settings: StateFlow<Settings> = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Lazily, Settings.dummy())

    val conversationJobs = chatService.getConversationJobs()
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyMap())

    val recentlyRestoredIds = chatService.recentlyRestoredIds

    /**
     * 每个助手的最后一条消息内容
     * 优化点：直接使用 repository 提供的轻量级 Flow，避免了昂贵的 Full Conversation 加载
     */
    val assistantsLastMessages: StateFlow<Map<Uuid, String>> = conversationRepo.getAssistantsLastMessagesFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /**
     * 每个 Agent 的未读消息数量（AssistantId -> 未读节点数）。
     * Room InvalidationTracker 驱动的数据库 Flow，未读表变化后自动更新角标，无轮询。
     * Home 页 Agent 头像右上角未读角标数据源。
     */
    val assistantUnreadCounts: StateFlow<Map<Uuid, Int>> = conversationRepo.observeAssistantUnreadCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    fun updatePinnedStatus(conversation: me.rerere.rikkahub.core.data.model.Conversation) {
        viewModelScope.launch {
            conversationRepo.togglePinStatus(conversation.id)
        }
    }
}
