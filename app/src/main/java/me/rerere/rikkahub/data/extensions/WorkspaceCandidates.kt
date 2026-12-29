package me.rerere.rikkahub.data.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import me.rerere.rikkahub.data.extensions.runtime.ToolRun
import me.rerere.rikkahub.common.JsonInstant
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

internal data class WorkspaceStatus(
    val snapshot: WorkspaceSnapshot, val assets: List<AssetSource>,
    val checked: CandidateResult?,
    val tests: TestCoverage?, val trials: List<TrialEvidence> = emptyList(),
)

/** Temporary execution data. Never serialized to the workspace or to a test report. */
internal class TestSpec(
    val toolId: String?, val cases: JsonArray?, val steps: JsonArray?, val suiteId: String?,
    val synthetic: JsonObject?, val rerunId: String?,
) {
    // Keep the original fingerprint format for pre-upgrade regression suites.
    val fingerprint = workspaceKey(toolId.orEmpty(), cases.toString(), steps.toString()).let {
        if (synthetic == null) it else workspaceKey(it, synthetic.toString())
    }
    val suite = suiteId ?: fingerprint
}

/** Per-execution feedback. It is neither archived nor accepted as approval evidence. */
internal data class CoverageDelta(
    val satisfied: Set<String>, val missing: Set<String>, val outstandingSuites: Int,
)

internal data class TestCoverage(
    val sections: Map<String, String>,
    val missingSuites: Set<String>,
    val missingScenarios: Set<String>,
    val exemptible: Set<String>,
    val history: Map<String, String>,
    val reviewChanges: List<String>,
    val evidence: Map<String, String>,
    val pendingTrials: Boolean = false,
    val differences: Map<String, Set<CaseChange>> = emptyMap(),
    // Diagnostic only. Archived failures must never supply passing coverage.
    val failures: Map<String, ArchivedRun> = emptyMap(),
    val reused: Map<String, String> = emptyMap(),
    val obsoleteHints: Map<String, String> = emptyMap(),
) {
    private val basics get() = sections.isNotEmpty() && sections.values.all { it == "PASS" }
    // Replacements require approval but are attached automatically. They are not retired suites.
    val canProposeReview get() = basics && exemptible.containsAll(missingScenarios)
    val complete get() = basics && !pendingTrials && missingSuites.isEmpty() &&
        missingScenarios.isEmpty() && reviewChanges.isEmpty()

    // Only large exact lists need a reference. It never suppresses a line of the user review.
    fun reviewRef(candidate: String): String? {
        if (missingSuites.size <= 64 && missingScenarios.size <= 64) return null
        if (!canProposeReview) return null
        return workspaceKey(candidate, missingSuites.sorted().toString(), missingScenarios.sorted().toString())
    }

    /** A requested exception is never an approval. The UI must confirm this exact list for this run set. */
    fun forInstall(retireSuites: Set<String>, exemptions: Set<String>): List<String> {
        workspaceCheck(canProposeReview && retireSuites == missingSuites && exemptions == missingScenarios,
            WorkspaceError.TEST_REQUIRED)
        return reviewChanges + retireSuites.sorted().map { "retire:$it" } + exemptions.sorted().map { "exempt:$it" }
    }
}

/**
 * Cases always supply a JSON object. For optional children any JSON value is possible.
 * Match the validator's type-specific constraints, including no-op open objects, empty
 * item schemas and zero minima. Metadata and unsupported annotations do not reject data.
 */
internal fun canRejectToolInput(schema: JsonObject?, objectRoot: Boolean = true): Boolean {
    if (schema == null) return false
    if ("enum" in schema || (!objectRoot && "type" in schema)) return true
    if (schema["additionalProperties"] == JsonPrimitive(false) ||
        !(schema["required"] as? JsonArray).isNullOrEmpty()) return true
    if ((schema["properties"] as? JsonObject)?.values?.any {
            canRejectToolInput(it as? JsonObject, objectRoot = false)
        } == true) return true
    if (objectRoot) return false
    fun limit(key: String) = (schema[key] as? JsonPrimitive)?.longOrNull
    return "minimum" in schema || "maximum" in schema ||
        (limit("minLength") ?: 0) > 0 || (limit("minItems") ?: 0) > 0 ||
        (limit("maxItems") ?: Long.MAX_VALUE) < Int.MAX_VALUE ||
        (limit("maxLength") ?: Long.MAX_VALUE) < Int.MAX_VALUE ||
        canRejectToolInput(schema["items"] as? JsonObject, objectRoot = false)
}

internal fun testCoverage(
    checked: CandidateResult, manifest: ExtensionManifest, tools: List<ResolvedTool>,
    reports: List<ToolRun>, archive: WorkspaceTestArchive,
): TestCoverage {
    val latest = reports.associateBy { it.suite }
    val missing = archive.required.filterTo(linkedSetOf()) { latest[it]?.verifiedCases != true }
    val differences = linkedMapOf<String, Set<CaseChange>>()
    val evidence = linkedMapOf<String, String>()
    for (suite in archive.required) {
        val original = archive.failures[suite]?.report
        val replacement = latest[suite]?.takeIf { it.verifiedCases }
        if (replacement?.fingerprint == suite) continue
        if (original?.comparison != null && original.comparison == replacement?.comparison &&
            original.fingerprint == suite) continue
        val diff = compareSuite(original, replacement)
        differences[suite] = diff.changes
        evidence[suite] = diff.lines
    }
    val changes = differences.keys.filterNot { it in missing }.map { "replace:$it" }
    val missingScenarios = linkedSetOf<String>()
    val exemptible = linkedSetOf<String>()
    val byId = tools.associateBy { it.toolId }
    val pageWrites = reports.flatMap { it.cases.take(it.pageSize) }.flatMap { it.collections }.toSet()
    val sections = checked.requiredTests.associateWith { section ->
        // A failed mixed suite never supplies the missing tool or interaction via its other half.
        val relevant = latest.values.filter { section in it.sections }
        val proven = relevant.filter { it.verifiedCases }.flatMap {
            if (section == "frontend") it.cases.take(it.pageSize) else it.cases.drop(it.pageSize)
        }
        fun need(key: String, observed: Boolean, optional: Boolean = false) {
            if (observed) return
            missingScenarios += "$section:$key"
            if (optional) exemptible += "$section:$key"
        }
        val basic = if (section == "frontend") {
            val asserted = proven.any { it.action == "assert" }
            need("assertion", asserted)
            val observations = reports.flatMap { it.cases.take(it.pageSize) }.filter { it.action == "assert" && it.passed }
            val readOnly = observations.isNotEmpty() && observations.all { it.readOnlyPage == true }
            need("interaction", proven.any { it.scenario == "interaction" }, optional = asserted && readOnly)
            asserted
        } else {
            val tool = byId[section.removePrefix("tool:")]
            val observed = reports.filter { section == "tool:${it.tool}" }.flatMap { it.cases.drop(it.pageSize) }
            val normal = proven.any { it.scenario == "normal" }
            need("normal", normal)
            need("invalid", proven.any { it.scenario == "invalid" }, optional = !canRejectToolInput(tool?.schema))
            // Not every tool has a way of raising a runtime error without deliberately adding a bug.
            need("exception", proven.any { it.scenario == "exception" },
                optional = observed.none { it.scenario == "exception" })
            if (manifest.frontend != null && !manifest.storage?.collections.isNullOrEmpty() &&
                ExtensionPermissions.STORAGE_WRITE in manifest.permissions &&
                ExtensionPermissions.STORAGE_READ in (manifest.permissions + tool?.permissions.orEmpty())) {
                val common = observed.any { read -> read.collections.any { it in pageWrites } }
                need("shared", proven.any { it.sharedRead && it.scenario == "normal" }, optional = !common)
            }
            normal
        }
        if (basic) "PASS" else relevant.lastOrNull()?.sections?.get(section)?.takeIf { it != "PASS" } ?: "NOT_RUN"
    }
    // An attempted rerun on this revision still matters after a process restart or
    // live-run eviction. Archived results may suppress a hint, never supply coverage.
    val retested = archive.recent.filter { it.rev == checked.index.rev }.mapTo(hashSetOf()) { it.report.suite }
    val obsoleteHints = missing.filterNot { it in retested }.mapNotNull { suite ->
        suspectedObsolete(archive.failures[suite], checked.index, manifest, byId, latest.values)?.let { suite to it }
    }.toMap()
    val reused = latest.values.filter { it.candidate != checked.index.id }.associate { it.suite to it.runId }
    return TestCoverage(sections, missing, missingScenarios, exemptible, archive.history, changes, evidence,
        differences = differences, failures = archive.failures, reused = reused, obsoleteHints = obsoleteHints)
}

@Serializable
internal data class CandidateIndex(
    val id: String, val draft: String, val rev: Long, val appId: String, val type: String, val version: String,
    val baseFingerprint: String?, val sourceDigest: String, val fileDigest: String, val files: WorkspaceTree,
    val policy: Int,
)

internal data class FrozenCandidate(val index: CandidateIndex, val dir: File, val legacySchemas: Map<String, Boolean>) {
    fun text(path: String): String? {
        if (path !in index.files) return null
        val file = File(dir, path)
        workspaceCheck(!Files.isSymbolicLink(file.toPath()) && file.isFile, WorkspaceError.CONTENT_CHANGED)
        return file.workspaceText()
    }
}

/** Freeze and release under the workspace lock. Validation itself holds only a reader reference. */
internal class WorkspaceCandidates(private val root: File, private val disk: WorkspaceDisk) {
    private val readers = mutableMapOf<String, Int>()
    private val active = mutableMapOf<String, CandidateIndex>()
    private val checked = mutableMapOf<String, CandidateResult>()

    fun invalidate(draft: String) {
        checked.remove(draft)
        active.remove(draft)?.let { discardUnused(it) }
    }

    private fun discardUnused(index: CandidateIndex) {
        if (index.id !in readers && active[index.draft] != index) {
            directory(index).deleteRecursively()
        }
    }

    private fun directory(index: CandidateIndex) = File(File(root, index.draft), index.id)

    private fun verify(index: CandidateIndex) {
        val container = directory(index)
        val record = File(container, "files.json")
        workspaceCheck(!Files.isSymbolicLink(container.toPath()) && !Files.isSymbolicLink(record.toPath()) &&
            record.isFile && record.readText() == JsonInstant.encodeToString(index) &&
            !File(container, "package/workspace.json").exists() && disk.tree(File(container, "package")) == index.files, WorkspaceError.CONTENT_CHANGED)
    }

    fun current(snapshot: WorkspaceSnapshot): CandidateResult? {
        val index = active[snapshot.id] ?: return null
        if (index.rev != snapshot.rev || index.sourceDigest != snapshot.meta.fileDigest) return null
        verify(index)
        return checked[snapshot.id]
    }

    fun acquire(snapshot: WorkspaceSnapshot): FrozenCandidate {
        val report = current(snapshot) ?: throw WorkspaceException(WorkspaceError.CHECK_REQUIRED)
        workspaceCheck(report.level == CheckLevel.PASS || report.level == CheckLevel.WARN, WorkspaceError.CHECK_REQUIRED)
        val index = report.index
        readers[index.id] = (readers[index.id] ?: 0) + 1
        return FrozenCandidate(index, File(directory(index), "package"), emptyMap())
    }

    fun freeze(snapshot: WorkspaceSnapshot, legacySchemas: Map<String, Boolean>, authorize: () -> Unit): FrozenCandidate {
        val meta = snapshot.meta
        val entries = snapshot.manifest?.tools.orEmpty().map { it.entry }.toSet()
        val files = snapshot.tree.filterKeys { publishable(it, it in entries) }.toSortedMap()
        val digest = files.digest()
        val id = workspaceKey("candidate", POLICY.toString(), snapshot.id, snapshot.rev.toString(),
            checkNotNull(meta.appId), checkNotNull(meta.extensionType), meta.version,
            meta.baseFingerprint.orEmpty(), checkNotNull(meta.fileDigest), digest)
        val index = CandidateIndex(id, snapshot.id, snapshot.rev, meta.appId, meta.extensionType, meta.version,
            meta.baseFingerprint, meta.fileDigest, digest, files, POLICY)
        val container = directory(index)
        val parent = container.parentFile!!
        workspaceCheck(!Files.isSymbolicLink(root.toPath()) && !Files.isSymbolicLink(parent.toPath()),
            WorkspaceError.INVALID_PATH)
        if (container.exists()) {
            try {
                verify(index)
            } catch (failure: WorkspaceException) {
                if (id in readers || Files.isSymbolicLink(container.toPath())) throw failure
                invalidate(snapshot.id)
                workspaceCheck(!container.exists() || container.deleteRecursively(), WorkspaceError.IO_ERROR)
            }
        }
        if (!container.exists()) {
            val staging = File(parent, ".tmp-" + UUID.randomUUID())
            val pkg = File(staging, "package")
            if (!pkg.mkdirs()) throw IOException()
            try {
                val bytes = files.values.sumOf { it.size }
                val free = pkg.usableSpace
                workspaceCheck(free == 0L || free >= bytes, WorkspaceError.QUOTA_EXCEEDED)
                for ((path, info) in files) {
                    authorize()
                    val input = disk.file(disk.dir(snapshot.id), path)
                    val target = disk.file(pkg, path)
                    val tmp = disk.stageFile(info.size) { input.inputStream() }
                    try {
                        workspaceCheck(tmp.fileInfo() == info, WorkspaceError.CONTENT_CHANGED)
                        target.parentFile!!.mkdirs()
                        Files.move(tmp.toPath(), target.toPath(), ATOMIC_MOVE)
                        workspaceCheck(target.setReadOnly(), WorkspaceError.IO_ERROR)
                    } finally { tmp.delete() }
                }
                val record = File(staging, "files.json")
                record.writeText(JsonInstant.encodeToString(index))
                workspaceCheck(record.setReadOnly(), WorkspaceError.IO_ERROR)
                authorize()
                Files.move(staging.toPath(), container.toPath(), ATOMIC_MOVE)
            } finally { staging.deleteRecursively() }
        }
        verify(index)
        if (active[snapshot.id] != index) invalidate(snapshot.id)
        active[snapshot.id] = index
        readers[id] = (readers[id] ?: 0) + 1
        // Only this service owns the cache. Reclaim orphaned stages and superseded copies after restart.
        parent.listFiles().orEmpty().filter {
            it.name != id && it.name !in readers && !Files.isSymbolicLink(it.toPath()) &&
                (it.name.startsWith(".tmp-") || it.name.matches(Regex("[A-Za-z0-9_-]{43}")))
        }.forEach { it.deleteRecursively() }
        return FrozenCandidate(index, File(container, "package"), legacySchemas)
    }

    fun record(index: CandidateIndex, result: CandidateResult) {
        workspaceCheck(active[index.draft] == index, WorkspaceError.CONTENT_CHANGED)
        verify(index)
        checked[index.draft] = result
    }

    fun release(index: CandidateIndex) {
        val remaining = readers.getValue(index.id) - 1
        if (remaining == 0) readers.remove(index.id) else readers[index.id] = remaining
        discardUnused(index)
    }

    companion object {
        private const val POLICY = 2
        private val excluded = setOf("workspace.json", "test", "tests", "fixtures", "fixture", "logs", "backup",
            "backups", "tmp", "temp", "cache", "data", "user_data", "userdata", "credentials", "secrets",
            "node_modules", "test-data", "test_data", "storage")
        private val allowed = setOf("html", "htm", "js", "mjs", "css", "json", "md", "txt", "png", "jpg", "jpeg",
            "webp", "gif", "svg", "avif", "ico", "woff", "woff2", "ttf", "otf", "mp3", "wav", "ogg", "mp4",
            "webm", "wasm", "webmanifest")
        fun publishable(path: String, toolEntry: Boolean): Boolean {
            val parts = path.lowercase().split('/')
            val file = parts.last()
            val supported = file.substringAfterLast('.', "") in allowed || toolEntry && '.' !in file
            return supported && parts.none {
                it.startsWith('.') || it in excluded || it.substringBefore('.') in excluded
            } && !file.contains(".test.") && !file.contains(".spec.") &&
                !file.contains(".bak.") && !file.contains(".tmp.") &&
                file.substringBefore('.') !in setOf("credential", "secret", "password", "token", "apikey", "api_key")
        }
    }
}
