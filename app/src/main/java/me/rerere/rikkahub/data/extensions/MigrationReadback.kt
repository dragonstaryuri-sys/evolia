package me.rerere.rikkahub.data.extensions

import java.io.File
import org.jsoup.Jsoup
import kotlinx.serialization.json.*
import me.rerere.rikkahub.core.data.db.entity.MiniAppDataEntity
import me.rerere.rikkahub.data.extensions.runtime.DraftScriptEngine
import me.rerere.rikkahub.data.extensions.runtime.ScriptWire

/** A reader belonging to the target app, not a second copy of the migration.
 * Pages import readback.js next to their entry. Tools define verifyMigrated in their entry.
 * Run only in the isolated script engine. No WebView, arbitrary storage, network, or persisted output.
 */
internal class MigrationReadback private constructor(private val source: String) {
    companion object {
        private val definition = Regex("""(?m)^\s*function\s+verifyMigrated\s*\(""")
        private fun importsReader(html: String) = Jsoup.parse(html).select("script[src]").any { element ->
            element.attr("src").trim() in setOf("readback.js", "./readback.js") &&
                element.attr("type").trim().lowercase() in setOf("", "text/javascript", "application/javascript") &&
                !element.hasAttr("nomodule") && element.parents().none {
                    it.normalName() in setOf("template", "noscript", "svg", "math")
                }
        }
        fun from(dir: File, manifest: ExtensionManifest, files: WorkspaceTree): MigrationReadback? {
            fun text(path: String): String? {
                val entry = files[path] ?: return null
                if (entry.size !in 1L..1_048_576L) return null
                val bytes = File(dir, path).readBytes()
                check(ZipPackageReader.sha256(bytes) == entry.hash)
                return runCatching { bytes.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
            }
            val entry = manifest.frontend?.entry
            val reader = if (entry != null) {
                if (ExtensionPermissions.STORAGE_READ !in manifest.permissions) return null
                val html = text(entry) ?: return null
                if (!importsReader(html)) return null
                text(entry.substringBeforeLast('/', "").let { if (it.isEmpty()) "readback.js" else "$it/readback.js" })
            } else manifest.tools.asSequence()
                .filter { ExtensionPermissions.STORAGE_READ in manifest.permissions + it.permissions }
                .mapNotNull { text(it.entry) }.singleOrNull { definition.containsMatchIn(it) }
            return reader?.takeIf { definition.containsMatchIn(it) }?.let(::MigrationReadback)
        }
    }

    suspend fun verify(
        rows: List<MiniAppDataEntity>, engine: DraftScriptEngine, authorize: () -> Unit,
    ) {
        require(rows.isNotEmpty() && rows.size <= ScriptWire.MAX_CALLS)
        val pending = rows.associateBy { it.collection to it.recordId }.toMutableMap()
        val args = buildJsonObject {
            put("readback", buildJsonArray {
                rows.forEach { row -> add(buildJsonObject { put("collection", row.collection); put("id", row.recordId) }) }
            })
        }
        val driver = """
            ;globalThis.arguments.readback.every(function (r) {
                return verifyMigrated(r.collection, r.id, evolia.storage.get(r.collection, r.id)) === true;
            })
        """.trimIndent()
        var rejected = false
        val result = engine.runMigration(source + "\n" + driver, args, authorize) { method, params ->
            authorize()
            val row = if (method == "__evoliaStorageGet" && params.keys == setOf("collection", "id"))
                pending.remove(params["collection"]?.jsonPrimitive?.content to params["id"]?.jsonPrimitive?.content)
            else null
            if (row == null) rejected = true
            buildJsonObject {
                put("ok", row != null)
                if (row != null) put("value", Json.parseToJsonElement(row.data).jsonObject)
            }
        }
        authorize()
        check(!rejected && pending.isEmpty() && result.error == null && result.output == JsonPrimitive(true))
    }
}
