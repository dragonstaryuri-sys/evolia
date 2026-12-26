package me.rerere.rikkahub.data.extensions

import java.io.File
import kotlinx.serialization.json.*
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.core.data.db.entity.ExtensionDataStateEntity
import me.rerere.rikkahub.core.data.db.entity.ExtensionEntity

/** Versions and normalized collection structure are independent of the extension's code version. */
internal data class ExtensionDataPlan(
    val before: ExtensionDataStateEntity?,
    val next: ExtensionDataStateEntity,
    val mode: String,
) {
    companion object {
        private fun canonical(value: JsonElement): JsonElement = when (value) {
            is JsonObject -> JsonObject(value.toSortedMap().mapValues { canonical(it.value) })
            is JsonArray -> JsonArray(value.map(::canonical))
            else -> value
        }

        fun digest(collections: List<ResolvedCollection>): String {
            val fields = collections.sortedBy { it.name }.map {
                workspaceKey(it.name, canonical(it.schema ?: JsonNull).toString())
            }
            return workspaceKey("collections-v1", *fields.toTypedArray())
        }

        // A retained marker is written in the uninstall transaction, never accepted as an install journal ID.
        // The backup sanitizer strips this local proof. Unknown legacy records stay unverified.
        private const val RETAINED = "retained-v1:"

        // Without installed files only an identical original ZIP can be verified.
        // Directory installs have no ZIP hash. Keep their data detached without inventing proof.
        private const val MISSING_ZIP = "missing-zip-v1:"

        private fun zipProof(
            state: ExtensionDataStateEntity, type: String, version: String, packageHash: String,
        ): String? {
            if (packageHash.isBlank() || state.schemaVersion == null) return null
            return MISSING_ZIP + workspaceKey(state.appId, type, version, packageHash,
                state.schemaVersion.toString(), state.schemaDigest.orEmpty(), state.dataRevision.toString())
        }

        fun retainMissing(state: ExtensionDataStateEntity, row: ExtensionEntity) = state.copy(
            lastCommitId = zipProof(state, row.extensionType, row.version, row.packageHash),
        )

        fun matchesMissingZip(state: ExtensionDataStateEntity, content: ZipPackageReader.PackageContent): Boolean {
            val manifest = content.manifest
            val proof = zipProof(state, manifest.extensionType, manifest.version, content.packageHash)
            return state.appId == manifest.appId && proof != null && proof == state.lastCommitId
        }

        private fun identity(state: ExtensionDataStateEntity, manifest: JsonObject, files: WorkspaceTree) =
            workspaceKey(RETAINED, state.appId, state.schemaVersion.toString(), state.schemaDigest.orEmpty(),
                state.dataRevision.toString(), canonical(manifest).toString(), (files - "manifest.json").digest())

        fun retained(
            state: ExtensionDataStateEntity, old: Pair<Int, String>, raw: JsonObject, files: WorkspaceTree,
        ): ExtensionDataStateEntity {
            val manifest = JsonInstant.decodeFromJsonElement<ExtensionManifest>(raw)
            if (manifest.appId != state.appId || state.schemaVersion != old.first ||
                state.schemaDigest?.let { it != old.second } == true
            ) return state.copy(lastCommitId = null)
            val known = state.copy(schemaDigest = old.second)
            // Store only fingerprints. Accept the original or the exact file set produced by export.
            // Export can restrict modification. A package cannot broaden a prior restriction on restore.
            val exported = ExtensionPackageExport.publishable(files, manifest)
            val flags = raw["development"] as? JsonObject ?: JsonObject(emptyMap())
            val variants = mutableSetOf(identity(known, raw, files))
            for (allow in listOf(false, true)) {
                if (allow && !manifest.isModificationAllowed) continue
                val updated = JsonObject(flags + ("allow_modification" to JsonPrimitive(allow)))
                variants.add(identity(known, JsonObject(raw + ("development" to updated)), exported))
            }
            return known.copy(lastCommitId = RETAINED + variants.joinToString(":"))
        }

        fun matchesRetained(
            state: ExtensionDataStateEntity, schema: Int, digest: String, raw: JsonObject, incoming: WorkspaceTree,
        ): Boolean {
            val marker = state.lastCommitId ?: return false
            return marker.startsWith(RETAINED) && state.schemaVersion == schema && state.schemaDigest == digest &&
                identity(state, raw, incoming) in marker.removePrefix(RETAINED).split(':')
        }

        fun manifestJson(dir: File): JsonObject =
            JsonInstant.parseToJsonElement(File(dir, "manifest.json").readText()).jsonObject

        /** Read old definitions only from a matching, installed package, never from the new candidate. */
        fun installed(dir: File, entity: ExtensionEntity): Pair<Int, String> {
            val manifest = ZipPackageReader().parseManifestFromDirectory(dir)
            check(manifest.appId == entity.appId && manifest.version == entity.version &&
                manifest.extensionType == entity.extensionType)
            return storageIdentity(dir, manifest)
        }

        fun storageIdentity(dir: File, manifest: ExtensionManifest): Pair<Int, String> {
            val resolved = ManifestValidator.resolveCollections(manifest) { path ->
                check(ManifestValidator.isSafeRelativePath(path))
                val file = File(dir, path)
                check(file.canonicalFile == File(dir.canonicalFile, path))
                JsonInstant.parseToJsonElement(file.readText()).jsonObject
            }
            return (manifest.storage?.schemaVersion ?: 1) to digest(resolved)
        }

        fun versionIssue(old: Pair<Int, String>, version: Int, digest: String): String? = when {
            version < old.first -> "SCHEMA_VERSION_DOWNGRADE"
            digest != old.second && version == old.first -> "SCHEMA_VERSION_INCREMENT_REQUIRED"
            else -> null
        }

        fun plan(
            before: ExtensionDataStateEntity?, hasData: Boolean, old: Pair<Int, String>?,
            manifest: ExtensionManifest, collections: List<ResolvedCollection>, operation: String,
        ): ExtensionDataPlan? {
            val version = manifest.storage?.schemaVersion ?: 1
            if (ManifestValidator.storageIssues(version, collections.map { it.name }).isNotEmpty()) return null
            val digest = digest(collections)
            val known = before?.schemaVersion
            if (hasData && (known == null || old == null || known != old.first ||
                    before.schemaDigest?.let { it != old.second } == true)) return null
            if (old != null && versionIssue(old, version, digest) != null) return null
            if (hasData && old?.second != digest) return null
            return ExtensionDataPlan(before, ExtensionDataStateEntity(manifest.appId, version, digest,
                before?.dataRevision ?: 0, operation), if (hasData) "PRESERVE" else "EMPTY")
        }
    }
}
