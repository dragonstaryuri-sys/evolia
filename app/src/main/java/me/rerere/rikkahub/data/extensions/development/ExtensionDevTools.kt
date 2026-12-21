package me.rerere.rikkahub.data.extensions.development

import java.util.concurrent.atomic.AtomicBoolean
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.activity.ActivitySink
import me.rerere.ai.activity.ActivitySource
import me.rerere.ai.activity.AgentActivityType
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.extractToolActivityInfo
import me.rerere.rikkahub.data.extensions.WorkspaceError
import me.rerere.rikkahub.data.extensions.WorkspaceException
import me.rerere.rikkahub.data.extensions.WorkspaceOwner
import me.rerere.rikkahub.data.extensions.WorkspaceRequest
import me.rerere.rikkahub.data.extensions.WorkspaceService

/** One instance per eligible turn. The Tool declaration alone never carries execution authority. */
class ExtensionDevTools private constructor(
    private val turn: DevTurn,
    private val grant: () -> DevGrant,
    private val environment: () -> DevEnvironment,
    internal val workspace: WorkspaceService? = null,
) {
    companion object {
        const val NAME = "ext_dev"
        internal val declaration = Tool(
            name = NAME,
            description = "Evolia extension development. Only ${DevOperationCatalog.usage} is available. " +
                "Topics: protocol, help. Example: {\"op\":\"help\",\"args\":{\"topic\":\"protocol\"}}",
            parameters = { DevOperationCatalog.schema },
            execute = { devError(DevError.DENIED) },
        )

        private fun workspaceDeclaration(runtime: Boolean) = Tool(
            name = NAME,
            description = "Extension drafts. " + DevOperationCatalog.signatures(runtime),
            parameters = { DevOperationCatalog.schema },
            execute = { devError(DevError.DENIED) },
        )

        internal fun beginWithWorkspace(
            workspace: WorkspaceService, turn: DevTurn, grant: () -> DevGrant, environment: () -> DevEnvironment,
        ): ExtensionDevTools? {
            if (!turn.request.grant.enabled) return null
            return ExtensionDevTools(turn, grant, environment, workspace).takeIf { it.permitted() }
        }

        fun begin(turn: DevTurn, grant: () -> DevGrant, environment: () -> DevEnvironment): ExtensionDevTools? {
            if (!turn.request.grant.enabled) return null
            return ExtensionDevTools(turn, grant, environment).takeIf { it.permitted() }
        }
    }

    internal val definition = if (workspace == null) declaration else workspaceDeclaration(workspace.supportsTests)
    private val revoked = AtomicBoolean(false)

    // Only a host receipt from this eligible turn may suggest where to resume. A blocked
    // operation must not open a draft, perform I/O or mint an approval.
    internal var resumeDraft: JsonPrimitive? = null
        private set

    private fun request(callId: String) = WorkspaceRequest(
        WorkspaceOwner(turn.assistantId.toString(), turn.conversationId.toString()),
        turn.turnId, callId, turn.request.grant.epoch, ::permitted,
    )

    // Read-only recovery for a rejected proposal. Never suggest an action for a
    // different owner, revision or candidate that raced the failed request.
    internal suspend fun installProgress(callId: String, args: JsonObject): JsonObject? {
        val service = workspace ?: return null
        val agent = request(callId)
        val draft = args.getValue("draft").jsonPrimitive.content
        return try {
            val now = service.status(draft, agent)
            val checked = now.checked ?: return null
            if (args["rev"] != JsonPrimitive(now.snapshot.rev) ||
                args["candidate_id"] != JsonPrimitive(checked.index.id)) return null
            now.progress(service.lastReview(draft, agent), service.supportsTests)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A failed follow-up read must not turn the denial into an apparent success.
            null
        }
    }

    internal suspend fun execute(callId: String, call: JsonObject, history: List<UIMessage> = emptyList()): JsonObject {
        val op = call.getValue("op").jsonPrimitive.content
        val args = call.getValue("args") as JsonObject
        if (op == DevOperationCatalog.HELP) return DevOperationCatalog.help(args, workspace != null, workspace?.supportsTests == true)
        val service = checkNotNull(workspace)
        val output = executeWorkspaceOp(service, request(callId), op, args, history)
        if (op != DevOperationCatalog.REPORT && output["status"] == JsonPrimitive("ok")) {
            (output["draft"] as? JsonPrimitive)?.let { resumeDraft = it }
        }
        return output
    }

    internal fun belongsTo(assistantId: Uuid, conversationId: Uuid?) =
        turn.assistantId == assistantId && turn.conversationId == conversationId

    internal fun permitted(): Boolean {
        if (revoked.get()) return false
        if (!DevAccessPolicy.permits(turn, grant(), environment())) revoked.set(true)
        return !revoked.get()
    }
}

/**
 * Google supplies no function-call ID. Assign an id only after stream assembly, which relies on
 * blank IDs to merge deltas. The provider continues to pair functions by name on the wire.
 */
internal fun List<UIMessage>.pairGoogleDevCalls(): List<UIMessage> {
    val last = lastOrNull() ?: return this
    if (last.role != MessageRole.ASSISTANT) return this
    fun missing(part: UIMessagePart) = part is UIMessagePart.ToolCall &&
        part.toolName == ExtensionDevTools.NAME && part.toolCallId.isBlank()
    if (last.parts.none(::missing)) return this
    val parts = last.parts.mapIndexed { index, part ->
        if (part is UIMessagePart.ToolCall && missing(part)) {
            part.copy(toolCallId = "dev_${last.id}_$index")
        } else part
    }
    return dropLast(1) + last.copy(parts = parts)
}

/** Providers merge assistant/model JSON overrides after serializing the host tool list. */
internal fun List<CustomBody>.withoutDevOverrides(): List<CustomBody> {
    if (isEmpty()) return this
    val reserved = JsonPrimitive(ExtensionDevTools.NAME)
    fun isReserved(entry: JsonElement): Boolean = entry is JsonObject &&
        (entry["name"] == reserved || (entry["function"] as? JsonObject)?.get("name") == reserved)

    fun cleanDeclaration(entry: JsonElement): JsonElement? {
        if (isReserved(entry)) return null
        if (entry !is JsonObject) return entry
        // Google groups unrelated functions together. Keep the other declarations in order.
        val fields = entry.toMutableMap()
        for (key in listOf("functionDeclarations", "function_declarations")) {
            val grouped = fields[key] as? JsonArray ?: continue
            val kept = grouped.filterNot(::isReserved)
            if (kept.size == grouped.size) continue
            if (kept.isEmpty()) fields.remove(key) else fields[key] = JsonArray(kept)
        }
        return when {
            fields == entry -> entry
            fields.isEmpty() -> null
            else -> JsonObject(fields)
        }
    }

    fun selectsReserved(value: JsonElement): Boolean = when (value) {
        is JsonArray -> value.any(::selectsReserved)
        is JsonObject -> value.values.any(::selectsReserved)
        else -> value == reserved
    }
    return mapNotNull { body ->
        when (body.key) {
            "tools", "functions" -> {
                val entries = body.value as? JsonArray ?: return@mapNotNull body
                val kept = entries.mapNotNull(::cleanDeclaration)
                when {
                    kept == entries -> body
                    kept.isEmpty() -> null
                    else -> body.copy(value = JsonArray(kept))
                }
            }
            "tool_choice", "function_call", "tool_config", "toolConfig" ->
                body.takeUnless { selectsReserved(it.value) }
            else -> body
        }
    }
}

/** Append at the provider boundary, including retries. Never touch prior messages or static prompts. */
internal fun TextGenerationParams.withDevTools(
    dev: ExtensionDevTools?,
    forceFinal: Boolean,
): TextGenerationParams {
    if (forceFinal) return if (tools.isEmpty() && retainedToolNames.isEmpty()) this
        else copy(tools = emptyList(), retainedToolNames = emptySet())
    val base = if (tools.any { it.name == ExtensionDevTools.NAME }) {
        tools.filterNot { it.name == ExtensionDevTools.NAME }
    } else tools
    return when {
        dev?.permitted() == true -> copy(tools = base + dev.definition,
            retainedToolNames = retainedToolNames + ExtensionDevTools.NAME)
        base !== tools || ExtensionDevTools.NAME in retainedToolNames ->
            copy(tools = base, retainedToolNames = retainedToolNames - ExtensionDevTools.NAME)
        else -> this
    }
}

/** Called only for the reserved name, before the normal tool argument repair path. */
internal suspend fun handleDevCall(
    dev: ExtensionDevTools?,
    call: UIMessagePart.ToolCall,
    blocked: Boolean,
    activity: ActivitySink?,
    block: me.rerere.rikkahub.data.ai.ToolLoopGuard.CallDecision.Block? = null,
    round: Int? = null,
    limit: Int? = null,
    history: List<UIMessage> = emptyList(),
): UIMessagePart.ToolResult {
    val empty = JsonObject(emptyMap())
    // A rejection keeps the arguments the dispatcher could parse. The model has to see what it
    // actually sent to correct it; only input outside this bounded JSON form is left empty.
    val parsed = if (call.toolCallId.isBlank()) null else parseDevArguments(call.arguments)
    fun reply(content: JsonObject, arguments: JsonObject = parsed ?: empty) = UIMessagePart.ToolResult(
        toolCallId = call.toolCallId, toolName = call.toolName, metadata = call.metadata,
        content = content, arguments = arguments,
    )
    if (dev == null || !dev.permitted()) return reply(devError(DevError.DENIED))
    if (blocked) return reply(buildJsonObject {
        put("status", "error")
        put("code", DevError.LOOP_BLOCKED.name)
        block?.let { put("reason", it.stopReason.name) }
        block?.repeatCount?.let { put("repeats", it) }
        round?.let { put("round", it) }
        limit?.let { put("limit", it) }
        put("next", "stop_and_report_last_verified_state")
        dev.resumeDraft?.let { draft ->
            put("on_resume", buildJsonObject {
                put("op", DevOperationCatalog.STATUS)
                put("args", buildJsonObject { put("draft", draft) })
            })
        }
    })
    if (call.toolCallId.isBlank()) return reply(devError(DevError.INVALID_ARGUMENTS, "call_id"))
    val args = parsed
        ?: return reply(buildJsonObject {
            put("status", "error")
            put("code", DevError.INVALID_ARGUMENTS.name)
            put("field", "arguments")
            put("reason", if (call.arguments.length > 16_384) "ARGUMENT_LIMIT" else "INVALID_JSON_OBJECT")
            put("hint", "Use one JSON object, unique keys, <=16384 chars. Write HTML, CSS, JS separately, <=8192 UTF-8 bytes each. Continue large text files with append:true.")
        })
    DevOperationCatalog.validate(args, dev.workspace != null, dev.workspace?.supportsTests == true)?.let { return reply(it) }
    currentCoroutineContext().ensureActive()
    if (!dev.permitted()) return reply(devError(DevError.DENIED))
    val info = extractToolActivityInfo(call.toolName, args)
    val event = activity?.start(
        type = AgentActivityType.TOOL_EXECUTING, source = ActivitySource.HARNESS,
        title = ExtensionDevTools.NAME, toolName = call.toolName, param = info.param,
    )
    return try {
        val output = dev.execute(call.toolCallId, args, history)
        if (!dev.permitted()) {
            if (event != null) activity.fail(event)
            reply(devError(DevError.DENIED))
        } else {
            if (event != null) activity.complete(event)
            reply(if (round != null && limit != null && limit - round <= 3) buildJsonObject {
                output.forEach { (key, value) -> put(key, value) }
                put("remaining_tool_rounds", (limit - round).coerceAtLeast(0))
            } else output, args)
        }
    } catch (cancelled: CancellationException) {
        // The enclosing turn cancels its tracker, including this unfinished event.
        throw cancelled
    } catch (failure: WorkspaceException) {
        if (event != null) activity.fail(event)
        if (!dev.permitted()) return reply(devError(DevError.DENIED))
        val code = failure.code
        val progress = if (code == WorkspaceError.TEST_REQUIRED &&
            args["op"] == JsonPrimitive(DevOperationCatalog.INSTALL)) {
            dev.installProgress(call.toolCallId, args.getValue("args") as JsonObject)
        } else null
        if (!dev.permitted()) return reply(devError(DevError.DENIED))
        val conflict = code == WorkspaceError.REV_CONFLICT || code == WorkspaceError.BASE_CHANGED ||
            code == WorkspaceError.TAKEOVER_REQUIRED || code == WorkspaceError.EDITOR_BUSY ||
            code == WorkspaceError.AMBIGUOUS_TARGET || code == WorkspaceError.TAKEOVER_BUSY ||
            code == WorkspaceError.CONFIRMATION_BUSY
        reply(buildJsonObject {
            put("status", when {
                failure.requestId != null -> "pending"
                conflict -> "conflict"
                else -> "error"
            })
            failure.requestId?.let { put("request_id", it) }
            put("code", code.name)
            failure.manifestIssue?.let { issue ->
                put("field", issue.field)
                put("expected", issue.expected)
            }
            failure.suiteNumber?.let {
                put("suite_number", it)
                put("started", false)
            }
            failure.testField?.let { field ->
                put(if (failure.suiteNumber == null) "field" else "suite_field", field)
                if ("suites" !in (args.getValue("args") as JsonObject)) put("started", false)
                put("hint", when (field) {
                    "tool_id" -> "Read manifest.json. Use tools[].tool_id from this draft, without the app_id prefix."
                    "steps" -> "This draft has no frontend. Omit steps and test a declared tool_id with cases."
                    "rerun_id" -> "Use rerun_options from status(draft) in this chat, or supply fresh cases or steps."
                    else -> "Omit suite_id for new tests. To correct a failure use its exact suite_id with the same tool and page scope."
                })
            }
            if (failure.requestId != null && code in setOf(WorkspaceError.TAKEOVER_REQUIRED, WorkspaceError.CONFIRMATION_REQUIRED)) {
                put("next", "wait_for_editor")
                put("resume", if (code == WorkspaceError.TAKEOVER_REQUIRED) "status(request_id)" else "status(draft)")
                put("hint", "End turn. Ask user to open Extensions > Drafts > target editor. " +
                    (if (code == WorkspaceError.TAKEOVER_REQUIRED) "Check status(request_id). " else "Check status(draft). ") +
                    "Retry the same operation only after approval. Stop on refusal.")
            }
            if (code == WorkspaceError.CONFIRMATION_BUSY) {
                put("next", "status")
                put("hint", "Check status(draft). Resolve the first file decision before requesting another.")
            }
            if (code == WorkspaceError.BASE_CHANGED && args["op"] == JsonPrimitive(DevOperationCatalog.OPEN)) {
                put("next", "discover")
                put("hint", "Confirm the current editable installation, then open(app_id,version) to keep the old draft.")
            }
            if (code == WorkspaceError.AMBIGUOUS_TARGET) put("next", "discover")
            when (code) {
                WorkspaceError.TEST_REQUIRED -> {
                    if (progress == null) {
                        put("next", "status")
                        put("hint", "Check status(draft).progress. Re-test missing cases. If inapplicable, propose exact exemptions for individual user review. Basic PASS alone is insufficient.")
                    } else {
                        put("next", progress.getValue("next"))
                        put("progress", progress)
                    }
                }
                WorkspaceError.DENIED -> if (args["op"] == JsonPrimitive(DevOperationCatalog.TEST)) {
                    val fields = args.getValue("args") as JsonObject
                    if ("suites" in fields || "rerun_id" in fields) {
                        put("hint", "Batch tests and reruns require a fully offline manifest. Use individual explicit tests for network-enabled packages.")
                    }
                }
                WorkspaceError.REVIEW_REQUIRED -> {
                    put("next", "status")
                    put("hint", "Check status(draft). If pending, wait for the user decision before further tests.")
                }
                WorkspaceError.CHECK_REQUIRED -> put("next", "check(draft,rev)")
                WorkspaceError.INVALID_CURSOR -> put("hint", "Remove cursor and restart the same query on the current revision.")
                WorkspaceError.QUOTA_EXCEEDED -> {
                    val fields = args.getValue("args") as JsonObject
                    val oversized = listOf("content", "old", "new").firstOrNull { name ->
                        ((fields[name] as? JsonPrimitive)?.content?.encodeToByteArray()?.size ?: 0) > WorkspaceService.AGENT_TEXT_BYTES
                    }
                    if (args["op"] == JsonPrimitive(DevOperationCatalog.TEST) && "suites" in fields) {
                        put("hint", "Limit a batch to 48 page steps and 24 tool cases total, including reruns. Split the plan.")
                    }
                    if (oversized != null) {
                        put("field", oversized)
                        put("utf8_bytes", fields.getValue(oversized).jsonPrimitive.content.encodeToByteArray().size)
                        put("max_utf8_bytes", WorkspaceService.AGENT_TEXT_BYTES)
                        put("hint", "Split files, patch unique fragments or write the first part and continue with append:true. Use the same rev until a write succeeds.")
                    }
                }
                WorkspaceError.NOT_FOUND -> when (args["op"]) {
                    JsonPrimitive(DevOperationCatalog.STATUS) ->
                        put("hint", DevOperationCatalog.routeHint(dev.workspace?.supportsTests == true))
                    JsonPrimitive(DevOperationCatalog.TEST) -> if (failure.testField == null) {
                        put("hint", "Verify the draft with status(draft) and read manifest.json for the current tool_id.")
                    }
                    JsonPrimitive(DevOperationCatalog.READ) -> put("hint", "Use list(draft) to find actual paths.")
                    else -> Unit
                }
                WorkspaceError.NO_UNIQUE_MATCH -> {
                    put("field", "old")
                    if (failure.ambiguousMatch == true) {
                        put("reason", "MULTIPLE_MATCHES")
                        put("hint", "Include unique adjacent lines in old. No edit committed.")
                    } else {
                        put("reason", "NO_MATCH")
                        put("hint", "Re-read the target. Match old exactly including whitespace and line breaks. No edit committed.")
                    }
                }
                else -> Unit
            }
            if (code == WorkspaceError.REV_CONFLICT) {
                val fields = args.getValue("args") as JsonObject
                fields["draft"]?.let { put("draft", it) }
                fields["rev"]?.let { put("expected_rev", it) }
                put("current_rev", failure.currentRev)
                put("next", JsonArray(listOf(JsonPrimitive("status"), JsonPrimitive("read"))))
            }
        })
    } catch (_: Exception) {
        if (event != null) activity.fail(event)
        reply(devError(DevError.NOT_AVAILABLE))
    }
}
