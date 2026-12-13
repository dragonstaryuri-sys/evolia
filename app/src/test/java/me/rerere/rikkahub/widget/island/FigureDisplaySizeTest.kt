package me.rerere.rikkahub.widget.island

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 形象展示尺寸计算的纯函数单测：
 * - 宽度优先对齐目标宽度，高度按原图比例；
 * - 高度超过 maxHeightPx 时按高度反缩，保证形象不会比岛大；
 * - 原图比目标宽度还小时不放大。
 */
class FigureDisplaySizeTest {

    @Test
    fun `width is aligned to the island width and height keeps the ratio`() {
        // maxHeightPx 给很大，仅走宽度分支
        assertEquals(215 to 215, figureDisplaySize(400, 400, 215, 1000))
        assertEquals(215 to 323, figureDisplaySize(300, 450, 215, 1000))
        assertEquals(215 to 143, figureDisplaySize(450, 300, 215, 1000))
    }

    @Test
    fun `tall figure is scaled down by height when it exceeds max`() {
        // 竖版图：按宽度 215 算高度 323，超过 max 250 → 按高度 250 反算宽度 ≈ 167
        val (w, h) = figureDisplaySize(300, 450, 215, 250)
        assertEquals(250, h)
        // 300/450 * 250 ≈ 166.67 → 167
        assertEquals(167, w)
    }

    @Test
    fun `small figures are not upscaled`() {
        assertEquals(100 to 60, figureDisplaySize(100, 60, 215, 1000))
    }

    @Test
    fun `rounding never produces a zero pixel edge`() {
        assertEquals(200 to 1, figureDisplaySize(4000, 10, 200, 1000))
    }

    @Test
    fun `invalid input falls back to a minimal size`() {
        assertEquals(1 to 1, figureDisplaySize(0, 100, 215, 1000))
        assertEquals(1 to 1, figureDisplaySize(100, 0, 215, 1000))
        assertEquals(1 to 1, figureDisplaySize(100, 100, 0, 1000))
    }
}
