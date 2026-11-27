package me.rerere.ai.activity

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * ActivityTracker 的行为验证：
 * - [ActivityTracker.currentActivity] 始终是真相（只反映运行中的事件）；
 * - [ActivityTracker.displayActivity] 在其上叠加「工具最短展示时长」，且只影响展示、不改变事件数据。
 *
 * 使用真实时间（模块内没有 coroutines-test）：展示窗口取 800ms，远大于调度抖动，避免负载下误判。
 * 测试方法一律用块体：JUnit4 要求返回 void，表达式体 `= runBlocking { 最后一行是 Long }` 会让整个类判无效。
 */
class ActivityTrackerTest {

    private val windowMs = 800L
    private val tracker = ActivityTracker("turn_test", minToolDisplayMs = windowMs)
    private val seen = Collections.synchronizedList(mutableListOf<ActivityEvent?>())

    private suspend fun startTool(name: String, param: String? = null): String = tracker.start(
        type = AgentActivityType.TOOL_EXECUTING,
        source = ActivitySource.HARNESS,
        title = "t",
        toolName = name,
        param = param,
    )

    private suspend fun startWaiting(): String = tracker.start(
        type = AgentActivityType.WAITING_MODEL,
        source = ActivitySource.HARNESS,
        title = "w",
    )

    private fun latest(): ActivityEvent? = synchronized(seen) { seen.lastOrNull() }

    private fun snapshot(): List<ActivityEvent?> = synchronized(seen) { seen.toList() }

    private fun isTool(e: ActivityEvent?) = e?.activityType == AgentActivityType.TOOL_EXECUTING

    private fun isHeldTool(e: ActivityEvent?) = isTool(e) && !e!!.isRunning

    /** 轮询直到展示流最新值满足条件；返回首次满足的时刻，超时则失败。 */
    private suspend fun awaitDisplay(timeoutMs: Long = 3000, cond: (ActivityEvent?) -> Boolean): Long {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond(latest())) return System.currentTimeMillis()
            delay(10)
        }
        throw AssertionError(
            "displayActivity never satisfied within ${timeoutMs}ms; seen=" +
                snapshot().map { "${it?.activityType}/${it?.toolName}/${it?.status}" }
        )
    }

    @Test
    fun `default minimum tool display is 600ms`() {
        assertEquals(600L, ActivityTracker.DEFAULT_MIN_TOOL_DISPLAY_MS)
    }

    @Test
    fun `fast tool stays on the pill for the minimum window while real activity moves on`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val startedAt = System.currentTimeMillis()
                val id = startTool("peek_user")
                tracker.complete(id) // 毫秒级完成的快速工具
                startWaiting() // 后台立刻进入下一轮等待，不被展示保留拖慢

                // 真实当前活动已经是「等待模型」，不受展示保留影响
                assertEquals(AgentActivityType.WAITING_MODEL, tracker.currentActivity.value?.activityType)

                // 胶囊在窗口内继续显示这个工具，且事件数据是真实的：状态已完成、带真实结束时间
                awaitDisplay { isHeldTool(it) }
                val held = latest()!!
                assertEquals("peek_user", held.toolName)
                assertEquals(ActivityStatus.COMPLETED, held.status)
                assertTrue("tool really ended long before the window", held.endTimeMs!! - startedAt < windowMs / 2)

                // 窗口结束后才交还给真实当前活动
                val handedOverAt = awaitDisplay { it?.activityType == AgentActivityType.WAITING_MODEL }
                assertTrue(
                    "handed over ${handedOverAt - startedAt}ms after start, expected >= $windowMs",
                    handedOverAt - startedAt >= windowMs
                )
                assertTrue(latest()!!.isRunning)
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `tool that already ran longer than the window is not held`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val id = startTool("search_web")
                delay(windowMs + 150) // 慢工具：真实执行时间已超过展示窗口
                tracker.complete(id)
                startWaiting()
                awaitDisplay { it?.activityType == AgentActivityType.WAITING_MODEL }
                delay(150)
                assertFalse(
                    "slow tool must not be re-emitted as a held completed event",
                    snapshot().any { isHeldTool(it) && it?.status == ActivityStatus.COMPLETED }
                )
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `a newly started tool preempts the hold instead of queuing behind it`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val first = startTool("get_mcp_tool_schema")
                tracker.complete(first)
                val second = startTool("call_mcp_tool", param = "get_weather")
                awaitDisplay { it?.toolName == "call_mcp_tool" && it!!.isRunning }

                // 新工具真实执行期间展示的就是它，上一个工具的保留已被顶替
                delay(150)
                val shown = latest()!!
                assertEquals("call_mcp_tool", shown.toolName)
                assertTrue(shown.isRunning)
                assertEquals("get_weather", shown.param)

                // 新工具完成后，轮到它自己的保留窗口
                tracker.complete(second)
                awaitDisplay { it?.toolName == "call_mcp_tool" && isHeldTool(it) }
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `finishTurn ends the hold immediately`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val id = startTool("peek_user")
                tracker.complete(id)
                awaitDisplay { isHeldTool(it) }
                val finishedAt = System.currentTimeMillis()
                tracker.finishTurn()
                val clearedAt = awaitDisplay { it == null }
                assertTrue(
                    "hold must end on finishTurn, took ${clearedAt - finishedAt}ms",
                    clearedAt - finishedAt < windowMs / 2
                )
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `cancelAll ends the hold immediately`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val id = startTool("peek_user")
                tracker.complete(id)
                awaitDisplay { isHeldTool(it) }
                val cancelledAt = System.currentTimeMillis()
                tracker.cancelAll()
                val clearedAt = awaitDisplay { it == null }
                assertTrue(clearedAt - cancelledAt < windowMs / 2)
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `failed tool is not held`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val id = startTool("search_web")
                tracker.fail(id, detail = "timeout")
                awaitDisplay { it == null }
                delay(150)
                // 失败不是「成功执行过的工具」，不在胶囊上保留
                assertFalse(snapshot().any { isTool(it) && it?.status == ActivityStatus.FAILED })
                assertEquals(ActivityStatus.FAILED, tracker.events.value.last().status)
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `currentActivity stays truthful and is never affected by the hold`() {
        runBlocking {
            val id = startTool("peek_user")
            assertTrue(tracker.currentActivity.value!!.isRunning)
            tracker.complete(id)
            // 事件一结束，真实当前活动立即置空——保留只存在于展示流
            assertNull(tracker.currentActivity.value)
            val event = tracker.events.value.last()
            assertEquals(ActivityStatus.COMPLETED, event.status)
            assertEquals(id, event.eventId)
            assertTrue("duration is the real one", event.durationMs != null && event.durationMs!! >= 0L)
        }
    }

    @Test
    fun `start passes param through to the event`() {
        runBlocking {
            val id = startTool("call_mcp_tool", param = "get_weather")
            val event = tracker.events.value.single()
            assertEquals(id, event.eventId)
            assertEquals("get_weather", event.param)
            assertEquals("get_weather", tracker.currentActivity.value?.param)
        }
    }
}
