package me.rerere.rikkahub.ui.components.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多图逐张编辑队列纯状态机测试：保证顺序稳定、取消不丢已完成结果、不支持并发批次。
 */
class ImageCropQueueSnapshotTest {

    @Test
    fun `start takes first item as current and keeps the rest pending in order`() {
        val queue = ImageCropQueueSnapshot<String>().start(listOf("a", "b", "c"))
        assertEquals("a", queue.current)
        assertEquals(listOf("b", "c"), queue.pending)
        assertTrue(queue.completed.isEmpty())
        assertTrue(queue.isBusy)
    }

    @Test
    fun `start with empty selection keeps queue idle`() {
        val queue = ImageCropQueueSnapshot<String>().start(emptyList())
        assertNull(queue.current)
        assertFalse(queue.isBusy)
    }

    @Test
    fun `start while busy is ignored to keep the active batch`() {
        val queue = ImageCropQueueSnapshot<String>().start(listOf("a", "b"))
        val ignored = queue.start(listOf("x", "y"))
        assertEquals("a", ignored.current)
        assertEquals(listOf("b"), ignored.pending)
    }

    @Test
    fun `complete advances one by one and preserves original order`() {
        var queue = ImageCropQueueSnapshot<String>().start(listOf("a", "b", "c"))
        queue = queue.complete("a1")
        assertEquals("b", queue.current)
        queue = queue.complete("b1")
        assertEquals("c", queue.current)
        queue = queue.complete("c1")
        assertFalse(queue.isBusy)
        assertEquals(listOf("a1", "b1", "c1"), queue.completed)
    }

    @Test
    fun `complete without active image is a no-op`() {
        val queue = ImageCropQueueSnapshot<String>().complete("x")
        assertFalse(queue.isBusy)
        assertTrue(queue.completed.isEmpty())
    }

    @Test
    fun `cancel drops current and pending but keeps completed results`() {
        var queue = ImageCropQueueSnapshot<String>().start(listOf("a", "b", "c"))
        queue = queue.complete("a1")
        queue = queue.cancel()
        assertNull(queue.current)
        assertTrue(queue.pending.isEmpty())
        assertEquals(listOf("a1"), queue.completed)
        assertFalse(queue.isBusy)
    }

    @Test
    fun `cancel without active image is a no-op`() {
        val queue = ImageCropQueueSnapshot<String>().cancel()
        assertFalse(queue.isBusy)
        assertTrue(queue.completed.isEmpty())
    }
}
