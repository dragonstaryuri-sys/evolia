package me.rerere.rikkahub.ui.pages.extension

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.common.ui.components.InputDialog
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.extensions.ExtensionCreator
import me.rerere.rikkahub.data.extensions.ExtensionDraftValidator
import me.rerere.rikkahub.data.extensions.ExtensionInstallReview
import me.rerere.rikkahub.data.extensions.ExtensionInstaller
import me.rerere.rikkahub.data.extensions.DataUpgradeApproval
import me.rerere.rikkahub.data.extensions.DataUpgradeRequired
import me.rerere.rikkahub.data.extensions.ExtensionRegistry
import me.rerere.rikkahub.data.extensions.ExtensionTemplates
import me.rerere.rikkahub.data.extensions.ExtensionType
import me.rerere.rikkahub.data.extensions.FileAction
import me.rerere.rikkahub.data.extensions.WorkspaceTask
import me.rerere.rikkahub.data.extensions.assetAlias
import me.rerere.rikkahub.data.extensions.validAssetLabel
import me.rerere.rikkahub.data.extensions.WorkspaceSandboxAsset
import me.rerere.rikkahub.data.extensions.WorkspaceError
import me.rerere.rikkahub.data.extensions.WorkspaceException
import me.rerere.rikkahub.ui.components.extension.ExtensionPermissionDialog
import me.rerere.rikkahub.ui.components.ime.DialogImeResizeEffect
import me.rerere.rikkahub.ui.components.ime.ImeAwareEditorColumn
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.nav.OneUITopAppBar
import me.rerere.rikkahub.ui.components.ui.TOAST_DURATION_MEDIUM
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.AppShapes
import org.koin.compose.koinInject

/** 自动保存防抖间隔（2026-11-20 补充需求二.1：编辑变化后自动保存，避免频繁写入） */
private const val AUTOSAVE_DELAY_MS = 800L

/**
 * 草稿编辑器（详设第七章轻量编辑器 + 2026-11-20 补充需求第二/四章）。
 *
 * - 草稿箱入口（拓展中心 → 草稿箱）总是带 draftId 进入；draftId 为空的
 *   旧入口（已移除的草稿列表）防御性返回；
 * - 自动保存：输入防抖 800ms + 退后台（ON_STOP）+ 离开页面兜底保存，
 *   落盘统一 Dispatchers.IO；异常退出后恢复 = 最近一次成功落盘内容；
 * - 校验 = 三层校验（结构 / 代码与运行环境 / 内容哈希），结果分「错误（阻断）」
 *   与「警告」展示；安装前强制重新校验 + 哈希一致性复查；
 * - 版本号由系统管理（workspace.json），保存 manifest.json 时自动归一；
 * - Mini App 支持工作区预览（Screen.MiniAppPreview）；安装成功后删除工作区
 *   （草稿移入我的拓展）。
 */
@Composable
fun ExtensionCreatorPage(
    draftId: String?,
    navController: NavController,
) {
    if (draftId == null) {
        // 草稿列表已迁移至拓展中心「草稿箱」Tab；空 draftId 视为无效入口
        LaunchedEffect(Unit) { navController.popBackStack() }
        return
    }
    DraftEditorScreen(draftId, navController)
}

@Composable
internal fun CreateDraftDialog(
    onDismiss: () -> Unit,
    onConfirm: (name: String, type: String, templateId: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var selectedTemplate by remember { mutableStateOf(ExtensionTemplates.TEMPLATE_EMPTY_TOOL) }

    // 弹窗窗口随键盘 RESIZE（通用组件 DialogImeResizeEffect）：
    // 输入框完整滚入可视区，不被键盘裁切
    DialogImeResizeEffect()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shape = AppShapes.Dialog,
        title = { Text(stringResource(R.string.extension_create_draft_title)) },
        text = {
            // 内容可滚动：窗口 RESIZE 后高度不足时仍可完整看到输入框
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.extension_draft_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.extension_choose_template), style = MaterialTheme.typography.labelMedium)
                ExtensionTemplates.TEMPLATES.forEach { template ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { selectedTemplate = template.id },
                    ) {
                        RadioButton(selected = selectedTemplate == template.id, onClick = { selectedTemplate = template.id })
                        Text(stringResource(template.nameRes), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val template = ExtensionTemplates.TEMPLATES.firstOrNull { it.id == selectedTemplate }
                    onConfirm(name.trim(), template?.type ?: ExtensionType.TOOL, selectedTemplate)
                },
                enabled = name.isNotBlank(),
            ) { Text(stringResource(R.string.create)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** 校验结果弹窗数据（错误阻断 / 警告分组展示） */
private data class ValidationUi(
    val errors: List<ExtensionDraftValidator.Issue>,
    val warnings: List<ExtensionDraftValidator.Issue>,
    /** 安装流程触发的校验且仅剩警告时 = true，弹窗提供「仍要安装」按钮（需求四.4） */
    val allowInstallAnyway: Boolean = false,
)

@Composable
private fun DraftEditorScreen(
    draftId: String,
    navController: NavController,
) {
    val creator = koinInject<ExtensionCreator>()
    val installer = koinInject<ExtensionInstaller>()
    val application = koinInject<android.app.Application>()
    val appScope = koinInject<AppScope>()
    val scope = rememberCoroutineScope()

    val editor = viewModel<DraftEditorState>(key = draftId) { DraftEditorState(creator, draftId) }
    val draftMeta = editor.document?.snapshot?.meta
    val files = editor.document?.snapshot?.tree?.keys.orEmpty()
    val selectedFile = editor.document?.path
    val dirty = editor.dirty
    var validationUi by remember { mutableStateOf<ValidationUi?>(null) }
    var installing by remember { mutableStateOf(false) }
    var showNewFileDialog by remember { mutableStateOf(false) }
    var copyAtRevision by remember { mutableStateOf<Long?>(null) }
    var discardOnExit by remember { mutableStateOf(false) }
    var newFilePath by remember { mutableStateOf("") }
    var validatedRev by remember { mutableStateOf(0L) }
    val registry = koinInject<ExtensionRegistry>()
    val toaster = LocalToaster.current
    val context = LocalContext.current
    var pendingPermissionRequest by remember { mutableStateOf<ExtensionInstallReview?>(null) }

    fun submit(explicitSave: Boolean = false, action: suspend () -> Unit) {
        scope.launch { editor.perform(explicitSave = explicitSave, action = action) }
    }

    LaunchedEffect(draftId) {
        if (editor.document == null) editor.perform { editor.load(null) }
    }
    LaunchedEffect(selectedFile, editor.text, dirty) {
        if (dirty) {
            delay(AUTOSAVE_DELAY_MS)
            if (!editor.busy && editor.failure == null) editor.save()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        if (editor.dirty && editor.failure == null) {
            appScope.launch(Dispatchers.Main.immediate) { editor.save() }
        }
    }

    fun leave() = submit { navController.popBackStack() }
    BackHandler(enabled = dirty || editor.busy) { leave() }

    var upgrade by remember { mutableStateOf<PendingDataUpgrade?>(null) }
    upgrade?.let { ExtensionDataUpgradeDialog(it, installer) { upgrade = null } }

    suspend fun proceedInstall(request: ExtensionInstallReview, grantNewPermissions: Boolean, approval: DataUpgradeApproval? = null) {
        installing = true
        try {
            val ext = creator.workspace.install(draftId, validatedRev) { dir ->
                installer.installFromDirectory(dir, grantNewPermissions = grantNewPermissions, approval = approval, review = request)
            }
            toaster.show(
                message = context.getString(R.string.extension_toast_install_success, ext.name, ext.version),
                type = ToastType.Success,
            )
            navController.navigate(Screen.ExtensionWorkshop) {
                popUpTo(Screen.ExtensionCreator(draftId)) { inclusive = true }
            }
        } catch (required: DataUpgradeRequired) {
            upgrade = PendingDataUpgrade(required.review) { confirmed ->
                submit { proceedInstall(request, grantNewPermissions, confirmed) }
            }
        } finally {
            installing = false
        }
    }

    suspend fun installAfterChecks() {
        val checked = creator.workspace.open(draftId)
        checked.expect(validatedRev)
        val manifest = checked.manifest ?: throw WorkspaceException(WorkspaceError.INVALID_MANIFEST)
        pendingPermissionRequest = ExtensionInstallReview(manifest, registry.getInstalled(manifest.appId))
    }

    fun validate(install: Boolean) = submit {
        validatedRev = editor.rev
        val result = creator.validate(draftId, validatedRev, forInstall = install)
        if (install && result.errors.isEmpty() && result.warnings.isEmpty()) installAfterChecks()
        else validationUi = ValidationUi(result.errors, result.warnings, install && result.errors.isEmpty())
    }

    val requests by creator.workspace.requests.collectAsStateWithLifecycle()
    val changes by creator.workspace.decisions.collectAsStateWithLifecycle()
    val revisions by creator.workspace.agentRevisions.collectAsStateWithLifecycle()
    val targetRev = maxOf(revisions[draftId] ?: 0L, requests[draftId]?.rev ?: 0L, changes[draftId]?.task?.rev ?: 0L)
    LaunchedEffect(targetRev, draftMeta?.rev, dirty, editor.busy, editor.failure) {
        if (draftMeta != null && targetRev > draftMeta.rev) editor.refreshIfClean()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        scope.launch { editor.refreshIfClean() }
    }
    val access = koinInject<SettingsStore>().extensionDevAccess
    val grant by access.grant.collectAsStateWithLifecycle()
    val takeover = requests[draftId]?.takeIf { request ->
        !dirty && !editor.busy && grant.enabled && grant.mainId?.toString() == request.owner.assistant &&
            grant.epoch == request.epoch && request.rev == draftMeta?.rev
    }
    takeover?.let { request ->
        LaunchedEffect(request.requestId) {
            delay((request.expires - System.currentTimeMillis()).coerceAtLeast(0L))
            creator.workspace.expireTakeover(request)
        }
        fun decide(approve: Boolean) = submit {
            val decided = creator.workspace.decide(request, approve) {
                access.grant.value.takeIf { it.enabled && it.mainId?.toString() == request.owner.assistant }?.epoch
            }
            if (!decided) {
                editor.failure = R.string.workspace_conflict
            }
        }
        AlertDialog(
            onDismissRequest = { decide(false) },
            title = { Text(stringResource(R.string.workspace_takeover)) },
            text = { Text(stringResource(R.string.workspace_takeover_info, request.owner.conversation, request.rev)) },
            confirmButton = { TextButton(onClick = { decide(true) }) { Text(stringResource(R.string.workspace_allow)) } },
            dismissButton = { TextButton(onClick = { decide(false) }) { Text(stringResource(R.string.workspace_keep)) } },
        )
    }

    changes[draftId]?.takeIf { request ->
        takeover == null && !dirty && !editor.busy && grant.enabled &&
            grant.mainId?.toString() == request.task.owner.assistant && grant.epoch == request.epoch &&
            request.task.rev == draftMeta?.rev
    }?.let { request ->
        fun decideFile(accept: Boolean) = submit {
            val decided = creator.workspace.decideFile(request, accept) {
                access.grant.value.takeIf { it.enabled && it.mainId?.toString() == request.task.owner.assistant }?.epoch
            }
            if (!decided) editor.failure = R.string.workspace_conflict
        }
        AlertDialog(
            onDismissRequest = { decideFile(false) },
            title = { Text(stringResource(if (request.action == FileAction.DELETE)
                R.string.workspace_delete_request else R.string.workspace_replace_request)) },
            text = {
                Column {
                    Text(stringResource(R.string.workspace_change_info,
                        request.task.owner.conversation, request.path, request.task.rev))
                    request.sourceAlias?.let { Text(stringResource(R.string.workspace_asset_source, it)) }
                }
            },
            confirmButton = { TextButton(onClick = { decideFile(true) }) { Text(stringResource(R.string.confirm)) } },
            dismissButton = { TextButton(onClick = { decideFile(false) }) { Text(stringResource(R.string.workspace_reject)) } },
        )
    }

    // The receiving task must be the one selected before Android hands back the document.
    var recipient by remember(draftId) { mutableStateOf<WorkspaceTask?>(null) }
    var shareWith by remember(draftId, grant) { mutableStateOf<WorkspaceTask?>(null) }
    var picking by remember(draftId, grant) { mutableStateOf<WorkspaceTask?>(null) }
    var sandbox by remember(draftId, grant) { mutableStateOf<List<WorkspaceSandboxAsset>?>(null) }
    var assetLabel by remember(draftId, grant) { mutableStateOf("") }
    fun shared(ref: String, label: String) {
        toaster.show(context.getString(R.string.workspace_asset_ready) + "\n" +
            context.getString(R.string.workspace_asset_source, assetAlias(ref, label)), type = ToastType.Success)
    }
    fun grantEpoch(target: WorkspaceTask) = access.grant.value.takeIf {
        it.enabled && it.mainId?.toString() == target.owner.assistant
    }?.epoch
    val resolver = application.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = picking
        picking = null
        val label = assetLabel
        if (uri != null && target != null) submit {
            val ref = creator.workspace.offerAsset(target, grant.epoch, currentEpoch = { grantEpoch(target) },
                label = label) {
                resolver.openInputStream(uri) ?: throw java.io.IOException()
            }
            shared(ref, label)
        }
    }
    LaunchedEffect(grant, draftMeta?.rev, dirty, requests[draftId], editor.busy) {
        recipient = null
        if (grant.enabled && !editor.review && draftMeta != null && !dirty && !editor.busy) {
            recipient = try {
                creator.workspace.assetTarget(draftId, grant.mainId.toString(), draftMeta.rev)
            } catch (_: WorkspaceException) { null }
        }
    }
    shareWith?.let { target ->
        var label by remember(target) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { shareWith = null },
            title = { Text(stringResource(R.string.workspace_share_asset)) },
            text = {
                Column {
                    Text(stringResource(R.string.workspace_share_info, target.owner.conversation))
                    OutlinedTextField(
                        value = label,
                        onValueChange = { if (validAssetLabel(it)) label = it },
                        label = { Text(stringResource(R.string.workspace_asset_alias)) },
                        singleLine = true,
                    )
                    TextButton(onClick = {
                        shareWith = null
                        assetLabel = label
                        submit { sandbox = creator.sandboxAssets(target, grant.epoch) { grantEpoch(target) } }
                    }) { Text(stringResource(R.string.workspace_from_sandbox)) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    shareWith = null
                    picking = target
                    assetLabel = label
                    picker.launch("*/*")
                }) { Text(stringResource(R.string.workspace_from_device)) }
            },
            dismissButton = { TextButton(onClick = { shareWith = null }) { Text(stringResource(R.string.workspace_reject)) } },
        )
    }

    sandbox?.let { choices ->
        var selected by remember(choices) { mutableStateOf<WorkspaceSandboxAsset?>(null) }
        AlertDialog(
            onDismissRequest = { sandbox = null },
            title = { Text(stringResource(R.string.workspace_from_sandbox)) },
            text = {
                Column {
                    if (choices.isEmpty()) Text(stringResource(R.string.workspace_sandbox_empty))
                    else Text(stringResource(R.string.workspace_share_info, choices.first().task.owner.conversation))
                    LazyColumn(modifier = Modifier.height(260.dp)) {
                        items(choices, key = { it.path }) { choice ->
                            Row(Modifier.fillMaxWidth().clickable { selected = choice },
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(selected = selected == choice, onClick = { selected = choice })
                                Text(choice.path)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = selected != null, onClick = {
                    val choice = selected ?: return@TextButton
                    val label = assetLabel
                    sandbox = null
                    submit {
                        val ref = choice.share(creator.workspace, label) { grantEpoch(choice.task) }
                        shared(ref, label)
                    }
                }) { Text(stringResource(R.string.workspace_allow)) }
            },
            dismissButton = { TextButton(onClick = { sandbox = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    editor.failure?.let { failure ->
        AlertDialog(
            onDismissRequest = { editor.failure = null },
            title = {
                Text(stringResource(if (failure == R.string.extension_dev_review_required)
                    R.string.workspace_binding_title else R.string.extension_editor_fallback_title))
            },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(failure))
                    editor.latest?.let { saved ->
                        val line = firstDifferentLine(editor.text, saved.text)
                        Text(stringResource(R.string.workspace_difference, editor.rev, saved.snapshot.rev, line + 1))
                        Text(editor.text.lineSequence().drop(line).firstOrNull().orEmpty().take(300),
                            fontFamily = FontFamily.Monospace)
                        HorizontalDivider()
                        Text(saved.text.lineSequence().drop(line).firstOrNull().orEmpty().take(300),
                            fontFamily = FontFamily.Monospace)
                        TextButton(onClick = editor::useLatestRevision) {
                            Text(stringResource(R.string.workspace_rebase))
                        }
                    }
                    editor.conflictRev?.let { rev ->
                        TextButton(onClick = {
                            editor.failure = null
                            newFilePath = ""
                            copyAtRevision = rev
                            showNewFileDialog = true
                        }) { Text(stringResource(R.string.workspace_save_copy, rev)) }
                    }
                    if (dirty && editor.latest == null) {
                        TextButton(onClick = {
                            editor.failure = null
                            discardOnExit = true
                        }) { Text(stringResource(R.string.workspace_discard_exit)) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { editor.failure = null }) {
                    Text(stringResource(if (dirty) R.string.workspace_keep else R.string.extension_btn_got_it))
                }
            },
            dismissButton = {
                if (dirty) {
                    TextButton(onClick = {
                        scope.launch { editor.perform(flush = false) { editor.reload() } }
                    }) { Text(stringResource(R.string.workspace_reload)) }
                }
            },
        )
    }

    // 2026-11-20：键盘处理统一走 ImeAware 通用组件（参考
    // FullScreenSystemPromptEditor）：编辑框完整落在键盘上方，
    // 视口始终在屏幕内，长内容在编辑框内部滚动可完整滚到顶。
    Scaffold(
        topBar = {
            OneUITopAppBar(
                title = draftMeta?.name ?: stringResource(R.string.extension_editor_fallback_title),
                largeTitle = false,
                scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(),
                navigationIcon = { BackButton { leave() } },
                actions = {
                    // Mini App 工作区预览（需求四.3 第三层）
                    if (draftMeta?.extensionType == ExtensionType.MINI_APP && !editor.review) {
                        IconButton(
                            onClick = {
                                submit { navController.navigate(Screen.MiniAppPreview(draftId)) }
                            },
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = stringResource(R.string.extension_cd_preview))
                        }
                    }
                    IconButton(
                        onClick = {
                            submit(explicitSave = true) {
                                selectedFile?.let { saved ->
                                    toaster.show(
                                        context.getString(R.string.extension_toast_saved, saved),
                                        type = ToastType.Success,
                                        duration = TOAST_DURATION_MEDIUM,
                                    )
                                }
                            }
                        },
                        enabled = dirty && selectedFile != null,
                    ) {
                        Icon(Icons.Rounded.Save, contentDescription = stringResource(R.string.extension_cd_save))
                    }
                },
            )
        },
    ) { padding ->
        ImeAwareEditorColumn(modifier = Modifier.fillMaxSize().padding(padding)) {
            if (draftMeta != null) DraftBindingRow(draftId, editor, creator.workspace)
            recipient?.let { target ->
                TextButton(onClick = { shareWith = target }) { Text(stringResource(R.string.workspace_share_asset)) }
            }
            // 版本信息（受管只读）：开发版本 + 基于版本（如有）
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val base = draftMeta?.baseVersion
                val basedOn = if (base != null) {
                    stringResource(R.string.extension_based_on, base)
                } else null
                Text(
                    buildString {
                        append("v${draftMeta?.version ?: "?"}")
                        if (basedOn != null) {
                            append(" · $basedOn")
                        }
                        append(" · ")
                        append(stringResource(R.string.extension_version_system_managed))
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            editor.reviewReason?.let { reason ->
                Text(stringResource(reason), modifier = Modifier.padding(horizontal = 16.dp))
            }
            if (editor.needsExplicitSave) {
                Text(stringResource(R.string.workspace_explicit_save), modifier = Modifier.padding(horizontal = 16.dp))
            }

            // 文件树（横向 chips 列表）
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                files.forEach { path ->
                    AssistChip(
                        onClick = {
                            submit { editor.load(path) }
                        },
                        label = { Text(path) },
                        modifier = Modifier.padding(end = 8.dp),
                    )
                }
                IconButton(onClick = { showNewFileDialog = true }, enabled = draftMeta != null && !editor.review && !editor.busy) {
                    Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.extension_cd_new_file))
                }
            }

            // 代码编辑器
            OutlinedTextField(
                value = editor.text,
                onValueChange = editor::edit,
                readOnly = selectedFile == null || editor.review || editor.busy,
                modifier = Modifier.fillMaxSize().weight(1f).padding(horizontal = 16.dp),
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                label = { Text(selectedFile ?: stringResource(R.string.extension_no_file_selected)) },
            )

            // 操作行：校验 / 安装（安装前自动重新校验）
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { validate(false) },
                    enabled = draftMeta != null && !editor.review && !editor.busy,
                ) {
                    Text(stringResource(R.string.extension_btn_validate))
                }
                Spacer(Modifier.width(12.dp))
                TextButton(
                    onClick = { validate(true) },
                    enabled = !installing && draftMeta != null && !editor.review && !editor.busy,
                ) {
                    Text(
                        if (installing) stringResource(R.string.extension_install_running)
                        else stringResource(R.string.extension_btn_validate_install)
                    )
                }
            }
        }
    }

    // 校验结果弹窗（错误阻断 / 警告分组）
    validationUi?.let { ui ->
        AlertDialog(
            onDismissRequest = { validationUi = null },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shape = AppShapes.Dialog,
            title = {
                Text(
                    when {
                        ui.errors.isNotEmpty() -> stringResource(R.string.extension_validation_dialog_failed)
                        ui.warnings.isNotEmpty() -> stringResource(R.string.extension_validation_dialog_warn)
                        else -> stringResource(R.string.extension_validation_pass)
                    }
                )
            },
            text = {
                LazyColumn(
                    modifier = Modifier.height(280.dp),
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(6.dp),
                ) {
                    if (ui.errors.isEmpty() && ui.warnings.isEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.extension_validation_ok_text),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    if (ui.errors.isNotEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.extension_errors_header),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        items(ui.errors) { issue ->
                            Text(
                                "· " + (issue.file?.let { "[$it] " } ?: "") + issue.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    if (ui.warnings.isNotEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.extension_warnings_header),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                        items(ui.warnings) { issue ->
                            Text(
                                "· " + (issue.file?.let { "[$it] " } ?: "") + issue.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (ui.allowInstallAnyway && ui.errors.isEmpty()) {
                    // 需求四.4：警告需用户确认后允许继续安装（仍走权限预扫描）
                    TextButton(onClick = {
                        validationUi = null
                        submit { installAfterChecks() }
                    }) { Text(stringResource(R.string.extension_install_anyway)) }
                } else {
                    TextButton(onClick = { validationUi = null }) { Text(stringResource(R.string.extension_btn_got_it)) }
                }
            },
        )
    }

    // 所有安装均展示版本和数据影响，授权另行勾选。
    pendingPermissionRequest?.let { request ->
        ExtensionPermissionDialog(
            request = request,
            onConfirm = { grantNew ->
                pendingPermissionRequest = null
                submit { proceedInstall(request, grantNew) }
            },
            onDismiss = { pendingPermissionRequest = null },
        )
    }

    if (discardOnExit) {
        AlertDialog(
            onDismissRequest = { discardOnExit = false },
            title = { Text(stringResource(R.string.sandbox_file_edit_discard_title)) },
            text = { Text(stringResource(R.string.sandbox_file_edit_discard_text)) },
            confirmButton = {
                TextButton(onClick = {
                    discardOnExit = false
                    scope.launch {
                        editor.perform(flush = false) {
                            editor.discardOnExit()
                            navController.popBackStack()
                        }
                    }
                }) { Text(stringResource(R.string.sandbox_file_edit_discard_confirm)) }
            },
            dismissButton = { TextButton(onClick = { discardOnExit = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    // 新建文件弹窗
    if (showNewFileDialog) {
        val copyRev = copyAtRevision
        // Phase 1.7: 迁移共享 InputDialog（内置 DialogImeResizeEffect）
        InputDialog(
            onDismissRequest = { showNewFileDialog = false; copyAtRevision = null },
            onConfirm = {
                val path = newFilePath.trim()
                if (copyRev == null) submit { editor.create(path) }
                else scope.launch { editor.perform(flush = false) { editor.saveCopy(path, copyRev) } }
                copyAtRevision = null
                showNewFileDialog = false
                newFilePath = ""
            },
            title = if (copyRev == null) stringResource(R.string.extension_new_file_title)
                else stringResource(R.string.workspace_save_copy, copyRev),
            value = newFilePath,
            onValueChange = { newFilePath = it },
            confirmText = stringResource(R.string.create),
            confirmEnabled = newFilePath.isNotBlank(),
            label = stringResource(R.string.extension_new_file_label),
            singleLine = true,
            dismissText = stringResource(R.string.cancel),
        )
    }
}
