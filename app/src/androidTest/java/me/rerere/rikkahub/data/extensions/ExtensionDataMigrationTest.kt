package me.rerere.rikkahub.data.extensions

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity
import me.rerere.rikkahub.data.db.AppDatabase
import org.junit.Assert.*
import org.junit.Test

class ExtensionDataMigrationTest {
    private val host = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun AppDatabase.withFixture(block: suspend (AppDatabase) -> Unit) {
        try { block(this) } finally { close() }
    }

    @Test fun migrateVersion50PreservesUnknownAndRetainedDataAndOldJournal() = runBlocking(Dispatchers.IO) {
        val dbName = "extension-migration-${UUID.randomUUID()}.db"
        try {
            // Recreate only the two tables which differ between snapshots 50 and 51 in an empty,
            // randomly named fixture. The legacy journal DDL is the original 48->49 migration.
            Room.databaseBuilder(host, AppDatabase::class.java, dbName).build().withFixture { seed ->
                val db = seed.openHelper.writableDatabase
                db.execSQL("DROP TABLE extension_data_state")
                db.execSQL("DROP TABLE extension_install_operations")
                AppDatabase.MIGRATION_48_49.migrate(db)
                db.execSQL("INSERT INTO mini_app_versions(app_id,version,schema_version,installed_at) VALUES ('history','1.0.0',5,10),('history','1.0.1',7,10),('history','1.0.2',9,3)")
                db.execSQL("INSERT INTO mini_app_data(app_id,collection,record_id,data,created_at,updated_at) VALUES ('orphan','items','marker','{}',7,8)")
                db.execSQL("INSERT INTO extension_install_operations(operation_id,app_id,operation_type,operation_state,created_at,updated_at) VALUES ('old','history','UPDATE','FILES_SWITCHED',2,3)")
                db.execSQL("INSERT INTO extensions(app_id,name,description,extension_type,version,source_type,created_origin,manifest_version,install_path,package_hash,is_enabled,is_builtin,created_at,updated_at,installed_at) VALUES ('empty','n','','mini_app','1.0.0','LOCAL_CREATED','LOCAL_CREATED',1,'dir','hash',1,0,1,2,3)")
                db.execSQL("UPDATE room_master_table SET identity_hash='14310dbf65d2f5f0036a199ca2aeda7c' WHERE id=42")
                db.version = 50
            }
            repeat(2) {
                Room.databaseBuilder(host, AppDatabase::class.java, dbName)
                    .addMigrations(AppDatabase.MIGRATION_50_51).build().withFixture { db ->
                        val dao = db.miniAppDataDao()
                        assertEquals(7, dao.state("history")?.schemaVersion)
                        assertNull(checkNotNull(dao.state("empty")).schemaVersion)
                        val retained = checkNotNull(dao.state("orphan"))
                        assertNull(retained.schemaVersion)
                        assertNull(retained.schemaDigest)
                        assertEquals(0L, retained.dataRevision)
                        assertEquals("{}", dao.get("orphan", "items", "marker")?.data)
                        val legacy = db.extensionDao().getPendingOperations().single()
                        assertEquals("FILES_SWITCHED", legacy.operationState)
                        assertNull(legacy.targetFileDigest)
                        assertNull(legacy.expectedDataRevision)
                        assertEquals(51, db.openHelper.readableDatabase.version)
                    }
            }
        } finally { host.deleteDatabase(dbName) }
    }

    @Test fun revisionsTrackMutationsNotConflictsAndRollBackAtomically() = runBlocking(Dispatchers.IO) {
        Room.inMemoryDatabaseBuilder(host, AppDatabase::class.java).build().withFixture { db ->
            val dao = db.miniAppDataDao()
            val first = MiniAppDataEntity(appId = "a", collection = "items", recordId = "one",
                data = "{}", createdAt = 1, updatedAt = 1)
            val id = dao.insert(first)
            assertTrue(id > 0)
            assertEquals(-1L, dao.insert(first))
            assertFalse(dao.update(first.copy(id = id, appId = "b")))
            assertNull(dao.state("b"))
            assertEquals(1L, dao.state("a")?.dataRevision)
            assertTrue(dao.update(first.copy(id = id, data = """{"amount":12}""")))
            assertEquals(2L, dao.state("a")?.dataRevision)
            assertEquals(0, dao.advance("a", 1))
            dao.insert(first.copy(recordId = "two"))
            assertEquals("one", dao.page("a", 0, 1).single().recordId)
            assertEquals("two", dao.page("a", id, 1).single().recordId)
            assertEquals(2L, dao.countAll("a"))
            assertTrue(runCatching {
                db.withTransaction {
                    dao.deleteByAppId("a")
                    error("abort fixture")
                }
            }.isFailure)
            assertEquals(2L, dao.countAll("a"))
            assertEquals(3L, dao.state("a")?.dataRevision)
            assertTrue(dao.delete("a", "items", "two"))
            assertFalse(dao.delete("a", "items", "two"))
            assertEquals(4L, dao.state("a")?.dataRevision)
            dao.deleteByAppId("a")
            assertEquals(5L, dao.state("a")?.dataRevision)
        }
    }
}
