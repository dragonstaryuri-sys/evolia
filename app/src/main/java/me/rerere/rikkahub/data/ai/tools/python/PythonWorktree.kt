package me.rerere.rikkahub.data.ai.tools.python

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.util.Base64
import me.rerere.rikkahub.data.ai.tools.python.wire.PythonExchange

/**
 * Swap only the assistant's sandbox. A crash before the new tree becomes visible restores the old
 * one. After the swap, retain both if the expected hashes no longer match. Recovery is idempotent.
 */
internal class PythonWorktree(
    private val work: File, private val journal: File, private val checkpoint: (String) -> Unit = {},
) {
    private companion object { val lock = Any() }
    private val retired = File(journal, "old")
    private val incoming = File(journal, "new")
    private val intent = File(journal, "intent")

    private fun move(from: File, to: File) {
        check(!to.exists() && !Files.isSymbolicLink(to.toPath()))
        Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)
    }

    private fun digest(files: Map<String, String>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for ((path, hash) in files.toSortedMap()) {
            md.update("${path.length}:$path:$hash\n".encodeToByteArray())
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(md.digest())
    }

    private fun snapshot(dir: File) = PythonExchange.write(null, "", dir)

    private fun verifyRoots() {
        listOf(work.parentFile!!, work, journal.parentFile!!, journal, retired, incoming, intent).forEach {
            check(!Files.isSymbolicLink(it.toPath())) { "PYTHON_INVALID_PATH" }
        }
    }

    private fun cleanup() {
        if (journal.exists()) Files.walk(journal.toPath()).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }

    private fun finish() {
        // Matplotlib caches from legacy in-process runs are never sent to the worker.
        val cache = File(retired, ".matplotlib")
        if (cache.exists()) {
            check(!Files.isSymbolicLink(cache.toPath()))
            move(cache, File(work, ".matplotlib"))
        }
        // Move the verified backup to a distinct cleanup-only name before recursive removal.
        move(retired, File(journal, "discard"))
        cleanup()
    }

    fun recover() = synchronized(lock) {
        verifyRoots()
        if (!journal.exists()) return@synchronized
        if (!retired.exists()) {
            check(work.isDirectory) { "PYTHON_RECOVERY_REQUIRED" }
            cleanup()
            return@synchronized
        }
        if (!work.exists() && incoming.isDirectory) {
            move(retired, work)
            cleanup()
            return@synchronized
        }
        check(work.isDirectory && !incoming.exists() && intent.isFile) { "PYTHON_RECOVERY_REQUIRED" }
        val expected = intent.readLines()
        check(listOf(digest(snapshot(retired)), digest(snapshot(work))) == expected) { "PYTHON_RECOVERY_REQUIRED" }
        finish()
    }

    fun publish(output: PythonWorkerClient.Output) = synchronized(lock) {
        recover()
        check(snapshot(work) == output.before) { "PYTHON_INPUT_CHANGED" }
        if (output.before == output.after) return@synchronized
        check(snapshot(output.dir) == output.after)
        for ((path, hash) in output.after) {
            if (hash.isNotEmpty() && output.before[path] == hash) {
                check(File(output.dir, path).setLastModified(File(work, path).lastModified()))
            }
        }
        check(journal.mkdirs())
        try {
            move(output.dir, incoming)
            intent.outputStream().use {
                it.write((digest(output.before) + "\n" + digest(output.after)).encodeToByteArray())
                it.fd.sync()
            }
            checkpoint("prepared")
            move(work, retired)
            checkpoint("retired")
            check(snapshot(retired) == output.before) { "PYTHON_INPUT_CHANGED" }
            move(incoming, work)
            checkpoint("published")
            recover()
        } catch (e: Exception) {
            recover()
            throw e
        }
    }
}
