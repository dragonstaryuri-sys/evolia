package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import me.rerere.rikkahub.data.ai.tools.python.PythonWorktree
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
     * @param relativePath 原始文件在沙箱内的相对路径
     */
    data class ImportResult(
        val relativePath: String,
    )

    init {
        if (!baseDir.exists()) {
            baseDir.mkdirs()
        }
    }

    /**
     * Get the sandbox working directory for a specific assistant.
     * Creates the directory if it doesn't exist.
     *
     * 目录名取助手 id 的前 4 位 hex（短哈希），避免完整 UUID 暴露在 agent 日志与工具返回中。
     * 每个助手按自己的 id 各进各的目录（历史遗留会话目录不迁移、不影响）。
     */
    fun getWorkDir(assistantId: Uuid): File {
        val dir = File(baseDir, shortHash(assistantId))
        worktree(dir).recover()
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    internal fun worktree(dir: File): PythonWorktree {
        require(dir.parentFile == baseDir && dir.name.matches(Regex("[a-f0-9]{4}")))
        return PythonWorktree(dir, File(context.noBackupFilesDir, "python-swaps/" + dir.name))
    }

    /**
     * 助手 id → 沙箱目录名（前 4 位 hex）。纯函数，便于单测。
     */
    fun shortHash(assistantId: Uuid): String = assistantId.toString().take(4).lowercase()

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
     * 不再自动转换格式；agent 需要处理 webp 时用 sandbox_command 的 `convert` 子命令转 png。
     */
    fun importFile(dirId: Uuid, sourceUri: Uri, filename: String): ImportResult {
        val dir = getWorkDir(dirId)
        val destFile = File(dir, filename)

        context.contentResolver.openInputStream(sourceUri)?.use { input ->
            destFile.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: throw java.io.FileNotFoundException("Could not open input stream for URI: $sourceUri (File not found or no permission)")

        return ImportResult(relativePath = filename)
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

    /**
     * 通用图片 → PNG 转换（供 sandbox_command 的 convert 子命令调用）。
     * 解码 [src] 为 Bitmap，编码为 PNG 写入 [dst]（先写 .tmp 再 rename）。
     *
     * @return 是否转换成功（false 表示解码/编码/写盘失败，dst 不留半成品）
     */
    fun convertImageToPng(src: File, dst: File): Boolean {
        var tmpFile: File? = null
        try {
            val bitmap = BitmapFactory.decodeFile(src.absolutePath) ?: return false
            try {
                tmpFile = File(dst.parentFile, "${dst.name}.tmp")
                val compressed = tmpFile.outputStream().use { output ->
                    val ok = bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                    output.flush()
                    ok
                }
                if (!compressed || !tmpFile.renameTo(dst)) {
                    tmpFile.delete()
                    return false
                }
                return true
            } finally {
                bitmap.recycle()
            }
        } catch (e: Throwable) {
            tmpFile?.delete()
            Log.w(TAG, "convertImageToPng: failed: ${src.name}", e)
            return false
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
     * 一次性历史目录归拢（版本升级时执行一次）。
     *
     * 背景：旧版沙箱目录名是完整 UUID（36 字符，含各助手与历史会话 id）。
     * 新版改为助手 id 前 4 位短哈希。本函数把所有旧 UUID 目录里的**文件和子目录平铺**
     * 移动到主智能体的短哈希目录（内容进目标目录，不再套 UUID 文件夹），随后删除空旧目录。
     *
     * 约束：
     * - 仅处理名字为完整 UUID 的旧目录（长度 36、含连字符），短哈希新目录原样保留；
     * - 目标同名文件追加序号，不覆盖；
     * - 单个旧目录失败只记日志、跳过，不阻断其他目录；
     * - 幂等：已无旧 UUID 目录时直接返回，可安全重复调用。
     *
     * @param mainAssistantId 主智能体 id（历史文件统一归拢到它的短哈希目录）
     * @return 实际迁移的旧目录数量
     */
    fun migrateLegacyDirsToMainAgent(mainAssistantId: Uuid): Int {
        if (!baseDir.exists()) return 0
        return migrateLegacyDirsToOwnHash(baseDir)
    }

    /**
     * 一次性生图目录平铺（版本升级 / WebDAV 恢复时执行）。
     *
     * 背景：旧版生图按完整 UUID 分目录存放（files/images/<assistantId-uuid>/xxx.webp）。
     * 新版生图统一平铺到 images/ 根（images/xxx.webp），不再分 UUID 子目录，也不进沙箱。
     * 本函数把 images/ 下所有旧 UUID 子目录里的文件平铺到 images/ 根，同名追加序号。
     *
     * @return 旧相对路径 → 新相对路径 的映射（形如 "images/<uuid>/a.png" → "images/a.png"），
     *         供调用方同步 GenMedia 数据库 path 字段；空表示无需迁移。
     */
    fun flattenLegacyImagesToRoot(): Map<String, String> {
        val imagesRoot = File(context.filesDir, "images")
        if (!imagesRoot.exists()) return emptyMap()
        val mapping = mutableMapOf<String, String>()
        imagesRoot.listFiles()?.forEach { oldDir ->
            if (!(oldDir.isDirectory && isLegacyUuidDirName(oldDir.name))) return@forEach
            try {
                oldDir.listFiles()?.forEach { child ->
                    if (!child.isFile) return@forEach
                    val dest = nextUniqueFile(imagesRoot, child.name)
                    val ok = if (!child.renameTo(dest)) {
                        child.copyRecursively(dest, overwrite = false)
                        child.deleteRecursively()
                        true
                    } else true
                    if (ok) {
                        val oldRel = "images/${oldDir.name}/${child.name}"
                        val newRel = "images/${dest.name}"
                        mapping[oldRel] = newRel
                    }
                }
                oldDir.deleteRecursively()
            } catch (e: Throwable) {
                Log.w("PythonSandbox", "flattenLegacyImagesToRoot: skip legacy dir ${oldDir.name}: ${e.message}")
            }
        }
        return mapping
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

/**
 * 判断目录名是否为旧版完整 UUID 目录（36 字符、4 个连字符）。纯函数，便于单测。
 * 短哈希(4 位)与其他命名目录都不命中。
 */
internal fun isLegacyUuidDirName(name: String): Boolean =
    name.length == 36 && name.count { it == '-' } == 4

/**
 * 目标目录下不覆盖的唯一文件名（重名追加 -1/-2…）。纯函数，便于单测。
 */
internal fun nextUniqueFile(targetDir: File, desiredName: String): File {
    var candidate = File(targetDir, desiredName)
    if (!candidate.exists()) return candidate
    val stem = desiredName.substringBeforeLast('.', "")
    val ext = desiredName.substringAfterLast('.', "")
    var i = 1
    while (candidate.exists()) {
        candidate = if (ext.isEmpty()) {
            File(targetDir, "$stem-$i")
        } else {
            File(targetDir, "$stem-$i.$ext")
        }
        i++
    }
    return candidate
}

/**
 * 迁移核心（纯文件树操作，便于 JVM 单测）：
 * 把 [baseDir] 下所有旧 UUID 目录里的**文件和子目录**移动到「各自归位」的短哈希目录。
 *
 * 规则：旧目录名 = 完整 UUID（36 字符），其新目标目录 = UUID 前 4 位短哈希
 * （与 [PythonSandbox.getWorkDir] 的命名规则一致）。同一助手的旧内容不再平铺到
 * 主智能体，而是各自进入自己的短哈希目录，语义更清晰。
 *
 * 同名追加序号不覆盖，移完删除空旧目录。单个旧目录失败跳过不阻断。幂等。
 *
 * @return 实际迁移的旧目录数量
 */
internal fun migrateLegacyDirsToOwnHash(baseDir: File): Int {
    if (!baseDir.exists()) return 0
    var migrated = 0
    baseDir.listFiles()?.forEach { oldDir ->
        if (!(oldDir.isDirectory && isLegacyUuidDirName(oldDir.name))) return@forEach
        val targetDir = File(baseDir, oldDir.name.take(4).lowercase())
        try {
            if (!targetDir.exists()) targetDir.mkdirs()
            oldDir.listFiles()?.forEach { child ->
                val dest = nextUniqueFile(targetDir, child.name)
                if (!child.renameTo(dest)) {
                    child.copyRecursively(dest, overwrite = false)
                    child.deleteRecursively()
                }
            }
            if (oldDir.deleteRecursively()) migrated++
        } catch (e: Throwable) {
            Log.w("PythonSandbox", "migrateLegacyDirsToOwnHash: skip legacy dir ${oldDir.name}: ${e.message}")
        }
    }
    return migrated
}
