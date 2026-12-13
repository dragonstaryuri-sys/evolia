package me.rerere.rikkahub.data.widget

import android.graphics.Bitmap
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.common.utils.LogUtil
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.repository.ConversationRepository
import me.rerere.rikkahub.core.data.repository.MilestoneRepository
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANTS
import me.rerere.rikkahub.data.datastore.DEFAULT_DAILY_QUOTE_AUTHOR
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getMainAssistant
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlin.uuid.Uuid

/** 桌面小组件刷新入口（由 Glance 层实现，数据层不依赖 Glance）。 */
interface IslandWidgetRefresher {
    suspend fun refreshAll()

    suspend fun refreshAnniversaryWidgets()

    suspend fun refreshQuoteWidgets()
}

/** 一次小组件渲染所需的全部数据：默认值、相伴天数、纪念日都已在数据层算好。 */
data class IslandWidgetSnapshot(
    /** 本次渲染绑定的主 Agent（点击进入它的对话页） */
    val boundAssistantId: String,
    /** 生效的相伴日期；取不到且用户未设置时为 null（小组件显示引导，不猜测日期） */
    val companionDate: LocalDate?,
    val daysTogether: Int?,
    /** 最近一个纪念日（已聚合同日名称）；没有纪念日、或读取失败时为 null */
    val nextAnniversary: NextAnniversary?,
    val countdownEnabled: Boolean,
    /** 存储的寄语原文；空串表示尚未更新，由 UI 展示默认寄语 */
    val quote: String,
    val quoteAuthor: String,
    /** 已按目标尺寸降采样的形象位图；未上传或读取失败时为 null */
    val figure: Bitmap?,
    /** 形象相对岛体的 Y 偏移（dp）：所有小组件共用，范围 [30, 60] */
    val figureYOffset: Int = 30
)

/** 相伴日期的来源状态，供管理页区分「自动」与「手动设置」。 */
data class CompanionDateState(
    /** 生效的相伴日期 */
    val date: LocalDate?,
    /** 是否为用户手动设置 */
    val isManual: Boolean,
    /** 自动推导所依据的主 Agent 第一条对话日期（手动设置时为 null） */
    val firstConversationDate: LocalDate?
)

/**
 * 浮岛小组件的统一业务入口：读设置 / 里程碑 / 首条对话生成渲染快照，
 * 并承接相伴日期、倒计时开关、形象、每日寄语的写入。
 *
 * 约束：
 * - 相伴日期、形象、寄语都是应用级配置，按主 Agent 解析，不在各小组件实例里重复保存；
 * - 相伴日期取不到且用户未设置时不猜测日期；
 * - 寄语校验不通过不写入，旧寄语保持不变。
 */
class IslandWidgetController(
    private val settingsStore: SettingsStore,
    private val milestoneRepo: MilestoneRepository,
    private val conversationRepo: ConversationRepository,
    private val figureStorage: IslandFigureStorage,
    private val refresher: IslandWidgetRefresher,
) {
    companion object {
        private const val TAG = "IslandWidget"

        /** 小组件进程冷启动时等待真实设置加载的上限；超时退回当前快照，不阻塞渲染 */
        private const val SETTINGS_WAIT_MS = 8_000L
    }

    /** 等到真实设置（跳过启动初期的 dummy 快照）；超时则退回当前快照。 */
    suspend fun awaitSettings(): Settings =
        withTimeoutOrNull(SETTINGS_WAIT_MS) {
            settingsStore.settingsFlow.first { !it.init }
        } ?: settingsStore.settingsFlow.value

    /** 当前主 Agent；全局没有任何助手时回退默认助手（与各链路身份兜底一致）。 */
    fun mainAssistant(settings: Settings): Assistant =
        settings.getMainAssistant() ?: DEFAULT_ASSISTANTS.first()

    suspend fun firstConversationTime(assistantId: Uuid): Long? = runCatching {
        conversationRepo.getFirstConversationTimeOfAssistant(assistantId)
    }.onFailure {
        LogUtil.w(TAG, "first conversation time unavailable: ${it.message}")
    }.getOrNull()

    suspend fun companionDateState(
        settings: Settings,
        zone: ZoneId = ZoneId.systemDefault()
    ): CompanionDateState {
        val manual = CompanionDateRules.parseDate(settings.widgetCompanionDate)
        if (manual != null) {
            return CompanionDateState(date = manual, isManual = true, firstConversationDate = null)
        }
        val firstDate = firstConversationTime(mainAssistant(settings).id)
            ?.let { CompanionDateRules.toLocalDate(it, zone) }
        return CompanionDateState(date = firstDate, isManual = false, firstConversationDate = firstDate)
    }

    /** 主 Agent 名下参与纪念日计算的记录（只含 isAnniversary = true）。 */
    suspend fun anniversarySources(assistantId: Uuid): List<AnniversarySource> = runCatching {
        milestoneRepo.getMilestonesWithUser(assistantId.toString())
            .filter { it.isAnniversary }
            .map { AnniversarySource(label = it.label, date = it.time) }
    }.onFailure {
        LogUtil.w(TAG, "anniversary sources unavailable: ${it.message}")
    }.getOrDefault(emptyList())

    suspend fun loadSnapshot(
        figureMaxEdgePx: Int,
        zone: ZoneId = ZoneId.systemDefault()
    ): IslandWidgetSnapshot = withContext(Dispatchers.IO) {
        val settings = awaitSettings()
        val main = mainAssistant(settings)
        val today = LocalDate.now(zone)
        val companionDate = companionDateState(settings, zone).date
        val nextAnniversary = AnniversaryRules.nextAnniversary(anniversarySources(main.id), today)
        val figureFileName = settings.widgetIslandFigure
        val figure = if (figureFileName.isBlank()) {
            null
        } else {
            // 形象缺失 / 损坏时返回 null，小组件降级为纯占位
            figureStorage.loadBitmap(figureFileName, figureMaxEdgePx)
        }
        IslandWidgetSnapshot(
            boundAssistantId = main.id.toString(),
            companionDate = companionDate,
            daysTogether = companionDate?.let { CompanionDateRules.daysTogether(it, today) },
            nextAnniversary = nextAnniversary,
            countdownEnabled = settings.widgetCountdownEnabled,
            quote = settings.dailyQuote,
            quoteAuthor = settings.dailyQuoteAuthor,
            figure = figure,
            // 读取时兜底 coerce：范围 [30, 60]，防止旧数据越界
            figureYOffset = settings.widgetFigureYOffset.coerceIn(30, 60)
        )
    }

    // ===================== 写入 =====================

    /** 设置相伴日期；传 null 恢复为自动（主 Agent 第一条对话所在日期）。 */
    suspend fun setCompanionDate(date: LocalDate?) {
        settingsStore.update {
            it.copy(widgetCompanionDate = date?.let(CompanionDateRules::formatDate).orEmpty())
        }
        refresher.refreshAnniversaryWidgets()
    }

    suspend fun setCountdownEnabled(enabled: Boolean) {
        settingsStore.update { it.copy(widgetCountdownEnabled = enabled) }
        refresher.refreshAnniversaryWidgets()
    }

    /**
     * 更新每日寄语（Agent 经 device_control 调用）。校验不通过时不写入并返回原因，旧寄语保留。
     */
    suspend fun updateDailyQuote(quote: String?, author: String?): DailyQuoteRules.Validation {
        val validation = DailyQuoteRules.validate(quote, author, DEFAULT_DAILY_QUOTE_AUTHOR)
        if (validation !is DailyQuoteRules.Validation.Valid) return validation

        val settings = awaitSettings()
        settingsStore.update {
            it.copy(
                dailyQuote = validation.quote,
                dailyQuoteAuthor = validation.author,
                dailyQuoteUpdatedAt = System.currentTimeMillis()
            )
        }
        refresher.refreshQuoteWidgets()
        return validation
    }

    /** 形象文件（供管理页预览）；未上传或文件名不合法时为 null。 */
    fun figureFile(fileName: String): File? =
        fileName.takeIf { it.isNotBlank() }?.let { figureStorage.fileFor(it) }

    /** 把用户选中的图片存为浮岛形象并刷新小组件；失败时不改动现有形象。 */
    suspend fun importFigure(uri: Uri): IslandFigureStorage.ImportResult {
        val result = figureStorage.import(uri)
        if (result is IslandFigureStorage.ImportResult.Success) {
            val previous = awaitSettings().widgetIslandFigure
            settingsStore.update { it.copy(widgetIslandFigure = result.fileName) }
            // 新文件已提交后才清理旧文件，避免替换失败时误删仍在使用的图
            if (previous != result.fileName) {
                figureStorage.delete(previous)
            }
            figureStorage.prune(result.fileName)
            refresher.refreshAll()
        }
        return result
    }

    suspend fun clearFigure() {
        val previous = awaitSettings().widgetIslandFigure
        settingsStore.update { it.copy(widgetIslandFigure = "") }
        figureStorage.delete(previous)
        figureStorage.prune("")
        refresher.refreshAll()
    }

    /** 设置形象 Y 偏移（dp）：所有小组件共用；范围 [30, 60]。 */
    suspend fun setFigureYOffset(offset: Int) {
        val clamped = offset.coerceIn(30, 60)
        settingsStore.update { it.copy(widgetFigureYOffset = clamped) }
        refresher.refreshAll()
    }
}
