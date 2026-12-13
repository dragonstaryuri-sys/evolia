package me.rerere.rikkahub.ui.pages.setting

import androidx.annotation.DrawableRes
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.ui.components.EvoliaDatePickerDialog
import me.rerere.rikkahub.common.ui.components.InlineSpinner
import me.rerere.rikkahub.data.widget.IslandFigureStorage
import me.rerere.rikkahub.data.widget.NextAnniversary
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.nav.OneUITopAppBar
import me.rerere.rikkahub.ui.components.ui.HapticSwitch
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.setting.components.SettingGroupItem
import me.rerere.rikkahub.ui.pages.setting.components.SettingsGroup
import me.rerere.rikkahub.ui.theme.groupContainerColor
import me.rerere.rikkahub.widget.island.FIGURE_WIDTH_BOOST_DP
import me.rerere.rikkahub.widget.island.FIGURE_WIDTH_RATIO
import me.rerere.rikkahub.widget.island.ISLAND_BODY_ASPECT
import me.rerere.rikkahub.widget.island.ISLAND_WIDTH_BOOST_DP
import me.rerere.rikkahub.widget.island.IslandTimeStyle
import me.rerere.rikkahub.widget.island.IslandVisuals
import me.rerere.rikkahub.widget.island.MEDIUM_ISLAND_HEIGHT_REGULAR
import org.koin.androidx.compose.koinViewModel
import kotlin.math.roundToInt
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * 桌面小组件管理页（设置 → 扩展服务 → 桌面小组件），单页面管理：
 * 1. 纪念日小组件配置：相伴日期（默认主 Agent 第一条对话，可手动修改）、纪念日倒计时开关；
 * 2. 浮岛形象管理：上传 / 替换 / 清除透明 PNG。
 *
 * 每日寄语不在此配置（由主 Agent 经 device_control 更新，或由「每日寄语」定时任务生成）。
 * 页面预览使用占位视觉，正式浮岛素材接入后随 [IslandVisuals] 自动更新。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingWidgetPage(vm: SettingWidgetVM = koinViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    var showDatePicker by remember { mutableStateOf(false) }

    val importSuccess = stringResource(R.string.setting_widget_figure_import_success)
    val importTooLarge = stringResource(R.string.setting_widget_figure_import_too_large)
    val importUnreadable = stringResource(R.string.setting_widget_figure_import_unreadable)
    val importFailed = stringResource(R.string.setting_widget_figure_import_failed)
    val actionFailed = stringResource(R.string.setting_widget_save_failed)

    // 系统图片选择器：无需存储权限，返回的 URI 由控制器复制为应用私有文件
    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            vm.importFigure(uri) { result ->
                val message = when (result) {
                    is IslandFigureStorage.ImportResult.Success -> importSuccess
                    is IslandFigureStorage.ImportResult.Failure -> when (result.error) {
                        IslandFigureStorage.ImportError.TOO_LARGE -> importTooLarge
                        IslandFigureStorage.ImportError.UNREADABLE -> importUnreadable
                        IslandFigureStorage.ImportError.IO -> importFailed
                    }
                }
                val success = result is IslandFigureStorage.ImportResult.Success
                toaster.show(message, type = if (success) ToastType.Success else ToastType.Error)
            }
        }
    }

    val dateFormatter = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(Locale.getDefault()) }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        topBar = {
            OneUITopAppBar(
                title = stringResource(R.string.setting_widget_page_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = { BackButton() }
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding
        ) {
            item {
                Text(
                    text = stringResource(R.string.setting_widget_hint_add),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp)
                )
            }

            // ---------- 模块一：纪念日小组件配置 ----------
            item {
                SettingsGroup(title = stringResource(R.string.setting_widget_group_anniversary)) {
                    SettingGroupItem(
                        title = stringResource(R.string.setting_widget_companion_date),
                        subtitle = companionDateSubtitle(state, dateFormatter),
                        icon = { Icon(Icons.Rounded.Event, null, modifier = Modifier.size(20.dp)) },
                        onClick = { showDatePicker = true }
                    )
                    if (state.isManualDate) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(groupContainerColor())
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(onClick = { vm.setCompanionDate(null) { toaster.show(actionFailed, type = ToastType.Error) } }) {
                                Text(stringResource(R.string.setting_widget_companion_date_reset_auto))
                            }
                        }
                    }
                    SettingGroupItem(
                        title = stringResource(R.string.setting_widget_countdown),
                        subtitle = stringResource(R.string.setting_widget_countdown_desc),
                        icon = { Icon(Icons.Rounded.Schedule, null, modifier = Modifier.size(20.dp)) },
                        trailing = {
                            HapticSwitch(
                                checked = state.countdownEnabled,
                                onCheckedChange = { enabled ->
                                    vm.setCountdownEnabled(enabled) { toaster.show(actionFailed, type = ToastType.Error) }
                                }
                            )
                        }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_widget_next_anniversary),
                        subtitle = nextAnniversarySubtitle(state.nextAnniversary),
                        icon = { Icon(Icons.Rounded.Flag, null, modifier = Modifier.size(20.dp)) }
                    )
                    SettingGroupItem(
                        title = stringResource(R.string.setting_widget_milestone_manage),
                        subtitle = stringResource(R.string.setting_widget_milestone_manage_desc),
                        icon = { Icon(Icons.Rounded.Flag, null, modifier = Modifier.size(20.dp)) },
                        onClick = {
                            // 里程碑管理入口只在主 Agent 详情页提供，这里直达该页
                            if (state.mainAssistantId.isNotBlank()) {
                                runCatching {
                                    navController.navigate(
                                        me.rerere.rikkahub.Screen.AssistantDetail(
                                            id = state.mainAssistantId,
                                            startRoute = "milestones"
                                        )
                                    )
                                }
                            }
                        }
                    )
                }
            }

            // ---------- 模块二：浮岛形象管理 ----------
            item {
                SettingsGroup(title = stringResource(R.string.setting_widget_group_figure)) {
                    // 整块一张卡片：预览、操作按钮、说明共用同一底色
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(groupContainerColor())
                    ) {
                        // 预览用本地 previewOffset，拖动时实时跟手（不写盘），松手后才持久化
                        var previewOffset by remember(state.figureYOffset) { mutableFloatStateOf(state.figureYOffset.toFloat()) }
                        // 单个预览：岛高取中号 regular 档（66dp），与真实 widget 的 IslandScene 计算一致
                        IslandFigurePreview(
                            file = state.figureFile,
                            baseIslandHeight = MEDIUM_ISLAND_HEIGHT_REGULAR.dp,
                            yOffset = previewOffset.roundToInt(),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                        )
                        // 形象 Y 偏移滑动条（仅在有形象时显示）
                        if (state.figureFile != null) {
                            OffsetSlider(
                                label = stringResource(R.string.setting_widget_figure_offset_label),
                                value = previewOffset,
                                valueText = stringResource(R.string.setting_widget_figure_offset_value, previewOffset.roundToInt()),
                                range = 30f..60f,
                                onValueChange = { previewOffset = it },
                                onValueChangeFinished = {
                                    vm.setFigureYOffset(previewOffset.roundToInt()) { toaster.show(actionFailed, type = ToastType.Error) }
                                }
                            )
                        }
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = {
                                    imagePicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                enabled = !state.importing,
                                shape = MaterialTheme.shapes.medium
                            ) {
                                if (state.importing) {
                                    InlineSpinner(size = 18.dp)
                                } else {
                                    Icon(Icons.Rounded.CloudUpload, null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    if (state.figureFile != null) {
                                        stringResource(R.string.setting_widget_figure_replace)
                                    } else {
                                        stringResource(R.string.setting_widget_figure_upload)
                                    }
                                )
                            }
                            if (state.figureFile != null) {
                                TextButton(
                                    onClick = { vm.clearFigure { toaster.show(actionFailed, type = ToastType.Error) } },
                                    enabled = !state.importing
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.setting_widget_figure_clear),
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                        Text(
                            text = stringResource(R.string.setting_widget_figure_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp)
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }

    if (showDatePicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = state.companionDate
                ?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
                ?: System.currentTimeMillis()
        )
        EvoliaDatePickerDialog(
            state = datePickerState,
            onDismissRequest = { showDatePicker = false },
            confirmText = stringResource(R.string.confirm),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                // DatePicker 的选中值是 UTC 零点毫秒，按 UTC 还原日期
                datePickerState.selectedDateMillis?.let { millis ->
                    val date = Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).toLocalDate()
                    vm.setCompanionDate(date) { toaster.show(actionFailed, type = ToastType.Error) }
                }
                showDatePicker = false
            }
        )
    }
}

/** 单条 Y 偏移滑动条（步长 1）；小号范围 [20, 50]、中号范围 [30, 60]。 */
@Composable
private fun OffsetSlider(
    label: String,
    value: Float,
    valueText: String,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit
) {
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = range,
            steps = (range.endInclusive.toInt() - range.start.toInt() - 1).coerceAtLeast(0),
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            text = valueText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun companionDateSubtitle(state: SettingWidgetUiState, dateFormatter: DateTimeFormatter): String {
    val date = state.companionDate ?: return stringResource(R.string.setting_widget_companion_date_unset)
    val formatted = date.format(dateFormatter)
    val daysText = state.daysTogether?.let { days ->
        pluralStringResource(R.plurals.setting_widget_days_together, days, days)
    } ?: return formatted
    return if (state.isManualDate) {
        stringResource(R.string.setting_widget_companion_date_manual_fmt, formatted, daysText)
    } else {
        stringResource(
            R.string.setting_widget_companion_date_auto_fmt,
            formatted,
            daysText,
            stringResource(R.string.setting_widget_companion_date_auto_note)
        )
    }
}

@Composable
private fun nextAnniversarySubtitle(anniversary: NextAnniversary?): String {
    if (anniversary == null) {
        return stringResource(R.string.setting_widget_next_anniversary_none)
    }
    val separator = stringResource(R.string.widget_island_anniversary_name_separator)
    // 纪念日每年重复，只展示月日；用系统 locale 的月日格式（中文「M月d日」、英文「MMMM d」等）
    val monthDayFormat = remember {
        DateTimeFormatter.ofPattern(
            android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMMd"),
            Locale.getDefault()
        )
    }
    val days = anniversary.daysUntil
    return stringResource(
        R.string.setting_widget_next_anniversary_fmt,
        anniversary.labels.joinToString(separator),
        anniversary.date.format(monthDayFormat),
        pluralStringResource(R.plurals.setting_widget_countdown_days, days, days)
    )
}

/**
 * 浮岛形象预览：占位背景 + Box 叠层（岛体在底层、形象在顶层，BottomCenter 对齐）。
 * 与小组件 [me.rerere.rikkahub.widget.island.IslandScene] 的叠层逻辑一致，
 * 用户能直接看到「形象压在浮岛上」的真实效果，而不是两个独立图片。
 *
 * [baseIslandHeight] 决定岛体与形象的整体缩放（当前取中号 regular 档 66dp）。
 * 预览框高度按「岛实际高度 + 形象向上空间 + 底部留白」推导，避免显得空荡。
 */
@Composable
private fun IslandFigurePreview(
    file: File?,
    baseIslandHeight: Dp,
    yOffset: Int = 0,
    modifier: Modifier = Modifier
) {
    val style = IslandTimeStyle.fromHour(LocalTime.now().hour)
    // 岛宽按 3:2 + ISLAND_WIDTH_BOOST_DP；形象按「岛宽×FIGURE_WIDTH_RATIO + FIGURE_WIDTH_BOOST_DP」，
    // 与真实 widget 的 IslandScene 计算完全一致，预览即所见。
    val baseIslandWidth = baseIslandHeight * ISLAND_BODY_ASPECT
    val islandWidth = baseIslandWidth + ISLAND_WIDTH_BOOST_DP.dp
    val islandHeightActual = baseIslandHeight + ISLAND_WIDTH_BOOST_DP.dp / ISLAND_BODY_ASPECT
    val figureWidth = (baseIslandWidth.value * FIGURE_WIDTH_RATIO + FIGURE_WIDTH_BOOST_DP).dp
    // 按图片真实宽高比推导形象占高（只解码边界，不分配像素），没有文件时用 1.5 估算；
    // 叠加 60dp = Y 偏移范围上限的头顶空间，保证拖到 60 时形象也不被裁
    val figureAspect = remember(file) {
        if (file == null) return@remember 1.5f
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts)
        if (opts.outWidth > 0 && opts.outHeight > 0) {
            (opts.outHeight.toFloat() / opts.outWidth).coerceIn(0.8f, 2.5f)
        } else 1.5f
    }
    val figureAssumedHeight = figureWidth.value * figureAspect
    // 叠层 Box 高度 = 岛实际高 + 形象高（不含偏移头顶空间）
    val stackContentHeight = islandHeightActual.value + figureAssumedHeight
    // 预览框高度 = 叠层高 + 60dp（Y 偏移范围上限的头顶空间），多余空间由外层 Center 均分到上下
    val previewBoxHeight = stackContentHeight + 60f
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(previewBoxHeight.dp)
            .clip(RoundedCornerShape(20.dp))
            .drawableContent(IslandVisuals.backgroundFor(style)),
        // 叠层整体在预览框内垂直居中（widget 是贴底，预览改为居中避免上下空白不均）
        contentAlignment = Alignment.Center
    ) {
        // 叠层 Box：岛体 + 形象，BottomCenter 对齐
        Box(
            modifier = Modifier
                .width(islandWidth)
                .height(stackContentHeight.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            // 底层：岛体
            Spacer(
                modifier = Modifier
                    .width(islandWidth)
                    .height(islandHeightActual)
                    .drawableContent(IslandVisuals.assets.islandBody)
            )
            // 顶层：形象（叠在岛体上方，BottomCenter 对齐 + bottom padding 推高）
            if (file != null) {
                AsyncImage(
                    model = file,
                    contentDescription = stringResource(R.string.widget_island_figure_cd),
                    modifier = Modifier
                        .width(figureWidth)
                        .fillMaxSize()
                        .padding(bottom = yOffset.dp),  // 正值向上浮
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.BottomCenter
                )
            } else {
                Text(
                    text = stringResource(R.string.setting_widget_figure_none),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(16.dp)
                )
            }
        }
    }
}

/**
 * 把资源 drawable 画在自身范围内，铺满。
 * 占位视觉里的背景与阴影是渐变 / 形状 drawable，`painterResource` 只支持
 * 矢量与位图，直接用会抛 IllegalArgumentException；这里直接画到 Canvas，三种资源类型都能预览。
 */
@Composable
private fun Modifier.drawableContent(@DrawableRes id: Int): Modifier {
    val context = LocalContext.current
    val drawable = remember(id) { ContextCompat.getDrawable(context, id) }
    if (drawable == null) return this
    return drawBehind {
        // 有固有尺寸的资源（矢量 / 位图）保持比例居中，与小组件里的 ContentScale.Fit 一致；
        // 渐变、形状这类没有固有尺寸的资源直接铺满
        val intrinsicWidth = drawable.intrinsicWidth
        val intrinsicHeight = drawable.intrinsicHeight
        if (intrinsicWidth > 0 && intrinsicHeight > 0) {
            val scale = minOf(size.width / intrinsicWidth, size.height / intrinsicHeight)
            val width = (intrinsicWidth * scale).roundToInt()
            val height = (intrinsicHeight * scale).roundToInt()
            val left = ((size.width - width) / 2).roundToInt()
            val top = ((size.height - height) / 2).roundToInt()
            drawable.setBounds(left, top, left + width, top + height)
        } else {
            drawable.setBounds(0, 0, size.width.toInt(), size.height.toInt())
        }
        drawable.draw(drawContext.canvas.nativeCanvas)
    }
}
