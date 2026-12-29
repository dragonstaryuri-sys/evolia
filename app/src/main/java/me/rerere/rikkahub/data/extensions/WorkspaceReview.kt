package me.rerere.rikkahub.data.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.util.UUID
import me.rerere.rikkahub.data.extensions.runtime.PrivateToolTest

/** Created only inside the workspace mutex. The user responds after the model call has completed. */
internal data class WorkspaceReview(
    val task: WorkspaceTask, val epoch: Long, val expires: Long, val install: Boolean,
    val checked: CandidateResult, val manifest: ExtensionManifest, val previous: ExtensionManifest?,
    // A shared draft can be reviewed from any chat. Only the requesting chat gets a notification.
    val requester: WorkspaceOwner,
    val changes: List<String> = emptyList(),
    val retireSuites: Set<String> = emptySet(),
    val exemptions: Set<String> = emptySet(),
    val trials: List<TrialEvidence> = emptyList(),
    val evidence: Map<String, String> = emptyMap(),
    val differences: Map<String, Set<CaseChange>> = emptyMap(),
    val obsoleteHints: Map<String, String> = emptyMap(),
    val simulated: Set<String> = emptySet(),
    val runs: List<String>, val privateTest: PrivateToolTest? = null, val id: String = UUID.randomUUID().toString(),
) {
    val index get() = checked.index
    val draft get() = task.draft
    val acknowledgements get() = changes + trials.filter { it.needsReview }.map { "trial:" + it.key }
    val warnings get() = checked.issues.filter { it.level == CheckLevel.WARN }
    val permissions get() = (manifest.permissions + manifest.tools.flatMap { it.permissions }).toSortedSet()
    val addedUses get() = ExtensionRules.uses(manifest) - ExtensionRules.uses(previous)
    val added get() = addedUses.mapTo(sortedSetOf()) { it.permission }
    val operation get() = when {
        install -> "request_install"
        privateTest != null -> "test"
        else -> "preview"
    }
}

/** Only a model-authored assertion summary. Never store the received value, path or response. */
@Serializable
internal data class TrialAssertion(val fingerprint: String, val summary: String? = null)

/** No provider IDs, destinations, field names, purposes, row data or raw test cases. */
@Serializable
internal data class TrialEvidence(
    val candidate: String, val key: String, val tool: String, val rows: Boolean, val credential: Boolean, val state: String,
    val content: String = "", val task: String = "", val scope: String = "",
    val expectation: TrialAssertion? = null, val failed: TrialAssertion? = null,
) {
    val changed get() = failed != null && expectation != null && failed != expectation
    val needsReview get() = state != "verified" || changed
    val scopeId get() = scope.ifEmpty { workspaceKey(candidate, key) }.take(12)

    fun forCandidate(index: CandidateIndex, currentTask: WorkspaceTask): TrialEvidence {
        val samePackage = content == index.fileDigest || content.isEmpty() && candidate == index.id
        val sameOwner = task == currentTask.taskId
        val status = when {
            !samePackage && state == "assertion_failed" -> "previous_failure"
            state == "verified" && (!sameOwner || candidate != index.id) -> "stale"
            else -> state
        }
        if (sameOwner) return copy(state = status)
        // Takeover cannot inherit a pass or expose the previous conversation's references.
        return copy(state = status, scope = workspaceKey(currentTask.taskId, key),
            expectation = null, failed = if (failed != null || state == "assertion_failed") TrialAssertion("") else null)
    }
}

private fun JsonElement.canonical(): JsonElement = when (this) {
    is JsonObject -> JsonObject(toSortedMap().mapValues { it.value.canonical() })
    is JsonArray -> JsonArray(map { it.canonical() })
    else -> this
}

internal fun WorkspaceReview.trialEvidence(state: String): TrialEvidence {
    val t = checkNotNull(privateTest)
    val a = t.access
    val case = t.cases.single().jsonObject
    fun key(input: JsonElement) = workspaceKey(t.tool, a.url.orEmpty(), a.collection.orEmpty(),
        a.fields.sorted().joinToString(), a.responseFields.sorted().joinToString(), input.toString())
    val input = case.getValue("input")
    val canonical = key(input.canonical())
    val prior = trials.find { it.key == canonical } ?: trials.find { it.key == key(input) }
    val expect = case.getValue("expect").jsonObject
    val summary = expect["code"]?.jsonPrimitive?.content ?: testSummary(expect["equals"]?.toString())
        ?.takeUnless { it == "[redacted]" }
    val assertion = TrialAssertion(workspaceKey(canonical, expect.canonical().toString()), summary)
    val failed = when {
        state == "assertion_failed" && prior?.content != index.fileDigest -> assertion
        prior?.failed != null -> prior.failed
        prior?.state in setOf("assertion_failed", "previous_failure") -> prior?.expectation ?: TrialAssertion("")
        state == "assertion_failed" -> assertion
        else -> null
    }
    return TrialEvidence(index.id, prior?.key ?: canonical, t.tool, a.collection != null, a.url != null, state,
        index.fileDigest, task.taskId, prior?.scope ?: id, assertion, failed)
}

/** Historical outcome. Never use this receipt as a capability or as the current registry state. */
@Serializable
internal data class ReviewReceipt(
    val owner: WorkspaceOwner, val draft: String, val rev: Long, val request: String, val op: String,
    val candidate: String, val appId: String, val version: String, val state: String,
    val availability: String? = null,
    val completedAtMs: Long? = null,
)

/** A one-shot notification for the originating chat, never a capability. Only machine
 * codes and host-generated IDs can cross into the message sent by an explicit user action. */
internal data class DevelopmentNotice(
    val owner: WorkspaceOwner, val epoch: Long, val request: String, val op: String,
    val state: String, val atMs: Long, val rev: Long? = null, val availability: String? = null,
) {
    val canAutoSend get() = state in setOf("installed", "verified", "viewed", "declined", "assertion_failed")

    fun payload() = buildJsonObject {
        put("op", op)
        put("request_id", request)
        put("state", state)
        put("completed_at_ms", atMs)
        rev?.let { put("rev", it) }
        availability?.let { put("availability_at_install", it) }
    }.toString()
}

internal fun WorkspaceReview.receipt(state: String, availability: String? = null) =
    ReviewReceipt(requester, draft, index.rev, id, operation, index.id, index.appId, index.version, state, availability)

/** Guard rechecked after taking the installer lock and before committing any change. */
internal class InstallGuard(val index: CandidateIndex, val authorize: () -> Unit, val checkBase: suspend () -> Unit)

internal data class ExportReview(
    val owner: WorkspaceOwner, val epoch: Long, val appId: String, val version: String, val stamp: String,
    val digest: String, val expires: Long, val id: String = UUID.randomUUID().toString(),
) {
    fun matches(installed: InstalledExtension) = installed.appId == appId && installed.version == version &&
        workspaceKey(installed.packageHash, installed.installedAt.toString()) == stamp
}
