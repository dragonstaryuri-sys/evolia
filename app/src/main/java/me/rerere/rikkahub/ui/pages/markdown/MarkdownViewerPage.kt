package me.rerere.rikkahub.ui.pages.markdown

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import me.rerere.rikkahub.common.ui.components.InlineSpinner
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.richtext.MarkdownDocumentViewer
import me.rerere.rikkahub.utils.saveToDownloads
import java.io.InputStreamReader

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarkdownViewerPage(title: String, content: String, uri: String?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var markdownContent by remember { mutableStateOf(content) }
    var isLoading by remember { mutableStateOf(uri != null && content.isEmpty()) }

    LaunchedEffect(uri) {
        if (uri != null && markdownContent.isEmpty()) {
            isLoading = true
            try {
                context.contentResolver.openInputStream(uri.toUri())?.use { inputStream ->
                    markdownContent = InputStreamReader(inputStream).readText()
                }
            } catch (e: Exception) {
                markdownContent = "Error loading file: ${e.message}"
            } finally {
                isLoading = false
            }
        }
    }

    if (isLoading) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            InlineSpinner()
        }
        return
    }

    // 接入共享阅读组件（目录 / 搜索 / 正文联动）
    MarkdownDocumentViewer(
        content = markdownContent,
        title = title,
        navigationIcon = { BackButton() },
        actions = {
            if (uri != null) {
                IconButton(onClick = {
                    scope.launch {
                        context.saveToDownloads(uri.toUri(), title)
                    }
                }) {
                    Icon(Icons.Rounded.Download, contentDescription = "Save to Downloads")
                }
            }
        },
    )
}
