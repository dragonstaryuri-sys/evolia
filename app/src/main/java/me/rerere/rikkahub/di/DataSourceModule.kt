package me.rerere.rikkahub.di

import androidx.room.Room
import io.ktor.http.HttpHeaders
import io.pebbletemplates.pebble.PebbleEngine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json
import me.rerere.ai.provider.ProviderManager
import me.rerere.common.http.AcceptLanguageBuilder
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.BuildConfig
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.db.DbTransactionRunner
import me.rerere.rikkahub.core.data.repository.DiaryRepository
import me.rerere.rikkahub.data.ai.AIRequestInterceptor
import me.rerere.rikkahub.data.ai.transformers.AssistantTemplateLoader
import me.rerere.rikkahub.data.ai.GenerationHandler
import me.rerere.rikkahub.data.ai.transformers.TemplateTransformer
import me.rerere.rikkahub.data.api.EvoliaAPI
import me.rerere.rikkahub.data.api.SponsorAPI
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.QuickSettingsCache
import me.rerere.rikkahub.data.datastore.SecureStore
import me.rerere.rikkahub.data.datastore.SecretKeyManager
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.db.RoomTransactionRunner
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.extensions.ExtensionCreator
import me.rerere.rikkahub.data.extensions.ExtensionInstaller
import me.rerere.rikkahub.data.extensions.ExtensionNetworkService
import me.rerere.rikkahub.data.extensions.ExtensionRegistry
import me.rerere.rikkahub.data.extensions.withoutExtensionSelection
import me.rerere.rikkahub.data.extensions.ExtensionToolRuntime
import me.rerere.rikkahub.data.extensions.MiniAppStorageService
import me.rerere.rikkahub.data.planner.PlannerFacade
import me.rerere.rikkahub.data.sync.WebdavSync
import me.rerere.rikkahub.core.data.repository.MilestoneRepository
import me.rerere.rikkahub.core.data.repository.DoubaoImportManager
import me.rerere.rikkahub.service.DiaryOcrService
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.koin.dsl.bind
import org.koin.dsl.module
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.Locale
import java.util.concurrent.TimeUnit

val dataSourceModule = module {
    single {
        QuickSettingsCache(context = get())
    }

    single {
        SecureStore(context = get())
    }

    single {
        SecretKeyManager(secureStore = get())
    }

    single {
        SettingsStore(context = get(), scope = get(), quickCache = get(), secretKeyManager = get())
    }

    single<StateFlow<List<Assistant>>> {
        get<SettingsStore>().settingsFlow
            .map { it.assistants }
            .stateIn(
                scope = get<AppScope>(),
                started = SharingStarted.Eagerly,
                initialValue = emptyList()
            )
    }

    single {
        Room.databaseBuilder(get(), AppDatabase::class.java, "rikka_hub")
            .addMigrations(
                AppDatabase.MIGRATION_1_2,
                AppDatabase.MIGRATION_2_3,
                AppDatabase.MIGRATION_3_4,
                AppDatabase.MIGRATION_4_5,
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10,
                AppDatabase.MIGRATION_10_11,
                AppDatabase.MIGRATION_11_12,
                AppDatabase.MIGRATION_12_13,
                AppDatabase.MIGRATION_13_14,
                AppDatabase.MIGRATION_14_15,
                AppDatabase.MIGRATION_15_16,
                AppDatabase.MIGRATION_16_17,
                AppDatabase.MIGRATION_17_18,
                AppDatabase.MIGRATION_18_19,
                AppDatabase.MIGRATION_19_20,
                AppDatabase.MIGRATION_20_21,
                AppDatabase.MIGRATION_21_22, // 👈 核心修复：在此处注册迁移路径
                AppDatabase.MIGRATION_22_23,
                AppDatabase.MIGRATION_23_24,
                AppDatabase.MIGRATION_24_25,
                AppDatabase.MIGRATION_25_26,
                AppDatabase.MIGRATION_26_27,
                AppDatabase.MIGRATION_27_28,
                AppDatabase.MIGRATION_28_29,
                AppDatabase.MIGRATION_29_30,
                AppDatabase.MIGRATION_30_31,
                AppDatabase.MIGRATION_31_32,
                AppDatabase.MIGRATION_32_33,
                AppDatabase.MIGRATION_33_34,
                AppDatabase.MIGRATION_34_35,
                AppDatabase.MIGRATION_35_36,
                AppDatabase.MIGRATION_36_37,
                AppDatabase.MIGRATION_37_38,
                AppDatabase.MIGRATION_38_39,
                AppDatabase.MIGRATION_39_40,
                AppDatabase.MIGRATION_40_41,
                AppDatabase.MIGRATION_41_42,
                AppDatabase.MIGRATION_42_43,
                AppDatabase.MIGRATION_43_44,
                AppDatabase.MIGRATION_44_45,
                AppDatabase.MIGRATION_45_46,
                AppDatabase.MIGRATION_46_47,
                AppDatabase.MIGRATION_47_48,
                AppDatabase.MIGRATION_48_49,
                AppDatabase.MIGRATION_49_50,
                AppDatabase.MIGRATION_50_51
            )
            .build()
    }

    single { AssistantTemplateLoader(settingsStore = get()) }
    single {
        PebbleEngine.Builder().loader(get<AssistantTemplateLoader>()).defaultLocale(Locale.getDefault())
            .autoEscaping(false).build()
    }
    single { TemplateTransformer(engine = get(), settingsStore = get()) }

    single { get<AppDatabase>().conversationDao() }
    single { get<AppDatabase>().chatMessageDao() }
    single { get<AppDatabase>().memoryDao() }
    single { get<AppDatabase>().genMediaDao() }
    single { get<AppDatabase>().chatEpisodeDao() }
    single { get<AppDatabase>().embeddingCacheDao() }
    single { get<AppDatabase>().dailyActivityDao() }
    single { get<AppDatabase>().agentDiaryDao() }
    single { get<AppDatabase>().scheduleDao() }
    single { get<AppDatabase>().agentTaskDao() }
    single { get<AppDatabase>().chatSegmentDao() }
    single { get<AppDatabase>().tokenUsageDao() }
    single { get<AppDatabase>().bookDao() }
    single { get<AppDatabase>().assistantExtendedStateDao() }
    single { get<AppDatabase>().milestoneDao() }
    single { get<AppDatabase>().userDeviceStateDao() }
    single { get<AppDatabase>().agentMonitorTaskDao() }
    single { get<AppDatabase>().favoriteDao() }
    single { get<AppDatabase>().profileHistoryDao() }
    single { get<AppDatabase>().appLockDao() }
    single { get<AppDatabase>().callRecordDao() }
    single { get<AppDatabase>().scheduleEventDao() }
    single { get<AppDatabase>().radioChannelDao() }
    single { get<AppDatabase>().radioEpisodeDao() }
    single { get<AppDatabase>().radioAudioAssetDao() }
    single { get<AppDatabase>().radioEpisodeDeletionLogDao() }
    single { get<AppDatabase>().backgroundTaskDao() }
    single { get<AppDatabase>().chatUnreadDao() }
    single { get<AppDatabase>().extensionDao() }
    single { get<AppDatabase>().extensionToolConfigDao() }
    single { get<AppDatabase>().miniAppDataDao() }
    single { get<AppDatabase>().miniAppVersionDao() }

    single<DbTransactionRunner> { RoomTransactionRunner(get()) }

    single {
        PlannerFacade(
            context = get(),
            scheduleDAO = get(),
            scheduleEventDAO = get(),
            transactionRunner = get()
        )
    }

    single { MilestoneRepository(milestoneDAO = get()) }

    // ---------- 桌面小组件（浮岛）：形象存储 / 刷新器 / 业务入口 ----------
    single { me.rerere.rikkahub.data.widget.IslandFigureStorage(context = get()) }
    single {
        me.rerere.rikkahub.widget.island.GlanceIslandWidgetRefresher(
            context = get(),
            settingsStore = get(),
            milestoneRepo = get()
        )
    } bind me.rerere.rikkahub.data.widget.IslandWidgetRefresher::class
    single {
        me.rerere.rikkahub.data.widget.IslandWidgetController(
            settingsStore = get(),
            milestoneRepo = get(),
            conversationRepo = get(),
            figureStorage = get(),
            refresher = get()
        )
    }
    single { me.rerere.rikkahub.core.data.repository.ProfileHistoryRepository(profileHistoryDAO = get()) }
    single { DiaryRepository(agentDiaryDao = get()) }
    single { DiaryOcrService(settingsStore = get(), providerManager = get(), diaryRepo = get(), appScope = get()) }
    single { McpManager(settingsStore = get(), appScope = get()) }

    // ---------- Evolia Extensions（详设第二/八/九/十二/十三章） ----------
    single {
        val settings = get<SettingsStore>()
        ExtensionRegistry(context = get(), repository = get(), appScope = get<AppScope>()) { owner ->
            settings.settingsFlow.value.takeUnless { it.init }?.assistants?.singleOrNull { it.id == owner.id }
        }
    }
    single { MiniAppStorageService(repository = get(), registry = get()) }
    single { ExtensionNetworkService() }
    single { ExtensionToolRuntime(context = get(), storage = get(), network = get()) }
    single {
        val settings = get<SettingsStore>()
        ExtensionInstaller(context = get(), db = get(), repository = get()) { id ->
            // Startup recovery can precede the first real settings snapshot.
            checkNotNull(kotlinx.coroutines.withTimeoutOrNull(10_000) { settings.settingsFlow.first { !it.init } })
            settings.update { it.withoutExtensionSelection(id) }
        }
    }
    single { ExtensionCreator(context = get(), repository = get()) }

    single { DoubaoImportManager(context = get(), conversationRepo = get()) }

    single {
        GenerationHandler(
            context = get(),
            providerManager = get(),
            json = get(),
            memoryRepo = get(),
            conversationRepo = get(),
            extendedStateRepo = get(),
            milestoneRepo = get(),
            aiLoggingManager = get(),
            embeddingService = get(),
            chatSegmentDAO = get(),
            diaryRepo = get(),
            appScope = get(),
            scheduleRepo = get(),
            plannerFacade = get()
        )
    }

    single<OkHttpClient> {
        val acceptLang = AcceptLanguageBuilder.fromAndroid(get()).build()
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .followSslRedirects(true)
            .followRedirects(true)
            .retryOnConnectionFailure(true)
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .addHeader(HttpHeaders.AcceptLanguage, acceptLang)
                    .addHeader(HttpHeaders.UserAgent, "Evolia-Android/${BuildConfig.VERSION_NAME}")
                    .build()
                chain.proceed(request)
            }
            .addInterceptor(
                AIRequestInterceptor(
                    siliconCloudApiKey = "",
                    siliconCloudFreeModels = listOf(
                        "deepseek-ai/DeepSeek-V3",
                        "deepseek-ai/DeepSeek-R1"
                    )
                )
            )
            .addInterceptor(HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.HEADERS
                redactHeader("Authorization")
                redactHeader("Cookie")
            })
            .build()
    }

    single { SponsorAPI.create(get()) }
    single { ProviderManager(client = get()) }
    single {
        WebdavSync(
            settingsStore = get(),
            json = get(),
            context = get(),
            secureStore = get(),
            secretKeyManager = get(),
            conversationRepo = get(),
            callRecordRepository = get(),
            radioRepository = get(),
            diaryRepository = get(),
            extensionInstaller = get(),
        )
    }
    single<Retrofit> {
        Retrofit.Builder().baseUrl("https://api.rikka-ai.com")
            .addConverterFactory(get<Json>().asConverterFactory("application/json; charset=UTF8".toMediaType())).build()
    }
    single<EvoliaAPI> { get<Retrofit>().create(EvoliaAPI::class.java) }
}
