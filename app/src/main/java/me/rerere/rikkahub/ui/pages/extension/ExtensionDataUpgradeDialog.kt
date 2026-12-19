package me.rerere.rikkahub.ui.pages.extension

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
    pending: PendingDataUpgrade, installer: ExtensionInstaller, dismiss: () -> Unit,
) = key(pending) {
    val scope = rememberCoroutineScope()
    val review = pending.review
    val info = review.identity
    var preview by remember { mutableStateOf<DataUpgradeApproval?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf(false) }
    DisposableEffect(pending) {
        onDispose { if (!submitted) pending.cancel() }
    }
    fun submit(approval: DataUpgradeApproval) {
        if (submitted) return
        if (pending.permitted?.invoke() == false) {
            clearing = false
            preview = null
            failed = true
            return
        }
        submitted = true
        dismiss()
        pending.install(approval)
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(if (clearing) R.string.extension_clear_title else R.string.extension_migration_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.extension_migration_target, packageReviewName(info.name), info.appId, info.previous ?: "—",
                    info.version, info.count))
                when {
                    clearing -> {
                        Text(stringResource(R.string.extension_reinstall_impact), color = MaterialTheme.colorScheme.error)
                        Text(stringResource(R.string.extension_reinstall_choices))
                    }
                    busy -> LinearProgressIndicator()
                    failed -> Text(stringResource(R.string.extension_preview_migration_failed), color = MaterialTheme.colorScheme.error)
                    preview != null -> Text(stringResource(R.string.extension_migration_previewed,
                        checkNotNull(info.state?.schemaVersion), info.targetSchema))
                    else -> {
                        if (review.reimport && review.canRestore) {
                            Text(stringResource(R.string.extension_reimport_data), color = MaterialTheme.colorScheme.error)
                        } else if (review.canRestore) Text(stringResource(R.string.extension_restore_match))
                        else if (review.canMigrate) Text(stringResource(R.string.extension_migration_consent))
                        else if (info.installedAt == null && !review.reimport) Text(stringResource(R.string.extension_restore_unknown))
                        else if (review.missingReader) Text(stringResource(R.string.extension_migration_reader_required))
                        else Text(stringResource(R.string.extension_data_migration_required))
                        if (!review.restoreOnly) TextButton(onClick = { clearing = true }) {
                            Text(stringResource(R.string.extension_reinstall_choose), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        },
        confirmButton = {
            when {
                clearing -> TextButton(onClick = {
                    try { submit(review.confirmDiscard(pending.permitted)) }
                    catch (_: IllegalStateException) { clearing = false; failed = true }
                }) { Text(stringResource(R.string.extension_reinstall_confirm), color = MaterialTheme.colorScheme.error) }
                preview != null -> TextButton(onClick = { submit(checkNotNull(preview)) }) {
                    Text(stringResource(R.string.extension_migration_apply))
                }
                review.canRestore && !failed -> TextButton(onClick = {
                    try { submit(review.confirmRestore(pending.permitted)) }
                    catch (_: IllegalStateException) { failed = true }
                }) {
                    Text(stringResource(if (review.reimport) R.string.extension_reimport_confirm_data
                        else R.string.extension_restore_confirm))
                }
                review.canMigrate && !failed -> TextButton(enabled = !busy, onClick = {
                    if (busy) return@TextButton
                    busy = true
                    scope.launch {
                        try { preview = installer.previewMigration(review, pending.permitted) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { failed = true }
                        finally { busy = false }
                    }
                }) { Text(stringResource(R.string.extension_migration_preview)) }
                else -> Unit
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
