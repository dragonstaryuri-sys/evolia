package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedField
import me.rerere.rikkahub.core.data.db.entity.ProfileHistoryEntity
import me.rerere.rikkahub.ui.pages.setting.components.FieldHistorySection
import me.rerere.rikkahub.ui.pages.setting.components.SettingsGroup
import me.rerere.rikkahub.ui.pages.setting.components.groupByField

// 保存状态槽固定高度：内容淡入淡出，高度不随状态变化，避免正文布局跳动
private val SAVE_STATE_SLOT_HEIGHT = 28.dp

@Composable
fun AssistantExtendedEditPage(
    vm: AssistantDetailVM
) {
    val editState by vm.extendedEditState.collectAsStateWithLifecycle()
    val saveState by vm.extendedSaveState.collectAsStateWithLifecycle()
    val assistantProfileHistory by vm.assistantProfileHistory.collectAsStateWithLifecycle()

    val draft = editState.draft
    val scrollState = rememberScrollState()

    // 把扁平的历史记录按 fieldKey 分组，便于每个字段下方独立渲染
    val historyByField = remember(assistantProfileHistory) { groupByField(assistantProfileHistory) }

    // 退出兜底：把防抖中尚未提交的修改交给应用级作用域完成保存（主保存机制是自动保存）
    DisposableEffect(vm) {
        onDispose {
            vm.flushPendingEdits()
        }
    }

    Scaffold { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .imePadding()
                .verticalScroll(scrollState)
        ) {
            // 轻量保存状态反馈（Idle 不展示）
            ExtendedSaveStateIndicator(
                saveState = saveState,
                onRetry = vm::retrySave
            )

            // ═══════════════════════════════════════════════════════════════════
            // 基本人格
            // ═══════════════════════════════════════════════════════════════════
            SettingsGroup(
                title = stringResource(R.string.assistant_extended_core_personality)
            ) {
                EditField(
                    label = stringResource(R.string.assistant_extended_personality),
                    value = draft?.personality.orEmpty(),
                    onValueChange = { vm.onFieldEdited(AssistantExtendedField.PERSONALITY, it) },
                    enabled = editState.loaded,
                    conflict = AssistantExtendedField.PERSONALITY in editState.conflictFields,
                    onAdoptExternal = { vm.adoptExternalValue(AssistantExtendedField.PERSONALITY) },
                    history = historyByField["personality"].orEmpty()
                )
                EditField(
                    label = stringResource(R.string.assistant_extended_interaction_habits),
                    value = draft?.interactionHabits.orEmpty(),
                    onValueChange = { vm.onFieldEdited(AssistantExtendedField.INTERACTION_HABITS, it) },
                    enabled = editState.loaded,
                    conflict = AssistantExtendedField.INTERACTION_HABITS in editState.conflictFields,
                    onAdoptExternal = { vm.adoptExternalValue(AssistantExtendedField.INTERACTION_HABITS) },
                    history = historyByField["interaction_habits"].orEmpty()
                )
                EditField(
                    label = stringResource(R.string.assistant_extended_relationships),
                    value = draft?.relationships.orEmpty(),
                    onValueChange = { vm.onFieldEdited(AssistantExtendedField.RELATIONSHIPS, it) },
                    enabled = editState.loaded,
                    conflict = AssistantExtendedField.RELATIONSHIPS in editState.conflictFields,
                    onAdoptExternal = { vm.adoptExternalValue(AssistantExtendedField.RELATIONSHIPS) },
                    history = historyByField["relationships"].orEmpty()
                )
            }

            // ═══════════════════════════════════════════════════════════════════
            // 外貌（自由文本，整合成一个字段便于 AI 更新）
            // ═══════════════════════════════════════════════════════════════════
            SettingsGroup(
                title = stringResource(R.string.assistant_extended_appearance)
            ) {
                EditField(
                    label = stringResource(R.string.assistant_extended_appearance),
                    value = draft?.appearance.orEmpty(),
                    onValueChange = { vm.onFieldEdited(AssistantExtendedField.APPEARANCE, it) },
                    enabled = editState.loaded,
                    conflict = AssistantExtendedField.APPEARANCE in editState.conflictFields,
                    onAdoptExternal = { vm.adoptExternalValue(AssistantExtendedField.APPEARANCE) },
                    history = historyByField["appearance"].orEmpty()
                )
            }

            // ═══════════════════════════════════════════════════════════════════
            // 喜好与禁忌
            // ═══════════════════════════════════════════════════════════════════
            SettingsGroup(
                title = stringResource(R.string.assistant_extended_life_habits)
            ) {
                EditField(
                    label = stringResource(R.string.assistant_extended_preferences),
                    value = draft?.preferences.orEmpty(),
                    onValueChange = { vm.onFieldEdited(AssistantExtendedField.PREFERENCES, it) },
                    enabled = editState.loaded,
                    conflict = AssistantExtendedField.PREFERENCES in editState.conflictFields,
                    onAdoptExternal = { vm.adoptExternalValue(AssistantExtendedField.PREFERENCES) },
                    history = historyByField["preferences"].orEmpty()
                )
                EditField(
                    label = stringResource(R.string.assistant_extended_diet),
                    value = draft?.diet.orEmpty(),
                    onValueChange = { vm.onFieldEdited(AssistantExtendedField.DIET, it) },
                    enabled = editState.loaded,
                    conflict = AssistantExtendedField.DIET in editState.conflictFields,
                    onAdoptExternal = { vm.adoptExternalValue(AssistantExtendedField.DIET) },
                    history = historyByField["diet"].orEmpty()
                )
                EditField(
                    label = stringResource(R.string.assistant_extended_taboos),
                    value = draft?.taboos.orEmpty(),
                    onValueChange = { vm.onFieldEdited(AssistantExtendedField.TABOOS, it) },
                    enabled = editState.loaded,
                    conflict = AssistantExtendedField.TABOOS in editState.conflictFields,
                    onAdoptExternal = { vm.adoptExternalValue(AssistantExtendedField.TABOOS) },
                    history = historyByField["taboos"].orEmpty()
                )
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

/**
 * 顶部保存状态槽：高度恒定（[SAVE_STATE_SLOT_HEIGHT]），状态切换只做内容淡入淡出。
 * 不用展开/收起动画——那会让下方输入框随每个保存批次先下移再回移
 * （真机反馈"输入完输入框下移一点又跳回"），状态出现与否不改变正文布局。
 */
@Composable
private fun ExtendedSaveStateIndicator(
    saveState: ExtendedSaveState,
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .height(SAVE_STATE_SLOT_HEIGHT)
    ) {
        AnimatedVisibility(
            visible = saveState != ExtendedSaveState.Idle,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Surface(
                color = when (saveState) {
                    ExtendedSaveState.Failed -> MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerLow
                },
                contentColor = when (saveState) {
                    ExtendedSaveState.Failed -> MaterialTheme.colorScheme.onErrorContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxSize()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    when (saveState) {
                        ExtendedSaveState.Idle -> Unit
                        ExtendedSaveState.Saving -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = stringResource(R.string.assistant_extended_save_saving),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        ExtendedSaveState.Saved -> {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = stringResource(R.string.assistant_extended_save_saved),
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        ExtendedSaveState.Failed -> {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = stringResource(R.string.assistant_extended_save_failed),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = stringResource(R.string.assistant_extended_save_retry),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .clip(MaterialTheme.shapes.small)
                                    .clickable(onClick = onRetry)
                                    .padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EditField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean = true,
    conflict: Boolean = false,
    onAdoptExternal: () -> Unit = {},
    history: List<ProfileHistoryEntity> = emptyList()
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 2,
            enabled = enabled
        )
        // 同字段外部冲突提示（不覆盖草稿，用户可继续编辑或采用 Agent 版本）
        AnimatedVisibility(visible = conflict) {
            Surface(
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = stringResource(R.string.assistant_extended_field_conflict),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onAdoptExternal) {
                        Text(
                            text = stringResource(R.string.assistant_extended_field_conflict_adopt),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }
        // 该字段的历史版本（默认收起，可展开复制旧值）
        FieldHistorySection(records = history)
    }
}

@Composable
private fun SliderField(label: String, value: Int, onValueChange: (Int) -> Unit) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(value.toString(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.toInt()) },
            valueRange = 0f..100f,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
