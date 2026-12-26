package me.rerere.rikkahub.ui.pages.backup

import android.content.Context
import androidx.compose.ui.input.nestedscroll.nestedScroll
import me.rerere.rikkahub.ui.components.ime.ImeAwareScrollColumn
import me.rerere.rikkahub.ui.components.nav.OneUITopAppBar
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.ui.theme.groupContainerColor
import me.rerere.rikkahub.utils.PermissionChecker

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.MultiChoiceSegmentedButtonRow
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FileUpload
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import me.rerere.rikkahub.ui.components.ui.AppToasterState
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.ui.components.ui.HapticSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import me.rerere.rikkahub.data.datastore.WebDavConfig
import me.rerere.rikkahub.data.datastore.WebDavConfig.BackupItem.*
import me.rerere.rikkahub.data.sync.WebDavBackupItem
import me.rerere.rikkahub.data.sync.WebdavSync
import me.rerere.rikkahub.service.successMessage
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.FormItem
import me.rerere.rikkahub.ui.components.ui.StickyHeader
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.utils.fileSizeToString
import me.rerere.rikkahub.utils.onError
import me.rerere.rikkahub.utils.onLoading
import me.rerere.rikkahub.utils.onSuccess
import me.rerere.rikkahub.utils.toLocalDateTime
import org.koin.androidx.compose.koinViewModel
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.system.exitProcess

@Composable
fun BackupPage(vm: BackupVM = koinViewModel()) {
    val pagerState = rememberPagerState { 2 }
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            OneUITopAppBar(
                title = stringResource(R.string.backup_page_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    BackButton()
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = pagerState.currentPage == 0,
                    icon = {
                        Icon(Icons.Rounded.CloudSync, null)
                    },
                    label = {
                        Text(stringResource(R.string.backup_page_webdav_backup))
                    },
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(0) }
                    },
                )
                NavigationBarItem(
                    selected = pagerState.currentPage == 1,
                    icon = {
                        Icon(Icons.Rounded.Folder, null)
                    },
                    label = {
                        Text(stringResource(R.string.backup_page_import_export))
                    },
                    onClick = {
                        scope.launch { pagerState.animateScrollToPage(1) }
                    },
                )
            }
        }
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = it
        ) { page ->
            when (page) {
                0 -> {
                    WebDavPage(vm)
                }

                1 -> {
                    ImportExportPage(vm)
                }
            }
        }
    }
}

private fun AppToasterState.showBackupSummary(context: Context, stats: WebdavSync.BackupStats) {
    show(
        stats.successMessage(context),
        type = if (!stats.diary.isComplete || stats.extensions.skipped > 0) ToastType.Warning else ToastType.Success,
    )
}

@Composable
private fun WebDavPage(
    vm: BackupVM
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val webDavConfig = settings.webDavConfig
    val toaster = LocalToaster.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manualBackupStatus by vm.manualBackupStatus.collectAsStateWithLifecycle()

    LaunchedEffect(manualBackupStatus) {
        when (val s = manualBackupStatus) {
            is BackupVM.ManualBackupStatus.Success -> toaster.showBackupSummary(context, s.stats)
            is BackupVM.ManualBackupStatus.Failed -> {
                val reason = s.reason.trim().ifBlank {
                    context.getString(R.string.backup_page_unknown_error)
                }
                toaster.show(
                    message = context.getString(
                        R.string.backup_page_backup_failed_with_reason,
                        reason
                    ),
                    type = ToastType.Error
                )
            }
            else -> Unit
        }
    }

    var showBackupFiles by remember { mutableStateOf(false) }
    var showRestartDialog by remember { mutableStateOf(false) }
    // Phase 1.3: 设置写入失败提示（严格受控开关依赖真实状态回弹）
    LaunchedEffect(Unit) {
        vm.updateError.collect {
            toaster.show(context.getString(R.string.operation_failed), type = ToastType.Error)
        }
    }
    var restoreResult by remember { mutableStateOf<WebdavSync.RestoreResult?>(null) }
    var restoringItemId by remember { mutableStateOf<String?>(null) }
    // P0-1: 远端备份删除必须二次确认（删除是破坏性且不可逆操作）
    var backupFileToDelete by remember { mutableStateOf<WebDavBackupItem?>(null) }

    // Permission handling after restore
    var pendingPermissions by remember { mutableStateOf<List<String>>(emptyList()) }
    var showPermissionDialog by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        // Permissions requested, now show restart dialog
        showRestartDialog = true
    }

    fun updateWebDavConfig(newConfig: WebDavConfig) {
        vm.updateSettings(settings.copy(webDavConfig = newConfig))
    }

    // Phase 1.11: ImeAwareScrollColumn（获焦输入框自动滚入键盘可视区）
    ImeAwareScrollColumn(
        modifier = Modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Card(
            shape = me.rerere.rikkahub.ui.theme.AppShapes.CardLarge,
            colors = androidx.compose.material3.CardDefaults.cardColors(
                containerColor = groupContainerColor()
            )
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FormItem(
                    label = { Text(stringResource(R.string.backup_page_webdav_server_address)) }
                ) {
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth(),
                        value = webDavConfig.url,
                        onValueChange = { updateWebDavConfig(webDavConfig.copy(url = it.trim())) },
                        singleLine = true
                    )
                }
                FormItem(
                    label = { Text(stringResource(R.string.backup_page_username)) }
                ) {
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth(),
                        value = webDavConfig.username,
                        onValueChange = {
                            updateWebDavConfig(
                                webDavConfig.copy(
                                    username = it.trim()
                                )
                            )
                        },
                        singleLine = true
                    )
                }
                FormItem(
                    label = { Text(stringResource(R.string.backup_page_password)) }
                ) {
                    var passwordVisible by remember { mutableStateOf(false) }
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth(),
                        value = webDavConfig.password,
                        onValueChange = { updateWebDavConfig(webDavConfig.copy(password = it)) },
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            val image = if (passwordVisible)
                                Icons.Rounded.VisibilityOff
                            else
                                Icons.Rounded.Visibility
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(imageVector = image, null)
                            }
                        },
                        singleLine = true
                    )
                }
                FormItem(
                    label = { Text(stringResource(R.string.backup_page_path)) }
                ) {
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth(),
                        value = webDavConfig.path,
                        onValueChange = { updateWebDavConfig(webDavConfig.copy(path = it.trim())) },
                        singleLine = true
                    )
                }
            }
        }

        Card(
            shape = me.rerere.rikkahub.ui.theme.AppShapes.CardLarge,
            colors = androidx.compose.material3.CardDefaults.cardColors(
                containerColor = groupContainerColor()
            )
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                FormItem(
                    modifier = Modifier.fillMaxWidth(),
                    label = {
                        Text(stringResource(R.string.backup_page_backup_items))
                    }
                ) {
                    // 两分组卡片布局（AGENTS.md 12.7）：基础数据 / 媒体资产；
                    // 媒体资产依赖 DATABASE，未勾选 DATABASE 时禁用
                    val databaseEnabled = DATABASE in webDavConfig.items
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "基础数据",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            BackupItemCard(
                                item = DATABASE,
                                title = stringResource(R.string.backup_page_chat_records),
                                description = "数据库与设置",
                                icon = null,
                                checked = DATABASE in webDavConfig.items,
                                enabled = true,
                                onCheckedChange = { checked ->
                                    val newItems = if (checked) {
                                        webDavConfig.items + DATABASE
                                    } else {
                                        webDavConfig.items - DATABASE
                                    }
                                    updateWebDavConfig(webDavConfig.copy(items = newItems))
                                },
                                modifier = Modifier.weight(1f)
                            )
                            BackupItemCard(
                                item = FILES,
                                title = stringResource(R.string.backup_page_files),
                                description = "附件与头像",
                                icon = null,
                                checked = FILES in webDavConfig.items,
                                enabled = true,
                                onCheckedChange = { checked ->
                                    val newItems = if (checked) {
                                        webDavConfig.items + FILES
                                    } else {
                                        webDavConfig.items - FILES
                                    }
                                    updateWebDavConfig(webDavConfig.copy(items = newItems))
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Text(
                            text = "媒体资产",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            BackupItemCard(
                                item = CALL_RECORDINGS,
                                title = "通话录音",
                                description = "私有目录录音文件",
                                icon = null,
                                checked = CALL_RECORDINGS in webDavConfig.items,
                                enabled = databaseEnabled,
                                onCheckedChange = { checked ->
                                    val newItems = if (checked) {
                                        webDavConfig.items + CALL_RECORDINGS
                                    } else {
                                        webDavConfig.items - CALL_RECORDINGS
                                    }
                                    updateWebDavConfig(webDavConfig.copy(items = newItems))
                                },
                                modifier = Modifier.weight(1f)
                            )
                            BackupItemCard(
                                item = RADIO_AUDIO,
                                title = "电台音频",
                                description = "小机电台节目音频",
                                icon = null,
                                checked = RADIO_AUDIO in webDavConfig.items,
                                enabled = databaseEnabled,
                                onCheckedChange = { checked ->
                                    val newItems = if (checked) {
                                        webDavConfig.items + RADIO_AUDIO
                                    } else {
                                        webDavConfig.items - RADIO_AUDIO
                                    }
                                    updateWebDavConfig(webDavConfig.copy(items = newItems))
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            BackupItemCard(
                                item = TTS_CACHE,
                                title = stringResource(R.string.backup_page_tts_cache),
                                description = "语音缓存",
                                icon = null,
                                checked = TTS_CACHE in webDavConfig.items,
                                enabled = true,
                                onCheckedChange = { checked ->
                                    val newItems = if (checked) {
                                        webDavConfig.items + TTS_CACHE
                                    } else {
                                        webDavConfig.items - TTS_CACHE
                                    }
                                    updateWebDavConfig(webDavConfig.copy(items = newItems))
                                },
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }

                // 安全提示：备份包暂未加密，密钥明文随包上传（见 WebDAV 备份安全审查）
                Text(
                    text = stringResource(R.string.backup_page_plaintext_warning),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                ListItem(
                    modifier = Modifier.fillMaxWidth(),
                    headlineContent = {
                        Text(stringResource(R.string.backup_page_auto_backup_on_start))
                    },
                    supportingContent = {
                        Text(stringResource(R.string.backup_page_auto_backup_on_start_desc))
                    },
                    trailingContent = {
                        HapticSwitch(
                            checked = settings.autoBackupOnStart,
                            // 异步持久化（DataStore 写入）：严格受控，写入失败经 vm.updateError 提示并回弹
                            optimistic = false,
                            onCheckedChange = {
                                vm.updateSettings(settings.copy(autoBackupOnStart = it))
                            }
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                )
                // 增加选择保留的备份个数功能
                FormItem(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    label = { Text(stringResource(R.string.backup_page_max_backup_files)) }
                ) {
                    OutlinedTextField(
                        modifier = Modifier.fillMaxWidth(),
                        value = webDavConfig.maxBackupFiles.toString(),
                        onValueChange = { value ->
                            val newValue = value.filter { it.isDigit() }.toIntOrNull() ?: 1
                            updateWebDavConfig(webDavConfig.copy(maxBackupFiles = newValue.coerceAtLeast(1)))
                        },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            keyboardType = androidx.compose.ui.text.input.KeyboardType.Number
                        ),
                        suffix = { Text(stringResource(R.string.backup_page_max_backup_files_suffix)) },
                        singleLine = true
                    )
                }

            }
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
        ) {
            OutlinedButton(
                onClick = {
                    scope.launch {
                        try {
                            vm.testWebDav()
                            toaster.show(
                                context.getString(R.string.backup_page_connection_success),
                                type = ToastType.Success
                            )
                        } catch (e: Exception) {
                            e.printStackTrace()
                            toaster.show(
                                context.getString(
                                    R.string.backup_page_connection_failed,
                                    e.message ?: ""
                                ), type = ToastType.Error
                            )
                        }
                    }
                }
            ) {
                Text(stringResource(R.string.backup_page_test_connection))
            }
            OutlinedButton(
                onClick = {
                    showBackupFiles = true
                }
            ) {
                Text(stringResource(R.string.backup_page_restore))
            }

            Button(
                onClick = {
                    vm.backupNow(scope)
                },
                enabled = manualBackupStatus != BackupVM.ManualBackupStatus.Running
            ) {
                if (manualBackupStatus == BackupVM.ManualBackupStatus.Running) {
                    CircularWavyProgressIndicator(modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.backup_page_backing_up))
                } else {
                    Icon(Icons.Rounded.CloudUpload, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.backup_page_backup_now))
                }
            }
        }
    }

    if (showBackupFiles) {
        ModalBottomSheet(
            onDismissRequest = {
                showBackupFiles = false
            },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = AppShapes.BottomSheet,
            sheetState = rememberModalBottomSheetState(
                skipPartiallyExpanded = true
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.8f)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    stringResource(R.string.backup_page_webdav_backup_files),
                    modifier = Modifier.fillMaxWidth()
                )
                val backupItems by vm.webDavBackupItems.collectAsStateWithLifecycle()
                backupItems.onSuccess {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(it) { item ->
                            BackupItemCard(
                                item = item,
                                isRestoring = restoringItemId == item.displayName,
                                onDelete = {
                                    // P0-1: 只登记待删除项，确认弹窗通过后才执行删除
                                    backupFileToDelete = item
                                },
                                onRestore = { item ->
                                    scope.launch {
                                        restoringItemId = item.displayName
                                        runCatching {
                                            val result = vm.restore(item = item)
                                            restoreResult = result
                                            toaster.show(
                                                context.getString(R.string.backup_page_restore_success),
                                                type = ToastType.Success
                                            )
                                            showBackupFiles = false

                                            // Check for missing permissions after restore
                                            val assistants = vm.settings.value.assistants
                                            val missing = PermissionChecker.getMissingPermissions(context, assistants)
                                            if (missing.isNotEmpty()) {
                                                pendingPermissions = missing
                                                showPermissionDialog = true
                                            } else {
                                                showRestartDialog = true
                                            }
                                        }.onFailure { err ->
                                            err.printStackTrace()
                                            toaster.show(
                                                context.getString(
                                                    R.string.backup_page_restore_failed,
                                                    err.message ?: ""
                                                ),
                                                type = ToastType.Error
                                            )
                                        }
                                        restoringItemId = null
                                    }
                                },
                            )
                        }
                    }
                }.onError {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.backup_page_loading_failed, it.message ?: ""),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }.onLoading {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularWavyProgressIndicator(modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
    }

    // P0-1: 远端备份删除二次确认（dangerous=true，确认按钮 error 色）
    backupFileToDelete?.let { target ->
        ConfirmDialog(
            onDismissRequest = { backupFileToDelete = null },
            onConfirm = {
                backupFileToDelete = null
                scope.launch {
                    runCatching {
                        vm.deleteWebDavBackupFile(target)
                        toaster.show(
                            context.getString(R.string.backup_page_delete_success),
                            type = ToastType.Success
                        )
                        vm.loadBackupFileItems()
                    }.onFailure { err ->
                        err.printStackTrace()
                        toaster.show(
                            context.getString(
                                R.string.backup_page_delete_failed,
                                err.message ?: ""
                            ),
                            type = ToastType.Error
                        )
                    }
                }
            },
            title = stringResource(R.string.backup_page_delete_confirm_title),
            text = stringResource(R.string.backup_page_delete_confirm_text, target.displayName),
            confirmText = stringResource(R.string.backup_page_delete),
            dismissText = stringResource(R.string.cancel),
            dangerous = true
        )
    }

    // Permission explanation dialog
    if (showPermissionDialog) {
        RestorePermissionDialog(
            pendingPermissions = pendingPermissions,
            context = context,
            onGrant = {
                showPermissionDialog = false
                permissionLauncher.launch(pendingPermissions.toTypedArray())
            },
            onSkip = {
                showPermissionDialog = false
                showRestartDialog = true
            }
        )
    }

    if (showRestartDialog) {
        val result = restoreResult // Capture immutable for checking
        BackupDialog(
            result = result,
            onConfirm = {
                vm.restartApp(context)
            }
        )
    }
}

@Composable
private fun BackupItemCard(
    item: WebDavBackupItem,
    isRestoring: Boolean = false,
    onDelete: (WebDavBackupItem) -> Unit = {},
    onRestore: (WebDavBackupItem) -> Unit = {},
) {
    Card(
        shape = me.rerere.rikkahub.ui.theme.AppShapes.CardLarge,
        colors = androidx.compose.material3.CardDefaults.cardColors(
            containerColor = groupContainerColor()
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = item.displayName,
                style = MaterialTheme.typography.titleMedium
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.lastModified.toLocalDateTime(),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = item.size.fileSizeToString(),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = {
                    onDelete(item)
                },
                enabled = !isRestoring
            ) {
                Text(stringResource(R.string.backup_page_delete))
            }
            Button(
                onClick = {
                    onRestore(item)
                },
                enabled = !isRestoring
            ) {
                if (isRestoring) {
                    CircularWavyProgressIndicator(modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (isRestoring) stringResource(R.string.backup_page_restoring) else stringResource(R.string.backup_page_restore_now))
            }
        }
    }
}

@Composable
private fun ImportExportPage(
    vm: BackupVM
) {
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var isExporting by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }
    var showRestartDialog by remember { mutableStateOf(false) }

    var restoreResult by remember { mutableStateOf<WebdavSync.RestoreResult?>(null) }

    // Permission handling after restore
    var pendingPermissions by remember { mutableStateOf<List<String>>(emptyList()) }
    var showPermissionDialog by remember { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        // Permissions requested, now show restart dialog
        showRestartDialog = true
    }

    // 导入类型：local 为本地备份，chatbox 为 Chatbox 导入
    var importType by remember { mutableStateOf("local") }

    // 创建文件保存的launcher
    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        uri?.let { targetUri ->
            scope.launch {
                isExporting = true
                runCatching {
                    val stats = withContext(Dispatchers.IO) {
                        val backup = vm.exportToFile()
                        try {
                            val output = checkNotNull(context.contentResolver.openOutputStream(targetUri)) {
                                context.getString(R.string.backup_file_unavailable)
                            }
                            output.use { stream ->
                                FileInputStream(backup.file).use { it.copyTo(stream) }
                            }
                            backup.stats
                        } finally {
                            backup.file.delete()
                        }
                    }
                    toaster.showBackupSummary(context, stats)
                }.onFailure { e ->
                    e.printStackTrace()
                    toaster.show(
                        context.getString(R.string.backup_page_backup_failed_with_reason, e.message ?: ""),
                        type = ToastType.Error
                    )
                }
                isExporting = false
            }
        }
    }

    // 创建文件选择的launcher
    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { sourceUri ->
            scope.launch {
                isRestoring = true
                runCatching {
                    when (importType) {
                        "local" -> {
                            restoreResult = withContext(Dispatchers.IO) {
                                val tempFile = File.createTempFile("temp_restore_", ".zip", context.cacheDir)
                                try {
                                    val input = checkNotNull(context.contentResolver.openInputStream(sourceUri)) {
                                        context.getString(R.string.backup_file_unavailable)
                                    }
                                    input.use { stream ->
                                        FileOutputStream(tempFile).use { stream.copyTo(it) }
                                    }
                                    vm.restoreFromLocalFile(tempFile)
                                } finally {
                                    tempFile.delete()
                                }
                            }
                        }
                    }

                    toaster.show(
                        context.getString(R.string.backup_page_restore_success),
                        type = ToastType.Success
                    )

                    // Check for missing permissions after restore
                    val assistants = vm.settings.value.assistants
                    val missing = PermissionChecker.getMissingPermissions(context, assistants)
                    if (missing.isNotEmpty()) {
                        pendingPermissions = missing
                        showPermissionDialog = true
                    } else {
                        showRestartDialog = true
                    }
                }.onFailure { e ->
                    e.printStackTrace()
                    toaster.show(
                        context.getString(R.string.backup_page_restore_failed, e.message ?: ""),
                        type = ToastType.Error
                    )
                }
                isRestoring = false
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(16.dp)
    ) {
        stickyHeader {
            StickyHeader {
                Text(stringResource(R.string.backup_page_local_backup_export))
            }
        }

        item {
            Card(
                shape = me.rerere.rikkahub.ui.theme.AppShapes.CardLarge,
                colors = androidx.compose.material3.CardDefaults.cardColors(
                    containerColor = groupContainerColor()
                ),
                onClick = {
                    if (!isExporting) {
                        val timestamp = LocalDateTime.now()
                            .format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
                        createDocumentLauncher.launch("Evolia_backup_$timestamp.zip")
                    }
                }
            ) {
                ListItem(
                    headlineContent = {
                        Text(stringResource(R.string.backup_page_local_backup_export))
                    },
                    supportingContent = {
                        Text(
                            if (isExporting) stringResource(R.string.backup_page_exporting) else stringResource(
                                R.string.backup_page_export_desc
                            )
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        if (isExporting) {
                            CircularWavyProgressIndicator(
                                modifier = Modifier.size(24.dp)
                            )
                        } else {
                            Icon(Icons.Rounded.FileUpload, null)
                        }
                    }
                )
            }
        }

        item {
            Card(
                shape = me.rerere.rikkahub.ui.theme.AppShapes.CardLarge,
                colors = androidx.compose.material3.CardDefaults.cardColors(
                    containerColor = groupContainerColor()
                ),
                onClick = {
                    if (!isRestoring) {
                        importType = "local"
                        openDocumentLauncher.launch(arrayOf("application/zip"))
                    }
                }
            ) {
                ListItem(
                    headlineContent = {
                        Text(stringResource(R.string.backup_page_local_backup_import))
                    },
                    supportingContent = {
                        Text(
                            if (isRestoring) stringResource(R.string.backup_page_importing) else stringResource(
                                R.string.backup_page_import_desc
                            )
                        )
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        if (isRestoring) {
                            CircularWavyProgressIndicator(
                                modifier = Modifier.size(24.dp)
                            )
                        } else {
                            Icon(Icons.Rounded.SystemUpdateAlt, null)
                        }
                    }
                )
            }
        }
    }

    // Permission explanation dialog
    if (showPermissionDialog) {
        RestorePermissionDialog(
            pendingPermissions = pendingPermissions,
            context = context,
            onGrant = {
                showPermissionDialog = false
                permissionLauncher.launch(pendingPermissions.toTypedArray())
            },
            onSkip = {
                showPermissionDialog = false
                showRestartDialog = true
            }
        )
    }

    // 重启对话框
    if (showRestartDialog) {
        val result = restoreResult // Capture immutable for checking
        BackupDialog(
            result = result,
            onConfirm = {
                vm.restartApp(context)
            }
        )
    }
}

@Composable
private fun BackupDialog(
    result: WebdavSync.RestoreResult?,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = {}, // Disallow dismissing by clicking outside
        shape = AppShapes.Dialog,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = { Text(stringResource(R.string.backup_page_restart_app)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.backup_page_restart_desc))

                result?.let {
                    val packages = it.extensions
                    if (packages.included > 0 || packages.skipped > 0) {
                        Text(
                            stringResource(R.string.restore_extension_counts, packages.included, packages.skipped),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            stringResource(
                                R.string.restore_extension_review,
                                stringResource(R.string.extension_center_title),
                                stringResource(R.string.extension_tab_installed),
                            )
                        )
                    }
                    if (it.sanitization.skippedRows > 0 || it.settingsCleanup.totalIssuesFixed > 0 || it.settingsCleanup.unsupportedZipEntriesBytes > 0) {
                        Card(
                            colors = androidx.compose.material3.CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            )
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    text = stringResource(R.string.restore_report_title),
                                    style = MaterialTheme.typography.labelMedium
                                )
                                if (it.sanitization.skippedRows > 0) {
                                    Text(stringResource(R.string.restore_report_invalid, it.sanitization.skippedRows))
                                }
                                if (it.settingsCleanup.totalIssuesFixed > 0) {
                                    Text(stringResource(R.string.restore_report_settings, it.settingsCleanup.totalIssuesFixed))
                                }
                                if (it.settingsCleanup.unsupportedZipEntriesBytes > 0) {
                                    Text(stringResource(R.string.restore_report_unsupported, it.settingsCleanup.unsupportedZipEntriesBytes.fileSizeToString()))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm
            ) {
                Text(stringResource(R.string.backup_page_restart_app))
            }
        },
    )
}

/**
 * 备份项卡片（两分组布局）：图标 + 名称 + 说明 + Checkbox。
 * 媒体资产项依赖 DATABASE，未勾选 DATABASE 时禁用（AGENTS.md 12.7）。
 */
@Composable
private fun BackupItemCard(
    item: WebDavConfig.BackupItem,
    title: String,
    description: String,
    icon: ImageVector?,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val containerColor = if (enabled) {
        MaterialTheme.colorScheme.surfaceContainerLow
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.5f)
    }
    Surface(
        onClick = { if (enabled) onCheckedChange(!checked) },
        enabled = enabled,
        shape = me.rerere.rikkahub.ui.theme.AppShapes.CardMedium,
        color = containerColor,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.weight(1f)
                )
                Checkbox(
                    checked = checked,
                    onCheckedChange = { if (enabled) onCheckedChange(it) },
                    enabled = enabled
                )
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2
            )
        }
    }
}

// Phase 2.7: 恢复权限说明弹窗唯一实现（WebDavPage 与 ImportExportPage 原两份逐字重复）
@Composable
private fun RestorePermissionDialog(
    pendingPermissions: List<String>,
    context: android.content.Context,
    onGrant: () -> Unit,
    onSkip: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onSkip,
        shape = AppShapes.Dialog,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        titleContentColor = MaterialTheme.colorScheme.onSurface,
        textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        title = { Text(stringResource(R.string.permissions_required)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.backup_permission))
                PermissionChecker.getPermissionDescriptions(context, pendingPermissions).forEach { desc ->
                    Text("• $desc", style = MaterialTheme.typography.bodySmall)
                }
                Text(stringResource(R.string.all_permission_tips), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(onClick = onGrant) {
                Text(stringResource(R.string.grant_permission))
            }
        },
        dismissButton = {
            TextButton(onClick = onSkip) {
                Text(stringResource(R.string.skip))
            }
        }
    )
}
