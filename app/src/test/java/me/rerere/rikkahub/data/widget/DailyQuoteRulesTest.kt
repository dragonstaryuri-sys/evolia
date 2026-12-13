package me.rerere.rikkahub.data.widget

import me.rerere.rikkahub.data.widget.DailyQuoteRules.Reason
import me.rerere.rikkahub.data.widget.DailyQuoteRules.Validation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** 每日寄语校验与「每日寄语」定时任务建议时间的纯函数单测。 */
class DailyQuoteRulesTest {

    private val defaultAuthor = "Evolia"

    private fun invalidReason(validation: Validation): Reason =
        (validation as Validation.Invalid).reason

    @Test
    fun `valid quote keeps text and default author`() {
        val result = DailyQuoteRules.validate("  我们不是生来完整。  ", null, defaultAuthor)
        assertEquals(Validation.Valid("我们不是生来完整。", defaultAuthor), result)
    }

    @Test
    fun `custom author is trimmed and used`() {
        val result = DailyQuoteRules.validate("寄语", "  小机 ", defaultAuthor)
        assertEquals(Validation.Valid("寄语", "小机"), result)
    }

    @Test
    fun `blank author falls back to default`() {
        val result = DailyQuoteRules.validate("寄语", "   ", defaultAuthor)
        assertEquals(defaultAuthor, (result as Validation.Valid).author)
    }

    @Test
    fun `three or more line breaks collapse to two`() {
        val result = DailyQuoteRules.validate("上句\n\n\n\n下句", null, defaultAuthor)
        assertEquals("上句\n\n下句", (result as Validation.Valid).quote)
    }

    @Test
    fun `empty quote is rejected`() {
        assertEquals(Reason.EMPTY, invalidReason(DailyQuoteRules.validate(null, null, defaultAuthor)))
        assertEquals(Reason.EMPTY, invalidReason(DailyQuoteRules.validate("   \n  ", null, defaultAuthor)))
    }

    @Test
    fun `quote longer than limit is rejected instead of truncated`() {
        val tooLong = "字".repeat(DailyQuoteRules.MAX_QUOTE_LENGTH + 1)
        assertEquals(Reason.QUOTE_TOO_LONG, invalidReason(DailyQuoteRules.validate(tooLong, null, defaultAuthor)))

        val justFits = "字".repeat(DailyQuoteRules.MAX_QUOTE_LENGTH)
        assertTrue(DailyQuoteRules.validate(justFits, null, defaultAuthor) is Validation.Valid)
    }

    @Test
    fun `author longer than limit is rejected`() {
        val longAuthor = "名".repeat(DailyQuoteRules.MAX_AUTHOR_LENGTH + 1)
        assertEquals(Reason.AUTHOR_TOO_LONG, invalidReason(DailyQuoteRules.validate("寄语", longAuthor, defaultAuthor)))
    }

    @Test
    fun `next run time is today when it is still before 23 59`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = LocalDate.of(2026, 12, 12).atTime(9, 30).atZone(zone).toInstant().toEpochMilli()
        val expected = LocalDate.of(2026, 12, 12).atTime(23, 59).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expected, DailyQuoteRules.nextDailyQuoteRunTime(now, zone))
    }

    @Test
    fun `next run time rolls to tomorrow once 23 59 has passed`() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = LocalDate.of(2026, 12, 12).atTime(23, 59, 0).atZone(zone).toInstant().toEpochMilli()
        val expected = LocalDate.of(2026, 12, 13).atTime(23, 59).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expected, DailyQuoteRules.nextDailyQuoteRunTime(now, zone))
    }

    @Test
    fun `next run time lands at 23 59 local time`() {
        val zone = ZoneId.of("Europe/Berlin")
        val now = LocalDate.of(2026, 6, 1).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val result = java.time.Instant.ofEpochMilli(DailyQuoteRules.nextDailyQuoteRunTime(now, zone)).atZone(zone)
        assertEquals(LocalDate.of(2026, 6, 1), result.toLocalDate())
        assertEquals(LocalTime.of(23, 59), result.toLocalTime().withSecond(0).withNano(0))
    }
}
