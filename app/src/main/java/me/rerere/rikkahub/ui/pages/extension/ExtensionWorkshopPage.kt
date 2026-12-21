package me.rerere.rikkahub.ui.pages.extension

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.Input
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import me.rerere.rikkahub.common.ui.components.EmptyPlaceholder
import me.rerere.rikkahub.core.data.db.dao.RetainedData
import me.rerere.rikkahub.core.data.db.entity.ExtensionEntity
import me.rerere.rikkahub.data.extensions.ExtensionCreator
import me.rerere.rikkahub.data.extensions.ExtensionDraftValidator
import me.rerere.rikkahub.data.extensions.ExtensionImportExport
import me.rerere.rikkahub.data.extensions.ExtensionInstaller
import me.rerere.rikkahub.data.extensions.ExtensionPackageBackup
import me.rerere.rikkahub.data.extensions.DataUpgradeApproval
import me.rerere.rikkahub.data.extensions.DataUpgradeRequired
import me.rerere.rikkahub.data.extensions.ExtensionRegistry
import me.rerere.rikkahub.data.extensions.ExtensionRules
import me.rerere.rikkahub.data.extensions.ExtensionSourceType
import me.rerere.rikkahub.data.extensions.ExtensionType
import me.rerere.rikkahub.data.extensions.InstalledExtension
import me.rerere.rikkahub.data.extensions.ExtensionZipReview
import me.rerere.rikkahub.ui.components.extension.ExtensionPermissionDialog
import me.rerere.rikkahub.ui.components.extension.packageReviewName
import me.rerere.rikkahub.ui.components.extension.permissionUsesText
import me.rerere.rikkahub.ui.components.ui.BetaBadge
import me.rerere.rikkahub.ui.components.ui.ToastType


import me.rerere.rikkahub.ui.components.ui.HapticSwitch
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.nav.OneUITopAppBar
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.AppShapes
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Keep the exact row shown before opening SAF. Losing this snapshot requires another selection. */
private data class PackageSelection(
    val update: InstalledExtension? = null,
    val missing: ExtensionEntity? = null,
)

/**
 * 拓展中心（发现 → 拓展中心，2026-11-20 补充需求第一章）：
 * 三个 Tab——市场（V1 占位）/ 我的拓展（已安装管理）/ 草稿箱（未安装开发版本）。
 *
 * 页面职责 = 展示、分类与入口导航；开发/校验/安装逻辑在编辑器与
 * ExtensionCreator / ExtensionInstaller，不在本页堆积。
 */
@Composable
fun ExtensionWorkshopPage(
    navController: NavController,
) {
    val registry = koinInject<ExtensionRegistry>()
    val installer = koinInject<ExtensionInstaller>()
    val creator = koinInject<ExtensionCreator>()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val toaster = LocalToaster.current

    val installed by registry.installedExtensions.collectAsState()
    val missingPackages by remember(installer) { installer.missingPackages() }.collectAsState(initial = emptyList())
    val retained by remember(installer) { installer.retainedData() }.collectAsState(initial = emptyList())
    // The two Room flows can arrive in either order during a repair.
    val extensions = remember(installed, missingPackages) {
        val missingIds = missingPackages.mapTo(hashSetOf()) { it.appId }
        installed.filterNot { it.appId in missingIds }
    }

    // 草稿列表（草稿箱 Tab + 我的拓展「有新版本开发中」角标共用）
    var drafts by remember { mutableStateOf(emptyList<ExtensionCreator.DraftMeta>()) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var backedUp by remember { mutableStateOf(emptySet<String>()) }
    androidx.compose.runtime.LaunchedEffect(missingPackages, refreshKey) {
        backedUp = ExtensionPackageBackup.available(context, missingPackages)
    }
    var pendingRecoveries by remember { mutableStateOf(emptyList<String>()) }
    var retrying by remember { mutableStateOf(false) }
    // 返回本页 / 删除草稿 / 新建草稿后刷新
    androidx.compose.runtime.LaunchedEffect(refreshKey) {
        drafts = creator.listDrafts()
        pendingRecoveries = installer.pendingRecoveries()
    }

    val pagerState = rememberPagerState { 3 }
    val tabTitles = listOf(
        stringResource(R.string.extension_tab_market),
        stringResource(R.string.extension_tab_installed),
        stringResource(R.string.extension_tab_drafts),
    )

    var showCreateDialog by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var sheetExtension by remember { mutableStateOf<InstalledExtension?>(null) }
    var showUninstallDialog by remember { mutableStateOf(false) }
    var missingTarget by remember { mutableStateOf<ExtensionEntity?>(null) }
    var retainedTarget by remember { mutableStateOf<RetainedData?>(null) }
    var retainedReview by remember { mutableStateOf<ExtensionInstaller.RetainedRemoval?>(null) }
    var uninstallDeleteData by remember { mutableStateOf(false) }
    var removalReview by remember { mutableStateOf<ExtensionInstaller.RemovalReview?>(null) }
    var updating by remember { mutableStateOf(false) }
    var updateError by remember { mutableStateOf<String?>(null) }
    var packageSelection by remember { mutableStateOf<PackageSelection?>(null) }
    var pendingPackage by remember { mutableStateOf<ExtensionZipReview?>(null) }
    // 卡片上直接发起卸载的目标（与详情抽屉内的卸载共用同一确认弹窗）
    var uninstallTarget by remember { mutableStateOf<InstalledExtension?>(null) }
    // 二次确认删除的草稿（草稿箱 Tab）
    var draftDeleteTarget by remember { mutableStateOf<ExtensionCreator.DraftMeta?>(null) }
    // 导出选项弹窗（2026-11-20 补充需求第五章：导出时选择二次开发权限）
    // 待导出的目标（弹窗确认后交给 SAF launcher）
    var exportTarget by remember { mutableStateOf<InstalledExtension?>(null) }

    var upgrade by remember { mutableStateOf<PendingDataUpgrade?>(null) }
    upgrade?.let { ExtensionDataUpgradeDialog(it, installer) { upgrade = null } }

    suspend fun installZipPackage(
        request: ExtensionZipReview, grantNewPermissions: Boolean, approval: DataUpgradeApproval? = null,
    ) {
        val tempFile = request.file
        val isUpdate = request.isUpdate
        if (isUpdate) updating = true else importing = true
        runCatching {
            installer.installFromZip(
                zipFile = tempFile,
                sourceType = ExtensionSourceType.LOCAL_IMPORT,
                grantNewPermissions = grantNewPermissions,
                approval = approval,
                review = request,
            )
        }.onSuccess { ext ->
            toaster.show(
                message = context.getString(
                    when {
                        request.missing != null -> R.string.extension_reimport_success
                        isUpdate -> R.string.extension_toast_update_success
                        else -> R.string.extension_toast_install_success
                    },
                    packageReviewName(ext.name), ext.version,
                ),
                type = ToastType.Success,
            )
        }.onFailure { e ->
            refreshKey++
            if (e is DataUpgradeRequired) {
                upgrade = PendingDataUpgrade(e.review, cancel = { tempFile.delete() }) { confirmed ->
                    scope.launch { installZipPackage(request, grantNewPermissions, confirmed) }
                }
                if (isUpdate) updating = false else importing = false
                return
            }
            if (isUpdate) updateError = e.message ?: context.getString(R.string.extension_update_failed)
            else importError = e.message ?: context.getString(R.string.extension_import_failed)
        }
        if (isUpdate) updating = false else importing = false
        tempFile.delete()
    }

    suspend fun handlePackageUri(uri: android.net.Uri, selection: PackageSelection) {
        val selected = selection.update
        if (selected == null) importing = true else updating = true
        try {
            val file = ExtensionImportExport.copyToTempFile(context, uri)
            try {
                pendingPackage = installer.reviewZip(file, selected, extensions, missing = selection.missing)
            } catch (failure: Throwable) {
                file.delete()
                throw failure
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (selected != null) updateError = e.message ?: context.getString(R.string.extension_update_failed)
            else importError = e.message ?: context.getString(R.string.extension_import_failed)
        } finally {
            if (selected == null) importing = false else updating = false
        }
    }

    val packageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val selected = packageSelection
        packageSelection = null
        if (uri != null) {
            // After recreation, never reinterpret a targeted request as a generic import.
            if (selected == null) importError = context.getString(R.string.extension_zip_changed)
            else scope.launch { handlePackageUri(uri, selected) }
        }
    }
    val canChoosePackage = !importing && !updating && !retrying && packageSelection == null &&
        pendingPackage == null && upgrade == null
    fun choosePackage(selection: PackageSelection) {
        if (!canChoosePackage || packageSelection != null) return
        packageSelection = selection
        try {
            packageLauncher.launch(arrayOf(ExtensionImportExport.MIME_TYPE, "application/octet-stream"))
        } catch (_: android.content.ActivityNotFoundException) {
            packageSelection = null
            importError = context.getString(R.string.extension_import_failed)
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            OneUITopAppBar(
                title = stringResource(R.string.extension_center_title),
                titleBadge = { BetaBadge() },
                scrollBehavior = scrollBehavior,
                navigationIcon = { BackButton() },
                actions = {
                    IconButton(
                        onClick = { choosePackage(PackageSelection()) },
                        enabled = canChoosePackage,
                    ) {
                        Icon(Icons.Rounded.Input, contentDescription = stringResource(R.string.extension_cd_import_package))
                    }
                    // 新建拓展入口（2026-11-22：由草稿箱 FAB 移到右上角）
                    IconButton(onClick = { showCreateDialog = true }) {
                        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.extension_cd_create))
                    }
                },
            )
        },
        // 底部 tab（2026-11-22：改用数据备份页同款 M3 NavigationBar，图标+文字）
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = pagerState.currentPage == 0,
                    icon = { Icon(Icons.Rounded.Storefront, null) },
                    label = { Text(tabTitles[0]) },
                    onClick = { scope.launch { pagerState.animateScrollToPage(0) } },
                )
                NavigationBarItem(
                    selected = pagerState.currentPage == 1,
                    icon = { Icon(Icons.Rounded.Extension, null) },
                    label = { Text(tabTitles[1]) },
                    onClick = { scope.launch { pagerState.animateScrollToPage(1) } },
                )
                NavigationBarItem(
                    selected = pagerState.currentPage == 2,
                    icon = { Icon(Icons.Rounded.Description, null) },
                    label = { Text(tabTitles[2]) },
                    onClick = { scope.launch { pagerState.animateScrollToPage(2) } },
                )
            }
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            pendingRecoveries.firstOrNull()?.let { id ->
                TextButton(enabled = !retrying, onClick = {
                    retrying = true
                    scope.launch {
                        try {
                            for (appId in pendingRecoveries) {
                                try { installer.retryRecovery(appId) }
                                catch (_: ExtensionInstaller.InstallException) {
                                    updateError = context.getString(R.string.extension_recovery_help, appId)
                                }
                            }
                        } finally {
                            refreshKey++
                            retrying = false
                        }
                    }
                }) { Text(stringResource(R.string.extension_recovery_retry, id, pendingRecoveries.size)) }
            }
            if (missingPackages.isNotEmpty() && pagerState.currentPage != 1) {
                TextButton(onClick = { scope.launch { pagerState.animateScrollToPage(1) } }) {
                    Text(stringResource(R.string.extension_reimport_hint, missingPackages.size))
                }
            }
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                when (page) {
                    0 -> MarketTab()
                    1 -> InstalledExtensionsTab(
                        extensions = extensions,
                        missingPackages = missingPackages,
                        retained = retained,
                        onClearRetained = { retainedTarget = it },
                        onUninstallMissing = {
                            missingTarget = it
                            showUninstallDialog = true
                        },
                        canChoosePackage = canChoosePackage,
                        onReimport = { choosePackage(PackageSelection(missing = it)) },
                        backedUp = backedUp,
                        onRestore = { row ->
                            if (canChoosePackage && !importing) {
                                importing = true
                                scope.launch {
                                    try {
                                        pendingPackage = ExtensionPackageBackup.review(context, installer, row)
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        refreshKey++
                                        importError = context.getString(R.string.extension_backup_unavailable)
                                    } finally {
                                        importing = false
                                    }
                                }
                            }
                        },
                        drafts = drafts,
                        onOpenDetail = { sheetExtension = it },
                        onUninstall = {
                            uninstallTarget = it
                            showUninstallDialog = true
                        },
                    )
                    2 -> DraftsTab(
                        drafts = drafts,
                        onOpenDraft = { navController.navigate(Screen.ExtensionCreator(it.draftId)) },
                        onDeleteDraft = { draftDeleteTarget = it },
                    )
                }
            }
        }
    }

    // ---------- 扩展管理抽屉（权限 / 开发新版本 / 更新 / 导出 / 卸载 / 打开） ----------
    val sheetDraft = sheetExtension?.let { ext -> drafts.firstOrNull { it.appId == ext.appId } }
    sheetExtension?.let { extension ->
        val current = extensions.singleOrNull { it.appId == extension.appId &&
            it.installedAt == extension.installedAt && it.version == extension.version }
        val sheetPermissions = ExtensionRules.uses(extension.manifest)
        ModalBottomSheet(
            onDismissRequest = { sheetExtension = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = AppShapes.BottomSheet,
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().height(640.dp).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Column {
                        Text(extension.name, style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(8.dp))
                        InfoRow("app_id", extension.appId)
                        InfoRow(stringResource(R.string.extension_info_version), "v${extension.version}")
                        InfoRow(
                            stringResource(R.string.extension_info_type),
                            if (extension.extensionType == ExtensionType.MINI_APP) {
                                stringResource(R.string.extension_type_mini_app)
                            } else {
                                stringResource(R.string.extension_type_tool_extension)
                            }
                        )
                        InfoRow(stringResource(R.string.extension_info_source), sourceLabel(extension.sourceType))
                        // 二次开发权限随包展示，工作区操作会再次核对实际安装记录。
                        InfoRow(
                            stringResource(R.string.extension_info_modification),
                            if (extension.manifest.isModificationAllowed) {
                                stringResource(R.string.extension_modification_allowed)
                            } else {
                                stringResource(R.string.extension_modification_denied)
                            }
                        )
                        Text(stringResource(R.string.extension_info_permissions))
                        if (sheetPermissions.isEmpty()) Text(stringResource(R.string.extension_none))
                        sheetPermissions.forEach { use ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                androidx.compose.material3.Checkbox(
                                    checked = use.key in current?.grantedKeys.orEmpty(),
                                    enabled = current != null,
                                    onCheckedChange = { granted ->
                                        if (current != null) scope.launch {
                                            if (!registry.grantPermission(current, use, granted)) {
                                                updateError = context.getString(R.string.extension_zip_changed)
                                            }
                                        }
                                    },
                                )
                                Text(permissionUsesText(context, listOf(use)))
                            }
                        }
                        InfoRow(
                            stringResource(R.string.extension_info_installed_at),
                            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                                .format(Date(extension.installedAt))
                        )
                    }
                }
                if (extension.extensionType == ExtensionType.MINI_APP) {
                    item {
                        TextButton(
                            onClick = { navController.navigate(Screen.MiniApp(extension.appId)) },
                            enabled = extension.isEnabled,
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.extension_open_mini_app))
                        }
                    }
                }
                // ---------- 二次开发入口（需求一.4 修改已安装拓展） ----------
                if (extension.manifest.isModificationAllowed) {
                    item {
                        TextButton(
                            onClick = {
                                sheetExtension = null
                                scope.launch {
                                    runCatching {
                                        withContext(Dispatchers.IO) {
                                            creator.createDraftFromInstalled(extension.appId, extension.version)
                                        }
                                    }.onSuccess { meta ->
                                        navController.navigate(Screen.ExtensionCreator(meta.draftId))
                                    }.onFailure { e ->
                                        toaster.show(
                                            message = context.getString(workspaceErrorText(e)),
                                            type = ToastType.Error,
                                        )
                                    }
                                }
                            },
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (sheetDraft != null) {
                                    stringResource(R.string.extension_continue_develop, sheetDraft.version)
                                } else {
                                    stringResource(R.string.extension_develop_new_version)
                                }
                            )
                        }
                    }
                }
                // ---------- 工具配置管理（需求一.3；描述简化仍在设置-小应用） ----------
                if (extension.tools.isNotEmpty()) {
                    item {
                        Column {
                            Text(
                                stringResource(R.string.extension_tool_config_hint),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            extension.tools.forEach { tool ->
                                val enable = extension.toolConfigs[tool.toolId]?.enable == true
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        tool.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                    HapticSwitch(
                                        checked = enable,
                                        // 异步持久化：严格受控（optimistic=false），写入失败提示并由真实状态回弹
                                        optimistic = false,
                                        onCheckedChange = { checked ->
                                            scope.launch {
                                                runCatching {
                                                    registry.setToolEnable(extension.appId, tool.toolId, checked)
                                                }.onFailure {
                                                    toaster.show(context.getString(R.string.operation_failed), type = ToastType.Error)
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                // ---------- 管理操作 ----------
                item {
                    Spacer(Modifier.height(8.dp))
                    TextButton(
                        onClick = { choosePackage(PackageSelection(update = extension)) },
                        enabled = canChoosePackage,
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.extension_btn_update))
                    }
                    TextButton(
                        onClick = {
                            exportTarget = extension
                            sheetExtension = null
                        },
                    ) {
                        Icon(Icons.Rounded.FileUpload, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.extension_export_package))
                    }
                    TextButton(onClick = { showUninstallDialog = true }) {
                        Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.extension_uninstall), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }

    exportTarget?.let { target ->
        ExtensionExportDialog(target) { exportTarget = null }
    }

    // ---------- 草稿删除二次确认（需求一.3） ----------
    draftDeleteTarget?.let { target ->
        ConfirmDialog(
            onDismissRequest = { draftDeleteTarget = null },
            onConfirm = {
                draftDeleteTarget = null
                scope.launch {
                    runCatching { creator.deleteDraft(target.draftId, target.rev) }.onFailure {
                        toaster.show(context.getString(workspaceErrorText(it)), type = ToastType.Error)
                    }
                    refreshKey++
                }
            },
            title = stringResource(R.string.extension_delete_draft_title),
            text = stringResource(R.string.extension_delete_draft_text, target.name, target.version),
            confirmText = stringResource(R.string.delete),
            dismissText = stringResource(R.string.cancel),
            dangerous = true,
        )
    }

    // ---------- 创建草稿弹窗（草稿箱 Tab FAB → 模板向导 → 编辑器） ----------
    if (showCreateDialog) {
        CreateDraftDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, type, templateId ->
                showCreateDialog = false
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) { creator.createDraft(name, type, templateId) }
                    }.onSuccess { meta ->
                        refreshKey++
                        navController.navigate(Screen.ExtensionCreator(meta.draftId))
                    }.onFailure { e ->
                        toaster.show(
                            message = context.getString(workspaceErrorText(e)),
                            type = ToastType.Error,
                        )
                    }
                }
            },
        )
    }

    // ---------- 卸载确认（数据保留选择，详设 14.5；卡片与详情抽屉共用） ----------
    fun uninstall(
        appId: String, review: ExtensionInstaller.RemovalReview?, expected: InstalledExtension? = null,
        missing: ExtensionEntity? = null,
    ) {
        scope.launch {
            runCatching { installer.uninstall(appId, review, expected, missing) }
                .onSuccess {
                    toaster.show(message = context.getString(R.string.extension_toast_uninstalled), type = ToastType.Success)
                }.onFailure { e ->
                    toaster.show(message = context.getString(R.string.extension_toast_uninstall_failed, e.message ?: ""),
                        type = ToastType.Error)
                }
        }
    }
    retainedTarget?.let { snapshot ->
        ConfirmDialog(
            onDismissRequest = { retainedTarget = null },
            onConfirm = {
                retainedTarget = null
                scope.launch {
                    runCatching { installer.reviewRetained(snapshot) }
                        .onSuccess { retainedReview = it }
                        .onFailure { toaster.show(context.getString(R.string.extension_data_changed), type = ToastType.Error) }
                }
            },
            title = stringResource(R.string.extension_retained_title),
            text = stringResource(R.string.extension_retained_row, snapshot.appId, snapshot.rowCount),
            confirmText = stringResource(R.string.extension_clear_review),
            dismissText = stringResource(R.string.cancel),
            dangerous = true,
        )
    }
    retainedReview?.let { review ->
        ConfirmDialog(
            onDismissRequest = { retainedReview = null },
            onConfirm = {
                retainedReview = null
                scope.launch {
                    runCatching { installer.clearRetained(review) }
                        .onSuccess { toaster.show(context.getString(R.string.extension_retained_deleted), type = ToastType.Success) }
                        .onFailure { toaster.show(context.getString(R.string.extension_data_changed), type = ToastType.Error) }
                }
            },
            title = stringResource(R.string.extension_clear_title),
            text = stringResource(R.string.extension_retained_impact, review.snapshot.appId, review.snapshot.rowCount),
            confirmText = stringResource(R.string.delete),
            dismissText = stringResource(R.string.cancel),
            dangerous = true,
        )
    }
    removalReview?.let { review ->
        ConfirmDialog(
            onDismissRequest = { removalReview = null },
            onConfirm = {
                removalReview = null
                uninstall(review.appId, review)
            },
            title = stringResource(R.string.extension_clear_title),
            text = stringResource(R.string.extension_clear_impact, review.name, review.version, review.count),
            confirmText = stringResource(R.string.extension_clear_confirm),
            dismissText = stringResource(R.string.cancel),
            dangerous = true,
        )
    }
    if (showUninstallDialog) {
        val missing = missingTarget
        val target = if (missing == null) uninstallTarget ?: sheetExtension else null
        // Phase 1.7: 迁移共享 ConfirmDialog（dangerous=true，内嵌「同时删除数据」开关走 content 槽）
        ConfirmDialog(
            onDismissRequest = {
                uninstallTarget = null
                missingTarget = null
                uninstallDeleteData = false
                showUninstallDialog = false
            },
            onConfirm = {
                val id = missing?.appId ?: target?.appId ?: return@ConfirmDialog
                val version = missing?.version ?: target?.version ?: return@ConfirmDialog
                val installedAt = missing?.installedAt ?: target?.installedAt ?: return@ConfirmDialog
                val deleteData = uninstallDeleteData
                showUninstallDialog = false
                uninstallDeleteData = false
                sheetExtension = null
                uninstallTarget = null
                missingTarget = null
                if (!deleteData) uninstall(id, null, target, missing)
                else scope.launch {
                    runCatching { installer.reviewRemoval(id, version, installedAt, missing) }
                        .onSuccess { removalReview = it }
                        .onFailure { e ->
                            toaster.show(message = context.getString(R.string.extension_toast_uninstall_failed, e.message ?: ""),
                                type = ToastType.Error)
                        }
                }
            },
            title = stringResource(R.string.extension_uninstall_title),
            text = if (missing != null) stringResource(R.string.extension_missing_uninstall,
                packageReviewName(missing.name), missing.appId)
                else stringResource(R.string.extension_uninstall_text, target?.name.orEmpty()),
            confirmText = stringResource(if (uninstallDeleteData) R.string.extension_clear_review else R.string.extension_uninstall),
            dismissText = stringResource(R.string.cancel),
            dangerous = true,
            content = {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HapticSwitch(
                        checked = uninstallDeleteData,
                        onCheckedChange = { uninstallDeleteData = it },
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        stringResource(R.string.extension_uninstall_delete_data),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uninstallDeleteData) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        )
    }

    // ---------- 导入/更新失败弹窗 ----------
    (importError ?: updateError)?.let { error ->
        AlertDialog(
            onDismissRequest = {
                importError = null
                updateError = null
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            shape = AppShapes.Dialog,
            title = { Text(stringResource(if (updateError != null) R.string.extension_update_failed else R.string.extension_import_failed)) },
            text = { Text(error) },
            confirmButton = {
                TextButton(onClick = {
                    importError = null
                    updateError = null
                }) { Text(stringResource(R.string.extension_btn_got_it)) }
            },
        )
    }

    // Confirm every package, including permission-free updates. Keep the same review across migration prompts.
    pendingPackage?.let { request ->
        var submitted by remember(request) { mutableStateOf(false) }
        androidx.compose.runtime.DisposableEffect(request) {
            onDispose { if (!submitted) request.file.delete() }
        }
        ExtensionPermissionDialog(
            request = request.review,
            onDismiss = { pendingPackage = null },
            onConfirm = { grant ->
                if (!submitted) {
                    submitted = true
                    pendingPackage = null
                    sheetExtension = null
                    scope.launch { installZipPackage(request, grant) }
                }
            },
        )
    }
}

// ---------- Tab 1：市场（V1 占位） ----------

@Composable
private fun MarketTab() {
    Box(modifier = Modifier.fillMaxSize()) {
        EmptyPlaceholder(
            text = stringResource(R.string.extension_market_placeholder),
            icon = Icons.Rounded.Storefront,
            modifier = Modifier.fillMaxSize().padding(32.dp),
        )
    }
}

// ---------- Tab 2：我的拓展 ----------

@Composable
private fun InstalledExtensionsTab(
    extensions: List<InstalledExtension>,
    missingPackages: List<ExtensionEntity>,
    retained: List<RetainedData>,
    onClearRetained: (RetainedData) -> Unit,
    onUninstallMissing: (ExtensionEntity) -> Unit,
    canChoosePackage: Boolean,
    onReimport: (ExtensionEntity) -> Unit,
    backedUp: Set<String>,
    onRestore: (ExtensionEntity) -> Unit,
    drafts: List<ExtensionCreator.DraftMeta>,
    onOpenDetail: (InstalledExtension) -> Unit,
    onUninstall: (InstalledExtension) -> Unit,
) {
    val draftByAppId = remember(drafts) { drafts.associateBy { it.appId } }
    if (extensions.isEmpty() && missingPackages.isEmpty() && retained.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize()) {
            EmptyPlaceholder(
                text = stringResource(R.string.extension_installed_empty),
                icon = Icons.Rounded.Input,
                modifier = Modifier.fillMaxSize().padding(32.dp),
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
    ) {
        items(missingPackages, key = { "missing:${it.appId}" }) { missing ->
            Card(
                shape = AppShapes.CardMedium,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(packageReviewName(missing.name), style = MaterialTheme.typography.titleMedium)
                    TypeTag(missing.extensionType)
                    Text("${missing.appId} · v${missing.version}", style = MaterialTheme.typography.labelSmall)
                    if (missing.appId in backedUp) {
                        Text(stringResource(R.string.extension_backup_pending), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { onRestore(missing) }, enabled = canChoosePackage) {
                            Text(stringResource(R.string.extension_backup_review))
                        }
                    } else {
                        Text(stringResource(R.string.extension_reimport_missing),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { onReimport(missing) }, enabled = canChoosePackage) {
                        Icon(Icons.Rounded.Input, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.extension_reimport_choose))
                    }
                    TextButton(onClick = { onUninstallMissing(missing) }, enabled = canChoosePackage) {
                        Text(stringResource(R.string.extension_uninstall), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        items(extensions, key = { it.appId }) { extension ->
            val activeDraft = draftByAppId[extension.appId]
            Card(
                shape = AppShapes.CardMedium,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .clickable { onOpenDetail(extension) },
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(extension.name, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.width(8.dp))
                            TypeTag(extension.extensionType)
                            if (activeDraft != null) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    stringResource(R.string.extension_badge_dev_in_progress, activeDraft.version),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                )
                            }
                        }
                        if (extension.description.isNotBlank()) {
                            Text(
                                extension.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        Text(
                            "${extension.appId} · v${extension.version}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    // 卸载入口（卡片级，2026-11-19：卡片不再放启用开关，
                    // 运行控制归设置-小应用页；卸载走二次确认弹窗）
                    TextButton(
                        onClick = { onUninstall(extension) },
                    ) {
                        Text(
                            stringResource(R.string.extension_uninstall),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
        if (retained.isNotEmpty()) {
            item(key = "retained-header") {
                Text(stringResource(R.string.extension_retained_title), style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(vertical = 12.dp))
            }
            items(retained, key = { "retained:${it.appId}" }) { row ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.extension_retained_row, row.appId, row.rowCount),
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { onClearRetained(row) }, enabled = canChoosePackage) {
                        Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

// ---------- Tab 3：草稿箱 ----------

@Composable
private fun DraftsTab(
    drafts: List<ExtensionCreator.DraftMeta>,
    onOpenDraft: (ExtensionCreator.DraftMeta) -> Unit,
    onDeleteDraft: (ExtensionCreator.DraftMeta) -> Unit,
) {
    if (drafts.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.weight(1f))
                EmptyPlaceholder(
                    text = stringResource(R.string.extension_drafts_empty),
                    icon = Icons.Rounded.Add,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.weight(1.2f))
            }
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
    ) {
        items(drafts, key = { it.draftId }) { draft ->
            Card(
                shape = AppShapes.CardMedium,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                    .clickable { onOpenDraft(draft) },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(16.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(draft.name, style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.width(8.dp))
                            TypeTag(draft.extensionType)
                        }
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(draft.draftId, style = MaterialTheme.typography.labelSmall,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                        }
                        val base = draft.baseVersion
                        val basedOn = if (base != null) {
                            stringResource(R.string.extension_based_on, base)
                        } else null
                        Text(
                            buildString {
                                append("v${draft.version}")
                                if (basedOn != null) {
                                    append(" · $basedOn")
                                }
                                append(" · ${draft.appId}")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(
                                    R.string.extension_modified_at,
                                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                                        .format(Date(draft.updatedAt)),
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                draftValidationLabel(draft.lastValidationLevel),
                                style = MaterialTheme.typography.labelSmall,
                                color = draftValidationColor(draft.lastValidationLevel),
                            )
                        }
                    }
                    IconButton(onClick = { onDeleteDraft(draft) }) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = stringResource(R.string.extension_delete_draft_title),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

/** 草稿校验状态文案（需求一.3「简单的开发状态」） */
@Composable
private fun draftValidationLabel(level: String?): String = when (level) {
    ExtensionDraftValidator.Level.PASS.name -> stringResource(R.string.extension_validation_pass)
    ExtensionDraftValidator.Level.WARN.name -> stringResource(R.string.extension_validation_warn)
    ExtensionDraftValidator.Level.FAIL.name -> stringResource(R.string.extension_validation_fail)
    else -> stringResource(R.string.extension_validation_not_run)
}

@Composable
private fun draftValidationColor(level: String?): androidx.compose.ui.graphics.Color = when (level) {
    ExtensionDraftValidator.Level.PASS.name -> MaterialTheme.colorScheme.primary
    ExtensionDraftValidator.Level.WARN.name -> MaterialTheme.colorScheme.tertiary
    ExtensionDraftValidator.Level.FAIL.name -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(modifier = Modifier.padding(vertical = 2.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(72.dp),
        )
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
internal fun sourceLabel(sourceType: String): String = when (sourceType) {
    "LOCAL_CREATED" -> stringResource(R.string.extension_source_local_created)
    "LOCAL_IMPORT" -> stringResource(R.string.extension_source_local_import)
    "GITHUB" -> "GitHub"
    "BUILTIN" -> stringResource(R.string.extension_source_builtin)
    else -> sourceType
}
