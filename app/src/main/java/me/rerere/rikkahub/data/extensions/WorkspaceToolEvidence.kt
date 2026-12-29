package me.rerere.rikkahub.data.extensions

import kotlinx.serialization.json.JsonPrimitive
import me.rerere.rikkahub.data.extensions.runtime.ToolRun

/**
 * The isolated tool runner reads one script, its input schema and the storage schemas.
 * Include the whole manifest (permissions, inline schemas, entry points) even when only a
 * description changed. Never infer isolation from a directory name such as web/.
 */
internal fun toolInputs(index: CandidateIndex, manifest: ExtensionManifest, toolId: String): WorkspaceTree? {
    val tool = manifest.tools.singleOrNull { it.toolId == toolId } ?: return null
    val paths = buildSet {
        add("manifest.json")
        add(tool.entry)
        (tool.schema as? JsonPrimitive)?.let { add(it.content) }
        for (collection in manifest.storage?.collections.orEmpty()) {
            (collection.schema as? JsonPrimitive)?.let { add(it.content) }
        }
    }
    return paths.associateWith { index.files[it] ?: return null }
}

/** Only live, independent offline runs can qualify. Never import the on-disk archive here.
 * Keep the original invocation and candidate IDs. Reuse is reported separately from execution. */
internal class OfflineToolEvidence {
    private data class Proof(
        val task: String, val epoch: Long, val policy: Int, val base: String?,
        val inputs: WorkspaceTree, val run: ToolRun,
    )

    private val proofs = linkedMapOf<Pair<String, String>, Proof>()

    fun forget(draft: String) { proofs.keys.removeAll { it.first == draft } }

    fun start(draft: String, suite: String) { proofs.remove(draft to suite) }

    fun remember(
        index: CandidateIndex, task: WorkspaceTask, epoch: Long, manifest: ExtensionManifest, report: ToolRun,
    ) {
        if (report.frontend || report.simulated || !report.verifiedCases || report.suite != report.fingerprint ||
            report.candidate != index.id || ExtensionPermissions.NETWORK_REQUEST in manifest.permissions ||
            manifest.tools.any { ExtensionPermissions.NETWORK_REQUEST in it.permissions }) return
        val inputs = toolInputs(index, manifest, report.tool) ?: return
        // Coverage only needs observations. Don't prolong the lifetime of output or projection paths.
        val safe = report.copy(cases = report.cases.map { it.copy(actual = null, assertion = "", testKey = "") })
        proofs[index.draft to report.suite] = Proof(task.taskId, epoch, index.policy, index.baseFingerprint, inputs, safe)
        if (proofs.size > 512) proofs.remove(proofs.keys.first())
    }

    fun applicable(index: CandidateIndex, task: WorkspaceTask, epoch: Long): List<ToolRun> {
        val result = mutableListOf<ToolRun>()
        val iterator = proofs.iterator()
        while (iterator.hasNext()) {
            val (key, proof) = iterator.next()
            if (key.first != index.draft) continue
            if (proof.task != task.taskId || proof.epoch != epoch || proof.policy != index.policy ||
                proof.base != index.baseFingerprint || proof.inputs.any { (path, file) -> index.files[path] != file }) {
                iterator.remove()
            } else if (proof.run.candidate != index.id) {
                result += proof.run
            }
        }
        return result
    }
}

/** Advisory only. A changed input contract or an alternative expectation is not proof
 * that an old failure is obsolete. Current failures always take precedence. */
internal fun suspectedObsolete(
    old: ArchivedRun?, index: CandidateIndex, manifest: ExtensionManifest, tools: Map<String, ResolvedTool>,
    reports: Collection<ToolRun>,
): String? {
    val failure = old?.report ?: return null
    if (old.rev >= index.rev || reports.any { it.suite == failure.suite }) return null
    if (failure.frontend && manifest.frontend == null) return "FRONTEND_REMOVED"
    if (failure.tool.isNotEmpty()) {
        val tool = tools[failure.tool] ?: return "TOOL_REMOVED"
        if (failure.inputSchemaKey != null && tool.schemaKey() != failure.inputSchemaKey) return "INPUT_SCHEMA_CHANGED"
    }
    val before = failure.comparison ?: return null
    val prior = before.page + before.tools
    val changed = reports.any {
        val after = it.comparison ?: return@any false
        if (it.candidate != index.id || it.tool != failure.tool || it.frontend != failure.frontend ||
            !it.verifiedCases || it.simulated || failure.simulated || after.scope != before.scope ||
            after.setup != before.setup || after.page.size != before.page.size || after.tools.size != before.tools.size
        ) return@any false
        val next = after.page + after.tools
        prior.indices.all { i -> prior[i].input == next[i].input && prior[i].target == next[i].target } &&
            failure.cases.indices.any { i ->
                !failure.cases[i].passed && i in prior.indices && prior[i].expectation != next[i].expectation
            }
    }
    return if (changed) "EXPECTATION_CHANGED" else null
}
