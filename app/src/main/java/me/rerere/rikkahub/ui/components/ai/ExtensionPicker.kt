package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.extensions.ExtensionRegistry
import me.rerere.rikkahub.data.extensions.ExtensionType
import me.rerere.rikkahub.data.extensions.InstalledExtension
import me.rerere.rikkahub.ui.components.ui.HapticSwitch
import me.rerere.rikkahub.ui.components.ui.ToggleSurface
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.sheetNestedItemColor

/**
 * 工具与搜索页的候选扩展（2026-11-19 拆卡需求）：
 * - [ExtensionType.TOOL]：全部 Tool 类扩展；
 * - [ExtensionType.MINI_APP]：仅列出声明了 Tool 的 Mini App——本页用于配置
 *   助手可调用的工具，无工具的 Mini App 没有可授权项，不在此展示。
 * 助手详情页卡片显隐与本选择器共用同一过滤，保证口径一致。
 *
 * @param kind ExtensionType.MINI_APP / ExtensionType.TOOL（String 常量）
 */
fun pickerCandidates(installed: List<InstalledExtension>, kind: String): List<InstalledExtension> {
    return installed.filter {
        it.extensionType == kind && (kind != ExtensionType.MINI_APP || it.tools.isNotEmpty())
    }
}

@Composable
private fun pickerTitle(kind: String): String = if (kind == ExtensionType.MINI_APP) {
    stringResource(R.string.extension_kind_mini_apps)
} else {
    stringResource(R.string.extension_kind_tools)
}

@Composable
private fun pickerEmptyText(kind: String): String = if (kind == ExtensionType.MINI_APP) {
    stringResource(R.string.extension_picker_empty_mini_apps)
} else {
    stringResource(R.string.extension_picker_empty_tools)
}

/**
 * 助手详情「Mini Apps / Tools」入口按钮（McpPickerButton 同款交互）：
 * ToggleSurface 图标 + 徽标 = 当前助手已启用的该类扩展数量；点击弹出抽屉。
 * Mini Apps 与 Tools 拆分为两张独立卡片，各自一个入口。
 */
@Composable
fun ExtensionPickerButton(
    assistant: Assistant,
    registry: ExtensionRegistry,
    kind: String,
    modifier: Modifier = Modifier,
    onUpdateAssistant: (Assistant) -> Unit,
) {
    var showPicker by remember { mutableStateOf(false) }
    val installed by registry.installedExtensions.collectAsStateWithLifecycle()
    val candidates = remember(installed, kind) { pickerCandidates(installed, kind) }
    val enabledIds = if (kind == ExtensionType.MINI_APP) {
        assistant.enabledMiniAppIds
    } else {
        assistant.enabledToolExtensionIds
    }
    val enabledCount = candidates.count { it.appId in enabledIds }
    ToggleSurface(
        modifier = modifier,
        checked = enabledCount > 0,
        onClick = { showPicker = true },
    ) {
        Row(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BadgedBox(
                badge = {
                    if (enabledCount > 0) {
                        Badge(containerColor = MaterialTheme.colorScheme.tertiaryContainer) {
                            Text(text = enabledCount.toString())
                        }
                    }
                }
            ) {
                Icon(
                    imageVector = if (kind == ExtensionType.MINI_APP) Icons.Rounded.Apps else Icons.Rounded.Build,
                    contentDescription = pickerTitle(kind),
                )
            }
        }
    }
    if (showPicker) {
        ModalBottomSheet(
            onDismissRequest = { showPicker = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = AppShapes.BottomSheet,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.7f)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = pickerTitle(kind),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                ExtensionPicker(
                    kind = kind,
                    candidates = candidates,
                    assistant = assistant,
                    onUpdateAssistant = onUpdateAssistant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }
        }
    }
}

/**
 * 抽屉内容：单个类别的扩展逐张开关卡片（McpPicker 同款样式）。
 * 开关写入对应的助手级授权集合（Mini App → enabledMiniAppIds，
 * Tool Extension → enabledToolExtensionIds）。
 */
@Composable
fun ExtensionPicker(
    kind: String,
    candidates: List<InstalledExtension>,
    assistant: Assistant,
    modifier: Modifier = Modifier,
    onUpdateAssistant: (Assistant) -> Unit,
) {
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (candidates.isEmpty()) {
            item {
                Text(
                    text = pickerEmptyText(kind),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        items(candidates, key = { it.appId }) { ext ->
            val enabled = if (kind == ExtensionType.MINI_APP) {
                assistant.enabledMiniAppIds.contains(ext.appId)
            } else {
                assistant.enabledToolExtensionIds.contains(ext.appId)
            }
            ExtensionPickerCard(
                extension = ext,
                icon = {
                    if (kind == ExtensionType.MINI_APP) {
                        Icon(Icons.Rounded.Apps, contentDescription = null)
                    } else {
                        Icon(Icons.Rounded.Build, contentDescription = null)
                    }
                },
                enabled = enabled,
                onToggle = { value ->
                    val newIds = if (value) {
                        if (kind == ExtensionType.MINI_APP) {
                            assistant.enabledMiniAppIds + ext.appId
                        } else {
                            assistant.enabledToolExtensionIds + ext.appId
                        }
                    } else {
                        if (kind == ExtensionType.MINI_APP) {
                            assistant.enabledMiniAppIds - ext.appId
                        } else {
                            assistant.enabledToolExtensionIds - ext.appId
                        }
                    }
                    val updated = if (kind == ExtensionType.MINI_APP) {
                        assistant.copy(enabledMiniAppIds = newIds)
                    } else {
                        assistant.copy(enabledToolExtensionIds = newIds)
                    }
                    onUpdateAssistant(updated)
                },
            )
        }
    }
}

@Composable
private fun ExtensionPickerCard(
    extension: InstalledExtension,
    icon: @Composable () -> Unit,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Card(
        shape = AppShapes.CardLarge,
        colors = CardDefaults.cardColors(
            containerColor = sheetNestedItemColor()
        ),
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon()
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = extension.name,
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    text = extension.description.ifBlank { extension.appId },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                )
            }
            HapticSwitch(checked = enabled, onCheckedChange = onToggle)
        }
    }
}
