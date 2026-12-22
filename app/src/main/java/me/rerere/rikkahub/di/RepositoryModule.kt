package me.rerere.rikkahub.di

import me.rerere.rikkahub.data.ai.rag.EmbeddingService
import me.rerere.rikkahub.data.sandboxfile.SandboxFileRepository
import me.rerere.rikkahub.data.ai.rag.RerankServiceImpl
import me.rerere.rikkahub.core.data.ai.EmbeddingService as IEmbeddingService
import me.rerere.rikkahub.core.data.ai.RerankService as IRerankService
import me.rerere.rikkahub.core.data.repository.*
import me.rerere.rikkahub.core.data.db.repository.GenMediaRepository
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.discover.repo.ScheduleRepository
import me.rerere.rikkahub.discover.repo.BookRepository
import org.koin.dsl.module

val repositoryModule = module {
    single {
        ConversationRepository(
            context = get(),
            db = get<AppDatabase>(),
            conversationDAO = get(),
            chatMessageDAO = get(),
            chatEpisodeDAO = get(),
            chatSegmentDAO = get(),
            dailyActivityDAO = get(),
            tokenUsageDAO = get(),
            scheduleDAO = get(), // 新增注入
            callRecordDao = get(),
            chatUnreadDAO = get()
        )
    }

    single {
        EmbeddingService(get(), get())
    }

    single<IEmbeddingService> {
        get<EmbeddingService>()
    }

    // 注册 Rerank 服务实现
    single {
        RerankServiceImpl(get(), get())
    }

    single<IRerankService> {
        get<RerankServiceImpl>()
    }

    single {
        MemoryRepository(get(), get(), get(), get(), get(), get(), get())
    }

    single {
        GenMediaRepository(get())
    }

    single {
        DiaryRepository(get())
    }

    single {
        ScheduleRepository(scheduleDAO = get())
    }

    single {
        AgentTaskRepository(agentTaskDAO = get())
    }

    single {
        BackgroundTaskRepository(backgroundTaskDao = get())
    }

    single {
        BookRepository(bookDAO = get())
    }

    single {
        AssistantExtendedStateRepository(
            assistantExtendedStateDAO = get(),
            transactionRunner = get(),
            profileHistoryRepository = get()
        )
    }

    single {
        MilestoneRepository(milestoneDAO = get())
    }

    single {
        UserDeviceStateRepository(userDeviceStateDAO = get())
    }

    single {
        AgentMonitorTaskRepository(agentMonitorTaskDAO = get())
    }

    single {
        FavoriteRepository(favoriteDao = get())
    }

    single {
        AppLockRepository(appLockDao = get())
    }

    single {
        CallRecordRepository(dao = get())
    }

    single {
        ExtensionRepository(
            extensionDAO = get(),
            toolConfigDAO = get(),
            miniAppDataDAO = get(),
            miniAppVersionDAO = get()
        )
    }

    single {
        SandboxFileRepository(get())
    }
}
