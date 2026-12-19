package me.rerere.rikkahub.data.extensions

import java.text.Normalizer

/** Discovery never discloses another owner, source code, descriptions or credentials. */
internal data class WorkspaceTarget(
    val name: String, val type: String, val version: String, val appId: String,
    val draft: String?, val owned: Boolean,
    val editable: Boolean = true, val baseVersion: String? = null,
)
internal data class WorkspaceTargets(val items: List<WorkspaceTarget>, val cursor: String?)

internal fun String.targetKey() = Normalizer.normalize(trim(), Normalizer.Form.NFKC).lowercase()

internal fun List<WorkspaceTarget>.pageOfTargets(
    name: String?, cursor: String?, agent: WorkspaceRequest, exportOnly: Boolean = false,
): WorkspaceTargets {
    val query = name.orEmpty().targetKey()
    val matches = filter { query.isEmpty() || it.name.targetKey().contains(query) }
        .sortedWith(compareByDescending<WorkspaceTarget> { it.name.targetKey() == query }
            .thenByDescending { it.owned }.thenBy { it.appId }.thenBy { it.draft })
    val digest = matches.joinToString(".") {
        workspaceKey(it.appId, it.draft.orEmpty(), it.name, it.version, it.type, it.owned.toString(),
            it.editable.toString(), it.baseVersion.orEmpty())
    }
    fun token(index: Int) = index.toString() + "." + workspaceKey(
        agent.owner.assistant, agent.owner.conversation, agent.epoch.toString(), exportOnly.toString(),
        query, digest, index.toString(),
    )
    val index = cursor?.substringBefore('.')?.toIntOrNull() ?: 0
    workspaceCheck(cursor == null || index in matches.indices && cursor == token(index), WorkspaceError.INVALID_CURSOR)
    val slice = matches.drop(index).take(12).map {
        it.copy(name = it.name.take(128).dropLastWhile(Char::isHighSurrogate))
    }
    val end = index + slice.size
    agent.check()
    return WorkspaceTargets(slice, if (end < matches.size) token(end) else null)
}
