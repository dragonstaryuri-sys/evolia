package me.rerere.rikkahub.ui.pages.extension

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.core.data.repository.ConversationRepository
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.extensions.WorkspaceService
import me.rerere.rikkahub.data.extensions.WorkspaceTask
import org.koin.compose.koinInject

internal sealed interface DraftBinding {
    data object Manual : DraftBinding
    data object Unavailable : DraftBinding
    data class Bound(val task: WorkspaceTask, val title: String?) : DraftBinding
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun WorkspaceService.draftBinding(
    id: String, titles: (Uuid) -> Flow<String?>,
): Flow<DraftBinding> = observeBinding(id).flatMapLatest { task ->
    if (task == null) return@flatMapLatest flowOf(DraftBinding.Manual)
    flow<DraftBinding> {
        titles(Uuid.parse(task.owner.conversation)).collect { title -> emit(DraftBinding.Bound(task, title)) }
    }.catch { emit(DraftBinding.Unavailable) }
}.catch { emit(DraftBinding.Unavailable) }

@Composable
internal fun DraftBindingRow(id: String, editor: DraftEditorState, workspace: WorkspaceService) {
    val chats = koinInject<ConversationRepository>()
    val binding by remember(id, workspace, chats) {
        workspace.draftBinding(id, chats::observeConversationTitle)
    }.collectAsStateWithLifecycle(initialValue = null)
    val current = binding ?: return
    val inset = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
    if (current !is DraftBinding.Bound) {
        Text(stringResource(if (current == DraftBinding.Manual) R.string.workspace_unbound
            else R.string.workspace_binding_unavailable), modifier = inset.padding(vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }

    val task = current.task
    val settings by koinInject<SettingsStore>().settingsFlow.collectAsStateWithLifecycle()
    val assistant = settings.assistants.firstOrNull { it.id.toString() == task.owner.assistant }
        ?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.workspace_owner_fallback, task.owner.assistant.take(8))
    val missing = current.title == null
    val label = current.title?.let { title ->
        val chat = title.ifBlank { stringResource(R.string.workspace_chat_untitled, task.owner.conversation.take(8)) }
        stringResource(R.string.workspace_bound, assistant, chat)
    } ?: stringResource(R.string.workspace_chat_deleted, assistant)
    val canRelease = missing && !editor.review && !editor.busy && !editor.dirty &&
        editor.document?.snapshot?.rev == task.rev
    var showDetails by remember(current) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Row(modifier = inset, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).clickable(enabled = !missing) { showDetails = true }.padding(vertical = 8.dp))
        if (missing && !editor.review) {
            TextButton(enabled = canRelease, onClick = { showDetails = true }) {
                Text(stringResource(R.string.workspace_release))
            }
        }
    }
    if (!showDetails) return
    AlertDialog(
        onDismissRequest = { showDetails = false },
        title = { Text(stringResource(if (missing) R.string.workspace_release else R.string.workspace_binding_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(label)
                Text(stringResource(if (missing) R.string.workspace_release_info else R.string.extension_dev_review_required),
                    modifier = Modifier.padding(top = 12.dp))
            }
        },
        confirmButton = {
            TextButton(enabled = !missing || canRelease, onClick = {
                showDetails = false
                if (canRelease) scope.launch {
                    editor.perform(flush = false) {
                        if (!workspace.releaseDeletedConversation(task, chats::getConversationTitleById)) {
                            editor.failure = R.string.workspace_binding_changed
                        }
                    }
                }
            }) { Text(stringResource(if (missing) R.string.workspace_release else R.string.extension_btn_got_it)) }
        },
        dismissButton = {
            if (missing) TextButton(onClick = { showDetails = false }) { Text(stringResource(R.string.cancel)) }
        },
    )
}
