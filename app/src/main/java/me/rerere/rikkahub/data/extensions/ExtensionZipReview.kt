package me.rerere.rikkahub.data.extensions

import java.io.File
import me.rerere.rikkahub.core.data.db.entity.ExtensionEntity
import me.rerere.rikkahub.data.datastore.Settings

/** The selection precedes launching SAF. Never infer the requested update target from the returned ZIP. */
internal data class ExtensionZipReview(
    val file: File,
    val content: ZipPackageReader.PackageContent,
    val target: InstalledExtension?,
    val missing: ExtensionEntity? = null,
) {
    val manifest get() = content.manifest
    val review = ExtensionInstallReview(manifest, target, content, missing)
    val permissions = ExtensionImportExport.permissionsNeedingGrant(manifest, listOfNotNull(target))
    val isUpdate get() = target != null

    fun matches(incoming: ZipPackageReader.PackageContent, current: ExtensionEntity?) = review.matches(incoming, current)
}

/** Manual editor and ZIP installs both bind the displayed version and the consumers being approved. */
internal data class ExtensionInstallReview(
    val manifest: ExtensionManifest,
    val target: InstalledExtension?,
    val packageContent: ZipPackageReader.PackageContent? = null,
    val missing: ExtensionEntity? = null,
) {
    val addedUses = ExtensionRules.uses(manifest) - ExtensionRules.uses(target?.manifest)

    fun matches(incoming: ZipPackageReader.PackageContent, current: ExtensionEntity?): Boolean {
        if (incoming.manifest != manifest || packageContent != null && incoming != packageContent) return false
        if (missing != null) {
            return target == null && packageContent != null && missing == current &&
                ExtensionRules.canReimport(missing, manifest)
        }
        if (target == null) return current == null
        return current != null && current.appId == manifest.appId && current.appId == target.appId &&
            current.extensionType == manifest.extensionType && current.extensionType == target.extensionType &&
            current.version == target.version && current.installedAt == target.installedAt &&
            current.packageHash == target.packageHash
    }
}

/** A fresh install should never inherit a selection from an older installation with the same ID. */
internal fun Settings.withoutExtensionSelection(appId: String): Settings {
    check(!init)
    return copy(assistants = assistants.map { assistant ->
        if (appId !in assistant.enabledMiniAppIds && appId !in assistant.enabledToolExtensionIds) assistant
        else assistant.copy(
            enabledMiniAppIds = assistant.enabledMiniAppIds - appId,
            enabledToolExtensionIds = assistant.enabledToolExtensionIds - appId,
        )
    })
}
