package me.rerere.rikkahub.data.extensions.runtime

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.extensions.*

internal object PageWire {
    const val READY = 1
    const val START = 2
    const val LOADED = 3
    const val ACTION = 4
    const val VALUE = 5
    const val CALL = 6
    const val REPLY = 7
    const val ERROR = 8
    const val STOP = 9
    const val VIEWED = 10
    const val SHOW_DIALOG = 11
    const val DIALOG_RESULT = 12
    const val RELOAD = 13
    const val LIMIT = 32_768

    fun send(to: Messenger, type: Int, text: String = "", id: Int = 0, reply: Messenger? = null) {
        require(text.length <= LIMIT)
        to.send(Message.obtain().apply {
            what = type
            arg1 = id
            replyTo = reply
            data = Bundle().apply { putString("text", text) }
        })
    }
}

/** Only the foreground activity renders content. Storage, assertions and all SDK decisions stay in the host. */
internal class AndroidDraftPageEngine(
    context: Context,
    private val foreground: () -> Boolean = {
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    },
) : DraftPageEngine {
    private val app = context.applicationContext
    private companion object {
        val gate = Mutex()
        var previous: IBinder? = null
    }

    private data class PreviewTask(val candidate: String, val id: Int)
    @Volatile private var previewTask: PreviewTask? = null

    // Only bring back the task that acknowledged this frozen candidate. Never start a
    // second WebView to simulate resuming an expired preview.
    override fun resumePreview(candidate: String): Boolean {
        val target = previewTask?.takeIf { it.candidate == candidate } ?: return false
        return runCatching {
            val task = app.getSystemService(ActivityManager::class.java).appTasks.singleOrNull {
                val info = it.taskInfo
                @Suppress("DEPRECATION")
                val id = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.taskId else info.id
                id == target.id && info.baseIntent.component?.className == DraftPageActivity::class.java.name
            } ?: return false
            if (previewTask !== target) return false
            task.moveToFront()
            true
        }.getOrDefault(false)
    }

    override suspend fun run(
        candidate: FrozenCandidate, entry: String, steps: JsonArray, sdk: ScriptSdk,
        count: suspend (String) -> Int, authorize: () -> Unit,
    ): List<CaseResult> = withContext(Dispatchers.IO) {
        gate.withLock {
            fun failure(code: String) = listOf(DraftPageTests.failed(code))
            authorize()
            if (!withContext(Dispatchers.Main) { foreground() }) return@withLock failure("NEEDS_FOREGROUND")
            if (previous?.isBinderAlive == true) return@withLock failure("WORKER_UNREAPED")
            previous = null
            val session = Session()
            val result = try {
                withTimeoutOrNull(if (steps.isEmpty()) 180_000L else 35_000L) {
                    session.execute(candidate, entry, steps, sdk, count, authorize)
                } ?: failure("EXECUTION_TIMEOUT")
            } catch (e: CancellationException) { throw e }
            catch (e: WorkspaceException) { throw e }
            catch (e: PageFailure) { failure(e.code) }
            catch (_: Exception) { failure("WORKER_FAILED") }
            finally { withContext(NonCancellable) { session.shutdown() } }
            if (previous != null || !session.cleaned) failure("WORKER_UNREAPED") else result
        }
    }

    private class PageFailure(val code: String) : Exception()
    private data class Event(val type: Int, val id: Int, val text: String)

    private inner class Session {
        private val token = UUID.randomUUID().toString()
        private val events = Channel<Event>(32)
        @Volatile private var closed = false
        @Volatile private var worker: Messenger? = null
        private val died = CompletableDeferred<Unit>()
        var cleaned = false
        private val inbox = Messenger(Handler(Looper.getMainLooper()) { message ->
            if (message.sendingUid != app.applicationInfo.uid) return@Handler true
            if (message.what == PageWire.READY) {
                val remote = message.replyTo ?: return@Handler true
                if (closed || worker != null) {
                    runCatching { PageWire.send(remote, PageWire.STOP) }
                    return@Handler true
                }
                worker = remote
                try {
                    remote.binder.linkToDeath({
                        died.complete(Unit)
                        events.close(PageFailure("WORKER_EXIT"))
                    }, 0)
                } catch (_: RemoteException) { died.complete(Unit); events.close(PageFailure("WORKER_EXIT")) }
            }
            val event = Event(message.what, message.arg1, message.data.getString("text").orEmpty())
            if (!events.trySend(event).isSuccess) events.close(PageFailure("WORKER_LIMIT"))
            true
        })

        suspend fun shutdown() {
            closed = true
            events.cancel()
            val remote = worker
            if (remote != null) {
                runCatching { PageWire.send(remote, PageWire.STOP) }
                withTimeoutOrNull(3_000) { died.await() }
                if (remote.binder.isBinderAlive) {
                    previous = remote.binder
                    return
                }
            }
            // A bound, dead single-use process also lets us reclaim orphaned test profiles from a
            // previous host crash. Android WebView uses a lowercase cache prefix on the API 36 image.
            cleaned = remote == null || runCatching {
                val suffix = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
                val locations = listOf(app.dataDir to "app_webview_draft_", app.cacheDir to "webview_draft_",
                    app.cacheDir to "WebView_draft_")
                for ((parent, prefix) in locations) {
                    val targets = checkNotNull(parent.listFiles()).filter {
                        it.name.startsWith(prefix) && suffix.matches(it.name.removePrefix(prefix))
                    }
                    for (root in targets) {
                        check(!Files.isSymbolicLink(root.toPath()) && root.isDirectory)
                        Files.walk(root.toPath()).use { paths ->
                            paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
                        }
                        check(!root.exists())
                    }
                }
                true
            }.getOrDefault(false)
        }

        suspend fun execute(
            candidate: FrozenCandidate, entry: String, steps: JsonArray, sdk: ScriptSdk,
            count: suspend (String) -> Int, authorize: () -> Unit,
        ): List<CaseResult> = coroutineScope {
            app.startActivity(Intent(app, DraftPageActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                // Android trims excluded tasks as soon as they move behind the chat.
                // The secure manual task stays resumable until its host session finishes.
                addFlags(if (steps.isEmpty()) Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                    else Intent.FLAG_ACTIVITY_NO_HISTORY or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                putExtra("host", inbox)
                putExtra("run", token)
            })
            val results = mutableListOf<CaseResult>()
            var deniedMethod: String? = null
            var deniedCode: String? = null
            var calls = 0
            val preview = steps.isEmpty()
            val signals = DraftPageSignals(steps)
            var previewDialog: Pair<Int, JsonObject>? = null
            var previewClosed = false
            val watcher = launch {
                while (isActive) { delay(100); authorize() }
            }
            fun ok(value: JsonElement) = buildJsonObject { put("ok", true); put("value", value) }
            fun reply(id: Int, request: JsonObject, response: JsonObject) {
                val payload = buildJsonObject {
                    put("type", "evolia_response")
                    put("id", request.getValue("id").jsonPrimitive.int)
                    response.forEach { (k, value) -> put(k, value) }
                }
                authorize()
                PageWire.send(checkNotNull(worker), PageWire.REPLY, payload.toString(), id)
            }
            suspend fun next(type: Int, signal: Int? = null): Event {
                while (true) {
                    val event = events.receive()
                    authorize()
                    when (event.type) {
                        PageWire.ERROR -> throw PageFailure(event.text)
                        PageWire.DIALOG_RESULT -> {
                            val pending = previewDialog ?: throw PageFailure("WORKER_PROTOCOL")
                            if (!preview || pending.first != event.id) throw PageFailure("WORKER_PROTOCOL")
                            val choice = event.text.toBooleanStrictOrNull() ?: throw PageFailure("WORKER_PROTOCOL")
                            previewDialog = null
                            reply(event.id, pending.second, ok(JsonPrimitive(choice)))
                        }
                        PageWire.CALL -> {
                            if (++calls > 128) throw PageFailure("SDK_LIMIT")
                            val request = Json.parseToJsonElement(event.text).jsonObject
                            if (request["type"] != JsonPrimitive("evolia_request")) throw PageFailure("BRIDGE_DENIED")
                            val method = request["method"]?.jsonPrimitive?.content
                            val params = request.getValue("params").jsonObject
                            if (method == "navigation.close") {
                                if (params.isNotEmpty()) throw PageFailure("INVALID_ARGUMENTS")
                                if (!preview && signals.match("close", params) != true) throw PageFailure("UNEXPECTED_CLOSE")
                                reply(event.id, request, ok(JsonNull))
                                if (preview) {
                                    previewClosed = true
                                    return event
                                }
                                if (signal != null && signals.value(signal) != null) return event
                                continue
                            }
                            val key = when (method) {
                                "storage.get" -> "__evoliaStorageGet"
                                "storage.list" -> "__evoliaStorageList"
                                "storage.listEntries" -> "__evoliaStorageListEntries"
                                "storage.insert" -> "__evoliaStorageInsert"
                                "storage.update" -> "__evoliaStorageUpdate"
                                "storage.delete" -> "__evoliaStorageDelete"
                                "network.request" -> "__evoliaRequest"
                                "ui.toast" -> "__evoliaToast"
                                "ui.dialog" -> "__evoliaDialog"
                                else -> throw PageFailure("SDK_UNSUPPORTED")
                            }
                            val response = sdk(key, params)
                            if (response["ok"] == JsonPrimitive(false)) {
                                // method passed the whitelist above. Record a correlation, not a presumed cause.
                                deniedMethod = method
                                deniedCode = (response["code"] as? JsonPrimitive)?.content
                            }
                            if (method != "ui.dialog" || response["ok"] != JsonPrimitive(true)) {
                                reply(event.id, request, response)
                                if (method == "ui.dialog" && !preview) throw PageFailure("DIALOG_DENIED")
                            } else if (preview) {
                                if (previewDialog != null) {
                                    reply(event.id, request, buildJsonObject { put("ok", false); put("code", "DIALOG_BUSY") })
                                } else {
                                    authorize()
                                    previewDialog = event.id to request
                                    PageWire.send(checkNotNull(worker), PageWire.SHOW_DIALOG, params.toString(), event.id)
                                }
                            } else {
                                val decision = signals.match("dialog", params) ?: throw PageFailure("UNEXPECTED_DIALOG")
                                reply(event.id, request, ok(JsonPrimitive(decision)))
                                if (signal != null && signals.value(signal) != null) return event
                            }
                        }
                        type -> return event
                        else -> throw PageFailure("WORKER_PROTOCOL")
                    }
                }
            }
            try {
                val taskId = next(PageWire.READY).id
                val remote = checkNotNull(worker)
                PageWire.send(remote, PageWire.START, buildJsonObject {
                    put("root", candidate.dir.canonicalPath)
                    put("entry", entry)
                    put("preview", steps.isEmpty())
                }.toString())
                next(PageWire.LOADED)
                if (preview && !previewClosed) {
                    previewTask = PreviewTask(candidate.index.id, taskId)
                    next(PageWire.VIEWED)
                }
                // Observe the application's own DOM / temporary storage before the first gesture.
                // An unchanged heading or echoing a value set by this driver is not interaction evidence.
                val baseline = mutableMapOf<Int, String?>()
                var interacted = false
                for ((index, raw) in steps.withIndex()) {
                    val step = raw.jsonObject
                    val action = step.getValue("action").jsonPrimitive.content
                    if (action in setOf("click", "input", "select")) {
                        if (!interacted) {
                            for (j in index + 1 until steps.size) {
                                val probe = steps[j].jsonObject
                                when (probe.getValue("action").jsonPrimitive.content) {
                                    "count" -> baseline[j] = count(probe.getValue("collection").jsonPrimitive.content).toString()
                                    "assert" -> {
                                        authorize()
                                        val read = buildJsonObject {
                                            put("action", "read")
                                            put("selector", probe.getValue("selector"))
                                        }
                                        PageWire.send(remote, PageWire.ACTION, read.toString(), j)
                                        val event = next(PageWire.VALUE)
                                        if (event.id != j) throw PageFailure("WORKER_PROTOCOL")
                                        val before = Json.parseToJsonElement(event.text).jsonObject
                                        if ("error" !in before) baseline[j] = before["value"]?.jsonPrimitive?.content
                                    }
                                }
                            }
                            interacted = true
                        }
                    }
                    deniedMethod = null
                    deniedCode = null
                    signals.begin(index)
                    if (action == "reload") {
                        authorize()
                        PageWire.send(remote, PageWire.RELOAD)
                        next(PageWire.LOADED)
                        results += CaseResult(true, true, null, null, false,
                            "frontend:${index + 1}:reload", workspaceKey(step.toString()))
                        continue
                    }
                    if (action == "dialog" || action == "close") {
                        if (signals.value(index) == null) withTimeoutOrNull(4_000) { next(PageWire.CALL, index) }
                        val actual = signals.value(index)
                        val code = if (actual != null) null else if (action == "close") "CLOSE_NOT_OBSERVED" else "DIALOG_NOT_OBSERVED"
                        results += CaseResult(actual != null, actual != null, code, actual?.toString(), false,
                            "frontend:${index + 1}:$action", workspaceKey(step.toString()))
                        if (code != null) break
                        continue
                    }
                    val expected = step["equals"]?.jsonPrimitive?.content
                    var actual: String? = null
                    var readOnly: Boolean? = null
                    var independent = action == "count"
                    val done = withTimeoutOrNull(4_000) {
                        do {
                            authorize()
                            val command = if (action == "count") """{"action":"wait","selector":"body"}""" else step.toString()
                            PageWire.send(remote, PageWire.ACTION, command, index)
                            val event = next(PageWire.VALUE)
                            if (event.id != index) throw PageFailure("WORKER_PROTOCOL")
                            if (action == "count") {
                                actual = count(step.getValue("collection").jsonPrimitive.content).toString()
                            } else {
                                val value = Json.parseToJsonElement(event.text).jsonObject
                                if ("error" in value) return@withTimeoutOrNull false
                                actual = value["value"]?.jsonPrimitive?.content
                                readOnly = value["readOnly"]?.jsonPrimitive?.booleanOrNull
                                independent = value["independent"] == JsonPrimitive(true)
                            }
                            if (actual != null && (expected == null || expected == actual)) return@withTimeoutOrNull true
                            delay(80)
                        } while (isActive)
                        false
                    }
                    val code = when {
                        done == true -> null
                        done == false -> "ACTION_FAILED"
                        actual != null -> "ASSERTION_FAILED"
                        else -> "ELEMENT_TIMEOUT"
                    }
                    val changed = independent && index in baseline && baseline[index] != actual
                    results += CaseResult(code == null, true, code, actual?.take(256),
                        (actual?.length ?: 0) > 256, "frontend:${index + 1}:$action", workspaceKey(step.toString()),
                        scenario = if (changed && code == null) "interaction" else null, readOnlyPage = readOnly,
                        observedSdk = deniedMethod, observedCode = deniedCode)
                    if (code != null) break
                }
                authorize()
                results
            } catch (failure: PageFailure) {
                if (preview || (results.isEmpty() && deniedMethod == null)) throw failure
                // Preserve successful prior steps if a later SDK request is denied or out of order.
                results += DraftPageTests.failed(failure.code, results.size + 1).copy(
                    observedSdk = deniedMethod, observedCode = deniedCode)
                results
            } finally {
                previewTask = null
                watcher.cancel()
            }
        }
    }
}
