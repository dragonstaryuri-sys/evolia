package me.rerere.rikkahub.data.ai.tools.python.wire

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.Base64

/** Bidirectional, length-framed copy of a private Python working directory. No directory handles cross IPC. */
internal object PythonExchange {
    const val RUN = 1
    const val STOP = 2
    const val NETWORK = 2
    private const val VERSION = 1
    private const val MAX_TEXT = 1024 * 1024
    private const val MAX_BYTES = 128L * 1024 * 1024
    private const val MAX_ENTRIES = 4096
    private const val MAX_DEPTH = 32
    private const val DIRECTORY = -1L

    private fun checkPath(relative: String) {
        require(relative.length in 1..1024 && '\\' !in relative && ':' !in relative && '\u0000' !in relative)
        val parts = relative.split('/')
        require(parts.size <= MAX_DEPTH && parts.none { it.isBlank() || it == "." || it == ".." })
        require(parts.first() != ".matplotlib")
    }

    private fun walk(root: File, onEntry: (File, String, Long) -> Unit) {
        require(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
        var count = 0
        var bytes = 0L
        fun visit(parent: File, prefix: String) {
            val files = checkNotNull(parent.listFiles())
            for (file in files.sortedBy { it.name }) {
                val relative = prefix + file.name
                if (relative == ".matplotlib") continue
                checkPath(relative)
                require(++count <= MAX_ENTRIES && !Files.isSymbolicLink(file.toPath()))
                if (file.isDirectory) {
                    onEntry(file, relative, DIRECTORY)
                    visit(file, "$relative/")
                } else {
                    require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
                    val size = file.length()
                    require(size in 0..(MAX_BYTES - bytes))
                    bytes += size
                    onEntry(file, relative, size)
                }
            }
        }
        visit(root, "")
    }

    private fun transfer(input: InputStream, size: Long, output: OutputStream?, buffer: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var left = size
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            require(n > 0)
            digest.update(buffer, 0, n)
            output?.write(buffer, 0, n)
            left -= n
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest())
    }

    fun write(stream: OutputStream?, text: String, dir: File): Map<String, String> {
        val output = stream?.let { DataOutputStream(it.buffered()) }
        val payload = text.encodeToByteArray()
        require(payload.size <= MAX_TEXT)
        output?.writeInt(VERSION)
        output?.writeInt(payload.size)
        output?.write(payload)
        val files = linkedMapOf<String, String>()
        val buffer = ByteArray(32 * 1024)
        walk(dir) { file, path, size ->
            if (output != null) {
                val name = path.encodeToByteArray(throwOnInvalidSequence = true)
                output.writeShort(name.size)
                output.write(name)
            }
            output?.writeLong(size)
            files[path] = if (size == DIRECTORY) "" else Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use {
                val hash = transfer(it, size, output, buffer)
                check(it.read() == -1)
                hash
            }
        }
        output?.writeShort(0)
        output?.flush()
        return files
    }

    data class Response(val text: String, val files: Map<String, String>)

    /** Destination must be a newly allocated empty staging directory. Never unpack into the user's sandbox. */
    fun read(stream: InputStream, dir: File): Response {
        val input = DataInputStream(stream.buffered())
        return readResponse(input, input.readInt(), dir)
    }

    fun readResponse(input: DataInputStream, version: Int, dir: File): Response {
        require(dir.mkdir() && !Files.isSymbolicLink(dir.toPath()))
        val canonicalRoot = dir.canonicalFile
        require(version == VERSION)
        val length = input.readInt()
        require(length in 0..MAX_TEXT)
        val text = ByteArray(length).also { input.readFully(it) }.decodeToString(throwOnInvalidSequence = true)
        val files = linkedMapOf<String, String>()
        val buffer = ByteArray(32 * 1024)
        var remain = MAX_BYTES
        while (true) {
            val sizeOfName = input.readUnsignedShort()
            if (sizeOfName == 0) break
            require(sizeOfName <= 4096)
            val path = ByteArray(sizeOfName).also { input.readFully(it) }.decodeToString(throwOnInvalidSequence = true)
            checkPath(path)
            require(files.size < MAX_ENTRIES && path !in files)
            val dest = File(dir, path)
            require(File(canonicalRoot, path) == dest.canonicalFile && dest.parentFile!!.isDirectory)
            val size = input.readLong()
            if (size == DIRECTORY) {
                require(dest.mkdir())
                files[path] = ""
            } else {
                require(size in 0..remain)
                remain -= size
                files[path] = Files.newOutputStream(dest.toPath(), WRITE, CREATE_NEW, NOFOLLOW_LINKS).use {
                    transfer(input, size, it, buffer)
                }
            }
        }
        return Response(text, files)
    }
}
