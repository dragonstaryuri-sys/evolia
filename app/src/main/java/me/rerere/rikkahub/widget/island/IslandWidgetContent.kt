package me.rerere.rikkahub.widget.island

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.widget.IslandWidgetSnapshot
import me.rerere.rikkahub.ui.activity.ShortcutHandlerActivity
import java.time.LocalTime
import kotlin.math.roundToInt

private val TextPrimary = ColorProvider(day = Color(0xFF2D3050), night = Color(0xFFEEF0FF))
private val TextSecondary = ColorProvider(day = Color(0xFF6F7396), night = Color(0xFFB4B8D9))
private val TextAccent = ColorProvider(day = Color(0xFF6750A4), night = Color(0xFFCBBEFF))

/** 上半与下半之间的浅分隔线颜色 */
private val DividerColor = ColorProvider(day = Color(0x14000000), night = Color(0x14FFFFFF))

// 寄语版面容量（宽度单位 = 一个全角字符）。按「文字区宽度 ÷ 字号 × 行数」估算，再留一成给折行损耗；
// 紧凑档对应约 250dp 宽，标准档对应约 360dp 宽（见 IslandGlanceWidget 的尺寸声明）
private const val MEDIUM_QUOTE_UNITS_COMPACT = 88
private const val MEDIUM_QUOTE_UNITS_REGULAR = 128
private const val ANNIVERSARY_NAME_UNITS = 16

/**
 * 形象宽度相对岛宽的比例。叠层后形象底部平台会盖住岛的中央草皮，
 * 比例太大时岛两侧完全露不出来；0.55 让岛体左右两侧各留约 22% 的草皮可见。
 */
internal const val FIGURE_WIDTH_RATIO = 0.55f

/**
 * 形象最大高度相对岛高的倍数。叠层布局下形象可以比岛高（形象头部露出岛顶），
 * 但不能超过 2.6 倍——再高就会撑爆整个 widget。
 */
private const val FIGURE_MAX_HEIGHT_RATIO = 2.6f

/** 中号（4×2）小组件统一岛高：纪念日与寄语中号共用同一套尺寸，视觉上岛体大小一致 */
internal const val MEDIUM_ISLAND_HEIGHT_COMPACT = 58
internal const val MEDIUM_ISLAND_HEIGHT_REGULAR = 66

/** 岛体图真实像素宽高比（1536×1024 = 3:2）；高度定了宽度就定，避免 ContentScale.Fit 留白 */
internal const val ISLAND_BODY_ASPECT = 3f / 2f

/** 岛体宽度整体加 5dp：宽度增量按 3:2 反推高度同步放大，保证不变形 */
internal const val ISLAND_WIDTH_BOOST_DP = 5f

/** 形象宽度在「原岛宽 × [FIGURE_WIDTH_RATIO]」基础上整体再加 5dp */
internal const val FIGURE_WIDTH_BOOST_DP = 5f

/** 点击进入主 Agent 对话页（与「角色快捷键」小组件同一条深链路由） */
internal fun openAssistantIntent(context: Context, assistantId: String): Intent =
    Intent(context, ShortcutHandlerActivity::class.java).apply {
        action = Intent.ACTION_VIEW
        data = Uri.parse("evolia://assistant/$assistantId")
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }

/** 小组件根容器：背景取自 [IslandVisuals]（按时段解析，当前恒为占位背景），整块可点击进入对话 */
@Composable
internal fun IslandWidgetFrame(
    context: Context,
    snapshot: IslandWidgetSnapshot,
    content: @Composable () -> Unit
) {
    val style = IslandTimeStyle.fromHour(LocalTime.now().hour)
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ImageProvider(IslandVisuals.backgroundFor(style)))
            .cornerRadius(28.dp)
            .clickable(actionStartActivity(openAssistantIntent(context, snapshot.boundAssistantId)))
    ) {
        content()
    }
}

/**
 * 浮岛场景：Box 叠层——岛体在底层、形象在顶层，默认 BottomCenter 对齐，
 * 形象底部压在岛体顶部（形象自带的平台部分与浮岛的草皮平台自然衔接，类似 p2 效果）。
 * 未上传形象时只显示岛体。
 *
 * 调用方必须通过 [modifier] 给定有界高度。
 * [density] 是屏幕密度（Glance 组合里拿不到 Compose 的 LocalDensity，由调用方从 Context 传入）。
 * [contentAlignment] 默认 BottomCenter；寄语中号等需要垂直居中时传 Alignment.Center。
 */
@Composable
internal fun IslandScene(
    modifier: GlanceModifier,
    islandHeight: Dp,
    figure: Bitmap?,
    density: Float,
    figureYOffset: Int = 0,
    contentAlignment: Alignment = Alignment.BottomCenter
) {
    // 岛体图真实像素宽高比 3:2（1536×1024），高度定了宽度就定，避免 Fit 留白/变形；
    // 整体按 ISLAND_WIDTH_BOOST_DP 加宽，高度同步按 3:2 反推放大（不变形）
    val baseIslandWidth = islandHeight * ISLAND_BODY_ASPECT
    val islandWidth = baseIslandWidth + ISLAND_WIDTH_BOOST_DP.dp
    val islandHeightActual = islandHeight + ISLAND_WIDTH_BOOST_DP.dp / ISLAND_BODY_ASPECT
    // 形象先按「岛宽 ×比例 + FIGURE_WIDTH_BOOST_DP」算目标宽度，再按高度反缩兜底
    val targetWidthDp = baseIslandWidth.value * FIGURE_WIDTH_RATIO + FIGURE_WIDTH_BOOST_DP
    val targetWidthPx = (targetWidthDp * density).roundToInt().coerceAtLeast(1)
    val maxFigureHeightPx = (islandHeightActual.value * density * FIGURE_MAX_HEIGHT_RATIO).roundToInt().coerceAtLeast(1)
    val scaledFigure = figure?.let { source ->
        remember(source, targetWidthPx, maxFigureHeightPx) {
            val (width, height) = figureDisplaySize(
                sourceWidth = source.width,
                sourceHeight = source.height,
                targetWidthPx = targetWidthPx,
                maxHeightPx = maxFigureHeightPx
            )
            Bitmap.createScaledBitmap(source, width, height, true)
        }
    }
    // Y 偏移：正值向上浮（BottomCenter 对齐时，增加 bottom padding 会把形象向上推）
    val offsetDp = figureYOffset.dp
    Box(
        modifier = modifier,
        contentAlignment = contentAlignment
    ) {
        // 底层：岛体（实际高度按 3:2 同步放大）
        Image(
            provider = ImageProvider(IslandVisuals.assets.islandBody),
            contentDescription = null,
            modifier = GlanceModifier
                .width(islandWidth)
                .height(islandHeightActual),
            contentScale = ContentScale.Fit
        )
        // 顶层：形象（叠在岛体上方，BottomCenter 对齐 + bottom padding 推高）
        if (scaledFigure != null) {
            Image(
                provider = ImageProvider(scaledFigure),
                contentDescription = null,
                modifier = GlanceModifier.padding(bottom = offsetDp),
                contentScale = ContentScale.Fit
            )
        }
    }
}

/**
 * 形象的展示像素尺寸：宽度优先对齐目标宽度（岛宽 × 比例），但高度不超过 [maxHeightPx]；
 * 若按宽度算出的高度超限，则改按 [maxHeightPx] 反算宽度（等比收缩）。
 * 原图比目标宽度还小时不放大。
 */
internal fun figureDisplaySize(
    sourceWidth: Int,
    sourceHeight: Int,
    targetWidthPx: Int,
    maxHeightPx: Int
): Pair<Int, Int> {
    if (sourceWidth <= 0 || sourceHeight <= 0 || targetWidthPx <= 0 || maxHeightPx <= 0) return 1 to 1
    val maxW = targetWidthPx.coerceAtMost(sourceWidth)
    val maxH = maxHeightPx.coerceAtMost(sourceHeight)
    // 按宽度先算一次
    val byWidthH = Math.round(sourceHeight.toDouble() * maxW / sourceWidth).toInt()
    return if (byWidthH <= maxH) {
        maxW to byWidthH.coerceAtLeast(1)
    } else {
        // 按高度反算宽度
        val byHeightW = Math.round(sourceWidth.toDouble() * maxH / sourceHeight).toInt()
        byHeightW.coerceAtLeast(1) to maxH
    }
}

@Composable
private fun CompanionDaysText(context: Context, days: Int?, style: TextStyle) {
    val text = if (days != null) {
        context.resources.getQuantityString(R.plurals.widget_island_companion_days, days, days)
    } else {
        // 取不到相伴日期且用户未设置：不猜测日期，引导去管理页设置
        context.getString(R.string.widget_island_companion_days_unset)
    }
    Text(text = text, style = style, maxLines = 1)
}

private fun countdownText(context: Context, days: Int): String =
    context.resources.getQuantityString(R.plurals.widget_island_countdown, days, days)

private fun displayQuote(context: Context, snapshot: IslandWidgetSnapshot): String =
    snapshot.quote.ifBlank { context.getString(R.string.widget_island_default_quote) }

private fun displayAuthor(context: Context, snapshot: IslandWidgetSnapshot): String =
    context.getString(R.string.widget_island_quote_author_fmt, snapshot.quoteAuthor)

private fun anniversaryNames(context: Context, snapshot: IslandWidgetSnapshot, maxUnits: Int = ANNIVERSARY_NAME_UNITS): String {
    val separator = context.getString(R.string.widget_island_anniversary_name_separator)
    return WidgetTextFit.fit(snapshot.nextAnniversary?.labels?.joinToString(separator).orEmpty(), maxUnits)
}

/**
 * 是否使用紧凑布局：IslandGlanceWidget 为中号 / 大号声明了 250dp 与 375dp 两档宽度，
 * 取中间值做分界。小号只有一档，不会走到紧凑分支。
 */
@Composable
private fun compactWidth(): Boolean = LocalSize.current.width < COMPACT_WIDTH_THRESHOLD

private val COMPACT_WIDTH_THRESHOLD = 305.dp

// ========================= 纪念日小组件 =========================

/**
 * 小号（2×2）：上半浮岛+形象（与中号同尺寸，保证视觉一致），下半「大数字 + 天 + 相伴时光」三层信息。
 * 视觉层级：相伴天数数字（第一焦点）> 浮岛形象（第二）> 「相伴时光」辅助小字。
 */
@Composable
internal fun AnniversarySmallContent(context: Context, snapshot: IslandWidgetSnapshot) {
    IslandWidgetFrame(context, snapshot) {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 上半：岛高沿用中号 regular 档（66dp），让小号与中号的岛/形象大小一致
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .defaultWeight(),
                contentAlignment = Alignment.BottomCenter
            ) {
                IslandScene(
                    modifier = GlanceModifier.fillMaxHeight(),
                    islandHeight = MEDIUM_ISLAND_HEIGHT_REGULAR.dp,
                    figure = snapshot.figure,
                    density = context.resources.displayMetrics.density,
                    figureYOffset = snapshot.figureYOffset
                )
            }
            Spacer(modifier = GlanceModifier.height(4.dp))
            // 下半：大数字 + 「天」小字（同一行，数字大、天字小）
            if (snapshot.daysTogether != null) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = snapshot.daysTogether.toString(),
                        style = TextStyle(
                            color = TextPrimary,
                            fontSize = 28.sp,  // 18sp × 1.5 倍
                            fontWeight = FontWeight.Bold
                        ),
                        maxLines = 1
                    )
                    Spacer(modifier = GlanceModifier.width(2.dp))
                    // 「天」紧跟数字，字号明显小于数字
                    Text(
                        text = context.getString(R.string.widget_island_companion_days_unit),
                        style = TextStyle(
                            color = TextSecondary,
                            fontSize = 12.sp
                        ),
                        maxLines = 1
                    )
                }
                Spacer(modifier = GlanceModifier.height(2.dp))
                // 辅助小字「相伴时光」
                Text(
                    text = context.getString(R.string.widget_island_companion_time_caption),
                    style = TextStyle(
                        color = TextSecondary,
                        fontSize = 10.sp
                    ),
                    maxLines = 1
                )
            } else {
                // 未设置相伴日期：引导文案
                CompanionDaysText(
                    context = context,
                    days = null,
                    style = TextStyle(
                        color = TextSecondary,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )
                )
            }
        }
    }
}

/**
 * 中号（4×2）：上半「左侧相伴大数字 + 右侧浮空岛」，下半「纪念日倒计时」（浅分隔线隔开）。
 * 相伴天数是第一视觉焦点（最大加粗），倒计时次级（中等字号）。
 */
@Composable
internal fun AnniversaryMediumContent(context: Context, snapshot: IslandWidgetSnapshot) {
    val compact = compactWidth()
    val anniversary = snapshot.nextAnniversary
    val showCountdown = snapshot.countdownEnabled && anniversary != null

    IslandWidgetFrame(context, snapshot) {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(horizontal = if (compact) 14.dp else 16.dp, vertical = if (compact) 10.dp else 12.dp)
        ) {
            // ========== 上半：左侧数字 + 右侧岛 ==========
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .defaultWeight(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 左侧信息区（占满剩余空间 ≈60%）：装饰小标题 → 大数字 → 说明小字；
                // 加一段左内边距整体右移，让文字离右侧小岛更近，避免左侧留白过多
                Column(modifier = GlanceModifier.defaultWeight().padding(start = if (compact) 12.dp else 14.dp)) {
                    Text(
                        text = context.getString(R.string.widget_island_journey_label),
                        style = TextStyle(
                            color = TextSecondary,
                            fontSize = if (compact) 9.sp else 10.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1
                    )
                    Spacer(modifier = GlanceModifier.height(if (compact) 2.dp else 3.dp))
                    // 大数字：相伴天数是第一视觉焦点
                    if (snapshot.daysTogether != null) {
                        Text(
                            text = snapshot.daysTogether.toString(),
                            style = TextStyle(
                                color = TextPrimary,
                                fontSize = if (compact) 36.sp else 44.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1
                        )
                    } else {
                        // 未设置相伴日期：不猜日期，引导文案
                        Text(
                            text = context.getString(R.string.widget_island_companion_days_unset),
                            style = TextStyle(color = TextSecondary, fontSize = if (compact) 12.sp else 13.sp),
                            maxLines = 2
                        )
                    }
                    if (snapshot.daysTogether != null) {
                        Spacer(modifier = GlanceModifier.height(1.dp))
                        Text(
                            text = context.getString(R.string.widget_island_companion_caption),
                            style = TextStyle(
                                color = TextSecondary,
                                fontSize = if (compact) 10.sp else 11.sp
                            ),
                            maxLines = 1
                        )
                    }
                }
                // 右侧浮空岛（固定宽度 ≈40%）：与左侧间距 12dp，岛稍微放大但不挤压文字
                Spacer(modifier = GlanceModifier.width(12.dp))
                Box(
                    modifier = GlanceModifier
                        .width(if (compact) 100.dp else 110.dp)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    IslandScene(
                        modifier = GlanceModifier.fillMaxHeight(),
                        islandHeight = (if (compact) MEDIUM_ISLAND_HEIGHT_COMPACT else MEDIUM_ISLAND_HEIGHT_REGULAR).dp,
                        figure = snapshot.figure,
                        density = context.resources.displayMetrics.density,
                        figureYOffset = snapshot.figureYOffset
                    )
                }
            }

            // ========== 浅分隔线（仅在显示倒计时时才画，避免空荡区域） ==========
            if (showCountdown) {
                Spacer(modifier = GlanceModifier.height(if (compact) 8.dp else 10.dp))
                Row(
                    modifier = GlanceModifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(DividerColor)
                ) {}
                Spacer(modifier = GlanceModifier.height(if (compact) 8.dp else 10.dp))
            }

            // ========== 下半：倒计时区 ==========
            if (showCountdown) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 左侧：纪念日名说明（小字）——起始缩进与上半相伴天数保持一致左对齐
                    Column(modifier = GlanceModifier.defaultWeight().padding(start = if (compact) 12.dp else 14.dp)) {
                        Text(
                            text = context.getString(
                                R.string.widget_island_countdown_caption_fmt,
                                anniversaryNames(context, snapshot, if (compact) 10 else ANNIVERSARY_NAME_UNITS)
                            ),
                            style = TextStyle(
                                color = TextSecondary,
                                fontSize = if (compact) 11.sp else 12.sp
                            ),
                            maxLines = 1
                        )
                        Spacer(modifier = GlanceModifier.height(2.dp))
                        // 倒计时数字：中号，明显小于上半相伴天数
                        Text(
                            text = countdownText(context, anniversary!!.daysUntil),
                            style = TextStyle(
                                color = TextAccent,
                                fontSize = if (compact) 16.sp else 18.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            maxLines = 1
                        )
                    }
                    // 右侧：辅助文案
                    Spacer(modifier = GlanceModifier.width(8.dp))
                    Text(
                        text = context.getString(R.string.widget_island_countdown_hint),
                        style = TextStyle(
                            color = TextSecondary,
                            fontSize = if (compact) 9.sp else 10.sp
                        ),
                        maxLines = 1
                    )
                }
            }
        }
    }
}

// ========================= 每日寄语小组件 =========================

/** 便签纸面颜色：奶油淡黄（浅色）/ 深奶油底（夜间），与浮岛背景解耦 */
private val NotePaperColor = ColorProvider(day = Color(0xFFF5EBC5), night = Color(0xFF4A4436))

/** 便签正文：深橄榄灰绿（浅色）/ 暖米色（夜间） */
private val NoteBodyColor = ColorProvider(day = Color(0xFF4D5945), night = Color(0xFFE8E2CC))

/** 便签品牌文字：品牌绿（浅色）/ 暖米色（夜间） */
private val NoteBrandColor = ColorProvider(day = Color(0xFF71875F), night = Color(0xFFC4CDA8))

/** 便签辅助小字（副标题 / 署名）：低饱和灰橄榄（浅色）/ 浅灰（夜间） */
private val NoteCaptionColor = ColorProvider(day = Color(0xFF8A8B70), night = Color(0xFFB5B29A))

/**
 * 中号（4×2）：独立奶油便签——不再使用浮岛背景与形象，整张组件即一张贴在桌面的便签。
 *
 * 布局（Box 叠层）：
 * - 底层：奶油淡黄色圆角纸面（[NotePaperColor]，圆角 16dp，占满组件）。
 * - 右上角：半透明鼠尾草绿色纸胶带（固定装饰，不随寄语变化），部分延伸出纸张边缘。
 * - 内容列（从上到下）：Evolia 品牌标识（固定文字，非寄语内容）→ 辅助小标 → 寄语正文 → 署名。
 *
 * 正文与署名来源不变：[displayQuote] / [displayAuthor]，默认值与署名逻辑在数据层。
 */
@Composable
internal fun QuoteMediumContent(context: Context, snapshot: IslandWidgetSnapshot) {
    val compact = compactWidth()
    // 根容器：不设背景（透明），透出桌面壁纸；contentAlignment=TopEnd 供胶带定位
    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .clickable(actionStartActivity(openAssistantIntent(context, snapshot.boundAssistantId))),
        contentAlignment = Alignment.TopEnd
    ) {
        // 便签纸面：四周留透明边距（10dp），直角小纸
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(10.dp)
                .background(NotePaperColor)
                .padding(horizontal = if (compact) 12.dp else 14.dp, vertical = if (compact) 7.dp else 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 顶部品牌区：Evolia + 辅助小标钉在纸面上部
            Text(
                text = "Evolia",
                style = TextStyle(
                    color = NoteBrandColor,
                    fontSize = if (compact) 10.sp else 11.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                ),
                maxLines = 1
            )
            Spacer(modifier = GlanceModifier.height(if (compact) 2.dp else 3.dp))
            Text(
                text = context.getString(R.string.widget_island_note_subtitle),
                style = TextStyle(
                    color = NoteCaptionColor,
                    fontSize = 6.5.sp,
                    textAlign = TextAlign.Center
                ),
                maxLines = 1
            )
            // 正文弹性填充中间剩余空间（fillMaxHeight + defaultWeight），最多 4 行；
            // Box 包裹让短寄语也在中间区域垂直居中，而不是贴顶
            Box(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .defaultWeight(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = WidgetTextFit.fit(
                        displayQuote(context, snapshot),
                        if (compact) MEDIUM_QUOTE_UNITS_COMPACT else MEDIUM_QUOTE_UNITS_REGULAR
                    ),
                    style = TextStyle(
                        color = NoteBodyColor,
                        fontSize = if (compact) 12.sp else 13.sp,
                        textAlign = TextAlign.Center
                    ),
                    maxLines = 4
                )
            }
            Spacer(modifier = GlanceModifier.height(if (compact) 3.dp else 4.dp))
            // 署名：右对齐，钉在纸面底部，低对比度小字号
            Text(
                text = displayAuthor(context, snapshot),
                modifier = GlanceModifier.fillMaxWidth(),
                style = TextStyle(
                    color = NoteCaptionColor,
                    fontSize = if (compact) 9.sp else 10.sp,
                    textAlign = TextAlign.End
                ),
                maxLines = 1
            )
        }
        // 右上角纸胶带（后声明在上层）：贴根边缘，越出纸（10dp 边距）约 10dp，悬空段更长更像按在桌面上
        Image(
            provider = ImageProvider(R.drawable.widget_quote_note_tape),
            contentDescription = null,
            modifier = GlanceModifier
                .width(54.dp)
                .height(18.dp)
        )
    }
}
