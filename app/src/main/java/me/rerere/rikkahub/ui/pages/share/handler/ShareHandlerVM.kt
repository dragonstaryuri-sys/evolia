package me.rerere.rikkahub.ui.pages.share.handler

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore

/**
 * 分享处理页 VM：只提供分享内容与助手列表。
 * 2026-11 取消全局当前助手：选择目标助手后经路由 assistantId 参数
 * 显式传递新会话身份，不再写任何全局指针。
 */
class ShareHandlerVM(
    text: String,
    settingsStore: SettingsStore
) : ViewModel() {
    val shareText = checkNotNull(text)
    val settings = settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, Settings.dummy())
}
