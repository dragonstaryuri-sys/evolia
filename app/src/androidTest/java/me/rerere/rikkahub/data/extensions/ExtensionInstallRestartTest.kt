package me.rerere.rikkahub.data.extensions

import android.content.ContextWrapper
import android.os.Process
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity
import me.rerere.rikkahub.core.data.repository.ExtensionRepository
import me.rerere.rikkahub.data.db.AppDatabase
import org.junit.Assert.*
import org.junit.Test

/** Process death is opt-in. Each pair of invocations uses an independent test DB and private root. */
class ExtensionInstallRestartTest {
    @Test fun recoverCommittedOrRolledBackUpgrade() = runBlocking(Dispatchers.IO) {
        val options = InstrumentationRegistry.getArguments()
        val step = options.getString("installStep") ?: "normal"
        val token = options.getString("installFixture") ?: UUID.randomUUID().toString()
        val verify = options.getString("installVerify") == "true"
        require(UUID.fromString(token).toString() == token)
        require(step in setOf("prepared", "journal", "backup", "switch", "transaction", "committed", "cleanup", "normal"))
        val host = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(host.noBackupFilesDir, "install-fixture-$token")
        val marker = File(root, "checkpoint")
        if (!verify) check(root.mkdir()) else assertEquals(step, marker.readText())
        val context = object : ContextWrapper(host) { override fun getFilesDir() = root }
        val dbName = "install-restart-$token.db"
        val db = Room.databaseBuilder(host, AppDatabase::class.java, dbName).build()
        val repo = ExtensionRepository(db.extensionDao(), db.extensionToolConfigDao(), db.miniAppDataDao(), db.miniAppVersionDao())
        val installer = ExtensionInstaller(context, db, repo)
        val appId = "fixture.restart"
        val source = File(root, "source")
        val target = File(ExtensionInstaller.installedDir(context), appId)
        val data = db.miniAppDataDao()
        try {
            if (!verify) {
                ExtensionTemplates.scaffold("Example", appId, ExtensionType.MINI_APP,
                    ExtensionTemplates.TEMPLATE_EMPTY_MINIAPP).forEach { (path, text) ->
                    File(source, path).apply { parentFile!!.mkdirs() }.writeText(text)
                }
                installer.installFromDirectory(source, grantNewPermissions = true)
                repo.insertMiniAppData(MiniAppDataEntity(appId = appId, collection = "items",
                    recordId = "marker", data = """{"amount":42}""", createdAt = 1, updatedAt = 1))
                val file = File(source, "manifest.json")
                val next = checkNotNull(ExtensionCreator.rewriteManifestVersionJson(file.readText(), "1.0.1"))
                val storage = Json.parseToJsonElement("""{"schema_version":2,"collections":[{"name":"costs"}]}""")
                file.writeText(JsonObject(Json.parseToJsonElement(next).jsonObject + ("storage" to storage)).toString())
                val required = runCatching { installer.installFromDirectory(source) }.exceptionOrNull() as DataUpgradeRequired
                val approval = required.review.confirmDiscard()
                installer.checkpoint = { point ->
                    if (point == step) {
                        FileOutputStream(marker).use { it.write(step.toByteArray()); it.fd.sync() }
                        Process.killProcess(Process.myPid())
                        error("Expected process death")
                    }
                }
                installer.installFromDirectory(source, approval = approval)
                check(step == "normal")
            }
            repeat(2) { installer.recoverPendingOperations() }
            val committed = step in setOf("normal", "committed", "cleanup")
            val version = if (committed) "1.0.1" else "1.0.0"
            assertEquals(version, repo.getExtension(appId)?.version)
            assertEquals(version, ZipPackageReader().parseManifestFromDirectory(target).version)
            assertEquals(if (committed) 2 else 1, data.state(appId)?.schemaVersion)
            assertEquals(if (committed) 0L else 1L, data.countAll(appId))
            if (!committed) assertEquals("""{"amount":42}""", data.get(appId, "items", "marker")?.data)
            if (committed) assertTrue(repo.getPermissions(appId).none { it.granted })
            assertTrue(repo.getPendingInstallOperations().isEmpty())
            assertTrue(ExtensionInstaller.backupsRoot(context).listFiles().orEmpty().isEmpty())
            val orphans = ExtensionInstaller.stagingRoot(context).listFiles().orEmpty()
            assertTrue(orphans.joinToString { "${it.absolutePath} -> ${it.canonicalPath}" }, orphans.isEmpty())
        } finally {
            db.close()
            if (verify || step == "normal") {
                host.deleteDatabase(dbName)
                root.deleteRecursively()
            }
        }
    }
}
