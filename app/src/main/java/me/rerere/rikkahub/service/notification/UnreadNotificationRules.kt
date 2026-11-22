package me.rerere.rikkahub.service.notification

import me.rerere.rikkahub.core.data.db.entity.UnreadNodeDetail
import kotlin.uuid.Uuid

/**
 * 外部通知 / 应用图标角标的纯决策逻辑（不依赖 Android API，单测固化）。
 *
 * 语义：
 * - mainRows：主智能体名下的未读节点（按创建时间倒序，首条用于通知正文）；
 * - otherCount：非主智能体的未读节点数（合并为一条汇总通知）；
 * - total：全部未读节点数 = 应用内首页各 Agent 角标之和 = 应用图标角标数字。
 */
internal object UnreadNotificationRules {

    data class Summary(
        val mainRows: List<UnreadNodeDetail>,
        val otherCount: Int,
        val total: Int
    )

    fun summarize(rows: List<UnreadNodeDetail>, mainAssistantId: Uuid?): Summary {
        val sorted = rows.sortedWith(
            compareByDescending<UnreadNodeDetail> { it.createdAt }
                .thenByDescending { it.nodeId }
        )
        if (mainAssistantId == null) {
            return Summary(mainRows = emptyList(), otherCount = sorted.size, total = sorted.size)
        }
        val mainId = mainAssistantId.toString()
        val mainRows = sorted.filter { it.assistantId == mainId }
        return Summary(
            mainRows = mainRows,
            otherCount = sorted.size - mainRows.size,
            total = sorted.size
        )
    }

    /** 角标数字：与 App 内未读总数一致；0 表示需要清除角标。 */
    fun badgeCount(total: Int): Int = total.coerceAtLeast(0)
}
