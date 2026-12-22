package me.rerere.rikkahub.core.data.db.entity

/**
 * Agent 扩展资料的可编辑字段（字段级更新的类型化载体，替代无类型的 Map<String, String>）。
 *
 * [key] 必须与 LocalTools.update_profile 工具使用的字段名保持一致，
 * 同时作为 profile_history 表的 fieldKey；修改 key 必须同步工具 Schema
 * 与 UI（AssistantExtendedEditPage）的历史分组渲染。
 */
enum class AssistantExtendedField(val key: String) {
    PERSONALITY("personality"),
    APPEARANCE("appearance"),
    PREFERENCES("preferences"),
    DIET("diet"),
    TABOOS("taboos"),
    INTERACTION_HABITS("interaction_habits"),
    RELATIONSHIPS("relationships");

    companion object {
        private val byKey = entries.associateBy { it.key }

        /** 按工具 fieldKey 反查字段；未知 key（如模型传错字段名）返回 null，调用方应忽略。 */
        fun fromKey(key: String): AssistantExtendedField? = byKey[key]
    }
}

/**
 * 一次字段级增量更新：仅修改 [field] 指定的字段，其余字段一律以数据库最新值为准。
 * 用户手动编辑与 AI 工具更新都必须通过它构造更新，禁止拿旧实体整体覆盖。
 */
data class AssistantExtendedFieldUpdate(
    val field: AssistantExtendedField,
    val value: String,
)

/**
 * 字段级更新的落库结果：[changes] 为实际发生变化字段的快照
 * （fieldKey -> 覆盖前旧值 to 落库新值），供调用方确认批次内容；
 * 空表示无实际差异，本次未写库也未产生历史版本。
 */
data class AssistantExtendedUpdateResult(
    val changes: Map<String, Pair<String, String>> = emptyMap()
) {
    val hasChanges: Boolean get() = changes.isNotEmpty()
}

/** 读取实体上指定字段的当前值。 */
fun AssistantExtendedStateEntity.fieldValue(field: AssistantExtendedField): String = when (field) {
    AssistantExtendedField.PERSONALITY -> personality
    AssistantExtendedField.APPEARANCE -> appearance
    AssistantExtendedField.PREFERENCES -> preferences
    AssistantExtendedField.DIET -> diet
    AssistantExtendedField.TABOOS -> taboos
    AssistantExtendedField.INTERACTION_HABITS -> interactionHabits
    AssistantExtendedField.RELATIONSHIPS -> relationships
}

/**
 * 以 [this] 为基线，仅覆盖 [values] 中出现的字段，其余字段保持不变。
 * 纯函数：用于"外部数据库更新与本地草稿按字段合并"（dirty 字段取草稿值，其余取库值）。
 */
fun AssistantExtendedStateEntity.withFieldValues(
    values: Map<AssistantExtendedField, String>
): AssistantExtendedStateEntity {
    if (values.isEmpty()) return this
    var merged = this
    values.forEach { (field, value) ->
        merged = when (field) {
            AssistantExtendedField.PERSONALITY -> merged.copy(personality = value)
            AssistantExtendedField.APPEARANCE -> merged.copy(appearance = value)
            AssistantExtendedField.PREFERENCES -> merged.copy(preferences = value)
            AssistantExtendedField.DIET -> merged.copy(diet = value)
            AssistantExtendedField.TABOOS -> merged.copy(taboos = value)
            AssistantExtendedField.INTERACTION_HABITS -> merged.copy(interactionHabits = value)
            AssistantExtendedField.RELATIONSHIPS -> merged.copy(relationships = value)
        }
    }
    return merged
}

/**
 * 在实体上应用一批字段级更新，返回 (合并后实体, 实际变化 fieldKey -> 旧值 to 新值)。
 * 纯函数：Repository 在事务内以"数据库最新实体"为基线调用它，保证无论更新来自
 * 用户还是 AI，都只改动指定字段、不会用调用方持有的过期实体覆盖其他字段。
 * 值与当前相同（无实际差异）的字段不会出现在 changes 中，因此不会产生历史版本。
 */
fun AssistantExtendedStateEntity.applyFieldUpdates(
    updates: List<AssistantExtendedFieldUpdate>
): Pair<AssistantExtendedStateEntity, Map<String, Pair<String, String>>> {
    var merged = this
    val changes = LinkedHashMap<String, Pair<String, String>>()
    updates.forEach { update ->
        // 同批次内同字段多次更新：记录"最初旧值 -> 最终生效值"，
        // 中间态（从未落库）不进历史，避免产生从未真实存在的历史版本
        val old = changes[update.field.key]?.first ?: merged.fieldValue(update.field)
        if (old != update.value) {
            changes[update.field.key] = old to update.value
            merged = merged.withFieldValues(mapOf(update.field to update.value))
        } else if (changes.containsKey(update.field.key)) {
            // 同批次内改回原值：撤销该字段的变化记录（无实际差异，不写历史）
            changes.remove(update.field.key)
        }
    }
    return merged to changes
}
