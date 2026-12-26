package me.rerere.rikkahub.data.extensions

import java.io.File
import java.io.InputStream
import java.nio.charset.CharacterCodingException
import java.util.UUID

internal enum class FileAction { COPY, MOVE, DELETE, ASSET }

internal data class FileDecision(
    val draft: String, val task: WorkspaceTask, val epoch: Long, val action: FileAction, val path: String,
    val input: String, val expires: Long, val id: String = UUID.randomUUID().toString(),
    val sourceAlias: String? = null,
)

/** The host label is entered explicitly, never inferred from a URI, sandbox path or document name. */
internal fun validAssetLabel(label: String) = label.length <= 24 &&
    label.all { it.isLetterOrDigit() || it in " -_" }
internal fun assetAlias(ref: String, label: String) = (label.trim() + " " + ref.take(8)).trim()

internal data class AssetSource(
    val taskId: String, val owner: WorkspaceOwner, val epoch: Long, val file: WorkspaceFile,
    val expires: Long, val source: () -> InputStream, val ref: String = UUID.randomUUID().toString(),
    private val label: String = "",
) {
    val alias = assetAlias(ref, label)
    fun matches(task: WorkspaceTask, grant: Long, now: Long) =
        task.taskId == taskId && owner == task.owner && epoch == grant && now < expires
}

internal fun File.fileInfo() = WorkspaceFile(length(), ZipPackageReader.sha256(this))

internal data class WorkspacePage(
    val rev: Long, val files: List<Pair<String, WorkspaceFile>> = emptyList(),
    val matches: List<LineMatch> = emptyList(), val content: String? = null,
    val cursor: String? = null, val firstLine: Int? = null,
)
internal data class LineMatch(val path: String, val line: Int, val snippet: String)

internal fun mediaType(path: String) = when (path.substringAfterLast('.', "").lowercase()) {
    "png", "gif", "webp", "avif" -> "image/" + path.substringAfterLast('.').lowercase()
    "jpg", "jpeg" -> "image/jpeg"
    "svg" -> "image/svg+xml"
    "js", "mjs" -> "text/javascript"
    "css" -> "text/css"
    "json" -> "application/json"
    "html", "htm" -> "text/html"
    "md", "txt" -> "text/plain"
    "mp3" -> "audio/mpeg"
    "mp4" -> "video/mp4"
    "woff", "woff2" -> "font/" + path.substringAfterLast('.').lowercase()
    else -> "application/octet-stream"
}

internal fun File.workspaceText(): String? = try {
    val mime = mediaType(name)
    if ((mime.startsWith("image/") && mime != "image/svg+xml") || mime.startsWith("font/") ||
        mime.startsWith("audio/") || mime.startsWith("video/")) null
    else readBytes().decodeToString(throwOnInvalidSequence = true).takeUnless { text ->
        text.any { it.code < 32 && it !in "\t\r\n\u000c" }
    }
} catch (_: CharacterCodingException) { null }

/** Cursors bind the task, revision, filters and operation. The caller checks access on every page. */
internal class WorkspaceBrowser(
    private val snapshot: WorkspaceSnapshot, private val taskId: String, private val file: (String) -> File,
) {
    private val rev = snapshot.rev
    private class Cursor(scope: String, cursor: String?) {
        private val key = scope
        fun next(index: Int, offset: Int) = "$index.$offset." + workspaceKey(key, index.toString(), offset.toString())
        val index = cursor?.substringBefore('.')?.toIntOrNull() ?: 0
        val offset = cursor?.substringAfter('.')?.substringBefore('.')?.toIntOrNull() ?: 0
        init {
            workspaceCheck(cursor == null || index >= 0 && offset >= 0 && next(index, offset) == cursor,
                WorkspaceError.INVALID_CURSOR)
        }
    }

    fun browse(path: String?, query: String?, cursor: String?): WorkspacePage {
        val page = Cursor(workspaceKey(taskId, rev.toString(), path.orEmpty(), query.orEmpty()), cursor)
        if (path != null) workspaceCheck(ManifestValidator.isSafeRelativePath(path), WorkspaceError.INVALID_PATH)
        val paths = snapshot.tree.keys.sorted().filter { path == null || it == path || it.startsWith("$path/") }
        if (query == null) {
            val slice = paths.drop(page.index).take(16)
            val after = page.index + slice.size
            return WorkspacePage(rev, files = slice.map { it to snapshot.tree.getValue(it) },
                cursor = if (after < paths.size) page.next(after, 0) else null)
        }
        workspaceCheck(query.isNotBlank(), WorkspaceError.INVALID_PATH)
        val matches = mutableListOf<LineMatch>()
        for (i in page.index until paths.size) {
            val source = file(paths[i]).workspaceText() ?: continue
            val start = if (i == page.index) page.offset else 0
            for ((line, text) in source.lineSequence().withIndex()) {
                if (line < start) continue
                val pos = text.indexOf(query)
                if (pos < 0) continue
                if (matches.size == 12) return WorkspacePage(rev, matches = matches, cursor = page.next(i, line))
                val left = (pos - 60).coerceAtLeast(0)
                val right = (pos + query.length + 100).coerceAtMost(text.length)
                val snippet = text.substring(
                    if (text[left].isLowSurrogate()) left - 1 else left,
                    if (text[right - 1].isHighSurrogate()) right + 1 else right,
                )
                matches += LineMatch(paths[i], line + 1, snippet)
            }
        }
        return WorkspacePage(rev, matches = matches)
    }

    fun read(path: String, start: Int, end: Int?, cursor: String?): WorkspacePage {
        val page = Cursor(workspaceKey(taskId, rev.toString(), "read", path, start.toString(), end.toString()), cursor)
        val target = file(path)
        val info = snapshot.tree[path] ?: throw WorkspaceException(WorkspaceError.NOT_FOUND)
        val text = target.workspaceText()
        val files = listOf(path to info)
        if (text == null) return WorkspacePage(rev, files)
        // One-based, inclusive line range. Preserve CRLF, allow pagination inside a single long line.
        var line = 1
        var offset = 0
        while (cursor == null && line < start) {
            val newline = text.indexOf('\n', offset)
            if (newline < 0) return WorkspacePage(rev, files, content = "", firstLine = start)
            offset = newline + 1
            line++
        }
        if (cursor != null) {
            line = page.index
            offset = page.offset
        }
        val firstLine = line
        val begin = offset
        var bytes = 0
        while (offset < text.length && (end == null || line <= end)) {
            val cp = text.codePointAt(offset)
            bytes += when { cp < 128 -> 1; cp < 2048 -> 2; cp < 65536 -> 3; else -> 4 }
            if (bytes > WorkspaceService.AGENT_TEXT_BYTES) break
            if (cp == 10) line++
            offset += Character.charCount(cp)
        }
        val more = offset < text.length && (end == null || line <= end)
        return WorkspacePage(rev, files, content = text.substring(begin, offset),
            cursor = if (more) page.next(line, offset) else null, firstLine = firstLine)
    }
}
