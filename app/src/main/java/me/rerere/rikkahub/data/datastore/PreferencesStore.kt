package me.rerere.rikkahub.data.datastore

import android.content.Context
import me.rerere.rikkahub.data.extensions.development.DevAccessStore
import me.rerere.rikkahub.data.extensions.development.LocalAssistantAccess
import androidx.datastore.core.IOException
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import io.pebbletemplates.pebble.PebbleEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.model.Avatar
import me.rerere.rikkahub.core.data.model.Lorebook
import me.rerere.rikkahub.core.data.model.Mode
import me.rerere.rikkahub.core.data.model.Tag
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.core.data.ai.prompts.DEFAULT_DIARY_PROMPT
import me.rerere.rikkahub.core.data.ai.prompts.DEFAULT_LEARNING_MODE_PROMPT
import me.rerere.rikkahub.core.data.ai.prompts.DEFAULT_OCR_PROMPT
import me.rerere.rikkahub.core.data.ai.prompts.DEFAULT_SUGGESTION_PROMPT
import me.rerere.rikkahub.core.data.ai.prompts.DEFAULT_TEMP_SUMMARY_GUIDELINES
import me.rerere.rikkahub.data.datastore.migration.PreferenceStoreV1Migration
import me.rerere.rikkahub.data.datastore.migration.PreferenceStoreV2Migration
import me.rerere.rikkahub.data.datastore.migration.PreferenceStoreV3Migration
import me.rerere.rikkahub.data.datastore.migration.PreferenceStoreV4Migration
import me.rerere.rikkahub.data.print.PrinterDeviceConfig
import me.rerere.rikkahub.ui.theme.PresetThemes
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.utils.toMutableStateFlow
import me.rerere.search.SearchCommonOptions
import me.rerere.search.SearchServiceOptions
import me.rerere.tts.provider.TTSProviderSetting
import me.rerere.asr.provider.ASRProviderSetting
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import kotlin.uuid.Uuid
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import me.rerere.rikkahub.core.data.model.LocalToolOption

private const val TAG = "PreferencesStore"

private val Context.settingsStore by preferencesDataStore(
    name = "settings",
    produceMigrations = { _ ->
        listOf(
            PreferenceStoreV1Migration(),
            PreferenceStoreV2Migration(),
            PreferenceStoreV3Migration(),
            PreferenceStoreV4Migration()
        )
    }
)

class SettingsStore(
    context: Context,
    scope: AppScope,
    private val quickCache: QuickSettingsCache,
    private val secretKeyManager: SecretKeyManager,
) : KoinComponent {
    companion object {
        val VERSION = intPreferencesKey("data_version")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val THEME_ID = stringPreferencesKey("theme_id")
        val DISPLAY_SETTING = stringPreferencesKey("display_setting")
        val DEVELOPER_MODE = booleanPreferencesKey("developer_mode")
        val ENABLE_RAG_LOGGING = booleanPreferencesKey("enable_rag_logging")
        val ENABLE_WEB_SEARCH = booleanPreferencesKey("enable_web_search")
        val FAVORITE_MODELS = stringPreferencesKey("favorite_models")
        val SELECT_MODEL = stringPreferencesKey("chat_model")
        val BACKGROUND_MODEL = stringPreferencesKey("background_model")
        val SUMMARIZER_MODEL = stringPreferencesKey("summarizer_model")
        val SUGGESTION_MODEL = stringPreferencesKey("suggestion_model")
        val IMAGE_GENERATION_MODEL = stringPreferencesKey("image_generation_model")
        val SUGGESTION_PROMPT = stringPreferencesKey("suggestion_prompt")
        val TEMP_SUMMARY_GUIDELINES = stringPreferencesKey("temp_summary_guidelines")
        val LEARNING_MODE_PROMPT = stringPreferencesKey("learning_mode_prompt")
        val OCR_MODEL = stringPreferencesKey("ocr_model")
        val OCR_PROMPT = stringPreferencesKey("ocr_prompt")
        val EMBEDDING_MODEL = stringPreferencesKey("embedding_model")
        val RERANK_MODEL = stringPreferencesKey("rerank_model")
        val MEMORY_MODEL = stringPreferencesKey("memory_model")
        val DIARY_MODEL = stringPreferencesKey("diary_model")
        val DIARY_PROMPT = stringPreferencesKey("diary_prompt")
        val PROVIDERS = stringPreferencesKey("providers")
        val ASSISTANTS = stringPreferencesKey("assistants")
        val ASSISTANT_TAGS = stringPreferencesKey("assistant_tags")
        val PROVIDER_TAGS = stringPreferencesKey("provider_tags")
        val RECENTLY_USED_ASSISTANTS = stringPreferencesKey("recently_used_assistants")
        val SEARCH_SERVICES = stringPreferencesKey("search_services")
        val SEARCH_COMMON = stringPreferencesKey("search_common")
        val SEARCH_SELECTED = intPreferencesKey("search_selected")
        val MCP_SERVERS = stringPreferencesKey("mcp_servers")
        val WEBDAV_CONFIG = stringPreferencesKey("webdav_config")
        val EMAIL_CONFIG = stringPreferencesKey("email_config")
        val USER_PROFILE = stringPreferencesKey("user_profile")
        val TTS_PROVIDERS = stringPreferencesKey("tts_providers")
        val SELECTED_TTS_PROVIDER = stringPreferencesKey("selected_tts_provider")
        val AUTO_PLAY_TTS = booleanPreferencesKey("auto_play_tts")
        val ASR_PROVIDERS = stringPreferencesKey("asr_providers")
        val SELECTED_ASR_PROVIDER = stringPreferencesKey("selected_asr_provider")
        val CONSOLIDATION_WORKER_INTERVAL = intPreferencesKey("consolidation_worker_interval")
        val CONSOLIDATION_REQUIRES_DEVICE_IDLE = booleanPreferencesKey("consolidation_requires_device_idle")
        val MODES = stringPreferencesKey("modes")
        val LOREBOOKS = stringPreferencesKey("lorebooks")
        val AUTO_BACKUP_ON_START = booleanPreferencesKey("auto_backup_on_start")
        val LAST_AUTO_BACKUP_TIME = longPreferencesKey("last_auto_backup_time")
        val ENABLE_WAKE_WORD = booleanPreferencesKey("enable_wake_word")
        val WAKE_WORD_SENSITIVITY = floatPreferencesKey("wake_word_sensitivity")
        val CUSTOM_WAKE_WORDS = stringPreferencesKey("custom_wake_words")
        val WAKE_WORD_ASSISTANT_ID = stringPreferencesKey("wake_word_assistant_id")
        val CALL_BARGE_IN_SENSITIVITY = intPreferencesKey("call_barge_in_sensitivity")
        val CHAT_GENERATION_TIMEOUT_MINUTES = intPreferencesKey("chat_generation_timeout_minutes")
        // ===== 通知与声音设置（SET 需求）=====
        val NOTIFICATION_DIARY_ENABLED = booleanPreferencesKey("notification_diary_enabled")
        val NOTIFICATION_PROFILE_ENABLED = booleanPreferencesKey("notification_profile_enabled")
        val NOTIFICATION_AI_REPLY_ENABLED = booleanPreferencesKey("notification_ai_reply_enabled")
        val NOTIFICATION_BACKUP_ENABLED = booleanPreferencesKey("notification_backup_enabled")
        // 来电铃声类型："system1"/"system2"/"custom"
        val CALL_RINGTONE = stringPreferencesKey("call_ringtone")
        // 自定义铃声在 filesDir/ringtones/ 下的相对路径
        val CALL_RINGTONE_CUSTOM_PATH = stringPreferencesKey("call_ringtone_custom_path")
        // 打印机配置（设备信息 + 自动打印开关）
        val PRINT_CONFIG = stringPreferencesKey("print_config")
        // ===== 小机电台与 Agent 独立语音（2026-11）=====
        // 用户手动维护的电台播放列表（有序 episodeId 列表）
        val RADIO_PLAYLIST = stringPreferencesKey("radio_playlist")
        // ===== 桌面小组件（浮岛）=====
        // 相伴日期（YYYY-MM-DD）；空串 = 自动（主 Agent 第一条对话所在日期）
        val WIDGET_COMPANION_DATE = stringPreferencesKey("widget_companion_date")
        // 中号纪念日小组件是否显示纪念日倒计时
        val WIDGET_COUNTDOWN_ENABLED = booleanPreferencesKey("widget_countdown_enabled")
        // 浮岛形象文件名（filesDir/widget/ 下的相对文件名）；空串 = 未上传
        val WIDGET_ISLAND_FIGURE = stringPreferencesKey("widget_island_figure")
        // 形象相对岛体的 Y 偏移（dp）：所有小组件共用同一个偏移，范围 [30, 60]，默认 30
        val WIDGET_FIGURE_Y_OFFSET = intPreferencesKey("widget_figure_y_offset")
        // 每日寄语：空串 = 尚未由 Agent 更新过，展示默认寄语
        val DAILY_QUOTE = stringPreferencesKey("daily_quote")
        val DAILY_QUOTE_AUTHOR = stringPreferencesKey("daily_quote_author")
        val DAILY_QUOTE_UPDATED_AT = longPreferencesKey("daily_quote_updated_at")
        // 备份项媒体资产一次性迁移标记（老用户补 CALL_RECORDINGS/RADIO_AUDIO）
        val BACKUP_ITEMS_MEDIA_MIGRATED = booleanPreferencesKey("backup_items_media_migrated")
    }

    private val dataStore = context.settingsStore
    val extensionDevAccess = DevAccessStore.forApp(context)

    internal val pythonNetworkAccess = LocalAssistantAccess.pythonNetwork(context)

    private suspend fun bindLocalPermissions(settings: Settings) {
        if (settings.init) return
        val main = settings.assistants.singleOrNull { it.isMain }
        pythonNetworkAccess.bindMain(main?.takeIf { LocalToolOption.PythonEngine in it.localTools }?.id)
        extensionDevAccess.bindMain(main?.id)
    }

    private fun String?.toUuidOrNull(): Uuid? = this?.takeIf { it.isNotBlank() }?.let {
        runCatching { Uuid.parse(it) }.getOrNull()
    }

    val settingsFlowRaw = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }.map { preferences ->
            Settings(
                enableWebSearch = preferences[ENABLE_WEB_SEARCH] == true,
                favoriteModels = preferences[FAVORITE_MODELS]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: emptyList(),
                chatModelId = preferences[SELECT_MODEL].toUuidOrNull() ?: Uuid.NIL,
                backgroundModelId = preferences[BACKGROUND_MODEL].toUuidOrNull() ?: Uuid.NIL,
                summarizerModelId = preferences[SUMMARIZER_MODEL].toUuidOrNull() ?: Uuid.NIL,
                suggestionModelId = preferences[SUGGESTION_MODEL].toUuidOrNull(),
                imageGenerationModelId = preferences[IMAGE_GENERATION_MODEL].toUuidOrNull() ?: Uuid.NIL,
                suggestionPrompt = preferences[SUGGESTION_PROMPT] ?: DEFAULT_SUGGESTION_PROMPT,
                tempSummaryGuidelines = preferences[TEMP_SUMMARY_GUIDELINES] ?: DEFAULT_TEMP_SUMMARY_GUIDELINES,
                learningModePrompt = preferences[LEARNING_MODE_PROMPT] ?: DEFAULT_LEARNING_MODE_PROMPT,
                ocrModelId = preferences[OCR_MODEL].toUuidOrNull() ?: Uuid.NIL,
                ocrPrompt = preferences[OCR_PROMPT] ?: DEFAULT_OCR_PROMPT,
                embeddingModelId = preferences[EMBEDDING_MODEL].toUuidOrNull() ?: Uuid.NIL,
                rerankModelId = preferences[RERANK_MODEL].toUuidOrNull(),
                memoryModelId = preferences[MEMORY_MODEL].toUuidOrNull() ?: Uuid.NIL,
                diaryModelId = preferences[DIARY_MODEL].toUuidOrNull() ?: Uuid.NIL,
                diaryPrompt = preferences[DIARY_PROMPT] ?: DEFAULT_DIARY_PROMPT,
                assistantTags = preferences[ASSISTANT_TAGS]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: emptyList(),
                providerTags = preferences[PROVIDER_TAGS]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: emptyList(),
                providers = JsonInstant.decodeFromString(preferences[PROVIDERS] ?: "[]"),
                assistants = JsonInstant.decodeFromString(preferences[ASSISTANTS] ?: "[]"),
                recentlyUsedAssistants = preferences[RECENTLY_USED_ASSISTANTS]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: emptyList(),
                dynamicColor = preferences[DYNAMIC_COLOR] != false,
                themeId = preferences[THEME_ID] ?: PresetThemes[0].id,
                developerMode = preferences[DEVELOPER_MODE] == true,
                enableRagLogging = preferences[ENABLE_RAG_LOGGING] == true,
                displaySetting = JsonInstant.decodeFromString(preferences[DISPLAY_SETTING] ?: "{}"),
                searchServices = preferences[SEARCH_SERVICES]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: listOf(SearchServiceOptions.DEFAULT),
                searchCommonOptions = preferences[SEARCH_COMMON]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: SearchCommonOptions(),
                searchServiceSelected = preferences[SEARCH_SELECTED] ?: 0,
                mcpServers = preferences[MCP_SERVERS]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: emptyList(),
                webDavConfig = preferences[WEBDAV_CONFIG]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: WebDavConfig(),
                emailConfig = preferences[EMAIL_CONFIG]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: EmailConfig(),
                userProfile = preferences[USER_PROFILE]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: UserProfile(),
                ttsProviders = preferences[TTS_PROVIDERS]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: emptyList(),
                selectedTTSProviderId = preferences[SELECTED_TTS_PROVIDER].toUuidOrNull()
                    ?: DEFAULT_SYSTEM_TTS_ID,
                asrProviders = preferences[ASR_PROVIDERS]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: emptyList(),
                selectedASRProviderId = preferences[SELECTED_ASR_PROVIDER].toUuidOrNull()
                    ?: DEFAULT_EVOLIA_ASR_ID,
                autoPlayTts = preferences[AUTO_PLAY_TTS] ?: false,
                consolidationWorkerIntervalMinutes = preferences[CONSOLIDATION_WORKER_INTERVAL] ?: 300,
                consolidationRequiresDeviceIdle = preferences[CONSOLIDATION_REQUIRES_DEVICE_IDLE] ?: false,
                modes = preferences[MODES]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: emptyList(),
                lorebooks = preferences[LOREBOOKS]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: emptyList(),
                autoBackupOnStart = preferences[AUTO_BACKUP_ON_START] ?: false,
                lastAutoBackupTime = preferences[LAST_AUTO_BACKUP_TIME] ?: 0L,
                enableWakeWord = preferences[ENABLE_WAKE_WORD] ?: false,
                wakeWordSensitivity = preferences[WAKE_WORD_SENSITIVITY] ?: 0.5f,
                customWakeWords = preferences[CUSTOM_WAKE_WORDS] ?: DEFAULT_WAKE_WORDS,
                wakeWordAssistantId = preferences[WAKE_WORD_ASSISTANT_ID].toUuidOrNull(),
                callBargeInSensitivity = preferences[CALL_BARGE_IN_SENSITIVITY] ?: 50,
                chatGenerationTimeoutMinutes = preferences[CHAT_GENERATION_TIMEOUT_MINUTES] ?: 20,
                notificationDiaryEnabled = preferences[NOTIFICATION_DIARY_ENABLED] ?: true,
                notificationProfileEnabled = preferences[NOTIFICATION_PROFILE_ENABLED] ?: true,
                notificationAiReplyEnabled = preferences[NOTIFICATION_AI_REPLY_ENABLED] ?: true,
                notificationBackupEnabled = preferences[NOTIFICATION_BACKUP_ENABLED] ?: true,
                callRingtone = preferences[CALL_RINGTONE] ?: "system1",
                callRingtoneCustomPath = preferences[CALL_RINGTONE_CUSTOM_PATH] ?: "",
                printerConfig = preferences[PRINT_CONFIG]?.let {
                    JsonInstant.decodeFromString<PrinterDeviceConfig>(it)
                } ?: PrinterDeviceConfig(),
                radioPlaylist = preferences[RADIO_PLAYLIST]?.let {
                    JsonInstant.decodeFromString(it)
                } ?: emptyList(),
                widgetCompanionDate = preferences[WIDGET_COMPANION_DATE] ?: "",
                widgetCountdownEnabled = preferences[WIDGET_COUNTDOWN_ENABLED] ?: true,
                widgetIslandFigure = preferences[WIDGET_ISLAND_FIGURE] ?: "",
                widgetFigureYOffset = preferences[WIDGET_FIGURE_Y_OFFSET] ?: 30,
                dailyQuote = preferences[DAILY_QUOTE] ?: "",
                dailyQuoteAuthor = preferences[DAILY_QUOTE_AUTHOR] ?: DEFAULT_DAILY_QUOTE_AUTHOR,
                dailyQuoteUpdatedAt = preferences[DAILY_QUOTE_UPDATED_AT] ?: 0L,
            )
        }
        .map {
            var providers = it.providers.ifEmpty { DEFAULT_PROVIDERS }.toMutableList()
            providers = providers.map { provider ->
                val defaultProvider = DEFAULT_PROVIDERS.find { it.id == provider.id }
                if (defaultProvider != null) {
                    provider.copyProvider(
                        builtIn = defaultProvider.builtIn,
                    )
                } else provider
            }.toMutableList()
            var assistants = it.assistants.ifEmpty { DEFAULT_ASSISTANTS }.toMutableList()

            // 主智能体选举：不依赖任何全局指针，纯函数保证有且仅有一个 isMain
            assistants = electMainAssistant(assistants).toMutableList()

            val ttsProviders = it.ttsProviders.ifEmpty { DEFAULT_TTS_PROVIDERS }.toMutableList()
            DEFAULT_TTS_PROVIDERS.forEach { defaultTTSProvider ->
                if (ttsProviders.none { provider -> provider.id == defaultTTSProvider.id }) {
                    ttsProviders.add(defaultTTSProvider.copyProvider())
                }
            }
            val asrProviders = it.asrProviders.ifEmpty { DEFAULT_ASR_PROVIDERS }.toMutableList()
            DEFAULT_ASR_PROVIDERS.forEach { defaultASRProvider ->
                if (asrProviders.none { provider -> provider.id == defaultASRProvider.id }) {
                    asrProviders.add(defaultASRProvider.copyProvider())
                }
            }
            it.copy(
                providers = providers,
                assistants = assistants,
                ttsProviders = ttsProviders,
                asrProviders = asrProviders
            )
        }
        .map { settings ->
            val validMcpServerIds = settings.mcpServers.map { it.id }.toSet()
            val dedupedProviders = settings.providers.distinctBy { it.id }.map { provider ->
                when (provider) {
                    is ProviderSetting.OpenAI -> provider.copy(models = provider.models.distinctBy { it.id })
                    is ProviderSetting.Google -> provider.copy(models = provider.models.distinctBy { it.id })
                    is ProviderSetting.Claude -> provider.copy(models = provider.models.distinctBy { it.id })
                }
            }
            val allModels = dedupedProviders.flatMap { it.models }
            val firstEmbeddingModel = allModels.firstOrNull { it.type == ModelType.EMBEDDING }?.id

            // 【构建阶段不抛异常】返回 Uuid.NIL 表示"没有可用的该类型模型"
            // 真实的异常在具体功能使用时（如 getEffectiveChatModel 返回 null）抛出，避免 App 刚安装 DataStore 空时 settingsFlow 直接炸掉导致白屏
            fun resolveModelId(configured: Uuid, fallbackType: ModelType): Uuid {
                return if (configured != Uuid.NIL && allModels.any { it.id == configured }) configured
                else allModels.firstOrNull { it.type == fallbackType }?.id ?: Uuid.NIL
            }

            fun resolveNullableModelId(configured: Uuid?, fallbackType: ModelType): Uuid? {
                return if (configured == null) null
                else if (allModels.any { it.id == configured }) configured
                else allModels.firstOrNull { it.type == fallbackType }?.id
            }

            val resolvedChatModelId = resolveModelId(settings.chatModelId, ModelType.CHAT)
            val resolvedEmbeddingModelId =
                if (settings.embeddingModelId != Uuid.NIL && allModels.any { m -> m.id == settings.embeddingModelId }) {
                    settings.embeddingModelId
                } else firstEmbeddingModel ?: Uuid.NIL
            settings.copy(
                providers = dedupedProviders,
                assistants = settings.assistants.distinctBy { it.id }.map { assistant ->
                    assistant.copy(
                        mcpServers = assistant.mcpServers.filter { it in validMcpServerIds }.toSet(),
                        chatModelId = assistant.chatModelId?.let { id ->
                            if (allModels.any { m -> m.id == id }) id else null
                        },
                        backgroundModelId = assistant.backgroundModelId?.let { id ->
                            if (allModels.any { m -> m.id == id }) id else null
                        },
                        summarizerModelId = assistant.summarizerModelId?.let { id ->
                            if (allModels.any { m -> m.id == id }) id else null
                        },
                        suggestionModelId = assistant.suggestionModelId?.let { id ->
                            // Uuid.NIL 作为 sentinel：该智能体明确禁用聊天建议，原样保留
                            if (id == Uuid.NIL) Uuid.NIL
                            else if (allModels.any { m -> m.id == id }) id else null
                        },
                        memoryModelId = assistant.memoryModelId?.let { id ->
                            if (allModels.any { m -> m.id == id }) id else null
                        },
                        diaryModelId = assistant.diaryModelId?.let { id ->
                            if (allModels.any { m -> m.id == id }) id else null
                        },
                    )
                },
                ttsProviders = settings.ttsProviders.distinctBy { it.id },
                asrProviders = settings.asrProviders.distinctBy { it.id },
                favoriteModels = settings.favoriteModels.filter { uuid ->
                    allModels.any { it.id == uuid }
                },
                chatModelId = resolvedChatModelId,
                backgroundModelId = resolveModelId(settings.backgroundModelId, ModelType.CHAT),
                summarizerModelId = resolveModelId(settings.summarizerModelId, ModelType.CHAT),
                suggestionModelId = settings.suggestionModelId?.let { id ->
                    if (allModels.any { m -> m.id == id }) id else null
                },
                memoryModelId = resolveModelId(settings.memoryModelId, ModelType.CHAT),
                diaryModelId = resolveModelId(settings.diaryModelId, ModelType.CHAT),
                imageGenerationModelId =
                    if (settings.imageGenerationModelId == Uuid.NIL) Uuid.NIL
                    else resolveNullableModelId(settings.imageGenerationModelId, ModelType.IMAGE)
                        ?: Uuid.NIL,
                ocrModelId = resolveModelId(settings.ocrModelId, ModelType.CHAT),
                embeddingModelId = resolvedEmbeddingModelId,
                rerankModelId = resolveNullableModelId(settings.rerankModelId, ModelType.RERANK)
            )
        }
        .onEach { get<PebbleEngine>().templateCache.invalidateAll() }
        .flowOn(Dispatchers.Default)

    private var hasMigratedSecrets = false

    val settingsFlow = settingsFlowRaw
        .distinctUntilChanged()
        .map { settings ->
            if (!hasMigratedSecrets && !settings.init) {
                hasMigratedSecrets = true
                val migratedSettings = secretKeyManager.migrateSecretsFromSettings(settings)
                if (migratedSettings != settings) {
                    scope.launch { persistMigratedSettings(migratedSettings) }
                }
                migratedSettings
            } else settings
        }
        .map { secretKeyManager.populateSecretsForExport(it) }
        .onEach { bindLocalPermissions(it) }
        .onEach { quickCache.updateCache(it) }
        .toMutableStateFlow(scope, quickCache.createCachedSettings())

    init {
        // 老用户一次性迁移：补入 CALL_RECORDINGS / RADIO_AUDIO 备份项（保留原有选择）。
        // 以 DataStore 标记位保证只执行一次，之后用户取消勾选不会被回补。
        scope.launch {
            runCatching { migrateMediaBackupItemsOnce() }
                .onFailure { android.util.Log.w("SettingsStore", "备份项媒体资产迁移失败", it) }
        }
    }

    private suspend fun migrateMediaBackupItemsOnce() {
        val migrated = dataStore.data.firstOrNull()?.get(BACKUP_ITEMS_MEDIA_MIGRATED) == true
        if (migrated) return
        // 必须等 DataStore 首次真实加载完成：settingsFlow.value 的初始快照来自
        // quickCache 缓存（可能为 dummy/init=true），基于陈旧快照的 update 会被
        // persistLocked 的 init 守卫静默跳过，导致「标记已置位但迁移未生效」。
        settingsFlowRaw.first { !it.init }
        update { current ->
            if (current.init) {
                current
            } else {
                current.copy(webDavConfig = ensureMediaBackupItems(current.webDavConfig))
            }
        }
        dataStore.edit { preferences -> preferences[BACKUP_ITEMS_MEDIA_MIGRATED] = true }
    }

    private suspend fun persistMigratedSettings(settings: Settings) {
        dataStore.edit { preferences ->
            preferences[PROVIDERS] = JsonInstant.encodeToString(settings.providers)
            preferences[WEBDAV_CONFIG] = JsonInstant.encodeToString(settings.webDavConfig)
            preferences[TTS_PROVIDERS] = JsonInstant.encodeToString(settings.ttsProviders)
            preferences[ASR_PROVIDERS] = JsonInstant.encodeToString(settings.asrProviders)
        }
    }

    /**
     * 设置写入的串行化锁：保证「读取快照 → 增量修改 → 写回」事务的原子性。
     *
     * Settings 是一整个大对象，MCP 服务同步、工具描述编辑等多个组件会并发地
     * 「读 settingsFlow.value → copy → update(...)」。若不串行化，后写者会基于
     * 陈旧快照整体覆盖，丢失先写者的修改（如并发 sync 时某服务的工具列表丢失、
     * sync 覆盖用户刚保存的 customDescription）。[update] 全量写入与
     * [update] 变换事务共用此锁，统一所有写入路径的先后顺序。
     */
    private val updateMutex = Mutex()

    suspend fun update(settings: Settings) {
        updateMutex.withLock { persistLocked(settings) }
    }

    /**
     * 原子的「读取 → 变换 → 写回」事务：[transform] 基于锁内最新快照执行，
     * 与其他并发写入（含全量 [update]）自动合并，不会互相覆盖。
     *
     * 约束：transform 必须是纯函数且禁止在内部再调用本类的 update（锁不可重入）。
     * 返回值与当前值相等（data class equals）时跳过落盘。
     */
    suspend fun update(transform: (Settings) -> Settings) {
        updateMutex.withLock {
            val current = settingsFlow.value
            val transformed = transform(current)
            if (transformed != current) {
                persistLocked(transformed)
            }
        }
    }

    private suspend fun persistLocked(settings: Settings) {
        if (settings.init) return
        // Keystore 密钥读写（SecureStore = EncryptedSharedPreferences，逐 provider 解密）与
        // 全量 JSON 序列化是 CPU/IO 密集操作，可能耗时数百 ms；调用方常在主线程
        // （viewModelScope.launch），必须整体切到 IO，否则每次开关切换都会全局卡顿 UI。
        withContext(Dispatchers.IO) {
            val settingsToSave = settings
            secretKeyManager.handleExplicitSecretDeletions(settingsFlow.value, settingsToSave)
            val migratedSettings = secretKeyManager.migrateSecretsFromSettings(settingsToSave)
            val published = secretKeyManager.populateSecretsForExport(migratedSettings)
            bindLocalPermissions(published)
            settingsFlow.value = published
            dataStore.edit { preferences ->
            preferences[DYNAMIC_COLOR] = settingsToSave.dynamicColor
            preferences[THEME_ID] = settingsToSave.themeId
            preferences[DEVELOPER_MODE] = settingsToSave.developerMode
            preferences[ENABLE_RAG_LOGGING] = settingsToSave.enableRagLogging
            preferences[DISPLAY_SETTING] = JsonInstant.encodeToString(settingsToSave.displaySetting)
            preferences[ENABLE_WEB_SEARCH] = settingsToSave.enableWebSearch
            preferences[FAVORITE_MODELS] = JsonInstant.encodeToString(settingsToSave.favoriteModels)
            preferences[SELECT_MODEL] = settingsToSave.chatModelId.toString()
            preferences[BACKGROUND_MODEL] = settingsToSave.backgroundModelId.toString()
            preferences[SUMMARIZER_MODEL] = settingsToSave.summarizerModelId.toString()
            preferences[SUGGESTION_MODEL] = settingsToSave.suggestionModelId?.toString() ?: ""
            preferences[IMAGE_GENERATION_MODEL] = settingsToSave.imageGenerationModelId.toString()
            preferences[SUGGESTION_PROMPT] = settingsToSave.suggestionPrompt
            preferences[TEMP_SUMMARY_GUIDELINES] = settingsToSave.tempSummaryGuidelines
            preferences[LEARNING_MODE_PROMPT] = settingsToSave.learningModePrompt
            preferences[OCR_MODEL] = settingsToSave.ocrModelId.toString()
            preferences[OCR_PROMPT] = settingsToSave.ocrPrompt
            preferences[EMBEDDING_MODEL] = settingsToSave.embeddingModelId.toString()
            preferences[RERANK_MODEL] = settingsToSave.rerankModelId?.toString() ?: ""
            preferences[MEMORY_MODEL] = settingsToSave.memoryModelId.toString()
            preferences[DIARY_MODEL] = settingsToSave.diaryModelId.toString()
            preferences[DIARY_PROMPT] = settingsToSave.diaryPrompt
            preferences[PROVIDERS] = JsonInstant.encodeToString(migratedSettings.providers)
            preferences[ASSISTANTS] = JsonInstant.encodeToString(settingsToSave.assistants)
            preferences[ASSISTANT_TAGS] = JsonInstant.encodeToString(settingsToSave.assistantTags)
            preferences[PROVIDER_TAGS] = JsonInstant.encodeToString(settingsToSave.providerTags)
            preferences[RECENTLY_USED_ASSISTANTS] = JsonInstant.encodeToString(settingsToSave.recentlyUsedAssistants)
            preferences[SEARCH_SERVICES] = JsonInstant.encodeToString(settingsToSave.searchServices)
            preferences[SEARCH_COMMON] = JsonInstant.encodeToString(settingsToSave.searchCommonOptions)
            preferences[SEARCH_SELECTED] =
                settingsToSave.searchServiceSelected.coerceIn(0, settingsToSave.searchServices.size - 1)
            preferences[MCP_SERVERS] = JsonInstant.encodeToString(settingsToSave.mcpServers)
            preferences[WEBDAV_CONFIG] = JsonInstant.encodeToString(migratedSettings.webDavConfig)
            preferences[EMAIL_CONFIG] = JsonInstant.encodeToString(migratedSettings.emailConfig)
            preferences[USER_PROFILE] = JsonInstant.encodeToString(settingsToSave.userProfile)
            preferences[TTS_PROVIDERS] = JsonInstant.encodeToString(migratedSettings.ttsProviders)
            settingsToSave.selectedTTSProviderId.let { preferences[SELECTED_TTS_PROVIDER] = it.toString() }
            preferences[ASR_PROVIDERS] = JsonInstant.encodeToString(migratedSettings.asrProviders)
            settingsToSave.selectedASRProviderId.let { preferences[SELECTED_ASR_PROVIDER] = it.toString() }
            preferences[AUTO_PLAY_TTS] = settingsToSave.autoPlayTts
            preferences[CONSOLIDATION_WORKER_INTERVAL] = settingsToSave.consolidationWorkerIntervalMinutes
            preferences[CONSOLIDATION_REQUIRES_DEVICE_IDLE] = settingsToSave.consolidationRequiresDeviceIdle
            preferences[MODES] = JsonInstant.encodeToString(settingsToSave.modes)
            preferences[LOREBOOKS] = JsonInstant.encodeToString(settingsToSave.lorebooks)
            preferences[AUTO_BACKUP_ON_START] = settingsToSave.autoBackupOnStart
            preferences[LAST_AUTO_BACKUP_TIME] = settingsToSave.lastAutoBackupTime
            preferences[ENABLE_WAKE_WORD] = settingsToSave.enableWakeWord
            preferences[WAKE_WORD_SENSITIVITY] = settingsToSave.wakeWordSensitivity
            preferences[CUSTOM_WAKE_WORDS] = settingsToSave.customWakeWords
            preferences[WAKE_WORD_ASSISTANT_ID] = settingsToSave.wakeWordAssistantId?.toString() ?: ""
            preferences[CALL_BARGE_IN_SENSITIVITY] = settingsToSave.callBargeInSensitivity
            preferences[CHAT_GENERATION_TIMEOUT_MINUTES] = settingsToSave.chatGenerationTimeoutMinutes
            preferences[NOTIFICATION_DIARY_ENABLED] = settingsToSave.notificationDiaryEnabled
            preferences[NOTIFICATION_PROFILE_ENABLED] = settingsToSave.notificationProfileEnabled
            preferences[NOTIFICATION_AI_REPLY_ENABLED] = settingsToSave.notificationAiReplyEnabled
            preferences[NOTIFICATION_BACKUP_ENABLED] = settingsToSave.notificationBackupEnabled
            preferences[CALL_RINGTONE] = settingsToSave.callRingtone
            preferences[CALL_RINGTONE_CUSTOM_PATH] = settingsToSave.callRingtoneCustomPath
            preferences[PRINT_CONFIG] = JsonInstant.encodeToString(settingsToSave.printerConfig)
            preferences[RADIO_PLAYLIST] = JsonInstant.encodeToString(settingsToSave.radioPlaylist)
            preferences[WIDGET_COMPANION_DATE] = settingsToSave.widgetCompanionDate
            preferences[WIDGET_COUNTDOWN_ENABLED] = settingsToSave.widgetCountdownEnabled
            preferences[WIDGET_ISLAND_FIGURE] = settingsToSave.widgetIslandFigure
            preferences[WIDGET_FIGURE_Y_OFFSET] = settingsToSave.widgetFigureYOffset
            preferences[DAILY_QUOTE] = settingsToSave.dailyQuote
            preferences[DAILY_QUOTE_AUTHOR] = settingsToSave.dailyQuoteAuthor
            preferences[DAILY_QUOTE_UPDATED_AT] = settingsToSave.dailyQuoteUpdatedAt
            }
        }
    }

    suspend fun markAssistantUsed(assistantId: Uuid) {
        val current = settingsFlow.value
        val newList = buildList {
            add(assistantId)
            current.recentlyUsedAssistants.filter { it != assistantId }.take(2).forEach { add(it) }
        }
        dataStore.edit { preferences ->
            preferences[RECENTLY_USED_ASSISTANTS] = JsonInstant.encodeToString(newList)
        }
    }
}

@Serializable
data class UserProfile(
    val birthday: String = "",
    val appearance: String = "",
    val occupation: String = "",
    val preferences: String = "",
    val diet: String = "",
    val health: String = "",
    val taboos: String = "",
    val interactionPreferences: String = "",
    val importantRelationships: String = ""
)

@Serializable
data class Settings(
    @kotlinx.serialization.Transient val init: Boolean = false,
    val dynamicColor: Boolean = true,
    val themeId: String = PresetThemes[0].id,
    val developerMode: Boolean = false,
    val enableRagLogging: Boolean = false,
    val displaySetting: DisplaySetting = DisplaySetting(),
    val enableWebSearch: Boolean = false,
    val favoriteModels: List<Uuid> = emptyList(),
    val chatModelId: Uuid = Uuid.NIL,
    val backgroundModelId: Uuid = Uuid.NIL,
    val summarizerModelId: Uuid = Uuid.NIL,
    val imageGenerationModelId: Uuid = Uuid.NIL,
    val suggestionModelId: Uuid? = null,
    val suggestionPrompt: String = DEFAULT_SUGGESTION_PROMPT,
    val tempSummaryGuidelines: String = DEFAULT_TEMP_SUMMARY_GUIDELINES,
    val learningModePrompt: String = DEFAULT_LEARNING_MODE_PROMPT,
    val ocrModelId: Uuid = Uuid.NIL,
    val ocrPrompt: String = DEFAULT_OCR_PROMPT,
    val embeddingModelId: Uuid = Uuid.NIL,
    val rerankModelId: Uuid? = null,
    val memoryModelId: Uuid = Uuid.NIL,
    val memoryModelPrompt: String = "",
    val diaryModelId: Uuid = Uuid.NIL,
    val diaryPrompt: String = DEFAULT_DIARY_PROMPT,
    val providers: List<ProviderSetting> = emptyList(),
    val assistants: List<Assistant> = emptyList(),
    val assistantTags: List<Tag> = emptyList(),
    val providerTags: List<Tag> = emptyList(),
    val recentlyUsedAssistants: List<Uuid> = emptyList(),
    val searchServices: List<SearchServiceOptions> = listOf(SearchServiceOptions.DEFAULT),
    val searchCommonOptions: SearchCommonOptions = SearchCommonOptions(),
    val searchServiceSelected: Int = 0,
    val mcpServers: List<McpServerConfig> = emptyList(),
    val webDavConfig: WebDavConfig = WebDavConfig(),
    val emailConfig: EmailConfig = EmailConfig(),
    val userProfile: UserProfile = UserProfile(),
    val ttsProviders: List<TTSProviderSetting> = emptyList(),
    val selectedTTSProviderId: Uuid = DEFAULT_SYSTEM_TTS_ID,
    val asrProviders: List<ASRProviderSetting> = emptyList(),
    val selectedASRProviderId: Uuid = DEFAULT_EVOLIA_ASR_ID,
    val autoPlayTts: Boolean = false,
    val consolidationWorkerIntervalMinutes: Int = 300,
    val consolidationRequiresDeviceIdle: Boolean = false,
    val modes: List<Mode> = emptyList(),
    val lorebooks: List<Lorebook> = emptyList(),
    val autoBackupOnStart: Boolean = false,
    val lastAutoBackupTime: Long = 0L,
    val enableWakeWord: Boolean = false,
    val wakeWordSensitivity: Float = 0.5f,
    val customWakeWords: String = DEFAULT_WAKE_WORDS,
    val wakeWordAssistantId: Uuid? = null,
    // 通话打断灵敏度：0-100，默认 50（平衡档）。值越高越容易被打断（灵敏度高），值越低越难被打断（抗误触强）。
    val callBargeInSensitivity: Int = 50,
    // 对话生成整体超时（分钟），覆盖思考+答案+工具调用的全过程，默认 20 分钟
    val chatGenerationTimeoutMinutes: Int = 20,
    // ===== 通知与声音设置（SET 需求，默认开启，旧版兼容）=====
    val notificationDiaryEnabled: Boolean = true,
    val notificationProfileEnabled: Boolean = true,
    val notificationAiReplyEnabled: Boolean = true,
    val notificationBackupEnabled: Boolean = true,
    // 来电铃声：system1 / system2 / custom
    val callRingtone: String = "system1",
    // 自定义来电铃声相对路径（filesDir/ringtones/ 下）
    val callRingtoneCustomPath: String = "",
    // 打印机配置（已保存设备 + 自动打印开关，默认未配置/关闭）
    val printerConfig: PrinterDeviceConfig = PrinterDeviceConfig(),
    // ===== 小机电台（2026-11）=====
    // 用户手动维护的电台播放列表（有序 episodeId，UI 已由统一播放器队列取代，字段保留兼容）。
    val radioPlaylist: List<String> = emptyList(),
    // ===== 桌面小组件（浮岛，2026-12）=====
    // 相伴日期（YYYY-MM-DD）。空串 = 自动 = 主 Agent 第一条对话所在日期；用户手动修改后保存为具体日期。
    // 属于小组件配置，与里程碑数据相互独立。
    val widgetCompanionDate: String = "",
    // 中号纪念日小组件是否显示「下一纪念日 / 倒计时」区域，默认开启
    val widgetCountdownEnabled: Boolean = true,
    // 浮岛形象：filesDir/widget/ 下 PNG 的相对文件名，空串 = 未上传（小组件显示纯占位）
    val widgetIslandFigure: String = "",
    // 形象相对岛体的 Y 偏移（dp）：所有小组件共用，范围 [30, 60]，默认 30
    val widgetFigureYOffset: Int = 30,
    // 每日寄语：只保留最新一条，不保留历史。空串 = 尚未更新，UI 展示默认寄语
    val dailyQuote: String = "",
    // 每日寄语署名，默认 Evolia
    val dailyQuoteAuthor: String = DEFAULT_DAILY_QUOTE_AUTHOR,
    // 每日寄语最近更新时间（epoch ms），0 = 从未更新
    val dailyQuoteUpdatedAt: Long = 0L,
) {
    companion object {
        fun dummy() = Settings(init = true)
    }
}

@Serializable
data class RpStyleRule(
    val id: String = Uuid.random().toString(),
    val pattern: String = "*",
    val colorHex: String = "#808080",
    val enabled: Boolean = true
)

@Serializable
data class TtsTextFilterRule(
    val id: String = Uuid.random().toString(),
    val pattern: String = "*",
    val endPattern: String? = null,
    val mode: TtsFilterMode = TtsFilterMode.SKIP,
    val enabled: Boolean = true
)

@Serializable
enum class TtsFilterMode { SKIP, ONLY_READ }
@Serializable
enum class FontSource { System, SystemCode, Custom }
@Serializable
data class FontAxis(
    val tag: String,
    val name: String,
    val minValue: Float,
    val maxValue: Float,
    val defaultValue: Float,
    val currentValue: Float = defaultValue
)

@Serializable
data class FontFeature(val tag: String, val name: String, val enabled: Boolean = true)
@Serializable
data class FontConfig(
    val fontSource: FontSource = FontSource.System,
    val customFontPath: String? = null,
    val customFontName: String? = null,
    val weight: Float = 400f,
    val width: Float = 100f,
    val roundness: Float = 100f,
    val grade: Float = 0f,
    val slant: Float = 0f,
    val fontSize: Float = 1.0f,
    val lineHeight: Float = 1.0f,
    val letterSpacing: Float = 0f,
    val customAxes: List<FontAxis> = emptyList(),
    val features: List<FontFeature> = emptyList()
) {
    companion object {
        val DEFAULT_EXPRESSIVE = FontConfig(fontSource = FontSource.System, roundness = 100f)
        val DEFAULT_NORMAL = FontConfig(fontSource = FontSource.System, roundness = 0f)
        val DEFAULT_CODE = FontConfig(fontSource = FontSource.SystemCode, roundness = 0f, weight = 400f)
    }
}

@Serializable
data class FontSettings(
    val useSameFontForHeadersAndContent: Boolean = false,
    val headerFont: FontConfig = FontConfig.DEFAULT_EXPRESSIVE,
    val contentFont: FontConfig = FontConfig.DEFAULT_EXPRESSIVE,
    val codeFont: FontConfig = FontConfig.DEFAULT_CODE
)

@Serializable
data class DisplaySetting(
    val userAvatar: Avatar = Avatar.Dummy,
    val userNickname: String = "",
    val userEmail: String = "",
    val chatInputStyle: ChatInputStyle = ChatInputStyle.MINIMAL,
    val showUserAvatar: Boolean = true,
    val showModelIcon: Boolean = true,
    val showModelName: Boolean = true,
    val showAssistantBubbles: Boolean = true,
    val showTokenUsage: Boolean = false,
    val autoCloseThinking: Boolean = true,
    val showUpdates: Boolean = false,
    val checkForUpdates: Boolean = true,
    val showMessageJumper: Boolean = false,
    val messageJumperOnLeft: Boolean = false,
    val fontSizeRatio: Float = 1.0f,
    val fontSettings: FontSettings = FontSettings(),
    val skipCropImage: Boolean = false,
    val enableNotificationOnMessageGeneration: Boolean = false,
    val codeBlockAutoWrap: Boolean = false,
    val codeBlockAutoCollapse: Boolean = true,
    val rpStyleRules: List<RpStyleRule> = emptyList(),
    val ttsTextFilterRules: List<TtsTextFilterRule> = emptyList(),
    val filterEmojis: Boolean = false,
    val providerViewMode: ProviderViewMode = ProviderViewMode.LIST,
    val showContextStacks: Boolean = true,
    val hasShownProviderGuide: Boolean = false,
    val wechatMode: Boolean = false,
    val aiVoiceMessageEnabled: Boolean = true,  // 微信模式下 AI 主动发送语音消息
    val muteTimeStart: String? = null,
    val muteTimeEnd: String? = null,
    val muteTimeEnabled: Boolean = false
)

@Serializable
enum class NewChatHeaderStyle { NONE, GREETING, BIG_ICON }
@Serializable
enum class NewChatContentStyle { NONE, TEMPLATES, STATS, ACTIONS }
@Serializable
enum class ProviderViewMode { LIST, GRID }
@Serializable
enum class ChatInputStyle { FLOATING, MINIMAL }
@Serializable
data class WebDavConfig(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val path: String = "evolia_backups",
    val items: List<BackupItem> = listOf(
        BackupItem.DATABASE,
        BackupItem.FILES,
        BackupItem.CALL_RECORDINGS,
        BackupItem.RADIO_AUDIO
    ),
    val maxBackupFiles: Int = 3
) {
    @Serializable
    enum class BackupItem { DATABASE, FILES, TTS_CACHE, CALL_RECORDINGS, RADIO_AUDIO }
}

/**
 * 老用户一次性迁移（纯函数，单测固化）：为旧配置补入 CALL_RECORDINGS / RADIO_AUDIO
 * 两个默认勾选的媒体资产备份项，保留用户原有 DATABASE/FILES/TTS_CACHE 选择。
 * 已包含时原样返回；由 DataStore 的 backup_items_media_migrated 标记保证只执行一次，
 * 迁移后用户取消勾选不会被再次补回。
 */
internal fun ensureMediaBackupItems(config: WebDavConfig): WebDavConfig {
    val missing = listOf(
        WebDavConfig.BackupItem.CALL_RECORDINGS,
        WebDavConfig.BackupItem.RADIO_AUDIO
    ).filter { it !in config.items }
    return if (missing.isEmpty()) config else config.copy(items = config.items + missing)
}

@Serializable
data class EmailConfig(val account: String = "", val password: String = "", val enabled: Boolean = true)
fun Settings.isNotConfigured() = providers.all { it.models.isEmpty() }
fun Settings.findModelById(uuid: Uuid): Model? = this.providers.findModelById(uuid)
fun List<ProviderSetting>.findModelById(uuid: Uuid): Model? {
    forEach { s -> s.models.forEach { if (it.id == uuid) return it } }; return null
}

/**
 * 给定助手的有效聊天模型：助手专属模型优先，未配置时回退全局模型。
 * （取消全局当前助手后，取代原 getCurrentChatModel 的模型解析链。）
 */
fun Settings.getEffectiveChatModel(assistant: Assistant?): Model? =
    findModelById(assistant?.chatModelId ?: this.chatModelId)

/**
 * 主智能体（isMain）：全局动态颜色只读取它的聊天背景图；
 * 也是新会话的默认智能体与各链路身份缺失时的唯一兜底（2026-11 取消全局当前助手）。
 */
fun Settings.getMainAssistant(): Assistant? = assistants.find { it.isMain }

fun Settings.getAssistantById(id: Uuid): Assistant? = assistants.find { it.id == id }

/**
 * 会话身份缺失时的唯一兜底链：按 id 查找 → 回退主智能体。
 * 仍为 null（assistants 整体为空）时调用方需再兜底 DEFAULT_ASSISTANTS 并记日志。
 * 禁止以任何「全局当前助手」状态参与兜底。
 */
fun Settings.getAssistantByIdOrMain(id: Uuid): Assistant? =
    getAssistantById(id) ?: getMainAssistant()

fun Settings.getEffectiveDisplaySetting(assistant: Assistant?): DisplaySetting {
    val ui = assistant?.uiSettings
    return displaySetting.copy(
        chatInputStyle = ui?.chatInputStyle?.let { runCatching { ChatInputStyle.valueOf(it) }.getOrNull() }
            ?: displaySetting.chatInputStyle,
        showUserAvatar = ui?.showUserAvatar ?: displaySetting.showUserAvatar,
        showModelIcon = ui?.showAssistantAvatar ?: displaySetting.showModelIcon,
        showAssistantBubbles = ui?.showAssistantBubbles ?: displaySetting.showAssistantBubbles,
        showTokenUsage = ui?.showTokenUsage ?: displaySetting.showTokenUsage,
        autoCloseThinking = ui?.autoCloseThinking ?: displaySetting.autoCloseThinking,
        showMessageJumper = ui?.showMessageJumper ?: displaySetting.showMessageJumper,
        messageJumperOnLeft = ui?.messageJumperOnLeft ?: displaySetting.messageJumperOnLeft,
        fontSizeRatio = ui?.fontSizeRatio ?: displaySetting.fontSizeRatio,
        codeBlockAutoWrap = ui?.codeBlockAutoWrap ?: displaySetting.codeBlockAutoWrap,
        codeBlockAutoCollapse = ui?.codeBlockAutoCollapse ?: displaySetting.codeBlockAutoCollapse,
        showContextStacks = ui?.showContextStacks ?: displaySetting.showContextStacks,
        wechatMode = ui?.wechatMode ?: displaySetting.wechatMode,
    )
}

/**
 * 主智能体选举（纯函数，可单测）：保证 assistants 中有且仅有一个 isMain。
 * - 恰好一个：原样返回。
 * - 多个：保留列表顺序第一个 isMain，其余清除。
 * - 零个：列表首位设为主智能体（2026-11 取消全局当前助手后，不再有「当前选中」参与选举）。
 */
internal fun electMainAssistant(assistants: List<Assistant>): List<Assistant> {
    if (assistants.isEmpty()) return assistants
    val mainCount = assistants.count { it.isMain }
    if (mainCount == 1) return assistants
    val firstMainIndex = assistants.indexOfFirst { it.isMain }
    return assistants.mapIndexed { index, assistant ->
        val shouldBeMain = when {
            mainCount == 0 -> index == 0
            else -> index == firstMainIndex
        }
        if (shouldBeMain) assistant.copy(isMain = true) else assistant.copy(isMain = false)
    }
}

fun Settings.getSelectedTTSProvider(): TTSProviderSetting? =
    ttsProviders.find { it.id == selectedTTSProviderId } ?: ttsProviders.firstOrNull()

fun Settings.getSelectedASRProvider(): ASRProviderSetting? =
    asrProviders.find { it.id == selectedASRProviderId } ?: asrProviders.firstOrNull()

fun Model.findProvider(providers: List<ProviderSetting>, checkOverwrite: Boolean = true): ProviderSetting? {
    val provider = providers.find { p -> p.models.any { it.id == this.id } } ?: return null
    if (checkOverwrite && this.providerOverwrite != null) return this.providerOverwrite!!.copyProvider(
        proxy = provider.proxy,
        models = emptyList()
    )
    return provider
}

internal val DEFAULT_ASSISTANT_ID = Uuid.parse("0950e2dc-9bd5-4801-afa3-aa887aa36b4e")
internal val DEFAULT_ASSISTANTS = listOf(
    Assistant(
        id = DEFAULT_ASSISTANT_ID,
        name = "Evolia",
        avatar = Avatar.Resource(me.rerere.rikkahub.R.drawable.default_generical_pfp),
        temperature = 0.6f,
        systemPrompt = "你是用户创造的ai",
        isMain = true,
        // 2026-11-19：本地工具一律跟随助手开关（Release 不再强制注入），
        // 首装默认模板补齐原 Release 强制清单，保持默认能力不回退
        localTools = listOf(
            LocalToolOption.ScheduleManagement,
            LocalToolOption.JavascriptEngine,
            LocalToolOption.DeviceControl,
            LocalToolOption.PythonEngine,
            LocalToolOption.AgentAutomation,
            LocalToolOption.WebPageReader,
            LocalToolOption.PeekUser,
            LocalToolOption.UpdateProfile,
            LocalToolOption.TimeSense,
            LocalToolOption.RadioStation,
        )
    )
)
val DEFAULT_SYSTEM_TTS_ID = Uuid.parse("026a01a2-c3a0-4fd5-8075-80e03bdef200")
private val DEFAULT_TTS_PROVIDERS = listOf(TTSProviderSetting.SystemTTS(id = DEFAULT_SYSTEM_TTS_ID, name = ""))

val DEFAULT_SYSTEM_ASR_ID = Uuid.parse("7a8b9c0d-1e2f-3a4b-8c9d-0e1f2a3b4c5d")
val DEFAULT_EVOLIA_ASR_ID = Uuid.parse("9c0d1e2f-3a4b-5c6d-0e1f-2a3b4c5d6e7f")
val DEFAULT_ONLINE_ASR_ID = Uuid.parse("8b9c0d1e-2f3a-4b5c-9d0e-1f2a3b4c5d6e")
val DEFAULT_LOCAL_SENSEVOICE_ASR_ID = Uuid.parse("a1b2c3d4-5e6f-7a8b-9c0d-1e2f3a4b5c6d")
private val DEFAULT_ASR_PROVIDERS = listOf(
    ASRProviderSetting.SystemASR(id = DEFAULT_SYSTEM_ASR_ID, name = ""),
    ASRProviderSetting.EvoliaASR(id = DEFAULT_EVOLIA_ASR_ID, name = ""),
    ASRProviderSetting.OnlineASR(id = DEFAULT_ONLINE_ASR_ID, name = ""),
    ASRProviderSetting.LocalSenseVoiceASR(id = DEFAULT_LOCAL_SENSEVOICE_ASR_ID, name = "")
)

// 静音时段不自动播放语音
fun Settings.isMuteTime(): Boolean {
    if (!displaySetting.muteTimeEnabled) return false
    val start = displaySetting.muteTimeStart
    val end = displaySetting.muteTimeEnd
    if (start.isNullOrBlank() || end.isNullOrBlank()) return false

    return runCatching {
        val now = java.time.LocalTime.now()
        // 增加格式化支持，确保解析稳健
        val formatter = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
        val startTime = java.time.LocalTime.parse(start, formatter)
        val endTime = java.time.LocalTime.parse(end, formatter)

        if (startTime.isBefore(endTime)) {
            // 同一天：例如 02:00 - 05:00
            now.isAfter(startTime) && now.isBefore(endTime)
        } else {
            // 跨天：例如 23:00 - 07:00
            now.isAfter(startTime) || now.isBefore(endTime)
        }
    }.getOrDefault(false)
}

// 默认唤醒词：你好艾芙 (n i h a o a i f u)
// 格式：每行一个，拼音 tokens（空格分隔）@ 显示文本
const val DEFAULT_WAKE_WORDS = "n i h a o a i f u @ 你好艾芙"

/** 每日寄语的默认署名 */
const val DEFAULT_DAILY_QUOTE_AUTHOR = "Evolia"
