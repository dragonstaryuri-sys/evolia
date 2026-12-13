package me.rerere.rikkahub.ui.pages.assistant.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.rerere.rikkahub.common.utils.LogUtil
import me.rerere.rikkahub.core.data.db.entity.MilestoneEntity
import me.rerere.rikkahub.core.data.repository.MilestoneRepository
import me.rerere.rikkahub.data.widget.CompanionDateRules
import java.time.LocalDate

/** 里程碑编辑路由里表示「新增」的占位 ID */
const val NEW_MILESTONE_ROUTE_ID = "new"

/** 里程碑表单校验（纯函数，JVM 可测） */
object MilestoneFormRules {
    enum class Error { TITLE_REQUIRED, CONTENT_REQUIRED, DATE_REQUIRED }

    fun validate(title: String, content: String, date: LocalDate?): Error? = when {
        title.isBlank() -> Error.TITLE_REQUIRED
        content.isBlank() -> Error.CONTENT_REQUIRED
        date == null -> Error.DATE_REQUIRED
        else -> null
    }
}

/**
 * 里程碑管理页 VM：按主 Agent 视角展示（Agent 自己的记录 + 用户创建的记录）。
 *
 * 删除已放开：任意来源的记录都能从页面删除（UI 有二次确认弹窗兜底）；
 * 数据层按主 Agent 视角作用域删除，防止误删其他 Agent 的记录。
 */
class AssistantMilestoneVM(
    private val assistantId: String,
    private val milestoneRepo: MilestoneRepository
) : ViewModel() {
    companion object {
        private const val TAG = "AssistantMilestoneVM"
    }

    /** 按日期升序；日期相同的记录保持稳定顺序（不随刷新跳动） */
    val milestones: StateFlow<List<MilestoneEntity>> = milestoneRepo.getMilestonesWithUserFlow(assistantId)
        .map { list -> list.sortedWith(compareBy<MilestoneEntity> { it.time }.thenBy { it.createdAt }) }
        .catch {
            LogUtil.w(TAG, "milestones unavailable: ${it.message}")
            emit(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun delete(milestone: MilestoneEntity, onResult: (Boolean) -> Unit) {
        viewModelScope.launch {
            val deleted = runCatching { milestoneRepo.deleteMilestoneInScope(milestone.id, assistantId) }
                .onFailure { LogUtil.w(TAG, "delete milestone failed: ${it.message}") }
                .getOrDefault(false)
            onResult(deleted)
        }
    }
}

/** 编辑中的表单快照（用于未保存状态比较：标题 / 内容 / 日期 / 纪念日开关） */
data class MilestoneDraft(
    val title: String,
    val content: String,
    val date: LocalDate?,
    val isAnniversary: Boolean
)

data class MilestoneEditState(
    val loading: Boolean = true,
    /** 记录已不存在（被删除或不在当前范围） */
    val notFound: Boolean = false,
    val isNew: Boolean = false,
    val id: String? = null,
    val title: String = "",
    val content: String = "",
    val date: LocalDate? = null,
    val isAnniversary: Boolean = false,
    val saving: Boolean = false,
    /** 打开时的初始快照；加载完成前为 null */
    val initial: MilestoneDraft? = null
) {
    val draft: MilestoneDraft
        get() = MilestoneDraft(
            title = title.trim(),
            content = content.trim(),
            date = date,
            isAnniversary = isAnniversary
        )

    /** 与初始快照不一致（标题 / 内容 / 日期 / 纪念日开关任一变化）即为有未保存修改 */
    val isDirty: Boolean
        get() = !loading && !notFound && initial != null && draft != initial
}

/**
 * 里程碑编辑页 VM。新增的记录以用户身份创建（assistant_id = "user"）；
 * 修改已有记录时保留原记录的来源、ID 与创建时间，用户与 Agent 的记录都可以在这里修改。
 * 保存只在成功后返回；失败时表单内容原样保留。
 */
class AssistantMilestoneEditVM(
    private val assistantId: String,
    milestoneId: String,
    private val milestoneRepo: MilestoneRepository
) : ViewModel() {
    companion object {
        private const val TAG = "AssistantMilestoneEditVM"
    }

    private val _state = MutableStateFlow(MilestoneEditState())
    val state: StateFlow<MilestoneEditState> = _state.asStateFlow()

    init {
        if (milestoneId == NEW_MILESTONE_ROUTE_ID) {
            val draft = MilestoneDraft(title = "", content = "", date = LocalDate.now(), isAnniversary = false)
            _state.value = MilestoneEditState(
                loading = false,
                isNew = true,
                id = null,
                title = draft.title,
                content = draft.content,
                date = draft.date,
                isAnniversary = draft.isAnniversary,
                initial = draft
            )
        } else {
            viewModelScope.launch {
                val existing = runCatching { milestoneRepo.getMilestoneById(milestoneId) }
                    .onFailure { LogUtil.w(TAG, "load milestone failed: ${it.message}") }
                    .getOrNull()
                if (existing == null) {
                    _state.update { it.copy(loading = false, notFound = true) }
                } else {
                    // 历史数据日期格式异常时置空，由用户重新选择后才能保存
                    val draft = MilestoneDraft(
                        title = existing.label,
                        content = existing.description,
                        date = CompanionDateRules.parseDate(existing.time),
                        isAnniversary = existing.isAnniversary
                    )
                    _state.value = MilestoneEditState(
                        loading = false,
                        id = existing.id,
                        title = existing.label,
                        content = existing.description,
                        date = draft.date,
                        isAnniversary = existing.isAnniversary,
                        initial = draft
                    )
                }
            }
        }
    }

    fun updateTitle(value: String) = _state.update { it.copy(title = value) }
    fun updateContent(value: String) = _state.update { it.copy(content = value) }
    fun updateDate(value: LocalDate) = _state.update { it.copy(date = value) }
    fun toggleAnniversary(value: Boolean) = _state.update { it.copy(isAnniversary = value) }

    /** 校验结果为 null 表示可以保存 */
    fun validationError(): MilestoneFormRules.Error? {
        val current = _state.value
        return MilestoneFormRules.validate(current.title, current.content, current.date)
    }

    fun save(onResult: (Boolean) -> Unit) {
        val current = _state.value
        if (current.saving || current.notFound || current.initial == null) return
        if (MilestoneFormRules.validate(current.title, current.content, current.date) != null) return
        val draft = current.draft
        val date = draft.date ?: return

        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            val saved = runCatching {
                val existing = current.id?.let { milestoneRepo.getMilestoneById(it) }
                when {
                    current.isNew -> milestoneRepo.addMilestone(
                        MilestoneEntity(
                            assistantId = MilestoneEntity.USER_SOURCE_ID,
                            time = CompanionDateRules.formatDate(date),
                            label = draft.title,
                            description = draft.content,
                            isAnniversary = draft.isAnniversary
                        )
                    )
                    // 修改已有记录：保留来源、ID 与创建时间；记录已被删除时按保存失败处理，不新建副本
                    existing != null -> milestoneRepo.updateMilestone(
                        existing.copy(
                            time = CompanionDateRules.formatDate(date),
                            label = draft.title,
                            description = draft.content,
                            isAnniversary = draft.isAnniversary
                        )
                    )
                    else -> error("milestone ${current.id} no longer exists")
                }
            }.onFailure {
                LogUtil.w(TAG, "save milestone failed: ${it.message}")
            }.isSuccess

            // 保存失败时保留编辑内容，只复位保存状态
            _state.update { it.copy(saving = false) }
            onResult(saved)
        }
    }
}
