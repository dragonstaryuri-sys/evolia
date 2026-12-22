package me.rerere.rikkahub.core.data.repository

import kotlinx.coroutines.flow.Flow
import me.rerere.rikkahub.core.data.db.DbTransactionRunner
import me.rerere.rikkahub.core.data.db.dao.AssistantExtendedStateDAO
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedFieldUpdate
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedStateEntity
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedUpdateResult
import me.rerere.rikkahub.core.data.db.entity.ProfileHistoryEntity
import me.rerere.rikkahub.core.data.db.entity.applyFieldUpdates

class AssistantExtendedStateRepository(
    private val assistantExtendedStateDAO: AssistantExtendedStateDAO,
    private val transactionRunner: DbTransactionRunner,
    private val profileHistoryRepository: ProfileHistoryRepository,
) {
    suspend fun getStateById(assistantId: String): AssistantExtendedStateEntity? {
        return assistantExtendedStateDAO.getStateById(assistantId)
    }

    fun getStateByIdFlow(assistantId: String): Flow<AssistantExtendedStateEntity?> {
        return assistantExtendedStateDAO.getStateByIdFlow(assistantId)
    }

    /**
     * 统一的字段级增量更新入口（用户手动编辑与 AI 工具更新共用）。
     *
     * 在同一 Room 事务内完成"读最新实体 → 按字段合并 → diff → 写历史快照 → 写主数据"：
     * - 合并基线永远是事务内的数据库最新实体，只修改 [updates] 指定的字段，
     *   因此并发方（用户 / AI）改动的其他字段不会被过期实体覆盖；
     * - 历史版本（旧值快照）与主数据原子提交：任何一步失败两者都回滚，
     *   不会出现"历史记录了修改但主数据没保存"的不一致；
     * - 无实际差异（防抖重复触发、AI 传回相同值）时不写库、不写历史，
     *   避免重复触发保存产生重复历史版本。
     *
     * @param batchId 同一批修改共享的批次 ID（防抖批次 / 一次工具调用），仅用于历史版本分组排查
     */
    suspend fun updateFieldsWithHistory(
        assistantId: String,
        updates: List<AssistantExtendedFieldUpdate>,
        batchId: Long = System.currentTimeMillis(),
    ): AssistantExtendedUpdateResult {
        if (updates.isEmpty()) return AssistantExtendedUpdateResult()
        return transactionRunner.runInTransaction {
            val current = assistantExtendedStateDAO.getStateById(assistantId)
                ?: AssistantExtendedStateEntity(assistantId = assistantId)
            val (merged, changes) = current.applyFieldUpdates(updates)
            if (changes.isEmpty()) return@runInTransaction AssistantExtendedUpdateResult()
            profileHistoryRepository.saveSnapshotBeforeUpdate(
                targetType = ProfileHistoryEntity.TARGET_ASSISTANT,
                targetId = assistantId,
                changes = changes,
                batchId = batchId
            )
            assistantExtendedStateDAO.insertOrUpdate(merged)
            AssistantExtendedUpdateResult(changes)
        }
    }

    suspend fun deleteState(assistantId: String) {
        assistantExtendedStateDAO.deleteByAssistantId(assistantId)
    }
}
