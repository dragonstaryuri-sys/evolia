package me.rerere.rikkahub.data.extensions

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.common.JsonInstantPretty
import me.rerere.rikkahub.data.extensions.ExtensionCreator.WorkspaceMeta
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.text.Normalizer
import java.util.Base64
import java.util.UUID

internal enum class WorkspaceError {
    DENIED, NOT_FOUND, INVALID_PATH, INVALID_MANIFEST, BASE_CHANGED, REV_CONFLICT, EDITOR_BUSY,
    TAKEOVER_REQUIRED, RECOVERY_REQUIRED, QUOTA_EXCEEDED, INVOCATION_CONFLICT, NOT_TEXT, IO_ERROR,
    TAKEOVER_BUSY, AMBIGUOUS_TARGET,
    CHECK_REQUIRED, TEST_REQUIRED, REVIEW_REQUIRED, RUNTIME_UNAVAILABLE, RUN_IN_PROGRESS,
    INVALID_CURSOR, NO_UNIQUE_MATCH, INVALID_SOURCE, CONTENT_CHANGED,
}

internal class WorkspaceException(
    val code: WorkspaceError,
    val currentRev: Long? = null,
    val requestId: String? = null,
    val suiteNumber: Int? = null,
    // Host-defined field name only. Never attach the supplied identifier or input.
    val testField: String? = null,
    val ambiguousMatch: Boolean? = null,
    val manifestIssue: ManifestFieldIssue? = null,
) : IllegalStateException(code.name)

internal fun workspaceCheck(value: Boolean, error: WorkspaceError, rev: Long? = null) {
    if (!value) throw WorkspaceException(error, rev)
}

internal fun workspaceKey(vararg values: String): String {
    // Length framing keeps path, identity and payload boundaries unambiguous.
    val bytes = values.joinToString("") { "${it.length}:$it" }.encodeToByteArray()
    return Base64.getUrlEncoder().withoutPadding().encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
    )
}

@Serializable
internal data class WorkspaceOwner(val assistant: String, val conversation: String)

internal class WorkspaceRequest(
    val owner: WorkspaceOwner,
    turnId: String,
    callId: String,
    val epoch: Long,
    val permitted: () -> Boolean,
) {
    init {
        workspaceCheck(turnId.isNotBlank() && callId.isNotBlank(), WorkspaceError.DENIED)
    }
    val invocation = workspaceKey(owner.assistant, owner.conversation, turnId, callId)
    fun check() = workspaceCheck(permitted(), WorkspaceError.DENIED)

    // Each item in a validated offline test batch has its own retry identity.
    fun testItem(index: Int) = WorkspaceRequest(owner, "test:$invocation", index.toString(), epoch, permitted)
}

@Serializable
internal data class WorkspaceTask(
    val owner: WorkspaceOwner, val draft: String, val rev: Long, val digest: String,
    val taskId: String = UUID.randomUUID().toString(),
)

@Serializable
internal data class WorkspaceReceipt(val invocation: String, val input: String, val draft: String, val rev: Long)

/** Status only. No owner names, source paths, export destination or reusable authorization. */
@Serializable
internal data class HostDecisionReceipt(val request: String, val state: String, val expires: Long)

@Serializable
internal data class WorkspaceIntent(
    val draft: String,
    val before: String?,
    val next: WorkspaceMeta,
    val task: WorkspaceTask?,
    val receipt: WorkspaceReceipt?,
)

@Serializable
internal data class WorkspaceFile(val size: Long, val hash: String)
internal typealias WorkspaceTree = Map<String, WorkspaceFile>

internal fun WorkspaceTree.digest(): String = workspaceKey(*toSortedMap().map { (path, file) ->
    workspaceKey(path, file.size.toString(), file.hash)
}.toTypedArray())

internal fun WorkspaceTree.checkLimits() {
    workspaceCheck(size <= PackageLimits.MAX_FILE_COUNT &&
        values.all { it.size <= PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES } &&
        values.sumOf { it.size } <= PackageLimits.MAX_UNCOMPRESSED_SIZE_BYTES, WorkspaceError.QUOTA_EXCEEDED)
    val names = HashSet<String>()
    keys.forEach { path ->
        workspaceCheck(names.add(Normalizer.normalize(path, Normalizer.Form.NFC).lowercase()), WorkspaceError.INVALID_PATH)
    }
}

/** All calls are made under WorkspaceService's lock. Only workspace.json is stored with the source. */
internal class WorkspaceDisk(
    val root: File,
    private val local: File,
    private val checkpoint: (String) -> Unit,
) {
    private val metaName = ExtensionCreator.WORKSPACE_META_FILE

    fun dir(id: String): File {
        workspaceCheck(id.matches(Regex("[a-zA-Z0-9_-]{1,64}")), WorkspaceError.INVALID_PATH)
        val dir = File(root, id)
        root.parentFile?.let(::rejectLink)
        rejectLink(root)
        rejectLink(dir)
        return dir
    }

    private fun rejectLink(file: File) {
        workspaceCheck(!Files.isSymbolicLink(file.toPath()), WorkspaceError.INVALID_PATH)
    }

    fun file(dir: File, path: String): File {
        rejectLink(dir)
        workspaceCheck(ManifestValidator.isSafeRelativePath(path), WorkspaceError.INVALID_PATH)
        var current = dir
        for (segment in path.split('/')) {
            workspaceCheck(!segment.equals(metaName, true) && !segment.startsWith(".evolia-", true),
                WorkspaceError.INVALID_PATH)
            current = File(current, segment)
            rejectLink(current)
            if (current.exists()) {
                workspaceCheck(if (current == File(dir, path)) Files.isRegularFile(current.toPath(), NOFOLLOW_LINKS)
                    else current.isDirectory, WorkspaceError.INVALID_PATH)
            }
        }
        workspaceCheck(current.canonicalFile == File(dir.canonicalFile, path), WorkspaceError.INVALID_PATH)
        return current
    }

    fun tree(dir: File): WorkspaceTree = packageTree(dir, allowMetadata = true)

    private inline fun <reified T> read(file: File): T? {
        rejectLink(file)
        if (!file.exists()) return null
        workspaceCheck(file.isFile && file.length() <= PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES,
            WorkspaceError.RECOVERY_REQUIRED)
        return try {
            JsonInstant.decodeFromString<T>(file.readText())
        } catch (_: IllegalArgumentException) {
            throw WorkspaceException(WorkspaceError.RECOVERY_REQUIRED)
        }
    }

    fun meta(dir: File): WorkspaceMeta? = read<WorkspaceMeta>(File(dir, metaName))?.also {
        workspaceCheck(it.formatVersion in 1..2, WorkspaceError.RECOVERY_REQUIRED)
    }

    fun manifest(dir: File): ExtensionManifest? {
        val f = file(dir, "manifest.json")
        if (!f.isFile || f.length() > PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES) return null
        return try { JsonInstant.decodeFromString<ExtensionManifest>(f.readText()) }
        catch (_: IllegalArgumentException) { null }
    }

    private fun intent(id: String) = File(local, "intents/$id.json")
    fun needsRecovery(id: String) = intent(id).exists()
    private fun taskFile(id: String) = File(local, "tasks/$id.json")
    private fun reviewFile(id: String) = File(local, "reviews/$id.json")
    fun review(id: String): ReviewReceipt? {
        dir(id)
        return read(reviewFile(id))
    }
    fun record(receipt: ReviewReceipt) {
        atomicText(reviewFile(receipt.draft), JsonInstant.encodeToString(receipt))
    }

    private val decisions = File(local, "host-decisions.json")
    fun decision(key: String): HostDecisionReceipt? =
        read<Map<String, HostDecisionReceipt>>(decisions)?.get(key)

    fun recordDecision(key: String, receipt: HostDecisionReceipt) {
        val saved = read<Map<String, HostDecisionReceipt>>(decisions).orEmpty().toMutableMap()
        saved.remove(key)
        while (saved.size >= 128) saved.remove(saved.keys.first())
        saved[key] = receipt
        atomicText(decisions, JsonInstant.encodeToString(saved))
    }

    private fun trialFile(id: String) = File(local, "trials/$id.json")
    private fun trialHistory(id: String) = read<List<TrialEvidence>>(trialFile(id)).orEmpty()

    fun trials(index: CandidateIndex): List<TrialEvidence> {
        val current = task(index.draft) ?: throw WorkspaceException(WorkspaceError.DENIED)
        // An exact package match wins even after editing a different version then reverting.
        return trialHistory(index.draft).groupBy { it.key }.values.map { history ->
            val match = history.lastOrNull { it.content == index.fileDigest || it.candidate == index.id }
            (match ?: history.last()).forCandidate(index, current)
        }
    }

    private fun trialUpdate(review: WorkspaceReview, state: String): List<TrialEvidence>? {
        val next = review.trialEvidence(state)
        val all = trialHistory(review.draft)
        fun matches(entry: TrialEvidence) = entry.key == next.key &&
            (entry.content == next.content || entry.candidate == next.candidate)
        // An interrupted retry, a denial or a new expectation alone cannot retire a failure.
        if (state != "verified" && all.any { matches(it) && it.state == "assertion_failed" }) return null
        val updated = all.filterNot { matches(it) || it.key == next.key && it.failed == null &&
            it.state != "assertion_failed" } + next
        workspaceCheck(updated.size <= 512 && updated.map { it.key }.distinct().size <= 64,
            WorkspaceError.QUOTA_EXCEEDED)
        return updated
    }

    // Do not present a request that could not be declined or recorded.
    fun checkTrialCapacity(review: WorkspaceReview) { trialUpdate(review, "pending") }

    fun recordTrial(review: WorkspaceReview, state: String) {
        val updated = trialUpdate(review, state) ?: return
        atomicText(trialFile(review.draft), JsonInstant.encodeToString(updated))
    }

    fun forgetTrials(id: String) = remove(trialFile(id))

    private fun regressions(id: String) = File(local, "regressions/$id.json")

    // Device-local, never copied to a draft, an export or a model response. Only called under the workspace mutex.
    private val comparisonKey by lazy {
        val file = File(local, "test-comparison.key")
        rejectLink(file)
        if (!file.exists()) {
            val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            atomicText(file, Base64.getEncoder().encodeToString(bytes))
        }
        workspaceCheck(file.isFile && file.length() == 44L, WorkspaceError.RECOVERY_REQUIRED)
        javax.crypto.spec.SecretKeySpec(Base64.getDecoder().decode(file.readText()), "HmacSHA256")
    }

    fun comparison(id: String): (String) -> String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256").apply { init(comparisonKey) }
        return { value ->
            Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal("$id:$value".encodeToByteArray()))
        }
    }

    fun testArchive(id: String): WorkspaceTestArchive {
        val file = regressions(id)
        rejectLink(file)
        if (!file.exists()) return WorkspaceTestArchive()
        workspaceCheck(file.isFile && file.length() <= PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES,
            WorkspaceError.RECOVERY_REQUIRED)
        // Earlier versions persisted just a JSON array of fingerprints. They remain mandatory.
        val legacy = file.bufferedReader().use { reader ->
            var next = reader.read()
            while (next >= 0 && next.toChar().isWhitespace()) next = reader.read()
            next == '['.code
        }
        return if (legacy) WorkspaceTestArchive(required = read<Set<String>>(file).orEmpty())
        else read<WorkspaceTestArchive>(file) ?: throw WorkspaceException(WorkspaceError.RECOVERY_REQUIRED)
    }

    fun saveTestArchive(id: String, archive: WorkspaceTestArchive) {
        val content = JsonInstant.encodeToString(archive)
        workspaceCheck(content.encodeToByteArray().size <= PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES,
            WorkspaceError.QUOTA_EXCEEDED)
        atomicText(regressions(id), content)
    }

    fun forgetSuites(id: String) = remove(regressions(id))
    private fun receiptFile(invocation: String) = File(local, "receipts/$invocation.json")
    private fun pointer(owner: WorkspaceOwner) =
        File(local, "active/${workspaceKey(owner.assistant)}.json")

    // Changes of ownership (including takeover and journal recovery) need not change the file revision.
    val bindingChanges = MutableStateFlow(0L)
    fun task(id: String): WorkspaceTask? = read(taskFile(id))
    fun receipt(agent: WorkspaceRequest): WorkspaceReceipt? = read(receiptFile(agent.invocation))
    fun active(owner: WorkspaceOwner): String? = read<String>(pointer(owner))
    fun activate(task: WorkspaceTask) {
        atomicText(pointer(task.owner), JsonInstant.encodeToString(task.draft))
    }
    fun bind(task: WorkspaceTask) {
        atomicText(taskFile(task.draft), JsonInstant.encodeToString(task))
        bindingChanges.value++
        activate(task)
    }

    private fun remove(file: File) {
        if (file.exists() && !file.delete()) throw IOException()
    }

    fun unbind(id: String) {
        val previous = task(id) ?: return
        if (active(previous.owner) == id) remove(pointer(previous.owner))
        remove(taskFile(id))
        bindingChanges.value++
    }

    fun record(receipt: WorkspaceReceipt) {
        atomicText(receiptFile(receipt.invocation), JsonInstant.encodeToString(receipt))
    }

    private fun stage(id: String) = File(local, "staging/$id")
    fun prepare(id: String): File {
        val staged = stage(id)
        rejectLink(staged.parentFile!!)
        rejectLink(staged)
        if (staged.exists()) {
            // The previous process may have stopped after scaffolding but before recording the intent.
            // Nothing here was ever committed. Never follow links when discarding an orphan.
            workspaceCheck(!intent(id).exists() && !dir(id).exists() && staged.isDirectory,
                WorkspaceError.RECOVERY_REQUIRED)
            Files.walk(staged.toPath()).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) }
            }
        }
        if (!staged.mkdirs()) throw IOException()
        return staged
    }

    private fun atomicText(target: File, text: String, beforeMove: () -> Unit = {}) {
        val tmpRoot = File(local, "tmp").apply { mkdirs() }
        val tmp = File.createTempFile("workspace-", ".part", tmpRoot)
        try {
            tmp.outputStream().use { out ->
                out.write(text.encodeToByteArray())
                out.fd.sync()
            }
            target.parentFile!!.mkdirs()
            beforeMove()
            Files.move(tmp.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }

    /** Never read an unbounded content provider or write its bytes to the active file. */
    fun stageFile(limit: Long, source: () -> InputStream): File {
        val parent = File(local, "tmp").apply { mkdirs() }
        val tmp = File.createTempFile("resource-", ".part", parent)
        var keep = false
        try {
            source().use { stream ->
                tmp.outputStream().use { out ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var size = 0L
                    while (true) {
                        val count = stream.read(buffer)
                        if (count < 0) break
                        size += count
                        workspaceCheck(count > 0 && size <= limit && size <= PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES,
                            WorkspaceError.QUOTA_EXCEEDED)
                        out.write(buffer, 0, count)
                    }
                    out.fd.sync()
                }
            }
            keep = true
            return tmp
        } finally {
            if (!keep) tmp.delete()
        }
    }

    fun saveMeta(dir: File, value: WorkspaceMeta) {
        val target = File(dir, metaName)
        rejectLink(target)
        val original = if (target.exists()) JsonInstant.parseToJsonElement(target.readText()).jsonObject else emptyMap()
        val known = JsonInstant.encodeToJsonElement(WorkspaceMeta.serializer(), value).jsonObject
        atomicText(target, JsonInstantPretty.encodeToString(JsonObject(original + known)))
    }

    /** Intent contains identities and digests only. New file bytes are swapped on the same volume. */
    fun commit(
        change: WorkspaceIntent, path: String?, text: String?, staged: File? = null,
        moveFrom: String? = null, authorize: () -> Unit,
    ) {
        val id = change.draft
        val draft = dir(id)
        val journal = intent(id)
        workspaceCheck(!journal.exists(), WorkspaceError.RECOVERY_REQUIRED)
        authorize()
        if (path == null) checkpoint("prepared")
        atomicText(journal, JsonInstant.encodeToString(change))
        try {
            checkpoint("intent")
            authorize()
            if (path == null) {
                workspaceCheck(!draft.exists(), WorkspaceError.RECOVERY_REQUIRED)
                root.mkdirs()
                Files.move(stage(id).toPath(), draft.toPath(), ATOMIC_MOVE)
            } else {
                val dest = file(draft, path)
                when {
                    moveFrom != null || staged != null -> {
                        val source = staged ?: file(draft, checkNotNull(moveFrom))
                        dest.parentFile!!.mkdirs()
                        if (moveFrom != null) workspaceCheck(!dest.exists(), WorkspaceError.INVALID_PATH)
                        authorize()
                        Files.move(source.toPath(), dest.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                    }
                    text != null -> atomicText(dest, text, authorize)
                    else -> remove(dest)
                }
            }
            checkpoint("files")
            complete(change)
        } catch (failure: Exception) {
            try { recover(id) } catch (recovery: Exception) { failure.addSuppressed(recovery) }
            throw failure
        }
    }

    private fun complete(change: WorkspaceIntent) {
        val dir = dir(change.draft)
        saveMeta(dir, change.next)
        checkpoint("metadata")
        if (change.task != null) bind(change.task) else {
            // 人工编辑器写入不解除助手信任绑定（2026-12-26 仓库决定），而是推进绑定到新修订与摘要，
            // 保证 agent 后续按新 rev 继续工作；未绑定草稿保持未绑定。
            task(change.draft)?.let {
                bind(it.copy(rev = change.next.rev, digest = checkNotNull(change.next.fileDigest)))
            }
        }
        change.receipt?.let { record(it) }
        remove(intent(change.draft))
    }

    fun recover(id: String) {
        val dir = dir(id)
        val journal = intent(id)
        val change = read<WorkspaceIntent>(journal) ?: return
        workspaceCheck(change.draft == id && change.next.fileDigest != null &&
            (change.task == null || change.task.draft == id) &&
            (change.receipt == null || change.receipt.draft == id && change.receipt.invocation.matches(Regex("[A-Za-z0-9_-]{43}"))),
            WorkspaceError.RECOVERY_REQUIRED)
        val actual = if (dir.exists()) tree(dir).digest() else null
        when (actual) {
            change.next.fileDigest -> complete(change)
            change.before -> {
                if (change.before == null) stage(id).deleteRecursively()
                remove(journal)
            }
            else -> throw WorkspaceException(WorkspaceError.RECOVERY_REQUIRED)
        }
    }
}

internal fun packageTree(dir: File, allowMetadata: Boolean = false): WorkspaceTree {
    val metaName = ExtensionCreator.WORKSPACE_META_FILE
    fun rejectLink(file: File) = workspaceCheck(!Files.isSymbolicLink(file.toPath()), WorkspaceError.INVALID_PATH)
    rejectLink(dir)
    workspaceCheck(dir.isDirectory, WorkspaceError.NOT_FOUND)
    val files = sortedMapOf<String, WorkspaceFile>()
    var total = 0L
    fun scan(parent: File) {
        val entries = parent.listFiles() ?: throw WorkspaceException(WorkspaceError.IO_ERROR)
        for (entry in entries) {
            rejectLink(entry)
            val path = entry.relativeTo(dir).invariantSeparatorsPath
            workspaceCheck(ManifestValidator.isSafeRelativePath(path), WorkspaceError.INVALID_PATH)
            if (allowMetadata && path == metaName) {
                workspaceCheck(entry.isFile, WorkspaceError.INVALID_PATH)
                continue
            }
            workspaceCheck(!entry.name.equals(metaName, true) && !entry.name.startsWith(".evolia-", true),
                WorkspaceError.INVALID_PATH)
            if (entry.isDirectory) {
                scan(entry)
                continue
            }
            workspaceCheck(Files.isRegularFile(entry.toPath(), NOFOLLOW_LINKS), WorkspaceError.INVALID_PATH)
            total += entry.length()
            workspaceCheck(files.size < PackageLimits.MAX_FILE_COUNT &&
                entry.length() <= PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES &&
                total <= PackageLimits.MAX_UNCOMPRESSED_SIZE_BYTES, WorkspaceError.QUOTA_EXCEEDED)
            files[path] = WorkspaceFile(entry.length(), ZipPackageReader.sha256(entry))
        }
    }
    scan(dir)
    files.checkLimits()
    return files
}
