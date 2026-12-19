package me.rerere.rikkahub.data.extensions

import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import java.io.Closeable
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.rikkahub.core.data.db.dao.MiniAppDataDAO
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity

/**
 * Disposable host cache, never an extension file or a Room table. The unique index checks
 * collisions across batches without retaining every record id on the heap. Only verified
 * output is staged. The digest stays in memory and is checked inside the final transaction.
 */
internal class MigrationStage private constructor(
    private val file: File, private val digest: ByteArray, expires: Long,
) : Closeable {
    private val eviction = cleanup.launch {
        delay((expires - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        discard(file)
    }

    override fun close() {
        eviction.cancel()
        discard(file)
    }

    fun cancel() {
        cleanup.launch { close() }
    }

    /** Insert one row at a time. A missing, changed or truncated file rolls back the entire install. */
    suspend fun applyTo(dao: MiniAppDataDAO, appId: String, count: Long, authorize: () -> Unit) {
        check(file.isFile && file.canonicalFile == File(file.parentFile!!.canonicalFile, file.name))
        val actual = MessageDigest.getInstance("SHA-256")
        var written = 0L
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { source ->
            source.rawQuery("SELECT id, collection, record_id, data, created_at, updated_at FROM rows_to_apply ORDER BY id", null)
                .use { cursor ->
                    while (cursor.moveToNext()) {
                        if (written % 32 == 0L) authorize()
                        val row = MiniAppDataEntity(cursor.getLong(0), appId, cursor.getString(1), cursor.getString(2),
                            cursor.getString(3), cursor.getLong(4), cursor.getLong(5))
                        actual.include(row)
                        check(++written <= count && dao.insertRow(row) == row.id)
                    }
                }
        }
        authorize()
        check(written == count && digest.contentEquals(actual.digest()))
    }

    companion object {
        private const val PREFIX = "extension-migration-"
        private val session = PREFIX + UUID.randomUUID() + "-"
        private val cleanup = CoroutineScope(Dispatchers.IO)

        private fun discard(file: File) {
            // Cleanup failure must never change the result of an already committed install.
            runCatching { SQLiteDatabase.deleteDatabase(file) }
        }

        /** No approval survives process death. Never sweep a concurrent preview. */
        fun reclaim(cache: File) {
            cache.listFiles()?.filter {
                it.name.startsWith(PREFIX) && it.name.endsWith(".db") && !it.name.startsWith(session)
            }?.forEach(::discard)
        }

        private fun MessageDigest.include(row: MiniAppDataEntity) {
            // Length prefixes disambiguate adjacent values without retaining a second encoded batch.
            update("${row.id}:${row.createdAt}:${row.updatedAt}:".encodeToByteArray())
            for (value in listOf(row.collection, row.recordId, row.data)) {
                val bytes = value.encodeToByteArray()
                update("${bytes.size}:".encodeToByteArray())
                update(bytes)
            }
        }

        suspend fun create(
            cache: File, expires: Long,
            produce: suspend ((List<MiniAppDataEntity>) -> Unit) -> Unit,
        ): MigrationStage {
            val file = File.createTempFile(session, ".db", cache)
            val hash = MessageDigest.getInstance("SHA-256")
            try {
                SQLiteDatabase.openOrCreateDatabase(file, null).use { stage ->
                    stage.disableWriteAheadLogging()
                    stage.execSQL("""CREATE TABLE rows_to_apply(
                        id INTEGER PRIMARY KEY, collection TEXT NOT NULL, record_id TEXT NOT NULL,
                        data TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                        UNIQUE(collection, record_id))""")
                    stage.compileStatement("INSERT INTO rows_to_apply VALUES (?, ?, ?, ?, ?, ?)").use { insert ->
                        produce { rows ->
                            // Do not hold a thread-affine SQLite transaction while running scripts.
                            stage.beginTransaction()
                            try {
                                for (row in rows) {
                                    insert.bindLong(1, row.id)
                                    insert.bindString(2, row.collection)
                                    insert.bindString(3, row.recordId)
                                    insert.bindString(4, row.data)
                                    insert.bindLong(5, row.createdAt)
                                    insert.bindLong(6, row.updatedAt)
                                    check(insert.executeInsert() == row.id)
                                    hash.include(row)
                                }
                                stage.setTransactionSuccessful()
                            } finally {
                                stage.endTransaction()
                            }
                        }
                    }
                }
                return MigrationStage(file, hash.digest(), expires)
            } catch (failure: Throwable) {
                discard(file)
                throw failure
            }
        }
    }
}
