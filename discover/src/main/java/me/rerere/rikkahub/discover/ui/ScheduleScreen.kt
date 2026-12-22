package me.rerere.rikkahub.discover.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.MoreTime
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.rerere.rikkahub.discover.R
import me.rerere.rikkahub.core.data.db.entity.ScheduleEntity
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import me.rerere.rikkahub.common.ui.components.EmptyPlaceholder
import me.rerere.rikkahub.common.ui.components.EvoliaDatePickerDialog
import me.rerere.rikkahub.common.ui.components.EvoliaTimePickerDialog
import me.rerere.rikkahub.common.ui.components.ExpandableCard
import me.rerere.rikkahub.common.ui.components.LoadMoreItem
import me.rerere.rikkahub.common.ui.components.PagedListState
import me.rerere.rikkahub.common.ui.components.pagedSlice
import me.rerere.rikkahub.common.ui.theme.LocalDarkTheme
import me.rerere.rikkahub.common.PowerUtils
import me.rerere.rikkahub.ui.components.ui.CapsuleSegmentedRow
import me.rerere.rikkahub.ui.components.ui.ToastAction
import me.rerere.rikkahub.ui.context.LocalToaster
import org.koin.androidx.compose.koinViewModel
import java.text.SimpleDateFormat
import java.util.*

// 右滑完成背景的品牌绿（深浅色成对，取值与 app 主题 extendColors.green2/green8 同源）
private val CompleteSwipeBgLight = Color(175, 240, 181)
private val CompleteSwipeBgDark = Color(4, 102, 37)
private val CompleteSwipeContentLight = Color(0, 128, 38)
private val CompleteSwipeContentDark = Color(126, 225, 139)

/**
 * 待办视图（嵌入日程规划页，列表切换由顶栏标题旁的胶囊按钮控制）。
 *
 * 待办 / 已办两个列表均保留难度分组（简单 / 一般 / 不简单）展示；
 * user 视角的待办列表增加排程状态筛选（已排程 / 未排程 / 全部，默认已排程），
 * 已办列表不显示筛选；assistant 视角均不显示筛选项，直接展示其全部事项。
 * 待办分组内部按 截止日期队列 → 重要度 → 难度 → 创建时间 排序，已办按完成时间倒序。
 * 已办卡片不显示"安排时间"入口，右滑将已办变回待办。
 * 两个列表的分组内均按分页展示（每组首屏 20 条，"加载更多"每次追加 10 条），
 * 避免分组内容在非懒加载容器中一次性组合造成切换卡顿。
 *
 * @param onArrangeTime 待办卡片"安排时间"入口，由宿主页面打开日程表单
 */
@Composable
fun ScheduleTodoContent(
    viewModel: ScheduleViewModel,
    addRequest: Int = 0,
    onArrangeTime: (ScheduleEntity) -> Unit,
    bottomContentPadding: Dp = 16.dp,
    modifier: Modifier = Modifier
) {
    val pendingSchedules by viewModel.filteredPendingSchedules.collectAsState()
    val completedSchedules by viewModel.allCompletedSchedules.collectAsState()
    val scheduleFilter by viewModel.scheduleFilter.collectAsState()
    val selectedCategory by viewModel.selectedCategory.collectAsState()
    val listTab by viewModel.listTab.collectAsState()
    // 保持 scheduledTaskIds 处于活跃收集状态，供删除前的联动确认判断使用
    val scheduledTaskIds by viewModel.scheduledTaskIds.collectAsState()
    val context = LocalContext.current

    var editingSchedule by remember { mutableStateOf<ScheduleEntity?>(null) }
    var showEditDialog by remember { mutableStateOf(false) }

    // 顶栏「+」新增待办：由宿主页面递增 addRequest 触发，弹窗仍留在本层。
    // 以首次组合时的请求值为基线；切到时间轴再回来会重新组合，基线随之刷新，
    // 避免把上一次的旧请求当成新请求重开弹窗。
    var handledAddRequest by remember { mutableIntStateOf(addRequest) }
    LaunchedEffect(addRequest) {
        if (addRequest > handledAddRequest) {
            handledAddRequest = addRequest
            editingSchedule = null
            showEditDialog = true
        }
    }

    // 难度分组展开状态：提升到页面级由 rememberSaveable 持有。
    // 分组位于 LazyColumn item 中，滚出视口会被回收，分组内部的 remember 状态会随 item
    // dispose 丢失导致收起状态被重置；页面级状态在 item 回收、重组、列表刷新时均不受影响。
    // 键为难度值（0/1/2），各分组独立管理，互不影响。
    var expandedGroups by rememberSaveable {
        mutableStateOf(mapOf(0 to true, 1 to true, 2 to true))
    }
    val toggleGroupExpanded: (Int) -> Unit = { diff ->
        val current = expandedGroups[diff] ?: true
        expandedGroups = expandedGroups + (diff to !current)
    }

    // 待办 / 已办列表分页：每个难度分组独立限制展示条数（首屏 20 条，每次追加 10 条）。
    // 分组内容渲染在非懒加载容器（ExpandableCard 展开区）中，事项积累后整组一次性组合
    // 会造成切换卡顿，因此限制单次组合数量。以列表维度、身份与排程筛选为 key 重置，
    // 这些内容维度变化时恢复初始分页（与记忆管理页 displayLimit 的重置时机一致）。
    val pageStates = remember(listTab, selectedCategory, scheduleFilter) {
        listOf(0, 1, 2).associateWith { PagedListState(initialLimit = 20, loadStep = 10) }
    }

    // 删除待办前的联动确认：待办存在关联日程时提示日程将一并删除
    var pendingDelete by remember { mutableStateOf<ScheduleEntity?>(null) }

    // 撤销提示：与删除智能体一致，操作后顶部弹 AppToast，限时内可点「撤销」恢复
    val toaster = LocalToaster.current

    // 弹出完成状态切换的撤销 toast（original 为切换前快照，撤销时原样恢复）
    val showToggleUndoToast: (ScheduleEntity) -> Unit = { original ->
        val wasCompleted = original.isCompleted
        val messageRes = if (wasCompleted) {
            R.string.schedule_todo_uncompleted_toast
        } else {
            R.string.schedule_todo_completed_toast
        }
        toaster.show(
            message = context.getString(messageRes, original.title),
            action = ToastAction(
                label = context.getString(R.string.schedule_undo)
            ) {
                viewModel.restoreSchedule(original)
            }
        )
    }

    // 执行删除并弹出撤销 toast（删除前由 VM 快照关联日程，撤销时一并恢复）
    val performDeleteWithUndo: (ScheduleEntity) -> Unit = { task ->
        viewModel.deleteScheduleWithUndo(task) { undo ->
            toaster.show(
                message = context.getString(R.string.schedule_todo_deleted_toast, undo.task.title),
                action = ToastAction(
                    label = context.getString(R.string.schedule_undo)
                ) {
                    viewModel.undoDeleteSchedule(undo)
                }
            )
        }
    }

    val requestDelete: (ScheduleEntity) -> Unit = { task ->
        val hasEvents = task.id in scheduledTaskIds
        if (hasEvents) {
            pendingDelete = task
        } else {
            performDeleteWithUndo(task)
        }
    }

    // 检查电池优化状态
    var isIgnoringBatteryOptimizations by remember {
        mutableStateOf(PowerUtils.isIgnoringBatteryOptimizations(context))
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            // 底部预留悬浮胶囊的高度：胶囊与列表叠放同一层（宿主页面布局），
            // 最后一张卡片要能滚动到胶囊上方
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = bottomContentPadding
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 优化建议卡片
            if (listTab == ScheduleListTab.PENDING && !isIgnoringBatteryOptimizations) {
                item {
                    OptimizationCard(
                        onAction = {
                            PowerUtils.requestIgnoreBatteryOptimizations(context)
                        }
                    )
                }
            }

            // 筛选条（仅 user 视角的待办列表）与滑动操作提示（两个列表都显示，文案按列表区分）
            item(key = "schedule_filter") {
                Column {
                    if (listTab == ScheduleListTab.PENDING && selectedCategory == "user") {
                        CapsuleSegmentedRow(
                            options = listOf(
                                ScheduleStatusFilter.SCHEDULED to stringResource(R.string.schedule_filter_scheduled),
                                ScheduleStatusFilter.UNSCHEDULED to stringResource(R.string.schedule_filter_unscheduled),
                                ScheduleStatusFilter.ALL to stringResource(R.string.schedule_filter_all)
                            ),
                            selected = scheduleFilter,
                            onSelect = { viewModel.setScheduleFilter(it) }
                        )
                    }
                    // 滑动操作提示：让用户知道卡片支持左滑/右滑
                    Text(
                        text = stringResource(
                            if (listTab == ScheduleListTab.PENDING) R.string.schedule_swipe_hint
                            else R.string.schedule_swipe_hint_done
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, top = 6.dp)
                    )
                }
            }

            val displaySchedules = if (listTab == ScheduleListTab.PENDING) pendingSchedules else completedSchedules

            if (displaySchedules.isEmpty()) {
                item {
                    EmptyPlaceholder(
                        text = if (listTab == ScheduleListTab.PENDING)
                            stringResource(R.string.discover_schedule_no_tasks)
                        else
                            stringResource(R.string.discover_schedule_no_completed_tasks),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(320.dp)
                    )
                }
            } else {
                // 待办 / 已办共用难度分组展示（显示规则一致）；已办卡片不显示排程入口
                listOf(0, 1, 2).forEach { diff ->
                    val items = displaySchedules.filter { it.difficulty == diff }
                    if (items.isNotEmpty()) {
                        item(key = "diff_$diff") {
                            DifficultyGroup(
                                difficulty = diff,
                                expanded = expandedGroups[diff] ?: true,
                                onExpandedChange = { toggleGroupExpanded(diff) },
                                schedules = items,
                                showScheduleButton = listTab == ScheduleListTab.PENDING,
                                pageState = pageStates[diff],
                                onToggle = {
                                    showToggleUndoToast(it)
                                    viewModel.toggleComplete(it)
                                },
                                onClick = {
                                    editingSchedule = it
                                    showEditDialog = true
                                },
                                onSchedule = {
                                    onArrangeTime(it)
                                },
                                onDelete = {
                                    requestDelete(it)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showEditDialog) {
        ScheduleEditDialog(
            initialSchedule = editingSchedule,
            defaultCategory = viewModel.selectedCategory.value,
            onDismiss = { showEditDialog = false },
            onSave = { schedule ->
                viewModel.saveSchedule(schedule)
                showEditDialog = false
            }
        )
    }

    // 删除待办联动确认
    pendingDelete?.let { task ->
        ConfirmDialog(
            onDismissRequest = { pendingDelete = null },
            onConfirm = {
                pendingDelete = null
                performDeleteWithUndo(task)
            },
            title = stringResource(R.string.schedule_todo_delete_with_events_title),
            text = stringResource(R.string.schedule_todo_delete_with_events_message),
            confirmText = stringResource(R.string.schedule_todo_delete_confirm),
            dismissText = stringResource(android.R.string.cancel),
            dangerous = true
        )
    }

    // 当从设置返回时刷新状态
    LaunchedEffect(Unit) {
        isIgnoringBatteryOptimizations = PowerUtils.isIgnoringBatteryOptimizations(context)
    }
}

@Composable
private fun OptimizationCard(onAction: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
        ),
        shape = MaterialTheme.shapes.large
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.auto_task_optimization_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.auto_task_optimization_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(
                onClick = onAction,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    text = stringResource(R.string.auto_task_optimization_action),
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun DifficultyGroup(
    difficulty: Int,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    schedules: List<ScheduleEntity>,
    showScheduleButton: Boolean = true,
    pageState: PagedListState? = null,
    onToggle: (ScheduleEntity) -> Unit,
    onClick: (ScheduleEntity) -> Unit,
    onSchedule: (ScheduleEntity) -> Unit,
    onDelete: (ScheduleEntity) -> Unit
) {
    val title = when(difficulty) {
        2 -> stringResource(R.string.schedule_difficulty_2)
        1 -> stringResource(R.string.schedule_difficulty_1)
        else -> stringResource(R.string.schedule_difficulty_0)
    }

    ExpandableCard(
        title = title,
        // 展开状态由页面级 rememberSaveable 持有（受控模式），item 回收后状态不丢失
        expanded = expanded,
        onExpandedChange = onExpandedChange
    ) {
        // 展开内容是非懒加载容器：按分页状态截取，避免大量事项一次性组合造成卡顿
        val slice = schedules.pagedSlice(pageState)
        slice.visible.forEach { schedule ->
            key(schedule.id) {
                SwipeableScheduleItem(
                    schedule = schedule,
                    showScheduleButton = showScheduleButton,
                    onToggle = { onToggle(schedule) },
                    onClick = { onClick(schedule) },
                    onSchedule = { onSchedule(schedule) },
                    onDelete = { onDelete(schedule) }
                )
            }
        }
        if (slice.hasMore) {
            LoadMoreItem(
                remaining = slice.remaining,
                onClick = { pageState?.loadMore() }
            )
        }
    }
}

/**
 * 可滑动事项卡片：右滑切换完成状态（已办卡片右滑恢复为待办），左滑删除
 * （删除有关联日程时由宿主弹出确认），
 * 释放复选框与删除按钮占用的空间，把更多宽度留给标题。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeableScheduleItem(
    schedule: ScheduleEntity,
    onToggle: () -> Unit,
    onClick: () -> Unit,
    onSchedule: () -> Unit,
    onDelete: () -> Unit,
    showScheduleButton: Boolean = true
) {

    // confirmValueChange 回调被 rememberSaveable 首帧捕获后不再更新，直接引用参数会持有
    // 首帧的旧闭包（编辑待办后再滑动会用旧实体写回旧数据），经 rememberUpdatedState 转发最新回调
    val currentOnToggle by rememberUpdatedState(onToggle)
    val currentOnDelete by rememberUpdatedState(onDelete)

    // 一次手势只执行一次动作：foundation 1.9 起 AnchoredDraggableState 在拖动越过半程阈值
    // 后的每一帧都会调用 confirmValueChange（官方已废弃该回调的副作用用法），
    // 不去重会导致一次滑动触发多次 toggle/delete 并弹出多个 toast。
    // 回到 Settled 锚点（手势结束回弹到位）时重新武装。
    var actionConsumed by remember { mutableStateOf(false) }

    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            when (value) {
                SwipeToDismissBoxValue.StartToEnd -> {
                    if (!actionConsumed) {
                        actionConsumed = true
                        currentOnToggle()
                    }
                    // 不真正移除卡片：切换状态后回弹，由数据层驱动刷新
                    false
                }

                SwipeToDismissBoxValue.EndToStart -> {
                    if (!actionConsumed) {
                        actionConsumed = true
                        currentOnDelete()
                    }
                    false
                }

                else -> {
                    actionConsumed = false
                    false
                }
            }
        }
    )

    SwipeToDismissBox(
        state = dismissState,
        backgroundContent = {
            val target = dismissState.targetValue
            if (target == SwipeToDismissBoxValue.Settled) {
                Box(Modifier.fillMaxSize())
            } else {
                val isCompleteAction = target == SwipeToDismissBoxValue.StartToEnd
                // 已办卡片的右滑动作是"变回待办"（与提示文案一致），未完成卡片是"标记完成"
                val isRestoreAction = isCompleteAction && schedule.isCompleted
                // 右滑完成使用品牌绿（取自主题 extendColors.green2/green8 的深浅色成对值，
                // discover 模块无法直接访问 extendColors，经 LocalDarkTheme 选择）
                val darkTheme = LocalDarkTheme.current
                val backgroundColor = if (isCompleteAction) {
                    if (darkTheme) CompleteSwipeBgDark else CompleteSwipeBgLight
                } else {
                    MaterialTheme.colorScheme.errorContainer
                }
                val contentColor = if (isCompleteAction) {
                    if (darkTheme) CompleteSwipeContentDark else CompleteSwipeContentLight
                } else {
                    MaterialTheme.colorScheme.onErrorContainer
                }
                val alignment = if (isCompleteAction) Alignment.CenterStart else Alignment.CenterEnd
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(MaterialTheme.shapes.large)
                        .background(backgroundColor),
                    contentAlignment = alignment
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = when {
                                isRestoreAction -> Icons.Rounded.Undo
                                isCompleteAction -> Icons.Rounded.Check
                                else -> Icons.Rounded.Delete
                            },
                            contentDescription = null,
                            tint = contentColor
                        )
                        Text(
                            text = stringResource(
                                when {
                                    isRestoreAction -> R.string.schedule_swipe_restore
                                    isCompleteAction -> R.string.schedule_swipe_complete
                                    else -> R.string.schedule_swipe_delete
                                }
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = contentColor
                        )
                    }
                }
            }
        }
    ) {
        ScheduleItemCard(
            schedule = schedule,
            onClick = onClick,
            onSchedule = onSchedule,
            showScheduleButton = showScheduleButton
        )
    }
}

/**
 * 事项卡片本体：无复选框与删除按钮，完成状态以勾选图标 + 删除线表达；
 * "安排时间"入口仅对待办视图的 user 类待办显示（assistant 待办与已办卡片不排程）。
 */
@Composable
private fun ScheduleItemCard(
    schedule: ScheduleEntity,
    onClick: () -> Unit,
    onSchedule: () -> Unit,
    showScheduleButton: Boolean = true
) {
    val itemBaseColor = when (schedule.priority) {
        2 -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
        1 -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (schedule.isCompleted) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f)
        } else {
            itemBaseColor
        },
        onClick = onClick,
        border = if (!schedule.isCompleted && schedule.priority == 2) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.2f))
        } else null
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (schedule.isCompleted) {
                Icon(
                    Icons.Rounded.CheckCircle,
                    contentDescription = stringResource(R.string.discover_schedule_completed),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = schedule.title,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = FontWeight.Medium,
                        textDecoration = if (schedule.isCompleted) androidx.compose.ui.text.style.TextDecoration.LineThrough else null
                    ),
                    color = if (schedule.isCompleted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                )

                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PropertyTag(
                        text = when(schedule.priority) {
                            2 -> stringResource(R.string.schedule_priority_2)
                            1 -> stringResource(R.string.schedule_priority_1)
                            else -> stringResource(R.string.schedule_priority_0)
                        },
                        containerColor = when(schedule.priority) {
                            2 -> MaterialTheme.colorScheme.error
                            1 -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.outline
                        }.copy(alpha = 0.12f),
                        contentColor = when(schedule.priority) {
                            2 -> MaterialTheme.colorScheme.error
                            1 -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    PropertyTag(
                        text = when(schedule.urgency) {
                            2 -> stringResource(R.string.schedule_urgency_2)
                            1 -> stringResource(R.string.schedule_urgency_1)
                            else -> stringResource(R.string.schedule_urgency_0)
                        },
                        containerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f),
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            // 安排时间入口：仅待办视图的 user 类待办显示，已办卡片（user/agent 均不显示）与 agent 待办不显示
            if (showScheduleButton && schedule.category == "user") {
                IconButton(onClick = onSchedule) {
                    Icon(
                        Icons.Rounded.MoreTime,
                        contentDescription = stringResource(R.string.schedule_arrange_time),
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                    )
                }
            }
        }
    }
}

@Composable
private fun PropertyTag(
    text: String,
    containerColor: Color,
    contentColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.extraSmall,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold
            ),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            color = contentColor
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleEditDialog(
    initialSchedule: ScheduleEntity?,
    defaultCategory: String = "user",
    onDismiss: () -> Unit,
    onSave: (ScheduleEntity) -> Unit
) {
    var title by remember { mutableStateOf(initialSchedule?.title ?: "") }
    val content by remember { mutableStateOf(initialSchedule?.content ?: "") }
    var priority by remember { mutableIntStateOf(initialSchedule?.priority ?: 1) }
    var urgency by remember { mutableIntStateOf(initialSchedule?.urgency ?: 1) }
    var difficulty by remember { mutableIntStateOf(initialSchedule?.difficulty ?: 1) }
    var category by remember { mutableStateOf(initialSchedule?.category ?: defaultCategory) }

    var startTime by remember { mutableLongStateOf(initialSchedule?.startTime ?: System.currentTimeMillis()) }
    var endTime by remember { mutableStateOf(initialSchedule?.endTime) }


    // 统一处理保存逻辑
    val handleSave = {
        if (title.isNotBlank()) {
            val schedule = (initialSchedule ?: ScheduleEntity(
                title = title,
                startTime = startTime
            )).copy(
                title = title,
                content = content, // 静默保存原有 content
                priority = priority,
                urgency = urgency,
                difficulty = difficulty,
                category = category,
                startTime = startTime,
                endTime = endTime,
                updatedAt = System.currentTimeMillis()
            )
            onSave(schedule)
        } else {
            // 如果标题为空（可能是误触添加），则直接关闭
            onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = handleSave, // 点击外部或物理返回时触发自动保存
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        confirmButton = {
            Button(
                onClick = handleSave,
                enabled = title.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Text(stringResource(android.R.string.ok))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
            ) {
                Text(stringResource(android.R.string.cancel))
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Title
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.discover_schedule_input_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.schedule_category),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        val categories = listOf("user", "assistant")
                        categories.forEachIndexed { index, cat ->
                            SegmentedButton(
                                selected = category == cat,
                                onClick = {
                                    if (category != cat) {
                                        category = cat
                                    }
                                },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = 2),
                                label = {
                                    Text(
                                        text = if (cat == "user")
                                            stringResource(R.string.schedule_category_user)
                                        else
                                            stringResource(R.string.schedule_category_assistant),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            )
                        }
                    }
                }
                // Compact Property Selectors
                PropertySelector(
                    label = stringResource(R.string.schedule_priority),
                    value = priority,
                    onValueChange = { priority = it },
                    labelProvider = {
                        when(it) {
                            2 -> stringResource(R.string.schedule_priority_2)
                            1 -> stringResource(R.string.schedule_priority_1)
                            else -> stringResource(R.string.schedule_priority_0)
                        }
                    }
                )

                PropertySelector(
                    label = stringResource(R.string.schedule_urgency),
                    value = urgency,
                    onValueChange = { urgency = it },
                    labelProvider = {
                        when(it) {
                            2 -> stringResource(R.string.schedule_urgency_2)
                            1 -> stringResource(R.string.schedule_urgency_1)
                            else -> stringResource(R.string.schedule_urgency_0)
                        }
                    }
                )

                PropertySelector(
                    label = stringResource(R.string.schedule_difficulty),
                    value = difficulty,
                    onValueChange = { difficulty = it },
                    labelProvider = {
                        when(it) {
                            2 -> stringResource(R.string.schedule_difficulty_2)
                            1 -> stringResource(R.string.schedule_difficulty_1)
                            else -> stringResource(R.string.schedule_difficulty_0)
                        }
                    }
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

                // Time Pickers
                TimeSelector(
                    label = stringResource(R.string.schedule_start_time),
                    time = startTime,
                    icon = Icons.Rounded.Timer,
                    onTimeSelected = { it?.let { startTime = it } }
                )

                TimeSelector(
                    label = stringResource(R.string.schedule_end_time),
                    time = endTime,
                    icon = Icons.Rounded.CalendarMonth,
                    onTimeSelected = { endTime = it },
                    allowClear = true
                )
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PropertySelector(
    label: String,
    value: Int,
    onValueChange: (Int) -> Unit,
    labelProvider: @Composable (Int) -> String
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary
        )
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            listOf(0, 1, 2).forEach { index ->
                SegmentedButton(
                    selected = value == index,
                    onClick = {
                        if (value != index) {
                            onValueChange(index)
                        }
                    },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = 3),
                    label = {
                        Text(
                            text = labelProvider(index),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun TimeSelector(
    label: String,
    time: Long?,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onTimeSelected: (Long?) -> Unit,
    allowClear: Boolean = false
) {
    val dateFormatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }

    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    // 日期确认后的所选日期（本地时区当日 0 点毫秒），待时间确认后合成完整时间戳
    var pickedDateStartMillis by remember { mutableLongStateOf(0L) }

    // 基准日历：已有时间沿用原值（日期 + 时刻），否则为当前时刻
    val baseCalendar = remember(time) {
        Calendar.getInstance().apply {
            time?.let { this.timeInMillis = it }
        }
    }

    if (showDatePicker) {
        // DatePickerState 以 UTC 当日 0 点毫秒表示所选日期，把基准日历的年/月/日转成该表示
        val initialDateMillis = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(
                baseCalendar.get(Calendar.YEAR),
                baseCalendar.get(Calendar.MONTH),
                baseCalendar.get(Calendar.DAY_OF_MONTH)
            )
        }.timeInMillis
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialDateMillis)
        EvoliaDatePickerDialog(
            state = datePickerState,
            onDismissRequest = { showDatePicker = false },
            onConfirm = {
                val selectedMillis = datePickerState.selectedDateMillis
                if (selectedMillis != null) {
                    // 从 UTC 毫秒还原所选的年/月/日，落到本地时区当日 0 点
                    val pickedUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                        timeInMillis = selectedMillis
                    }
                    pickedDateStartMillis = Calendar.getInstance().apply {
                        clear()
                        set(
                            pickedUtc.get(Calendar.YEAR),
                            pickedUtc.get(Calendar.MONTH),
                            pickedUtc.get(Calendar.DAY_OF_MONTH)
                        )
                    }.timeInMillis
                }
                showDatePicker = false
                showTimePicker = true
            },
            confirmText = stringResource(android.R.string.ok),
            dismissText = stringResource(android.R.string.cancel)
        )
    }

    if (showTimePicker) {
        val timePickerState = rememberTimePickerState(
            initialHour = baseCalendar.get(Calendar.HOUR_OF_DAY),
            initialMinute = baseCalendar.get(Calendar.MINUTE),
            is24Hour = true
        )
        EvoliaTimePickerDialog(
            state = timePickerState,
            onDismissRequest = { showTimePicker = false },
            onConfirm = {
                val result = Calendar.getInstance().apply {
                    timeInMillis = pickedDateStartMillis
                    set(Calendar.HOUR_OF_DAY, timePickerState.hour)
                    set(Calendar.MINUTE, timePickerState.minute)
                }
                onTimeSelected(result.timeInMillis)
                showTimePicker = false
            },
            confirmText = stringResource(android.R.string.ok),
            dismissText = stringResource(android.R.string.cancel)
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable { showDatePicker = true }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = time?.let { dateFormatter.format(Date(it)) } ?: stringResource(R.string.schedule_none),
                style = MaterialTheme.typography.bodyMedium
            )
        }
        if (allowClear && time != null) {
            IconButton(onClick = { onTimeSelected(null) }) {
                Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}
