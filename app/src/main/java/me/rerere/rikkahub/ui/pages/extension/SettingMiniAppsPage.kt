package me.rerere.rikkahub.ui.pages.extension

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import me.rerere.ai.provider.ProviderManager
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.ui.components.EmptyPlaceholder
import me.rerere.rikkahub.common.ui.components.InputDialog
import me.rerere.rikkahub.data.ai.tools.ToolDescriptionService
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.extensions.ExtensionRegistry
import me.rerere.rikkahub.data.extensions.ExtensionRules
import me.rerere.rikkahub.data.extensions.ExtensionType
import me.rerere.rikkahub.data.extensions.InstalledExtension
import me.rerere.rikkahub.data.extensions.ResolvedTool
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.nav.OneUITopAppBar
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.ui.components.ui.HapticSwitch
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.AppShapes
import org.koin.compose.koinInject

/**
 * 设置 → 小应用（2026-11-18 职责拆分）：只做运行控制——扩展/工具启用开关、
 * 工具描述编辑与 AI 简化（MCP 设置页工具管理同款能力，无基础设置）。
 * 创建 / 导入 / 权限 / 更新 / 卸载等开发管理功能在「发现 → 拓展中心」
 * （ExtensionWorkshopPage）。
 */
@Composable
fun SettingMiniAppsPage(
    navController: NavController,
) {
    val registry = koinInject<ExtensionRegistry>()
    val settingsStore = koinInject<SettingsStore>()
    val providerManager = koinInject<ProviderManager>()
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val context = LocalContext.current

    val extensions by registry.installedExtensions.collectAsState()

    // 抽屉与工具编辑状态
    var sheetExtension by remember { mutableStateOf<InstalledExtension?>(null) }
    var editingTool by remember { mutableStateOf<ResolvedTool?>(null) }
    var editingDescription by remember { mutableStateOf("") }
    var simplifyingToolId by remember { mutableStateOf<String?>(null) }
    var simplifyPreview by remember { mutableStateOf<ResolvedTool?>(null) }
    var simplifyPreviewText by remember { mutableStateOf("") }

    fun simplifyTool(extension: InstalledExtension, tool: ResolvedTool) {
        val config = extension.toolConfigs[tool.toolId]
        simplifyingToolId = tool.toolId
        scope.launch {
            runCatching {
                ToolDescriptionService.simplifySingle(
                    settingsStore, providerManager,
                    (config?.customDescription ?: tool.description).ifBlank { tool.name },
                    kind = "扩展",
                )
            }.onSuccess { simplified ->
                simplifyingToolId = null
                simplifyPreview = tool
                simplifyPreviewText = simplified
            }.onFailure { e ->
                simplifyingToolId = null
                toaster.show(
                    context.getString(R.string.extension_toast_simplify_failed, e.message ?: ""),
                    type = ToastType.Error,
                )
            }
        }
    }

    Scaffold(
        topBar = {
            OneUITopAppBar(
                title = stringResource(R.string.setting_mini_apps_title),
                scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(),
                navigationIcon = { BackButton() },
            )
        },
    ) { padding ->
        if (extensions.isEmpty()) {
            EmptyPlaceholder(
                text = stringResource(R.string.extension_empty_installed),
                modifier = Modifier.fillMaxSize().padding(padding),
                subText = stringResource(
                    R.string.extension_empty_installed_hint,
                    stringResource(R.string.discover_page_title),
                    stringResource(R.string.extension_center_title),
                )
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            ) {
                items(extensions, key = { it.appId }) { extension ->
                    Card(
                        shape = AppShapes.CardMedium,
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp)
                            .clickable { sheetExtension = extension },
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        extension.name,
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    TypeTag(extension.extensionType)
                                }
                                if (extension.description.isNotBlank()) {
                                    Text(
                                        extension.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                                val enabledTools = extension.tools.count {
                                    extension.toolConfigs[it.toolId]?.enable == true
                                }
                                Text(
                                    "${extension.appId} · v${extension.version} · $enabledTools/${extension.tools.size} tools",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                            HapticSwitch(
                                checked = extension.isEnabled,
                                // 异步持久化：严格受控（optimistic=false），写入失败提示并由真实状态回弹
                                optimistic = false,
                                onCheckedChange = { enabled ->
                                    scope.launch {
                                        runCatching {
                                            registry.setExtensionEnabled(extension.appId, enabled)
                                        }.onFailure {
                                            toaster.show(context.getString(R.string.operation_failed), type = ToastType.Error)
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    // ---------- 工具管理抽屉（MCP 工具页签同款能力） ----------
    sheetExtension?.let { extension ->
        ModalBottomSheet(
            onDismissRequest = { sheetExtension = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = AppShapes.BottomSheet,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(600.dp)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        extension.name,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    HapticSwitch(
                        checked = extension.isEnabled,
                        // 异步持久化：严格受控（optimistic=false），写入失败提示并由真实状态回弹
                        optimistic = false,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                runCatching {
                                    registry.setExtensionEnabled(extension.appId, enabled)
                                }.onFailure {
                                    toaster.show(context.getString(R.string.operation_failed), type = ToastType.Error)
                                }
                            }
                        },
                    )
                }
                if (extension.tools.isEmpty()) {
                    Text(
                        stringResource(R.string.extension_no_tools),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(extension.tools, key = { it.toolId }) { tool ->
                        val config = extension.toolConfigs[tool.toolId]
                        val enabled = config?.enable ?: false
                        val effectiveDesc = ExtensionRules.effectiveDescription(
                            config?.customDescription, tool.description
                        )
                        Card(
                            shape = AppShapes.CardMedium,
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            ),
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(tool.name, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            tool.fullId,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        if (effectiveDesc.isNotBlank()) {
                                            Text(
                                                effectiveDesc,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(top = 4.dp),
                                            )
                                        }
                                    }
                                    HapticSwitch(
                                        checked = enabled,
                                        // 异步持久化：严格受控（optimistic=false），写入失败提示并由真实状态回弹
                                        optimistic = false,
                                        onCheckedChange = { value ->
                                            scope.launch {
                                                runCatching {
                                                    registry.setToolEnable(extension.appId, tool.toolId, value)
                                                }.onFailure {
                                                    toaster.show(context.getString(R.string.operation_failed), type = ToastType.Error)
                                                }
                                            }
                                        },
                                    )
                                }
                                Row {
                                    TextButton(onClick = {
                                        editingTool = tool
                                        editingDescription = config?.customDescription ?: tool.description
                                    }) {
                                        Text(
                                            if (config?.customDescription != null) {
                                                stringResource(R.string.extension_edit_desc)
                                            } else {
                                                stringResource(R.string.extension_custom_desc)
                                            }
                                        )
                                    }
                                    TextButton(
                                        enabled = simplifyingToolId == null,
                                        onClick = { simplifyTool(extension, tool) },
                                    ) {
                                        Text(
                                            if (simplifyingToolId == tool.toolId) {
                                                stringResource(R.string.extension_simplifying)
                                            } else {
                                                stringResource(R.string.extension_ai_simplify)
                                            }
                                        )
                                    }
                                    if (config?.customDescription != null) {
                                        TextButton(onClick = {
                                            scope.launch {
                                                registry.setToolCustomDescription(extension.appId, tool.toolId, null)
                                            }
                                        }) {
                                            Text(stringResource(R.string.extension_reset_desc))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ---------- 描述编辑弹窗 ----------
    editingTool?.let { tool ->
        // Phase 1.7: 迁移共享 InputDialog（内置 DialogImeResizeEffect）
        InputDialog(
            onDismissRequest = { editingTool = null },
            onConfirm = {
                val newDesc = editingDescription.trim()
                scope.launch {
                    val appId = sheetExtension?.appId ?: return@launch
                    registry.setToolCustomDescription(
                        appId, tool.toolId,
                        newDesc.takeIf { it.isNotBlank() && it != tool.description },
                    )
                }
                editingTool = null
            },
            title = stringResource(R.string.extension_input_custom_desc, tool.name),
            value = editingDescription,
            onValueChange = { editingDescription = it },
            confirmText = stringResource(R.string.save),
            dismissText = stringResource(R.string.cancel),
        )
    }

    // ---------- AI 简化预览弹窗 ----------
    simplifyPreview?.let { tool ->
        // Phase 1.7: 迁移共享 InputDialog（内置 DialogImeResizeEffect）
        InputDialog(
            onDismissRequest = { simplifyPreview = null },
            onConfirm = {
                scope.launch {
                    val appId = sheetExtension?.appId ?: return@launch
                    registry.setToolCustomDescription(appId, tool.toolId, simplifyPreviewText.trim())
                }
                simplifyPreview = null
            },
            title = stringResource(R.string.extension_input_simplify_desc, tool.name),
            value = simplifyPreviewText,
            onValueChange = { simplifyPreviewText = it },
            confirmText = stringResource(R.string.extension_action_apply),
            dismissText = stringResource(R.string.cancel),
        )
    }
}

@Composable
internal fun TypeTag(type: String) {
    val label = if (type == ExtensionType.MINI_APP) {
        stringResource(R.string.extension_type_mini_app)
    } else {
        stringResource(R.string.extension_type_tool)
    }
    Tag(type = TagType.INFO) {
        Text(label)
    }
}
