package me.rerere.rikkahub.widget.island

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import me.rerere.rikkahub.common.utils.LogUtil
import me.rerere.rikkahub.data.widget.IslandWidgetController
import me.rerere.rikkahub.data.widget.IslandWidgetSnapshot
import org.koin.core.context.GlobalContext
import kotlin.math.roundToInt

/**
 * 浮岛小组件公共基类：纪念日（小号 / 中号）与每日寄语（中号）共用同一套流程。
 *
 * - 自动绑定主 Agent：每次渲染都取当前主 Agent，并把它的 ID 同步进本实例的 Glance 状态；
 *   主 Agent 变化后已有实例在下次刷新时自动重绑，不存在写死某个 Agent 的逻辑；
 * - 应用级数据（相伴日期、形象、寄语、纪念日）不按实例保存，每个实例只存 [BOUND_ASSISTANT_ID_KEY]；
 * - 桌面实例被删除时，Glance 会自动清理该实例的状态（GlanceAppWidgetReceiver.onDeleted）。
 *
 * 布局按宽度分档：[sizeModes] 声明本小组件可能出现的几种尺寸（见 [MEDIUM_SIZES]），
 * 内容里通过 `androidx.glance.LocalSize` 选用标准或紧凑布局。同一个「4 列」在不同桌面网格上宽度差别很大
 * （4 列网格约 360dp 以上，5 列网格只有约 250dp），只给一套布局时窄网格上文字会被截断。
 */
abstract class IslandGlanceWidget(
    private val sizeModes: Set<DpSize>
) : GlanceAppWidget() {
    override val sizeMode: SizeMode =
        if (sizeModes.size == 1) SizeMode.Single else SizeMode.Responsive(sizeModes)

    override val stateDefinition: GlanceStateDefinition<*> = PreferencesGlanceStateDefinition

    /** 形象展示区的最长边（dp），按密度换算成解码上限；RemoteViews 原样传输位图，不能取全尺寸图 */
    protected abstract val figureAreaDp: Int

    /** 各尺寸的内容布局 */
    protected abstract val content: @Composable (Context, IslandWidgetSnapshot) -> Unit

    final override suspend fun provideGlance(context: Context, id: GlanceId) {
        val controller: IslandWidgetController = GlobalContext.get().get()
        val snapshot = controller.loadSnapshot(figureMaxEdgePx(context))
        syncBoundAssistant(context, id, snapshot.boundAssistantId)
        // Responsive 模式下 content 会按 sizeModes 各组合一次，数据只在这里加载一次
        provideContent { content(context, snapshot) }
    }

    private fun figureMaxEdgePx(context: Context): Int =
        (figureAreaDp * context.resources.displayMetrics.density).roundToInt().coerceIn(96, MAX_FIGURE_EDGE_PX)

    companion object {
        private const val TAG = "IslandWidget"

        /** 位图解码上限：单张图进 RemoteViews 的体积约 320×320×4 ≈ 400KB，再多会有 binder 超限风险 */
        const val MAX_FIGURE_EDGE_PX = 320

        // 系统按「不超过小组件实际尺寸的最大一档」选布局，所以声明的尺寸必须不大于真实尺寸：
        // 4 列在 4 列网格上实测约 368dp（Pixel 启动器），标准档取 360dp；声明 375dp 会因放不下而回落到紧凑档
        private val REGULAR_WIDTH = 360.dp

        /** 中号（4×2）的两档宽度：紧凑 = 5 列网格上的 4 列或被拖窄，标准 = 4 列网格上的 4 列 */
        val MEDIUM_SIZES = setOf(DpSize(250.dp, 110.dp), DpSize(REGULAR_WIDTH, 110.dp))

        /** 本实例绑定的主 Agent ID */
        val BOUND_ASSISTANT_ID_KEY = stringPreferencesKey("bound_assistant_id")

        /** 把当前主 Agent 同步进实例状态；一致时不写盘 */
        private suspend fun syncBoundAssistant(context: Context, id: GlanceId, assistantId: String) {
            runCatching {
                val prefs: Preferences = getAppWidgetState(context, PreferencesGlanceStateDefinition, id)
                if (prefs[BOUND_ASSISTANT_ID_KEY] != assistantId) {
                    updateAppWidgetState(context, PreferencesGlanceStateDefinition, id) { state ->
                        state.toMutablePreferences().apply { this[BOUND_ASSISTANT_ID_KEY] = assistantId }
                    }
                }
            }.onFailure {
                // 绑定状态只是实例记录，写失败不影响本次渲染
                LogUtil.w(TAG, "sync bound assistant failed: ${it.message}")
            }
        }
    }
}

/** 纪念日 · 小号（2×2）：只有一种尺寸，不需要分档 */
class AnniversarySmallWidget : IslandGlanceWidget(setOf(DpSize(110.dp, 110.dp))) {
    override val figureAreaDp = 96
    override val content: @Composable (Context, IslandWidgetSnapshot) -> Unit =
        { context, snapshot -> AnniversarySmallContent(context, snapshot) }
}

/** 纪念日 · 中号（4×2） */
class AnniversaryMediumWidget : IslandGlanceWidget(MEDIUM_SIZES) {
    override val figureAreaDp = 150
    override val content: @Composable (Context, IslandWidgetSnapshot) -> Unit =
        { context, snapshot -> AnniversaryMediumContent(context, snapshot) }
}

/** 每日寄语 · 中号（4×2） */
class QuoteMediumWidget : IslandGlanceWidget(MEDIUM_SIZES) {
    override val figureAreaDp = 120
    override val content: @Composable (Context, IslandWidgetSnapshot) -> Unit =
        { context, snapshot -> QuoteMediumContent(context, snapshot) }
}
