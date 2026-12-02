package me.rerere.ai.activity

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * 活动事件上报接口，由 [ActivityTracker] 实现。
 *
 * GenerationHandler / Provider 层通过本接口上报事件，不直接依赖 tracker 实现，
 * 便于在单元测试中传入 fake 实现。
 */
interface ActivitySink {
    suspend fun start(
        type: AgentActivityType,
        source: ActivitySource,
        title: String,
        detail: String? = null,
        toolName: String? = null,
        param: String? = null,
    ): String

    suspend fun complete(eventId: String)
    suspend fun fail(eventId: String, detail: String? = null)
    suspend fun emitProgress(title: String, detail: String? = null)
    suspend fun finishTurn()
    suspend fun cancelAll()
}

/**
 * 单个 Agent 回合的活动事件追踪器（内存态，不持久化）。
 *
 * 职责：
 * - 接收 Harness / Provider / Message 来源的活动事件；
 * - 维护本回合事件的有序列表（时间线）；
 * - 推导「当前活动」（[currentActivity]）：最新的 RUNNING Harness 事件 > 最新的 RUNNING Provider 进度 > null；
 * - 推导「胶囊展示活动」（[displayActivity]）：在当前活动之上叠加工具最短展示时长；
 * - 提供统一的生命周期收尾（完成 / 失败 / 取消），避免 ActivityPill 永久停留在「正在执行」。
 *
 * 线程安全：所有写操作通过 [Mutex] 串行化，可在工具并发执行时安全调用。
 *
 * 本类不依赖 Android API，便于在 JVM 单元测试中验证。
 */
class ActivityTracker(
    val turnId: String,
    /**
     * 工具事件的最短胶囊展示时长（毫秒）。快速工具（毫秒级完成）从真实开始时刻起至少展示这么久，
     * 避免一闪而过完全看不见。只影响 [displayActivity]，不延迟任何真实执行。
     */
    private val minToolDisplayMs: Long = DEFAULT_MIN_TOOL_DISPLAY_MS,
) : ActivitySink {
    private val mutex = Mutex()
    private val seq = AtomicLong(0)

    private val _events = MutableStateFlow<List<ActivityEvent>>(emptyList())
    val events: StateFlow<List<ActivityEvent>> = _events.asStateFlow()

    private val _currentActivity = MutableStateFlow<ActivityEvent?>(null)

    /** 真实当前活动：只反映仍在运行的事件，事件结束立即切换 / 置空。 */
    val currentActivity: StateFlow<ActivityEvent?> = _currentActivity.asStateFlow()

    /** 回合已收尾（finishTurn / cancelAll），此后不再做最短展示保留。 */
    private val _turnEnded = MutableStateFlow(false)

    /**
     * 胶囊展示用的当前活动：[currentActivity] + 两条展示层规则。
     *
     * 规则一「工具后等待延续」：工具结果发回模型、等待下一轮响应（WAITING_MODEL）期间，
     * 继续展示刚才那个**已成功完成**的工具——以运行态副本（status=RUNNING、endTimeMs=null）发出，
     * eventId / startTimeMs 保持真实值，UI 计时器从工具真实开始时刻继续累计。
     * 目的：一轮里不反复出现「等待响应」让用户误以为要多次等待 AI。首轮等待（尚无任何工具）
     * 与工具失败时不延续，回退真实当前活动。
     *
     * 规则二「工具最短展示时长」：快速工具真实结束后，从其开始时刻起不满 [minToolDisplayMs]
     * 的，继续展示到满为止（此时事件是 COMPLETED，UI 不显示计时），之后再切回真实当前活动。
     *
     * 共同约束：
     * - 只保留**已成功完成**的工具；失败 / 取消的不保留；
     * - 有新工具开始执行时立即切换（新工具优先于上一个工具的保留），不排队累加；
     * - 回合收尾（finishTurn / cancelAll）后不再保留、不再延续；
     * - 延续与保留都只存在于本展示流——存储事件（[events]）与真实当前活动（[currentActivity]）
     *   的状态与时间戳永远真实，也不得为此延迟真实执行流。
     *
     * 基于事件列表冷流推导：每次事件变化都会重新求值并重新武装到期定时，到期后按最新事件重算。
     * 回合收尾信号单独合并进来——收尾时若已无运行中事件，事件列表本身不会变化。
     * 延续目标是运行态副本，发出后流挂起等待下次事件变化（等待完成 / 新事件 / 收尾时重启重算）；
     * 延续期间的计时刷新由 UI 侧驱动，不依赖本流重发。
     */
    val displayActivity: Flow<ActivityEvent?> = combine(_events, _turnEnded) { events, _ -> events }
        .flatMapLatest { events ->
            flow {
                var current = events
                while (true) {
                    val now = System.currentTimeMillis()
                    val target = displayCurrent(current, now)
                    emit(target)
                    val remaining = holdRemainingMs(target, now) ?: return@flow
                    delay(remaining)
                    current = _events.value
                }
            }
        }

    private fun newId(): String = "evt_${turnId}_${seq.incrementAndGet()}"

    private fun recomputeCurrent(events: List<ActivityEvent>) {
        _currentActivity.value = computeCurrent(events)
    }

    /** 最新的 RUNNING Harness 事件 > 最新的 RUNNING Provider 进度 > null */
    private fun computeCurrent(events: List<ActivityEvent>): ActivityEvent? {
        val running = events.filter { it.isRunning }
        val harness = running.lastOrNull { it.source == ActivitySource.HARNESS }
        val progress = running.lastOrNull { it.source == ActivitySource.PROVIDER }
        return harness ?: progress
    }

    /**
     * 胶囊展示活动：真实当前活动，叠加「工具后等待延续」与「最短展示窗口」两条展示层规则。
     */
    private fun displayCurrent(events: List<ActivityEvent>, now: Long): ActivityEvent? {
        val current = computeCurrent(events)
        // 有工具正在执行（或回合已收尾）时不做保留：新工具立即顶替上一个工具
        if (_turnEnded.value || current?.activityType == AgentActivityType.TOOL_EXECUTING) return current
        // 工具结果发回模型、等待下一轮响应：延续展示刚才那个已成功的工具（运行态副本，
        // eventId/startTimeMs 保持真实值 → 计时从工具开始时刻继续累计），避免一轮里
        // 反复出现「等待响应」。首轮等待（无前置工具）与工具失败时不延续，回退真实当前活动。
        if (current?.activityType == AgentActivityType.WAITING_MODEL) {
            val lastTool = events.lastOrNull {
                it.activityType == AgentActivityType.TOOL_EXECUTING && it.source == ActivitySource.HARNESS
            }
            if (lastTool != null && lastTool.status == ActivityStatus.COMPLETED) {
                return lastTool.copy(status = ActivityStatus.RUNNING, endTimeMs = null)
            }
            return current
        }
        // 最短展示窗口：等待尚未启动的间隙等场景，快速工具多停留一小会儿（COMPLETED，不显示计时）
        val lastTool = events.lastOrNull {
            it.activityType == AgentActivityType.TOOL_EXECUTING && it.source == ActivitySource.HARNESS
        }
        val holding = lastTool != null && lastTool.status == ActivityStatus.COMPLETED &&
            now - lastTool.startTimeMs < minToolDisplayMs
        return if (holding) lastTool else current
    }

    /** 若 [target] 处于保留展示中，返回距离窗口结束的剩余毫秒数；否则 null。 */
    private fun holdRemainingMs(target: ActivityEvent?, now: Long): Long? {
        if (target == null || target.isRunning) return null
        val remaining = minToolDisplayMs - (now - target.startTimeMs)
        return remaining.takeIf { it > 0L }
    }

    private suspend fun mutate(block: (MutableList<ActivityEvent>) -> Unit) {
        mutex.withLock {
            val list = _events.value.toMutableList()
            block(list)
            _events.value = list
            recomputeCurrent(list)
        }
    }

    /**
     * 开始一个活动事件，返回其 eventId（用于后续 complete/fail/cancel）。
     */
    override suspend fun start(
        type: AgentActivityType,
        source: ActivitySource,
        title: String,
        detail: String?,
        toolName: String?,
        param: String?,
    ): String {
        val id = newId()
        val now = System.currentTimeMillis()
        mutate { list ->
            list += ActivityEvent(
                eventId = id,
                turnId = turnId,
                activityType = type,
                source = source,
                status = ActivityStatus.RUNNING,
                title = title,
                detail = detail,
                startTimeMs = now,
                toolName = toolName,
                param = param,
            )
        }
        return id
    }

    /** 完成指定事件（记录结束时间与耗时）。 */
    override suspend fun complete(eventId: String) {
        val now = System.currentTimeMillis()
        mutate { list ->
            val idx = list.indexOfFirst { it.eventId == eventId }
            if (idx >= 0 && list[idx].isRunning) {
                list[idx] = list[idx].copy(status = ActivityStatus.COMPLETED, endTimeMs = now)
            }
        }
    }

    /** 标记指定事件失败。 */
    override suspend fun fail(eventId: String, detail: String?) {
        val now = System.currentTimeMillis()
        mutate { list ->
            val idx = list.indexOfFirst { it.eventId == eventId }
            if (idx >= 0 && list[idx].isRunning) {
                list[idx] = list[idx].copy(
                    status = ActivityStatus.FAILED,
                    endTimeMs = now,
                    detail = detail ?: list[idx].detail,
                )
            }
        }
    }

    /** 取消指定事件；不传则取消全部 RUNNING 事件。 */
    suspend fun cancel(eventId: String? = null) {
        if (eventId == null) _turnEnded.value = true
        val now = System.currentTimeMillis()
        mutate { list ->
            val indices = if (eventId == null) {
                list.indices.filter { list[it].isRunning }
            } else {
                list.indexOfFirst { it.eventId == eventId }.let { if (it >= 0) listOf(it) else emptyList() }
            }
            indices.forEach { idx ->
                if (list[idx].isRunning) {
                    list[idx] = list[idx].copy(status = ActivityStatus.CANCELLED, endTimeMs = now)
                }
            }
        }
    }

    /**
     * 接收 Provider 返回的进度更新。
     *
     * 规则：与上一条 PROVIDER_PROGRESS 文本相同则忽略（节流，避免高频刷新）；
     * 否则把上一条仍在运行的进度事件标记完成，再追加新的 RUNNING 进度事件。
     */
    override suspend fun emitProgress(title: String, detail: String?) {
        mutate { list ->
            val lastProgress = list.lastOrNull { it.activityType == AgentActivityType.PROVIDER_PROGRESS }
            if (lastProgress != null && lastProgress.detail == detail && lastProgress.title == title) {
                return@mutate // 文本未变化，忽略
            }
            val now = System.currentTimeMillis()
            // 完成上一条仍在运行的进度
            val lastRunningIdx = list.indexOfLast {
                it.activityType == AgentActivityType.PROVIDER_PROGRESS && it.isRunning
            }
            if (lastRunningIdx >= 0) {
                list[lastRunningIdx] = list[lastRunningIdx].copy(
                    status = ActivityStatus.COMPLETED, endTimeMs = now
                )
            }
            list += ActivityEvent(
                eventId = newId(),
                turnId = turnId,
                activityType = AgentActivityType.PROVIDER_PROGRESS,
                source = ActivitySource.PROVIDER,
                status = ActivityStatus.RUNNING,
                title = title,
                detail = detail,
                startTimeMs = now,
            )
        }
    }

    /**
     * 回合正常结束：把所有仍在运行的事件标记为完成。
     */
    override suspend fun finishTurn() {
        _turnEnded.value = true
        val now = System.currentTimeMillis()
        mutate { list ->
            list.indices.forEach { idx ->
                if (list[idx].isRunning) {
                    list[idx] = list[idx].copy(status = ActivityStatus.COMPLETED, endTimeMs = now)
                }
            }
        }
    }

    /**
     * 回合被取消：把所有仍在运行的事件标记为取消。
     */
    override suspend fun cancelAll() = cancel(eventId = null)

    companion object {
        /** 工具事件最短胶囊展示时长的默认值。 */
        const val DEFAULT_MIN_TOOL_DISPLAY_MS = 600L
    }
}
