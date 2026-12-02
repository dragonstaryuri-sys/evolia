package me.rerere.rikkahub.ui.components.chat

import me.rerere.ai.activity.ActivityEvent
import me.rerere.ai.activity.ActivitySource
import me.rerere.ai.activity.ActivityStatus
import me.rerere.ai.activity.AgentActivityType
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [mergeTimelineEntries] 的时间线合并规则验证（纯 JVM，无 Compose 依赖）：
 * - 早期阶段前置、最终阶段后置，partEntries 保持中位顺序（原有行为回归）；
 * - 首个 Harness 工具执行之后的 WAITING_MODEL 不单独成行（2026-12-02）：
 *   工具循环内每轮等待都会产生一条，避免「等待响应」堆在时间线顶部。
 */
class TimelineMergeTest {

    private var seq = 0L
    private val now = System.currentTimeMillis()

    private fun event(
        type: AgentActivityType,
        source: ActivitySource = ActivitySource.HARNESS,
        status: ActivityStatus = ActivityStatus.COMPLETED,
        toolName: String? = null,
    ): ActivityEvent {
        seq += 1
        return ActivityEvent(
            eventId = "evt_$seq",
            turnId = "turn_test",
            activityType = type,
            source = source,
            status = status,
            title = "t$seq",
            startTimeMs = now,
            endTimeMs = if (status == ActivityStatus.RUNNING) null else now + 5,
            toolName = toolName,
        )
    }

    private fun phases(entries: List<TimelineEntry>) =
        entries.filterIsInstance<TimelineEntry.Phase>().map { it.phaseType }

    @Test
    fun `waiting phases after the first tool are dropped from the timeline`() {
        val events = listOf(
            event(AgentActivityType.CONTEXT_BUILDING),
            event(AgentActivityType.WAITING_MODEL), // 首段等待：保留
            event(AgentActivityType.TOOL_EXECUTING, toolName = "search_web"),
            event(AgentActivityType.WAITING_MODEL), // 工具循环内的等待：过滤
            event(AgentActivityType.TOOL_EXECUTING, toolName = "fetch_url_content"),
            event(AgentActivityType.WAITING_MODEL), // 第二轮等待：过滤
            event(AgentActivityType.REPLYING), // 最终阶段：后置
        )
        val merged = mergeTimelineEntries(emptyList(), events)
        assertEquals(
            listOf(
                AgentActivityType.CONTEXT_BUILDING,
                AgentActivityType.WAITING_MODEL,
                AgentActivityType.REPLYING,
            ),
            phases(merged)
        )
    }

    @Test
    fun `all waiting phases are kept when the turn has no tool`() {
        val events = listOf(
            event(AgentActivityType.CONTEXT_BUILDING),
            event(AgentActivityType.WAITING_MODEL),
            event(AgentActivityType.WAITING_MODEL),
        )
        val merged = mergeTimelineEntries(emptyList(), events)
        assertEquals(
            listOf(
                AgentActivityType.CONTEXT_BUILDING,
                AgentActivityType.WAITING_MODEL,
                AgentActivityType.WAITING_MODEL,
            ),
            phases(merged)
        )
    }

    @Test
    fun `waiting after a failed tool is dropped as well`() {
        val events = listOf(
            event(AgentActivityType.WAITING_MODEL),
            event(AgentActivityType.TOOL_EXECUTING, toolName = "search_web", status = ActivityStatus.FAILED),
            event(AgentActivityType.WAITING_MODEL),
        )
        val merged = mergeTimelineEntries(emptyList(), events)
        assertEquals(listOf(AgentActivityType.WAITING_MODEL), phases(merged))
    }

    @Test
    fun `provider progress after tools is not dropped`() {
        val events = listOf(
            event(AgentActivityType.TOOL_EXECUTING, toolName = "search_web"),
            event(
                AgentActivityType.PROVIDER_PROGRESS,
                source = ActivitySource.PROVIDER,
                status = ActivityStatus.RUNNING,
            ),
            event(AgentActivityType.WAITING_MODEL),
        )
        val merged = mergeTimelineEntries(emptyList(), events)
        assertEquals(listOf(AgentActivityType.PROVIDER_PROGRESS), phases(merged))
    }

    @Test
    fun `part entries stay in the middle between early and late phases`() {
        val toolRow = TimelineEntry.ToolCall(
            id = "tool_1",
            toolName = "search_web",
            displayName = "联网搜索",
            argumentsText = "{}",
            resultText = null,
        )
        val events = listOf(
            event(AgentActivityType.CONTEXT_BUILDING),
            event(AgentActivityType.WAITING_MODEL),
            event(AgentActivityType.TOOL_EXECUTING, toolName = "search_web"),
            event(AgentActivityType.WAITING_MODEL),
            event(AgentActivityType.REPLYING),
        )
        val merged = mergeTimelineEntries(listOf(toolRow), events)
        assertEquals(
            listOf(AgentActivityType.CONTEXT_BUILDING, AgentActivityType.WAITING_MODEL),
            phases(merged.take(2))
        )
        assertEquals(toolRow, merged[2])
        assertEquals(listOf(AgentActivityType.REPLYING), phases(merged.drop(3)))
    }

    @Test
    fun `empty activity events returns part entries unchanged`() {
        val reasoning = TimelineEntry.Reasoning(id = "r1", content = "c", durationMs = 10)
        assertEquals(listOf<TimelineEntry>(reasoning), mergeTimelineEntries(listOf(reasoning), emptyList()))
    }
}
