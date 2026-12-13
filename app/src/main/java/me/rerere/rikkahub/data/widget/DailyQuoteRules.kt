package me.rerere.rikkahub.data.widget

import java.time.Instant
import java.time.ZoneId

/**
 * 每日寄语的校验规则（纯函数，JVM 单测固化）。
 *
 * 寄语由 Agent 通过 device_control 的 UPDATE_DAILY_QUOTE 更新，没有用户编辑入口；
 * 校验不通过时调用方不得写入，旧寄语保持不变。
 */
object DailyQuoteRules {

    /** 寄语正文长度上限（按字符计），超出直接拒绝而不是静默截断 */
    const val MAX_QUOTE_LENGTH = 120

    /** 署名长度上限 */
    const val MAX_AUTHOR_LENGTH = 24

    sealed interface Validation {
        data class Valid(val quote: String, val author: String) : Validation

        data class Invalid(val reason: Reason) : Validation
    }

    enum class Reason { EMPTY, QUOTE_TOO_LONG, AUTHOR_TOO_LONG }

    /**
     * 归一化并校验一条寄语：首尾去空白、连续 3 个以上换行折叠为 2 个；
     * 署名留空时使用 [defaultAuthor]。
     */
    fun validate(quote: String?, author: String?, defaultAuthor: String): Validation {
        val normalizedQuote = quote
            ?.trim()
            ?.replace(Regex("\n{3,}"), "\n\n")
            .orEmpty()
        if (normalizedQuote.isEmpty()) return Validation.Invalid(Reason.EMPTY)
        if (normalizedQuote.length > MAX_QUOTE_LENGTH) return Validation.Invalid(Reason.QUOTE_TOO_LONG)

        val normalizedAuthor = author?.trim().orEmpty().ifEmpty { defaultAuthor }
        if (normalizedAuthor.length > MAX_AUTHOR_LENGTH) return Validation.Invalid(Reason.AUTHOR_TOO_LONG)

        return Validation.Valid(quote = normalizedQuote, author = normalizedAuthor)
    }

    /**
     * 「每日寄语」定时任务预设的建议执行时刻：下一个 23:59（今天还没到则为今天，否则为明天）。
     * 只用于给新建任务的弹窗填一个默认时间，用户仍然可以自行修改。
     */
    fun nextDailyQuoteRunTime(nowMs: Long, zone: ZoneId): Long {
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val today = now.toLocalDate().atTime(23, 59).atZone(zone)
        val target = if (today.toInstant().isAfter(now.toInstant())) today else today.plusDays(1)
        return target.toInstant().toEpochMilli()
    }
}
