package me.rerere.rikkahub.data.widget

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 透明边距裁剪纯函数单测。 */
class FigureBoundsTest {

    private fun boundsOf(width: Int, height: Int, opaque: Set<Pair<Int, Int>>): IntArray? =
        FigureBounds.contentBounds(width, height, alphaAt = { x, y ->
            if ((x to y) in opaque) 255 else 0
        })

    @Test
    fun `fully transparent image has no content`() {
        assertNull(boundsOf(4, 3, emptySet()))
    }

    @Test
    fun `fully opaque image keeps full bounds`() {
        val opaque = (0 until 4).flatMap { x -> (0 until 3).map { y -> x to y } }.toSet()
        assertArrayEquals(intArrayOf(0, 0, 3, 2), boundsOf(4, 3, opaque))
    }

    @Test
    fun `transparent margins are trimmed to content`() {
        // (10, 10) 与 (5, 20) 不透明 → [5, 10, 10, 20]
        assertArrayEquals(intArrayOf(5, 10, 10, 20), boundsOf(30, 30, setOf(10 to 10, 5 to 20)))
    }

    @Test
    fun `alpha below threshold counts as transparent`() {
        val result = FigureBounds.contentBounds(2, 2, alphaAt = { x, _ -> if (x == 1) 255 else 7 })
        assertArrayEquals(intArrayOf(1, 0, 1, 1), result)
    }

    @Test
    fun `edge pixels are included in bounds`() {
        assertArrayEquals(intArrayOf(0, 0, 0, 0), boundsOf(1, 1, setOf(0 to 0)))
        assertArrayEquals(intArrayOf(0, 0, 0, 0), boundsOf(3, 1, setOf(0 to 0)))
    }

    @Test
    fun `result bounds are inclusive`() {
        val bounds = boundsOf(6, 6, setOf(2 to 3, 4 to 4))!!
        val width = bounds[2] - bounds[0] + 1
        val height = bounds[3] - bounds[1] + 1
        assertEquals(3, width)
        assertEquals(2, height)
    }
}
