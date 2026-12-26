package me.rerere.rikkahub.data.extensions.runtime

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import me.rerere.rikkahub.data.extensions.PackageLimits
import me.rerere.rikkahub.data.extensions.WorkspaceException

/** One binding per script, shared slot across every caller. Never fall back to the app UID. */
internal class IsolatedDraftEngine(context: Context, private val timeoutMs: Long = 30_000) : DraftScriptEngine {
    private val app = context.applicationContext
    private companion object {
        val gate = Mutex()
        var unreaped: IBinder? = null
    }

    override suspend fun run(
        source: String, arguments: JsonObject?, authorize: () -> Unit, sdk: ScriptSdk?,
    ): ScriptResult = execute(source, arguments, authorize, sdk, migration = false)

    override suspend fun runMigration(
        source: String, arguments: JsonObject, authorize: () -> Unit, sdk: ScriptSdk?,
    ): ScriptResult = execute(source, arguments, authorize, sdk, migration = true)

    private suspend fun execute(
        source: String, arguments: JsonObject?, authorize: () -> Unit, sdk: ScriptSdk?, migration: Boolean,
    ): ScriptResult = withContext(Dispatchers.IO) {
        gate.withLock {
            authorize()
            if (unreaped?.isBinderAlive == true) return@withLock ScriptResult("WORKER_UNREAPED")
            unreaped = null
            val bytes = source.encodeToByteArray()
            val args = arguments?.toString()
            val tooLarge = if (migration) checkNotNull(args).encodeToByteArray().size > MigrationPayload.MAX_BYTES
                else (args?.length ?: 0) > ScriptWire.MAX_TEXT
            if (bytes.size > PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES || tooLarge)
                return@withLock ScriptResult("INPUT_LIMIT")
            val session = Session(migration)
            val bound = try {
                app.bindService(Intent(app, DraftScriptService::class.java), session, Context.BIND_AUTO_CREATE)
            } catch (_: RuntimeException) { false }
            if (!bound) return@withLock ScriptResult("WORKER_UNAVAILABLE")
            val value = try {
                val binder = withTimeoutOrNull(8_000) { session.ready.await() }
                if (binder == null || !binder.isBinderAlive) ScriptResult("WORKER_UNAVAILABLE")
                else session.execute(binder, bytes, args, authorize, sdk)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (rejected: WorkspaceException) {
                throw rejected
            } catch (_: Exception) {
                ScriptResult("WORKER_FAILED")
            } finally {
                withContext(NonCancellable) {
                    session.stop()
                    app.unbindService(session)
                    session.confirmExit()
                }
            }
            if (unreaped != null) ScriptResult("WORKER_UNREAPED") else value.also { authorize() }
        }
    }

    private inner class Session(private val migration: Boolean) : ServiceConnection {
        val ready = CompletableDeferred<IBinder?>()
        private val died = CompletableDeferred<Unit>()
        private val answer = CompletableDeferred<ScriptResult>()
        @Volatile private var worker: IBinder? = null
        @Volatile private var closed = false

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (closed || worker != null) return
            worker = service
            try {
                service.linkToDeath({
                    died.complete(Unit)
                    answer.complete(ScriptResult("WORKER_DIED"))
                }, 0)
                ready.complete(service)
            } catch (_: android.os.RemoteException) {
                ready.complete(null)
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            answer.complete(ScriptResult("WORKER_DIED"))
        }
        override fun onNullBinding(name: ComponentName) { ready.complete(null) }
        override fun onBindingDied(name: ComponentName) {
            ready.complete(null)
            answer.complete(ScriptResult("WORKER_DIED"))
        }

        fun stop() {
            closed = true
            worker?.let { binder ->
                try { Messenger(binder).send(Message.obtain(null, ScriptWire.STOP)) }
                catch (_: android.os.RemoteException) { /* death checked after unbind */ }
            }
        }

        suspend fun confirmExit() {
            val binder = worker ?: return
            if (binder.isBinderAlive) withTimeoutOrNull(2_000) { died.await() }
            if (binder.isBinderAlive) unreaped = binder
        }

        suspend fun execute(
            binder: IBinder, source: ByteArray, args: String?, authorize: () -> Unit, sdk: ScriptSdk?,
        ): ScriptResult = coroutineScope {
            val workerInbox = Messenger(binder)
            val caller = Messenger(Handler(Looper.getMainLooper()) { message ->
                val uid = message.sendingUid
                if (closed || !isActive || answer.isCompleted || uid < 0 || uid == Process.myUid()) return@Handler true
                val data = message.data
                when (message.what) {
                    ScriptWire.FINISH -> {
                        val error = data.getString("error")
                        val pid = message.arg1
                        launch {
                            val output = try {
                                MigrationPayload.read(data, "value", migration)?.let { Json.parseToJsonElement(it) }
                            } catch (_: Exception) { null }
                            answer.complete(ScriptResult(error ?: if (output == null) "INVALID_RESULT" else null,
                                output, uid, pid))
                        }
                    }
                    ScriptWire.CALL -> {
                        val method = ScriptWire.methods.getOrNull(message.arg1) ?: return@Handler true
                        val raw = data.getString("request") ?: return@Handler true
                        launch {
                            try {
                                authorize()
                                val input = Json.parseToJsonElement(raw) as? JsonObject
                                val reply = if (sdk != null && input != null) sdk(method, input).toString()
                                    else """{"ok":false,"code":"INVALID_ARGUMENTS"}"""
                                authorize()
                                if (!closed && isActive) {
                                    val msg = Message.obtain(null, ScriptWire.RETURN)
                                    val value = if (reply.length <= ScriptWire.MAX_TEXT || migration) reply
                                        else """{"ok":false,"code":"OUTPUT_LIMIT"}"""
                                    MigrationPayload.send(msg.data, "reply", value, migration) { workerInbox.send(msg) }
                                }
                            } catch (failure: Exception) { answer.completeExceptionally(failure) }
                        }
                    }
                }
                true
            })
            val (reader, writer) = ParcelFileDescriptor.createPipe()
            try {
                authorize()
                val start = Message.obtain(null, ScriptWire.RUN).apply {
                    replyTo = caller
                    data = Bundle().apply { putParcelable("source", reader); putBoolean("migration", migration) }
                }
                MigrationPayload.send(start.data, "args", args, migration) { workerInbox.send(start) }
                reader.close()
                launch {
                    try { ParcelFileDescriptor.AutoCloseOutputStream(writer).use { it.write(source) } }
                    catch (_: IOException) { answer.complete(ScriptResult("WORKER_DIED")) }
                }
                launch {
                    while (isActive && !answer.isCompleted) {
                        delay(75)
                        try { authorize() } catch (e: Exception) { answer.completeExceptionally(e) }
                    }
                }
                try {
                    withTimeoutOrNull(timeoutMs) { answer.await() } ?: ScriptResult("EXECUTION_TIMEOUT")
                } finally {
                    coroutineContext.cancelChildren()
                }
            } finally {
                stop()
                reader.close()
                writer.close()
            }
        }
    }
}
