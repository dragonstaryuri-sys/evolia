package me.rerere.rikkahub.widget.island

/**
 * 小组件文本按版面容量截断的纯函数（JVM 可测）。
 *
 * Glance 的 maxLines 只会硬裁掉超出部分，不会显示省略号；这里按版面能容纳的「宽度单位」
 * 预先截断并以省略号结尾。中文等全角字符计 1 个单位，其余按 0.55 估算。
 */
object WidgetTextFit {
    private const val WIDE_UNIT = 1f
    private const val NARROW_UNIT = 0.55f
    private const val ELLIPSIS_UNIT = 1f

    fun isWide(codePoint: Int): Boolean {
        // 未分配码点上 UnicodeScript.of 会抛异常，按窄字符处理
        val script = runCatching { Character.UnicodeScript.of(codePoint) }.getOrNull()
        return script == Character.UnicodeScript.HAN ||
            script == Character.UnicodeScript.HIRAGANA ||
            script == Character.UnicodeScript.KATAKANA ||
            script == Character.UnicodeScript.HANGUL
    }

    fun units(text: String): Float {
        var total = 0f
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            total += if (isWide(codePoint)) WIDE_UNIT else NARROW_UNIT
            index += Character.charCount(codePoint)
        }
        return total
    }

    /** 不超过 [maxUnits] 时原样返回；超出时截到容量内并追加省略号。 */
    fun fit(text: String, maxUnits: Int): String {
        if (units(text) <= maxUnits) return text
        val budget = maxUnits - ELLIPSIS_UNIT
        val builder = StringBuilder(text.length)
        var used = 0f
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            val width = if (isWide(codePoint)) WIDE_UNIT else NARROW_UNIT
            if (used + width > budget) break
            builder.appendCodePoint(codePoint)
            used += width
            index += Character.charCount(codePoint)
        }
        return builder.toString().trimEnd() + "…"
    }
}
