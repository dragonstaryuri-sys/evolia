package me.rerere.rikkahub.di

import me.rerere.rikkahub.ui.pages.assistant.AssistantVM
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantDetailVM
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantMilestoneEditVM
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantMilestoneVM
import me.rerere.rikkahub.ui.pages.assistant.detail.AssistantVoiceVM
import me.rerere.rikkahub.ui.pages.assistant.AssistantImportVM
import me.rerere.rikkahub.ui.pages.assistant.AssistantImportMemoryVM
import me.rerere.rikkahub.ui.pages.backup.BackupVM
import me.rerere.rikkahub.ui.pages.call.CallDetailVM
import me.rerere.rikkahub.ui.pages.radio.RadioChannelVM
import me.rerere.rikkahub.ui.pages.radio.RadioEpisodeVM
import me.rerere.rikkahub.ui.pages.radio.RadioHomeVM
import me.rerere.rikkahub.ui.pages.call.HistoryCallVM
import me.rerere.rikkahub.ui.pages.chat.ChatVM
import me.rerere.rikkahub.ui.pages.chat.TemporaryChatVM
import me.rerere.rikkahub.ui.pages.chat.ChatListVM
import me.rerere.rikkahub.ui.pages.chat.ChatHistorySearchVM
import me.rerere.rikkahub.ui.pages.developer.DeveloperVM
import me.rerere.rikkahub.ui.pages.imggen.ImgGenVM
import me.rerere.rikkahub.ui.pages.setting.SettingVM
import me.rerere.rikkahub.ui.pages.setting.SettingWidgetVM
import me.rerere.rikkahub.ui.pages.setting.McpToolDescVM
import me.rerere.rikkahub.ui.pages.setting.PermissionVM
import me.rerere.rikkahub.ui.pages.setting.PrinterVM
import me.rerere.rikkahub.ui.pages.setting.SandboxFileEditVM
import me.rerere.rikkahub.ui.pages.setting.SandboxFileVM
import me.rerere.rikkahub.ui.pages.share.handler.ShareHandlerVM
import me.rerere.rikkahub.ui.pages.menu.MenuVM
import me.rerere.rikkahub.ui.pages.discover.DiaryVM
import me.rerere.rikkahub.ui.pages.favorites.FavoritesVM
import me.rerere.rikkahub.ui.pages.favorites.FavoriteDetailVM
import me.rerere.rikkahub.discover.ui.BookViewModel
import me.rerere.rikkahub.discover.ui.ScheduleViewModel
import me.rerere.rikkahub.discover.ui.TokenReportVM
import org.koin.core.module.dsl.viewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val viewModelModule = module {
    viewModel<ChatVM> { params ->
        // 注意：Koin 4.1 的 params.get()/getOrNull() 无索引调用是「按类型找第一个匹配值」，
        // null 参数会导致后取的 String 参数错拿前位的值（曾致路由 assistantId 拿到会话 id，
        // 新会话被错误绑定到主智能体）。多参数必须用 elementAt 按索引精确取值。
        // 参数顺序与 ChatPage 的 parametersOf(id, assistantId) 一一对应：
        // 历史搜索浏览不再经路由参数传入（改为同一 ChatPage 内切换消息浏览窗口）。
        val id: String = params.elementAt(0, String::class)
        // 路由显式指定的助手（新会话身份来源，2026-11 取消全局当前助手）：
        // 缺失时 ChatVM 内部按主智能体兜底
        val routeAssistantId: String? = params.elementAt(1, String::class)

        ChatVM(
            id = id,
            routeAssistantId = routeAssistantId,
            context = get(),
            settingsStore = get(),
            conversationRepo = get(),
            chatService = get(),
            updateChecker = get(),
            appScope = get(),
            memoryRepo = get(),
            favoriteRepo = get(),
            voiceCallManager = get(),
            asrManager = get(),
            voiceMessagePlayer = get(),
            customTtsState = get(),
            callRecordRepository = get(),
            radioService = get()
        )
    }
    viewModel<TemporaryChatVM> { params ->
        TemporaryChatVM(
            assistantId = params.get(),
            context = get(),
            settingsStore = get(),
            chatService = get(),
            memoryRepo = get(),
            asrManager = get(),
            voiceMessagePlayer = get(),
            appScope = get()
        )
    }
    viewModel<SettingVM> {
        SettingVM(
            settingsStore = get(),
            mcpManager = get(),
            context = get(),
            okHttpClient = get(),
            profileHistoryRepository = get(),
            callRecordRepository = get()
        )
    }
    viewModelOf(::ChatListVM)
    viewModelOf(::SandboxFileVM)
    viewModelOf(::SandboxFileEditVM)
    viewModelOf(::AssistantVM)
    viewModelOf(::McpToolDescVM)
    viewModel { params ->
        AssistantImportVM(
            application = get(),
            settingsStore = get(),
            importManager = get(),
            conversationRepo = get()
        )
    }

    viewModel<AssistantImportMemoryVM> { params ->
        AssistantImportMemoryVM(
            application = get(),
            assistantId = params.get(),
            isMain = params.get(),
            totalSessions = params.get(),
            settingsStore = get(),
            memoryRepo = get(),
            milestoneRepo = get(),
            conversationRepo = get(),
            chatService = get()
        )
    }

    viewModel<AssistantDetailVM> { params ->
        AssistantDetailVM(
            id = params.get(),
            settingsStore = get(),
            memoryRepository = get(),
            conversationRepository = get(),
            context = get(),
            chatEpisodeDAO = get(),
            providerManager = get(),
            agentTaskRepository = get(),
            extendedStateRepository = get(),
            agentMonitorTaskRepository = get(),
            embeddingService = get(),
            profileHistoryRepository = get(),
            chatService = get(),
            appScope = get()
        )
    }
    viewModel<ChatHistorySearchVM> { params ->
        ChatHistorySearchVM(
            assistantId = params.get(),
            conversationRepository = get()
        )
    }
    viewModel<ShareHandlerVM> { params ->
        ShareHandlerVM(
            text = params.get(),
            settingsStore = get(),
        )
    }
    viewModel<BackupVM> {
        BackupVM(
            settingsStore = get(),
            webdavSync = get(),
            context = get()
        )
    }
    viewModelOf(::ImgGenVM)
    viewModelOf(::DeveloperVM)
    viewModelOf(::MenuVM)

    // 升级后的 DiaryVM 注入
    viewModel<DiaryVM> {
        DiaryVM(
            app = get(),
            settingsStore = get(),
            diaryRepo = get(),
            chatService = get(),
            scheduleDao = get(),
            conversationRepo = get(),
            diaryOcrService = get()
        )
    }

    viewModelOf(::ScheduleViewModel)
    viewModelOf(::TokenReportVM)
    viewModelOf(::PermissionVM)
    viewModelOf(::PrinterVM)
    viewModelOf(::SettingWidgetVM)

    // 里程碑管理（列表页）
    viewModel<AssistantMilestoneVM> { params ->
        AssistantMilestoneVM(
            assistantId = params.get(),
            milestoneRepo = get()
        )
    }

    // 里程碑编辑：assistantId 与 milestoneId 都是 String，必须按索引取参
    // （Koin 按类型取参遇到同类型多参数会错位）
    viewModel<AssistantMilestoneEditVM> { params ->
        AssistantMilestoneEditVM(
            assistantId = params.elementAt(0, String::class),
            milestoneId = params.elementAt(1, String::class),
            milestoneRepo = get()
        )
    }
    viewModelOf(::FavoritesVM)
    viewModel<CallDetailVM> { params ->
        CallDetailVM(
            callId = params.get(),
            context = get(),
            callRecordRepository = get(),
            conversationRepository = get(),
            mediaPlaybackController = get(),
            settingsStore = get()
        )
    }
    viewModel<AssistantVoiceVM> { params ->
        AssistantVoiceVM(
            assistantId = params.get(),
            settingsStore = get()
        )
    }
    viewModel<RadioHomeVM> {
        RadioHomeVM(
            context = get(),
            radioService = get(),
            mediaPlaybackController = get(),
            settingsStore = get()
        )
    }
    viewModel<RadioChannelVM> { params ->
        RadioChannelVM(
            channelId = params.get(),
            context = get(),
            radioService = get(),
            mediaPlaybackController = get(),
            settingsStore = get()
        )
    }
    viewModel<RadioEpisodeVM> { params ->
        RadioEpisodeVM(
            episodeId = params.get(),
            context = get(),
            radioService = get(),
            mediaPlaybackController = get(),
            settingsStore = get()
        )
    }
    viewModel<HistoryCallVM> { params ->
        HistoryCallVM(
            assistantId = params.get(),
            context = get(),
            callRecordRepository = get(),
            conversationRepo = get(),
            chatService = get()
        )
    }
    viewModel<FavoriteDetailVM> { params ->
        FavoriteDetailVM(
            id = params.get(),
            favoriteRepository = get()
        )
    }
    viewModel {
        BookViewModel(
            bookRepository = get(),
            assistants = get()
        )
    }
}
