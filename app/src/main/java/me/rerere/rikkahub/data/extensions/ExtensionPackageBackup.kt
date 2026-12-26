package me.rerere.rikkahub.data.extensions

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import me.rerere.rikkahub.R
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.core.data.db.entity.ExtensionEntity
import me.rerere.rikkahub.data.sync.WebdavSync.PackageStats

/**
 * Personal backups contain a sanitized package, never a writable copy of the installed tree.
 * Digests detect damage and stale rows. They do not authenticate the publisher. No restored
 * file becomes executable here. The same review and transaction as a user-picked ZIP is required.
 */
internal object ExtensionPackageBackup {
    const val PREFIX = "extension_packages/"
    private const val MAX_TOTAL = 512L * 1024 * 1024
    private val entryName = Regex("""extension_packages/v1/([A-Za-z0-9_-]{43})/([A-Za-z0-9_-]{43})\.evolia""")
    private fun token(hash: String) = hash.trimEnd('=').replace('/', '_').replace('+', '-')
    private fun key(text: String) = token(ZipPackageReader.sha256(text.encodeToByteArray()))
    private fun root(context: Context) = File(context.noBackupFilesDir.canonicalFile, "extension-restore")
    private fun slot(context: Context, id: String) = File(root(context), key(id))

    internal data class Identity(
        val id: String, val type: String, val version: String, val hash: String, val installedAt: Long,
    ) {
        constructor(row: ExtensionEntity) : this(row.appId, row.extensionType, row.version, row.packageHash, row.installedAt)
        val fingerprint get() = key(listOf(id, type, version, hash, installedAt.toString()).joinToString("\u0000"))
        fun matches(manifest: ExtensionManifest) =
            id == manifest.appId && type == manifest.extensionType && version == manifest.version
    }

    private fun pending(context: Context, row: Identity): File? {
        val dir = File(slot(context, row.id), row.fingerprint)
        val candidate = dir.listFiles()?.singleOrNull() ?: return null
        if (!candidate.isFile || candidate.canonicalFile != candidate.absoluteFile ||
            candidate.length() !in 1..PackageLimits.MAX_PACKAGE_SIZE_BYTES) return null
        return candidate.takeIf { it.name == token(ZipPackageReader.sha256(it)) + ".evolia" }
    }

    fun forget(context: Context, id: String) {
        // Never turn an already committed install into a failure on cache cleanup.
        runCatching {
            val dir = slot(context, id)
            if (dir.canonicalFile == dir) dir.deleteRecursively()
        }
    }

    suspend fun available(context: Context, rows: List<ExtensionEntity>): Set<String> = withContext(Dispatchers.IO) {
        rows.filter { runCatching { pending(context, Identity(it)) != null }.getOrDefault(false) }
            .mapTo(mutableSetOf()) { it.appId }
    }

    suspend fun review(context: Context, installer: ExtensionInstaller, row: ExtensionEntity): ExtensionZipReview =
        withContext(Dispatchers.IO) {
            val saved = checkNotNull(pending(context, Identity(row)))
            val file = File.createTempFile("extension-restore-", ".evolia", context.cacheDir)
            try {
                saved.copyTo(file, overwrite = true)
                check(saved.name == token(ZipPackageReader.sha256(file)) + ".evolia")
                installer.reviewZip(file, null, emptyList(), missing = row).also {
                    check(Identity(row).matches(it.manifest))
                }
            } catch (failure: Throwable) {
                file.delete()
                throw failure
            }
        }

    /** Called under the installer mutex with the database snapshot. Failure of the outer stream is fatal. */
    suspend fun write(
        context: Context, zip: ZipOutputStream, rows: List<ExtensionEntity>, busy: Set<String>, markers: Set<String>,
    ): PackageStats {
        var size = 0L
        var included = 0
        val candidates = rows.filterNot { it.isBuiltin }
        for (row in candidates) {
            if (row.appId in busy || !row.appId.matches(Regex(ExtensionConstants.APP_ID_REGEX)) ||
                row.installPath != ExtensionInstaller.installPathOf(row.appId)) continue
            val scratch = Files.createTempDirectory(context.cacheDir.toPath(), "extension-backup-").toFile()
            try {
                val file = File(scratch, "package.evolia")
                val identity = Identity(row)
                val digest = try {
                    val target = File(context.filesDir, row.installPath)
                    check(target.canonicalFile == File(context.filesDir.canonicalFile, row.installPath))
                    // Also preserve a previously restored package awaiting the user's review.
                    val source = if (Files.notExists(target.toPath(), NOFOLLOW_LINKS)) {
                        val saved = checkNotNull(pending(context, identity))
                        File(scratch, "source").also { ZipPackageReader().extractTo(saved, it) }
                    } else target
                    val manifest = ZipPackageReader().parseManifestFromDirectory(source)
                    check(identity.matches(manifest))
                    ExtensionPackageExport.write(source, file, manifest, allowModification = null, markers = markers)
                    check(size + file.length() <= MAX_TOTAL)
                    token(ZipPackageReader.sha256(file))
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { continue }
                zip.putNextEntry(ZipEntry("${PREFIX}v1/${identity.fingerprint}/$digest.evolia"))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                size += file.length()
                included++
            } finally {
                scratch.deleteRecursively()
            }
        }
        return PackageStats(included, candidates.size - included)
    }

    /** Read the sanitized snapshot, never the old Room connection being replaced. */
    fun identities(dbFile: File): List<Identity> {
        if (!dbFile.isFile) return emptyList()
        return SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery(
                "SELECT app_id, extension_type, version, package_hash, installed_at, install_path " +
                    "FROM extensions WHERE is_builtin = 0", null
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0)
                        if (id.matches(Regex(ExtensionConstants.APP_ID_REGEX)) &&
                            cursor.getString(5) == ExtensionInstaller.installPathOf(id)) {
                            add(Identity(id, cursor.getString(1), cursor.getString(2), cursor.getString(3), cursor.getLong(4)))
                        }
                    }
                }
            }
        }
    }

    class Incoming(private val tempDir: File) {
        private val packages = mutableMapOf<String, File>()
        private val seen = mutableSetOf<String>()
        private var invalid = 0
        private var size = 0L

        fun read(name: String, input: InputStream) {
            val match = entryName.matchEntire(name)
            if (match == null) { invalid++; return }
            val (fingerprint, digest) = match.destructured
            if (!seen.add(fingerprint)) {
                packages.remove(fingerprint)?.delete()
                return
            }
            val file = File(File(tempDir, fingerprint).apply { check(mkdir()) }, "$digest.evolia")
            var overflow = false
            file.outputStream().buffered().use { out ->
                val buffer = ByteArray(8192)
                var bytes = 0L
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    bytes += count
                    size += count
                    if (bytes > PackageLimits.MAX_PACKAGE_SIZE_BYTES || size > MAX_TOTAL) {
                        overflow = true
                        break
                    }
                    out.write(buffer, 0, count)
                }
            }
            if (!overflow && file.length() > 0 && token(ZipPackageReader.sha256(file)) == digest) {
                packages[fingerprint] = file
            } else file.delete()
        }

        /** Preflight before replacing any database, settings or working files. A matching version alone
         * cannot prove that local code belongs to the incoming record. Never remove a conflicting app. */
        suspend fun verifyLocal(
            context: Context, incoming: List<Identity>, local: List<ExtensionEntity>, busy: Set<String>,
        ) {
            val existing = local.associateBy { it.appId }
            fun conflict(): Nothing = throw IllegalStateException(context.getString(R.string.extension_backup_collision))
            if (busy.isNotEmpty()) conflict()
            for (row in incoming) {
                val dir = File(ExtensionInstaller.installedDir(context), row.id)
                if (Files.notExists(dir.toPath(), NOFOLLOW_LINKS)) continue
                val registered = existing[row.id] ?: conflict()
                if (registered.isBuiltin || Identity(registered) != row ||
                    registered.installPath != ExtensionInstaller.installPathOf(row.id) ||
                    dir.canonicalFile != File(context.filesDir.canonicalFile, registered.installPath)) conflict()
                val scratch = File(tempDir, "verify")
                try {
                    val manifest = ZipPackageReader().parseManifestFromDirectory(dir)
                    if (!row.matches(manifest)) conflict()
                    val file = packages[row.fingerprint] ?: continue
                    val original = ExtensionPackageExport.publishable(packageTree(dir, allowMetadata = true), manifest)
                    ZipPackageReader().extractTo(file, scratch)
                    if (original != packageTree(scratch)) conflict()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { conflict() }
                finally { scratch.deleteRecursively() }
            }
        }

        private suspend fun valid(file: File, row: Identity): Boolean {
            val scratch = File(tempDir, "inspect")
            return try {
                val manifest = ZipPackageReader().extractTo(file, scratch).manifest
                check(row.matches(manifest))
                val files = packageTree(scratch)
                check(files == ExtensionPackageExport.publishable(files, manifest))
                ExtensionPackageExport.checkAssets(scratch, manifest, files)
                ManifestValidator.validate(manifest, { it in files }) { path ->
                    if (path in files) JsonInstant.parseToJsonElement(
                        File(scratch, path).readText()) as? JsonObject else null
                }.isEmpty()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            } finally {
                scratch.deleteRecursively()
            }
        }

        suspend fun stage(
            context: Context, rows: List<Identity>, applySnapshot: suspend () -> Unit = {},
        ): PackageStats {
            val next = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "extension-next-").toFile()
            var count = 0
            var missing = 0
            try {
                for (row in rows) {
                    val fingerprint = row.fingerprint
                    seen.remove(fingerprint)
                    val target = File(ExtensionInstaller.installedDir(context), row.id)
                    if (!Files.notExists(target.toPath(), NOFOLLOW_LINKS)) continue
                    missing++
                    // A DB-only, legacy or damaged backup does not supersede a verified pending copy.
                    val saved = pending(context, row)
                    val file = listOfNotNull(packages[fingerprint], saved).firstOrNull { valid(it, row) }
                        ?: continue
                    val folder = File(File(next, key(row.id)), fingerprint)
                    check(folder.mkdirs())
                    val pending = File(folder, file.name)
                    if (file == saved) file.copyTo(pending) else check(file.renameTo(pending))
                    count++
                }
                val current = root(context)
                val old = File(tempDir, "previous-packages")
                if (current.exists()) check(current.renameTo(old))
                if (!next.renameTo(current)) {
                    if (old.exists()) check(old.renameTo(current))
                    error("Unable to stage extension packages")
                }
                try {
                    applySnapshot()
                } catch (failure: Throwable) {
                    if (current.renameTo(next) && old.exists()) check(old.renameTo(current))
                    throw failure
                }
                return PackageStats(count, missing - count + invalid + seen.size)
            } finally {
                next.deleteRecursively()
            }
        }
    }
}
