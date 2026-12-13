package me.rerere.rikkahub.widget.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 小组件文本按版面容量截断的纯函数单测。 */
class WidgetTextFitTest {

    @Test
    fun `text within budget is returned unchanged`() {
        assertEquals("相伴", WidgetTextFit.fit("相伴", 10))
        // 恰好等于容量
        assertEquals("一二三四", WidgetTextFit.fit("一二三四", 4))
    }

    @Test
    fun `long wide text is cut and ends with ellipsis`() {
        val text = "字".repeat(50)
        val fitted = WidgetTextFit.fit(text, 10)
        assertTrue(fitted.endsWith("…"))
        assertEquals("字".repeat(9) + "…", fitted)
        assertTrue(WidgetTextFit.units(fitted) <= 10f)
    }

    @Test
    fun `narrow characters use smaller width units`() {
        assertEquals(2.75f, WidgetTextFit.units("abcde"), 0.001f)
        assertEquals(3f, WidgetTextFit.units("中文字"), 0.001f)
        assertEquals(3.65f, WidgetTextFit.units("中文abc"), 0.001f)
    }

    @Test
    fun `mixed text is cut on unit boundary not character count`() {
        // 容量 10：省略号占 1，剩余 9 个单位可放 9 个全角或 16 个半角（16 × 0.55 = 8.8）
        val wide = WidgetTextFit.fit("字".repeat(20), 10)
        assertEquals(10, wide.length)
        val narrow = WidgetTextFit.fit("a".repeat(40), 10)
        assertEquals(17, narrow.length)
        assertTrue(narrow.endsWith("…"))
    }

    @Test
    fun `supplementary code points are kept intact`() {
        // 😀 占两个 char，不能被从中间截断
        val text = "😀".repeat(20)
        val fitted = WidgetTextFit.fit(text, 5)
        assertTrue(fitted.endsWith("…"))
        assertEquals("😀".repeat(7) + "…", fitted)
    }

    @Test
    fun `unassigned or unknown code points are treated as narrow without crashing`() {
        // U+0378 是未分配码点
        assertEquals(0.55f, WidgetTextFit.units("\u0378"), 0.001f)
        // 容量 3：省略号占 1，剩余 2 个单位可放 3 个半角字符（3 × 0.55 = 1.65）
        assertEquals("a\u0378b…", WidgetTextFit.fit("a\u0378bcdefghij", 3))
    }

    @Test
    fun `empty text fits anywhere`() {
        assertEquals("", WidgetTextFit.fit("", 1))
        assertEquals(0f, WidgetTextFit.units(""), 0f)
    }
}
