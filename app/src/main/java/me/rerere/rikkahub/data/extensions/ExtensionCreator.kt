package me.rerere.rikkahub.data.extensions

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid
import me.rerere.rikkahub.data.ai.tools.PythonSandbox
import me.rerere.rikkahub.data.extensions.runtime.IsolatedDraftEngine
import me.rerere.rikkahub.data.extensions.runtime.AndroidDraftPageEngine
import java.io.File
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.common.JsonInstantPretty
import me.rerere.rikkahub.core.data.db.entity.ExtensionEntity
import me.rerere.rikkahub.core.data.repository.ExtensionRepository

/**
 * 本地扩展创建服务（详设第七章 + 2026-11-20 补充需求第二/三章）。
 *
 * Workspace（开发中草稿，workspaces/）与 Runtime（已安装，installed/）严格隔离：
 * 草稿不能被 Agent 调用，也不出现在已安装列表。工作区目录结构即包规范
 * （manifest.json + 资源 + workspace.json 元数据），校验通过后经
 * ExtensionInstaller.installFromDirectory 进入统一安装链路（失败旧版本保留）。
 *
 * 每个拓展（appId）最多一个活动工作区：
 * - 全新草稿：createDraft，初始版本 1.0.0；
 * - 二次开发：createDraftFromInstalled，基于安装版自动递增 Patch 版本，
 *   安装期间旧版本始终正常运行；已有工作区时幂等返回（禁止并行第二版本）。
 *
 * 版本号由系统自动管理：workspace.json 记录受管版本，saveFile 写 manifest.json
 * 时强制归一，用户无法通过编辑器持久化修改版本号。
 *
 * 文件操作统一委托给 WorkspaceService。归属、授权和操作日志保存在本机私有目录。
 */
class ExtensionCreator(
    private val context: Context,
    private val repository: ExtensionRepository,
) {
    companion object {
        const val TAG = "ExtensionCreator"

        /** 工作区元数据文件（受管版本 / 基础版本 / 校验状态；不参与内容哈希） */
        const val WORKSPACE_META_FILE = "workspace.json"

        fun workspacesRoot(context: Context): File = ExtensionInstaller.workspacesRoot(context)

        /**
         * 版本归一（纯函数，有单测）：把 manifest JSON 文本中的 version 字段
         * 改写为受管版本。无需改写 / 解析失败 / 非对象时返回 null（调用方按
         * 原文写盘，交由校验报错）。
         */
        fun normalizeManifestVersion(content: String, managedVersion: String?): String? {
            if (managedVersion.isNullOrBlank()) return null
            val element = runCatching { JsonInstant.parseToJsonElement(content) }.getOrNull()
            val obj = element as? JsonObject ?: return null
            val currentVersion = (obj["version"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (currentVersion == managedVersion) return null
            return rewriteManifestVersionJson(content, managedVersion)
        }

        /**
         * 重写 manifest JSON 文本的 version 字段（纯函数，有单测）。
         * 非法 JSON / 非对象返回 null；其余字段原样保留。
         */
        fun rewriteManifestVersionJson(content: String, newVersion: String): String? {
            val element = runCatching { JsonInstant.parseToJsonElement(content) }.getOrNull()
            val obj = element as? JsonObject ?: return null
            val rewritten = buildJsonObject {
                obj.forEach { (key, value) ->
                    if (key == "version") put(key, newVersion) else put(key, value)
                }
            }
            return JsonInstantPretty.encodeToString(rewritten)
        }
    }

    // ---------- 工作区元数据（workspace.json，纯文件不建 Room 表） ----------

    @Serializable
    data class WorkspaceMeta(
        /** 受管版本号：创建时生成，开发过程中不变，校验/安装一致使用 */
        val version: String,
        /** 展示快照：manifest 被编辑成暂态非法 JSON 时，草稿箱仍能显示与恢复 */
        val name: String? = null,
        @SerialName("extension_type") val extensionType: String? = null,
        /** 基于已安装拓展开发时记录；null = 全新拓展 */
        @SerialName("base_app_id") val baseAppId: String? = null,
        @SerialName("base_version") val baseVersion: String? = null,
        @SerialName("created_at") val createdAt: Long = 0,
        @SerialName("updated_at") val updatedAt: Long = 0,
        @SerialName("last_validation") val lastValidation: LastValidation? = null,
        @SerialName("format_version") val formatVersion: Int = 1,
        @SerialName("app_id") val appId: String? = null,
        val rev: Long = 0,
        @SerialName("base_fingerprint") val baseFingerprint: String? = null,
        @SerialName("file_digest") val fileDigest: String? = null,
        /** Enables metadata-only discovery of replacements at the same version. Open still checks every file. */
        @SerialName("base_stamp") val baseStamp: String? = null,
    )

    @Serializable
    data class LastValidation(
        /** ExtensionDraftValidator.Level：PASS / WARN / FAIL */
        val level: String,
        @SerialName("content_hash") val contentHash: String,
        val at: Long,
    )

    data class DraftMeta(
        val draftId: String,
        val appId: String,
        val name: String,
        val description: String,
        val extensionType: String,
        /** 受管版本号（meta 优先，manifest 兜底——兼容无元数据的旧草稿） */
        val version: String,
        val baseAppId: String? = null,
        val baseVersion: String? = null,
        @SerialName("updated_at") val updatedAt: Long = 0,
        /** 最近校验等级（null = 从未校验）：PASS / WARN / FAIL */
        val lastValidationLevel: String? = null,
        val lastValidationHash: String? = null,
        val rev: Long = 0,
        val baseStamp: String? = null,
    )

    private fun installedBase(row: ExtensionEntity): WorkspaceBase? {
        val id = row.appId
        if (!id.matches(Regex(ExtensionConstants.APP_ID_REGEX)) || row.installPath != ExtensionInstaller.installPathOf(id))
            return null
        val dir = File(ExtensionInstaller.installedDir(context), id)
        if (!dir.isDirectory || dir.canonicalFile != File(context.filesDir.canonicalFile, row.installPath)) return null
        return WorkspaceBase(dir, row.version, row.extensionType, workspaceKey(row.packageHash, row.installedAt.toString()))
    }

    // A single service instance owns both manual and conversational edits. No Registry flow lag.
    internal val workspace = WorkspaceService(
        workspacesRoot(context), File(context.noBackupFilesDir, "extension-dev"),
        engine = IsolatedDraftEngine(context),
        pageEngine = AndroidDraftPageEngine(context),
        installedCatalog = {
            // One settled snapshot, independent of assistant selection and tool enablement.
            repository.observeSettledExtensions().first().associate { row ->
                row.appId to try { installedBase(row) } catch (_: java.io.IOException) { null }
            }
        },
        installed = { id ->
            val dir = File(ExtensionInstaller.installedDir(context), id)
            workspaceCheck(repository.getPendingInstallOperations().none { it.appId == id }, WorkspaceError.BASE_CHANGED)
            val row = repository.getExtension(id)
            if (row == null) {
                workspaceCheck(!dir.exists() && !repository.hasMiniAppData(id) &&
                    repository.getLatestMiniAppVersion(id) == null, WorkspaceError.BASE_CHANGED)
                null
            } else {
                installedBase(row) ?: throw WorkspaceException(WorkspaceError.BASE_CHANGED)
            }
        },
    )

    internal suspend fun sandboxAssets(target: WorkspaceTask, epoch: Long, currentEpoch: () -> Long?) =
        withContext(Dispatchers.IO) {
            workspaceCheck(currentEpoch() == epoch && target == workspace.assetTarget(
                target.draft, target.owner.assistant, target.rev), WorkspaceError.DENIED)
            val root = PythonSandbox(context).getWorkDir(Uuid.parse(target.owner.assistant))
            val assets = WorkspaceSandboxAsset.choices(root, target, epoch)
            workspaceCheck(currentEpoch() == epoch && target == workspace.assetTarget(
                target.draft, target.owner.assistant, target.rev), WorkspaceError.DENIED)
            assets
        }

    internal suspend fun testRows(appId: String, collection: String): List<JsonObject> {
        val limit = me.rerere.rikkahub.data.extensions.runtime.DraftTestAccess.ROW_LIMIT
        return repository.listMiniAppData(appId, collection, limit, 0).map { row ->
            require(row.data.length <= 65536)
            JsonInstant.parseToJsonElement(row.data) as JsonObject
        }
    }

    suspend fun createDraft(name: String, extensionType: String, templateId: String? = null): DraftMeta =
        workspace.create(name, extensionType, templateId).display()

    suspend fun createDraftFromInstalled(appId: String, expectedVersion: String? = null): DraftMeta =
        workspace.fromInstalled(appId, expectedVersion = expectedVersion).display()
    suspend fun listDrafts(): List<DraftMeta> = workspace.list()
    suspend fun findWorkspaceByAppId(appId: String): DraftMeta? = listDrafts().firstOrNull { it.appId == appId }
    suspend fun getDraft(draftId: String): DraftMeta? = listDrafts().firstOrNull { it.draftId == draftId }
    suspend fun getWorkspaceMeta(draftId: String): WorkspaceMeta = workspace.open(draftId).meta
    suspend fun listFiles(draftId: String): List<String> = workspace.open(draftId).tree.keys.sorted()
    suspend fun readFile(draftId: String, relativePath: String): String = workspace.read(draftId, relativePath).text

    // All mutation callers must pass the version that was actually shown to the user.
    internal suspend fun saveFile(draftId: String, relativePath: String, content: String, expectedRev: Long): WorkspaceText {
        val snapshot = workspace.write(draftId, relativePath, content, expectedRev)
        val normalized = if (relativePath == "manifest.json")
            normalizeManifestVersion(content, snapshot.meta.version) ?: content else content
        return WorkspaceText(snapshot, relativePath, normalized)
    }

    internal suspend fun createFile(draftId: String, relativePath: String, expectedRev: Long) =
        workspace.write(draftId, relativePath, "", expectedRev, createOnly = true)

    internal suspend fun deleteFile(draftId: String, relativePath: String, expectedRev: Long) =
        workspace.deleteFile(draftId, relativePath, expectedRev)

    suspend fun deleteDraft(draftId: String, expectedRev: Long) = workspace.deleteDraft(draftId, expectedRev)

    suspend fun validate(draftId: String, expectedRev: Long, forInstall: Boolean = false) = workspace.validate(
        draftId, expectedRev, forInstall,
    ) { dir, snapshot ->
        val manifest = snapshot.manifest ?: throw WorkspaceException(WorkspaceError.INVALID_MANIFEST)
        ExtensionDraftValidator.validate(
            manifest = manifest,
            listFiles = { snapshot.tree.keys.toList() },
            readFile = { path -> if (path in snapshot.tree) File(dir, path).readBytes() else null },
            fileExists = { it in snapshot.tree },
            parseSchemaFile = { path ->
                if (path in snapshot.tree) runCatching {
                    JsonInstant.parseToJsonElement(File(dir, path).readText()) as? JsonObject
                }.getOrNull() else null
            },
            jsSyntaxCheck = ExtensionDraftValidator.QuickJsSyntaxChecker,
        )
    }
}
