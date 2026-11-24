package me.rerere.rikkahub.ui.pages.discover

import me.rerere.rikkahub.common.ui.components.InlineSpinner
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.core.data.db.entity.AgentDiaryEntity
import me.rerere.rikkahub.core.data.db.entity.DiaryCommentEntity
import me.rerere.rikkahub.core.data.db.entity.DiaryImage
import me.rerere.rikkahub.core.data.db.entity.OcrStatus
import me.rerere.rikkahub.ui.components.chat.TypingIndicator
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.nav.OneUITopAppBar
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.ui.UIAvatar
import me.rerere.rikkahub.ui.components.ui.ImagePreviewDialog
import me.rerere.rikkahub.ui.components.ui.MissingImagePlaceholder
import me.rerere.rikkahub.ui.components.ui.icons.HeartIcon
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.AppShapes
import org.koin.androidx.compose.koinViewModel
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiaryDetailPage(
    diaryId: String,
    vm: DiaryVM = koinViewModel()
) {
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    // 使用 observeDiaryById（Room 响应式 Flow）：DB 更新会自动 emit，无需退出重进
    val diaryState by remember(diaryId) { vm.observeDiaryById(diaryId) }.collectAsStateWithLifecycle(null)
    val comments by vm.getComments(diaryId).collectAsStateWithLifecycle(emptyList())
    val settings by vm.settings.collectAsStateWithLifecycle()
    // 评论请求中：显示 loading + 禁用发送按钮
    val isCommenting by vm.isCommenting.collectAsStateWithLifecycle()

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    // 图片放大预览
    var previewImagePaths by remember { mutableStateOf<List<String>?>(null) }
    var previewInitialIndex by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            OneUITopAppBar(
                title = stringResource(R.string.diary_detail_title),
                scrollBehavior = scrollBehavior,
                navigationIcon = { BackButton() },
                actions = {
                    IconButton(onClick = {
                        navController.navigate(Screen.DiaryEditor(diaryId))
                    }) {
                        Icon(Icons.Rounded.Edit, null)
                    }
                }
            )
        },
        modifier = Modifier
            .nestedScroll(scrollBehavior.nestedScrollConnection)
            .imePadding()
    ) { padding ->
        if (diaryState == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                InlineSpinner()
            }
        } else {
            val diary = diaryState!!
            var replyingTo by remember { mutableStateOf<DiaryCommentEntity?>(null) }
            val listState = rememberLazyListState()

            // 回复模式或评论列表变化时，自动滚到底部，确保输入区域与目标评论可见
            LaunchedEffect(replyingTo, comments.size) {
                if (replyingTo != null || comments.isNotEmpty()) {
                    runCatching { listState.animateScrollToItem(1) }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(24.dp),
                        verticalArrangement = Arrangement.spacedBy(24.dp)
                    ) {
                        item {
                            Column {
                                DetailAuthorHeader(
                                    diary = diary,
                                    settings = settings,
                                    onToggleFavorite = { vm.toggleFavorite(diary.id) }
                                )
                                Spacer(Modifier.height(20.dp))
                                // 手写日记图片展示：纯图片列表，点击放大预览
                                if (diary.images.isNotEmpty()) {
                                    DiaryImagesDisplaySection(
                                        images = diary.images,
                                        onClickImage = { index ->
                                            previewInitialIndex = index
                                            previewImagePaths = diary.images.map { it.imagePath }
                                        }
                                    )
                                    Spacer(Modifier.height(16.dp))
                                }
                                MarkdownBlock(content = diary.content, style = MaterialTheme.typography.bodyLarge)
                            }
                        }

                        if (comments.isNotEmpty()) {
                            item {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                                Text(
                                    text = "评论 (${comments.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.padding(top = 16.dp),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Column {
                                    comments.forEach { comment ->
                                        CommentItemDetailed(
                                            comment = comment,
                                            allComments = comments,
                                            settings = settings,
                                            diaryOwnerId = diary.assistantId,
                                            onDelete = { vm.deleteComment(comment.id) },
                                            onReply = { replyingTo = comment }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 底部评论输入区
                CommentInputAreaDetailed(
                    diary = diary,
                    replyingTo = replyingTo,
                    settings = settings,
                    isCommenting = isCommenting,
                    onCancelReply = { replyingTo = null },
                    onSend = { senderId, text ->
                        val capturedReplyingTo = replyingTo
                        if (capturedReplyingTo != null) {
                            // 回复评论：检查被回复智能体的模型能力（支持图片就发图片，否则纯文本）
                            val targetAssistantId = capturedReplyingTo.senderId
                            if (targetAssistantId != "USER") {
                                val context = vm.checkCommentImageContext(diary, targetAssistantId)
                                if (context is CommentImageContext.SendImages) {
                                    vm.replyToComment(diary, capturedReplyingTo, text, toaster, context.imagePaths)
                                } else {
                                    vm.replyToComment(diary, capturedReplyingTo, text, toaster)
                                }
                            } else {
                                vm.replyToComment(diary, capturedReplyingTo, text, toaster)
                            }
                            replyingTo = null
                        } else {
                            // 新评论：检查目标智能体的模型能力
                            if (diary.assistantId == "USER" && senderId != "USER") {
                                val context = vm.checkCommentImageContext(diary, senderId)
                                if (context is CommentImageContext.SendImages) {
                                    vm.addComment(diary, senderId, text, toaster, context.imagePaths)
                                } else {
                                    vm.addComment(diary, senderId, text, toaster)
                                }
                            } else {
                                vm.addComment(diary, senderId, text, toaster)
                            }
                        }
                    }
                )
            }
        }
    }

    // 图片放大预览
    previewImagePaths?.let { paths ->
        ImagePreviewDialog(
            images = paths,
            onDismissRequest = { previewImagePaths = null },
            initialIndex = previewInitialIndex
        )
    }
}

/**
 * 日记详情页的图片展示区域。
 *
 * 纯图片展示：每张图片纵向排列，点击可放大预览。不再显示 OCR 状态——
 * 图片的理解交给对话模型在评论时按需处理。
 */
@Composable
private fun DiaryImagesDisplaySection(
    images: List<DiaryImage>,
    onClickImage: (Int) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        images.forEachIndexed { index, image ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = AppShapes.CardMedium,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                )
            ) {
                // 文件缺失（历史遗留/清理/恢复后缺失）→ 统一"图片缺失"占位，不触发放大预览
                val imageFileExists = remember(image.imagePath) { File(image.imagePath).exists() }
                if (imageFileExists) {
                    AsyncImage(
                        model = File(image.imagePath),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .clip(AppShapes.CardMedium)
                            .clickable { onClickImage(index) },
                        contentScale = ContentScale.Fit
                    )
                } else {
                    MissingImagePlaceholder(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 160.dp, max = 260.dp)
                            .clip(AppShapes.CardMedium)
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailAuthorHeader(
    diary: AgentDiaryEntity,
    settings: me.rerere.rikkahub.data.datastore.Settings,
    onToggleFavorite: () -> Unit
) {
    val defaultUserStr = stringResource(R.string.diary_filter_user)
    val authorName = if (diary.assistantId == "USER") {
        if (settings.displaySetting.userNickname.isBlank()) defaultUserStr else settings.displaySetting.userNickname
    } else settings.assistants.find { it.id.toString() == diary.assistantId }?.name ?: "Unknown"

    Row(verticalAlignment = Alignment.CenterVertically) {
        UIAvatar(
            name = authorName,
            value = if (diary.assistantId == "USER") settings.displaySetting.userAvatar
                    else settings.assistants.find { it.id.toString() == diary.assistantId }?.avatar ?: me.rerere.rikkahub.core.data.model.Avatar.Dummy,
            modifier = Modifier.size(44.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(authorName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(diary.date, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // 收藏按钮：实心爱心 = 已收藏（primary），空心爱心 = 未收藏
        IconButton(
            onClick = {
                onToggleFavorite()
            },
            modifier = Modifier.size(40.dp)
        ) {
            if (diary.isFavorite) {
                Icon(
                    imageVector = HeartIcon,
                    contentDescription = stringResource(R.string.diary_view_favorite),
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.FavoriteBorder,
                    contentDescription = stringResource(R.string.diary_view_favorite),
                    modifier = Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CommentItemDetailed(
    comment: DiaryCommentEntity,
    allComments: List<DiaryCommentEntity>,
    settings: me.rerere.rikkahub.data.datastore.Settings,
    diaryOwnerId: String,
    onDelete: () -> Unit,
    onReply: () -> Unit
) {
    val defaultUserStr = stringResource(R.string.diary_filter_user)
    val copiedStr = stringResource(R.string.copied)
    val clipboardManager = LocalClipboardManager.current
    val toaster = LocalToaster.current
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }

    val name = if (comment.senderId == "USER") {
        if (settings.displaySetting.userNickname.isBlank()) defaultUserStr else settings.displaySetting.userNickname
    } else settings.assistants.find { it.id.toString() == comment.senderId }?.name ?: "Unknown"

    val avatar = if (comment.senderId == "USER") settings.displaySetting.userAvatar
                 else settings.assistants.find { it.id.toString() == comment.senderId }?.avatar ?: me.rerere.rikkahub.core.data.model.Avatar.Dummy

    // 解析回复目标
    val replyToName = comment.replyToId?.let { targetId ->
        val targetComment = allComments.firstOrNull { it.id == targetId }
        val targetSenderId = targetComment?.senderId ?: return@let null
        if (targetSenderId == "USER") {
            if (settings.displaySetting.userNickname.isBlank()) defaultUserStr else settings.displaySetting.userNickname
        } else {
            settings.assistants.find { it.id.toString() == targetSenderId }?.name ?: "Unknown"
        }
    }

    if (showDeleteConfirm) {
        ConfirmDialog(
            onDismissRequest = { showDeleteConfirm = false },
            onConfirm = {
                onDelete()
                showDeleteConfirm = false
            },
            title = stringResource(R.string.confirm_delete),
            text = stringResource(R.string.diary_comment_delete_confirm),
            confirmText = stringResource(R.string.confirm),
            dismissText = stringResource(R.string.cancel),
            dangerous = true,
        )
    }

    Box {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onLongPress = {
                            showMenu = true
                        },
                        onTap = {
                            onReply()
                        }
                    )
                },
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ),
            shape = MaterialTheme.shapes.medium
        ) {
            Row(modifier = Modifier.padding(12.dp)) {
                UIAvatar(name = name, value = avatar, modifier = Modifier.size(32.dp))
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            name,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (replyToName != null) {
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "回复 @$replyToName",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = comment.content,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = Int.MAX_VALUE,
                        overflow = TextOverflow.Visible
                    )
                }
            }
        }

        // 右侧透明 anchor，让长按菜单从卡片右下方弹出
        Box(
            modifier = Modifier
                .matchParentSize()
                .wrapContentSize(Alignment.TopEnd)
        ) {
            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = AppShapes.ButtonSquared
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.copy)) },
                    leadingIcon = { Icon(Icons.Rounded.ContentCopy, null, modifier = Modifier.size(18.dp)) },
                    onClick = {
                        clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(comment.content))
                        showMenu = false
                        toaster.show(copiedStr)
                    }
                )
                val canDelete = true // user 可以删除任何人的评论
                if (canDelete) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.Delete, null, modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            showMenu = false
                            showDeleteConfirm = true
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun CommentInputAreaDetailed(
    diary: AgentDiaryEntity,
    replyingTo: DiaryCommentEntity?,
    settings: me.rerere.rikkahub.data.datastore.Settings,
    isCommenting: Boolean,
    onCancelReply: () -> Unit,
    onSend: (String, String) -> Unit
) {
    var text by remember { mutableStateOf("") }
    var selectedSenderId by remember { mutableStateOf("USER") }
    var expanded by remember { mutableStateOf(false) }

    val isUserDiary = diary.assistantId == "USER"
    val defaultUserStr = stringResource(R.string.diary_filter_user)

    // 解析回复目标的显示名
    val replyToName = replyingTo?.let { target ->
        if (target.senderId == "USER") {
            if (settings.displaySetting.userNickname.isBlank()) defaultUserStr else settings.displaySetting.userNickname
        } else {
            settings.assistants.find { it.id.toString() == target.senderId }?.name ?: "Unknown"
        }
    }

    // 当日记主人是 USER 时，默认选中第一个智能体
    LaunchedEffect(isUserDiary) {
        if (isUserDiary && selectedSenderId == "USER") {
            selectedSenderId = settings.assistants.firstOrNull()?.id?.toString() ?: "USER"
        }
    }

    Surface(tonalElevation = 8.dp, shadowElevation = 8.dp) {
        Column(modifier = Modifier.padding(16.dp).navigationBarsPadding()) {
            // 评论请求中：显示加载状态（与对话页面 Waiting pill 统一样式：三个跳动的小圆点 + 提示文字）
            if (isCommenting) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 与 ActivityPill Waiting 状态一致的 pill 容器：surfaceContainerHigh + 20dp 圆角
                    androidx.compose.material3.Surface(
                        shape = AppShapes.ButtonRounded,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ) {
                        TypingIndicator(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            dotSize = 7.dp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = "正在为你生成评论，请耐心在此页面等待...",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // 回复模式提示条
            if (replyingTo != null && replyToName != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.diary_comment_reply_prefix) + " @$replyToName",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                    Spacer(Modifier.weight(1f))
                    IconButton(
                        onClick = onCancelReply,
                        enabled = !isCommenting,
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 日记主人是 USER 时：显示智能体选择 + 可选的附加说明
            if (isUserDiary && replyingTo == null) {
                if (settings.assistants.isEmpty()) {
                    Text(
                        text = stringResource(R.string.diary_no_assistants),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = stringResource(R.string.diary_select_agent_to_comment),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))

                    AssistChip(
                        onClick = { expanded = true },
                        enabled = !isCommenting,
                        label = {
                            Text(
                                settings.assistants.find { it.id.toString() == selectedSenderId }?.name
                                    ?: stringResource(R.string.diary_select_agent_to_comment),
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        leadingIcon = {
                            settings.assistants.find { it.id.toString() == selectedSenderId }?.let { assistant ->
                                UIAvatar(
                                    name = assistant.name,
                                    value = assistant.avatar,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        },
                        trailingIcon = { Icon(Icons.Rounded.ArrowDropDown, null, modifier = Modifier.size(16.dp)) }
                    )
                    DropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = AppShapes.ButtonSquared
                    ) {
                        settings.assistants.forEach { assistant ->
                            DropdownMenuItem(
                                text = { Text(assistant.name) },
                                leadingIcon = {
                                    UIAvatar(
                                        name = assistant.name,
                                        value = assistant.avatar,
                                        modifier = Modifier.size(24.dp)
                                    )
                                },
                                onClick = { selectedSenderId = assistant.id.toString(); expanded = false }
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        enabled = !isCommenting,
                        placeholder = { Text(stringResource(R.string.diary_comment_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.large,
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    if (selectedSenderId != "USER") {
                                        onSend(selectedSenderId, text)
                                        text = ""
                                    }
                                },
                                enabled = !isCommenting && selectedSenderId != "USER"
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Send, null)
                            }
                        }
                    )

                }
            } else {
                // 日记主人不是 USER 或回复模式：显示普通评论输入
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    enabled = !isCommenting,
                    placeholder = { Text(stringResource(R.string.diary_comment_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.large,
                    trailingIcon = {
                        IconButton(
                            onClick = {
                                if (text.isNotBlank()) {
                                    onSend("USER", text)
                                    text = ""
                                }
                            },
                            enabled = !isCommenting && text.isNotBlank()
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Send, null)
                        }
                    }
                )
            }
        }
    }
}
