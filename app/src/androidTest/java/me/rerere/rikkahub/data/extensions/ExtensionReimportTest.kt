package me.rerere.rikkahub.data.extensions

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.db.entity.ExtensionEntity
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity
import me.rerere.rikkahub.core.data.model.Assistant
import me.rerere.rikkahub.data.datastore.Settings
import org.junit.Assert.*
import org.junit.Test

/** Synthetic registry, data and packages only. The fixture owns both the Room DB and filesDir. */
class ExtensionReimportTest {
    private val app = "sample.costs"
    private val read = ExtensionPermissions.STORAGE_READ

    private fun fixture(body: suspend ExtensionTestFixture.() -> Unit) = runBlocking(Dispatchers.IO) {
        withExtensionFixture(body)
    }

    private fun ExtensionTestFixture.source(version: String, appId: String = app): File {
        val dir = File(root, "source-$appId-$version")
        ExtensionTemplates.scaffold("Costs", appId, ExtensionType.MINI_APP, ExtensionTemplates.TEMPLATE_MIXED)
            .forEach { (path, text) -> File(dir, path).apply { parentFile!!.mkdirs() }.writeText(text) }
        val file = File(dir, "manifest.json")
        val raw = Json.parseToJsonElement(file.readText()).jsonObject
        val tool = raw.getValue("tools").jsonArray.single().jsonObject
        val scoped = JsonObject(tool + ("permissions" to buildJsonArray { add(read) }))
        file.writeText(JsonObject(raw + mapOf(
            "version" to JsonPrimitive(version),
            "tools" to JsonArray(listOf(scoped)),
            "storage" to Json.parseToJsonElement("""{"schema_version":1,"collections":[{"name":"costs",
                "schema":{"type":"object","required":["amount"],"properties":{"amount":{"type":"number"}}}}]}"""),
        )).toString())
        return dir
    }

    private fun ExtensionTestFixture.archive(
        version: String = "1.0.0", appId: String = app, change: (File) -> Unit = {},
    ): File {
        val dir = source(version, appId)
        change(dir)
        val file = File(root, "$appId-$version.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            dir.walkTopDown().filter { it.isFile }.forEach {
                zip.putNextEntry(ZipEntry(it.relativeTo(dir).invariantSeparatorsPath))
                zip.write(it.readBytes())
                zip.closeEntry()
            }
        }
        return file
    }

    private suspend fun ExtensionTestFixture.removeCode(): ExtensionEntity {
        val old = installer.installFromDirectory(source("1.0.0"), grantNewPermissions = true)
        assertTrue(installer.missingPackages().first().isEmpty())
        val config = checkNotNull(repo.getToolConfig(app, "my_tool"))
        repo.upsertToolConfig(config.copy(customDescription = "previous"))
        assertTrue(repo.getPermissions(app).any { it.granted })
        assertTrue(File(context.filesDir, old.installPath).renameTo(File(root, "removed")))
        val missing = installer.missingPackages().first().single()
        assertEquals(old, missing)
        return missing
    }

    private suspend fun ExtensionInstaller.install(review: ExtensionZipReview, approval: DataUpgradeApproval? = null) =
        installFromZip(review.file, ExtensionSourceType.LOCAL_IMPORT, approval = approval, review = review)

    private suspend fun ExtensionInstaller.requireConsent(review: ExtensionZipReview): DataUpgradeReview {
        val failure = runCatching { install(review) }.exceptionOrNull()
        assertTrue(failure.toString(), failure is DataUpgradeRequired)
        val decision = (failure as DataUpgradeRequired).review
        assertTrue(decision.reimport && decision.canRestore && decision.restoreOnly)
        return decision
    }

    private suspend fun ExtensionTestFixture.insertRecord(): MiniAppDataEntity {
        repo.insertMiniAppData(MiniAppDataEntity(appId = app, collection = "costs", recordId = "row",
            data = """{"amount":7}""", createdAt = 1L, updatedAt = 1L))
        return checkNotNull(repo.getMiniAppData(app, "costs", "row"))
    }

    private suspend fun rejected(action: suspend () -> Unit) {
        val failure = runCatching { action() }.exceptionOrNull()
        assertTrue(failure.toString(), failure is ExtensionInstaller.InstallException)
    }

    @Test fun missingPackageCanBeRemovedWithoutZipAndRevokesConfiguration() = fixture {
        val missing = removeCode()
        val cleared = mutableListOf<String>()
        val service = ExtensionInstaller(context, db, repo) { cleared.add(it) }
        rejected { service.uninstall(app, missing = missing.copy(packageHash = "other")) }
        checkNotNull(ExtensionUse.read(app)).use {
            rejected { service.uninstall(app, missing = missing) }
        }
        assertEquals(missing, repo.getExtension(app))
        service.uninstall(app, missing = missing)
        assertEquals(listOf(app), cleared)
        assertNull(repo.getExtension(app))
        assertTrue(repo.getPermissions(app).isEmpty())
        assertNull(repo.getToolConfig(app, "my_tool"))
        assertTrue(service.retainedData().first().isEmpty())
    }

    @Test fun restoredDirectoryAndReplacedRowInvalidateMissingPackageRemoval() = fixture {
        val missing = removeCode()
        val row = insertRecord()
        val review = installer.reviewRemoval(app, missing.version, missing.installedAt, missing)
        val target = File(context.filesDir, missing.installPath)
        assertTrue(File(root, "removed").renameTo(target))
        rejected { installer.uninstall(app, missing = missing) }
        rejected { installer.uninstall(app, review) }
        assertTrue(File(target, "manifest.json").isFile)
        assertTrue(target.renameTo(File(root, "removed")))
        repo.upsertExtension(missing.copy(updatedAt = missing.updatedAt + 1))
        rejected { installer.uninstall(app, review) }
        rejected { installer.reviewRemoval(app, missing.version, missing.installedAt, missing) }
        assertEquals(row, repo.getMiniAppData(app, "costs", "row"))
    }

    @Test fun deletingMissingDataRequiresCurrentReviewEvenWhenCountIsUnchanged() = fixture {
        val missing = removeCode()
        val row = insertRecord()
        val review = installer.reviewRemoval(app, missing.version, missing.installedAt, missing)
        assertEquals(1L, review.count)
        repo.updateMiniAppData(row.copy(data = """{"amount":9}"""))
        rejected { installer.uninstall(app, review) }
        assertEquals(missing, repo.getExtension(app))
        assertTrue(repo.hasMiniAppData(app))
        val current = installer.reviewRemoval(app, missing.version, missing.installedAt, missing)
        installer.uninstall(app, current)
        assertNull(repo.getExtension(app))
        assertFalse(repo.hasMiniAppData(app))
        assertNull(db.miniAppDataDao().state(app))
        rejected { installer.uninstall(app, current) }
    }

    @Test fun unverifiableMissingInstallKeepsRowsDetachedUntilSeparateReviewedDeletion() = fixture {
        val missing = removeCode()
        val row = insertRecord()
        val previous = checkNotNull(db.miniAppDataDao().state(app))
        installer.uninstall(app, missing = missing)
        assertNull(repo.getExtension(app))
        assertEquals(previous.copy(lastCommitId = null), db.miniAppDataDao().state(app))
        assertEquals(row, repo.getMiniAppData(app, "costs", "row"))
        val untrusted = installer.reviewZip(archive(), null, emptyList())
        val error = runCatching { installer.install(untrusted) }.exceptionOrNull()
        assertTrue(error is DataUpgradeRequired && !error.review.canRestore)
        val snapshot = installer.retainedData().first().single()
        assertEquals(app, snapshot.appId)
        assertEquals(1L, snapshot.rowCount)
        val first = installer.reviewRetained(snapshot)
        repo.updateMiniAppData(row.copy(data = """{"amount":12}"""))
        rejected { installer.reviewRetained(snapshot) }
        rejected { installer.clearRetained(first) }
        val next = installer.reviewRetained(installer.retainedData().first().single())
        assertTrue(repo.hasMiniAppData(app))
        installer.clearRetained(next)
        rejected { installer.clearRetained(next) }
        assertTrue(installer.retainedData().first().isEmpty())
        assertNull(db.miniAppDataDao().state(app))
        assertFalse(repo.hasMiniAppData(app))
    }

    @Test fun missingZipCanReattachOnlyExactArchiveWithConsentAndInvalidatesDeletion() = fixture {
        val zip = archive()
        val installed = installer.install(installer.reviewZip(zip, null, emptyList()))
        val row = insertRecord()
        assertTrue(File(context.filesDir, installed.installPath).renameTo(File(root, "removed")))
        installer.uninstall(app, missing = installed)
        val clear = installer.reviewRetained(installer.retainedData().first().single())
        val original = zip.copyTo(File(root, "original.evolia"))
        val different = archive { File(it, "README.md").appendText("other") }
        val altered = installer.reviewZip(different, null, emptyList())
        val error = runCatching { installer.install(altered) }.exceptionOrNull()
        assertTrue(error is DataUpgradeRequired && !error.review.canRestore)
        val review = installer.reviewZip(original, null, emptyList())
        val consent = installer.requireConsent(review)
        assertNull(repo.getExtension(app))
        installer.install(review, consent.confirmRestore())
        rejected { installer.clearRetained(clear) }
        assertTrue(installer.retainedData().first().isEmpty())
        assertEquals(row, repo.getMiniAppData(app, "costs", "row"))
        assertEquals(installed.packageHash, repo.getExtension(app)?.packageHash)
    }

    @Test fun ordinaryZipRestoresSameVersionWithFreshPermissionsAndSelections() = fixture {
        val missing = removeCode()
        val main = Assistant(isMain = true, enabledToolExtensionIds = setOf(app, "other"))
        val second = Assistant(enabledMiniAppIds = setOf(app))
        var settings = Settings(assistants = listOf(main, second))
        val repair = ExtensionInstaller(context, db, repo) { id ->
            assertEquals(app, id)
            assertEquals(ExtensionInstallOperationState.DATABASE_COMMITTED,
                repo.getPendingInstallOperations().single().operationState)
            assertTrue(repo.observeSettledExtensions().first().isEmpty())
            settings = settings.withoutExtensionSelection(id)
        }
        val review = repair.reviewZip(archive(), null, emptyList())
        assertEquals(missing, review.missing)
        assertNull(review.target)
        assertTrue(read in review.permissions)
        val restored = repair.install(review)
        assertEquals(missing.version, restored.version)
        assertEquals(restored, repo.observeSettledExtensions().first().single())
        assertTrue(repair.missingPackages().first().isEmpty())
        assertEquals(main.copy(enabledToolExtensionIds = setOf("other")), settings.assistants[0])
        assertEquals(second.copy(enabledMiniAppIds = emptySet()), settings.assistants[1])
        assertNull(checkNotNull(repo.getToolConfig(app, "my_tool")).customDescription)
        assertTrue(repo.getPermissions(app).none { it.granted })
        val visible = withTimeout(5_000) {
            registry.installedExtensions.first { list -> list.any { it.appId == app } }.single()
        }
        assertFalse(read in visible.grantsFor())
        assertFalse(read in visible.grantsFor("my_tool"))
        assertTrue(registry.getAvailableCatalog(setOf(app)).isEmpty())
        rejected { repair.install(review) }
        assertEquals(restored, repo.getExtension(app))
    }

    @Test fun rejectsWrongPackageDowngradeAndChangesAfterReview() = fixture {
        val missing = removeCode()
        val before = repo.getPermissions(app)
        rejected { installer.reviewZip(archive(appId = "other.costs"), null, emptyList(), missing) }
        rejected { installer.reviewZip(archive("0.9.0"), null, emptyList(), missing) }
        val review = installer.reviewZip(archive(), null, emptyList(), missing)
        val target = File(context.filesDir, missing.installPath)
        assertTrue(target.mkdir())
        assertTrue(installer.missingPackages().first().isEmpty())
        rejected { installer.install(review) }
        assertTrue(target.delete())
        review.file.writeBytes(archive("1.0.1").readBytes())
        rejected { installer.install(review) }
        assertEquals(missing, installer.missingPackages().first().single())
        assertEquals(before, repo.getPermissions(app))
        assertTrue(repo.getPendingInstallOperations().isEmpty())
    }

    @Test fun matchingSchemaStillNeedsExplicitConsentToGiveANewerPackageExistingData() = fixture {
        val missing = removeCode()
        val record = insertRecord()
        val before = checkNotNull(db.miniAppDataDao().state(app))
        assertNotNull(before.schemaDigest)
        val permissions = repo.getPermissions(app)
        val cleared = mutableListOf<String>()
        val repair = ExtensionInstaller(context, db, repo) { cleared.add(it) }
        val review = repair.reviewZip(archive("1.0.1"), null, emptyList(), missing)
        assertEquals(missing, review.missing)
        val decision = repair.requireConsent(review)
        assertTrue(runCatching { decision.confirmDiscard() }.isFailure)
        assertEquals(missing, repair.missingPackages().first().single())
        assertTrue(repo.getPendingInstallOperations().isEmpty())
        assertEquals(before, db.miniAppDataDao().state(app))
        assertEquals(record, repo.getMiniAppData(app, "costs", "row"))
        assertEquals(permissions, repo.getPermissions(app))
        assertTrue(cleared.isEmpty())

        val approval = decision.confirmRestore()
        assertTrue(runCatching { decision.confirmRestore() }.isFailure)
        val restored = repair.install(review, approval)
        assertEquals("1.0.1", restored.version)
        assertEquals(record, repo.getMiniAppData(app, "costs", "row"))
        val after = checkNotNull(db.miniAppDataDao().state(app))
        assertNotEquals(before.lastCommitId, after.lastCommitId)
        assertEquals(before.copy(lastCommitId = after.lastCommitId), after)
        assertEquals(listOf(app), cleared)
        assertTrue(repo.getPermissions(app).none { it.granted })
        rejected { repair.install(review, approval) }
    }

    @Test fun staleConsentAndInvalidRecordsBothKeepThePackageMissing() = fixture {
        val missing = removeCode()
        val record = insertRecord()
        val review = installer.reviewZip(archive(), null, emptyList(), missing)
        val approval = installer.requireConsent(review).confirmRestore()
        val updated = record.copy(data = """{"amount":8}""", updatedAt = 2L)
        repo.updateMiniAppData(updated)
        rejected { installer.install(review, approval) }
        assertEquals(updated, repo.getMiniAppData(app, "costs", "row"))
        assertEquals(missing, installer.missingPackages().first().single())

        val invalid = updated.copy(data = "{}", updatedAt = 3L)
        repo.updateMiniAppData(invalid)
        val fresh = installer.requireConsent(review).confirmRestore()
        val decision = runCatching { installer.install(review, fresh) }.exceptionOrNull()
        val discard = (decision as DataUpgradeRequired).review
        assertEquals(1L, discard.invalidRecord)
        assertFalse(discard.canRestore || discard.canMigrate || discard.restoreOnly)
        assertEquals(invalid, repo.getMiniAppData(app, "costs", "row"))
        assertEquals(missing, installer.missingPackages().first().single())
        assertTrue(repo.getPendingInstallOperations().isEmpty())
        assertTrue(repo.getPermissions(app).any { it.granted })
    }

    @Test fun corruptRowsAreKeptOnCancelAndDiscardBindsToTheReviewedRevision() = fixture {
        val missing = removeCode()
        val bad = insertRecord().copy(data = "{}")
        repo.updateMiniAppData(bad)
        val review = installer.reviewZip(archive(), null, emptyList(), missing)
        suspend fun invalid(): DataUpgradeReview {
            val approval = installer.requireConsent(review).confirmRestore()
            val failed = runCatching { installer.install(review, approval) }.exceptionOrNull()
            return (failed as DataUpgradeRequired).review
        }
        invalid() // Back out of the irreversible confirmation.
        assertEquals(bad, repo.getMiniAppData(app, "costs", "row"))
        val stale = invalid().confirmDiscard()
        val later = bad.copy(updatedAt = 99)
        repo.updateMiniAppData(later)
        rejected { installer.install(review, stale) }
        assertEquals(later, repo.getMiniAppData(app, "costs", "row"))
        assertEquals(missing, installer.missingPackages().first().single())
        val decision = invalid()
        val approval = decision.confirmDiscard()
        assertTrue(runCatching { decision.confirmDiscard() }.isFailure)
        installer.install(review, approval)
        assertEquals(0L, db.miniAppDataDao().countAll(app))
        assertTrue(installer.missingPackages().first().isEmpty())
        assertTrue(repo.getPendingInstallOperations().isEmpty())
        assertTrue(repo.getPermissions(app).none { it.granted })
    }

    @Test fun missingCodeCanMigrateToNewSchemaWithoutDroppingExistingData() = fixture {
        val missing = removeCode()
        val original = insertRecord()
        val zip = archive("1.1.0") { dir ->
            val file = File(dir, "manifest.json")
            val parsed = Json.parseToJsonElement(file.readText()).jsonObject
            val storage = Json.parseToJsonElement("""{"schema_version":2,"collections":[{"name":"expenses"}]}""")
            file.writeText(JsonObject(parsed + ("storage" to storage)).toString())
            val html = File(dir, parsed.getValue("frontend").jsonObject.getValue("entry").jsonPrimitive.content)
            html.appendText("""<script src="readback.js"></script>""")
            File(html.parentFile, "readback.js").writeText(
                "function verifyMigrated(c,id,data){return c==='expenses' && data.amount===7}"
            )
            File(dir, "migrations/1_to_2.js").apply { parentFile!!.mkdirs() }.writeText(
                "function migrate(r){return {collection:'expenses',data:r.data}}"
            )
        }
        val review = installer.reviewZip(zip, null, emptyList(), missing)
        val decision = (runCatching { installer.install(review) }.exceptionOrNull() as DataUpgradeRequired).review
        assertTrue(decision.canMigrate && decision.reimport)
        val approval = installer.previewMigration(decision)
        assertEquals(original, repo.getMiniAppData(app, "costs", "row"))
        installer.install(review, approval)
        assertEquals(original.copy(collection = "expenses"), repo.getMiniAppData(app, "expenses", "row"))
        assertEquals(2, db.miniAppDataDao().state(app)?.schemaVersion)
        assertTrue(installer.missingPackages().first().isEmpty())
    }

    // An Error escapes the installer's normal Exception rollback, simulating process loss.
    private class InterruptedInstall : Error()

    private suspend fun ExtensionTestFixture.interruptAt(phase: String): ExtensionEntity {
        val missing = removeCode()
        val review = installer.reviewZip(archive(), null, emptyList(), missing)
        installer.checkpoint = { if (it == phase) throw InterruptedInstall() }
        val failure = runCatching { installer.install(review) }.exceptionOrNull()
        assertTrue(failure.toString(), failure is InterruptedInstall)
        val operation = repo.getPendingInstallOperations().single()
        assertEquals("REIMPORT", operation.operationType)
        assertEquals(operation.oldVersion, operation.targetVersion)
        assertNull(operation.backupPath)
        assertEquals(phase == "committed", db.miniAppDataDao().state(app)?.lastCommitId == operation.operationId)
        assertTrue(repo.observeSettledExtensions().first().isEmpty())
        assertTrue(File(context.filesDir, missing.installPath).isDirectory)
        return missing
    }

    @Test fun switchedWithoutCommitRollsBackToMissingAndCanRetry() = fixture {
        val missing = interruptAt("switch")
        val cleared = mutableListOf<String>()
        val restarted = ExtensionInstaller(context, db, repo) { cleared.add(it) }
        repeat(2) { restarted.recoverPendingOperations() }
        assertEquals(missing, restarted.missingPackages().first().single())
        assertTrue(cleared.isEmpty())
        assertTrue(repo.getPermissions(app).any { it.granted })
        assertEquals("previous", repo.getToolConfig(app, "my_tool")?.customDescription)
        assertTrue(repo.getPendingInstallOperations().isEmpty())
        restarted.install(restarted.reviewZip(archive(), null, emptyList(), missing))
        assertEquals(listOf(app), cleared)
        assertTrue(restarted.missingPackages().first().isEmpty())
    }

    @Test fun committedBeforeAssistantCleanupFinishesOnlyOnce() = fixture {
        val missing = interruptAt("committed")
        val cleared = mutableListOf<String>()
        val restarted = ExtensionInstaller(context, db, repo) { cleared.add(it) }
        repeat(2) { restarted.recoverPendingOperations() }
        assertEquals(listOf(app), cleared)
        assertTrue(repo.getPendingInstallOperations().isEmpty())
        assertTrue(restarted.missingPackages().first().isEmpty())
        val restored = repo.observeSettledExtensions().first().single()
        assertEquals(missing.version, restored.version)
        assertEquals(ExtensionSourceType.LOCAL_IMPORT, restored.sourceType)
        assertTrue(File(context.filesDir, restored.installPath).isDirectory)
        assertTrue(repo.getPermissions(app).none { it.granted })
    }

    @Test fun changedTreeAtSameVersionRemainsQuarantinedDuringRecovery() = fixture {
        val missing = interruptAt("switch")
        val script = File(File(context.filesDir, missing.installPath), "tools/my_tool.js")
        script.appendText("\n// changed")
        val restarted = ExtensionInstaller(context, db, repo)
        repeat(2) { restarted.recoverPendingOperations() }
        assertTrue(script.readText().endsWith("// changed"))
        assertEquals(1, repo.getPendingInstallOperations().size)
        assertTrue(repo.observeSettledExtensions().first().isEmpty())
        assertTrue(restarted.missingPackages().first().isEmpty())
    }
}
