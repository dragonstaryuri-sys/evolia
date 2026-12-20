package me.rerere.rikkahub.data.extensions.development

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.longOrNull
import me.rerere.rikkahub.data.extensions.ExtensionConstants
import me.rerere.rikkahub.data.extensions.ExtensionTemplates
import me.rerere.rikkahub.data.extensions.runtime.DraftToolTests
import me.rerere.rikkahub.data.extensions.runtime.DraftTestAccess
import me.rerere.rikkahub.data.extensions.runtime.DraftPageTests
import me.rerere.rikkahub.data.extensions.WorkspaceService
import me.rerere.ai.core.InputSchema

internal enum class DevError { DENIED, NOT_AVAILABLE, INVALID_ARGUMENTS, UNKNOWN_OP, LOOP_BLOCKED }

internal fun devError(code: DevError, field: String? = null) = buildJsonObject {
    put("status", "error")
    put("code", code.name)
    if (field != null) put("field", field)
    if (code == DevError.INVALID_ARGUMENTS || code == DevError.UNKNOWN_OP) {
        put("usage", DevOperationCatalog.usage)
    }
}

/** Only implemented actions belong here. Protocol identifiers are for the model, not UI copy. */
object DevOperationCatalog {
    const val HELP = "help"
    const val compactHelp = "help(topic|topics[])"
    const val usage = "help(topic|topics[],api_version?)"
    private const val VERSION = 1
    private const val MAX_TOPICS = 8
    const val DISCOVER = "discover"
    const val OPEN = "open"
    const val STATUS = "status"
    const val READ = "read"
    const val WRITE = "write"
    const val LIST = "list"
    const val SEARCH = "search"
    const val PATCH = "patch"
    const val COPY = "copy"
    const val MOVE = "move"
    const val DELETE = "delete"
    const val ASSET = "asset"
    const val CHECK = "check"
    const val TEST = "test"
    const val REPORT = "report"
    const val PREVIEW = "preview"
    const val INSTALL = "request_install"
    const val EXPORT = "request_export"
    private val runtimeOps = setOf(TEST, REPORT, PREVIEW, INSTALL, EXPORT)
    private data class Form(val required: List<String>, val optional: List<String> = emptyList()) {
        fun accepts(args: JsonObject) = required.all { it in args } && args.keys.all { it in required || it in optional }
        fun usage(op: String) = op + (required + optional.map { "$it?" }).joinToString(",", "(", ")")
    }

    private val draft = listOf("draft")
    private val edit = draft + listOf("rev", "path")
    private val forms = linkedMapOf(
        DISCOVER to listOf(Form(emptyList(), listOf("name", "cursor", "scope"))),
        OPEN to listOf(Form(listOf("type", "name"), listOf("template")),
            Form(listOf("app_id"), listOf("version")), Form(draft)),
        STATUS to listOf(Form(draft, listOf("cursor")), Form(listOf("app_id", "version")), Form(listOf("request_id"))),
        EXPORT to listOf(Form(listOf("app_id", "version"))),
        LIST to listOf(Form(draft, listOf("path", "cursor"))),
        READ to listOf(Form(draft + "path", listOf("range", "cursor"))),
        SEARCH to listOf(Form(draft + "query", listOf("path", "cursor"))),
        WRITE to listOf(Form(edit + "content")),
        PATCH to listOf(Form(edit + listOf("old", "new"))),
        COPY to listOf(Form(edit + "to")),
        MOVE to listOf(Form(edit + "to")),
        DELETE to listOf(Form(edit)),
        ASSET to listOf(Form(edit + "source_ref")),
        CHECK to listOf(Form(draft + "rev", listOf("cursor"))),
        TEST to listOf(Form(draft + listOf("rev", "tool_id", "cases"), listOf("steps", "access", "synthetic", "suite_id")),
            Form(draft + listOf("rev", "steps"), listOf("suite_id"))),
        REPORT to listOf(Form(draft + "run_id", listOf("cursor"))),
        PREVIEW to listOf(Form(draft + "rev")),
        INSTALL to listOf(Form(draft + listOf("rev", "candidate_id"), listOf("retire_suites", "exemptions")),
            Form(draft + listOf("rev", "candidate_id", "review_ref"))),
    )
    private val workspaceUsage = forms.mapValues { (op, options) -> options.joinToString(" or ") { it.usage(op) } }
    internal fun signatures(runtime: Boolean) = listOf(OPEN, READ, WRITE, CHECK).joinToString("|") { workspaceUsage.getValue(it) } +
        "|help: " + (forms.keys - setOf(OPEN, READ, WRITE, CHECK)).filter { runtime || it !in runtimeOps }.joinToString(",")
    private fun topics(workspace: Boolean, runtime: Boolean) = if (workspace) setOf("protocol", HELP) +
        forms.keys.filter { runtime || it !in runtimeOps } + DevSdkHelp.topics.keys
        else setOf("protocol", HELP)
    val schema = InputSchema.Obj(
        properties = buildJsonObject {
            put("op", buildJsonObject { put("type", "string") })
            put("args", buildJsonObject { put("type", "object") })
        },
        required = listOf("op", "args"),
    )

    fun activityOperation(value: JsonElement?): String? =
        (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it == HELP || it in workspaceUsage }

    internal fun validate(call: JsonObject, workspace: Boolean, runtime: Boolean = false): JsonObject? {
        if (call.keys != setOf("op", "args")) return invalid("op,args")
        val op = call["op"] as? JsonPrimitive
        if (op == null || !op.isString || op.content.isBlank()) return invalid("op")
        if (op.content != HELP && (!workspace || op.content !in workspaceUsage || !runtime && op.content in runtimeOps)) {
            return devError(DevError.UNKNOWN_OP, "op")
        }
        val args = call["args"] as? JsonObject ?: return invalid("args")
        if (!runtime && op.content == STATUS && "app_id" in args) return invalid("args")
        if (op.content != HELP) {
            val error = validateWorkspace(op.content, args) ?: return null
            return buildJsonObject {
                for ((key, value) in error) put(key, value)
                put("usage", workspaceUsage.getValue(op.content))
                put("example", example(op.content))
            }
        }
        if (args.keys.any { it !in setOf("topic", "topics", "api_version") }) return invalid("args")
        if ("api_version" in args && args["api_version"] != JsonPrimitive(VERSION)) return invalid("api_version")
        if (("topic" in args) == ("topics" in args)) return invalid("topic")
        val requested = requestedTopics(args) ?: return invalid("topics")
        if (requested.size !in 1..MAX_TOPICS || requested.distinct().size != requested.size ||
            requested.any { it !is JsonPrimitive || !it.isString || it.content !in topics(workspace, runtime) }
        ) return invalid(if ("topic" in args) "topic" else "topics")
        return null
    }

    private fun requestedTopics(args: JsonObject): List<JsonElement>? =
        args["topic"]?.let { listOf(it) } ?: args["topics"] as? JsonArray

    private const val INTEGER = "integer >= 1 as an unquoted JSON number"

    /** [reason] names the expected form. It is fixed text and never echoes the rejected value. */
    private fun invalid(field: String, reason: String? = null): JsonObject {
        val error = devError(DevError.INVALID_ARGUMENTS, field)
        return if (reason == null) error else JsonObject(error + ("reason" to JsonPrimitive(reason)))
    }

    private fun validateWorkspace(op: String, args: JsonObject): JsonObject? {
        if (forms.getValue(op).none { it.accepts(args) }) return invalid("args")
        fun positive(value: JsonElement?): Long? {
            val primitive = value as? JsonPrimitive ?: return null
            return primitive.longOrNull?.takeIf { !primitive.isString && it > 0 && it.toString() == primitive.content }
        }
        for ((field, value) in args) {
            if (field == "synthetic") {
                if (value !is JsonObject || "steps" in args || "access" in args ||
                    !me.rerere.rikkahub.data.extensions.runtime.DraftFixtures.valid(value)) return invalid(field)
                continue
            }
            if (field == "retire_suites" || field == "exemptions") {
                val pattern = if (field == "retire_suites") Regex("[A-Za-z0-9_-]{43}") else
                    Regex("frontend:interaction|tool:[A-Za-z0-9_.-]+:(invalid|exception|shared)")
                if (value !is JsonArray || value.size !in 1..64 || value.size != value.distinct().size ||
                    value.any { it !is JsonPrimitive || !it.isString || !pattern.matches(it.content) }) return invalid(field)
                continue
            }
            if (field == "access") {
                if ("suite_id" in args) return invalid("suite_id")
                if (value !is JsonObject || "steps" in args || (args["cases"] as? JsonArray)?.size != 1 ||
                    runCatching { DraftTestAccess.parse(value) }.isFailure) return invalid(field)
                continue
            }
            if (field == "steps") {
                if (value !is JsonArray || !DraftPageTests.valid(value)) return invalid(field)
                continue
            }
            if (field == "cases") {
                if (value !is JsonArray || !DraftToolTests.valid(value)) return invalid(field)
                if ("steps" in args && value.size != 1) return invalid(field)
                continue
            }
            if (field == "rev") {
                if (positive(value) == null) return invalid(field, INTEGER)
                continue
            }
            if (field == "range") {
                val range = value as? JsonObject ?: return invalid(field)
                val start = positive(range["start"]) ?: return invalid(field, INTEGER)
                val end = if ("end" in range) positive(range["end"]) ?: return invalid(field, INTEGER)
                else Int.MAX_VALUE.toLong()
                if (range.keys.any { it != "start" && it != "end" } || start > end || end > Int.MAX_VALUE)
                    return invalid(field)
                continue
            }
            if (value !is JsonPrimitive || !value.isString) return invalid(field, "a JSON string")
            val text = value.content
            val valid = when (field) {
                "tool_id" -> text.matches(Regex(ExtensionConstants.TOOL_ID_REGEX))
                "suite_id", "candidate_id", "review_ref" -> text.matches(Regex("[A-Za-z0-9_-]{43}"))
                "run_id", "request_id" -> text.matches(Regex("[a-f0-9-]{36}"))
                "scope" -> text == "export"
                "draft" -> text.matches(Regex("[a-zA-Z0-9_-]{1,64}"))
                "version" -> text.matches(Regex("[a-zA-Z0-9.+_-]{1,80}"))
                "app_id" -> text.length <= 240 && text.matches(Regex(ExtensionConstants.APP_ID_REGEX))
                "type" -> text == "mini_app" || text == "tool"
                "name" -> text.isNotBlank() && text.length <= 120 && text.none { it.code < 32 }
                "template" -> ExtensionTemplates.TEMPLATES.any { it.id == text && JsonPrimitive(it.type) == args["type"] }
                "query" -> text.isNotBlank() && text.length <= 160 && '\n' !in text && '\r' !in text
                "path", "to" -> text.isNotBlank() && text.length <= 512
                "source_ref" -> text.matches(Regex("[a-f0-9-]{36}"))
                "cursor" -> text.length in 1..128
                "old" -> text.isNotEmpty()
                "new", "content" -> true
                else -> false
            }
            if (!valid || '\u0000' in text || text.encodeToByteArray().decodeToString() != text) return invalid(field)
        }
        return null
    }

    /** Expanded schemas are returned on demand, never placed in the persistent tool declaration. */
    private fun arguments(topic: String, runtime: Boolean): JsonObject {
        val positive = buildJsonObject { put("type", "integer"); put("minimum", 1) }
        fun shape(form: Form): JsonObject = buildJsonObject {
            put("type", "object")
            put("additionalProperties", false)
            put("required", JsonArray(form.required.map { JsonPrimitive(it) }))
            if (topic == TEST && "access" in form.optional) put("allOf", Json.parseToJsonElement(
                """[{"if":{"required":["access"]},"then":{"not":{"anyOf":[{"required":["steps"]},{"required":["synthetic"]},{"required":["suite_id"]}]},"properties":{"cases":{"maxItems":1}}}},{"if":{"required":["steps"]},"then":{"not":{"required":["synthetic"]},"properties":{"cases":{"maxItems":1}}}}]"""
            ))
            put("properties", buildJsonObject {
                for (field in form.required + form.optional) {
                    val schema = when (field) {
                        "rev" -> positive
                        "scope" -> buildJsonObject { put("const", "export") }
                        "retire_suites", "exemptions" -> Json.parseToJsonElement(
                            """{"type":"array","minItems":1,"maxItems":64,"uniqueItems":true,"items":{"type":"string"}}"""
                        )
                        "synthetic" -> Json.parseToJsonElement(
                            """{"type":"object","required":["url","status","body"],"properties":{"url":{"type":"string"},"method":{"enum":["GET","HEAD","POST","PUT","DELETE"]},"status":{"type":"integer","minimum":100,"maximum":599},"body":{"type":"object"}},"additionalProperties":false}"""
                        )
                        "access" -> Json.parseToJsonElement(
                            """{"type":"object","required":["purpose"],"additionalProperties":false,"properties":{"purpose":{"type":"string"},"collection":{"type":"string"},"fields":{"type":"array","items":{"type":"string"}},"url":{"type":"string"},"response_fields":{"type":"array","items":{"type":"string"}}}}"""
                        )
                        "steps" -> Json.parseToJsonElement(
                            """{"type":"array","minItems":1,"maxItems":24,"items":{"oneOf":[
                                {"type":"object","required":["action","selector"],"properties":{"action":{"enum":["wait","click","read"]},"selector":{"type":"string"}},"additionalProperties":false},
                                {"type":"object","required":["action","selector","value"],"properties":{"action":{"enum":["input","select"]},"selector":{"type":"string"},"value":{"type":"string"}},"additionalProperties":false},
                                {"type":"object","required":["action","selector","equals"],"properties":{"action":{"const":"assert"},"selector":{"type":"string"},"equals":{"type":"string"}},"additionalProperties":false},
                                {"type":"object","required":["action","collection","equals"],"properties":{"action":{"const":"count"},"collection":{"type":"string"},"equals":{"type":"integer","minimum":0,"maximum":10000}},"additionalProperties":false},
                                {"type":"object","required":["action","title","message","confirm"],"properties":{"action":{"const":"dialog"},"title":{"type":"string","maxLength":256},"message":{"type":"string","maxLength":256},"confirm":{"type":"boolean"}},"additionalProperties":false},
                                {"type":"object","required":["action"],"properties":{"action":{"const":"reload"}},"additionalProperties":false},
                                {"type":"object","required":["action","equals"],"properties":{"action":{"const":"close"},"equals":{"const":true}},"additionalProperties":false}
                            ]}}"""
                        )
                        "cases" -> Json.parseToJsonElement(
                            """{"type":"array","minItems":1,"maxItems":8,"items":{"type":"object","required":["input","expect"],"properties":{"input":{"type":"object"},"expect":{"type":"object","oneOf":[{"required":["equals"],"properties":{"equals":{},"path":{"type":"string","maxLength":160}},"additionalProperties":false},{"required":["code"],"properties":{"code":{"type":"string","enum":${JsonArray(DraftToolTests.errorCodes.map(::JsonPrimitive))}}},"additionalProperties":false}]}},"additionalProperties":false}}"""
                        )
                        "range" -> buildJsonObject {
                            put("type", "object")
                            put("required", JsonArray(listOf(JsonPrimitive("start"))))
                            put("additionalProperties", false)
                            put("properties", JsonObject(mapOf("start" to positive, "end" to positive)))
                        }
                        else -> buildJsonObject {
                            put("type", "string")
                            if (field == "type") put("enum", JsonArray(listOf(JsonPrimitive("mini_app"), JsonPrimitive("tool"))))
                        }
                    }
                    put(field, schema)
                }
            })
        }
        val variants = forms.getValue(topic).filter { topic != STATUS || runtime || "app_id" !in it.required }.map(::shape)
        return variants.singleOrNull() ?: buildJsonObject { put("oneOf", JsonArray(variants)) }
    }

    private fun example(topic: String) = buildJsonObject {
        put("op", topic)
        put("args", buildJsonObject {
            for (field in forms.getValue(topic).first().required) {
                when (field) {
                    "rev" -> put(field, 1)
                    "tool_id" -> put(field, "total")
                    "run_id" -> put(field, "00000000-0000-0000-0000-000000000000")
                    "cases" -> put(field, Json.parseToJsonElement(
                        """[{"input":{"amount":42},"expect":{"path":"total","equals":42}}]"""
                    ))
                    "name" -> put(field, "Budget")
                    "type" -> put(field, "mini_app")
                    "candidate_id" -> put(field, "a".repeat(43))
                    "version" -> put(field, "1.0.0")
                    "app_id" -> put(field, "app_example")
                    "draft" -> put(field, "d1")
                    "query", "old" -> put(field, "Budget")
                    "path" -> put(field, if (topic == ASSET) "web/logo.png" else "README.md")
                    "content", "new" -> put(field, "Budget 2")
                    "to" -> put(field, "notes.md")
                    "source_ref" -> put(field, "00000000-0000-0000-0000-000000000000")
                }
            }
        })
    }

    internal fun help(args: JsonObject, workspace: Boolean, runtime: Boolean = false) = buildJsonObject {
        put("status", "ok")
        put("api_version", VERSION)
        put("topics", buildJsonArray {
            for (name in checkNotNull(requestedTopics(args))) {
                add(buildJsonObject {
                    put("topic", name)
                    val topic = (name as JsonPrimitive).content
                    put("usage", if (topic == STATUS && !runtime) forms.getValue(STATUS)
                        .filterNot { "app_id" in it.required }.joinToString(" or ") { it.usage(STATUS) }
                        else workspaceUsage[topic] ?: DevSdkHelp.topics[topic]?.usage ?: usage)
                    if (name == JsonPrimitive("protocol")) {
                        put("properties", schema.properties)
                        put("required", JsonArray(schema.required.orEmpty().map { JsonPrimitive(it) }))
                    } else if (topic in DevSdkHelp.topics) {
                        put("example", DevSdkHelp.topics.getValue(topic).example)
                    } else if (topic in workspaceUsage) {
                        put("example", example(topic))
                        put("args_schema", arguments(topic, runtime))
                        DevSdkHelp.limits[topic]?.let { put("limits", it) }
                        if (topic == READ || topic == WRITE || topic == PATCH) put("max_utf8_bytes", WorkspaceService.AGENT_TEXT_BYTES)
                        if (topic == OPEN) put("templates", buildJsonObject {
                            ExtensionTemplates.TEMPLATES.forEach { put(it.id, it.type) }
                        })
                    } else {
                        put("supported", JsonArray(topics(workspace, runtime).map { JsonPrimitive(it) }))
                        put("max_topics", MAX_TOPICS)
                        put("example", buildJsonObject {
                            put("op", HELP)
                            put("args", buildJsonObject { put("topic", "protocol") })
                        })
                    }
                })
            }
        })
    }
}

/**
 * Bound the input before parsing. Every object member contributes one unquoted colon.
 * Kotlinx JSON collapses duplicate keys (including escaped equivalents), so compare the
 * original member count with the parsed tree. No argument repair is allowed on this path.
 */
internal fun parseDevArguments(raw: String): JsonObject? {
    if (raw.length !in 1..16_384) return null
    var quoted = false
    var escaped = false
    var depth = 0
    var members = 0
    for (c in raw) {
        if (quoted) {
            if (c < ' ') return null
            when {
                escaped -> escaped = false
                c == '\\' -> escaped = true
                c == '"' -> quoted = false
            }
        } else when (c) {
            '"' -> quoted = true
            '{', '[' -> if (++depth > 16) return null
            '}', ']' -> if (--depth < 0) return null
            ':' -> members++
        }
    }
    if (quoted || depth != 0) return null
    val parsed = try {
        Json.parseToJsonElement(raw) as? JsonObject ?: return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    fun count(value: JsonElement): Int = when (value) {
        is JsonObject -> value.size + value.values.sumOf(::count)
        is JsonArray -> value.sumOf(::count)
        else -> 0
    }
    return parsed.takeIf { count(it) == members }
}
