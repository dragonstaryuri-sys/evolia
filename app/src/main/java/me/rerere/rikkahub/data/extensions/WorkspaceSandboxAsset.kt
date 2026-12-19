package me.rerere.rikkahub.data.extensions

import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Base64
import me.rerere.rikkahub.data.ai.tools.python.wire.PythonExchange

/** Host-only picker entry. Neither a sandbox path nor its inventory is part of the tool protocol. */
internal class WorkspaceSandboxAsset private constructor(
    val task: WorkspaceTask, val epoch: Long, val path: String, val info: WorkspaceFile, private val root: File,
) {
    private fun open(): InputStream {
        val file = File(root, path)
        workspaceCheck(!Files.isSymbolicLink(root.toPath()) && !Files.isSymbolicLink(root.parentFile!!.toPath()) &&
            file.canonicalFile == File(root.canonicalFile, path) && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS),
            WorkspaceError.INVALID_SOURCE)
        return Files.newInputStream(file.toPath(), NOFOLLOW_LINKS)
    }

    suspend fun share(service: WorkspaceService, label: String = "", currentEpoch: () -> Long?) =
        service.offerAsset(task, epoch, currentEpoch, expected = info, label = label, source = ::open)

    companion object {
        /** Apply exactly the same link, cache and size restrictions as the Python worker. */
        fun choices(root: File, task: WorkspaceTask, epoch: Long): List<WorkspaceSandboxAsset> {
            workspaceCheck(!Files.isSymbolicLink(root.parentFile!!.toPath()), WorkspaceError.INVALID_SOURCE)
            val entries = PythonExchange.write(null, "", root)
            return entries.mapNotNull { (path, digest) ->
                if (digest.isEmpty() || !ManifestValidator.isSafeRelativePath(path) ||
                    path.split('/').any { it.startsWith('.') } || path.endsWith(".tmp", ignoreCase = true)
                ) return@mapNotNull null
                val size = File(root, path).length()
                if (size !in 1..PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES) return@mapNotNull null
                val hash = Base64.getEncoder().encodeToString(Base64.getUrlDecoder().decode(digest))
                WorkspaceSandboxAsset(task, epoch, path, WorkspaceFile(size, hash), root)
            }
        }
    }
}
