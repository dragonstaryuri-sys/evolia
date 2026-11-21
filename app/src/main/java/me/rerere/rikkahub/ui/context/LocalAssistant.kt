package me.rerere.rikkahub.ui.context

import androidx.compose.runtime.staticCompositionLocalOf
import me.rerere.rikkahub.core.data.model.Assistant

/**
 * 当前渲染上下文的会话归属助手（2026-11 取消全局当前助手）。
 *
 * 由聊天渲染入口（ChatPage / TemporaryChatPage / CallScreen / 导出页等）显式提供，
 * 消息气泡、操作按钮、代码块等组件用它解析助手级 UI 覆盖配置
 * （settings.getEffectiveDisplaySetting(assistant)），不再回读任何全局当前助手。
 * null = 当前上下文无助手身份（如纯全局设置预览），按纯全局 DisplaySetting 解析。
 */
val LocalAssistant = staticCompositionLocalOf<Assistant?> { null }
