package me.rerere.rikkahub.ui.pages.chat

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.core.net.toUri
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.Modality
import me.rerere.ai.ui.MessageSource
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.activity.ActivityEvent
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyInputMessage
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.jsonPrimitiveOrNull
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANTS
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getAssistantByIdOrMain
import me.rerere.rikkahub.data.datastore.getEffectiveChatModel
import me.rerere.rikkahub.data.datastore.getMainAssistant
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.model.AssistantAffectScope
import me.rerere.rikkahub.core.data.model.Avatar
import me.rerere.rikkahub.core.data.model.Conversation
import me.rerere.rikkahub.core.data.model.MessageNode
import me.rerere.rikkahub.core.data.model.deleteMessages
import me.rerere.rikkahub.core.data.model.replaceRegexes
import me.rerere.rikkahub.core.data.model.restoreMessagesFrom
import me.rerere.rikkahub.core.data.repository.ConversationRepository
import me.rerere.rikkahub.core.data.repository.ChatWindowMode
import me.rerere.rikkahub.core.data.repository.ChatWindowRestoreResult
import me.rerere.rikkahub.core.data.repository.ChatWindowSource
import me.rerere.rikkahub.core.data.repository.MessageJumpRequest
import me.rerere.rikkahub.core.data.repository.MemoryRepository
import me.rerere.rikkahub.core.data.repository.FavoriteRepository
import me.rerere.rikkahub.core.data.repository.CallRecordRepository
import me.rerere.rikkahub.core.data.db.entity.CallRecordEntity
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.data.extensions.development.DevOrigin
import me.rerere.rikkahub.service.voice.VoiceCallManager
import me.rerere.rikkahub.service.voice.VoiceMessagePlayer
import me.rerere.rikkahub.data.ai.transformers.AudioToTextTransformer
import me.rerere.asr.provider.ASRManager
import me.rerere.asr.provider.ASRProviderSetting
import me.rerere.rikkahub.ui.components.chat.CallStatus
import me.rerere.rikkahub.ui.hooks.CustomTtsState
import me.rerere.rikkahub.ui.hooks.QuotedMessage
import me.rerere.rikkahub.utils.UiState
import me.rerere.rikkahub.utils.UpdateChecker
import me.rerere.rikkahub.utils.UpdateInfo
import me.rerere.rikkahub.utils.deleteChatFiles
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.rerere.rikkahub.utils.toLocalString
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.uuid.Uuid
import me.rerere.rikkahub.core.data.db.entity.FavoriteEntity
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole

private const val TAG = "ChatVM"

class ChatVM(
    id: String,
    /** 路由显式指定的助手（新会话创建入口传入）；为 null 时新会话默认绑定主智能体 */
    private val routeAssistantId: String? = null,
    private val context: Application,
    private val settingsStore: SettingsStore,
    private val conversationRepo: ConversationRepository,
    private val chatService: ChatService,
    val updateChecker: UpdateChecker,
    private val appScope: me.rerere.rikkahub.AppScope,
    private val memoryRepo: MemoryRepository,
    private val favoriteRepo: FavoriteRepository,
    private val voiceCallManager: VoiceCallManager,
    private val asrManager: ASRManager,
    val voiceMessagePlayer: VoiceMessagePlayer,
    private val customTtsState: CustomTtsState,
    private val callRecordRepository: CallRecordRepository,
    private val radioService: me.rerere.rikkahub.data.radio.RadioService,
) : ViewModel() {

    // --- 通话状态暴露（直接转发 VoiceCallManager 的 StateFlow, 避免冗余复制） ---
    val callStatus: StateFlow<CallStatus> = voiceCallManager.callStatus
    val callIsMuted: StateFlow<Boolean> = voiceCallManager.isMuted

    val callIsSpeakerOn: StateFlow<Boolean> = voiceCallManager.isSpeakerOn
    val callIsHeadsetConnected: StateFlow<Boolean> = voiceCallManager.isHeadsetConnected
    val isCallActive: StateFlow<Boolean> = voiceCallManager.isActive
    val isCallMinimized: StateFlow<Boolean> = voiceCallManager.isCallMinimized
    val callError: SharedFlow<String> = voiceCallManager.callError
    // 贴近耳朵（接近传感器触发）→ CallScreen 盖全黑遮罩 + 禁用触摸（兜底）
    val isProximityNear: StateFlow<Boolean> = voiceCallManager.isNearEar
    // --- 通话生命周期：来电响铃 / 用户拨号等待 / 已接通 ---
    val callPhase: StateFlow<VoiceCallManager.CallPhase> = voiceCallManager.callPhase
    val incomingCall: StateFlow<VoiceCallManager.IncomingCallInfo?> = voiceCallManager.incomingCall

    fun acceptIncomingCall(callId: String) = voiceCallManager.acceptIncomingCall(callId)

    fun rejectIncomingCall(callId: String) = voiceCallManager.rejectIncomingCall(callId)

    /** 用户主动拨号等待期间取消呼叫 */
    fun cancelUserCall() = voiceCallManager.cancelUserCall()

    // --- 正在后台 ASR 转写的 USER 节点 ID 集合（允许多条并行；集合非空 = 转写中） ---
    private val pendingASRNodeIds: MutableSet<Uuid> = ConcurrentHashMap.newKeySet<Uuid>()

    // --- ASR 串行锁：保证多条语音按发送顺序依次转写，不并发 ---
    private val asrMutex = Mutex()

    // --- 语音消息转写状态：仅"右上滑转文字到输入框"时为 true，用于 UI 显示"转写中"并占用输入框 ---
    // 注意：普通语音消息发送后，后台仍会异步 ASR 转写（pendingASRNodeIds），
    // 但**不**占用/阻塞输入框，用户可以在上一条语音还没转写完成前继续按住说话发送下一条。
    private val _voiceTranscribing: MutableStateFlow<Boolean> = MutableStateFlow(false)
    val voiceTranscribing: StateFlow<Boolean> = _voiceTranscribing.asStateFlow()
    // 右上滑"转文字到输入框"时的转写标志（不涉及消息节点，单独计数）
    private var transcribingToInput = false
    private fun refreshVoiceTranscribingState() {
        _voiceTranscribing.value = transcribingToInput
    }

    // --- 语音消息相关错误事件（一次性，UI 用 toast 提示） ---
    private val _voiceEvents = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val voiceEvents: SharedFlow<String> = _voiceEvents.asSharedFlow()

    // --- 语音条「转文字」显示状态：key = audioUrl，存在 VM 里避免 UI 刷新丢失 ---
    val shownTranscriptions: MutableSet<String> = mutableStateSetOf()

    // ========================================================================
    // 录音期间并行流式 ASR（SystemASR 走本地流式识别，不再 fallback 云端）
    //
    // 工作方式：
    //   用户按下录音 → startRecordingASRSession() 启动 SystemASR 流式识别（如果当前选的是 SystemASR）
    //   用户松手 / 取消 → finishRecordingASRSession() 停止识别并返回缓存的最终文本
    //   sendVoiceMessage() 收到非空文本 → 直接跳过 transcribeFile，避免云端 fallback
    //   若流式识别结果为空 / 启动失败 / 非 SystemASR → 走原先的 transcribeFile + fallback 兜底
    // ========================================================================
    private var recordingASRSessionJob: kotlinx.coroutines.Job? = null
    private val recordingASRFinalText = MutableStateFlow<String?>(null)

    /**
     * 启动"录音期间并行流式 ASR 会话"。
     * 仅当当前选中的 ASR 是 SystemASR 时真正启动；其他 provider 不做任何事
     * （它们本身支持 transcribeFile，不需要这条旁路）。
     *
     * 必须与 [finishRecordingASRSession] 配对使用：
     * 录音开始（按下）时调用，录音停止（松手/取消/超时）时必须调 finish 收尾。
     */
    fun startRecordingASRSession() {
        // 收尾上一次会话（若有未释放的），避免泄漏
        recordingASRSessionJob?.cancel()
        recordingASRSessionJob = null
        recordingASRFinalText.value = null

        val settings = settingsStore.settingsFlow.value
        val asrSetting = settings.getSelectedASRProvider() as? ASRProviderSetting.SystemASR
            ?: run {
                Log.d(TAG, "startRecordingASRSession: current provider is not SystemASR, skip streaming")
                return
            }
        Log.i(TAG, "startRecordingASRSession: start parallel SystemASR streaming for voice message")

        val job = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            try {
                asrManager.startRecognition(asrSetting, context).collect { result ->
                    // isFinal=true 视为最终结果（覆盖之前的 partial）
                    // 若用户松手时还没等到 final，就用最后一次收到的 partial 兜底（result.isFinal=false 也存）
                    recordingASRFinalText.value = result.text
                    Log.v(
                        TAG,
                        "recording ASR: isFinal=${result.isFinal}, text='${result.text.take(40)}${if (result.text.length > 40) "…" else ""}'"
                    )
                }
            } catch (e: Exception) {
                // 最常见：麦克风共享冲突，部分设备不允许 AudioRecord + SpeechRecognizer 同时开
                Log.w(
                    TAG,
                    "startRecordingASRSession: parallel SystemASR failed (likely mic conflict), " +
                        "will fall back to cloud transcription: ${e.message}"
                )
                // 不抛异常，把结果留空 → sendVoiceMessage 会自动走云端 fallback
                recordingASRFinalText.value = null
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause != null && cause !is kotlinx.coroutines.CancellationException) {
                Log.w(TAG, "startRecordingASRSession: job completed with error: ${cause.message}")
            }
        }
        recordingASRSessionJob = job
    }

    /**
     * 停止"录音期间并行流式 ASR 会话"，返回期间收集到的最终转写文本。
     * 无论录音成功发送 / 过短取消 / 上滑取消，都必须调用一次以释放 SpeechRecognizer 资源。
     *
     * @return 若 SystemASR 启动成功且有有效文本，返回该文本；否则返回 null（让上层走云端 fallback）。
     */
    fun finishRecordingASRSession(): String? {
        val job = recordingASRSessionJob
        recordingASRSessionJob = null
        job?.cancel()

        val text = recordingASRFinalText.value?.takeIf { it.isNotBlank() }
        recordingASRFinalText.value = null

        if (text != null) {
            Log.i(TAG, "finishRecordingASRSession: parallel SystemASR OK, text='${text.take(50)}'")
        } else {
            Log.d(TAG, "finishRecordingASRSession: no parallel text, will fall back to cloud transcribeFile")
        }
        return text
    }

    // 是否有待触发 AI 的 USER 消息（当存在 pending ASR 时发送新消息会置 true，
    // pending ASR 全部完成后会统一 trigger 一次 AI，避免中间每来一条就触发一次）
    private val _hasPendingUserMessagesForAI = AtomicBoolean(false)

    /**
     * 调度器：决定是否现在就触发 AI 回复。
     *
     * 规则：
     * 1. 如果有 pending ASR（语音正在转写）→ 先不触发，记录"有待发送 USER 消息"。
     * 2. 否则立即 triggerAI。
     */
    private suspend fun maybeTriggerAIAfterAsr(targetId: Uuid, markPending: Boolean = true) {
        if (pendingASRNodeIds.isEmpty()) {
            // 没有待完成的 ASR → 立即触发
            chatService.triggerAIResponse(conversationId = targetId, devOrigin = DevOrigin.USER_CHAT)
            _hasPendingUserMessagesForAI.set(false)
        } else {
            if (markPending) {
                _hasPendingUserMessagesForAI.set(true)
            }
            // 等 pendingASRNodeIds 被 ASR 完成流程清空后统一 trigger
        }
    }

    /**
     * 当一条 pending ASR 完成时调用。若集合已清空且有待触发的 USER 消息，
     * 就触发一次 AI（同一 turn 的多条 USER 消息 + 文字一次性发给 AI）。
     *
     * 注意：这是一个 suspend 函数，必须在协程体内**同步**调用，确保 mutateConversationAndSave
     * 完成后再执行 triggerAI（避免异步 launch 导致 ChatService 的对话快照还没刷新）。
     */
    private suspend fun onASRNodeCompleted(targetId: Uuid, nodeId: Uuid) {
        pendingASRNodeIds.remove(nodeId)
        refreshVoiceTranscribingState()
        if (pendingASRNodeIds.isEmpty() && _hasPendingUserMessagesForAI.compareAndSet(true, false)) {
            chatService.triggerAIResponse(conversationId = targetId, devOrigin = DevOrigin.USER_CHAT)
        }
    }

    /**
     * 手动为指定 Audio part 发起一次 ASR 请求（长按菜单"转文字"使用）。
     *
     * 适用于：首次 ASR 失败后，用户手动长按语音条 → "转文字" → 重新发起一次。
     * 成功后更新对应 node 的 metadata，同时如果 shownTranscriptions 中已包含则自动显示。
     */
    fun manualTranscribeAudio(nodeId: Uuid, audioUrl: String) {
        viewModelScope.launch {
            val currentSettings = settingsStore.settingsFlow.value
            val targetId = _currentActiveId.value
            val asrProvider = currentSettings.getSelectedASRProvider()
            if (asrProvider == null) {
                _voiceEvents.emit(context.getString(R.string.chat_voice_no_asr_configured))
                return@launch
            }

            val audioUri = try { Uri.parse(audioUrl) } catch (_: Exception) {
                _voiceEvents.emit(context.getString(R.string.chat_voice_asr_failed))
                return@launch
            }

            // 不阻塞发送，仅转写 metadata
            pendingASRNodeIds.add(nodeId)
            refreshVoiceTranscribingState()
            val transcription: String? = try {
                asrManager.transcribeFile(asrProvider, context, audioUri)
                    .takeIf { it.isNotBlank() }
            } catch (e: Exception) {
                Log.e(TAG, "manualTranscribeAudio: failed", e)
                _voiceEvents.emit(context.getString(R.string.chat_voice_asr_failed))
                null
            } finally {
                pendingASRNodeIds.remove(nodeId)
                refreshVoiceTranscribingState()
            }

            if (transcription == null) return@launch

            // 将转写结果写入对应 node 的 Audio metadata
            val durationMs = conversation.value.messageNodes
                .firstOrNull { it.id == nodeId }
                ?.currentMessage?.parts
                ?.filterIsInstance<UIMessagePart.Audio>()
                ?.firstOrNull { it.url == audioUrl }
                ?.metadata?.get(AudioToTextTransformer.METADATA_DURATION_MS)
                ?.jsonPrimitiveOrNull?.longOrNull ?: 0L

            chatService.mutateConversationAndSave(targetId) { current ->
                current.copy(
                    messageNodes = current.messageNodes.map { node ->
                        if (node.id != nodeId) return@map node
                        val updatedMessages = node.messages.map { msg ->
                            msg.copy(
                                parts = msg.parts.map { part ->
                                    if (part !is UIMessagePart.Audio || part.url != audioUrl) return@map part
                                    val newMetadata = buildJsonObject {
                                        put(AudioToTextTransformer.METADATA_DURATION_MS, durationMs)
                                        put(AudioToTextTransformer.METADATA_TRANSCRIPTION, transcription)
                                    }
                                    part.copy(metadata = newMetadata)
                                }
                            )
                        }
                        node.copy(messages = updatedMessages)
                    }
                )
            }
            // 不调用 paginationManager.loadInitial()：
            // mutateConversationAndSave 会通过 conversation StateFlow → syncConversationNodes
            // 直接按 nodeId 替换 pagination 缓存里的那一条节点并 publish，不会重置整个窗口，
            // 避免"列表短暂清空再重建"导致的闪屏。shownTranscriptions 是 mutableStateSetOf，
            // 自身就能驱动 Bubble 的转写文本展开显示。
            // 转写成功后自动显示在 UI 上（用户既然主动点"转文字"，就直接展示文本）
            shownTranscriptions.add(audioUrl)
        }
    }

    fun startCall(conversationId: Uuid) = voiceCallManager.startCall(conversationId)

    /** 是否允许发起新通话（单通话限制）。 */
    fun canStartCall(): Boolean = voiceCallManager.canStartCall()

    /** 当前有效通话的 AI 名称，无通话时返回 null。 */
    fun getActiveCallAssistantName(): String? = voiceCallManager.getActiveCallAssistantName()

    /** 当前通话所属会话 ID，用于通话期间禁止向该 AI 发文字消息。 */
    val activeCallConversationId: StateFlow<Uuid?> = voiceCallManager.activeCallConversationId

    /**
     * 把指定音频文件转写成纯文本（不发送任何消息）。
     *
     * 用于右上滑"转文字到输入框"：录音完成后调用本方法，转写结果通过 [onResult] 回传，
     * 由 UI 层填入输入框供用户编辑后手动发送。
     *
     * 转写期间 [voiceTranscribing] 为 true（按钮显示"转文字中…"）。
     *
     * @param audioUri 录音文件 Uri
     * @param onResult 转写结果回调；null 表示未配置 ASR 或转写失败
     */
    fun transcribeVoiceToInput(audioUri: Uri, onResult: (String?) -> Unit) {
        viewModelScope.launch {
            transcribingToInput = true
            refreshVoiceTranscribingState()
            val text: String? = try {
                transcribeAudioFile(audioUri)
            } catch (e: Exception) {
                Log.e(TAG, "transcribeVoiceToInput: failed", e)
                _voiceEvents.emit(context.getString(R.string.chat_voice_asr_failed))
                null
            } finally {
                transcribingToInput = false
                refreshVoiceTranscribingState()
            }
            onResult(text)
        }
    }

    /**
     * 对单个音频文件执行 ASR 转写，返回纯文本；未配置 ASR 或转写失败返回 null。
     *
     * 复用 [sendVoiceMessage] 中的 Provider 选择逻辑：
     * - 若选中 SystemASR，自动 fallback 到 EvoliaASR / OnlineASR（SystemASR 不支持文件转写）。
     * - 通过 [asrMutex] 串行执行，避免与消息转写抢占。
     */
    private suspend fun transcribeAudioFile(audioUri: Uri): String? {
        val currentSettings = settingsStore.settingsFlow.value
        val selectedAsrProvider = currentSettings.getSelectedASRProvider()
        val effectiveAsrProvider = if (selectedAsrProvider is ASRProviderSetting.SystemASR) {
            val evoliaFallback = currentSettings.asrProviders
                .asSequence()
                .filterIsInstance<ASRProviderSetting.EvoliaASR>()
                .firstOrNull()
            val onlineFallback = currentSettings.asrProviders
                .asSequence()
                .filterIsInstance<ASRProviderSetting.OnlineASR>()
                .firstOrNull { it.apiKey.isNotBlank() }
            evoliaFallback ?: onlineFallback
        } else {
            selectedAsrProvider
        }
        if (effectiveAsrProvider == null) {
            _voiceEvents.emit(context.getString(R.string.chat_voice_no_asr_configured))
            return null
        }
        return asrMutex.withLock {
            try {
                asrManager.transcribeFile(effectiveAsrProvider, context, audioUri)
                    .takeIf { it.isNotBlank() }
            } catch (e: Exception) {
                Log.e(TAG, "transcribeAudioFile: failed", e)
                _voiceEvents.emit(context.getString(R.string.chat_voice_asr_failed))
                null
            }
        }
    }

    fun hangupCall() = voiceCallManager.hangup()

    /** 缩小全屏通话页为应用内迷你窗口（系统返回手势触发，不挂断通话） */
    fun minimizeCall() = voiceCallManager.minimizeCall()
    fun toggleCallMute() = voiceCallManager.toggleMute()
    fun toggleCallSpeaker() = voiceCallManager.toggleSpeaker()
    fun manualInterruptCall() = voiceCallManager.manualInterrupt()

    // --- 分页管理器管理 ---
    private var paginationManager: ConversationRepository.MessagePaginationManager? = null
    private val _managerFlow = MutableStateFlow<ConversationRepository.MessagePaginationManager?>(null)

    // 暴露分页状态流
    val chatPaginationState: StateFlow<ConversationRepository.ChatPaginationState?> = _managerFlow
        .flatMapLatest { manager ->
            manager?.state ?: flowOf(null)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun triggerLoadOlder() {
        viewModelScope.launch { paginationManager?.loadOlder() }
    }

    fun triggerLoadNewer() {
        viewModelScope.launch { paginationManager?.loadNewer() }
    }

    fun retryPagination() {
        viewModelScope.launch { paginationManager?.retry() }
    }

    // --- 消息浏览窗口（Latest / History）---
    // 只控制分页窗口展示时间线的哪一段，与发送目标无关：发送目标始终是 _currentActiveId
    //（聊天页绑定会话）。浏览历史不新建 ChatVM、不重绑会话、不触碰 ChatService 的生成任务 /
    // 上下文 / 记忆，也不清空输入状态。窗口模式的事实源在分页管理器（windowMode），
    // 这里只叠加定位请求与来源，因此任何让管理器回到 LATEST 的路径都会自动退出历史浏览。
    private val _historyBrowse = MutableStateFlow<ChatBrowseWindow.History?>(null)
    private var jumpRequestId = 0L

    /** 当前浏览窗口：Latest = 最新消息窗口；History = 以某条消息定位出的历史窗口 */
    val browseWindow: StateFlow<ChatBrowseWindow> = _managerFlow
        .flatMapLatest { manager -> manager?.windowMode ?: flowOf(ChatWindowMode.LATEST) }
        .combine(_historyBrowse) { mode, history -> resolveBrowseWindow(mode, history) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ChatBrowseWindow.Latest)

    /** 历史搜索命中：在本页内把分页窗口切换到命中消息附近，不新开聊天页、不改变发送目标 */
    fun jumpToSearchResult(messageId: String) {
        browseHistory(messageId, ChatWindowSource.SEARCH)
    }

    /**
     * 点击引用卡片跳转被引用的原消息：目标消息可能不在当前分页窗口内，
     * 以其为中心重建窗口（loadAroundMessage），随后 ChatList 按定位请求滚动。
     */
    fun jumpToMessage(messageId: String) {
        browseHistory(messageId, ChatWindowSource.QUOTE)
    }

    /**
     * 浏览历史窗口：以 [messageId] 为中心重建分页窗口。搜索命中与引用卡片跳转共用，
     * 来源只影响 UI 呈现（标题 / 返回键行为），不影响发送目标。
     * 目标消息不存在时管理器回退到最新窗口，[browseWindow] 随之回到 Latest。
     */
    private fun browseHistory(messageId: String, source: ChatWindowSource) {
        if (messageId.isBlank()) return
        val request = MessageJumpRequest(
            messageId = messageId,
            requestId = ++jumpRequestId
        )
        // 先登记定位请求再加载：窗口发布时定位请求已就绪，不会出现「新历史窗口 + 旧定位目标」的中间态
        _historyBrowse.value = ChatBrowseWindow.History(
            jump = request,
            fromSearch = source == ChatWindowSource.SEARCH
        )
        viewModelScope.launch {
            paginationManager?.loadAroundMessage(messageId)
        }
    }

    /**
     * 回到最新消息窗口但不发送消息（历史窗口内按返回键）。
     * 成功后无动画直接定位到最新消息；恢复失败时停留在历史窗口并提示。
     */
    fun returnToLatestWindow() {
        viewModelScope.launch {
            when (val result = restoreLatestWindow()) {
                is ChatWindowRestoreResult.Restored,
                ChatWindowRestoreResult.AlreadyLatest -> _scrollToBottomEvent.tryEmit(false)

                is ChatWindowRestoreResult.Failed -> {
                    Log.w(TAG, "returnToLatestWindow: restore failed", result.cause)
                    _toastFlow.emit(context.getString(R.string.chat_window_restore_failed))
                }
            }
        }
    }

    /**
     * 安全返回最新窗口（发送前置步骤 / 返回键共用）。分页管理器在同一把锁内完成
     * 「DB 重建 + 内存节点叠加」，这里只负责提供发送目标会话的内存快照。
     * 发送目标取自 _currentActiveId，与浏览窗口无关。
     */
    private suspend fun restoreLatestWindow(): ChatWindowRestoreResult {
        val manager = paginationManager
            ?: return ChatWindowRestoreResult.Failed(IllegalStateException("pagination manager not ready"))
        val targetId = _currentActiveId.value
        // 生成中的流式 partial / ToolCall / ToolResult 可能尚未落库：以 ChatService 内存快照为准叠加
        val memoryNodes = chatService.getConversationFlow(targetId).value.messageNodes
        return manager.restoreLatestWindow(
            conversationId = targetId,
            memoryNodes = memoryNodes
        )
    }

    private fun initPaginationManager(assistantId: Uuid) {
        destroyPaginationManager()
        val manager = conversationRepo.createPaginationManager(assistantId)
        paginationManager = manager
        _managerFlow.value = manager
        viewModelScope.launch {
            manager.loadInitial()
        }
    }

    fun destroyPaginationManager() {
        viewModelScope.launch {
            paginationManager?.clear()
        }
        paginationManager = null
        _managerFlow.value = null
    }

    // --- 原有状态保留 ---
    private val deletedNodeIds = MutableStateFlow<Set<Uuid>>(emptySet())

    suspend fun getFullMemoryContent(memoryId: Int, memoryType: Int): String? {
        return memoryRepo.getFullMemoryContent(memoryId, memoryType)
    }

    private val anchorConversationId: Uuid = Uuid.parse(id)
    private val anchorRouteAssistantId: Uuid? = routeAssistantId
        ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
        ?.takeIf { it != Uuid.NIL }

    /**
     * 占位会话身份提示：切换会话目标时先写 hint 再写 id，保证 getConversationFlow
     * 缓存未命中创建占位会话时用正确身份（取消全局当前助手，2026-11）。
     */
    private val _currentAssistantHint = MutableStateFlow(anchorRouteAssistantId)
    private val _currentActiveId = MutableStateFlow(anchorConversationId)

    internal fun canReviewDevelopment(owner: me.rerere.rikkahub.data.extensions.WorkspaceOwner, epoch: Long): Boolean {
        val id = _currentActiveId.value
        return id.toString() == owner.conversation && isConversationLoaded.value &&
            currentChatModel.value?.abilities?.contains(me.rerere.ai.provider.ModelAbility.TOOL) == true &&
            chatService.canReviewDevelopment(id, owner.assistant, epoch)
    }

    // --- 未读角标联动（状态唯一事实源在 ChatService，AGENTS.md 未读规则） ---

    /** 当前实际激活会话 id：VM init 会按跳转目标/最新会话回退，组合层以 VM 为准。 */
    val currentActiveConversationId: Uuid? get() = _currentActiveId.value

    /** 进入组合 / 恢复 RESUMED 时登记「正在前台查看该会话」。 */
    fun notifyConversationViewed(id: Uuid) {
        chatService.setActiveViewingConversation(id)
    }

    /** 离开 RESUMED（导航走 / 进后台）/ 离开组合时撤销登记（仅当登记的仍是本会话）。 */
    fun notifyConversationViewStopped(id: Uuid) {
        if (chatService.activeViewingConversationId.value == id) {
            chatService.setActiveViewingConversation(null)
        }
    }

    /** 进入 / 恢复查看会话时清零该会话未读记录（幂等，由 ChatService 落库）。 */
    fun markConversationAsRead(id: Uuid) {
        viewModelScope.launch {
            chatService.markConversationAsRead(id)
        }
    }

    /** 当前消息分页窗口内各会话的通话记录流（用于聊天时间线渲染通话卡片）。
     *
     *  关键约束：消息列表是滑动窗口（见 ConversationRepository.MessagePaginationManager，
     *  BATCH_SIZE=100 / WINDOW_LIMIT=1000），只持有当前可见范围的节点。
     *  因此通话记录也必须按「窗口内出现过的会话」加载，而不是该智能体的全量记录——
     *  否则通话记录多时有内存压力，且会出现「会话消息未加载、通话卡片却孤立显示」。
     *  上滑加载更早消息时，新会话进入窗口，通话记录会随之补齐。
     *  合并时由 ChatPage 按 record.conversationId == turnConvId 归属到对应会话的回合。 */
    val callRecords: StateFlow<List<CallRecordEntity>> = chatPaginationState
        .map { state ->
            (state as? ConversationRepository.ChatPaginationState.Success)
                ?.nodes
                ?.map { it.conversationId.toString() }
                ?.distinct()
                .orEmpty()
        }
        .flatMapLatest { convIds -> callRecordRepository.getByConversations(convIds) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // 启动自动朗读监听（在 CustomTtsState 单例作用域中运行，不随 VM 销毁而停止）
    // 必须跟随 _currentActiveId 变化重新订阅：新建话题/切换会话时会话 id 会变，
    // 若不重新调用 startAutoRead，autoReadJob 仍订阅旧会话的 flow，新消息不会触发朗读。
    init {
        customTtsState.startAutoRead(anchorConversationId, chatService)
        viewModelScope.launch {
            _currentActiveId.collect { convId ->
                if (convId != anchorConversationId) {
                    Log.i(TAG, "Switching autoRead to conversation: $convId")
                    customTtsState.startAutoRead(convId, chatService)
                }
            }
        }
        // 监听会话清空事件：当用户从智能体详情页清空对话时，
        // 分页管理器的 _currentNodes 仍持有旧节点，需重新初始化以从 DB 重新加载
        viewModelScope.launch {
            chatService.conversationsCleared.collect { clearedAssistantId ->
                val currentAssistantId = conversation.value.assistantId
                if (currentAssistantId == clearedAssistantId) {
                    Log.i(TAG, "Conversations cleared for assistant $clearedAssistantId, reloading pagination")
                    initPaginationManager(clearedAssistantId)
                }
            }
        }
    }

    val isAiTyping: StateFlow<Boolean> = _currentActiveId
        .flatMapLatest { id -> chatService.getAiTypingFlow(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val activeConversationIds = ConcurrentHashMap.newKeySet<Uuid>()

    private val _isConversationLoaded = MutableStateFlow(false)
    val isConversationLoaded: StateFlow<Boolean> = _isConversationLoaded

    val isSyncingContext: StateFlow<Boolean> = combine(
        _currentActiveId,
        chatService.syncingConversationIds
    ) { activeId, syncingIds ->
        syncingIds.contains(activeId)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /**
     * 整合遮罩状态：以 ChatService 的 episode 归档状态为准（Koin single，退出页面重进自动恢复；
     * 覆盖手动整合与切换会话钩子两条路径）。VM 内存态不再是状态源。
     */
    val isConsolidating: StateFlow<Boolean> = chatService.episodeArchivingIds
        .map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.Lazily, false)

    /** 当前进行中的归档进度（第 doneChunks/totalChunks 批），遮罩 hint 展示用。 */
    val consolidatingProgress: StateFlow<me.rerere.rikkahub.service.EpisodeArchiveProgress?> =
        chatService.episodeArchiveProgress
            .map { it.values.firstOrNull() }
            .stateIn(viewModelScope, SharingStarted.Lazily, null)

    /**
     * 当前会话回合供胶囊**展示**用的活动状态（[ActivityTracker.displayActivity]）。
     *
     * 取自展示流而非真实当前活动，事件可能不反映存储态：
     * - 快速工具刚完成时会在最短展示时长内留在胶囊上（状态是 COMPLETED）；
     * - 工具完成后等待下一轮模型响应期间，展示的是该工具的运行态副本（计时延续，
     *   避免反复出现「等待响应」）。
     * UI 用它覆盖消息推导状态时只判非空，计时 / 加载动效则以 `event.isRunning` 为准。
     * null 表示当前无可展示活动（UI 回退到消息推导的 Reasoning/ToolUse/Replying/Waiting）。
     */
    val displayActivity: StateFlow<ActivityEvent?> = _currentActiveId
        .flatMapLatest { id ->
            chatService.activityTrackers
                .map { it[id] }
                .flatMapLatest { tracker -> tracker?.displayActivity ?: flowOf(null) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** 当前会话回合的完整活动事件列表（时间线），按发生顺序排列。 */
    val activityEvents: StateFlow<List<ActivityEvent>> = _currentActiveId
        .flatMapLatest { id ->
            chatService.activityTrackers
                .map { it[id] }
                .flatMapLatest { tracker -> tracker?.events ?: flowOf(emptyList()) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        // 手动整合结果 → toast。页面关闭期间的结果不重放（SharedFlow 无 replay）。
        viewModelScope.launch {
            chatService.episodeArchiveResults.collect { result ->
                when (result.status) {
                    me.rerere.rikkahub.service.EpisodeArchiveStatus.COMPLETED -> {
                        if (result.archivedCount > 0) {
                            _toastFlow.emit(context.getString(R.string.consolidate_success))
                        }
                    }
                    me.rerere.rikkahub.service.EpisodeArchiveStatus.PARTIAL -> {
                        if (result.errorMessage == null) {
                            _toastFlow.emit(
                                context.getString(R.string.consolidate_cancelled, result.archivedCount)
                            )
                        } else {
                            _toastFlow.emit(
                                context.getString(R.string.consolidate_failed_unknown, result.errorMessage)
                            )
                        }
                    }
                    me.rerere.rikkahub.service.EpisodeArchiveStatus.FAILED -> {
                        _toastFlow.emit(
                            context.getString(R.string.consolidate_failed_unknown, result.errorMessage ?: "")
                        )
                    }
                    me.rerere.rikkahub.service.EpisodeArchiveStatus.SKIPPED -> {
                        when (result.reasonCode) {
                            me.rerere.rikkahub.service.EpisodeArchiveReasons.NO_NEW_MESSAGES ->
                                _toastFlow.emit(context.getString(R.string.consolidate_failed_no_messages))
                            me.rerere.rikkahub.service.EpisodeArchiveReasons.INSUFFICIENT_MESSAGES ->
                                _toastFlow.emit(context.getString(R.string.consolidate_failed_insufficient))
                            me.rerere.rikkahub.service.EpisodeArchiveReasons.IN_PROGRESS ->
                                _toastFlow.emit(context.getString(R.string.consolidate_in_progress))
                            else -> result.errorMessage?.let { _toastFlow.emit(it) }
                        }
                    }
                }
            }
        }
    }

    val conversation: StateFlow<Conversation> = combine(_currentActiveId, _currentAssistantHint) { id, hint ->
        id to hint
    }.flatMapLatest { (id, hint) ->
        chatService.getConversationFlow(id, hint)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Conversation.dummy())

    /**
     * 当前会话归属助手（会话级身份唯一来源，2026-11 取消全局当前助手）。
     * 助手被删除等归属悬空场景回退主智能体/首装默认助手。
     */
    val assistant: StateFlow<Assistant> = conversation
        .combine(settingsStore.settingsFlow) { conv, s ->
            s.getAssistantByIdOrMain(conv.assistantId) ?: DEFAULT_ASSISTANTS.first()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, DEFAULT_ASSISTANTS.first())

    /**
     * 通话页面显示的「最新一条消息」（USER / ASSISTANT 取有内容的最近一条）。
     * 只取**通话开始之后**产生的消息，避免一接通就显示之前的历史对话。
     * 只取文本内容，简单净化 Markdown；过长省略。
     */
    data class CallLatestMessage(
        val role: MessageRole,
        val text: String
    )
    val callLatestMessage: StateFlow<CallLatestMessage?> = conversation
        .combine(voiceCallManager.callStartTimeMs) { conv, callStartMs ->
            if (callStartMs <= 0L) return@combine null
            // 只取通话开始时间之后产生的节点；timelineCreatedAt 是节点最早消息时间
            // 排除 skipContext 隐藏消息（如 CALL_STATE 通话状态标记），避免在通话字幕上显示。
            // 但通话真实转写（messageSource == CALL）虽也是 skipContext=true，仍需显示在字幕上。
            conv.messageNodes
                .filter {
                    it.timelineCreatedAt >= callStartMs &&
                        (!it.currentMessage.skipContext || it.currentMessage.messageSource == MessageSource.CALL)
                }
                .asReversed()
                .firstNotNullOfOrNull { node ->
                    when (node.role) {
                        MessageRole.USER, MessageRole.ASSISTANT -> {
                            val text = node.currentMessage.parts
                                .filterIsInstance<UIMessagePart.Text>()
                                .joinToString("") { it.text }
                                .trim()
                                .replace(Regex("```[\\s\\S]*?```"), "")
                                .replace(Regex("[#*_>`]+"), "")
                                .replace(Regex("\\[[^\\]]+\\]\\([^)]+\\)"), "")
                            if (text.isBlank()) null
                        else CallLatestMessage(
                            role = node.role,
                            text = text
                        )
                        }
                        else -> null
                    }
                }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * 通话页面显示的「正在听」识别文字（ASR partial 结果）。
     * 直接透传 VoiceCallManager，用于 LISTENING 状态时在气泡中实时显示用户说到哪了。
     */
    val callListeningText: StateFlow<String?> get() = voiceCallManager.listeningText

    var chatListInitialized by mutableStateOf(false)

    val conversationJob: StateFlow<Job?> = _currentActiveId
        .flatMapLatest { chatService.getGenerationJobStateFlow(it) }
        .stateIn(viewModelScope, SharingStarted.Lazily, null)

    /**
     * 立即停止当前会话的 AI 生成（同步清理状态，不依赖协程的异步 finally/invokeOnCompletion）。
     * 相比单纯 cancel conversationJob，能保证终止按钮和 isAiTyping 状态立即同步消失。
     */
    fun stopGeneration() {
        chatService.stopGeneration(_currentActiveId.value)
    }

    private val _recentlyRestoredNodeIds = MutableStateFlow<Set<Uuid>>(emptySet())
    val recentlyRestoredNodeIds: StateFlow<Set<Uuid>> = _recentlyRestoredNodeIds

    private val _toastFlow = MutableSharedFlow<String>()
    val toastFlow: SharedFlow<String> = _toastFlow.asSharedFlow()

    private val _conversationDeletedFlow = MutableSharedFlow<Conversation>()
    val conversationDeletedFlow: SharedFlow<Conversation> = _conversationDeletedFlow.asSharedFlow()

    // 发送消息后通知 UI 滚动到底部（倒序列表中 index=0 即为最新消息）。
    // 参数 animated=true 走动画滚动（正常聊天），false 直接定位（历史检索窗口切换后
    // 避免从历史位置到最新位置的长距离滚动动画）。
    private val _scrollToBottomEvent = MutableSharedFlow<Boolean>(extraBufferCapacity = 1)
    val scrollToBottomEvent: SharedFlow<Boolean> = _scrollToBottomEvent.asSharedFlow()

    fun markNodesAsRestored(nodeIds: Set<Uuid>) {
        _recentlyRestoredNodeIds.value = _recentlyRestoredNodeIds.value + nodeIds
        viewModelScope.launch {
            delay(1000)
            _recentlyRestoredNodeIds.value = _recentlyRestoredNodeIds.value - nodeIds
        }
    }

    init {
        viewModelScope.launch {
            val settings = settingsStore.settingsFlowRaw.first()
            // 主智能体 = 新建会话默认身份 + 回退查询键（2026-11 取消全局当前助手）
            val mainAssistantId = settings.getMainAssistant()?.id ?: DEFAULT_ASSISTANTS.first().id

            // 聊天页始终绑定路由会话（或回退的最新会话 / 新建会话）。
            // 历史搜索浏览只是分页窗口的展示位置，不再参与会话解析：
            // 发送目标 = 本会话，与浏览到哪条历史消息无关。
            val anchorConversation = conversationRepo.getConversationById(anchorConversationId)
            // anchor 未命中（新建会话 / 已删除会话的通知跳转）时回退该助手最新会话：
            // 回退键 = 路由助手参数 ?: 主智能体（不再读全局当前助手）
            val fallbackConversation = if (anchorConversation == null) {
                conversationRepo.getLatestConversation(anchorRouteAssistantId ?: mainAssistantId)
            } else null

            val resolution = resolveChatTarget(
                anchorId = anchorConversationId,
                routeAssistantId = anchorRouteAssistantId,
                mainAssistantId = mainAssistantId,
                anchorConversation = anchorConversation,
                fallbackConversation = fallbackConversation,
            )

            // hint 必须先于 id 写入：conversation flow 经 combine 取 (id, hint)，
            // 占位会话身份来自 hint（详见 _currentAssistantHint 注释）
            _currentAssistantHint.value = resolution.assistantId
            _currentActiveId.value = resolution.conversationId
            trackConversation(resolution.conversationId)

            initPaginationManager(resolution.assistantId)

            chatService.initializeConversation(
                conversationId = resolution.conversationId,
                // 仅 DB 未命中的新会话显式传入身份；已存在会话身份来自 DB，禁止覆盖
                targetAssistantId = if (resolution.isNewConversation) resolution.assistantId else null
            )

            // 内存节点同步 collector 必须在 loadInitial 完成之后启动（修复「重进页面丢失流式 partial」
            // 的竞态：loadInitial 以 DB 清空重建窗口，与内存同步并发共用同一 mutex 顺序不定，
            // 同步先执行则 partial 被 clear 抹掉，且 TTS 阻塞期间 conversation 流无新发射无法自动补回；
            // 先建 DB 窗口再启动同步，StateFlow 对新订阅者的首次发射即把未落库节点叠加到窗口上）
            startConversationNodeSync()

            _isConversationLoaded.value = true
        }
    }

    /**
     * 同步整个活跃会话到分页窗口。刷新一个多节点工具回合时，首节点的版本和后续
     * 工具节点都可能变化，不能只注入列表末尾的节点。
     * 同时通过前后快照差集找出被物理移除的节点（例如用户拨号通话里 AI 回复的
     * 裸 0/1 决策节点，在解析后会被删除），传给分页管理器使其从缓存窗口剔除，
     * 避免已删除节点仍显示在对话列表（退出重进后才会消失）。
     */
    private fun startConversationNodeSync() {
        var previousConversationId: Uuid? = null
        var previousNodeIds: Set<Uuid> = emptySet()
        viewModelScope.launch {
            conversation
                .map { active -> active.id to active.messageNodes }
                .distinctUntilChanged()
                .collect { (conversationId, nodes) ->
                    val currentNodeIds = nodes.mapTo(mutableSetOf()) { it.id }
                    val deletedIds = if (conversationId == previousConversationId) {
                        previousNodeIds - currentNodeIds
                    } else {
                        emptySet()
                    }
                    previousConversationId = conversationId
                    previousNodeIds = currentNodeIds
                    paginationManager?.syncConversationNodes(
                        conversationId = conversationId,
                        nodes = nodes,
                        deletedNodeIds = deletedIds
                    )
                }
        }
    }

    private fun trackConversation(id: Uuid) {
        if (activeConversationIds.add(id)) {
            chatService.addConversationReference(id)
        }
    }

    override fun onCleared() {
        super.onCleared()
        activeConversationIds.forEach { id ->
            chatService.removeConversationReference(id)
        }
        activeConversationIds.clear()
        destroyPaginationManager()
    }

    // --- 以下为业务逻辑与原有代码保留 ---

    val settings: StateFlow<Settings> =
        settingsStore.settingsFlow.stateIn(viewModelScope, SharingStarted.Lazily, Settings.dummy())

    // 搜索开关/模式按当前会话归属助手判定（2026-11 取消全局当前助手）
    val enableWebSearch = combine(conversation, settings) { conv, s ->
        val assistant = s.getAssistantByIdOrMain(conv.assistantId)
        when (assistant?.searchMode) {
            is me.rerere.rikkahub.core.data.model.AssistantSearchMode.Off -> false
            else -> true
        }
    }.stateIn(viewModelScope, SharingStarted.Lazily, false)

    val currentSearchMode = combine(conversation, settings) { conv, s ->
        val assistant = s.getAssistantByIdOrMain(conv.assistantId)
        assistant?.searchMode ?: me.rerere.rikkahub.core.data.model.AssistantSearchMode.Off
    }.stateIn(viewModelScope, SharingStarted.Lazily, me.rerere.rikkahub.core.data.model.AssistantSearchMode.Off)

    fun updateAssistantSearchMode(searchMode: me.rerere.rikkahub.core.data.model.AssistantSearchMode) {
        viewModelScope.launch {
            // 写入目标 = 当前会话归属助手（而非任何全局指针）
            val assistantId = conversation.value.assistantId
            settingsStore.update { currentSettings ->
                currentSettings.copy(
                    assistants = currentSettings.assistants.map {
                        if (it.id == assistantId) it.copy(searchMode = searchMode) else it
                    }
                )
            }
        }
    }

    // 会话助手的有效聊天模型（助手专属优先，回退全局模型）
    val currentChatModel = combine(settings, assistant) { s, a ->
        s.getEffectiveChatModel(a)
    }.stateIn(viewModelScope, SharingStarted.Lazily, null)
    val errorFlow: SharedFlow<Throwable> = chatService.errorFlow
    val generationDoneFlow: SharedFlow<Uuid> = chatService.generationDoneFlow
    val mcpManager = chatService.mcpManager

    val updateState: StateFlow<UiState<UpdateInfo>> = updateChecker.checkUpdate()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UiState.Loading)

    fun updateSettings(newSettings: Settings) {
        viewModelScope.launch {
            val oldSettings = settings.value
            checkUserAvatarDelete(oldSettings, newSettings)
            settingsStore.update(newSettings)
        }
    }

    fun updateAssistant(updatedAssistant: Assistant) {
        viewModelScope.launch {
            settingsStore.update { currentSettings ->
                currentSettings.copy(
                    assistants = currentSettings.assistants.map {
                        if (it.id == updatedAssistant.id) updatedAssistant else it
                    }
                )
            }
        }
    }

    private suspend fun checkUserAvatarDelete(oldSettings: Settings, newSettings: Settings) {
        val oldAvatar = oldSettings.displaySetting.userAvatar
        val newAvatar = newSettings.displaySetting.userAvatar
        if (oldAvatar is Avatar.Image && oldAvatar != newAvatar) {
            context.deleteChatFiles(listOf(oldAvatar.url.toUri()))
        }
    }

    fun setChatModel(assistant: Assistant, model: Model) {
        viewModelScope.launch {
            settingsStore.update { currentSettings ->
                currentSettings.copy(
                    assistants = currentSettings.assistants.map {
                        if (it.id == assistant.id) it.copy(chatModelId = model.id) else it
                    }
                )
            }
        }
    }

    // ========================================================================
    // 发送消息（文字 / 附件 / 引用；语音条见 sendVoiceMessage）
    //
    // 发送目标永远是 _currentActiveId——聊天页绑定的正常聊天会话，与分页窗口浏览到哪条历史无关。
    // 正在浏览历史窗口时先安全返回最新窗口（restoreLatestWindow：DB 重建 + 内存节点叠加，在
    // 分页管理器的同一把锁内完成），再发送；恢复失败则不发送、输入原样保留。
    // ========================================================================

    /** 同一时刻只允许一次发送在提交段内：窗口恢复期间输入框尚未清空，连续点击会被判重丢弃 */
    private val sendInFlight = AtomicBoolean(false)

    /**
     * 发送消息（fire-and-forget，供不涉及输入框内容的调用方使用，如建议 chips）。
     * 被拒绝时由本方法 toast 提示。
     */
    fun handleMessageSend(content: List<UIMessagePart>, answer: Boolean = true) {
        viewModelScope.launch {
            sendMessageInternal(content, answer)
        }
    }

    /**
     * 可等待的发送，供输入框发送按钮使用：仅在返回 [MessageSendResult.Accepted] 后才清空输入；
     * 被拒绝（通话中 / 窗口恢复失败 / 发送失败 / 重复点击）时输入原样保留。
     * 被拒绝的提示由本方法统一发出，调用方无需再 toast。
     */
    suspend fun sendMessage(
        content: List<UIMessagePart>,
        answer: Boolean = true
    ): MessageSendResult = sendMessageInternal(content, answer)

    private suspend fun sendMessageInternal(
        content: List<UIMessagePart>,
        answer: Boolean
    ): MessageSendResult {
        if (content.isEmptyInputMessage()) {
            return MessageSendResult.Rejected(MessageSendRejectReason.EMPTY_INPUT)
        }
        return withSendGuard {
            val ready = when (val preparation = prepareSend()) {
                is SendPreparation.Refused -> {
                    return@withSendGuard rejectSend(preparation.reason)
                }

                is SendPreparation.Ready -> preparation
            }

            // 引用以 Quote Part 结构落库（UI 渲染引用卡片、可点击跳转原消息）；
            // 构建上下文时由 GenerationHandler 物化为「引用{发送者}在{时间}说的内容：」文本，
            // 历史轮次不再丢失引用内容
            val assistant = settings.value.getAssistantByIdOrMain(conversation.value.assistantId)

            // 发送附件时，把附件的可点击 md 链接拼进本轮消息文本末尾，供 agent 上下文引用。
            // UI 气泡不显示这段拼接文本（渲染时忽略），仅作为 agent 可读取的结构化信息。
            val attachmentLinks = content.mapNotNull { part ->
                when (part) {
                    is UIMessagePart.Image -> "![image](${part.url})"
                    is UIMessagePart.Document -> "[${part.fileName}](${part.url})"
                    is UIMessagePart.Video -> "[video](${part.url})"
                    else -> null
                }
            }
            val processedContent = if (assistant != null || attachmentLinks.isNotEmpty()) {
                content.map { part ->
                    when (part) {
                        is UIMessagePart.Text -> {
                            var text = if (assistant != null) part.text.replaceRegexes(assistant = assistant, scope = AssistantAffectScope.USER, visual = false) else part.text
                            if (attachmentLinks.isNotEmpty()) {
                                val suffix = "\n\n" + attachmentLinks.joinToString("\n")
                                text = if (text.isBlank()) attachmentLinks.joinToString("\n") else text + suffix
                            }
                            part.copy(text = text)
                        }
                        else -> part
                    }
                }
            } else content

            dispatchSend(ready.targetId, processedContent, answer)?.let {
                return@withSendGuard rejectSend(MessageSendRejectReason.SEND_FAILED)
            }

            // —— 消息已进入 ChatService 内存快照：此后均为展示层的尽力而为，不再回头报失败 ——
            showSentMessage(ready.targetId, ready.switchedFromHistory)

            // 优化2：文字发送后也走调度器
            // 如果此时有语音 pending ASR，就等所有 ASR 完成后统一触发一次 AI（同一 turn 合并发送）
            // 如果没有 pending，就立即触发（原行为）
            if (answer) {
                maybeTriggerAIAfterAsr(ready.targetId, markPending = true)
            }
            MessageSendResult.Accepted(ready.switchedFromHistory)
        }
    }

    /**
     * 发送的提交段（前置检查 + 返回最新窗口 + 交给 ChatService）同一时刻只允许一次。
     * 历史窗口恢复需要读 DB，期间输入框尚未清空；这段窗口内到达的重复点击被判重丢弃（静默）。
     */
    private suspend fun withSendGuard(block: suspend () -> MessageSendResult): MessageSendResult {
        if (!sendInFlight.compareAndSet(false, true)) {
            return MessageSendResult.Rejected(MessageSendRejectReason.DUPLICATE)
        }
        try {
            return block()
        } finally {
            sendInFlight.set(false)
        }
    }

    /** 发送前置流程的结果 */
    private sealed interface SendPreparation {
        /** 可以发送：[targetId] 是发送目标，[switchedFromHistory] 表示发送前刚从历史窗口回到最新窗口 */
        data class Ready(
            val targetId: Uuid,
            val switchedFromHistory: Boolean
        ) : SendPreparation

        data class Refused(val reason: MessageSendRejectReason) : SendPreparation
    }

    /**
     * 发送前置流程（文字 / 语音共用）：通话限制检查 → 发送目标 = _currentActiveId →
     * 正在浏览历史时安全返回最新窗口。任何一步被拒绝都不发送消息，窗口与输入保持原样。
     */
    private suspend fun prepareSend(): SendPreparation {
        val targetId = _currentActiveId.value

        // 通话期间禁止向当前通话 AI 发送普通消息（先于窗口恢复：被拒绝时浏览窗口不发生任何变化）
        val activeCallConvId = voiceCallManager.activeCallConversationId.value
        if (activeCallConvId != null && activeCallConvId == targetId) {
            return SendPreparation.Refused(MessageSendRejectReason.IN_CALL)
        }

        trackConversation(targetId)

        // 历史窗口发送：先安全返回最新窗口，再发送。先后顺序由当前协程保证（不允许并行发起）：
        // 窗口恢复完成后新消息才会注入，避免「异步重载窗口 + 立即发送」的竞态丢节点。
        return when (val restore = restoreLatestWindow()) {
            is ChatWindowRestoreResult.Restored -> SendPreparation.Ready(
                targetId = targetId,
                switchedFromHistory = true
            )

            ChatWindowRestoreResult.AlreadyLatest -> SendPreparation.Ready(
                targetId = targetId,
                switchedFromHistory = false
            )

            is ChatWindowRestoreResult.Failed -> SendPreparation.Refused(
                MessageSendRejectReason.WINDOW_RESTORE_FAILED
            )
        }
    }

    /** 调用 ChatService.sendMessage（原有业务流程不变）；失败返回异常，不吞 CancellationException */
    private fun dispatchSend(
        targetId: Uuid,
        content: List<UIMessagePart>,
        answer: Boolean
    ): Exception? = try {
        chatService.sendMessage(
            conversationId = targetId,
            devOrigin = DevOrigin.USER_CHAT,
            content = content,
            answer = answer,
            includeSkipContextMessages = true
        )
        null
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "sendMessage failed", e)
        e
    }

    /**
     * 把刚发送的文字消息立即放进最新窗口并滚动到底部（纯展示，失败只记日志）。
     * 节点取自 ChatService 内存快照：sendMessage 同步更新内存，优先从快照取最新节点，
     * 避免 conversation StateFlow 刷新延迟拿到旧节点。
     */
    private suspend fun showSentMessage(targetId: Uuid, switchedFromHistory: Boolean) {
        runCatching {
            val serviceSnapshotNodes = chatService.getConversationFlow(targetId).value.messageNodes
            (serviceSnapshotNodes.lastOrNull { it.currentMessage.role == MessageRole.USER }
                ?: conversation.value.messageNodes.lastOrNull())?.let {
                paginationManager?.injectNewNode(it)
            }
        }.onFailure { Log.w(TAG, "inject sent node into window failed", it) }
        // 通知 UI 滚动到底部：窗口发生过切换时直接定位，避免长距离滚动动画
        _scrollToBottomEvent.tryEmit(!switchedFromHistory)
    }

    /** 发送被拒绝：统一 toast（输入内容由调用方保留） */
    private suspend fun rejectSend(
        reason: MessageSendRejectReason,
        isVoice: Boolean = false
    ): MessageSendResult {
        sendRejectMessage(reason, isVoice)?.let { _toastFlow.emit(it) }
        return MessageSendResult.Rejected(reason)
    }

    /** 发送被拒绝的用户提示；空输入 / 重复点击静默 */
    private fun sendRejectMessage(reason: MessageSendRejectReason, isVoice: Boolean): String? =
        when (reason) {
            MessageSendRejectReason.IN_CALL -> {
                val name = voiceCallManager.getActiveCallAssistantName() ?: "AI"
                if (isVoice) {
                    "正在与「$name」通话，请结束当前通话后再发送消息。"
                } else {
                    "正在与「$name」通话，请结束当前通话后再发送文字消息。"
                }
            }

            MessageSendRejectReason.WINDOW_RESTORE_FAILED ->
                context.getString(R.string.chat_window_restore_failed)

            MessageSendRejectReason.SEND_FAILED ->
                context.getString(R.string.chat_send_failed)

            MessageSendRejectReason.EMPTY_INPUT,
            MessageSendRejectReason.DUPLICATE -> null
        }

    /**
     * 发送语音消息。
     *
     * 优化2：即使有 ASR 正在进行，也允许继续发送（不阻塞输入框/录音按钮）。
     * 所有同一 turn 的 USER 消息会在**所有 pending ASR 完成后**统一触发一次 AI，
     * 保证 ASR 结果能被正确拼接到发送给模型的上下文中，避免漏转写。
     *
     * 流程：
     * 1. 语音条**立即入列**显示（answer=false，不触发 AI）。
     * 2. 后台 ASR 转文字（每条语音独立记录 pending，允许并发多条）。
     * 3. ASR 完成后，通过 audioUrl 唯一匹配更新对应 Audio Part 的 metadata；
     *    当所有 pending ASR 清空且有待触发的 USER 消息时，统一 triggerAIResponse 一次。
     *
     * @param audioUri 录音文件 Uri（file:// 形式）
     * @param durationMs 录音时长（毫秒）
     * @param preTranscribedText 录音期间已通过并行流式 ASR 拿到的文本（例如 SystemASR 实时识别结果）。
     *   传非空文本时**直接跳过** transcribeFile（省去一次云端 fallback）；传 null 则走原有 ASR 转写逻辑。
     */
    fun sendVoiceMessage(
        audioUri: Uri,
        durationMs: Long,
        preTranscribedText: String? = null,
        quotedMessages: List<QuotedMessage> = emptyList(),
        /** 语音条成功交给 ChatService 后回调（UI 据此清除引用等输入状态）；被拒绝时不回调，输入原样保留 */
        onSent: () -> Unit = {}
    ) {
        viewModelScope.launch {
            val currentSettings = settingsStore.settingsFlow.value

            // 1. 立即入列显示语音条（answer=false，暂不触发 AI）。
            // audioUrl 包含 UUID，可作为唯一匹配定位该 Audio Part。
            val audioUrl = audioUri.toString()
            val audioPart = UIMessagePart.Audio(
                url = audioUrl,
                metadata = buildJsonObject {
                    put(AudioToTextTransformer.METADATA_DURATION_MS, durationMs)
                }
            )
            // 引用以 Quote Part 结构落库（置于 Audio part 之前，UI 渲染引用卡片、可点击跳转）；
            // 构建上下文时由 GenerationHandler 物化文本，历史轮次保留
            val quoteParts = quotedMessages.map { quote ->
                UIMessagePart.Quote(
                    senderName = quote.senderName,
                    content = quote.content,
                    isUser = quote.isUser,
                    displayContent = quote.displayContent,
                    timestampText = quote.timestampText,
                    messageId = quote.messageId
                )
            }

            // 2. 前置检查 + 安全返回最新窗口 + 发送（与文字发送共用 prepareSend / dispatchSend）。
            // 正在浏览历史窗口时先回到最新窗口，新语音条才不会被 injectNewNode 的窗口保护跳过。
            var sentTargetId: Uuid? = null
            var sentNodeId: Uuid? = null
            val outcome = withSendGuard {
                val ready = when (val preparation = prepareSend()) {
                    is SendPreparation.Refused -> {
                        return@withSendGuard rejectSend(preparation.reason, isVoice = true)
                    }

                    is SendPreparation.Ready -> preparation
                }
                val targetId = ready.targetId
                dispatchSend(targetId, quoteParts + listOf(audioPart), answer = false)?.let {
                    return@withSendGuard rejectSend(MessageSendRejectReason.SEND_FAILED, isVoice = true)
                }
                sentTargetId = targetId

                // —— 语音条已入列：此后均为展示与转写的后续流程 ——
                // 定位刚插入节点的 nodeId。
                // 注意：ChatVM.conversation.value 是通过 StateFlow 异步收集的，可能还没刷新。
                // 必须从 ChatService 内部内存快照（getConversationFlow.value）同步读取最新数据。
                val serviceSnapshot = chatService.getConversationFlow(targetId).value
                val insertedNode = serviceSnapshot.messageNodes.lastOrNull { node ->
                    node.currentMessage.role == MessageRole.USER &&
                        node.currentMessage.parts.any { p -> p is UIMessagePart.Audio && p.url == audioUrl }
                }
                sentNodeId = insertedNode?.id
                // UI 注入刚入列的节点（让列表立即显示新语音条）：优先用 ChatService 快照的节点，
                // 否则回退到 ChatVM conversation 的最后一条节点。
                (insertedNode ?: conversation.value.messageNodes.lastOrNull())
                    ?.let { paginationManager?.injectNewNode(it) }
                // 通知 UI 滚动到底部：窗口发生过切换时直接定位，避免长距离滚动动画
                _scrollToBottomEvent.tryEmit(!ready.switchedFromHistory)

                MessageSendResult.Accepted(ready.switchedFromHistory)
            }
            if (outcome !is MessageSendResult.Accepted) {
                // 未发送（通话中 / 窗口恢复失败 / 发送失败 / 重复点击）：引用等输入状态由 UI 原样保留
                return@launch
            }
            onSent()

            val targetId = sentTargetId ?: return@launch
            val nodeId = sentNodeId
            if (nodeId == null) {
                // 理论上不会发生：sendMessage 不抛异常就会插入节点
                chatService.triggerAIResponse(conversationId = targetId, devOrigin = DevOrigin.USER_CHAT)
                return@launch
            }

            // 2. 加入 pending 集合，允许并发多条
            pendingASRNodeIds.add(nodeId)
            refreshVoiceTranscribingState()
            // 标记：本节点入列了，等 ASR 完成后考虑触发 AI
            // （即使 ASR 失败，这条消息也还是需要被 AI 看到，所以始终 set true）
            _hasPendingUserMessagesForAI.set(true)

            // 3. ASR 转文字（用 asrMutex 保证多条语音按发送顺序串行转写，不并发）
            // 优先级：
            //   1) 若录音期间已通过并行流式 SystemASR 拿到文本（preTranscribedText）→ 直接用，跳过网络
            //   2) 否则走"整段文件转录"：SystemASR 不支持，自动 fallback 到 EvoliaASR/OnlineASR
            val transcription: String? = if (!preTranscribedText.isNullOrBlank()) {
                Log.i(
                    TAG,
                    "sendVoiceMessage: using parallel streaming SystemASR result " +
                        "(skip transcribeFile), text='${preTranscribedText.take(50)}'"
                )
                preTranscribedText
            } else {
                val selectedAsrProvider = currentSettings.getSelectedASRProvider()
                val effectiveAsrProvider = if (selectedAsrProvider is ASRProviderSetting.SystemASR) {
                    val evoliaFallback = currentSettings.asrProviders
                        .asSequence()
                        .filterIsInstance<ASRProviderSetting.EvoliaASR>()
                        .firstOrNull()
                    val onlineFallback = currentSettings.asrProviders
                        .asSequence()
                        .filterIsInstance<ASRProviderSetting.OnlineASR>()
                        .firstOrNull { it.apiKey.isNotBlank() }
                    val fallback = evoliaFallback ?: onlineFallback
                    if (fallback != null) {
                        Log.i(
                            TAG,
                            "sendVoiceMessage: SystemASR selected, " +
                                "fallback to ${fallback.name} for file transcription"
                        )
                    } else {
                        Log.w(
                            TAG,
                            "sendVoiceMessage: SystemASR selected but no fallback " +
                                "(EvoliaASR/OnlineASR with API key) available for file transcription"
                        )
                    }
                    fallback
                } else {
                    selectedAsrProvider
                }
                if (effectiveAsrProvider != null) {
                    asrMutex.withLock {
                        try {
                            asrManager.transcribeFile(effectiveAsrProvider, context, audioUri)
                                .takeIf { it.isNotBlank() }
                        } catch (e: Exception) {
                            Log.e(TAG, "sendVoiceMessage: ASR failed", e)
                            _voiceEvents.emit(context.getString(R.string.chat_voice_asr_failed))
                            null
                        }
                    }
                } else {
                    _voiceEvents.emit(context.getString(R.string.chat_voice_no_asr_configured))
                    null
                }
            }

            // 4. 成功则写入该 Audio Part 的 metadata（按 audioUrl 精确匹配，避免并发覆盖）
            if (transcription != null) {
                chatService.mutateConversationAndSave(targetId) { current ->
                    current.copy(
                        messageNodes = current.messageNodes.map { node ->
                            val hasMatch = node.currentMessage.parts.any { p ->
                                p is UIMessagePart.Audio && p.url == audioUrl
                            }
                            if (!hasMatch) return@map node
                            val updatedMessages = node.messages.map { msg ->
                                msg.copy(
                                    parts = msg.parts.map { part ->
                                        if (part !is UIMessagePart.Audio || part.url != audioUrl) return@map part
                                        val newMetadata = buildJsonObject {
                                            put(AudioToTextTransformer.METADATA_DURATION_MS, durationMs)
                                            put(AudioToTextTransformer.METADATA_TRANSCRIPTION, transcription)
                                        }
                                        part.copy(metadata = newMetadata)
                                    }
                                )
                            }
                            node.copy(messages = updatedMessages)
                        }
                    )
                }
                // 不调用 paginationManager.loadInitial()：
                // 理由同 manualTranscribeAudio——mutation 会走 conversation StateFlow，
                // 由 syncConversationNodes 按 nodeId 局部替换并 publish，避免整页
                // Loading→空→回显 导致的闪屏（用户松手发送语音后肉眼明显能看到）。
            }

            // 5. 移除 pending；若已清空且有待触发消息，则**同步**触发一次 AI
            onASRNodeCompleted(targetId, nodeId)
        }
    }

    fun handleMessageEdit(parts: List<UIMessagePart>, messageId: Uuid) {
        if (parts.isEmptyInputMessage()) return

        viewModelScope.launch {
            val targetConv = findConversationContainingMessage(messageId) ?: return@launch
            // 消息预处理按目标会话归属助手（2026-11 取消全局当前助手）
            val assistant = settings.value.getAssistantByIdOrMain(targetConv.assistantId)
            val processedParts = if (assistant != null) {
                parts.map { part -> when (part) { is UIMessagePart.Text -> part.copy(text = part.text.replaceRegexes(assistant = assistant, scope = AssistantAffectScope.USER, visual = false)); else -> part } }
            } else parts

            if (_currentActiveId.value != targetConv.id) {
                _currentAssistantHint.value = targetConv.assistantId
                _currentActiveId.value = targetConv.id
                trackConversation(targetConv.id)
                initPaginationManager(targetConv.assistantId)
            }

            chatService.mutateConversationAndSave(targetConv.id) { current ->
                current.copy(
                    messageNodes = current.messageNodes.map { node ->
                        if (!node.messages.any { it.id == messageId }) return@map node
                        val originalMessage = node.messages.find { it.id == messageId }
                        node.copy(
                            messages = node.messages + UIMessage(
                                role = node.role,
                                parts = processedParts,
                                versionTag = originalMessage?.versionTag
                            ),
                            selectIndex = node.messages.size
                        )
                    }
                )
            }
            paginationManager?.loadInitial() // 编辑后刷新窗口
        }
    }

    fun startNewTopic() {
        if (isSyncingContext.value) return
        viewModelScope.launch {
            val assistantId = conversation.value.assistantId
            val newId = Uuid.random()
            trackConversation(newId)
            chatService.initializeConversation(newId, targetAssistantId = assistantId)
            // 新话题沿用当前会话助手：hint 先于 id 写入（占位会话身份）
            _currentAssistantHint.value = assistantId
            _currentActiveId.value = newId
            initPaginationManager(assistantId)
        }
    }

    fun deleteMessage(message: UIMessage) {
        deleteMessages(listOf(message))
    }

    fun deleteMessages(messages: List<UIMessage>) {
        if (messages.isEmpty()) return
        viewModelScope.launch {
            val messagesByConversation = linkedMapOf<Uuid, MutableSet<Uuid>>()
            messages.forEach { message ->
                val conversationId = findConversationIdContainingMessage(message.id) ?: return@forEach
                messagesByConversation.getOrPut(conversationId) { linkedSetOf() } += message.id
            }

            messagesByConversation.forEach { (conversationId, messageIds) ->
                // targetMessageIds 触发 ChatService 定向水合:老消息可能落在超出默认
                // 水合深度的空占位节点中,不水合则删除静默失败(transform 找不到目标)。
                val deletion = chatService.replaceConversationMessages(
                    conversationId,
                    targetMessageIds = messageIds
                ) { current ->
                    current.deleteMessages(messageIds).takeIf { deletion ->
                        deletion.deletedMessageIds.isNotEmpty()
                    }
                }
                // 删除后局部同步分页窗口(移除被删节点、替换更新节点),不调 loadInitial——
                // 它会把窗口重置回最新 100 条:删除老消息后列表跳到别处(与删除点割裂),
                // 且撤销恢复的内容也落在窗口外,用户感知为「撤销失败」。
                if (deletion != null) {
                    paginationManager?.syncConversationNodes(
                        conversationId,
                        deletion.conversation.messageNodes,
                        deletion.deletedNodeIds
                    )
                }
            }
        }
    }

    /**
     * 删除一条通话记录及其关联的聊天消息。
     *
     * 流程：
     * 1. 从 DB 直接删除所有归属该 callId 的消息节点（含触发轮兜底）。
     * 2. 删除 call_records 表中的通话记录。
     * 3. 同步更新内存中的会话对象，移除已删除节点。
     * 4. 刷新分页窗口，让 UI 重新从 DB 加载。
     */
    fun deleteCallRecord(record: CallRecordEntity) {
        viewModelScope.launch {
            val conversationId = runCatching { Uuid.parse(record.conversationId) }.getOrNull()
                ?: return@launch
            val callId = record.id

            // 1. DB 层删除通话关联消息（callId 精确匹配 + 未接通触发轮时间窗口兜底）
            conversationRepo.deleteCallMessages(
                conversationId = record.conversationId,
                callId = callId,
                callCreateTime = record.createTime
            )

            // 2. 删除通话记录
            callRecordRepository.deleteById(callId)

            // 3. 同步内存会话：移除已被删除的通话节点
            //    （判定与 DB 删除共用 isCallRelatedMessageForDelete，含旧版无 callId 的决策指令兜底，
            //    避免 syncMessages 全量回写时把 DB 已删的决策消息复活）
            chatService.mutateConversationAndSave(conversationId) { current ->
                val filteredNodes = current.messageNodes.filterNot { node ->
                    if (node.messages.isEmpty()) return@filterNot false
                    ConversationRepository.isCallRelatedMessageForDelete(
                        node.currentMessage, callId, record.createTime
                    )
                }
                current.copy(messageNodes = filteredNodes)
            }

            // 4. 刷新分页
            paginationManager?.loadInitial()
        }
    }

    private suspend fun findConversationIdContainingMessage(messageId: Uuid): Uuid? {
        val active = conversation.value
        if (active.getMessageNodeByMessageId(messageId) != null) return active.id
        return conversationRepo.chatMessageDAO
            .getConversationIdByMessageId(messageId.toString())
            ?.let(Uuid::parse)
    }

    private suspend fun findConversationContainingMessage(messageId: Uuid): Conversation? {
        val conversationId = findConversationIdContainingMessage(messageId) ?: return null
        return if (conversation.value.id == conversationId) {
            conversation.value
        } else {
            conversationRepo.getConversationById(conversationId)
        }
    }

    fun canPreserveVersionHistory(message: UIMessage): Boolean {
        val currentMessages = conversation.value.messageNodes.mapNotNull { node ->
            node.messages.getOrNull(node.selectIndex) ?: node.messages.lastOrNull()
        }
        val index = currentMessages.indexOfFirst { it.id == message.id }
        if (index == -1) return false
        val lastUserIndex = currentMessages.subList(0, index + 1).indexOfLast { it.role == me.rerere.ai.core.MessageRole.USER }
        val turnStart = if (lastUserIndex >= 0) lastUserIndex else 0
        val turnEnd = currentMessages.subList(index, currentMessages.size).indexOfFirst { it.role == me.rerere.ai.core.MessageRole.USER }.let { if (it == -1) currentMessages.size else index + it }
        // 微信模式分句会把同一个 turn 拆成多个 MessageNode；版本分支逻辑只能在单个节点内追加 version。
        // 当 turn 内 Assistant/TOOL 节点超过 1 个时，无法仅通过"在同一节点里追加新 message version"完成 regenerate，
        // 必须走整 turn 删除 + 重生成（与 ToolCall 场景一致）。
        val assistantNodeCountInTurn = currentMessages.subList(turnStart, turnEnd).count {
            it.role == me.rerere.ai.core.MessageRole.ASSISTANT || it.role == me.rerere.ai.core.MessageRole.TOOL
        }
        if (assistantNodeCountInTurn > 1) return false
        for (i in turnStart until turnEnd) { if (currentMessages[i].parts.any { it is UIMessagePart.ToolCall || it is UIMessagePart.ToolResult }) return false }
        return true
    }

    fun regenerateAtMessage(message: UIMessage, regenerateAssistantMsg: Boolean = true, forceWipe: Boolean = false, requirement: String? = null) {
        viewModelScope.launch {
            val targetConv = findConversationContainingMessage(message.id) ?: return@launch

            if (_currentActiveId.value != targetConv.id) {
                _currentAssistantHint.value = targetConv.assistantId
                _currentActiveId.value = targetConv.id
                trackConversation(targetConv.id)
                initPaginationManager(targetConv.assistantId)
            }

            chatService.regenerateAtMessage(
                conversationId = targetConv.id,
                message = message,
                regenerateAssistantMsg = regenerateAssistantMsg,
                forceWipe = forceWipe,
                requirement = requirement,
                includeSkipContextMessages = true // ✨ 设置为 true
            )
            paginationManager?.loadInitial() // 重置窗口
        }
    }

    fun deleteConversation(conversation: Conversation) {
        chatService.deleteConversation(conversation)
        viewModelScope.launch {
            _conversationDeletedFlow.emit(conversation)
        }
    }
    fun undoDeleteConversation(conversationId: Uuid) { chatService.undoDeleteConversation(conversationId) }

    /**
     * 针对指定会话强制执行记忆整合 (L2 episode Archiving)。
     * 执行载体为 ChatService 进程内协程（替代原 WorkManager Worker 路径）：
     * 遮罩、取消、断点续归统一由 ChatService 管理；退出页面任务继续跑，
     * 重进后遮罩以 ChatService 状态自动恢复；取消保留已归档进度。
     */
    fun consolidateConversation(conversation: Conversation) {
        viewModelScope.launch {
            val started = chatService.startManualEpisodeArchive(conversation.id)
            if (!started) {
                _toastFlow.emit(context.getString(R.string.consolidate_in_progress))
            }
        }
    }

    /** 取消当前进行中的整合（遮罩取消按钮入口）。通常至多一个归档在跑。 */
    fun cancelConsolidation() {
        val activeId = chatService.episodeArchiveProgress.value.keys.firstOrNull() ?: return
        chatService.cancelManualEpisodeArchive(activeId)
    }

    fun updateConversation(newConversation: Conversation) {
        viewModelScope.launch {
            chatService.mutateConversationAndSave(newConversation.id) { current ->
                current.copy(enabledModeIds = newConversation.enabledModeIds)
            }
        }
    }

    fun restoreConversation(backup: Conversation) {
        viewModelScope.launch {
            val restored = chatService.mutateConversationAndSave(backup.id) { current ->
                current.restoreMessagesFrom(backup)
            }
            // 撤销恢复后局部同步窗口,把被删的节点放回原位置(不 loadInitial 重置窗口)
            if (restored != null) {
                paginationManager?.syncConversationNodes(backup.id, restored.messageNodes)
            }
        }
    }

    fun updateMessageNodeInAnyConversation(newNode: MessageNode) {
        viewModelScope.launch {
            chatService.mutateConversationAndSave(newNode.conversationId) { current ->
                if (current.messageNodes.none { it.id == newNode.id }) {
                    current
                } else {
                    current.copy(
                        messageNodes = current.messageNodes.map { node ->
                            if (node.id == newNode.id) newNode else node
                        }
                    )
                }
            }
        }
    }

    fun deleteFile(uri: Uri) { appScope.launch { context.deleteChatFiles(listOf(uri)) } }
    suspend fun refreshContext(): ChatService.ContextRefreshResult { return chatService.summarizeAndRefresh(_currentActiveId.value) }

    fun addFavorite(messages: List<UIMessage>, assistant: Assistant, userNickname: String) {
        viewModelScope.launch {
            try {
                val favorite = FavoriteEntity(
                    type = if (messages.size > 1) 1 else 0,
                    content = me.rerere.rikkahub.common.JsonInstant.encodeToString(messages),
                    senderName = if (messages.first().role == me.rerere.ai.core.MessageRole.USER) userNickname else assistant.name,
                    agentName = assistant.name,
                    userNickname = userNickname,
                    messageTime = messages.first().createdAt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()
                )
                favoriteRepo.addFavorite(favorite)
                _toastFlow.emit(context.getString(R.string.favorites_add_success))
            } catch (e: Exception) { _toastFlow.emit(context.getString(R.string.favorites_add_failed)) }
        }
    }

    private fun getDateLabel(date: LocalDate): String {
        val today = LocalDate.now()
        val yesterday = today.minusDays(1)
        return when (date) { today -> context.getString(R.string.chat_page_today); yesterday -> context.getString(R.string.chat_page_yesterday); else -> date.toLocalString(date.year != today.year) }
    }
}

/** 聊天页目标解析结果：目标会话 id、会话助手 id、是否需要新建会话 */
internal data class ChatTargetResolution(
    val conversationId: Uuid,
    val assistantId: Uuid,
    val isNewConversation: Boolean,
)

/**
 * 聊天页目标会话与身份解析（纯函数，可单测；2026-11 取消全局当前助手）。
 * 优先级：DB 命中的会话（身份取其自身 assistantId，禁止覆盖）→ 回退最新会话 →
 * 全部未命中时新建会话（身份 = 路由助手参数 ?: 主智能体）。
 */
internal fun resolveChatTarget(
    anchorId: Uuid,
    routeAssistantId: Uuid?,
    mainAssistantId: Uuid,
    anchorConversation: Conversation?,
    fallbackConversation: Conversation?,
): ChatTargetResolution {
    val hitConversation = anchorConversation ?: fallbackConversation
    val isNewConversation = hitConversation == null
    val assistantId = hitConversation?.assistantId
        ?: routeAssistantId
        ?: mainAssistantId
    val conversationId = hitConversation?.id ?: anchorId
    return ChatTargetResolution(
        conversationId = conversationId,
        assistantId = assistantId,
        isNewConversation = isNewConversation,
    )
}

/**
 * 聊天页的消息浏览窗口：只描述分页窗口展示的是时间线哪一段，与发送目标无关。
 *
 * - [Latest]：最新消息窗口。
 * - [History]：以某条消息定位出的历史窗口（[jump] 定位请求；[fromSearch] 区分搜索命中与引用卡片跳转，
 *   只影响 UI 呈现：标题与返回键行为）。
 */
sealed interface ChatBrowseWindow {
    data object Latest : ChatBrowseWindow

    data class History(
        val jump: MessageJumpRequest,
        val fromSearch: Boolean
    ) : ChatBrowseWindow
}

/**
 * 浏览窗口 = 分页管理器的窗口模式 + 定位请求（纯函数，可单测）。
 * 管理器回到 LATEST（发送 / 返回键 / 编辑 / 重生成 / 清空会话等任何重载路径）时自动退出历史浏览，
 * 残留的定位请求不再生效；管理器处于 HISTORY 但没有定位请求时按 Latest 处理。
 */
internal fun resolveBrowseWindow(
    mode: ChatWindowMode,
    history: ChatBrowseWindow.History?
): ChatBrowseWindow =
    if (mode == ChatWindowMode.HISTORY && history != null) {
        history
    } else {
        ChatBrowseWindow.Latest
    }

/** 发送消息的结果：仅在 [Accepted] 时消息才真正进入了会话 */
sealed interface MessageSendResult {
    /**
     * 已发送（消息已进入 ChatService 会话内存快照）。
     * [switchedFromHistory] 为 true 表示发送前刚从历史窗口回到了最新窗口（滚动定位不走动画）。
     */
    data class Accepted(val switchedFromHistory: Boolean) : MessageSendResult

    /** 未发送。调用方必须保留输入内容；提示由 ChatVM 统一发出 */
    data class Rejected(val reason: MessageSendRejectReason) : MessageSendResult
}

enum class MessageSendRejectReason {
    /** 输入为空（静默） */
    EMPTY_INPUT,

    /** 同一时刻已有一次发送在提交中（静默；防止窗口恢复期间连续点击重复发送） */
    DUPLICATE,

    /** 正在与该 AI 通话 */
    IN_CALL,

    /** 从历史窗口返回最新窗口失败（窗口仍是历史窗口） */
    WINDOW_RESTORE_FAILED,

    /** ChatService.sendMessage 抛出异常 */
    SEND_FAILED
}
