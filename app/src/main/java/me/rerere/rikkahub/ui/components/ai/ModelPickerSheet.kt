package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastFilter
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.registry.ModelRegistry
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.ModelIcon
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.ui.theme.groupContainerColor

/**
 * 模型选择弹窗（Phase 2.7 抽取，合并 ProviderDetailPage 内两套近同构实现）。
 *
 * 共用部分：模型列表卡（图标 + modelId + 模态/能力标签 + 添加/移除按钮）、全选/反选、
 * 底部筛选框、空态（按是否有 API Key 区分文案）。
 * 差异由调用方注入：[enrich] 用于批量添加时补齐模型注册表元数据，
 * [extraMetadata] 追加页面特有的能力标签，[selectedIcon] 区分已选态图标。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    models: List<Model>,
    selectedModels: List<Model>,
    parentProvider: ProviderSetting,
    onDismissRequest: () -> Unit,
    onModelSelected: (Model) -> Unit,
    onModelRemoved: (Model) -> Unit,
    onModelsSelected: (List<Model>) -> Unit,
    onModelsDeselected: (List<Model>) -> Unit,
    enrich: (Model) -> Model,
    modifier: Modifier = Modifier,
    selectedIcon: ImageVector = Icons.Rounded.Close,
    extraMetadata: (@Composable (Model) -> Unit)? = null,
) {
    var filterText by remember { mutableStateOf("") }
    val filterKeywords = filterText.split(" ").filter { it.isNotBlank() }
    val filteredModels = models.fastFilter {
        if (filterKeywords.isEmpty()) {
            true
        } else {
            filterKeywords.all { keyword ->
                it.modelId.contains(keyword, ignoreCase = true) ||
                    it.displayName.contains(keyword, ignoreCase = true)
            }
        }
    }

    ModalBottomSheet(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = AppShapes.BottomSheet,
        onDismissRequest = onDismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .height(500.dp)
                .padding(8.dp)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Select All / Deselect All - show only one based on selection state
            val allFilteredSelected = filteredModels.isNotEmpty() && filteredModels.all { model ->
                selectedModels.any { it.modelId == model.modelId }
            }

            if (allFilteredSelected) {
                TextButton(onClick = {
                    val modelsToRemove = filteredModels.mapNotNull { model ->
                        selectedModels.firstOrNull { it.modelId == model.modelId }
                    }
                    if (modelsToRemove.isNotEmpty()) {
                        onModelsDeselected(modelsToRemove)
                    }
                }) {
                    Text(stringResource(R.string.deselect_all))
                }
            } else {
                TextButton(onClick = {
                    val modelsToAdd = filteredModels
                        .filter { model -> !selectedModels.any { it.modelId == model.modelId } }
                        .map(enrich)
                    if (modelsToAdd.isNotEmpty()) {
                        onModelsSelected(modelsToAdd)
                    }
                }) {
                    Text(stringResource(R.string.select_all))
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                if (filteredModels.isEmpty()) {
                    item {
                        val hasApiKey = when (parentProvider) {
                            is ProviderSetting.OpenAI -> parentProvider.apiKey.isNotBlank()
                            is ProviderSetting.Google -> parentProvider.apiKey.isNotBlank()
                            is ProviderSetting.Claude -> parentProvider.apiKey.isNotBlank()
                            else -> false
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 48.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = stringResource(
                                    if (hasApiKey) R.string.setting_provider_page_no_models_with_api_key
                                    else R.string.setting_provider_page_no_models_no_api_key
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )
                        }
                    }
                }

                items(filteredModels) { model ->
                    val isSelected = selectedModels.any { it.modelId == model.modelId }
                    Card(
                        shape = AppShapes.CardLarge,
                        colors = CardDefaults.cardColors(
                            containerColor = groupContainerColor()
                        )
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                        ) {
                            ModelIcon(
                                model = model,
                                provider = parentProvider,
                                modifier = Modifier.size(32.dp)
                            )
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = model.modelId,
                                    style = MaterialTheme.typography.titleSmall,
                                )

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    val modelMeta = remember(model) { enrich(model) }
                                    ModelModalityTag(model = modelMeta)
                                    extraMetadata?.invoke(modelMeta)
                                }
                            }
                            IconButton(
                                onClick = {
                                    if (isSelected) {
                                        onModelRemoved(model)
                                    } else {
                                        onModelSelected(model)
                                    }
                                }
                            ) {
                                if (isSelected) {
                                    Icon(selectedIcon, null, tint = MaterialTheme.colorScheme.primary)
                                } else {
                                    Icon(Icons.Rounded.Add, null)
                                }
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = filterText,
                onValueChange = { filterText = it },
                label = { Text(stringResource(R.string.setting_provider_page_filter_placeholder)) },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.setting_provider_page_filter_example)) },
            )
        }
    }
}
