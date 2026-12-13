@file:OptIn(ExperimentalMaterial3Api::class)

package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import me.rerere.rikkahub.common.ui.components.EmptyPlaceholder
import me.rerere.rikkahub.common.ui.components.EvoliaDatePickerDialog
import me.rerere.rikkahub.common.ui.components.InlineSpinner
import me.rerere.rikkahub.core.data.db.entity.MilestoneEntity
import me.rerere.rikkahub.ui.components.ui.HapticSwitch
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.data.widget.CompanionDateRules
import me.rerere.rikkahub.ui.theme.groupContainerColor
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import androidx.compose.runtime.State

/**
 * 里程碑管理页（仅主 Agent 详情页提供）：按日期升序展示「Agent 自己的记录 + 用户创建的记录」，
 * 展示标题 / 内容 / 日期 / 纪念日标记，不展示 assistantId、createdAt、内部 ID。
 *
 * 删除权限：用户创建的记录可以直接删除；Agent 创建的记录只能由 Agent 在对话中通过
 * milestone_manager 删除，页面底部有说明。
 */
@Composable
fun AssistantMilestonePage(
    assistantId: String,
    onNavigateToEdit: (String) -> Unit
) {
    val vm: AssistantMilestoneVM = koinViewModel(parameters = { parametersOf(assistantId) })
    val milestones by vm.milestones.collectAsStateWithLifecycle()
    val toaster = LocalToaster.current
    var pendingDelete by remember { mutableStateOf<MilestoneEntity?>(null) }

    val dateFormatter = remember {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(Locale.getDefault())
    }
    val footer = stringResource(R.string.assistant_milestone_footer)
    val deleteFailed = stringResource(R.string.assistant_milestone_delete_failed)

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (milestones.isEmpty()) {
                item {
                    Box(modifier = Modifier.fillMaxWidth().padding(top = 48.dp)) {
                        EmptyPlaceholder(
                            text = stringResource(R.string.assistant_milestone_empty),
                            icon = Icons.Rounded.Flag
                        )
                    }
                }
            }
            // 稳定 ID + 平滑移动动画：日期改了保存后自动重排，列表按 id 锚定，浏览位置不跳
            items(milestones, key = { it.id }) { milestone ->
                MilestoneItem(
                    milestone = milestone,
                    dateFormatter = dateFormatter,
                    modifier = Modifier.animateItem(),
                    onEdit = { onNavigateToEdit(milestone.id) },
                    onDelete = { pendingDelete = milestone }
                )
            }
            item {
                Text(
                    text = footer,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, top = 12.dp)
                )
            }
        }

        ExtendedFloatingActionButton(
            onClick = { onNavigateToEdit(NEW_MILESTONE_ROUTE_ID) },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp),
            shape = MaterialTheme.shapes.large,
            containerColor = MaterialTheme.colorScheme.primaryContainer
        ) {
            Icon(Icons.Rounded.Add, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text(stringResource(R.string.assistant_milestone_add))
        }
    }

    pendingDelete?.let { target ->
        // Agent 创建的记录多一句来源提示，但不再阻止删除
        val isAgentCreated = target.assistantId != MilestoneEntity.USER_SOURCE_ID
        val confirmText = if (isAgentCreated) {
            stringResource(R.string.assistant_milestone_delete_confirm_text_agent)
        } else {
            stringResource(R.string.assistant_milestone_delete_confirm_text)
        }
        ConfirmDialog(
            onDismissRequest = { pendingDelete = null },
            onConfirm = {
                pendingDelete = null
                vm.delete(target) { deleted ->
                    if (!deleted) toaster.show(deleteFailed, type = ToastType.Error)
                }
            },
            title = stringResource(R.string.assistant_milestone_delete_confirm_title),
            text = confirmText,
            confirmText = stringResource(R.string.confirm),
            dismissText = stringResource(R.string.cancel),
            dangerous = true
        )
    }
}

@Composable
private fun MilestoneItem(
    milestone: MilestoneEntity,
    dateFormatter: DateTimeFormatter,
    modifier: Modifier = Modifier,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        onClick = onEdit,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = groupContainerColor()
    ) {
        Column(modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = milestone.label,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (milestone.isAnniversary) {
                            Spacer(modifier = Modifier.width(8.dp))
                            AnniversaryBadge()
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = CompanionDateRules.parseDate(milestone.time)?.format(dateFormatter) ?: milestone.time,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                // 所有来源的记录都允许删除：UI 二次确认弹窗兜底，Agent 创建的记录在弹窗里有额外提示
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.assistant_milestone_delete_cd),
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
            if (milestone.description.isNotBlank()) {
                Text(
                    text = milestone.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp, end = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun AnniversaryBadge() {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Rounded.Flag,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = stringResource(R.string.assistant_milestone_anniversary_badge),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}

/** 详情页内部导航控制器：里程碑编辑页等子页面需要自己返回上一页 */
val LocalAssistantDetailNavController = staticCompositionLocalOf<NavHostController> {
    error("AssistantDetail nav controller not provided")
}

/**
 * 里程碑编辑页（新增 / 修改）。保存成功后返回列表；保存失败保留编辑内容；
 * 有未保存修改（标题 / 内容 / 日期 / 纪念日开关任一变化）时，系统返回、左滑返回
 * 与详情页顶栏返回都会先弹出「放弃修改？」确认。
 *
 * [exitRequestCount] 由详情页顶栏返回键递增，用于把顶栏返回也纳入未保存确认。
 */
@Composable
fun AssistantMilestoneEditPage(
    assistantId: String,
    milestoneId: String,
    exitRequestCount: State<Int>
) {
    val vm: AssistantMilestoneEditVM = koinViewModel(parameters = { parametersOf(assistantId, milestoneId) })
    val state by vm.state.collectAsStateWithLifecycle()
    val innerNavController = LocalAssistantDetailNavController.current
    val toaster = LocalToaster.current
    var showDiscardDialog by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }

    val saveFailed = stringResource(R.string.assistant_milestone_save_failed)
    val errorTitleRequired = stringResource(R.string.assistant_milestone_validate_title_required)
    val errorContentRequired = stringResource(R.string.assistant_milestone_validate_content_required)
    val errorDateRequired = stringResource(R.string.assistant_milestone_validate_date_required)

    // 系统返回 / 左滑返回：有未保存修改先确认（参考文件管理编辑页的处理方式）
    val requestExit: () -> Unit = {
        val current = vm.state.value
        if (current.isDirty && !current.saving) {
            showDiscardDialog = true
        } else {
            innerNavController.popBackStack()
        }
    }
    BackHandler(enabled = state.isDirty && !state.saving) {
        showDiscardDialog = true
    }
    // 进入页面前的顶栏返回请求不处理，否则再次进入编辑页会被上一次请求直接弹出
    var handledExitRequests by remember { mutableIntStateOf(exitRequestCount.value) }
    LaunchedEffect(exitRequestCount.value) {
        if (exitRequestCount.value > handledExitRequests) {
            handledExitRequests = exitRequestCount.value
            requestExit()
        }
    }

    val dateFormatter = remember {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(Locale.getDefault())
    }

    when {
        state.loading -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            InlineSpinner()
        }

        state.notFound -> EmptyPlaceholder(
            text = stringResource(R.string.assistant_milestone_not_found),
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp)
        )

        else -> Column(
            modifier = Modifier
                .fillMaxSize()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            OutlinedTextField(
                value = state.title,
                onValueChange = vm::updateTitle,
                label = { Text(stringResource(R.string.assistant_milestone_field_title)) },
                placeholder = { Text(stringResource(R.string.assistant_milestone_field_title_placeholder)) },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
                singleLine = true
            )

            OutlinedCard(
                onClick = { showDatePicker = true },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(Icons.Rounded.Event, contentDescription = null)
                    Column {
                        Text(
                            text = stringResource(R.string.assistant_milestone_field_date),
                            style = MaterialTheme.typography.labelSmall
                        )
                        Text(
                            text = state.date?.format(dateFormatter)
                                ?: stringResource(R.string.assistant_milestone_field_date_unset),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }

            OutlinedTextField(
                value = state.content,
                onValueChange = vm::updateContent,
                label = { Text(stringResource(R.string.assistant_milestone_field_content)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 4,
                shape = MaterialTheme.shapes.medium
            )

            // 纪念日开关
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = groupContainerColor()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.assistant_milestone_field_anniversary),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = stringResource(R.string.assistant_milestone_field_anniversary_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HapticSwitch(
                        checked = state.isAnniversary,
                        onCheckedChange = vm::toggleAnniversary
                    )
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 取消同样是有修改先确认，保证所有退出路径一致
                OutlinedButton(
                    onClick = requestExit,
                    enabled = !state.saving,
                    modifier = Modifier.weight(1f),
                    shape = MaterialTheme.shapes.medium
                ) {
                    Text(stringResource(R.string.assistant_milestone_action_cancel))
                }
                Button(
                    onClick = {
                        when (vm.validationError()) {
                            MilestoneFormRules.Error.TITLE_REQUIRED -> toaster.show(errorTitleRequired, type = ToastType.Error)
                            MilestoneFormRules.Error.CONTENT_REQUIRED -> toaster.show(errorContentRequired, type = ToastType.Error)
                            MilestoneFormRules.Error.DATE_REQUIRED -> toaster.show(errorDateRequired, type = ToastType.Error)
                            null -> vm.save { saved ->
                                if (saved) {
                                    innerNavController.popBackStack()
                                } else {
                                    toaster.show(saveFailed, type = ToastType.Error)
                                }
                            }
                        }
                    },
                    enabled = state.isDirty && !state.saving,
                    modifier = Modifier.weight(1f),
                    shape = MaterialTheme.shapes.medium
                ) {
                    if (state.saving) {
                        InlineSpinner(size = 18.dp)
                    } else {
                        Text(stringResource(R.string.assistant_milestone_action_save))
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = state.date
                ?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
                ?: System.currentTimeMillis()
        )
        EvoliaDatePickerDialog(
            state = datePickerState,
            onDismissRequest = { showDatePicker = false },
            confirmText = stringResource(R.string.confirm),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                datePickerState.selectedDateMillis?.let { millis ->
                    vm.updateDate(Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate())
                }
                showDatePicker = false
            }
        )
    }

    if (showDiscardDialog) {
        ConfirmDialog(
            onDismissRequest = { showDiscardDialog = false },
            onConfirm = {
                showDiscardDialog = false
                innerNavController.popBackStack()
            },
            title = stringResource(R.string.assistant_milestone_discard_title),
            text = stringResource(R.string.assistant_milestone_discard_text),
            confirmText = stringResource(R.string.assistant_milestone_discard_leave),
            dismissText = stringResource(R.string.assistant_milestone_discard_stay),
            dangerous = true
        )
    }
}
