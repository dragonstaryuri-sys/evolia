package me.rerere.rikkahub.core.data.db.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import me.rerere.rikkahub.core.data.db.entity.ConversationEntity
import me.rerere.rikkahub.core.data.repository.LightConversationEntity

data class AssistantCountResult(
    val assistantId: String,
    val count: Int
)

data class AssistantLastMessageResult(
    val assistantId: String,
    val content: String?,
    val createdAt: Long = 0L
)

@Dao
interface ConversationDAO {
    @Query("SELECT * FROM conversationentity ORDER BY is_pinned DESC, update_at DESC")
    fun getAll(): Flow<List<ConversationEntity>>

    @Query("SELECT id, assistant_id as assistantId, title, is_pinned as isPinned, create_at as createAt, update_at as updateAt, is_consolidated as isConsolidated FROM conversationentity ORDER BY update_at DESC")
    fun getAllLight(): Flow<List<LightConversationEntity>>

    /**
     * ✨ 高效查询：精准获取每个智能体“排序最靠前会话”的“最后一条消息”
     *
     * 取数逻辑（2026-12-06 修复）：
     * 1. 先按「节点」定位最新一条：会话置顶优先 -> 会话更新时间倒序 -> 节点创建时间倒序（节点 created_at 不可变）。
     *    不能直接对 chat_messages 按 created_at 排序，因为编辑/重新生成历史消息会在旧节点下追加
     *    一个「当前时间戳」的新版本行，会把旧节点误判为「最新消息」（见 getLatestSelectedMessageCursor 的同款约束）。
     * 2. 再 JOIN 节点表，取该最新节点下 m.order_index = n.select_index 的「当前选中版本」消息内容与时间。
     */
    @Query("""
        SELECT assistant_id as assistantId,
        (
            SELECT m.content_json
            FROM chat_message_nodes n
            INNER JOIN chat_messages m ON m.node_id = n.id
            INNER JOIN ConversationEntity conv ON n.conversation_id = conv.id
            WHERE conv.assistant_id = c.assistant_id
              AND m.is_deleted = 0
              AND m.order_index = n.select_index
              AND m.content_json NOT LIKE '%"skipContext":true%'
            ORDER BY conv.is_pinned DESC, conv.update_at DESC, n.created_at DESC, n.id DESC
            LIMIT 1
        ) as content,
        (
            SELECT m.created_at
            FROM chat_message_nodes n
            INNER JOIN chat_messages m ON m.node_id = n.id
            INNER JOIN ConversationEntity conv ON n.conversation_id = conv.id
            WHERE conv.assistant_id = c.assistant_id
              AND m.is_deleted = 0
              AND m.order_index = n.select_index
              AND m.content_json NOT LIKE '%"skipContext":true%'
            ORDER BY conv.is_pinned DESC, conv.update_at DESC, n.created_at DESC, n.id DESC
            LIMIT 1
        ) as createdAt
        FROM ConversationEntity c
        GROUP BY assistant_id
    """)
    fun getAssistantsLastMessagesFlow(): Flow<List<AssistantLastMessageResult>>

    @Query("SELECT * FROM conversationentity ORDER BY is_pinned DESC, update_at DESC")
    fun getAllPaging(): PagingSource<Int, ConversationEntity>

    @Query("SELECT * FROM conversationentity WHERE assistant_id = :assistantId ORDER BY is_pinned DESC, update_at DESC")
    fun getConversationsOfAssistant(assistantId: String): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversationentity WHERE assistant_id = :assistantId ORDER BY is_pinned DESC, update_at DESC")
    fun getConversationsOfAssistantAnyMode(assistantId: String): Flow<List<ConversationEntity>>

    // 按 update_at 过滤：只取最后更新时间在 startTimeThreshold 之后的会话
    // （一个会话最后更新时间早于起点 ⇒ 所有消息都早于起点，可整段跳过）
    @Query("SELECT * FROM conversationentity WHERE assistant_id = :assistantId AND update_at >= :startTimeThreshold ORDER BY is_pinned DESC, update_at DESC")
    fun getConversationsOfAssistantAnyModeAfter(assistantId: String, startTimeThreshold: Long): Flow<List<ConversationEntity>>

    @Query("SELECT id, assistant_id as assistantId, title, is_pinned as isPinned, create_at as createAt, update_at as updateAt, is_consolidated as isConsolidated FROM conversationentity WHERE assistant_id = :assistantId ORDER BY is_pinned DESC, update_at DESC")
    fun getConversationsOfAssistantPaging(assistantId: String): PagingSource<Int, LightConversationEntity>

    @Query("SELECT * FROM conversationentity WHERE assistant_id = :assistantId ORDER BY is_pinned DESC, update_at DESC LIMIT :limit")
    suspend fun getRecentConversationsOfAssistant(assistantId: String, limit: Int): List<ConversationEntity>

    // 获取最新会话（忽略置顶，仅按更新时间）
    @Query("SELECT * FROM conversationentity WHERE assistant_id = :assistantId ORDER BY update_at DESC, create_at DESC LIMIT :limit")
    suspend fun getLatestConversationsOfAssistant(assistantId: String, limit: Int): List<ConversationEntity>

    // 仅取最新会话 ID（按更新时间，忽略置顶）。供定时任务/后台回调等自动化路径定位会话，
    // 避免为找一条 ID 而全量加载会话（含旧版 nodes 列整串 JSON）。
    @Query("SELECT id FROM conversationentity WHERE assistant_id = :assistantId ORDER BY update_at DESC, create_at DESC LIMIT 1")
    suspend fun getLatestConversationIdOfAssistant(assistantId: String): String?

    // 轻量会话元数据（仅基本列，不触消息与旧 nodes 列）。供记忆整合等需要遍历全部会话
    // 做计数/排序的批量扫描场景；需要消息内容时再按会话用 getConversationById 拉取。
    @Query("SELECT id, assistant_id as assistantId, title, is_pinned as isPinned, create_at as createAt, update_at as updateAt, is_consolidated as isConsolidated FROM conversationentity WHERE assistant_id = :assistantId ORDER BY is_pinned DESC, update_at DESC")
    suspend fun getConversationMetasOfAssistant(assistantId: String): List<LightConversationEntity>

    // 轻量取单个会话元数据（置顶优先，与 getConversationsOfAssistant 列表序一致）
    @Query("SELECT id, assistant_id as assistantId, title, is_pinned as isPinned, create_at as createAt, update_at as updateAt, is_consolidated as isConsolidated FROM conversationentity WHERE assistant_id = :assistantId ORDER BY is_pinned DESC, update_at DESC LIMIT 1")
    suspend fun getFirstConversationMetaOfAssistant(assistantId: String): LightConversationEntity?

    // 获取助手最近的会话（不分模式）
    @Query("SELECT * FROM conversationentity WHERE assistant_id = :assistantId ORDER BY update_at DESC, create_at DESC LIMIT :limit")
    suspend fun getRecentConversationsOfAssistantAnyMode(assistantId: String, limit: Int): List<ConversationEntity>

    // 获取助手上一次会话（排除当前会话）
    @Query("SELECT * FROM conversationentity WHERE assistant_id = :assistantId AND id != :excludeId ORDER BY update_at DESC, create_at DESC LIMIT :limit")
    suspend fun getRecentConversationsOfAssistantExclude(assistantId: String, excludeId: String, limit: Int): List<ConversationEntity>

    @Query("SELECT * FROM conversationentity WHERE (title LIKE '%' || :searchText || '%' OR nodes LIKE '%' || :searchText || '%') ORDER BY is_pinned DESC, update_at DESC")
    fun searchConversations(searchText: String): Flow<List<ConversationEntity>>

    @Query("SELECT id, assistant_id as assistantId, title, is_pinned as isPinned, create_at as createAt, update_at as updateAt, is_consolidated as isConsolidated FROM conversationentity WHERE (title LIKE '%' || :searchText || '%' OR nodes LIKE '%' || :searchText || '%') ORDER BY is_pinned DESC, update_at DESC")
    fun searchConversationsPaging(searchText: String): PagingSource<Int, LightConversationEntity>

    @Query("SELECT * FROM conversationentity WHERE assistant_id = :assistantId AND (title LIKE '%' || :searchText || '%' OR nodes LIKE '%' || :searchText || '%') ORDER BY is_pinned DESC, update_at DESC")
    fun searchConversationsOfAssistant(assistantId: String, searchText: String): Flow<List<ConversationEntity>>

    @Query("SELECT id, assistant_id as assistantId, title, is_pinned as isPinned, create_at as createAt, update_at as updateAt, is_consolidated as isConsolidated FROM conversationentity WHERE assistant_id = :assistantId AND (title LIKE '%' || :searchText || '%' OR nodes LIKE '%' || :searchText || '%') ORDER BY is_pinned DESC, update_at DESC")
    fun searchConversationsOfAssistantPaging(assistantId: String, searchText: String): PagingSource<Int, LightConversationEntity>

    @Query("SELECT * FROM conversationentity WHERE id = :id")
    fun getConversationFlowById(id: String): Flow<ConversationEntity?>

    @Query("SELECT * FROM conversationentity WHERE id = :id")
    suspend fun getConversationById(id: String): ConversationEntity?

    @Insert
    suspend fun insert(conversation: ConversationEntity)

    @Update
    suspend fun update(conversation: ConversationEntity)

    @Upsert
    suspend fun upsert(conversation: ConversationEntity)

    @Delete
    suspend fun delete(conversation: ConversationEntity)

    @Query("DELETE FROM conversationentity")
    suspend fun deleteAll()

    @Query("DELETE FROM conversationentity WHERE assistant_id = :assistantId")
    suspend fun deleteConversationsByAssistant(assistantId: String)

    /** 单列轻量查询：仅取会话标题（Agent 文件页旧会话目录分组展示用，禁止全量水合）。 */
    @Query("SELECT title FROM conversationentity WHERE id = :conversationId LIMIT 1")
    suspend fun getConversationTitleById(conversationId: String): String?

    @Query("SELECT title FROM conversationentity WHERE id = :conversationId LIMIT 1")
    fun observeConversationTitle(conversationId: String): Flow<String?>

    /** 单列轻量查询：仅取会话归属的助手 id（Agent 文件页旧会话目录迁移用，禁止全量水合）。 */
    @Query("SELECT assistant_id FROM conversationentity WHERE id = :conversationId LIMIT 1")
    suspend fun getConversationAssistantIdById(conversationId: String): String?

    @Query("SELECT * FROM conversationentity WHERE is_pinned = 1 ORDER BY update_at DESC")
    fun getPinnedConversations(): Flow<List<ConversationEntity>>

    @Query("UPDATE conversationentity SET is_pinned = :isPinned WHERE id = :id")
    suspend fun updatePinStatus(id: String, isPinned: Boolean)

    @Query("UPDATE conversationentity SET is_consolidated = :isConsolidated WHERE id = :id")
    suspend fun updateConsolidatedStatus(id: String, isConsolidated: Boolean)

    @Deprecated("已被 updateLastArchivedMessageTime 替代，保留以维持 schema 兼容。")
    @Query("UPDATE conversationentity SET truncate_index = :truncateIndex WHERE id = :id")
    suspend fun updateTruncateIndex(id: String, truncateIndex: Int)

    @Query("UPDATE conversationentity SET last_archived_message_time = :lastArchivedMessageTime WHERE id = :id")
    suspend fun updateLastArchivedMessageTime(id: String, lastArchivedMessageTime: Long)

    // Stats queries for MenuVM optimization
    @Query("SELECT COUNT(*) FROM conversationentity")
    fun getConversationCountFlow(): Flow<Int>

    @Query("SELECT DISTINCT date(create_at / 1000, 'unixepoch', 'localtime') as createDate FROM conversationentity ORDER BY createDate DESC")
    fun getDistinctCreateDatesFlow(): Flow<List<String>>

    @Query("SELECT DISTINCT date(create_at / 1000, 'unixepoch', 'localtime') as createDate FROM conversationentity")
    suspend fun getDistinctCreateDates(): List<String>

    @Query("SELECT assistant_id as assistantId, COUNT(*) as count FROM conversationentity GROUP BY assistant_id ORDER BY count DESC LIMIT 1")
    fun getMostActiveAssistantFlow(): Flow<AssistantCountResult?>

    // Get hour of day for each conversation's creation time (for time label calculation)
    @Query("SELECT CAST(strftime('%H', create_at / 1000, 'unixepoch', 'localtime') AS INTEGER) as hour FROM conversationentity")
    fun getConversationHoursFlow(): Flow<List<Int>>

    // Per-assistant chat count
    @Query("SELECT COUNT(*) FROM conversationentity WHERE assistant_id = :assistantId")
    fun getConversationCountByAssistantFlow(assistantId: String): Flow<Int>
}
