package me.rerere.rikkahub.data.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * 相伴日期 / 相伴天数纯函数单测。
 *
 * 口径（2026-12 开发前未获确认，按文档字面「已经过的自然日数」实现，单点开关在
 * [CompanionDateRules.FIRST_DAY_COUNTS_AS_ONE]）：相伴当天为 0 天，满一年当天为 365 天。
 */
class CompanionDateRulesTest {

    private val today: LocalDate = LocalDate.of(2026, 12, 12)

    @Test
    fun `parseDate accepts ISO date and trims whitespace`() {
        assertEquals(LocalDate.of(2024, 5, 20), CompanionDateRules.parseDate("2024-05-20"))
        assertEquals(LocalDate.of(2024, 5, 20), CompanionDateRules.parseDate(" 2024-05-20 "))
    }

    @Test
    fun `parseDate returns null for invalid or blank input`() {
        assertNull(CompanionDateRules.parseDate(null))
        assertNull(CompanionDateRules.parseDate(""))
        assertNull(CompanionDateRules.parseDate("   "))
        assertNull(CompanionDateRules.parseDate("2024/05/20"))
        assertNull(CompanionDateRules.parseDate("2024-13-40"))
    }

    @Test
    fun `resolveCompanionDate prefers manual date over first conversation`() {
        val firstConversation = 1_700_000_000_000L
        val resolved = CompanionDateRules.resolveCompanionDate("2025-03-08", firstConversation, ZoneOffset.UTC)
        assertEquals(LocalDate.of(2025, 3, 8), resolved)
    }

    @Test
    fun `resolveCompanionDate falls back to first conversation when not set manually`() {
        // 2026-01-02T03:04:05Z
        val firstConversation = LocalDate.of(2026, 1, 2).atTime(3, 4, 5).atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
        val resolved = CompanionDateRules.resolveCompanionDate("", firstConversation, ZoneOffset.UTC)
        assertEquals(LocalDate.of(2026, 1, 2), resolved)
    }

    @Test
    fun `resolveCompanionDate returns null when nothing is available`() {
        // 取不到第一条对话且用户未设置：不猜测日期
        assertNull(CompanionDateRules.resolveCompanionDate("", null, ZoneOffset.UTC))
        assertNull(CompanionDateRules.resolveCompanionDate(null, null, ZoneOffset.UTC))
        // 手动值格式异常且没有可回退的值
        assertNull(CompanionDateRules.resolveCompanionDate("not-a-date", null, ZoneOffset.UTC))
    }

    @Test
    fun `malformed manual date falls back to first conversation`() {
        val firstConversation = LocalDate.of(2026, 1, 2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val resolved = CompanionDateRules.resolveCompanionDate("bad", firstConversation, ZoneOffset.UTC)
        assertEquals(LocalDate.of(2026, 1, 2), resolved)
    }

    @Test
    fun `toLocalDate converts epoch using the given zone`() {
        // 2026-01-01T20:00:00Z 在上海已是 1 月 2 日
        val epochMs = LocalDate.of(2026, 1, 1).atTime(20, 0).atZone(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(
            LocalDate.of(2026, 1, 2),
            CompanionDateRules.toLocalDate(epochMs, ZoneId.of("Asia/Shanghai"))
        )
        assertEquals(LocalDate.of(2026, 1, 1), CompanionDateRules.toLocalDate(epochMs, ZoneOffset.UTC))
    }

    @Test
    fun `daysTogether counts elapsed natural days`() {
        val start = LocalDate.of(2026, 12, 2)
        assertEquals(10, CompanionDateRules.daysTogether(start, today))
    }

    @Test
    fun `daysTogether on the first day follows the configured convention`() {
        val elapsedOnFirstDay = if (CompanionDateRules.FIRST_DAY_COUNTS_AS_ONE) 1 else 0
        assertEquals(elapsedOnFirstDay, CompanionDateRules.daysTogether(today, today))
    }

    @Test
    fun `daysTogether for one full year follows the configured convention`() {
        val start = LocalDate.of(2025, 12, 12)
        val expected = if (CompanionDateRules.FIRST_DAY_COUNTS_AS_ONE) 366 else 365
        assertEquals(expected, CompanionDateRules.daysTogether(start, today))
    }

    @Test
    fun `daysTogether is zero when companion date is in the future`() {
        assertEquals(0, CompanionDateRules.daysTogether(today.plusDays(1), today))
        assertEquals(0, CompanionDateRules.daysTogether(today.plusYears(1), today))
    }

    @Test
    fun `formatDate round trips`() {
        assertEquals("2026-12-12", CompanionDateRules.formatDate(today))
        assertEquals(today, CompanionDateRules.parseDate(CompanionDateRules.formatDate(today)))
    }
}
