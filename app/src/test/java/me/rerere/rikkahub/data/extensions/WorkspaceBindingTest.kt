package me.rerere.rikkahub.data.extensions

import java.io.File
import java.io.IOException
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.ui.pages.extension.DraftBinding
import me.rerere.rikkahub.ui.pages.extension.draftBinding
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceBindingTest {
    @get:Rule val temp = TemporaryFolder()
    private val chat = Uuid.random()
    private fun service() = WorkspaceService(File(temp.root, "drafts"), File(temp.root, "private"), { null })
    private fun actor(conversation: Uuid = chat, assistant: String = "main") =
        WorkspaceRequest(WorkspaceOwner(assistant, conversation.toString()), "turn", Uuid.random().toString(), 1) { true }

    private suspend fun fails(code: WorkspaceError, action: suspend () -> Any?) {
        val failure = runCatching { action() }.exceptionOrNull()
        assertEquals(failure.toString(), code, (failure as? WorkspaceException)?.code)
    }

    @Test fun lookupErrorsAndUntitledChatsDoNotAuthorizeRelease() = runBlocking {
        val ws = service()
        val id = ws.create("Bound", "tool", agent = actor()).id
        val task = checkNotNull(ws.observeBinding(id).first())
        assertEquals(DraftBinding.Unavailable, ws.draftBinding(id) { flow { throw IOException() } }.first())
        assertEquals(DraftBinding.Bound(task, ""), ws.draftBinding(id) { flowOf("") }.first())
        assertEquals(DraftBinding.Bound(task, null), ws.draftBinding(id) { flowOf(null) }.first())
        for (title in listOf("", " ", "Restored")) {
            assertFalse(ws.releaseDeletedConversation(task) { assertEquals(chat, it); title })
        }
        fails(WorkspaceError.IO_ERROR) { ws.releaseDeletedConversation(task) { throw IOException() } }
        fails(WorkspaceError.REVIEW_REQUIRED) { ws.validate(id, 1, forInstall = true) { _, _ -> error("blocked") } }
        fails(WorkspaceError.REVIEW_REQUIRED) { ws.install(id, 1) { error("blocked") } }
        assertEquals(task, ws.observeBinding(id).first())
    }

    @Test fun releaseAfterRestartPreservesDraftAndAnotherActivePointer() = runBlocking {
        val ws = service()
        val draft = ws.create("Original", "tool", agent = actor())
        val task = checkNotNull(ws.observeBinding(draft.id).first())
        val second = ws.create("Second", "tool", agent = actor())
        val reopened = service()
        assertEquals(task, reopened.observeBinding(draft.id).first())
        assertTrue(reopened.releaseDeletedConversation(task) { null })
        assertFalse(reopened.releaseDeletedConversation(task) { null })
        assertNull(reopened.observeBinding(draft.id).first())
        assertEquals(draft, reopened.open(draft.id))
        fails(WorkspaceError.DENIED) { reopened.read(draft.id, null, actor()) }
        assertEquals(second.id, reopened.read(second.id, null, actor()).snapshot.id)
        fails(WorkspaceError.REV_CONFLICT) { reopened.install(draft.id, 1) { error("must validate") } }
    }

    @Test fun oldDecisionCannotReleaseATakeoverNewRevisionOrDirtyEditor() = runBlocking {
        val ws = service()
        val id = ws.create("Bound", "tool", agent = actor()).id
        val original = checkNotNull(ws.observeBinding(id).first())
        // 不同主助手需要接管；同一主助手的其他会话直接共享（2026-12-26 仓库决定）。
        val recipient = actor(Uuid.random(), assistant = "second")
        fails(WorkspaceError.TAKEOVER_REQUIRED) { ws.open(id, recipient, true) }
        assertTrue(ws.decide(ws.requests.value.getValue(id), true) { 1L })
        val transferred = checkNotNull(ws.observeBinding(id).first())
        assertEquals(original.rev, transferred.rev)
        assertFalse(ws.releaseDeletedConversation(original) { null })
        ws.write(id, "notes.txt", "agent", 1, recipient)
        assertFalse(ws.releaseDeletedConversation(transferred) { null })
        val current = checkNotNull(ws.observeBinding(id).first())
        val editor = ws.editor(id)
        editor.dirty()
        fails(WorkspaceError.EDITOR_BUSY) { ws.releaseDeletedConversation(current) { null } }
        assertEquals(current, ws.observeBinding(id).first())
        editor.close()
        ws.write(id, "notes.txt", "manual", 2)
        // 人工保存不再解除助手绑定，任务跟随新修订与摘要。
        val afterManual = checkNotNull(ws.observeBinding(id).first())
        assertEquals(3L, afterManual.rev)
        assertEquals(transferred.owner, afterManual.owner)
        assertEquals(DraftBinding.Bound(afterManual, "Chat"), ws.draftBinding(id) { flowOf("Chat") }.first())
        assertFalse(ws.releaseDeletedConversation(current) { null })
    }
}
