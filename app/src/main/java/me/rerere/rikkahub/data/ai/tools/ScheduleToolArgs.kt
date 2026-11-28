package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * 日程工具（schedule_manager / schedule_planner）的入参解析：纯 Kotlin，无 Android 依赖，有单测固化。
 *
 * 模型传参并不总遵守 schema：ID 常以字符串或浮点形式出现、时间常只到分钟或带时区偏移、
 * 枚举值大小写不一、可选字符串留空。这里统一做宽容解析——格式上的小出入不应变成一次失败的调用；
 * 但无法确定语义的值（不存在的日期、越界的小时）一律返回 null，由调用方给出明确错误。
 */
internal object ScheduleToolArgs {

    /** 待办分类白名单（与日程页两个 Tab 一致，其他取值会造出界面上看不到的待办） */
    val CATEGORIES = setOf("user", "assistant")

    private val INTEGER = Regex("""^-?\d+$""")
    private val FLOAT_INTEGER = Regex("""^-?\d+\.0+$""")
    private val DATE_ONLY = Regex("""^(\d{4})-(\d{2})-(\d{2})$""")
    private val DATE_TIME = Regex(
        """^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2})(?:\.\d+)?)?\s*(Z|[+-]\d{2}:?\d{2})?$"""
    )

    /** category 归一：去空白并转小写；未提供（null / 空白 / JSON null）返回 null。是否合法由调用方对照 [CATEGORIES] 判断 */
    fun normalizeCategory(raw: String?): String? = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    /** 重要度 / 紧急度 / 难度归一到 0..2；未提供取 [defaultValue] */
    fun coerceLevel(value: Int?, defaultValue: Int): Int = (value ?: defaultValue).coerceIn(0, 2)

    /**
     * 解析待办截止时间，返回 epoch 毫秒；格式无效返回 null。
     * - 仅日期 `yyyy-MM-dd`：归一为当天中午 12:00（默认时区），避免提醒落在深夜；
     * - 日期时间 `yyyy-MM-dd'T'HH:mm[:ss]`（分隔符也接受空格，秒与小数秒可省略）：按默认时区；
     * - 带时区偏移（`+08:00` / `-0500` / `Z`）：按该偏移换算。
     * 日期与时刻必须是真实存在的值（2026-02-30、25:00 均视为无效）。
     */
    fun parseDeadline(raw: String): Long? {
        val text = raw.trim()
        DATE_ONLY.matchEntire(text)?.let { m ->
            val day = localDate(m) ?: return null
            return day.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        val m = DATE_TIME.matchEntire(text) ?: return null
        val day = localDate(m) ?: return null
        val local = runCatching {
            LocalDateTime.of(day, LocalTime.of(m.groupValues[4].toInt(), m.groupValues[5].toInt(), m.groupValues[6].toIntOrNull() ?: 0))
        }.getOrNull() ?: return null
        val zone = zoneOf(m.groupValues[7]) ?: return null
        return local.atZone(zone).toInstant().toEpochMilli()
    }

    /**
     * 解析单个 ID：整数、数字字符串（"12"）与整数值的浮点（12.0）都接受。
     * 缺字段、JSON null、对象或无法识别的文本返回 null。
     */
    fun parseLong(element: JsonElement?): Long? {
        val text = (element as? JsonPrimitive)?.content?.trim() ?: return null
        when {
            INTEGER.matches(text) -> return text.toLongOrNull()
            FLOAT_INTEGER.matches(text) -> return text.substringBefore('.').toLongOrNull()
        }
        return null
    }

    /**
     * 解析 ID 列表：标准形式是数组；兼容单个标量（模型常把单元素数组写成标量）与逗号分隔字符串。
     * 无法识别的元素被丢弃，结果去重并保持传入顺序。
     */
    fun parseIdList(element: JsonElement?): List<Long> {
        val tokens: List<String> = when (element) {
            is JsonArray -> element.mapNotNull { (it as? JsonPrimitive)?.content?.trim() }
            is JsonPrimitive -> element.content.split(',', '，', ' ', '\n')
            else -> emptyList()
        }
        return tokens.mapNotNull { parseLong(JsonPrimitive(it)) }.distinct()
    }

    private fun localDate(m: MatchResult): LocalDate? {
        val (year, month, day) = m.destructured
        return runCatching { LocalDate.of(year.toInt(), month.toInt(), day.toInt()) }.getOrNull()
    }

    /** 时区偏移 token → ZoneId：缺省为系统默认时区；偏移越界（超过 ±18 小时）视为无效，不猜测 */
    private fun zoneOf(token: String): ZoneId? {
        if (token.isEmpty()) return ZoneId.systemDefault()
        if (token == "Z") return ZoneOffset.UTC
        val sign = if (token.startsWith("-")) -1 else 1
        val digits = token.drop(1).replace(":", "")
        val hours = digits.substring(0, 2).toInt()
        val minutes = digits.substring(2, 4).toInt()
        return runCatching { ZoneOffset.ofHoursMinutes(sign * hours, sign * minutes) }.getOrNull()
    }
}
