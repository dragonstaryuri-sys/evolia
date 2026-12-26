package me.rerere.rikkahub.data.extensions

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.core.data.db.dao.RetainedData
import me.rerere.rikkahub.core.data.db.entity.ExtensionEntity
import me.rerere.rikkahub.core.data.db.entity.ExtensionInstallOperationEntity
import me.rerere.rikkahub.core.data.db.entity.ExtensionToolEntity
import me.rerere.rikkahub.core.data.db.entity.MiniAppVersionEntity
import me.rerere.rikkahub.data.db.AppDatabase
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlin.uuid.Uuid

/**
 * 扩展安装器（详设第八章）。
 *
 * 负责：staging 解压校验 → 安装操作记录 → 正式目录原子切换 → Room 事务提交
 * → 清理。任何一步失败不得留下半安装状态；App 异常退出后由
 * [recoverPendingOperations] 在启动时恢复一致状态。
 *
 * 目录布局（相对 filesDir）：
 * ```
 * extensions/installed/{app_id}/   正式安装目录
 * extensions/staging/{op}/         解压校验区
 * extensions/backups/{op}/         旧版本备份（更新时）
 * extensions/workspaces/{draft}/   本地创建草稿
 * ```
 */
class ExtensionInstaller(
    private val context: Context,
    private val db: AppDatabase,
    private val repository: me.rerere.rikkahub.core.data.repository.ExtensionRepository,
    private val clearSelections: suspend (String) -> Unit = {},
) {
    companion object {
        const val TAG = "ExtensionInstaller"
        const val ROOT_DIR = "extensions"
        const val INSTALLED_DIR = "installed"
        const val STAGING_DIR = "staging"
        const val BACKUPS_DIR = "backups"
        const val WORKSPACES_DIR = "workspaces"

        fun extensionsRoot(context: Context): File = File(context.filesDir, ROOT_DIR)
        fun installedDir(context: Context): File = File(extensionsRoot(context), INSTALLED_DIR)
        fun stagingRoot(context: Context): File = File(extensionsRoot(context), STAGING_DIR)
        fun backupsRoot(context: Context): File = File(extensionsRoot(context), BACKUPS_DIR)
        fun workspacesRoot(context: Context): File = File(extensionsRoot(context), WORKSPACES_DIR)

        fun installPathOf(appId: String): String = "$ROOT_DIR/$INSTALLED_DIR/$appId"
    }

    private val installMutex = Mutex()
    internal var checkpoint: (String) -> Unit = {}

    /** 安装失败异常，message 面向用户 */
    class InstallException(message: String, cause: Throwable? = null) : Exception(message, cause)

    // Backups may have no package or a package still awaiting review. Never replace a
    // damaged, unreadable or redirected directory just because its manifest cannot load.
    private fun missingDirectory(row: ExtensionEntity): Boolean {
        if (row.isBuiltin || !Regex(ExtensionConstants.APP_ID_REGEX).matches(row.appId) ||
            row.installPath != installPathOf(row.appId)) return false
        val dir = File(installedDir(context), row.appId)
        return try {
            dir.canonicalFile == File(context.filesDir.canonicalFile, row.installPath) &&
                Files.notExists(dir.toPath(), NOFOLLOW_LINKS)
        } catch (_: java.io.IOException) { false }
    }

    internal fun missingPackages(): Flow<List<ExtensionEntity>> =
        repository.observeSettledExtensions().map { rows ->
            rows.filter(::missingDirectory).sortedBy { it.appId }
        }.flowOn(Dispatchers.IO)

    /** Strictly decode the same contents the installer accepts, independently of any UI permission prompt. */
    internal suspend fun reviewZip(
        file: File, selected: InstalledExtension?, installed: List<InstalledExtension>,
        missing: ExtensionEntity? = null,
    ): ExtensionZipReview = withContext(Dispatchers.IO) {
        val scratch = File(context.cacheDir, "extension-review-" + Uuid.random())
        try {
            val content = ZipPackageReader().extractTo(file, scratch)
            val manifest = content.manifest
            val absent = repository.getExtension(manifest.appId)?.takeIf(::missingDirectory)
            if (missing != null || absent != null) {
                if (selected != null || absent == null || missing != null && missing != absent ||
                    !ExtensionRules.canReimport(absent, manifest) || db.miniAppDataDao().pending(manifest.appId)
                ) throw InstallException(context.getString(R.string.extension_reimport_invalid))
                return@withContext ExtensionZipReview(file, content, target = null, missing = absent)
            }
            val target = selected ?: installed.singleOrNull { it.appId == manifest.appId }
            if (target != null && (target.appId != manifest.appId || target.extensionType != manifest.extensionType)) {
                throw InstallException(context.getString(R.string.extension_zip_wrong_target))
            }
            ExtensionZipReview(file, content, target)
        } finally { scratch.deleteRecursively() }
    }

    /**
     * 安装或更新一个扩展包。
     *
     * @param sourceType LOCAL_CREATED / LOCAL_IMPORT / GITHUB / BUILTIN
     * @param grantNewPermissions 新增权限是否随安装直接授权（仅用于 UI 在
     *   安装/更新弹窗中获得用户明确同意的场景；默认 false = 新增权限待运行时申请）
     */
    internal suspend fun installFromZip(
        zipFile: File,
        sourceType: String,
        sourceUri: String? = null,
        grantNewPermissions: Boolean = false,
        approval: DataUpgradeApproval? = null,
        review: ExtensionZipReview,
    ): ExtensionEntity = installMutex.withLock {
        withContext(Dispatchers.IO) {
            approval?.migrated.use {
                installInternal(zipFile = zipFile, sourceDir = null, sourceType, sourceUri, grantNewPermissions,
                    approval, review = review.review)
            }
        }
    }

    /**
     * 从工作区目录安装（本地创建草稿 → 安装）。目录结构须满足包规范
     * （manifest.json + 资源）。
     */
    internal suspend fun installFromDirectory(
        sourceDir: File,
        sourceType: String = ExtensionSourceType.LOCAL_CREATED,
        grantNewPermissions: Boolean = false,
        approval: DataUpgradeApproval? = null,
        guard: InstallGuard? = null,
        review: ExtensionInstallReview? = null,
    ): ExtensionEntity = installMutex.withLock {
        withContext(Dispatchers.IO) {
            approval?.migrated.use {
                installInternal(zipFile = null, sourceDir = sourceDir, sourceType, null, grantNewPermissions, approval, guard, review)
            }
        }
    }

    private suspend fun installInternal(
        zipFile: File?,
        sourceDir: File?,
        sourceType: String,
        sourceUri: String?,
        grantNewPermissions: Boolean,
        approval: DataUpgradeApproval?,
        guard: InstallGuard? = null,
        review: ExtensionInstallReview? = null,
    ): ExtensionEntity {
        val now = System.currentTimeMillis()
        val operationId = Uuid.random().toString()
        val stagingDir = File(stagingRoot(context), operationId)

        // 1. staging 解压（ZIP 场景）或复制（目录场景）
        val content: ZipPackageReader.PackageContent
        try {
            stagingDir.mkdirs()
            content = if (zipFile != null) {
                ZipPackageReader().extractTo(zipFile, stagingDir)
            } else {
                // Workspaces also contain host metadata. Keep it out of runtime and exports.
                val source = checkNotNull(sourceDir)
                val files = packageTree(source, allowMetadata = true)
                for (path in files.keys) {
                    val target = File(stagingDir, path)
                    target.parentFile!!.mkdirs()
                    File(source, path).copyTo(target)
                }
                check(packageTree(stagingDir) == files)
                val manifest = ZipPackageReader().parseManifestFromDirectory(stagingDir)
                ZipPackageReader.PackageContent(
                    manifest = manifest,
                    manifestHash = ZipPackageReader.sha256(File(stagingDir, "manifest.json").readBytes()),
                    packageHash = "",
                    fileCount = 0,
                    totalUncompressedBytes = 0,
                )
            }
        } catch (e: Exception) {
            stagingDir.deleteRecursively()
            throw InstallException(e.message ?: "扩展包解析失败", e)
        }

        val manifest = content.manifest

        // 2. Manifest 校验（存在性基于 staging）
        val strictErrors = validationErrors(stagingDir, manifest)
        // A new package must always pass strict validation. The sole exception is an exact
        // retained original, bound to the old data fingerprint below under the write lease.
        val needsOriginal = strictErrors.isNotEmpty()
        if (needsOriginal && (guard != null || validationErrors(stagingDir, manifest, installed = true).isNotEmpty())) {
            stagingDir.deleteRecursively()
            throw InstallException("扩展包校验失败：\n" + strictErrors.joinToString("\n") { "· $it" })
        }

        val resolvedTools = ManifestValidator.resolveTools(manifest) { relative ->
            val f = File(stagingDir, relative)
            if (f.isFile) runCatching {
                me.rerere.rikkahub.common.JsonInstant.parseToJsonElement(f.readText()) as? kotlinx.serialization.json.JsonObject
            }.getOrNull() else null
        }
        val resolvedCollections = ManifestValidator.resolveCollections(manifest) { relative ->
            val f = File(stagingDir, relative)
            if (f.isFile) runCatching {
                me.rerere.rikkahub.common.JsonInstant.parseToJsonElement(f.readText()) as? kotlinx.serialization.json.JsonObject
            }.getOrNull() else null
        }

        val exclusive = ExtensionUse.write(manifest.appId)
        if (exclusive == null) {
            stagingDir.deleteRecursively()
            throw InstallException(context.getString(R.string.extension_in_use))
        }
        return exclusive.use {
            commitStaged(manifest, stagingDir, content, resolvedTools, resolvedCollections, sourceType,
                sourceUri, approval, grantNewPermissions, guard, operationId, now, review, needsOriginal)
        }
    }

    private suspend fun commitStaged(
        manifest: ExtensionManifest, stagingDir: File, content: ZipPackageReader.PackageContent,
        resolvedTools: List<ResolvedTool>, resolvedCollections: List<ResolvedCollection>,
        sourceType: String, sourceUri: String?, approval: DataUpgradeApproval?, grantNewPermissions: Boolean,
        guard: InstallGuard?, operationId: String, now: Long,
        review: ExtensionInstallReview?, needsOriginal: Boolean,
    ): ExtensionEntity {
        // 3. 身份/版本判定
        val existing = try {
            requireRecovered(manifest.appId)
            val current = repository.getExtension(manifest.appId)
            if (review != null && !review.matches(content, current)) {
                throw InstallException(context.getString(R.string.extension_zip_changed))
            }
            current
        } catch (failure: Exception) {
            // Only this attempt's private staging area, never the pending operation's files.
            stagingDir.deleteRecursively()
            throw failure
        }
        // Only an explicitly reviewed ZIP can fill a missing installation. Keep the old row
        // until commit but switch files like a new install: there is no old tree to back up.
        val reimport = review?.missing != null
        if (reimport && (existing == null || !missingDirectory(existing))) {
            stagingDir.deleteRecursively()
            throw InstallException(context.getString(R.string.extension_reimport_invalid))
        }
        val installed = existing.takeUnless { reimport }
        val decision = ExtensionRules.decideInstallAction(installed, manifest.extensionType, manifest.version)
        if (decision != ExtensionRules.InstallDecision.UPDATE &&
            decision != ExtensionRules.InstallDecision.FRESH_INSTALL
        ) stagingDir.deleteRecursively()
        val installedName = existing?.name ?: ""
        val installedType = existing?.extensionType ?: ""
        val installedVersion = existing?.version ?: ""
        when (decision) {
            ExtensionRules.InstallDecision.TYPE_CONFLICT ->
                throw InstallException(
                    "扩展身份冲突：已安装「$installedName」（$installedType）与待安装类型" +
                        "「${manifest.extensionType}」不一致，禁止覆盖"
                )

            ExtensionRules.InstallDecision.SAME_VERSION ->
                throw InstallException(
                    "已安装相同版本 ${manifest.version}，如需重新安装请先卸载"
                )

            ExtensionRules.InstallDecision.DOWNGRADE_BLOCKED ->
                throw InstallException(
                    "待安装版本 ${manifest.version} 低于当前版本 $installedVersion，默认禁止降级"
                )

            else -> Unit
        }
        val isUpdate = decision == ExtensionRules.InstallDecision.UPDATE

        // 4. 创建安装操作记录（FILES_STAGED）
        val oldVersion = existing?.version
        val filesDirRoot = context.filesDir
        val targetDir = File(installedDir(context), manifest.appId)
        val backupDir = File(backupsRoot(context), operationId)
        val data = db.miniAppDataDao()
        val targetDigest: String
        val oldDigest: String?
        val previous: ExtensionManifest?
        val plan: ExtensionDataPlan
        try {
            val incoming = packageTree(stagingDir)
            targetDigest = incoming.digest()
            if (guard != null) {
                guard.authorize()
                val expected = guard.index
                workspaceCheck(expected.appId == manifest.appId && expected.version == manifest.version &&
                    expected.type == manifest.extensionType && expected.fileDigest == targetDigest &&
                    expected.files == incoming, WorkspaceError.CONTENT_CHANGED)
                guard.checkBase()
            }
            if (targetDir.exists() != isUpdate || java.nio.file.Files.isSymbolicLink(targetDir.toPath())) {
                throw InstallException(context.getString(R.string.extension_recovery_required))
            }
            oldDigest = if (isUpdate) packageTree(targetDir, allowMetadata = true).digest() else null
            previous = installed?.let { ZipPackageReader().parseManifestFromDirectory(targetDir) }
            if (review != null && (review.target?.manifest != previous ||
                    review.addedUses != ExtensionRules.uses(manifest) - ExtensionRules.uses(previous))) {
                throw InstallException(context.getString(R.string.extension_zip_changed))
            }
            val old = installed?.let { ExtensionDataPlan.installed(targetDir, it) }
            val state = data.state(manifest.appId)
            val count = data.countAll(manifest.appId)
            val schemaVersion = manifest.storage?.schemaVersion ?: 1
            val identity = UpgradeIdentity(manifest.appId, manifest.name, manifest.version, existing?.version,
                existing?.installedAt, oldDigest, targetDigest, state, schemaVersion, count)
            val rewrite = ExtensionDataPlan.digest(resolvedCollections)
            // A data decision may resolve an incompatible upgrade, never a forbidden schema downgrade.
            // A retained data set still has a version even when its old package is no longer installed.
            val retainedVersion = state?.schemaVersion?.takeIf { count > 0 }
            if (old != null && ExtensionDataPlan.versionIssue(old, schemaVersion, rewrite) != null ||
                retainedVersion != null && schemaVersion < retainedVersion ||
                old == null && retainedVersion == schemaVersion && state?.schemaDigest?.let { it != rewrite } == true
            ) throw InstallException(context.getString(R.string.extension_data_migration_required))
            val retainedOriginal = existing == null && count > 0 && state != null &&
                ExtensionDataPlan.matchesRetained(state, schemaVersion, rewrite,
                    ExtensionDataPlan.manifestJson(stagingDir), incoming)
            // An ID is not proof of provenance. For a schema match the user must explicitly
            // trust the selected package with their data. Do not infer an unknown old schema
            // from the candidate. For legacy rows only the identical ZIP can fill a missing digest.
            val detachedZip = existing == null && review?.packageContent != null &&
                state != null && ExtensionDataPlan.matchesMissingZip(state, content)
            val reattach = count > 0 && state?.schemaVersion == schemaVersion && (detachedZip ||
                reimport && (state.schemaDigest == rewrite || state.schemaDigest == null &&
                    existing?.version == manifest.version && content.packageHash.isNotEmpty() &&
                    existing.packageHash == content.packageHash))
            val canRestore = retainedOriginal || reattach
            if (needsOriginal && (!retainedOriginal || approval != null && !approval.restoring)) {
                throw InstallException(context.getString(R.string.extension_original_required))
            }
            val direct = ExtensionDataPlan.plan(state, count > 0, old, manifest, resolvedCollections, operationId)
            plan = when {
                approval != null -> {
                    if (!approval.claim(identity) || direct != null || count < 1 ||
                        state == null || (approval.restoring && !canRestore) ||
                        (reattach && !approval.restoring && !(approval.clearing && approval.invalidRestore)) ||
                        (!approval.restoring && state.dataRevision == Long.MAX_VALUE)) {
                        throw InstallException(context.getString(R.string.extension_data_changed))
                    }
                    if (approval.restoring) {
                        if (reattach) verifyRestoredRows(identity, resolvedCollections, approval)
                        ExtensionDataPlan(state, state.copy(schemaDigest = rewrite, lastCommitId = operationId), "RESTORE")
                    }
                    else ExtensionDataPlan(state, state.copy(schemaVersion = schemaVersion, schemaDigest = rewrite,
                        dataRevision = state.dataRevision + 1, lastCommitId = operationId),
                        if (approval.clearing) "REINSTALL" else "MIGRATE")
                }
                direct != null -> direct
                count > 0 && state != null && schemaVersion > 0 &&
                    resolvedCollections.distinctBy { it.name }.size == resolvedCollections.size -> {
                    val from = when {
                        old != null && old.first == state.schemaVersion &&
                            (state.schemaDigest == null || state.schemaDigest == old.second) -> old.first
                        reimport && !reattach && state.schemaDigest != null -> state.schemaVersion
                        else -> null
                    }
                    val scripts = from?.let { RecordMigration.scripts(stagingDir, incoming, it, schemaVersion) }
                    throw DataUpgradeRequired(DataUpgradeReview(identity, scripts, resolvedCollections,
                        canRestore = canRestore, restoreOnly = needsOriginal || reattach, reimport = reimport || detachedZip,
                        cache = context.cacheDir,
                        requiresSession = guard != null, readback = if (scripts != null)
                            MigrationReadback.from(stagingDir, manifest, incoming) else null),
                        context.getString(R.string.extension_data_migration_required))
                }
                else -> throw InstallException(context.getString(R.string.extension_data_migration_required))
            }
        } catch (e: Exception) {
            stagingDir.deleteRecursively()
            throw e
        }
        checkpoint("prepared")
        repository.upsertInstallOperation(
            ExtensionInstallOperationEntity(
                operationId = operationId,
                appId = manifest.appId,
                operationType = when {
                    reimport -> "REIMPORT"
                    isUpdate -> "UPDATE"
                    else -> "INSTALL"
                },
                oldVersion = oldVersion,
                targetVersion = manifest.version,
                stagingPath = stagingDir.relativeTo(filesDirRoot).path,
                // Persist the intended backup path BEFORE the first rename.
                backupPath = if (isUpdate) backupDir.relativeTo(filesDirRoot).path else null,
                operationState = ExtensionInstallOperationState.FILES_STAGED,
                oldFileDigest = oldDigest,
                targetFileDigest = targetDigest,
                expectedDataRevision = plan.before?.dataRevision ?: 0L,
                dataMode = plan.mode,
                createdAt = now,
                updatedAt = now,
            )
        )

        checkpoint("journal")
        // 父目录兜底：首次安装时 extensions/installed、extensions/backups 尚不存在，
        // renameTo 的目标父目录缺失会让 rename(2) 静默返回 false（模拟器实测踩坑）
        targetDir.parentFile?.mkdirs()
        backupDir.parentFile?.mkdirs()

        // 5. 正式目录切换（原子 rename；更新时先备份旧目录）
        try {
            guard?.authorize()
            if (reimport && !missingDirectory(checkNotNull(existing))) {
                throw InstallException(context.getString(R.string.extension_reimport_invalid))
            }
            if (targetDir.exists()) {
                if (isUpdate) {
                    if (!targetDir.renameTo(backupDir)) {
                        throw InstallException("旧版本备份失败，已中止更新")
                    }
                    checkpoint("backup")
                } else {
                    throw InstallException(context.getString(R.string.extension_recovery_required))
                }
            }
            if (!stagingDir.renameTo(targetDir)) {
                throw InstallException("安装目录切换失败")
            }
            checkpoint("switch")
            check(packageTree(targetDir).digest() == targetDigest)
            if (oldDigest != null) check(packageTree(backupDir, allowMetadata = true).digest() == oldDigest)
            repository.updateInstallOperationState(
                operationId, ExtensionInstallOperationState.FILES_SWITCHED, System.currentTimeMillis()
            )
        } catch (e: Exception) {
            recoverAfterFailure(operationId, e)
            if (e is CancellationException) throw e
            throw if (e is InstallException) e else InstallException(e.message ?: "安装失败", e)
        }

        // 6. Room 事务提交（Registry + 工具配置 + 权限 + 版本记录）
        val newToolIds = resolvedTools.map { it.toolId }.toSet()
        val entity = ExtensionEntity(
            appId = manifest.appId,
            name = manifest.name,
            description = manifest.description,
            extensionType = manifest.extensionType,
            version = manifest.version,
            sourceType = sourceType,
            sourceUri = sourceUri,
            createdOrigin = if (approval?.clearing == true) sourceType else existing?.createdOrigin ?: sourceType,
            manifestVersion = manifest.manifestVersion,
            installPath = installPathOf(manifest.appId),
            packageHash = content.packageHash,
            isEnabled = existing?.isEnabled ?: true,
            isBuiltin = existing?.isBuiltin ?: (sourceType == ExtensionSourceType.BUILTIN),
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
            installedAt = now,
        )
        try {
            db.withTransaction {
                guard?.authorize()
                if (review != null && !review.matches(content, repository.getExtension(manifest.appId))) {
                    throw InstallException(context.getString(R.string.extension_zip_changed))
                }
                if (data.state(manifest.appId) != plan.before ||
                    data.hasData(manifest.appId) != (plan.mode != "EMPTY")) {
                    throw InstallException(context.getString(R.string.extension_data_changed))
                }
                approval?.checkLive()
                if (approval != null && !approval.restoring) {
                    val removed = data.clearRows(manifest.appId)
                    check(removed > 0 && removed.toLong() == approval.count)
                    if (approval.clearing) {
                        repository.deleteToolConfigsByAppId(manifest.appId)
                        repository.deletePermissionsByAppId(manifest.appId)
                        repository.deleteMiniAppVersionsByAppId(manifest.appId)
                        repository.deleteExtension(manifest.appId)
                    } else {
                        checkNotNull(approval.migrated).applyTo(data, manifest.appId, approval.count) {
                            approval.checkLive()
                            guard?.authorize()
                        }
                    }
                }
                if (reimport) repository.deleteToolConfigsByAppId(manifest.appId)
                repository.upsertExtension(entity)

                // 工具配置：保留既有 enable / custom_description，删除已下线 Tool
                val oldConfigs = repository.getToolConfigs(manifest.appId)
                val oldMap = oldConfigs.associateBy { it.toolId }
                resolvedTools.forEach { tool ->
                    val old = oldMap[tool.toolId]
                    repository.upsertToolConfig(
                        ExtensionToolEntity(
                            appId = manifest.appId,
                            toolId = tool.toolId,
                            enable = old?.enable ?: (approval?.clearing != true),
                            customDescription = old?.customDescription,
                            createdAt = old?.createdAt ?: now,
                            updatedAt = now,
                        )
                    )
                }
                repository.deleteToolConfigsNotIn(manifest.appId, newToolIds.toList())

                val mergedPermissions = ExtensionRules.mergeScopedPermissions(
                    previous.takeUnless { approval?.clearing == true }, manifest,
                    repository.getPermissions(manifest.appId), now, grantNewPermissions && approval?.clearing != true)
                // Replace the set within this transaction. Stale aggregate rows must not survive.
                repository.deletePermissionsByAppId(manifest.appId)
                if (mergedPermissions.isNotEmpty()) repository.upsertPermissions(mergedPermissions)

                // Mini App 数据 Schema 版本记录（扩展版本与数据版本独立管理）
                if (manifest.extensionType == ExtensionType.MINI_APP) {
                    repository.insertMiniAppVersion(
                        MiniAppVersionEntity(
                            appId = manifest.appId,
                            version = manifest.version,
                            schemaVersion = manifest.storage?.schemaVersion ?: 1,
                            installedAt = now,
                        )
                    )
                }
                guard?.authorize()
                approval?.checkLive()
                data.saveState(plan.next)
                checkpoint("transaction")
                // The version rows and commit marker must become durable together.
                repository.updateInstallOperationState(
                    operationId, ExtensionInstallOperationState.DATABASE_COMMITTED, System.currentTimeMillis()
                )
            }
        } catch (e: Exception) {
            recoverAfterFailure(operationId, e)
            if (e is CancellationException) throw e
            throw InstallException(context.getString(R.string.extension_commit_failed), e)
        }

        checkpoint("committed")
        // Until DataStore is updated, the journal keeps this installation out of the registry.
        if (!isUpdate || approval?.clearing == true) clearSelections(manifest.appId)
        // 7. 清理
        if (stagingDir.exists() && !stagingDir.deleteRecursively() ||
            backupDir.exists() && !backupDir.deleteRecursively()) {
            throw InstallException(context.getString(R.string.extension_recovery_required))
        }
        if (reimport) ExtensionPackageBackup.forget(context, manifest.appId)
        checkpoint("cleanup")
        // A single deletion avoids leaving a permanent COMPLETED row on process death.
        repository.deleteInstallOperation(operationId)

        Log.i(TAG, "扩展安装完成：${manifest.appId} v${manifest.version} (update=$isUpdate)")
        return entity
    }

    /** No code from the ZIP runs here. The install transaction rechecks the approved data revision. */
    private suspend fun verifyRestoredRows(
        identity: UpgradeIdentity, collections: List<ResolvedCollection>, approval: DataUpgradeApproval,
    ) {
        val appId = identity.appId
        val count = identity.count
        val declared = collections.associateBy { it.name }
        var cursor = Long.MIN_VALUE
        var verified = 0L
        try {
            while (verified < count) {
                approval.checkLive()
                val rows = db.miniAppDataDao().page(appId, cursor, 32)
                check(rows.isNotEmpty())
                for (row in rows) {
                    try {
                        val collection = declared.getValue(row.collection)
                        MiniAppStorageRules.validateData(collection, JsonInstant.parseToJsonElement(row.data).jsonObject)
                    } catch (invalid: Exception) {
                        // I/O and revocation must never become permission to delete.
                        if (invalid !is MiniAppStorage.StorageException && invalid !is IllegalArgumentException &&
                            invalid !is NoSuchElementException) throw invalid
                        approval.checkLive()
                        val dao = db.miniAppDataDao()
                        check(dao.state(appId) == identity.state && dao.countAll(appId) == count)
                        throw DataUpgradeRequired(
                            DataUpgradeReview(identity, null, collections, reimport = true, invalidRecord = verified + 1),
                            context.getString(R.string.extension_restore_invalid_row, verified + 1),
                        )
                    }
                    verified++
                }
                cursor = rows.last().id
            }
            check(verified == count)
        } catch (decision: DataUpgradeRequired) {
            throw decision
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            throw InstallException(context.getString(R.string.extension_data_migration_required), failure)
        }
    }

    /** Keep extension rows and code on the same side of a package switch during a local snapshot. */
    internal suspend fun <T> withBackupSnapshot(
        block: suspend (List<ExtensionEntity>, Set<String>) -> T,
    ): T = withContext(Dispatchers.IO) {
        installMutex.withLock {
            block(repository.getAllExtensions(), repository.getPendingInstallOperations().map { it.appId }.toSet())
        }
    }

    internal suspend fun exportInventory(installed: InstalledExtension): WorkspaceTree = withContext(Dispatchers.IO) {
        installMutex.withLock {
            val dir = File(installedDir(context), installed.appId)
            check(dir.canonicalFile == File(context.filesDir.canonicalFile, installPathOf(installed.appId)))
            packageTree(dir, allowMetadata = true).also { tree ->
                ExtensionPackageExport.checkAssets(dir, installed.manifest,
                    ExtensionPackageExport.publishable(tree, installed.manifest))
            }
        }
    }

    internal suspend fun export(
        installed: InstalledExtension, allowModification: Boolean, markers: Set<String>,
        expected: WorkspaceTree? = null,
        save: suspend (File) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val temp = File.createTempFile("extension-export-", ".evolia", context.cacheDir)
        try {
            installMutex.withLock {
                requireRecovered(installed.appId)
                val current = checkNotNull(repository.getExtension(installed.appId))
                check(current.version == installed.version && current.installedAt == installed.installedAt &&
                    current.packageHash == installed.packageHash && current.installPath == installPathOf(installed.appId))
                val dir = File(context.filesDir, current.installPath)
                check(dir.canonicalFile == File(context.filesDir.canonicalFile, current.installPath))
                if (expected != null) check(packageTree(dir, allowMetadata = true) == expected)
                ExtensionPackageExport.write(dir, temp, installed.manifest, allowModification, markers)
            }
            save(temp)
        } finally { temp.delete() }
    }

    internal suspend fun previewMigration(
        review: DataUpgradeReview, permitted: (() -> Boolean)? = null,
    ): DataUpgradeApproval =
        review.preview(db.miniAppDataDao(),
            me.rerere.rikkahub.data.extensions.runtime.IsolatedDraftEngine(context), permitted)

    /** Issued after the first user choice. Only the second UI confirmation may consume this instance. */
    internal class RemovalReview internal constructor(
        val entity: ExtensionEntity, val missing: Boolean,
        val count: Long, val revision: Long, val commit: String?,
    ) {
        val appId get() = entity.appId
        val name get() = entity.name
        val version get() = entity.version
        private val issued = android.os.SystemClock.elapsedRealtime()
        private val used = java.util.concurrent.atomic.AtomicBoolean()
        fun consume() = used.compareAndSet(false, true) &&
            android.os.SystemClock.elapsedRealtime() - issued in 0..300_000L
    }

    internal suspend fun reviewRemoval(
        appId: String, version: String, installedAt: Long, missing: ExtensionEntity? = null,
    ) =
        installMutex.withLock {
            withContext(Dispatchers.IO) {
                requireRecovered(appId)
                db.withTransaction {
                    val entity = repository.getExtension(appId)
                    if (entity == null || entity.version != version || entity.installedAt != installedAt ||
                        missing != null && (missing != entity || !missingDirectory(entity)))
                        throw InstallException(context.getString(R.string.extension_data_changed))
                    val data = db.miniAppDataDao()
                    val state = data.state(appId)
                    RemovalReview(entity, missing != null, data.countAll(appId),
                        state?.dataRevision ?: 0, state?.lastCommitId)
                }
            }
        }

    internal suspend fun uninstall(
        appId: String, removal: RemovalReview? = null, expected: InstalledExtension? = null,
        missing: ExtensionEntity? = null,
    ) = installMutex.withLock {
        withContext(Dispatchers.IO) {
            val exclusive = ExtensionUse.write(appId) ?: throw InstallException(context.getString(R.string.extension_in_use))
            exclusive.use {
                requireRecovered(appId)
                val dir = File(installedDir(context), appId)
                val before = repository.getExtension(appId)
                val absent = missing ?: removal?.entity?.takeIf { removal.missing }
                if (before == null || (absent != null && (absent != before || !missingDirectory(before) ||
                        expected != null || removal?.missing == false)) ||
                    (absent == null && missingDirectory(before)) ||
                    (expected != null && (expected.appId != appId ||
                        expected.installedAt != before.installedAt || expected.version != before.version ||
                        expected.packageHash != before.packageHash))) {
                    throw InstallException(context.getString(R.string.extension_data_changed))
                }
                val dao = db.miniAppDataDao()
                val state = dao.state(appId)
                val hasRows = dao.hasData(appId)
                val retained = if (removal != null || !hasRows || state == null) null
                else if (absent != null) ExtensionDataPlan.retainMissing(state, before)
                else {
                    check(dir.canonicalFile == File(context.filesDir.canonicalFile, installPathOf(appId)))
                    val files = packageTree(dir, allowMetadata = true)
                    ExtensionDataPlan.retained(state, ExtensionDataPlan.installed(dir, before),
                        ExtensionDataPlan.manifestJson(dir), files)
                }
                db.withTransaction {
                    val data = db.miniAppDataDao()
                    val entity = repository.getExtension(appId)
                    if (entity != before || data.state(appId) != state || data.hasData(appId) != hasRows ||
                        (absent != null && !missingDirectory(before)) ||
                        (removal != null && (!removal.consume() || removal.entity != before ||
                            removal.count != data.countAll(appId) || removal.commit != data.state(appId)?.lastCommitId ||
                            removal.revision != (data.state(appId)?.dataRevision ?: 0L)))) {
                        throw InstallException(context.getString(R.string.extension_data_changed))
                    }
                    repository.deleteToolConfigsByAppId(appId)
                    repository.deletePermissionsByAppId(appId)
                    repository.deleteMiniAppVersionsByAppId(appId)
                    if (removal != null) {
                        repository.deleteMiniAppDataByAppId(appId)
                        data.forgetState(appId)
                    } else if (retained != null) data.saveState(retained)
                    repository.deleteExtension(appId)
                }
                withContext(NonCancellable) {
                    clearSelections(appId)
                    // A missing-package decision never grants permission to delete any installation directory.
                    if (absent != null) ExtensionPackageBackup.forget(context, appId)
                    else if (dir.exists() && !dir.deleteRecursively()) {
                        throw InstallException(context.getString(R.string.extension_recovery_required))
                    }
                }
                Log.i(TAG, "Uninstalled $appId (deleteData=${removal != null})")
            }
        }
    }

    internal fun retainedData(): Flow<List<RetainedData>> = db.miniAppDataDao().observeRetained()

    internal class RetainedRemoval internal constructor(val snapshot: RetainedData) {
        private val issued = android.os.SystemClock.elapsedRealtime()
        private val used = java.util.concurrent.atomic.AtomicBoolean()
        fun consume() = used.compareAndSet(false, true) &&
            android.os.SystemClock.elapsedRealtime() - issued in 0..300_000L
    }

    internal suspend fun reviewRetained(snapshot: RetainedData) = installMutex.withLock {
        withContext(Dispatchers.IO) {
            if (db.miniAppDataDao().retained(snapshot.appId) != snapshot)
                throw InstallException(context.getString(R.string.extension_data_changed))
            RetainedRemoval(snapshot)
        }
    }

    internal suspend fun clearRetained(review: RetainedRemoval) = installMutex.withLock {
        withContext(Dispatchers.IO) {
            val id = review.snapshot.appId
            val exclusive = ExtensionUse.write(id) ?: throw InstallException(context.getString(R.string.extension_in_use))
            exclusive.use {
                db.withTransaction {
                    val data = db.miniAppDataDao()
                    if (!review.consume() || data.retained(id) != review.snapshot)
                        throw InstallException(context.getString(R.string.extension_data_changed))
                    data.deleteByAppId(id)
                    data.forgetState(id)
                }
            }
        }
    }

    private fun validationErrors(directory: File, manifest: ExtensionManifest, installed: Boolean = false) =
        ManifestValidator.validate(
            manifest = if (installed) ManifestValidator.installedManifest(manifest) else manifest,
            fileExists = { relative -> File(directory, relative).isFile },
            parseSchemaFile = { relative ->
                val f = File(directory, relative)
                if (f.isFile) runCatching {
                    me.rerere.rikkahub.common.JsonInstant.parseToJsonElement(f.readText()) as? kotlinx.serialization.json.JsonObject
                }.getOrNull()?.let { if (installed) JsonSchemaValidator.installedSchema(it) else it } else null
            },
        )

    /** Use the same reconciliation for a failed rename, a cancelled transaction and a cold start. */
    private suspend fun recoverAfterFailure(id: String, cause: Exception) = withContext(NonCancellable) {
        try {
            repository.getInstallOperation(id)?.let { recoverOne(it) }
        } catch (recovery: Exception) {
            cause.addSuppressed(recovery)
            Log.e(TAG, "Install recovery deferred for $id", recovery)
        }
    }

    private suspend fun requireRecovered(appId: String) {
        val pending = repository.getPendingInstallOperations().filter { it.appId == appId }
        if (pending.isEmpty()) return
        val recovered = try {
            pending.size == 1 && recoverOne(pending.single())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.e(TAG, "Unable to recover $appId", failure)
            false
        }
        if (!recovered) throw InstallException(context.getString(R.string.extension_recovery_required))
    }

    internal suspend fun pendingRecoveries() = installMutex.withLock {
        withContext(Dispatchers.IO) {
            repository.getPendingInstallOperations().map { it.appId }.distinct().sorted()
        }
    }

    internal suspend fun retryRecovery(appId: String) = installMutex.withLock {
        withContext(Dispatchers.IO) { requireRecovered(appId) }
    }

    /** All mutations including startup recovery use the same lock. Never sweep unresolved backups. */
    suspend fun recoverPendingOperations() = installMutex.withLock {
        withContext(Dispatchers.IO) {
            MigrationStage.reclaim(context.cacheDir)
            val pending = repository.getPendingInstallOperations()
            for ((appId, operations) in pending.groupBy { it.appId }) {
                try {
                    if (operations.size != 1 || !recoverOne(operations.single())) {
                        Log.w(TAG, "Installation still pending for $appId")
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.e(TAG, "Unable to recover $appId", failure)
                }
            }
            // A conflicting journal may name another tree. Defer all orphan sweeps until resolved.
            if (pending.isNotEmpty() && repository.getPendingInstallOperations().isNotEmpty()) {
                return@withContext
            }
            // Android may expose an alias for filesDir. Resolve the trusted root once, then
            // refuse any additional links below it. Files.walk never follows nested links.
            val root = context.filesDir.canonicalFile
            fun reclaim(dir: File) {
                if (dir.canonicalFile != File(root, dir.relativeTo(context.filesDir).path)) return
                java.nio.file.Files.walk(dir.toPath()).use { paths ->
                    paths.sorted(Comparator.reverseOrder()).forEach { java.nio.file.Files.deleteIfExists(it) }
                }
            }
            stagingRoot(context).listFiles()?.forEach { dir ->
                if (runCatching { Uuid.parse(dir.name).toString() }.getOrNull() == dir.name) reclaim(dir)
            }
            val registered = repository.getAllExtensions().mapTo(mutableSetOf()) { it.appId }
            installedDir(context).listFiles()?.forEach { dir ->
                if (dir.name !in registered && dir.name.matches(Regex(ExtensionConstants.APP_ID_REGEX))) reclaim(dir)
            }
        }
    }

    /** Reconstruct only host-owned paths. Older journals may omit backupPath after a successful rename. */
    private suspend fun recoverOne(op: ExtensionInstallOperationEntity): Boolean {
        if (!Regex(ExtensionConstants.APP_ID_REGEX).matches(op.appId) ||
            Uuid.parse(op.operationId).toString() != op.operationId
        ) return false
        val root = context.filesDir.canonicalFile
        val target = File(installedDir(context), op.appId)
        val backup = File(backupsRoot(context), op.operationId)
        val staging = File(stagingRoot(context), op.operationId)
        fun matches(file: File, recordedPath: String?): Boolean {
            val expected = file.relativeTo(context.filesDir).path
            return (recordedPath == null || recordedPath == expected) &&
                file.canonicalFile == File(root, expected)
        }
        val registered = repository.getExtension(op.appId)
        if (!matches(target, registered?.installPath) || !matches(backup, op.backupPath) ||
            !matches(staging, op.stagingPath)
        ) return false

        val reimport = op.operationType == "REIMPORT"
        fun version(dir: File): String? {
            if (reimport && Files.isSymbolicLink(dir.toPath())) error("Unexpected link")
            if (!dir.exists()) return null
            val manifest = ZipPackageReader().parseManifestFromDirectory(dir)
            check(manifest.appId == op.appId)
            check(registered == null || manifest.extensionType == registered.extensionType)
            check(manifest.version == op.oldVersion || manifest.version == op.targetVersion)
            val digest = when (manifest.version) {
                op.oldVersion -> if (reimport) op.targetFileDigest else op.oldFileDigest
                op.targetVersion -> op.targetFileDigest
                else -> null
            }
            val oldTree = !reimport && manifest.version == op.oldVersion
            val tree = packageTree(dir, allowMetadata = oldTree || op.dataMode == null)
            if (digest != null) check(tree.digest() == digest)
            val historical = oldTree || op.dataMode == null ||
                (op.dataMode == "RESTORE" && digest != null)
            check(validationErrors(dir, manifest, installed = historical).isEmpty())
            return manifest.version
        }
        if (op.dataMode != null) {
            val committed = db.miniAppDataDao().state(op.appId)?.lastCommitId == op.operationId
            if (committed != (op.operationState == ExtensionInstallOperationState.DATABASE_COMMITTED)) return false
        }
        val action = ExtensionRules.decideRecovery(op, registered?.version, version(target), version(backup))
        Log.i(TAG, "Recover ${op.operationId} (${op.operationState}) -> $action")
        when (action) {
            ExtensionRules.RecoveryAction.RESTORE_OLD_VERSION -> {
                // Keep a recoverable copy of the new tree until the original is back in place.
                if (target.exists()) {
                    staging.parentFile?.mkdirs()
                    if (staging.exists() || !target.renameTo(staging)) return false
                }
                target.parentFile?.mkdirs()
                if (!backup.renameTo(target) || version(target) != op.oldVersion) return false
            }
            ExtensionRules.RecoveryAction.REMOVE_NEW_INSTALL -> {
                staging.parentFile?.mkdirs()
                if (staging.exists() || !target.renameTo(staging)) return false
            }
            ExtensionRules.RecoveryAction.KEEP_PENDING -> return false
            ExtensionRules.RecoveryAction.CLEANUP_STAGING -> Unit
            ExtensionRules.RecoveryAction.FINISH_CLEANUP -> {
                if (op.operationType == "INSTALL" || reimport || op.dataMode == "REINSTALL") clearSelections(op.appId)
                if (reimport) ExtensionPackageBackup.forget(context, op.appId)
            }
        }
        if (staging.exists() && !staging.deleteRecursively()) return false
        if (backup.exists() && !backup.deleteRecursively()) return false
        repository.deleteInstallOperation(op.operationId)
        return true
    }
}
