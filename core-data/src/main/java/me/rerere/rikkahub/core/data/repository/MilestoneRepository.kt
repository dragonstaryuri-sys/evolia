package me.rerere.rikkahub.core.data.repository

import kotlinx.coroutines.flow.Flow
import me.rerere.rikkahub.core.data.db.dao.MilestoneDAO
import me.rerere.rikkahub.core.data.db.entity.MilestoneEntity

class MilestoneRepository(
    private val milestoneDAO: MilestoneDAO
) {
    fun getMilestonesFlow(assistantId: String): Flow<List<MilestoneEntity>> =
        milestoneDAO.getMilestonesFlow(assistantId)

    suspend fun getMilestones(assistantId: String): List<MilestoneEntity> =
        milestoneDAO.getMilestones(assistantId)

    // ===== 主 Agent 视角（Agent 自己的记录 + 用户在里程碑管理页创建的记录）=====
    // 里程碑管理页、milestone_manager 工具与桌面小组件的纪念日计算都必须使用这组方法，
    // 否则用户创建的记录对 Agent 不可见、也无法参与纪念日倒计时。

    fun getMilestonesWithUserFlow(assistantId: String): Flow<List<MilestoneEntity>> =
        milestoneDAO.getMilestonesWithUserFlow(assistantId, MilestoneEntity.USER_SOURCE_ID)

    suspend fun getMilestonesWithUser(assistantId: String): List<MilestoneEntity> =
        milestoneDAO.getMilestonesWithUser(assistantId, MilestoneEntity.USER_SOURCE_ID)

    /** 按主 Agent 视角取单条记录；超出范围（其他 Agent 的记录）返回 null。 */
    suspend fun getMilestoneInScope(id: String, assistantId: String): MilestoneEntity? =
        milestoneDAO.getMilestoneInScope(id, assistantId, MilestoneEntity.USER_SOURCE_ID)

    suspend fun getMilestoneById(id: String): MilestoneEntity? =
        milestoneDAO.getMilestoneById(id)

    suspend fun addMilestone(milestone: MilestoneEntity) =
        milestoneDAO.insertMilestone(milestone)

    suspend fun updateMilestone(milestone: MilestoneEntity) =
        milestoneDAO.updateMilestone(milestone)

    suspend fun deleteMilestone(id: String) =
        milestoneDAO.deleteMilestone(id)

    /**
     * 删除主 Agent 视角范围内（Agent 自己的 + 用户创建的）一条记录，返回是否删除成功。
     * 里程碑管理页已放开允许删除任意来源记录（二次确认兜底），数据层按作用域兜底，
     * 防止误删其他 Agent 的记录。
     */
    suspend fun deleteMilestoneInScope(id: String, assistantId: String): Boolean =
        milestoneDAO.deleteMilestoneInScope(id, assistantId, MilestoneEntity.USER_SOURCE_ID) > 0

    suspend fun deleteMilestonesOfAssistant(assistantId: String) =
        milestoneDAO.deleteMilestonesOfAssistant(assistantId)
}
