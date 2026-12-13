package me.rerere.rikkahub.ui.pages.assistant.detail

import android.content.ClipData
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Psychology
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Sort
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.HistoryEdu
import androidx.compose.material.icons.rounded.CleanHands
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Inventory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.FeatureConfig
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import me.rerere.rikkahub.common.ui.components.FullscreenLoadingOverlay
import me.rerere.rikkahub.common.ui.components.InlineSpinner
import me.rerere.rikkahub.common.ui.components.InputDialog
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.model.AssistantMemory
import me.rerere.rikkahub.core.data.model.MemoryRetrievalMode
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.ui.components.ui.HapticSwitch
import me.rerere.rikkahub.ui.components.ui.DebouncedTextField
import me.rerere.rikkahub.ui.components.ui.EmbeddingModelWarningBanner
import me.rerere.rikkahub.ui.components.ui.ItemPosition
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.components.ui.groupedShape
import me.rerere.rikkahub.ui.components.ui.SettingsTabRow
import me.rerere.rikkahub.ui.components.ui.SettingsTabItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.ui.theme.groupContainerColor
import me.rerere.rikkahub.utils.insertAtCursor
import me.rerere.rikkahub.utils.toLocalString
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.core.data.ai.prompts.getDefaultMasterMemoryPrompt
import me.rerere.rikkahub.core.data.db.entity.MemoryType
/**
 * Memory mode based on current settings
 */
private fun getMemoryMode(assistant: Assistant): MemoryMode {
    return when {
        !assistant.enableMemory -> MemoryMode.OFF
        assistant.enableMemoryConsolidation -> MemoryMode.ADVANCED
        assistant.useRagMemoryRetrieval -> {
            when (assistant.memoryRetrievalMode) {
                MemoryRetrievalMode.HYBRID -> MemoryMode.HYBRID
                MemoryRetrievalMode.KEYWORD -> MemoryMode.KEYWORD
                MemoryRetrievalMode.SEMANTIC -> MemoryMode.SEMANTIC
                MemoryRetrievalMode.OFF -> MemoryMode.BASIC
            }
        }

        assistant.enableRecentChatsReference -> MemoryMode.BASIC_RECENT
        else -> MemoryMode.BASIC
    }
}

private enum class MemoryMode(val displayNameRes: Int, val descriptionRes: Int) {
    OFF(R.string.memory_mode_off, R.string.memory_mode_off_desc),
    BASIC(R.string.memory_mode_basic, R.string.memory_mode_basic_desc),
    BASIC_RECENT(R.string.memory_mode_basic_recent, R.string.memory_mode_basic_recent_desc),
    SEMANTIC(R.string.memory_mode_basic_rag, R.string.memory_mode_basic_rag_desc),
    KEYWORD(R.string.memory_mode_keyword, R.string.memory_mode_keyword_desc),
    HYBRID(R.string.memory_mode_hybrid, R.string.memory_mode_hybrid_desc),
    ADVANCED(R.string.memory_mode_advanced, R.string.memory_mode_advanced_desc)
}

private enum class MemorySortOrder(val displayNameRes: Int) {
    NEWEST_FIRST(R.string.memory_sort_newest),
    OLDEST_FIRST(R.string.memory_sort_oldest),
    ALPHABETICAL(R.string.memory_sort_alphabetical)
}

/**
 * 记忆相关页面的区块选择（2026-12「关系与记忆」分类调整）。
 *
 * 原来一整页把 记忆设置 / 关系档案 / 记忆管理 / 调试器 混排，现在按职责拆成三个入口，
 * 共用同一套区块实现，任何已有功能都不丢失：
 * - [SETTINGS] 记忆设置：记忆开关、检索策略、RAG 参数、检索调试器 —— 配置记忆系统规则与参数；
 * - [MASTER] 关系档案管理：关系档案的查看、更新与提示词；
 * - [MANAGE] 记忆管理：已存储记忆的列表、增删改、优化与重新生成。
 */
enum class AssistantMemorySection {
    SETTINGS,
    MASTER,
    MANAGE
}

@Composable
fun AssistantMemorySettings(
    assistant: Assistant,
    memories: List<AssistantMemory>,
    onUpdateAssistant: (Assistant) -> Unit,
    onAddMemory: (AssistantMemory) -> Unit,
    onUpdateMemory: (AssistantMemory) -> Unit,
    onDeleteMemory: (AssistantMemory) -> Unit,
    onRegenerateSegment: (AssistantMemory, String?) -> Unit,
    onRegenerateEmbeddings: (() -> Unit)? = null,
    embeddingProgress: EmbeddingProgress? = null,
    onTestRetrieval: ((String) -> Unit)? = null,
    retrievalResults: List<Pair<AssistantMemory, Float>> = emptyList(),
    assistantDetailVM: AssistantDetailVM,
    estimatedMemoryCapacity: Int,
    needsEmbeddingRegeneration: Boolean = false,
    initialMemoryTab: Int? = null,  // 0 = Core, 1 = Episodic
    scrollToMemoryId: Int? = null,
    onNavigateToModels: () -> Unit = {},
    section: AssistantMemorySection = AssistantMemorySection.SETTINGS,
    onNavigateToMemorySettings: () -> Unit = {}
) {
    val memoryDialogState = useEditState<AssistantMemory> { memory ->
        if (memory.id == 0) {
            onAddMemory(memory)
        } else {
            onUpdateMemory(memory)
        }
    }

    val isOptimizing by assistantDetailVM.isOptimizing.collectAsStateWithLifecycle()
    val optimizeProgress by assistantDetailVM.optimizeProgress.collectAsStateWithLifecycle()
    val isConsolidating by assistantDetailVM.isConsolidating.collectAsStateWithLifecycle()
    val isArchivingL1 by assistantDetailVM.isArchivingL1.collectAsStateWithLifecycle()
    val isRegeneratingSegment by assistantDetailVM.isRegeneratingSegment.collectAsStateWithLifecycle()

    // Detail Memory Local State
    var localDetailThreshold by remember(assistant.detailMemoryThreshold) {
        mutableFloatStateOf(assistant.detailMemoryThreshold.toFloat())
    }

    // 强制设置与迁移逻辑
    LaunchedEffect(assistant.enableMemory, assistant.isMain) {
        var updated = assistant
        var changed = false

        // 1. 定期回忆按钮去掉，强制关闭，不允许用户修改(对所有智能体生效)
        if (updated.enableMemoryConsolidation) {
            updated = updated.copy(enableMemoryConsolidation = false)
            changed = true
        }

        // 2. 只要启用记忆，就强制开启细节记忆并处理旧用户迁移
        if (updated.enableMemory && !updated.enableDetailMemory) {
            updated = updated.copy(enableDetailMemory = true)
            changed = true
        }

        // 3. 主智能体开启记忆时，强制开启跨会话对话连贯
        if (updated.isMain && updated.enableMemory && !updated.enableRecentChatsReference) {
            updated = updated.copy(enableRecentChatsReference = true)
            changed = true
        }

        if (changed) {
            onUpdateAssistant(updated)
        }
    }

    if (embeddingProgress != null && embeddingProgress.isRunning) {
        AlertDialog(
            onDismissRequest = { },
            shape = AppShapes.Dialog,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text(stringResource(R.string.generating_embeddings)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.processing_items, embeddingProgress.current, embeddingProgress.total))
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { embeddingProgress.current.toFloat() / embeddingProgress.total.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = { }
        )
    }

    // 记忆优化（分组处理阶段）的加载提示状态提前计算，供根 Box 内的遮罩使用。
    // 进入 embedding 重新生成阶段后 optimizeProgress 被置空，交由下方 embeddingProgress Dialog 接管展示。
    val optimizingDefaultHint = stringResource(R.string.memory_optimizing)
    val progressSnapshot = optimizeProgress
    val showOptimizeOverlay = isOptimizing && progressSnapshot != null
    val optimizeHint = if (progressSnapshot != null && progressSnapshot.total > 0) {
        stringResource(
            R.string.memory_optimizing_progress,
            progressSnapshot.current,
            progressSnapshot.total
        )
    } else {
        optimizingDefaultHint
    }

    if (isConsolidating) {
        AlertDialog(
            onDismissRequest = { assistantDetailVM.cancelConsolidation() },
            shape = AppShapes.Dialog,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text(stringResource(R.string.loading)) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    InlineSpinner()
                    Text(stringResource(R.string.context_refresh_loading), style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = { },
            dismissButton = {
                TextButton(onClick = { assistantDetailVM.cancelConsolidation() }) {
                    Text(stringResource(R.string.assistant_page_cancel))
                }
            }
        )
    }

    memoryDialogState.EditStateContent { memory, update ->
        AlertDialog(
            onDismissRequest = { memoryDialogState.dismiss() },
            shape = AppShapes.Dialog,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { Text(stringResource(R.string.assistant_page_manage_memory_title)) },
            text = {
                TextField(
                    value = memory.content,
                    onValueChange = { update(memory.copy(content = it)) },
                    label = { Text(stringResource(R.string.assistant_page_manage_memory_title)) },
                    minLines = 1,
                    maxLines = 8
                )
            },
            confirmButton = {
                TextButton(onClick = { memoryDialogState.confirm() }) {
                    Text(stringResource(R.string.assistant_page_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { memoryDialogState.dismiss() }) {
                    Text(stringResource(R.string.assistant_page_cancel))
                }
            }
        )
    }

    val memorySearchQuery by assistantDetailVM.memorySearchQuery.collectAsState()
    val currentEmbeddingModelId by assistantDetailVM.currentEmbeddingModelId.collectAsState()
    val currentMode = getMemoryMode(assistant)
    val settings by assistantDetailVM.settings.collectAsStateWithLifecycle()
    Box(
        modifier = Modifier.fillMaxSize()
    ) {
        // 重新生成片段记忆时拦截返回键：改为触发取消，而非离开页面
        BackHandler(enabled = isRegeneratingSegment) {
            assistantDetailVM.cancelSegmentRegeneration()
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
        item {
            val hasEmbeddingModel = settings.findModelById(settings.embeddingModelId) != null
            if (assistant.enableMemory && !hasEmbeddingModel) {
                // 直接使用 LocalNavController 跳转到全局模型设置
                val navController = LocalNavController.current
                EmbeddingModelWarningBanner(onNavigateToModels = {
                    navController.navigate(Screen.SettingModels)
                })
            }
        }
        item { MemoryModeIndicator(mode = currentMode) }

        // 关系档案管理 / 记忆管理：记忆功能未开启时这两个区块都没有内容，给出说明与入口，
        // 不展示空卡片
        if (section != AssistantMemorySection.SETTINGS && !assistant.enableMemory) {
            item {
                MemorySectionDisabledPlaceholder(
                    text = stringResource(
                        if (section == AssistantMemorySection.MASTER) {
                            R.string.assistant_memory_section_master_disabled
                        } else {
                            R.string.assistant_memory_section_manage_disabled
                        }
                    ),
                    onGoToSettings = onNavigateToMemorySettings
                )
            }
        }

        if (section == AssistantMemorySection.SETTINGS) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SettingsGroupHeader(title = stringResource(R.string.assistant_memory_group_settings))

                    Column(
                        modifier = Modifier.clip(AppShapes.CardMedium),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        MemorySettingsItem(
                            title = stringResource(R.string.assistant_memory_enable_title),
                            subtitle = stringResource(R.string.assistant_memory_enable_desc),
                            position = if (!assistant.enableMemory) "ONLY" else "FIRST",
                            trailing = {
                                HapticSwitch(
                                    checked = assistant.enableMemory,
                                    onCheckedChange = { enabled ->
                                        if (!enabled) {
                                            onUpdateAssistant(
                                                assistant.copy(
                                                    enableMemory = false,
                                                    enableMasterMemory = false,
                                                    enableMemoryConsolidation = false
                                                )
                                            )
                                        } else {
                                            // 默认打开跨窗口对话连贯及记忆档案
                                            onUpdateAssistant(
                                                assistant.copy(
                                                    enableMemory = true,
                                                    enableRecentChatsReference = true,
                                                    enableMasterMemory = true,
                                                    enableDetailMemory = true,
                                                    enableMemoryConsolidation = false
                                                )
                                            )
                                        }
                                    }
                                )
                            }
                        )

                        AnimatedVisibility(
                            visible = assistant.enableMemory,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically()
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                var showStrategyMenu by remember { mutableStateOf(false) }
                                val currentStrategyLabel = when {
                                    !assistant.useRagMemoryRetrieval -> stringResource(R.string.memory_mode_off)
                                    else -> when (assistant.memoryRetrievalMode) {
                                        MemoryRetrievalMode.HYBRID -> stringResource(R.string.memory_mode_hybrid)
                                        MemoryRetrievalMode.KEYWORD -> stringResource(R.string.memory_mode_keyword)
                                        MemoryRetrievalMode.SEMANTIC -> stringResource(R.string.memory_mode_semantic)
                                        MemoryRetrievalMode.OFF -> stringResource(R.string.memory_mode_off)
                                    }
                                }
                                MemorySettingsItem(
                                    title = stringResource(R.string.memory_retrieval_strategy_title),
                                    subtitle = stringResource(R.string.memory_retrieval_strategy_desc),
                                    position = "MIDDLE",
                                    onClick = { showStrategyMenu = true },
                                    trailing = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = currentStrategyLabel,
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Icon(
                                                Icons.Rounded.ArrowDropDown,
                                                null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            DropdownMenu(
                                                expanded = showStrategyMenu,
                                                onDismissRequest = { showStrategyMenu = false },
                                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                                shape = AppShapes.ButtonSquared
                                            ) {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.memory_mode_off)) },
                                                    onClick = {
                                                        showStrategyMenu = false; onUpdateAssistant(
                                                        assistant.copy(
                                                            useRagMemoryRetrieval = false,
                                                            enableMemoryConsolidation = false
                                                        )
                                                    )
                                                })
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.memory_mode_hybrid)) },
                                                    onClick = {
                                                        showStrategyMenu = false; onUpdateAssistant(
                                                        assistant.copy(
                                                            useRagMemoryRetrieval = true,
                                                            memoryRetrievalMode = MemoryRetrievalMode.HYBRID
                                                        )
                                                    )
                                                })
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.memory_mode_keyword)) },
                                                    onClick = {
                                                        showStrategyMenu = false; onUpdateAssistant(
                                                        assistant.copy(
                                                            useRagMemoryRetrieval = true,
                                                            memoryRetrievalMode = MemoryRetrievalMode.KEYWORD
                                                        )
                                                    )
                                                })
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.memory_mode_semantic)) },
                                                    onClick = {
                                                        showStrategyMenu = false; onUpdateAssistant(
                                                        assistant.copy(
                                                            useRagMemoryRetrieval = true,
                                                            memoryRetrievalMode = MemoryRetrievalMode.SEMANTIC
                                                        )
                                                    )
                                                })
                                            }
                                        }
                                    }
                                )

                                // release版本只要开启了记忆按钮则跨会话对话连贯按钮固定开启，隐藏该选项（debug版本不隐藏选项），不允许用户配置（仅对主智能体做该改造）
                                if (BuildConfig.DEBUG || !assistant.isMain) {
                                    MemorySettingsItem(
                                        title = stringResource(R.string.assistant_page_recent_chats),
                                        subtitle = stringResource(R.string.assistant_page_recent_chats_desc),
                                        position = "MIDDLE",
                                        trailing = {
                                            HapticSwitch(
                                                checked = assistant.enableRecentChatsReference,
                                                onCheckedChange = { onUpdateAssistant(assistant.copy(enableRecentChatsReference = it)) }
                                            )
                                        }
                                    )
                                }

                                if (assistant.useRagMemoryRetrieval) {
                                    Column {
                                        if (BuildConfig.DEBUG) {
                                            MemorySettingsItem(
                                                title = stringResource(R.string.detail_memory_title),
                                                subtitle = stringResource(R.string.detail_memory_desc),
                                                position = "MIDDLE",
                                                trailing = {
                                                    HapticSwitch(
                                                        checked = true,
                                                        onCheckedChange = {},
                                                        enabled = false
                                                    )
                                                }
                                            )
                                        }
                                        AnimatedVisibility(visible = assistant.enableDetailMemory) {
                                            Surface(
                                                color = groupContainerColor(),
                                                shape = groupedShape(ItemPosition.LAST)
                                            ) {
                                                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                                    Text(
                                                        text = stringResource(R.string.detail_memory_hint),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(bottom = 8.dp)
                                                    )
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(
                                                            text = stringResource(R.string.detail_memory_threshold),
                                                            style = MaterialTheme.typography.titleSmall
                                                        )
                                                        Text(
                                                            text = localDetailThreshold.toInt().toString(),
                                                            style = MaterialTheme.typography.labelLarge,
                                                            color = MaterialTheme.colorScheme.primary
                                                        )
                                                    }
                                                    Slider(
                                                        value = localDetailThreshold,
                                                        onValueChange = {
                                                            if (it != localDetailThreshold) {
                                                                localDetailThreshold =
                                                                    it;                                                        }
                                                        },
                                                        onValueChangeFinished = {
                                                            onUpdateAssistant(
                                                                assistant.copy(
                                                                    detailMemoryThreshold = localDetailThreshold.toInt()
                                                                )
                                                            )
                                                        },
                                                        valueRange = 10f..50f, steps = 3
                                                    )

                                                    Spacer(Modifier.height(8.dp))

                                                    if (isArchivingL1) {
                                                        Row(
                                                            modifier = Modifier.fillMaxWidth(),
                                                            horizontalArrangement = Arrangement.Center,
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            InlineSpinner(size = 16.dp, strokeWidth = 2.dp)
                                                            Spacer(Modifier.width(8.dp))
                                                            Text(stringResource(R.string.manual_archive_l1_loading), style = MaterialTheme.typography.bodySmall)
                                                        }
                                                    } else {
                                                        Button(
                                                            onClick = { assistantDetailVM.performManualL1Archive() },
                                                            modifier = Modifier.fillMaxWidth(),
                                                            shape = MaterialTheme.shapes.medium
                                                        ) {
                                                            Icon(Icons.Rounded.Inventory, null, modifier = Modifier.size(18.dp))
                                                            Spacer(Modifier.width(8.dp))
                                                            Text(stringResource(R.string.manual_archive_l1))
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
                }
            }
        }

        if (section == AssistantMemorySection.SETTINGS) {
            item {
                AnimatedVisibility(
                    visible = assistant.enableMemory && assistant.useRagMemoryRetrieval,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        SettingsGroupHeader(title = stringResource(R.string.rag_settings_group))
                        RagSettingsCard(assistant = assistant, onUpdateAssistant = onUpdateAssistant)
                    }
                }
            }
        }

        if (section == AssistantMemorySection.MASTER) {
            item {
                AnimatedVisibility(
                    visible = assistant.enableMemory,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        SettingsGroupHeader(title = stringResource(R.string.assistant_memory_group_master))
                        MasterMemoryCard(
                            assistant = assistant,
                            onUpdateAssistant = onUpdateAssistant,
                            onConsolidate = {
                                assistantDetailVM.runManualConsolidation(
                                    consolidateEpisodes = false,
                                    updateMaster = true
                                )
                            }
                        )
                    }
                }
            }
        }

        if (section == AssistantMemorySection.MANAGE) {
            item {
                AnimatedVisibility(
                    visible = assistant.enableMemory,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    MemoryStatisticsCard(
                        assistant = assistant,
                        memories = memories,
                        estimatedMemoryCapacity = estimatedMemoryCapacity
                    )
                }
            }
        }

        if (section == AssistantMemorySection.MANAGE) {
            item {
                AnimatedVisibility(
                    visible = assistant.enableMemory,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    ManageMemoriesSection(
                        memories = memories,
                        assistant = assistant,
                        onAddMemory = { memoryDialogState.open(AssistantMemory(0, "")) },
                        onEditMemory = { memoryDialogState.open(it) },
                        onSearchQueryChange = { assistantDetailVM.updateMemorySearchQuery(it) },
                        onDeleteMemory = onDeleteMemory,
                        onRegenerateSegment = onRegenerateSegment,
                        isRegeneratingSegment = isRegeneratingSegment,
                        onRegenerateEmbeddings = onRegenerateEmbeddings,
                        onOptimizeMemories = { assistantDetailVM.optimizeMemories() },
                        needsEmbeddingRegeneration = needsEmbeddingRegeneration,
                        memorySearchQuery = memorySearchQuery,
                        currentEmbeddingModelId = currentEmbeddingModelId,
                        showMemoryTypes = true,
                        initialMemoryTab = initialMemoryTab,
                        scrollToMemoryId = scrollToMemoryId
                    )
                }
            }
        }

        // 记忆调试器：从「记忆设置」移到「记忆管理」区块末尾（2026-12），与已存储的记忆片段放在一起
        // 显示条件：只要开启记忆且注入了检索测试函数就显示，按用户当前选择的检索模式（BASIC/KEYWORD/SEMANTIC/HYBRID）实测
        if (section == AssistantMemorySection.MANAGE) {
            item {
                AnimatedVisibility(
                    visible = assistant.enableMemory && onTestRetrieval != null,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    if (onTestRetrieval != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            SettingsGroupHeader(title = stringResource(R.string.memory_debugger_group))
                            MemoryDebugger(onTestRetrieval = onTestRetrieval, retrievalResults = retrievalResults)
                        }
                    }
                }
            }
        }
    }
        // 记忆优化（分组处理阶段）：阻塞式加载蒙板，使用 common 模块统一加载样式，并展示分组处理进度
        FullscreenLoadingOverlay(
            visible = showOptimizeOverlay,
            icon = Icons.Rounded.CleanHands,
            hint = optimizeHint
        )
        // 重新生成片段记忆时阻塞式加载蒙板，避免用户中途离开导致请求异常
        FullscreenLoadingOverlay(
            visible = isRegeneratingSegment,
            icon = Icons.Rounded.Refresh,
            hint = stringResource(R.string.segment_regenerating_hint)
        )
        // 取消按钮：叠在加载蒙板之上，允许用户手动终止生成
        AnimatedVisibility(
            visible = isRegeneratingSegment,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 48.dp)
        ) {
            TextButton(onClick = { assistantDetailVM.cancelSegmentRegeneration() }) {
                Text(stringResource(R.string.assistant_page_cancel))
            }
        }
    }
}

/** 关系档案管理 / 记忆管理在记忆功能未开启时的占位：说明原因并提供前往记忆设置的入口 */
@Composable
private fun MemorySectionDisabledPlaceholder(text: String, onGoToSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 48.dp, start = 24.dp, end = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Button(
            onClick = onGoToSettings,
            shape = MaterialTheme.shapes.medium
        ) {
            Text(stringResource(R.string.assistant_memory_section_go_settings))
        }
    }
}

@Composable
private fun SettingsGroupHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)
    )
}

@Composable
private fun MemorySettingsItem(
    title: String,
    subtitle: String? = null,
    position: String = "MIDDLE", // ONLY, FIRST, MIDDLE, LAST
    trailing: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.98f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "scale"
    )

    val topCorner by animateDpAsState(
        targetValue = when (position) {
            "ONLY", "FIRST" -> 24.dp
            else -> 10.dp
        },
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 200f),
        label = "topCorner"
    )
    val bottomCorner by animateDpAsState(
        targetValue = when (position) {
            "ONLY", "LAST" -> 24.dp
            else -> 10.dp
        },
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 200f),
        label = "bottomCorner"
    )

    Surface(
        onClick = {
            if (onClick != null) {
                onClick()
            }
        },
        enabled = onClick != null,
        color = groupContainerColor(),
        shape = RoundedCornerShape(
            topStart = topCorner,
            topEnd = topCorner,
            bottomStart = bottomCorner,
            bottomEnd = bottomCorner
        ),
        interactionSource = interactionSource,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (trailing != null) {
                trailing()
            }
        }
    }
}

@Composable
private fun MemoryModeIndicator(mode: MemoryMode) {
    val backgroundColor by animateColorAsState(
        targetValue = if (mode == MemoryMode.OFF)
            groupContainerColor()
        else
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f),
        animationSpec = spring(),
        label = "modeColor"
    )

    Surface(
        shape = AppShapes.CardMedium,
        color = backgroundColor,
        modifier = Modifier.animateContentSize()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Psychology,
                contentDescription = null,
                tint = if (mode == MemoryMode.OFF)
                    MaterialTheme.colorScheme.onSurfaceVariant
                else
                    MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Column {
                AnimatedContent(
                    targetState = mode.displayNameRes,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "modeName"
                ) { nameRes ->
                    Text(
                        text = stringResource(R.string.memory_mode_label, stringResource(nameRes)),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                }
                AnimatedContent(
                    targetState = mode.descriptionRes,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                    label = "modeDesc"
                ) { descRes ->
                    Text(
                        text = stringResource(descRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun RagSettingsCard(
    assistant: Assistant,
    onUpdateAssistant: (Assistant) -> Unit
) {
    var localLimit by remember(assistant.ragLimit) {
        mutableFloatStateOf(assistant.ragLimit.toFloat())
    }
    var localThreshold by remember(assistant.ragSimilarityThreshold) {
        mutableFloatStateOf(assistant.ragSimilarityThreshold)
    }

    Column(
        modifier = Modifier.clip(AppShapes.CardMedium),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Surface(
            color = groupContainerColor(),
            shape = groupedShape(ItemPosition.FIRST)
        ) {
            Column {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.rag_limit_title), style = MaterialTheme.typography.titleMedium)
                        Text(text = localLimit.toInt().toString(), color = MaterialTheme.colorScheme.primary)
                    }
                    Slider(
                        value = localLimit,
                        onValueChange = {
                            if (it != localLimit) {
                                localLimit = it
                            }
                        },
                        onValueChangeFinished = {
                            onUpdateAssistant(assistant.copy(ragLimit = localLimit.toInt()))
                        },
                        valueRange = 0f..10f,
                        steps = 10
                    )
                }

                AnimatedVisibility(
                    visible = true,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                stringResource(R.string.assistant_memory_similarity_threshold_title),
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = String.format("%.2f", localThreshold),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Slider(
                            value = localThreshold,
                            onValueChange = { newValue ->
                                if (newValue != localThreshold) {
                                    localThreshold = newValue
                                }
                            },
                            onValueChangeFinished = {
                                onUpdateAssistant(assistant.copy(ragSimilarityThreshold = localThreshold))
                            },
                            valueRange = 0f..1f,
                            steps = 19,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                stringResource(R.string.similarity_all) + " (0.0)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                stringResource(R.string.similarity_exact) + " (1.0)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MasterMemoryCard(
    assistant: Assistant,
    onUpdateAssistant: (Assistant) -> Unit,
    onConsolidate: () -> Unit
) {
    var showBackupDialog by remember { mutableStateOf(false) }
    var showPromptEditor by remember { mutableStateOf(false) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    if (showBackupDialog) {
        ConfirmDialog(
            onDismissRequest = { showBackupDialog = false },
            title = stringResource(R.string.master_memory_backup_title),
            text = stringResource(R.string.master_memory_backup_message),
            confirmText = stringResource(R.string.master_memory_backup_confirm),
            dismissText = stringResource(R.string.assistant_page_cancel),
            onConfirm = {
                showBackupDialog = false
                if (assistant.masterMemoryContent.isNotBlank()) {
                    scope.launch {
                        clipboard.setClipEntry(
                            ClipEntry(
                                ClipData.newPlainText(
                                    "Master Memory",
                                    assistant.masterMemoryContent
                                )
                            )
                        )
                    }
                }
                onConsolidate()
            }
        )
    }

    if (showPromptEditor) {
        MasterMemoryPromptEditorDialog(
            assistant = assistant,
            onDismiss = { showPromptEditor = false },
            onUpdateAssistant = onUpdateAssistant
        )
    }

    Column(
        modifier = Modifier.clip(AppShapes.CardMedium),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Surface(
            color = groupContainerColor(),
            shape = if (assistant.enableMasterMemory)
                groupedShape(ItemPosition.FIRST)
            else
                AppShapes.CardMedium
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Icon(Icons.Rounded.AutoStories, null, tint = MaterialTheme.colorScheme.primary)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.assistant_memory_enable_master_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = stringResource(R.string.assistant_memory_enable_master_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // 对所有模式下的用户展示最近更新时间
                        if (assistant.enableMasterMemory && assistant.lastMasterMemoryUpdate > 0) {
                            val time = java.time.Instant.ofEpochMilli(assistant.lastMasterMemoryUpdate)
                                .atZone(java.time.ZoneId.systemDefault())
                                .toLocalDateTime()
                                .toLocalString()
                            Text(
                                text = stringResource(R.string.assistant_memory_master_last_update, time),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                    }
                    // 关系档案生成提示词设置入口
                    if (assistant.enableMasterMemory) {
                        IconButton(
                            onClick = { showPromptEditor = true },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Tune,
                                contentDescription = stringResource(R.string.assistant_memory_master_prompt_title),
                                modifier = Modifier.size(20.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    HapticSwitch(
                        checked = assistant.enableMasterMemory,
                        onCheckedChange = { onUpdateAssistant(assistant.copy(enableMasterMemory = it)) }
                    )
                }
            }
        }

        AnimatedVisibility(visible = assistant.enableMasterMemory) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // 关系档案内容默认展开，允许用户点击收起（2026-12 调整）
                var contentExpanded by remember { mutableStateOf(true) }

                Surface(
                    color = groupContainerColor(),
                    shape = AppShapes.ListItemSmall
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Rounded.HistoryEdu,
                                null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.tertiary
                            )
                            Text(
                                stringResource(R.string.assistant_memory_master_content_title),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { contentExpanded = !contentExpanded },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    if (contentExpanded) Icons.Rounded.ExpandLess
                                    else Icons.Rounded.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        AnimatedVisibility(visible = contentExpanded) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                DebouncedTextField(
                                    value = assistant.masterMemoryContent,
                                    onValueChange = { onUpdateAssistant(assistant.copy(masterMemoryContent = it)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    minLines = 3,
                                    maxLines = 10,
                                    stateKey = "master_content_${assistant.id}"
                                )

                                if (assistant.lastMasterMemoryUpdate <= 0) {
                                    Text(
                                        text = stringResource(R.string.assistant_memory_master_never_updated),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                Surface(
                    color = groupContainerColor(),
                    shape = RoundedCornerShape(
                        bottomStart = 24.dp,
                        bottomEnd = 24.dp,
                        topStart = 10.dp,
                        topEnd = 10.dp
                    )
                ) {
                    Box(modifier = Modifier.padding(16.dp)) {
                        Button(
                            onClick = {
                                if (assistant.masterMemoryContent.isNotBlank()) {
                                    showBackupDialog = true
                                } else {
                                    onConsolidate()
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Refresh, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.assistant_memory_update_masterfile))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MasterMemoryPromptEditorDialog(
    assistant: Assistant,
    onDismiss: () -> Unit,
    onUpdateAssistant: (Assistant) -> Unit
) {
    // 提示词编辑本地态：以 assistant.masterMemoryPrompt 为初值
    // 若为空，则用当前智能体对应的默认提示词预填，便于用户在默认基础上修改
    val defaultPrompt = remember(assistant.isMain) {
        getDefaultMasterMemoryPrompt(assistant.isMain)
    }
    val promptState = androidx.compose.runtime.key(assistant.id) {
        rememberTextFieldState(
            initialText = assistant.masterMemoryPrompt.ifBlank { defaultPrompt }
        )
    }
    // 状态徽标基于本地编辑态与默认值比较，便于用户实时感知
    val currentText = promptState.text.toString()
    val isUsingDefault = currentText == defaultPrompt

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = AppShapes.Dialog,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = {
            Text(stringResource(R.string.assistant_memory_master_prompt_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.assistant_memory_master_prompt_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // 主智能体专属提示：关系档案只记录关系，事实由其他模块承载
                if (assistant.isMain) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                        shape = AppShapes.ListItemSmall
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Info,
                                null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = stringResource(R.string.assistant_memory_master_prompt_main_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }
                }

                // 默认/自定义状态指示（基于本地编辑态）
                Text(
                    text = if (isUsingDefault)
                        stringResource(R.string.assistant_memory_master_prompt_status_default)
                    else
                        stringResource(R.string.assistant_memory_master_prompt_status_custom),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isUsingDefault)
                        MaterialTheme.colorScheme.primary
                    else
                        MaterialTheme.colorScheme.tertiary
                )

                OutlinedTextField(
                    state = promptState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 240.dp),
                    lineLimits = TextFieldLineLimits.MultiLine(
                        minHeightInLines = 8,
                        maxHeightInLines = 20
                    ),
                    textStyle = MaterialTheme.typography.bodySmall,
                )

                // 可用变量快捷插入
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.assistant_page_available_variables),
                        style = MaterialTheme.typography.labelSmall
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Tag(
                            onClick = { promptState.insertAtCursor("{{locale}}") }
                        ) {
                            Text(stringResource(R.string.assistant_memory_master_prompt_var_locale))
                            Text(": {{locale}}")
                        }
                        Tag(
                            onClick = { promptState.insertAtCursor("{{char}}") }
                        ) {
                            Text(stringResource(R.string.assistant_memory_master_prompt_var_char))
                            Text(": {{char}}")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                // 如果编辑后内容与默认提示词一致，则保存为空字符串，复用默认逻辑
                val toSave = if (currentText == defaultPrompt) "" else currentText
                onUpdateAssistant(assistant.copy(masterMemoryPrompt = toSave))
                onDismiss()
            }) {
                Text(stringResource(R.string.assistant_page_save))
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                // 恢复默认：仅重置本地编辑态，不立即写入；待用户点"保存"统一持久化
                TextButton(onClick = {
                    promptState.edit { replace(0, length, defaultPrompt) }
                }) {
                    Text(stringResource(R.string.assistant_memory_master_prompt_reset))
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.assistant_page_cancel))
                }
            }
        }
    )
}

@Composable
private fun MemoryStatisticsCard(
    assistant: Assistant,
    memories: List<AssistantMemory>,
    estimatedMemoryCapacity: Int
) {
    val coreMemories = memories.count { it.type == 0 }
    val episodicMemories = memories.count { it.type == 3 } // 改为统计 L1 (type=3)
    val withEmbeddings = memories.count { it.hasEmbedding }

    Surface(
        color = groupContainerColor(),
        shape = AppShapes.CardMedium
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = stringResource(R.string.memory_statistics),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                if (assistant.enableMemoryConsolidation) {
                    StatItem(
                        value = coreMemories.toString(),
                        label = stringResource(R.string.stat_core),
                        color = MaterialTheme.colorScheme.primary
                    )
                    StatItem(
                        value = episodicMemories.toString(),
                        label = stringResource(R.string.stat_episodic),
                        color = MaterialTheme.colorScheme.secondary
                    )
                } else {
                    StatItem(
                        value = memories.size.toString(),
                        label = stringResource(R.string.stat_total),
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                AnimatedVisibility(visible = assistant.useRagMemoryRetrieval) {
                    StatItem(
                        value = withEmbeddings.toString(),
                        label = stringResource(R.string.stat_embedded),
                        color = if (withEmbeddings < memories.size)
                            MaterialTheme.colorScheme.error
                        else
                            MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            AnimatedVisibility(visible = assistant.useRagMemoryRetrieval) {
                Text(
                    text = stringResource(R.string.estimated_capacity, estimatedMemoryCapacity),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

@Composable
private fun StatItem(
    value: String,
    label: String,
    color: Color
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = color
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ManageMemoriesSection(
    memories: List<AssistantMemory>,
    assistant: Assistant,
    onAddMemory: () -> Unit,
    onEditMemory: (AssistantMemory) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onDeleteMemory: (AssistantMemory) -> Unit,
    onRegenerateSegment: (AssistantMemory, String?) -> Unit,
    isRegeneratingSegment: Boolean,
    onRegenerateEmbeddings: (() -> Unit)?,
    onOptimizeMemories: () -> Unit,
    needsEmbeddingRegeneration: Boolean,
    memorySearchQuery: String,
    currentEmbeddingModelId: String,
    showMemoryTypes: Boolean,
    initialMemoryTab: Int? = null,
    scrollToMemoryId: Int? = null
) {
    var selectedTab by remember { mutableIntStateOf(initialMemoryTab ?: 0) }
    var sortOrder by remember { mutableStateOf(MemorySortOrder.NEWEST_FIRST) }
    var showSortMenu by remember { mutableStateOf(false) }

    // ✨ 核心优化 1：新增分页限制状态
    // 当切换 Tab 或搜索内容改变时，重置显示条数为 50
    var displayLimit by remember(selectedTab, memorySearchQuery, sortOrder) {
        mutableIntStateOf(50)
    }

    LaunchedEffect(initialMemoryTab) {
        if (initialMemoryTab != null) {
            selectedTab = initialMemoryTab
        }
    }

    LaunchedEffect(scrollToMemoryId, memories) {
        if (scrollToMemoryId != null && memories.isNotEmpty()) {
            val targetMemory = memories.find { it.id == scrollToMemoryId }
            if (targetMemory != null) {
                onEditMemory(targetMemory)
            }
        }
    }

    val coreMemories = memories.filter { it.type == 0 }
    val episodicMemories = memories.filter { it.type == 3 }

    // ✨ 核心优化 2：先计算出所有过滤后的记忆
    val allFilteredMemories = remember(memories, selectedTab, memorySearchQuery, sortOrder, showMemoryTypes) {
        val baseList = if (showMemoryTypes) {
            when (selectedTab) {
                0 -> coreMemories
                else -> episodicMemories
            }
        } else {
            memories
        }
        baseList.filter { memory ->
            memorySearchQuery.isBlank() || memory.content.contains(memorySearchQuery, ignoreCase = true)
        }.let { list ->
            when (sortOrder) {
                MemorySortOrder.NEWEST_FIRST -> list.sortedByDescending { it.timestamp }
                MemorySortOrder.OLDEST_FIRST -> list.sortedBy { it.timestamp }
                MemorySortOrder.ALPHABETICAL -> list.sortedBy { it.content.lowercase() }
            }
        }
    }

    // ✨ 核心优化 3：只截取当前限制的数量进行显示
    val displayMemories = remember(allFilteredMemories, displayLimit) {
        allFilteredMemories.take(displayLimit)
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // --- 头部工具栏（保持不变）---
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.assistant_page_manage_memory_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (selectedTab == 0) {
                    IconButton(onClick = onOptimizeMemories) {
                        Icon(
                            Icons.Rounded.CleanHands,
                            contentDescription = stringResource(R.string.memory_action_optimize)
                        )
                    }
                }

                Box {
                    IconButton(onClick = { showSortMenu = true }) {
                        Icon(Icons.Rounded.Sort, contentDescription = stringResource(R.string.memory_sort_button_desc))
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = AppShapes.ButtonSquared
                    ) {
                        MemorySortOrder.entries.forEach { order ->
                            DropdownMenuItem(
                                text = { Text(stringResource(order.displayNameRes)) },
                                onClick = {
                                    sortOrder = order
                                    showSortMenu = false
                                },
                                leadingIcon = {
                                    if (sortOrder == order) {
                                        Icon(Icons.Rounded.Checklist, null, tint = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            )
                        }
                    }
                }

                if (onRegenerateEmbeddings != null && assistant.useRagMemoryRetrieval && needsEmbeddingRegeneration) {
                    IconButton(onClick = onRegenerateEmbeddings) {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.memory_action_regenerate_embeddings)
                        )
                    }
                }
                IconButton(onClick = onAddMemory) {
                    Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.memory_action_add))
                }
            }
        }

        // --- Tab 栏（保持不变）---
        AnimatedVisibility(
            visible = showMemoryTypes,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            SettingsTabRow(
                tabs = listOf(
                    SettingsTabItem(
                        title = "${stringResource(R.string.stat_core)} (${coreMemories.size})",
                        icon = Icons.Rounded.AutoAwesome
                    ),
                    SettingsTabItem(
                        title = "${stringResource(R.string.stat_episodic)} (${episodicMemories.size})",
                        icon = Icons.Rounded.History
                    ),
                ),
                selectedTabIndex = selectedTab,
                onTabSelected = { selectedTab = it },
                modifier = Modifier.clip(AppShapes.ListItemSmall)
            )
        }

        // --- 搜索框（保持不变）---
        TextField(
            value = memorySearchQuery,
            onValueChange = onSearchQueryChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.search_memories)) },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            singleLine = true,
            shape = AppShapes.CardSmall,
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            )
        )

        // --- 列表部分 ---
        Column(
            modifier = Modifier
                .clip(AppShapes.CardMedium)
                .animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            displayMemories.forEachIndexed { index, memory ->
                key(memory.id) {
                    // ✨ 核心优化 4：动态计算圆角位置
                    val hasMore = allFilteredMemories.size > displayMemories.size
                    val position = when {
                        allFilteredMemories.size == 1 -> "ONLY"
                        index == 0 -> "FIRST"
                        // 如果后面还有“加载更多”按钮，当前这一项就不应该是 LAST 圆角
                        index == displayMemories.size - 1 && !hasMore -> "LAST"
                        else -> "MIDDLE"
                    }
                    MemoryItem(
                        memory = memory,
                        onEditMemory = onEditMemory,
                        onDeleteMemory = onDeleteMemory,
                        onRegenerateSegment = onRegenerateSegment,
                        isRegeneratingSegment = isRegeneratingSegment,
                        useRagMemoryRetrieval = assistant.useRagMemoryRetrieval,
                        currentEmbeddingModelId = currentEmbeddingModelId,
                        showType = showMemoryTypes,
                        position = position
                    )
                }
            }

            if (displayMemories.isEmpty()) {
                Surface(
                    color = groupContainerColor(),
                    shape = AppShapes.CardMedium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (memorySearchQuery.isBlank()) stringResource(R.string.no_memories_yet) else stringResource(
                            R.string.no_matching_memories
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp)
                    )
                }
            }

            // ✨ 核心优化 5：新增“加载更多”按钮
            if (allFilteredMemories.size > displayMemories.size) {
                Surface(
                    onClick = { displayLimit += 100 }, // 每次加载 100 条
                    color = groupContainerColor(),
                    shape = RoundedCornerShape(
                        bottomStart = 24.dp,
                        bottomEnd = 24.dp,
                        topStart = 10.dp,
                        topEnd = 10.dp
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(
                        modifier = Modifier.padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "查看更多 (${allFilteredMemories.size - displayMemories.size})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryItem(
    memory: AssistantMemory,
    onEditMemory: (AssistantMemory) -> Unit,
    onDeleteMemory: (AssistantMemory) -> Unit,
    onRegenerateSegment: (AssistantMemory, String?) -> Unit,
    isRegeneratingSegment: Boolean,
    useRagMemoryRetrieval: Boolean = false,
    currentEmbeddingModelId: String = "",
    showType: Boolean = false,
    position: String = "MIDDLE"
) {
    var showDeleteConfirmation by remember { mutableStateOf(false) }
    var showRegenerateDialog by remember { mutableStateOf(false) }
    var regenerateRequirement by remember { mutableStateOf("") }
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.98f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = 400f),
        label = "scale"
    )

    val topCorner = when (position) {
        "ONLY", "FIRST" -> 24.dp
        else -> 10.dp
    }

    val bottomCorner = when (position) {
        "ONLY", "LAST" -> 24.dp
        else -> 10.dp
    }

    if (showDeleteConfirmation) {
        val deleteConfirmText = stringResource(R.string.delete_memory_confirmation) + "\n\n\"${memory.content.take(100)}${if (memory.content.length > 100) "..." else ""}\""
        ConfirmDialog(
            onDismissRequest = { showDeleteConfirmation = false },
            title = stringResource(R.string.assistant_page_delete),
            text = deleteConfirmText,
            confirmText = stringResource(R.string.assistant_page_delete),
            dismissText = stringResource(R.string.assistant_page_cancel),
            dangerous = true,
            onConfirm = {
                showDeleteConfirmation = false
                onDeleteMemory(memory)
            }
        )
    }

    // 重新生成片段记忆的“优化记忆要求”对话框（仅片段记忆显示入口）
    // 确认后即关闭对话框，由 AssistantMemorySettings 顶层的 FullscreenLoadingOverlay 承担加载提示
    if (showRegenerateDialog) {
        InputDialog(
            onDismissRequest = { showRegenerateDialog = false },
            title = stringResource(R.string.memory_regenerate_requirement_title),
            value = regenerateRequirement,
            onValueChange = { regenerateRequirement = it },
            placeholder = stringResource(R.string.memory_regenerate_requirement_placeholder),
            confirmText = stringResource(R.string.regenerate_confirm),
            dismissText = stringResource(R.string.assistant_page_cancel),
            onConfirm = {
                val req = regenerateRequirement.ifBlank { null }
                showRegenerateDialog = false
                onRegenerateSegment(memory, req)
            }
        )
    }

    Surface(
        onClick = { onEditMemory(memory) },
        color = groupContainerColor(),
        shape = RoundedCornerShape(
            topStart = topCorner,
            topEnd = topCorner,
            bottomStart = bottomCorner,
            bottomEnd = bottomCorner
        ),
        interactionSource = interactionSource,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 顶部行：类型/嵌入徽章（左）+ 刷新/删除按钮（右上角）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showType) {
                        Surface(
                            color = if (memory.type == 0) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.extraSmall
                        ) {
                            Text(
                                text = if (memory.type == 0) {
                                    stringResource(R.string.memory_type_core)
                                } else if (memory.type == MemoryType.SEGMENT) {
                                    val label = stringResource(R.string.memory_type_episodic)
                                    if (BuildConfig.DEBUG) "$label${memory.id}" else label
                                } else {
                                    // 兜底显示
                                    "L${memory.type}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                color = if (memory.type == 0) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }

                    if (useRagMemoryRetrieval) {
                        when {
                            !memory.hasEmbedding -> {
                                // 完全没有向量 → 无嵌入（红色）
                                Tag(type = TagType.ERROR) {
                                    Text(text = stringResource(R.string.no_embedding))
                                }
                            }
                            memory.embeddingModelId != null
                                && memory.embeddingModelId != currentEmbeddingModelId -> {
                                // 有向量但生成模型≠当前嵌入模型 → 待重新嵌入（橙色）
                                Tag(type = TagType.WARNING) {
                                    Text(text = "待重新嵌入")
                                }
                            }
                        }
                    }
                }

                // 刷新按钮（仅片段记忆），缩小尺寸以贴合日记卡片风格
                if (memory.type == MemoryType.SEGMENT) {
                    IconButton(
                        onClick = {
                            regenerateRequirement = ""
                            showRegenerateDialog = true
                        },
                        enabled = !isRegeneratingSegment,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Refresh,
                            stringResource(R.string.memory_action_regenerate_segment),
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                // 删除按钮（红色），仅 L1 片段与 Core 记忆可删
                if (memory.type == 0 || memory.type == MemoryType.SEGMENT) {
                    IconButton(
                        onClick = {
                            showDeleteConfirmation = true
                        },
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Delete,
                            stringResource(R.string.assistant_page_delete),
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                        )
                    }
                }
            }

            Text(
                text = memory.content,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium
            )

            // 底部右下角：该片段/核心记忆的生成时间
            if (memory.timestamp > 0) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    Text(
                        text = java.time.Instant.ofEpochMilli(memory.timestamp)
                            .atZone(java.time.ZoneId.systemDefault())
                            .toLocalDateTime()
                            .toLocalString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                    )
                }
            }
        }
    }
}

@Composable
private fun MemoryDebugger(
    onTestRetrieval: (String) -> Unit,
    retrievalResults: List<Pair<AssistantMemory, Float>>
) {
    val (query, setQuery) = remember { mutableStateOf("") }

    Surface(
        color = groupContainerColor(),
        shape = AppShapes.CardMedium
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.rag_debugger_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextField(
                    value = query,
                    onValueChange = setQuery,
                    placeholder = { Text(stringResource(R.string.test_query_placeholder)) },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = AppShapes.ListItemSmall,
                    colors = TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent
                    )
                )
                Button(
                    onClick = { onTestRetrieval(query) },
                    enabled = query.isNotBlank()
                ) {
                    Text(stringResource(R.string.test_button))
                }
            }

            AnimatedVisibility(
                visible = retrievalResults.isNotEmpty(),
                enter = fadeIn() + expandVertically()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.retrieval_results_count, retrievalResults.size),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                    retrievalResults.forEachIndexed { index, (memory, score) ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            shape = AppShapes.ListItemSmall
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        "#${index + 1}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        stringResource(R.string.retrieval_score, String.format("%.4f", score)),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (score >= 0.5f) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = memory.content,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FormItem(
    leading: (@Composable () -> Unit)? = null,
    label: @Composable () -> Unit,
    description: (@Composable () -> Unit)? = null,
    tail: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (leading != null) { // 渲染前置图标
            leading()
        }
        Column(modifier = Modifier.weight(1f)) {
            Box {
                val style = MaterialTheme.typography.titleMedium
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalTextStyle provides style
                ) {
                    label()
                }
            }
            if (description != null) {
                Box(modifier = Modifier.padding(top = 2.dp)) {
                    val style =
                        MaterialTheme.typography.bodySmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.material3.LocalTextStyle provides style
                    ) {
                        description()
                    }
                }
            }
        }
        if (tail != null) {
            tail()
        }
    }
}
