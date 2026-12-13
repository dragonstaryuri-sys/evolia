package me.rerere.rikkahub.data.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/**
 * 纪念日计算纯函数单测：只统计被标记的记录、每年重复、同日聚合、当天为 0 天、闰日规则。
 *
 * 闰日规则（2026-12 开发前未获确认）当前按 [LeapDayRule.FEB_28] 实现，三种规则各自有用例，
 * 调整 [AnniversaryRules.LEAP_DAY_RULE] 后只需改默认值对应的断言。
 */
class AnniversaryRulesTest {

    private fun source(label: String, date: String) = AnniversarySource(label, date)

    @Test
    fun `no sources means no anniversary`() {
        assertNull(AnniversaryRules.nextAnniversary(emptyList(), LocalDate.of(2026, 12, 12)))
    }

    @Test
    fun `records with blank label or invalid date are ignored`() {
        val today = LocalDate.of(2026, 12, 12)
        val result = AnniversaryRules.nextAnniversary(
            listOf(source("  ", "2026-12-20"), source("坏日期", "2026/12/20"), source("好日期", "2026-12-25")),
            today
        )
        assertEquals(listOf("好日期"), result?.labels)
        assertEquals(13, result?.daysUntil)
    }

    @Test
    fun `anniversary later this year is kept`() {
        val today = LocalDate.of(2026, 12, 12)
        val result = AnniversaryRules.nextAnniversary(listOf(source("初次相遇", "2024-03-08")), today)!!
        assertEquals(LocalDate.of(2027, 3, 8), result.date)
        // 12-12 → 12-31 共 19 天，加 1 月 31 天、2 月 28 天、3 月 8 天
        assertEquals(86, result.daysUntil)
    }

    @Test
    fun `anniversary earlier this year rolls to next year`() {
        val today = LocalDate.of(2026, 12, 12)
        val result = AnniversaryRules.nextAnniversary(listOf(source("初次相遇", "2024-12-20")), today)!!
        assertEquals(LocalDate.of(2026, 12, 20), result.date)
    }

    @Test
    fun `anniversary today shows zero days`() {
        val today = LocalDate.of(2026, 12, 12)
        val result = AnniversaryRules.nextAnniversary(listOf(source("确立关系", "2025-12-12")), today)!!
        assertEquals(today, result.date)
        assertEquals(0, result.daysUntil)
    }

    @Test
    fun `only the nearest date is returned and same-day names are aggregated in order`() {
        val today = LocalDate.of(2026, 12, 12)
        val result = AnniversaryRules.nextAnniversary(
            listOf(
                source("更远的日子", "2024-12-30"),
                source("领养纪念", "2023-12-20"),
                source("初次相遇", "2024-12-20"),
                source("最早之前", "2020-01-01")
            ),
            today
        )!!
        assertEquals(LocalDate.of(2026, 12, 20), result.date)
        assertEquals(listOf("领养纪念", "初次相遇"), result.labels)
        assertEquals(8, result.daysUntil)
    }

    @Test
    fun `future milestone happens on its own date first`() {
        val today = LocalDate.of(2026, 12, 12)
        val result = AnniversaryRules.nextAnniversary(listOf(source("约定", "2027-01-03")), today)!!
        assertEquals(LocalDate.of(2027, 1, 3), result.date)
        assertEquals(22, result.daysUntil)
    }

    @Test
    fun `leap day uses February 28 in common years by default`() {
        assertEquals(LeapDayRule.FEB_28, AnniversaryRules.LEAP_DAY_RULE)
        // 2025 不是闰年
        assertEquals(LocalDate.of(2025, 2, 28), AnniversaryRules.resolveOccurrence(2025, 2, 29, LeapDayRule.FEB_28))
        assertEquals(LocalDate.of(2024, 2, 29), AnniversaryRules.resolveOccurrence(2024, 2, 29, LeapDayRule.FEB_28))
    }

    @Test
    fun `leap day next occurrence on Feb 28 rule`() {
        val leapDay = LocalDate.of(2024, 2, 29)
        // 2026-02-28 当天即纪念日（平年提前到 2 月 28 日）
        assertEquals(
            LocalDate.of(2026, 2, 28),
            AnniversaryRules.nextOccurrence(leapDay, LocalDate.of(2026, 2, 28))
        )
        // 2026-03-01 已过今年的 2 月 28 日 → 明年的 2 月 28 日
        assertEquals(
            LocalDate.of(2027, 2, 28),
            AnniversaryRules.nextOccurrence(leapDay, LocalDate.of(2026, 3, 1))
        )
    }

    @Test
    fun `leap day can be switched to March 1`() {
        assertEquals(LocalDate.of(2025, 3, 1), AnniversaryRules.resolveOccurrence(2025, 2, 29, LeapDayRule.MAR_1))
        assertEquals(LocalDate.of(2024, 2, 29), AnniversaryRules.resolveOccurrence(2024, 2, 29, LeapDayRule.MAR_1))
        assertEquals(
            LocalDate.of(2025, 3, 1),
            AnniversaryRules.nextOccurrence(LocalDate.of(2024, 2, 29), LocalDate.of(2025, 2, 28), LeapDayRule.MAR_1)
        )
    }

    @Test
    fun `leap day can be limited to leap years only`() {
        assertNull(AnniversaryRules.resolveOccurrence(2025, 2, 29, LeapDayRule.LEAP_YEARS_ONLY))
        assertEquals(
            LocalDate.of(2028, 2, 29),
            AnniversaryRules.nextOccurrence(LocalDate.of(2024, 2, 29), LocalDate.of(2025, 1, 1), LeapDayRule.LEAP_YEARS_ONLY)
        )
        // 2024-02-29 当天：当年闰年，正常发生
        assertEquals(
            LocalDate.of(2024, 2, 29),
            AnniversaryRules.nextOccurrence(LocalDate.of(2024, 2, 29), LocalDate.of(2024, 2, 29), LeapDayRule.LEAP_YEARS_ONLY)
        )
    }

    @Test
    fun `leap year detection`() {
        assertTrue(AnniversaryRules.isLeapYear(2024))
        assertFalse(AnniversaryRules.isLeapYear(2025))
        assertFalse(AnniversaryRules.isLeapYear(1900))
        assertTrue(AnniversaryRules.isLeapYear(2000))
    }
}
