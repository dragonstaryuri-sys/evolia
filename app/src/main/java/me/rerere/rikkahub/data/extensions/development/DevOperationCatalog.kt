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
        WRITE to listOf(Form(edit + "content", listOf("append"))),
        PATCH to listOf(Form(edit + listOf("old", "new"))),
        COPY to listOf(Form(edit + "to")),
        MOVE to listOf(Form(edit + "to")),
        DELETE to listOf(Form(edit)),
        ASSET to listOf(Form(edit + "source_ref")),
        CHECK to listOf(Form(draft + "rev", listOf("cursor"))),
        TEST to listOf(Form(draft + listOf("rev", "tool_id", "cases"), listOf("steps", "access", "synthetic", "suite_id")),
            Form(draft + listOf("rev", "steps"), listOf("suite_id")),
            Form(draft + listOf("rev", "rerun_id")), Form(draft + listOf("rev", "suites"))),
        REPORT to listOf(Form(draft + "run_id", listOf("cursor"))),
        PREVIEW to listOf(Form(draft + "rev")),
        INSTALL to listOf(Form(draft + listOf("rev", "candidate_id"), listOf("retire_suites", "exemptions")),
            Form(draft + listOf("rev", "candidate_id", "review_ref"))),
    )
    private val workspaceUsage = forms.mapValues { (op, options) -> options.joinToString(" or ") { it.usage(op) } }
    // Only name host-defined argument keys in diagnostics, never arbitrary user keys.
    private val argumentNames = forms.values.flatten().flatMap { it.required + it.optional }.toSet()
    internal fun signatures(runtime: Boolean) =
        "New: open(type,name) tool=standalone, mini_app=page + optional tools. " +
        "Edit: discover then open(app_id). Resume: status(draft). " +
        "read(draft,path),write(draft,rev,path,content,append?) serial 8KiB,check" +
        (if (runtime) ",test(draft,rev,suites[]),preview,request_install" else "") +
        ". Use the returned integer rev, e.g. {\"op\":\"check\",\"args\":{\"draft\":\"d1\",\"rev\":1}}. " +
        "Index {\"op\":\"help\",\"args\":{\"topic\":\"help\"}} Batch only missing topics in one help(topics[],brief:true), max 8."

    private fun topics(workspace: Boolean, runtime: Boolean) = if (workspace) setOf("protocol", HELP) +
        forms.keys.filter { runtime || it !in runtimeOps } + DevSdkHelp.topics.keys.filter { runtime || it != "mixed" }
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
        if (op.content != HELP) {
            val error = if (!runtime && op.content == STATUS && "app_id" in args) invalid("args")
                else validateWorkspace(op.content, args) ?: return null
            return buildJsonObject {
                for ((key, value) in error) if (key != "case_path") put(key, value)
                (error["case_path"] as? JsonPrimitive)?.let { path ->
                    val index = (error["suite_number"] as? JsonPrimitive)?.content?.toInt()
                    val prefix = if (index == null) "/args" else "/args/suites/${index - 1}"
                    put("pointer", prefix + path.content)
                }
                put("op", op.content)
                val field = ((error["suite_field"] ?: error["field"]) as? JsonPrimitive)?.content
                val batch = op.content == TEST && error["field"] == JsonPrimitive("suites")
                put("usage", if (batch) "test(draft,rev,suites)" else usageFor(op.content, runtime))
                val mixed = error["reason"] == JsonPrimitive("MIXED_REQUIRES_ONE_CASE")
                put("example", if (batch) batchExample(field, mixed) else example(op.content, field, mixed))
                if (op.content == TEST) put("test_forms", buildJsonObject {
                    put("page", "steps[1..24] including assert(selector,equals:string), count alone is insufficient")
                    put("tool", "tool_id + cases[1..8], each starts with empty storage")
                    put("mixed", "page steps with assert + tool_id + exactly 1 case, same temporary storage")
                    put("batch", "suites[1..6] of offline page, tool, mixed or {rerun_id}. No nested draft/rev/access/synthetic.")
                })
                if (error["reason"] == JsonPrimitive("UNEXPECTED_FIELD")) {
                    put("hint", "Remove this extra field. See usage for accepted fields.")
                } else if (field == "range") {
                    put("expected", buildJsonObject { put("range", sampleRange) })
                    put("hint", DevSdkHelp.limits.getValue(READ))
                } else if (field == "suite_id") {
                    put("hint", "Omit suite_id for new tests. Only reuse an exact failed suite_id from status(draft) when correcting that suite.")
                } else if (field == "steps") {
                    put("hint", "1-24 steps. Require assert(selector,equals:string) even with count(collection,equals:integer). input/select use string value. See help(topic=test).")
                } else if (field == "cases") {
                    put("hint", "1-8 {input,expect} pairs, exactly one with steps. Expect {path?,equals} or {code}. " +
                        "Codes: " + DraftToolTests.errorCodes.joinToString(","))
                } else if (field == "rerun_id") {
                    put("hint", "Use an original rerunnable run_id from this chat, or provide fresh cases or steps.")
                } else when (op.content) {
                    STATUS, LIST -> put("hint", routeHint(runtime))
                    INSTALL -> put("hint", DevSdkHelp.exemptions + "Use retire_suites only for obsolete failures. No approval flags.")
                    TEST -> put("hint", "Use draft,rev and tool_id+cases or steps. Offline suites:[{tool_id,cases},{steps},{rerun_id}] max 6. No nested draft/rev, access or synthetic. New tests omit suite_id. See help(topic=test,brief=true).")
                    OPEN, PATCH -> put("hint", DevSdkHelp.limits.getValue(op.content))
                    else -> Unit
                }
            }
        }
        if (args.keys.any { it !in setOf("topic", "topics", "api_version", "brief") }) return invalid("args")
        if ("brief" in args && (!workspace || args["brief"] !in listOf(JsonPrimitive(true), JsonPrimitive(false)))) {
            return invalid("brief")
        }
        if ("api_version" in args && args["api_version"] != JsonPrimitive(VERSION)) return invalid("api_version")
        val supported = topics(workspace, runtime)
        fun helpError(field: String, reason: String, index: Int? = null) = buildJsonObject {
            invalid(field).forEach { (key, value) -> put(key, value) }
            put("op", HELP)
            put("reason", reason)
            if (index != null) put("index", index)
            put("supported", JsonArray(supported.map(::JsonPrimitive)))
            put("max_topics", MAX_TOPICS)
            put("example", buildJsonObject {
                put("op", HELP)
                put("args", buildJsonObject { put("topic", HELP) })
            })
        }
        if (("topic" in args) == ("topics" in args)) return helpError("topic", "CHOOSE_TOPIC_OR_TOPICS")
        val requested = requestedTopics(args) ?: return helpError("topics", "EXPECTED_ARRAY")
        if (requested.size !in 1..MAX_TOPICS) return helpError("topics", "TOPIC_COUNT")
        val seen = mutableSetOf<String>()
        for ((index, value) in requested.withIndex()) {
            if (value !is JsonPrimitive || !value.isString || value.content !in supported) {
                return helpError(if ("topic" in args) "topic" else "topics", "UNKNOWN_TOPIC", index)
            }
            if (!seen.add(value.content)) return helpError("topics", "DUPLICATE_TOPIC", index)
        }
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

    private fun invalidTest(field: String, reason: String, number: Int? = null) = buildJsonObject {
        invalid(field).forEach { (key, value) -> put(key, value) }
        put("started", false)
        put("reason", reason)
        if (number != null) put(if (field == "steps") "step_number" else "case_number", number)
    }

    internal val suiteKeys = setOf("steps", "tool_id", "cases", "suite_id", "rerun_id")

    private fun validateWorkspace(op: String, args: JsonObject): JsonObject? {
        val options = forms.getValue(op)
        if (options.none { it.accepts(args) }) {
            val extra = args.keys.firstOrNull { key ->
                key in argumentNames && options.none { key in it.required || key in it.optional }
            }
            return if (extra == null) invalid("args") else invalid(extra, "UNEXPECTED_FIELD")
        }
        fun positive(value: JsonElement?): Long? {
            val primitive = value as? JsonPrimitive ?: return null
            return primitive.longOrNull?.takeIf { !primitive.isString && it > 0 && it.toString() == primitive.content }
        }
        for ((field, value) in args) {
            if (field == "suites") {
                if (value !is JsonArray || value.size !in 1..6) return invalid(field)
                for ((index, item) in value.withIndex()) {
                    // Report the first bad group without reflecting unknown keys or private input.
                    val error = if (item !is JsonObject || item.keys.any { it !in suiteKeys }) invalid("args")
                    else validateWorkspace(TEST, JsonObject(item + mapOf(
                        "draft" to args.getValue("draft"), "rev" to args.getValue("rev"),
                    ))) ?: continue
                    val key = error.getValue("field")
                    if (key == JsonPrimitive("draft") || key == JsonPrimitive("rev")) return error
                    return buildJsonObject {
                        invalid(field).forEach { (k, v) -> put(k, v) }
                        put("suite_number", index + 1)
                        put("suite_field", key)
                        for (name in listOf("reason", "step_number", "case_number", "case_path", "allowed_codes")) {
                            error[name]?.let { put(name, it) }
                        }
                        put("started", false)
                    }
                }
                continue
            }
            if (field == "append") {
                if (value !in listOf(JsonPrimitive(true), JsonPrimitive(false))) return invalid(field)
                if (value == JsonPrimitive(true) && (args["path"] == JsonPrimitive("manifest.json") ||
                        args["content"] == JsonPrimitive(""))) return invalid(field)
                continue
            }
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
                if (value !is JsonArray) return invalidTest(field, "EXPECTED_ARRAY")
                DraftPageTests.issue(value)?.let { return invalidTest(field, it.reason, it.number) }
                continue
            }
            if (field == "cases") {
                if (value !is JsonArray) return invalidTest(field, "EXPECTED_ARRAY")
                if ("steps" in args && value.size != 1) return invalidTest(field, "MIXED_REQUIRES_ONE_CASE")
                if (value.size !in 1..8) return invalidTest(field, "CASE_COUNT")
                for ((index, item) in value.withIndex()) {
                    val issue = DraftToolTests.caseIssue(item) ?: continue
                    return buildJsonObject {
                        invalidTest(field, "INVALID_TOOL_CASE", index + 1).forEach { (key, v) -> put(key, v) }
                        put("case_path", "/cases/$index$issue")
                        if (issue == "/expect/code") {
                            put("allowed_codes", JsonArray(DraftToolTests.errorCodes.map(::JsonPrimitive)))
                        }
                    }
                }
                continue
            }
            if (field == "rev") {
                if (positive(value) == null) return invalid(field, INTEGER)
                continue
            }
            if (field == "range") {
                val range = value as? JsonObject ?: return invalid(field, "EXPECTED_LINE_RANGE")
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
                "run_id", "request_id", "rerun_id" -> text.matches(Regex("[a-f0-9-]{36}"))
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

    // Expanded test help is one self-contained schema. Avoid repeating the entire action
    // vocabulary for standalone tests, mixed tests and every batch variant.
    private val testDefinitions by lazy { JsonObject(mapOf(
        "steps" to Json.parseToJsonElement(
            """{"type":"array","minItems":1,"maxItems":24,"contains":{"properties":{"action":{"const":"assert"}}},"items":{"oneOf":[
                {"type":"object","required":["action","selector"],"properties":{"action":{"enum":["wait","click","read"]},"selector":{"type":"string"}},"additionalProperties":false},
                {"type":"object","required":["action","selector","value"],"properties":{"action":{"enum":["input","select"]},"selector":{"type":"string"},"value":{"type":"string"}},"additionalProperties":false},
                {"type":"object","required":["action","selector","equals"],"properties":{"action":{"const":"assert"},"selector":{"type":"string"},"equals":{"type":"string"}},"additionalProperties":false},
                {"type":"object","required":["action","collection","equals"],"properties":{"action":{"const":"count"},"collection":{"type":"string"},"equals":{"type":"integer","minimum":0,"maximum":10000}},"additionalProperties":false},
                {"type":"object","required":["action","title","message","confirm"],"properties":{"action":{"const":"dialog"},"title":{"type":"string","maxLength":256},"message":{"type":"string","maxLength":256},"confirm":{"type":"boolean"}},"additionalProperties":false},
                {"type":"object","required":["action"],"properties":{"action":{"const":"reload"}},"additionalProperties":false},
                {"type":"object","required":["action","equals"],"properties":{"action":{"const":"close"},"equals":{"const":true}},"additionalProperties":false}
            ]}}"""
        ),
        "cases" to Json.parseToJsonElement(
            """{"type":"array","minItems":1,"maxItems":8,"items":{"type":"object","required":["input","expect"],"properties":{"input":{"type":"object"},"expect":{"type":"object","oneOf":[{"required":["equals"],"properties":{"equals":{},"path":{"type":"string","maxLength":160}},"additionalProperties":false},{"required":["code"],"properties":{"code":{"type":"string","enum":${JsonArray(DraftToolTests.errorCodes.map(::JsonPrimitive))}}},"additionalProperties":false}]}},"additionalProperties":false}}"""
        ),
    )) }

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
            if (topic == TEST && "steps" in form.optional && "access" !in form.optional) {
                put("if", Json.parseToJsonElement("""{"required":["steps"]}"""))
                put("then", Json.parseToJsonElement("""{"properties":{"cases":{"maxItems":1}}}"""))
            }
            put("properties", buildJsonObject {
                for (field in form.required + form.optional) {
                    val schema = when (field) {
                        "rev" -> positive
                        "append" -> buildJsonObject { put("type", "boolean") }
                        "suites" -> buildJsonObject {
                            put("type", "array")
                            put("minItems", 1)
                            put("maxItems", 6)
                            put("items", buildJsonObject {
                                put("oneOf", JsonArray(forms.getValue(TEST).filter { "suites" !in it.required }.map {
                                    shape(Form(it.required.filter(suiteKeys::contains), it.optional.filter(suiteKeys::contains)))
                                }))
                            })
                        }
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
                        "steps", "cases" -> buildJsonObject { put("\$ref", "#/\$defs/$field") }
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
        return variants.singleOrNull() ?: buildJsonObject {
            if (topic == TEST) put("\$defs", testDefinitions)
            put("oneOf", JsonArray(variants))
        }
    }

    private fun usageFor(topic: String, runtime: Boolean) =
        if (topic == STATUS && !runtime) forms.getValue(STATUS)
            .filterNot { "app_id" in it.required }.joinToString(" or ") { it.usage(STATUS) }
        else workspaceUsage[topic] ?: DevSdkHelp.topics[topic]?.usage ?: usage

    internal fun routeHint(runtime: Boolean) =
        "Find targets: discover({}); edit installed: open(app_id); files: list(draft); " +
        "progress and approvals: status(draft); takeover only: status(request_id)." +
        if (runtime) " status(app_id,version) is export only." else ""

    private val sampleRange = buildJsonObject { put("start", 1); put("end", 20) }

    private fun batchExample(field: String?, mixed: Boolean): JsonObject {
        val single = example(TEST, field, mixed).getValue("args") as JsonObject
        val group = if (field == "rerun_id") buildJsonObject {
            put("rerun_id", "00000000-0000-0000-0000-000000000000")
        } else JsonObject(single - "draft" - "rev")
        return buildJsonObject {
            put("op", TEST)
            put("args", buildJsonObject {
                put("draft", single.getValue("draft"))
                put("rev", single.getValue("rev"))
                put("suites", JsonArray(listOf(group)))
            })
        }
    }

    private fun example(topic: String, errorField: String? = null, mixed: Boolean = false) = buildJsonObject {
        put("op", topic)
        put("args", buildJsonObject {
            val form = if (topic == TEST && errorField == "steps") forms.getValue(TEST).single { "steps" in it.required }
                else forms.getValue(topic).first()
            if (topic == READ) put("range", sampleRange)
            val required = if (mixed) form.required + "steps" else form.required
            for (field in required) {
                when (field) {
                    "rev" -> put(field, 1)
                    "steps" -> put(field, Json.parseToJsonElement(
                        """[{"action":"click","selector":"#add"},{"action":"assert","selector":"#count","equals":"1"}]"""
                    ))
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
                    put("usage", usageFor(topic, runtime))
                    if (name == JsonPrimitive("protocol")) {
                        put("properties", schema.properties)
                        put("required", JsonArray(schema.required.orEmpty().map { JsonPrimitive(it) }))
                    } else if (topic in DevSdkHelp.topics) {
                        put("example", DevSdkHelp.topics.getValue(topic).example)
                    } else if (topic in workspaceUsage) {
                        put("example", example(topic))
                        if (args["brief"] != JsonPrimitive(true)) put("args_schema", arguments(topic, runtime))
                        DevSdkHelp.limits[topic]?.let { put("limits", it) }
                        if (topic == READ || topic == WRITE || topic == PATCH) put("max_utf8_bytes", WorkspaceService.AGENT_TEXT_BYTES)
                        if (topic == OPEN) put("templates", buildJsonObject {
                            ExtensionTemplates.TEMPLATES.forEach { put(it.id, it.type) }
                        })
                    } else {
                        put("supported", JsonArray(topics(workspace, runtime).map { JsonPrimitive(it) }))
                        put("max_topics", MAX_TOPICS)
                        if (workspace) put("brief", "Use brief:true for examples without full schemas.")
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
