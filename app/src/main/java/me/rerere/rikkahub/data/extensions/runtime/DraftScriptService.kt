package me.rerere.rikkahub.data.extensions.runtime

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import com.whl.quickjs.android.QuickJSLoader
import com.whl.quickjs.wrapper.JSCallFunction
import com.whl.quickjs.wrapper.JSObject
import com.whl.quickjs.wrapper.QuickJSContext
import com.whl.quickjs.wrapper.QuickJSException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.rikkahub.data.extensions.ExtensionSdkPrelude
import me.rerere.rikkahub.data.extensions.ExtensionToolRuntime
import me.rerere.rikkahub.data.extensions.PackageLimits

internal object ScriptWire {
    const val RUN = 1
    const val STOP = 2
    const val CALL = 3
    const val RETURN = 4
    const val FINISH = 5
    const val MAX_TEXT = 48 * 1024
    const val MAX_CALLS = 128
    val methods = listOf("__evoliaRequest", "__evoliaStorageGet", "__evoliaStorageList", "__evoliaStorageListEntries", "__evoliaStorageInsert",
        "__evoliaStorageUpdate", "__evoliaStorageDelete", "__evoliaToast")
}

/** Single-use isolated UID. The main looper remains available even when native JS is busy. */
class DraftScriptService : Service() {
    private val replies = ArrayBlockingQueue<Bundle>(1)
    private var migration = false
    private var started = false
    private val main = Handler(Looper.getMainLooper())
    private fun stop() {
        if (Process.isIsolated()) Process.killProcess(Process.myPid())
    }

    @Suppress("DEPRECATION")
    private val inbox = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (!Process.isIsolated() || msg.sendingUid != applicationInfo.uid) return@Handler true
        when (msg.what) {
            ScriptWire.STOP -> stop()
            ScriptWire.RETURN -> replies.offer(msg.data)
            ScriptWire.RUN -> {
                val source = msg.data.getParcelable<ParcelFileDescriptor>("source") ?: return@Handler true
                val caller = msg.replyTo
                if (started || caller == null) {
                    source.close()
                    return@Handler true
                }
                started = true
                main.postDelayed({ stop() }, 35_000)
                val payload = msg.data
                migration = payload.getBoolean("migration")
                caller.binder.linkToDeath({ stop() }, 0)
                thread(name = "draft-quickjs") {
                    var arguments: String? = null
                    try {
                        arguments = MigrationPayload.read(payload, "args", migration)
                        val text = ParcelFileDescriptor.AutoCloseInputStream(source).use {
                            val bytes = it.readBytes()
                            require(bytes.size <= PackageLimits.MAX_SINGLE_FILE_SIZE_BYTES)
                            bytes.decodeToString(throwOnInvalidSequence = true)
                        }
                        val value = run(text, arguments, caller)
                        val fits = if (migration) value.encodeToByteArray().size <= MigrationPayload.MAX_BYTES
                            else value.length <= ScriptWire.MAX_TEXT
                        if (fits) reply(caller, value, null)
                        else reply(caller, null, "OUTPUT_LIMIT")
                    } catch (e: Rejected) {
                        reply(caller, null, e.code)
                    } catch (_: QuickJSException) {
                        reply(caller, null, if (arguments == null) "JS_SYNTAX" else "EXECUTION_FAILED")
                    } catch (_: Throwable) {
                        reply(caller, null, "WORKER_FAILED")
                    }
                }
            }
        }
        true
    })

    override fun onBind(intent: Intent): IBinder {
        check(Process.isIsolated())
        return inbox.binder
    }

    override fun onUnbind(intent: Intent): Boolean {
        stop()
        return false
    }

    private fun reply(caller: Messenger, value: String?, error: String?) {
        try {
            val msg = Message.obtain(null, ScriptWire.FINISH, Process.myPid(), 0)
            msg.data.putString("error", error)
            MigrationPayload.send(msg.data, "value", value, migration) { caller.send(msg) }
        } catch (_: Exception) { stop() }
    }

    private class Rejected(val code: String) : Exception()

    private fun run(source: String, args: String?, caller: Messenger): String {
        QuickJSLoader.init()
        val context = QuickJSContext.create()
        try {
            context.setMemoryLimit(ExtensionToolRuntime.MEMORY_LIMIT_BYTES)
            context.setMaxStackSize(ExtensionToolRuntime.MAX_STACK_SIZE_BYTES)
            if (args == null) {
                context.compile(source, "candidate.js")
                return "null"
            }
            var calls = 0
            for ((number, method) in ScriptWire.methods.withIndex()) {
                context.globalObject.setProperty(method, JSCallFunction { values ->
                    val raw = values.firstOrNull() as? String ?: "{}"
                    if (++calls > ScriptWire.MAX_CALLS || raw.length > ScriptWire.MAX_TEXT) {
                        """{"ok":false,"code":"SDK_LIMIT"}"""
                    } else {
                        caller.send(Message.obtain(null, ScriptWire.CALL, number, 0).apply {
                            data = Bundle().apply { putString("request", raw) }
                        })
                        replies.poll(30, TimeUnit.SECONDS)?.let { MigrationPayload.read(it, "reply", migration) }
                            ?: """{"ok":false,"code":"EXECUTION_TIMEOUT"}"""
                    }
                })
            }
            val program = "globalThis.arguments = Object.freeze(JSON.parse(" +
                JsonPrimitive(args).toString() + "));\n" + source + "\n;"
            val value = try {
                context.evaluate(ExtensionSdkPrelude.diagnosticScript(program))
            } catch (failure: QuickJSException) {
                val code = runCatching { context.evaluate("__evoliaUncaught") as? String }.getOrNull()
                if (code != null && code in DraftToolTests.errorCodes) throw Rejected(code)
                throw failure
            }
            return when (value) {
                null -> JsonNull.toString()
                is JSObject -> context.stringify(value)
                is Number -> JsonPrimitive(value).toString()
                is Boolean -> JsonPrimitive(value).toString()
                is String -> JsonPrimitive(value).toString()
                else -> error("Unsupported value")
            }
        } finally { context.destroy() }
    }
}
