package me.rerere.rikkahub

import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedField
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedFieldUpdate
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedStateEntity
import me.rerere.rikkahub.core.data.db.entity.applyFieldUpdates
import me.rerere.rikkahub.core.data.db.entity.fieldValue
import me.rerere.rikkahub.core.data.db.entity.withFieldValues
import me.rerere.rikkahub.ui.pages.assistant.detail.detectFieldConflicts
import me.rerere.rikkahub.ui.pages.assistant.detail.mergeExtendedDraft
import me.rerere.rikkahub.ui.pages.assistant.detail.toHistoryFieldMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agent 扩展资料自动保存的字段级合并与冲突检测规则：
 * 1. 草稿与数据库按字段合并：dirty 字段固定为草稿值，其余字段跟随数据库最新值；
 * 2. 同字段外部冲突只在"用户有未保存草稿 + 数据库新值既不是草稿值也不是保存基线"时成立；
 * 3. 字段级增量更新以最新实体为基线，只改指定字段（用户/AI 统一入口的核心语义）。
 */
class ExtendedEditRulesTest {

    private val base = AssistantExtendedStateEntity(
        assistantId = "a1",
        personality = "温柔",
        appearance = "长发",
        preferences = "安静"
    )

    // ── mergeExtendedDraft：草稿与数据库字段级合并 ──────────────────────

    @Test
    fun `无草稿时合并结果等于数据库值`() {
        val merged = mergeExtendedDraft(base, emptyMap())
        assertEquals(base, merged)
    }

    @Test
    fun `dirty 字段取草稿值 其余字段跟随数据库`() {
        // 模拟：AI 更新了外貌（数据库变短发），用户正在编辑人格（草稿）
        val dbWithExternalUpdate = base.copy(appearance = "短发")
        val dirty = mapOf(AssistantExtendedField.PERSONALITY to "活泼")
        val merged = mergeExtendedDraft(dbWithExternalUpdate, dirty)
        // 用户未保存的草稿不被覆盖
        assertEquals("活泼", merged.personality)
        // 未编辑字段同步外部最新值
        assertEquals("短发", merged.appearance)
        assertEquals("安静", merged.preferences)
    }

    @Test
    fun `多字段草稿全部保留`() {
        val dirty = mapOf(
            AssistantExtendedField.PERSONALITY to "活泼",
            AssistantExtendedField.DIET to "不吃辣"
        )
        val merged = mergeExtendedDraft(base, dirty)
        assertEquals("活泼", merged.personality)
        assertEquals("不吃辣", merged.diet)
        assertEquals("长发", merged.appearance) // 未编辑字段不受影响
    }

    // ── detectFieldConflicts：同字段外部冲突判定 ────────────────────────

    @Test
    fun `用户编辑中 AI 修改同字段 判定为冲突`() {
        val dirty = mapOf(AssistantExtendedField.PERSONALITY to "用户版本")
        val baseline = mapOf(AssistantExtendedField.PERSONALITY to "温柔")
        val db = base.copy(personality = "AI版本")
        val conflicts = detectFieldConflicts(db, dirty, baseline)
        assertEquals(setOf(AssistantExtendedField.PERSONALITY), conflicts)
    }

    @Test
    fun `AI 修改其他字段 判定无冲突`() {
        // 用户编辑人格，AI 更新外貌：允许合并，双方修改都保留
        val dirty = mapOf(AssistantExtendedField.PERSONALITY to "用户版本")
        val baseline = mapOf(AssistantExtendedField.PERSONALITY to "温柔")
        val db = base.copy(appearance = "AI新外貌")
        assertTrue(detectFieldConflicts(db, dirty, baseline).isEmpty())
    }

    @Test
    fun `数据库值等于草稿值 判定无冲突`() {
        // 待保存的草稿值与库值一致（如保存刚完成），不是外部冲突
        val dirty = mapOf(AssistantExtendedField.PERSONALITY to "活泼")
        val baseline = mapOf(AssistantExtendedField.PERSONALITY to "温柔")
        val db = base.copy(personality = "活泼")
        assertTrue(detectFieldConflicts(db, dirty, baseline).isEmpty())
    }

    @Test
    fun `数据库值等于保存基线 判定无冲突`() {
        // 用户上一批保存刚落库，期间又产生新输入：库值 = 基线值，非外部冲突
        val dirty = mapOf(AssistantExtendedField.PERSONALITY to "第二版")
        val baseline = mapOf(AssistantExtendedField.PERSONALITY to "第一版")
        val db = base.copy(personality = "第一版")
        assertTrue(detectFieldConflicts(db, dirty, baseline).isEmpty())
    }

    @Test
    fun `用户无草稿时外部更新不判定为冲突`() {
        // 场景 5：外部更新时用户没有编辑该字段，编辑页直接同步最新数据
        val db = base.copy(appearance = "AI新外貌")
        assertTrue(detectFieldConflicts(db, emptyMap(), mapOf()).isEmpty())
    }

    // ── applyFieldUpdates：字段级增量更新纯函数 ─────────────────────────

    @Test
    fun `字段级更新只修改指定字段 其余字段保持数据库最新值`() {
        // 数据库已含 AI 更新的外貌；用户提交人格字段更新，不得覆盖外貌
        val dbWithAiAppearance = base.copy(appearance = "AI新外貌")
        val (merged, changes) = dbWithAiAppearance.applyFieldUpdates(
            listOf(AssistantExtendedFieldUpdate(AssistantExtendedField.PERSONALITY, "活泼"))
        )
        assertEquals("活泼", merged.personality)
        assertEquals("AI新外貌", merged.appearance) // AI 的更新不被旧实体覆盖
        assertEquals("安静", merged.preferences)
        assertEquals(mapOf("personality" to ("温柔" to "活泼")), changes)
    }

    @Test
    fun `多字段一次更新全部应用`() {
        val (merged, changes) = base.applyFieldUpdates(
            listOf(
                AssistantExtendedFieldUpdate(AssistantExtendedField.PERSONALITY, "活泼"),
                AssistantExtendedFieldUpdate(AssistantExtendedField.TABOOS, "不吃香菜")
            )
        )
        assertEquals("活泼", merged.personality)
        assertEquals("不吃香菜", merged.taboos)
        assertEquals(2, changes.size)
    }

    @Test
    fun `值相同的更新不产生变化记录`() {
        val (merged, changes) = base.applyFieldUpdates(
            listOf(AssistantExtendedFieldUpdate(AssistantExtendedField.PERSONALITY, "温柔"))
        )
        assertEquals(base, merged)
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `同一批次内重复更新同字段以后者为准`() {
        val (merged, changes) = base.applyFieldUpdates(
            listOf(
                AssistantExtendedFieldUpdate(AssistantExtendedField.PERSONALITY, "v1"),
                AssistantExtendedFieldUpdate(AssistantExtendedField.PERSONALITY, "v2")
            )
        )
        assertEquals("v2", merged.personality)
        // old -> new 记录的是最初旧值到最后生效值（v1 中间态不进历史，避免重复版本）
        assertEquals(mapOf("personality" to ("温柔" to "v2")), changes)
    }

    // ── withFieldValues：草稿叠加 ────────────────────────────────────────

    @Test
    fun `withFieldValues 不改变未指定的字段`() {
        val merged = base.withFieldValues(mapOf(AssistantExtendedField.DIET to "清淡"))
        assertEquals("清淡", merged.diet)
        assertEquals(base.personality, merged.personality)
        assertEquals(base.appearance, merged.appearance)
    }

    @Test
    fun `withFieldValues 空映射返回原实体`() {
        assertEquals(base, base.withFieldValues(emptyMap()))
    }

    // ── fieldKey 与 AI update_profile 工具保持一致 ───────────────────────

    @Test
    fun `枚举字段键与 AI 工具键一致`() {
        val toolKeys = setOf(
            "personality", "appearance", "preferences", "diet",
            "taboos", "interaction_habits", "relationships"
        )
        assertEquals(toolKeys, AssistantExtendedField.entries.map { it.key }.toSet())
        // 历史渲染映射与工具键一致（FieldHistorySection 按 fieldKey 分组）
        assertEquals(toolKeys, base.toHistoryFieldMap().keys)
    }

    @Test
    fun `fromKey 能反查全部字段且未知键返回 null`() {
        AssistantExtendedField.entries.forEach { field ->
            assertEquals(field, AssistantExtendedField.fromKey(field.key))
        }
        assertFalse(AssistantExtendedField.fromKey("unknown_field") != null)
    }

    @Test
    fun `fieldValue 读取与实体字段一致`() {
        assertEquals("温柔", base.fieldValue(AssistantExtendedField.PERSONALITY))
        assertEquals("长发", base.fieldValue(AssistantExtendedField.APPEARANCE))
        assertEquals("安静", base.fieldValue(AssistantExtendedField.PREFERENCES))
    }
}
