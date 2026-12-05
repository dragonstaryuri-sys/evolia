package me.rerere.rikkahub.ui.components.message

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Description
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.highlight.HighlightText
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import me.rerere.rikkahub.common.ui.components.InlineSpinner
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.core.data.repository.MemoryRepository
import me.rerere.rikkahub.ui.components.richtext.HighlightCodeBlock
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.ui.Favicon
import me.rerere.rikkahub.ui.components.ui.FaviconRow
import me.rerere.rikkahub.ui.components.ui.FormItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.common.JsonInstantPretty
import me.rerere.rikkahub.common.jsonPrimitiveOrNull
import me.rerere.rikkahub.utils.saveToDownloads
import org.koin.compose.koinInject

@Composable
fun ToolCallItem(
    toolName: String,
    arguments: JsonElement,
    content: JsonElement?,
    loading: Boolean = false,
) {
    var showResult by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier.animateContentSize(),
        onClick = {
            showResult = true
        },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .padding(vertical = 8.dp, horizontal = 12.dp)
                .height(IntrinsicSize.Min)
        ) {
            if (loading) {
                InlineSpinner(size = 20.dp, strokeWidth = 4.dp)
            } else {
                Icon(
                    imageVector = when (toolName) {
                        "create_memory", "edit_memory" -> Icons.Rounded.Bookmark
                        "delete_memory" -> Icons.Rounded.BookmarkRemove
                        "search_web" -> Icons.Rounded.Public
                        "scrape_web" -> Icons.Rounded.Public
                        "eval_python", "pip_install", "write_sandbox_file", "read_sandbox_file",
                        "list_sandbox_files", "delete_sandbox_file", "sandbox_command", "import_attachment" -> Icons.Rounded.Terminal
                        else -> Icons.Rounded.Build
                    },
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = LocalContentColor.current.copy(alpha = 0.7f)
                )
            }
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = when (toolName) {
                        "create_memory" -> stringResource(R.string.chat_message_tool_create_memory)
                        "edit_memory" -> stringResource(R.string.chat_message_tool_edit_memory)
                        "delete_memory" -> stringResource(R.string.chat_message_tool_delete_memory)
                        "search_web" -> stringResource(
                            R.string.chat_message_tool_search_web,
                            (arguments as? JsonObject)?.get("query")?.jsonPrimitiveOrNull?.contentOrNull
                                ?: ""
                        )
                        "scrape_web" -> stringResource(R.string.chat_message_tool_scrape_web)
                        "eval_python" -> stringResource(R.string.chat_message_tool_python_eval)
                        "pip_install" -> stringResource(R.string.chat_message_tool_python_pip)
                        "write_sandbox_file" -> stringResource(
                            R.string.chat_message_tool_python_write_file,
                            (arguments as? JsonObject)?.get("path")?.jsonPrimitiveOrNull?.contentOrNull ?: ""
                        )
                        "read_sandbox_file" -> stringResource(
                            R.string.chat_message_tool_python_read_file,
                            (arguments as? JsonObject)?.get("path")?.jsonPrimitiveOrNull?.contentOrNull ?: ""
                        )
                        "list_sandbox_files" -> stringResource(R.string.chat_message_tool_python_list_files)
                        "delete_sandbox_file" -> stringResource(
                            R.string.chat_message_tool_python_delete_file,
                            (arguments as? JsonObject)?.get("path")?.jsonPrimitiveOrNull?.contentOrNull ?: ""
                        )
                        "sandbox_command" -> stringResource(
                            R.string.chat_message_tool_sandbox_command,
                            (arguments as? JsonObject)?.get("command")?.jsonPrimitiveOrNull?.contentOrNull
                                ?.trim()?.split(Regex("\\s+"))?.firstOrNull() ?: ""
                        )
                        "import_attachment" -> stringResource(R.string.chat_message_tool_python_import)
                        else -> stringResource(
                            R.string.chat_message_tool_call_generic,
                            toolName
                        )
                    },
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.shimmer(isLoading = loading),
                )
                if (toolName == "create_memory" || toolName == "edit_memory") {
                    val memoryContent = (content as? JsonObject)?.get("content")?.jsonPrimitiveOrNull?.contentOrNull
                    if (memoryContent != null) {
                        Text(
                            text = memoryContent,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.shimmer(isLoading = loading),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (toolName == "search_web") {
                    val contentObj = content as? JsonObject
                    val answer = contentObj?.get("answer")?.jsonPrimitiveOrNull?.contentOrNull
                    if (answer != null) {
                        Text(
                            text = answer,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.shimmer(isLoading = loading),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    // 兼容逻辑：查找 items 或 results
                    val items = (contentObj?.get("items") ?: contentObj?.get("results"))?.jsonArray ?: emptyList()
                    if (items.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FaviconRow(
                                urls = items.mapNotNull {
                                    val itemObj = it as? JsonObject
                                    // 兼容逻辑：查找 url 或 link
                                    (itemObj?.get("url") ?: itemObj?.get("link"))?.jsonPrimitiveOrNull?.contentOrNull
                                },
                                size = 18.dp,
                            )
                            Text(
                                text = stringResource(R.string.chat_message_tool_search_results_count, items.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            )
                        }
                    }
                }
                if(toolName == "scrape_web") {
                    val url = (arguments as? JsonObject)?.get("url")?.jsonPrimitiveOrNull?.contentOrNull ?: ""
                    Text(
                        text = url,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    )
                }
                // Python tool output preview
                if (toolName == "eval_python" && content != null && !loading) {
                    val contentObj = content as? JsonObject
                    val result = contentObj?.get("result")?.jsonPrimitiveOrNull?.contentOrNull
                    val stdout = contentObj?.get("stdout")?.jsonPrimitiveOrNull?.contentOrNull
                    val error = contentObj?.get("error")?.jsonPrimitiveOrNull?.contentOrNull
                    val previewText = error ?: result ?: stdout
                    if (!previewText.isNullOrBlank()) {
                        Text(
                            text = previewText.take(100) + if (previewText.length > 100) "…" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (error != null) MaterialTheme.colorScheme.error
                                   else MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                // File operation result preview
                if (toolName in listOf("write_sandbox_file", "read_sandbox_file", "list_sandbox_files") && content != null && !loading) {
                    val contentObj = content as? JsonObject
                    val uri = contentObj?.get("uri")?.jsonPrimitiveOrNull?.contentOrNull
                    val files = contentObj?.get("files")?.jsonArray
                    val success = contentObj?.get("success")?.jsonPrimitiveOrNull?.contentOrNull
                    val previewText = when {
                        uri != null -> uri.substringAfterLast("/")
                        files != null -> "${files.size} files"
                        success != null -> if (success == "true") "✓" else "✗"
                        else -> null
                    }
                    if (previewText != null) {
                        Text(
                            text = previewText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                // generate_image result preview
                if (toolName == "generate_image" && content != null && !loading) {
                    val contentObj = content as? JsonObject
                    val error = contentObj?.get("error")?.jsonPrimitiveOrNull?.contentOrNull
                    val generatedImages = contentObj?.get("generated_images")?.jsonArray
                    val previewText = when {
                        error != null -> error
                        generatedImages != null && generatedImages.isNotEmpty() -> "已生成 ${generatedImages.size} 张图片"
                        else -> null
                    }
                    if (previewText != null) {
                        Text(
                            text = previewText.take(100) + if (previewText.length > 100) "…" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (error != null) MaterialTheme.colorScheme.error
                                   else MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
    if (showResult && content != null) {
        ToolCallPreviewSheet(
            toolName = toolName,
            arguments = arguments,
            content = content,
            onDismissRequest = {
                showResult = false
            }
        )
    }
}

@Composable
private fun ToolCallPreviewSheet(
    toolName: String,
    arguments: JsonElement,
    content: JsonElement,
    onDismissRequest: () -> Unit = {}
) {
    val navController = LocalNavController.current
    val memoryRepo: MemoryRepository = koinInject()
    val scope = rememberCoroutineScope()

    // Check if this is a memory creation/update operation
    val isMemoryOperation = toolName in listOf("create_memory", "edit_memory")
    val memoryId = (content as? JsonObject)?.get("id")?.jsonPrimitiveOrNull?.intOrNull
    // P0-2: 记忆删除必须二次确认（误触即删核心数据）
    var showDeleteMemoryConfirm by remember { mutableStateOf(false) }

    ModalBottomSheet(
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        onDismissRequest = {
            onDismissRequest()
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = AppShapes.BottomSheet,
        content = {
            Column(
                modifier = Modifier
                    .fillMaxHeight(0.8f)
                    .padding(16.dp)
                    .padding(16.dp),
                    //.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (toolName) {
                    "search_web" -> {
                        Text(
                            stringResource(
                                R.string.chat_message_tool_search_prefix,
                                (arguments as? JsonObject)?.get("query")?.jsonPrimitiveOrNull?.contentOrNull ?: ""
                            )
                        )
                        val contentObj = content as? JsonObject
                        // 兼容逻辑：items 或 results
                        val items = (contentObj?.get("items") ?: contentObj?.get("results"))?.jsonArray ?: emptyList()
                        val answer = contentObj?.get("answer")?.jsonPrimitive?.contentOrNull
                        if (items.isNotEmpty()) {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (answer != null) {
                                    item {
                                        Card(
                                            colors = CardDefaults.cardColors(
                                                containerColor = MaterialTheme.colorScheme.primaryContainer
                                            )
                                        ) {
                                            MarkdownBlock(
                                                content = answer,
                                                modifier = Modifier
                                                    .padding(16.dp)
                                                    .fillMaxWidth(),
                                                style = MaterialTheme.typography.bodySmall
                                            )
                                        }
                                    }
                                }

                                items(items.size, key = { index -> "search_item_$index" }) { index ->
                                    val it = items[index]
                                    val itemObj = it as? JsonObject ?: return@items
                                    // 兼容逻辑：url 或 link
                                    val url = (itemObj["url"] ?: itemObj["link"])?.jsonPrimitive?.content ?: return@items
                                    val title =
                                        itemObj["title"]?.jsonPrimitive?.content
                                            ?: return@items
                                    // 兼容逻辑：text, snippet 或 content
                                    val text = (itemObj["text"] ?: itemObj["snippet"] ?: itemObj["content"])?.jsonPrimitive?.content ?: ""

                                    Card(
                                        onClick = {
                                            navController.navigate(Screen.WebView(url = url))
                                        },
                                        colors = CardDefaults.cardColors(
                                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 8.dp, horizontal = 16.dp),
                                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Favicon(
                                                url = url,
                                                modifier = Modifier.size(24.dp)
                                            )
                                            Column {
                                                Text(
                                                    text = title,
                                                    maxLines = 1
                                                )
                                                Text(
                                                    text = text,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    style = MaterialTheme.typography.bodySmall
                                                )
                                                Text(
                                                    text = url,
                                                    maxLines = 1,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurface.copy(
                                                        alpha = 0.6f
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            HighlightText(
                                code = JsonInstantPretty.encodeToString(content),
                                language = "json",
                                fontSize = 12.sp
                            )
                        }
                    }

                    "scrape_web" -> {
                        val urls = (content as? JsonObject)?.get("urls")?.jsonArray ?: emptyList()
                        Text(
                            text = stringResource(
                                R.string.chat_message_tool_scrape_prefix,
                                urls.joinToString(", ") { (it as? JsonObject)?.get("url")?.jsonPrimitiveOrNull?.contentOrNull ?: "" }),
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            items(urls.size, key = { index -> "scrape_url_$index" }) { index ->
                                val url = urls[index]
                                val urlObject = url as? JsonObject
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = urlObject?.get("url")?.jsonPrimitive?.content ?: "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Card {
                                        MarkdownBlock(
                                            content = urlObject?.get("content")?.jsonPrimitive?.content ?: "",
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(
                                                    8.dp
                                                )
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Python tools - show code with syntax highlighting and formatted output
                    "eval_python" -> {
                        val code = (arguments as? JsonObject)?.get("code")?.jsonPrimitiveOrNull?.contentOrNull ?: ""
                        val contentObj = content as? JsonObject
                        val result = contentObj?.get("result")?.jsonPrimitiveOrNull?.contentOrNull
                        val stdout = contentObj?.get("stdout")?.jsonPrimitiveOrNull?.contentOrNull
                        val stderr = contentObj?.get("stderr")?.jsonPrimitiveOrNull?.contentOrNull
                        val error = contentObj?.get("error")?.jsonPrimitiveOrNull?.contentOrNull

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // Code section
                            Text(
                                text = stringResource(R.string.chat_message_tool_python_code),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                HighlightText(
                                    code = code,
                                    language = "python",
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }

                            // Output section
                            Text(
                                text = stringResource(R.string.chat_message_tool_python_output),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = if (error != null)
                                        MaterialTheme.colorScheme.errorContainer
                                    else MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (error != null) {
                                        Text(
                                            text = error,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    } else {
                                        if (!stdout.isNullOrBlank()) {
                                            Text(
                                                text = stdout,
                                                style = MaterialTheme.typography.bodySmall,
                                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                            )
                                        }
                                        if (!result.isNullOrBlank() && result != "null") {
                                            Text(
                                                text = "→ $result",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.primary,
                                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                                            )
                                        }
                                        if (!stderr.isNullOrBlank()) {
                                            Text(
                                                text = stderr,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        }
                                        if (stdout.isNullOrBlank() && (result.isNullOrBlank() || result == "null") && stderr.isNullOrBlank()) {
                                            Text(
                                                text = "(no output)",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // File tool - Support write, read and list
                    "write_sandbox_file", "read_sandbox_file", "list_sandbox_files" -> {
                        val path = (arguments as? JsonObject)?.get("path")?.jsonPrimitiveOrNull?.contentOrNull ?: ""
                        val contentObj = content as? JsonObject
                        val success = contentObj?.get("success")?.jsonPrimitiveOrNull?.contentOrNull == "true"
                        val uri = contentObj?.get("uri")?.jsonPrimitiveOrNull?.contentOrNull
                        val fileContent = contentObj?.get("content")?.jsonPrimitiveOrNull?.contentOrNull
                        val files = contentObj?.get("files")?.jsonArray
                        val error = contentObj?.get("error")?.jsonPrimitiveOrNull?.contentOrNull
                        val context = androidx.compose.ui.platform.LocalContext.current

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = when(toolName) {
                                    "write_sandbox_file" -> stringResource(R.string.chat_message_tool_file_created)
                                    "read_sandbox_file" -> "File Content"
                                    "list_sandbox_files" -> "File List"
                                    else -> ""
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )

                            if (toolName == "list_sandbox_files" && files != null) {
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    files.forEach { file ->
                                        val fObj = file as? JsonObject
                                        val fName = fObj?.get("name")?.jsonPrimitive?.content ?: ""
                                        val fUri = fObj?.get("uri")?.jsonPrimitive?.content
                                        Card(
                                            onClick = {
                                                if (fUri != null && fName.endsWith(".md", ignoreCase = true)) {
                                                    onDismissRequest()
                                                    navController.navigate(Screen.MarkdownViewer(title = fName, uri = fUri))
                                                }
                                            },
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(12.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Icon(Icons.Rounded.Description, null, modifier = Modifier.size(18.dp))
                                                Text(fName, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                                if (fUri != null && fName.endsWith(".md", ignoreCase = true)) {
                                                    Icon(Icons.Rounded.Visibility, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                                }
                                            }
                                        }
                                    }
                                }
                            } else {
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (error == null)
                                            MaterialTheme.colorScheme.surfaceContainerLow
                                        else MaterialTheme.colorScheme.errorContainer
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (path.isNotEmpty()) {
                                            Text(text = path, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                                        }

                                        if (error != null) {
                                            Text(text = error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                        }

                                        if (fileContent != null) {
                                            if (path.endsWith(".md", ignoreCase = true)) {
                                                MarkdownBlock(content = fileContent, style = MaterialTheme.typography.bodySmall)
                                            } else {
                                                HighlightText(code = fileContent, language = path.substringAfterLast(".", "txt"), fontSize = 11.sp)
                                            }
                                        }

                                        // Action buttons
                                        if (uri != null) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                if (path.endsWith(".md", ignoreCase = true)) {
                                                    androidx.compose.material3.Button(
                                                        onClick = {
                                                            onDismissRequest()
                                                            navController.navigate(Screen.MarkdownViewer(
                                                                title = path.substringAfterLast("/"),
                                                                uri = uri
                                                            ))
                                                        },
                                                        modifier = Modifier.weight(1f)
                                                    ) {
                                                        Icon(Icons.Rounded.Visibility, null, modifier = Modifier.size(18.dp))
                                                        androidx.compose.foundation.layout.Spacer(modifier = Modifier.size(8.dp))
                                                        Text("Preview")
                                                    }
                                                }

                                                androidx.compose.material3.FilledTonalButton(
                                                    onClick = {
                                                        scope.launch {
                                                            context.saveToDownloads(android.net.Uri.parse(uri), path.substringAfterLast("/"))
                                                        }
                                                    },
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(18.dp))
                                                    androidx.compose.foundation.layout.Spacer(modifier = Modifier.size(8.dp))
                                                    Text(stringResource(R.string.chat_message_tool_download_file))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // generate_image - 显示提示词、错误或生成结果
                    "generate_image" -> {
                        val promptArg = (arguments as? JsonObject)?.get("prompt")?.jsonPrimitiveOrNull?.contentOrNull ?: ""
                        val imageUrlArg = (arguments as? JsonObject)?.get("image_url")?.jsonPrimitiveOrNull?.contentOrNull
                        val contentObj = content as? JsonObject
                        val error = contentObj?.get("error")?.jsonPrimitiveOrNull?.contentOrNull
                        val generatedImages = contentObj?.get("generated_images")?.jsonArray

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "图像生成",
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )

                            // 提示词
                            Text(
                                text = "提示词",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = promptArg,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }

                            // 参考图片 URL
                            if (imageUrlArg != null) {
                                Text(
                                    text = "参考图片",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = imageUrlArg,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }

                            // 结果
                            Text(
                                text = stringResource(R.string.chat_message_tool_call_result),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = if (error != null)
                                        MaterialTheme.colorScheme.errorContainer
                                    else MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (error != null) {
                                    Text(
                                        text = error,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                } else if (generatedImages != null && generatedImages.isNotEmpty()) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        generatedImages.forEach { img ->
                                            val imgObj = img as? JsonObject
                                            val markdownLink = imgObj?.get("markdown_link")?.jsonPrimitiveOrNull?.contentOrNull
                                            if (markdownLink != null) {
                                                Text(
                                                    text = markdownLink,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    Text(
                                        text = "(无结果)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.chat_message_tool_call_title),
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = TextAlign.Center
                            )

                            // 如果是memory操作，允许用户快速删除（P0-2: 经确认弹窗后执行）
                            if (isMemoryOperation && memoryId != null) {
                                IconButton(
                                    onClick = {
                                        showDeleteMemoryConfirm = true
                                    }
                                ) {
                                    Icon(
                                        Icons.Rounded.Delete,
                                        contentDescription = "Delete memory"
                                    )
                                }
                            }
                        }

                        // Arguments section
                        val clipboardManager = LocalClipboardManager.current
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            val argumentsJson = remember(arguments) {
                                JsonInstantPretty.encodeToString(arguments)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.chat_message_tool_call_label,
                                        toolName
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                IconButton(
                                    modifier = Modifier.size(24.dp),
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(argumentsJson))
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = "Copy arguments",
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                HighlightText(
                                    code = argumentsJson,
                                    language = "json",
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }

                        // Result section
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            val contentJson = remember(content) {
                                JsonInstantPretty.encodeToString(content)
                            }
                            // 纯展示层解码：content:// URI 里的百分号编码（如 %E5%B0%8F）还原为中文，
                            // 让用户看得懂文件名；存储与拷贝到剪贴板仍保留原始编码 URI，避免断链。
                            val displayContentJson = remember(contentJson) {
                                contentJson.decodeSandboxUriForDisplay()
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = stringResource(R.string.chat_message_tool_call_result),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                IconButton(
                                    modifier = Modifier.size(24.dp),
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(contentJson))
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = "Copy result",
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                HighlightText(
                                    code = displayContentJson,
                                    language = "json",
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    }
                }
            }
        },
    )

    // P0-2: 删除确认弹窗（dangerous=true；确认后执行删除并关闭预览 sheet，
    // 保留既有语义：删除失败时静默且外层 sheet 不关闭）
    if (showDeleteMemoryConfirm && memoryId != null) {
        ConfirmDialog(
            onDismissRequest = { showDeleteMemoryConfirm = false },
            onConfirm = {
                showDeleteMemoryConfirm = false
                scope.launch {
                    try {
                        memoryRepo.deleteMemory(memoryId)
                        onDismissRequest()
                    } catch (e: Exception) {
                        // 保留既有语义：失败静默，外层 sheet 不关闭
                    }
                }
            },
            title = stringResource(R.string.chat_timeline_delete_title),
            text = stringResource(R.string.delete_memory_confirmation),
            confirmText = stringResource(R.string.delete),
            dismissText = stringResource(R.string.cancel),
            dangerous = true
        )
    }
}

/**
 * 纯展示层解码：把结果 JSON 里 `content://...` URI 中的百分号序列（UTF-8）还原为可读字符。
 *
 * 背景：FileProvider 生成 URI 时会把非 ASCII 文件名（如「小花图册.md」）做百分号编码为
 * `%E5%B0%8F%E8%8A%B1...`，对用户不可读。这里只在渲染时解码，存储与拷贝到剪贴板的原始 URI
 * 保持不变——解码后的字符串若再被当作真实 URI 打开会断链，所以仅限于展示。
 *
 * 只处理引号内以 `content://` 开头的子串，避免误伤其他文本里合法的 `%`。
 */
private fun String.decodeSandboxUriForDisplay(): String {
    val quoteRegex = Regex(""""content://[^"]*"""")
    return quoteRegex.replace(this) { match ->
        val raw = match.value // 含首尾引号
        val body = raw.substring(1, raw.length - 1)
        val decoded = try {
            java.net.URLDecoder.decode(body, "UTF-8")
        } catch (_: IllegalArgumentException) {
            body // 非法编码序列（如孤立的 %）时原样保留
        }
        "\"$decoded\""
    }
}
