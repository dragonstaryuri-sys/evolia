package me.rerere.rikkahub.data.extensions

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.db.dao.MiniAppDataDAO
import me.rerere.rikkahub.core.data.db.entity.ExtensionDataStateEntity
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity
import me.rerere.rikkahub.data.extensions.runtime.DraftScriptEngine
import me.rerere.rikkahub.data.extensions.runtime.MigrationPayload

/** Never serialized. File identities and the exact business revision bind both confirmation steps. */
internal data class UpgradeIdentity(
    val appId: String, val name: String, val version: String, val previous: String?,
    val installedAt: Long?, val priorDigest: String?, val targetDigest: String,
    val state: ExtensionDataStateEntity?, val targetSchema: Int, val count: Long,
)

internal class DataUpgradeRequired(val review: DataUpgradeReview, message: String) : Exception(message)

internal class DataUpgradeApproval internal constructor(
    private val identity: UpgradeIdentity, private val expires: Long,
    internal val migrated: List<MiniAppDataEntity>?,
    internal val restoring: Boolean = false,
    private val permitted: (() -> Boolean)? = null,
) {
    private val consumed = AtomicBoolean()
    val clearing get() = migrated == null && !restoring
    fun claim(current: UpgradeIdentity): Boolean =
        consumed.compareAndSet(false, true) && current == identity && SystemClock.elapsedRealtime() < expires &&
            permitted?.invoke() != false
}

internal class DataUpgradeReview(
    val identity: UpgradeIdentity, private val scripts: List<String>?,
    private val collections: List<ResolvedCollection>,
    val canRestore: Boolean = false,
    private val readback: MigrationReadback? = null,
    private val requiresSession: Boolean = false,
    val restoreOnly: Boolean = false,
    val reimport: Boolean = false,
) {
    private val expires = SystemClock.elapsedRealtime() + 300_000L
    private val answered = AtomicBoolean()
    val missingReader get() = scripts != null && readback == null
    val canMigrate get() = scripts != null && readback != null && identity.count in 1L..10_000L
    private fun live(permitted: (() -> Boolean)?) {
        check(SystemClock.elapsedRealtime() < expires)
        // A dialog outlives the first install coroutine. The originating review must still be active.
        check(permitted?.invoke() ?: !requiresSession)
    }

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
        return DataUpgradeApproval(identity, expires, null, permitted = permitted)
    }

    /** A separate UI action precedes access to any real row. The runner has no SDK or network. */
    suspend fun preview(
        dao: MiniAppDataDAO, engine: DraftScriptEngine, permitted: (() -> Boolean)? = null,
    ): DataUpgradeApproval = withContext(Dispatchers.IO) {
        check(canMigrate && !answered.get())
        val appId = identity.appId
        suspend fun verify() {
            live(permitted)
            check(!dao.pending(appId) && dao.state(appId) == identity.state && dao.countAll(appId) == identity.count)
            live(permitted)
        }
        verify()
        val converted = withTimeoutOrNull(120_000) {
            val transformed = ArrayList<MiniAppDataEntity>()
            val keys = mutableSetOf<Pair<String, String>>()
            var bytes = 0L
            var cursor = Long.MIN_VALUE
            while (transformed.size.toLong() < identity.count) {
                verify()
                val rows = dao.page(appId, cursor, 32)
                live(permitted)
                check(rows.isNotEmpty())
                val ctx = currentCoroutineContext()
                val batch = RecordMigration.convert(rows, checkNotNull(scripts), collections, engine) {
                    live(permitted)
                    ctx.ensureActive()
                }
                checkNotNull(readback).verify(batch, engine) {
                    live(permitted)
                    ctx.ensureActive()
                }
                for (item in batch) {
                    bytes += item.data.encodeToByteArray().size
                    check(bytes <= 16L * 1024 * 1024 && keys.add(item.collection to item.recordId))
                    transformed.add(item)
                }
                cursor = rows.last().id
            }
            transformed
        } ?: error("MIGRATION_TIMEOUT")
        verify()
        check(converted.size.toLong() == identity.count && answered.compareAndSet(false, true))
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
    ): List<MiniAppDataEntity> {
        require(scripts.isNotEmpty() && records.isNotEmpty() && records.size <= 32)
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
        suspend fun split(): List<MiniAppDataEntity> {
            check(records.size > 1) { "MIGRATION_RECORD_LIMIT" }
            return convert(records.take(records.size / 2), scripts, collections, engine, authorize) +
                convert(records.drop(records.size / 2), scripts, collections, engine, authorize)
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
        return current.mapIndexed { index, item ->
            val collection = item.getValue("collection").jsonPrimitive.content
            val data = item.getValue("data").jsonObject
            val target = targets.getValue(collection)
            MiniAppStorageRules.validateData(target, data)
            records[index].copy(collection = collection, data = data.toString())
        }
    }
}
