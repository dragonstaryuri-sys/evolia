package me.rerere.rikkahub.data.ai.tools.python

import java.io.File
import me.rerere.rikkahub.data.ai.tools.python.wire.PythonExchange
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PythonWorktreeTest {
    @get:Rule val temp = TemporaryFolder()
    private class Crash : Error()
    private fun snapshot(root: File) = PythonExchange.write(null, "", root)

    @Test fun replayKeepsOneCoherentTreeAndRetainsLegacyCache() {
        for (phase in listOf("prepared", "retired", "published", "success")) {
            val root = temp.newFolder().canonicalFile
            val work = File(root, "work").apply { mkdir() }
            val journal = File(root, "journal")
            File(work, "data").writeText("before")
            File(work, "removed").writeText("sample")
            File(work, ".matplotlib").mkdir()
            File(work, ".matplotlib/cache").writeText("keep")
            val incoming = File(root, "incoming").apply { mkdir() }
            File(incoming, "data").writeText("after")
            File(incoming, "added").writeText("sample")
            val output = PythonWorkerClient.Output("{}", incoming, snapshot(work), snapshot(incoming))
            try {
                PythonWorktree(work, journal) { if (it == phase) throw Crash() }.publish(output)
                assertEquals("success", phase)
            } catch (_: Crash) { assertNotEquals("success", phase) }
            repeat(2) { PythonWorktree(work, journal).recover() }
            assertFalse(journal.exists())
            assertEquals("keep", File(work, ".matplotlib/cache").readText())
            val committed = phase == "published" || phase == "success"
            assertEquals(if (committed) output.after else output.before, snapshot(work))
        }
    }

    @Test fun concurrentWritesAreNeverReplaced() {
        val root = temp.newFolder().canonicalFile
        val work = File(root, "work").apply { mkdir() }
        val journal = File(root, "journal")
        val incoming = File(root, "incoming").apply { mkdir() }
        val data = File(work, "data")
        data.writeText("before")
        val output = PythonWorkerClient.Output("{}", incoming, snapshot(work), snapshot(incoming))
        data.writeText("changed")
        val result = runCatching { PythonWorktree(work, journal).publish(output) }
        assertEquals("PYTHON_INPUT_CHANGED", result.exceptionOrNull()?.message)
        assertEquals("changed", data.readText())
        assertFalse(journal.exists())
    }
}
