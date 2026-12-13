package me.rerere.rikkahub.data.widget

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * 相伴日期 / 相伴天数的纯函数规则（无 Android 依赖，JVM 单测固化）。
 *
 * 相伴日期是桌面小组件的应用级配置，与里程碑数据相互独立：
 * 修改相伴日期不创建、修改或删除任何里程碑。
 */
object CompanionDateRules {

    /**
     * 相伴首日是否计入天数（口径开关，二选一）：
     * - false：按「已经过的自然日数」计数，相伴当天为 0 天；
     * - true：首日算第 1 天，相伴当天为 1 天。
     */
    const val FIRST_DAY_COUNTS_AS_ONE = false

    /** 解析 YYYY-MM-DD；无法解析返回 null（不抛异常）。 */
    fun parseDate(text: String?): LocalDate? = text
        ?.takeIf { it.isNotBlank() }
        ?.let { runCatching { LocalDate.parse(it.trim()) }.getOrNull() }

    fun formatDate(date: LocalDate): String = date.toString()

    fun toLocalDate(epochMs: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()

    /**
     * 生效的相伴日期：用户手动设置优先；未设置（或格式异常）时回退到自动推导值。
     * [firstConversationTimeMs] 为 null 表示取不到第一条对话，此时返回 null —— 不猜测日期。
     */
    fun resolveCompanionDate(
        manualDate: String?,
        firstConversationTimeMs: Long?,
        zone: ZoneId,
    ): LocalDate? =
        parseDate(manualDate) ?: firstConversationTimeMs?.let { toLocalDate(it, zone) }

    /** 相伴天数；相伴日期在今天之后（尚未开始）时为 0。 */
    fun daysTogether(companionDate: LocalDate, today: LocalDate): Int {
        if (today.isBefore(companionDate)) return 0
        val elapsed = ChronoUnit.DAYS.between(companionDate, today)
        return if (FIRST_DAY_COUNTS_AS_ONE) (elapsed + 1).toInt() else elapsed.toInt()
    }
}
