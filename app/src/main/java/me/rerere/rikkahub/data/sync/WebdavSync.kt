package me.rerere.rikkahub.data.sync

import android.content.Context
import me.rerere.rikkahub.data.extensions.ExtensionInstaller
import me.rerere.rikkahub.data.extensions.ExtensionPackageBackup
import me.rerere.rikkahub.data.extensions.ExtensionPackageExport
import android.database.sqlite.SQLiteDatabase
import android.util.Base64
import me.rerere.rikkahub.common.utils.LogUtil
import at.bitfire.dav4jvm.BasicDigestAuthHandler
import at.bitfire.dav4jvm.DavCollection
import at.bitfire.dav4jvm.Response as DavResponse
import at.bitfire.dav4jvm.exception.HttpException
import at.bitfire.dav4jvm.property.DisplayName
import at.bitfire.dav4jvm.property.GetContentLength
import at.bitfire.dav4jvm.property.GetLastModified
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import me.rerere.rikkahub.core.data.db.entity.DiaryImage
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.SecureStore
import me.rerere.rikkahub.data.datastore.SecretKeyManager
import me.rerere.rikkahub.data.datastore.WebDavConfig
import me.rerere.rikkahub.data.datastore.sanitize
import me.rerere.rikkahub.data.ai.tools.isLegacyUuidDirName
import me.rerere.rikkahub.data.ai.tools.migrateLegacyDirsToOwnHash
import me.rerere.rikkahub.data.ai.tools.nextUniqueFile
import me.rerere.rikkahub.core.data.repository.CallRecordRepository
import me.rerere.rikkahub.data.radio.RadioAudioGenerator
import me.rerere.rikkahub.data.radio.RadioRepository
import me.rerere.rikkahub.data.widget.IslandFigureStorage
import me.rerere.rikkahub.service.voice.CallRecorder
import me.rerere.rikkahub.core.data.model.Avatar
import me.rerere.rikkahub.core.data.repository.ConversationRepository
import me.rerere.rikkahub.core.data.repository.DiaryRepository
import me.rerere.rikkahub.utils.DiaryImageUtil
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

private const val TAG = "DataSync"

class WebdavSync(
    private val settingsStore: SettingsStore,
    private val json: Json,
    private val context: Context,
    private val secureStore: SecureStore,
    private val secretKeyManager: SecretKeyManager,
    private val conversationRepo: ConversationRepository,
    private val callRecordRepository: CallRecordRepository,
    private val radioRepository: RadioRepository,
    private val diaryRepository: DiaryRepository,
    private val extensionInstaller: ExtensionInstaller,
) {
    suspend fun testWebdav(webDavConfig: WebDavConfig) {
        val davCollection = webDavConfig.requireCollection()
        withContext(Dispatchers.IO) {
            try {
                davCollection.propfind(depth = 1) { response, relation ->
                    LogUtil.i(TAG, "testWebdav: $response | $relation")
                }
            } catch (e: HttpException) {
                LogUtil.e(TAG, "testWebdav HttpException: code=${e.code}, message=${e.message}", e)
                val msg = mapHttpCodeToMessage(e.code, operation = "Test", providerHint = webDavConfig.providerHint())
                throw Exception(msg)
            } catch (e: Exception) {
                LogUtil.e(TAG, "testWebdav unexpected error", e)
                throw e
            }
        }
    }

    /**
     * 在还原备份或数据库升级后调用，触发数据逻辑迁移。
     */
    suspend fun triggerDataMigration() {
        try {
            LogUtil.i(TAG, "开始执行数据迁移...")

            // 1. 迁移旧会话节点数据 (将 ConversationEntity.nodes JSON 拆分到表)
            conversationRepo.migrateAllOldConversations()

            // 2. 修复时间轴乱序 & 补齐缺失的 created_at (适配旧版导入或迁移后的数据)
            conversationRepo.recomputeNodeTimestamps()

            // 3. 提取主智能体 L3 记忆中的约定到 schedules 表 (适配 18->19 升级)
            // 修改：获取处理后（已清理 masterMemoryContent）的智能体列表并写回 DataStore
            val currentSettings = settingsStore.settingsFlow.first()
            val updatedAssistants = conversationRepo.extractSchedulesFromAssistants(currentSettings.assistants)

            if (updatedAssistants != currentSettings.assistants) {
                LogUtil.i(TAG, "迁移清理完成，正在保存更新后的智能体设置...")
                // 迁移计算基于快照（extractSchedulesFromAssistants 含 DB 副作用，不能放进 transform），
                // 落盘时按 id 合并进最新智能体列表，保留并发新增/删除的其他智能体
                val migratedById = updatedAssistants.associateBy { it.id }
                settingsStore.update { current ->
                    current.copy(assistants = current.assistants.map { a -> migratedById[a.id] ?: a })
                }
            }

            LogUtil.i(TAG, "数据迁移执行完毕")
        } catch (e: Exception) {
            LogUtil.e(TAG, "触发数据迁移失败", e)
        }
    }

    suspend fun backupToWebDav(webDavConfig: WebDavConfig): BackupStats = withContext(Dispatchers.IO) {
        val backup = prepareBackupFile(webDavConfig)
        val file = backup.file
        if (!file.exists() || file.length() == 0L) {
            LogUtil.e(TAG, "Backup file is empty or missing, skip upload.")
            file.delete()
            error("Empty backup")
        }

        try {
            val fileSizeKb = file.length() / 1024
            val collection = webDavConfig.requireCollection()
            collection.ensureCollectionExists(webDavConfig)
            val target = webDavConfig.requireCollection(file.name)
            val mediaType = "application/octet-stream".toMediaTypeOrNull()
            target.put(
                body = file.asRequestBody(mediaType),
            ) { response ->
                LogUtil.i(TAG, "backupToWebDav response code: ${response.code}")
                if (!response.isSuccessful) {
                    val errorBody = try { response.body?.string() } catch (e: Exception) { "could not read body" }
                    LogUtil.e(TAG, "WebDAV PUT Error Body: $errorBody")
                    val errorMsg = mapHttpCodeToMessage(
                        code = response.code,
                        operation = "Upload",
                        providerHint = webDavConfig.providerHint(),
                        extra = mapOf(
                            "文件大小" to "${fileSizeKb}KB",
                            "目标文件" to file.name
                        )
                    )
                    throw BackupHttpException(response.code, errorMsg)
                }
            }
            cleanupOldBackups(webDavConfig)
        } catch (e: Exception) {
            LogUtil.e(TAG, "Failed to upload backup to WebDAV: ${e.message}", e)
            throw e
        } finally {
            file.delete()
        }
        return@withContext backup.stats
    }

    private suspend fun cleanupOldBackups(webDavConfig: WebDavConfig) {
        try {
            val maxFiles = webDavConfig.maxBackupFiles
            if (maxFiles <= 0) return

            val files = listBackupFiles(webDavConfig).sortedByDescending { it.lastModified }

            if (files.size > maxFiles) {
                val toDelete = files.drop(maxFiles)
                LogUtil.i(TAG, "Cleaning up ${toDelete.size} old backups")
                toDelete.forEach { item ->
                    try {
                        deleteWebDavBackupFile(webDavConfig, item)
                    } catch (e: Exception) {
                        LogUtil.e(TAG, "Failed to delete: ${item.displayName}", e)
                    }
                }
            }
        } catch (e: Exception) {
            LogUtil.e(TAG, "Cleanup failed", e)
        }
    }

    suspend fun listBackupFiles(webDavConfig: WebDavConfig): List<WebDavBackupItem> =
        withContext(Dispatchers.IO) {
            val collection = webDavConfig.requireCollection()
            val files = mutableListOf<WebDavBackupItem>()
            val nameDateFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")

            try {
                collection.propfind(depth = 1) { response, relation ->
                    if (relation == DavResponse.HrefRelation.MEMBER) {
                        val displayName = response.properties.filterIsInstance<DisplayName>()
                            .firstOrNull()?.displayName ?: response.href.pathSegments.lastOrNull() ?: "Unknown"
                        val size = response.properties.filterIsInstance<GetContentLength>()
                            .firstOrNull()?.contentLength ?: 0L

                        val lm = response.properties.filterIsInstance<GetLastModified>()
                            .firstOrNull()?.lastModified
                        var lastModified: Instant = when (val obj = lm as Any?) {
                            is Instant -> obj
                            is java.util.Calendar -> obj.toInstant()
                            is java.util.Date -> obj.toInstant()
                            else -> Instant.EPOCH
                        }

                        if (lastModified == Instant.EPOCH) {
                            try {
                                val regex = Regex("""\d{8}_\d{6}""")
                                val match = regex.find(displayName)
                                match?.value?.let { dateStr ->
                                    val localDateTime = LocalDateTime.parse(dateStr, nameDateFormatter)
                                    lastModified = localDateTime.atZone(java.time.ZoneId.systemDefault()).toInstant()
                                }
                            } catch (e: Exception) {}
                        }
                        files.add(WebDavBackupItem(response.href.toString(), displayName, size, lastModified))
                    }
                }
            } catch (e: HttpException) {
                LogUtil.e(TAG, "List failed with HttpException: ${e.code}", e)
                val msg = mapHttpCodeToMessage(e.code, operation = "List", providerHint = webDavConfig.providerHint())
                throw Exception(msg)
            } catch (e: Exception) {
                LogUtil.e(TAG, "List failed", e)
                throw e
            }
            files
        }

    suspend fun restoreFromWebDav(webDavConfig: WebDavConfig, item: WebDavBackupItem): RestoreResult =
        withContext(Dispatchers.IO) {
            val httpClient = webDavConfig.requireClient()
            val collection = DavCollection(httpClient, item.href.toHttpUrl())
            val backupFile = File.createTempFile("webdav-", ".zip", context.cacheDir)

            try {
                LogUtil.i(TAG, "Downloading backup from WebDAV: ${item.displayName}")
                collection.get(accept = "", headers = null) { response ->
                    if (response.isSuccessful) {
                        response.body?.byteStream()?.use { input ->
                            FileOutputStream(backupFile).use { input.copyTo(it) }
                        }
                        LogUtil.i(TAG, "Download successful, size: ${backupFile.length()} bytes")
                    } else {
                        val errorBody = try { response.body?.string() } catch (e: Exception) { "could not read body" }
                        LogUtil.e(TAG, "WebDAV GET failed: code=${response.code}, message=${response.message}, body=$errorBody")
                        val msg = mapHttpCodeToMessage(response.code, operation = "Download", providerHint = webDavConfig.providerHint())
                        throw Exception(msg)
                    }
                }

                restoreFromBackupFile(backupFile, webDavConfig)
            } catch (e: Exception) {
                LogUtil.e(TAG, "Restore from WebDAV failed: ${e.message}", e)
                throw e
            } finally {
                if (backupFile.exists()) backupFile.delete()
            }
        }

    suspend fun deleteWebDavBackupFile(webDavConfig: WebDavConfig, item: WebDavBackupItem) =
        withContext(Dispatchers.IO) {
            val collection = DavCollection(webDavConfig.requireClient(), item.href.toHttpUrl())
            try {
                collection.delete { response ->
                    LogUtil.i(TAG, "Delete code: ${response.code}")
                    if (!response.isSuccessful) {
                        LogUtil.w(TAG, "WebDAV Delete failed: ${response.code} ${response.message}")
                        if (response.code == 403) {
                            throw Exception("Forbidden: Permission denied to delete file.")
                        }
                    }
                }
            } catch (e: Exception) {
                LogUtil.e(TAG, "Delete failed for ${item.displayName}", e)
                throw e
            }
        }

    suspend fun restoreFromLocalFile(file: File, webDavConfig: WebDavConfig): RestoreResult =
        withContext(Dispatchers.IO) {
            if (!file.exists()) throw Exception("File not found")
            LogUtil.i(TAG, "Restoring from local file: ${file.absolutePath}")
            restoreFromBackupFile(file, webDavConfig)
        }

    /**
     * 备份包产物：zip 文件 + 扫描日记图片打包统计。
     * 统计不完整（缺图/IO失败/路径异常）时备份照常产出，调用方按日期提示用户，不阻断备份。
     */
    data class PackageStats(val included: Int = 0, val skipped: Int = 0)
    data class BackupStats(val diary: DiaryImageBackup.BackupStats, val extensions: PackageStats)
    data class PreparedBackup(val file: File, val stats: BackupStats)

    suspend fun prepareBackupFile(webDavConfig: WebDavConfig): PreparedBackup = withContext(Dispatchers.IO) {
        val timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        val backupFile = File.createTempFile("Evolia_backup_${timestamp}_", ".zip", context.cacheDir)

        try {
            prepareArchive(backupFile, webDavConfig)
        } catch (failure: Throwable) {
            backupFile.delete()
            throw failure
        }
    }

    private suspend fun prepareArchive(backupFile: File, webDavConfig: WebDavConfig): PreparedBackup {
        LogUtil.i(TAG, "Creating backup file: ${backupFile.name}")

        // 扫描日记图片备份统计（FILES 项勾选时由 packDiaryImagesStrictly 填充；
        // 默认值 isComplete=true，未勾选 FILES 时不参与缺失提示）
        var diaryImageStats = DiaryImageBackup.BackupStats()

        var packages = PackageStats()
        ZipOutputStream(FileOutputStream(backupFile)).use { zipOut ->
            // Serialize the DB and the package inventory against install, uninstall and recovery.
            val settings = extensionInstaller.withBackupSnapshot { rows, busy ->
                // 【关键修复】：在备份前强制执行 CHECKPOINT，刷入所有 WAL 数据
                if (webDavConfig.items.contains(WebDavConfig.BackupItem.DATABASE)) {
                    val dbPath = context.getDatabasePath("rikka_hub").absolutePath
                    try {
                        SQLiteDatabase.openDatabase(dbPath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                            db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { it.moveToFirst() }
                            LogUtil.i(TAG, "Database checkpoint successful before backup")
                        }
                    } catch (e: Exception) {
                        LogUtil.w(TAG, "Failed to checkpoint database: ${e.message}")
                    }
                }

                val settings = secretKeyManager.populateSecretsForExport(settingsStore.settingsFlow.value)
                addVirtualFileToZip(zipOut, "settings.json", json.encodeToString(settings))
                LogUtil.i(TAG, "Added settings.json to backup")

                if (webDavConfig.items.contains(WebDavConfig.BackupItem.DATABASE)) {
                    val dbFile = context.getDatabasePath("rikka_hub")
                    writeRequiredFile(zipOut, dbFile, "rikka_hub")
                    listOf("-wal", "-shm").forEach { suffix ->
                        val extra = File(dbFile.parentFile, dbFile.name + suffix)
                        if (extra.exists()) {
                            writeRequiredFile(zipOut, extra, "rikka_hub" + suffix)
                            LogUtil.i(TAG, "Added ${"rikka_hub" + suffix} to backup")
                        }
                    }
                }

                if (webDavConfig.items.contains(WebDavConfig.BackupItem.FILES)) {
                    packages = ExtensionPackageBackup.write(
                        context, zipOut, rows, busy, ExtensionPackageExport.sensitiveValues(settings)
                    )
                }
                settings
            }

            if (webDavConfig.items.contains(WebDavConfig.BackupItem.FILES)) {
                // 收集正在使用的头像文件名
                val usedAvatarFiles = mutableSetOf<String>()
                fun collectAvatar(avatar: Avatar) {
                    if (avatar is Avatar.Image) {
                        val filename = avatar.url.substringAfterLast('/')
                        if (filename.isNotBlank()) {
                            usedAvatarFiles.add(filename)
                        }
                    }
                }
                collectAvatar(settings.displaySetting.userAvatar)
                settings.assistants.forEach { collectAvatar(it.avatar) }
                LogUtil.i(TAG, "Collected ${usedAvatarFiles.size} in-use avatar files")

                // 备份文件目录（FILES 项，全部递归打包）：
                // - upload：聊天附件 + 聊天背景图（BackgroundPicker 经 createChatFilesByContents 落盘到 upload/）
                // - python_sandbox：Agent 沙盒工作文件（eval_python，按助手子目录组织，旧备份为会话子目录，必须递归）
                // - images：Agent 生图产物（GenMedia 媒体库与消息 Markdown 引用 images/<uuid>）
                // - widget：浮岛小组件的用户上传形象透明 PNG（2026-12；只备份本类生成的 PNG，跳过 .tmp 残留）
                // - extensions/workspaces：拓展开发草稿（2026-11-20；元数据全在文件内，
                //   恢复即完整可用，无需 DB 对账；已安装代码由 ExtensionPackageBackup 单独归档，恢复时不直接写入安装目录）
                // zip 条目 = <folder>/<相对路径>；恢复侧通用分支按 FILES 项还原任意目录
                // 注意：diary_images（扫描日记图片）不在此列，走下方专项打包（统计 + 按日期提示缺失，不阻断）
                backupFolders.forEach { folderName ->
                    val folder = File(context.filesDir, folderName)
                    if (folder.exists() && folder.isDirectory) {
                        val files = folder.walkTopDown().filter { it.isFile }.toList()
                        LogUtil.i(TAG, "Found ${files.size} files in $folderName folder")
                        files.forEach { file ->
                            val relativePath = file.toRelativeString(folder)
                            val shouldBackup = when {
                                folderName == "avatars" -> file.name in usedAvatarFiles
                                // 浮岛形象：只备份合法 PNG，跳过写了一半的 .tmp 与异常文件
                                folderName == "widget" -> IslandFigureStorage.isBackupableFigure(file.name)
                                else -> true
                            }
                            if (shouldBackup) {
                                addFileToZip(zipOut, file, "$folderName/$relativePath")
                                LogUtil.d(TAG, "Added file to backup: $folderName/$relativePath")
                            } else {
                                LogUtil.d(TAG, "Skipped historical avatar: $folderName/${file.name}")
                            }
                        }
                    }
                }

                // ===== 扫描日记图片（diary_images）：专项打包，统计 + 按日期提示缺失（AGENTS.md 12.7）=====
                // 不并入通用循环：通用打包吞异常，单张图片读取失败会静默生成不完整备份。
                // 直接复制 WebP 二进制，不重新解码/压缩/转格式；zip 条目 = diary_images/<diaryId>/<imageId>.webp
                // 缺失项仅跳过并记录（missingRefs 含日记日期），备份照常产出，提示由调用方给出。
                diaryImageStats = packDiaryImagesStrictly(zipOut)
                LogUtil.i(TAG, "Diary images backup stats: $diaryImageStats")
            }

            if (webDavConfig.items.contains(WebDavConfig.BackupItem.TTS_CACHE)) {
                val ttsCacheDir = File(context.cacheDir, "tts_cache")
                if (ttsCacheDir.exists() && ttsCacheDir.isDirectory) {
                    val files = ttsCacheDir.listFiles()?.filter { it.isFile }
                    LogUtil.i(TAG, "Found ${files?.size ?: 0} files in tts_cache folder")
                    files?.forEach { file ->
                        addFileToZip(zipOut, file, "tts_cache/${file.name}")
                    }
                }
            }

            // ===== 媒体资产：通话录音（含公共目录导出件，统一以 callId 命名入 zip）=====
            if (webDavConfig.items.contains(WebDavConfig.BackupItem.CALL_RECORDINGS)) {
                val records = callRecordRepository.getAllRecords()
                var count = 0
                records.forEach { record ->
                    val entryName = MediaBackup.callRecordingZipEntryName(record.id, record.audio)
                        ?: return@forEach
                    val sourceFile = CallRecorder.resolveAudioFile(context, record.audio!!)
                    if (sourceFile != null && sourceFile.exists() && sourceFile.isFile) {
                        addFileToZip(zipOut, sourceFile, entryName)
                        count++
                    } else {
                        LogUtil.w(TAG, "call recording file missing, skip: ${record.audio}")
                    }
                }
                LogUtil.i(TAG, "Added $count call recordings to backup")
            }

            // ===== 媒体资产：电台音频（zip 条目 = 资产相对路径）=====
            if (webDavConfig.items.contains(WebDavConfig.BackupItem.RADIO_AUDIO)) {
                val assets = radioRepository.getAllAssets()
                var count = 0
                assets.forEach { asset ->
                    val entryName = MediaBackup.radioAudioZipEntryName(asset)
                    val sourceFile = RadioAudioGenerator.resolveAudioFile(context, asset.filePath)
                    if (sourceFile.exists() && sourceFile.isFile) {
                        addFileToZip(zipOut, sourceFile, entryName)
                        count++
                    } else {
                        LogUtil.w(TAG, "radio audio file missing, skip: ${asset.filePath}")
                    }
                }
                LogUtil.i(TAG, "Added $count radio audio files to backup")
            }
        }

        return PreparedBackup(backupFile, BackupStats(diaryImageStats, packages))
    }

    /**
     * 扫描日记图片专项打包（FILES 项，容错模式）：
     * - 递归 filesDir/diary_images，zip 条目 = diary_images/<相对路径>（相对 filesDir 语义一致）；
     * - 直接复制 WebP 二进制，不重新解码/压缩/转格式，不改命名规则；
     * - 单张读取/写入异常计入 failedPaths，不吞异常（通用 addFileToZip 行为不变）；
     * - 对账 DB 引用：引用但磁盘缺失 → missingRefs（备份前已缺失，历史遗留，含日记日期供提示）；
     *   文件存在但不在 diary_images 布局下 → outsidePaths（无法按规则打包）；
     * - 缺失项仅跳过打包并记录统计，**不阻断备份**（提示由调用方给出）。
     */
    private suspend fun packDiaryImagesStrictly(zipOut: ZipOutputStream): DiaryImageBackup.BackupStats {
        val root = File(context.filesDir, DiaryImageBackup.ZIP_DIR)
        val diskFiles = if (root.exists() && root.isDirectory) {
            root.walkTopDown().filter { it.isFile }.toList()
        } else {
            emptyList()
        }

        var packedCount = 0
        var totalBytes = 0L
        val failedPaths = mutableListOf<String>()
        diskFiles.forEach { file ->
            val entryName = "${DiaryImageBackup.ZIP_DIR}/${file.toRelativeString(root)}"
            try {
                FileInputStream(file).use { fis ->
                    zipOut.putNextEntry(ZipEntry(entryName))
                    fis.copyTo(zipOut)
                    zipOut.closeEntry()
                }
                packedCount++
                totalBytes += file.length()
            } catch (e: Exception) {
                failedPaths.add(entryName)
                LogUtil.e(TAG, "Diary image pack failed: $entryName", e)
            }
        }

        // 对账 DB 引用：引用但磁盘缺失 → missingRefs（备份前已缺失，历史遗留，记录日期供提示）；
        // 文件存在但不在 diary_images 布局下 → outsidePaths（无法按规则打包）
        val missingRefs = mutableListOf<DiaryImageBackup.MissingImageRef>()
        val outsidePaths = mutableListOf<String>()
        var dbImageCount = 0
        diaryRepository.getAllDiaries().first().forEach { diary ->
            diary.images.forEach { image ->
                dbImageCount++
                val exists = image.imagePath.isNotBlank() && File(image.imagePath).exists()
                when (DiaryImageBackup.classifyRef(image.imagePath, context.filesDir.absolutePath, exists)) {
                    is DiaryImageBackup.RefFileStatus.Packable -> {}
                    DiaryImageBackup.RefFileStatus.Missing -> {
                        missingRefs.add(
                            DiaryImageBackup.MissingImageRef(
                                diaryId = diary.id,
                                diaryDate = diary.date,
                                imagePath = image.imagePath,
                            )
                        )
                        LogUtil.w(TAG, "diary image referenced but missing on disk: diary=${diary.id}, date=${diary.date}, image=${image.id}, path=${image.imagePath}")
                    }
                    DiaryImageBackup.RefFileStatus.OutsideDiaryDir -> {
                        outsidePaths.add(image.imagePath)
                        LogUtil.w(TAG, "diary image outside diary_images layout: diary=${diary.id}, date=${diary.date}, image=${image.id}, path=${image.imagePath}")
                    }
                }
            }
        }

        LogUtil.i(
            TAG,
            "Diary images: dbRefs=$dbImageCount, diskFiles=${diskFiles.size}, packed=$packedCount, " +
                "failed=${failedPaths.size}, missing=${missingRefs.size}, outside=${outsidePaths.size}, bytes=$totalBytes"
        )
        return DiaryImageBackup.BackupStats(
            dbImageCount = dbImageCount,
            diskFileCount = diskFiles.size,
            packedCount = packedCount,
            failedCount = failedPaths.size,
            totalBytes = totalBytes,
            missingRefs = missingRefs,
            failedPaths = failedPaths,
            outsidePaths = outsidePaths,
        )
    }

    private suspend fun restoreFromBackupFile(backupFile: File, webDavConfig: WebDavConfig): RestoreResult =
        withContext(Dispatchers.IO) {
            LogUtil.i(TAG, "Starting restore from backup file. Size: ${backupFile.length()} bytes")
            var unsupportedBytes: Long = 0
            var settingsCleanup = BackupCleanupResult()
            val tempDir = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "restore-").toFile()
            val packages = ExtensionPackageBackup.Incoming(tempDir)
            val restoreFiles = WebDavConfig.BackupItem.FILES in webDavConfig.items
            var packageStats = PackageStats()
            var sanitization = DatabaseSanitizer.SanitizationResult()
            val restoredCallAudio = mutableSetOf<String>()
            // 恢复侧统计：zip 中实际还原的扫描日记图片文件数（历史备份无该目录时为 0，属正常兼容）
            var restoredDiaryImageCount = 0

            try {
                var restoredSettings: Settings? = null

                // Stage all selected files first. In particular a conflicting installation must
                // stop the restore before settings, the existing workspaces or Room are replaced.
                val folders = restoreFolders(context, webDavConfig)
                val staged = File(tempDir, "files")
                ZipFile(backupFile).use { archive ->
                    val names = mutableSetOf<String>()
                    for (entry in archive.entries().asSequence()) {
                        val path = entry.name
                        if (entry.isDirectory) continue
                        if (!safeBackupPath(path)) {
                            unsupportedBytes += entry.size.coerceAtLeast(0L)
                            continue
                        }
                        if (path.startsWith(ExtensionPackageBackup.PREFIX)) {
                            if (restoreFiles) archive.getInputStream(entry).use { packages.read(path, it) }
                            continue
                        }
                        check(names.add(path))
                        when {
                            path == "settings.json" -> {
                                val content = archive.getInputStream(entry).bufferedReader().use { it.readText() }
                                val (cleaned, result) = json.decodeFromString<Settings>(content).sanitize()
                                settingsCleanup = result
                                restoredSettings = cleaned
                            }
                            path in databaseEntries -> {
                                if (WebDavConfig.BackupItem.DATABASE in webDavConfig.items) {
                                    archive.getInputStream(entry).use { input ->
                                        File(tempDir, path).outputStream().use { input.copyTo(it) }
                                    }
                                }
                            }
                            isRestorableFile(path) || mediaFolders.keys.any { path.startsWith("$it/") } -> {
                                if (folders.keys.none { path.startsWith("$it/") }) continue
                                val target = File(staged, path)
                                check(target.canonicalFile == File(staged.canonicalFile, path))
                                target.parentFile?.mkdirs()
                                archive.getInputStream(entry).use { input ->
                                    target.outputStream().use { input.copyTo(it) }
                                }
                                if (path.startsWith(DiaryImageBackup.ZIP_DIR + "/")) restoredDiaryImageCount++
                                if (path.startsWith("call_recordings/")) restoredCallAudio.add(path)
                            }
                            else -> unsupportedBytes += entry.size.coerceAtLeast(0L)
                        }
                    }
                }

                val tempDb = File(tempDir, "rikka_hub").takeIf { it.isFile } ?: File(tempDir, "rikka_hub.db")
                if (tempDb.isFile && tempDb.name == "rikka_hub.db") {
                    for (suffix in listOf("-wal", "-shm")) {
                        val source = File(tempDir, "rikka_hub$suffix")
                        if (source.exists()) check(source.renameTo(File(tempDir, tempDb.name + suffix)))
                    }
                }
                extensionInstaller.withBackupSnapshot { local, busy ->
                    val cleanDb = if (tempDb.isFile) {
                        val (clean, report) = DatabaseSanitizer.sanitize(context, tempDb, restoredSettings)
                        sanitization = report
                        clean
                    } else null
                    try {
                        suspend fun applySnapshot() {
                            val targets = folders.toMutableMap()
                            if (cleanDb != null) {
                                // Keep the previous database and its sidecars together for rollback.
                                val main = context.getDatabasePath("rikka_hub")
                                val database = File(staged, main.name)
                                staged.mkdirs()
                                check(cleanDb.renameTo(database))
                                for (suffix in listOf("-wal", "-shm", "")) {
                                    targets[main.name + suffix] = File(main.path + suffix)
                                }
                            }
                            replaceRestoreFiles(tempDir, staged, targets) {
                                (sanitization.modifiedSettings ?: restoredSettings)?.let { settingsStore.update(it) }
                            }
                        }
                        if (cleanDb != null || restoreFiles) {
                            val rows = cleanDb?.let(ExtensionPackageBackup::identities)
                                ?: local.filterNot { it.isBuiltin }.map { ExtensionPackageBackup.Identity(it) }
                            if (cleanDb != null) packages.verifyLocal(context, rows, local, busy)
                            packageStats = packages.stage(context, rows, ::applySnapshot)
                        } else applySnapshot()
                    } finally {
                        if (cleanDb != null) context.deleteDatabase(cleanDb.name)
                    }
                }

                triggerDataMigration()
                // 媒体资产对账：改写绝对路径 / 清理缺失文件引用（AGENTS.md 12.7）
                repairRestoredMedia(restoredCallAudio)
                // 扫描日记图片对账：文件恢复（zip 解压）已完成，此处修复 DB 图片路径 / 校验引用（AGENTS.md 12.7）
                // 内部用独立裸 SQLite 连接读最终 DB（Room 旧连接页缓存指向恢复前状态），异常自捕获不影响恢复主流程
                repairDiaryImagePaths(restoredDiaryImageCount)

                // 【恢复后迁移】旧备份解压后目录可能是完整 UUID（versionCode<43 的布局），
                // 此时应用已是新版但 checkVersionAndMigrate 不会再触发：
                // 1) 沙箱旧 UUID 目录各自归位到 take(4) 短哈希；
                // 2) images/<UUID>/ 旧生图平铺到 images/ 根（与升级迁移同一逻辑）。
                runCatching {
                    val sandboxDir = File(context.filesDir, "python_sandbox")
                    val sandboxMigrated = migrateLegacyDirsToOwnHash(sandboxDir)
                    val pythonSandbox = me.rerere.rikkahub.data.ai.tools.PythonSandbox(context)
                    val imagesMapping = pythonSandbox.flattenLegacyImagesToRoot()
                    if (sandboxMigrated > 0 || imagesMapping.isNotEmpty()) {
                        LogUtil.i(TAG, "Restore migration: sandbox=$sandboxMigrated imagesFlattened=${imagesMapping.size}")
                    }
                }.onFailure { LogUtil.w(TAG, "Restore migration failed: ${it.message}") }

                RestoreResult(sanitization, settingsCleanup.copy(unsupportedZipEntriesBytes = unsupportedBytes), packageStats)
            } catch (e: Exception) {
                LogUtil.e(TAG, "Error during restore process", e)
                throw e
            } finally {
                tempDir.deleteRecursively()
            }
        }

    /**
     * 恢复后的媒体资产对账（AGENTS.md 12.7）：
     * - 通话录音：原路径可用 → 保留；不可用但 zip 恢复了私有副本 → DB 改写为相对路径
     *   （公共导出件回私有目录，forever 语义不变）；两者皆无 → audio=null（按无音频降级）。
     *   forever / audioExpiresAt 原值保留，不重置。
     * - 电台音频：文件存在 → 保留；缺失 → 删除对应资产记录（节目保持 PUBLISHED，按无音频降级）。
     */
    private suspend fun repairRestoredMedia(restoredCallAudio: Set<String>) {
        runCatching {
            val records = callRecordRepository.getAllRecords()
            records.forEach { record ->
                val repair = MediaBackup.decideCallAudioRepair(
                    storedAudio = record.audio,
                    storedFileExists = record.audio != null &&
                        CallRecorder.resolveAudioFile(context, record.audio)?.exists() == true,
                    restoredRelativePath = restoredCallAudio.firstOrNull {
                        it.startsWith("call_recordings/${record.id}.")
                    }
                )
                when (repair) {
                    is MediaBackup.CallAudioRepair.Keep -> {}
                    is MediaBackup.CallAudioRepair.RewriteToRelative -> {
                        runCatching {
                            // audio_expires_at 传原值，禁止重置七天过期时间
                            callRecordRepository.updateAudio(record.id, repair.relativePath, record.audioExpiresAt)
                        }.onFailure { LogUtil.w(TAG, "rewrite call audio path failed: ${record.id}") }
                    }

                    is MediaBackup.CallAudioRepair.ClearAudio -> {
                        runCatching {
                            // audio=null 但保留 forever / audioExpiresAt 原值
                            callRecordRepository.updateAudio(record.id, null, record.audioExpiresAt)
                        }.onFailure { LogUtil.w(TAG, "clear call audio failed: ${record.id}") }
                    }
                }
            }
        }.onFailure { LogUtil.e(TAG, "call audio repair failed", it) }

        // 电台资产对账：必须用独立裸 SQLite 连接读最终 DB，禁止走 Room——
        // 与 repairDiaryImagePaths 同一坑：cleanDb.copyTo(finalDb) 覆盖 DB 文件期间，
        // Room 旧连接页缓存仍指向恢复前状态，走 Room 读会读到旧资产、写也不落盘。
        // DB 的 file_path 可能是相对路径（同机）或历史遗留绝对路径（跨设备）；导出条目名已规范化为
        // radio_audio/<basename>、恢复侧把文件统一写回 filesDir/radio_audio/。因此这里以「磁盘同名文件」
        // 为判据：原路径失效但磁盘同名文件已就位 → 改写 DB 为规范化相对路径；两者皆无 → 删除资产。
        runCatching {
            val dbFile = context.getDatabasePath("rikka_hub")
            if (!dbFile.exists()) return@runCatching
            val audioDir = RadioAudioGenerator.audioDir(context)
            val onDiskNames = (audioDir.listFiles()?.filter { it.isFile }?.map { it.name }?.toSet())
                ?: emptySet()
            var scanned = 0
            var rewritten = 0
            var dropped = 0
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.rawQuery("SELECT id, file_path FROM radio_audio_assets", null).use { cursor ->
                    val rows = mutableListOf<Pair<String, String>>()
                    while (cursor.moveToNext()) {
                        scanned++
                        rows += cursor.getString(0) to (cursor.getString(1) ?: "")
                    }
                    rows.forEach { (id, filePath) ->
                        val storedExists = filePath.isNotBlank() &&
                            RadioAudioGenerator.resolveAudioFile(context, filePath).exists()
                        // 磁盘同名文件（以 basename 匹配）→ 规范化相对路径
                        val baseName = filePath.substringAfterLast('/')
                        val restoredRelative = onDiskNames.firstOrNull { it == baseName }
                            ?.let { "radio_audio/$it" }
                        when (MediaBackup.decideRadioAssetRepair(filePath, storedExists, restoredRelative)) {
                            is MediaBackup.RadioAssetRepair.Keep -> {}
                            is MediaBackup.RadioAssetRepair.Drop -> {
                                runCatching {
                                    db.execSQL("DELETE FROM radio_audio_assets WHERE id = ?", arrayOf<Any>(id))
                                    dropped++
                                }.onFailure { LogUtil.w(TAG, "drop missing radio asset failed: $id") }
                            }
                            is MediaBackup.RadioAssetRepair.RewriteToRelative -> {
                                val newPath = restoredRelative ?: return@forEach
                                runCatching {
                                    db.execSQL(
                                        "UPDATE radio_audio_assets SET file_path = ? WHERE id = ?",
                                        arrayOf<Any>(newPath, id)
                                    )
                                    rewritten++
                                }.onFailure { LogUtil.w(TAG, "rewrite radio asset path failed: $id") }
                            }
                        }
                    }
                }
            }
            LogUtil.i(TAG, "Radio audio repair: scanned=$scanned, rewritten=$rewritten, droppedMissing=$dropped")
        }.onFailure { LogUtil.e(TAG, "radio audio repair failed", it) }
    }

    /**
     * 恢复后的扫描日记图片对账（AGENTS.md 12.7）：
     * - DB imagePath 失效（跨设备 filesDir 变化）但可按 diaryId/imageId 在恢复目录重建 → 修复 DB 路径；
     * - 文件确实不存在 → 保留图片元数据与 OCR 结果，仅记录警告（绝不删除日记/图片记录）；
     * - 历史备份无 diary_images 条目时同样安全（引用全部 Keep 或 Missing，仅日志，不影响恢复流程）。
     *
     * 实现注意：必须用**独立裸 SQLite 连接**读磁盘上的最终 DB，禁止走 Room——
     * `cleanDb.copyTo(finalDb)` 在 Room 连接存活期间覆盖了 DB 文件，Room 旧连接的页缓存
     * 仍指向恢复前状态（实测：d2d 自动恢复的旧数据被当作当前数据，修复全部失效）。
     * 应用随后强制重启，重启后 Room 重开文件即可读到修复结果。
     *
     * @param restoredCount zip 中实际还原的 diary_images 文件数（仅日志统计用）
     */
    private fun repairDiaryImagePaths(restoredCount: Int) {
        val dbFile = context.getDatabasePath("rikka_hub")
        if (!dbFile.exists()) return
        var dbRefs = 0
        var valid = 0
        var repaired = 0
        var missing = 0
        var parseFailures = 0
        try {
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                val ids = mutableListOf<String>()
                val imagesList = mutableListOf<List<DiaryImage>>()
                db.rawQuery("SELECT id, images FROM AgentDiaryEntity WHERE images IS NOT NULL", null).use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0)
                        val imagesJson = cursor.getString(1) ?: continue
                        val images = runCatching {
                            json.decodeFromString<List<DiaryImage>>(imagesJson)
                        }.getOrNull()
                        if (images == null) {
                            parseFailures++
                            LogUtil.w(TAG, "diary images JSON parse failed, skip repair: diary=$id")
                            continue
                        }
                        if (images.isEmpty()) continue
                        ids.add(id)
                        imagesList.add(images)
                    }
                }
                ids.forEachIndexed { index, diaryId ->
                    val images = imagesList[index]
                    var diaryModified = false
                    val newImages = images.map { image ->
                        dbRefs++
                        val storedExists = image.imagePath.isNotBlank() && File(image.imagePath).exists()
                        val expectedFile = DiaryImageUtil.getDiaryImageFile(context, diaryId, image.id)
                        when (val repair = DiaryImageBackup.decideRepair(
                            storedImagePath = image.imagePath,
                            storedFileExists = storedExists,
                            expectedAbsolutePath = expectedFile.absolutePath,
                            expectedFileExists = expectedFile.exists()
                        )) {
                            DiaryImageBackup.ImageRepair.Keep -> image.also { valid++ }
                            is DiaryImageBackup.ImageRepair.Rewrite -> {
                                repaired++
                                diaryModified = true
                                LogUtil.i(
                                    TAG,
                                    "diary image path repaired: diary=$diaryId, image=${image.id}, " +
                                        "${image.imagePath} -> ${repair.absolutePath}"
                                )
                                image.copy(imagePath = repair.absolutePath)
                            }
                            DiaryImageBackup.ImageRepair.Missing -> {
                                missing++
                                LogUtil.w(
                                    TAG,
                                    "diary image missing after restore (metadata & OCR kept): " +
                                        "diary=$diaryId, image=${image.id}, path=${image.imagePath}"
                                )
                                image
                            }
                        }
                    }
                    if (diaryModified) {
                        db.execSQL(
                            "UPDATE AgentDiaryEntity SET images = ? WHERE id = ?",
                            arrayOf(json.encodeToString(newImages), diaryId)
                        )
                    }
                }
            }
        } catch (e: Exception) {
            LogUtil.e(TAG, "diary image repair failed", e)
            return
        }
        LogUtil.i(
            TAG,
            "Diary image repair: restoredFromZip=$restoredCount, dbRefs=$dbRefs, valid=$valid, " +
                "repaired=$repaired, missing=$missing, parseFailures=$parseFailures"
        )
    }

    data class RestoreResult(
        val sanitization: DatabaseSanitizer.SanitizationResult,
        val settingsCleanup: BackupCleanupResult,
        val extensions: PackageStats = PackageStats(),
    )
}

private val databaseEntries = setOf(
    "rikka_hub", "rikka_hub.db", "rikka_hub-wal", "rikka_hub-shm", "rikka_hub.db-wal", "rikka_hub.db-shm",
)

private val backupFolders = listOf(
    "upload", "avatars", "lorebook_attachments", "app_locks", "python_sandbox", "images", "widget",
    "extensions/workspaces",
)
private val mediaFolders = mapOf(
    "tts_cache" to WebDavConfig.BackupItem.TTS_CACHE,
    "call_recordings" to WebDavConfig.BackupItem.CALL_RECORDINGS,
    "radio_audio" to WebDavConfig.BackupItem.RADIO_AUDIO,
)

private fun safeBackupPath(path: String) = '\\' !in path && '\u0000' !in path &&
    path.split('/').none { it.isEmpty() || it == "." || it == ".." }

/** Only workspaces can be restored directly. Installed code must pass through package review. */
internal fun isRestorableFile(name: String): Boolean = safeBackupPath(name) &&
    (backupFolders.any { name.startsWith("$it/") } || name.startsWith(DiaryImageBackup.ZIP_DIR + "/"))

private fun restoreFolders(context: Context, config: WebDavConfig) = buildMap {
    if (WebDavConfig.BackupItem.FILES in config.items) {
        (backupFolders + DiaryImageBackup.ZIP_DIR).forEach { put(it, File(context.filesDir, it)) }
    }
    mediaFolders.filterValues { it in config.items }.keys.forEach {
        put(it, File(if (it == "tts_cache") context.cacheDir else context.filesDir, it))
    }
}

/** All paths are app-private. Preserve the previous folders until every staged rename succeeds. */
internal suspend fun replaceRestoreFiles(
    temp: File, staged: File, folders: Map<String, File>, applySnapshot: suspend () -> Unit,
) {
    val switched = mutableListOf<Pair<File, File>>()
    try {
        for ((path, target) in folders) {
            val original = File(temp, "previous/$path")
            val next = File(staged, path)
            if (target.exists()) {
                original.parentFile?.mkdirs()
                check(target.renameTo(original))
            }
            switched.add(target to original)
            if (next.exists()) {
                target.parentFile?.mkdirs()
                check(next.renameTo(target))
            }
        }
        applySnapshot()
    } catch (failure: Throwable) {
        for ((target, original) in switched.asReversed()) {
            if (target.exists()) target.deleteRecursively()
            if (original.exists()) check(original.renameTo(target))
        }
        throw failure
    }
}

private fun writeRequiredFile(zipOut: ZipOutputStream, file: File, name: String) {
    FileInputStream(file).use { input ->
        zipOut.putNextEntry(ZipEntry(name))
        input.copyTo(zipOut)
        zipOut.closeEntry()
    }
}

private fun addFileToZip(zipOut: ZipOutputStream, file: File, name: String) {
    try {
        writeRequiredFile(zipOut, file, name)
    } catch (e: Exception) {
        LogUtil.e("DataSync", "Zip fail: $name", e)
    }
}

private fun addVirtualFileToZip(zipOut: ZipOutputStream, name: String, content: String) {
    zipOut.putNextEntry(ZipEntry(name))
    zipOut.write(content.toByteArray())
    zipOut.closeEntry()
}

private fun WebDavConfig.requireClient(): OkHttpClient {
    val auth = BasicDigestAuthHandler(null, username, password)
    return OkHttpClient.Builder()
        .followRedirects(false)
        .authenticator(auth)
        .addNetworkInterceptor(auth)
        // 预先发送 Basic 鉴权头。
        // 坚果云等服务商在部分路径上对无鉴权请求直接返回 403（而非标准 401+WWW-Authenticate），
        // 导致 dav4jvm 的 Authenticator 无法触发重试。预发头能显著减少这类伪 403。
        .apply {
            if (username.isNotBlank() || password.isNotBlank()) {
                addInterceptor(PreemptiveBasicAuthInterceptor(username, password))
            }
        }
        // 统一记录关键 WebDAV 响应码，方便用户排查 403/429/507 等问题
        .addInterceptor(WebdavLoggingInterceptor())
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(10, TimeUnit.MINUTES)
        .build()
}

private fun WebDavConfig.requireCollection(path: String? = null): DavCollection {
    val baseUrl = this.url.trimEnd('/')
    val urlStr = buildString {
        append(baseUrl)
        if (this@requireCollection.path.isNotBlank()) {
            append("/").append(this@requireCollection.path.trim('/'))
        }
        if (path != null) {
            append("/").append(path.trim('/'))
        } else {
            append("/") // Ensure directory ends with slash
        }
    }
    return DavCollection(this.requireClient(), urlStr.toHttpUrl())
}

private fun WebDavConfig.providerHint(): String = when {
    "jianguoyun" in url || "dav.jianguoyun" in url || "nutstore" in url -> "坚果云"
    "dav.box.com" in url -> "Box"
    "webdav.teracloud" in url -> "TeraCloud"
    "webdav.yandex" in url -> "Yandex"
    "pcloud" in url -> "pCloud"
    "nextcloud" in url || "owncloud" in url -> "Nextcloud/ownCloud"
    "aliyun" in url || "aliyundrive" in url -> "阿里云盘/阿里云"
    else -> ""
}

private suspend fun DavCollection.ensureCollectionExists(webDavConfig: WebDavConfig) = withContext(Dispatchers.IO) {
    try {
        propfind(depth = 0) { _, _ -> }
    } catch (e: HttpException) {
        if (e.code == 404) {
            LogUtil.i("DataSync", "Collection not found (404), attempting to create: $location")
            mkCol(null) { response ->
                if (!response.isSuccessful) {
                    val errorBody = try { response.body?.string() } catch (ex: Exception) { null }
                    LogUtil.e("DataSync", "mkCol failed: code=${response.code}, message=${response.message}, body=$errorBody")
                    val msg = mapHttpCodeToMessage(
                        code = response.code,
                        operation = "CreateFolder",
                        providerHint = webDavConfig.providerHint()
                    )
                    throw Exception(msg)
                }
            }
        } else if (e.code == 403) {
            LogUtil.e("DataSync", "WebDAV Access Forbidden (403) on PROPFIND: $location")
            throw Exception(
                mapHttpCodeToMessage(
                    code = 403,
                    operation = "PropFind",
                    providerHint = webDavConfig.providerHint()
                )
            )
        } else throw e
    }
}

/**
 * 将常见 HTTP 错误码翻译成更有针对性、携带运营商提示的文案。
 * 尤其针对坚果云的 403（密码是「应用专用密码」，非账号密码，且有月上传流量限制）。
 */
private fun mapHttpCodeToMessage(
    code: Int,
    operation: String,
    providerHint: String,
    extra: Map<String, String> = emptyMap()
): String {
    val provider = if (providerHint.isNotBlank()) " [$providerHint]" else ""
    val extraInfo = if (extra.isEmpty()) "" else extra.entries.joinToString("，", prefix = "（", postfix = "）") { (k, v) -> "$k: $v" }
    return buildString {
        append("WebDAV $operation 失败 (HTTP $code)$provider$extraInfo: ")
        append(
            when (code) {
                400 -> "请求格式错误，请检查 URL 是否包含非法字符。"
                401 -> "账号或密码不正确。" +
                    if ("坚果云" in provider)
                        " 坚果云 WebDAV 需使用「设置-安全选项-第三方应用管理」里生成的【应用专用密码】，而不是登录密码。"
                    else " 如果是新创建的授权，请确认密码已保存。"
                403 -> "服务端拒绝访问 (Forbidden)，常见原因：① 登录账号/密码格式错（尤其是坚果云，请使用「应用专用密码」而非账号密码）；② WebDAV 根目录没有写权限；③ 坚果云免费版每月上传流量已用尽（免费用户约 1GB/月）；④ 路径拼写导致落到了无权访问的目录。"
                404 -> "目标路径不存在。请确认 URL 与 path 正确，并已在服务商后台手动创建过根目录（部分服务商禁止自动创建根目录）。"
                413 -> "备份文件过大，超出服务商限制。可暂时关闭 FILES/TTS_CACHE 备份项，或改用更大配额的 WebDAV 服务。"
                422, 423 -> "目标资源被锁定或格式不被接受，请换一个备份文件名重试。"
                429 -> "请求过于频繁，触发服务商限流。请稍后再试（坚果云短时间大量请求后常见）。"
                500, 502, 503, 504 -> "服务端异常（$code），一般是临时故障，等待稍后重试即可。"
                507 -> "磁盘配额不足（Insufficient Storage），请清理远端空间或升级套餐。"
                else -> "未分类错误 code=${code}，请查看日志或联系服务商。"
            }
        )
    }
}

/**
 * 预处理 Basic 鉴权，避免先 401 再重试的往返。
 * 对坚果云这种 "没带 Authorization 就直接 403" 的服务尤其关键。
 */
private class PreemptiveBasicAuthInterceptor(
    private val username: String,
    private val password: String
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.header("Authorization") != null) {
            return chain.proceed(original)
        }
        val credentials = "$username:$password"
        val encoded = Base64.encodeToString(
            credentials.toByteArray(StandardCharsets.UTF_8),
            Base64.NO_WRAP
        )
        val requestWithAuth = original.newBuilder()
            .header("Authorization", "Basic $encoded")
            .build()
        return chain.proceed(requestWithAuth)
    }
}

/**
 * 轻量日志拦截器：所有 WebDAV 请求异常都会打印 method / code / url，
 * 方便用户在日志里直接看到到底是哪一步返回了 403。
 */
private class WebdavLoggingInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = try {
            chain.proceed(request)
        } catch (t: Throwable) {
            LogUtil.e(TAG, "WebDAV 请求失败: ${request.method} ${request.url} -> ${t.message}", t)
            throw t
        }
        if (!response.isSuccessful) {
            LogUtil.w(
                TAG,
                "WebDAV 返回非成功: method=${request.method} code=${response.code} url=${request.url}"
            )
        }
        return response
    }
}

/**
 * 备份相关 HTTP 异常。带 code 便于 BackupWorker 判断是否值得重试。
 */
class BackupHttpException(val code: Int, message: String) : Exception(message)

data class WebDavBackupItem(val href: String, val displayName: String, val size: Long, val lastModified: Instant)
