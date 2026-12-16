package me.rerere.rikkahub.ui.pages.setting

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.drop
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import me.rerere.rikkahub.common.ui.components.EmptyPlaceholder
import me.rerere.rikkahub.common.ui.components.InlineSpinner
import me.rerere.rikkahub.data.sandboxfile.MarkdownInsertRules
import me.rerere.rikkahub.data.sandboxfile.SandboxFileInfo
import me.rerere.rikkahub.data.sandboxfile.SandboxFileRepository
import me.rerere.rikkahub.ui.components.ime.ImeAwareEditorColumn
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.nav.OneUITopAppBar
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.MarkdownDocumentViewer
import me.rerere.rikkahub.ui.components.ui.TOAST_DURATION_MEDIUM
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.AppShapes
import org.koin.androidx.compose.koinViewModel

/**
 * 沙箱文本文件编辑页（设置 → Agent 文件）。
 *
 * 支持 md/markdown/txt 的查看与编辑：**默认以预览模式打开**（md 渲染、txt 只读文本），
 * 顶栏铅笔/眼睛按钮切换编辑模式；编辑态提供 Markdown 快捷条
 * （行级前缀切换语义 + 选区包裹，插入逻辑见 [MarkdownInsertRules]）。
 * 顶栏保存按钮手动写回（无自动保存）；有未保存修改时返回弹确认。
 * 正文编辑状态由 [SandboxFileEditVM] 持有，旋转屏幕与预览/编辑切换不丢失。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SandboxFileEditorPage(
    fileId: String,
    vm: SandboxFileEditVM = koinViewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val navController = LocalNavController.current
    val toaster = LocalToaster.current

    var previewMode by rememberSaveable { mutableStateOf(true) }
    var showDiscardDialog by remember { mutableStateOf(false) }

    // 进页面加载（幂等）
    LaunchedEffect(fileId) {
        vm.init(fileId)
    }

    // 首次输入置 dirty（撤销回原文不复位，代价低且更保守）
    LaunchedEffect(state.textFieldState) {
        val textState = state.textFieldState ?: return@LaunchedEffect
        snapshotFlow { textState.text }
            .drop(1)
            .collect { vm.markDirty() }
    }

    val savedToast = stringResource(R.string.sandbox_file_edit_saved_toast)
    val saveFailedToast = stringResource(R.string.sandbox_file_edit_save_failed_toast)

    val handleSaveResult: (SandboxFileRepository.TextWriteResult) -> Unit = { result ->
        when (result) {
            is SandboxFileRepository.TextWriteResult.Success -> {
                // 通知列表页刷新（大小/时间变化），消费后列表页立即清空标记
                navController.previousBackStackEntry?.savedStateHandle?.set(
                    SANDBOX_FILES_DIRTY_KEY, true
                )
                toaster.show(savedToast, type = ToastType.Success, duration = TOAST_DURATION_MEDIUM)
                navController.popBackStack()
            }
            else -> toaster.show(saveFailedToast, type = ToastType.Error, duration = TOAST_DURATION_MEDIUM)
        }
    }

    val requestExit: () -> Unit = {
        if (state.dirty && !state.saving && state.textFieldState != null) {
            showDiscardDialog = true
        } else {
            navController.popBackStack()
        }
    }

    // 系统返回键与顶栏返回共用未保存检查
    BackHandler(
        enabled = state.dirty && !state.saving && state.textFieldState != null
    ) {
        showDiscardDialog = true
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    // 预览态 + Markdown 文件 → 使用共享阅读组件（自带目录/搜索顶栏）
    val useDocumentViewer = previewMode && state.file?.isMarkdownFile() == true && state.textFieldState != null && state.loadError == null

    if (useDocumentViewer) {
        MarkdownDocumentViewer(
            content = state.textFieldState!!.text.toString(),
            title = state.file?.name ?: fileId.substringAfter(':').substringAfterLast('/'),
            navigationIcon = { BackButton(onClick = requestExit) },
            actions = {
                // 预览态也允许切回编辑 + 保存
                IconButton(onClick = { previewMode = false }) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = stringResource(R.string.sandbox_file_edit_editing_cd),
                    )
                }
                if (state.saving) {
                    Box(Modifier.padding(horizontal = 14.dp)) {
                        InlineSpinner(size = 20.dp)
                    }
                } else {
                    IconButton(
                        onClick = { vm.save(handleSaveResult) },
                        enabled = state.dirty
                    ) {
                        Icon(
                            Icons.Rounded.Save,
                            contentDescription = stringResource(R.string.sandbox_file_edit_save_cd),
                        )
                    }
                }
            },
        )
    } else {
        Scaffold(
            topBar = {
                OneUITopAppBar(
                    title = state.file?.name ?: fileId.substringAfter(':').substringAfterLast('/'),
                    scrollBehavior = scrollBehavior,
                    largeTitle = false,
                    navigationIcon = { BackButton(onClick = requestExit) },
                    actions = {
                        if (state.textFieldState != null) {
                            // 预览/编辑切换：md 与 txt 都有（txt 预览 = 只读文本）
                            IconButton(onClick = { previewMode = !previewMode }) {
                                Icon(
                                    imageVector = if (previewMode) Icons.Rounded.Edit else Icons.Rounded.Visibility,
                                    contentDescription = stringResource(
                                        if (previewMode) R.string.sandbox_file_edit_editing_cd
                                        else R.string.sandbox_file_edit_preview_cd
                                    )
                                )
                            }
                            if (state.saving) {
                                Box(Modifier.padding(horizontal = 14.dp)) {
                                    InlineSpinner(size = 20.dp)
                                }
                            } else {
                                IconButton(
                                    onClick = { vm.save(handleSaveResult) },
                                    enabled = state.dirty
                                ) {
                                    Icon(
                                        Icons.Rounded.Save,
                                        contentDescription = stringResource(R.string.sandbox_file_edit_save_cd)
                                    )
                                }
                            }
                        }
                    }
                )
            }
        ) { padding ->
            val loadError = state.loadError
            when {
                state.loading -> {
                    Box(
                        Modifier.fillMaxSize().padding(padding),
                        contentAlignment = Alignment.Center
                    ) {
                        InlineSpinner()
                    }
                }
                loadError != null -> {
                    LoadErrorContent(loadError)
                }
                else -> {
                    val textState = state.textFieldState
                    if (textState == null) {
                        Box(
                            Modifier.fillMaxSize().padding(padding),
                            contentAlignment = Alignment.Center
                        ) {
                            InlineSpinner()
                        }
                    } else if (previewMode) {
                        // txt 预览（md 已走上面的 MarkdownDocumentViewer 分支）：只读文本，长按可复制
                        ReadOnlyTextPreview(textState, Modifier.padding(padding))
                    } else {
                        // 编辑态：编辑框（weight 1f）+ 底部 Markdown 快捷条，键盘弹出时整列收缩
                        ImeAwareEditorColumn(modifier = Modifier.padding(padding)) {
                            OutlinedTextField(
                                state = textState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    lineHeight = 20.sp
                                ),
                            )
                            MarkdownToolbarRow(
                                onInsert = { kind -> applyToolbarInsert(textState, kind) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDiscardDialog) {
        ConfirmDialog(
            onDismissRequest = { showDiscardDialog = false },
            onConfirm = {
                showDiscardDialog = false
                navController.popBackStack()
            },
            title = stringResource(R.string.sandbox_file_edit_discard_title),
            confirmText = stringResource(R.string.sandbox_file_edit_discard_confirm),
            dismissText = stringResource(R.string.sandbox_file_edit_discard_dismiss),
            text = stringResource(R.string.sandbox_file_edit_discard_text),
            dangerous = true
        )
    }
}

/** 加载失败占位（过大 / 非 UTF-8 / 不存在 / 读取失败），不可编辑 */
@Composable
private fun LoadErrorContent(error: SandboxFileRepository.TextReadResult) {
    val toaster = LocalToaster.current
    val message = when (error) {
        SandboxFileRepository.TextReadResult.TooLarge ->
            stringResource(R.string.sandbox_file_edit_too_large_toast)
        SandboxFileRepository.TextReadResult.NotUtf8 ->
            stringResource(R.string.sandbox_file_edit_not_utf8_toast)
        SandboxFileRepository.TextReadResult.NotFound ->
            stringResource(R.string.sandbox_file_edit_not_found_toast)
        else -> stringResource(R.string.sandbox_file_edit_read_failed_toast)
    }
    LaunchedEffect(error) {
        toaster.show(message, type = ToastType.Error, duration = TOAST_DURATION_MEDIUM)
    }
    Box(
        Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        EmptyPlaceholder(
            text = message,
            icon = Icons.Rounded.ErrorOutline
        )
    }
}

/** 是否为可渲染 Markdown 的文件（md/markdown；txt 预览为只读文本） */
private fun SandboxFileInfo?.isMarkdownFile(): Boolean {
    val ext = this?.extension?.lowercase() ?: return false
    return ext == "md" || ext == "markdown"
}

// ===== Markdown 快捷条 =====

/** 快捷条按钮顺序（标准 9 个） */
private val TOOLBAR_KINDS = listOf(
    MarkdownInsertRules.Kind.H1,
    MarkdownInsertRules.Kind.H2,
    MarkdownInsertRules.Kind.H3,
    MarkdownInsertRules.Kind.BULLET_LIST,
    MarkdownInsertRules.Kind.QUOTE,
    MarkdownInsertRules.Kind.BOLD,
    MarkdownInsertRules.Kind.ITALIC,
    MarkdownInsertRules.Kind.INLINE_CODE,
    MarkdownInsertRules.Kind.LINK,
)

/**
 * 把快捷条插入结果应用到编辑状态。
 * 插入决策在纯函数 [MarkdownInsertRules] 中完成，这里只做范围替换 + 光标落位。
 */
private fun applyToolbarInsert(state: TextFieldState, kind: MarkdownInsertRules.Kind) {
    val edit = MarkdownInsertRules.apply(
        text = state.text.toString(),
        selectionStart = state.selection.start,
        selectionEnd = state.selection.end,
        kind = kind,
    )
    state.edit {
        replace(edit.replaceStart, edit.replaceEnd, edit.newText)
        selection = TextRange(edit.cursorStart, edit.cursorEnd)
    }
}

/** 编辑态底部的 Markdown 快捷条（横向滚动，点击不清键盘焦点） */
@Composable
private fun MarkdownToolbarRow(onInsert: (MarkdownInsertRules.Kind) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TOOLBAR_KINDS.forEach { kind ->
            MarkdownToolbarChip(kind = kind, onInsert = onInsert)
        }
    }
}

@Composable
private fun MarkdownToolbarChip(
    kind: MarkdownInsertRules.Kind,
    onInsert: (MarkdownInsertRules.Kind) -> Unit,
) {
    Surface(
        onClick = { onInsert(kind) },
        shape = AppShapes.CardSmall,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (kind == MarkdownInsertRules.Kind.LINK) {
                Icon(
                    Icons.Rounded.Link,
                    contentDescription = stringResource(kind.contentDescriptionRes()),
                    modifier = Modifier.size(18.dp),
                )
            } else {
                val base = MaterialTheme.typography.labelLarge
                Text(
                    text = kind.symbol(),
                    style = when (kind) {
                        MarkdownInsertRules.Kind.BOLD -> base.copy(fontWeight = FontWeight.Bold)
                        MarkdownInsertRules.Kind.ITALIC -> base.copy(fontStyle = FontStyle.Italic)
                        MarkdownInsertRules.Kind.INLINE_CODE -> base.copy(fontFamily = FontFamily.Monospace)
                        else -> base
                    }
                )
            }
        }
    }
}

/** 快捷条按钮面上的符号文本（语法符号本身，无需翻译；无障碍描述走 strings） */
private fun MarkdownInsertRules.Kind.symbol(): String = when (this) {
    MarkdownInsertRules.Kind.H1 -> "H1"
    MarkdownInsertRules.Kind.H2 -> "H2"
    MarkdownInsertRules.Kind.H3 -> "H3"
    MarkdownInsertRules.Kind.BULLET_LIST -> "•"
    MarkdownInsertRules.Kind.QUOTE -> ">"
    MarkdownInsertRules.Kind.BOLD -> "B"
    MarkdownInsertRules.Kind.ITALIC -> "I"
    MarkdownInsertRules.Kind.INLINE_CODE -> "`"
    MarkdownInsertRules.Kind.LINK -> ""
}

private fun MarkdownInsertRules.Kind.contentDescriptionRes(): Int = when (this) {
    MarkdownInsertRules.Kind.H1 -> R.string.sandbox_file_edit_md_h1_cd
    MarkdownInsertRules.Kind.H2 -> R.string.sandbox_file_edit_md_h2_cd
    MarkdownInsertRules.Kind.H3 -> R.string.sandbox_file_edit_md_h3_cd
    MarkdownInsertRules.Kind.BULLET_LIST -> R.string.sandbox_file_edit_md_bullet_cd
    MarkdownInsertRules.Kind.QUOTE -> R.string.sandbox_file_edit_md_quote_cd
    MarkdownInsertRules.Kind.BOLD -> R.string.sandbox_file_edit_md_bold_cd
    MarkdownInsertRules.Kind.ITALIC -> R.string.sandbox_file_edit_md_italic_cd
    MarkdownInsertRules.Kind.INLINE_CODE -> R.string.sandbox_file_edit_md_code_cd
    MarkdownInsertRules.Kind.LINK -> R.string.sandbox_file_edit_md_link_cd
}

/** txt 预览：只读等宽文本，长按可选中复制 */
@Composable
private fun ReadOnlyTextPreview(state: TextFieldState, modifier: Modifier = Modifier) {
    SelectionContainer {
        Text(
            text = state.text.toString(),
            modifier = modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            style = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = FontFamily.Monospace,
                lineHeight = 20.sp
            ),
        )
    }
}
