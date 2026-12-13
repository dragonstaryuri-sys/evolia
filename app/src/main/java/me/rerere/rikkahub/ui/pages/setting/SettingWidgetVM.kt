package me.rerere.rikkahub.ui.pages.setting

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.rerere.rikkahub.common.utils.LogUtil
import me.rerere.rikkahub.core.data.db.entity.MilestoneEntity
import me.rerere.rikkahub.core.data.repository.MilestoneRepository
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getMainAssistant
import me.rerere.rikkahub.data.widget.AnniversaryRules
import me.rerere.rikkahub.data.widget.AnniversarySource
import me.rerere.rikkahub.data.widget.CompanionDateRules
import me.rerere.rikkahub.data.widget.IslandFigureStorage
import me.rerere.rikkahub.data.widget.IslandWidgetController
import me.rerere.rikkahub.data.widget.NextAnniversary
import java.io.File
import java.time.LocalDate

/** 桌面小组件管理页的 UI 状态。 */
data class SettingWidgetUiState(
    val loading: Boolean = true,
    val mainAssistantId: String = "",
    val mainAssistantName: String = "",
    /** 生效的相伴日期；取不到且用户未设置时为 null */
    val companionDate: LocalDate? = null,
    /** 相伴日期是否为用户手动设置（false = 自动跟随主 Agent 第一条对话） */
    val isManualDate: Boolean = false,
    val daysTogether: Int? = null,
    val nextAnniversary: NextAnniversary? = null,
    val countdownEnabled: Boolean = true,
    val figureFile: File? = null,
    /** 形象 Y 偏移（dp）：所有小组件共用，范围 [30, 60]，默认 30 */
    val figureYOffset: Int = 30,
    val importing: Boolean = false,
)

/**
 * 桌面小组件管理页 VM：纪念日小组件配置（相伴日期 / 倒计时开关）与浮岛形象管理。
 * 页面不含每日寄语配置——寄语由主 Agent 经 device_control 更新，或由定时任务自动生成。
 * 所有读写都经 [IslandWidgetController]，小组件刷新由控制器负责。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingWidgetVM(
    private val controller: IslandWidgetController,
    private val settingsStore: SettingsStore,
    private val milestoneRepo: MilestoneRepository
) : ViewModel() {
    companion object {
        private const val TAG = "SettingWidgetVM"
    }

    private val _state = MutableStateFlow(SettingWidgetUiState())
    val state: StateFlow<SettingWidgetUiState> = _state.asStateFlow()

    init {
        // 纪念日预览要跟随里程碑变化（对话中 Agent 也可能改纪念日），所以同时观察主 Agent 的里程碑流
        val milestones = settingsStore.settingsFlow
            .map { it.getMainAssistant()?.id }
            .distinctUntilChanged()
            .flatMapLatest { mainId ->
                if (mainId == null) flowOf(emptyList())
                else milestoneRepo.getMilestonesWithUserFlow(mainId.toString())
            }

        viewModelScope.launch {
            combine(settingsStore.settingsFlow, milestones) { settings, list -> settings to list }
                .collectLatest { (settings, list) ->
                    if (!settings.init) {
                        render(settings, list)
                    }
                }
        }
    }

    private suspend fun render(settings: Settings, milestones: List<MilestoneEntity>) {
        val today = LocalDate.now()
        val main = controller.mainAssistant(settings)
        val dateState = controller.companionDateState(settings)
        val nextAnniversary = AnniversaryRules.nextAnniversary(
            milestones
                .filter { it.isAnniversary }
                .map { AnniversarySource(label = it.label, date = it.time) },
            today
        )
        _state.update {
            it.copy(
                loading = false,
                mainAssistantId = main.id.toString(),
                mainAssistantName = main.name,
                companionDate = dateState.date,
                isManualDate = dateState.isManual,
                daysTogether = dateState.date?.let { date -> CompanionDateRules.daysTogether(date, today) },
                nextAnniversary = nextAnniversary,
                countdownEnabled = settings.widgetCountdownEnabled,
                figureFile = controller.figureFile(settings.widgetIslandFigure),
                figureYOffset = settings.widgetFigureYOffset.coerceIn(30, 60)
            )
        }
    }

    private fun launchAction(onError: () -> Unit, block: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { block() }.onFailure {
                LogUtil.w(TAG, "widget setting action failed: ${it.message}")
                onError()
            }
        }
    }

    /** 手动设置相伴日期（传 null 恢复为自动） */
    fun setCompanionDate(date: LocalDate?, onError: () -> Unit) = launchAction(onError) {
        controller.setCompanionDate(date)
    }

    fun setCountdownEnabled(enabled: Boolean, onError: () -> Unit) = launchAction(onError) {
        controller.setCountdownEnabled(enabled)
    }

    fun importFigure(uri: Uri, onResult: (IslandFigureStorage.ImportResult) -> Unit) {
        if (_state.value.importing) return
        _state.update { it.copy(importing = true) }
        viewModelScope.launch {
            val result = runCatching { controller.importFigure(uri) }
                .onFailure { LogUtil.w(TAG, "import figure failed: ${it.message}") }
                .getOrNull()
                ?: IslandFigureStorage.ImportResult.Failure(IslandFigureStorage.ImportError.IO)
            _state.update { it.copy(importing = false) }
            onResult(result)
        }
    }

    fun clearFigure(onError: () -> Unit) = launchAction(onError) {
        controller.clearFigure()
    }

    /** 设置形象 Y 偏移（dp）：所有小组件共用，范围 [30, 60]。 */
    fun setFigureYOffset(offset: Int, onError: () -> Unit) = launchAction(onError) {
        controller.setFigureYOffset(offset)
    }
}
