package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.ui.theme.LocalDarkMode

/**
 * 聊天页背景：渲染传入的会话归属助手的背景图
 * （2026-11 取消全局当前助手：由调用方显式传入助手，不再从全局指针解析）。
 */
@Composable
fun AssistantBackground(assistant: Assistant?) {
    if (assistant?.background != null) {
        val scrimAlpha = assistant.backgroundDim.coerceIn(0f, 0.85f)
        val scrimColor = if (LocalDarkMode.current) {
            Color.Black.copy(alpha = scrimAlpha)
        } else {
            Color.White.copy(alpha = scrimAlpha)
        }
        Box {
            AsyncImage(
                model = assistant.background,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimColor)
            )
        }
    }
}
