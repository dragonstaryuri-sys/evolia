package me.rerere.rikkahub.data.extensions

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore

internal fun Assistant.selected(index: CandidateIndex): Boolean =
    index.appId in if (index.type == ExtensionType.MINI_APP) enabledMiniAppIds else enabledToolExtensionIds

internal fun Settings.selectForOwner(review: WorkspaceReview, before: Boolean, enabled: Boolean): Settings {
    val index = review.index
    val owner = assistants.single { it.isMain && it.id.toString() == review.task.owner.assistant }
    check(!init && owner.selected(index) == before)
    if (before == enabled) return this
    fun change(ids: Set<String>) = if (enabled) ids + index.appId else ids - index.appId
    return copy(assistants = assistants.map {
        when {
            it.id != owner.id -> it
            index.type == ExtensionType.MINI_APP -> it.copy(enabledMiniAppIds = change(it.enabledMiniAppIds))
            else -> it.copy(enabledToolExtensionIds = change(it.enabledToolExtensionIds))
        }
    })
}

/** The installation and assistant preferences have distinct stores. Report partial success honestly. */
internal suspend fun WorkspaceService.deliver(
    review: WorkspaceReview, installer: ExtensionInstaller, registry: ExtensionRegistry, store: SettingsStore,
    acceptWarnings: Boolean, grantNew: Boolean, wasSelected: Boolean, enable: Boolean,
    approval: DataUpgradeApproval?, acceptedChanges: Set<String>, permitted: () -> Boolean,
) = publish(review, acceptWarnings, permitted, acceptedChanges) { dir, guard ->
    val entity = installer.installFromDirectory(dir, grantNewPermissions = grantNew && review.added.isNotEmpty(),
        approval = approval, guard = guard)
    withContext(NonCancellable) {
        try {
            val registered = withTimeoutOrNull(4_000) {
                registry.installedExtensions.first { list -> list.any {
                    it.appId == entity.appId && it.version == entity.version && it.installedAt == entity.installedAt
                } }.single { it.appId == entity.appId }
            } ?: return@withContext "REGISTRY_PENDING"
            if (!permitted()) return@withContext "SELECTION_PENDING"
            store.update { current ->
                check(permitted())
                val kept = review.previous != null && approval?.clearing != true
                current.selectForOwner(review, wasSelected && kept, enable && approval?.clearing != true)
            }
            val owner = store.settingsFlow.value.assistants.single { it.id.toString() == review.task.owner.assistant }
            when {
                !owner.selected(review.index) -> "NOT_SELECTED"
                !registered.isEnabled -> "EXTENSION_DISABLED"
                !registered.grantedPermissions.containsAll(review.permissions) -> "PERMISSION_REQUIRED"
                registered.tools.any { registry.checkToolCallable(entity.appId, it.toolId,
                    owner.enabledMiniAppIds, owner.enabledToolExtensionIds) != ToolCallCheck.OK } -> "TOOL_DISABLED"
                else -> "READY"
            }
        } catch (_: Exception) { "SELECTION_PENDING" }
    }
}
