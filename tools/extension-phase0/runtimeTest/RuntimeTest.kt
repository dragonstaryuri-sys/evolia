package me.rerere.rikkahub.phase0

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import me.rerere.rikkahub.phase0.IsolatedProbeService.Companion as Probe
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class RuntimeTest {
    private val host = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun pythonHostControl() {
        val result = measureProbe { pythonProbe(host) }
        evidence("hostPython uid=${Process.myUid()} $result")
        assertTrue(result, result.startsWith("ok=true"))
    }

    @Test fun pythonIsolated() {
        runTask(Probe.PYTHON)
    }

    @Test fun quickJsTimeoutAndRestart() {
        val old = runTask(Probe.BUSY)
        val fresh = runTask(Probe.QUICK_JS)
        assertNotEquals(old, fresh)
    }

    private data class Reply(val event: Int, val pid: Int, val uid: Int, val detail: String)

    private fun runTask(task: Int): Int {
        val started = SystemClock.elapsedRealtime()
        val connections = LinkedBlockingQueue<IBinder>()
        val responses = LinkedBlockingQueue<Reply>()
        val died = CountDownLatch(1)
        val inbox = Messenger(Handler(Looper.getMainLooper()) { msg ->
            responses.offer(Reply(msg.what, msg.arg1, msg.arg2, msg.data.getString("report").orEmpty()))
            true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                connections.offer(service)
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        val intent = Intent(host, IsolatedProbeService::class.java)
        check(host.bindService(intent, connection, Context.BIND_AUTO_CREATE))
        try {
            val binder = checkNotNull(connections.poll(10, TimeUnit.SECONDS)) { "No bind for task $task" }
            binder.linkToDeath({ died.countDown() }, 0)
            val service = Messenger(binder)
            fun send(what: Int) = service.send(Message.obtain(null, what).apply { replyTo = inbox })
            send(task)
            val first = checkNotNull(responses.poll(10, TimeUnit.SECONDS)) { "No start for task $task" }
            evidence("task=$task hostUid=${Process.myUid()} pid=${first.pid} uid=${first.uid} " +
                "startMs=${SystemClock.elapsedRealtime() - started} ${first.detail}")
            assertNotEquals(Process.myPid(), first.pid)
            assertNotEquals(Process.myUid(), first.uid)
            check(first.event == Probe.STARTED) { first.detail }
            if (task == Probe.BUSY) {
                val busy = SystemClock.elapsedRealtime()
                check(responses.poll(350, TimeUnit.MILLISECONDS) == null) { "JS ended before deadline" }
                check(binder.isBinderAlive)
                send(Probe.STOP)
                check(died.await(3, TimeUnit.SECONDS) && !binder.isBinderAlive)
                evidence("busyPid=${first.pid} binderDead=true elapsedMs=${SystemClock.elapsedRealtime() - busy}")
            } else {
                val result = checkNotNull(responses.poll(35, TimeUnit.SECONDS)) { "No reply for task $task" }
                check(result.event == Probe.RESULT && result.pid == first.pid)
                evidence("task=$task pid=${result.pid} ${result.detail}")
                send(Probe.STOP)
                check(died.await(3, TimeUnit.SECONDS))
                assertTrue(result.detail, result.detail.startsWith("ok=true"))
            }
            return first.pid
        } finally {
            host.unbindService(connection)
        }
    }
}
