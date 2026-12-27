package me.rerere.rikkahub.ui.pages.extension

import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteFullException
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.extensions.DataUpgradeApproval
import me.rerere.rikkahub.data.extensions.DataUpgradeReview
import me.rerere.rikkahub.data.extensions.ExtensionInstaller
import me.rerere.rikkahub.ui.components.extension.packageReviewName

internal class PendingDataUpgrade(
    val review: DataUpgradeReview,
    val cancel: () -> Unit = {},
    val permitted: (() -> Boolean)? = null,
    val install: (DataUpgradeApproval) -> Unit,
)

/** The first authorization can only run a read-only preview. Destructive replacement is a separate choice. */
@Composable
internal fun ExtensionDataUpgradeDialog(
    pending: PendingDataUpgrade, installer: ExtensionInstaller, onCancel: (() -> Unit)? = null, dismiss: () -> Unit,
) = key(pending) {
    val scope = rememberCoroutineScope()
    val review = pending.review
    val info = review.identity
    var preview by remember { mutableStateOf<DataUpgradeApproval?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableIntStateOf(0) }
    var expired by remember { mutableStateOf(review.remainingMs(pending.permitted) == 0L) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    val processed by review.processed.collectAsState()
    var submitted by remember { mutableStateOf(false) }
    fun active(): Boolean {
        if (expired || submitted) return false
        if (review.remainingMs(pending.permitted) > 0L) return true
        expired = true
        clearing = false
        previewJob?.cancel()
        preview?.cancel()
        preview = null
        return false
    }
    LaunchedEffect(pending) {
        // Host eligibility can change without a Compose state write. Recheck again on every action.
        while (active()) delay(review.remainingMs(pending.permitted).coerceIn(1L, 1_000L))
    }
    DisposableEffect(pending) {
        onDispose {
            if (!submitted) {
                preview?.cancel()
                pending.cancel()
            }
        }
    }
    fun submit(approval: DataUpgradeApproval) {
        if (submitted) return
        if (!active()) {
            approval.cancel()
            return
        }
        submitted = true
        dismiss()
        pending.install(approval)
    }
    AlertDialog(
        onDismissRequest = onCancel ?: dismiss,
        title = { Text(stringResource(if (clearing) R.string.extension_clear_title else R.string.extension_migration_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.extension_migration_target, packageReviewName(info.name), info.appId, info.previous ?: "—",
                    info.version, info.count))
                when {
                    expired -> Text(stringResource(R.string.extension_migration_expired),
                        color = MaterialTheme.colorScheme.error)
                    clearing -> {
                        Text(stringResource(R.string.extension_reinstall_impact), color = MaterialTheme.colorScheme.error)
                        Text(stringResource(R.string.extension_reinstall_choices))
                    }
                    busy -> {
                        LinearProgressIndicator()
                        Text(stringResource(R.string.extension_migration_progress, processed, info.count))
                    }
                    preview != null -> Text(stringResource(R.string.extension_migration_previewed,
                        checkNotNull(info.state?.schemaVersion), info.targetSchema))
                    else -> {
                        if (failure != 0) {
                            Text(stringResource(failure), color = MaterialTheme.colorScheme.error)
                        } else if (review.invalidRecord != null) {
                            Text(stringResource(R.string.extension_restore_invalid_row, review.invalidRecord),
                                color = MaterialTheme.colorScheme.error)
                        } else if (review.reimport && review.canRestore) {
                            Text(stringResource(R.string.extension_reimport_data), color = MaterialTheme.colorScheme.error)
                        } else if (review.canRestore) Text(stringResource(R.string.extension_restore_match))
                        else if (review.canMigrate) Text(stringResource(R.string.extension_migration_consent))
                        else if (info.installedAt == null && !review.reimport) Text(stringResource(R.string.extension_restore_unknown))
                        else if (review.missingReader) Text(stringResource(R.string.extension_migration_reader_required))
                        else Text(stringResource(R.string.extension_data_migration_required))
                        if (!review.restoreOnly) {
                            TextButton(onClick = { advanced = !advanced }) {
                                Text(stringResource(if (advanced) R.string.extension_hide_advanced
                                    else R.string.extension_show_advanced))
                            }
                            if (advanced) TextButton(onClick = {
                                if (active()) {
                                    advanced = false
                                    clearing = true
                                }
                            }) {
                                Text(stringResource(R.string.extension_reinstall_choose), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                expired -> Unit
                clearing -> TextButton(onClick = {
                    if (!active()) return@TextButton
                    try { submit(review.confirmDiscard(pending.permitted)) }
                    catch (_: IllegalStateException) {
                        clearing = false
                        if (active()) failure = R.string.extension_preview_migration_failed
                    }
                }) { Text(stringResource(R.string.extension_reinstall_confirm), color = MaterialTheme.colorScheme.error) }
                preview != null -> TextButton(onClick = { preview?.let(::submit) }) {
                    Text(stringResource(R.string.extension_migration_apply))
                }
                review.canRestore && failure == 0 -> TextButton(onClick = {
                    if (!active()) return@TextButton
                    try { submit(review.confirmRestore(pending.permitted)) }
                    catch (_: IllegalStateException) { if (active()) failure = R.string.extension_preview_migration_failed }
                }) {
                    Text(stringResource(if (review.reimport) R.string.extension_reimport_confirm_data
                        else R.string.extension_restore_confirm))
                }
                review.canMigrate -> TextButton(enabled = !busy, onClick = {
                    if (busy || !active()) return@TextButton
                    busy = true
                    previewJob = scope.launch {
                        try {
                            val approval = installer.previewMigration(review, pending.permitted)
                            if (active()) preview = approval else approval.cancel()
                        }
                        catch (e: CancellationException) { throw e }
                        catch (_: SQLiteFullException) { failure = R.string.extension_migration_space }
                        catch (_: SQLiteConstraintException) { failure = R.string.extension_migration_conflict }
                        catch (_: Exception) { failure = R.string.extension_preview_migration_failed }
                        finally {
                            busy = false
                            previewJob = null
                            active()
                        }
                    }
                }) { Text(stringResource(if (failure == 0) R.string.extension_migration_preview
                    else R.string.extension_migration_retry)) }
                else -> Unit
            }
        },
        dismissButton = { TextButton(onClick = onCancel ?: dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
