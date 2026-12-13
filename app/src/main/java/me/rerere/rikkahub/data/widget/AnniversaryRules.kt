package me.rerere.rikkahub.data.widget

import java.time.DateTimeException
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** 参与纪念日计算的一条记录：[label] 为纪念日名称，[date] 为 YYYY-MM-DD */
data class AnniversarySource(
    val label: String,
    val date: String
)

/** 最近一个纪念日：[date] 为下一次发生日期，[labels] 为同一天所有纪念日的名称 */
data class NextAnniversary(
    val date: LocalDate,
    val labels: List<String>,
    val daysUntil: Int
)

/** 2 月 29 日的纪念日在非闰年按哪天庆祝 */
enum class LeapDayRule {
    /** 平年提前到 2 月 28 日，闰年仍是 2 月 29 日 */
    FEB_28,

    /** 平年顺延到 3 月 1 日，闰年仍是 2 月 29 日 */
    MAR_1,

    /** 平年跳过，下一次直接算到下一个闰年的 2 月 29 日 */
    LEAP_YEARS_ONLY
}

/**
 * 纪念日计算的纯函数规则（无 Android 依赖，JVM 单测固化）。
 *
 * 只有 isAnniversary = true 的里程碑才参与计算；所有纪念日按每年重复。
 */
object AnniversaryRules {

    /**
     * 闰日纪念日在非闰年的规则。开发前待确认项，暂按最常见的 2 月 28 日；
     * 确定后只改这一处。
     */
    val LEAP_DAY_RULE: LeapDayRule = LeapDayRule.FEB_28

    fun isLeapYear(year: Int): Boolean = LocalDate.of(year, 1, 1).isLeapYear

    /** [year] 年该纪念日（月/日）的实际发生日期；该年无法发生时返回 null。 */
    fun resolveOccurrence(year: Int, month: Int, day: Int, rule: LeapDayRule): LocalDate? {
        val direct = try {
            LocalDate.of(year, month, day)
        } catch (_: DateTimeException) {
            null
        }
        if (direct != null) return direct
        // 调用方的月/日来自合法日期，走到这里只可能是非闰年的 2 月 29 日
        return when (rule) {
            LeapDayRule.FEB_28 -> LocalDate.of(year, 2, 28)
            LeapDayRule.MAR_1 -> LocalDate.of(year, 3, 1)
            LeapDayRule.LEAP_YEARS_ONLY -> null
        }
    }

    /**
     * 单个纪念日的下一次发生日期（含今天）。
     * 纪念日本身是未来日期时，从该日期所在年份起算，首次发生就是它本身。
     */
    fun nextOccurrence(
        anniversaryDate: LocalDate,
        today: LocalDate,
        rule: LeapDayRule = LEAP_DAY_RULE
    ): LocalDate {
        val startYear = maxOf(today.year, anniversaryDate.year)
        // 向后最多查 8 年：覆盖 LEAP_YEARS_ONLY 下最长 4 年一次的闰日及边界
        for (year in startYear..startYear + 8) {
            val occurrence = resolveOccurrence(year, anniversaryDate.monthValue, anniversaryDate.dayOfMonth, rule)
                ?: continue
            if (!occurrence.isBefore(today)) return occurrence
        }
        // 理论上不可达；兜底返回今天，不让异常拖垮小组件
        return today
    }

    /**
     * 最近一个纪念日：同一天有多个纪念日时聚合为一条（[NextAnniversary.labels] 保持输入顺序），
     * 其他日期的纪念日不返回。没有任何有效纪念日时返回 null。
     * 名称或日期无法解析的记录直接忽略。
     */
    fun nextAnniversary(
        sources: List<AnniversarySource>,
        today: LocalDate,
        rule: LeapDayRule = LEAP_DAY_RULE
    ): NextAnniversary? {
        data class Hit(val label: String, val occurrence: LocalDate)

        val hits = sources.mapNotNull { source ->
            val label = source.label.trim()
            val date = CompanionDateRules.parseDate(source.date)
            if (label.isEmpty() || date == null) {
                null
            } else {
                Hit(label, nextOccurrence(date, today, rule))
            }
        }
        val nearest = hits.minByOrNull { it.occurrence } ?: return null
        val labels = hits.filter { it.occurrence == nearest.occurrence }.map { it.label }
        return NextAnniversary(
            date = nearest.occurrence,
            labels = labels,
            daysUntil = ChronoUnit.DAYS.between(today, nearest.occurrence).toInt()
        )
    }
}
