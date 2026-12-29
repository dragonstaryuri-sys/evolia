package me.rerere.rikkahub.data.extensions.runtime

import kotlinx.serialization.json.*
import me.rerere.rikkahub.common.JsonInstant
import me.rerere.rikkahub.data.extensions.*

internal interface DraftPageEngine {
    fun resumePreview(candidate: String): Boolean = false

    suspend fun run(
        candidate: FrozenCandidate, entry: String, steps: JsonArray, sdk: ScriptSdk,
        count: suspend (String) -> Int, authorize: () -> Unit,
    ): List<CaseResult>
}

/** A bridge event may precede the asynchronous WebView callback for its triggering click. The host
 * accepts only the immediately following scripted decisions, once and in order. */
internal class DraftPageSignals(private val steps: JsonArray) {
    private val observed = mutableMapOf<Int, Boolean>()
    private var current = -1
    fun begin(index: Int) { current = index }
    fun value(index: Int): Boolean? = observed[index]

    fun match(action: String, params: JsonObject): Boolean? {
        val expected = JsonPrimitive(action)
        var index = current
        val active = steps.getOrNull(index)?.jsonObject?.get("action")?.jsonPrimitive?.content
        if (active != "dialog" && active != "close") index++
        while (index in observed) index++
        val step = steps.getOrNull(index)?.jsonObject ?: return null
        if (step["action"] != expected) return null
        val value = when (action) {
            "dialog" -> {
                if (step["title"] != params["title"] || step["message"] != params["message"]) return null
                step.getValue("confirm").jsonPrimitive.boolean
            }
            "close" -> if (params.isEmpty()) true else return null
            else -> return null
        }
        observed[index] = value
        return value
    }
}

internal object DraftPageTests {
    private val fields = mapOf(
        "wait" to setOf("action", "selector"),
        "click" to setOf("action", "selector"),
        "input" to setOf("action", "selector", "value"),
        "select" to setOf("action", "selector", "value"),
        "read" to setOf("action", "selector"),
        "assert" to setOf("action", "selector", "equals"),
        "count" to setOf("action", "collection", "equals"),
        "reload" to setOf("action"),
        "dialog" to setOf("action", "title", "message", "confirm"),
        "close" to setOf("action", "equals"),
    )

    data class Issue(val reason: String, val number: Int? = null)

    fun valid(steps: JsonArray) = issue(steps) == null

    /** Use the same strict validator for the engine and the model-facing preflight.
     * The reason and 1-based location never contain selectors, DOM text or unknown keys. */
    fun issue(steps: JsonArray): Issue? {
        if (steps.size !in 1..24) return Issue("STEP_COUNT")
        var assertion = false
        for ((index, step) in steps.withIndex()) {
            fun problem(reason: String) = Issue(reason, index + 1)
            if (step !is JsonObject) return problem("EXPECTED_STEP_OBJECT")
            val action = (step["action"] as? JsonPrimitive)?.content ?: return problem("EXPECTED_ACTION")
            val expected = fields[action] ?: return problem("UNSUPPORTED_ACTION")
            if (expected != step.keys) return problem("STEP_FIELDS")
            if (action == "reload" && (index == 0 || steps.drop(index + 1).none {
                    (it as? JsonObject)?.get("action") == JsonPrimitive("assert")
                })) return problem("RELOAD_REQUIRES_PRIOR_STEP_AND_LATER_ASSERT")
            for ((name, v) in step) {
                if (v !is JsonPrimitive) return problem("EXPECTED_SCALAR")
                if (action == "dialog" && name == "confirm") {
                    if (v.isString || v.booleanOrNull == null) return problem("CONFIRM_REQUIRES_BOOLEAN")
                } else if (action == "close" && name == "equals") {
                    if (index != steps.lastIndex || v != JsonPrimitive(true)) return problem("CLOSE_LAST_AND_TRUE")
                } else if (action == "count" && name == "equals") {
                    if (v.isString || v.intOrNull !in 0..10_000) return problem("COUNT_REQUIRES_INTEGER")
                } else {
                    if (!v.isString) return problem("STEP_REQUIRES_STRING")
                    if (v.content.length > (if (name == "value") 1024 else 256)) return problem("STEP_TEXT_LIMIT")
                    if ((name == "collection" || name == "selector") && v.content.isBlank()) {
                        return problem("EMPTY_STEP_TARGET")
                    }
                }
            }
            if (action == "assert") assertion = true
        }
        return if (assertion) null else Issue("DOM_ASSERT_REQUIRED")
    }

    // One private set per document. Do not modify controls or use caller-controlled selector
    // strings as identities. A script cannot remove a node from the set after a driver write.
    const val trackDriverWrites = """
        (function() {
          const written = new WeakSet();
          const add = written.add.bind(written), has = written.has.bind(written);
          Object.defineProperty(window, '__evoliaDriverWrite', {
            value: function(node, write) { if (write) add(node); return has(node); }
          });
        })();
    """

    /** Only structured values enter the fixed driver. Never accept a caller-supplied JS expression. */
    fun driver(step: JsonObject): String {
        val data = step.toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")
        return """
            (function(s) {
              try {
                const e = document.querySelector(s.selector);
                if (!e) return {wait:true};
                if (['input','select','click'].includes(s.action)) {
                  const css = getComputedStyle(e);
                  if (!e.getClientRects().length || css.visibility !== 'visible' ||
                      css.pointerEvents === 'none' || e.matches(':disabled')) return {wait:true};
                }
                if (s.action === 'click') {
                  e.click();
                } else if (s.action === 'input' || s.action === 'select') {
                  if (s.action === 'select' ? e.tagName !== 'SELECT' :
                      !['INPUT','TEXTAREA'].includes(e.tagName) || e.type === 'file') return {error:true};
                  if (e.disabled || e.readOnly) return {wait:true};
                  window.__evoliaDriverWrite(e, true);
                  e.value = s.value;
                  if (e.value !== s.value) return {error:true};
                  e.dispatchEvent(new Event('input',{bubbles:true}));
                  e.dispatchEvent(new Event('change',{bubbles:true}));
                }
                const v = s.action === 'read' || s.action === 'assert' ?
                  String('value' in e ? e.value : e.textContent).trim() : '';
                if (v.length > 512) return {error:true};
                if (s.action === 'assert') {
                  const controls = 'button, a[href], input:not([type="hidden"]), select, textarea,' +
                    ' [role="button"], [onclick], [contenteditable="true"], summary';
                  return {value:v, readOnly:!document.querySelector(controls),
                          independent:!window.__evoliaDriverWrite(e, false)};
                }
                return {value:v};
              } catch (_) { return {error:true}; }
            })($data)
        """.trimIndent()
    }

    fun failed(code: String, step: Int = 0, actual: String? = null) =
        CaseResult(false, step > 0, code, actual?.take(256), (actual?.length ?: 0) > 256,
            "frontend:$step", "")

    /** An empty driver is reserved for an explicit host gesture. It cannot create test evidence. */
    suspend fun preview(candidate: FrozenCandidate, engine: DraftPageEngine, authorize: () -> Unit) {
        val manifest = JsonInstant.decodeFromString<ExtensionManifest>(checkNotNull(candidate.text("manifest.json")))
        val entry = manifest.frontend?.entry ?: throw WorkspaceException(WorkspaceError.NOT_FOUND)
        val storage = InMemoryMiniAppStorage(ManifestValidator.resolveCollections(manifest) {
            candidate.text(it)?.let { raw -> JsonInstant.parseToJsonElement(raw).jsonObject }
        })
        val sdk = DraftCapabilities(manifest.appId, manifest.permissions.toSet() - ExtensionPermissions.NETWORK_REQUEST,
            storage, authorize)
        val errors = engine.run(candidate, entry, JsonArray(emptyList()), sdk::invoke, { 0 }, authorize)
        authorize()
        workspaceCheck(errors.isEmpty(), WorkspaceError.RUNTIME_UNAVAILABLE)
    }

    suspend fun run(
        candidate: FrozenCandidate, steps: JsonArray, engine: DraftPageEngine, authorize: () -> Unit,
        toolId: String?, cases: JsonArray?, script: DraftScriptEngine,
    ): ToolRun {
        require(valid(steps))
        val manifest = JsonInstant.decodeFromString<ExtensionManifest>(checkNotNull(candidate.text("manifest.json")))
        val entry = manifest.frontend?.entry ?: throw WorkspaceException(WorkspaceError.NOT_FOUND)
        val collections = ManifestValidator.resolveCollections(manifest) {
            candidate.text(it)?.let { raw -> JsonInstant.parseToJsonElement(raw).jsonObject }
        }
        val storage = InMemoryMiniAppStorage(collections)
        val sdk = DraftCapabilities(manifest.appId, manifest.permissions.toSet(), storage, authorize)
        val writes = mutableSetOf<String>()
        val operations: ScriptSdk = { method, params ->
            sdk.invoke(method, params).also { reply ->
                if (method in setOf("__evoliaStorageInsert", "__evoliaStorageUpdate") &&
                    reply["ok"] == JsonPrimitive(true) && reply["value"] != JsonPrimitive(false)) {
                    params["collection"]?.let { writes += workspaceKey(it.toString()) }
                }
            }
        }
        val results = engine.run(candidate, entry, steps, operations, { name ->
            storage.list(manifest.appId, name, 1, 1).total
        }, authorize)
        authorize()
        val page = results.mapIndexed { i, result ->
            val step = steps.getOrNull(i)?.jsonObject
            val action = step?.get("action")?.jsonPrimitive?.content.orEmpty()
            result.copy(
                action = action,
                collections = if (action == "assert") writes else emptySet(),
                expected = testSummary((step?.get("equals") ?: step?.get("confirm"))?.jsonPrimitive?.content),
                expectedShape = if (result.passed) null else expectedShape(step?.get("equals") ?: step?.get("confirm")),
                actual = result.actual.takeUnless { sdk.external },
                scenario = if (result.scenario == "interaction" && action in setOf("count", "assert") &&
                    (0 until i).any { j ->
                        steps[j].jsonObject["action"]?.jsonPrimitive?.content in setOf("input", "click", "select")
                    }) "interaction" else if (action == "assert") "assertion" else null,
            )
        }
        val run = ToolRun(candidate.index.id, toolId.orEmpty(), page, frontend = true,
            simulated = steps.any { it.jsonObject["action"] == JsonPrimitive("dialog") })
        if (toolId == null || page.isEmpty() || page.any { !it.passed || !it.executed }) return run
        require(cases != null && cases.size == 1)
        val tool = DraftToolTests.run(candidate, toolId, cases, script, storage, authorize)
        return run.copy(inputSchemaKey = tool.inputSchemaKey,
            cases = page + if (sdk.external) tool.cases.map { it.copy(actual = null) } else tool.cases)
    }
}
