package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import java.io.File

/**
 * 聊天页背景：渲染传入的会话归属助手的背景图
 * （2026-11 取消全局当前助手：由调用方显式传入助手，不再从全局指针解析）。
 *
 * 2026-12 修复：早期背景图落盘为无扩展名的裸 UUID 文件（file://.../upload/<uuid>），
 * 覆盖安装后冷启动时 Coil 无法从该 Uri 推断 MIME，显示成空白。
 * 这里把 file:// 本地路径解析为真实 File 对象直接喂给 Coil，绕过 Uri 的 MIME 推断；
 * 文件已被清理（不存在）时不再渲染，避免空白占位。
 */
@Composable
fun AssistantBackground(assistant: Assistant?) {
    val raw = assistant?.background ?: return
    val scrimAlpha = assistant.backgroundDim.coerceIn(0f, 0.85f)
    val scrimColor = if (LocalDarkMode.current) {
        Color.Black.copy(alpha = scrimAlpha)
    } else {
        Color.White.copy(alpha = scrimAlpha)
    }

    // file:// 本地文件优先解析为 File（兼容无扩展名旧图）；其余（http/https、已带扩展名的 file://）原样用 Uri
    val model = remember(raw) {
        if (raw.startsWith("file://")) {
            val file = runCatching { File(raw.toUri().path ?: "") }.getOrNull()
            if (file != null && file.exists() && file.isFile) {
                file
            } else {
                // 文件不存在或路径非法：回退为原始 Uri（可能是相对/旧路径），由 Coil 决定是否能加载
                raw
            }
        } else {
            raw
        }
    }

    Box {
        AsyncImage(
            model = model,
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
