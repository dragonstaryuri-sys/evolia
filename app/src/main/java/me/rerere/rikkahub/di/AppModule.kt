package me.rerere.rikkahub.di


import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import kotlinx.serialization.json.Json
import me.rerere.asr.provider.ASRManager
import me.rerere.highlight.Highlighter
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.ai.AILoggingManager
import me.rerere.rikkahub.data.ai.tools.LocalTools
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.service.TemporaryChatSessionRegistry
import me.rerere.rikkahub.service.RadioAudioCleanupWorker
import me.rerere.rikkahub.service.BackupWorker
import me.rerere.rikkahub.utils.EmojiData
import me.rerere.rikkahub.utils.EmojiUtils
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.service.AgentTaskScheduler
import me.rerere.rikkahub.service.DiaryWorker
import me.rerere.rikkahub.service.DiarySchedulerWorker
import me.rerere.rikkahub.service.AgentTaskWorker
import me.rerere.rikkahub.service.MemoryConsolidationWorker
import me.rerere.rikkahub.service.voice.VoiceCallManager
import me.rerere.rikkahub.utils.UpdateChecker
import me.rerere.rikkahub.ui.hooks.CustomTtsState
import me.rerere.rikkahub.ui.hooks.CustomTtsStateImpl
import me.rerere.tts.controller.TtsController
import me.rerere.tts.provider.TTSManager
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.workmanager.dsl.workerOf
import org.koin.core.module.dsl.singleOf
import org.koin.dsl.module

val appModule = module {
    single<Json> { JsonInstant }

    single {
        Highlighter(get())
    }

    single {
        LocalTools(
            context = get(),
            scheduleRepository = get(),
            settingsStore = get(),
            secretKeyManager = get(),
            agentTaskRepository = get(),
            agentTaskScheduler = get(),
            extendedStateRepo = get(),
            milestoneRepo = get(),
            monitorTaskRepo = get(),
            userDeviceStateRepo = get(),
            okHttpClient = get(),
            providerManager = get(),
            genMediaRepository = get(),
            profileHistoryRepo = get(),
            appLockRepository = get(),
            plannerFacade = get(),
            printTaskManager = get(),
            islandWidgetController = get(),
        )
    }

    single {
        UpdateChecker(get())
    }

    single {
        AppScope()
    }

    single<EmojiData> {
        EmojiUtils.loadEmoji(get())
    }

    single {
        TTSManager(get())
    }

    // UI 朗读用的 TTS 状态（单例，生命周期与进程一致，不随页面销毁）
    single<CustomTtsState> {
        CustomTtsStateImpl(
            context = get(),
            settingsStore = get()
        )
    }

    single {
        AILoggingManager()
    }

    single {
        AgentTaskScheduler(context = get())
    }

    // 通话专用 TTS 控制器（独立实例，避免与 UI 朗读的 TtsController 互相干扰）
    // 使用 USAGE_VOICE_COMMUNICATION 让 ExoPlayer 走 STREAM_VOICE_CALL，
    // 这样通话模式下系统音量键（默认调 STREAM_VOICE_CALL）与 TTS 播放流一致。
    single {
        TtsController(
            context = get(),
            ttsManager = get(),
            audioAttributes = AudioAttributes.Builder()
                .setUsage(C.USAGE_VOICE_COMMUNICATION)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build()
        )
    }

    single {
        ASRManager()
    }

    single {
        VoiceCallManager(
            context = get(),
            chatService = get(),
            ttsController = get(),
            asrManager = get(),
            settingsStore = get(),
            customTtsState = get(),
            callRecordRepository = get()
        )
    }

    // 语音唤醒词模型管理器（KWS 模型下载与管理）
    single {
        me.rerere.rikkahub.service.voice.WakeWordModelManager(
            context = get(),
            okHttpClient = get()
        )
    }

    // SenseVoice 本地 ASR 模型管理器（model.int8.onnx + tokens.txt 下载与管理）
    single {
        me.rerere.rikkahub.service.voice.SenseVoiceModelManager(
            context = get(),
            okHttpClient = get()
        )
    }

    single {
        me.rerere.rikkahub.service.voice.VoiceMessagePlayer(get(), get())
    }

    single {
        me.rerere.rikkahub.data.print.PrinterManager(
            context = get(),
            settingsStore = get(),
        )
    }

    single {
        me.rerere.rikkahub.data.print.PrintTaskManager(
            context = get(),
            printerManager = get(),
            settingsStore = get(),
            appScope = get(),
        )
    }

    singleOf(::TemporaryChatSessionRegistry)
    singleOf(::ChatService)

    // 未读消息外部通知 + 应用图标角标（唯一数据源：chat_unread_messages）
    single {
        me.rerere.rikkahub.service.notification.AiUnreadNotificationManager(
            context = androidContext(),
            appScope = get(),
            settingsStore = get(),
            conversationRepository = get(),
        )
    }

    // ===== 通用后台任务机制 =====
    single {
        me.rerere.rikkahub.data.backgroundtask.RadioAudioGenerationExecutor(
            context = get(),
            radioService = get(),
            audioGenerator = get(),
            settingsStore = get(),
            backgroundTaskRepository = get(),
        )
    }
    single {
        me.rerere.rikkahub.data.backgroundtask.BackgroundTaskManager(
            context = get(),
            backgroundTaskRepository = get(),
            appScope = get<AppScope>(),
            radioAudioExecutor = get(),
        )
    }

    // ===== 小机电台（Radio）=====
    single {
        me.rerere.rikkahub.data.radio.RadioAudioGenerator(
            context = get(),
            ttsManager = get()
        )
    }
    single {
        me.rerere.rikkahub.data.radio.RadioRepository(
            channelDao = get(),
            episodeDao = get(),
            assetDao = get(),
            deletionLogDao = get()
        )
    }
    // 统一媒体播放控制器（电台 + 通话录音共用；实现 RadioPlaybackHook 联动播放队列）
    single {
        me.rerere.rikkahub.service.media.MediaPlaybackController(context = get())
    }
    single {
        me.rerere.rikkahub.data.radio.RadioService(
            context = get(),
            repository = get(),
            settingsStore = get(),
            audioGenerator = get(),
            playbackHook = get<me.rerere.rikkahub.service.media.MediaPlaybackController>(),
            appScope = get()
        )
    }

    workerOf(::BackupWorker)
    workerOf(::DiaryWorker)
    workerOf(::DiarySchedulerWorker)
    workerOf(::AgentTaskWorker)
    workerOf(::MemoryConsolidationWorker)
    workerOf(::RadioAudioCleanupWorker)
}
