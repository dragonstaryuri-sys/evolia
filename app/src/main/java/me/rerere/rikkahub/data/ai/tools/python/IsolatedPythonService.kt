package me.rerere.rikkahub.data.ai.tools.python

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.Process
import com.chaquo.python.Python
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import me.rerere.rikkahub.data.ai.tools.python.wire.PythonExchange

/** One interpreter per isolated UID. Never initialize AndroidPlatform or open app storage. */
class IsolatedPythonService : Service() {
    private val claimed = AtomicBoolean()

    private fun terminate() {
        if (Process.isIsolated()) Process.killProcess(Process.myPid())
    }

    @Suppress("DEPRECATION")
    private val inbox = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (!Process.isIsolated() || message.sendingUid != applicationInfo.uid) return@Handler true
        when (message.what) {
            PythonExchange.STOP -> terminate()
            PythonExchange.RUN -> {
                val socket = message.data.getParcelable<ParcelFileDescriptor>("socket") ?: return@Handler true
                val owner = message.replyTo?.binder
                if (owner == null || !claimed.compareAndSet(false, true)) {
                    socket.close()
                    return@Handler true
                }
                thread(name = "Python-job") {
                    try {
                        socket.use {
                            owner.linkToDeath({ terminate() }, 0)
                            startRuntime()
                            Python.getInstance().getModule("isolated_runtime").callAttr("run", it.fd)
                        }
                    } catch (_: Throwable) {
                        // Closing the channel without a complete response aborts the host transaction.
                    } finally {
                        terminate()
                    }
                }
            }
        }
        true
    })

    private fun startRuntime() {
        check(Process.isIsolated() && !Python.isStarted())
        for (library in listOf(
            "crypto_chaquopy", "ssl_chaquopy", "sqlite3_chaquopy",
            "crypto_python", "ssl_python", "sqlite3_python",
            "python3.11", "python3", "chaquopy_java", "c++_shared", "gfortran.so.3", "openblas",
        )) System.loadLibrary(library)
        val info = applicationInfo
        Python.start(object : Python.Platform() {
            override fun getPath() = info.sourceDir + "/assets/py:" + info.nativeLibraryDir
        })
    }

    override fun onBind(intent: Intent): IBinder? = inbox.binder.takeIf { Process.isIsolated() }
    override fun onDestroy() {
        super.onDestroy()
        terminate()
    }
}
