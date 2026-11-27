package me.rerere.ai.activity

import kotlinx.serialization.Serializable

/**
 * 活动事件来源。
 *
 * - [HARNESS]：Evolia 自己的执行流程产生的真实事件（上下文构建、工具执行等）。
 * - [PROVIDER]：模型 Provider 返回的进度更新（Progress Update）。
 * - [MESSAGE]：从已有消息节点（ToolCall / Reasoning）识别出的活动信息。
 */
enum class ActivitySource {
    HARNESS,
    PROVIDER,
    MESSAGE,
}

/**
 * 单个活动事件的生命周期状态。
 */
enum class ActivityStatus {
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

/**
 * Agent 活动类型。
 *
 * 与 [me.rerere.rikkahub.ui.components.chat.ActivityType]（已完成活动的展示分类）
 * 相互独立：本枚举描述**进行中**的活动阶段，后者描述**已完成**活动的展示聚合。
 *
 * 不要为了凑齐状态而创建实际上无法准确识别的活动类型。
 */
enum class AgentActivityType {
    /** 正在整理上下文 */
    CONTEXT_BUILDING,

    /** 正在压缩上下文（仅在真实发生压缩时上报） */
    CONTEXT_COMPACTING,

    /** 请求已发出，尚未收到模型响应 */
    WAITING_MODEL,

    /** 模型正在思考（Provider 明确进入 reasoning 阶段时） */
    REASONING,

    /** 模型 Provider 返回的进度更新（补充描述，不代表真实执行阶段） */
    PROVIDER_PROGRESS,

    /** 正在执行工具（以工具真实执行入口为开始时间） */
    TOOL_EXECUTING,

    /** 正在处理工具返回结果 */
    TOOL_PROCESSING,

    /** 正在组织最终回答 */
    REPLYING,

    /** 回合已完成 */
    COMPLETED,

    /** 执行失败 */
    FAILED,

    /** 已取消 */
    CANCELLED,
}

/**
 * 统一的 Agent Activity 事件。
 *
 * 与普通聊天消息 [me.rerere.ai.ui.UIMessage] 职责分离：活动事件**不写入聊天历史**，
 * 仅由内存态的 ActivityTracker 维护当前回合的活动状态与时间线，供 UI 展示。
 *
 * @param eventId 活动事件唯一标识
 * @param turnId 所属 Agent 对话回合
 * @param activityType 活动类型
 * @param source 活动来源
 * @param status 活动状态
 * @param title 展示标题
 * @param detail 可选的详细描述（如 Provider 进度文本、工具名称）
 * @param startTimeMs 开始时间（毫秒）
 * @param endTimeMs 结束时间（毫秒），null 表示仍在运行
 * @param toolName 工具名（仅 TOOL_EXECUTING 等工具相关事件有值）
 * @param param 操作对象（如 MCP / 扩展的内层工具名），供 UI 层生成参数化文案；仅展示用
 * @param parentEventId 父级事件 ID，可选
 */
@Serializable
data class ActivityEvent(
    val eventId: String,
    val turnId: String,
    val activityType: AgentActivityType,
    val source: ActivitySource,
    val status: ActivityStatus,
    val title: String,
    val detail: String? = null,
    val startTimeMs: Long,
    val endTimeMs: Long? = null,
    val toolName: String? = null,
    val param: String? = null,
    val parentEventId: String? = null,
) {
    /** 活动持续时间（毫秒），运行中返回 null */
    val durationMs: Long?
        get() = endTimeMs?.let { it - startTimeMs }

    /** 是否仍在运行 */
    val isRunning: Boolean
        get() = status == ActivityStatus.RUNNING
}
