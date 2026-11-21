package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.ui.theme.sheetNestedItemColor

/**
 * 「标题 + 搜索 + 预设列表」添加服务弹层（Phase 2.2 抽取）。
 *
 * 收敛自 Provider / TTS / Search 三套逐行复制的「添加服务」弹层：
 * 统一 High 容器 + BottomSheet 形状 + 组位形状 + 弹层嵌套项色（K5）。
 * 预设项内容由调用方通过图标/标题/副标题/尾槽注入，保持各页原有信息结构。
 *
 * @param presets 全量预设（搜索过滤在组件内部完成）
 * @param matchesQuery 搜索匹配规则（各页字段不同）
 * @param key 列表项稳定 key
 * @param header 列表顶部附加内容（如 Provider 的「自定义提供商」卡）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> PresetPickerSheet(
    title: String,
    searchPlaceholder: String,
    presets: List<T>,
    onSelect: (T) -> Unit,
    onDismissRequest: () -> Unit,
    matchesQuery: (T, String) -> Boolean,
    key: (T) -> Any,
    itemTitle: (T) -> String,
    itemDescription: @Composable (T) -> String,
    itemIcon: @Composable (T) -> Unit,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    itemTrailing: (@Composable (T) -> Unit)? = null,
) {
    var searchQuery by remember { mutableStateOf("") }
    val bottomSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    val filteredPresets = remember(presets, searchQuery) {
        if (searchQuery.isBlank()) {
            presets
        } else {
            presets.filter { matchesQuery(it, searchQuery) }
        }
    }

    ModalBottomSheet(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = AppShapes.BottomSheet,
        onDismissRequest = onDismissRequest,
        sheetState = bottomSheetState,
        sheetGesturesEnabled = false,
        dragHandle = {
            IconButton(
                onClick = {
                    scope.launch {
                        bottomSheetState.hide()
                        onDismissRequest()
                    }
                }
            ) {
                Icon(Icons.Rounded.KeyboardArrowDown, null)
            }
        }
    ) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .fillMaxHeight(0.85f)
                .clipToBounds()
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
            )

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text(searchPlaceholder) },
                modifier = Modifier.fillMaxWidth(),
                shape = AppShapes.SearchField,
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear")
                        }
                    }
                } else null
            )

            Spacer(modifier = Modifier.height(16.dp))

            CompositionLocalProvider(
                LocalOverscrollFactory provides null
            ) {
                val lazyListState = rememberLazyListState()
                // 消费滚动事件，防止列表滚动时把弹层拖下去
                val nestedScrollConnection = remember {
                    object : NestedScrollConnection {
                        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                            return Offset.Zero
                        }
                    }
                }
                LazyColumn(
                    state = lazyListState,
                    modifier = Modifier
                        .weight(1f)
                        .clipToBounds()
                        .nestedScroll(nestedScrollConnection),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(bottom = 16.dp)
                ) {
                    if (header != null) {
                        item {
                            header.invoke()
                        }
                    }

                    itemsIndexed(filteredPresets, key = { _, preset -> key(preset) }) { index, preset ->
                        val position = when {
                            filteredPresets.size == 1 -> ItemPosition.ONLY
                            index == 0 -> ItemPosition.FIRST
                            index == filteredPresets.lastIndex -> ItemPosition.LAST
                            else -> ItemPosition.MIDDLE
                        }

                        Surface(
                            onClick = { onSelect(preset) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = groupedShape(position),
                            color = sheetNestedItemColor()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                itemIcon(preset)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = itemTitle(preset),
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = itemDescription(preset),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                itemTrailing?.invoke(preset)
                            }
                        }
                    }

                    item {
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }
        }
    }
}
