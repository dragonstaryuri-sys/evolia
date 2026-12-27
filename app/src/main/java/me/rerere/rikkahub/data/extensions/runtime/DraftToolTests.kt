package me.rerere.rikkahub.data.extensions.runtime

import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.data.extensions.*

@Serializable
internal data class ToolRun(
    val candidate: String, val tool: String, val cases: List<CaseResult>,
    val runId: String = UUID.randomUUID().toString(), val frontend: Boolean = false,
    val pageSize: Int = if (frontend) cases.size else 0,
    val suite: String = "",
    val simulated: Boolean = false,
    val fingerprint: String = suite,
    val comparison: SuiteComparison? = null,
    val replayKey: String? = null,
    val replayOrigin: String? = null,
    val inputSchemaKey: String? = null,
    @kotlinx.serialization.Transient val delta: CoverageDelta? = null,
) {
    // A matched rejection is useful regression evidence, but does not prove normal execution.
    val verifiedCases get() = cases.isNotEmpty() && cases.all { it.passed && (it.executed || it.scenario == "invalid") } &&
        (!frontend || tool.isEmpty() || cases.size > pageSize)

    val sections: Map<String, String> get() = buildMap {
        if (frontend) put("frontend", outcome(cases.take(pageSize)))
        if (tool.isNotEmpty()) put("tool:$tool", outcome(cases.drop(pageSize)))
    }
    private fun outcome(cases: List<CaseResult>) = when {
        cases.any { it.error == "CANCELLED" } -> "CANCELLED"
        cases.any { it.error?.startsWith("WORKER_") == true || it.error == "NEEDS_FOREGROUND" } -> "BLOCKED"
        cases.any { !it.passed } -> "FAIL"
        cases.none { it.executed && it.error == null } -> "NOT_RUN"
        else -> "PASS"
    }
    val result: String get() = when {
        "CANCELLED" in sections.values -> "CANCELLED"
        "BLOCKED" in sections.values -> "BLOCKED"
        "FAIL" in sections.values -> "FAIL"
        sections.isEmpty() || "NOT_RUN" in sections.values -> "NOT_RUN"
        else -> "PASS"
    }
}

@Serializable
internal data class CaseResult(
    val passed: Boolean, val executed: Boolean, val error: String?, val actual: String?,
    val truncated: Boolean, val assertion: String, val testKey: String,
    val action: String = "", val expected: String? = null, val scenario: String? = null,
    val sharedRead: Boolean = false,
    val readOnlyPage: Boolean? = null,
    val expectedShape: ExpectedShape? = null,
    @kotlinx.serialization.Transient val observedSdk: String? = null,
    @kotlinx.serialization.Transient val observedCode: String? = null,
    @kotlinx.serialization.Transient val collections: Set<String> = emptySet(),
)

/** Metadata for diagnostics only. Never keep keys, paths or the assertion text. */
@Serializable
internal data class ExpectedShape(val type: String, val length: Int? = null)

internal fun expectedShape(value: JsonElement?): ExpectedShape? = when (value) {
    null -> null
    JsonNull -> ExpectedShape("null")
    is JsonArray -> ExpectedShape("array", value.size)
    is JsonObject -> ExpectedShape("object", value.size)
    is JsonPrimitive -> when {
        value.isString -> ExpectedShape("string", value.content.codePointCount(0, value.content.length))
        value.booleanOrNull != null -> ExpectedShape("boolean")
        else -> ExpectedShape("number")
    }
}

internal object DraftToolTests {
    val errorCodes = setOf("INVALID_ARGUMENTS", "EXECUTION_FAILED", "PERMISSION_DENIED",
        "SDK_CALL_FAILED", "COLLECTION_NOT_DECLARED", "SCHEMA_VALIDATION_FAILED")

    fun valid(cases: JsonArray): Boolean = cases.size in 1..8 && cases.all(::validCase)

    fun validCase(item: JsonElement) = caseIssue(item) == null

    /** Suffix for a JSON Pointer. Only fixed field names, never caller-supplied keys. */
    fun caseIssue(item: JsonElement): String? {
        if (item !is JsonObject) return ""
        if (item["input"] !is JsonObject) return "/input"
        val expect = item["expect"] as? JsonObject ?: return "/expect"
        if (item.size != 2) return ""
        return when (expect.keys) {
            setOf("code") -> if ((expect["code"] as? JsonPrimitive)?.content in errorCodes) null else "/expect/code"
            setOf("equals") -> null
            setOf("equals", "path") -> {
                val path = expect["path"] as? JsonPrimitive
                if (path != null && path.isString && path.content.length <= 160 &&
                    path.content.split('.').all { it.isNotBlank() }) null else "/expect/path"
            }
            else -> "/expect"
        }
    }

    private fun project(value: JsonElement?, path: String?): JsonElement? {
        if (path == null) return value
        var result = value
        for (field in path.split('.')) result = when (result) {
            is JsonObject -> result[field]
            is JsonArray -> result.getOrNull(field.toIntOrNull() ?: return null)
            else -> return null
        }
        return result
    }

    suspend fun run(
        candidate: FrozenCandidate, toolId: String, cases: JsonArray, engine: DraftScriptEngine,
        shared: MiniAppStorage? = null, authorize: () -> Unit, privateTest: PrivateTestSession? = null,
        synthetic: JsonObject? = null,
    ): ToolRun {
        require(valid(cases))
        if (synthetic != null) require(shared == null && privateTest == null)
        if (privateTest != null) require(shared == null && cases.size == 1 &&
            privateTest.request.tool == toolId && privateTest.request.cases == cases)
        val manifest = JsonInstant.decodeFromString<ExtensionManifest>(checkNotNull(candidate.text("manifest.json")))
        fun schema(name: String) = candidate.text(name)?.let { JsonInstant.parseToJsonElement(it).jsonObject }
        val tool = ManifestValidator.resolveTools(manifest, ::schema).singleOrNull { it.toolId == toolId }
            ?: throw WorkspaceException(WorkspaceError.NOT_FOUND)
        val source = candidate.text(tool.entry) ?: throw WorkspaceException(WorkspaceError.CONTENT_CHANGED)
        val collections = ManifestValidator.resolveCollections(manifest, ::schema)
        val permissions = (manifest.permissions + tool.permissions).toSet()
        val results = cases.map { raw ->
            authorize()
            val input = raw.jsonObject.getValue("input").jsonObject
            val expect = raw.jsonObject.getValue("expect").jsonObject
            val expectedCode = expect["code"]?.jsonPrimitive?.content
            val path = expect["path"]?.jsonPrimitive?.content
            val storage = InMemoryMiniAppStorage(collections)
            val sdk = if (privateTest != null) {
                privateTest.prepare(manifest.appId, storage, authorize)
                DraftCapabilities(manifest.appId, permissions, storage, authorize, privateTest::network)
            } else DraftCapabilities(manifest.appId, permissions, shared ?: storage, authorize,
                network = DraftFixtures.network(synthetic))
            // Before the tool's first write to a collection, all its rows came from the page.
            val written = mutableSetOf<String>()
            var readPageData = false
            val reads = mutableSetOf<String>()
            val valid = tool.schema?.let { JsonSchemaValidator.validate(input, it).isEmpty() } ?: true
            val outcome = if (!valid) ScriptResult("INVALID_ARGUMENTS")
                else engine.run(source, input, authorize) { method, params ->
                    sdk.invoke(method, params).also { reply ->
                        privateTest?.noteRead(method, params, reply)
                        if (privateTest == null && "collection" in params && reply["ok"] == JsonPrimitive(true)) {
                            val key = workspaceKey(params.getValue("collection").toString())
                            val value = reply["value"]
                            when (method) {
                                "__evoliaStorageList", "__evoliaStorageListEntries", "__evoliaStorageGet" -> {
                                    reads += key
                                    val nonEmpty = if (method == "__evoliaStorageGet") value is JsonObject
                                        else (value as? JsonObject)?.get("items")?.jsonArray?.isNotEmpty() == true
                                    if (shared != null && key !in written && nonEmpty) readPageData = true
                                }
                                "__evoliaStorageInsert", "__evoliaStorageUpdate", "__evoliaStorageDelete" ->
                                    if (value != JsonPrimitive(false)) written += key
                            }
                        }
                    }
                }
            authorize()
            val error = outcome.error
            val actual = project(outcome.output, path)
            val passed = if (expectedCode != null) error == expectedCode
                else error == null && actual != null && actual == expect["equals"]
            val snippet = actual?.takeUnless { sdk.external || privateTest != null }?.toString()
            val executed = valid && outcome.uid >= 0
            val scenario = when {
                !valid -> "invalid"
                !executed -> null
                error == null -> "normal"
                error == "EXECUTION_FAILED" -> "exception"
                else -> "sdk"
            }
            CaseResult(passed, executed, error ?: if (passed) null else "ASSERTION_FAILED", snippet?.take(384),
                (snippet?.length ?: 0) > 384, expectedCode ?: path.orEmpty(),
                workspaceKey(input.toString(), expect.toString()), action = "invoke",
                expected = expectedCode ?: testSummary(expect["equals"]?.toString()),
                expectedShape = if (passed || privateTest != null) null else expectedShape(expect["equals"]),
                scenario = scenario, sharedRead = readPageData, collections = reads,
                observedSdk = sdk.failedMethod.takeIf { privateTest == null },
                observedCode = sdk.failure.takeIf { privateTest == null })
        }
        return ToolRun(candidate.index.id, toolId, results, simulated = synthetic != null,
            inputSchemaKey = if (privateTest == null && results.any { !it.passed }) tool.schemaKey() else null)
    }
}
