package me.rerere.rikkahub.phase0

import android.content.ContextWrapper
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.core.data.db.entity.ExtensionInstallOperationEntity
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity
import me.rerere.rikkahub.core.data.db.entity.MiniAppVersionEntity
import me.rerere.rikkahub.core.data.repository.ExtensionRepository
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.extensions.ExtensionCreator
import me.rerere.rikkahub.data.extensions.ExtensionInstallOperationState as State
import me.rerere.rikkahub.data.extensions.ExtensionInstaller
import me.rerere.rikkahub.data.extensions.ExtensionTemplates
import me.rerere.rikkahub.data.extensions.ExtensionType
import me.rerere.rikkahub.data.extensions.ZipPackageReader
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.UUID

/** Reproduce the durable states of UPDATE without killing the app or opening its database. */
class InstallRecoveryTest {
    private enum class Stop {
        STAGED, MOVED_OLD, RECORDED_BACKUP, MOVED_NEW, SWITCHED, COMMITTED, MARKED
    }

    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val appId = "phase0.demo"
    private val marker = """{"fixture":"保留"}"""

    @Test fun currentRecovery() = matrix(candidate = false)
    @Test fun intentAndAtomicCommit() = matrix(candidate = true)

    private fun matrix(candidate: Boolean) = runBlocking(Dispatchers.IO) {
        val failed = Stop.entries.filterNot { stop -> simulate(stop, candidate) }
        // Keep the diagnostic gate red when the installed files and DB disagree.
        assertEquals("unsafe interruption points", emptyList<Stop>(), failed)
    }

    private fun AppDatabase.repository() = ExtensionRepository(
        extensionDao(), extensionToolConfigDao(), miniAppDataDao(), miniAppVersionDao()
    )

    private suspend fun simulate(stop: Stop, candidate: Boolean): Boolean {
        val id = UUID.randomUUID().toString()
        val name = "phase0-$id.db"
        check(!target.getDatabasePath(name).exists())
        val root = File(target.cacheDir, "phase0-$id").apply { check(mkdir()) }
        val isolated = object : ContextWrapper(target) {
            override fun getFilesDir() = root
        }
        fun open() = Room.databaseBuilder(target, AppDatabase::class.java, name).build()
        val installed = File(ExtensionInstaller.installedDir(isolated), appId)
        val staging = File(ExtensionInstaller.stagingRoot(isolated), id)
        val backup = File(ExtensionInstaller.backupsRoot(isolated), id)
        val backupPath = backup.relativeTo(root).path
        val oldVersion = "1.0.0"
        val newVersion = "1.0.1"
        var db = open()
        try {
            val source = File(root, "source")
            ExtensionTemplates.scaffold("Phase0", appId, ExtensionType.MINI_APP,
                ExtensionTemplates.TEMPLATE_EMPTY_MINIAPP).forEach { (path, data) ->
                File(source, path).apply { parentFile!!.mkdirs() }.writeText(data)
            }
            val repo = db.repository()
            val old = ExtensionInstaller(isolated, db, repo).installFromDirectory(source)
            check(old.version == oldVersion)
            val now = old.installedAt + 1
            repo.insertMiniAppData(MiniAppDataEntity(
                appId = appId, collection = "fixture", recordId = "1", data = marker,
                createdAt = now, updatedAt = now,
            ))
            check(installed.copyRecursively(staging))
            val manifest = File(staging, "manifest.json")
            manifest.writeText(checkNotNull(ExtensionCreator.rewriteManifestVersionJson(
                manifest.readText(), newVersion
            )))
            check(ZipPackageReader().parseManifestFromDirectory(staging).version == newVersion)

            // Preserve the order in ExtensionInstaller.installInternal. Only committed steps survive.
            val intent = ExtensionInstallOperationEntity(
                operationId = id, appId = appId, operationType = "UPDATE",
                oldVersion = oldVersion, targetVersion = newVersion,
                stagingPath = staging.relativeTo(root).path,
                backupPath = if (candidate) backupPath else null,
                operationState = State.FILES_STAGED, createdAt = now, updatedAt = now,
            )
            repo.upsertInstallOperation(intent)
            if (stop >= Stop.MOVED_OLD) {
                backup.parentFile!!.mkdirs()
                check(installed.renameTo(backup))
            }
            if (stop >= Stop.RECORDED_BACKUP && !candidate) {
                repo.upsertInstallOperation(intent.copy(backupPath = backupPath))
            }
            if (stop >= Stop.MOVED_NEW) check(staging.renameTo(installed))
            if (stop >= Stop.SWITCHED) repo.updateInstallOperationState(id, State.FILES_SWITCHED, now)
            if (stop >= Stop.COMMITTED) {
                db.withTransaction {
                    repo.upsertExtension(old.copy(version = newVersion, installedAt = now, updatedAt = now))
                    repo.insertMiniAppVersion(MiniAppVersionEntity(
                        appId = appId, version = newVersion, schemaVersion = 1, installedAt = now,
                    ))
                    if (candidate) repo.updateInstallOperationState(id, State.DATABASE_COMMITTED, now)
                }
            }
            if (stop >= Stop.MARKED && !candidate) {
                repo.updateInstallOperationState(id, State.DATABASE_COMMITTED, now)
            }
            db.close()
            db = open()
            val reopened = db.repository()
            val journal = checkNotNull(reopened.getInstallOperation(id))
            // Counterfactual fixture only. Reconcile the saved backup before calling the real recovery.
            if (candidate && journal.operationState == State.FILES_STAGED && journal.backupPath != null) {
                val saved = File(root, checkNotNull(journal.backupPath))
                if (saved.exists()) {
                    val savedManifest = ZipPackageReader().parseManifestFromDirectory(saved)
                    check(savedManifest.appId == appId && savedManifest.version == journal.oldVersion)
                    reopened.updateInstallOperationState(id, State.FILES_SWITCHED, now)
                }
            }
            val recovery = ExtensionInstaller(isolated, db, reopened)
            val expected = if (stop >= Stop.COMMITTED) newVersion else oldVersion
            var safe = true
            repeat(2) { pass ->
                recovery.recoverPendingOperations()
                val files = if (installed.exists()) {
                    ZipPackageReader().parseManifestFromDirectory(installed).version
                } else null
                val registry = reopened.getExtension(appId)?.version
                val latest = reopened.getLatestMiniAppVersion(appId)?.version
                val retained = reopened.getMiniAppData(appId, "fixture", "1")?.data == marker
                val clean = !backup.exists() && !staging.exists() && reopened.getInstallOperation(id) == null
                val ok = listOf(files, registry, latest).all { it == expected } && retained && clean
                if (pass == 0 || ok != safe) {
                    evidence("candidate=$candidate stop=$stop pass=$pass expected=$expected files=$files " +
                        "registry=$registry latest=$latest marker=$retained clean=$clean ok=$ok")
                }
                safe = safe && ok
            }
            return safe
        } finally {
            db.close()
            target.deleteDatabase(name)
            root.deleteRecursively()
        }
    }
}
