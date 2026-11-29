package me.rerere.rikkahub.data.ai.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebpConvertRulesTest {

    /** 构造前 N 字节嗅探头（不足处截断） */
    private fun headerOf(vararg bytes: Int): ByteArray = bytes.map { it.toByte() }.toByteArray()

    private fun webpHeader(): ByteArray {
        val header = ByteArray(12)
        "RIFF".forEachIndexed { i, c -> header[i] = c.code.toByte() }
        header[4] = 0x10; header[5] = 0x00; header[6] = 0x00; header[7] = 0x00
        "WEBP".forEachIndexed { i, c -> header[8 + i] = c.code.toByte() }
        return header
    }

    private fun pngHeader(): ByteArray = headerOf(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    // ------------------------------------------------------------------
    // isWebpFilename
    // ------------------------------------------------------------------

    @Test
    fun `webp filename detection is case-insensitive`() {
        assertTrue(WebpConvertRules.isWebpFilename("cat.webp"))
        assertTrue(WebpConvertRules.isWebpFilename("CAT.WEBP"))
        assertTrue(WebpConvertRules.isWebpFilename("my.photo.WebP"))
    }

    @Test
    fun `non-webp filenames are rejected`() {
        assertFalse(WebpConvertRules.isWebpFilename("cat.png"))
        assertFalse(WebpConvertRules.isWebpFilename("cat.jpg"))
        assertFalse(WebpConvertRules.isWebpFilename("catwebp"))
        assertFalse(WebpConvertRules.isWebpFilename("cat"))
        assertFalse(WebpConvertRules.isWebpFilename(""))
    }

    // ------------------------------------------------------------------
    // isWebpHeader
    // ------------------------------------------------------------------

    @Test
    fun `webp header detected by content`() {
        assertTrue(WebpConvertRules.isWebpHeader(webpHeader()))
    }

    @Test
    fun `non-webp headers rejected`() {
        assertFalse(WebpConvertRules.isWebpHeader(pngHeader()))
        // RIFF 容器但非 WEBP（如 WAV）
        assertFalse(
            WebpConvertRules.isWebpHeader(
                headerOf('R'.code, 'I'.code, 'F'.code, 'F'.code, 0x10, 0x00, 0x00, 0x00, 'W'.code, 'A'.code, 'V'.code, 'E'.code)
            )
        )
        assertFalse(WebpConvertRules.isWebpHeader(null))
        assertFalse(WebpConvertRules.isWebpHeader(ByteArray(0)))
        assertFalse(WebpConvertRules.isWebpHeader(ByteArray(11))) // 不足 12 字节
    }

    // ------------------------------------------------------------------
    // shouldAttemptConversion：扩展名或内容任一命中
    // ------------------------------------------------------------------

    @Test
    fun `conversion triggered by extension even without header`() {
        assertTrue(WebpConvertRules.shouldAttemptConversion("cat.webp", null))
    }

    @Test
    fun `conversion triggered by webp content despite png name (preload case)`() {
        // 预加载附件固定命名 attachment_N.png，内容仍可能是 WebP
        assertTrue(WebpConvertRules.shouldAttemptConversion("attachment_0.png", webpHeader()))
    }

    @Test
    fun `ordinary png import never triggers conversion`() {
        assertFalse(WebpConvertRules.shouldAttemptConversion("photo.png", pngHeader()))
        assertFalse(WebpConvertRules.shouldAttemptConversion("photo.jpg", null))
        assertFalse(WebpConvertRules.shouldAttemptConversion("notes.txt", null))
    }

    // ------------------------------------------------------------------
    // buildConvertedFileName：命名与去重
    // ------------------------------------------------------------------

    @Test
    fun `converted name follows stem_webp_converted convention`() {
        assertEquals(
            "cat_webp_converted.png",
            WebpConvertRules.buildConvertedFileName("cat.webp", emptySet())
        )
        assertEquals(
            "attachment_0_webp_converted.png",
            WebpConvertRules.buildConvertedFileName("attachment_0.png", emptySet())
        )
    }

    @Test
    fun `conflicting names get numeric suffix`() {
        assertEquals(
            "cat_webp_converted_2.png",
            WebpConvertRules.buildConvertedFileName("cat.webp", setOf("cat_webp_converted.png"))
        )
        assertEquals(
            "cat_webp_converted_3.png",
            WebpConvertRules.buildConvertedFileName(
                "cat.webp",
                setOf("cat_webp_converted.png", "cat_webp_converted_2.png")
            )
        )
    }

    @Test
    fun `existing converted file for a different stem does not collide`() {
        assertEquals(
            "dog_webp_converted.png",
            WebpConvertRules.buildConvertedFileName(
                "dog.webp",
                setOf("cat.webp", "cat_webp_converted.png")
            )
        )
    }

    @Test
    fun `blank stem falls back to converted`() {
        assertEquals(
            "converted_webp_converted.png",
            WebpConvertRules.buildConvertedFileName(".webp", emptySet())
        )
    }

    @Test
    fun `multi-dot stem keeps middle parts`() {
        assertEquals(
            "my.photo_webp_converted.png",
            WebpConvertRules.buildConvertedFileName("my.photo.webp", emptySet())
        )
    }

    @Test
    fun `existing names containing original name do not block base name`() {
        // 只按最终 PNG 文件名去重，原始 webp 名不应参与冲突判定
        assertEquals(
            "cat_webp_converted.png",
            WebpConvertRules.buildConvertedFileName("cat.webp", setOf("cat.webp", "cat.png"))
        )
    }
}
