package me.rerere.rikkahub.ui.pages.chat

import me.rerere.rikkahub.common.ui.components.InputDialog
import me.rerere.rikkahub.common.ui.components.ConfirmDialog
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.material3.adaptive.currentWindowDpSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.ContextCompat
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.NavHostController
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.runtime.getValue
import me.rerere.rikkahub.data.datastore.getEffectiveDisplaySetting
import me.rerere.rikkahub.ui.components.ui.ToastType
import me.rerere.rikkahub.service.voice.VoiceRecorderController
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.model.Conversation
import me.rerere.rikkahub.core.data.repository.ConversationRepository
import me.rerere.rikkahub.data.datastore.ChatInputStyle
import me.rerere.rikkahub.ui.components.ai.ChatInput
import me.rerere.rikkahub.ui.components.ai.MinimalChatInput
import me.rerere.rikkahub.common.ui.components.FullscreenLoadingOverlay
import me.rerere.rikkahub.data.datastore.isMuteTime
import me.rerere.rikkahub.ui.context.LocalAssistant
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalTTSState
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.ui.hooks.QuotedMessage
import me.rerere.rikkahub.ui.hooks.rememberChatInputState
import me.rerere.rikkahub.ui.theme.AssistantChatTheme
import me.rerere.rikkahub.ui.theme.AppShapes
import me.rerere.rikkahub.utils.base64UrlDecode
import me.rerere.rikkahub.utils.createChatAttachmentFiles
import me.rerere.rikkahub.utils.getFileMimeType
import me.rerere.rikkahub.utils.navigateToChatPage
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import me.rerere.rikkahub.ui.components.chat.CallRecordDeleteDialog
import me.rerere.rikkahub.ui.components.chat.groupIntoTurns
import me.rerere.rikkahub.ui.components.chat.timelineSortKey
import me.rerere.rikkahub.data.ai.tools.CameraCaptureHub
import me.rerere.rikkahub.ui.components.camera.CameraCaptureOverlay

private enum class PaginationBoundary {
    Older,
    Newer
}

/**
 * 历史搜索页回传命中消息 id 用的 SavedStateHandle key：
 * 搜索页写入发起搜索的聊天页（栈中上一个 Chat 目的地），聊天页消费后立即清空。
 */
const val CHAT_SEARCH_HIT_MESSAGE_ID_KEY = "chat_search_hit_message_id"

@Composable
fun ChatPage(
    id: Uuid,
    text: String?,
    files: List<Uri>,
    assistantId: String? = null,
    /** 本页 NavBackStackEntry 的 savedStateHandle：历史搜索页经它回传命中消息，本页内切换消息浏览窗口 */
    savedStateHandle: SavedStateHandle,
) {
    val vm: ChatVM = koinViewModel(
        parameters = {
            parametersOf(id.toString(), assistantId)
        }
    )
    val navController = LocalNavController.current
    val toaster = LocalToaster.current
    val context = LocalContext.current


    LaunchedEffect(Unit) {
        launch {
            vm.toastFlow.collect { message ->
                if (message.startsWith("NAVIGATE_NEW_CHAT:")) {
                    val newId = message.substringAfter("NAVIGATE_NEW_CHAT:")
                    navController.navigate(Screen.Chat(id = newId)) {
                        popUpTo(Screen.Chat(id = id.toString())) { inclusive = true }
                    }
                } else {
                    toaster.show(message)
                }
            }
        }
        launch {
            vm.errorFlow.collect { error ->
                toaster.show(error.message ?: "Error", type = ToastType.Error)
            }
        }
        launch {
            vm.conversationDeletedFlow.collect { deletedConv ->
                toaster.show(
                    message = context.getString(R.string.conversation_deleted),
                    action = me.rerere.rikkahub.ui.components.ui.ToastAction(
                        label = context.getString(R.string.undo),
                        onClick = {
                            vm.undoDeleteConversation(deletedConv.id)
                        }
                    )
                )
                if (deletedConv.id == id) {
                    if (navController.previousBackStackEntry != null) {
                        navController.popBackStack()
                    } else {
                        // 会话被删后兜底新建：沿用当前会话助手（会话级身份，不写全局指针）
                        navigateToChatPage(
                            navController,
                            Uuid.random(),
                            assistantId = vm.assistant.value.id
                        )
                    }
                }
            }
        }
    }

    val setting by vm.settings.collectAsStateWithLifecycle()
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val isConversationLoaded by vm.isConversationLoaded.collectAsStateWithLifecycle()
    val loadingJob by vm.conversationJob.collectAsStateWithLifecycle()
    val currentChatModel by vm.currentChatModel.collectAsStateWithLifecycle()
    val enableWebSearch by vm.enableWebSearch.collectAsStateWithLifecycle()
    val currentSearchMode by vm.currentSearchMode.collectAsStateWithLifecycle()

    val windowAdaptiveInfo = currentWindowDpSize()
    val isBigScreen =
        windowAdaptiveInfo.width > windowAdaptiveInfo.height && windowAdaptiveInfo.width >= 1100.dp

    val inputState = rememberChatInputState(
        message = emptyList(),
        textContent = remember(text) {
            text?.base64UrlDecode() ?: ""
        }
    )

    LaunchedEffect(files) {
        if (files.isNotEmpty()) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val parts = files.mapNotNull { file ->
                    val type = context.getFileMimeType(file)
                    // 图片统一压缩为 WebP 落盘，非图片按原样复制
                    val localFile = context.createChatAttachmentFiles(listOf(file)).firstOrNull()
                        ?: return@mapNotNull null
                    when {
                        type?.startsWith("image/") == true -> UIMessagePart.Image(url = localFile.toString())
                        type?.startsWith("video/") == true -> UIMessagePart.Video(url = localFile.toString())
                        type?.startsWith("audio/") == true -> UIMessagePart.Audio(url = localFile.toString())
                        else -> null
                    }
                }
                inputState.setContents(parts)
            }
        }
    }

    val chatListState = rememberLazyListState()

    // 历史搜索命中回传：搜索页把命中消息 id 写进本页的 SavedStateHandle 后 popBackStack，
    // 回到同一个 ChatPage / ChatVM / 输入状态，这里只切换消息浏览窗口
    //（不新开页面、不重建 VM、不改变发送目标）。消费后立刻清空，
    // 避免再次回到本页（如从子页面返回）时重复触发。
    val pendingSearchHitId by savedStateHandle
        .getStateFlow(CHAT_SEARCH_HIT_MESSAGE_ID_KEY, "")
        .collectAsStateWithLifecycle()
    LaunchedEffect(pendingSearchHitId) {
        val messageId = pendingSearchHitId
        if (messageId.isNotBlank()) {
            savedStateHandle[CHAT_SEARCH_HIT_MESSAGE_ID_KEY] = ""
            vm.jumpToSearchResult(messageId)
        }
    }

    // 消息浏览窗口（Latest / History）：事实源在 ChatVM + 分页管理器，
    // 引用卡片跳转与历史搜索共用同一套窗口切换。
    val browseWindow by vm.browseWindow.collectAsStateWithLifecycle()

    LaunchedEffect(isConversationLoaded) {
        if (isConversationLoaded && !vm.chatListInitialized) {
            vm.chatListInitialized = true
        }
    }

    // ===== 未读角标联动（AGENTS.md 未读规则） =====
    // 进入组合即登记「正在前台查看该会话」并清零该会话未读（进入转场期间的回复也算已读）；
    // 会话 id 在 VM 内回退/跳转变化时重新登记。ON_RESUME（从后台返回仍停留在本会话）同样
    // 清零；ON_PAUSE（导航去其他页面）与离开组合撤销「正在查看」登记，保证其他会话的
    // 回复在此期间正常计入未读。清零与登记均为幂等操作，快速切换页面不会误清/误记。
    LaunchedEffect(conversation.id) {
        vm.notifyConversationViewed(conversation.id)
        vm.markConversationAsRead(conversation.id)
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val unreadLifecycleObserver = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> {
                    vm.currentActiveConversationId?.let { activeId ->
                        vm.notifyConversationViewed(activeId)
                        vm.markConversationAsRead(activeId)
                    }
                }

                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> {
                    vm.currentActiveConversationId?.let { activeId ->
                        vm.notifyConversationViewStopped(activeId)
                    }
                }

                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(unreadLifecycleObserver)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(unreadLifecycleObserver)
            vm.currentActiveConversationId?.let { activeId ->
                vm.notifyConversationViewStopped(activeId)
            }
        }
    }

    // 监听滚动到底部事件（发送新消息后触发；历史窗口回到最新窗口时 animated=false 直接定位，
    // 避免从历史位置到最新位置的长距离滚动动画）。
    LaunchedEffect(Unit) {
        vm.scrollToBottomEvent.collect { animated ->
            // 倒序列表：index=0 即为最新消息（底部）
            if (animated) {
                chatListState.animateScrollToItem(0)
            } else {
                chatListState.scrollToItem(0)
            }
        }
    }

    ChatPageContent(
        inputState = inputState,
        loadingJob = loadingJob,
        setting = setting,
        bigScreen = isBigScreen,
        conversation = conversation,
        isConversationLoaded = isConversationLoaded,
        navController = navController,
        vm = vm,
        chatListState = chatListState,
        enableWebSearch = enableWebSearch,
        currentSearchMode = currentSearchMode,
        currentChatModel = currentChatModel,
        browseWindow = browseWindow,
        onJumpToMessage = vm::jumpToMessage,
    )
}

@Composable
private fun ChatPageContent(
    inputState: ChatInputState,
    loadingJob: Job?,
    setting: Settings,
    bigScreen: Boolean,
    conversation: Conversation,
    isConversationLoaded: Boolean,
    navController: NavHostController,
    vm: ChatVM,
    chatListState: LazyListState,
    enableWebSearch: Boolean,
    currentSearchMode: me.rerere.rikkahub.core.data.model.AssistantSearchMode,
    currentChatModel: Model?,
    /** 消息浏览窗口：Latest = 最新消息窗口；History = 以某条消息定位出的历史窗口（仅展示位置） */
    browseWindow: ChatBrowseWindow = ChatBrowseWindow.Latest,
    /** 点击引用卡片跳转被引用的原消息：VM 重建分页窗口 + UI 更新定位目标 */
    onJumpToMessage: (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val context = LocalContext.current

    // 历史浏览窗口派生状态
    val historyWindow = browseWindow as? ChatBrowseWindow.History
    val isBrowsingHistory = historyWindow != null
    // 搜索命中的历史窗口：TopBar 标题显示「搜索结果」，返回键先回到最新消息窗口
    val isSearchResultWindow = historyWindow?.fromSearch == true

    // 通话期间禁止向当前通话 AI 发送普通消息
    val activeCallConversationId by vm.activeCallConversationId.collectAsStateWithLifecycle()
    val isCurrentAssistantInCall = activeCallConversationId != null && activeCallConversationId == conversation.id
    val inCallAssistantName = vm.getActiveCallAssistantName() ?: "AI"

    // 通话前动态申请录音权限（Manifest 声明不足以触发 SystemASR 的 SpeechRecognizer）
    var pendingCallConvId by remember { mutableStateOf<Uuid?>(null) }
    val recordAudioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val convId = pendingCallConvId
        pendingCallConvId = null
        if (granted && convId != null) {
            // 权限弹窗期间可能已有通话进入，再次校验单通话限制
            if (!vm.canStartCall()) {
                val name = vm.getActiveCallAssistantName() ?: "AI"
                toaster.show("你正在与「$name」通话，请结束当前通话后再发起新的通话。", ToastType.Error)
            } else {
                vm.startCall(convId)
            }
        } else if (convId != null) {
            toaster.show("需要录音权限才能进行语音通话", ToastType.Error)
        }
    }

    fun startCallWithPermission(convId: Uuid) {
        // 全局单通话限制：通话中/来电等待/结束中均禁止发起新通话
        if (!vm.canStartCall()) {
            val name = vm.getActiveCallAssistantName() ?: "AI"
            toaster.show("你正在与「$name」通话，请结束当前通话后再发起新的通话。", ToastType.Error)
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            vm.startCall(convId)
        } else {
            pendingCallConvId = convId
            recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // 收集通话错误事件, toast 提示用户（权限缺失/ASR 不可用等）
    LaunchedEffect(Unit) {
        vm.callError.collect { msg ->
            toaster.show(msg, ToastType.Error)
        }
    }

    // --- 语音消息：录音控制器 + 麦克风权限 ---
    val voiceRecorderController = remember { VoiceRecorderController(context) }
    DisposableEffect(voiceRecorderController) {
        onDispose { voiceRecorderController.release() }
    }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        if (!granted) {
            toaster.show(context.getString(R.string.chat_voice_permission_required), ToastType.Error)
        }
    }
    val voiceTranscribing by vm.voiceTranscribing.collectAsStateWithLifecycle()
    // 语音/键盘输入模式：由 ChatPage 统一管理，转文字完成后需切回文字模式
    var voiceMode by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        vm.voiceEvents.collect { msg -> toaster.show(msg, ToastType.Error) }
    }

    // --- AI 摄像头拍照工具：collect 请求 + 权限 + overlay ---
    var pendingCapture by remember { mutableStateOf<CameraCaptureHub.CaptureRequest?>(null) }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val req = pendingCapture
        if (granted && req != null) {
            // 权限已授予，overlay 自然会渲染（pendingCapture 未变）
        } else if (req != null) {
            CameraCaptureHub.deliverResult(
                CameraCaptureHub.CaptureResult(
                    requestId = req.requestId,
                    success = false,
                    error = "缺少摄像头权限，无法拍照"
                )
            )
            pendingCapture = null
            toaster.show("需要摄像头权限才能拍照", ToastType.Error)
        }
    }
    LaunchedEffect(Unit) {
        CameraCaptureHub.requests.collect { req ->
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                pendingCapture = req
            } else {
                pendingCapture = req // 先设值，让 launcher 回调能找到 req
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
    }

    // 监听录音状态：按下录音（进入 Recording）时启动并行流式 SystemASR 实时识别
    LaunchedEffect(voiceRecorderController) {
        var lastState: me.rerere.rikkahub.service.voice.VoiceRecorderState? = null
        voiceRecorderController.state.collect { newState ->
            if (newState == me.rerere.rikkahub.service.voice.VoiceRecorderState.Recording &&
                lastState != me.rerere.rikkahub.service.voice.VoiceRecorderState.Recording) {
                // Idle → Recording：用户刚按下录音键
                vm.startRecordingASRSession()
            }
            lastState = newState
        }
    }

    /**
     * 把转写文本填入输入框并切回文字模式，供用户编辑后手动发送。
     * 同时删除临时录音文件（不再作为语音消息保存）。
     */
    fun fillTranscribedToInput(text: String, tempFile: java.io.File?) {
        inputState.setMessageTextAndFocus(text, scope)
        voiceMode = false
        // 转文字模式不保留录音文件，避免堆积临时文件
        tempFile?.let { file ->
            scope.launch {
                try { file.delete() } catch (_: Exception) {}
            }
        }
    }

    fun handleVoiceMessageReady(result: me.rerere.rikkahub.service.voice.VoiceRecorderResult?, showTranscription: Boolean) {
        // 无论录音是否有效（发送/取消/过短）都必须收尾 ASR 会话，
        // 释放 SpeechRecognizer 并拿到（若有）并行流式识别结果
        val streamedText = vm.finishRecordingASRSession()

        // null 可能是"太短"或"上滑取消"：通过 controller 状态区分
        if (result == null) {
            val isCancelled = voiceRecorderController.state.value ==
                me.rerere.rikkahub.service.voice.VoiceRecorderState.Cancelled
            if (!isCancelled) {
                toaster.show(context.getString(R.string.chat_voice_too_short), ToastType.Info)
            }
            return
        }

        if (showTranscription) {
            // 右上滑"转文字"：不发送语音消息，把录音转成文本填入输入框供用户编辑
            // 优先使用录音期间并行流式 ASR 已拿到的文本（省去一次网络请求）
            val preText = streamedText?.takeIf { it.isNotBlank() }
            if (preText != null) {
                fillTranscribedToInput(preText, result.file)
            } else {
                vm.transcribeVoiceToInput(result.uri) { text ->
                    if (text.isNullOrBlank()) {
                        // 转文字失败或为空，提示用户重试
                        toaster.show(context.getString(R.string.chat_voice_transcribe_failed), ToastType.Error)
                    } else {
                        fillTranscribedToInput(text, result.file)
                    }
                }
            }
            return
        }

        // 不再要求 currentChatModel 非空：语音消息入列不需要 chat model，
        // ASR 转写用的是 ASR provider，AI 回复在 onASRNodeCompleted 里按需触发。
        // 达到 59s 自动停录时也能正常发送（类似微信效果）。
        // 引用随语音条一起发送：仅在语音条成功入列后才清除引用，
        // 被拒绝（通话中 / 历史窗口恢复失败 / 发送失败）时引用原样保留。
        vm.sendVoiceMessage(
            audioUri = result.uri,
            durationMs = result.durationMs,
            preTranscribedText = streamedText,
            quotedMessages = inputState.quotedMessages,
            onSent = { inputState.clearQuotedMessages() }
        )
    }

    // 达到录音最长时长（59s）时，自动停录并发送
    LaunchedEffect(voiceRecorderController) {
        voiceRecorderController.autoStopEvents.collect {
            val result = voiceRecorderController.stop()
            handleVoiceMessageReady(result, showTranscription = false)
        }
    }

    val pagingState by vm.chatPaginationState.collectAsStateWithLifecycle()
    val successState = pagingState as? ConversationRepository.ChatPaginationState.Success
    val isHistoryLoading = successState?.loadingDirection == ConversationRepository.PageLoadDirection.OLDER
    val isNewerLoading = successState?.loadingDirection == ConversationRepository.PageLoadDirection.NEWER
    val isAiTyping by vm.isAiTyping.collectAsStateWithLifecycle()
    val pageNodes = successState?.nodes.orEmpty()
    val hasOlder = successState?.hasOlder == true
    // 通话记录：与消息回合按时间倒序合并进时间线，渲染独立通话卡片
    val callRecords by vm.callRecords.collectAsStateWithLifecycle()
    // 分页未就绪（null / Idle / Loading）时先不合并通话记录：
    // 记录来自 Room Flow，会比消息分页先返回，直接渲染会造成"先出通话卡片、消息随后才填进来"的闪烁。
    // 分页失败（Error）时仍展示记录，避免页面永久空白（错误页由 ChatList 自己处理）。
    val isTimelineReady = successState != null ||
        pagingState is ConversationRepository.ChatPaginationState.Error
    val visibleCallRecords = if (isTimelineReady) callRecords else emptyList()
    val assembledItems by remember(pageNodes, hasOlder, isAiTyping, visibleCallRecords) {
        derivedStateOf {
            if (pageNodes.isEmpty() && visibleCallRecords.isEmpty()) return@derivedStateOf emptyList<ChatUIItem>()

            val zone = TimeZone.currentSystemDefault()
            val reversedTurns = pageNodes.groupIntoTurns().reversed()

            // 回合与通话记录统一按时间倒序合并（index 越小越新）
            val merged = mutableListOf<Pair<Long, ChatUIItem>>()
            // 已插入到某个回合内部的通话记录，避免后续重复添加
            val placedRecordIds = mutableSetOf<String>()

            reversedTurns.forEachIndexed { index, turn ->
                // group.nodes 为 新→旧，反转为 旧→新（与下方渲染约定一致）
                val orderedNodes = turn.nodes.reversed()
                // 排序键用节点创建时间（timelineCreatedAt），不用 currentMessage.createdAt：
                // 编辑旧消息会追加新 version（createdAt = 编辑时刻），按消息时间排序会让
                // 修改过的旧节点跑回时间线最新位置。timelineSortKey 与分页查询的
                // chat_message_nodes.created_at 排序字段同源。
                val turnStartMs = orderedNodes.minOf { it.timelineSortKey(zone) }
                val turnEndMs = orderedNodes.maxOf { it.timelineSortKey(zone) }
                val turnConvId = orderedNodes.first().conversationId.toString()

                // 与用户诉求对应：通话气泡需按创建时间排入回合「内部」，
                // 而不是固定在回合最下方。命中该回合时间范围且同会话的记录会切分回合。
                val innerRecords = visibleCallRecords
                    .filter { record ->
                        record.conversationId == turnConvId &&
                            record.createTime in turnStartMs..turnEndMs
                    }
                    .sortedBy { it.createTime }

                if (innerRecords.isEmpty()) {
                    merged.add(
                        turnStartMs to ChatUIItem.Turn(
                            turn.copy(nodes = orderedNodes),
                            isGenerating = index == 0 && isAiTyping
                        )
                    )
                    return@forEachIndexed
                }

                // 通话记录把回合切分为若干消息段，记录按其 createTime 插在段与段之间
                var remaining = orderedNodes
                var segmentStartMs = turnStartMs
                innerRecords.forEach { record ->
                    val (olderNodes, newerNodes) = remaining.partition {
                        it.timelineSortKey(zone) <= record.createTime
                    }
                    if (olderNodes.isNotEmpty()) {
                        merged.add(
                            segmentStartMs to ChatUIItem.Turn(
                                turn.copy(nodes = olderNodes),
                                isGenerating = false
                            )
                        )
                    }
                    merged.add(record.createTime to ChatUIItem.CallRecord(record))
                    placedRecordIds.add(record.id)
                    remaining = newerNodes
                    segmentStartMs = newerNodes.firstOrNull()?.currentMessage?.createdAt
                        ?.toInstant(zone)?.toEpochMilliseconds() ?: record.createTime
                }
                if (remaining.isNotEmpty()) {
                    merged.add(
                        segmentStartMs to ChatUIItem.Turn(
                            turn.copy(nodes = remaining),
                            isGenerating = index == 0 && isAiTyping
                        )
                    )
                }
            }

            // 未落在任何回合内部的通话记录（例如未接来电、跨会话记录）单独参与排序
            visibleCallRecords.forEach { record ->
                if (record.id !in placedRecordIds) {
                    merged.add(record.createTime to ChatUIItem.CallRecord(record))
                }
            }
            merged.sortByDescending { it.first }

            val items = mutableListOf<ChatUIItem>()
            var lastConvId: Uuid? = null
            merged.forEach { (_, item) ->
                if (item is ChatUIItem.Turn) {
                    // nodes 已反转为新→旧，最后一个即该回合最早（时间顺序）的节点
                    val oldestNode = item.group.nodes.lastOrNull() ?: return@forEach
                    if (lastConvId != null && oldestNode.conversationId != lastConvId) {
                        items.add(ChatUIItem.Separator(
                            text = context.getString(R.string.chat_topic_started),
                            uid = "topic_${oldestNode.conversationId}"
                        ))
                    }
                    lastConvId = oldestNode.conversationId
                }
                items.add(item)
            }

            // 顶部加载提示
            if (hasOlder) {
                items.add(ChatUIItem.Separator(
                    text = context.getString(R.string.chat_load_more),
                    uid = "load_more"
                ))
            } else {
                items.add(ChatUIItem.Separator(
                    text = context.getString(R.string.chat_topic_started_all),
                    uid = "history_start"
                ))
            }
            items
        }
    }

    val requestPaginationForUserScroll: () -> Boolean = {
        var paginationStarted = false
        val state = pagingState as? ConversationRepository.ChatPaginationState.Success
        val visibleItems = chatListState.layoutInfo.visibleItemsInfo
        if (state != null && visibleItems.isNotEmpty()) {
            val totalItems = chatListState.layoutInfo.totalItemsCount
            val firstVisibleIndex = visibleItems.minOf { it.index }
            val lastVisibleIndex = visibleItems.maxOf { it.index }
            val boundary = when {
                totalItems > 5 && lastVisibleIndex >= totalItems - 5 && state.hasOlder -> PaginationBoundary.Older
                firstVisibleIndex <= 1 && state.hasNewer -> PaginationBoundary.Newer
                else -> null
            }

            if (boundary != null && state.loadingDirection == null) {
                when (boundary) {
                    PaginationBoundary.Older -> vm.triggerLoadOlder()
                    PaginationBoundary.Newer -> vm.triggerLoadNewer()
                }
                paginationStarted = true
            }
        }
        paginationStarted
    }

    // Track messages that are visually animating (bubbles popping up in WeChat mode)
    val animatingMessages = remember(conversation.id) { mutableStateMapOf<Uuid, Boolean>() }
    val isAnyMessageAnimating = animatingMessages.values.any { it }

    // Combined typing status
    val effectiveTypingIndicator = isAiTyping || isAnyMessageAnimating

    // 通话激活状态：仅用于「返回键优先缩小通话」；通话 UI 已上移到 RouteActivity 全局遮罩
    val isCallActive by vm.isCallActive.collectAsStateWithLifecycle()
    val isCallMinimized by vm.isCallMinimized.collectAsStateWithLifecycle()

    // --- 统一返回出口逻辑 ---
    val handleBack: () -> Unit = {
        when {
            // 仅在全屏通话页拦截返回手势：缩小为迷你窗口，不挂断通话。
            // 已缩小（迷你窗）时不再受通话影响，放行正常返回逻辑。
            isCallActive && !isCallMinimized -> {
                vm.minimizeCall()
            }

            else -> {
                // 搜索命中的历史窗口：返回键先回到最新消息窗口（停留在本页，ChatVM / 会话 / 输入状态
                // 都不丢），再次返回才按「一键回主页」离开。引用卡片跳转等普通浏览保持原有返回行为。
                if (isSearchResultWindow) {
                    vm.returnToLatestWindow()
                } else {
                    // 强制返回主页并清空所有中间栈（如检索页），实现“一键回主页”
                    navController.navigate(Screen.Home) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            }
        }
    }

    // 系统返回手势（左滑）统一拦截
    BackHandler(enabled = true, onBack = handleBack)

    var showRegenerateConfirmDialog by rememberSaveable { mutableStateOf(false) }
    var showRegenerateRequirementDialog by rememberSaveable { mutableStateOf(false) }
    var pendingRegenerateMessage by remember { mutableStateOf<me.rerere.ai.ui.UIMessage?>(null) }
    var pendingRegenerateRequirement by remember { mutableStateOf<String?>(null) }
    var pendingDeleteCallRecord by remember { mutableStateOf<me.rerere.rikkahub.core.data.db.entity.CallRecordEntity?>(null) }

    // 当前会话归属助手（会话级身份唯一来源，2026-11 取消全局当前助手）
    val currentAssistant by vm.assistant.collectAsStateWithLifecycle()
    val topMessagePadding = 72.dp

    val isSyncingContext by vm.isSyncingContext.collectAsStateWithLifecycle()
    val isConsolidating by vm.isConsolidating.collectAsStateWithLifecycle()
    val consolidatingProgress by vm.consolidatingProgress.collectAsStateWithLifecycle()

    // Agent 实时活动状态（Harness 事件 + Provider 进度；含工具最短展示保留）
    val displayActivity by vm.displayActivity.collectAsStateWithLifecycle()
    val activityEvents by vm.activityEvents.collectAsStateWithLifecycle()

    val tts = LocalTTSState.current

    var lastProviderIndex by rememberSaveable { mutableStateOf(0) }

    LaunchedEffect(currentSearchMode) {
        if (currentSearchMode is me.rerere.rikkahub.core.data.model.AssistantSearchMode.Provider) {
            lastProviderIndex = currentSearchMode.index
        }
    }

    // 终止按钮完全以 isAiTyping 为准：
    //   - finally 块中立即清除 → AI 停后按钮立即消失，不依赖 invokeOnCompletion 的异步
    //   - 微信模式 5 秒 debounce 期间 isAiTyping=false → 前 5 秒不显示终止按钮
    // 使用 SideEffect 而非 LaunchedEffect：确保每次 recomposition 都同步 loading，
    // 不依赖 key 变化触发；避免 inputState 重建后 loading 未同步导致终止按钮消失
    SideEffect {
        if (inputState.loading != isAiTyping) {
            inputState.loading = isAiTyping
        }
    }

    // 会话归属助手提供给消息组件（助手级 UI 覆盖解析），2026-11 取消全局当前助手
    CompositionLocalProvider(LocalAssistant provides currentAssistant) {
    AssistantChatTheme(assistant = currentAssistant) {
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxSize()
        ) {
            AssistantBackground(assistant = currentAssistant)
            Scaffold(
                topBar = {
                    Column {
                        TopBar(
                            settings = setting,
                            assistant = currentAssistant,
                            conversationId = conversation.id,
                            hasUserMessages = remember(conversation.messageNodes) {
                                conversation.messageNodes.any { it.role == MessageRole.USER }
                            },
                            bigScreen = bigScreen,
                            onBack = handleBack,
                            onNewChat = {
                                vm.startNewTopic()
                            },
                            onUpdateSettings = { newSettings ->
                                vm.updateSettings(newSettings)
                            },
                            onEnterTemporaryChat = {
                                // 临时会话独立页面：固定当前助手，创建独立临时 Session
                                navController.navigate(
                                    Screen.TemporaryChat(assistantId = currentAssistant.id.toString())
                                )
                            },
                            isLoading = effectiveTypingIndicator,
                            isSearchResultWindow = isSearchResultWindow,
                        )
                        if (isConversationLoaded && currentChatModel != null) {
                            val reviewLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
                            fun canInsert() = !inputState.isEditing() && inputState.textContent.text.isEmpty() &&
                                inputState.messageContent.isEmpty() && inputState.quotedMessages.isEmpty() &&
                                !isCurrentAssistantInCall && loadingJob == null && !isBrowsingHistory
                            me.rerere.rikkahub.ui.pages.extension.DevelopmentReviewDialog(
                                conversation.id,
                                onFeedback = if (canInsert()) { text ->
                                    if (!canInsert()) false else {
                                        inputState.setMessageTextAndFocus(text, scope)
                                        true
                                    }
                                } else null,
                                userAnchor = conversation.messageNodes.lastOrNull { it.role == MessageRole.USER }?.id,
                                canContinue = canInsert(),
                                onContinue = { notice, text, claim ->
                                    vm.sendDevelopmentNotice(notice, text) {
                                        reviewLifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                                            canInsert() && claim()
                                    }
                                },
                                permitted = vm::canReviewDevelopment,
                            )
                            me.rerere.rikkahub.ui.pages.extension.WorkspaceAgentRequestDialogs(
                                permitted = vm::canReviewDevelopment,
                            )
                        }
                    }
                },
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0.dp)
            ) { padding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                ) {
                    ChatList(
                        innerPadding = PaddingValues(
                            top = topMessagePadding,
                            // 输入框始终显示（检索跳转解耦后不再有只读形态），统一预留输入框高度
                            bottom = 84.dp
                        ),
                        conversation = conversation,
                        items = assembledItems,
                        paginationState = pagingState,
                        isHistoryLoading = isHistoryLoading,
                        state = chatListState,
                        loading = loadingJob != null,
                        settings = setting,
                        isSyncing = isSyncingContext || isConsolidating,
                        liveActivity = displayActivity,
                        activityEvents = activityEvents,
                        recentlyRestoredNodeIds = vm.recentlyRestoredNodeIds.collectAsStateWithLifecycle().value,
                        jumpRequest = historyWindow?.jump,
                        isBrowsingHistory = isBrowsingHistory,
                        onJumpToMessage = onJumpToMessage,
                        onRegenerate = { message ->
                            pendingRegenerateMessage = message
                            showRegenerateRequirementDialog = true
                        },
                        onEdit = {
                            inputState.editingMessage = it.id
                            inputState.setContents(it.parts)
                            // 编辑与引用互斥：进入编辑模式时清除所有引用状态
                            inputState.clearQuotedMessages()
                        },
                        onQuote = { message ->
                            // 发送给 AI 的引用内容：语音消息使用转写文本
                            val rawContent = message.toContentText()
                            val quoteContent = if (rawContent.isBlank()) {
                                when {
                                    message.parts.any { it is UIMessagePart.Image } -> "[图片]"
                                    message.parts.any { it is UIMessagePart.Video } -> "[视频]"
                                    message.parts.any { it is UIMessagePart.Audio } -> "[语音]"
                                    message.parts.any { it is UIMessagePart.Document } -> "[文件]"
                                    else -> "[消息]"
                                }
                            } else {
                                // 截断过长的引用内容，避免上下文过于冗长
                                if (rawContent.length > 200) {
                                    rawContent.take(200) + "…"
                                } else {
                                    rawContent
                                }
                            }
                            // 预览卡片显示内容：语音消息显示 [语音]X'' 而非转写文本
                            val rawPreview = message.toPreviewText()
                            val displayContent = if (rawPreview.isBlank()) {
                                quoteContent
                            } else {
                                if (rawPreview.length > 200) rawPreview.take(200) + "…" else rawPreview
                            }
                            // 发送者名称：用户消息用昵称，AI 消息用 assistant 名字
                            val senderName = if (message.role == MessageRole.USER) {
                                setting.displaySetting.userNickname.ifBlank { "User" }
                            } else {
                                currentAssistant.name.ifBlank { "Assistant" }
                            }
                            // 追加引用（同一轮可引用多条），重复引用会被忽略。
                            // 记录原始消息 ID + 发送时间（发送时物化进引用前缀文本）
                            inputState.addQuotedMessage(
                                QuotedMessage(
                                    senderName = senderName,
                                    content = quoteContent,
                                    isUser = message.role == MessageRole.USER,
                                    displayContent = displayContent,
                                    messageId = message.id.toString(),
                                    timestampText = with(message.createdAt) {
                                        "$year/$monthNumber/$dayOfMonth $hour:${minute.toString().padStart(2, '0')}"
                                    }
                                )
                            )
                            // 清除编辑模式（引用与编辑互斥）
                            inputState.editingMessage = null
                            // 请求焦点以唤起键盘
                            inputState.setMessageTextAndFocus(inputState.textContent.text.toString(), scope)
                        },
                        onDelete = { message ->
                            val backup = conversation
                            val deletedNodeIds = conversation.messageNodes.map { it.id }.toSet()
                            vm.deleteMessage(message)
                            val newNodeIds = vm.conversation.value.messageNodes.map { it.id }.toSet()
                            val removedIds = deletedNodeIds - newNodeIds
                            toaster.show(
                                message = context.getString(R.string.message_deleted),
                                action = me.rerere.rikkahub.ui.components.ui.ToastAction(
                                    label = context.getString(R.string.undo),
                                    onClick = {
                                        vm.restoreConversation(backup)
                                        vm.markNodesAsRestored(removedIds)
                                    }
                                )
                            )
                        },
                        onUpdateMessage = { newNode ->
                            vm.updateMessageNodeInAnyConversation(newNode)
                        },
                        onGetFullMemoryContent = { id, type -> vm.getFullMemoryContent(id, type) },
                        onAddFavorite = { messages ->
                            vm.addFavorite(messages, currentAssistant, setting.displaySetting.userNickname)
                        },
                        onDeleteMessages = { messages ->
                            val backup = conversation
                            vm.deleteMessages(messages)

                            toaster.show(
                                message = context.getString(R.string.message_deleted),
                                action = me.rerere.rikkahub.ui.components.ui.ToastAction(
                                    label = context.getString(R.string.undo),
                                    onClick = {
                                        vm.restoreConversation(backup)
                                    }
                                )
                            )
                        },
                        onTypingStateChange = { nodeId, isTyping ->
                            if (isTyping) animatingMessages[nodeId] = true
                            else animatingMessages.remove(nodeId)
                        },
                        onUserScroll = requestPaginationForUserScroll,
                        onRetryPagination = vm::retryPagination,
                        voiceMessagePlayer = vm.voiceMessagePlayer,
                        shownTranscriptions = vm.shownTranscriptions,
                        onManualTranscribe = { nodeId, audioUrl -> vm.manualTranscribeAudio(nodeId, audioUrl) },
                        onCallRecordClick = { record ->
                            navController.navigate(Screen.CallDetail(callId = record.id))
                        },
                        onRedialCall = { startCallWithPermission(conversation.id) },
                        onLongPressCallRecord = { record ->
                            pendingDeleteCallRecord = record
                        },
                    )

                    val hasUserSentMessages = remember(conversation.messageNodes) {
                        conversation.messageNodes.any { it.role == MessageRole.USER }
                    }
                    val hasAnyPresetMessages = currentAssistant.presetMessages.isNotEmpty()
                    val effectiveDisplaySetting = setting.getEffectiveDisplaySetting(currentAssistant)

                    val isKeyboardOpen = WindowInsets.isImeVisible
                    val hasTextInput =
                        inputState.textContent.text.isNotEmpty() || inputState.messageContent.isNotEmpty()

                    // 浏览历史窗口时不展示「新对话」空态：空态属于当前聊天会话，
                    // 与正在浏览的历史消息窗口无关，否则会盖在历史消息上
                    val shouldShowNewChatContent =
                        isConversationLoaded && !hasUserSentMessages && !hasAnyPresetMessages && !hasTextInput && !isKeyboardOpen && !isBrowsingHistory
                    val errorSelectModelText = stringResource(R.string.error_select_model_first)

                    if (showRegenerateConfirmDialog && pendingRegenerateMessage != null) {
                        ConfirmDialog(
                            onDismissRequest = {
                                showRegenerateConfirmDialog = false
                                pendingRegenerateMessage = null
                                pendingRegenerateRequirement = null
                            },
                            onConfirm = {
                                pendingRegenerateMessage?.let { message ->
                                    vm.regenerateAtMessage(
                                        message,
                                        forceWipe = true,
                                        requirement = pendingRegenerateRequirement
                                    )
                                }
                                showRegenerateConfirmDialog = false
                                pendingRegenerateMessage = null
                                pendingRegenerateRequirement = null
                            },
                            title = stringResource(R.string.regenerate_title),
                            text = stringResource(R.string.regenerate_description),
                            confirmText = stringResource(R.string.regenerate_confirm),
                            dismissText = stringResource(R.string.cancel),
                            dangerous = false,
                        )
                    }

                    if (showRegenerateRequirementDialog && pendingRegenerateMessage != null) {
                        var requirement by remember { mutableStateOf("") }
                        InputDialog(
                            onDismissRequest = {
                                showRegenerateRequirementDialog = false
                                pendingRegenerateMessage = null
                            },
                            onConfirm = {
                                pendingRegenerateMessage?.let { message ->
                                    val req = requirement.ifBlank { null }
                                    if (vm.canPreserveVersionHistory(message)) {
                                        vm.regenerateAtMessage(message, forceWipe = false, requirement = req)
                                        showRegenerateRequirementDialog = false
                                        pendingRegenerateMessage = null
                                    } else {
                                        pendingRegenerateRequirement = req
                                        showRegenerateRequirementDialog = false
                                        showRegenerateConfirmDialog = true
                                    }
                                }
                            },
                            title = stringResource(R.string.chat_page_regenerate_requirement_title),
                            value = requirement,
                            onValueChange = { requirement = it },
                            confirmText = stringResource(R.string.regenerate_confirm),
                            dismissText = stringResource(R.string.cancel),
                            placeholder = stringResource(R.string.chat_page_regenerate_requirement_placeholder),
                            label = stringResource(R.string.chat_page_regenerate_requirement_label),
                        )
                    }

                    if (pendingDeleteCallRecord != null) {
                        val record = pendingDeleteCallRecord!!
                        CallRecordDeleteDialog(
                            onDismissRequest = { pendingDeleteCallRecord = null },
                            onConfirm = {
                                vm.deleteCallRecord(record)
                                pendingDeleteCallRecord = null
                            }
                        )
                    }

                    AnimatedVisibility(
                        visible = hasUserSentMessages || hasAnyPresetMessages || !shouldShowNewChatContent,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.BottomCenter)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(140.dp)
                                .background(
                                    brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                                        colors = listOf(
                                            Color.Transparent,
                                            MaterialTheme.colorScheme.background.copy(alpha = 0.85f)
                                        )
                                    )
                                )
                        )
                    }

                    // 通话期间：在输入区上方显示提示条，告知用户结束通话后才能发消息
                    if (isCurrentAssistantInCall) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            shape = AppShapes.CardMedium,
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                        ) {
                            Text(
                                text = "正在与「$inCallAssistantName」通话，请结束当前通话后再发送文字消息。",
                                modifier = Modifier.padding(12.dp),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                    }

                    // 发送输入框内容（最新窗口与历史窗口共用；历史窗口发送时 VM 会先安全返回最新窗口，
                    // 发送目标始终是当前聊天会话）。
                    // 编辑模式沿用原路径：提交编辑后立即清空。
                    // 新消息走可等待的 vm.sendMessage：仅在 VM 确认已发送（Accepted）后才清空输入；
                    // 被拒绝（通话中 / 窗口恢复失败 / 发送失败 / 重复点击）时文字、附件、引用、
                    // 编辑态都原样保留，提示由 VM 统一发出。
                    fun submitInput(answer: Boolean) {
                        val editingMessageId = inputState.editingMessage
                        if (editingMessageId != null) {
                            vm.handleMessageEdit(
                                parts = inputState.getContents(),
                                messageId = editingMessageId
                            )
                            inputState.clearInput()
                            return
                        }
                        if (currentChatModel == null) {
                            toaster.show(errorSelectModelText, type = ToastType.Error)
                            return
                        }
                        val sentContents = inputState.getSendContents()
                        scope.launch {
                            val result = vm.sendMessage(sentContents, answer = answer)
                            val inputUntouched = inputState.getSendContents() == sentContents
                            if (result is MessageSendResult.Accepted && inputUntouched) {
                                // 在途期间（历史窗口需要等待恢复）用户若继续输入或增删附件 / 引用，
                                // 输入内容已变化则不清空，避免吞掉新输入
                                inputState.clearInput()
                            }
                        }
                    }

                    // 历史浏览窗口同样渲染输入框：发送 / 引用 / 附件能力与正常聊天完全一致，
                    // 浏览窗口只决定消息列表展示哪一段。
                    when (effectiveDisplaySetting.chatInputStyle) {
                            ChatInputStyle.MINIMAL -> {
                                MinimalChatInput(
                                    modifier = Modifier.align(Alignment.BottomCenter),
                                    state = inputState,
                                    settings = setting,
                                    conversation = conversation,
                                    assistant = currentAssistant,
                                    mcpManager = vm.mcpManager,
                                    isAiTyping = isAiTyping,
                                    chatSuggestions = conversation.chatSuggestions,
                                    onClickSuggestion = { suggestion ->
                                        if (currentChatModel != null) {
                                            vm.handleMessageSend(
                                                listOf(UIMessagePart.Text(suggestion))
                                            )
                                        } else {
                                            toaster.show(errorSelectModelText, type = ToastType.Error)
                                        }
                                    },
                                    onCancelClick = { vm.stopGeneration() },
                                    enableSearch = enableWebSearch,
                                    onToggleSearch = {
                                        if (enableWebSearch) vm.updateAssistantSearchMode(me.rerere.rikkahub.core.data.model.AssistantSearchMode.Off)
                                        else if (setting.searchServices.isNotEmpty()) {
                                            val validIndex = lastProviderIndex.coerceIn(0, setting.searchServices.lastIndex)
                                            vm.updateAssistantSearchMode(
                                                me.rerere.rikkahub.core.data.model.AssistantSearchMode.Provider(
                                                    validIndex
                                                )
                                            )
                                        }
                                    },
                                    onSendClick = { submitInput(answer = true) },
                                    onLongSendClick = { submitInput(answer = false) },
                                    onUpdateChatModel = {
                                        vm.setChatModel(
                                            assistant = currentAssistant,
                                            model = it
                                        )
                                    },
                                    onUpdateAssistant = { updatedAssistant ->
                                        vm.updateAssistant(updatedAssistant)
                                    },
                                    onUpdateSearchService = { index ->
                                        vm.updateAssistantSearchMode(
                                            me.rerere.rikkahub.core.data.model.AssistantSearchMode.Provider(
                                                index
                                            )
                                        )
                                    },
                                    onClearContext = { vm.startNewTopic() },
                                    onUpdateConversation = { updatedConversation ->
                                        vm.updateConversation(updatedConversation)
                                    },
                                    onNavigateToLorebook = { lorebookId ->
                                        navController.navigate(
                                            Screen.SettingLorebookDetail(
                                                lorebookId
                                            )
                                        )
                                    },
                                    onStartCall = { startCallWithPermission(conversation.id) },
                                    onRefreshContext = { vm.refreshContext() },
                                    onDeleteFile = { vm.deleteFile(it) },
                                    onConsolidate = { vm.consolidateConversation(conversation) },
                                    voiceRecorderController = voiceRecorderController,
                                    voiceTranscribing = voiceTranscribing,
                                    hasMicPermission = hasMicPermission,
                                    onRequestMicPermission = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                    voiceMode = voiceMode,
                                    onVoiceModeChange = { voiceMode = it },
                                    onVoiceMessageReady = { result, showTranscription -> handleVoiceMessageReady(result, showTranscription) }
                                )
                            }

                            ChatInputStyle.FLOATING -> {
                                ChatInput(
                                    modifier = Modifier.align(Alignment.BottomCenter),
                                    state = inputState,
                                    settings = setting,
                                    conversation = conversation,
                                    assistant = currentAssistant,
                                    mcpManager = vm.mcpManager,
                                    isAiTyping = isAiTyping,
                                    chatSuggestions = conversation.chatSuggestions,
                                    onClickSuggestion = { suggestion ->
                                        if (currentChatModel != null) {
                                            vm.handleMessageSend(
                                                listOf(UIMessagePart.Text(suggestion))
                                            )
                                        } else {
                                            toaster.show(errorSelectModelText, type = ToastType.Error)
                                        }
                                    },
                                    onCancelClick = { vm.stopGeneration() },
                                    enableSearch = enableWebSearch,
                                    onToggleSearch = {
                                        if (enableWebSearch) vm.updateAssistantSearchMode(me.rerere.rikkahub.core.data.model.AssistantSearchMode.Off)
                                        else if (setting.searchServices.isNotEmpty()) {
                                            val validIndex = lastProviderIndex.coerceIn(0, setting.searchServices.lastIndex)
                                            vm.updateAssistantSearchMode(
                                                me.rerere.rikkahub.core.data.model.AssistantSearchMode.Provider(
                                                    validIndex
                                                )
                                            )
                                        }
                                    },
                                    onSendClick = { submitInput(answer = true) },
                                    onLongSendClick = { submitInput(answer = false) },
                                    onUpdateChatModel = {
                                        vm.setChatModel(
                                            assistant = currentAssistant,
                                            model = it
                                        )
                                    },
                                    onUpdateAssistant = { updatedAssistant ->
                                        vm.updateAssistant(updatedAssistant)
                                    },
                                    onUpdateSearchService = { index ->
                                        vm.updateAssistantSearchMode(
                                            me.rerere.rikkahub.core.data.model.AssistantSearchMode.Provider(
                                                index
                                            )
                                        )
                                    },
                                    onClearContext = { vm.startNewTopic() },
                                    onUpdateConversation = { updatedConversation ->
                                        vm.updateConversation(updatedConversation)
                                    },
                                    onNavigateToLorebook = { lorebookId ->
                                        navController.navigate(
                                            Screen.SettingLorebookDetail(
                                                lorebookId
                                            )
                                        )
                                    },
                                    onStartCall = { startCallWithPermission(conversation.id) },
                                    onRefreshContext = { vm.refreshContext() },
                                    onDeleteFile = { vm.deleteFile(it) },
                                    onConsolidate = { vm.consolidateConversation(conversation) },
                                    voiceRecorderController = voiceRecorderController,
                                    voiceTranscribing = voiceTranscribing,
                                    hasMicPermission = hasMicPermission,
                                    onRequestMicPermission = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                                    voiceMode = voiceMode,
                                    onVoiceModeChange = { voiceMode = it },
                                    onVoiceMessageReady = { result, showTranscription -> handleVoiceMessageReady(result, showTranscription) }
                                )
                            }
                        }

                }
            }

            // —— 整合 / 同步遮罩：放在 Scaffold 外层以覆盖 TopBar（防止用户在归档时点顶部 tab 导致 bug） ——
            val consolidatingHint = consolidatingProgress?.let { progress ->
                stringResource(
                    R.string.consolidating_in_progress_hint,
                    progress.doneChunks + 1,
                    progress.totalChunks
                )
            } ?: stringResource(R.string.consolidating_in_progress)
            // 取消仅对手动整合生效（切换钩子路径未登记取消 Job，progress 非空 ⟺ 手动路径）
            val manualArchiving = isConsolidating && consolidatingProgress != null
            FullscreenLoadingOverlay(
                visible = isSyncingContext || isConsolidating,
                hint = if (isConsolidating) consolidatingHint else stringResource(
                    R.string.syncing_context_animation_hint
                ),
                cancelText = if (manualArchiving) stringResource(R.string.consolidate_cancel) else null,
                onCancel = if (manualArchiving) {
                    { vm.cancelConsolidation() }
                } else null
            )

            // 通话 UI（来电响铃 / 拨号等待 / 已接通）已上移到 RouteActivity 的全局遮罩

            // AI 摄像头拍照 Overlay：盖在 Scaffold 之上，全屏相机预览 + 倒计时
            val activeCapture = pendingCapture
            if (activeCapture != null &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                CameraCaptureOverlay(
                    request = activeCapture,
                    onDismiss = { pendingCapture = null }
                )
            }
        }
    }
    } // CompositionLocalProvider(LocalAssistant)
}

private data class TopBarActionState(
    val isEmpty: Boolean,
    val shouldUseCompactTemporaryToggle: Boolean,
    val assistantId: Uuid,
    val conversationId: Uuid
)

@Composable
private fun TopBar(
    settings: Settings,
    /** 当前会话归属助手（会话级身份，2026-11 取消全局当前助手） */
    assistant: Assistant,
    conversationId: Uuid,
    hasUserMessages: Boolean,
    bigScreen: Boolean,
    onBack: () -> Unit,
    onNewChat: () -> Unit,
    onUpdateSettings: (Settings) -> Unit,
    onEnterTemporaryChat: () -> Unit,
    isLoading: Boolean,
    /** 是否处于搜索命中的历史浏览窗口：标题显示「搜索结果」。只影响标题，输入框与聊天能力不变 */
    isSearchResultWindow: Boolean = false,
) {
    val navController = LocalNavController.current
    val topContainerColor = MaterialTheme.colorScheme.surfaceContainer
    val topContainerBorder = BorderStroke(1.dp, MaterialTheme.colorScheme.background)
    val buttonShape = AppShapes.ButtonPill
    val topPillSize = 48.dp
    val currentAssistant = assistant
    val isEmpty = !hasUserMessages
    var animateTopPillIn by remember { mutableStateOf(false) }
    // 右上「更多」展开态：搜索 + 临时会话按钮的展开/收起（收起时保持左右各 2 的对称布局）
    var showTopBarMore by remember { mutableStateOf(false) }
    val toaster = LocalToaster.current

    LaunchedEffect(conversationId) {
        animateTopPillIn = false
        delay(16)
        animateTopPillIn = true
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(120.dp)
                .background(
                    brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                        colors = listOf(MaterialTheme.colorScheme.background.copy(alpha = 0.95f), Color.Transparent)
                    )
                )
        )

        // 标题：叠层居中，相对于整个屏幕宽度居中显示。
        // 横向避让按两侧实际按钮宽度预留（左 16+48+8+48、右 16+48+48+间距 ≈ 128dp），
        // 旧值 80dp 小于按钮实际占用宽度，长助手名会伸到按钮底下被遮挡。
        val wechatMode = settings.getEffectiveDisplaySetting(currentAssistant).wechatMode
        val titleText = when {
            isSearchResultWindow -> stringResource(R.string.chat_page_search_result_title)
            isLoading && wechatMode -> stringResource(R.string.chat_status_typing)
            else -> currentAssistant.name
        }
        Text(
            text = titleText,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(vertical = 8.dp)
                .height(topPillSize)
                .wrapContentHeight(Alignment.CenterVertically)
                .padding(horizontal = 128.dp)
                .graphicsLayer {
                    // 「更多」展开态右侧有 4 个按钮，超出标题常驻避让宽度——
                    // 展开瞬间淡出标题，收起后恢复，避免长名被展开按钮遮挡的半截观感
                    alpha = if (showTopBarMore) 0f else 1f
                }
                .clickable {
                    navController.navigate(Screen.AssistantDetail(id = currentAssistant.id.toString()))
                }
        )

        Row(
            modifier = Modifier
                .statusBarsPadding()
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                onClick = onBack,
                shape = buttonShape,
                color = topContainerColor,
                border = topContainerBorder
            ) {
                Box(modifier = Modifier.size(topPillSize), contentAlignment = Alignment.Center) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                }
            }

            // 微信模式下隐藏自动朗读按钮
            if (!wechatMode) {
                Spacer(Modifier.width(8.dp))

                Surface(
                    onClick = {
                        // 这里的 logic 也要改一下：
                        // 如果点的时候是静音时间，弹个提醒，不给切开关
                        if (settings.isMuteTime()) {
                            toaster.show("当前处于静音时段，自动朗读已禁用")
                        } else {
                            onUpdateSettings(settings.copy(autoPlayTts = !settings.autoPlayTts))
                        }
                    },
                    shape = buttonShape,
                    color = topContainerColor,
                    border = topContainerBorder
                ) {
                    Box(modifier = Modifier.size(topPillSize), contentAlignment = Alignment.Center) {
                        // 逻辑：如果 (手动关了) 或者 (正处于静音时段)，图标就显示“关闭”
                        val isEffectivelyOff = !settings.autoPlayTts || settings.isMuteTime()
                        Icon(
                            imageVector = if (isEffectivelyOff) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = "Auto Play TTS",
                            // 可选：静音时段让图标变淡一点（0.5f 透明度）
                            tint = if (settings.isMuteTime()) {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            } else {
                                LocalContentColor.current
                            }
                        )
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            val topPillScale by animateFloatAsState(
                targetValue = if (animateTopPillIn) 1f else 0.88f,
                animationSpec = spring(dampingRatio = 0.6f, stiffness = 300f),
                label = "top_pill_scale"
            )

            Surface(
                shape = buttonShape,
                color = topContainerColor,
                border = topContainerBorder,
                modifier = Modifier.graphicsLayer { scaleX = topPillScale; scaleY = topPillScale }
            ) {
                AnimatedContent(
                    targetState = TopBarActionState(
                        isEmpty = isEmpty,
                        shouldUseCompactTemporaryToggle = run {
                            val hasPresetMessages = currentAssistant.presetMessages.isNotEmpty()
                            !hasPresetMessages
                        },
                        assistantId = currentAssistant.id,
                        conversationId = conversationId
                    ),
                    transitionSpec = {
                        (fadeIn(
                            animationSpec = spring(
                                dampingRatio = 0.6f,
                                stiffness = 300f
                            )
                        ) + scaleIn(
                            initialScale = 0.92f,
                            animationSpec = spring(
                                dampingRatio = 0.6f,
                                stiffness = 300f
                            )
                        )) togetherWith (fadeOut(
                            animationSpec = spring(
                                dampingRatio = 0.75f,
                                stiffness = 400f
                            )
                        ) + scaleOut(
                            targetScale = 0.92f,
                            animationSpec = spring(
                                dampingRatio = 0.75f,
                                stiffness = 400f
                            )
                        )) using SizeTransform(
                            clip = false,
                            sizeAnimationSpec = { _, _ ->
                                spring(
                                    dampingRatio = 0.6f,
                                    stiffness = 300f
                                )
                            })
                    },
                    label = "topbar_actions"
                ) { actionState ->
                    val isEmptyState = actionState.isEmpty
                    val hideTopRightAvatar = actionState.shouldUseCompactTemporaryToggle

                    // 检索定位模式不再有独立按钮形态：跳转后聊天能力与正常模式完全一致
                    // （可发消息/引用），原「Return to Chat」按钮已移除，右上角始终渲染
                    // [更多, 新建话题] 等正常操作入口
                    when {
                        isEmptyState && hideTopRightAvatar -> {
                                Row(
                                    modifier = Modifier.height(topPillSize),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    IconButton(
                                        onClick = { onEnterTemporaryChat() },
                                        modifier = Modifier.size(topPillSize)
                                    ) {
                                        Icon(Icons.Rounded.HistoryToggleOff, "Temporary Chat")
                                    }
                                }
                            }

                            else -> Row(
                                modifier = Modifier.height(topPillSize),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                when {
                                    isEmptyState -> {
                                        IconButton(
                                            onClick = { onEnterTemporaryChat() },
                                            modifier = Modifier.size(topPillSize)
                                        ) {
                                            Icon(Icons.Rounded.HistoryToggleOff, "Temporary Chat")
                                        }
                                    }

                                    else -> {
                                        // 右侧收起态仅 [更多, 新建话题] 两个一级按钮（与左侧
                                        // [返回, 自动朗读] 对称，标题居中不再被挤压遮挡）；
                                        // 点「更多」向左展开 [临时会话, 搜索]，按钮变 × 可收起。
                                        // 搜索入口仅此一处，展开态保留全部功能可达性。
                                        Row(
                                            modifier = Modifier.height(topPillSize),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            AnimatedVisibility(
                                                visible = showTopBarMore,
                                                enter = expandHorizontally(
                                                    animationSpec = spring(dampingRatio = 0.75f, stiffness = 400f),
                                                    expandFrom = Alignment.End
                                                ) + fadeIn(animationSpec = spring(dampingRatio = 0.75f, stiffness = 400f)),
                                                exit = shrinkHorizontally(
                                                    animationSpec = spring(dampingRatio = 0.75f, stiffness = 400f)
                                                ) + fadeOut(animationSpec = spring(dampingRatio = 0.75f, stiffness = 400f))
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    IconButton(
                                                        onClick = {
                                                            showTopBarMore = false
                                                            onEnterTemporaryChat()
                                                        },
                                                        modifier = Modifier.size(topPillSize)
                                                    ) {
                                                        Icon(Icons.Rounded.HistoryToggleOff, "Temporary Chat")
                                                    }
                                                    IconButton(
                                                        onClick = {
                                                            showTopBarMore = false
                                                            navController.navigate(Screen.ChatHistorySearch(assistantId = currentAssistant.id.toString()))
                                                        },
                                                        modifier = Modifier.size(topPillSize)
                                                    ) {
                                                        Icon(Icons.Rounded.Search, "Search")
                                                    }
                                                }
                                            }
                                            IconButton(
                                                onClick = { showTopBarMore = !showTopBarMore },
                                                modifier = Modifier.size(topPillSize)
                                            ) {
                                                Icon(
                                                    imageVector = if (showTopBarMore) Icons.Rounded.Close else Icons.Rounded.MoreHoriz,
                                                    contentDescription = if (showTopBarMore) "Collapse" else "More Options"
                                                )
                                            }
                                            IconButton(onClick = { onNewChat() }, modifier = Modifier.size(topPillSize)) {
                                                Icon(Icons.Rounded.Add, "New Message")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                }
            }
        }
    }
}
