package me.rerere.rikkahub.ui.pages.extension

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.extensions.*
import me.rerere.rikkahub.ui.context.LocalToaster
import org.koin.compose.koinInject

/** Shared by the workshop and chat. No filename or destination is taken from a model response. */
@Composable
internal fun ExtensionExportDialog(
    target: InstalledExtension, request: ExportReview? = null,
    permitted: () -> Boolean = { true }, finish: (String) -> Unit,
) {
    val installer = koinInject<ExtensionInstaller>()
    val store = koinInject<SettingsStore>()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val toaster = LocalToaster.current
    var choice by remember(target.appId, target.installedAt, request?.id) { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var files by remember(target.appId, target.installedAt, request?.id) { mutableStateOf<WorkspaceTree?>(null) }
    var failed by remember(target.appId, target.installedAt, request?.id) { mutableStateOf(false) }
    var missingAsset by remember(target.appId, target.installedAt, request?.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(target.appId, target.installedAt, request?.id) {
        try {
            val tree = installer.exportInventory(target)
            check(request == null || request.matches(target) && request.digest == tree.digest())
            files = tree
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (e: ExtensionPackageExport.MissingAsset) { missingAsset = e.source; failed = true }
        catch (_: Exception) { failed = true }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        val allow = choice
        val inventory = files
        if (uri == null || allow == null || inventory == null) {
            finish("cancelled")
        } else scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    check(permitted())
                    val settings = store.settingsFlow.first { !it.init }
                    installer.export(target, allow, ExtensionPackageExport.sensitiveValues(settings), inventory) { verified ->
                        check(permitted())
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { out ->
                            check(permitted())
                            verified.inputStream().use { input -> check(input.copyTo(out) == verified.length()) }
                        }
                    }
                }
                toaster.show(context.getString(R.string.extension_toast_export_success))
                finish("exported")
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                toaster.show(context.getString(R.string.extension_export_rejected))
                finish("failed")
            }
        }
    }
    val inventory = remember(files) { files?.let { ExtensionPackageExport.publishable(it, target.manifest) } }
    val assets = remember(inventory) { inventory?.let(ExtensionPackageExport::reviewAssets).orEmpty() }
    AlertDialog(
        onDismissRequest = { if (!busy) finish("declined") },
        title = { Text(stringResource(R.string.extension_export_package)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${target.name} · ${target.appId} · ${target.version}")
                Text(stringResource(R.string.extension_export_origins,
                    sourceLabel(target.createdOrigin), sourceLabel(target.sourceType),
                    stringResource(if (target.manifest.isModificationAllowed) R.string.extension_export_allow
                        else R.string.extension_export_deny)), style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.extension_export_dialog_body))
                for (allow in listOf(false, true)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = choice == allow, enabled = !busy, onClick = { choice = allow })
                        Column {
                            Text(stringResource(if (allow) R.string.extension_export_allow else R.string.extension_export_deny))
                            Text(stringResource(if (allow) R.string.extension_export_allow_desc else R.string.extension_export_deny_desc),
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                if (choice == true && !target.manifest.isModificationAllowed) {
                    Text(stringResource(R.string.extension_export_widen_policy), color = MaterialTheme.colorScheme.error)
                }
                when {
                    missingAsset != null -> Text(stringResource(R.string.extension_export_missing_asset, missingAsset.orEmpty()),
                        color = MaterialTheme.colorScheme.error)
                    failed -> Text(stringResource(R.string.extension_export_rejected), color = MaterialTheme.colorScheme.error)
                    inventory == null || busy -> LinearProgressIndicator()
                    else -> {
                        Text(stringResource(R.string.extension_export_inventory, inventory.size))
                        Text(stringResource(R.string.extension_export_scope), style = MaterialTheme.typography.bodySmall)
                        Text((inventory.keys - assets.toSet()).sorted().joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                        if (assets.isNotEmpty()) {
                            Text(stringResource(R.string.extension_export_asset_review, assets.size))
                            Text(assets.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = choice != null && !busy && inventory != null && !failed, onClick = {
                if (!permitted()) finish("expired")
                else {
                    busy = true
                    try { launcher.launch("${target.appId}_${target.version}.evolia") }
                    catch (_: Exception) { busy = false; failed = true }
                }
            }) { Text(stringResource(R.string.extension_action_export)) }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { finish("declined") }) { Text(stringResource(R.string.cancel)) }
        },
    )
}
