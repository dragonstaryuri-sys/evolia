package me.rerere.rikkahub.data.extensions

import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.db.entity.ExtensionInstallOperationEntity
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity
import me.rerere.rikkahub.core.data.repository.ExtensionRepository
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.extensions.runtime.DraftScriptEngine
import me.rerere.rikkahub.data.extensions.runtime.ScriptResult
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** No application database or existing extension directory is opened by this fixture. */
class ExtensionInstallRecoveryRegressionTest {
    @Test fun transformedRowsReachTheTargetToolInTheIsolatedEngine() = runBlocking(Dispatchers.IO) {
        val host = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(host.cacheDir, "reader-${UUID.randomUUID()}").apply { check(mkdir()) }
        try {
            val tool = ManifestTool(entry = "cost.js", permissions = listOf(ExtensionPermissions.STORAGE_READ))
            val manifest = ExtensionManifest(tools = listOf(tool))
            File(dir, tool.entry).writeText("""
                function verifyMigrated(collection, id, data) {
                    return collection === "costs" && id === "r" && data.total === 7;
                }
                if (!Array.isArray(globalThis.arguments.readback)) throw new Error("unexpected call");
            """.trimIndent())
            val reader = checkNotNull(MigrationReadback.from(dir, manifest, packageTree(dir)))
            val row = MiniAppDataEntity(appId = "fixture.cost", collection = "costs", recordId = "r",
                data = """{"total":7}""", createdAt = 1L, updatedAt = 1L)
            val engine = me.rerere.rikkahub.data.extensions.runtime.IsolatedDraftEngine(host)
            reader.verify(listOf(row), engine) {}
            val unreadable = row.copy(data = """{"amount":7}""")
            assertTrue(runCatching { reader.verify(listOf(unreadable), engine) {} }.isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }

    private class Fixture {
        val id = UUID.randomUUID().toString()
        val appId = "fixture.recovery"
        val dbName = "recovery-$id.db"
        val host = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(host.cacheDir, "recovery-$id").apply { check(mkdir()) }
        val context = object : ContextWrapper(host) {
            override fun getFilesDir() = root
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        }
        val db = Room.databaseBuilder(host, AppDatabase::class.java, dbName).build()
        val repo = ExtensionRepository(db.extensionDao(), db.extensionToolConfigDao(), db.miniAppDataDao(), db.miniAppVersionDao())
        val installer = ExtensionInstaller(context, db, repo)
        val target = File(ExtensionInstaller.installedDir(context), appId)
        val backup = File(ExtensionInstaller.backupsRoot(context), id)
        val staging = File(ExtensionInstaller.stagingRoot(context), id)
        val source = File(root, "source")

        suspend fun prepare() {
            ExtensionTemplates.scaffold("Example", appId, ExtensionType.MINI_APP,
                ExtensionTemplates.TEMPLATE_EMPTY_MINIAPP).forEach { (path, text) ->
                File(source, path).apply { parentFile!!.mkdirs() }.writeText(text)
            }
            installer.installFromDirectory(source)
            repo.insertMiniAppData(MiniAppDataEntity(appId = appId, collection = "items",
                recordId = "marker", data = "{}", createdAt = 1L, updatedAt = 1L))
            val manifest = File(source, "manifest.json")
            manifest.writeText(checkNotNull(ExtensionCreator.rewriteManifestVersionJson(manifest.readText(), "1.0.1")))
        }

        fun changeSchema(body: String? = null) {
            val file = File(source, "manifest.json")
            val manifest = kotlinx.serialization.json.Json.parseToJsonElement(file.readText()) as kotlinx.serialization.json.JsonObject
            val storage = kotlinx.serialization.json.Json.parseToJsonElement("""{"schema_version":2,"collections":[{"name":"costs"}]}""")
            file.writeText(kotlinx.serialization.json.JsonObject(manifest + ("storage" to storage)).toString())
            val html = File(source, "web/index.html")
            if ("readback.js" !in html.readText()) html.appendText("""<script src="readback.js"></script>""")
            File(source, "web/readback.js").writeText("""
                function verifyMigrated(collection, id, data) {
                    return collection === "costs" && (id !== "second" || data.amount * 2 === 25);
                }
            """.trimIndent())
            if (body != null) File(source, "migrations/1_to_2.js").apply { parentFile!!.mkdirs() }.writeText(body)
        }

        suspend fun review(): DataUpgradeReview {
            val e = runCatching { installer.installFromDirectory(source) }.exceptionOrNull()
            assertTrue(e.toString(), e is DataUpgradeRequired)
            return (e as DataUpgradeRequired).review
        }

        suspend fun interrupt(backupPath: String? = backup.relativeTo(root).path) {
            repo.upsertInstallOperation(ExtensionInstallOperationEntity(
                operationId = id, appId = appId, operationType = "UPDATE", oldVersion = "1.0.0",
                targetVersion = "1.0.1", operationState = ExtensionInstallOperationState.FILES_SWITCHED,
                stagingPath = staging.relativeTo(root).path, backupPath = backupPath, createdAt = 1L, updatedAt = 1L,
            ))
            backup.parentFile!!.mkdirs()
            check(target.renameTo(backup))
            check(source.copyRecursively(target))
        }

        suspend fun verifyVersion(expected: String) {
            assertEquals(expected, ZipPackageReader().parseManifestFromDirectory(target).version)
            assertEquals(expected, repo.getExtension(appId)?.version)
            assertEquals(expected, repo.getLatestMiniAppVersion(appId)?.version)
            assertEquals(expected, repo.observeSettledExtensions().first().single().version)
            assertTrue(repo.getPendingInstallOperations().isEmpty())
            assertFalse(backup.exists())
            assertFalse(staging.exists())
        }

        suspend fun verifyPending() {
            repeat(2) {
                installer.recoverPendingOperations()
                assertEquals("1.0.1", ZipPackageReader().parseManifestFromDirectory(target).version)
                assertEquals("1.0.0", repo.getExtension(appId)?.version)
                assertNotNull(repo.getInstallOperation(id))
                assertTrue(repo.observeSettledExtensions().first().isEmpty())
            }
        }
    }

    private fun fixture(retainMarker: Boolean = true, test: suspend Fixture.() -> Unit) = runBlocking(Dispatchers.IO) {
        val f = Fixture()
        try {
            f.prepare()
            f.test()
            if (retainMarker) assertEquals("{}", f.repo.getMiniAppData(f.appId, "items", "marker")?.data)
        } finally {
            f.db.close()
            f.host.deleteDatabase(f.dbName)
            f.root.deleteRecursively()
        }
    }

    @Test fun upgradeRevokesRemovedPermissionsAndRetainsSchemaOnUninstall() = fixture {
        val file = File(source, "manifest.json")
        val old = checkNotNull(db.miniAppDataDao().state(appId))
        assertNotNull(old.schemaDigest)
        assertEquals(1L, old.dataRevision)
        assertEquals(2, repo.getPermissions(appId).size)
        val manifest = kotlinx.serialization.json.Json.parseToJsonElement(file.readText()) as kotlinx.serialization.json.JsonObject
        val permissions = kotlinx.serialization.json.Json.parseToJsonElement("""["storage.read"]""")
        file.writeText(kotlinx.serialization.json.JsonObject(manifest + ("permissions" to permissions)).toString())
        assertEquals(listOf("storage.read"), ZipPackageReader().parseManifestFromDirectory(source).permissions)
        installer.installFromDirectory(source)
        assertEquals(listOf("storage.read"), repo.getPermissions(appId).map { it.permission })
        val state = checkNotNull(db.miniAppDataDao().state(appId))
        assertEquals(old.schemaDigest, state.schemaDigest)
        assertNotEquals(old.lastCommitId, state.lastCommitId)
        installer.uninstall(appId)
        val retained = checkNotNull(db.miniAppDataDao().state(appId))
        assertEquals(state.copy(lastCommitId = retained.lastCommitId), retained)
        assertNotEquals(state.lastCommitId, retained.lastCommitId)
        val request = review()
        assertTrue(request.canRestore)
        assertNull(repo.getExtension(appId))
        val accepted = request.confirmRestore()
        assertTrue(runCatching { request.confirmDiscard() }.isFailure)
        installer.installFromDirectory(source, approval = accepted)
        verifyVersion("1.0.1")
        assertEquals(state.dataRevision, db.miniAppDataDao().state(appId)?.dataRevision)
        assertTrue(repo.getPermissions(appId).none { it.granted })
    }

    @Test fun retainThenRestoreExportBeforeCompatibleUpgrade() = fixture {
        val manifest = ZipPackageReader().parseManifestFromDirectory(target)
        val archive = File(root, "retained.evolia")
        ExtensionPackageExport.write(target, archive, manifest, false, emptySet())
        installer.uninstall(appId)
        val otherVersion = review()
        assertFalse(otherVersion.canRestore)
        assertFalse(otherVersion.canMigrate)
        assertTrue(runCatching { otherVersion.confirmRestore() }.isFailure)
        val zip = installer.reviewZip(archive, null, emptyList())
        val result = runCatching {
            installer.installFromZip(archive, ExtensionSourceType.LOCAL_IMPORT, review = zip)
        }.exceptionOrNull() as DataUpgradeRequired
        assertTrue(result.review.canRestore)
        assertNull(repo.getExtension(appId))
        installer.installFromZip(archive, ExtensionSourceType.LOCAL_IMPORT, review = zip,
            approval = result.review.confirmRestore())
        verifyVersion("1.0.0")
        assertFalse(ZipPackageReader().parseManifestFromDirectory(target).isModificationAllowed)
        installer.installFromDirectory(source)
        verifyVersion("1.0.1")
        assertEquals(1L, db.miniAppDataDao().state(appId)?.dataRevision)
    }

    @Test fun schemaDowngradeCannotOfferDiscardBeforeOrAfterUninstall() = fixture {
        val file = File(source, "manifest.json")
        val next = file.readText()
        val json = kotlinx.serialization.json.Json.parseToJsonElement(next) as kotlinx.serialization.json.JsonObject
        val storage = kotlinx.serialization.json.Json.parseToJsonElement("""{"schema_version":2,"collections":[]}""")
        file.writeText(kotlinx.serialization.json.JsonObject(json + ("storage" to storage)).toString())
        installer.installFromDirectory(source)
        val original = file.readText()
        val state = checkNotNull(db.miniAppDataDao().state(appId))
        assertEquals(2, state.schemaVersion)
        file.writeText(checkNotNull(ExtensionCreator.rewriteManifestVersionJson(next, "1.0.2")))
        val error = runCatching { installer.installFromDirectory(source) }.exceptionOrNull()
        assertTrue(error.toString(), error is ExtensionInstaller.InstallException)
        assertEquals(state, db.miniAppDataDao().state(appId))
        verifyVersion("1.0.1")

        installer.uninstall(appId)
        val retained = db.miniAppDataDao().state(appId)
        val archive = File(root, "downgrade.evolia")
        ExtensionPackageExport.write(source, archive, ZipPackageReader().parseManifestFromDirectory(source), true, emptySet())
        val reviewed = installer.reviewZip(archive, null, emptyList())
        val rejected = runCatching {
            installer.installFromZip(archive, ExtensionSourceType.LOCAL_IMPORT, review = reviewed)
        }.exceptionOrNull()
        assertTrue(rejected.toString(), rejected is ExtensionInstaller.InstallException)
        assertEquals(retained, db.miniAppDataDao().state(appId))
        assertNull(repo.getExtension(appId))
        assertTrue(repo.getPendingInstallOperations().isEmpty())
        file.writeText(original)
        installer.installFromDirectory(source, approval = review().confirmRestore())
        verifyVersion("1.0.1")
        assertEquals(2, db.miniAppDataDao().state(appId)?.schemaVersion)
    }

    @Test fun retainRejectsChangedPackageAndStaleConfirmation() = fixture {
        target.copyRecursively(source, overwrite = true)
        installer.uninstall(appId)
        val request = review()
        assertTrue(request.canRestore)
        val approved = request.confirmRestore()
        File(source, "changed.txt").writeText("another file")
        assertFalse(review().canRestore)
        assertTrue(runCatching { installer.installFromDirectory(source, approval = approved) }.isFailure)
        File(source, "changed.txt").delete()
        assertTrue(runCatching { installer.installFromDirectory(source, approval = approved) }.isFailure)
        val approval = review().confirmRestore()
        repo.insertMiniAppData(MiniAppDataEntity(appId = appId, collection = "items",
            recordId = "later", data = "{}", createdAt = 5L, updatedAt = 5L))
        assertTrue(runCatching { installer.installFromDirectory(source, approval = approval) }.isFailure)
        assertFalse(review().canRestore)
        assertEquals(2L, db.miniAppDataDao().countAll(appId))
        assertNull(repo.getExtension(appId))
    }

    @Test fun retainedDataSurvivesRollbackAndFreshSelectionCleanupIsRetried() = fixture {
        target.copyRecursively(source, overwrite = true)
        installer.uninstall(appId)
        val retained = checkNotNull(db.miniAppDataDao().state(appId))
        val rollback = review().confirmRestore()
        installer.checkpoint = { if (it == "transaction") error("abort restore") }
        assertTrue(runCatching { installer.installFromDirectory(source, approval = rollback) }.isFailure)
        installer.checkpoint = {}
        assertNull(repo.getExtension(appId))
        assertEquals(retained, db.miniAppDataDao().state(appId))
        assertTrue(repo.getPermissions(appId).isEmpty())
        var tried = 0
        val failing = ExtensionInstaller(context, db, repo) { if (++tried == 1) error("selection unavailable") }
        val approval = review().confirmRestore()
        assertTrue(runCatching { failing.installFromDirectory(source, approval = approval) }.isFailure)
        assertTrue(repo.observeSettledExtensions().first().isEmpty())
        assertEquals(1, repo.getPendingInstallOperations().size)
        repeat(2) { failing.recoverPendingOperations() }
        assertEquals(2, tried)
        verifyVersion("1.0.0")
        assertTrue(repo.getPermissions(appId).none { it.granted })
        assertEquals(retained.dataRevision, db.miniAppDataDao().state(appId)?.dataRevision)
    }

    @Test fun clearReviewIsSingleUseAndCannotEraseNewerData() = fixture {
        val entity = checkNotNull(repo.getExtension(appId))
        val review = installer.reviewRemoval(appId, entity.version, entity.installedAt)
        assertEquals(1L, review.count)
        assertNotNull(repo.getExtension(appId))
        repo.insertMiniAppData(MiniAppDataEntity(appId = appId, collection = "items",
            recordId = "later", data = "{}", createdAt = 5L, updatedAt = 5L))
        assertTrue(runCatching { installer.uninstall(appId, review) }.isFailure)
        assertFalse(review.consume())
        assertEquals(2L, db.miniAppDataDao().countAll(appId))
        verifyVersion("1.0.0")
    }

    @Test fun incompatibleCollectionDoesNotOverwriteAnInstalledVersion() = fixture {
        val file = File(source, "manifest.json")
        val manifest = kotlinx.serialization.json.Json.parseToJsonElement(file.readText()) as kotlinx.serialization.json.JsonObject
        val storage = kotlinx.serialization.json.Json.parseToJsonElement("""{"schema_version":2,"collections":[{"name":"costs"}]}""")
        file.writeText(kotlinx.serialization.json.JsonObject(manifest + ("storage" to storage)).toString())
        assertTrue(runCatching { installer.installFromDirectory(source) }.isFailure)
        verifyVersion("1.0.0")
        assertEquals(1L, db.miniAppDataDao().state(appId)?.dataRevision)
    }

    @Test fun migrationRoundTripsLongEscapedAndMultibyteRecordsThroughIsolatedReader() = fixture(retainMarker = false) {
        changeSchema("function migrate(r){return {collection:'costs',data:r.data}}")
        val overhead = """{"title":""}""".length
        val values = listOf("a".repeat(40_000), "文\n\"".repeat(36_000),
            "b".repeat(MiniAppStorageRules.MAX_DATA_BYTES - overhead))
        val rows = values.mapIndexed { index, text ->
            val data = kotlinx.serialization.json.buildJsonObject {
                put("title", kotlinx.serialization.json.JsonPrimitive(text))
            }
            MiniAppStorageRules.validateData(null, data)
            val row = MiniAppDataEntity(appId = appId, collection = "items", recordId = "long-$index",
                data = data.toString(), createdAt = 2L, updatedAt = 2L)
            row.copy(id = repo.insertMiniAppData(row))
        }
        File(source, "web/readback.js").writeText("""
            function verifyMigrated(collection, id, data) {
                return collection === "costs" && (id === "marker" ||
                    data.title.length === [40000,108000,${values.last().length}][Number(id.split("-")[1])]);
            }
        """.trimIndent())
        val approval = installer.previewMigration(review())
        for (row in rows) assertEquals(row.data, repo.getMiniAppData(appId, "items", row.recordId)?.data)
        installer.installFromDirectory(source, approval = approval)
        assertNull(repo.getMiniAppData(appId, "items", "marker"))
        assertEquals("{}", repo.getMiniAppData(appId, "costs", "marker")?.data)
        for (row in rows) {
            val result = checkNotNull(repo.getMiniAppData(appId, "costs", row.recordId))
            assertEquals(row.id, result.id)
            assertEquals(row.data, result.data)
        }
        verifyVersion("1.0.1")
    }

    @Test fun migrationStreamsAcrossTenThousandRowsAndTheOldMemoryCap() = fixture(retainMarker = false) {
        changeSchema("function migrate(r){return {collection:'costs',data:r.data}}")
        val dao = db.miniAppDataDao()
        val payload = """{"text":"${"x".repeat(1700)}"}"""
        db.withTransaction {
            for (n in 1L..10_000L) {
                val row = MiniAppDataEntity(appId = appId, collection = "items", recordId = "bulk-$n",
                    data = payload, createdAt = n, updatedAt = n + 1)
                assertEquals(n + 1, dao.insertRow(row))
            }
            assertEquals(1, dao.advance(appId, 1L))
        }
        val request = review()
        assertTrue(request.canMigrate)
        assertEquals(10_001L, request.identity.count)
        val approval = installer.previewMigration(request)
        assertEquals(10_001L, request.processed.value)
        assertEquals(10_001, dao.count(appId, "items"))
        assertEquals(0, dao.count(appId, "costs"))
        installer.installFromDirectory(source, approval = approval)
        assertEquals(0, dao.count(appId, "items"))
        assertEquals(10_001, dao.count(appId, "costs"))
        assertEquals("{}", dao.get(appId, "costs", "marker")?.data)
        var cursor = 1L
        while (cursor < 10_001L) {
            val rows = dao.page(appId, cursor, 128)
            assertTrue(rows.isNotEmpty())
            for (row in rows) {
                assertEquals(MiniAppDataEntity(cursor + 1, appId, "costs", "bulk-$cursor",
                    payload, cursor, cursor + 1), row)
                cursor++
            }
        }
        assertEquals(10_001L, cursor)
        assertEquals(3L, dao.state(appId)?.dataRevision)
        assertTrue(context.cacheDir.listFiles().isNullOrEmpty())
        verifyVersion("1.0.1")
    }

    @Test fun expiredOrRevokedMigrationCannotBeRetriedOrConfirmed() = fixture {
        changeSchema("function migrate(r){return {collection:'costs',data:r.data}}")
        val info = review().identity
        val expired = DataUpgradeReview(info, null, emptyList(), canRestore = true,
            openedAt = android.os.SystemClock.elapsedRealtime() - 300_000L)
        assertEquals(0L, expired.remainingMs(null))
        assertTrue(runCatching { expired.confirmRestore() }.isFailure)
        assertTrue(runCatching { expired.confirmDiscard() }.isFailure)

        val pending = review()
        var allowed = true
        assertTrue(pending.remainingMs { allowed } in 1L..300_000L)
        val preview = installer.previewMigration(pending) { allowed }
        allowed = false
        assertEquals(0L, pending.remainingMs { allowed })
        preview.cancel()
        allowed = true
        assertFalse(preview.claim(info))
        val retry = review()
        assertTrue(runCatching { installer.previewMigration(retry) { false } }.isFailure)
        assertTrue(runCatching { retry.confirmDiscard { false } }.isFailure)
        assertEquals(0L, retry.processed.value)
        verifyVersion("1.0.0")
    }

    @Test fun stagedRowsCannotBeChangedOrReplayedAfterApproval() = fixture {
        changeSchema("function migrate(r){return {collection:'costs',data:r.data}}")
        val cancelled = installer.previewMigration(review())
        cancelled.cancel()
        assertTrue(runCatching { installer.installFromDirectory(source, approval = cancelled) }.isFailure)
        verifyVersion("1.0.0")
        val decision = installer.previewMigration(review())
        val file = context.cacheDir.listFiles()!!.single { it.extension == "db" }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { staged ->
            staged.execSQL("UPDATE rows_to_apply SET data = '{\"tampered\":true}'")
        }
        assertTrue(runCatching { installer.installFromDirectory(source, approval = decision) }.isFailure)
        assertFalse(file.exists())
        assertEquals(1L, db.miniAppDataDao().countAll(appId))
        assertNull(repo.getMiniAppData(appId, "costs", "marker"))
        verifyVersion("1.0.0")
    }

    @Test fun migrationPreservesIdsAndValuesAndOnlyCommitsReviewedRows() = fixture(retainMarker = false) {
        changeSchema("function migrate(r){return {collection:'costs',data:r.data}}")
        val id = repo.insertMiniAppData(MiniAppDataEntity(appId = appId, collection = "items",
            recordId = "second", data = """{"amount":12.5}""", createdAt = 5L, updatedAt = 5L))
        val request = review()
        assertTrue(request.canMigrate)
        val approval = installer.previewMigration(request)
        assertNotNull(repo.getMiniAppData(appId, "items", "second"))
        assertNull(repo.getMiniAppData(appId, "costs", "second"))
        installer.installFromDirectory(source, approval = approval)
        val after = checkNotNull(repo.getMiniAppData(appId, "costs", "second"))
        assertEquals(id, after.id)
        assertEquals("""{"amount":12.5}""", after.data)
        assertNull(repo.getMiniAppData(appId, "items", "marker"))
        assertEquals("{}", repo.getMiniAppData(appId, "costs", "marker")?.data)
        assertEquals(2, db.miniAppDataDao().state(appId)?.schemaVersion)
        assertEquals(3L, db.miniAppDataDao().state(appId)?.dataRevision)
        assertFalse(approval.claim(request.identity))
        verifyVersion("1.0.1")
    }

    @Test fun agentMigrationRechecksAuthorizationBeforeRowsDuringReadbackAndAtApproval() = fixture {
        changeSchema("function migrate(r){return {collection:'costs',data:r.data}}")
        val files = packageTree(source)
        val index = CandidateIndex("candidate", "draft", 1, appId, ExtensionType.MINI_APP, "1.0.1",
            null, files.digest(), files.digest(), files, 1)
        val guard = InstallGuard(index, authorize = {}, checkBase = {})
        val failure = runCatching { installer.installFromDirectory(source, guard = guard) }.exceptionOrNull()
        val pending = (failure as DataUpgradeRequired).review
        assertTrue(pending.canMigrate)
        assertTrue(runCatching { pending.confirmDiscard() }.isFailure)
        var permitted = false
        var runs = 0
        var delivered = false
        val engine = DraftScriptEngine { _, _, authorize, sdk ->
            authorize()
            runs++
            if (sdk == null) {
                ScriptResult(output = kotlinx.serialization.json.Json.parseToJsonElement("""[{"collection":"costs","data":{}}]"""))
            } else {
                permitted = false
                val params = kotlinx.serialization.json.Json.parseToJsonElement(
                    """{"collection":"costs","id":"marker"}"""
                ) as kotlinx.serialization.json.JsonObject
                delivered = sdk("__evoliaStorageGet", params)["value"] != null
                ScriptResult(output = kotlinx.serialization.json.JsonPrimitive(true))
            }
        }
        val dao = db.miniAppDataDao()
        assertTrue(runCatching { pending.preview(dao, engine) }.isFailure)
        assertTrue(runCatching { pending.preview(dao, engine) { permitted } }.isFailure)
        assertEquals(0, runs)
        permitted = true
        assertTrue(runCatching { pending.preview(dao, engine) { permitted } }.isFailure)
        assertEquals(3, runs)
        assertFalse(delivered)
        permitted = true
        val approved = installer.previewMigration(pending) { permitted }
        permitted = false
        assertTrue(runCatching { installer.installFromDirectory(source, approval = approved, guard = guard) }.isFailure)
        permitted = true
        assertFalse(approved.claim(pending.identity))
        verifyVersion("1.0.0")
        assertNull(repo.getMiniAppData(appId, "costs", "marker"))
    }

    @Test fun targetReaderMustAcceptRowsWithoutWritingOrNetworking() = fixture {
        changeSchema("function migrate(r){return {collection:'costs',data:r.data}}")
        val js = File(source, "web/readback.js")
        for (action in listOf("return data.missing === 5",
            "try{evolia.storage.insert(c,data)}catch(e){} return true",
            "try{evolia.network.get('https://service.invalid/')}catch(e){} return true")) {
            js.writeText("function verifyMigrated(c,id,data){$action}")
            val request = review()
            assertTrue(request.canMigrate)
            assertTrue(runCatching { installer.previewMigration(request) }.isFailure)
            verifyVersion("1.0.0")
        }
        js.delete()
        assertFalse(review().canMigrate)
    }

    @Test fun cannotDropFieldsOrCommitAfterAConcurrentWrite() = fixture {
        changeSchema("function migrate(r){return {collection:'costs',data:{}}}")
        repo.insertMiniAppData(MiniAppDataEntity(appId = appId, collection = "items",
            recordId = "later", data = """{"value":7}""", createdAt = 2L, updatedAt = 2L))
        val first = review()
        assertTrue(runCatching { installer.previewMigration(first) }.isFailure)
        changeSchema("function migrate(r){return {collection:'costs',data:r.data}}")
        val approval = installer.previewMigration(review())
        repo.insertMiniAppData(MiniAppDataEntity(appId = appId, collection = "items",
            recordId = "new", data = "{}", createdAt = 3L, updatedAt = 3L))
        assertTrue(runCatching { installer.installFromDirectory(source, approval = approval) }.isFailure)
        verifyVersion("1.0.0")
        assertEquals(3L, db.miniAppDataDao().countAll(appId))
    }

    @Test fun discardCanBeCancelledAndCommitFailureRestoresAllOldRows() = fixture(retainMarker = false) {
        changeSchema()
        val cancelled = review()
        assertFalse(cancelled.canMigrate)
        verifyVersion("1.0.0")
        assertEquals("{}", repo.getMiniAppData(appId, "items", "marker")?.data)
        val sql = db.openHelper.writableDatabase
        sql.execSQL("""
            CREATE TRIGGER abort_reset BEFORE UPDATE OF operation_state ON extension_install_operations
            WHEN NEW.operation_state = 'DATABASE_COMMITTED'
            BEGIN SELECT RAISE(ABORT, 'abort reset'); END
        """.trimIndent())
        val approval = review().confirmDiscard()
        assertTrue(runCatching { installer.installFromDirectory(source, approval = approval) }.isFailure)
        verifyVersion("1.0.0")
        assertEquals("{}", repo.getMiniAppData(appId, "items", "marker")?.data)
        sql.execSQL("DROP TRIGGER abort_reset")
        assertTrue(runCatching { installer.installFromDirectory(source, approval = approval) }.isFailure)
        val replacement = review().confirmDiscard()
        installer.installFromDirectory(source, grantNewPermissions = true, approval = replacement)
        verifyVersion("1.0.1")
        assertFalse(repo.hasMiniAppData(appId))
        assertTrue(repo.getPermissions(appId).none { it.granted })
        assertEquals(2L, db.miniAppDataDao().state(appId)?.dataRevision)
    }

    @Test fun exportedPackageReinstallsCleanlyWithoutPermissionOrData() = fixture {
        val manifest = ZipPackageReader().parseManifestFromDirectory(target)
        for (allow in listOf(false, true)) {
            val archive = File(root, "export-$allow.evolia")
            ExtensionPackageExport.write(target, archive, manifest, allow, emptySet())
            val other = Fixture()
            try {
                other.installer.installFromZip(archive, ExtensionSourceType.LOCAL_IMPORT,
                    review = other.installer.reviewZip(archive, null, emptyList()))
                assertFalse(other.repo.hasMiniAppData(appId))
                assertTrue(other.repo.getPermissions(appId).none { it.granted })
                assertEquals(allow, ZipPackageReader().parseManifestFromDirectory(other.target).isModificationAllowed)
            } finally {
                other.db.close()
                other.host.deleteDatabase(other.dbName)
                other.root.deleteRecursively()
            }
        }
    }

    @Test fun realUpdateLogsBackupBeforeMoveAndCommitsTogether() = fixture {
        val sql = db.openHelper.writableDatabase
        sql.execSQL("""
            CREATE TRIGGER fixture_backup BEFORE INSERT ON extension_install_operations
            WHEN NEW.operation_type = 'UPDATE' AND NEW.backup_path IS NULL
            BEGIN SELECT RAISE(ABORT, 'missing intent'); END
        """.trimIndent())
        sql.execSQL("""
            CREATE TRIGGER fixture_abort BEFORE UPDATE OF operation_state ON extension_install_operations
            WHEN NEW.operation_state = 'DATABASE_COMMITTED'
            BEGIN SELECT RAISE(ABORT, 'abort commit marker'); END
        """.trimIndent())
        val failure = runCatching { installer.installFromDirectory(source) }.exceptionOrNull()
        assertTrue(failure.toString(), failure is ExtensionInstaller.InstallException)
        // The localized UI error must not expose raw SQLite messages, but the cause is still traceable.
        assertTrue(failure.toString(), generateSequence(failure) { it.cause }.drop(1)
            .any { it.message.orEmpty().contains("abort commit marker") })
        assertFalse(failure?.message.orEmpty().contains("abort commit marker"))
        verifyVersion("1.0.0")
        sql.execSQL("DROP TRIGGER fixture_abort")
        installer.installFromDirectory(source)
        verifyVersion("1.0.1")
    }

    @Test fun oldInlineSchemaSurvivesInterruptedSwitchAndRepeatedRecovery() = fixture {
        val file = File(target, "manifest.json")
        val raw = Json.parseToJsonElement(file.readText()).jsonObject
        val storage = Json.parseToJsonElement("""{"schema_version":1,"collections":[{"name":"items",
            "schema":{"type":"object","required":["city","city"],"properties":{"city":{"type":"string"}}}}]}""")
        val original = JsonObject(raw + ("storage" to storage)).toString()
        file.writeText(original)
        interrupt()
        repeat(2) { installer.recoverPendingOperations() }
        verifyVersion("1.0.0")
        assertEquals(original, file.readText())
        assertTrue(installer.pendingRecoveries().isEmpty())
    }

    private fun Fixture.addLegacyTool() {
        val file = File(target, "manifest.json")
        val raw = Json.parseToJsonElement(file.readText()).jsonObject
        val tools = Json.parseToJsonElement("""[{"tool_id":"legacy","name":"Legacy","entry":"old.js","schema":"old.json"}]""")
        file.writeText(JsonObject(raw + ("tools" to tools)).toString())
        File(target, "old.js").writeText("({})")
        File(target, "old.json").writeText("""{"type":"object","required":["city","city"],"properties":{"city":{"type":"string"}}}""")
    }

    @Test fun oldSchemaBackupCanBeCleanedAfterCommittedUpdate() = fixture {
        addLegacyTool()
        installer.checkpoint = { if (it == "committed") error("simulate restart") }
        assertTrue(runCatching { installer.installFromDirectory(source) }.isFailure)
        assertEquals(listOf(appId), installer.pendingRecoveries())
        installer.checkpoint = {}
        installer.retryRecovery(appId)
        installer.recoverPendingOperations()
        verifyVersion("1.0.1")
        assertTrue(ExtensionInstaller.backupsRoot(context).listFiles().isNullOrEmpty())
    }

    @Test fun onlyTheVerifiedRetainedOriginalCanUseCompatibilityDuringReinstall() = fixture {
        addLegacyTool()
        check(source.deleteRecursively() && target.copyRecursively(source))
        installer.uninstall(appId)
        File(source, "old.js").writeText("({changed:true})")
        assertTrue(runCatching { installer.installFromDirectory(source) }.exceptionOrNull() is ExtensionInstaller.InstallException)
        assertNull(repo.getExtension(appId))
        File(source, "old.js").writeText("({})")
        val pending = review()
        assertTrue(pending.canRestore && pending.restoreOnly)
        assertTrue(runCatching { pending.confirmDiscard() }.isFailure)
        installer.installFromDirectory(source, approval = pending.confirmRestore())
        verifyVersion("1.0.0")
    }

    @Test fun damagedOldSchemaStaysPendingWithoutHidingOtherInstalledApps() = fixture {
        val other = File(root, "other")
        ExtensionTemplates.scaffold("Other", "fixture.other", ExtensionType.MINI_APP,
            ExtensionTemplates.TEMPLATE_EMPTY_MINIAPP).forEach { (path, text) ->
            File(other, path).apply { parentFile!!.mkdirs() }.writeText(text)
        }
        installer.installFromDirectory(other)
        addLegacyTool()
        interrupt()
        val file = File(backup, "old.json")
        val original = file.readText()
        file.writeText("""{"type":"object","required":[1,1]}""")
        assertTrue(runCatching { installer.retryRecovery(appId) }.isFailure)
        assertEquals(listOf(appId), installer.pendingRecoveries())
        assertEquals("fixture.other", repo.observeSettledExtensions().first().single().appId)
        assertTrue(file.isFile)
        file.writeText(original)
        installer.retryRecovery(appId)
        assertTrue(installer.pendingRecoveries().isEmpty())
        assertEquals(setOf(appId, "fixture.other"), repo.observeSettledExtensions().first().map { it.appId }.toSet())
    }

    @Test fun retryAfterRecoveryItselfWasInterrupted() = fixture {
        interrupt()
        check(target.renameTo(staging))
        installer.recoverPendingOperations()
        installer.recoverPendingOperations()
        verifyVersion("1.0.0")
    }

    @Test fun interruptedFirstInstallOnlyRemovesTheUncommittedPackage() = fixture {
        val otherId = "fixture.new"
        val other = File(ExtensionInstaller.installedDir(context), otherId)
        ExtensionTemplates.scaffold("Other", otherId, ExtensionType.MINI_APP,
            ExtensionTemplates.TEMPLATE_EMPTY_MINIAPP).forEach { (path, text) ->
            File(other, path).apply { parentFile!!.mkdirs() }.writeText(text)
        }
        repo.upsertInstallOperation(ExtensionInstallOperationEntity(
            operationId = id, appId = otherId, operationType = "INSTALL", targetVersion = "1.0.0",
            operationState = ExtensionInstallOperationState.FILES_STAGED,
            stagingPath = staging.relativeTo(root).path, createdAt = 1L, updatedAt = 1L,
        ))
        repeat(2) { installer.recoverPendingOperations() }
        assertFalse(other.exists())
        assertNull(repo.getExtension(otherId))
        verifyVersion("1.0.0")
    }

    @Test fun missingBackupKeepsNewTreeAndBlocksOverwrite() = fixture {
        interrupt()
        check(backup.renameTo(File(root, "held-copy")))
        verifyPending()
        val failure = runCatching { installer.installFromDirectory(source) }.exceptionOrNull()
        assertTrue(failure is ExtensionInstaller.InstallException)
        assertTrue(ExtensionInstaller.stagingRoot(context).listFiles().orEmpty().isEmpty())
        val uninstall = runCatching { installer.uninstall(appId) }.exceptionOrNull()
        assertTrue(uninstall is ExtensionInstaller.InstallException)
        verifyPending()
    }

    @Test fun brokenBackupIsNotDeleted() = fixture {
        interrupt()
        val entry = File(backup, "web/index.html")
        check(entry.renameTo(File(root, "held-entry")))
        verifyPending()
        assertTrue(File(backup, "manifest.json").isFile)
    }

    @Test fun mismatchedJournalPathCannotTouchAnotherDirectory() = fixture {
        val other = File(ExtensionInstaller.stagingRoot(context), "other").apply { check(mkdir()) }
        File(other, "marker").writeText("keep")
        interrupt(backupPath = other.relativeTo(root).path)
        verifyPending()
        assertEquals("keep", File(other, "marker").readText())
        assertTrue(backup.exists())
    }
}
