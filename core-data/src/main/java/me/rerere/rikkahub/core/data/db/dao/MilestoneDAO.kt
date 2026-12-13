package me.rerere.rikkahub.core.data.db.dao

import androidx.room.*
import kotlinx.coroutines.flow.Flow
import me.rerere.rikkahub.core.data.db.entity.MilestoneEntity

@Dao
interface MilestoneDAO {
    @Query("SELECT * FROM MilestoneEntity WHERE assistant_id = :assistantId ORDER BY time ASC")
    fun getMilestonesFlow(assistantId: String): Flow<List<MilestoneEntity>>

    @Query("SELECT * FROM MilestoneEntity WHERE assistant_id = :assistantId ORDER BY time ASC")
    suspend fun getMilestones(assistantId: String): List<MilestoneEntity>

    // ===== 主 Agent 视角：Agent 自己的记录 + 用户创建的记录（assistant_id = userSourceId）=====

    @Query("SELECT * FROM MilestoneEntity WHERE assistant_id IN (:assistantId, :userSourceId) ORDER BY time ASC, created_at ASC")
    fun getMilestonesWithUserFlow(assistantId: String, userSourceId: String): Flow<List<MilestoneEntity>>

    @Query("SELECT * FROM MilestoneEntity WHERE assistant_id IN (:assistantId, :userSourceId) ORDER BY time ASC, created_at ASC")
    suspend fun getMilestonesWithUser(assistantId: String, userSourceId: String): List<MilestoneEntity>

    /** 按主 Agent 视角取单条记录；不属于该 Agent 也不属于用户创建的记录返回 null。 */
    @Query("SELECT * FROM MilestoneEntity WHERE id = :id AND assistant_id IN (:assistantId, :userSourceId) LIMIT 1")
    suspend fun getMilestoneInScope(id: String, assistantId: String, userSourceId: String): MilestoneEntity?

    @Query("SELECT * FROM MilestoneEntity WHERE id = :id LIMIT 1")
    suspend fun getMilestoneById(id: String): MilestoneEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMilestone(milestone: MilestoneEntity)

    @Update
    suspend fun updateMilestone(milestone: MilestoneEntity)

    @Query("DELETE FROM MilestoneEntity WHERE id = :id")
    suspend fun deleteMilestone(id: String)

    /** 删除主 Agent 视角范围内（Agent 自己的 + 用户创建的）一条记录；超出范围返回 0。 */
    @Query("DELETE FROM MilestoneEntity WHERE id = :id AND assistant_id IN (:assistantId, :userSourceId)")
    suspend fun deleteMilestoneInScope(id: String, assistantId: String, userSourceId: String): Int

    @Query("DELETE FROM MilestoneEntity WHERE assistant_id = :assistantId")
    suspend fun deleteMilestonesOfAssistant(assistantId: String)
}
