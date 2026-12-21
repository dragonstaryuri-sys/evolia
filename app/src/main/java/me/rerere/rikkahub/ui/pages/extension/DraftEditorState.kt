package me.rerere.rikkahub.ui.pages.extension

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.extensions.ExtensionCreator
import me.rerere.rikkahub.data.extensions.WorkspaceError
import me.rerere.rikkahub.data.extensions.WorkspaceException
import me.rerere.rikkahub.data.extensions.WorkspaceText

internal fun workspaceErrorText(failure: Throwable): Int = when ((failure as? WorkspaceException)?.code) {
    WorkspaceError.REV_CONFLICT, WorkspaceError.EDITOR_BUSY -> R.string.workspace_conflict
    WorkspaceError.BASE_CHANGED -> R.string.workspace_base_changed
    WorkspaceError.REVIEW_REQUIRED -> R.string.extension_dev_review_required
    WorkspaceError.RUN_IN_PROGRESS -> R.string.workspace_wait_test
    WorkspaceError.INVALID_PATH, WorkspaceError.NOT_TEXT -> R.string.workspace_invalid_path
    WorkspaceError.INVALID_MANIFEST -> R.string.workspace_invalid_manifest
    WorkspaceError.NOT_FOUND -> R.string.extension_draft_missing
    WorkspaceError.RECOVERY_REQUIRED -> R.string.workspace_recovery_required
    else -> R.string.workspace_failed
}

/** Retained across rotation. All state transitions are on Main, storage is dispatched by WorkspaceService. */
internal class DraftEditorState(
    private val creator: ExtensionCreator, private val id: String,
) : ViewModel() {
    private val lease = creator.workspace.editor(id)
    private val saves = Mutex()
    private var editSequence = 0L
    var document by mutableStateOf<WorkspaceText?>(null)
        private set
    var text by mutableStateOf("")
        private set
    var dirty by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var reviewReason by mutableStateOf<Int?>(null)
        private set
    val review get() = reviewReason != null
    var needsExplicitSave by mutableStateOf(false)
        private set
    var failure by mutableStateOf<Int?>(null)
    var latest by mutableStateOf<WorkspaceText?>(null)
        private set
    var conflictRev by mutableStateOf<Long?>(null)
        private set
    val rev get() = checkNotNull(document).snapshot.rev

    fun edit(value: String) {
        if (document == null || busy || review) return
        lease.dirty()
        editSequence++
        dirty = true
        text = value
    }

    private fun replace(next: WorkspaceText) {
        document = next
        text = next.text
        dirty = false
        needsExplicitSave = false
        lease.close()
        latest = null
        conflictRev = null
        failure = null
    }

    suspend fun load(path: String?) {
        val next = try {
            creator.workspace.read(id, path).also { reviewReason = null }
        } catch (e: WorkspaceException) {
            if (e.code !in setOf(WorkspaceError.BASE_CHANGED, WorkspaceError.INVALID_MANIFEST,
                    WorkspaceError.RECOVERY_REQUIRED)) throw e
            creator.workspace.read(id, path, review = true).also {
                reviewReason = if (e.code == WorkspaceError.BASE_CHANGED) R.string.workspace_base_changed
                    else R.string.workspace_recovery_required
            }
        }
        replace(next)
    }

    suspend fun create(path: String) {
        val next = creator.createFile(id, path, rev)
        replace(WorkspaceText(next, path, ""))
    }

    /** A refresh may race typing or an explicit file switch while the workspace is read on IO. */
    suspend fun refreshIfClean(): Boolean {
        val before = document ?: return false
        val sequence = editSequence
        fun unchanged() = !dirty && !busy && !review && failure == null && document === before &&
            sequence == editSequence
        if (!unchanged()) return false
        val next = try {
            try {
                creator.workspace.read(id, before.path)
            } catch (e: WorkspaceException) {
                if (e.code != WorkspaceError.NOT_FOUND && e.code != WorkspaceError.NOT_TEXT) throw e
                creator.workspace.read(id, null)
            }
        } catch (_: WorkspaceException) {
            // Never discard the displayed document on a failed background read.
            return false
        }
        if (!unchanged() || next.snapshot.rev <= before.snapshot.rev) return false
        replace(next)
        return true
    }

    /** Discard only after the chosen replacement can be read. A deleted path falls back to the manifest. */
    suspend fun reload() = saves.withLock {
        try {
            load(document?.path)
        } catch (e: WorkspaceException) {
            if (e.code != WorkspaceError.NOT_FOUND && e.code != WorkspaceError.NOT_TEXT) throw e
            load(null)
        }
    }

    /** The conflict dialog shows this revision. Never recapture it immediately before writing. */
    suspend fun saveCopy(path: String, expectedRev: Long) = saves.withLock {
        check(dirty && conflictRev == expectedRev)
        val next = creator.workspace.write(id, path, text, expectedRev, createOnly = true)
        replace(WorkspaceText(next, path, text))
    }

    suspend fun discardOnExit() = saves.withLock {
        dirty = false
        failure = null
        lease.close()
    }

    private suspend fun report(error: Exception) {
        if (error is CancellationException) throw error
        val path = document?.path
        if (dirty && path != null && error is WorkspaceException && error.code == WorkspaceError.REV_CONFLICT) {
            latest = try { creator.workspace.read(id, path) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            conflictRev = latest?.snapshot?.rev ?: error.currentRev
        }
        failure = workspaceErrorText(error)
    }

    fun useLatestRevision() {
        val saved = latest ?: return
        if (!dirty || busy || saved.path != document?.path) return
        document = saved
        latest = null
        conflictRev = null
        failure = null
        needsExplicitSave = true
    }

    /** Serialize debounce, explicit save and lifecycle flush. An older completion cannot clear new typing. */
    suspend fun save(explicit: Boolean = false): Boolean = saves.withLock {
        if (!dirty) return@withLock true
        if (needsExplicitSave && !explicit) return@withLock false
        val before = document ?: return@withLock false
        val sequence = editSequence
        val content = text
        withContext(NonCancellable) {
            try {
                val saved = creator.saveFile(id, before.path, content, before.snapshot.rev)
                if (editSequence == sequence) replace(saved) else document = saved
                !dirty
            } catch (e: Exception) {
                if (editSequence == sequence) report(e)
                false
            }
        }
    }

    suspend fun perform(flush: Boolean = true, explicitSave: Boolean = false, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        try {
            if (!flush || save(explicitSave)) action()
            else if (needsExplicitSave) failure = R.string.workspace_explicit_save
        } catch (e: Exception) {
            report(e)
        } finally {
            busy = false
        }
    }

    override fun onCleared() { lease.close() }
}

internal fun firstDifferentLine(ours: String, disk: String): Int {
    val a = ours.lineSequence().iterator()
    val b = disk.lineSequence().iterator()
    var line = 0
    while (a.hasNext() && b.hasNext()) {
        if (a.next() != b.next()) return line
        line++
    }
    return line
}
