package me.rerere.rikkahub.data.extensions

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private val drafts get() = File(temp.root, "drafts")
    private val local get() = File(temp.root, "local")
    private val owner = WorkspaceOwner("assistant", "chat")
    private var epoch = 9L
    private var now = 1_000_000L
    private val ws by lazy { service() }

    private fun service(fault: (String) -> Unit = {}) = WorkspaceService(drafts, local, { null }, fault, nowMs = { now })
    private fun actor(call: String = "read", grant: Long = 9L) =
        WorkspaceRequest(owner, "turn", call, grant) { grant == epoch }
    private suspend fun create() = ws.create("Budget", "mini_app", agent = actor("create")).id
    private suspend fun fails(code: WorkspaceError, block: suspend () -> Any?) {
        try { block(); fail("Expected $code") } catch (e: WorkspaceException) { assertEquals(code, e.code) }
    }
    private suspend fun offer(id: String, rev: Long, bytes: ByteArray): String {
        val target = ws.assetTarget(id, owner.assistant, rev)
        return ws.offerAsset(target, epoch, { epoch }) { bytes.inputStream() }
    }

    @Test fun sandboxRequiresHostSelectionAndBindsOriginalContentAndEpoch() = runBlocking {
        val root = temp.newFolder("abcd")
        val icon = File(root, "img/icon.png").apply { parentFile!!.mkdirs() }
        val image = byteArrayOf(-1, 0, 42)
        icon.writeBytes(image)
        File(root, ".env").writeText("hidden")
        File(root, "test.tmp").writeText("intermediate")
        val id = create()
        val task = ws.assetTarget(id, owner.assistant, 1)
        val choice = WorkspaceSandboxAsset.choices(root, task, epoch).single()
        assertEquals("img/icon.png", choice.path)
        assertTrue(ws.status(id, actor()).assets.isEmpty())
        fails(WorkspaceError.DENIED) { choice.share(ws) { epoch + 1 } }
        icon.writeBytes(byteArrayOf(1, 2, 3))
        fails(WorkspaceError.CONTENT_CHANGED) { choice.share(ws) { epoch } }
        assertTrue(ws.status(id, actor()).assets.isEmpty())
        icon.writeBytes(image)
        val ref = choice.share(ws) { epoch }
        assertEquals(ref, ws.status(id, actor()).assets.single().ref)
        ws.changeFile(id, FileAction.ASSET, "web/icon.png", 1, actor("asset"), sourceRef = ref)
        assertArrayEquals(image, File(drafts, "$id/web/icon.png").readBytes())
        fails(WorkspaceError.REV_CONFLICT) { choice.share(ws) { epoch } }
    }

    @Test fun sandboxPickerRejectsLinksAddedBeforeAndAfterSelection() = runBlocking {
        val root = temp.newFolder("abcd")
        val image = File(root, "image.png").apply { writeBytes(byteArrayOf(0, 1)) }
        val target = ws.assetTarget(create(), owner.assistant, 1)
        val choice = WorkspaceSandboxAsset.choices(root, target, epoch).single()
        val external = temp.newFile("external").apply { writeBytes(image.readBytes()) }
        assertTrue(image.delete())
        Files.createSymbolicLink(image.toPath(), external.toPath())
        assertTrue(runCatching { WorkspaceSandboxAsset.choices(root, target, epoch) }.isFailure)
        fails(WorkspaceError.INVALID_SOURCE) { choice.share(ws) { epoch } }
        assertTrue(ws.status(target.draft, actor()).assets.isEmpty())
    }

    @Test fun listSearchAndLineRangeCursorsBindTheRevisionAndQuery() = runBlocking {
        val id = create()
        for (i in 1..18) ws.write(id, "src/$i.txt", "row $i\nline\nend", i.toLong(), actor("w$i"))
        val list = ws.browse(id, actor(), "src", null, null)
        val more = ws.browse(id, actor(), "src", null, list.cursor!!)
        assertEquals(16, list.files.size)
        assertEquals(18, (list.files + more.files).distinct().size)
        assertNull(more.cursor)
        val hits = ws.browse(id, actor(), null, "row", null)
        val last = ws.browse(id, actor(), null, "row", hits.cursor!!)
        assertEquals(12, hits.matches.size)
        assertEquals(6, last.matches.size)
        assertTrue(hits.matches.all { it.line == 1 })
        fails(WorkspaceError.INVALID_CURSOR) { ws.browse(id, actor(), null, "other", hits.cursor) }
        assertEquals("line\n", ws.readPage(id, actor(), "src/1.txt", 2, 2, null).content)
        ws.write(id, "src/1.txt", "new", 19, actor("edit"))
        fails(WorkspaceError.INVALID_CURSOR) { ws.browse(id, actor(), "src", null, list.cursor) }
    }

    @Test fun segmentedTextDoesNotSplitSurrogatesAndPatchDoesNotRewriteAnAmbiguousMatch() = runBlocking {
        val id = create()
        val content = "a".repeat(8191) + "😃测\r\n尾行"
        val ref = offer(id, 1, content.encodeToByteArray())
        ws.changeFile(id, FileAction.ASSET, "big.txt", 1, actor("asset"), sourceRef = ref)
        val first = ws.readPage(id, actor(), "big.txt", 1, null, null)
        val last = ws.readPage(id, actor(), "big.txt", 1, null, first.cursor!!)
        assertEquals(8191, first.content!!.length)
        assertEquals(content, first.content + last.content)
        fails(WorkspaceError.NO_UNIQUE_MATCH) { ws.patch(id, "big.txt", 2, "aa", "", actor("no")) }
        fails(WorkspaceError.NO_UNIQUE_MATCH) { ws.patch(id, "big.txt", 2, "missing", "", actor("no")) }
        repeat(2) { assertEquals(3L, ws.patch(id, "big.txt", 2, "尾行", "last", actor("p")).rev) }
        assertEquals("last", ws.readPage(id, actor(), "big.txt", 2, 2, null).content)
        fails(WorkspaceError.REV_CONFLICT) { ws.patch(id, "big.txt", 2, "last", "", actor("other")) }
    }

    @Test fun binaryCopyMoveAndDeleteNeedOneBoundConfirmationAndPreserveBytes() = runBlocking {
        val id = create()
        val body = byteArrayOf(0, -1, 13, 10, 55)
        val ref = offer(id, 1, body)
        repeat(2) { assertEquals(2L, ws.changeFile(id, FileAction.ASSET, "img/a.png", 1, actor("a"), sourceRef = ref).rev) }
        assertTrue(ws.status(id, actor()).assets.isEmpty())
        val read = ws.readPage(id, actor(), "img/a.png", 1, null, null)
        assertNull(read.content)
        assertEquals(ZipPackageReader.sha256(body), read.files.single().second.hash)
        ws.changeFile(id, FileAction.COPY, "img/a.png", 2, actor("copy"), "img/b.png")
        repeat(2) { ws.changeFile(id, FileAction.MOVE, "img/b.png", 3, actor("move"), "c.png") }
        assertArrayEquals(body, File(drafts, "$id/c.png").readBytes())
        assertFalse(File(drafts, "$id/img/b.png").exists())
        suspend fun delete() = ws.changeFile(id, FileAction.DELETE, "img/a.png", 4, actor("del"))
        fails(WorkspaceError.CONFIRMATION_REQUIRED) { delete() }
        val pending = ws.decisions.value.getValue(id)
        assertEquals("pending", ws.status(id, actor()).decisionState)
        assertTrue(ws.decideFile(pending, false) { epoch })
        assertEquals("declined", ws.status(id, actor()).decisionState)
        assertFalse(ws.decideFile(pending, true) { epoch })
        fails(WorkspaceError.CONFIRMATION_REQUIRED) { delete() }
        assertTrue(ws.decideFile(ws.decisions.value.getValue(id), true) { epoch })
        assertEquals("approved", ws.status(id, actor()).decisionState)
        repeat(2) { assertEquals(5L, delete().rev) }
        assertNull(ws.status(id, actor()).decisionState)
        assertFalse(File(drafts, "$id/img/a.png").exists())
        assertArrayEquals(body, File(drafts, "$id/c.png").readBytes())
    }

    @Test fun aSecondRemovalCannotReplaceAPendingOrApprovedFirstRequest() = runBlocking {
        val id = create()
        suspend fun remove(path: String) = ws.changeFile(id, FileAction.DELETE, path, 1, actor("remove:$path"))
        fails(WorkspaceError.CONFIRMATION_REQUIRED) { remove("README.md") }
        val first = ws.decisions.value.getValue(id)
        fails(WorkspaceError.CONFIRMATION_BUSY) { remove("web/index.html") }
        fails(WorkspaceError.CONFIRMATION_REQUIRED) { remove("README.md") }
        assertEquals(first, ws.status(id, actor()).decision)
        assertTrue(ws.decideFile(first, true) { epoch })
        fails(WorkspaceError.CONFIRMATION_BUSY) { remove("web/index.html") }
        assertEquals(first, ws.status(id, actor()).decision)
        assertEquals(2L, remove("README.md").rev)
        fails(WorkspaceError.REV_CONFLICT) { remove("web/index.html") }
        assertTrue(File(drafts, "$id/web/index.html").isFile)
    }

    @Test fun aliasesAreDistinctAndCannotBePathsOrReplaceAnApproval() = runBlocking {
        val id = create()
        val target = ws.assetTarget(id, owner.assistant, 1)
        suspend fun share(label: String) = ws.offerAsset(target, epoch, { epoch }, label = label) {
            byteArrayOf(1, 2, 3).inputStream()
        }
        fails(WorkspaceError.INVALID_SOURCE) { share("images/icon.png") }
        val logo = share("图标")
        val background = share("背景")
        val duplicate = share("背景")
        val sources = ws.status(id, actor()).assets.associate { it.ref to it.alias }
        assertEquals(3, sources.values.toSet().size)
        assertEquals(assetAlias(logo, "图标"), sources[logo])
        assertNotEquals(sources[background], sources[duplicate])
        fails(WorkspaceError.CONFIRMATION_REQUIRED) {
            ws.changeFile(id, FileAction.ASSET, "README.md", 1, actor("replace"), sourceRef = logo)
        }
        assertEquals(sources[logo], ws.status(id, actor()).decision?.sourceAlias)
    }

    @Test fun revokedOrChangedSourcesCannotReplaceFilesOrLeakAcrossTasks() = runBlocking {
        val id = create()
        val bytes = byteArrayOf(0, 2, 3)
        val ref = offer(id, 1, bytes)
        val foreign = ws.create("Another", "tool", agent = actor("second")).id
        fails(WorkspaceError.INVALID_SOURCE) {
            ws.changeFile(foreign, FileAction.ASSET, "b", 1, actor("asset"), sourceRef = ref)
        }
        ws.open(id, actor(), true)
        bytes[0] = 42
        fails(WorkspaceError.CONTENT_CHANGED) {
            ws.changeFile(id, FileAction.ASSET, "b", 1, actor("asset"), sourceRef = ref)
        }
        assertFalse(File(drafts, "$id/b").exists())
        epoch++
        assertTrue(ws.status(id, actor(grant = epoch)).assets.isEmpty())
        fails(WorkspaceError.DENIED) { ws.status(id, actor()) }
        val target = ws.assetTarget(id, owner.assistant, 1)
        fails(WorkspaceError.DENIED) { ws.offerAsset(target, 9, { epoch }) { error("must not open") } }
    }

    @Test fun replacingAnAssetBindsTheConfirmationToTheSourceAndRevision() = runBlocking {
        val id = create()
        val a = offer(id, 1, byteArrayOf(1))
        val b = offer(id, 1, byteArrayOf(2))
        suspend fun overwrite(ref: String) = ws.changeFile(id, FileAction.ASSET, "README.md", 1, actor("replace"), sourceRef = ref)
        fails(WorkspaceError.CONFIRMATION_REQUIRED) { overwrite(a) }
        assertTrue(ws.decideFile(ws.decisions.value.getValue(id), true) { epoch })
        fails(WorkspaceError.CONFIRMATION_BUSY) { overwrite(b) }
        assertEquals("approved", ws.status(id, actor()).decisionState)
        now += 600_001
        val fresh = offer(id, 1, byteArrayOf(2))
        fails(WorkspaceError.CONFIRMATION_REQUIRED) { overwrite(fresh) }
        val request = ws.decisions.value.getValue(id)
        assertFalse(ws.decideFile(request, true) { epoch + 1 })
        fails(WorkspaceError.CONFIRMATION_REQUIRED) { overwrite(fresh) }
        assertTrue(ws.decideFile(ws.decisions.value.getValue(id), true) { epoch })
        assertEquals(2L, overwrite(fresh).rev)
        assertArrayEquals(byteArrayOf(2), File(drafts, "$id/README.md").readBytes())
    }

    @Test fun noOverwriteTraversalReservedDirectoryOrRecursiveDeletion() = runBlocking {
        val id = create()
        for (path in listOf("../escape", "/absolute", "web", "web/index.html", "workspace.json", "manifest.json",
            "WEB/INDEX.HTML", "foo/.evolia-lock", "README.md/child")) {
            fails(WorkspaceError.INVALID_PATH) { ws.changeFile(id, FileAction.MOVE, "README.md", 1, actor(), path) }
        }
        fails(WorkspaceError.INVALID_PATH) { ws.changeFile(id, FileAction.DELETE, "manifest.json", 1, actor()) }
        fails(WorkspaceError.INVALID_PATH) { ws.changeFile(id, FileAction.DELETE, "web", 1, actor()) }
        val outer = temp.newFile("outside")
        Files.createSymbolicLink(File(drafts, "$id/link").toPath(), outer.toPath())
        fails(WorkspaceError.INVALID_PATH) { ws.browse(id, actor(), null, null, null) }
        assertEquals(0L, outer.length())
    }

    @Test fun streamLimitAndInterruptedStreamLeaveNoPartialFile() = runBlocking {
        val id = create()
        fails(WorkspaceError.QUOTA_EXCEEDED) {
            offer(id, 1, ByteArray(PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES.toInt() + 1))
        }
        val target = ws.assetTarget(id, owner.assistant, 1)
        var opens = 0
        val ref = ws.offerAsset(target, epoch, { epoch }) {
            if (opens++ != 0) throw IOException()
            byteArrayOf(1).inputStream()
        }
        fails(WorkspaceError.IO_ERROR) {
            ws.changeFile(id, FileAction.ASSET, "bad", 1, actor("fail"), sourceRef = ref)
        }
        assertTrue(File(local, "tmp").listFiles().orEmpty().isEmpty())
        assertEquals(1L, ws.open(id).rev)
        assertFalse(File(drafts, "$id/bad").exists())
    }

    @Test fun atomicMoveAtEachJournalBoundaryCanBeReplayedExactlyOnce() = runBlocking {
        for (point in listOf("intent", "files", "metadata")) {
            val id = ws.create(point, "mini_app", agent = actor("new-$point")).id
            val first = AtomicBoolean(true)
            val crash = service { if (it == point && first.getAndSet(false)) throw Error("stop") }
            val call = actor("move-$point")
            try { crash.changeFile(id, FileAction.MOVE, "README.md", 1, call, "dest/note.md"); fail() }
            catch (e: Error) { assertEquals("stop", e.message) }
            val result = service().changeFile(id, FileAction.MOVE, "README.md", 1, call, "dest/note.md")
            assertEquals(2L, result.rev)
            assertTrue("dest/note.md" in result.tree)
            assertFalse("README.md" in result.tree)
        }
    }

    @Test fun expiredFilePermissionsAndStalePickerDoNotOpenOrChangeAnything() = runBlocking {
        val id = create()
        val ref = offer(id, 1, byteArrayOf(1))
        val target = ws.assetTarget(id, owner.assistant, 1)
        fails(WorkspaceError.CONFIRMATION_REQUIRED) {
            ws.changeFile(id, FileAction.DELETE, "README.md", 1, actor("delete"))
        }
        val request = ws.decisions.value.getValue(id)
        now += 10 * 60_000
        assertFalse(ws.decideFile(request, true) { epoch })
        assertTrue(ws.status(id, actor()).assets.isEmpty())
        fails(WorkspaceError.INVALID_SOURCE) {
            ws.changeFile(id, FileAction.ASSET, "tmp.png", 1, actor("a"), sourceRef = ref)
        }
        ws.write(id, "README.md", "new", 1, actor("edit"))
        fails(WorkspaceError.REV_CONFLICT) {
            ws.offerAsset(target, epoch, { epoch }) { error("stale picker must not read source") }
        }
        assertEquals("new", ws.read(id, "README.md").text)
    }
}
