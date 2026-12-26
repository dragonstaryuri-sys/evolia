package me.rerere.rikkahub.data.ai.tools.python

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import me.rerere.rikkahub.data.ai.tools.python.wire.PythonExchange
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PythonExchangeTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun nestedBinaryAndEmptyEntriesRoundTripAndCacheIsNotCopied() {
        val work = temp.newFolder().canonicalFile
        val output = File(work, "输出/1.bin")
        assertTrue(output.parentFile!!.mkdirs())
        output.writeBytes(ByteArray(102401) { it.toByte() })
        File(work, "empty").writeText("")
        File(work, ".matplotlib").mkdir()
        File(work, ".matplotlib/cache").writeText("private")
        val data = ByteArrayOutputStream()
        val before = PythonExchange.write(data, "5+7", work)
        val stage = File(temp.root.canonicalFile, "stage")
        val result = PythonExchange.read(data.toByteArray().inputStream(), stage)
        assertEquals(before, result.files)
        assertEquals(before, PythonExchange.write(null, "", stage))
        assertFalse(File(stage, ".matplotlib").exists())
        assertEquals("5+7", result.text)
        assertTrue(runCatching { PythonExchange.read(data.toByteArray().inputStream(), stage) }.isFailure)
    }

    @Test fun rejectsEscapeTruncationDuplicateEntriesAndExcessiveLengths() {
        fun reject(payload: DataOutputStream.() -> Unit) {
            val data = ByteArrayOutputStream()
            DataOutputStream(data).use { it.writeInt(1); it.writeInt(0); it.payload(); it.writeUTF("") }
            val dir = File(temp.newFolder().canonicalFile, "stage")
            assertTrue(runCatching { PythonExchange.read(ByteArrayInputStream(data.toByteArray()), dir) }.isFailure)
            assertFalse(File(dir.parentFile, "outside").exists())
        }
        listOf("../outside", "/absolute", "bad\\path", ".matplotlib", ".", "./bad", "a//b").forEach { path ->
            reject { writeUTF(path); writeLong(0L) }
        }
        reject { repeat(2) { writeUTF("same"); writeLong(0) } }
        reject { writeUTF("short"); writeLong(42) }
        reject { writeUTF("big"); writeLong(Long.MAX_VALUE) }
        reject { writeUTF("bad"); writeLong(-2) }
    }

    @Test fun rejectsSymlinksAndNonDirectories() {
        val root = temp.newFolder().canonicalFile
        val marker = temp.newFile()
        Files.createSymbolicLink(File(root, "link").toPath(), marker.toPath())
        assertTrue(runCatching { PythonExchange.write(null, "", root) }.isFailure)
        assertTrue(runCatching { PythonExchange.write(null, "", marker) }.isFailure)
    }
}
