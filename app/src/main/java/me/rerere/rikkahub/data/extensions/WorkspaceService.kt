package me.rerere.rikkahub.data.extensions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.data.extensions.ExtensionCreator.DraftMeta
import me.rerere.rikkahub.data.extensions.ExtensionCreator.WorkspaceMeta
import me.rerere.rikkahub.data.extensions.runtime.DraftScriptEngine
import me.rerere.rikkahub.data.extensions.runtime.DraftToolTests
import me.rerere.rikkahub.data.extensions.runtime.DraftPageEngine
import me.rerere.rikkahub.data.extensions.runtime.DraftPageTests
import me.rerere.rikkahub.data.extensions.runtime.ToolRun
import me.rerere.rikkahub.data.extensions.runtime.PrivateTestSession
import me.rerere.rikkahub.data.extensions.runtime.PrivateToolTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.nio.charset.CharacterCodingException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

internal data class WorkspaceBase(val dir: File, val version: String, val type: String, val stamp: String)
internal data class WorkspaceTakeover(
    val id: String, val owner: WorkspaceOwner, val epoch: Long, val rev: Long,
    val digest: String, val expires: Long,
    val requestId: String = UUID.randomUUID().toString(),
)

internal data class WorkspaceSnapshot(
    val id: String,
    val meta: WorkspaceMeta,
    val tree: WorkspaceTree,
    val manifest: ExtensionManifest?,
) {
    val rev get() = meta.rev
    fun display() = DraftMeta(
        draftId = id, appId = meta.appId.orEmpty(), name = meta.name.orEmpty(),
        description = manifest?.description.orEmpty(), extensionType = meta.extensionType.orEmpty(),
        version = meta.version, baseAppId = meta.baseAppId, baseVersion = meta.baseVersion,
        updatedAt = meta.updatedAt, lastValidationLevel = meta.lastValidation?.level,
        lastValidationHash = meta.lastValidation?.contentHash, rev = rev, baseStamp = meta.baseStamp,
    )
    fun expect(expected: Long) = workspaceCheck(rev == expected, WorkspaceError.REV_CONFLICT, rev)
}
internal data class WorkspaceText(val snapshot: WorkspaceSnapshot, val path: String, val text: String)

/**
 * One process-wide instance, shared by the editor and the host dispatcher. A single writer also
 * serializes app-id allocation and receipt lookups across drafts. No UI wait inside a transaction.
 */
internal class WorkspaceService(
    root: File,
    local: File,
    private val installed: suspend (String) -> WorkspaceBase?,
    checkpoint: (String) -> Unit = {},
    private val syntax: ExtensionDraftValidator.JsSyntaxChecker? = null,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val engine: DraftScriptEngine? = null,
    private val pageEngine: DraftPageEngine? = null,
    private val installedCatalog: suspend () -> Map<String, WorkspaceBase?> = { emptyMap() },
) {
    private val disk = WorkspaceDisk(root, local, checkpoint)
    private val mutex = Mutex()
    private val candidates = WorkspaceCandidates(File(local, "candidates"), disk)
    private val dirty = ConcurrentHashMap<Editor, String>()
    private val pending = MutableStateFlow<Map<String, WorkspaceTakeover>>(emptyMap())
    val requests = pending.asStateFlow()
    private val writtenByAgent = MutableStateFlow<Map<String, Long>>(emptyMap())
    val agentRevisions = writtenByAgent.asStateFlow()

    inner class Editor internal constructor(private val id: String) : AutoCloseable {
        fun dirty() { dirty[this] = id }
        override fun close() { dirty.remove(this) }
    }
    fun editor(id: String) = Editor(id)

    private fun clean(id: String) = workspaceCheck(!dirty.containsValue(id), WorkspaceError.EDITOR_BUSY)
    private suspend fun <T> locked(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            try { block() } catch (_: IOException) { throw WorkspaceException(WorkspaceError.IO_ERROR) }
        }
    }

    private fun drafts(readOnly: Boolean = false): List<DraftMeta> = disk.root.listFiles().orEmpty().mapNotNull { entry ->
        try {
            val dir = disk.dir(entry.name)
            if (!dir.isDirectory) return@mapNotNull null
            val meta = try {
                if (!readOnly) disk.recover(entry.name)
                else if (disk.needsRecovery(entry.name)) return@mapNotNull null
                disk.meta(dir)
            } catch (failure: WorkspaceException) {
                if (failure.code != WorkspaceError.RECOVERY_REQUIRED) throw failure
                if (readOnly) return@mapNotNull null
                return@mapNotNull reviewOnly(entry.name).display()
            }
            val manifest = disk.manifest(dir)
            if (manifest == null && meta == null) return@mapNotNull null
            val value = meta ?: WorkspaceMeta(version = manifest!!.version, updatedAt = dir.lastModified())
            WorkspaceSnapshot(entry.name, value.copy(
                appId = value.appId ?: value.baseAppId ?: manifest?.appId,
                name = manifest?.name?.takeIf { it.isNotBlank() } ?: value.name,
                extensionType = value.extensionType ?: manifest?.extensionType,
                rev = value.rev.coerceAtLeast(1),
            ), emptyMap(), manifest).display()
        } catch (_: WorkspaceException) {
            // Invalid paths and special files are never exposed through the editor.
            null
        } catch (_: IOException) { null }
    }.sortedByDescending { it.updatedAt }

    suspend fun list() = locked { drafts() }

    /** Host editor only. Binding persists independently of the active pointer and development switch. */
    fun observeBinding(id: String) = disk.bindingChanges.map {
        locked {
            disk.dir(id)
            disk.task(id)?.also { workspaceCheck(it.draft == id, WorkspaceError.RECOVERY_REQUIRED) }
        }
    }.distinctUntilChanged()

    /** Recheck the exact displayed task, including same-revision takeovers, before manual release. */
    suspend fun releaseDeletedConversation(expected: WorkspaceTask, title: suspend (Uuid) -> String?): Boolean = locked {
        val id = expected.draft
        val current = load(id)
        if (disk.task(id) != expected || current.rev != expected.rev ||
            current.meta.fileDigest != expected.digest) return@locked false
        workspaceCheck(id !in testing, WorkspaceError.RUN_IN_PROGRESS)
        // A failed lookup propagates. Only absence of a row permits release, never a blank title.
        if (title(Uuid.parse(expected.owner.conversation)) != null) return@locked false
        currentCoroutineContext().ensureActive()
        clean(id)
        disk.unbind(id)
        invalidate(id)
        sources.values.removeAll { it.taskId == expected.taskId }
        true
    }

    private suspend fun targets(
        agent: WorkspaceRequest, drafts: List<DraftMeta>, exportOnly: Boolean = false,
    ): List<WorkspaceTarget> {
        agent.check()
        val available = mutableListOf<WorkspaceTarget>()
        val installedApps = installedCatalog()
        val modifiable = mutableSetOf<String>()
        for ((appId, base) in installedApps) {
            agent.check()
            if (base == null || !appId.matches(Regex(ExtensionConstants.APP_ID_REGEX))) continue
            try {
                val manifest = disk.manifest(base.dir) ?: continue
                if (manifest.appId != appId ||
                    manifest.version != base.version || manifest.extensionType != base.type) continue
                if (manifest.isModificationAllowed) modifiable += appId else if (!exportOnly) continue
                // An installed package and a draft with the same name have different versions and actions.
                available += WorkspaceTarget(manifest.name, base.type, base.version, appId, null, false,
                    editable = manifest.isModificationAllowed)
            } catch (_: WorkspaceException) {
                // An installation under repair is unavailable. Do not expose its files.
            } catch (_: IOException) { }
        }
        for (draft in drafts) {
            agent.check()
            if (draft.appId.isBlank() || draft.name.isBlank() ||
                draft.appId in installedApps && draft.appId !in modifiable ||
                draft.baseAppId != null && draft.baseAppId !in modifiable) continue
            val owned = try { disk.task(draft.draftId)?.owner?.assistant == agent.owner.assistant }
                catch (_: WorkspaceException) { continue }
            val base = installedApps[draft.appId]
            val current = if (draft.baseAppId == null) base == null else
                base != null && draft.baseVersion == base.version && draft.extensionType == base.type &&
                    (draft.baseStamp == null || draft.baseStamp == base.stamp)
            available += WorkspaceTarget(draft.name, draft.extensionType, draft.version,
                draft.appId, draft.draftId, owned, current, draft.baseVersion)
        }
        agent.check()
        return available
    }

    /** Metadata only. No task activation, new ownership, journal recovery or source file access. */
    suspend fun discover(
        name: String?, cursor: String?, agent: WorkspaceRequest, exportOnly: Boolean = false,
    ): WorkspaceTargets = locked {
        agent.check()
        val drafts = if (exportOnly) emptyList() else drafts(readOnly = true)
        targets(agent, drafts, exportOnly).pageOfTargets(name, cursor, agent, exportOnly)
    }

    /** An unreadable journal or newer metadata must never turn into a new writable draft. */
    private fun reviewOnly(id: String): WorkspaceSnapshot {
        val dir = disk.dir(id)
        val tree = disk.tree(dir)
        val manifest = disk.manifest(dir)
        val label = WorkspaceMeta(
            name = manifest?.name?.takeIf { it.isNotBlank() } ?: id,
            appId = manifest?.appId, extensionType = manifest?.extensionType,
            version = manifest?.version.orEmpty(), updatedAt = dir.lastModified(),
        )
        return WorkspaceSnapshot(id, label, tree, manifest)
    }

    private fun checkIdentity(meta: WorkspaceMeta, manifest: ExtensionManifest) {
        val field = when {
            meta.appId != manifest.appId -> "app_id"
            meta.extensionType != manifest.extensionType -> "extension_type"
            meta.version != manifest.version -> "version"
            else -> return
        }
        throw WorkspaceException(WorkspaceError.INVALID_MANIFEST,
            manifestIssue = ManifestFieldIssue(field, "the unchanged host-managed string from manifest.json"))
    }

    private fun checkId(appId: String, type: String?) {
        workspaceCheck(appId.matches(Regex(ExtensionConstants.APP_ID_REGEX)) &&
            (type == ExtensionType.TOOL || type == ExtensionType.MINI_APP), WorkspaceError.INVALID_MANIFEST)
    }

    private fun fingerprint(appId: String, base: WorkspaceBase): String {
        val manifest = disk.manifest(base.dir)
        workspaceCheck(manifest != null && manifest.appId == appId && manifest.version == base.version &&
            manifest.extensionType == base.type && manifest.isModificationAllowed, WorkspaceError.BASE_CHANGED)
        return workspaceKey(appId, base.stamp, base.type, base.version, disk.tree(base.dir).digest())
    }

    private suspend fun verifyBase(meta: WorkspaceMeta): String? {
        val id = meta.appId ?: throw WorkspaceException(WorkspaceError.INVALID_MANIFEST)
        checkId(id, meta.extensionType)
        val base = installed(id)
        if (meta.baseAppId == null) {
            workspaceCheck(base == null && meta.baseVersion == null && meta.baseFingerprint == null,
                WorkspaceError.BASE_CHANGED)
            return null
        }
        workspaceCheck(meta.baseAppId == id && base != null && meta.baseVersion == base.version &&
            meta.extensionType == base.type, WorkspaceError.BASE_CHANGED)
        val actual = fingerprint(id, checkNotNull(base))
        workspaceCheck(meta.baseFingerprint == null || meta.baseFingerprint == actual, WorkspaceError.BASE_CHANGED)
        return actual
    }

    /** Legacy identity is pinned only after checking both the package and the installation. */
    private suspend fun load(id: String, verify: Boolean = true): WorkspaceSnapshot {
        val dir = disk.dir(id)
        disk.recover(id)
        val tree = disk.tree(dir)
        val manifest = disk.manifest(dir)
        val original = disk.meta(dir)
        val legacy = original == null || original.formatVersion == 1
        val previous = original ?: WorkspaceMeta(
            version = manifest?.version ?: throw WorkspaceException(WorkspaceError.INVALID_MANIFEST),
            updatedAt = dir.lastModified(),
        )
        val digest = tree.digest()
        val changed = !legacy && previous.fileDigest != digest
        if (!legacy) workspaceCheck(previous.rev > 0 && previous.rev < Long.MAX_VALUE &&
            previous.fileDigest != null && previous.appId != null &&
            (previous.baseAppId == null || previous.baseFingerprint != null), WorkspaceError.RECOVERY_REQUIRED)
        var meta = previous.copy(
            formatVersion = 2, appId = previous.appId ?: previous.baseAppId ?: manifest?.appId,
            extensionType = previous.extensionType ?: manifest?.extensionType,
            name = manifest?.name?.takeIf { it.isNotBlank() } ?: previous.name,
            rev = when { legacy -> 1L; changed -> previous.rev + 1; else -> previous.rev },
            fileDigest = digest,
            lastValidation = if (changed) null else previous.lastValidation,
        )
        if (verify) {
            if (manifest != null) checkIdentity(meta, manifest)
            val base = verifyBase(meta)
            if (legacy) meta = meta.copy(baseFingerprint = base)
            if (changed) {
                disk.unbind(id)
                invalidate(id)
            }
            if (meta != original) disk.saveMeta(dir, meta)
        }
        return WorkspaceSnapshot(id, meta, tree, manifest)
    }

    private fun owner(id: String, agent: WorkspaceRequest, activate: Boolean = false) {
        agent.check()
        val task = disk.task(id)
        // 信任跟随主助手跨会话共享（2026-12-26 仓库决定）：同一主助手的任何会话都视为归属方，
        // conversation 仅作展示与审计元数据。不同主助手仍被拒绝。
        workspaceCheck(task?.owner?.assistant == agent.owner.assistant &&
            (activate || disk.active(agent.owner) == id), WorkspaceError.DENIED)
        clean(id)
    }

    private fun takeoverKey(owner: WorkspaceOwner, request: String) =
        workspaceKey("takeover", owner.assistant, request)

    private fun WorkspaceTakeover.recordState(state: String) =
        disk.recordDecision(takeoverKey(owner, requestId), HostDecisionReceipt(requestId, state, expires))

    /** The requester can see its own answer even if the editor refused to transfer the draft. */
    suspend fun takeoverState(request: String, agent: WorkspaceRequest) = locked {
        agent.check()
        val live = pending.value.values.singleOrNull {
            it.owner.assistant == agent.owner.assistant && it.requestId == request && it.epoch == agent.epoch
        }
        val receipt = disk.decision(takeoverKey(agent.owner, request))
        agent.check()
        when {
            live != null && live.expires > nowMs() -> "pending"
            receipt == null -> throw WorkspaceException(WorkspaceError.NOT_FOUND)
            receipt.state == "pending" -> "expired"
            else -> receipt.state
        }
    }

    private suspend fun authorized(id: String, agent: WorkspaceRequest?, requestAccess: Boolean = false): WorkspaceSnapshot {
        if (agent == null) return load(id)
        agent.check()
        disk.recover(id)
        if (requestAccess && disk.task(id)?.owner?.assistant != agent.owner.assistant) {
            clean(id)
            val snapshot = load(id, verify = false)
            // A remembered ID must not open an editor approval for a stale or now protected base.
            verifyBase(snapshot.meta)
            agent.check()
            val old = pending.value[id]
            val digest = checkNotNull(snapshot.meta.fileDigest)
            val now = nowMs()
            val request = if (old != null && old.epoch == agent.epoch && old.rev == snapshot.rev &&
                old.digest == digest && old.expires > now) {
                workspaceCheck(old.owner.assistant == agent.owner.assistant, WorkspaceError.TAKEOVER_BUSY)
                old
            } else {
                WorkspaceTakeover(id, agent.owner, agent.epoch, snapshot.rev, digest, now + DECISION_TTL_MS)
                    .also { it.recordState("pending"); pending.value += id to it }
            }
            throw WorkspaceException(WorkspaceError.TAKEOVER_REQUIRED, requestId = request.requestId)
        }
        owner(id, agent, activate = requestAccess)
        val snapshot = load(id)
        val task = disk.task(id)
        workspaceCheck(task?.owner?.assistant == agent.owner.assistant && task.rev == snapshot.rev &&
            task.digest == snapshot.meta.fileDigest, WorkspaceError.DENIED)
        agent.check()
        if (requestAccess) disk.activate(checkNotNull(task))
        return snapshot
    }

    suspend fun open(id: String, agent: WorkspaceRequest? = null, requestAccess: Boolean = false) =
        locked { authorized(id, agent, requestAccess) }

    suspend fun expireTakeover(request: WorkspaceTakeover) = locked {
        if (request.expires <= nowMs() && pending.value[request.id] == request) pending.value -= request.id
    }

    /** Host-only UI decision. No model arguments can select or approve the receiving identity. */
    suspend fun decide(request: WorkspaceTakeover, accept: Boolean, currentEpoch: () -> Long?): Boolean = locked {
        if (pending.value[request.id] != request) return@locked false
        pending.value -= request.id
        if (!accept) {
            request.recordState("declined")
            notifyDecision(DevelopmentNotice(request.owner, request.epoch, request.requestId, "takeover", "declined",
                nowMs(), request.rev))
            return@locked true
        }
        if (request.expires <= nowMs() || request.epoch != currentEpoch()) return@locked false
        val snapshot = load(request.id)
        if (snapshot.rev != request.rev || snapshot.meta.fileDigest != request.digest ||
            request.expires <= nowMs() || request.epoch != currentEpoch()
        ) return@locked false
        clean(request.id)
        invalidate(request.id)
        disk.bind(WorkspaceTask(request.owner, request.id, request.rev, checkNotNull(snapshot.meta.fileDigest)))
        request.recordState("approved")
        notifyDecision(DevelopmentNotice(request.owner, request.epoch, request.requestId, "takeover", "approved",
            nowMs(), request.rev))
        true
    }

    private fun replay(agent: WorkspaceRequest?, input: String): WorkspaceReceipt? {
        if (agent == null) return null
        agent.check()
        workspaceCheck(agent.invocation !in runs, WorkspaceError.INVOCATION_CONFLICT)
        return disk.receipt(agent)?.also {
            workspaceCheck(it.input == input, WorkspaceError.INVOCATION_CONFLICT)
        }
    }

    private suspend fun commit(id: String, before: String?, next: WorkspaceMeta, agent: WorkspaceRequest?,
        input: String, path: String? = null, text: String? = null, staged: File? = null, moveFrom: String? = null) {
        val ctx = currentCoroutineContext()
        val task = agent?.let {
            disk.task(id)?.copy(rev = next.rev, digest = checkNotNull(next.fileDigest))
                ?: WorkspaceTask(it.owner, id, next.rev, checkNotNull(next.fileDigest))
        }
        val receipt = agent?.let { WorkspaceReceipt(it.invocation, input, id, next.rev) }
        disk.commit(WorkspaceIntent(id, before, next, task, receipt), path, text, staged, moveFrom) {
            ctx.ensureActive()
            if (agent != null) {
                agent.check()
                clean(id)
            }
        }
        invalidate(id, keepOfflineTests = agent != null && before != null)
        if (agent != null && before != null) writtenByAgent.value += id to next.rev
    }

    private suspend fun createInternal(
        id: String, text: Map<String, String>, meta: WorkspaceMeta,
        agent: WorkspaceRequest?, input: String, source: File? = null,
    ): WorkspaceSnapshot {
        workspaceCheck(!disk.dir(id).exists(), WorkspaceError.INVOCATION_CONFLICT)
        val stage = disk.prepare(id)
        try {
            if (source != null) {
                for (path in disk.tree(source).keys) {
                    if (path !in text) disk.file(source, path).copyTo(disk.file(stage, path))
                }
            }
            for ((path, body) in text) {
                val target = disk.file(stage, path)
                target.parentFile!!.mkdirs()
                target.writeText(body)
            }
            val tree = disk.tree(stage)
            val manifest = disk.manifest(stage) ?: throw WorkspaceException(WorkspaceError.INVALID_MANIFEST)
            checkIdentity(meta, manifest)
            val now = System.currentTimeMillis()
            val next = meta.copy(formatVersion = 2, rev = 1, fileDigest = tree.digest(), createdAt = now, updatedAt = now)
            verifyBase(next)
            disk.saveMeta(stage, next)
            commit(id, null, next, agent, input)
            return WorkspaceSnapshot(id, next, tree, manifest)
        } finally {
            if (stage.exists()) stage.deleteRecursively()
        }
    }

    suspend fun create(name: String, type: String, template: String? = null, agent: WorkspaceRequest? = null) = locked {
        val templateId = template ?: if (type == ExtensionType.MINI_APP)
            ExtensionTemplates.TEMPLATE_EMPTY_MINIAPP else ExtensionTemplates.TEMPLATE_EMPTY_TOOL
        workspaceCheck(name.isNotBlank() && ExtensionTemplates.TEMPLATES.any { it.id == templateId && it.type == type },
            WorkspaceError.INVALID_MANIFEST)
        val input = workspaceKey("create", name, type, templateId)
        val id = agent?.let { workspaceKey("new", it.invocation) } ?: UUID.randomUUID().toString()
        agent?.check()
        disk.recover(id)
        replay(agent, input)?.let {
            val snapshot = authorized(it.draft, agent, requestAccess = true)
            snapshot.expect(it.rev)
            return@locked snapshot
        }
        val prefix = if (type == ExtensionType.MINI_APP) "app" else "tool"
        val ascii = name.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(24)
        val appId = "${prefix}_${ascii.ifBlank { "ext" }}_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val drafts = drafts()
        workspaceCheck(drafts.none { it.appId == appId }, WorkspaceError.BASE_CHANGED)
        if (agent != null) {
            workspaceCheck(targets(agent, drafts).none { it.name.targetKey() == name.targetKey() },
                WorkspaceError.AMBIGUOUS_TARGET)
        }
        val meta = WorkspaceMeta(version = "1.0.0", appId = appId, name = name, extensionType = type)
        val files = if (agent != null && template == null && type == ExtensionType.MINI_APP)
            ExtensionTemplates.splitMiniApp(name, appId)
        else ExtensionTemplates.scaffold(name, appId, type, templateId)
        createInternal(id, files, meta, agent, input)
    }

    suspend fun fromInstalled(
        appId: String, agent: WorkspaceRequest? = null, expectedVersion: String? = null,
    ) = locked {
        agent?.check()
        val input = if (expectedVersion == null) workspaceKey("fromInstalled", appId)
            else workspaceKey("fromInstalled", appId, expectedVersion)
        val id = agent?.let { workspaceKey("new", it.invocation) } ?: UUID.randomUUID().toString()
        disk.recover(id)
        replay(agent, input)?.let {
            val snapshot = authorized(it.draft, agent, requestAccess = true)
            snapshot.expect(it.rev)
            return@locked snapshot
        }
        workspaceCheck(appId.matches(Regex(ExtensionConstants.APP_ID_REGEX)), WorkspaceError.INVALID_MANIFEST)
        val existing = drafts().filter { it.appId == appId }
        val base = installed(appId)
        if (base == null && expectedVersion == null && agent != null) {
            workspaceCheck(existing.size <= 1, WorkspaceError.AMBIGUOUS_TARGET)
            existing.singleOrNull()?.takeIf { it.baseAppId == null }?.let {
                return@locked authorized(it.draftId, agent, requestAccess = true)
            }
        }
        if (base == null || expectedVersion != null && expectedVersion != base.version)
            throw WorkspaceException(WorkspaceError.BASE_CHANGED)
        val fingerprint = fingerprint(appId, base)
        // Preserve stale sources and ownership. Never create a second copy of a current, unclaimed draft.
        val matching = existing.filter { draft ->
            draft.baseAppId == appId && draft.baseVersion == base.version && draft.extensionType == base.type &&
                disk.meta(disk.dir(draft.draftId))?.baseFingerprint.let { it == null || it == fingerprint }
        }
        workspaceCheck(matching.size <= 1, WorkspaceError.AMBIGUOUS_TARGET)
        matching.singleOrNull()?.let {
            return@locked authorized(it.draftId, agent, requestAccess = true)
        }
        workspaceCheck(existing.isEmpty() || expectedVersion != null, WorkspaceError.BASE_CHANGED)
        val version = ExtensionRules.incrementPatchVersion(base.version)
            ?: throw WorkspaceException(WorkspaceError.BASE_CHANGED)
        val manifest = checkNotNull(disk.manifest(base.dir))
        val body = ExtensionCreator.rewriteManifestVersionJson(disk.file(base.dir, "manifest.json").readText(), version)
            ?: throw WorkspaceException(WorkspaceError.INVALID_MANIFEST)
        val meta = WorkspaceMeta(version = version, appId = appId, name = manifest.name, extensionType = base.type,
            baseAppId = appId, baseVersion = base.version, baseFingerprint = fingerprint, baseStamp = base.stamp)
        createInternal(id, mapOf("manifest.json" to body), meta, agent, input, base.dir)
    }

    suspend fun read(id: String, path: String?, agent: WorkspaceRequest? = null, review: Boolean = false) = locked {
        val snapshot = if (review && agent == null) reviewOnly(id) else authorized(id, agent)
        val selected = path ?: "manifest.json".takeIf { it in snapshot.tree }
            ?: snapshot.tree.keys.firstOrNull() ?: throw WorkspaceException(WorkspaceError.NOT_FOUND)
        val file = disk.file(disk.dir(id), selected)
        val info = snapshot.tree[selected] ?: throw WorkspaceException(WorkspaceError.NOT_FOUND)
        if (agent != null) workspaceCheck(info.size <= AGENT_TEXT_BYTES, WorkspaceError.QUOTA_EXCEEDED)
        val text = readText(file)
        agent?.check()
        WorkspaceText(snapshot, selected, text)
    }

    private fun readText(file: File): String {
        val text = try {
            file.readBytes().decodeToString(throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            throw WorkspaceException(WorkspaceError.NOT_TEXT)
        }
        workspaceCheck('\u0000' !in text, WorkspaceError.NOT_TEXT)
        return text
    }

    suspend fun write(
        id: String, path: String, text: String, expectedRev: Long, agent: WorkspaceRequest? = null,
        createOnly: Boolean = false,
    ) = locked { mutate(id, path, text, expectedRev, agent, createOnly) }

    suspend fun deleteFile(id: String, path: String, expectedRev: Long) =
        locked { mutate(id, path, null, expectedRev, null, false) }

    private suspend fun mutate(
        id: String, path: String, text: String?, expectedRev: Long, agent: WorkspaceRequest?, createOnly: Boolean,
        base: WorkspaceSnapshot? = null, patchInput: String? = null,
    ): WorkspaceSnapshot {
        val current = base ?: authorized(id, agent)
        val input = patchInput ?: if (agent != null) workspaceKey("write", id, path, expectedRev.toString(), text.orEmpty()) else ""
        replay(agent, input)?.let {
            current.expect(it.rev)
            return current
        }
        current.expect(expectedRev)
        val dest = disk.file(disk.dir(id), path)
        workspaceCheck(!createOnly || path !in current.tree, WorkspaceError.INVALID_PATH)
        workspaceCheck(text != null || (path in current.tree && path != "manifest.json"), WorkspaceError.INVALID_PATH)
        if (agent != null && patchInput == null && path in current.tree) {
            // Whole-file replacement remains bounded. Larger text requires an exact patch or append.
            workspaceCheck(current.tree.getValue(path).size <= AGENT_TEXT_BYTES, WorkspaceError.QUOTA_EXCEEDED)
            workspaceCheck(dest.workspaceText() != null, WorkspaceError.NOT_TEXT)
        }
        var manifest = current.manifest
        val result = if (path == "manifest.json") {
            workspaceCheck(!createOnly && text != null, WorkspaceError.INVALID_PATH)
            val normalized = ExtensionCreator.normalizeManifestVersion(checkNotNull(text), current.meta.version) ?: text
            manifest = try {
                JsonInstant.decodeFromString<ExtensionManifest>(normalized)
            } catch (_: IllegalArgumentException) {
                throw WorkspaceException(WorkspaceError.INVALID_MANIFEST,
                    manifestIssue = ManifestValidator.decodeIssue(normalized))
            }
            checkIdentity(current.meta, manifest)
            normalized
        } else text
        val tree = current.tree.toMutableMap()
        if (result == null) {
            tree.remove(path)
        } else {
            val bytes = result.encodeToByteArray(throwOnInvalidSequence = true)
            if (agent != null && patchInput == null) workspaceCheck(bytes.size <= AGENT_TEXT_BYTES, WorkspaceError.QUOTA_EXCEEDED)
            workspaceCheck('\u0000' !in result, WorkspaceError.NOT_TEXT)
            tree[path] = WorkspaceFile(bytes.size.toLong(), ZipPackageReader.sha256(bytes))
        }
        tree.checkLimits()
        if (agent != null && tree == current.tree) {
            agent.check()
            clean(id)
            disk.record(WorkspaceReceipt(agent.invocation, input, id, current.rev))
            return current
        }
        val next = current.meta.copy(
            rev = current.rev + 1, fileDigest = tree.digest(), lastValidation = null,
            updatedAt = System.currentTimeMillis(), name = manifest?.name?.takeIf { it.isNotBlank() } ?: current.meta.name,
        )
        commit(id, current.meta.fileDigest, next, agent, input, path, result)
        return WorkspaceSnapshot(id, next, tree, manifest)
    }

    suspend fun deleteDraft(id: String, expectedRev: Long) = locked {
        val current = load(id, verify = false)
        current.expect(expectedRev)
        clean(id)
        removeDraft(id)
    }

    private fun removeDraft(id: String): Boolean {
        disk.unbind(id)
        invalidate(id)
        return disk.dir(id).deleteRecursively().also { if (it) {
            writtenByAgent.value -= id
            disk.forgetSuites(id)
            disk.forgetTrials(id)
        } }
    }

    suspend fun validate(id: String, expectedRev: Long, forInstall: Boolean = false,
        check: (File, WorkspaceSnapshot) -> ExtensionDraftValidator.Result) =
        locked {
            val current = load(id)
            current.expect(expectedRev)
            clean(id)
            if (forInstall) workspaceCheck(disk.task(id) == null, WorkspaceError.REVIEW_REQUIRED)
            val dir = disk.dir(id)
            val checked = check(dir, current)
            val problem = if (current.meta.baseAppId != null && current.manifest != null && checked.errors.isEmpty()) {
                val base = installed(current.meta.baseAppId) ?: throw WorkspaceException(WorkspaceError.BASE_CHANGED)
                val original = disk.manifest(base.dir) ?: throw WorkspaceException(WorkspaceError.BASE_CHANGED)
                val before = ExtensionDataPlan.storageIdentity(base.dir, original)
                val (version, digest) = ExtensionDataPlan.storageIdentity(dir, current.manifest)
                ExtensionDataPlan.versionIssue(before, version, digest)
            } else null
            val result = if (problem == null) checked else checked.copy(
                level = ExtensionDraftValidator.Level.FAIL,
                errors = checked.errors + ExtensionDraftValidator.Issue("manifest.json", "storage.schema_version: $problem"),
            )
            val now = System.currentTimeMillis()
            disk.saveMeta(dir, current.meta.copy(updatedAt = now, lastValidation = ExtensionCreator.LastValidation(
                level = result.level.name, contentHash = result.contentHash, at = now,
            )))
            result
        }

    suspend fun <T> install(id: String, expectedRev: Long, install: suspend (File) -> T): T = locked {
        val current = load(id)
        current.expect(expectedRev)
        clean(id)
        val dir = disk.dir(id)
        workspaceCheck(disk.task(id) == null, WorkspaceError.REVIEW_REQUIRED)
        val validation = current.meta.lastValidation
        workspaceCheck(validation != null && validation.level in setOf("PASS", "WARN") &&
            validation.contentHash == ExtensionDraftValidator.computeContentHash(current.tree.keys.toList()) {
                disk.file(dir, it).readBytes()
            }, WorkspaceError.REV_CONFLICT, current.rev)
        val result = install(dir)
        removeDraft(id)
        result
    }


    /** A stale or superseded check must never attach its evidence to a newer draft. */
    suspend fun checkCandidate(id: String, expectedRev: Long, agent: WorkspaceRequest): CandidateResult =
        withContext(Dispatchers.IO) {
            var lease: FrozenCandidate? = null
            try {
                val (currentTask, baseStorage) = locked {
                    val snapshot = authorized(id, agent)
                    snapshot.expect(expectedRev)
                    val previous = snapshot.meta.baseAppId?.let { appId ->
                        val base = installed(appId) ?: throw WorkspaceException(WorkspaceError.BASE_CHANGED)
                        val manifest = disk.manifest(base.dir) ?: throw WorkspaceException(WorkspaceError.BASE_CHANGED)
                        manifest.tools.associate { it.toolId to (it.schema != null) } to
                            ExtensionDataPlan.storageIdentity(base.dir, manifest)
                    }
                    val ctx = currentCoroutineContext()
                    lease = candidates.freeze(snapshot, previous?.first.orEmpty()) { ctx.ensureActive(); agent.check(); clean(id) }
                    task(id) to previous?.second
                }
                val frozen = checkNotNull(lease)
                val ctx = currentCoroutineContext()
                val result = CandidateValidator.validate(frozen, syntax, engine, baseStorage) { ctx.ensureActive(); agent.check() }
                locked {
                    val latest = authorized(id, agent)
                    latest.expect(expectedRev)
                    workspaceCheck(task(id) == currentTask, WorkspaceError.DENIED)
                    candidates.record(frozen.index, result)
                }
                result
            } catch (_: IOException) {
                throw WorkspaceException(WorkspaceError.IO_ERROR)
            } finally {
                lease?.let { held -> withContext(NonCancellable) { locked { candidates.release(held.index) } } }
            }
        }

    private val exportQueue = MutableStateFlow<Map<WorkspaceOwner, ExportReview>>(emptyMap())
    val exports = exportQueue.asStateFlow()
    private fun exportKey(owner: WorkspaceOwner, appId: String, version: String) =
        workspaceKey("export", owner.assistant, owner.conversation, appId, version)

    suspend fun exportRequest(appId: String, version: String, agent: WorkspaceRequest, create: Boolean) = locked {
        agent.check()
        val old = exportQueue.value[agent.owner]?.takeIf { it.epoch == agent.epoch }
        if (old != null && old.expires > nowMs()) {
            if (old.appId == appId && old.version == version) return@locked old to "pending"
            workspaceCheck(!create, WorkspaceError.REVIEW_REQUIRED)
        }
        val key = exportKey(agent.owner, appId, version)
        if (!create) {
            if (old != null && old.appId == appId && old.version == version) return@locked old to "expired"
            val receipt = disk.decision(key) ?: throw WorkspaceException(WorkspaceError.NOT_FOUND)
            agent.check()
            // A receipt is never put back onto the live queue and cannot match an installed package.
            return@locked ExportReview(agent.owner, agent.epoch, appId, version, "", "",
                receipt.expires, receipt.request) to receipt.state
        }
        val current = installed(appId) ?: throw WorkspaceException(WorkspaceError.NOT_FOUND)
        workspaceCheck(current.version == version, WorkspaceError.BASE_CHANGED)
        val manifest = disk.manifest(current.dir)
        workspaceCheck(manifest?.appId == appId && manifest.version == version, WorkspaceError.BASE_CHANGED)
        val request = ExportReview(agent.owner, agent.epoch, appId, version, current.stamp,
            disk.tree(current.dir).digest(), nowMs() + DECISION_TTL_MS)
        agent.check()
        // Invalidate a previous success before handing off to Android's external destination picker.
        disk.recordDecision(key, HostDecisionReceipt(request.id, "outcome_unknown", request.expires))
        agent.check()
        exportQueue.value = exportQueue.value.filterValues { it.expires > nowMs() } + (agent.owner to request)
        request to "pending"
    }

    suspend fun finishExport(request: ExportReview, state: String) = locked {
        if (exportQueue.value[request.owner] == request) {
            exportQueue.value -= request.owner
            val result = state.takeIf { it in setOf("failed", "expired", "cancelled", "declined", "exported") }
                ?: "outcome_unknown"
            val key = exportKey(request.owner, request.appId, request.version)
            try {
                disk.recordDecision(key, HostDecisionReceipt(request.id, result, request.expires))
                notifyDecision(DevelopmentNotice(request.owner, request.epoch, request.id, "request_export", result, nowMs()))
            } catch (_: IOException) {
                // Android may already have written the document. Leave the prior outcome_unknown receipt.
            } catch (_: WorkspaceException) {
                // Missing evidence must never turn into an export success.
            }
        }
    }

    private val noticeQueue = MutableStateFlow<List<DevelopmentNotice>>(emptyList())
    val notices = noticeQueue.asStateFlow()

    @Synchronized
    private fun notifyDecision(notice: DevelopmentNotice) {
        noticeQueue.value = (noticeQueue.value.filter {
            it.request != notice.request && it.atMs + DECISION_TTL_MS > notice.atMs
        } + notice).takeLast(32)
    }

    /** Atomic UI claim, including competing compositions during navigation. Never replay after restart. */
    @Synchronized
    fun takeNotice(notice: DevelopmentNotice, recipient: WorkspaceOwner, epoch: Long): Boolean {
        if (notice.owner != recipient || notice.epoch != epoch || noticeQueue.value.none { it === notice }) return false
        noticeQueue.value = noticeQueue.value.filterNot { it === notice }
        return nowMs() < notice.atMs + DECISION_TTL_MS
    }

    private val reviewQueue = MutableStateFlow<Map<String, WorkspaceReview>>(emptyMap())
    val reviews = reviewQueue.asStateFlow()

    /** Also used from isolated-script callbacks. No workspace lock or disk access after opening the dialog. */
    fun migrationPermitted(review: WorkspaceReview, permitted: () -> Boolean): Boolean =
        review.install && reviewQueue.value[review.draft] === review && review.expires > nowMs() &&
            !dirty.containsValue(review.draft) && permitted()

    private val offlineTests = OfflineToolEvidence()

    private fun reportsFor(index: CandidateIndex, epoch: Long): List<ToolRun> =
        offlineTests.applicable(index, task(index.draft), epoch) +
            runs.values.map { it.report }.filter { it.candidate == index.id }

    private fun testIds(index: CandidateIndex, epoch: Long) = reportsFor(index, epoch).map { it.runId }

    suspend fun requestReview(
        id: String, rev: Long, candidate: String?, agent: WorkspaceRequest,
        privateTest: PrivateToolTest? = null,
        retireSuites: Set<String> = emptySet(), exemptions: Set<String> = emptySet(),
        reviewRef: String? = null,
    ): WorkspaceReview = locked {
        val snapshot = authorized(id, agent)
        snapshot.expect(rev)
        val check = candidates.current(snapshot) ?: throw WorkspaceException(WorkspaceError.CHECK_REQUIRED)
        workspaceCheck(check.level == CheckLevel.PASS || check.level == CheckLevel.WARN, WorkspaceError.CHECK_REQUIRED)
        workspaceCheck(id !in testing, WorkspaceError.RUN_IN_PROGRESS)
        val manifest = snapshot.manifest ?: throw WorkspaceException(WorkspaceError.INVALID_MANIFEST)
        val trials = disk.trials(check.index)
        workspaceCheck(candidate != null || retireSuites.isEmpty() && exemptions.isEmpty(), WorkspaceError.INVALID_MANIFEST)
        if (privateTest != null) {
            workspaceCheck(candidate == null && privateTest.cases.size == 1 && DraftToolTests.valid(privateTest.cases),
                WorkspaceError.INVALID_MANIFEST)
            workspaceCheck(coverage(check, agent.epoch).sections["tool:${privateTest.tool}"] == "PASS", WorkspaceError.TEST_REQUIRED)
        } else if (candidate == null) workspaceCheck(manifest.frontend != null, WorkspaceError.INVALID_MANIFEST)
        else {
            workspaceCheck(candidate == check.index.id, WorkspaceError.CONTENT_CHANGED)
            workspaceCheck(trials.none { it.state == "assertion_failed" }, WorkspaceError.TEST_REQUIRED)
        }
        val previous = snapshot.meta.baseAppId?.let { base ->
            installed(base)?.dir?.let(disk::manifest) ?: throw WorkspaceException(WorkspaceError.BASE_CHANGED)
        }
        privateTest?.let { it.access.check(manifest, it.tool, previous) }
        val installCoverage = if (candidate != null) coverage(check, agent.epoch) else null
        if (reviewRef != null) {
            workspaceCheck(installCoverage?.reviewRef(check.index.id) == reviewRef &&
                retireSuites.isEmpty() && exemptions.isEmpty(), WorkspaceError.TEST_REQUIRED)
        }
        val retired = if (reviewRef == null) retireSuites else checkNotNull(installCoverage).missingSuites
        val exempt = if (reviewRef == null) exemptions else checkNotNull(installCoverage).missingScenarios
        val request = WorkspaceReview(task(id), agent.epoch, nowMs() + DECISION_TTL_MS,
            candidate != null, check, manifest, previous, requester = agent.owner,
            changes = installCoverage?.forInstall(retired, exempt).orEmpty(),
            retireSuites = retired.toSet(), exemptions = exempt.toSet(),
            evidence = installCoverage?.evidence.orEmpty(),
            differences = installCoverage?.differences.orEmpty(),
            obsoleteHints = installCoverage?.obsoleteHints.orEmpty(),
            trials = trials, simulated = runs.values.map { it.report }
                .filter { it.candidate == check.index.id && it.simulated }
                .map { if (it.frontend) "frontend" else it.tool }.toSet(),
            runs = testIds(check.index, agent.epoch), privateTest = privateTest)
        if (privateTest != null) disk.checkTrialCapacity(request)
        val old = reviewQueue.value[id]
        if (old != null && old.epoch == agent.epoch && old.expires > nowMs() && old.task == request.task) {
            // An identical request from a second chat may observe the pending review, never retarget it.
            workspaceCheck(request.copy(id = old.id, expires = old.expires, requester = old.requester) == old,
                WorkspaceError.REVIEW_REQUIRED)
            return@locked old
        }
        agent.check()
        reviewQueue.value += id to request
        request
    }

    suspend fun lastReview(id: String, agent: WorkspaceRequest) = locked {
        agent.check()
        val pending = reviewQueue.value[id]?.takeIf {
            it.task.owner.assistant == agent.owner.assistant && it.epoch == agent.epoch
        }
        val last = disk.review(id)?.takeIf { it.owner.assistant == agent.owner.assistant }
        if (pending == null) last else pending.receipt(when {
            pending.expires <= nowMs() -> "expired"
            pending.install && last?.request == pending.id && last.state == "interrupted" -> "awaiting_data_decision"
            else -> "pending"
        })
    }

    private fun finishReview(review: WorkspaceReview, state: String, availability: String? = null) {
        if (reviewQueue.value[review.draft] == review) {
            reviewQueue.value -= review.draft
            val now = nowMs()
            disk.record(review.receipt(state, availability).copy(completedAtMs = now))
            notifyDecision(DevelopmentNotice(review.requester, review.epoch, review.id, review.operation, state,
                now, review.index.rev, availability))
        }
    }

    suspend fun decline(review: WorkspaceReview) = locked {
        if (reviewQueue.value[review.draft] != review || review.draft in testing) return@locked
        val state = if (review.expires <= nowMs()) "expired" else "declined"
        if (review.privateTest != null) disk.recordTrial(review, state)
        finishReview(review, state)
    }

    private suspend fun verifyReview(review: WorkspaceReview, permitted: () -> Boolean): WorkspaceSnapshot {
        val id = review.draft
        workspaceCheck(reviewQueue.value[id] == review && review.expires > nowMs() && permitted(), WorkspaceError.DENIED)
        val agent = WorkspaceRequest(review.task.owner, "review", review.id, review.epoch, permitted)
        val snapshot = authorized(id, agent)
        workspaceCheck(task(id) == review.task && candidates.current(snapshot) == review.checked &&
            testIds(review.index, review.epoch) == review.runs, WorkspaceError.CONTENT_CHANGED)
        workspaceCheck(id !in testing, WorkspaceError.RUN_IN_PROGRESS)
        return snapshot
    }

    /** Feedback belongs to a viewed, unchanged preview in its original conversation. */
    suspend fun canGiveFeedback(review: WorkspaceReview, permitted: () -> Boolean): Boolean = locked {
        val id = review.draft
        if (review.install || review.privateTest != null || !permitted() ||
            id in reviewQueue.value || id in testing || disk.task(id) != review.task ||
            disk.active(review.task.owner) != id) return@locked false
        val receipt = disk.review(id)
        if (receipt?.request != review.id || receipt.state != "viewed") return@locked false
        val current = authorized(id, WorkspaceRequest(review.task.owner, "feedback", review.id, review.epoch, permitted))
        candidates.current(current)?.index == review.index && permitted()
    }

    fun resumePreview(review: WorkspaceReview, permitted: () -> Boolean): Boolean =
        !review.install && review.privateTest == null && reviewQueue.value[review.draft] === review &&
            review.expires > nowMs() && permitted() && pageEngine?.resumePreview(review.index.id) == true

    /** User gestures only. Keep the checked copy alive during preview, without holding the writer lock. */
    suspend fun preview(review: WorkspaceReview, permitted: () -> Boolean) = withContext(Dispatchers.IO) {
        val page = pageEngine ?: throw WorkspaceException(WorkspaceError.RUNTIME_UNAVAILABLE)
        val id = review.draft
        var lease: FrozenCandidate? = null
        var viewed = false
        try {
            locked {
                workspaceCheck(!review.install && review.privateTest == null, WorkspaceError.DENIED)
                val snapshot = verifyReview(review, permitted)
                lease = candidates.acquire(snapshot)
                testing.add(id)
            }
            val ctx = currentCoroutineContext()
            DraftPageTests.preview(checkNotNull(lease), page) {
                ctx.ensureActive()
                workspaceCheck(permitted() && reviewQueue.value[id] == review && review.expires > nowMs() &&
                    disk.task(id) == review.task && disk.active(review.task.owner) == id, WorkspaceError.DENIED)
                clean(id)
            }
            viewed = true
        } finally {
            lease?.let { held -> withContext(NonCancellable) { locked {
                testing.remove(id)
                candidates.release(held.index)
                finishReview(review, if (viewed) "viewed" else "interrupted")
            } } }
        }
    }

    /** Sensitive trials never feed their values into reports, regression files, or the installer. */
    suspend fun privateTrial(
        review: WorkspaceReview, session: PrivateTestSession, permitted: () -> Boolean,
    ): String = withContext(Dispatchers.IO) {
        val trial = checkNotNull(review.privateTest)
        val runtime = engine ?: throw WorkspaceException(WorkspaceError.RUNTIME_UNAVAILABLE)
        val id = review.draft
        var lease: FrozenCandidate? = null
        var source: ExtensionUse.Lease? = null
        var state = "interrupted"
        try {
            locked {
                // Keep the approved base package stable between verifyBase and projecting its data.
                if (trial.access.collection != null) source = ExtensionUse.read(review.index.appId)
                    ?: throw WorkspaceException(WorkspaceError.BASE_CHANGED)
                val snapshot = verifyReview(review, permitted)
                workspaceCheck(trial == session.request, WorkspaceError.DENIED)
                workspaceCheck(disk.trials(review.index) == review.trials, WorkspaceError.CONTENT_CHANGED)
                session.consent.consume(review.id, trial.access)
                disk.recordTrial(review, "interrupted")
                disk.record(review.receipt("interrupted"))
                lease = candidates.acquire(snapshot)
                testing.add(id)
            }
            val ctx = currentCoroutineContext()
            val report = DraftToolTests.run(checkNotNull(lease), trial.tool, trial.cases, runtime, authorize = {
                ctx.ensureActive()
                workspaceCheck(permitted() && reviewQueue.value[id] == review && review.expires > nowMs() &&
                    disk.task(id) == review.task && disk.active(review.task.owner) == id, WorkspaceError.DENIED)
                clean(id)
            }, privateTest = session)
            state = when {
                !session.verified -> if (session.networkOutcomeUnknown) "outcome_unknown" else "unverified"
                report.verifiedCases -> "verified"
                report.result == "FAIL" -> "assertion_failed"
                else -> "interrupted"
            }
            state
        } finally {
            source?.close()
            lease?.let { held -> withContext(NonCancellable) { locked {
                testing.remove(id)
                candidates.release(held.index)
                if (state == "interrupted" && session.attemptedNetwork) state = "outcome_unknown"
                if (reviewQueue.value[id] == review) disk.recordTrial(review, state)
                finishReview(review, state)
            } } }
        }
    }

    /** Caller holds no user dialog here. An incompatible data plan returns to the UI before any swap. */
    suspend fun publish(
        review: WorkspaceReview, acceptWarnings: Boolean, permitted: () -> Boolean,
        acceptedChanges: Set<String> = emptySet(),
        install: suspend (File, InstallGuard) -> String,
    ) = locked {
        val id = review.draft
        workspaceCheck(review.install && (review.checked.level != CheckLevel.WARN || acceptWarnings), WorkspaceError.DENIED)
        workspaceCheck(acceptedChanges == review.acknowledgements.toSet(), WorkspaceError.DENIED)
        var lease: FrozenCandidate? = null
        var attempted = false
        try {
            val snapshot = verifyReview(review, permitted)
            val currentTests = coverage(review.checked, review.epoch)
            workspaceCheck(currentTests.evidence == review.evidence && currentTests.differences == review.differences &&
                currentTests.obsoleteHints == review.obsoleteHints &&
                disk.trials(review.index) == review.trials &&
                review.trials.none { it.state == "assertion_failed" } &&
                currentTests.forInstall(review.retireSuites, review.exemptions) == review.changes, WorkspaceError.TEST_REQUIRED)
            val frozen = candidates.acquire(snapshot)
            lease = frozen
            val ctx = currentCoroutineContext()
            val guard = InstallGuard(frozen.index, authorize = {
                ctx.ensureActive()
                clean(id)
                workspaceCheck(permitted() && review.expires > nowMs(), WorkspaceError.DENIED)
            }, checkBase = {
                verifyBase(snapshot.meta)
                workspaceCheck(disk.tree(disk.dir(id)) == snapshot.tree, WorkspaceError.CONTENT_CHANGED)
            })
            guard.authorize()
            disk.record(review.receipt("outcome_unknown"))
            attempted = true
            val availability = try {
                install(frozen.dir, guard)
            } catch (decision: DataUpgradeRequired) {
                disk.record(review.receipt("interrupted"))
                throw decision
            } catch (failure: Exception) {
                // A callback can fail after the package transaction. Never suggest a blind retry.
                val prior = review.index.baseFingerprint
                val unchanged = runCatching {
                    val actual = installed(review.index.appId)
                    if (actual == null) prior == null else fingerprint(review.index.appId, actual) == prior
                }.getOrDefault(false)
                val state = when {
                    !unchanged || failure is kotlinx.coroutines.CancellationException -> "outcome_unknown"
                    review.expires <= nowMs() -> "expired"
                    !permitted() -> "revoked"
                    else -> "failed"
                }
                finishReview(review, state)
                throw failure
            }
            finishReview(review, "installed", availability)
            removeDraft(id)
            availability
        } catch (failure: Exception) {
            if (!attempted && reviewQueue.value[id] == review) {
                val outcome = when {
                    review.expires <= nowMs() -> "expired"
                    !permitted() -> "revoked"
                    failure is WorkspaceException -> "invalidated"
                    else -> "failed"
                }
                finishReview(review, outcome)
            }
            throw failure
        } finally {
            lease?.let { candidates.release(it.index) }
        }
    }

    val supportsTests get() = engine != null

    private data class RecordedRun(val draft: String, val input: String, val report: ToolRun)
    private val runs = linkedMapOf<String, RecordedRun>()
    private val testing = mutableSetOf<String>()

    /** The archive stores a scoped proof, never the inputs. No private trials or network replay. */
    private fun replayKey(id: String, agent: WorkspaceRequest, runId: String, suite: String, fingerprint: String) =
        disk.comparison(id)(workspaceKey("test-replay", task(id).taskId, agent.owner.assistant,
            agent.owner.conversation, agent.epoch.toString(), runId, suite, fingerprint))

    private fun WorkspaceSnapshot.offlineOnly() = manifest?.let { pkg ->
        ExtensionPermissions.NETWORK_REQUEST !in pkg.permissions &&
            pkg.tools.none { ExtensionPermissions.NETWORK_REQUEST in it.permissions }
    } == true

    // Offer only the latest plan per suite, never a superseded failure or a plan already run on this candidate.
    suspend fun rerunOptions(id: String, rev: Long, agent: WorkspaceRequest): List<ToolRun> = locked {
        val current = authorized(id, agent)
        current.expect(rev)
        if (!current.offlineOnly()) return@locked emptyList()
        val candidate = candidates.current(current)?.takeIf { it.level == CheckLevel.PASS || it.level == CheckLevel.WARN }
        val live = candidate?.let { reportsFor(it.index, agent.epoch).map { run -> run.suite }.toSet() }.orEmpty()
        val archive = disk.testArchive(id)
        archive.recent.asReversed().map { it.report }.distinctBy { it.suite }
            .filterNot { it.suite in live }
            .mapNotNull { last -> last.replayOrigin?.let { archive.find(it)?.report } ?: last }
            .filter { it.replayKey != null && it.replayKey == replayKey(id, agent, it.runId, it.suite, it.fingerprint) }
            .take(12)
    }

    private fun verifyTestSpec(
        id: String, agent: WorkspaceRequest, spec: TestSpec, manifest: ExtensionManifest,
        archive: WorkspaceTestArchive? = null,
    ) {
        // A mixed test runs the page first. Resolve every target before starting it or
        // invalidating an open review, even for a single group.
        if (spec.toolId != null && manifest.tools.none { it.toolId == spec.toolId }) {
            throw WorkspaceException(WorkspaceError.NOT_FOUND, testField = "tool_id")
        }
        if (spec.steps != null && manifest.frontend == null) {
            throw WorkspaceException(WorkspaceError.NOT_FOUND, testField = "steps")
        }
        if (spec.rerunId == null && spec.suiteId == null) return
        val prior = archive ?: disk.testArchive(id)
        spec.rerunId?.let { runId ->
            val original = prior.find(runId)?.report
            if (original?.replayKey == null ||
                original.replayKey != replayKey(id, agent, runId, spec.suite, spec.fingerprint)) {
                throw WorkspaceException(WorkspaceError.NOT_FOUND, testField = "rerun_id")
            }
        }
        spec.suiteId?.let { suite ->
            if (suite !in prior.required) throw WorkspaceException(WorkspaceError.NOT_FOUND, testField = "suite_id")
            prior.failures[suite]?.report?.let { old ->
                if (old.tool != spec.toolId.orEmpty() || old.frontend != (spec.steps != null)) {
                    throw WorkspaceException(WorkspaceError.INVALID_MANIFEST, testField = "suite_id")
                }
            }
        }
    }

    // A bad later reference must not launch any of the earlier cases. Each execution still
    // checks its own revision, task, proof and live review under the lock after preflight.
    suspend fun checkBatch(id: String, rev: Long, agent: WorkspaceRequest, specs: List<TestSpec>) = locked {
        val current = authorized(id, agent)
        current.expect(rev)
        workspaceCheck(current.offlineOnly(), WorkspaceError.DENIED)
        val manifest = checkNotNull(current.manifest)
        val archive = disk.testArchive(id)
        specs.forEachIndexed { index, spec ->
            try {
                workspaceCheck(spec.synthetic == null, WorkspaceError.DENIED)
                verifyTestSpec(id, agent, spec, manifest, archive)
            } catch (e: WorkspaceException) {
                throw WorkspaceException(e.code, suiteNumber = index + 1, testField = e.testField)
            }
        }
    }

    suspend fun testTool(
        id: String, rev: Long, toolId: String?, cases: JsonArray?, agent: WorkspaceRequest, steps: JsonArray? = null,
        suiteId: String? = null, synthetic: JsonObject? = null, rerunId: String? = null, offlineBatch: Boolean = false,
    ): ToolRun =
        withContext(Dispatchers.IO) {
            val runtime = engine ?: throw WorkspaceException(WorkspaceError.RUNTIME_UNAVAILABLE)
            workspaceCheck(synthetic == null || steps == null, WorkspaceError.INVALID_MANIFEST)
            val spec = TestSpec(toolId, cases, steps, suiteId, synthetic, rerunId)
            val fingerprint = spec.fingerprint
            val suite = spec.suite
            val input = workspaceKey(id, rev.toString(), suite, fingerprint, rerunId.orEmpty())
            var lease: FrozenCandidate? = null
            try {
                val target = locked {
                    val snapshot = authorized(id, agent)
                    snapshot.expect(rev)
                    workspaceCheck(disk.receipt(agent) == null, WorkspaceError.INVOCATION_CONFLICT)
                    runs[agent.invocation]?.let {
                        workspaceCheck(it.input == input, WorkspaceError.INVOCATION_CONFLICT)
                        return@locked null
                    }
                    workspaceCheck(id !in testing, WorkspaceError.RUN_IN_PROGRESS)
                    if (offlineBatch || rerunId != null) {
                        workspaceCheck(snapshot.offlineOnly() && synthetic == null, WorkspaceError.DENIED)
                    }
                    val manifest = snapshot.manifest ?: throw WorkspaceException(WorkspaceError.CHECK_REQUIRED)
                    verifyTestSpec(id, agent, spec, manifest)
                    if (offlineBatch || rerunId != null) {
                        val pending = reviewQueue.value[id]
                        workspaceCheck(pending == null || pending.expires <= nowMs() || pending.epoch != agent.epoch ||
                            pending.task != task(id), WorkspaceError.REVIEW_REQUIRED)
                    }
                    lease = candidates.acquire(snapshot)
                    offlineTests.start(id, suite)
                    reviewQueue.value -= id
                    testing.add(id)
                    task(id)
                }
                if (target == null) return@withContext locked {
                    authorized(id, agent).expect(rev)
                    runs[agent.invocation]?.report ?: throw WorkspaceException(WorkspaceError.CHECK_REQUIRED)
                }
                val held = checkNotNull(lease)
                val ctx = currentCoroutineContext()
                val authorize = {
                    ctx.ensureActive()
                    agent.check()
                    clean(id)
                    workspaceCheck(disk.task(id) == target && disk.active(agent.owner) == id, WorkspaceError.DENIED)
                }
                val outcome = if (steps == null) {
                    DraftToolTests.run(held, checkNotNull(toolId), checkNotNull(cases), runtime, authorize = authorize,
                        synthetic = synthetic)
                } else {
                    val page = pageEngine ?: throw WorkspaceException(WorkspaceError.RUNTIME_UNAVAILABLE)
                    DraftPageTests.run(held, steps, page, authorize, toolId, cases, runtime)
                }
                locked {
                    val current = authorized(id, agent)
                    current.expect(rev)
                    val checked = candidates.current(current)
                    workspaceCheck(task(id) == target && checked?.index == held.index, WorkspaceError.CONTENT_CHANGED)
                    val before = coverage(checkNotNull(checked), agent.epoch)
                    val manifest = checkNotNull(current.manifest)
                    val report = outcome.copy(suite = suite, fingerprint = fingerprint,
                        replayKey = if (synthetic == null && current.offlineOnly() && rerunId == null)
                            replayKey(id, agent, outcome.runId, suite, fingerprint) else null,
                        replayOrigin = rerunId,
                        comparison = compareInputs(cases, steps, synthetic, disk.comparison(id)))
                    val archive = disk.testArchive(id).append(rev, report)
                    disk.saveTestArchive(id, archive)
                    if (suite !in archive.required) {
                        offlineTests.remember(held.index, target, agent.epoch, manifest, report)
                    }
                    runs[agent.invocation] = RecordedRun(id, input, report)
                    // Keep memory bounded even when an agent repeatedly exercises one candidate.
                    // Archived records are for inspection only. Eviction can never turn a failure into PASS.
                    if (runs.size > 512) runs.remove(runs.keys.first())
                    val after = coverage(checked, agent.epoch)
                    val feedback = report.copy(delta = CoverageDelta(
                        before.missingScenarios - after.missingScenarios, after.missingScenarios, after.missingSuites.size,
                    ))
                    runs[agent.invocation] = RecordedRun(id, input, feedback)
                    feedback
                }
            } finally {
                lease?.let { held -> withContext(NonCancellable) {
                    locked { testing.remove(id); candidates.release(held.index) }
                } }
            }
        }

    suspend fun report(id: String, run: String, agent: WorkspaceRequest): Pair<Long, ToolRun> = locked {
        val current = authorized(id, agent)
        val index = candidates.current(current)?.index
        val result = runs.values.singleOrNull {
            it.draft == id && it.report.runId == run && it.report.candidate == index?.id
        }
        if (result != null) return@locked current.rev to result.report
        val old = disk.testArchive(id).find(run) ?: throw WorkspaceException(WorkspaceError.NOT_FOUND)
        old.rev to old.report
    }

    private val sources = mutableMapOf<String, AssetSource>()

    private fun task(id: String) = disk.task(id) ?: throw WorkspaceException(WorkspaceError.DENIED)
    private fun invalidate(id: String, keepOfflineTests: Boolean = false) {
        if (!keepOfflineTests) offlineTests.forget(id)
        pending.value -= id
        reviewQueue.value -= id
        runs.values.removeAll { it.draft == id }
        candidates.invalidate(id)
    }

    suspend fun browse(id: String, agent: WorkspaceRequest, path: String?, query: String?, cursor: String?) =
        locked {
            val snapshot = authorized(id, agent)
            WorkspaceBrowser(snapshot, task(id).taskId) { disk.file(disk.dir(id), it) }
                .browse(path, query, cursor).also { agent.check() }
        }

    suspend fun readPage(
        id: String, agent: WorkspaceRequest, path: String, start: Int, end: Int?, cursor: String?,
    ) = locked {
        val snapshot = authorized(id, agent)
        WorkspaceBrowser(snapshot, task(id).taskId) { disk.file(disk.dir(id), it) }
            .read(path, start, end, cursor).also { agent.check() }
    }

    /** Append a bounded fragment to an existing text file. Never synthesize a newline or replace a prefix. */
    suspend fun append(
        id: String, path: String, expectedRev: Long, fragment: String, agent: WorkspaceRequest,
    ) = locked {
        val current = authorized(id, agent)
        val input = workspaceKey("append", id, path, expectedRev.toString(), fragment)
        replay(agent, input)?.let { current.expect(it.rev); return@locked current }
        current.expect(expectedRev)
        workspaceCheck(path != "manifest.json" && fragment.isNotEmpty(), WorkspaceError.INVALID_PATH)
        workspaceCheck(path in current.tree, WorkspaceError.NOT_FOUND)
        val size = fragment.encodeToByteArray(throwOnInvalidSequence = true).size
        workspaceCheck(size <= AGENT_TEXT_BYTES, WorkspaceError.QUOTA_EXCEEDED)
        val text = disk.file(disk.dir(id), path).workspaceText() ?: throw WorkspaceException(WorkspaceError.NOT_TEXT)
        mutate(id, path, text + fragment, expectedRev, agent, false, current, input)
    }

    suspend fun patch(
        id: String, path: String, expectedRev: Long, old: String, replacement: String, agent: WorkspaceRequest,
    ) = locked {
        val current = authorized(id, agent)
        val input = workspaceKey("patch", id, path, expectedRev.toString(), old, replacement)
        replay(agent, input)?.let { current.expect(it.rev); return@locked current }
        current.expect(expectedRev)
        workspaceCheck(path in current.tree, WorkspaceError.NOT_FOUND)
        workspaceCheck(old.isNotEmpty() && old.encodeToByteArray().size <= AGENT_TEXT_BYTES &&
            replacement.encodeToByteArray().size <= AGENT_TEXT_BYTES, WorkspaceError.QUOTA_EXCEEDED)
        val text = disk.file(disk.dir(id), path).workspaceText() ?: throw WorkspaceException(WorkspaceError.NOT_TEXT)
        val index = text.indexOf(old)
        if (index < 0 || text.indexOf(old, index + 1) >= 0) {
            throw WorkspaceException(WorkspaceError.NO_UNIQUE_MATCH, ambiguousMatch = index >= 0)
        }
        val next = text.replaceRange(index, index + old.length, replacement)
        mutate(id, path, next, expectedRev, agent, false, current, input)
    }

    /** Capture the actual receiving task before opening a host picker. No model-supplied URI. */
    suspend fun assetTarget(id: String, assistant: String, rev: Long): WorkspaceTask = locked {
        val target = task(id)
        workspaceCheck(target.owner.assistant == assistant && disk.active(target.owner) == id, WorkspaceError.DENIED)
        val snapshot = load(id)
        snapshot.expect(rev)
        clean(id)
        workspaceCheck(target.rev == rev && snapshot.meta.fileDigest == target.digest, WorkspaceError.DENIED)
        target
    }

    suspend fun offerAsset(
        target: WorkspaceTask, epoch: Long, currentEpoch: () -> Long?,
        expected: WorkspaceFile? = null, label: String = "", source: () -> java.io.InputStream,
    ): String {
        workspaceCheck(validAssetLabel(label), WorkspaceError.INVALID_SOURCE)
        fun valid() = workspaceCheck(currentEpoch() == epoch, WorkspaceError.DENIED)
        valid()
        workspaceCheck(target == assetTarget(target.draft, target.owner.assistant, target.rev), WorkspaceError.DENIED)
        valid()
        val info = withContext(Dispatchers.IO) {
            valid()
            val tmp = disk.stageFile(PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES, source)
            try {
                tmp.fileInfo().also { workspaceCheck(expected == null || expected == it, WorkspaceError.CONTENT_CHANGED) }
            } finally { tmp.delete() }
        }
        return locked {
            valid()
            val id = target.draft
            workspaceCheck(target == task(id) && disk.active(target.owner) == id, WorkspaceError.DENIED)
            clean(id)
            val current = load(id)
            current.expect(target.rev)
            workspaceCheck(current.meta.fileDigest == target.digest, WorkspaceError.CONTENT_CHANGED)
            val now = nowMs()
            sources.values.removeAll { it.expires <= now }
            workspaceCheck(sources.size < 32, WorkspaceError.QUOTA_EXCEEDED)
            val asset = AssetSource(target.taskId, target.owner, epoch, info, now + DECISION_TTL_MS,
                source, label = label)
            workspaceCheck(sources.values.none { it.alias == asset.alias }, WorkspaceError.INVALID_SOURCE)
            valid()
            sources[asset.ref] = asset
            asset.ref
        }
    }

    private fun available(id: String, agent: WorkspaceRequest): List<AssetSource> {
        val current = task(id)
        val now = nowMs()
        sources.values.removeAll { it.expires <= now }
        return sources.values.filter { it.matches(current, agent.epoch, now) }
    }

    suspend fun status(id: String, agent: WorkspaceRequest) = locked {
        val current = authorized(id, agent)
        val checked = candidates.current(current)
        val runnable = checked?.takeIf { it.level == CheckLevel.PASS || it.level == CheckLevel.WARN }
        val tests = runnable?.let { coverage(it, agent.epoch) } ?: disk.testArchive(id).pending()
        val trials = checked?.let { disk.trials(it.index) }.orEmpty()
        WorkspaceStatus(current, available(id, agent), checked,
            tests?.copy(pendingTrials = trials.any { it.needsReview }), trials)
    }

    private fun coverage(checked: CandidateResult, epoch: Long): TestCoverage {
        val reports = reportsFor(checked.index, epoch)
        val dir = disk.dir(checked.index.draft)
        val manifest = disk.manifest(dir) ?: throw WorkspaceException(WorkspaceError.INVALID_MANIFEST)
        val tools = ManifestValidator.resolveTools(manifest) { path ->
            disk.file(dir, path).workspaceText()?.let { JsonInstant.parseToJsonElement(it) as? JsonObject }
        }
        return testCoverage(checked, manifest, tools, reports, disk.testArchive(checked.index.draft))
    }

    suspend fun changeFile(
        id: String, action: FileAction, path: String, expectedRev: Long, agent: WorkspaceRequest,
        to: String? = null, sourceRef: String? = null,
    ) = locked {
        val current = authorized(id, agent)
        val input = workspaceKey(action.name, id, path, expectedRev.toString(), to.orEmpty(), sourceRef.orEmpty())
        replay(agent, input)?.let { current.expect(it.rev); return@locked current }
        current.expect(expectedRev)
        val dir = disk.dir(id)
        val file = disk.file(dir, path)
        val old = current.tree[path]
        workspaceCheck(path != "manifest.json" && to != "manifest.json", WorkspaceError.INVALID_PATH)
        if (action != FileAction.ASSET) workspaceCheck(old != null, WorkspaceError.NOT_FOUND)
        val transfer = action == FileAction.MOVE || action == FileAction.COPY
        workspaceCheck(transfer == (to != null) && (action == FileAction.ASSET) == (sourceRef != null),
            WorkspaceError.INVALID_PATH)
        if (to != null) {
            workspaceCheck(to !in current.tree && !disk.file(dir, to).exists(), WorkspaceError.INVALID_PATH)
        }
        val tree = current.tree.toMutableMap()
        val source = if (action == FileAction.ASSET) available(id, agent).find { it.ref == sourceRef }
            ?: throw WorkspaceException(WorkspaceError.INVALID_SOURCE) else null
        when (action) {
            FileAction.ASSET -> tree[path] = checkNotNull(source).file
            FileAction.DELETE -> tree.remove(path)
            FileAction.COPY, FileAction.MOVE -> {
                if (action == FileAction.MOVE) tree.remove(path)
                tree[checkNotNull(to)] = checkNotNull(old)
            }
        }
        tree.checkLimits()
        if (tree == current.tree) {
            agent.check()
            disk.record(WorkspaceReceipt(agent.invocation, input, id, current.rev))
            return@locked current
        }
        // 信任草稿内的删除/覆盖直接放行（2026-12-26 仓库决定）：能走到这里说明归属主助手已通过
        // authorized 校验，逐文件确认不再需要；幂等回执与修订校验保持不变。
        val next = current.meta.copy(rev = current.rev + 1, fileDigest = tree.digest(),
            lastValidation = null, updatedAt = nowMs())
        val staged = when (action) {
            FileAction.ASSET -> disk.stageFile(checkNotNull(source).file.size, source.source)
            FileAction.COPY -> disk.stageFile(checkNotNull(old).size) { file.inputStream() }
            else -> null
        }
        try {
            val target = to ?: path
            if (staged != null) workspaceCheck(staged.fileInfo() == tree[target], WorkspaceError.CONTENT_CHANGED)
            if (source != null) workspaceCheck(source.expires > nowMs(), WorkspaceError.INVALID_SOURCE)
            workspaceCheck(disk.tree(dir) == current.tree, WorkspaceError.CONTENT_CHANGED)
            commit(id, current.meta.fileDigest, next, agent, input, target, staged = staged,
                moveFrom = if (action == FileAction.MOVE) path else null)
            if (sourceRef != null) sources.remove(sourceRef)
            WorkspaceSnapshot(id, next, tree, current.manifest)
        } finally { staged?.delete() }
    }

    companion object {
        const val DECISION_TTL_MS = 10 * 60 * 1000L
        const val AGENT_TEXT_BYTES = 8192
    }
}
