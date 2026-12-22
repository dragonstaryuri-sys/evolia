package me.rerere.rikkahub

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedField
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedFieldUpdate
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedStateEntity
import me.rerere.rikkahub.core.data.db.entity.ProfileHistoryEntity
import me.rerere.rikkahub.core.data.repository.AssistantExtendedStateRepository
import me.rerere.rikkahub.core.data.repository.ProfileHistoryRepository
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.RoomTransactionRunner
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Agent 扩展资料统一字段级更新入口（Repository 层，instrumented 内存 Room）：
 * 1. 不同字段的并发增量更新互不覆盖（用户手动编辑 vs AI 工具更新）；
 * 2. 更新不存在的扩展资料时自动初始化；
 * 3. 多次连续更新后最终数据正确；
 * 4. 无实际差异的更新不写库、不产生历史版本；
 * 5. 历史快照与主数据在同一事务内一致落库。
 */
@RunWith(AndroidJUnit4::class)
class AssistantExtendedStateRepositoryTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: AssistantExtendedStateRepository
    private lateinit var profileHistoryRepository: ProfileHistoryRepository

    @Before
    fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        profileHistoryRepository = ProfileHistoryRepository(db.profileHistoryDao())
        repository = AssistantExtendedStateRepository(
            assistantExtendedStateDAO = db.assistantExtendedStateDao(),
            transactionRunner = RoomTransactionRunner(db),
            profileHistoryRepository = profileHistoryRepository
        )
    }

    @After
    fun teardown() {
        db.close()
    }

    private fun update(field: AssistantExtendedField, value: String) =
        AssistantExtendedFieldUpdate(field, value)

    @Test
    fun `更新不存在的扩展资料时自动初始化其余字段为空`() = runBlocking {
        val result = repository.updateFieldsWithHistory(
            assistantId = "a1",
            updates = listOf(update(AssistantExtendedField.PERSONALITY, "温柔"))
        )
        assertTrue(result.hasChanges)
        val state = repository.getStateById("a1")
        assertNotNull(state)
        assertEquals("温柔", state?.personality)
        assertEquals("", state?.appearance) // 其余字段默认空串
    }

    @Test
    fun `不同字段的并发增量更新不会相互覆盖`() = runBlocking {
        // 模拟：AI 更新外貌 与 用户保存人格 并发提交
        repository.updateFieldsWithHistory("a1", listOf(update(AssistantExtendedField.PERSONALITY, "温柔")))
        val jobs = listOf(
            async { repository.updateFieldsWithHistory("a1", listOf(update(AssistantExtendedField.APPEARANCE, "AI新外貌"))) },
            async { repository.updateFieldsWithHistory("a1", listOf(update(AssistantExtendedField.PERSONALITY, "用户版本"))) }
        )
        jobs.awaitAll()
        val state = repository.getStateById("a1")
        // 两个字段的修改都保留，不发生整行覆盖
        assertEquals("AI新外貌", state?.appearance)
        assertEquals("用户版本", state?.personality)
    }

    @Test
    fun `多次连续更新后最终数据符合最后一次写入`() = runBlocking {
        repository.updateFieldsWithHistory("a1", listOf(update(AssistantExtendedField.PERSONALITY, "v1")))
        repository.updateFieldsWithHistory("a1", listOf(update(AssistantExtendedField.PERSONALITY, "v2")))
        repository.updateFieldsWithHistory("a1", listOf(update(AssistantExtendedField.PERSONALITY, "v3")))
        assertEquals("v3", repository.getStateById("a1")?.personality)
        // 每个字段的历史独立保留最近 3 条
        val history = profileHistoryRepository.getHistoryFlow(
            ProfileHistoryEntity.TARGET_ASSISTANT, "a1"
        ).first()
        assertEquals(3, history.size)
    }

    @Test
    fun `无实际差异的更新不写库也不产生历史`() = runBlocking {
        repository.updateFieldsWithHistory("a1", listOf(update(AssistantExtendedField.PERSONALITY, "温柔")))
        // 相同值重复提交（防抖重复触发场景）
        val result = repository.updateFieldsWithHistory("a1", listOf(update(AssistantExtendedField.PERSONALITY, "温柔")))
        assertTrue(!result.hasChanges)
        val history = profileHistoryRepository.getHistoryFlow(
            ProfileHistoryEntity.TARGET_ASSISTANT, "a1"
        ).first()
        assertEquals(1, history.size) // 只有首次提交产生历史
    }

    @Test
    fun `多字段单批次更新的历史记录与落库数据一致`() = runBlocking {
        val result = repository.updateFieldsWithHistory(
            assistantId = "a1",
            updates = listOf(
                update(AssistantExtendedField.PERSONALITY, "温柔"),
                update(AssistantExtendedField.TABOOS, "不吃香菜")
            ),
            batchId = 123456L
        )
        assertEquals(2, result.changes.size)
        val state = repository.getStateById("a1")
        assertEquals("温柔", state?.personality)
        assertEquals("不吃香菜", state?.taboos)
        val history = profileHistoryRepository.getHistoryFlow(
            ProfileHistoryEntity.TARGET_ASSISTANT, "a1"
        ).first()
        assertEquals(2, history.size)
        // 同一批次共享 batchId，旧值为覆盖前快照
        assertTrue(history.all { it.batchId == 123456L })
        assertTrue(history.any { it.fieldKey == "personality" && it.oldValue == "" && it.newValue == "温柔" })
        assertTrue(history.any { it.fieldKey == "taboos" && it.oldValue == "" && it.newValue == "不吃香菜" })
    }

    @Test
    fun `空更新列表直接返回不触碰数据库`() = runBlocking {
        val result = repository.updateFieldsWithHistory("a1", emptyList())
        assertTrue(!result.hasChanges)
        assertEquals(null, repository.getStateById("a1"))
    }

    @Test
    fun `实体迁移保留未知更新前的完整数据`() = runBlocking {
        // 先写入完整数据，再单独更新一个字段，其余字段不得丢失
        val full = AssistantExtendedStateEntity(
            assistantId = "a1",
            personality = "温柔",
            appearance = "长发",
            preferences = "安静",
            diet = "清淡",
            taboos = "不吃香菜",
            interactionHabits = "喜欢晚安电话",
            relationships = "挚友"
        )
        db.assistantExtendedStateDao().insertOrUpdate(full)
        repository.updateFieldsWithHistory("a1", listOf(update(AssistantExtendedField.DIET, "不吃辣")))
        val state = repository.getStateById("a1")!!
        assertEquals("温柔", state.personality)
        assertEquals("长发", state.appearance)
        assertEquals("安静", state.preferences)
        assertEquals("不吃辣", state.diet) // 仅目标字段更新
        assertEquals("不吃香菜", state.taboos)
        assertEquals("喜欢晚安电话", state.interactionHabits)
        assertEquals("挚友", state.relationships)
    }
}
