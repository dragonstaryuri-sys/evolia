package me.rerere.rikkahub.ui.pages.assistant.detail

import android.app.Application
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.yield
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.Provider
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.MessageChunk
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getEffectiveDisplaySetting
import me.rerere.rikkahub.core.data.db.dao.ChatEpisodeDAO
import me.rerere.rikkahub.core.data.db.entity.ChatEpisodeEntity
import me.rerere.rikkahub.core.data.db.entity.ChatMessageEntity
import me.rerere.rikkahub.core.data.db.entity.TokenUsageEntity
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.core.data.model.AssistantMemory
import me.rerere.rikkahub.core.data.model.Tag
import me.rerere.rikkahub.core.data.repository.MemoryRepository
import me.rerere.rikkahub.core.data.repository.ConversationRepository
import me.rerere.rikkahub.core.data.repository.AgentTaskRepository
import me.rerere.rikkahub.core.data.repository.AssistantExtendedStateRepository
import me.rerere.rikkahub.core.data.repository.AgentMonitorTaskRepository
import me.rerere.rikkahub.core.data.repository.ProfileHistoryRepository
import me.rerere.rikkahub.core.data.db.entity.AgentTaskEntity
import me.rerere.rikkahub.core.data.db.entity.AgentMonitorTaskEntity
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedField
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedFieldUpdate
import me.rerere.rikkahub.core.data.db.entity.AssistantExtendedStateEntity
import me.rerere.rikkahub.core.data.db.entity.ProfileHistoryEntity
import me.rerere.rikkahub.core.data.db.entity.MemoryType
import me.rerere.rikkahub.core.data.db.entity.ChatSegmentEntity
import me.rerere.rikkahub.core.data.db.entity.fieldValue
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.core.data.ai.prompts.DEFAULT_MEMORY_OPTIMIZATION_PROMPT
import me.rerere.rikkahub.core.data.ai.prompts.DEFAULT_FULL_SUMMARY_PROMPT
import me.rerere.rikkahub.core.data.ai.prompts.DEFAULT_TEMP_SUMMARY_PROMPT_TEMPLATE
import me.rerere.rikkahub.core.data.ai.prompts.applyPlaceholders
import me.rerere.rikkahub.core.data.ai.prompts.getDefaultMasterMemoryPrompt
import me.rerere.rikkahub.core.data.utils.KeywordExtractor
import me.rerere.rikkahub.core.data.utils.VectorUtils
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.core.data.ai.EmbeddingService
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.util.Locale
import java.time.LocalDate
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.toInstant
import me.rerere.rikkahub.core.data.model.toMessageNode
import me.rerere.rikkahub.core.data.model.Conversation
import java.time.Instant

private const val TAG = "AssistantDetailVM"

// 扩展资料自动保存：停止输入达到该时长后提交一个修改批次
private const val EXTENDED_SAVE_DEBOUNCE_MS = 500L
// "已保存"状态短暂展示的时长，之后回到 Idle
private const val EXTENDED_SAVED_DISPLAY_MS = 2000L

// 安全解码：损坏消息返回 null + 记日志，绝不闪退
private fun decodeUIMessageSafe(entity: ChatMessageEntity, tagExtra: Any? = null): UIMessage? =
    runCatching { JsonInstant.decodeFromString<UIMessage>(entity.contentJson) }.getOrNull()
        ?: run {
            Log.e(TAG, "decodeUIMessageSafe: 损坏消息 id=${entity.id} extra=$tagExtra; 预览=${entity.contentJson.take(150)}…")
            null
        }

/**
 * 【问题4 修复】把 ChatMessageEntity 转成 L1 summary 的文本行。
 * 非 USER/ASSISTANT 角色的消息（TOOL 等）返回 null。
 * 解码失败不再静默 return@mapNotNull 丢弃 → 输出 "[损坏消息占位]" 兜底行，
 * 避免时间戳已经推进、该消息内容却永久丢失的黑洞。
 */
private fun summarizeContentLineForDetail(entity: ChatMessageEntity, tagExtra: Any? = null): String? {
    val uiMsg = decodeUIMessageSafe(entity, tagExtra)
    if (uiMsg != null) {
        if (uiMsg.role != me.rerere.ai.core.MessageRole.USER &&
            uiMsg.role != me.rerere.ai.core.MessageRole.ASSISTANT) return null
        return "${uiMsg.role}: ${uiMsg.toContentText().take(500)}"
    }
    val preview = entity.contentJson.take(80).replace("\n", " ")
    return "[损坏消息占位 id=${entity.id.take(8)}…]: <无法解码 JSON> 预览=$preview"
}


@Serializable
data class AssistantMemoryOp(
    val op: String,
    val id: Int? = null,
    val content: String? = null
)

class AssistantDetailVM(
    private val id: String,
    private val settingsStore: SettingsStore,
    private val memoryRepository: MemoryRepository,
    private val conversationRepository: ConversationRepository,
    private val context: Application,
    private val chatEpisodeDAO: ChatEpisodeDAO,
    private val providerManager: ProviderManager,
    private val agentTaskRepository: AgentTaskRepository,
    private val extendedStateRepository: AssistantExtendedStateRepository,
    private val agentMonitorTaskRepository: AgentMonitorTaskRepository,
    private val embeddingService: EmbeddingService,
    private val profileHistoryRepository: ProfileHistoryRepository,
    private val chatService: me.rerere.rikkahub.service.ChatService,
    private val appScope: me.rerere.rikkahub.AppScope,
) : ViewModel() {
    private val assistantId = try {
        Uuid.parse(id)
    } catch (e: Exception) {
        Uuid.NIL
    }

    val settings: StateFlow<Settings> =
        settingsStore.settingsFlow.stateIn(viewModelScope, SharingStarted.Lazily, Settings.dummy())

    val assistant: StateFlow<Assistant> = settingsStore
        .settingsFlow
        .map { settings ->
            settings.assistants.find { it.id == assistantId } ?: Assistant()
        }.stateIn(
            scope = viewModelScope, started = SharingStarted.Lazily, initialValue = Assistant()
        )

    /**
     * 当前助手档案的历史版本流（按时间倒序）。一次修改批次（自动保存防抖批次
     * 或一次 update_profile 工具调用）算一个版本，仅保留最近 3 个版本
     * （清理逻辑在仓库层 saveSnapshotBeforeUpdate 时触发）。
     */
    val assistantProfileHistory: StateFlow<List<ProfileHistoryEntity>> =
        profileHistoryRepository
            .getHistoryFlow(
                targetType = ProfileHistoryEntity.TARGET_ASSISTANT,
                targetId = assistantId.toString()
            )
            .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    /**
     * 数据库扩展状态流（哨兵包装：区分"未加载"与"空记录"）。
     * 编辑页不再直接消费它，而是消费 [extendedEditState] 的字段级合并结果。
     */
    private val extendedDbState: StateFlow<ExtendedDbSource> =
        extendedStateRepository.getStateByIdFlow(assistantId.toString())
            .map { ExtendedDbSource.Loaded(it ?: AssistantExtendedStateEntity(assistantId.toString())) }
            .stateIn(viewModelScope, SharingStarted.Lazily, ExtendedDbSource.NotLoaded)

    // ════════ 扩展资料自动保存协调 ════════
    // UI 只负责展示与转发输入；草稿、防抖、批次保存、冲突检测都在 VM 协调。

    // 未保存的字段草稿（field -> 值）。保存成功且值未被再次编辑后移除。
    private val editDirty = MutableStateFlow<Map<AssistantExtendedField, String>>(emptyMap())

    // 每个字段最近一次"以数据库为准"的基线值：初始为首次加载值，保存成功后更新为落库值。
    // 冲突检测用它区分"AI 改了同字段"与"用户自己上一批保存的结果"。
    private val savedBaseline = MutableStateFlow<Map<AssistantExtendedField, String>>(emptyMap())

    // 已提交、等待 Room 回显确认的字段（field -> 已提交值）。保存成功后不能立即清除
    // dirty：Room Flow 回显前，合并结果会短暂回退为旧库值并回写 TextField，导致光标
    // 重置（中文选词间隔常超防抖时长，必现"光标跳回词前"）。回显一致后才由
    // [reconcilePendingConfirm] 清除草稿，整个空窗期合并结果稳定为用户文本。
    private val pendingConfirm = MutableStateFlow<Map<AssistantExtendedField, String>>(emptyMap())

    private val _extendedSaveState = MutableStateFlow<ExtendedSaveState>(ExtendedSaveState.Idle)
    private val saveMutex = Mutex()
    private var debounceJob: Job? = null
    private var saveJob: Job? = null
    private var savedResetJob: Job? = null

    val extendedSaveState: StateFlow<ExtendedSaveState> = _extendedSaveState.asStateFlow()

    /**
     * 编辑页 UI 状态：数据库最新值与本地草稿按字段合并（dirty 字段取草稿值，
     * 其余字段跟随数据库实时同步外部更新），并推导同字段外部冲突集合。
     */
    val extendedEditState: StateFlow<ExtendedEditUiState> = combine(
        extendedDbState, editDirty, savedBaseline
    ) { source, dirty, baseline ->
        when (source) {
            ExtendedDbSource.NotLoaded -> ExtendedEditUiState(draft = null)
            is ExtendedDbSource.Loaded -> ExtendedEditUiState(
                draft = mergeExtendedDraft(source.entity, dirty),
                conflictFields = detectFieldConflicts(source.entity, dirty, baseline)
            )
        }
    }.stateIn(viewModelScope, SharingStarted.Lazily, ExtendedEditUiState(draft = null))

    init {
        // 首次从数据库加载成功后，用库值初始化保存基线（compareAndSet 保证只填一次）；
        // 每次 Room 发射都做回显对账（见 reconcilePendingConfirm）
        viewModelScope.launch {
            extendedDbState.collect { source ->
                if (source is ExtendedDbSource.Loaded) {
                    savedBaseline.compareAndSet(
                        emptyMap(), source.entity.toExtendedFieldMap()
                    )
                    reconcilePendingConfirm(source.entity)
                }
            }
        }
    }

    /** 用户编辑某字段：更新草稿并重启防抖计时；改回基线值视为未修改。 */
    fun onFieldEdited(field: AssistantExtendedField, value: String) {
        if (!extendedEditState.value.loaded) return // 数据库未加载，忽略输入
        ensureBaseline()
        editDirty.update { current ->
            if (value == savedBaseline.value[field]) current - field else current + (field to value)
        }
        scheduleDebouncedSave()
    }

    /** 用户选择采用外部（AI）更新的字段版本：放弃该字段草稿，以数据库最新值为准，不产生写库。 */
    fun adoptExternalValue(field: AssistantExtendedField) {
        val entity = (extendedDbState.value as? ExtendedDbSource.Loaded)?.entity ?: return
        editDirty.update { it - field }
        savedBaseline.update { it + (field to entity.fieldValue(field)) }
    }

    /** 保存失败后的手动重试入口。 */
    fun retrySave() {
        if (_extendedSaveState.value != ExtendedSaveState.Failed) return
        launchSave()
    }

    /**
     * 页面退出兜底：取消防抖计时，把尚未提交的修改交给 [AppScope] 完成保存。
     * 保存任务的生命周期独立于 viewModelScope（详情页退出时 VM 可能被清理并取消
     * 协程），因此不用 NonCancellable 掩盖问题，而是让兜底保存运行在应用级作用域；
     * 仅当整个 App 退出时才会被统一取消。已运行中的 VM 保存循环自然结束后，
     * 剩余未提交字段由这里接管继续保存。
     */
    fun flushPendingEdits() {
        debounceJob?.cancel()
        debounceJob = null
        if (editDirty.value.isEmpty()) return
        val running = saveJob
        appScope.launch {
            running?.join()
            if (editDirty.value.isEmpty()) return@launch
            runSaveLoop()
        }
    }

    private fun scheduleDebouncedSave() {
        debounceJob?.cancel()
        debounceJob = viewModelScope.launch {
            delay(EXTENDED_SAVE_DEBOUNCE_MS)
            launchSave()
        }
    }

    private fun launchSave() {
        if (editDirty.value.isEmpty()) return
        if (saveJob?.isActive == true) return // 保存循环会自动拾取防抖期间产生的新修改
        saveJob = viewModelScope.launch { runSaveLoop() }
    }

    /**
     * 保存循环：每轮取 dirty 快照调用统一字段级更新入口（事务内合并 + 历史），
     * 只清除"值仍与快照一致"的字段（保存期间的新编辑留给下一批），
     * 连续批次全程保持 Saving，dirty 清空后才展示 Saved，避免状态闪烁。
     */
    private suspend fun runSaveLoop() {
        while (editDirty.value.isNotEmpty()) {
            val snapshot = editDirty.value.toMap()
            if (snapshot.isEmpty()) break
            saveMutex.withLock {
                val batch = editDirty.value.filterKeys { snapshot.containsKey(it) }
                if (batch.isNotEmpty()) {
                    _extendedSaveState.value = ExtendedSaveState.Saving
                    try {
                        val updates = batch.map { AssistantExtendedFieldUpdate(it.key, it.value) }
                        val result = withContext(Dispatchers.IO) {
                            extendedStateRepository.updateFieldsWithHistory(
                                assistantId = assistantId.toString(),
                                updates = updates,
                                batchId = System.currentTimeMillis()
                            )
                        }
                        if (result.hasChanges) {
                            // 等待 Room 回显后由 reconcilePendingConfirm 清除草稿：
                            // 立即清除会让合并结果短暂回退为旧库值并回写 TextField，
                            // 导致光标重置（中文输入法选词间隔常超防抖时长，必现）
                            pendingConfirm.update { it + batch }
                        } else {
                            // 无实际差异（库值已等于提交值，Room 不会再发射）：
                            // 清除后合并结果不变，不存在光标回退风险
                            editDirty.update { current ->
                                val remaining = current.toMutableMap()
                                batch.forEach { (field, value) ->
                                    if (remaining[field] == value) remaining.remove(field)
                                }
                                remaining
                            }
                            savedBaseline.update { it + batch }
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        Log.w(TAG, "saveExtendedState failed, draft kept", e)
                        _extendedSaveState.value = ExtendedSaveState.Failed
                        return // 草稿保留在 dirty 中，等待重试 / 下次编辑重新触发
                    }
                }
            }
        }
        if (editDirty.value.isEmpty()) {
            _extendedSaveState.value = ExtendedSaveState.Saved
            scheduleSavedReset()
        }
    }

    private fun scheduleSavedReset() {
        savedResetJob?.cancel()
        savedResetJob = viewModelScope.launch {
            delay(EXTENDED_SAVED_DISPLAY_MS)
            if (_extendedSaveState.value == ExtendedSaveState.Saved) {
                _extendedSaveState.value = ExtendedSaveState.Idle
            }
        }
    }

    /** 极端竞态兜底：编辑早于基线初始化时，用当前数据库值补齐基线（只填一次）。 */
    private fun ensureBaseline() {
        if (savedBaseline.value.isNotEmpty()) return
        val entity = (extendedDbState.value as? ExtendedDbSource.Loaded)?.entity ?: return
        savedBaseline.compareAndSet(emptyMap(), entity.toExtendedFieldMap())
    }

    /**
     * Room 回显对账：库值与已提交值一致的字段，清除草稿并把基线推进到库值；
     * 不一致的字段保留草稿（保存期间又编辑 / 外部抢先写入同字段），由冲突检测兜底。
     * 对账清除后合并结果仍等于用户文本（库值 == 提交值），TextField 不会被回写
     * 不同值，光标保持稳定。
     */
    private fun reconcilePendingConfirm(entity: AssistantExtendedStateEntity) {
        val pending = pendingConfirm.value
        if (pending.isEmpty()) return
        var confirmed: MutableMap<AssistantExtendedField, String>? = null
        pending.forEach { (field, value) ->
            if (entity.fieldValue(field) == value) {
                (confirmed ?: mutableMapOf<AssistantExtendedField, String>().also { confirmed = it })[field] = value
            }
        }
        val matched = confirmed ?: return
        editDirty.update { current ->
            val remaining = current.toMutableMap()
            matched.forEach { (field, value) ->
                if (remaining[field] == value) remaining.remove(field)
            }
            remaining
        }
        savedBaseline.update { it + matched }
        pendingConfirm.update { it - matched.keys }
    }

    val tokenUsageHistory: StateFlow<List<TokenUsageEntity>> = conversationRepository
        .getRecentTokenUsageFlow(assistantId.toString(), days = 7)
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val todayTokenUsage: StateFlow<TokenUsageEntity?> = tokenUsageHistory.map { history ->
        val today = LocalDate.now().toString()
        history.find { it.date == today }
    }.stateIn(viewModelScope, SharingStarted.Lazily, null)

    // 过滤掉已执行的任务，只显示未执行的
    val agentTasks: StateFlow<List<AgentTaskEntity>> = agentTaskRepository
        .getTasksByAssistant(assistantId.toString())
        .map { tasks -> tasks.filter { !it.isExecuted } }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    fun addAgentTask(task: AgentTaskEntity) {
        viewModelScope.launch {
            agentTaskRepository.addTask(task)
        }
    }

    fun deleteAgentTask(task: AgentTaskEntity) {
        viewModelScope.launch {
            agentTaskRepository.deleteTask(task)
        }
    }

    fun updateAgentTaskModel(task: AgentTaskEntity, model: String?) {
        viewModelScope.launch {
            agentTaskRepository.updateTask(task.copy(model = model))
        }
    }

    // 获取监视器任务
    val monitorTasks: StateFlow<List<AgentMonitorTaskEntity>> = agentMonitorTaskRepository
        .getTasksByAssistant(assistantId.toString())
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    fun deleteMonitorTask(task: AgentMonitorTaskEntity) {
        viewModelScope.launch {
            agentMonitorTaskRepository.deleteTask(task)
        }
    }

    val mcpServerConfigs: StateFlow<List<McpServerConfig>> = settingsStore.settingsFlow
        .map { it.mcpServers }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val tags: StateFlow<List<Tag>> = settingsStore.settingsFlow
        .map { it.assistantTags }
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val episodes: StateFlow<List<ChatEpisodeEntity>> = chatEpisodeDAO.getEpisodesOfAssistantFlow(assistantId.toString())
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    val segments: StateFlow<List<AssistantMemory>> = memoryRepository.getSegmentsOfAssistantFlow(assistantId.toString())
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    // 修正：判断是否存在任何级别的记忆 (L1-L3)
    val hasMemories: StateFlow<Boolean> = combine(
        memoryRepository.getMemoriesOfAssistantFlow(assistantId.toString()),
        segments
    ) { core, segs ->
        core.isNotEmpty() || segs.isNotEmpty()
    }.stateIn(viewModelScope, SharingStarted.Lazily, false)

    val hasLorebooks: StateFlow<Boolean> = assistant.map { it.enabledLorebookIds.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.Lazily, false)

    val episodeStats: StateFlow<EpisodeStats> = combine(
        memoryRepository.getMemoriesOfAssistantFlow(assistantId.toString()),
        segments
    ) { core, segs ->
        EpisodeStats(
            totalEpisodes = segs.size,
            averageSignificance = 0.0, // Segments don't have significance in the same way
            coreMemoryCount = core.size
        )
    }.stateIn(viewModelScope, SharingStarted.Lazily, EpisodeStats(0, 0.0, 0))

    val systemPromptTokenCount: StateFlow<Int> = assistant.map { estimateTokens(it.systemPrompt) }
        .stateIn(viewModelScope, SharingStarted.Lazily, 0)

    private val _memorySearchQuery = MutableStateFlow("")
    val memorySearchQuery = _memorySearchQuery.asStateFlow()

    fun updateMemorySearchQuery(query: String) {
        _memorySearchQuery.value = query
    }

    val memories: StateFlow<List<AssistantMemory>> = combine(
        memoryRepository.getMemoriesOfAssistantFlow(assistantId.toString()),
        segments,
        _memorySearchQuery
    ) { coreMemories, segmentList, query ->
        val core = coreMemories.map { it.copy(content = it.content) }
        val l1Memories = segmentList.map {
            it.copy(id = -it.id) // Use negative ID for segments in the list to distinguish from core
        }
        val allMemories = core + l1Memories
        if (query.isBlank()) allMemories else allMemories.filter { it.content.contains(query, ignoreCase = true) }
    }.stateIn(
        scope = viewModelScope, started = SharingStarted.Lazily, initialValue = emptyList()
    )

    // Embedding model is a global-only setting — no per-assistant override.
    val currentEmbeddingModelId: StateFlow<String> = settings
        .map { it.embeddingModelId.toString() }
        .stateIn(
            scope = viewModelScope, started = SharingStarted.Lazily, initialValue = ""
        )

    // 重排序模型现在仅使用全局配置
    val currentRerankModelId: StateFlow<String?> = settings
        .map { it.rerankModelId?.toString() }
        .stateIn(
            scope = viewModelScope, started = SharingStarted.Lazily, initialValue = null
        )

    private val _isOptimizing = MutableStateFlow(false)
    val isOptimizing = _isOptimizing.asStateFlow()

    // 记忆优化进度：current=当前处理的分组序号(从1开始)；total=总分组数；为 null 表示未在优化或进入后续 embedding 阶段
    private val _optimizeProgress = MutableStateFlow<OptimizeProgress?>(null)
    val optimizeProgress = _optimizeProgress.asStateFlow()

    private val _isConsolidating = MutableStateFlow(false)
    val isConsolidating = _isConsolidating.asStateFlow()

    private val _isArchivingL1 = MutableStateFlow(false)
    val isArchivingL1 = _isArchivingL1.asStateFlow()

    private val _isRegeneratingSegment = MutableStateFlow(false)
    val isRegeneratingSegment = _isRegeneratingSegment.asStateFlow()

    private val _embeddingProgress = MutableStateFlow<EmbeddingProgress?>(null)
    val embeddingProgress = _embeddingProgress.asStateFlow()

    private var consolidationJob: Job? = null

    private var segmentRegenJob: Job? = null

    fun cancelSegmentRegeneration() {
        segmentRegenJob?.cancel()
    }

    fun runManualConsolidation(
        consolidateEpisodes: Boolean = true,
        updateMaster: Boolean = true
    ) {
        if (updateMaster && !consolidateEpisodes) {
            val request =
                androidx.work.OneTimeWorkRequestBuilder<me.rerere.rikkahub.service.MemoryConsolidationWorker>()
                    .setInputData(
                        androidx.work.workDataOf(
                            "ASSISTANT_ID" to assistantId.toString(),
                            "FORCE_MASTER" to true,
                            "IS_MANUAL" to true
                        )
                    )
                    .build()
            androidx.work.WorkManager.getInstance(context).enqueue(request)
            setSnackbarMessage(context.getString(R.string.master_memory_update_started))
            return
        }

        if (_isConsolidating.value) return
        consolidationJob = viewModelScope.launch {
            _isConsolidating.value = true
            try {
                val currentSettings = settings.value
                val currentAssistant = assistant.value
                // 轻量元数据扫描（8.7 红线：禁止为筛选候选全量水合全部会话），
                // 完整会话（含消息 / temporarySummaries）一律在循环内按需 getConversationById
                val conversationMetas = conversationRepository.getConversationMetasOfAssistant(currentAssistant.id)

                val modelId = currentAssistant.memoryModelId ?: currentSettings.memoryModelId
                val model = currentSettings.findModelById(modelId) ?: error("No model found")
                val providerSetting = model.findProvider(currentSettings.providers) ?: error("No provider found")
                val handler = providerManager.getProviderByType(providerSetting)

                var episodicSuccessCount = 0
                if (consolidateEpisodes) {
                    val existingEpisodes = chatEpisodeDAO.getEpisodesOfAssistant(currentAssistant.id.toString())
                    val episodeMap = existingEpisodes.associateBy { it.conversationId }

                    // 候选筛选：挂起调用逐会话计数（禁止 runBlocking 阻塞主线程）
                    val toConsolidateCandidates = conversationMetas.filter { meta ->
                        val existing = episodeMap[meta.id.toString()]
                        val anchorTime = existing?.endTime ?: 0L
                        conversationRepository.countNewMessages(meta.id.toString(), anchorTime) >= 4
                    }

                    for (meta in toConsolidateCandidates) {
                        yield()
                        val conv = conversationRepository.getConversationById(meta.id) ?: continue
                        val existingEpisode = episodeMap[conv.id.toString()]
                        val anchorTime = existingEpisode?.endTime ?: 0L
                        val newMessagesEntities = conversationRepository.getMessagesForSummary(conv.id.toString(), anchorTime)
                        val newMessages = newMessagesEntities.mapNotNull {
                            decodeUIMessageSafe(it, tagExtra = "consolidate:${conv.id}")
                        }

                        val summary = if (newMessages.isEmpty() && existingEpisode != null) {
                            existingEpisode.content
                        } else {
                            generateConversationSummary(
                                handler = handler,
                                providerSetting = providerSetting,
                                model = model,
                                assistantName = currentAssistant.name,
                                previousSummary = existingEpisode?.content,
                                messages = newMessages,
                                temporarySummaries = conv.temporarySummaries
                            )
                        }

                        if (summary.isNotBlank()) {
                            val episode = ChatEpisodeEntity(
                                id = existingEpisode?.id ?: 0,
                                assistantId = currentAssistant.id.toString(),
                                conversationId = conv.id.toString(),
                                content = summary,
                                startTime = newMessagesEntities.firstOrNull()?.createdAt ?: conv.createAt.toEpochMilli(),
                                endTime = newMessagesEntities.lastOrNull()?.createdAt ?: conv.updateAt.toEpochMilli(),
                                significance = conv.currentMessages.size,
                                lastAccessedAt = System.currentTimeMillis()
                            )
                            memoryRepository.saveEpisode(episode)
                            conversationRepository.markAsConsolidated(conv.id)
                            episodicSuccessCount++
                        }
                    }
                }

                var updatedMasterContent: String? = null
                if (updateMaster && currentAssistant.enableMasterMemory) {
                    yield()
                    // 与 MemoryConsolidationWorker 的 L3 素材选择一致：元数据排序取前 10 个候选，
                    // 再按需拉取完整会话过滤（currentMessages.size >= 2），最多取 5 个会话，
                    // 避免为构建上下文把全部会话载入内存
                    val targetConversations = conversationMetas
                        .sortedByDescending { it.updateAt.toEpochMilli() }
                        .take(10)
                        .mapNotNull { conversationRepository.getConversationById(it.id) }
                        .filter { it.currentMessages.size >= 2 }
                        .take(5)
                        .reversed()
                    val contextParts = mutableListOf<String>()
                    for (conv in targetConversations) {
                        val summary = chatEpisodeDAO.getEpisodeByConversationId(conv.id.toString())?.content
                        if (!summary.isNullOrBlank()) {
                            contextParts.add("Conversation Summary: $summary")
                        } else {
                            contextParts.add(
                                "Recent Messages:\n${
                                    conv.currentMessages.takeLast(20)
                                        .joinToString("\n") { "${it.role}: ${it.toContentText().take(300)}" }
                                }"
                            )
                        }
                    }
                    val recentContext = contextParts.joinToString("\n\n---\n\n")
                    if (recentContext.isNotBlank()) {
                        updatedMasterContent = updateMasterMemory(
                            handler, providerSetting, model,
                            currentAssistant.name,
                            currentAssistant.masterMemoryContent,
                            recentContext,
                            currentAssistant.masterMemoryPrompt.ifBlank {
                                getDefaultMasterMemoryPrompt(currentAssistant.isMain)
                            }
                        )
                    }
                }

                val now = System.currentTimeMillis()
                val resultDesc = buildString {
                    if (episodicSuccessCount > 0) append("Consolidated $episodicSuccessCount episodes. ")
                    if (updatedMasterContent != null) append("Master Memory updated. ")
                    if (length == 0) append("No new items to consolidate.")
                }.trim()

                settingsStore.update { settings ->
                    settings.copy(
                        assistants = settings.assistants.map {
                            if (it.id == currentAssistant.id) {
                                it.copy(
                                    lastConsolidationTime = if (episodicSuccessCount > 0 || updatedMasterContent != null) now else it.lastConsolidationTime,
                                    lastConsolidationResult = resultDesc,
                                    masterMemoryContent = updatedMasterContent ?: it.masterMemoryContent,
                                    lastMasterMemoryUpdate = if (updatedMasterContent != null) now else it.lastMasterMemoryUpdate
                                )
                            } else it
                        }
                    )
                }
                setSnackbarMessage(resultDesc)
            } catch (e: Exception) {
                if (e !is CancellationException) {
                    Log.e(TAG, "Consolidation failed", e)
                    setSnackbarMessage("Error: ${e.message}")

                    // 将错误也持久化到 lastConsolidationResult，以便 UI 展示
                    val failedAssistant = assistant.value
                    settingsStore.update { settings ->
                        settings.copy(
                            assistants = settings.assistants.map {
                                if (it.id == failedAssistant.id) {
                                    it.copy(
                                        lastConsolidationResult = "Error: ${e.message ?: "Unknown error"}"
                                    )
                                } else it
                            }
                        )
                    }
                }
            } finally {
                _isConsolidating.value = false
                consolidationJob = null
            }
        }
    }

    fun cancelConsolidation() {
        consolidationJob?.cancel()
    }

    fun performManualL1Archive() {
        if (_isArchivingL1.value) return
        viewModelScope.launch {
            _isArchivingL1.value = true
            try {
                val currentAssistant = assistant.value
                val currentSettings = settings.value
                val lastConvId = currentAssistant.lastConversationId
                if (lastConvId.isNullOrBlank()) {
                    setSnackbarMessage(context.getString(R.string.manual_archive_l1_no_messages))
                    return@launch
                }

                var conversation = conversationRepository.getConversationById(Uuid.parse(lastConvId))
                if (conversation == null) {
                    setSnackbarMessage(context.getString(R.string.manual_archive_l1_no_messages))
                    return@launch
                }
                val wechatMode = currentSettings.getEffectiveDisplaySetting(currentAssistant).wechatMode
                val baseThreshold = currentAssistant.detailMemoryThreshold.coerceAtLeast(2)
                val threshold = if (wechatMode) baseThreshold * 2 else baseThreshold
                val modelId = currentAssistant.summarizerModelId ?: currentSettings.summarizerModelId
                val model = currentSettings.findModelById(modelId)
                if (model == null) {
                    setSnackbarMessage(context.getString(R.string.manual_archive_l1_no_model))
                    return@launch
                }
                val providerSetting = model.findProvider(currentSettings.providers) ?: run {
                    setSnackbarMessage(context.getString(R.string.manual_archive_l1_no_model))
                    return@launch
                }
                val handler = providerManager.getProviderByType(providerSetting) as? Provider<ProviderSetting> ?: run {
                    setSnackbarMessage(context.getString(R.string.manual_archive_l1_no_model))
                    return@launch
                }

                var archiveCount = 0

                // 【问题1 + 问题3 修复】外层 while：复合游标(时间+ID)每批 100 条循环查 DB。
                // 解决「只查一次 100 条，剩余的永久跳过」。
                outer@ while (true) {
                    val freshConv = conversationRepository.getConversationById(Uuid.parse(lastConvId))
                        ?: break@outer
                    conversation = freshConv

                    val dbBatch = conversationRepository.getMessagesForSegmentSummary(
                        convId = lastConvId,
                        lastSummarizedTime = freshConv.lastSummarizedMessageTime,
                        lastSummarizedId = freshConv.lastSummarizedMessageId,
                        limit = 100
                    )
                    if (dbBatch.size < 2) break@outer

                    var processedInThisDbBatch = 0
                    inner@ while (processedInThisDbBatch < dbBatch.size) {
                        val currentBatch = dbBatch.drop(processedInThisDbBatch).take(threshold)
                        if (currentBatch.size < 2) {
                            // 内层不足 2 条：若 DB 已满 100，下一轮外层重新拼；否则直接推游标防死循环
                            if (dbBatch.size < 100) {
                                val lastMsg = dbBatch.last()
                                val c1 = freshConv.copy(
                                    lastSummarizedMessageTime = lastMsg.createdAt,
                                    lastSummarizedMessageId = lastMsg.id,
                                    lastRefreshTime = System.currentTimeMillis()
                                )
                                conversationRepository.updateConversation(c1)
                            }
                            break@inner
                        }

                        // 【问题4 修复】损坏消息解码失败不再跳过 → 占位行参与 summary 文本
                        val text = currentBatch.mapNotNull { entity ->
                            summarizeContentLineForDetail(entity, tagExtra = "detailSummary")
                        }.joinToString("\n")

                        if (text.isBlank()) {
                            val lastMsg = currentBatch.last()
                            val c2 = freshConv.copy(
                                lastSummarizedMessageTime = lastMsg.createdAt,
                                lastSummarizedMessageId = lastMsg.id,
                                lastRefreshTime = System.currentTimeMillis()
                            )
                            conversationRepository.updateConversation(c2)
                            processedInThisDbBatch += currentBatch.size
                            continue
                        }

                        val locale = Locale.getDefault().displayName
                        val prompt = DEFAULT_TEMP_SUMMARY_PROMPT_TEMPLATE
                            .replace("{{guidelines}}", currentSettings.tempSummaryGuidelines)
                            .replace("{{new_messages}}", text)
                            .replace("{{locale}}", locale)
                            .replace("{{char}}", currentAssistant.name)

                        val aiResponse = try {
                            val timeoutMs = currentSettings.chatGenerationTimeoutMinutes * 60 * 1000L
                            val response = withTimeoutOrNull(timeoutMs) {
                                handler.generateText(
                                    providerSetting,
                                    listOf(UIMessage.user(prompt)),
                                    TextGenerationParams(model = model, temperature = 0.3f, topP = 1.0f, thinkingBudget = 0)
                                ).choices.firstOrNull()?.message?.toContentText()
                            }
                            if (response == null) {
                                setSnackbarMessage(context.getString(R.string.manual_archive_l1_timeout))
                                null
                            } else if (response.isBlank()) {
                                Log.w(TAG, "AI returned blank response for L1 archive")
                                setSnackbarMessage(context.getString(R.string.manual_archive_l1_empty_summary))
                                null
                            } else {
                                response
                            }
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (e: Exception) {
                            Log.e(TAG, "L1 Summarization error", e)
                            setSnackbarMessage("Error: " + (e.localizedMessage ?: e.message ?: "Unknown error"))
                            null
                        }

                        if (!aiResponse.isNullOrBlank()) {
                            val backgroundRegex = Regex("""\[(?:Background|背景)\][:：]?\s*(.*)""", RegexOption.IGNORE_CASE)
                            val keywordsRegex = Regex("""\[(?:Keywords|关键词)\][:：]?\s*(.*)""", RegexOption.IGNORE_CASE)
                            val backgroundMatch = backgroundRegex.find(aiResponse)?.groupValues?.get(1)?.trim()
                            val keywordsMatch = keywordsRegex.find(aiResponse)?.groupValues?.get(1)?.trim()
                            // content 仅存背景：剔除可能混入的 [Keywords]/[关键词] 标签及其同行的内容
                            val finalBackground = (backgroundMatch
                                ?: aiResponse.lines().firstOrNull { it.isNotBlank() && !it.startsWith("[") }
                                ?: aiResponse)
                                .replace(keywordsRegex, "")
                                .trim()
                            val aiKeywords = keywordsMatch ?: ""
                            val mergedKeywords = if (aiKeywords.isNotBlank()) {
                                aiKeywords.split(Regex("[,，、；;]"))
                                    .map { it.trim().lowercase() }
                                    .filter { it.isNotBlank() }
                                    .distinct()
                                    .joinToString(",")
                            } else {
                                KeywordExtractor.extract(finalBackground)
                            }

                            val fullContextualContent = "[Background]: " + finalBackground + "\n[Original Text]:\n" + text
                            val embeddingResult = try {
                                embeddingService.embedWithModelId(fullContextualContent, currentAssistant.id.toString())
                            } catch (e: Exception) {
                                null
                            }

                            val segment = ChatSegmentEntity(
                                assistantId = currentAssistant.id.toString(),
                                conversationId = lastConvId,
                                content = finalBackground,
                                keywords = mergedKeywords,
                                startMessageIndex = -1,
                                endMessageIndex = -1,
                                startTime = currentBatch.first().createdAt,
                                endTime = currentBatch.last().createdAt,
                                embedding = embeddingResult?.embeddings?.firstOrNull()
                                    ?.let { VectorUtils.fromList(it) },
                                embeddingModelId = embeddingResult?.modelId
                            )
                            memoryRepository.saveSegment(segment)
                            val lastMsg = currentBatch.last()
                            val updatedConv = freshConv.copy(
                                lastSummarizedMessageTime = lastMsg.createdAt,
                                lastSummarizedMessageId = lastMsg.id,
                                lastRefreshTime = System.currentTimeMillis()
                            )
                            conversationRepository.updateConversation(updatedConv)
                            archiveCount++
                            processedInThisDbBatch += currentBatch.size
                        } else {
                            break@outer
                        }
                    }

                    if (dbBatch.size < 100) break@outer
                }

                if (archiveCount > 0) {
                    setSnackbarMessage(context.getString(R.string.manual_archive_l1_success, archiveCount))
                } else {
                    setSnackbarMessage(context.getString(R.string.manual_archive_l1_nothing_to_archive))
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                Log.e(TAG, "Manual L1 archive failed", e)
                setSnackbarMessage("Error: " + (e.localizedMessage ?: e.message ?: "Unknown error"))
            } finally {
                _isArchivingL1.value = false
            }
        }
    }

    fun optimizeMemories() {
        viewModelScope.launch {
            if (_isOptimizing.value) return@launch
            _isOptimizing.value = true
            try {
                val currentSettings = settings.value
                val currentAssistant = assistant.value
                val allMemories = memories.value

                val coreMemories = allMemories.filter { it.id > 0 }

                if (coreMemories.isEmpty()) {
                    setSnackbarMessage(context.getString(R.string.memory_optimize_no_change))
                    return@launch
                }

                // 在耗时的相似度检索之前先设置初始进度，让加载遮罩立即显示
                _optimizeProgress.value = OptimizeProgress(0, 0)

                val modelId = currentAssistant.memoryModelId ?: currentSettings.memoryModelId
                val model = currentSettings.findModelById(modelId) ?: error("No model")
                val providerSetting = model.findProvider(currentSettings.providers) ?: error("No provider")
                val handler = providerManager.getProviderByType(providerSetting)

                var totalUpdated = 0
                var totalDeleted = 0
                var totalAdded = 0

                if (coreMemories.isNotEmpty()) {
                    val coreGroups = memoryRepository.findSimilarCoreMemoryGroups(assistantId.toString(), 0.6f)
                    val totalGroups = coreGroups.size
                    _optimizeProgress.value = OptimizeProgress(0, totalGroups)
                    for ((index, group) in coreGroups.withIndex()) {
                        _optimizeProgress.value = OptimizeProgress(index + 1, totalGroups)
                        val result = processOptimizationGroup(
                            handler as me.rerere.ai.provider.Provider<me.rerere.ai.provider.ProviderSetting>,
                            providerSetting,
                            model,
                            group,
                            null
                        )
                        totalUpdated += result.updated
                        totalDeleted += result.deleted
                        totalAdded += result.added
                    }
                    // 进入 embedding 重新生成阶段，交由 embeddingProgress 接管进度展示
                    _optimizeProgress.value = null
                }

                setSnackbarMessage(
                    context.getString(
                        R.string.memory_optimize_success,
                        totalUpdated,
                        totalDeleted,
                        totalAdded
                    )
                )

                _embeddingProgress.value = EmbeddingProgress(0, 1, true)
                try {
                    val (success, failed) = memoryRepository.regenerateEmbeddings(assistantId.toString()) { current, total ->
                        _embeddingProgress.value = EmbeddingProgress(current, total, true)
                    }
                    if (success == 0 && failed == 0) {
                        // No-op
                    } else if (failed > 0) {
                        setSnackbarMessage(context.getString(R.string.embedding_gen_completed, success, failed))
                    } else {
                        setSnackbarMessage(context.getString(R.string.embedding_gen_success, success))
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Regenerate embeddings during optimize failed", e)
                    val errorMessage = e.localizedMessage ?: e.message ?: context.getString(R.string.backup_page_unknown_error)
                    setSnackbarMessage(context.getString(R.string.assistant_memory_embedding_failed_with_reason, errorMessage))
                }
                _embeddingProgress.value = null
            } catch (e: Exception) {
                Log.e(TAG, "Optimization failed", e)
                setSnackbarMessage("Error: ${e.message}")
            } finally {
                _isOptimizing.value = false
                _optimizeProgress.value = null
                _embeddingProgress.value = null
            }
        }
    }

    private suspend fun generateConversationSummary(
        handler: me.rerere.ai.provider.Provider<*>,
        providerSetting: me.rerere.ai.provider.ProviderSetting,
        model: me.rerere.ai.provider.Model,
        assistantName: String,
        previousSummary: String?,
        messages: List<UIMessage>,
        temporarySummaries: List<String> = emptyList()
    ): String {
        val messagesText = messages.joinToString("\n") { "${it.role}: ${it.toContentText().take(1000)}" }
        val detailText = if (temporarySummaries.isNotEmpty()) {
            "\n### Tactical Details:\n" + temporarySummaries.joinToString("\n") { "- $it" }
        } else ""

        val prompt =
            DEFAULT_FULL_SUMMARY_PROMPT
                .applyPlaceholders(
                    "previous_summary" to previousSummary + detailText,
                    "new_messages" to messagesText,
                    "locale" to Locale.getDefault().displayName,
                    "char" to assistantName
                )

        val h = handler as Provider<ProviderSetting>
        val resp = h.generateText(
            providerSetting,
            listOf(UIMessage.user(prompt)),
            TextGenerationParams(model = model, temperature = 0.3f, topP = 1.0f, thinkingBudget = 0)
        )
        return resp.choices.firstOrNull()?.message?.toContentText()?.trim() ?: ""
    }

    private suspend fun generateSegmentSummary(
        handler: me.rerere.ai.provider.Provider<*>,
        providerSetting: me.rerere.ai.provider.ProviderSetting,
        model: me.rerere.ai.provider.Model,
        assistantName: String,
        messages: List<UIMessage>
    ): String {
        // Implement segment summarization if needed
        return ""
    }

    private suspend fun updateMasterMemory(
        handler: me.rerere.ai.provider.Provider<*>,
        providerSetting: me.rerere.ai.provider.ProviderSetting,
        model: me.rerere.ai.provider.Model,
        assistantName: String,
        existingArchive: String,
        newContext: String,
        systemPrompt: String
    ): String {
        val locale = Locale.getDefault().displayName
        val finalSystemPrompt = systemPrompt.applyPlaceholders(
            "char" to assistantName,
            "locale" to locale
        )

        val inputPrompt =
            "Current Date: ${LocalDate.now()}\n\n# Existing Memory Archive:\n${existingArchive.ifBlank { "(Empty)" }}\n\n# New Conversation Context:\n$newContext\n\nPlease provide the fully updated Memory Archive incorporating all relevant new information."
        val h = handler as me.rerere.ai.provider.Provider<me.rerere.ai.provider.ProviderSetting>
        val resp = h.generateText(
            providerSetting,
            listOf(UIMessage.system(finalSystemPrompt), UIMessage.user(inputPrompt)),
            TextGenerationParams(model = model, temperature = 0.2f, topP = 1.0f)
        )
        return resp.choices.firstOrNull()?.message?.toContentText()?.trim() ?: ""
    }

    private data class OptimizationResult(val updated: Int, val deleted: Int, val added: Int)

    private suspend fun processOptimizationGroup(
        handler: me.rerere.ai.provider.Provider<me.rerere.ai.provider.ProviderSetting>,
        providerSetting: me.rerere.ai.provider.ProviderSetting,
        model: me.rerere.ai.provider.Model,
        group: List<AssistantMemory>,
        contextEpisodic: String?
    ): OptimizationResult {
        var updated = 0
        var deleted = 0
        var added = 0

        val groupIds = group.map { it.id }
        val groupText = group.joinToString("\n") { "(ID: ${it.id}): ${it.content}" }

        val prompt = DEFAULT_MEMORY_OPTIMIZATION_PROMPT
            .applyPlaceholders(
                "groupText" to groupText,
                "locale" to Locale.getDefault().displayName
            )

        try {
            val response =
                handler.generateText(providerSetting, listOf(UIMessage.user(prompt)), TextGenerationParams(model, 0.1f))
            val resultText = response.choices.firstOrNull()?.message?.toContentText() ?: ""

            var jsonString = if (resultText.contains("[") && resultText.contains("]")) {
                resultText.substring(resultText.indexOf("["), resultText.lastIndexOf("]") + 1)
            } else resultText

            jsonString = jsonString
                .replace(Regex("""("id":\s*)(-?\d+)\""""), "$1$2")
                .replace(Regex("""("id":\s*)"(-?\d+)""""), "$1$2")

            val json = Json { ignoreUnknownKeys = true; isLenient = true }

            val root = try {
                json.parseToJsonElement(jsonString)
            } catch (e: Exception) {
                return OptimizationResult(0, 0, 0)
            }

            if (root !is JsonArray) {
                return OptimizationResult(0, 0, 0)
            }

            root.forEach { element ->
                if (element !is JsonObject) return@forEach
                val op = element["op"]?.jsonPrimitive?.contentOrNull ?: ""
                val id = element["id"]?.jsonPrimitive?.intOrNull ?: element["id"]?.jsonPrimitive?.intOrNull
                val contentElement = element["content"]
                val contentString = when {
                    contentElement == null || contentElement is JsonNull -> null
                    contentElement is JsonPrimitive -> contentElement.contentOrNull
                    contentElement is JsonObject -> {
                        contentElement["content"]?.jsonPrimitive?.contentOrNull
                            ?: contentElement["Content"]?.jsonPrimitive?.contentOrNull
                            ?: contentElement.toString()
                    }

                    else -> contentElement.toString()
                }

                when (op) {
                    "update" -> if (id != null) {
                        if (id > 0) {
                            memoryRepository.updateContent(id, contentString ?: "")
                        } else {
                            // Map negative ID back to positive for Segment or Episode
                            val positiveId = kotlin.math.abs(id)
                            // How to know if it was a segment or episode from the AI?
                            // In this VM, we only display Segments as negative IDs now.
                            memoryRepository.updateSegmentContent(positiveId, contentString ?: "")
                        }
                        updated++
                    }

                    "delete" -> if (id != null) {
                        if (groupIds.contains(id)) {
                            deleteMemoryById(id)
                            deleted++
                            Log.i(TAG, "Executed [DELETE] on ID: $id")
                        } else {
                            Log.w(TAG, "!!! [PROTECTED] AI tried to delete ID $id NOT in group. Bypassing.")
                        }
                    }

                    "add" -> {
                        memoryRepository.addMemory(assistantId.toString(), contentString ?: "")
                        added++
                        Log.i(TAG, "Executed [ADD] new memory")
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Group optimization failed", e)
        }

        return OptimizationResult(updated, deleted, added)
    }

    private suspend fun deleteMemoryById(id: Int) {
        if (id > 0) {
            memoryRepository.deleteMemory(id)
        } else {
            val segmentId = kotlin.math.abs(id)
            val segment = memoryRepository.getSegmentById(segmentId)
            if (segment != null) {
                val convId = segment.conversationId
                val startTime = segment.startTime
                val endTime = segment.endTime
                // 2. 执行物理删除
                memoryRepository.deleteSegment(segmentId)

                // 3. 更新会话的水位线，回退到该片段开始之前
                if (!convId.isNullOrBlank()) {
                    val conversation = conversationRepository.getConversationById(kotlin.uuid.Uuid.parse(convId))
                    if (conversation != null && conversation.lastSummarizedMessageTime == endTime) {
                        // 回退到该片段开始时间的前 1 毫秒
                        // 这样 SQL 查询 "created_at > lastTime" 时，就会重新包含原本属于这个片段的消息
                        // 同时清空复合游标 lastSummarizedMessageId → 退化为纯时间戳比较，
                        // 避免「时间戳回退但 ID 仍指向末端消息」造成复合条件失效
                        val newTime = (startTime - 1).coerceAtLeast(0L)
                        val updatedConv = conversation.copy(
                            lastSummarizedMessageTime = newTime,
                            lastSummarizedMessageId = "",
                            contextSummaryUpToIndex = -1
                        )

                        conversationRepository.updateConversation(updatedConv)
                        Log.i(TAG, "最新L1 片段已删除，会话 $convId 进度回退至时间戳: $newTime")
                    } else {
                        Log.i(TAG, "删除非末尾 L1 片段，水位线保持不变")
                    }
                }
            } else {
                memoryRepository.deleteSegment(segmentId)
            }
        }
    }

    val providers: StateFlow<List<ProviderSetting>> =
        settingsStore.settingsFlow.map { it.providers }.stateIn(viewModelScope, SharingStarted.Lazily, emptyList())

    fun update(assistant: Assistant) {
        viewModelScope.launch {
            settingsStore.update { currentSettings ->
                // 强制互斥逻辑：如果当前被设为主智能体，将其余所有智能体设为非主智能体
                val updatedAssistants = if (assistant.isMain) {
                    currentSettings.assistants.map {
                        if (it.id == assistant.id) assistant else it.copy(isMain = false)
                    }
                } else {
                    currentSettings.assistants.map {
                        if (it.id == assistant.id) assistant else it
                    }
                }
                currentSettings.copy(assistants = updatedAssistants)
            }
        }
    }

    fun updateTags(tagIds: List<Uuid>, updatedTags: List<Tag>) {
        viewModelScope.launch {
            val currentAssistant = assistant.value
            settingsStore.update { currentSettings ->
                currentSettings.copy(
                    assistants = currentSettings.assistants.map {
                        if (it.id == currentAssistant.id) it.copy(tags = tagIds) else it
                    },
                    assistantTags = updatedTags
                )
            }
        }
    }

    fun addMemory(memory: AssistantMemory) {
        viewModelScope.launch { memoryRepository.addMemory(assistantId.toString(), memory.content) }
    }

    fun updateMemory(memory: AssistantMemory) {
        viewModelScope.launch {
            // runCatching：记忆可能已被并发删除/清理（AI 工具、批量优化等），
            // updateContent 对不存在的 id 会抛 IllegalStateException 直接崩溃
            runCatching {
                if (memory.type == MemoryType.SEGMENT) {
                    memoryRepository.updateSegmentContent(kotlin.math.abs(memory.id), memory.content)
                } else if (memory.id < 0) {
                    // Fallback for negative IDs if type is not set correctly
                    memoryRepository.updateSegmentContent(kotlin.math.abs(memory.id), memory.content)
                } else {
                    memoryRepository.updateContent(memory.id, memory.content)
                }
            }.onFailure { e ->
                Log.e(TAG, "Failed to update memory ${memory.id}", e)
            }
        }
    }

    fun deleteMemory(memory: AssistantMemory) {
        viewModelScope.launch { deleteMemoryById(memory.id) }
    }

    /**
     * 重新生成某个片段记忆 (L1 Segment) 的 content 与 keywords。
     * 取该片段 startTime~endTime 之间的原始聊天记录，调用摘要模型重新生成。
     * 不做嵌入：用户可自行点击右上角“重新嵌入”按钮完成嵌入。
     *
     * @param memory 目标片段记忆（id 为负，内部会取绝对值定位 segment）
     * @param requirement 用户对本段记忆的优化要求，可为空
     */
    fun regenerateSegment(memory: AssistantMemory, requirement: String?) {
        if (_isRegeneratingSegment.value) return
        segmentRegenJob = viewModelScope.launch {
            _isRegeneratingSegment.value = true
            try {
                val segmentId = kotlin.math.abs(memory.id)
                val segment = memoryRepository.getSegmentById(segmentId)
                if (segment == null) {
                    setSnackbarMessage(context.getString(R.string.segment_regenerate_no_segment))
                    return@launch
                }
                val convId = segment.conversationId
                if (convId.isNullOrBlank()) {
                    setSnackbarMessage(context.getString(R.string.segment_regenerate_no_segment))
                    return@launch
                }

                // 【版本污染修复】改用 getMessagesByTimeRangeForSegment，JOIN 节点表按
                // order_index = select_index 只取当前选中版本，避免同一节点多个版本
                // （刷新追加版本场景）污染 segment 摘要，与 ChatService 自动 summarize
                // 的版本过滤策略保持一致。
                val messageEntities = conversationRepository.getMessagesByTimeRangeForSegment(
                    convId = convId,
                    startTime = segment.startTime,
                    endTime = segment.endTime
                )
                if (messageEntities.size < 2) {
                    setSnackbarMessage(context.getString(R.string.segment_regenerate_no_messages))
                    return@launch
                }

                val text = messageEntities.mapNotNull { entity ->
                    summarizeContentLineForDetail(entity, tagExtra = "regenSegment:$segmentId")
                }.joinToString("\n")
                if (text.isBlank()) {
                    setSnackbarMessage(context.getString(R.string.segment_regenerate_no_messages))
                    return@launch
                }

                val currentAssistant = assistant.value
                val currentSettings = settings.value
                val modelId = currentAssistant.summarizerModelId ?: currentSettings.summarizerModelId
                val model = currentSettings.findModelById(modelId)
                if (model == null) {
                    setSnackbarMessage(context.getString(R.string.manual_archive_l1_no_model))
                    return@launch
                }
                val providerSetting = model.findProvider(currentSettings.providers) ?: run {
                    setSnackbarMessage(context.getString(R.string.manual_archive_l1_no_model))
                    return@launch
                }
                val handler = providerManager.getProviderByType(providerSetting) as? Provider<ProviderSetting> ?: run {
                    setSnackbarMessage(context.getString(R.string.manual_archive_l1_no_model))
                    return@launch
                }

                val locale = Locale.getDefault().displayName
                var prompt = DEFAULT_TEMP_SUMMARY_PROMPT_TEMPLATE
                    .replace("{{guidelines}}", currentSettings.tempSummaryGuidelines)
                    .replace("{{new_messages}}", text)
                    .replace("{{locale}}", locale)
                    .replace("{{char}}", currentAssistant.name)
                if (!requirement.isNullOrBlank()) {
                    prompt += "\n\n**用户对本段记忆的额外优化要求（请严格遵循）**：\n$requirement"
                }

                // 改为流式调用：首字超时 30s + 整体请求兜底超时 2min
                // 适配首字很快但整体加载缓慢的海外中转模型，避免误判取消
                val firstTokenTimeoutMs = 30_000L
                val overallTimeoutMs = 120_000L
                var firstTokenTimedOut = false
                var streamError: Exception? = null

                val aiResponse: String? = try {
                    val stream = handler.streamText(
                        providerSetting,
                        listOf(UIMessage.user(prompt)),
                        TextGenerationParams(model = model, temperature = 0.3f, topP = 1.0f, thinkingBudget = 0)
                    )
                    coroutineScope {
                        val channel = Channel<MessageChunk>(Channel.UNLIMITED)
                        val producer = launch {
                            try {
                                stream.collect { channel.send(it) }
                            } finally {
                                channel.close()
                            }
                        }
                        try {
                            withTimeoutOrNull(overallTimeoutMs) {
                                // 首字超时：30s 内未收到任何 chunk 即判超时
                                val firstResult = withTimeoutOrNull(firstTokenTimeoutMs) {
                                    channel.receiveCatching()
                                }
                                if (firstResult == null) {
                                    firstTokenTimedOut = true
                                    return@withTimeoutOrNull null
                                }
                                val firstChunk = firstResult.getOrNull()
                                if (firstChunk == null) {
                                    // 流在首字到达前就关闭了（空响应），交由外层判为整体超时
                                    return@withTimeoutOrNull null
                                }
                                val sb = StringBuilder()
                                sb.append(firstChunk.choices.firstOrNull()?.delta?.toContentText() ?: "")
                                while (true) {
                                    val chunk = channel.receiveCatching().getOrNull() ?: break
                                    sb.append(chunk.choices.firstOrNull()?.delta?.toContentText() ?: "")
                                }
                                sb.toString()
                            }
                        } finally {
                            producer.cancel()
                        }
                    }
                } catch (cancel: CancellationException) {
                    setSnackbarMessage(context.getString(R.string.segment_regenerate_cancelled))
                    throw cancel
                } catch (e: Exception) {
                    Log.e(TAG, "Regenerate segment streaming failed", e)
                    streamError = e
                    null
                }

                if (aiResponse.isNullOrBlank()) {
                    val msgRes = when {
                        // 网络错误等异常优先于超时提示
                        streamError != null -> R.string.segment_regenerate_error
                        firstTokenTimedOut -> R.string.segment_regenerate_timeout_first_token
                        else -> R.string.segment_regenerate_timeout_overall
                    }
                    setSnackbarMessage(context.getString(msgRes))
                    return@launch
                }

                val backgroundRegex = Regex("""\[(?:Background|背景)\][:：]?\s*(.*)""", RegexOption.IGNORE_CASE)
                val keywordsRegex = Regex("""\[(?:Keywords|关键词)\][:：]?\s*(.*)""", RegexOption.IGNORE_CASE)
                val backgroundMatch = backgroundRegex.find(aiResponse)?.groupValues?.get(1)?.trim()
                val keywordsMatch = keywordsRegex.find(aiResponse)?.groupValues?.get(1)?.trim()
                // content 仅存背景：剔除可能混入的 [Keywords]/[关键词] 标签及其同行的内容
                val finalBackground = (backgroundMatch
                    ?: aiResponse.lines().firstOrNull { it.isNotBlank() && !it.startsWith("[") }
                    ?: aiResponse)
                    .replace(keywordsRegex, "")
                    .trim()
                val aiKeywords = keywordsMatch ?: ""
                val mergedKeywords = if (aiKeywords.isNotBlank()) {
                    aiKeywords.split(Regex("[,，、；;]"))
                        .map { it.trim().lowercase() }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString(",")
                } else {
                    KeywordExtractor.extract(finalBackground)
                }

                // 不嵌入：清空 embedding/embeddingModelId，让 UI 显示“无嵌入”徽章，
                // 用户自行点击右上角“重新嵌入”按钮完成嵌入
                val updatedSegment = segment.copy(
                    content = finalBackground,
                    keywords = mergedKeywords,
                    embedding = null,
                    embeddingModelId = null
                )
                memoryRepository.saveSegment(updatedSegment)
                setSnackbarMessage(context.getString(R.string.segment_regenerate_success))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                Log.e(TAG, "Regenerate segment failed", e)
                setSnackbarMessage("Error: " + (e.localizedMessage ?: e.message ?: "Unknown error"))
            } finally {
                _isRegeneratingSegment.value = false
                segmentRegenJob = null
            }
        }
    }

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage = _snackbarMessage.asStateFlow()
    fun setSnackbarMessage(message: String?) {
        _snackbarMessage.value = message
    }

    fun clearSnackbarMessage() {
        _snackbarMessage.value = null
    }

    val needsEmbeddingRegeneration: StateFlow<Boolean> =
        combine(memories, currentEmbeddingModelId) { list, modelId ->
            list.any { !it.hasEmbedding || (it.embeddingModelId != null && it.embeddingModelId != modelId) }
        }.stateIn(viewModelScope, SharingStarted.Lazily, false)
    private val _retrievalResults = MutableStateFlow<List<Pair<AssistantMemory, Float>>>(emptyList())
    val retrievalResults = _retrievalResults.asStateFlow()

    fun testRetrieval(query: String) {
        viewModelScope.launch {
            val currentAssistant = assistant.value
            val results = memoryRepository.retrieveRelevantMemoriesWithScores(
                assistantId = assistantId.toString(),
                query = query,
                limit = currentAssistant.ragLimit,
                similarityThreshold = currentAssistant.ragSimilarityThreshold,
                mode = currentAssistant.memoryRetrievalMode
            )
            _retrievalResults.value = results.map { it.first.copy(content = it.first.content) to it.second }
        }
    }

    fun regenerateEmbeddings() {
        viewModelScope.launch {
            _embeddingProgress.value = EmbeddingProgress(0, 1, true)
            try {
                val (success, failed) = memoryRepository.regenerateEmbeddings(assistantId.toString()) { c, t ->
                    _embeddingProgress.value = EmbeddingProgress(c, t, true)
                }
                if (success == 0 && failed == 0) {
                    setSnackbarMessage(context.getString(R.string.embedding_gen_none))
                } else if (failed > 0) {
                    setSnackbarMessage(context.getString(R.string.embedding_gen_completed, success, failed))
                } else {
                    setSnackbarMessage(context.getString(R.string.embedding_gen_success, success))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Regenerate embeddings failed", e)
                val errorMessage = e.localizedMessage ?: e.message ?: context.getString(R.string.backup_page_unknown_error)
                setSnackbarMessage(context.getString(R.string.assistant_memory_embedding_failed_with_reason, errorMessage))
            } finally {
                _embeddingProgress.value = null
            }
        }
    }

    fun importConversation(title: String, messages: List<UIMessage>) {
        viewModelScope.launch {
            val convId = Uuid.random()
            val conversation = Conversation(
                id = convId,
                assistantId = assistantId,
                title = title,
                messageNodes = messages.map { it.toMessageNode(convId) },
                createAt = Instant.now(),
                updateAt = Instant.now()
            )
            conversationRepository.insertConversation(conversation)
            setSnackbarMessage("会话导入成功")
        }
    }

    fun consolidateMemories(isFullScan: Boolean) {
        val request = androidx.work.OneTimeWorkRequestBuilder<me.rerere.rikkahub.service.MemoryConsolidationWorker>()
            .setInputData(androidx.work.workDataOf("FULL_SCAN" to isFullScan, "ASSISTANT_ID" to assistantId.toString()))
            .build(); androidx.work.WorkManager.getInstance(context).enqueue(request)
    }

    /**
     * 一键清空该智能体的所有对话及片段记忆。
     * 删除 chat_messages / chat_message_nodes (CASCADE) / chat_segments / chat_episodes。
     * 同时清除 ChatService 内存缓存中该智能体的会话，让对话页面 UI 即时刷新。
     */
    fun clearConversationsAndSegmentMemory() {
        viewModelScope.launch {
            try {
                conversationRepository.clearConversationsAndSegmentMemory(assistantId)
                chatService.clearConversationsOfAssistantFromCache(assistantId)
                setSnackbarMessage(context.getString(R.string.clear_conversations_and_segments_success))
            } catch (e: Exception) {
                Log.e(TAG, "clearConversationsAndSegmentMemory failed", e)
                setSnackbarMessage("Error: ${e.localizedMessage ?: e.message ?: "Unknown error"}")
            }
        }
    }

    fun estimateTokens(text: String): Int = text.length / 4
    val averageMemoryLength = memoryRepository.getAverageMemoryLength(assistantId.toString())
        .stateIn(viewModelScope, SharingStarted.Lazily, 150)
    val estimatedMemoryCapacity =
        assistant.map { (it.maxTokenUsage / 50).coerceAtLeast(10) }.stateIn(viewModelScope, SharingStarted.Lazily, 10)
}


data class EmbeddingProgress(val current: Int, val total: Int, val isRunning: Boolean)
data class OptimizeProgress(val current: Int, val total: Int)
data class EpisodeStats(val totalEpisodes: Int, val averageSignificance: Double, val coreMemoryCount: Int)

/**
 * 助手扩展档案 -> 历史版本 fieldKey 映射（委托 [AssistantExtendedField] 枚举，单一来源）。
 * fieldKey 必须与 LocalTools.update_profile 工具使用的键保持一致，
 * 否则手动保存产生的历史无法渲染到 UI 对应字段下方。
 */
fun AssistantExtendedStateEntity.toHistoryFieldMap(): Map<String, String> =
    AssistantExtendedField.entries.associate { it.key to fieldValue(it) }
