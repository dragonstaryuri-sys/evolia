package me.rerere.rikkahub.ui.components.chat

import android.net.Uri
import android.util.Log
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.activity.ActivityStatus
import me.rerere.ai.activity.AgentActivityType
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.common.JsonInstantPretty
import me.rerere.rikkahub.common.jsonPrimitiveOrNull
import me.rerere.rikkahub.core.data.db.entity.MemoryType
import me.rerere.rikkahub.core.data.repository.MemoryRepository
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import me.rerere.rikkahub.common.ui.components.InputDialog
import me.rerere.rikkahub.ui.theme.AppShapes
import org.koin.compose.koinInject

/**
 * An entry in the activity timeline.
 */
sealed interface TimelineEntry {
    val id: String

    /** Reasoning/thinking phase */
    data class Reasoning(
        override val id: String,
        val content: String,
        val durationMs: Long,
        val title: String? = null
    ) : TimelineEntry

    /** Tool call */
    data class ToolCall(
        override val id: String,
        val toolName: String,
        val displayName: String,
        val argumentsText: String,
        val resultText: String?,
        val argumentsJson: JsonElement? = null,
        val resultJson: JsonElement? = null,
        val isLoading: Boolean = false
    ) : TimelineEntry

    /** Memory-specific operation */
    data class MemoryAction(
        override val id: String,
        val toolName: String,
        val operation: MemoryOperation,
        val memoryId: Int?,
        val content: String?,
        val previousContent: String?,
        val memoryType: Int?,
        val timestamp: Long?,
        val isLoading: Boolean = false
    ) : TimelineEntry

    /** Reply segment (when model alternates between thinking and replying) */
    data class Reply(
        override val id: String,
        val preview: String
    ) : TimelineEntry

    /**
     * Harness / Provider 活动阶段（上下文整理、上下文压缩、等待模型响应、
     * 模型进度更新、组织最终回答等），由统一 ActivityEvent 转换而来。
     * 工具调用与思考内容已由 ToolCall / Reasoning 条目承载，此处不重复。
     *
     * @param phaseType 原 ActivityEvent 的活动类型，用于在 UI 层解析本地化阶段文案
     * @param title 数据层兜底标题（phaseType 无专属文案时显示）
     */
    data class Phase(
        override val id: String,
        val phaseType: AgentActivityType,
        val title: String,
        val detail: String?,
        val durationMs: Long,
        val status: ActivityStatus
    ) : TimelineEntry
}

enum class MemoryOperation {
    CREATE,
    EDIT,
    DELETE
}

private data class MemoryEditTarget(
    val id: Int,
    val content: String,
    val memoryType: Int? = null
)

private data class MemoryDeleteTarget(
    val id: Int,
    val content: String?,
    val memoryType: Int? = null
)

private const val TAG = "ActivityTimelineSheet"

/**
 * 时间线条目携带的 id 可能来自不同记忆层（core=memories 表 / segment=chat_segments 表，
 * 两表 id 空间独立），编辑/删除必须按 memoryType 路由到对应表，否则按 segment id 查
 * memories 表会得到 null（IllegalStateException: Memory not found）或覆盖错误记忆。
 * memoryType 为 null 的历史条目按 core 处理（与旧行为兼容）。
 */
private suspend fun MemoryRepository.updateRoutedMemoryContent(id: Int, memoryType: Int?, content: String) {
    if (memoryType == MemoryType.SEGMENT) {
        updateSegmentContent(id, content)
    } else {
        updateContent(id, content)
    }
}

private suspend fun MemoryRepository.deleteRoutedMemory(id: Int, memoryType: Int?) {
    if (memoryType == MemoryType.SEGMENT) {
        deleteSegment(id)
    } else {
        deleteMemory(id)
    }
}

/**
 * Get icon for a timeline entry type.
 */
private fun getTimelineIcon(entry: TimelineEntry): ImageVector {
    return when (entry) {
        is TimelineEntry.Reasoning -> Icons.Rounded.Lightbulb
        is TimelineEntry.ToolCall -> toolActivityIcon(entry.toolName)
        is TimelineEntry.MemoryAction -> when (entry.operation) {
            MemoryOperation.DELETE -> Icons.Rounded.BookmarkRemove
            else -> Icons.Rounded.Bookmark
        }
        is TimelineEntry.Reply -> Icons.Rounded.ChevronRight
        is TimelineEntry.Phase -> Icons.Rounded.Schedule
    }
}

/**
 * Get display label for a timeline entry.
 */
@Composable
private fun getTimelineLabel(entry: TimelineEntry): String {
    return when (entry) {
        is TimelineEntry.Reasoning -> entry.title ?: stringResource(R.string.chat_activity_reasoning)
        is TimelineEntry.ToolCall -> entry.displayName
        is TimelineEntry.MemoryAction -> when (entry.operation) {
            MemoryOperation.CREATE -> stringResource(R.string.chat_timeline_memory_created)
            MemoryOperation.EDIT -> stringResource(R.string.chat_timeline_memory_edited)
            MemoryOperation.DELETE -> stringResource(R.string.chat_timeline_memory_deleted)
        }
        is TimelineEntry.Reply -> stringResource(R.string.chat_timeline_reply)
        is TimelineEntry.Phase -> activityPhaseLabel(entry.phaseType) ?: entry.title
    }
}

@Composable
private fun getTimelineAccentColor(entry: TimelineEntry): Color {
    return when (entry) {
        is TimelineEntry.Reasoning -> MaterialTheme.colorScheme.tertiary
        is TimelineEntry.ToolCall -> MaterialTheme.colorScheme.secondary
        is TimelineEntry.MemoryAction -> MaterialTheme.colorScheme.primary
        is TimelineEntry.Reply -> MaterialTheme.colorScheme.onSurfaceVariant
        is TimelineEntry.Phase -> when (entry.status) {
            ActivityStatus.FAILED -> MaterialTheme.colorScheme.error
            ActivityStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.tertiary
        }
    }
}

/**
 * Format duration in a human-readable way.
 */
private fun formatDuration(ms: Long): String? {
    if (ms <= 0) return null
    val seconds = ms / 1000.0
    return if (seconds < 10) {
        String.format("%.1fs", seconds)
    } else {
        String.format("%.0fs", seconds)
    }
}

private fun entryMatchesType(entry: TimelineEntry, type: ActivityType): Boolean {
    return when (entry) {
        is TimelineEntry.Reasoning -> type == ActivityType.REASONING
        is TimelineEntry.ToolCall -> categorizeToolName(entry.toolName) == type
        is TimelineEntry.MemoryAction -> categorizeToolName(entry.toolName) == type
        else -> false
    }
}

/**
 * Activity timeline bottom sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityTimelineSheet(
    entries: List<TimelineEntry>,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    initialExpandedType: ActivityType? = null,
    assistantId: String? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    val listState = rememberLazyListState()
    val memoryRepo: MemoryRepository = koinInject()
    val scope = rememberCoroutineScope()

    var expandedEntryIds by remember { mutableStateOf(setOf<String>()) }
    var editTarget by remember { mutableStateOf<MemoryEditTarget?>(null) }
    var deleteTarget by remember { mutableStateOf<MemoryDeleteTarget?>(null) }
    var deletedMemoryIds by remember { mutableStateOf(setOf<Int>()) }

    // 初始定位（展开 + 滚动到目标条目）只执行一次。
    // 思考流式期间 entries 每个 chunk 都重建，若把滚动放在 entries-keyed 的 effect 里，
    // animateScrollToItem 会在每次内容更新时重新执行，把用户正在阅读的位置反复拽回目标条目。
    var initialStateApplied by remember { mutableStateOf(false) }
    // 用户手动拖动过列表后，永久停止自动滚动，保持用户的阅读位置不被流式更新破坏
    var userScrolled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                userScrolled = true
            }
        }
    }

    LaunchedEffect(entries, initialExpandedType) {
        val memoryActions = entries.filterIsInstance<TimelineEntry.MemoryAction>()
            .filter { it.memoryId != null }
        deletedMemoryIds = if (memoryActions.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                memoryActions
                    .mapNotNull { action ->
                        val id = action.memoryId ?: return@mapNotNull null
                        // 与 updateRoutedMemoryContent 同规则：segment 条目查 chat_segments 表
                        val exists = if (action.memoryType == MemoryType.SEGMENT) {
                            memoryRepo.getSegmentById(id) != null
                        } else {
                            memoryRepo.getMemoryById(id) != null
                        }
                        if (exists) null else id
                    }
                    .toSet()
            }
        } else {
            emptySet()
        }

        // 展开状态与初始滚动只在首次执行，避免流式更新重置用户手动展开/收起与滚动位置
        if (initialStateApplied) return@LaunchedEffect
        initialStateApplied = true

        val initialIds = if (initialExpandedType != null) {
            entries.filter { entryMatchesType(it, initialExpandedType) }
                .map { it.id }
                .toSet()
        } else {
            emptySet()
        }
        expandedEntryIds = initialIds

        val index = if (initialExpandedType != null) {
            entries.indexOfFirst { entryMatchesType(it, initialExpandedType) }
        } else {
            -1
        }
        if (index >= 0 && !userScrolled) {
            listState.animateScrollToItem(index)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = AppShapes.BottomSheet,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 32.dp)
        ) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.chat_timeline_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                if (entries.isNotEmpty()) {
                    Text(
                        text = "${entries.size}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (entries.isEmpty()) {
                Text(
                    text = stringResource(R.string.chat_timeline_no_activity),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(
                        items = entries,
                        key = { _, entry -> entry.id }
                    ) { index, entry ->
                        TimelineEntryItem(
                            entry = entry,
                            expanded = expandedEntryIds.contains(entry.id),
                            onToggleExpanded = {
                                expandedEntryIds = if (expandedEntryIds.contains(entry.id)) {
                                    expandedEntryIds - entry.id
                                } else {
                                    expandedEntryIds + entry.id
                                }
                            },
                            isLast = index == entries.lastIndex,
                            isLocallyDeleted = entry is TimelineEntry.MemoryAction &&
                                entry.memoryId != null &&
                                deletedMemoryIds.contains(entry.memoryId),
                            onEditMemory = { id, content, type ->
                                editTarget = MemoryEditTarget(id, content, type)
                            },
                            onDeleteMemory = { id, content, type ->
                                deleteTarget = MemoryDeleteTarget(id, content, type)
                            },
                            onRestoreMemory = { content ->
                                if (assistantId == null) return@TimelineEntryItem
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        memoryRepo.addMemory(assistantId, content)
                                    }
                                }
                            },
                            onRevertMemory = { id, content, type ->
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        // runCatching：记忆可能已被并发删除/清理，避免
                                        // updateContent 的 error() 直接崩溃（#13044）
                                        runCatching {
                                            memoryRepo.updateRoutedMemoryContent(id, type, content)
                                        }
                                    }
                                    result.onFailure {
                                        Log.e(TAG, "Failed to revert memory $id", it)
                                        deletedMemoryIds = deletedMemoryIds + id
                                    }
                                }
                            },
                            canRestore = assistantId != null
                        )
                    }
                }
            }
        }
    }

    editTarget?.let { target ->
        var text by remember(target) { mutableStateOf(target.content) }
        InputDialog(
            onDismissRequest = { editTarget = null },
            onConfirm = {
                val trimmed = text.trim()
                if (trimmed.isNotEmpty()) {
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            // runCatching：记忆可能已被并发删除/清理，避免
                            // updateContent 的 error() 直接崩溃（#13044）
                            runCatching {
                                memoryRepo.updateRoutedMemoryContent(target.id, target.memoryType, trimmed)
                            }
                        }
                        result.onFailure {
                            Log.e(TAG, "Failed to update memory ${target.id}", it)
                            deletedMemoryIds = deletedMemoryIds + target.id
                        }
                        editTarget = null
                    }
                }
            },
            title = stringResource(R.string.chat_timeline_edit_title),
            value = text,
            onValueChange = { text = it },
            confirmText = stringResource(R.string.chat_timeline_save),
            dismissText = stringResource(R.string.chat_timeline_cancel),
        )
    }

    deleteTarget?.let { target ->
        ConfirmDialog(
            onDismissRequest = { deleteTarget = null },
            onConfirm = {
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        // runCatching：记忆可能已被并发删除/清理，避免崩溃
                        runCatching {
                            memoryRepo.deleteRoutedMemory(target.id, target.memoryType)
                        }
                    }
                    result.onFailure {
                        Log.e(TAG, "Failed to delete memory ${target.id}", it)
                    }
                    deletedMemoryIds = deletedMemoryIds + target.id
                    deleteTarget = null
                }
            },
            title = stringResource(R.string.chat_timeline_delete_title),
            text = target.content?.take(140)
                ?: stringResource(R.string.chat_timeline_memory_deleted),
            confirmText = stringResource(R.string.chat_timeline_action_delete),
            dismissText = stringResource(R.string.chat_timeline_cancel),
            dangerous = true,
        )
    }
}

/**
 * A single entry in the timeline.
 */
@Composable
private fun TimelineEntryItem(
    entry: TimelineEntry,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    isLast: Boolean,
    isLocallyDeleted: Boolean,
    onEditMemory: (Int, String, Int?) -> Unit,
    onDeleteMemory: (Int, String?, Int?) -> Unit,
    onRestoreMemory: (String) -> Unit,
    onRevertMemory: (Int, String, Int?) -> Unit,
    canRestore: Boolean,
    modifier: Modifier = Modifier
) {
    val hasExpandableContent = when (entry) {
        is TimelineEntry.Reasoning -> entry.content.isNotBlank()
        is TimelineEntry.ToolCall -> entry.argumentsText.isNotBlank() ||
            entry.resultText != null ||
            entry.argumentsJson != null ||
            entry.resultJson != null
        is TimelineEntry.MemoryAction -> true
        is TimelineEntry.Reply -> false
        is TimelineEntry.Phase -> false
    }
    val isMemoryDeleted = (entry is TimelineEntry.MemoryAction &&
        entry.operation == MemoryOperation.DELETE) || isLocallyDeleted
    val accentColor = if (isMemoryDeleted) {
        MaterialTheme.colorScheme.error
    } else {
        getTimelineAccentColor(entry)
    }
    val containerColor = when {
        isMemoryDeleted -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
        entry is TimelineEntry.MemoryAction -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
    ) {
        Column(
            modifier = Modifier
                .width(18.dp)
                .fillMaxHeight(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 14.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(accentColor)
            )
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .weight(1f)
                        .background(accentColor.copy(alpha = 0.25f))
                )
            }
        }

        Spacer(modifier = Modifier.width(8.dp))

        Surface(
            shape = AppShapes.CardMedium,
            color = containerColor,
            modifier = Modifier
                .fillMaxWidth()
                .clip(AppShapes.CardMedium)
                .clickable(enabled = hasExpandableContent) { onToggleExpanded() }
                .animateContentSize(
                    animationSpec = spring(dampingRatio = 0.8f, stiffness = 500f)
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Surface(
                        shape = CircleShape,
                        color = accentColor.copy(alpha = 0.15f),
                        modifier = Modifier.size(28.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = getTimelineIcon(entry),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = accentColor
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(10.dp))

                    Text(
                        text = getTimelineLabel(entry),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    if (entry is TimelineEntry.Reasoning || entry is TimelineEntry.Phase) {
                        val entryDurationMs = when (entry) {
                            is TimelineEntry.Reasoning -> entry.durationMs
                            is TimelineEntry.Phase -> entry.durationMs
                            else -> 0L
                        }
                        formatDuration(entryDurationMs)?.let { duration ->
                            Text(
                                text = duration,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                    }

                    if (hasExpandableContent) {
                        Icon(
                            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (expanded) stringResource(R.string.chat_timeline_collapse) else stringResource(R.string.chat_timeline_expand),
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (hasExpandableContent) {
                    androidx.compose.animation.AnimatedContent(
                        targetState = expanded,
                        transitionSpec = {
                            fadeIn(animationSpec = spring(dampingRatio = 0.85f, stiffness = 500f))
                                .togetherWith(
                                    fadeOut(animationSpec = spring(dampingRatio = 0.9f, stiffness = 500f))
                                )
                        },
                        label = "timeline_expand"
                    ) { isExpanded ->
                        if (isExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TimelineExpandedContent(
                                    entry = entry,
                                    isDeleted = isMemoryDeleted,
                                    onEditMemory = onEditMemory,
                                    onDeleteMemory = onDeleteMemory,
                                    onRestoreMemory = onRestoreMemory,
                                    onRevertMemory = onRevertMemory,
                                    canRestore = canRestore
                                )
                            }
                        } else {
                            TimelinePreview(entry = entry)
                        }
                    }
                } else {
                    TimelinePreview(entry = entry)
                }
            }
        }
    }
}

@Composable
private fun TimelinePreview(entry: TimelineEntry) {
    val previewText = when (entry) {
        is TimelineEntry.Reasoning -> entry.content.take(160)
        is TimelineEntry.ToolCall -> {
            if (entry.toolName == "search_web") {
                val query = (entry.argumentsJson as? JsonObject)
                    ?.get("query")
                    ?.jsonPrimitiveOrNull
                    ?.contentOrNull
                val answer = (entry.resultJson as? JsonObject)
                    ?.get("answer")
                    ?.jsonPrimitiveOrNull
                    ?.contentOrNull
                (answer ?: query).orEmpty().take(160)
            } else {
                val args = entry.argumentsText
                val result = entry.resultText
                if (args.isNotBlank() && args != "{}") args.take(160)
                else result?.take(160).orEmpty()
            }
        }
        is TimelineEntry.MemoryAction -> entry.content?.take(160) ?: entry.previousContent?.take(160).orEmpty()
        is TimelineEntry.Reply -> entry.preview
        is TimelineEntry.Phase -> entry.detail.orEmpty().take(160)
    }

    if (previewText.isNotBlank()) {
        Text(
            text = previewText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ToolCallDetails(entry: TimelineEntry.ToolCall) {
    when (entry.toolName) {
        "search_web" -> SearchTimelineDetails(entry)
        "scrape_web" -> ScrapeTimelineDetails(entry)
        else -> GenericToolDetails(entry)
    }
}

@Composable
private fun TimelineExpandedContent(
    entry: TimelineEntry,
    isDeleted: Boolean,
    onEditMemory: (Int, String, Int?) -> Unit,
    onDeleteMemory: (Int, String?, Int?) -> Unit,
    onRestoreMemory: (String) -> Unit,
    onRevertMemory: (Int, String, Int?) -> Unit,
    canRestore: Boolean
) {
    when (entry) {
        is TimelineEntry.Reasoning -> {
            Text(
                text = entry.content,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        is TimelineEntry.ToolCall -> {
            ToolCallDetails(entry = entry)
        }

        is TimelineEntry.MemoryAction -> {
            MemoryDetails(
                entry = entry,
                isDeleted = isDeleted,
                onEditMemory = onEditMemory,
                onDeleteMemory = onDeleteMemory,
                onRestoreMemory = onRestoreMemory,
                onRevertMemory = onRevertMemory,
                canRestore = canRestore
            )
        }

        else -> Unit
    }
}

@Composable
private fun SearchTimelineDetails(entry: TimelineEntry.ToolCall) {
    val navController = LocalNavController.current
    val argsObj = entry.argumentsJson as? JsonObject
    val query = argsObj?.get("query")?.jsonPrimitiveOrNull?.contentOrNull
    val resultObj = entry.resultJson as? JsonObject
    val answer = resultObj?.get("answer")?.jsonPrimitiveOrNull?.contentOrNull
    val items = (resultObj?.get("items") ?: resultObj?.get("results")) as? JsonArray ?: JsonArray(emptyList())

    if (!query.isNullOrBlank()) {
        Text(
            text = stringResource(R.string.chat_timeline_query),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary
        )
        Text(
            text = query,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    if (!answer.isNullOrBlank()) {
        Surface(
            shape = AppShapes.CardSmall,
            color = MaterialTheme.colorScheme.tertiaryContainer
        ) {
            Text(
                text = answer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(10.dp)
            )
        }
    }

    if (items.isNotEmpty()) {
        Text(
            text = stringResource(R.string.chat_timeline_sources, items.size),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items.forEach { item ->
                val obj = item as? JsonObject ?: return@forEach
                val title = obj["title"]?.jsonPrimitiveOrNull?.contentOrNull
                val url = (obj["url"] ?: obj["link"])?.jsonPrimitiveOrNull?.contentOrNull
                val snippet = (obj["text"] ?: obj["snippet"] ?: obj["content"])?.jsonPrimitiveOrNull?.contentOrNull
                val host = url?.let { runCatching { Uri.parse(it).host }.getOrNull() }

                Surface(
                    shape = AppShapes.CardSmall,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.clickable {
                        url?.let {
                            navController.navigate(Screen.WebView(url = it))
                        }
                    }
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (!title.isNullOrBlank()) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!host.isNullOrBlank()) {
                            Text(
                                text = host,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!snippet.isNullOrBlank()) {
                            Text(
                                text = snippet,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScrapeTimelineDetails(entry: TimelineEntry.ToolCall) {
    val navController = LocalNavController.current
    val argsObj = entry.argumentsJson as? JsonObject
    val url = argsObj?.get("url")?.jsonPrimitiveOrNull?.contentOrNull
    val resultObj = entry.resultJson as? JsonObject
    val content = resultObj?.get("content")?.jsonPrimitiveOrNull?.contentOrNull

    if (!url.isNullOrBlank()) {
        Text(
            text = stringResource(R.string.chat_timeline_url),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary
        )
        Text(
            text = url,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clickable {
                navController.navigate(Screen.WebView(url = url))
            }
        )
    }

    if (!content.isNullOrBlank()) {
        Surface(
            shape = AppShapes.CardSmall,
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Text(
                text = content.take(800),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(10.dp)
            )
        }
    }
}

@Composable
private fun GenericToolDetails(entry: TimelineEntry.ToolCall) {
    val argumentsPretty = entry.argumentsJson?.let { JsonInstantPretty.encodeToString(it) }
        ?: entry.argumentsText
    val resultPretty = entry.resultJson?.let { JsonInstantPretty.encodeToString(it) }
        ?: entry.resultText

    if (argumentsPretty.isNotBlank() && argumentsPretty != "{}") {
        Text(
            text = stringResource(R.string.chat_timeline_arguments),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary
        )
        Surface(
            shape = AppShapes.CardSmall,
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Text(
                text = argumentsPretty,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(8.dp)
            )
        }
    }

    if (!resultPretty.isNullOrBlank() && resultPretty != "null") {
        Text(
            text = stringResource(R.string.chat_timeline_result),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary
        )
        Surface(
            shape = AppShapes.CardSmall,
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Text(
                text = resultPretty.take(1200),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(8.dp)
            )
        }
    }
}

@Composable
private fun MemoryDetails(
    entry: TimelineEntry.MemoryAction,
    isDeleted: Boolean,
    onEditMemory: (Int, String, Int?) -> Unit,
    onDeleteMemory: (Int, String?, Int?) -> Unit,
    onRestoreMemory: (String) -> Unit,
    onRevertMemory: (Int, String, Int?) -> Unit,
    canRestore: Boolean
) {
    val memoryTypeLabel = when (entry.memoryType) {
        0 -> stringResource(R.string.chat_timeline_memory_core)
        1 -> stringResource(R.string.chat_timeline_memory_episodic)
        else -> null
    }

    if (isDeleted) {
        Surface(
            shape = AppShapes.Chip,
            color = MaterialTheme.colorScheme.errorContainer
        ) {
            Text(
                text = stringResource(R.string.chat_timeline_memory_deleted_badge),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
    }

    if (memoryTypeLabel != null) {
        Surface(
            shape = AppShapes.Chip,
            color = MaterialTheme.colorScheme.secondaryContainer
        ) {
            Text(
                text = memoryTypeLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
    }

    when (entry.operation) {
        MemoryOperation.CREATE -> {
            entry.content?.let { content ->
                MemoryContentBlock(label = stringResource(R.string.chat_timeline_memory_content), content = content)
            }
        }
        MemoryOperation.EDIT -> {
            entry.previousContent?.let { previous ->
                MemoryContentBlock(label = stringResource(R.string.chat_timeline_memory_before), content = previous)
            }
            entry.content?.let { content ->
                MemoryContentBlock(label = stringResource(R.string.chat_timeline_memory_after), content = content)
            }
        }
        MemoryOperation.DELETE -> {
            entry.content?.let { content ->
                MemoryContentBlock(label = stringResource(R.string.chat_timeline_memory_deleted_badge), content = content)
            }
        }
    }

    HorizontalDivider(
        modifier = Modifier.padding(top = 4.dp),
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f)
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when (entry.operation) {
            MemoryOperation.CREATE -> {
                if (entry.memoryId != null && entry.content != null) {
                    TimelineActionButton(
                        label = stringResource(R.string.chat_timeline_action_edit),
                        icon = Icons.Rounded.Edit,
                        onClick = { onEditMemory(entry.memoryId, entry.content, entry.memoryType) }
                    )
                    TimelineActionButton(
                        label = stringResource(R.string.chat_timeline_action_delete),
                        icon = Icons.Rounded.Delete,
                        onClick = { onDeleteMemory(entry.memoryId, entry.content, entry.memoryType) }
                    )
                }
            }
            MemoryOperation.EDIT -> {
                if (entry.memoryId != null && entry.content != null) {
                    TimelineActionButton(
                        label = stringResource(R.string.chat_timeline_action_edit),
                        icon = Icons.Rounded.Edit,
                        onClick = { onEditMemory(entry.memoryId, entry.content, entry.memoryType) }
                    )
                }
                if (entry.memoryId != null && entry.previousContent != null) {
                    TimelineActionButton(
                        label = stringResource(R.string.chat_timeline_action_refresh),
                        icon = Icons.Rounded.Refresh,
                        onClick = { onRevertMemory(entry.memoryId, entry.previousContent, entry.memoryType) }
                    )
                }
            }
            MemoryOperation.DELETE -> {
                if (entry.content != null) {
                    TimelineActionButton(
                        label = stringResource(R.string.chat_timeline_action_restore),
                        icon = Icons.Rounded.Refresh,
                        onClick = { onRestoreMemory(entry.content) },
                        enabled = canRestore
                    )
                }
            }
        }
    }
}

@Composable
private fun MemoryContentBlock(
    label: String,
    content: String
) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.secondary
    )
    Surface(
        shape = AppShapes.CardSmall,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = content,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(8.dp)
        )
    }
}

@Composable
private fun TimelineActionButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.85f else 1f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = 500f),
        label = "timeline_action_scale"
    )

    TextButton(
        onClick = onClick,
        enabled = enabled,
        shape = AppShapes.ButtonPill,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        interactionSource = interactionSource,
        modifier = Modifier.graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium
        )
    }
}
