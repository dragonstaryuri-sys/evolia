package me.rerere.rikkahub.utils

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.navigation.NavHostController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.Screen
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.uuid.Uuid

private const val TAG = "ChatUtil"

/** 聊天图片压缩：长边上限（与 FileEncoder 归一化阈值保持一致） */
private const val CHAT_IMAGE_MAX_EDGE = 2048

/** 聊天图片压缩质量（WebP 有损） */
private const val CHAT_IMAGE_WEBP_QUALITY = 80

/** 可作为图片压缩的扩展名白名单（部分 content:// / file:// 无法提供 MIME 时兜底判定） */
private val CHAT_IMAGE_EXTENSIONS = setOf(
    "jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "gif"
)

fun navigateToChatPage(
    navController: NavHostController,
    chatId: Uuid = Uuid.random(),
    initText: String? = null,
    initFiles: List<Uri> = emptyList(),
    /** 新建会话时显式指定的归属助手（2026-11 取消全局当前助手，不再经全局指针传递身份） */
    assistantId: Uuid? = null,
) {
    Log.i(TAG, "navigateToChatPage: navigate to $chatId")
    navController.navigate(
        route = Screen.Chat(
            id = chatId.toString(),
            text = initText,
            files = initFiles.map { it.toString() },
            assistantId = assistantId?.toString(),
        ),
    ) {
        popUpTo<Screen.Home> {
            inclusive = false
        }
        launchSingleTop = true
    }
}

fun Context.copyMessageToClipboard(message: UIMessage) {
    this.writeClipboardText(message.toContentText())
}

@OptIn(ExperimentalEncodingApi::class)
suspend fun Context.saveMessageImage(image: String) = withContext(Dispatchers.IO) {
    when {
        image.startsWith("data:image") -> {
            val byteArray = Base64.decode(image.substringAfter("base64,").toByteArray())
            val bitmap = BitmapFactory.decodeByteArray(byteArray, 0, byteArray.size)
            exportImage(this@saveMessageImage.getActivity()!!, bitmap)
        }

        image.startsWith("file:") -> {
            val file = image.toUri().toFile()
            exportImageFile(this@saveMessageImage.getActivity()!!, file)
        }

        image.startsWith("content:") -> {
            // Handle content:// URIs (used by FileProvider for Python sandbox files)
            // Copy bytes directly to gallery to preserve original format
            val uri = image.toUri()
            contentResolver.openInputStream(uri)?.use { inputStream ->
                val fileName = "Evolia_${System.currentTimeMillis()}.png"
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    // Android 10+ use MediaStore API
                    val contentValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES)
                    }
                    val destUri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
                    if (destUri != null) {
                        contentResolver.openOutputStream(destUri)?.use { outputStream ->
                            inputStream.copyTo(outputStream)
                        } ?: throw IllegalStateException("Failed to open output stream for MediaStore")
                    } else {
                        throw IllegalStateException("Failed to create MediaStore entry")
                    }
                } else {
                    // Android 9 and below: write to Pictures directory
                    @Suppress("DEPRECATION")
                    val imagesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                    val destFile = java.io.File(imagesDir, fileName)
                    java.io.FileOutputStream(destFile).use { outputStream ->
                        inputStream.copyTo(outputStream)
                    }
                    // Notify media scanner
                    @Suppress("DEPRECATION")
                    val mediaScanIntent = android.content.Intent(android.content.Intent.ACTION_MEDIA_SCANNER_SCAN_FILE)
                    mediaScanIntent.data = android.net.Uri.fromFile(destFile)
                    sendBroadcast(mediaScanIntent)
                }
                Log.i(TAG, "saveMessageImage: Saved content:// image to gallery: $fileName")
            } ?: throw IllegalStateException("Failed to open input stream from content URI: $image")
        }

        image.startsWith("http") -> {
            kotlin.runCatching { // Use runCatching to handle potential network exceptions
                val url = java.net.URL(image)
                val connection = url.openConnection() as java.net.HttpURLConnection
                connection.connect()

                if (connection.responseCode == java.net.HttpURLConnection.HTTP_OK) {
                    val bitmap = BitmapFactory.decodeStream(connection.inputStream)
                    exportImage(this@saveMessageImage.getActivity()!!, bitmap)
                } else {
                    Log.e(
                        TAG,
                        "saveMessageImage: Failed to download image from $image, response code: ${connection.responseCode}"
                    )
                    null // Return null on failure
                }
            }.getOrNull() // Return null if any exception occurs during download
        }

        else -> error("Invalid image format")
    }
}

fun Context.createChatFilesByContents(uris: List<Uri>): List<Uri> {
    val newUris = mutableListOf<Uri>()
    val dir = this.filesDir.resolve("upload")
    if (!dir.exists()) {
        dir.mkdirs()
    }
    uris.forEach { uri ->
        // 图片统一转成带 .webp 扩展名的本地文件：裸 UUID 无扩展名的 file:// Uri
        // 在覆盖安装后冷启动时 Coil 无法推断 MIME，会显示成空白（2026-12 修复）。
        // 非图片（如背景图可能是任意来源）按原样复制，但同样尽量保留可识别扩展名。
        if (isImageUri(uri)) {
            val webpFile = dir.resolve("${Uuid.random()}.webp")
            if (writeImageAsWebp(uri, webpFile)) {
                newUris.add(webpFile.toUri())
                return@forEach
            }
            // 解码/压缩失败则回退为原样复制，避免背景图丢失
        }
        val fileName = Uuid.random()
        val file = dir.resolve("$fileName")
        if (!file.exists()) {
            file.createNewFile()
        }
        val newUri = file.toUri()
        runCatching {
            this.contentResolver.openInputStream(uri)?.use { inputStream ->
                file.outputStream().use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
            newUris.add(newUri)
        }.onFailure {
            it.printStackTrace()
            Log.e(TAG, "createChatFilesByContents: Failed to save image from $uri", it)
        }
    }
    return newUris
}

/**
 * 保存用户发送/分享的聊天附件：图片统一转为 WebP（长边缩小到 [CHAT_IMAGE_MAX_EDGE]）
 * 后落盘，不保留原图；非图片与无法解码的图片仍按原样复制，避免内容丢失。
 *
 * 命名规则（2026-12-05）：`user_img_<时间戳>_<N>.webp` / `user_file_<时间戳>_<N>.<扩展名>`，
 * 时间戳取本轮发送时刻，同批多图共享同一时间戳、序号 1..N。历史文件不改名，只管新的。
 */
fun Context.createChatAttachmentFiles(uris: List<Uri>): List<Uri> {
    val newUris = mutableListOf<Uri>()
    val dir = this.filesDir.resolve("upload")
    if (!dir.exists()) {
        dir.mkdirs()
    }
    val timestamp = System.currentTimeMillis()
    uris.forEachIndexed { index, uri ->
        val seq = index + 1
        val isImage = isImageUri(uri)
        if (isImage) {
            val webpFile = dir.resolve("user_img_${timestamp}_$seq.webp")
            if (writeImageAsWebp(uri, webpFile)) {
                newUris.add(webpFile.toUri())
                return@forEachIndexed
            }
        }
        // 非图片或图片解码失败：按原样复制，文件名按原始扩展名保留
        val ext = getFileExtensionFromUri(uri)
        val rawFile = if (ext != null) {
            dir.resolve("user_file_${timestamp}_$seq.$ext")
        } else {
            dir.resolve("user_file_${timestamp}_$seq")
        }
        val copied = runCatching {
            this.contentResolver.openInputStream(uri)?.use { inputStream ->
                rawFile.outputStream().use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
                true
            } ?: false
        }.onFailure {
            Log.e(TAG, "createChatAttachmentFiles: Failed to save attachment from $uri", it)
        }.getOrDefault(false)
        if (copied) {
            newUris.add(rawFile.toUri())
        } else {
            rawFile.delete()
        }
    }
    return newUris
}

/** 从 Uri 推断文件扩展名（小写、不含点），推断不到返回 null。 */
private fun Context.getFileExtensionFromUri(uri: Uri): String? {
    val displayName = when (uri.scheme) {
        "content" -> getFileNameFromUri(uri)
        else -> uri.lastPathSegment
    }
    val ext = displayName?.substringAfterLast('.', "")?.lowercase()
    return ext?.takeIf { it.isNotBlank() && it.length <= 8 }
}

/**
 * 判断 Uri 是否指向图片。优先使用 MIME，其次用文件名扩展名兜底
 * （file:// 相机/裁剪产物没有 contentResolver MIME）。
 */
private fun Context.isImageUri(uri: Uri): Boolean {
    val mime = getFileMimeType(uri)
    if (mime?.startsWith("image/", ignoreCase = true) == true) return true
    if (!mime.isNullOrBlank() && mime != "application/octet-stream") return false
    val displayName = when (uri.scheme) {
        "content" -> getFileNameFromUri(uri)
        else -> uri.lastPathSegment
    }
    val extension = displayName?.substringAfterLast('.', "")?.lowercase()
    return !extension.isNullOrEmpty() && extension in CHAT_IMAGE_EXTENSIONS
}

/**
 * 将图片解码、等比缩小并压缩为 WebP 写入 [target]。
 * 解码或写入失败返回 false（并清理残缺文件），由调用方回退为原样复制。
 */
private fun Context.writeImageAsWebp(uri: Uri, target: File): Boolean {
    val success = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        this.contentResolver.openInputStream(uri)?.use { inputStream ->
            BitmapFactory.decodeStream(inputStream, null, bounds)
        }
        val sourceWidth = bounds.outWidth
        val sourceHeight = bounds.outHeight
        if (sourceWidth <= 0 || sourceHeight <= 0) return@runCatching false

        val options = BitmapFactory.Options().apply {
            inSampleSize = imageSampleSize(sourceWidth, sourceHeight)
        }
        val decoded = this.contentResolver.openInputStream(uri)?.use { inputStream ->
            BitmapFactory.decodeStream(inputStream, null, options)
        } ?: return@runCatching false

        var outputBitmap = decoded
        try {
            val longerEdge = maxOf(decoded.width, decoded.height)
            if (longerEdge > CHAT_IMAGE_MAX_EDGE) {
                val scale = CHAT_IMAGE_MAX_EDGE.toFloat() / longerEdge
                val targetWidth = (decoded.width * scale).toInt().coerceAtLeast(1)
                val targetHeight = (decoded.height * scale).toInt().coerceAtLeast(1)
                outputBitmap = Bitmap.createScaledBitmap(decoded, targetWidth, targetHeight, true)
            }
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            target.outputStream().use { outputStream ->
                outputBitmap.compress(format, CHAT_IMAGE_WEBP_QUALITY, outputStream)
            }
        } finally {
            if (outputBitmap !== decoded) outputBitmap.recycle()
            decoded.recycle()
        }
        true
    }.onFailure {
        Log.e(TAG, "writeImageAsWebp: Failed to compress image from $uri", it)
    }.getOrDefault(false)
    if (!success) target.delete()
    return success
}

/**
 * 计算 BitmapFactory 降采样倍数，保证解码后的长边不低于压缩上限（再按需等比缩放），
 * 避免超大原图整张载入内存。
 */
private fun imageSampleSize(width: Int, height: Int): Int {
    var sample = 1
    val longestEdge = maxOf(width, height)
    while (longestEdge / (sample * 2) >= CHAT_IMAGE_MAX_EDGE) {
        sample *= 2
    }
    return sample
}

fun Context.createChatFilesByByteArrays(byteArrays: List<ByteArray>): List<Uri> {
    val newUris = mutableListOf<Uri>()
    val dir = this.filesDir.resolve("upload")
    if (!dir.exists()) {
        dir.mkdirs()
    }
    byteArrays.forEach { byteArray ->
        val fileName = Uuid.random()
        val file = dir.resolve("$fileName")
        if (!file.exists()) {
            file.createNewFile()
        }
        val newUri = file.toUri()
        file.outputStream().use { outputStream ->
            outputStream.write(byteArray)
        }
        newUris.add(newUri)
    }
    return newUris
}

fun Context.getFileNameFromUri(uri: Uri): String? {
    var fileName: String? = null
    val projection = arrayOf(
        OpenableColumns.DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME // 优先尝试 DocumentProvider 标准列
    )
    contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
        // 移动到第一行结果
        if (cursor.moveToFirst()) {
            // 尝试获取 DocumentsContract.Document.COLUMN_DISPLAY_NAME 的索引
            val documentDisplayNameIndex =
                cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            if (documentDisplayNameIndex != -1) {
                fileName = cursor.getString(documentDisplayNameIndex)
            } else {
                // 如果 DocumentProvider 标准列不存在，尝试 OpenableColumns.DISPLAY_NAME
                val openableDisplayNameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (openableDisplayNameIndex != -1) {
                    fileName = cursor.getString(openableDisplayNameIndex)
                }
            }
        }
    }
    // 如果查询失败或没有获取到名称，fileName 会保持 null
    return fileName
}

fun Context.getFileMimeType(uri: Uri): String? {
    return when (uri.scheme) {
        "content" -> contentResolver.getType(uri)
        else -> null
    }
}

@OptIn(ExperimentalEncodingApi::class)
suspend fun Context.convertBase64ImagePartToLocalFile(message: UIMessage): UIMessage =
    withContext(Dispatchers.IO) {
        message.copy(
            parts = message.parts.map { part ->
                when (part) {
                    is UIMessagePart.Image -> {
                        if (part.url.startsWith("data:image")) {
                            // base64 image
                            val sourceByteArray = Base64.decode(part.url.substringAfter("base64,").toByteArray())
                            val bitmap = BitmapFactory.decodeByteArray(sourceByteArray, 0, sourceByteArray.size)
                            val byteArray = bitmap.compress()
                            val urls = createChatFilesByByteArrays(listOf(byteArray))
                            Log.i(
                                TAG,
                                "convertBase64ImagePartToLocalFile: convert base64 img to ${urls.joinToString(", ")}"
                            )
                            part.copy(
                                url = urls.first().toString(),
                            )
                        } else {
                            part
                        }
                    }

                    else -> part
                }
            }
        )
    }

/**
 * 压缩 Bitmap 为 ByteArray，默认使用 WebP 格式以节省空间
 */
fun Bitmap.compress(quality: Int = 80): ByteArray = ByteArrayOutputStream().use {
    val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Bitmap.CompressFormat.WEBP_LOSSY
    } else {
        @Suppress("DEPRECATION")
        Bitmap.CompressFormat.WEBP
    }
    compress(format, quality, it)
    it.toByteArray()
}

suspend fun Context.deleteChatFiles(uris: List<Uri>) = withContext(Dispatchers.IO) {
    uris.filter { it.toString().startsWith("file:") }.forEach { uri ->
        val file = uri.toFile()
        if (file.exists()) {
            file.delete()
        }
    }
}

fun Context.deleteAllChatFiles() {
    val dir = this.filesDir.resolve("upload")
    if (dir.exists()) {
        dir.deleteRecursively()
    }
}

suspend fun Context.countChatFiles(): Pair<Int, Long> = withContext(Dispatchers.IO) {
    val dir = filesDir.resolve("upload")
    if (!dir.exists()) {
        return@withContext Pair(0, 0)
    }
    val files = dir.listFiles() ?: return@withContext Pair(0, 0)
    val count = files.size
    val size = files.sumOf { it.length() }
    Pair(count, size)
}

fun Context.getImagesDir(): File {
    val dir = this.filesDir.resolve("images")
    if (!dir.exists()) {
        dir.mkdirs()
    }
    return dir
}

fun Context.createImageFileFromBase64(base64Data: String, filePath: String): File {
    val data = if (base64Data.startsWith("data:image")) {
        base64Data.substringAfter("base64,")
    } else {
        base64Data
    }

    val byteArray = Base64.decode(data.toByteArray())
    val file = File(filePath)
    file.parentFile?.mkdirs()
    file.writeBytes(byteArray)
    return file
}

/**
 * 使用 WebP 压缩保存图片
 */
@OptIn(ExperimentalEncodingApi::class)
fun Context.createCompressedImageFromBase64(base64Data: String, filePath: String, quality: Int = 80): File {
    val data = if (base64Data.startsWith("data:image")) {
        base64Data.substringAfter("base64,")
    } else {
        base64Data
    }

    val byteArray = Base64.decode(data.toByteArray())
    val bitmap = BitmapFactory.decodeByteArray(byteArray, 0, byteArray.size)
        ?: return createImageFileFromBase64(base64Data, filePath) // 解码失败则回退到原始保存

    val file = File(filePath)
    file.parentFile?.mkdirs()

    file.outputStream().use { output ->
        val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
        bitmap.compress(format, quality, output)
    }
    bitmap.recycle()
    return file
}

fun Context.listImageFiles(): List<File> {
    val imagesDir = getImagesDir()
    return imagesDir.listFiles()
        ?.filter { it.isFile && it.extension.lowercase() in listOf("png", "jpg", "jpeg", "webp") }?.toList()
        ?: emptyList()
}
