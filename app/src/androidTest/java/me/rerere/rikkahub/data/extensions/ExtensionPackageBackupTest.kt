package me.rerere.rikkahub.data.extensions

import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.core.data.db.entity.ExtensionEntity
import me.rerere.rikkahub.data.sync.WebdavSync.PackageStats
import me.rerere.rikkahub.data.sync.isRestorableFile
import me.rerere.rikkahub.data.sync.replaceRestoreFiles
import org.junit.Assert.*
import org.junit.Test

class ExtensionPackageBackupTest {
    private val app = "backup.counter"

    private fun fixture(body: suspend ExtensionTestFixture.() -> Unit) = runBlocking(Dispatchers.IO) {
        withExtensionFixture(body)
    }

    private suspend fun ExtensionTestFixture.install(): ExtensionEntity {
        val dir = File(root, "source")
        ExtensionTemplates.scaffold("Counter", app, ExtensionType.TOOL, ExtensionTemplates.TEMPLATE_EMPTY_TOOL)
            .forEach { (path, text) -> File(dir, path).apply { parentFile!!.mkdirs() }.writeText(text) }
        val file = File(dir, "manifest.json")
        val raw = Json.parseToJsonElement(file.readText()).jsonObject
        file.writeText(JsonObject(raw + mapOf(
            "development" to Json.parseToJsonElement("""{"allow_modification":false}"""),
            "permissions" to Json.parseToJsonElement("""["storage.read"]"""),
        )).toString())
        return installer.installFromDirectory(dir, grantNewPermissions = true)
    }

    private suspend fun ExtensionTestFixture.pack(
        markers: Set<String> = emptySet(), pending: Set<String> = emptySet(), expected: PackageStats = PackageStats(1),
    ): File {
        val output = File.createTempFile("archive", ".zip", root)
        ZipOutputStream(output.outputStream()).use { zip ->
            // Real backups contain settings even when all extensions are skipped. API 28 refuses empty ZIPs.
            zip.putNextEntry(ZipEntry("settings.json"))
            zip.write("{}".encodeToByteArray())
            zip.closeEntry()
            installer.withBackupSnapshot { rows, busy ->
                assertEquals(expected, ExtensionPackageBackup.write(context, zip, rows, busy + pending, markers))
            }
        }
        return output
    }

    private suspend fun ExtensionTestFixture.stage(
        file: File, row: ExtensionEntity, duplicate: Boolean = false, corrupt: Boolean = false,
    ): PackageStats {
        val temp = java.nio.file.Files.createTempDirectory(root.toPath(), "restore").toFile()
        val incoming = ExtensionPackageBackup.Incoming(temp)
        ZipFile(file).use { zip ->
            val entry = zip.entries().asSequence().single { it.name.startsWith(ExtensionPackageBackup.PREFIX) }
            assertTrue(entry.name.startsWith(ExtensionPackageBackup.PREFIX))
            val bytes = zip.getInputStream(entry).use { it.readBytes() }
            if (corrupt) bytes[0] = 0
            incoming.read(entry.name, bytes.inputStream())
            if (duplicate) incoming.read(entry.name, bytes.inputStream())
        }
        return incoming.stage(context, listOf(ExtensionPackageBackup.Identity(row)))
    }

    @Test fun restoredCodeStaysOfflineUntilReviewedAndKeepsTheOriginalDevelopmentFlag() = fixture {
        val row = install()
        val dir = File(context.filesDir, row.installPath)
        val manifest = File(dir, "manifest.json").readText()
        assertTrue(repo.getPermissions(app).any { it.granted })
        val archive = pack()
        assertTrue(dir.renameTo(File(root, "prior")))
        assertEquals(PackageStats(1), stage(archive, row))
        assertFalse(dir.exists())
        assertEquals(setOf(app), ExtensionPackageBackup.available(context, listOf(row)))
        assertTrue(ExtensionPackageBackup.available(context, listOf(row.copy(installedAt = row.installedAt + 1))).isEmpty())
        val cancelled = ExtensionPackageBackup.review(context, installer, row)
        assertEquals(row, cancelled.missing)
        assertFalse(cancelled.manifest.isModificationAllowed)
        cancelled.file.delete()
        assertEquals(row, installer.missingPackages().first().single())
        // A backup during the review window must not lose the only copy.
        assertEquals(PackageStats(1), stage(pack(), row))
        val review = ExtensionPackageBackup.review(context, installer, row)
        try {
            val installed = installer.installFromZip(review.file, ExtensionSourceType.LOCAL_IMPORT,
                grantNewPermissions = false, review = review)
            assertEquals(app, installed.appId)
            assertEquals(manifest, File(dir, "manifest.json").readText())
            assertFalse(repo.getPermissions(app).any { it.granted })
            assertTrue(ExtensionPackageBackup.available(context, listOf(row)).isEmpty())
        } finally { review.file.delete() }
    }

    @Test fun damagedDuplicateAndUnrelatedPackagesCannotBeOffered() = fixture {
        val row = install()
        val archive = pack()
        assertTrue(File(context.filesDir, row.installPath).renameTo(File(root, "prior")))
        assertEquals(PackageStats(0, 1), stage(archive, row, corrupt = true))
        assertEquals(PackageStats(0, 1), stage(archive, row, duplicate = true))
        assertEquals(0, stage(archive, row.copy(packageHash = "other")).included)
        assertTrue(ExtensionPackageBackup.available(context, listOf(row)).isEmpty())
        assertEquals(row, installer.missingPackages().first().single())
    }

    @Test fun refusesBusyOrSensitiveCodeWithoutBreakingTheOuterBackup() = fixture {
        val row = install()
        val script = File(context.filesDir, row.installPath + "/tools/my_tool.js")
        assertTrue(script.isFile)
        ZipFile(pack(pending = setOf(app), expected = PackageStats(0, 1))).use { assertEquals("settings.json", it.entries().asSequence().single().name) }
        script.appendText("\n// test-marker-private")
        ZipFile(pack(markers = setOf("test-marker-private"), expected = PackageStats(0, 1))).use {
            assertEquals("settings.json", it.entries().asSequence().single().name)
        }
    }

    @Test fun legacyBackupsAndExistingInstallationsRemainIntact() = fixture {
        val row = install()
        val dir = File(context.filesDir, row.installPath)
        val before = packageTree(dir, allowMetadata = true)
        assertEquals(PackageStats(), stage(pack(), row))
        assertEquals(before, packageTree(dir, allowMetadata = true))
        assertTrue(dir.renameTo(File(root, "prior")))
        val empty = ExtensionPackageBackup.Incoming(root)
        assertEquals(PackageStats(0, 1), empty.stage(context, listOf(ExtensionPackageBackup.Identity(row))))
        assertEquals(row, installer.missingPackages().first().single())
        assertTrue(ExtensionPackageBackup.available(context, listOf(row)).isEmpty())
    }

    @Test fun databaseOnlyAndDamagedSnapshotsKeepAnExistingVerifiedCopy() = fixture {
        val row = install()
        val archive = pack()
        val rows = listOf(ExtensionPackageBackup.Identity(row))
        assertTrue(File(context.filesDir, row.installPath).renameTo(File(root, "prior")))
        assertEquals(PackageStats(1), stage(archive, row))
        assertEquals(PackageStats(1), ExtensionPackageBackup.Incoming(root).stage(context, rows))
        assertEquals(PackageStats(1), stage(archive, row, corrupt = true))
        assertEquals(setOf(app), ExtensionPackageBackup.available(context, listOf(row)))
    }

    @Test fun localPackageIdentityAndCodeAreCheckedBeforeRestoringTheDatabase() = fixture {
        val row = install()
        val archive = pack()
        val snapshot = ExtensionPackageBackup.Identity(row)
        val incoming = ExtensionPackageBackup.Incoming(root)
        ZipFile(archive).use { zip ->
            val entry = zip.entries().asSequence().single { it.name.startsWith(ExtensionPackageBackup.PREFIX) }
            zip.getInputStream(entry).use { incoming.read(entry.name, it) }
        }
        suspend fun preflight(remote: ExtensionPackageBackup.Identity = snapshot, busy: Set<String> = emptySet()) {
            incoming.verifyLocal(context, listOf(remote), listOf(row), busy)
        }
        preflight()
        assertTrue(runCatching { preflight(snapshot.copy(version = "1.0.1")) }.isFailure)
        assertTrue(runCatching { preflight(snapshot.copy(hash = "changed")) }.isFailure)
        assertTrue(runCatching { preflight(busy = setOf(app)) }.isFailure)
        val script = File(context.filesDir, row.installPath + "/tools/my_tool.js")
        script.appendText("\n// edited")
        assertTrue(runCatching { preflight() }.isFailure)
        assertTrue(script.readText().endsWith("// edited"))
        assertEquals(row, repo.getExtension(app))
    }

    @Test fun failedRestoreKeepsPendingPackageAndRollsBackFoldersAndDatabase() = fixture {
        val row = install()
        val archive = pack()
        assertTrue(File(context.filesDir, row.installPath).renameTo(File(root, "prior")))
        assertEquals(PackageStats(1), stage(archive, row))
        val temp = File(root, "interrupted").apply { mkdirs() }
        val staged = File(temp, "staged")
        val files = listOf("rikka_hub", "rikka_hub-wal", "extensions/workspaces").associateWith { path ->
            File(root, "active/$path")
        }
        files.forEach { (path, target) ->
            fun write(parent: File, content: String) {
                val file = if (path.contains('/')) File(parent, "draft") else parent
                file.parentFile!!.mkdirs()
                file.writeText(content)
            }
            write(target, "before")
            if (!path.endsWith("-wal")) write(File(staged, path), "after")
        }
        val failure = runCatching {
            ExtensionPackageBackup.Incoming(temp).stage(context, emptyList()) {
                replaceRestoreFiles(temp, staged, files) {
                    check(!files.getValue("rikka_hub-wal").exists())
                    check(files.getValue("rikka_hub").readText() == "after")
                    error("fixture_interrupted")
                }
            }
        }.exceptionOrNull()
        assertEquals("fixture_interrupted", failure?.message)
        files.values.forEach { assertEquals("before", (if (it.isDirectory) File(it, "draft") else it).readText()) }
        assertEquals(setOf(app), ExtensionPackageBackup.available(context, listOf(row)))
    }

    @Test fun directFilesCanNeverInstallCode() {
        assertTrue(isRestorableFile("extensions/workspaces/tool/web/index.html"))
        assertTrue(isRestorableFile("python_sandbox/team/report.csv"))
        assertTrue(isRestorableFile("python_sandbox/team/14:25.txt"))
        listOf("extensions/installed/tool/manifest.json", "extensions/backups/tool/main.js",
            "extensions/staging/tool/main.js", "extensions/workspaces/../../installed/tool/main.js",
            "extension_packages/v1/candidate.evolia", "unrelated/file", "/upload/file",
            "../extensions/installed", "upload/../extensions/installed").forEach {
            assertFalse(it, isRestorableFile(it))
        }
    }
}
