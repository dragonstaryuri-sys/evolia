package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import kotlin.uuid.Uuid

/**
 * Manages sandboxed directories for Python execution.
 * Each assistant gets its own isolated directory (shared across that assistant's conversations).
 * Legacy layouts may still contain per-conversation directories; they are not migrated.
 */
class PythonSandbox(private val context: Context) {
    private companion object {
        const val TAG = "PythonSandbox"
    }

    private val baseDir = File(context.filesDir, "python_sandbox")

    /**
     * 文件导入结果。
     * @param relativePath 原始文件在沙箱内的相对路径（行为与旧版一致）
     * @param convertedRelativePath 源为 WebP 时自动生成的 PNG 副本相对路径；转换失败/未触发为 null
     */
    data class ImportResult(
        val relativePath: String,
        val convertedRelativePath: String? = null,
    )

    init {
        if (!baseDir.exists()) {
            baseDir.mkdirs()
        }
    }

    /**
     * Get the sandbox working directory for a specific assistant.
     * Creates the directory if it doesn't exist.
     * 目录名即助手 id；同一助手跨会话共享沙箱（历史遗留的会话目录不迁移、不影响）。
     */
    fun getWorkDir(assistantId: Uuid): File {
        val dir = File(baseDir, assistantId.toString())
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    /**
     * Save output from Python to a file and return its content URI.
     */
    fun saveOutputFile(dirId: Uuid, filename: String, data: ByteArray): Uri {
        val dir = getWorkDir(dirId)
        val file = File(dir, filename)
        file.writeBytes(data)
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }

    /**
     * Copy a user-provided file into the sandbox for Python to access.
     * Returns the path within the sandbox (relative to the conversation directory).
     *
     * WebP 兼容转换：源内容为 WebP（按扩展名或文件头判定，覆盖预加载附件固定命名为 .png
     * 的场景）时，用 BitmapFactory 解码并另存一份 PNG 副本（见 [WebpConvertRules]），
     * 原始文件保留不动。转换失败只记录日志，不影响导入本身。
     */
    fun importFile(dirId: Uuid, sourceUri: Uri, filename: String): ImportResult {
        val dir = getWorkDir(dirId)
        val destFile = File(dir, filename)

        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            destFile.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: throw java.io.FileNotFoundException("Could not open input stream for URI: $sourceUri (File not found or no permission)")

        val convertedPath = convertWebpToPng(dir, destFile)
        return ImportResult(relativePath = filename, convertedRelativePath = convertedPath)
    }

    /**
     * WebP → PNG 兼容转换（仅导入路径触发，不做缩采样、不改原图分辨率）。
     *
     * 约束：
     * - 解码/压缩/写盘任一失败 → 返回 null，原始文件保留，不产生损坏的转换文件；
     * - PNG 先写 `.tmp` 再 rename（与 SandboxFileRepository 写回策略一致，
     *   `.tmp` 会被文件扫描跳过，中途失败不会在文件列表露出半成品）；
     * - Bitmap 在 finally 中 recycle，避免大图驻留内存；
     * - 捕获 Throwable 兜底 OOM（大尺寸 WebP 全量解码可能超堆），不向上抛。
     *
     * @return 转换出的 PNG 文件名（与源文件同目录），未触发或失败返回 null
     */
    private fun convertWebpToPng(dir: File, originalFile: File): String? {
        val header = readFileHeader(originalFile)
        if (!WebpConvertRules.shouldAttemptConversion(originalFile.name, header)) return null

        var tmpFile: File? = null
        try {
            // 解码边界探测：仅读图片元信息，用于失败时日志与解码结果校验（不做采样压缩）
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(originalFile.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                Log.w(TAG, "WebP compat convert: undecodable image, keep original: ${originalFile.name}")
                return null
            }

            // 全量解码（默认 ARGB_8888，保留透明通道），不做降采样以保持原图尺寸
            val bitmap = BitmapFactory.decodeFile(originalFile.absolutePath)
            if (bitmap == null) {
                Log.w(TAG, "WebP compat convert: decode failed, keep original: ${originalFile.name}")
                return null
            }
            try {
                val parent = originalFile.parentFile ?: dir
                val existingNames = (parent.listFiles() ?: emptyArray())
                    .mapTo(mutableSetOf()) { it.name }
                val pngName = WebpConvertRules.buildConvertedFileName(originalFile.name, existingNames)
                val target = File(parent, pngName)
                tmpFile = File(parent, "$pngName.tmp")

                val compressed = tmpFile.outputStream().use { output ->
                    val ok = bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                    output.flush()
                    ok
                }
                if (!compressed || !tmpFile.renameTo(target)) {
                    Log.w(TAG, "WebP compat convert: write failed, keep original: ${originalFile.name}")
                    tmpFile.delete()
                    return null
                }
                Log.i(
                    TAG,
                    "WebP compat convert: ${originalFile.name} (${bounds.outWidth}x${bounds.outHeight}) -> $pngName"
                )
                return pngName
            } finally {
                bitmap.recycle()
            }
        } catch (e: Throwable) {
            // 含 OOM 兜底：大图解码失败不能拖垮导入流程，原始文件始终保留
            Log.w(TAG, "WebP compat convert: unexpected failure, keep original: ${originalFile.name}", e)
            tmpFile?.delete()
            return null
        }
    }

    /** 读取文件头部若干字节用于格式嗅探；读不到返回 null。 */
    private fun readFileHeader(file: File): ByteArray? {
        return runCatching {
            file.inputStream().use { input ->
                val buffer = ByteArray(WebpConvertRules.HEADER_SNIFF_BYTES)
                var read = 0
                while (read < buffer.size) {
                    val n = input.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                if (read <= 0) null else buffer.copyOf(read)
            }
        }.getOrNull()
    }

    /**
     * Get File object for a path within the sandbox.
     */
    fun getFile(dirId: Uuid, relativePath: String): File {
        val dir = getWorkDir(dirId)
        return File(dir, relativePath)
    }

    /**
     * List all files in a conversation's sandbox.
     */
    fun listFiles(dirId: Uuid): List<FileInfo> {
        val dir = getWorkDir(dirId)
        if (!dir.exists()) return emptyList()

        return dir.walkTopDown()
            .filter { it.isFile }
            .map { file ->
                FileInfo(
                    name = file.relativeTo(dir).path,
                    size = file.length(),
                    isImage = file.extension.lowercase() in listOf("jpg", "jpeg", "png", "gif", "webp", "bmp"),
                    mimeType = getMimeType(file.extension),
                    lastModified = file.lastModified()
                )
            }
            .toList()
    }

    /**
     * Delete a specific file from the sandbox.
     * Returns true if the file was deleted, false if it didn't exist.
     */
    fun deleteFile(dirId: Uuid, relativePath: String): Boolean {
        val dir = getWorkDir(dirId)
        val file = File(dir, relativePath)

        // Security: ensure file is within sandbox directory
        val realPath = file.canonicalPath
        val realDir = dir.canonicalPath
        if (!realPath.startsWith(realDir)) {
            throw SecurityException("Access denied: path outside sandbox")
        }

        return if (file.exists() && file.isFile) {
            file.delete()
        } else {
            false
        }
    }

    /**
     * Clean up a conversation's sandbox when the chat is deleted.
     */
    fun cleanupConversation(conversationId: Uuid) {
        val dir = File(baseDir, conversationId.toString())
        if (dir.exists()) {
            dir.deleteRecursively()
        }
    }

    /**
     * Get content URI for a file in the sandbox (for sharing/downloading).
     */
    fun getFileUri(dirId: Uuid, relativePath: String): Uri {
        val file = getFile(dirId, relativePath)
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }

    private fun getMimeType(extension: String): String {
        return when (extension.lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "pdf" -> "application/pdf"
            "txt" -> "text/plain"
            "json" -> "application/json"
            "csv" -> "text/csv"
            "html", "htm" -> "text/html"
            "xml" -> "text/xml"
            "zip" -> "application/zip"
            "mp3" -> "audio/mpeg"
            "mp4" -> "video/mp4"
            "wav" -> "audio/wav"
            else -> "application/octet-stream"
        }
    }

    data class FileInfo(
        val name: String,
        val size: Long,
        val isImage: Boolean,
        val mimeType: String,
        val lastModified: Long
    )
}
