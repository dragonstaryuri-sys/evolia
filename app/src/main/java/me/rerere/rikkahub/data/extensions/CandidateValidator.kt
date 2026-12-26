package me.rerere.rikkahub.data.extensions

import org.jsoup.Jsoup
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.data.extensions.runtime.DraftScriptEngine

internal enum class CheckLevel { PASS, WARN, NOT_RUN, FAIL }
internal data class CheckIssue(val level: CheckLevel, val code: String, val path: String, val detail: String?)
internal data class CandidateResult(
    val index: CandidateIndex, val level: CheckLevel, val checks: Map<String, CheckLevel>,
    val issues: List<CheckIssue>, val issueCount: Int, val requiredTests: List<String>,
)

/** Static evidence only. No source is evaluated and no SDK call, credential or live storage is provided. */
internal object CandidateValidator {
    private val sdk = Regex("""\b(Evolia|evolia)\s*\.\s*(\w+)\s*\.\s*(\w+)""")
    private val pageOnly = setOf("ui.dialog", "navigation.close", "lifecycle.onReady", "lifecycle.onPause",
        "lifecycle.onResume", "lifecycle.onDestroy")

    suspend fun validate(
        candidate: FrozenCandidate, syntax: ExtensionDraftValidator.JsSyntaxChecker?,
        engine: DraftScriptEngine?, baseStorage: Pair<Int, String>? = null, authorize: () -> Unit,
    ): CandidateResult {
        val index = candidate.index
        val files = index.files.keys
        val sections = linkedMapOf<String, CheckLevel>()
        val issues = mutableListOf<CheckIssue>()
        val tests = mutableListOf<String>()
        var count = 0
        fun issue(section: String, code: String, path: String, detail: String? = null, level: CheckLevel = CheckLevel.FAIL) {
            sections[section] = maxOf(sections[section] ?: CheckLevel.PASS, level)
            count++
            val item = CheckIssue(level, code, path.take(512), detail?.take(160))
            if (issues.size < 512) issues += item
            else if (issues.size == 512) {
                // No warning may be silently truncated on the user's confirmation screen.
                sections["package"] = CheckLevel.FAIL
                issues += CheckIssue(CheckLevel.FAIL, "ISSUE_LIMIT", "manifest.json", null)
            }
        }
        fun result() = CandidateResult(index, sections.values.maxOrNull() ?: CheckLevel.NOT_RUN,
            sections, issues, count, tests)

        fun schema(path: String): JsonObject? {
            val text = candidate.text(path) ?: return null
            return try { JsonInstant.parseToJsonElement(text) as? JsonObject }
            catch (_: IllegalArgumentException) { null }
        }

        authorize()
        val source = candidate.text("manifest.json")
        val manifest = try {
            source?.let { JsonInstant.decodeFromString<ExtensionManifest>(it) }
        } catch (_: IllegalArgumentException) { null }
        if (manifest == null || source == null) {
            issue("manifest", "INVALID_MANIFEST", "manifest.json")
            return result()
        }
        sections["manifest"] = CheckLevel.PASS
        // Unknown keys are ignored by the compatible manifest decoder. A collection's "fields"
        // must not give the impression its rows will be validated against a schema.
        if (!manifest.storage?.collections.isNullOrEmpty()) {
            val raw = JsonInstant.parseToJsonElement(source) as JsonObject
            val collections = (raw["storage"] as? JsonObject)?.get("collections") as? JsonArray
            collections?.forEachIndexed { i, collection ->
                if (collection is JsonObject && "fields" in collection) {
                    issue("manifest", "IGNORED_COLLECTION_FIELDS", "manifest.json", "storage.collections[$i].fields", CheckLevel.WARN)
                }
            }
        }
        // Existing install rules still apply to legacy packages. Never pass a path outside the index.
        val errors = ManifestValidator.validate(manifest, files::contains, ::schema)
        for (error in errors) issue("manifest", "INVALID_DECLARATION", "manifest.json", error)
        if (baseStorage != null && errors.isEmpty()) {
            val digest = ExtensionDataPlan.digest(ManifestValidator.resolveCollections(manifest, ::schema))
            ExtensionDataPlan.versionIssue(baseStorage, manifest.storage?.schemaVersion ?: 1, digest)?.let {
                issue("manifest", it, "manifest.json", "storage.schema_version")
            }
        }
        if (index.fileDigest != index.sourceDigest) {
            issue("package", "FILES_EXCLUDED", "manifest.json", level = CheckLevel.WARN)
        }
        sections.putIfAbsent("package", CheckLevel.PASS)
        val shared = manifest.permissions.toSet()
        val compiled = mutableMapOf<String, CheckLevel>()
        suspend fun script(section: String, path: String, body: String, page: Boolean, permissions: Set<String>) {
            authorize()
            val state = compiled.getOrPut(path) {
                if (engine != null) when (engine.run(body, null, authorize, null).error) {
                    null -> CheckLevel.PASS
                    "JS_SYNTAX" -> CheckLevel.FAIL
                    else -> CheckLevel.NOT_RUN
                }
                else if (syntax == null) CheckLevel.NOT_RUN
                else try {
                    when (val error = syntax.check(body, path)) {
                        null -> CheckLevel.PASS
                        else -> if (error.startsWith(ExtensionDraftValidator.QuickJsSyntaxChecker.COMPILER_ERROR)) CheckLevel.NOT_RUN else CheckLevel.FAIL
                    }
                } catch (cancelled: java.util.concurrent.CancellationException) {
                    throw cancelled
                } catch (_: Exception) { CheckLevel.NOT_RUN }
            }
            if (state != CheckLevel.PASS) {
                issue(section, if (state == CheckLevel.FAIL) "JS_SYNTAX" else "COMPILER_UNAVAILABLE", path, level = state)
            }
            for ((position, match) in sdk.findAll(body).withIndex()) {
                if (position >= 256) {
                    issue(section, "SDK_SCAN_LIMIT", path, level = CheckLevel.NOT_RUN)
                    break
                }
                val method = match.groupValues[2] + "." + match.groupValues[3]
                val permission = when {
                    method.startsWith("lifecycle.") && method in pageOnly -> ""
                    method in setOf("network.get", "network.postJson") -> ExtensionPermissions.NETWORK_REQUEST
                    else -> ExtensionDraftValidator.SDK_PERMISSION_BY_METHOD[method]
                }
                val supported = (match.groupValues[1] == "Evolia") == page &&
                    if (page) method !in setOf("network.get", "network.postJson") else method !in pageOnly
                if (!supported || permission == null) issue(section, "UNKNOWN_SDK", path, method, CheckLevel.WARN)
                else if (permission.isNotEmpty() && permission !in permissions) {
                    issue(section, "MISSING_PERMISSION", path, permission, CheckLevel.WARN)
                }
            }
        }

        fun source(section: String, path: String): String? {
            val text = candidate.text(path)
            if (text == null) issue(section, if (path in files) "NOT_TEXT" else "MISSING_FILE", path)
            return text
        }
        val tools = ManifestValidator.resolveTools(manifest, ::schema)
        for (tool in tools) {
            authorize()
            val section = "tool:" + tool.toolId.take(64)
            tests += section
            sections.putIfAbsent(section, CheckLevel.PASS)
            val schema = tool.schema
            if (schema == null) {
                if (candidate.legacySchemas[tool.toolId] != false || manifest.tools.any { it.toolId == tool.toolId && it.schema != null }) {
                    issue(section, "OBJECT_SCHEMA_REQUIRED", "manifest.json", tool.toolId)
                }
            } else {
                val properties = schema["properties"] as? JsonObject
                val required = schema["required"]
                if (JsonSchemaValidator.validateSchemaStructure(schema).isNotEmpty() ||
                    (tool.toolId !in candidate.legacySchemas && (schema["type"] != JsonPrimitive("object") ||
                        properties == null || required != null && (required !is JsonArray || required.any {
                            (it as? JsonPrimitive)?.content !in properties.keys
                        })))
                ) issue(section, "INVALID_SCHEMA", "manifest.json", tool.toolId)
            }
            source(section, tool.entry)?.let { script(section, tool.entry, it, false, shared + tool.permissions) }
        }

        if (manifest.isMiniApp) {
            val section = "frontend"
            tests.add(0, section)
            sections[section] = CheckLevel.PASS
            val path = manifest.frontend?.entry.orEmpty()
            val html = source(section, path)
            val assets = linkedSetOf<String>()
            if (html != null) {
                assets += ExtensionDraftValidator.checkLocalAssets(path, html, files,
                    { authorize(); source(section, it) }) { source, ref ->
                    issue(section, "MISSING_ASSET", source, ref)
                }
                Jsoup.parse(html).select("script:not([src])").forEachIndexed { i, tag ->
                    val type = tag.attr("type").trim().lowercase().substringBefore(';')
                    if (type in setOf("", "text/javascript", "application/javascript", "module") && tag.data().isNotBlank()) {
                        script(section, "$path#script-${i + 1}", tag.data(), true, shared)
                    }
                }
            }
            val entries = tools.map { it.entry }.toSet()
            files.filter { (it.endsWith(".js") || it.endsWith(".mjs")) && (it !in entries || it in assets) }
                .forEach { file -> source(section, file)?.let { script(section, file, it, true, shared) } }
        }
        authorize()
        return result()
    }
}
