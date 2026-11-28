package me.rerere.rikkahub.data.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import me.rerere.rikkahub.data.ai.tools.ScheduleToolArgs

/**
 * 日程工具入参解析单测（纯 JVM）：模型传参不遵守 schema 时的宽容解析，
 * 以及无法确定语义的值必须被拒绝而不是被猜测。
 */
class ScheduleToolArgsTest {

    private fun noonLocal(text: String): Long =
        LocalDate.parse(text).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun localDateTime(text: String): Long =
        LocalDateTime.parse(text).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test
    fun `parse deadline accepts date only and normalizes to noon`() {
        assertEquals(noonLocal("2026-12-25"), ScheduleToolArgs.parseDeadline("2026-12-25"))
        assertEquals(noonLocal("2026-12-25"), ScheduleToolArgs.parseDeadline("  2026-12-25 ")) // 首尾空白
    }

    @Test
    fun `parse deadline accepts local date time variants`() {
        val expected = localDateTime("2026-12-25T18:00:00")
        assertEquals(expected, ScheduleToolArgs.parseDeadline("2026-12-25T18:00:00"))
        assertEquals(expected, ScheduleToolArgs.parseDeadline("2026-12-25T18:00"))            // 只到分钟
        assertEquals(expected, ScheduleToolArgs.parseDeadline("2026-12-25 18:00"))            // 空格分隔
        assertEquals(expected, ScheduleToolArgs.parseDeadline("2026-12-25 18:00:00"))         // 空格 + 秒
        assertEquals(expected, ScheduleToolArgs.parseDeadline("2026-12-25T18:00:00.123456"))  // 小数秒
    }

    @Test
    fun `parse deadline honors timezone offset`() {
        // 同一时刻：+08:00 的 18:00 == UTC 的 10:00 == -05:00 的 05:00
        val fromOffset = ScheduleToolArgs.parseDeadline("2026-12-25T18:00:00+08:00")!!
        assertEquals(Instant.parse("2026-12-25T10:00:00Z").toEpochMilli(), fromOffset)
        assertEquals(fromOffset, ScheduleToolArgs.parseDeadline("2026-12-25T10:00:00Z"))
        assertEquals(fromOffset, ScheduleToolArgs.parseDeadline("2026-12-25T05:00:00-0500")) // 偏移不带冒号
    }

    @Test
    fun `parse deadline rejects impossible values instead of guessing`() {
        assertNull(ScheduleToolArgs.parseDeadline("2026-02-30"))                // 不存在的日期
        assertNull(ScheduleToolArgs.parseDeadline("2026-13-01"))                // 月份越界
        assertNull(ScheduleToolArgs.parseDeadline("2026-12-25T25:00:00"))       // 小时越界
        assertNull(ScheduleToolArgs.parseDeadline("2026-12-25T18:60"))          // 分钟越界
        assertNull(ScheduleToolArgs.parseDeadline("2026-12-25T18:00:00+99:00")) // 偏移越界，不退回本地时区
        assertNull(ScheduleToolArgs.parseDeadline("2026/12/25"))
        assertNull(ScheduleToolArgs.parseDeadline("明天"))
        assertNull(ScheduleToolArgs.parseDeadline(""))
    }

    @Test
    fun `normalize category trims and lowercases while blank means missing`() {
        assertEquals("user", ScheduleToolArgs.normalizeCategory("User"))
        assertEquals("assistant", ScheduleToolArgs.normalizeCategory(" Assistant "))
        assertNull(ScheduleToolArgs.normalizeCategory(null))
        assertNull(ScheduleToolArgs.normalizeCategory(""))
        assertNull(ScheduleToolArgs.normalizeCategory("   "))
        // 非法值不会被静默改写成合法分类，交由调用方对照白名单拒绝
        assertEquals("work", ScheduleToolArgs.normalizeCategory("work"))
        assertEquals(setOf("user", "assistant"), ScheduleToolArgs.CATEGORIES)
    }

    @Test
    fun `coerce level falls back to default and clamps to range`() {
        assertEquals(1, ScheduleToolArgs.coerceLevel(null, 1))
        assertEquals(0, ScheduleToolArgs.coerceLevel(null, 0))
        assertEquals(2, ScheduleToolArgs.coerceLevel(2, 1))
        assertEquals(2, ScheduleToolArgs.coerceLevel(5, 1))
        assertEquals(0, ScheduleToolArgs.coerceLevel(-1, 1))
    }

    @Test
    fun `parse long accepts integer, numeric string and integral float`() {
        assertEquals(12L, ScheduleToolArgs.parseLong(JsonPrimitive(12)))
        assertEquals(12L, ScheduleToolArgs.parseLong(JsonPrimitive("12")))
        assertEquals(12L, ScheduleToolArgs.parseLong(JsonPrimitive(" 12 ")))
        assertEquals(12L, ScheduleToolArgs.parseLong(JsonPrimitive(12.0)))
        assertEquals(-3L, ScheduleToolArgs.parseLong(JsonPrimitive(-3)))
        assertNull(ScheduleToolArgs.parseLong(JsonPrimitive(12.5))) // 非整数浮点
        assertNull(ScheduleToolArgs.parseLong(JsonPrimitive("abc")))
        assertNull(ScheduleToolArgs.parseLong(JsonNull))
        assertNull(ScheduleToolArgs.parseLong(null))
        assertNull(ScheduleToolArgs.parseLong(buildJsonObject { put("id", 1) })) // 对象不是 ID
    }

    @Test
    fun `parse id list accepts array, scalar and comma separated string`() {
        val fromArray = ScheduleToolArgs.parseIdList(
            JsonArray(listOf(JsonPrimitive(3), JsonPrimitive("1"), JsonPrimitive(2.0)))
        )
        assertEquals(listOf(3L, 1L, 2L), fromArray) // 保持传入顺序
        assertEquals(listOf(7L), ScheduleToolArgs.parseIdList(JsonPrimitive(7))) // 单元素数组被写成标量
        assertEquals(listOf(1L, 2L, 3L), ScheduleToolArgs.parseIdList(JsonPrimitive("1, 2，3"))) // 含中文逗号
        assertEquals(
            listOf(1L),
            ScheduleToolArgs.parseIdList(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive("1")))) // 去重
        )
        assertTrue(ScheduleToolArgs.parseIdList(null).isEmpty())
        assertTrue(ScheduleToolArgs.parseIdList(JsonNull).isEmpty())
        // 非法元素丢弃
        assertTrue(
            ScheduleToolArgs.parseIdList(
                JsonArray(listOf(JsonNull, buildJsonObject { put("id", 1) }, JsonPrimitive("x")))
            ).isEmpty()
        )
    }
}
