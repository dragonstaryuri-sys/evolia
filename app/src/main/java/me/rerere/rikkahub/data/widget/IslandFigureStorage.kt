package me.rerere.rikkahub.data.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.common.utils.LogUtil
import java.io.File
import java.io.IOException

/**
 * 透明边距裁剪的纯函数（JVM 可测）。
 * 返回 [left, top, right, bottom]（含边界）；整张图都低于透明阈值时返回 null。
 */
object FigureBounds {
    fun contentBounds(
        width: Int,
        height: Int,
        alphaAt: (x: Int, y: Int) -> Int,
        alphaThreshold: Int = 8
    ): IntArray? {
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (alphaAt(x, y) > alphaThreshold) {
                    if (x < left) left = x
                    if (x > right) right = x
                    if (y < top) top = y
                    if (y > bottom) bottom = y
                }
            }
        }
        return if (right < left || bottom < top) null else intArrayOf(left, top, right, bottom)
    }
}

/**
 * 浮岛形象文件存储：用户上传的透明 PNG 落在 filesDir/widget/ 下，与浮岛基础视觉资源相互独立。
 *
 * 系统图片选择器返回的 URI 不保证长期可访问，所以一律复制为应用私有文件，
 * 设置里只保存相对文件名。解码、缩放、写盘全部在 IO 线程，并限制尺寸防止 OOM。
 * 管理页与所有小组件都通过本类读取形象，缩放 / 位置适配不在各小组件里各写一套。
 */
class IslandFigureStorage(private val context: Context) {
    companion object {
        private const val TAG = "IslandFigure"

        const val DIR_NAME = "widget"
        const val FILE_PREFIX = "island_figure_"
        private const val FILE_EXTENSION = "png"

        /** 入库时最长边上限（px） */
        const val MAX_EDGE_PX = 1024

        /** 可接受的原文件大小上限，防止异常大文件进入解码流程 */
        const val MAX_SOURCE_BYTES = 25L * 1024 * 1024

        private val FILE_NAME_PATTERN = Regex("^${FILE_PREFIX}\\d{1,24}\\.$FILE_EXTENSION$")

        /**
         * 可备份的形象文件（WebDAV FILES 项）：只认本类生成的 PNG，
         * 跳过 `.tmp` 残留与任何异常文件，避免把写了一半的临时图打进备份。
         * 纯字符串匹配，JVM 单测固化。
         */
        fun isBackupableFigure(fileName: String): Boolean =
            FILE_NAME_PATTERN.matches(fileName)
    }

    sealed interface ImportResult {
        data class Success(val fileName: String) : ImportResult

        data class Failure(val error: ImportError) : ImportResult
    }

    enum class ImportError { TOO_LARGE, UNREADABLE, IO }

    private fun dir(): File = File(context.filesDir, DIR_NAME)

    /**
     * 把设置里保存的文件名解析为文件。只接受本类生成的文件名格式，
     * 避免从备份还原出来的异常字符串拼出 widget/ 之外的路径。
     */
    fun fileFor(fileName: String): File? {
        val name = fileName.trim()
        if (!FILE_NAME_PATTERN.matches(name)) return null
        return File(context.filesDir, "$DIR_NAME/$name")
    }

    /**
     * 导入一张图片为浮岛形象：降采样到最长边不超过 [MAX_EDGE_PX]，裁掉透明边距，
     * 重新编码为 PNG（保留透明背景）后原子落盘。任何失败都不会影响现有形象。
     */
    suspend fun import(uri: Uri): ImportResult = withContext(Dispatchers.IO) {
        try {
            val sourceSize = querySourceSize(uri)
            if (sourceSize != null && sourceSize > MAX_SOURCE_BYTES) {
                return@withContext ImportResult.Failure(ImportError.TOO_LARGE)
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return@withContext ImportResult.Failure(ImportError.UNREADABLE)
            }

            var sampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= MAX_EDGE_PX) {
                sampleSize *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = try {
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, options)
                }
            } catch (_: OutOfMemoryError) {
                null
            } ?: return@withContext ImportResult.Failure(ImportError.UNREADABLE)

            try {
                val normalized = try {
                    normalize(decoded)
                } catch (_: OutOfMemoryError) {
                    null
                } ?: return@withContext ImportResult.Failure(ImportError.UNREADABLE)

                try {
                    writePng(normalized)
                } finally {
                    if (normalized !== decoded) normalized.recycle()
                }
            } finally {
                decoded.recycle()
            }
        } catch (e: Exception) {
            LogUtil.w(TAG, "import figure failed: ${e.message}")
            ImportResult.Failure(ImportError.IO)
        }
    }

    /**
     * 读取形象位图，最长边不超过 [maxEdgePx]（RemoteViews 会原样传输位图，必须控制体积）。
     * 文件缺失或损坏返回 null，由调用方降级为占位状态。
     */
    fun loadBitmap(fileName: String, maxEdgePx: Int): Bitmap? {
        val file = fileFor(fileName) ?: return null
        if (!file.isFile) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= maxEdgePx) {
                sampleSize *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
            val longest = maxOf(decoded.width, decoded.height)
            if (longest <= maxEdgePx) {
                decoded
            } else {
                val scaled = scaleDown(decoded, maxEdgePx)
                if (scaled !== decoded) decoded.recycle()
                scaled
            }
        } catch (e: Exception) {
            LogUtil.w(TAG, "load figure failed: ${e.message}")
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    fun delete(fileName: String) {
        fileFor(fileName)?.let(::deleteFile)
    }

    /** 删除目录下除 [keepFileName] 以外的形象文件与残留临时文件，避免替换 / 清除后留下无用文件。 */
    fun prune(keepFileName: String) {
        val keep = fileFor(keepFileName)?.name
        runCatching {
            dir().listFiles()?.forEach { file ->
                if (file.isFile && file.name != keep && isManagedFile(file.name)) {
                    deleteFile(file)
                }
            }
        }
    }

    private fun isManagedFile(name: String): Boolean =
        name.startsWith(FILE_PREFIX) && (name.endsWith(".$FILE_EXTENSION") || name.endsWith(".tmp"))

    private fun deleteFile(file: File) {
        runCatching {
            if (file.exists() && !file.delete()) {
                LogUtil.w(TAG, "delete figure failed: ${file.name}")
            }
        }
    }

    private fun querySourceSize(uri: Uri): Long? = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }?.takeIf { it >= 0 }
    }.getOrNull()

    private fun scaleDown(source: Bitmap, maxEdgePx: Int): Bitmap {
        val ratio = maxEdgePx.toFloat() / maxOf(source.width, source.height)
        return Bitmap.createScaledBitmap(
            source,
            (source.width * ratio).toInt().coerceAtLeast(1),
            (source.height * ratio).toInt().coerceAtLeast(1),
            true
        )
    }

    /**
     * 等比缩到 [MAX_EDGE_PX] 内并裁掉透明边距。可能返回 [source] 本身；
     * 整张图都透明时返回 null（视为无效图片）。调用方负责回收 [source] 与返回值（同一对象时只回收一次）。
     */
    private fun normalize(source: Bitmap): Bitmap? {
        val scaled = if (maxOf(source.width, source.height) <= MAX_EDGE_PX) {
            source
        } else {
            try {
                scaleDown(source, MAX_EDGE_PX)
            } catch (_: OutOfMemoryError) {
                return null
            }
        }

        val bounds = try {
            findContentBounds(scaled)
        } catch (e: Throwable) {
            if (scaled !== source) scaled.recycle()
            throw e
        }
        if (bounds == null) {
            if (scaled !== source) scaled.recycle()
            return null
        }

        val left = bounds[0]
        val top = bounds[1]
        val width = bounds[2] - left + 1
        val height = bounds[3] - top + 1
        if (left == 0 && top == 0 && width == scaled.width && height == scaled.height) {
            return scaled
        }
        val cropped = try {
            Bitmap.createBitmap(scaled, left, top, width, height)
        } catch (e: Throwable) {
            if (scaled !== source) scaled.recycle()
            throw e
        }
        if (scaled !== source) scaled.recycle()
        return cropped
    }

    private fun findContentBounds(bitmap: Bitmap): IntArray? {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        return FigureBounds.contentBounds(width, height, alphaAt = { x, y ->
            (pixels[y * width + x] ushr 24) and 0xFF
        })
    }

    private fun writePng(bitmap: Bitmap): ImportResult {
        val directory = dir()
        if (!directory.isDirectory && !directory.mkdirs()) {
            return ImportResult.Failure(ImportError.IO)
        }
        val target = newFile(directory)
        val tmp = File(directory, target.name + ".tmp")
        return try {
            tmp.outputStream().use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw IOException("PNG compress failed")
                }
                output.flush()
            }
            if (tmp.renameTo(target)) {
                ImportResult.Success(target.name)
            } else {
                tmp.delete()
                ImportResult.Failure(ImportError.IO)
            }
        } catch (e: Exception) {
            tmp.delete()
            LogUtil.w(TAG, "write figure failed: ${e.message}")
            ImportResult.Failure(ImportError.IO)
        }
    }

    private fun newFile(directory: File): File {
        val stamp = System.currentTimeMillis().toString()
        var candidate = File(directory, "$FILE_PREFIX$stamp.$FILE_EXTENSION")
        var suffix = 0
        while (candidate.exists()) {
            suffix++
            candidate = File(directory, "$FILE_PREFIX$stamp$suffix.$FILE_EXTENSION")
        }
        return candidate
    }
}
