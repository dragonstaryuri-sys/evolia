package me.rerere.rikkahub.ui.components.extension

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import me.rerere.rikkahub.data.extensions.ExtensionInstallReview
import me.rerere.rikkahub.data.extensions.ExtensionRules
import me.rerere.rikkahub.data.extensions.PermissionUse
import me.rerere.rikkahub.data.extensions.ExtensionPermissions

/**
 * 扩展权限显示名（安装确认弹窗 / Mini App 运行时授权弹窗共用）。
 * 文案走 strings.xml（extension_perm_*）；未收录的权限代码原样返回。
 * 非 Composable（供 remember 计算 / suspend 流程使用），需传入 Context。
 */
fun permissionDisplayName(context: Context, permission: String): String = when (permission) {
    ExtensionPermissions.STORAGE_READ -> context.getString(R.string.extension_perm_storage_read)
    ExtensionPermissions.STORAGE_WRITE -> context.getString(R.string.extension_perm_storage_write)
    ExtensionPermissions.NETWORK_REQUEST -> context.getString(R.string.extension_perm_network_request)
    ExtensionPermissions.UI_TOAST -> context.getString(R.string.extension_perm_ui_toast)
    ExtensionPermissions.UI_DIALOG -> context.getString(R.string.extension_perm_ui_dialog)
    else -> permission
}

internal fun permissionUsesText(context: Context, uses: Collection<PermissionUse>): String =
    uses.groupBy { it.toolId }.entries.joinToString("\n") { (tool, permissions) ->
        val label = if (tool == null) context.getString(R.string.extension_scope_page)
            else context.getString(R.string.extension_scope_tool, tool)
        context.getString(R.string.extension_scope_row, label, permissions.joinToString { permissionDisplayName(context, it.permission) })
    }

// Keep untrusted display names from adding fake rows or changing the direction of review labels.
private val reviewControlChars = Regex("""[\p{Cc}\p{Zl}\p{Zp}\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]""")

internal fun packageReviewName(name: String): String {
    val display = if (name.length > 96) name.take(96).dropLastWhile { it.isHighSurrogate() } + "…" else name
    return display.replace(reviewControlChars, " ")
}

/** Installing and granting access are independent decisions, even for a permission-free update. */
@Composable
internal fun ExtensionPermissionDialog(
    request: ExtensionInstallReview,
    onConfirm: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val missing = request.missing
    val action = stringResource(when {
        missing != null -> R.string.extension_reimport_action
        request.target != null -> R.string.extension_action_update
        else -> R.string.extension_action_install
    })
    var grant by remember(request) { mutableStateOf(false) }
    val declared = ExtensionRules.uses(request.manifest)
    ConfirmDialog(
        onDismissRequest = onDismiss,
        onConfirm = { onConfirm(grant && request.addedUses.isNotEmpty()) },
        title = action,
        confirmText = action,
        dismissText = stringResource(R.string.cancel),
        content = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (missing != null) {
                    Text(stringResource(R.string.extension_reimport_source), color = MaterialTheme.colorScheme.error)
                    Text(stringResource(R.string.extension_reimport_compare, packageReviewName(missing.name),
                        missing.version, packageReviewName(request.manifest.name), request.manifest.version,
                        request.manifest.appId, request.manifest.storage?.schemaVersion ?: 1))
                    Text(stringResource(R.string.extension_reimport_impact))
                } else {
                    Text(stringResource(R.string.extension_zip_review, packageReviewName(request.manifest.name), request.manifest.appId,
                        request.target?.version ?: "—", request.manifest.version,
                        request.target?.storageSchemaVersion?.toString() ?: "—", request.manifest.storage?.schemaVersion ?: 1))
                }
                Text(stringResource(R.string.extension_info_permissions))
                Text(if (declared.isEmpty()) stringResource(R.string.extension_none) else permissionUsesText(context, declared))
                if (request.addedUses.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = grant, onCheckedChange = { grant = it })
                        Text(if (missing != null) stringResource(R.string.extension_reimport_grant)
                            else stringResource(R.string.extension_scope_grant, permissionUsesText(context, request.addedUses)))
                    }
                }
            }
        },
    )
}
