package me.rerere.rikkahub.data.ai.tools.python

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.*
import android.content.pm.ServiceInfo
import android.system.Os
import android.system.OsConstants
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.rerere.rikkahub.data.ai.tools.python.wire.PythonExchange

/** Only bind the private isolated service in this APK. */
internal class PythonWorkerClient(context: Context, private val timeoutMs: Long = 75_000) {
    private val app = context.applicationContext
    private val component = ComponentName(app, IsolatedPythonService::class.java)
    private companion object {
        val gate = Mutex()
        var previous: IBinder? = null
    }

    data class Output(
        val text: String, val dir: File, val before: Map<String, String>, val after: Map<String, String>,
    )

    @Suppress("DEPRECATION")
    fun available(): Boolean {
        val pm = app.packageManager
        val service = try { pm.getServiceInfo(component, 0) }
            catch (_: PackageManager.NameNotFoundException) { return false }
        return service.enabled && !service.exported && service.applicationInfo.enabled &&
            service.flags and ServiceInfo.FLAG_ISOLATED_PROCESS != 0
    }

    /** consume runs only after the worker exits, while the verified staging directory still exists. */
    suspend fun <T> execute(
        code: String, work: File, network: PythonNetwork = PythonNetwork(), consume: (Output) -> T,
    ): T = withContext(Dispatchers.IO) {
        gate.withLock {
            check(available()) { "PYTHON_COMPONENT_UNAVAILABLE" }
            check(previous?.isBinderAlive != true) { "PYTHON_COMPONENT_BUSY" }
            previous = null
            val stage = File(app.noBackupFilesDir, "python-return-" + UUID.randomUUID())
            try {
                val result = request(code, work, stage, network)
                check(previous == null) { "PYTHON_COMPONENT_BUSY" }
                currentCoroutineContext().ensureActive()
                check(PythonExchange.write(null, "", work) == result.before) { "PYTHON_INPUT_CHANGED" }
                consume(result)
            } finally {
                stage.deleteRecursively()
            }
        }
    }

    private suspend fun request(code: String, work: File, stage: File, network: PythonNetwork): Output {
        val intent = Intent().setComponent(component)
        // Process teardown can race a subsequent bind, including a bind that never delivers its callback.
        // Retry the handshake only. Once a socket is sent, Python must not be replayed.
        repeat(3) {
            val connection = Connection()
            val bound = app.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            try {
                val binder = if (bound) withTimeoutOrNull(2500) { connection.ready.await() } else null
                if (binder != null && binder.isBinderAlive) {
                    return withTimeoutOrNull(timeoutMs) {
                        connection.exchange(binder, code, work, stage, network)
                    } ?: error("PYTHON_TIMEOUT")
                }
            } finally {
                if (bound) withContext(NonCancellable) { connection.stop() }
                else runCatching { app.unbindService(connection) }
            }
            check(previous == null) { "PYTHON_COMPONENT_BUSY" }
            delay(200)
        }
        error("PYTHON_COMPONENT_UNAVAILABLE")
    }

    private inner class Connection : ServiceConnection {
        val ready = CompletableDeferred<IBinder?>()
        private val died = CompletableDeferred<Unit>()
        private val callback = Messenger(Handler(Looper.getMainLooper()) { true })
        @Volatile private var remote: IBinder? = null
        @Volatile private var closed = false

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (closed || name != component || remote != null) return
            remote = service
            try {
                service.linkToDeath({ died.complete(Unit) }, 0)
                ready.complete(service)
            } catch (_: RemoteException) {
                died.complete(Unit)
                ready.complete(null)
            }
        }
        override fun onServiceDisconnected(name: ComponentName) { ready.complete(null) }
        override fun onNullBinding(name: ComponentName) { ready.complete(null) }
        override fun onBindingDied(name: ComponentName) { ready.complete(null) }

        suspend fun stop() {
            closed = true
            val binder = remote
            app.unbindService(this)
            if (binder != null) {
                runCatching { Messenger(binder).send(Message.obtain(null, PythonExchange.STOP)) }
                withTimeoutOrNull(5_000) { died.await() }
                if (binder.isBinderAlive) previous = binder
            }
        }

        suspend fun exchange(binder: IBinder, code: String, work: File, stage: File, network: PythonNetwork): Output = coroutineScope {
            val (host, guest) = ParcelFileDescriptor.createSocketPair()
            host.use {
                guest.use {
                    Messenger(binder).send(Message.obtain(null, PythonExchange.RUN).apply {
                        replyTo = this@Connection.callback
                        data = Bundle().apply { putParcelable("socket", guest) }
                    })
                }
                val fd = host.fileDescriptor
                val interrupt = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally {
                        runCatching { Os.shutdown(fd, OsConstants.SHUT_RDWR) }
                    }
                }
                try {
                    val output = DataOutputStream(FileOutputStream(fd).buffered())
                    val input = DataInputStream(FileInputStream(fd).buffered())
                    val before = PythonExchange.write(output, code, work)
                    var frame = input.readInt()
                    while (frame == PythonExchange.NETWORK) {
                        currentCoroutineContext().ensureActive()
                        network.respond(input, output)
                        frame = input.readInt()
                    }
                    val response = PythonExchange.readResponse(input, frame, stage)
                    Output(response.text, stage, before, response.files)
                } finally {
                    withContext(NonCancellable) { interrupt.cancelAndJoin() }
                }
            }
        }
    }
}
