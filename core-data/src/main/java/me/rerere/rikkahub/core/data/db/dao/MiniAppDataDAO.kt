package me.rerere.rikkahub.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import me.rerere.rikkahub.core.data.db.entity.ExtensionDataStateEntity
import kotlinx.coroutines.flow.Flow
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity
import me.rerere.rikkahub.core.data.db.entity.MiniAppVersionEntity

/**
 * Mini App 私有数据与版本 DAO（详设 6.5 / 6.6）。
 * 全部查询绑定 app_id，保证数据隔离；扩展不得直接执行 SQL。
 */
data class RetainedData(
    val appId: String, val rowCount: Long, val lastRow: Long, val revision: Long?, val lastCommit: String?,
)

// A pending install can temporarily have no visible package. Never offer its rows for removal.
private const val RETAINED_DATA = """
    SELECT d.app_id AS appId, COUNT(*) AS rowCount, MAX(d.id) AS lastRow,
           s.data_revision AS revision, s.last_commit_id AS lastCommit
    FROM mini_app_data AS d
    LEFT JOIN extension_data_state AS s ON s.app_id = d.app_id
    WHERE NOT EXISTS (SELECT 1 FROM extensions e WHERE e.app_id = d.app_id)
      AND NOT EXISTS (SELECT 1 FROM extension_install_operations op
                      WHERE op.app_id = d.app_id AND op.operation_state != 'COMPLETED')
"""

@Dao
interface MiniAppDataDAO {
    @Query(RETAINED_DATA + " GROUP BY d.app_id ORDER BY d.app_id")
    fun observeRetained(): Flow<List<RetainedData>>

    @Query(RETAINED_DATA + " AND d.app_id = :appId GROUP BY d.app_id")
    suspend fun retained(appId: String): RetainedData?

    @Query("SELECT * FROM extension_data_state WHERE app_id = :appId")
    suspend fun state(appId: String): ExtensionDataStateEntity?

    @Upsert
    suspend fun saveState(state: ExtensionDataStateEntity)

    @Query("DELETE FROM extension_data_state WHERE app_id = :appId")
    suspend fun forgetState(appId: String)

    @Query("SELECT COUNT(*) FROM mini_app_data WHERE app_id = :appId")
    suspend fun countAll(appId: String): Long

    @Query("SELECT * FROM mini_app_data WHERE app_id = :appId AND id > :afterId ORDER BY id LIMIT :limit")
    suspend fun page(appId: String, afterId: Long, limit: Int): List<MiniAppDataEntity>

    @Query("""
        UPDATE extension_data_state SET data_revision = data_revision + 1
        WHERE app_id = :appId AND data_revision = :expected AND data_revision < 9223372036854775807
    """)
    suspend fun advance(appId: String, expected: Long): Int

    @Query("SELECT EXISTS(SELECT 1 FROM extension_install_operations WHERE app_id = :appId AND operation_state != 'COMPLETED')")
    suspend fun pending(appId: String): Boolean

    private suspend fun changed(appId: String) {
        check(!pending(appId)) { "EXTENSION_BUSY" }
        val before = state(appId)
        if (before == null) saveState(ExtensionDataStateEntity(appId))
        check(advance(appId, before?.dataRevision ?: 0) == 1) { "DATA_REVISION_CHANGED" }
    }


    @Query("SELECT EXISTS(SELECT 1 FROM mini_app_data WHERE app_id = :appId)")
    suspend fun hasData(appId: String): Boolean

    @Query("SELECT * FROM mini_app_data WHERE app_id = :appId AND collection = :collection AND record_id = :recordId")
    suspend fun get(appId: String, collection: String, recordId: String): MiniAppDataEntity?

    /** 分页列表，按创建时间倒序 */
    @Query("SELECT * FROM mini_app_data WHERE app_id = :appId AND collection = :collection ORDER BY created_at DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun list(appId: String, collection: String, limit: Int, offset: Int): List<MiniAppDataEntity>

    @Query("SELECT COUNT(*) FROM mini_app_data WHERE app_id = :appId AND collection = :collection")
    suspend fun count(appId: String, collection: String): Int

    @Query("SELECT * FROM mini_app_data WHERE app_id = :appId AND collection = :collection")
    fun observeCollection(appId: String, collection: String): Flow<List<MiniAppDataEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertRow(entity: MiniAppDataEntity): Long

    @Transaction
    suspend fun insert(entity: MiniAppDataEntity): Long {
        val id = insertRow(entity)
        if (id != -1L) changed(entity.appId)
        return id
    }

    @Query("""
        UPDATE mini_app_data SET data = :data, updated_at = :updatedAt
        WHERE id = :id AND app_id = :appId AND collection = :collection AND record_id = :recordId
    """)
    suspend fun updateRow(id: Long, appId: String, collection: String, recordId: String, data: String, updatedAt: Long): Int

    @Transaction
    suspend fun update(entity: MiniAppDataEntity): Boolean {
        val updated = updateRow(entity.id, entity.appId, entity.collection, entity.recordId, entity.data, entity.updatedAt)
        if (updated > 0) changed(entity.appId)
        return updated > 0
    }

    @Query("DELETE FROM mini_app_data WHERE app_id = :appId AND collection = :collection AND record_id = :recordId")
    suspend fun deleteRow(appId: String, collection: String, recordId: String): Int

    @Transaction
    suspend fun delete(appId: String, collection: String, recordId: String): Boolean {
        val removed = deleteRow(appId, collection, recordId)
        if (removed > 0) changed(appId)
        return removed > 0
    }

    @Query("DELETE FROM mini_app_data WHERE app_id = :appId")
    suspend fun clearRows(appId: String): Int

    @Transaction
    suspend fun deleteByAppId(appId: String) {
        if (clearRows(appId) > 0) changed(appId)
    }

    @Query("DELETE FROM mini_app_data WHERE app_id = :appId AND collection = :collection")
    suspend fun clearCollection(appId: String, collection: String): Int

    @Transaction
    suspend fun deleteCollection(appId: String, collection: String) {
        if (clearCollection(appId, collection) > 0) changed(appId)
    }
}

@Dao
interface MiniAppVersionDAO {

    @Query("SELECT * FROM mini_app_versions WHERE app_id = :appId ORDER BY installed_at DESC, id DESC LIMIT 1")
    suspend fun getLatest(appId: String): MiniAppVersionEntity?

    @Insert
    suspend fun insert(version: MiniAppVersionEntity)

    @Query("DELETE FROM mini_app_versions WHERE app_id = :appId")
    suspend fun deleteByAppId(appId: String)
}
