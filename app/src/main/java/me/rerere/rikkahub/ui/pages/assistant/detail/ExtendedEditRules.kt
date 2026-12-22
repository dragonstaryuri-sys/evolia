package me.rerere.rikkahub.ui.pages.assistant.detail

import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedField
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedStateEntity
import me.rerere.rikkahub.core.data.db.entity.fieldValue
import me.rerere.rikkahub.core.data.db.entity.withFieldValues

/**
 * 扩展资料编辑页的保存状态（轻量反馈，不影响编辑）。
 * Idle 不展示；连续输入期间保持 Saving 不闪烁；Saved 短暂展示后回到 Idle；
 * Failed 时草稿保留在本地，等待用户重试。
 */
enum class ExtendedSaveState { Idle, Saving, Saved, Failed }

/**
 * 数据库扩展状态来源：区分"尚未从数据库加载"（draft = null，输入禁用）
 * 与"已加载（可能为空记录）"。Room Flow 首次发射 null 与未发射无法区分，
 * 用哨兵避免把未加载状态误当成空数据渲染。
 */
sealed interface ExtendedDbSource {
    data object NotLoaded : ExtendedDbSource
    data class Loaded(val entity: AssistantExtendedStateEntity) : ExtendedDbSource
}

/**
 * 扩展资料编辑页 UI 状态。
 *
 * [draft] 是"数据库最新值 + 本地未保存草稿"的字段级合并结果：
 * - 未 dirty 的字段跟随数据库（AI / 其他入口更新实时同步进来）；
 * - dirty 字段固定为本地草稿值，外部更新不得覆盖。
 * [conflictFields] 是"外部在用户编辑期间改了同字段"的冲突集合，仅用于提示。
 */
data class ExtendedEditUiState(
    val draft: AssistantExtendedStateEntity?,
    val conflictFields: Set<AssistantExtendedField> = emptySet(),
) {
    val loaded: Boolean get() = draft != null
}

/**
 * 同字段外部冲突检测（纯函数）。
 *
 * 某字段同时满足以下条件时，判定为"外部（AI 工具等）在用户编辑期间修改了同一字段"：
 * 1. 该字段存在未保存的本地草稿（dirty）；
 * 2. 数据库最新值 != 本地草稿值（等于草稿值说明是自己的待保存修改，无冲突）；
 * 3. 数据库最新值 != 该字段的保存基线（等于基线说明是用户上一批自己保存的结果，无冲突）。
 *
 * 返回冲突字段集合；草稿值不被数据库覆盖，由 UI 提示用户决策
 * （继续编辑 = 保存时以用户版本为准；点"采用 Agent 版本" = 放弃草稿同步库值）。
 */
fun detectFieldConflicts(
    db: AssistantExtendedStateEntity,
    dirty: Map<AssistantExtendedField, String>,
    savedBaseline: Map<AssistantExtendedField, String>,
): Set<AssistantExtendedField> {
    val conflicts = mutableSetOf<AssistantExtendedField>()
    dirty.forEach { (field, draftValue) ->
        val dbValue = db.fieldValue(field)
        if (dbValue != draftValue && dbValue != savedBaseline[field]) {
            conflicts.add(field)
        }
    }
    return conflicts
}

/** 实体 -> 按 [AssistantExtendedField] 展开的值映射（保存基线使用）。 */
fun AssistantExtendedStateEntity.toExtendedFieldMap(): Map<AssistantExtendedField, String> =
    AssistantExtendedField.entries.associateWith { fieldValue(it) }

/** 数据库最新实体叠加本地草稿，得到编辑页展示的字段级合并结果。 */
fun mergeExtendedDraft(
    db: AssistantExtendedStateEntity,
    dirty: Map<AssistantExtendedField, String>,
): AssistantExtendedStateEntity = db.withFieldValues(dirty)
