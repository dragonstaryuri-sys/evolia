package me.rerere.rikkahub.data.extensions

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.db.dao.MiniAppDataDAO
import me.rerere.rikkahub.core.data.db.entity.ExtensionDataStateEntity
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity
import me.rerere.rikkahub.data.extensions.runtime.DraftScriptEngine
import me.rerere.rikkahub.data.extensions.runtime.MigrationPayload
import me.rerere.rikkahub.data.extensions.runtime.ScriptWire

/** Never serialized. File identities and the exact business revision bind both confirmation steps. */
internal data class UpgradeIdentity(
    val appId: String, val name: String, val version: String, val previous: String?,
    val installedAt: Long?, val priorDigest: String?, val targetDigest: String,
    val state: ExtensionDataStateEntity?, val targetSchema: Int, val count: Long,
)

internal class DataUpgradeRequired(val review: DataUpgradeReview, message: String) : Exception(message)

internal class DataUpgradeApproval internal constructor(
    private val identity: UpgradeIdentity, private val expires: Long,
    internal val migrated: MigrationStage?,
    internal val restoring: Boolean = false,
    internal val invalidRestore: Boolean = false,
    private val permitted: (() -> Boolean)? = null,
) {
    private val consumed = AtomicBoolean()
    val count get() = identity.count
    val clearing get() = migrated == null && !restoring
    fun claim(current: UpgradeIdentity): Boolean =
        consumed.compareAndSet(false, true) && current == identity && SystemClock.elapsedRealtime() < expires &&
            permitted?.invoke() != false

    fun checkLive() = check(SystemClock.elapsedRealtime() < expires && permitted?.invoke() != false)

    fun cancel() {
        if (consumed.compareAndSet(false, true)) migrated?.cancel()
    }
}

internal class DataUpgradeReview(
    val identity: UpgradeIdentity, private val scripts: List<String>?,
    private val collections: List<ResolvedCollection>,
    val canRestore: Boolean = false,
    private val readback: MigrationReadback? = null,
    private val requiresSession: Boolean = false,
    val restoreOnly: Boolean = false,
    val reimport: Boolean = false,
    val invalidRecord: Long? = null,
    private val cache: File? = null,
    openedAt: Long = SystemClock.elapsedRealtime(),
) {
    private val expires = minOf(openedAt, SystemClock.elapsedRealtime()) + 300_000L
    private val answered = AtomicBoolean()
    val missingReader get() = scripts != null && readback == null
    val canMigrate get() = scripts != null && readback != null && identity.count > 0 && cache != null
    private val completedRows = MutableStateFlow(0L)
    val processed = completedRows.asStateFlow()
    // The dialog may outlive the originating session. UI and worker use the same fixed deadline.
    fun remainingMs(permitted: (() -> Boolean)?): Long =
        if (permitted?.invoke() ?: !requiresSession) (expires - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        else 0L

    private fun live(permitted: (() -> Boolean)?) = check(remainingMs(permitted) > 0)

    /** Retained original or separately authorized reimport. No script runs to reattach unchanged data. */
    fun confirmRestore(permitted: (() -> Boolean)? = null): DataUpgradeApproval {
        live(permitted)
        check(canRestore && answered.compareAndSet(false, true))
        return DataUpgradeApproval(identity, expires, null, restoring = true, permitted = permitted)
    }

    /** Called only after choosing a controlled reinstall and confirming irreversible data loss. */
    fun confirmDiscard(permitted: (() -> Boolean)? = null): DataUpgradeApproval {
        live(permitted)
        check(!restoreOnly && answered.compareAndSet(false, true))
        return DataUpgradeApproval(identity, expires, null, invalidRestore = invalidRecord != null, permitted = permitted)
    }

    /** A separate UI action precedes access to any real row. The runner has no SDK or network. */
    suspend fun preview(
        dao: MiniAppDataDAO, engine: DraftScriptEngine, permitted: (() -> Boolean)? = null,
    ): DataUpgradeApproval = withContext(Dispatchers.IO) {
        check(canMigrate && !answered.get())
        val appId = identity.appId
        suspend fun verify(checkCount: Boolean = false) {
            live(permitted)
            check(!dao.pending(appId) && dao.state(appId) == identity.state)
            if (checkCount) check(dao.countAll(appId) == identity.count)
            live(permitted)
        }
        completedRows.value = 0
        verify(checkCount = true)
        val ctx = currentCoroutineContext()
        val authorize = {
            live(permitted)
            ctx.ensureActive()
        }
        val converted = MigrationStage.create(checkNotNull(cache), expires) { append ->
            val rows = ArrayList<MiniAppDataEntity>()
            var bytes = 0
            var transformed = 0L
            suspend fun flush() {
                if (rows.isEmpty()) return
                verify()
                RecordMigration.convert(rows, checkNotNull(scripts), collections, engine, authorize) { batch ->
                    checkNotNull(readback).verify(batch, engine, authorize)
                    append(batch)
                    transformed += batch.size
                    completedRows.value = transformed
                }
                rows.clear()
                bytes = 0
            }
            // Small DAO pages bound the number of large strings resident before batching.
            // Keep both input bytes and the reader's SDK calls bounded, even for many tiny rows.
            var cursor = Long.MIN_VALUE
            while (transformed + rows.size < identity.count) {
                authorize()
                val page = dao.page(appId, cursor, 16)
                check(page.isNotEmpty())
                for (row in page) {
                    val size = row.data.encodeToByteArray().size
                    if (rows.size == ScriptWire.MAX_CALLS || bytes + size > MiniAppStorageRules.MAX_DATA_BYTES) flush()
                    rows.add(row)
                    bytes += size
                }
                cursor = page.last().id
            }
            flush()
            verify(checkCount = true)
            check(transformed == identity.count && answered.compareAndSet(false, true))
        }
        DataUpgradeApproval(identity, expires, converted, permitted = permitted)
    }
}

internal object RecordMigration {
    private val step = Regex("""migrations/([1-9]\d*)_to_([1-9]\d*)\.js""")

    /** Reject branches, gaps, non-increasing edges and oversized chains. Only read file names in the verified tree. */
    fun scripts(dir: File, files: WorkspaceTree, from: Int, to: Int): List<String>? {
        if (from < 1 || from >= to) return null
        val paths = files.keys.mapNotNull { path ->
            val match = step.matchEntire(path) ?: return@mapNotNull null
            val a = match.groupValues[1].toIntOrNull() ?: return null
            val b = match.groupValues[2].toIntOrNull() ?: return null
            if (a >= b) return null
            Triple(a, b, path)
        }
        val chain = mutableListOf<String>()
        var cursor = from
        var total = 0L
        while (cursor < to) {
            val edge = paths.singleOrNull { it.first == cursor } ?: return null
            total += files.getValue(edge.third).size
            if (edge.second > to || chain.size >= 16 || total > 1024 * 1024) return null
            chain += File(dir, edge.third).workspaceText() ?: return null
            cursor = edge.second
        }
        return chain
    }

    /** Require every original scalar to survive in the same record. Renaming and nesting are allowed. */
    private fun leaves(value: JsonElement): List<JsonElement> = when (value) {
        is JsonObject -> if (value.isEmpty()) listOf(value) else value.values.flatMap(::leaves)
        is JsonArray -> if (value.isEmpty()) listOf(value) else value.flatMap(::leaves)
        else -> listOf(value)
    }

    suspend fun convert(
        records: List<MiniAppDataEntity>, scripts: List<String>, collections: List<ResolvedCollection>,
        engine: DraftScriptEngine, authorize: () -> Unit,
        emit: suspend (List<MiniAppDataEntity>) -> Unit,
    ) {
        require(scripts.isNotEmpty() && records.isNotEmpty() && records.size <= ScriptWire.MAX_CALLS)
        val targets = collections.associateBy { it.name }
        val input = records.map { record ->
            buildJsonObject {
                put("collection", record.collection)
                put("id", record.recordId)
                put("data", Json.parseToJsonElement(record.data).jsonObject)
            }
        }
        // Split between whole rows, measuring the encoded envelope (including escaping and ids).
        // A single legal record fits even when larger than an ordinary draft tool message.
        suspend fun split() {
            check(records.size > 1) { "MIGRATION_RECORD_LIMIT" }
            // A script may expand a tiny input. Read back and stage the first half before the next.
            convert(records.take(records.size / 2), scripts, collections, engine, authorize, emit)
            convert(records.drop(records.size / 2), scripts, collections, engine, authorize, emit)
        }
        var current = input
        for (script in scripts) {
            val source = script + "\n;globalThis.arguments.rows.map(function(r) { return migrate(r); })"
            val args = buildJsonObject { put("rows", JsonArray(current)) }
            if (args.toString().encodeToByteArray().size > MigrationPayload.MAX_BYTES) return split()
            suspend fun evaluate(): JsonArray? {
                authorize()
                val result = engine.runMigration(source, args, authorize, null)
                if (result.error == "OUTPUT_LIMIT") return null
                check(result.error == null)
                return checkNotNull(result.output as? JsonArray)
            }
            val output = evaluate() ?: return split()
            check(output.size == records.size && output == evaluate())
            current = output.mapIndexed { index, item ->
                val row = item.jsonObject
                require(row.keys == setOf("collection", "data"))
                val name = row.getValue("collection").jsonPrimitive
                require(name.isString && name.content.matches(Regex(ExtensionConstants.COLLECTION_NAME_REGEX)))
                val data = row.getValue("data").jsonObject
                val remaining = leaves(data).groupingBy { it }.eachCount()
                val before = current[index].getValue("data").jsonObject
                if (before.isNotEmpty()) check(leaves(before).groupingBy { it }.eachCount().all { (v, n) ->
                    (remaining[v] ?: 0) >= n
                })
                JsonObject(row + ("id" to JsonPrimitive(records[index].recordId)))
            }
        }
        emit(current.mapIndexed { index, item ->
            val collection = item.getValue("collection").jsonPrimitive.content
            val data = item.getValue("data").jsonObject
            val target = targets.getValue(collection)
            MiniAppStorageRules.validateData(target, data)
            records[index].copy(collection = collection, data = data.toString())
        })
    }
}
