package me.rerere.rikkahub.core.data.repository

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.room.RoomDatabase
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import me.rerere.rikkahub.core.data.db.dao.*
import me.rerere.rikkahub.core.data.db.entity.*
import me.rerere.rikkahub.core.data.model.Conversation
import me.rerere.rikkahub.core.data.model.MessageNode
import me.rerere.rikkahub.core.data.model.normalizeMessageNodes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.TokenUsage
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.common.deleteChatFiles
import me.rerere.ai.ui.CALL_DECISION_INSTRUCTION
import me.rerere.ai.ui.MessageSource
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import java.time.Instant
import java.time.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import me.rerere.rikkahub.core.data.model.Assistant
import kotlin.uuid.Uuid
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock

class ConversationRepository(
    private val context: Context,
    private val db: RoomDatabase,
    private val conversationDAO: ConversationDAO,
    val chatMessageDAO: ChatMessageDAO,
    private val chatEpisodeDAO: ChatEpisodeDAO,
    private val chatSegmentDAO: ChatSegmentDAO,
    private val dailyActivityDAO: DailyActivityDAO,
    private val tokenUsageDAO: TokenUsageDAO,
    private val scheduleDAO: ScheduleDAO,
    private val callRecordDao: CallRecordDao,
    private val chatUnreadDAO: ChatUnreadDAO,
) {
    companion object {
        private const val PAGE_SIZE = 30
        private const val INITIAL_LOAD_SIZE = 100
        private const val TAG = "ConversationRepo"

        // 分批加载消息时每批的最大节点数。
        // CursorWindow 默认上限约 2MB，content_json 单条可能达数十 KB，
        // 50 个节点 × 数条消息 × 数十 KB 已接近安全边界。
        private const val MESSAGE_LOAD_CHUNK_SIZE = 50

        private const val CALL_CONTROL_TOOL_NAME = "call_control"

        // 通话删除时间窗口（与未接通触发轮兜底共用）：
        // 窗口起点相对 callCreateTime 前移 30s（覆盖时钟偏差），
        // 终点后移 130s（响铃超时上限 125s + 余量）。
        private const val CALL_DELETE_WINDOW_START_OFFSET = 30_000L
        private const val CALL_DELETE_WINDOW_END_OFFSET = 130_000L

        /**
         * 判断消息是否归属指定通话（删除通话记录时的关联删除/内存同步共用判定）。
         * - 通话归属消息：`UIMessage.callId` 精确匹配（接通通话的转写/状态标记/决策指令等）。
         * - call_control 触发轮：未接通通话的 assistant 触发轮不带 callId，按 ToolCall 识别。
         * - 旧版拨号决策指令：历史版本创建时未携带 callId（NORMAL 来源），
         *   按「USER + skipContext + 固定决策文案 + 时间窗口」归属，
         *   双重限定防止误删正常聊天消息或其他通话的消息。
         */
        fun isCallRelatedMessageForDelete(msg: UIMessage, callId: String, callCreateTime: Long): Boolean {
            if (msg.callId == callId) return true
            if (!msg.callId.isNullOrBlank()) return false
            val hasCallControlToolCall = msg.parts.any {
                it is UIMessagePart.ToolCall && it.toolName == CALL_CONTROL_TOOL_NAME
            }
            if (hasCallControlToolCall) return true
            if (msg.role != MessageRole.USER || !msg.skipContext) return false
            if (msg.messageSource != MessageSource.NORMAL) return false
            val text = msg.parts.filterIsInstance<UIMessagePart.Text>()
                .joinToString("") { it.text }.trim()
            if (!text.startsWith(CALL_DECISION_INSTRUCTION)) return false
            val msgTimeMs = msg.createdAt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()
            val windowStart = callCreateTime - CALL_DELETE_WINDOW_START_OFFSET
            val windowEnd = callCreateTime + CALL_DELETE_WINDOW_END_OFFSET
            return msgTimeMs in windowStart..windowEnd
        }
    }

    // ------------------------------------------------------------------
    //  安全解码：任何一条 content_json 损坏都不应该让整个页面闪退。
    //  损坏的消息会被替换为「占位消息」，显示原始 JSON 前 N 字以便排查。
    // ------------------------------------------------------------------
    private fun decodeUIMessageSafely(entity: ChatMessageEntity): UIMessage {
        return runCatching { JsonInstant.decodeFromString<UIMessage>(entity.contentJson) }
            .getOrElse { ex ->
                Log.e(TAG, "decodeUIMessageSafely: 损坏消息 id=${entity.id} conv=${entity.conversationId}", ex)
                Log.e(TAG, "decodeUIMessageSafely: 完整原始 contentJson=\n${entity.contentJson}")
                val preview = entity.contentJson.take(500)
                UIMessage(
                    id = runCatching { Uuid.parse(entity.id) }.getOrDefault(Uuid.random()),
                    role = MessageRole.ASSISTANT,
                    parts = listOf(
                        UIMessagePart.Text(text = "\n[此消息已损坏，无法显示]\n原始内容预览：$preview…")
                    ),
                    createdAt = Clock.System.now()
                        .toLocalDateTime(TimeZone.currentSystemDefault()),
                    skipContext = true
                ).also { it.isPlaceholder = true }
            }
    }

    private fun List<ChatMessageEntity>.decodeMessagesSafely(): List<UIMessage> =
        this.filter { !it.isDeleted }.map { decodeUIMessageSafely(it) }

    /**
     * 分批加载多个节点的消息，避免单次 IN 查询返回过多 content_json 导致
     * CursorWindow (2MB) 溢出闪退。
     */
    private suspend fun loadMessagesForNodes(
        nodes: List<ChatMessageNodeEntity>
    ): Map<String, List<ChatMessageEntity>> {
        if (nodes.isEmpty()) return emptyMap()
        return nodes.map { it.id }
            .chunked(MESSAGE_LOAD_CHUNK_SIZE)
            .flatMap { batch -> chatMessageDAO.getMessagesByNodeIds(batch) }
            .groupBy { it.nodeId }
    }

    /**
     * 获取所有智能体的最后一条消息内容（高效版）。
     * 若该智能体最近一次活动是通话，则优先显示通话记录（通话时长 / 已挂断）。
     */
    fun getAssistantsLastMessagesFlow(): Flow<Map<Uuid, String>> {
        val messagesFlow = conversationDAO.getAssistantsLastMessagesFlow()
        val callRecordsFlow = callRecordDao.getLatestByAllAssistants()
        return combine(messagesFlow, callRecordsFlow) { msgList, callRecords ->
            val callRecordByAssistant = callRecords.associateBy { it.assistantId }
            msgList.associate { result ->
                val assistantId = Uuid.parse(result.assistantId)
                val callRecord = callRecordByAssistant[result.assistantId]
                // 通话记录比最后一条普通消息更新时，优先展示通话信息
                val useCallPreview = callRecord != null &&
                    (result.content.isNullOrEmpty() || callRecord.createTime > result.createdAt)
                val preview = if (useCallPreview && callRecord != null) {
                    callRecordPreviewText(callRecord)
                } else {
                    result.content?.let { json ->
                        try {
                            JsonInstant.decodeFromString<UIMessage>(json).toPreviewText()
                        } catch (e: Exception) {
                            ""
                        }
                    } ?: ""
                }
                assistantId to preview
            }
        }.flowOn(Dispatchers.IO)
    }

    /** 通话记录预览文本：统一显示「语音通话」。 */
    private fun callRecordPreviewText(record: CallRecordEntity): String {
        return "[语音通话]"
    }


    suspend fun getLatestConversation(assistantId: Uuid): Conversation? {
        return conversationDAO.getRecentConversationsOfAssistantAnyMode(
            assistantId = assistantId.toString(),
            limit = 1
        ).firstOrNull()?.let { fetchFullConversation(it) }
    }


    fun getConversationsOfAssistant(assistantId: Uuid): Flow<List<Conversation>> {
        return conversationDAO
            .getConversationsOfAssistant(assistantId.toString())
            .map { list -> fetchFullConversations(list) }
    }

    /**
     * 获取助手最新会话 ID（按更新时间，忽略置顶）。
     * 供定时任务/后台回调等自动化路径定位会话——禁止再用 getAllConversations/getConversationsOfAssistant
     * 全量水合只为了取一条 ID（历史 OOM 根因之一：全库会话+旧版 nodes 列整串载入内存）。
     */
    suspend fun getLatestConversationIdOfAssistant(assistantId: Uuid): Uuid? = withContext(Dispatchers.IO) {
        conversationDAO.getLatestConversationIdOfAssistant(assistantId.toString())
            ?.let { runCatching { Uuid.parse(it) }.getOrNull() }
    }

    /**
     * 与助手的第一条对话时间（该助手名下最早一条消息节点的创建时间），没有任何对话时返回 null。
     * 供桌面小组件推导默认相伴日期；只取聚合值，不加载消息内容。
     */
    suspend fun getFirstConversationTimeOfAssistant(assistantId: Uuid): Long? = withContext(Dispatchers.IO) {
        chatMessageDAO.getEarliestNodeTimeOfAssistant(assistantId.toString())
    }

    /**
     * 助手全部会话的轻量元数据列表（不含任何消息内容、不加载节点行）。
     * 供 MemoryConsolidationWorker 等需要遍历全部会话做计数/排序的批量扫描场景；
     * 需要消息内容时再按会话调用 [getConversationById]，避免一次性把全部会话载入内存。
     */
    suspend fun getConversationMetasOfAssistant(assistantId: Uuid): List<Conversation> = withContext(Dispatchers.IO) {
        conversationDAO.getConversationMetasOfAssistant(assistantId.toString()).map { conversationSummaryToConversation(it) }
    }

    /**
     * 助手默认会话 ID（置顶优先，与 [getConversationsOfAssistant] 列表序一致）的轻量版。
     */
    suspend fun getFirstConversationMetaIdOfAssistant(assistantId: Uuid): Uuid? = withContext(Dispatchers.IO) {
        conversationDAO.getFirstConversationMetaOfAssistant(assistantId.toString())
            ?.let { runCatching { Uuid.parse(it.id) }.getOrNull() }
    }

    fun getConversationsOfAssistantAnyMode(assistantId: Uuid): Flow<List<Conversation>> {
        return conversationDAO
            .getConversationsOfAssistantAnyMode(assistantId.toString())
            .map { list -> fetchFullConversations(list) }
    }

    // 只取最后更新时间在 startTimeThreshold 之后的会话（含全部 messageNodes）
    // 用途：日记生成时避免把历史所有会话全量加载到内存
    fun getConversationsOfAssistantAnyModeAfter(
        assistantId: Uuid,
        startTimeThreshold: Long,
        loadAllMessages: Boolean = false
    ): Flow<List<Conversation>> {
        return conversationDAO
            .getConversationsOfAssistantAnyModeAfter(assistantId.toString(), startTimeThreshold)
            .map { list -> fetchFullConversations(list, loadAllMessages = loadAllMessages) }
    }


    fun getConversationsOfAssistantPaging(assistantId: Uuid): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = { conversationDAO.getConversationsOfAssistantPaging(assistantId.toString()) }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    fun searchConversations(titleKeyword: String): Flow<List<Conversation>> {
        return conversationDAO
            .searchConversations(titleKeyword)
            .map { list -> fetchFullConversations(list) }
    }


    fun searchConversationsOfAssistantPaging(assistantId: Uuid, titleKeyword: String): Flow<PagingData<Conversation>> = Pager(
        config = PagingConfig(
            pageSize = PAGE_SIZE,
            initialLoadSize = INITIAL_LOAD_SIZE,
            enablePlaceholders = false
        ),
        pagingSourceFactory = { conversationDAO.searchConversationsOfAssistantPaging(assistantId.toString(), titleKeyword) }
    ).flow.map { pagingData ->
        pagingData.map { entity ->
            conversationSummaryToConversation(entity)
        }
    }

    suspend fun getConversationById(uuid: Uuid, targetMessageId: String? = null): Conversation? {
        val entity = conversationDAO.getConversationById(uuid.toString())
        return entity?.let { fetchFullConversation(it, targetMessageId) }
    }


    suspend fun getConversationById(id: String, targetMessageId: String? = null): Conversation? {
        return runCatching { getConversationById(Uuid.parse(id), targetMessageId) }.getOrNull()
    }

    private suspend fun fetchFullConversation(entity: ConversationEntity, targetMessageId: String? = null): Conversation {
        return fetchFullConversations(listOf(entity), targetMessageId).first()
    }

    suspend fun getLatestNodesByAssistant(assistantId: Uuid, limit: Int): List<MessageNode> = withContext(Dispatchers.IO) {
        val nodes = chatMessageDAO.getLatestNodesWithMetadata(assistantId.toString(), limit)
        val messagesByNodeId = loadMessagesForNodes(nodes)
        nodes.map { node -> mapMetadataToNode(node, messagesByNodeId[node.id] ?: emptyList()) }
    }

    // ✨ 修复：添加获取指定会话节点的方法，增加对 timelineCreatedAt 和 orderIndex 的支持
    suspend fun getNodesOfConversation(conversationId: Uuid, limit: Int): List<MessageNode> = withContext(Dispatchers.IO) {
        val nodes = chatMessageDAO.getNodesWithMessagesOfConversation(conversationId.toString(), limit)
        val messagesByNodeId = loadMessagesForNodes(nodes)
        nodes.map { node -> mapMetadataToNode(node, messagesByNodeId[node.id] ?: emptyList()) }
    }

    private suspend fun fetchFullConversations(
        entities: List<ConversationEntity>,
        targetMessageId: String? = null, // ✨ 新增参数：定向水合的目标消息（删除 / 重生成老消息时经 hydrateTargetNodes 传入）
        loadAllMessages: Boolean = false, // 日记生成等场景：加载给定会话的全部节点消息，不做全局 200 条深度限制
        hydrateMessages: Boolean = true // false = 只装载节点占位（元数据扫描场景），不解码任何消息内容
    ): List<Conversation> = withContext(Dispatchers.IO) {
        if (entities.isEmpty()) return@withContext emptyList()
        // 1. 确定我们要加载哪个智能体
        val firstAssistantId = entities.first().assistantId
        // 4. 获取所有涉及的节点占位符（用于 UI 排序和分页定位）
        //     提前到 nodeIdsToLoad 之前，方便 loadAllMessages 分支直接取过滤后会话的全部节点 ID
        val convIds = entities.map { it.id }
        val allNodesRaw = convIds.chunked(900).flatMap { batch ->
            chatMessageDAO.getNodesByConversationIds(batch)
        }.groupBy { it.conversationId }
        // 2. 计算出“待加载消息内容的节点 ID 集合”
        val nodeIdsToLoad = if (!hydrateMessages) {
            // 元数据扫描：不加载任何消息内容
            emptySet()
        } else if (loadAllMessages) {
            // 日记生成等场景：加载给定会话的全部节点消息，不做全局深度限制
            allNodesRaw.values.flatten().map { it.id }
        } else if (!targetMessageId.isNullOrBlank()) {
            // 定向加载：查出该消息的深度，确保加载范围能覆盖到它。
            // 历史搜索浏览走 MessagePaginationManager.loadAroundMessage（纯展示窗口），不经此路径
            val depth = chatMessageDAO.getMessageGlobalDepth(firstAssistantId, targetMessageId)
            chatMessageDAO.getLatestNodeIdsOfAssistant(firstAssistantId, (depth + 20).coerceAtLeast(100))
        } else {
            // 时间戳方案下，加载深度不再依赖 truncateIndex；
            // selectMessagesForGeneration 会按 lastArchivedMessageTime 过滤已归档消息。
            val loadLimit = 200
            chatMessageDAO.getLatestNodeIdsOfAssistant(firstAssistantId, loadLimit)
        }.toSet()
        // 3. 批量获取这些节点的实际消息内容 (contentJson)
        // 使用安全分块大小，避免 content_json 过大导致 CursorWindow 溢出
        val allMessages = if (nodeIdsToLoad.isNotEmpty()) {
            nodeIdsToLoad.chunked(MESSAGE_LOAD_CHUNK_SIZE).flatMap { batch ->
                chatMessageDAO.getMessagesByNodeIds(batch)
            }.groupBy { it.nodeId }
        } else emptyMap()
        // 5. 组装数据
        entities.map { entity ->
            val nodesFromDb = allNodesRaw[entity.id] ?: emptyList()
            val messageNodes = nodesFromDb.sortedBy { it.orderIndex }.map { nodeEntity ->
                // ✨ 关键点：只有在这个节点属于“待加载范围”时，才解析它的内容
                val messages = if (nodeEntity.id in nodeIdsToLoad) {
                    allMessages[nodeEntity.id]?.decodeMessagesSafely() ?: emptyList()
                } else {
                    emptyList() // 否则保持为空消息列表，作为占位符
                }

                MessageNode(
                    id = Uuid.parse(nodeEntity.id),
                    messages = messages,
                    selectIndex = nodeEntity.selectIndex,
                    conversationId = Uuid.parse(nodeEntity.conversationId),
                    timelineCreatedAt = nodeEntity.createdAt,
                    orderIndex = nodeEntity.orderIndex
                )
            }

            // 兼容旧版本字段：仅在会话没有任何节点行（未拆表迁移）且需要内容时才解码。
            // 旧 nodes 列是整会话 JSON，单行可达数 MB——拆表迁移按会话原子完成（全有或全无），
            // 有节点行的会话其节点表必为完整数据，此处整串反序列化纯属浪费（恢复旧备份后的
            // 残留行会让每次批量加载都付出多 MB 的解码代价）。
            val oldNodes = if (hydrateMessages && nodesFromDb.isEmpty()) {
                try {
                    if (entity.nodes.isNotBlank() && entity.nodes != "[]") {
                        JsonInstant.decodeFromString<List<MessageNode>>(entity.nodes).takeLast(200)
                    } else emptyList()
                } catch (e: Exception) { emptyList() }
            } else emptyList()

            val finalNodes = if (oldNodes.isEmpty()) messageNodes
            else if (messageNodes.isEmpty()) oldNodes
            else {
                val newIds = messageNodes.map { it.id }.toSet()
                oldNodes.filter { it.id !in newIds } + messageNodes
            }

            conversationEntityToConversation(entity, finalNodes)
        }
    }

    /**
     * 加载更多历史消息
     * @param conversationId 会话 ID
     * @param alreadyLoadedNodeIds 已经加载过消息内容的节点 ID 集合
     */
    suspend fun loadMoreMessages(conversationId: Uuid, alreadyLoadedNodeIds: Set<Uuid>): List<MessageNode> = withContext(Dispatchers.IO) {
        val allNodes = chatMessageDAO.getNodesByConversationId(conversationId.toString())
        val pendingNodes = allNodes.filter { Uuid.parse(it.id) !in alreadyLoadedNodeIds }
            .sortedByDescending { it.orderIndex }
            .takeLast(50)

        if (pendingNodes.isEmpty()) return@withContext emptyList()

        val messagesMap = pendingNodes.map { it.id }.chunked(900).flatMap { batch ->
            chatMessageDAO.getMessagesByNodeIds(batch)
        }.groupBy { it.nodeId }

        pendingNodes.map { nodeEntity ->
            val messages = messagesMap[nodeEntity.id]?.decodeMessagesSafely() ?: emptyList()

            MessageNode(
                id = Uuid.parse(nodeEntity.id),
                messages = messages,
                selectIndex = nodeEntity.selectIndex,
                conversationId = Uuid.parse(nodeEntity.conversationId),
                timelineCreatedAt = nodeEntity.createdAt,
                orderIndex = nodeEntity.orderIndex
            )
        }
    }

    /**
     * 强制迁移所有尚未拆表的会话数据。
     */
    suspend fun migrateAllOldConversations() = withContext(Dispatchers.IO) {
        try {
            val allEntities = conversationDAO.getAll().first()
            val entitiesToMigrate = allEntities.filter { it.nodes.isNotBlank() && it.nodes != "[]" }

            Log.i(TAG, "检测到 ${entitiesToMigrate.size} 个待拆表迁移的会话")

            if (entitiesToMigrate.isEmpty()) return@withContext

            db.withTransaction {
                entitiesToMigrate.forEach { entity ->
                    try {
                        val fullConversation = fetchFullConversation(entity)
                        syncMessages(fullConversation)
                        conversationDAO.update(entity.copy(nodes = ""))
                    } catch (e: Exception) {
                        Log.e(TAG, "迁移单个会话数据失败: ${entity.id}", e)
                    }
                }
            }
            Log.i(TAG, "所有旧会话数据拆表迁移完成")
        } catch (e: Exception) {
            Log.e(TAG, "执行迁移任务全局失败", e)
        }
    }

    /**
     * 从智能体主记忆 (L3) 中提取待办事项并迁移到 schedules 表。
     * 返回处理后的 Assistant 列表（已清除主智能体中的冗余待办内容）
     */
    suspend fun extractSchedulesFromAssistants(assistants: List<Assistant>): List<Assistant> = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "开始从智能体提取 L3 待办...")
            val writableDb = db.openHelper.writableDatabase
            assistants.map { assistant ->
                if (assistant.isMain && assistant.masterMemoryContent.contains("约定与待办")) {
                    val masterContent = assistant.masterMemoryContent
                    val section = masterContent.substringAfter("约定与待办")
                        .substringBefore("##")
                        .trim()

                    val lines = section.split("\n")
                        .map { it.trim().trimStart('-', '*', ' ', '1', '2', '3', '4', '5', '6', '7', '8', '9', '.', ':', '：') }
                        .filter { it.isNotBlank() && !it.startsWith("#") }

                    lines.forEach { line ->
                        val values = ContentValues().apply {
                            put("title", line)
                            put("content", "来自原记忆档案提取")
                            put("start_time", System.currentTimeMillis())
                            put("is_completed", 0) // 标为未完成
                            put("category", "assistant")
                            put("created_at", System.currentTimeMillis())
                            put("updated_at", System.currentTimeMillis())
                            put("priority", 1)
                            put("urgency", 1)
                            put("difficulty", 1)
                        }
                        writableDb.insert("schedules", SQLiteDatabase.CONFLICT_IGNORE, values)
                    }

                    // 【新逻辑】：删除已提取的内容和标题
                    val textIndex = masterContent.indexOf("约定与待办")
                    val hashIndex = masterContent.lastIndexOf("##", textIndex)
                    // 寻找标题起点，兼容 "## 1. 约定与待办"
                    val startIndex = if (hashIndex != -1 && masterContent.substring(hashIndex, textIndex).length < 20) hashIndex else textIndex
                    val nextHashIndex = masterContent.indexOf("##", textIndex + 5)

                    val newContent = if (nextHashIndex != -1) {
                        (masterContent.substring(0, startIndex).trimEnd() + "\n\n" + masterContent.substring(nextHashIndex).trimStart()).trim()
                    } else {
                        masterContent.substring(0, startIndex).trim()
                    }
                    assistant.copy(masterMemoryContent = newContent)
                } else {
                    assistant
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "提取 L3 待办失败", e)
            assistants
        } finally {
            Log.i(TAG, "L3 待办提取完成")
        }
    }

    suspend fun insertConversation(conversation: Conversation) {
        db.withTransaction {
            conversationDAO.insert(conversationToConversationEntity(conversation))
            syncMessages(conversation)
        }
    }

    suspend fun updateConversation(conversation: Conversation) {
        val normalized = conversation.normalizeMessageNodes()
        val updatedConv = if (normalized.isConsolidated) normalized.copy(isConsolidated = false) else normalized
        db.withTransaction {
            conversationDAO.update(conversationToConversationEntity(updatedConv))
            syncMessages(updatedConv)
        }
    }

    /** Persist the conversation and its message graph in one transaction. */
    suspend fun saveConversation(conversation: Conversation) = withContext(Dispatchers.IO) {
        saveConversationInternal(conversation, unreadNodes = emptyList())
    }

    /**
     * Persist the conversation and write unread records in the SAME transaction.
     *
     * 未读角标专用：消息最终持久化与未读记录写入原子生效，消除「消息已保存但未读
     * 尚未写入」之间进程中断导致的未读遗漏。写入走 INSERT IGNORE（node_id 主键）幂等。
     *
     * @param unreadNodes 本轮新增的用户可见 ASSISTANT 节点对应的未读记录（可为空）
     */
    suspend fun saveConversationWithUnread(
        conversation: Conversation,
        unreadNodes: List<ChatUnreadMessageEntity>
    ) = withContext(Dispatchers.IO) {
        saveConversationInternal(conversation, unreadNodes)
    }

    private suspend fun saveConversationInternal(
        conversation: Conversation,
        unreadNodes: List<ChatUnreadMessageEntity>
    ) {
        val normalized = conversation.normalizeMessageNodes()
        db.withTransaction {
            conversationDAO.upsert(conversationToConversationEntity(normalized))
            syncMessages(normalized)
            if (unreadNodes.isNotEmpty()) {
                chatUnreadDAO.insertUnreadNodes(unreadNodes)
            }
        }
    }

    /**
     * 用户进入/恢复查看会话时清零该会话的全部未读记录（幂等，DELETE 语义天然可重入）。
     */
    suspend fun markConversationAsRead(conversationId: Uuid) = withContext(Dispatchers.IO) {
        chatUnreadDAO.deleteByConversationId(conversationId.toString())
    }

    /**
     * 观察「AssistantId -> 未读数量」映射。Room InvalidationTracker 驱动，
     * 未读表或会话表变化后自动重查，UI 无需轮询。
     */
    fun observeAssistantUnreadCounts(): Flow<Map<Uuid, Int>> =
        chatUnreadDAO.observeUnreadCountByAssistant()
            .map { list ->
                list.mapNotNull { row ->
                    runCatching { Uuid.parse(row.assistantId) to row.unreadCount }.getOrNull()
                }.toMap()
            }
            .flowOn(Dispatchers.IO)

    /** 未读节点明细（含 assistantId，按创建时间倒序），供外部通知/角标使用。 */
    fun observeUnreadNodeDetails(): Flow<List<UnreadNodeDetail>> =
        chatUnreadDAO.observeUnreadNodeDetails().flowOn(Dispatchers.IO)

    /** 一次性未读明细快照（后台 Worker 触发通知时使用）。 */
    suspend fun getUnreadNodeDetails(): List<UnreadNodeDetail> = withContext(Dispatchers.IO) {
        chatUnreadDAO.getUnreadNodeDetails()
    }

    /**
     * 差量持久化：仅 upsert 指定节点的实体行（节点行 + 其消息行），不触碰其他节点、不删除任何行
     * （分页窗口之外的数据安全）。生成期增量落库专用（ToolCall/ToolResult 边界立即保存 +
     * 流式文本节流保存），orderIndex 与全量 [syncMessages] 一致取节点在完整列表中的位置。
     * 配合 per-conversation persistenceMutex（调用方在锁内基于最新快照调用）防止旧快照覆盖新快照。
     */
    suspend fun saveNodesForConversation(conversation: Conversation, nodeIds: Set<Uuid>) =
        withContext(Dispatchers.IO) {
            if (nodeIds.isEmpty()) return@withContext
            val normalized = conversation.normalizeMessageNodes()
            val convId = normalized.id.toString()
            val changedNodeEntities = normalized.messageNodes.mapIndexed { index, node ->
                index to node
            }.filter { (_, node) -> node.id in nodeIds }
            if (changedNodeEntities.isEmpty()) return@withContext

            val nodeEntities = changedNodeEntities.map { (index, node) ->
                val nodeCreatedAt = if (node.timelineCreatedAt > 0L) {
                    node.timelineCreatedAt
                } else {
                    node.messages
                        .minOfOrNull {
                            it.createdAt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds()
                        }
                        ?: System.currentTimeMillis()
                }
                ChatMessageNodeEntity(
                    id = node.id.toString(),
                    conversationId = convId,
                    selectIndex = node.selectIndex,
                    orderIndex = index,
                    createdAt = nodeCreatedAt
                )
            }
            val messageEntities = changedNodeEntities.flatMap { (_, node) ->
                node.messages.filter { !it.isPlaceholder }.mapIndexed { index, msg ->
                    ChatMessageEntity(
                        id = msg.id.toString(),
                        nodeId = node.id.toString(),
                        conversationId = convId,
                        contentJson = JsonInstant.encodeToString(msg),
                        createdAt = msg.createdAt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds(),
                        orderIndex = index,
                        isDeleted = false
                    )
                }
            }
            db.withTransaction {
                chatMessageDAO.insertNodes(nodeEntities)
                chatMessageDAO.insertMessages(messageEntities)
            }
        }

    /**
     * Atomically applies an explicit message/node deletion and the replacement graph.
     * This avoids the old per-message delete/upsert interleaving used by multi-select.
     */
    suspend fun replaceConversationMessages(
        conversation: Conversation,
        deletedNodeIds: Set<Uuid>,
        deletedMessageIds: Set<Uuid>
    ) = withContext(Dispatchers.IO) {
        val normalized = conversation.normalizeMessageNodes()
        db.withTransaction {
            if (deletedMessageIds.isNotEmpty()) {
                chatMessageDAO.deleteMessagesByIds(deletedMessageIds.map { it.toString() })
            }
            if (deletedNodeIds.isNotEmpty()) {
                chatMessageDAO.deleteNodesAndMessages(deletedNodeIds.map { it.toString() })
            }
            conversationDAO.upsert(conversationToConversationEntity(normalized))
            syncMessages(normalized)
        }
    }

    @OptIn(ExperimentalTime::class)
    private suspend fun syncMessages(conversation: Conversation) {
        val convId = conversation.id.toString()
        val nodeEntities = conversation.messageNodes.mapIndexed { index, node ->
            // ✨ 修复：优先使用节点自带的 timelineCreatedAt 游标。
            // 只有当节点是新创建的 (createdAt <= 0) 时，才尝试从消息中提取或取当前时间。
            // 这防止了 Placeholder 节点在同步时因没有消息而导致时间戳被强制更新为当前时间。
            val nodeCreatedAt = if (node.timelineCreatedAt > 0L) {
                node.timelineCreatedAt
            } else {
                node.messages
                    .minOfOrNull { it.createdAt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds() }
                    ?: System.currentTimeMillis()
            }
            ChatMessageNodeEntity(
                id = node.id.toString(),
                conversationId = convId,
                selectIndex = node.selectIndex,
                orderIndex = index,
                createdAt = nodeCreatedAt
            )
        }
        val messageEntities = conversation.messageNodes.flatMap { node ->
            node.messages.filter { !it.isPlaceholder }.mapIndexed { index, msg ->
                ChatMessageEntity(
                    id = msg.id.toString(),
                    nodeId = node.id.toString(),
                    conversationId = convId,
                    contentJson = JsonInstant.encodeToString(msg),
                    createdAt = msg.createdAt.toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds(),
                    orderIndex = index,
                    isDeleted = false
                )
            }
        }
        chatMessageDAO.syncConversationMessages(convId, nodeEntities, messageEntities)
    }

    /**
     * 轻量查询会话标题（单列 SQL，不水合消息/节点）。
     * 会话不存在时返回 null。
     */
    suspend fun getConversationTitleById(conversationId: Uuid): String? =
        conversationDAO.getConversationTitleById(conversationId.toString())

    /** A blank title still belongs to a live conversation. Only a missing row emits null. */
    fun observeConversationTitle(conversationId: Uuid): Flow<String?> =
        conversationDAO.observeConversationTitle(conversationId.toString()).distinctUntilChanged().flowOn(Dispatchers.IO)

    /**
     * 轻量查询会话归属的助手 id（单列 SQL，不水合消息/节点）。
     * 会话不存在时返回 null（Agent 文件页旧会话目录迁移用）。
     */
    suspend fun getConversationAssistantIdById(conversationId: Uuid): Uuid? =
        conversationDAO.getConversationAssistantIdById(conversationId.toString())?.let { raw ->
            runCatching { Uuid.parse(raw) }.getOrNull()
        }

    suspend fun deleteConversation(conversation: Conversation, deleteFiles: Boolean = true) {
        conversationDAO.delete(conversationToConversationEntity(conversation))
        chatEpisodeDAO.deleteEpisodeByConversationId(conversation.id.toString())
        chatSegmentDAO.deleteSegmentsByConversation(conversation.id.toString())
        if (deleteFiles) {
            context.deleteChatFiles(conversation.files)
        }
    }

    suspend fun deleteConversationOfAssistant(assistantId: Uuid) {
        conversationDAO.getConversationsOfAssistant(assistantId.toString()).first().forEach {
            deleteConversation(fetchFullConversation(it))
        }
    }

    /**
     * 一键清空该智能体的所有对话及片段记忆 (L1 Segment)。
     *
     * 删除范围：
     * - chat_messages / chat_message_nodes：通过删除 conversationentity 记录触发 CASCADE 删除
     *   (ChatMessageNodeEntity 对 ConversationEntity 有 FK CASCADE，
     *    ChatMessageEntity 对 ChatMessageNodeEntity 有 FK CASCADE)
     * - chat_segments：直接按 assistant_id 删除
     * - chat_episodes：同步清理 L2 归档，避免会话消失后遗留孤儿 Episode
     *
     * 与 [deleteConversationOfAssistant] 不同，此方法不逐条加载完整会话，
     * 直接按 assistantId 批量删除，效率更高。
     */
    suspend fun clearConversationsAndSegmentMemory(assistantId: Uuid) = withContext(Dispatchers.IO) {
        db.withTransaction {
            conversationDAO.deleteConversationsByAssistant(assistantId.toString())
            chatSegmentDAO.deleteSegmentsByAssistant(assistantId.toString())
            chatEpisodeDAO.deleteEpisodesOfAssistant(assistantId.toString())
        }
    }

    private fun conversationToConversationEntity(conversation: Conversation): ConversationEntity {
        return ConversationEntity(
            id = conversation.id.toString(),
            title = conversation.title,
            nodes = "",
            createAt = conversation.createAt.toEpochMilli(),
            updateAt = conversation.updateAt.toEpochMilli(),
            assistantId = conversation.assistantId.toString(),
            lastArchivedMessageTime = conversation.lastArchivedMessageTime,
            chatSuggestions = JsonInstant.encodeToString(conversation.chatSuggestions),
            isPinned = conversation.isPinned,
            isConsolidated = conversation.isConsolidated,
            enabledModeIds = JsonInstant.encodeToString(conversation.enabledModeIds.map { it.toString() }),
            contextSummaryUpToIndex = conversation.contextSummaryUpToIndex,
            lastSummarizedMessageTime = conversation.lastSummarizedMessageTime,
            lastSummarizedMessageId = conversation.lastSummarizedMessageId,
            lastPruneTime = conversation.lastPruneTime,
            lastPruneMessageCount = conversation.lastPruneMessageCount,
            lastRefreshTime = conversation.lastRefreshTime,
            segmentFailureCount = conversation.segmentFailureCount,
            isVirtual = false
        )
    }

    private fun conversationEntityToConversation(entity: ConversationEntity, nodes: List<MessageNode>): Conversation {
        val enabledModeIds = try {
            JsonInstant.decodeFromString<List<String>>(entity.enabledModeIds)
                .map { Uuid.parse(it) }
                .toSet()
        } catch (e: Exception) {
            emptySet()
        }
        return Conversation(
            id = Uuid.parse(entity.id),
            title = entity.title,
            messageNodes = nodes,
            createAt = Instant.ofEpochMilli(entity.createAt),
            updateAt = Instant.ofEpochMilli(entity.updateAt),
            assistantId = Uuid.parse(entity.assistantId),
            lastArchivedMessageTime = entity.lastArchivedMessageTime,
            chatSuggestions = JsonInstant.decodeFromString(entity.chatSuggestions),
            isPinned = entity.isPinned,
            isConsolidated = entity.isConsolidated,
            enabledModeIds = enabledModeIds,
            contextSummaryUpToIndex = entity.contextSummaryUpToIndex,
            lastSummarizedMessageTime = entity.lastSummarizedMessageTime,
            lastSummarizedMessageId = entity.lastSummarizedMessageId,
            lastPruneTime = entity.lastPruneTime,
            lastPruneMessageCount = entity.lastPruneMessageCount,
            lastRefreshTime = entity.lastRefreshTime,
            segmentFailureCount = entity.segmentFailureCount
        )
    }


    suspend fun togglePinStatus(conversationId: Uuid) {
        conversationDAO.updatePinStatus(
            id = conversationId.toString(),
            isPinned = !(getConversationById(conversationId)?.isPinned ?: false)
        )
    }

    suspend fun markAsConsolidated(conversationId: Uuid) {
        conversationDAO.updateConsolidatedStatus(id = conversationId.toString(), isConsolidated = true)
    }

    suspend fun markAsNotConsolidated(conversationId: Uuid) {
        conversationDAO.updateConsolidatedStatus(id = conversationId.toString(), isConsolidated = false)
    }

    @Deprecated("已被 updateLastArchivedMessageTime 替代。")
    suspend fun updateTruncateIndex(conversationId: Uuid, truncateIndex: Int) {
        conversationDAO.updateTruncateIndex(id = conversationId.toString(), truncateIndex = truncateIndex)
    }

    suspend fun updateLastArchivedMessageTime(conversationId: Uuid, lastArchivedMessageTime: Long) {
        conversationDAO.updateLastArchivedMessageTime(
            id = conversationId.toString(),
            lastArchivedMessageTime = lastArchivedMessageTime
        )
    }

    suspend fun deleteNodes(nodeIds: List<Uuid>) = withContext(Dispatchers.IO) {
        chatMessageDAO.deleteNodesAndMessages(nodeIds.map { it.toString() })
    }

    fun getAllConversations(): Flow<List<Conversation>> {
        return conversationDAO.getAll().map { list -> fetchFullConversations(list) }
    }

    fun getConversationCountFlow(): Flow<Int> = conversationDAO.getConversationCountFlow()

    fun getDistinctCreateDatesFlow(): Flow<List<String>> = conversationDAO.getDistinctCreateDatesFlow()

    suspend fun getDistinctCreateDates(): List<String> = conversationDAO.getDistinctCreateDates()

    fun getMostActiveAssistantIdFlow(): Flow<String?> = conversationDAO.getMostActiveAssistantFlow().map { it?.assistantId }

    fun getConversationHoursFlow(): Flow<List<Int>> = conversationDAO.getConversationHoursFlow()

    fun getDailyActivityDatesFlow(): Flow<List<String>> = dailyActivityDAO.getAllDatesFlow()

    fun getWeeklyActivityFlow(startDate: String): Flow<List<DailyActivityEntity>> = dailyActivityDAO.getWeeklyActivityFlow(startDate)

    fun getConversationCountByAssistantFlow(assistantId: String): Flow<Int> =
        conversationDAO.getConversationCountByAssistantFlow(assistantId)

    private fun conversationSummaryToConversation(summary: LightConversationEntity): Conversation {
        return Conversation(
            id = Uuid.parse(summary.id),
            title = summary.title,
            assistantId = Uuid.parse(summary.assistantId),
            createAt = Instant.ofEpochMilli(summary.createAt),
            updateAt = Instant.ofEpochMilli(summary.updateAt),
            isPinned = summary.isPinned,
            isConsolidated = summary.isConsolidated,
            messageNodes = emptyList()
        )
    }

    // ==================================================================================
    // ✨ 新增：游标双向滑动窗口分页 (Cursor-based Bidirectional Pagination)
    // ==================================================================================

    /**
     * 游标锚点
     */
    data class NodeCursor(val createdAt: Long, val nodeId: String)

    enum class PageLoadDirection {
        OLDER,
        NEWER
    }

    /**
     * 分页状态机
     */
    sealed class ChatPaginationState {
        data object Idle : ChatPaginationState()
        data object Loading : ChatPaginationState()
        data class Success(
            val nodes: List<MessageNode>,
            val hasOlder: Boolean,
            val hasNewer: Boolean,
            val loadingDirection: PageLoadDirection? = null,
            val errorDirection: PageLoadDirection? = null,
            val error: Throwable? = null
        ) : ChatPaginationState()
        data class Error(val cause: Throwable) : ChatPaginationState()
    }

    /** 分页管理器从 DB 读出的最新窗口：最新 BATCH_SIZE 条节点（旧 → 新）与是否还有更早节点 */
    private class LatestWindow(
        val nodes: List<MessageNode>,
        val hasOlder: Boolean
    )

    /**
     * 创建消息分页管理器工厂方法
     */
    fun createPaginationManager(assistantId: Uuid): MessagePaginationManager {
        return MessagePaginationManager(assistantId)
    }

    /**
     * 双向滑动窗口管理器
     *
     * 节点按不可变的 (createdAt, nodeId) 排序。会话更新、输入法布局变化和窗口
     * 裁剪都不会改变游标的相对顺序。
     */
    inner class MessagePaginationManager(private val assistantId: Uuid) {
        private val WINDOW_LIMIT = 1000
        private val BATCH_SIZE = 100

        private val mutex = Mutex()
        private val _currentNodes = mutableListOf<MessageNode>()

        // 内部标记：hasNewer 仅代表窗口曾经裁剪过头部消息，不代表数据库绝对存在新消息
        private var hasOlder = false
        private var hasNewer = false
        private val _state = MutableStateFlow<ChatPaginationState>(ChatPaginationState.Idle)
        // ✨ 新增：对外暴露的只读流
        val state: StateFlow<ChatPaginationState> = _state.asStateFlow()

        // 搜索跳转时记录目标消息 id，避免 syncConversationNodes 用持久化 selectIndex 覆盖
        // 目标消息的选中态，导致显示成别的版本甚至被 skipContext 过滤掉。
        private var jumpTargetMessageId: String? = null

        // 浏览窗口模式（Latest / History）：仅描述窗口展示时间线的哪一段，与发送目标无关。
        // 只在 mutex 内变更；UI 据此呈现标题 / 返回行为，返回最新窗口时据此决定执行计划。
        private val _windowMode = MutableStateFlow(ChatWindowMode.LATEST)
        val windowMode: StateFlow<ChatWindowMode> = _windowMode.asStateFlow()

        private fun publish(
            loadingDirection: PageLoadDirection? = null,
            errorDirection: PageLoadDirection? = null,
            error: Throwable? = null
        ): ChatPaginationState.Success {
            return ChatPaginationState.Success(
                nodes = _currentNodes.toList(),
                hasOlder = hasOlder,
                hasNewer = hasNewer,
                loadingDirection = loadingDirection,
                errorDirection = errorDirection,
                error = error
            ).also { _state.value = it }
        }

        /**
         * 加载初始窗口（最新的 BATCH_SIZE 条）
         */
        suspend fun loadInitial(): ChatPaginationState = mutex.withLock {
            _state.value = ChatPaginationState.Loading
            return@withLock try {
                applyLatestWindowLocked(loadLatestWindowFromDb())

                Log.d(TAG, "pagination initial: nodes=${_currentNodes.size}, hasOlder=$hasOlder")

                // ✨ 3. 更新状态流并返回
                publish()
            } catch (e: Exception) {
                val errorState = ChatPaginationState.Error(e)
                _state.value = errorState
                errorState
            }
        }

        /**
         * 以搜索命中的消息节点为中心建立窗口，避免从最新消息逐页扫描到目标。
         */
        suspend fun loadAroundMessage(messageId: String): ChatPaginationState = mutex.withLock {
            _state.value = ChatPaginationState.Loading
            return@withLock try {
                val assistantIdValue = assistantId.toString()
                val sideSize = BATCH_SIZE / 2
                val target = withContext(Dispatchers.IO) {
                    chatMessageDAO.getNodeContainingMessage(assistantIdValue, messageId)
                }
                if (target == null) {
                    Log.d("ChatJump", "loadAroundMessage: target node NOT FOUND for message=$messageId, fallback to loadInitial")
                    return@withLock loadInitialLocked()
                }

                val olderResults = withContext(Dispatchers.IO) {
                    chatMessageDAO.getNodesOlderThan(
                        assistantIdValue,
                        target.createdAt,
                        target.id,
                        sideSize + 1
                    )
                }
                val newerResults = withContext(Dispatchers.IO) {
                    chatMessageDAO.getNodesNewerThan(
                        assistantIdValue,
                        target.createdAt,
                        target.id,
                        sideSize + 1
                    )
                }

                val olderNodesToLoad = olderResults.take(sideSize)
                val newerNodesToLoad = newerResults.take(sideSize)
                val allNodesForMessages = olderNodesToLoad + listOf(target) + newerNodesToLoad
                val messagesByNodeId = withContext(Dispatchers.IO) { loadMessagesForNodes(allNodesForMessages) }

                val olderNodes = olderNodesToLoad.map { node ->
                    mapMetadataToNode(node, messagesByNodeId[node.id] ?: emptyList())
                }.reversed()
                val targetNode = mapMetadataToNode(
                    node = target,
                    messages = messagesByNodeId[target.id] ?: emptyList(),
                    selectedMessageId = messageId
                )
                val newerNodes = newerNodesToLoad.map { node ->
                    mapMetadataToNode(node, messagesByNodeId[node.id] ?: emptyList())
                }

                _currentNodes.clear()
                _currentNodes.addAll(olderNodes)
                _currentNodes.add(targetNode)
                _currentNodes.addAll(newerNodes)
                hasOlder = olderResults.size > sideSize
                hasNewer = newerResults.size > sideSize
                jumpTargetMessageId = messageId
                // 定位成功即进入历史浏览窗口（即使窗口恰好覆盖最新端，也保持定位态，
                // 直到发送 / 返回键显式回到最新窗口）
                _windowMode.value = ChatWindowMode.HISTORY

                Log.d(
                    TAG,
                    "pagination target: message=$messageId, node=${target.id}, " +
                        "window=${_currentNodes.size}, hasOlder=$hasOlder, hasNewer=$hasNewer"
                )
                Log.d(
                    "ChatJump",
                    "loadAroundMessage: targetMsg=$messageId node=${target.id} " +
                        "nodeMsgCount=${(messagesByNodeId[target.id] ?: emptyList()).size} " +
                        "targetNodeSelectIndex=${targetNode.selectIndex} " +
                        "targetInNodeMsgs=${targetNode.messages.any { it.id.toString() == messageId }}"
                )
                publish()
            } catch (e: Exception) {
                Log.w(TAG, "pagination target failed: message=$messageId", e)
                val errorState = ChatPaginationState.Error(e)
                _state.value = errorState
                errorState
            }
        }

        /**
         * mutex 已持有时使用，避免目标不存在时递归获取同一把锁。
         */
        private suspend fun loadInitialLocked(): ChatPaginationState {
            return try {
                applyLatestWindowLocked(loadLatestWindowFromDb())
                Log.w(TAG, "pagination target missing; fallback to latest window")
                publish()
            } catch (e: Exception) {
                val errorState = ChatPaginationState.Error(e)
                _state.value = errorState
                errorState
            }
        }

        /**
         * 从 DB 读取最新 BATCH_SIZE 条节点。不改动窗口与状态流，失败直接抛出——
         * 由调用方决定窗口去留（loadInitial 转成 Error 态；restoreLatestWindow 保留历史窗口）。
         */
        private suspend fun loadLatestWindowFromDb(): LatestWindow {
            val nodeEntities = withContext(Dispatchers.IO) {
                chatMessageDAO.getLatestNodesWithMetadata(assistantId.toString(), BATCH_SIZE + 1)
            }
            val nodesToLoad = nodeEntities.take(BATCH_SIZE)
            val messagesByNodeId = withContext(Dispatchers.IO) { loadMessagesForNodes(nodesToLoad) }
            val nodes = nodesToLoad.map { node ->
                mapMetadataToNode(node, messagesByNodeId[node.id] ?: emptyList())
            }.reversed()
            return LatestWindow(
                nodes = nodes,
                hasOlder = nodeEntities.size > BATCH_SIZE
            )
        }

        /** 用 DB 最新窗口整体替换当前窗口，并清除历史定位态（必须持有 [mutex]） */
        private fun applyLatestWindowLocked(latest: LatestWindow) {
            _currentNodes.clear()
            _currentNodes.addAll(latest.nodes)
            hasOlder = latest.hasOlder
            hasNewer = false
            jumpTargetMessageId = null
            _windowMode.value = ChatWindowMode.LATEST
        }

        /**
         * 把一个会话的节点按既有规则合并进当前窗口（必须持有 [mutex]），
         * 规则见 [mergeConversationNodesIntoWindow]。
         *
         * @return 窗口是否发生变化（变化时已 publish）
         */
        private fun applyConversationNodesLocked(
            conversationId: Uuid,
            nodes: List<MessageNode>,
            deletedNodeIds: Set<Uuid> = emptySet()
        ): Boolean {
            val result = mergeConversationNodesIntoWindow(
                windowNodes = _currentNodes,
                conversationId = conversationId,
                incomingNodes = nodes,
                deletedNodeIds = deletedNodeIds,
                jumpTargetMessageId = jumpTargetMessageId,
                allowAppend = !hasNewer,
                windowLimit = WINDOW_LIMIT
            )
            if (result.trimmedOldest) {
                hasOlder = true
            }
            if (!result.changed) return false

            Log.d("ChatJump", "syncConversationNodes: done conv=$conversationId " +
                    "incomingCount=${nodes.size} windowSize=${_currentNodes.size} " +
                    "hasNewer=$hasNewer hasOlder=$hasOlder")
            publish()
            return true
        }

        suspend fun loadOlder(): ChatPaginationState = mutex.withLock {
            if (!hasOlder) return@withLock _state.value

            return@withLock try {
                publish(loadingDirection = PageLoadDirection.OLDER)
                val anchorNode = _currentNodes.firstOrNull() ?: return@withLock ChatPaginationState.Idle

                val nodeEntities = withContext(Dispatchers.IO) {
                    chatMessageDAO.getNodesOlderThan(
                        assistantId.toString(),
                        anchorNode.timelineCreatedAt,
                        anchorNode.id.toString(),
                        BATCH_SIZE + 1
                    )
                }

                val nodesToLoad = nodeEntities.take(BATCH_SIZE)
                val messagesByNodeId = withContext(Dispatchers.IO) { loadMessagesForNodes(nodesToLoad) }
                val newOldNodes = nodesToLoad.map { node ->
                    mapMetadataToNode(node, messagesByNodeId[node.id] ?: emptyList())
                }.reversed()
                _currentNodes.addAll(0, newOldNodes)
                hasOlder = nodeEntities.size > BATCH_SIZE

                if (_currentNodes.size > WINDOW_LIMIT) {
                    val excessCount = _currentNodes.size - WINDOW_LIMIT
                    // ✨ 修正：加载历史时，删掉最底端最新的消息
                    repeat(excessCount) { _currentNodes.removeAt(_currentNodes.size - 1) }
                    hasNewer = true
                }

                Log.d(TAG, "pagination older: cursor=${anchorNode.timelineCreatedAt}/${anchorNode.id}, added=${newOldNodes.size}, window=${_currentNodes.size}, hasOlder=$hasOlder")

                publish()
            } catch (e: Exception) {
                Log.w(TAG, "pagination older failed: window=${_currentNodes.size}", e)
                publish(errorDirection = PageLoadDirection.OLDER, error = e)
            }
        }

        suspend fun loadNewer(): ChatPaginationState = mutex.withLock {
            if (!hasNewer && _currentNodes.isNotEmpty()) return@withLock _state.value

            return@withLock try {
                publish(loadingDirection = PageLoadDirection.NEWER)
                val anchorNode = _currentNodes.lastOrNull() ?: return@withLock ChatPaginationState.Idle

                val nodeEntities = withContext(Dispatchers.IO) {
                    chatMessageDAO.getNodesNewerThan(
                        assistantId.toString(),
                        anchorNode.timelineCreatedAt,
                        anchorNode.id.toString(),
                        BATCH_SIZE + 1
                    )
                }

                val nodesToLoad = nodeEntities.take(BATCH_SIZE)
                val messagesByNodeId = withContext(Dispatchers.IO) { loadMessagesForNodes(nodesToLoad) }
                val newNewerNodes = nodesToLoad.map { node ->
                    mapMetadataToNode(node, messagesByNodeId[node.id] ?: emptyList())
                }
                _currentNodes.addAll(newNewerNodes)
                hasNewer = nodeEntities.size > BATCH_SIZE

                if (_currentNodes.size > WINDOW_LIMIT) {
                    val excessCount = _currentNodes.size - WINDOW_LIMIT
                    // ✨ 修正：加载最新时，删掉最顶端最旧的消息
                    repeat(excessCount) { _currentNodes.removeAt(0) }
                    hasOlder = true
                }

                Log.d(TAG, "pagination newer: cursor=${anchorNode.timelineCreatedAt}/${anchorNode.id}, added=${newNewerNodes.size}, window=${_currentNodes.size}, hasNewer=$hasNewer")

                publish()
            } catch (e: Exception) {
                Log.w(TAG, "pagination newer failed: window=${_currentNodes.size}", e)
                publish(errorDirection = PageLoadDirection.NEWER, error = e)
            }
        }

        /**
         * 安全返回最新窗口——历史窗口发送消息、历史窗口内按返回键的唯一入口。
         *
         * 浏览窗口只是展示位置：发送目标由调用方（ChatVM 的正常聊天会话）决定，这里不感知。
         * 与直接 [loadInitial] 的区别（均为硬约束）：
         *
         * 1. 不发布 Loading：窗口在同一把锁内一次性换成最终内容，不出现「清空 → 重建」的闪失。
         * 2. 重载 DB 后必须叠加内存节点：DB 只包含已落库的节点，生成中的流式 partial、
         *    ToolCall / ToolResult 新节点可能尚未写库（增量落库有节流）。重建后在**同一把锁内**
         *    用 [memoryNodes]（ChatService 内存快照）按 syncConversationNodes 的规则合并，
         *    窗口不会停在缺节点的中间态，也不依赖「稍后还有一次流发射」来补回。
         * 3. 窗口已覆盖最新端（hasNewer=false）时不重载 DB，只清除定位状态。
         * 4. DB 读取失败时窗口与状态流原样保留（仍是历史窗口），返回 [ChatWindowRestoreResult.Failed]；
         *    调用方不得继续发送。
         *
         * @param conversationId [memoryNodes] 所属会话
         * @param memoryNodes 该会话当前的内存节点快照（含未落库节点；空壳节点不会覆盖窗口内容）
         */
        suspend fun restoreLatestWindow(
            conversationId: Uuid,
            memoryNodes: List<MessageNode>,
        ): ChatWindowRestoreResult = mutex.withLock {
            when (resolveLatestWindowPlan(_windowMode.value, hasNewer)) {
                LatestWindowPlan.ALREADY_LATEST -> ChatWindowRestoreResult.AlreadyLatest

                LatestWindowPlan.KEEP_WINDOW -> {
                    // 窗口内容已含最新端：只清定位态，避免无意义的重载闪烁与内存节点丢失
                    jumpTargetMessageId = null
                    _windowMode.value = ChatWindowMode.LATEST
                    applyConversationNodesLocked(conversationId, memoryNodes)
                    ChatWindowRestoreResult.Restored(publish())
                }

                LatestWindowPlan.RELOAD_FROM_DB -> {
                    // 先读 DB 再改窗口：读取失败时历史窗口原样保留
                    val latest = try {
                        loadLatestWindowFromDb()
                    } catch (e: Exception) {
                        Log.w(TAG, "restore latest window failed: keep history window", e)
                        return@withLock ChatWindowRestoreResult.Failed(e)
                    }
                    applyLatestWindowLocked(latest)
                    applyConversationNodesLocked(conversationId, memoryNodes)
                    Log.d(
                        TAG,
                        "pagination restore latest: window=${_currentNodes.size}, " +
                            "hasOlder=$hasOlder, memoryNodes=${memoryNodes.size}"
                    )
                    ChatWindowRestoreResult.Restored(publish())
                }
            }
        }

        suspend fun retry(): ChatPaginationState {
            val currentState = _state.value
            return when (currentState) {
                is ChatPaginationState.Error -> loadInitial()
                is ChatPaginationState.Success -> when (currentState.errorDirection) {
                    PageLoadDirection.OLDER -> loadOlder()
                    PageLoadDirection.NEWER -> loadNewer()
                    null -> currentState
                }
                else -> currentState
            }
        }

        suspend fun injectNewNode(node: MessageNode) = mutex.withLock {
            if (!hasNewer) {
                val normalizedNode = normalizeNodeTimelineCursor(node)
                val index = _currentNodes.indexOfFirst { it.id == normalizedNode.id }
                if (index != -1) {
                    if (_currentNodes[index] != normalizedNode) {
                        _currentNodes[index] = normalizedNode
                        publish()
                    }
                }  else {
                    _currentNodes.add(normalizedNode)
                    if (_currentNodes.size > WINDOW_LIMIT) {
                        _currentNodes.removeAt(0)
                        hasOlder = true
                    }
                    publish()
                }
            }
        }

        /**
         * Reconcile cached nodes belonging to one conversation.
         *
         * Generation can update the first node of a turn (version selector) and append
         * several tool nodes in one emission. Updating only the last node leaves the
         * pagination window stale until the page is reopened. Missing nodes are not
         * treated as deleted because callers may hold a partially loaded snapshot;
         * physical removals must be supplied through [deletedNodeIds].
         *
         * 窗口不覆盖最新端（hasNewer=true，例如正在浏览历史）时只做原地按 id 替换，
         * 不把新节点追加进来——历史浏览期间 AI 生成的消息不会打断用户正在看的位置。
         */
        suspend fun syncConversationNodes(
            conversationId: Uuid,
            nodes: List<MessageNode>,
            deletedNodeIds: Set<Uuid> = emptySet()
        ) {
            mutex.withLock {
                applyConversationNodesLocked(conversationId, nodes, deletedNodeIds)
            }
        }

        /**
         * 清空分页缓存
         */
        suspend fun clear() = mutex.withLock {
            _currentNodes.clear()
            hasOlder = false
            hasNewer = false
            jumpTargetMessageId = null
            _windowMode.value = ChatWindowMode.LATEST
            _state.value = ChatPaginationState.Idle
        }
    }

    /**
     * 辅助方法：将 DAO 返回的节点实体 + 消息列表转换为 UI 节点模型
     */
    private fun mapMetadataToNode(
        node: ChatMessageNodeEntity,
        messages: List<ChatMessageEntity>,
        selectedMessageId: String? = null
    ): MessageNode {
        val uiMessages = messages
            .sortedBy { it.orderIndex }
            .decodeMessagesSafely()
        val targetMessageIndex = selectedMessageId?.let { targetId ->
            uiMessages.indexOfFirst { message -> message.id.toString() == targetId }
                .takeIf { it >= 0 }
        }

        return MessageNode(
            id = Uuid.parse(node.id),
            messages = uiMessages,
            selectIndex = targetMessageIndex ?: node.selectIndex,
            conversationId = Uuid.parse(node.conversationId),
            orderIndex = node.orderIndex,
            timelineCreatedAt = node.createdAt
        )
    }

    // ==================================================================================
    // 保留原有业务函数
    // ==================================================================================

    suspend fun recordDailyActivity() {
        val date = LocalDate.now().toString()
        dailyActivityDAO.recordActivity(date)
    }

    suspend fun migrateConversationDatesToActivity() {
        val dates = conversationDAO.getDistinctCreateDates()
        dates.forEach { date ->
            dailyActivityDAO.insertDateIfNotExists(date, System.currentTimeMillis())
        }
    }

    suspend fun recordTokenUsage(assistantId: String, usage: TokenUsage) {
        val date = LocalDate.now().toString()
        tokenUsageDAO.incrementUsage(
            assistantId = assistantId,
            date = date,
            prompt = usage.promptTokens,
            completion = usage.completionTokens,
            cached = usage.cachedTokens
        )
        val thirtyDaysAgo = LocalDate.now().minusDays(30).toString()
        tokenUsageDAO.deleteOldUsage(thirtyDaysAgo)
    }

    fun getRecentTokenUsageFlow(assistantId: String, days: Int = 7): Flow<List<TokenUsageEntity>> {
        return tokenUsageDAO.getRecentUsageFlow(assistantId, days)
    }

    fun getAllRecentTokenUsageFlow(days: Int = 7): Flow<List<TokenUsageEntity>> {
        val startDate = LocalDate.now().minusDays(days.toLong()).toString()
        return tokenUsageDAO.getAllRecentUsageFlow(startDate)
    }

    fun getDailyTotalUsageFlow(days: Int = 7): Flow<List<DailyUsageSummary>> {
        val startDate = LocalDate.now().minusDays(days.toLong()).toString()
        return tokenUsageDAO.getDailyTotalUsageFlow(startDate)
    }

    /**
     * 逻辑删除单条消息
     */
    suspend fun markMessageAsDeleted(messageId: Uuid) {
        chatMessageDAO.markMessageAsDeleted(messageId.toString())
    }

    /**
     * 统计指定时间戳之后的新消息数量
     */
    suspend fun countNewMessages(convId: String, lastTime: Long): Int {
        return chatMessageDAO.countNewMessages(convId, lastTime)
    }

    /**
     * 【L1 Segment 核心分页查询】
     * 使用「时间戳 + 消息 ID」复合游标拉取待总结消息，彻底修复同毫秒 created_at 的边界遗漏。
     * 仅返回每个节点的当前选中版本（order_index = select_index），避免历史版本污染 segment 摘要。
     *
     * @param lastSummarizedTime  上一批最后一条消息的 created_at
     * @param lastSummarizedId    上一批最后一条消息的 id；空字符串退化为纯时间戳比较（老数据）
     * @param upperTime           上界时间戳，0 表示不设上界；非 0 时排除 >= 上界的消息（用于自动触发排除最后一条）
     * @param upperId             上界消息 id，空字符串表示不设上界；非空时排除 (created_at = upperTime AND id >= upperId)
     */
    suspend fun getMessagesForSegmentSummary(
        convId: String,
        lastSummarizedTime: Long,
        lastSummarizedId: String,
        limit: Int = 100,
        upperTime: Long = 0L,
        upperId: String = ""
    ): List<ChatMessageEntity> {
        return chatMessageDAO.getMessagesForSummary(
            convId = convId,
            lastTime = lastSummarizedTime,
            lastId = lastSummarizedId,
            limit = limit,
            upperTime = upperTime,
            upperId = upperId
        )
    }

    /**
     * 获取会话内最后一条"当前选中版本"消息的游标，用作自动归档的上界。
     * 返回 null 表示会话无可见消息。
     */
    suspend fun getLatestSelectedMessageCursor(convId: String): me.rerere.rikkahub.core.data.db.entity.MessageCursor? {
        return chatMessageDAO.getLatestSelectedMessageCursor(convId)
    }

    /**
     * 获取指定时间戳之后的消息列表用于总结。
     * ⚠️ 纯时间窗口查询，用于 L2 归档 / 显示层；L1 Segment 生成必须使用 [getMessagesForSegmentSummary] 以避免同毫秒遗漏。
     */
    suspend fun getMessagesForSummary(convId: String, lastTime: Long, limit: Int = 100): List<ChatMessageEntity> {
        return chatMessageDAO.getMessagesForSummary(convId, lastTime, limit)
    }

    /**
     * 按 [startTime, endTime] 闭区间拉取指定会话的消息（按创建时间升序）。
     * 用于根据某个片段的 startTime/endTime 重新拉取其对应的原始聊天记录，
     * 以便重新生成该片段的 content/keywords。
     */
    suspend fun getMessagesByTimeRange(
        convId: String,
        startTime: Long,
        endTime: Long
    ): List<ChatMessageEntity> {
        return chatMessageDAO.getMessagesByTimeRange(convId, startTime, endTime)
    }

    /**
     * 拉取某次通话（callId）在该会话内的真实通话转写（messageSource == CALL），按时间升序。
     *
     * 通话状态标记（CALL_STATE）与临时决策消息（NORMAL + skipContext）会被过滤掉，
     * 通话详情页只展示真实转写。未接通或无转写时返回空列表。
     */
    suspend fun getCallTranscript(conversationId: String, callId: String): List<UIMessage> =
        withContext(Dispatchers.IO) {
            chatMessageDAO.getMessagesByCallId(conversationId, callId)
                .decodeMessagesSafely()
                .filter { it.callId == callId && it.messageSource == MessageSource.CALL }
        }

    /**
     * 删除某次通话关联的所有聊天消息（触发轮 + 开场白 + 通话中转写 + 挂断工具调用）。
     *
     * 删除策略：
     * 1. 按 callId 精确匹配：所有 `UIMessage.callId == callId` 的消息（接通通话的全部内容）。
     * 2. 触发轮兜底：未接通通话的触发轮（assistant 含 call_control ToolCall）未被打 callId，
     *    用 [callCreateTime] 附近的时间窗口捞出该 assistant 节点及其 ToolResult 节点一并删除。
     *
     * @return 被删除的消息条数（含多版本）。
     */
    suspend fun deleteCallMessages(
        conversationId: String,
        callId: String,
        callCreateTime: Long
    ): Int = withContext(Dispatchers.IO) {
        val entitiesToDelete = mutableListOf<ChatMessageEntity>()

        // 1. 按 callId 精确匹配（content_json LIKE 粗筛 → 精确过滤 callId 字段）
        val callIdEntities = chatMessageDAO.getMessagesByCallId(conversationId, callId)
            .filter { entity ->
                val uiMsg = decodeUIMessageSafely(entity)
                uiMsg.callId == callId
            }
        entitiesToDelete.addAll(callIdEntities)

        // 2. 触发轮兜底：未接通通话的 call_control 触发轮不带 callId，按时间窗口查找
        val windowStart = callCreateTime - 30_000L
        val windowEnd = callCreateTime + 130_000L // 响铃超时上限 125s + 余量
        val windowEntities = chatMessageDAO.getMessagesByTimeRange(
            conversationId, windowStart, windowEnd
        )

        // 找到该窗口内、不含目标 callId、且携带 call_control ToolCall 的 assistant 节点
        val triggerToolCallIds = mutableSetOf<String>()
        for (entity in windowEntities) {
            val uiMsg = decodeUIMessageSafely(entity)
            if (uiMsg.callId == callId) continue // 已在第 1 步覆盖
            val callControlCall = uiMsg.parts
                .filterIsInstance<UIMessagePart.ToolCall>()
                .firstOrNull { it.toolName == CALL_CONTROL_TOOL_NAME }
            if (callControlCall != null) {
                triggerToolCallIds.add(callControlCall.toolCallId)
                entitiesToDelete.add(entity)
            }
        }

        // 找到对应的 ToolResult 节点
        for (entity in windowEntities) {
            val uiMsg = decodeUIMessageSafely(entity)
            if (uiMsg.callId == callId) continue
            val matched = uiMsg.parts.any { part ->
                part is UIMessagePart.ToolResult && part.toolCallId in triggerToolCallIds
            }
            if (matched) entitiesToDelete.add(entity)
        }

        // 3. 兼容旧版本数据：用户拨号的隐藏决策消息创建时未携带 callId（NORMAL 来源），
        //    按「USER + skipContext + 固定决策文案 + 时间窗口」识别一并删除，
        //    避免删除通话记录后 AI 上下文残留旧通话请求而误回 0/1。
        //    新版 CALL_REQUEST 决策消息带 callId，已由第 1 步精确覆盖，不在此扩展范围。
        for (entity in windowEntities) {
            if (isCallRelatedMessageForDelete(decodeUIMessageSafely(entity), callId, callCreateTime)) {
                entitiesToDelete.add(entity)
            }
        }

        // 4. 去重后按节点删除（CASCADE 自动清理 messages）
        val nodeIds = entitiesToDelete.map { it.nodeId }.distinct()
        if (nodeIds.isNotEmpty()) {
            chatMessageDAO.deleteNodesAndMessages(nodeIds)
        }
        entitiesToDelete.size
    }

    /**
     * 按 [startTime, endTime] 闭区间拉取指定会话的消息（按创建时间升序），
     * 仅取每个节点的当前选中版本（DAO 层 JOIN 节点表按 order_index = select_index 过滤）。
     *
     * 用于手动重新生成片段记忆 / 查看 segment 原始消息，避免同一节点下多个版本
     * 污染 segment 摘要，与 [getMessagesForSegmentSummary] 的版本过滤策略保持一致。
     */
    suspend fun getMessagesByTimeRangeForSegment(
        convId: String,
        startTime: Long,
        endTime: Long
    ): List<ChatMessageEntity> {
        return chatMessageDAO.getMessagesByTimeRangeForSegment(convId, startTime, endTime)
    }

    /**
     * ✨ 强力校准：重新计算消息节点的创建时间。
     * 自动修正那些被误更新为当前时间的节点，并输出详细受影响信息。
     * @param conversationId 如果传入，则仅校准指定会话；否则跑全局校准。
     */
    /**
     * ✨ 强力校准：重新计算所有消息节点的创建时间，并清理幽灵节点。
     * 1. 自动修正那些被误更新为当前时间的节点时间戳。
     * 2. 物理删除完全没有消息关联的孤立节点。
     */
    suspend fun recomputeNodeTimestamps() = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "🔍 开始执行消息节点大体检 (校准+清理)...")
            val startTime = System.currentTimeMillis()
            val writableDb = db.openHelper.writableDatabase

            // 第一步：纠正时间偏差 (全量溯源)
            val updatedRows = writableDb.compileStatement("""
                UPDATE `chat_message_nodes`
                SET `created_at` = (
                    SELECT MIN(`created_at`) FROM `chat_messages`
                    WHERE `chat_messages`.`node_id` = `chat_message_nodes`.`id`
                )
                WHERE `id` IN (
                    SELECT n.id FROM `chat_message_nodes` n
                    INNER JOIN `chat_messages` m ON n.id = m.node_id
                    GROUP BY n.id
                    HAVING ABS(MIN(m.created_at) - n.created_at) > 1000
                )
            """.trimIndent()).executeUpdateDelete()

            // 第二步：清理幽灵节点 (完全没有消息关联的节点)
            val deletedRows = writableDb.compileStatement("""
                DELETE FROM `chat_message_nodes`
                WHERE `id` NOT IN (SELECT DISTINCT `node_id` FROM `chat_messages`)
            """.trimIndent()).executeUpdateDelete()

            val duration = System.currentTimeMillis() - startTime
            Log.i(TAG, "✅ 体检完成！修复了 $updatedRows 个乱序节点，清理了 $deletedRows 个幽灵节点，总耗时 ${duration}ms")
        } catch (e: Exception) {
            Log.e(TAG, "❌ 消息节点体检失败: ${e.message}", e)
        }
    }
}
