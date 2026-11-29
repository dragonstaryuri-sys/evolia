package me.rerere.rikkahub.data.ai.tools

/**
 * WebP 导入兼容转换（WebP → PNG）的纯决策函数集合。
 *
 * 背景：沙箱内 Python（Chaquopy Pillow）无法解码 WebP，图片分析/绘图场景读取失败。
 * Android 侧在文件导入沙箱时用 BitmapFactory 解码并落一份 PNG 副本
 * （实现见 [PythonSandbox.importFile]），本对象只承载可 JVM 单测的判定逻辑。
 *
 * 不依赖任何 Android API。
 */
object WebpConvertRules {

    /** 文件头嗅探字节数：WebP 判定需要前 12 字节（RIFF + 4 字节长度 + WEBP） */
    const val HEADER_SNIFF_BYTES: Int = 16

    /**
     * 扩展名是否为 WebP（大小写不敏感）。
     */
    fun isWebpFilename(filename: String): Boolean {
        val extension = filename.substringAfterLast('.', "").lowercase()
        return extension == "webp"
    }

    /**
     * 文件头是否为 WebP 内容（RIFF....WEBP）。
     * 用于内容优先判定：预加载附件等固定命名为 .png 的场景，实际内容仍可能是 WebP。
     */
    fun isWebpHeader(header: ByteArray?): Boolean {
        if (header == null || header.size < 12) return false
        fun asciiAt(index: Int): Char = (header[index].toInt().and(0xFF)).toChar()
        val riff = asciiAt(0) == 'R' && asciiAt(1) == 'I' && asciiAt(2) == 'F' && asciiAt(3) == 'F'
        val webp = asciiAt(8) == 'W' && asciiAt(9) == 'E' && asciiAt(10) == 'B' && asciiAt(11) == 'P'
        return riff && webp
    }

    /**
     * 是否应尝试 WebP 兼容转换：扩展名或文件头任一命中即尝试。
     * 扩展名命中但内容非 WebP（伪装/改名的其他图片）交给 BitmapFactory 解码容错，
     * 解码成功照常产出 PNG 副本，失败不影响原文件。
     */
    fun shouldAttemptConversion(filename: String, header: ByteArray?): Boolean {
        return isWebpFilename(filename) || isWebpHeader(header)
    }

    /**
     * 生成转换后的 PNG 文件名：`{stem}_webp_converted.png`，与已有文件冲突时追加序号。
     *
     * 约束：
     * - 不覆盖任何已有文件（含历史转换产物，重复导入同一 WebP 生成新副本）；
     * - stem 为空（隐藏文件等病态命名）时回退 "converted"。
     *
     * @param existingNames 同目录下已有文件名集合
     */
    fun buildConvertedFileName(originalName: String, existingNames: Set<String>): String {
        val stem = originalName.substringBeforeLast('.', "").ifBlank { "converted" }
        val base = "${stem}_webp_converted.png"
        if (base !in existingNames) return base
        var index = 2
        while ("${stem}_webp_converted_$index.png" in existingNames) index++
        return "${stem}_webp_converted_$index.png"
    }
}
