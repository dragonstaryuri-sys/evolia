package me.rerere.rikkahub.core.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlin.uuid.Uuid

@Entity(tableName = "MilestoneEntity")
data class MilestoneEntity(
    @PrimaryKey
    val id: String = Uuid.random().toString(),
    @ColumnInfo(name = "assistant_id")
    val assistantId: String,
    @ColumnInfo(name = "time")
    val time: String, // YYYY-MM-DD
    @ColumnInfo(name = "label")
    val label: String, // e.g., 初识, 相爱
    @ColumnInfo(name = "description")
    val description: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),
    // 是否纪念日（每年重复，参与桌面小组件的纪念日倒计时）。
    // 只有需要每年记住或庆祝的事件才标记，普通里程碑默认 false。
    @ColumnInfo(name = "is_anniversary", defaultValue = "0")
    val isAnniversary: Boolean = false
) {
    companion object {
        /**
         * 用户在「里程碑管理」页面创建的记录使用的 assistant_id 特殊标识。
         * 这类记录不属于任何一个 Agent，只随主 Agent 的里程碑管理页展示；
         * 与 Agent 自己创建的记录（assistant_id = 主 Agent 实际 ID）通过该值区分来源。
         */
        const val USER_SOURCE_ID = "user"
    }
}
