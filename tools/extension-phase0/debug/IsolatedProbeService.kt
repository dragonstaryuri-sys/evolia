package me.rerere.rikkahub.phase0

import android.app.Application
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.*
import android.os.Process
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.whl.quickjs.android.QuickJSLoader
import com.whl.quickjs.wrapper.JSCallFunction
import com.whl.quickjs.wrapper.QuickJSContext
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread

/** This debug-only service accepts fixed test selectors, never caller code or file paths. */
class IsolatedProbeService : Service() {
    companion object {
        const val QUICK_JS = 1
        const val PYTHON = 2
        const val BUSY = 3
        const val STOP = 4
        const val STARTED = 5
        const val RESULT = 6
    }

    private val inbox = Messenger(Handler(Looper.getMainLooper()) { message ->
        val reply = message.replyTo
        val task = message.what
        val process = "$packageName:phase0_runtime"
        // Android 36 appends the isolated service class to the manifest process name.
        check(Application.getProcessName() in setOf(process, "$process:${javaClass.name}"))
        check(message.sendingUid >= 0 && message.sendingUid != Process.myUid())
        if (task == STOP) {
            // Only this dedicated isolated process can reach this branch.
            Process.killProcess(Process.myPid())
        } else if (task in QUICK_JS..BUSY && reply != null) {
            thread(name = "phase0-fixed-task") {
                val report = measureProbe {
                    if (task == PYTHON) {
                        send(reply, STARTED, "python")
                        pythonProbe(applicationContext)
                    } else {
                        QuickJSLoader.init()
                        val context = QuickJSContext.create()
                        try {
                            context.setMemoryLimit(16 * 1024 * 1024)
                            context.setMaxStackSize(512 * 1024)
                            val value = context.evaluate("6 * 7").toString()
                            check(value == "42")
                            if (task == BUSY) {
                                context.globalObject.setProperty("started", JSCallFunction {
                                    send(reply, STARTED, "js=$value busy")
                                    true
                                })
                                // Finite upper bound even if the test runner disconnects.
                                context.evaluate("started(); var end = Date.now() + 4000; while (Date.now() < end) {}")
                            } else {
                                send(reply, STARTED, "js=$value")
                            }
                            "js=$value"
                        } finally {
                            context.destroy()
                        }
                    }
                }
                send(reply, RESULT, report)
            }
        }
        true
    })

    override fun onBind(intent: Intent): IBinder = inbox.binder

    private fun send(reply: Messenger, event: Int, text: String) {
        reply.send(Message.obtain(null, event, Process.myPid(), Process.myUid()).apply {
            data = Bundle().apply { putString("report", text) }
        })
    }
}

fun measureProbe(block: () -> String): String {
    val before = Debug.getPss()
    val start = SystemClock.elapsedRealtime()
    val result = runCatching(block).fold(
        onSuccess = { "ok=true $it" },
        onFailure = { error ->
            val reasons = generateSequence(error) { it.cause }.take(5).joinToString(" <- ") {
                "${it.javaClass.simpleName} ${it.message}"
            }
            val frames = error.stackTrace.take(6).joinToString(" <- ") { "${it.className}.${it.methodName}" }
            "ok=false " + reasons.replace('\n', ' ').take(420) + " at " + frames
        }
    )
    return "$result elapsedMs=${SystemClock.elapsedRealtime() - start} pssKiB=$before->${Debug.getPss()}"
}

/** Same Chaquopy platform and executor module as the host. Uses a disposable work directory. */
fun pythonProbe(context: Context): String {
    if (!Python.isStarted()) Python.start(AndroidPlatform(context))
    val py = Python.getInstance()
    val os = py.getModule("os")
    val cwd = os.callAttr("getcwd").toString()
    val dir = File(context.cacheDir, "phase0-py-${UUID.randomUUID()}")
    check(dir.mkdir())
    return try {
        val code = """
            from pathlib import Path
            import matplotlib.pyplot as plt
            Path('data.txt').write_text('午餐,12', encoding='utf-8')
            assert Path('data.txt').read_text(encoding='utf-8') == '午餐,12'
            plt.plot([1, 2], [12, 15])
        """.trimIndent()
        val result = py.getModule("executor").callAttr("execute", code, dir.absolutePath)
        val data = JSONObject(result.toString())
        check(!data.has("error")) { data.optString("error") }
        check(File(dir, "data.txt").readText() == "午餐,12")
        val image = File(dir, "figure.png")
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(image.absolutePath, options)
        check(options.outMimeType == "image/png" && options.outWidth > 0 && options.outHeight > 0)
        "data=verified pngBytes=${image.length()} size=${options.outWidth}x${options.outHeight}"
    } finally {
        os.callAttr("chdir", cwd)
        dir.deleteRecursively()
    }
}
