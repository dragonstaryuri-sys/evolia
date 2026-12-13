package me.rerere.rikkahub.widget.island

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import me.rerere.rikkahub.common.utils.LogUtil
import me.rerere.rikkahub.core.data.repository.MilestoneRepository
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getMainAssistant
import me.rerere.rikkahub.data.widget.IslandWidgetRefresher
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.uuid.Uuid

/**
 * 浮岛小组件刷新器的 Glance 实现。
 *
 * 两条刷新来源：
 * 1. 业务侧显式调用（相伴日期 / 开关 / 形象 / 寄语 / 里程碑变更后）；
 * 2. [start] 启动的自动刷新：观察设置与主 Agent 的纪念日数据，真正影响小组件的字段变化时
 *    才重绘（debounce），App 每次冷启动也会刷新一次以校正天数与主 Agent 绑定。
 *
 * 只影响桌面展示，不参与任何业务执行流程。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GlanceIslandWidgetRefresher(
    private val context: Context,
    private val settingsStore: SettingsStore,
    private val milestoneRepo: MilestoneRepository
) : IslandWidgetRefresher {
    companion object {
        private const val TAG = "IslandWidgetRefresher"
        private const val REFRESH_DEBOUNCE_MS = 500L
    }

    private data class WidgetRefreshKey(
        val mainAssistantId: String,
        val companionDate: String,
        val countdownEnabled: Boolean,
        val figure: String,
        val figureYOffset: Int,
        val quote: String,
        val quoteAuthor: String
    )

    private val anniversaryReceivers = listOf(
        AnniversarySmallWidgetReceiver::class.java,
        AnniversaryMediumWidgetReceiver::class.java
    )
    private val quoteReceivers = listOf(
        QuoteMediumWidgetReceiver::class.java
    )
    private val anniversaryWidgets = listOf<GlanceAppWidget>(
        AnniversarySmallWidget(),
        AnniversaryMediumWidget()
    )
    private val quoteWidgets = listOf<GlanceAppWidget>(
        QuoteMediumWidget()
    )

    private val started = AtomicBoolean(false)

    override suspend fun refreshAll() {
        refreshAnniversaryWidgets()
        refreshQuoteWidgets()
    }

    override suspend fun refreshAnniversaryWidgets() =
        refresh(anniversaryReceivers, anniversaryWidgets)

    override suspend fun refreshQuoteWidgets() =
        refresh(quoteReceivers, quoteWidgets)

    private suspend fun refresh(
        receivers: List<Class<out IslandWidgetReceiver>>,
        widgets: List<GlanceAppWidget>
    ) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val hasInstances = receivers.any {
            manager.getAppWidgetIds(ComponentName(context, it)).isNotEmpty()
        }
        if (!hasInstances) return

        widgets.forEach { widget ->
            runCatching { widget.updateAll(context) }
                .onFailure { LogUtil.w(TAG, "update widget failed: ${it.message}") }
        }
    }

    /** 启动自动刷新（幂等），在应用级协程作用域里常驻。 */
    @OptIn(FlowPreview::class)
    fun start(scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        scope.launch(Dispatchers.Default) {
            val settingsKey = settingsStore.settingsFlow
                .map { it.toWidgetRefreshKey() }
                .distinctUntilChanged()
            val anniversaryKey = settingsStore.settingsFlow
                .map { it.getMainAssistant()?.id }
                .distinctUntilChanged()
                .flatMapLatest { mainId -> anniversarySignature(mainId) }
                .distinctUntilChanged()

            combine(settingsKey, anniversaryKey) { settings, anniversaries ->
                settings to anniversaries
            }.debounce(REFRESH_DEBOUNCE_MS).collect { (settings, _) ->
                // settings 为 null 表示启动初期的 dummy 快照，等真实设置到达后再刷新
                if (settings != null) {
                    runCatching { refreshAll() }
                        .onFailure { LogUtil.w(TAG, "auto refresh failed: ${it.message}") }
                }
            }
        }
    }

    /** 设置中影响小组件展示的字段；dummy 快照（init）返回 null 表示尚不可用。 */
    private fun Settings.toWidgetRefreshKey(): WidgetRefreshKey? {
        if (init) return null
        return WidgetRefreshKey(
            mainAssistantId = getMainAssistant()?.id?.toString().orEmpty(),
            companionDate = widgetCompanionDate,
            countdownEnabled = widgetCountdownEnabled,
            figure = widgetIslandFigure,
            figureYOffset = widgetFigureYOffset,
            quote = dailyQuote,
            quoteAuthor = dailyQuoteAuthor
        )
    }

    /** 主 Agent 名下纪念日数据的签名（日期 + 名称），变化即代表倒计时需要重算。 */
    private fun anniversarySignature(mainId: Uuid?): Flow<String> {
        if (mainId == null) return flowOf("")
        return milestoneRepo.getMilestonesWithUserFlow(mainId.toString())
            .map { list ->
                list.filter { it.isAnniversary }.joinToString("|") { "${it.time}=${it.label}" }
            }
            .catch {
                LogUtil.w(TAG, "anniversary signature unavailable: ${it.message}")
                emit("")
            }
    }
}
