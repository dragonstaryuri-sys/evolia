package me.rerere.rikkahub.ui.hooks

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.tts.model.PlaybackState
import me.rerere.rikkahub.data.ai.TtsVoiceResolver
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.datastore.getEffectiveDisplaySetting
import me.rerere.rikkahub.data.datastore.getSelectedTTSProvider
import me.rerere.rikkahub.data.datastore.isMuteTime
import java.util.concurrent.atomic.AtomicBoolean
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.tts.TtsTextPreprocessor
import me.rerere.rikkahub.tts.TtsStreamingTextProcessor
import me.rerere.tts.model.TTSVoice
import me.rerere.tts.provider.TTSManager
import me.rerere.tts.provider.TTSProviderSetting
import me.rerere.tts.provider.providers.MiniMaxSimpleVoice
import me.rerere.tts.controller.TtsController
import org.koin.compose.koinInject
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import kotlin.uuid.Uuid

private const val TAG = "TTS"

/**
 * Composable function to remember and manage custom TTS state.
 * Now backed by a Koin singleton, so the TTS controller persists across page navigation
 * and survives background/foreground transitions.
 */
@Composable
fun rememberCustomTtsState(): CustomTtsState {
    return koinInject()
}

/**
 * Interface defining the public API of our custom TTS state holder.
 */
interface CustomTtsState {
    /** Flow indicating if the TTS provider is available and ready. */
    val isAvailable: StateFlow<Boolean>

    /** Flow indicating if the TTS is currently speaking. */
    val isSpeaking: StateFlow<Boolean>

    /** Flow holding any error message. */
    val error: StateFlow<String?>

    /** Flow indicating current chunk being processed (index) */
    val currentChunk: StateFlow<Int>

    /** Flow indicating total chunks in queue */
    val totalChunks: StateFlow<Int>

    /** Unified playback state (status, position, duration, speed, etc.) */
    val playbackState: StateFlow<PlaybackState>

    /**
     * Speaks the given text using the selected TTS provider.
     * Long texts will be automatically chunked and queued.
     */
    fun speak(text: String, flushCalled: Boolean = true, overrideSetting: TTSProviderSetting? = null)

    /** Stops the current speech and clears the queue. */
    fun stop()

    /** Pauses the current playback. */
    fun pause()

    /** Resumes the paused playback. */
    fun resume()

    /** Skips to the next chunk in the queue. */
    fun skipNext()

    /** Fast forward current playback by [ms]. */
    fun fastForward(ms: Long = 5_000)

    /** Set playback [speed]. */
    fun setSpeed(speed: Float)

    /** Get available voices for a provider. */
    suspend fun getVoices(providerSetting: TTSProviderSetting): List<TTSVoice>

    /** MiMo TTS 专用：从官方 API 获取包含 "tts" 的模型列表 */
    suspend fun listMimoModels(providerSetting: TTSProviderSetting.Mimo): List<String>

    // ================== MiniMax 音色设计 & 复刻 专用接口 ==================

    /** MiniMax 专用：上传音频文件（purpose = voice_clone / prompt_audio）*/
    suspend fun miniMaxUploadFile(
        providerSetting: TTSProviderSetting.MiniMax,
        file: java.io.File,
        purpose: String
    ): Long

    /** MiniMax 专用：音色设计，返回 Pair(voice_id, trial_audio_hex) */
    suspend fun miniMaxVoiceDesign(
        providerSetting: TTSProviderSetting.MiniMax
    ): Pair<String, String>

    /** MiniMax 专用：音色复刻，返回试听音频 URL（如有） */
    suspend fun miniMaxVoiceClone(
        providerSetting: TTSProviderSetting.MiniMax
    ): String

    /** MiniMax 专用：校验自定义 voice_id 格式 */
    fun miniMaxValidateVoiceId(voiceId: String): Result<Unit>

    /** MiniMax 专用：拉取用户账号下已有的【音色设计】音色列表（voice_generation，需先激活才会显示） */
    suspend fun miniMaxListVoiceGeneration(providerSetting: TTSProviderSetting.MiniMax): List<MiniMaxSimpleVoice>

    /** MiniMax 专用：拉取用户账号下已有的【音色复刻】音色列表（voice_cloning，需先激活才会显示） */
    suspend fun miniMaxListVoiceCloning(providerSetting: TTSProviderSetting.MiniMax): List<MiniMaxSimpleVoice>

    /**
     * 开始为指定会话自动朗读。
     * 在单例自己的协程作用域中运行，不依赖 UI 生命周期。
     * 即使退出对话页面或应用切到后台，朗读会持续到 AI 生成结束。
     * 切换到新会话时会自动取消旧会话的自动朗读。
     */
    fun startAutoRead(conversationId: Uuid, chatService: ChatService)

    /** 停止自动朗读监听。 */
    fun stopAutoRead()

    /**
     * 进入通话时暂停自动朗读：立即停掉当前正在播的句子，并且 [startAutoRead] 的 collect 循环
     * 会暂停消费新的 assistant 消息（但不推进 lastProcessed* 指针，恢复后从断点继续，不漏读）。
     * 允许重复调用（幂等）。
     */
    fun pauseAutoReadForCall()

    /** 通话结束后恢复自动朗读消费。允许重复调用（幂等）。 */
    fun resumeAutoReadAfterCall()

    /** Cleanup resources. */
    fun cleanup()
}

/**
 * Koin singleton implementation of CustomTtsState.
 * Lives for the entire app process, decoupled from any Composable / ViewModel lifecycle.
 */
class CustomTtsStateImpl(
    private val context: Context,
    private val settingsStore: SettingsStore
) : CustomTtsState, KoinComponent {

    private val ttsManager by inject<TTSManager>()
    private val controller by lazy { TtsController(context, ttsManager) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // --- 自动朗读状态 ---
    private var autoReadJob: Job? = null
    private val autoReadMutex = Mutex()
    private var lastProcessedMessageId: Uuid? = null
    private var lastProcessedIndex = 0
    // 流式安全分句状态：每条消息一个实例，保存「已确认安全提交」的游标与 pending 文本。
    // 切换消息 / 重新生成 / 停止朗读时重建或重置，不同消息之间不共享 pending 内容。
    private var streamProcessor: TtsStreamingTextProcessor? = null
    // 记录最后一次检测到生成任务活跃的时间戳。
    // 用于区分"打开已有会话时的历史 assistant 消息"（应跳过）和
    // "新生成但 collect 时 job 已恰好变 null 的 assistant 消息"（应朗读）。
    private var lastJobActiveTimeMs: Long = 0L
    // 通话期间挂起自动朗读消费（true 时 startAutoRead 不推进指针、不调用 speak）
    private val autoReadPaused = AtomicBoolean(false)
    // 当前自动朗读会话归属的助手 ID：驱动统一语音选择（Agent 专属音色）
    private val activeAssistantIdFlow = MutableStateFlow<Uuid?>(null)

    override val isAvailable: StateFlow<Boolean> get() = controller.isAvailable
    override val isSpeaking: StateFlow<Boolean> get() = controller.isSpeaking
    override val error: StateFlow<String?> get() = controller.error
    override val currentChunk: StateFlow<Int> get() = controller.currentChunk
    override val totalChunks: StateFlow<Int> get() = controller.totalChunks
    override val playbackState: StateFlow<PlaybackState> get() = controller.playbackState

    init {
        // 监听 settings / 当前会话助手变化，统一语音选择后更新 TTS provider（AGENTS.md 12.5）
        scope.launch {
            combine(settingsStore.settingsFlow, activeAssistantIdFlow) { settings, assistantId ->
                val assistant = assistantId?.let { settings.getAssistantById(it) }
                TtsVoiceResolver.resolveForAssistant(settings, assistant)
            }.collect { resolution ->
                resolution.fallbackNotice?.let { Log.w(TAG, "[AutoRead] TTS 音色回退: $it") }
                controller.setProvider(resolution.providerSetting)
            }
        }
    }

    override fun speak(text: String, flushCalled: Boolean, overrideSetting: TTSProviderSetting?) {
        Log.d(TAG, "[Speak] Raw input: \"$text\"")

        // 统一预处理：用户规则 + Emoji + Markdown 剥壳 + 机器信息过滤（URL/路径/UUID/文件名）+ 收尾清理。
        // 自动朗读与手动朗读共用本入口，保证清洗规则一致；清洗后为空则跳过合成。
        val displaySetting = settingsStore.settingsFlow.value.displaySetting
        val processed = TtsTextPreprocessor.preprocess(
            text,
            TtsTextPreprocessor.Config(
                filterRules = displaySetting.ttsTextFilterRules,
                filterEmojis = displaySetting.filterEmojis
            )
        )

        if (processed.isBlank()) {
            Log.d(TAG, "[Speak] Text fully filtered, nothing to speak")
            return
        }

        if (overrideSetting != null) {
            Log.d(TAG, "[Speak] Speaking with override: \"$processed\"")
            controller.speakWithProvider(processed, overrideSetting, flushCalled)
        } else {
            Log.d(TAG, "[Speak] Speaking: \"$processed\"")
            controller.speak(processed, flushCalled)
        }
    }

    override fun stop() {
        controller.stop()
    }

    override fun pause() {
        controller.pause()
    }

    override fun resume() {
        controller.resume()
    }

    override fun skipNext() {
        controller.skipNext()
    }

    override fun fastForward(ms: Long) {
        controller.fastForward(ms)
    }

    override fun setSpeed(speed: Float) {
        controller.setSpeed(speed)
    }

    override suspend fun getVoices(providerSetting: TTSProviderSetting): List<TTSVoice> {
        return ttsManager.getVoices(providerSetting)
    }

    override suspend fun listMimoModels(providerSetting: TTSProviderSetting.Mimo): List<String> {
        return ttsManager.listMimoModels(providerSetting)
    }

    // ================== MiniMax 音色设计 & 复刻 接口实现 ==================

    override suspend fun miniMaxUploadFile(
        providerSetting: TTSProviderSetting.MiniMax,
        file: java.io.File,
        purpose: String
    ): Long {
        return ttsManager.miniMaxUploadFile(providerSetting, file, purpose)
    }

    override suspend fun miniMaxVoiceDesign(
        providerSetting: TTSProviderSetting.MiniMax
    ): Pair<String, String> {
        return ttsManager.miniMaxVoiceDesign(providerSetting)
    }

    override suspend fun miniMaxVoiceClone(
        providerSetting: TTSProviderSetting.MiniMax
    ): String {
        return ttsManager.miniMaxVoiceClone(providerSetting)
    }

    override fun miniMaxValidateVoiceId(voiceId: String): Result<Unit> {
        return ttsManager.miniMaxValidateVoiceId(voiceId)
    }

    override suspend fun miniMaxListVoiceGeneration(
        providerSetting: TTSProviderSetting.MiniMax
    ): List<MiniMaxSimpleVoice> {
        return ttsManager.miniMaxListVoiceGeneration(providerSetting)
    }

    override suspend fun miniMaxListVoiceCloning(
        providerSetting: TTSProviderSetting.MiniMax
    ): List<MiniMaxSimpleVoice> {
        return ttsManager.miniMaxListVoiceCloning(providerSetting)
    }

    override fun startAutoRead(conversationId: Uuid, chatService: ChatService) {
        // 取消之前的自动朗读
        autoReadJob?.cancel()
        lastProcessedMessageId = null
        lastProcessedIndex = 0
        streamProcessor = null
        lastJobActiveTimeMs = 0L

        val convFlow = chatService.getConversationFlow(conversationId)
        val jobFlow = chatService.getGenerationJobStateFlow(conversationId)
        // 微信模式下强制不自动朗读（不管 autoPlayTts 开关状态）
        val autoPlayFlow = combine(settingsStore.settingsFlow, convFlow) { settings, conv ->
            val assistant = settings.getAssistantById(conv.assistantId)
            val wechatMode = settings.getEffectiveDisplaySetting(assistant).wechatMode
            settings.autoPlayTts && !wechatMode
        }

        autoReadJob = scope.launch {
            combine(convFlow, jobFlow, autoPlayFlow) { conv, job, autoPlay ->
                Triple(conv, job, autoPlay)
            }.collect { (conv, job, autoPlay) ->
                // 跟随当前会话助手，驱动统一语音选择（Agent 专属音色）
                activeAssistantIdFlow.value = conv.assistantId
                // 每次 AI 准备说下一句话之前，都先看一眼 settings 里的时间
                if (settingsStore.settingsFlow.value.isMuteTime()) {
                    Log.i(TAG, "[AutoRead] 当前处于静音时段，已跳过播放")
                    return@collect // 发现是静音时间，直接 return，不执行下面的 speak
                }
                // 通话中：暂停自动朗读消费，但不推进 lastProcessed* 指针
                // 挂断恢复后，从通话开始前的断点继续朗读，保证不漏读也不重复读
                // 该分支必须保持静默跳过（不推进指针），但打日志便于诊断 resume 遗漏导致的永久失效
                if (autoReadPaused.get()) {
                    Log.i(TAG, "[AutoRead] PAUSED by voice call, skip consumption (if this persists, resume is missing)")
                    return@collect
                }

                // 记录生成任务活跃时间，用于后续判断 assistant 消息是否为新生成的
                if (job != null) {
                    lastJobActiveTimeMs = System.currentTimeMillis()
                }

                val lastMsg = conv.currentMessages.lastOrNull()
                Log.d(
                    TAG,
                    "[AutoRead] collect: job=${job != null}, autoPlay=$autoPlay, " +
                        "lastRole=${lastMsg?.role}, lastProcessedId=$lastProcessedMessageId, " +
                        "lastProcessedIndex=$lastProcessedIndex, jobActiveMs=$lastJobActiveTimeMs"
                )

                if (!autoPlay) {
                    controller.stop()
                    if (lastMsg?.role == MessageRole.ASSISTANT) {
                        val rawContent = lastMsg.parts.filterIsInstance<UIMessagePart.Text>()
                            .joinToString("\n") { it.text }
                        lastProcessedMessageId = lastMsg.id
                        lastProcessedIndex = rawContent.length
                        streamProcessor = TtsStreamingTextProcessor().also { it.reset(rawContent.length) }
                    } else {
                        lastProcessedMessageId = null
                        lastProcessedIndex = 0
                        streamProcessor = null
                    }
                    return@collect
                }

                if (lastMsg?.role == MessageRole.ASSISTANT) {
                    val rawContent = lastMsg.parts.filterIsInstance<UIMessagePart.Text>()
                        .joinToString("\n") { it.text }

                    if (lastProcessedMessageId != lastMsg.id) {
                        // 10 秒内有生成活动则认为这条 assistant 消息是新生成的，
                        // 即使 collect 时 job 已恰好变 null（Flow 异步时序竞争）也不跳过。
                        val recentlyGenerating = lastJobActiveTimeMs > 0L &&
                            System.currentTimeMillis() - lastJobActiveTimeMs < 10_000
                        if (lastProcessedMessageId == null && job == null && !recentlyGenerating) {
                            Log.i(TAG, "[AutoRead] SKIP opening message (treated as history): id=${lastMsg.id}")
                            lastProcessedMessageId = lastMsg.id
                            lastProcessedIndex = rawContent.length
                            streamProcessor = TtsStreamingTextProcessor().also { it.reset(rawContent.length) }
                        } else {
                            Log.i(TAG, "[AutoRead] NEW message detected: id=${lastMsg.id}, recentlyGenerating=$recentlyGenerating")
                            lastProcessedMessageId = lastMsg.id
                            lastProcessedIndex = 0
                            streamProcessor = TtsStreamingTextProcessor()
                        }
                    }

                    val processor = streamProcessor ?: TtsStreamingTextProcessor().also { streamProcessor = it }

                    // Token-aware 安全分句：URL / 文件名 / 路径 / 版本号内部的标点不提交，
                    // 流式末尾的不完整 Token（如 https://exam）留在 pending 等下一轮更新。
                    val sentences = processor.process(rawContent, generationDone = job == null)
                    for (sentence in sentences) {
                        Log.d(TAG, "[AutoRead] SPEAK sentence: \"${sentence.take(30)}\"")
                        scope.launch {
                            autoReadMutex.withLock {
                                speak(sentence, flushCalled = false)
                            }
                        }
                    }
                    lastProcessedIndex = processor.committedIndex

                    // 生成结束：对剩余 pending 做最终判断并 Flush（speak 内部仍会完整清洗）。
                    if (job == null) {
                        val remaining = processor.flush(rawContent)
                        if (remaining.isNotEmpty()) {
                            Log.d(TAG, "[AutoRead] SPEAK remaining: \"${remaining.take(30)}\"")
                            scope.launch {
                                autoReadMutex.withLock {
                                    speak(remaining, flushCalled = false)
                                }
                            }
                        }
                        lastProcessedIndex = rawContent.length
                    }
                } else {
                    lastProcessedMessageId = null
                    lastProcessedIndex = 0
                    streamProcessor = null
                }
            }
        }
    }

    override fun stopAutoRead() {
        autoReadJob?.cancel()
        autoReadJob = null
        lastProcessedMessageId = null
        lastProcessedIndex = 0
        streamProcessor = null
        lastJobActiveTimeMs = 0L
    }

    override fun pauseAutoReadForCall() {
        val wasPaused = autoReadPaused.getAndSet(true)
        if (!wasPaused) {
            // 立刻停掉自动朗读正在播的这句话，防止和通话 TTS 重叠
            scope.launch { autoReadMutex.withLock { controller.stop() } }
            Log.d(TAG, "[AutoRead] PAUSED by voice call")
        }
    }

    override fun resumeAutoReadAfterCall() {
        if (autoReadPaused.getAndSet(false)) {
            Log.d(TAG, "[AutoRead] RESUMED after voice call")
        }
    }

    override fun cleanup() {
        autoReadJob?.cancel()
        controller.dispose()
    }
}
