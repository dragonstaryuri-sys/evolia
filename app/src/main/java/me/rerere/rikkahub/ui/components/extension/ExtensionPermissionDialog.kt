package me.rerere.rikkahub.ui.components.extension

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import me.rerere.rikkahub.data.extensions.ExtensionManifest
import me.rerere.rikkahub.data.extensions.ExtensionPermissions
import java.io.File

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

/**
 * 待用户确认权限的安装/更新请求（2026-11-19 需求：安装时请求权限，
 * 被拒则不安装）。二选一提供来源：[tempZipFile]（.evolia 导入）或
 * [sourceDir]（本地创建工作区）。
 */
data class PendingExtensionPermissionRequest(
    val manifest: ExtensionManifest,
    /** 本次需要新授权的权限清单（更新时仅含新增权限） */
    val permissions: List<String>,
    val isUpdate: Boolean,
    val tempZipFile: File? = null,
    val sourceDir: File? = null,
) {
    val extensionName: String
        get() = manifest.name.ifBlank { manifest.appId }
}

/**
 * 安装/更新扩展前的权限确认弹窗：列出本次需要新授权的权限，
 * 确认后随安装直接授权；拒绝则调用方放弃本次安装/更新。
 */
@Composable
fun ExtensionPermissionDialog(
    request: PendingExtensionPermissionRequest,
    onConfirm: (PendingExtensionPermissionRequest) -> Unit,
    onDismiss: (PendingExtensionPermissionRequest) -> Unit,
) {
    val context = LocalContext.current
    val action = stringResource(
        if (request.isUpdate) R.string.extension_action_update
        else R.string.extension_action_install
    )
    val confirmText = stringResource(
        if (request.isUpdate) R.string.extension_permission_dialog_grant_update
        else R.string.extension_permission_dialog_grant_install
    )
    val listText = request.permissions.joinToString(separator = "\n") {
        // joinToString 的 lambda 非 Composable 作用域，用 context.getString
        context.getString(R.string.extension_perm_item, permissionDisplayName(context, it), it)
    }
    ConfirmDialog(
        onDismissRequest = { onDismiss(request) },
        onConfirm = { onConfirm(request) },
        title = stringResource(R.string.extension_permission_dialog_title),
        confirmText = confirmText,
        dismissText = stringResource(R.string.cancel),
        text = stringResource(R.string.extension_permission_dialog_text, request.extensionName, action, listText),
    )
}
