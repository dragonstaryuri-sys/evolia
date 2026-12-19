package me.rerere.ai.activity

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * ActivityTracker 的行为验证：
 * - [ActivityTracker.currentActivity] 始终是真相（只反映运行中的事件）；
 * - [ActivityTracker.displayActivity] 在其上叠加「工具后等待延续」与「工具最短展示时长」两条
 *   展示规则，且只影响展示、不改变存储事件数据。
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

    /** 工具后等待延续态：同一事件的运行态副本（同 eventId、RUNNING、无结束时间）。 */
    private fun isContinuation(e: ActivityEvent?, id: String) =
        e?.eventId == id && e.activityType == AgentActivityType.TOOL_EXECUTING && e.isRunning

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
    fun `waiting after a completed tool continues the tool display with running timer`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val id = startTool("search_web")
                delay(50)
                tracker.complete(id)
                // 执行态和等待延续态的 ID 与状态相同。先观察中间的完成态，避免命中旧的执行态。
                awaitDisplay { it?.eventId == id && isHeldTool(it) }
                startWaiting() // 工具结果发回模型，进入下一轮等待

                // 真实当前活动是「等待模型」，不受展示层影响
                assertEquals(AgentActivityType.WAITING_MODEL, tracker.currentActivity.value?.activityType)

                // 胶囊延续显示刚才的工具：运行态副本（同 eventId、RUNNING、无结束时间）→ 计时从工具开始时刻继续累计
                awaitDisplay { isContinuation(it, id) }
                val shown = latest()!!
                assertEquals("search_web", shown.toolName)
                assertNull("continuation copy has no end time", shown.endTimeMs)

                // 存储事件仍是真实值：COMPLETED + 真实结束时间
                val stored = tracker.events.value.last { it.eventId == id }
                assertEquals(ActivityStatus.COMPLETED, stored.status)
                assertNotNull(stored.endTimeMs)
                assertEquals(stored.startTimeMs, shown.startTimeMs)
                assertTrue(stored.endTimeMs!! > stored.startTimeMs)
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `slow tool also continues during the next waiting`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val id = startTool("search_web")
                delay(windowMs + 150) // 慢工具：真实执行时间已超过最短展示窗口
                tracker.complete(id)
                startWaiting()
                // 延续不受最短展示窗口限制：等待期间同样延续慢工具（计时继续走）
                awaitDisplay { isContinuation(it, id) }
                delay(150)
                assertEquals(id, latest()?.eventId)
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `first waiting without any tool shows waiting normally`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                startWaiting() // 用户刚发消息、尚无任何工具 → 首轮等待照常显示
                awaitDisplay { it?.activityType == AgentActivityType.WAITING_MODEL && it.isRunning }
                delay(150)
                assertFalse(snapshot().any { isTool(it) })
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `failed tool falls back to the waiting display`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val id = startTool("search_web")
                tracker.fail(id, detail = "timeout")
                startWaiting()
                // 失败的工具不延续，胶囊回退真实当前活动「等待响应」
                awaitDisplay { it?.activityType == AgentActivityType.WAITING_MODEL && it.isRunning }
                delay(150)
                assertTrue(latest()?.activityType == AgentActivityType.WAITING_MODEL)
                assertEquals(AgentActivityType.WAITING_MODEL, tracker.currentActivity.value?.activityType)
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `continuation ends when the waiting completes`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val id = startTool("peek_user")
                tracker.complete(id)
                val waitingId = startWaiting()
                awaitDisplay { isContinuation(it, id) }
                delay(windowMs + 100) // 等待持续一段真实时间，期间延续不超时
                assertEquals(id, latest()?.eventId)
                tracker.complete(waitingId) // 首 chunk 到达，等待结束
                awaitDisplay { it == null } // 回退消息推导态（展示流置空）
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `finishTurn ends the continuation immediately`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val id = startTool("peek_user")
                tracker.complete(id)
                startWaiting()
                awaitDisplay { isContinuation(it, id) }
                val finishedAt = System.currentTimeMillis()
                tracker.finishTurn()
                val clearedAt = awaitDisplay { it == null }
                assertTrue(
                    "continuation must end on finishTurn, took ${clearedAt - finishedAt}ms",
                    clearedAt - finishedAt < windowMs / 2
                )
            } finally {
                job.cancel()
            }
        }
    }

    @Test
    fun `cancelAll ends the continuation immediately`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val id = startTool("peek_user")
                tracker.complete(id)
                startWaiting()
                awaitDisplay { isContinuation(it, id) }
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
    fun `each tool round continues its own tool during the following waiting`() {
        runBlocking {
            val job = launch(Dispatchers.Default) { tracker.displayActivity.collect { seen.add(it) } }
            try {
                val first = startTool("peek_user")
                tracker.complete(first)
                val firstWaiting = startWaiting()
                awaitDisplay { isContinuation(it, first) } // 第一轮等待延续第一个工具
                tracker.complete(firstWaiting)
                val second = startTool("call_mcp_tool", param = "get_weather")
                awaitDisplay { it?.toolName == "call_mcp_tool" && it.isRunning } // 新工具立即顶替
                tracker.complete(second)
                startWaiting()
                awaitDisplay { isContinuation(it, second) } // 第二轮等待延续第二个工具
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
