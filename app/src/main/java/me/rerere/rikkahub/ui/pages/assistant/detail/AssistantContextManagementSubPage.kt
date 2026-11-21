package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.R
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.model.LocalToolOption
import me.rerere.rikkahub.ui.components.ui.HapticSwitch
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.ui.theme.groupContainerColor
import me.rerere.rikkahub.ui.pages.setting.components.SettingsGroup
import me.rerere.rikkahub.ui.pages.setting.components.SettingGroupItem
import kotlin.math.roundToInt

@Composable
fun AssistantContextManagementSubPage(
    assistant: Assistant,
    onUpdate: (Assistant) -> Unit,
    onNavigateToLorebooks: () -> Unit,
    onNavigateToModels: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(0.dp)
    ) {
        // ═══════════════════════════════════════════════════════════════════
        // USER PROFILE
        // ═══════════════════════════════════════════════════════════════════
        SettingsGroup(title = stringResource(R.string.setting_user_profile)) {
            SettingGroupItem(
                title = stringResource(R.string.assistant_memory_include_user_profile),
                subtitle = stringResource(R.string.assistant_memory_include_user_profile_desc),
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.AccountCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                trailing = {
                    HapticSwitch(
                        checked = assistant.includeUserProfile,
                        onCheckedChange = { enabled ->
                            onUpdate(assistant.copy(includeUserProfile = enabled))
                        }
                    )
                },
                onClick = {
                    onUpdate(assistant.copy(includeUserProfile = !assistant.includeUserProfile))
                }
            )

            // 时间观念
            SettingGroupItem(
                title = stringResource(R.string.local_tool_time_sense),
                subtitle = stringResource(R.string.local_tool_time_sense_desc),
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                trailing = {
                    HapticSwitch(
                        checked = assistant.localTools.contains(LocalToolOption.TimeSense),
                        onCheckedChange = { enabled ->
                            val newLocalTools = if (enabled) {
                                assistant.localTools + LocalToolOption.TimeSense
                            } else {
                                assistant.localTools - LocalToolOption.TimeSense
                            }
                            onUpdate(assistant.copy(localTools = newLocalTools))
                        }
                    )
                },
                onClick = {
                    val enabled = !assistant.localTools.contains(LocalToolOption.TimeSense)
                    val newLocalTools = if (enabled) {
                        assistant.localTools + LocalToolOption.TimeSense
                    } else {
                        assistant.localTools - LocalToolOption.TimeSense
                    }
                    onUpdate(assistant.copy(localTools = newLocalTools))
                }
            )
        }

        // ═══════════════════════════════════════════════════════════════════
        // LOREBOOKS
        // ═══════════════════════════════════════════════════════════════════
        SettingsGroup(title = stringResource(R.string.context_lorebooks_title)) {
            SettingGroupItem(
                title = stringResource(R.string.assistant_lorebooks_title),
                subtitle = stringResource(R.string.context_lorebooks_desc),
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Book,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                onClick = onNavigateToLorebooks
            )
        }

        // ═══════════════════════════════════════════════════════════════════
        // MESSAGE HISTORY & L1 MEMORY
        // ═══════════════════════════════════════════════════════════════════
        SettingsGroup(title = stringResource(R.string.context_message_history_title)) {
            val historyLimit = assistant.maxHistoryMessages ?: 0
            var sliderValue by remember(historyLimit) { mutableFloatStateOf(historyLimit.toFloat()) }

            SliderSettingCard(
                title = if (sliderValue.roundToInt() == 0) {
                    stringResource(R.string.context_max_messages_unlimited)
                } else {
                    stringResource(R.string.assistant_context_history_limit_title)
                },
                value = sliderValue,
                valueText = if (sliderValue.roundToInt() == 0) "" else stringResource(R.string.assistant_context_history_limit_value, sliderValue.roundToInt()),
                description = if (assistant.enableDetailMemory) {
                    stringResource(R.string.assistant_context_history_limit_desc)
                } else {
                    stringResource(R.string.context_max_messages_desc)
                },
                onValueChange = { sliderValue = it },
                onValueChangeFinished = {
                    val newValue = sliderValue.roundToInt()
                    onUpdate(assistant.copy(
                        maxHistoryMessages = if (newValue == 0) null else newValue
                    ))
                },
                valueRange = 0f..100f,
                steps = 99
            )

            val needsSummarizerWarning = assistant.enableDetailMemory && assistant.summarizerModelId == null
            AnimatedVisibility(
                visible = needsSummarizerWarning,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                SummarizerWarningBanner(onClick = onNavigateToModels)
            }

            // 🌟 上下文刷新开关 (控制片段注入)
            SettingGroupItem(
                title = stringResource(R.string.assistant_context_refresh_title),
                subtitle = stringResource(R.string.assistant_context_refresh_desc),
                trailing = {
                    HapticSwitch(
                        checked = assistant.enableContextRefresh,
                        onCheckedChange = { enabled ->
                            onUpdate(assistant.copy(enableContextRefresh = enabled))
                        }
                    )
                },
                onClick = {
                    onUpdate(assistant.copy(enableContextRefresh = !assistant.enableContextRefresh))
                }
            )

            // 🌟 片段数量滑块
            AnimatedVisibility(
                visible = assistant.enableContextRefresh,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                val tempLimit = assistant.maxTemporarySummariesToInclude
                var tempSliderValue by remember(tempLimit) { mutableFloatStateOf(tempLimit.toFloat()) }

                SliderSettingCard(
                    title = stringResource(R.string.assistant_context_episodic_limit_title),
                    value = tempSliderValue,
                    valueText = stringResource(R.string.assistant_context_episodic_limit_value, tempSliderValue.roundToInt()),
                    description = stringResource(R.string.assistant_context_episodic_limit_desc),
                    onValueChange = { tempSliderValue = it },
                    onValueChangeFinished = {
                        val newValue = tempSliderValue.roundToInt()
                        onUpdate(assistant.copy(maxTemporarySummariesToInclude = newValue))
                    },
                    valueRange = 0f..20f,
                    steps = 20
                )
            }
        }

        // ═══════════════════════════════════════════════════════════════════
        // DIARY (NEW SECTION)
        // ═══════════════════════════════════════════════════════════════════
        SettingsGroup(title = stringResource(R.string.discover_page_diary)) {
            // 开关：是否带入日记
            SettingGroupItem(
                title = stringResource(R.string.assistant_context_include_diary_title),
                subtitle = stringResource(R.string.assistant_context_include_diary_desc),
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.EditNote,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                trailing = {
                    HapticSwitch(
                        checked = assistant.includeDiariesInContext,
                        onCheckedChange = { enabled ->
                            onUpdate(assistant.copy(includeDiariesInContext = enabled))
                        }
                    )
                },
                onClick = {
                    onUpdate(assistant.copy(includeDiariesInContext = !assistant.includeDiariesInContext))
                }
            )

            // 🌟 日记篇数滑块
            AnimatedVisibility(
                visible = assistant.includeDiariesInContext,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically()
            ) {
                val diaryLimit = assistant.maxDiariesToInclude
                var diarySliderValue by remember(diaryLimit) { mutableFloatStateOf(diaryLimit.toFloat()) }

                SliderSettingCard(
                    title = stringResource(R.string.assistant_context_diaries_limit_title),
                    value = diarySliderValue,
                    valueText = stringResource(R.string.assistant_context_diaries_limit_value, diarySliderValue.roundToInt()),
                    description = stringResource(R.string.assistant_context_diaries_limit_desc),
                    onValueChange = { diarySliderValue = it },
                    onValueChangeFinished = {
                        val newValue = diarySliderValue.roundToInt()
                        onUpdate(assistant.copy(maxDiariesToInclude = newValue))
                    },
                    valueRange = 1f..10f,
                    steps = 9
                )
            }
        }

        // ═══════════════════════════════════════════════════════════════════
        // SEARCH RESULTS
        // ═══════════════════════════════════════════════════════════════════
        SettingsGroup(title = stringResource(R.string.context_search_results_title)) {
            val maxSearchResults = assistant.maxSearchResultsRetained ?: 0
            var searchSliderValue by remember(maxSearchResults) { mutableFloatStateOf(maxSearchResults.toFloat()) }

            SliderSettingCard(
                title = if (searchSliderValue.roundToInt() == 0) {
                    stringResource(R.string.context_max_search_results_unlimited)
                } else {
                    stringResource(R.string.context_max_search_results, searchSliderValue.roundToInt())
                },
                value = searchSliderValue,
                valueText = "",
                description = stringResource(R.string.context_max_search_results_desc),
                onValueChange = { searchSliderValue = it },
                onValueChangeFinished = {
                    val newValue = searchSliderValue.roundToInt()
                    onUpdate(assistant.copy(
                        maxSearchResultsRetained = if (newValue == 0) null else newValue
                    ))
                },
                valueRange = 0f..50f,
                steps = 49
            )
        }

        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun SummarizerWarningBanner(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.errorContainer,
        shape = AppShapes.ListItemSmall,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = stringResource(R.string.assistant_context_no_summarizer_warning),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
        }
    }
}

@Composable
// Phase 2.7: 唯一实现（AssistantToolsSubPage 同包复用；原两份逐行相同副本已合并）
internal fun SliderSettingCard(
    title: String,
    value: Float,
    valueText: String,
    description: String,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int
) {
    Surface(
        color = groupContainerColor(),
        shape = AppShapes.ListItemSmall,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (valueText.isNotEmpty()) {
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Slider(
                value = value,
                onValueChange = onValueChange,
                onValueChangeFinished = onValueChangeFinished,
                valueRange = valueRange,
                steps = steps
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
