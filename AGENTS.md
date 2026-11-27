# agents.md

> 本文件记录 Evolia 项目中对后续开发有长期价值的架构约定与接入方式。
> 修改核心执行流程、消息结构或 Activity 展示前，请先阅读相关章节。

---

## 1. Agent Activity 实时活动状态体系

### 1.1 设计目标与原则

让用户在 Agent 执行任务过程中，实时看到「当前正在做什么 + 已持续多久」，并在回合结束后查看本轮活动时间线。

核心原则（务必遵守）：

- **不增加专门的状态生成模型**：活动状态由 Evolia 自己的 Harness 根据真实执行行为产生，不额外调用模型、不产生额外 Token。
- **Harness 真实事件优先，Provider 进度是补充**：模型返回的 Progress Update 只补充自然语言描述，**绝不**伪造/覆盖真实工具执行状态。模型说「准备搜索」但工具未真正启动时，不得显示「正在搜索」。
- **四类内容分离**：思考摘要（Thought Summary）、Provider 原始推理文本（`reasoning_content`）、模型进度更新（Progress Update）、Harness 真实执行事件（Harness Activity）是不同数据类型，不得混为一种消息。注意：`ModelAbility` 目前只保留 `TOOL` 与 `REASONING`，不再为前三类定义独立能力枚举（内测阶段已移除）。
- **活动事件 ≠ 聊天消息**：活动事件不写入聊天历史、不增加上下文长度，仅由内存态 tracker 维护当前回合。
- **不伪造状态**：不为了显示更多状态而人为拆分执行阶段；无法从真实流程确认的状态不要上报。

### 1.2 统一入口

包：`me.rerere.ai.activity`（纯 Kotlin，无 Android 依赖，可 JVM 单测）。

- `ActivityEvent`：统一活动事件数据结构（见 §1.3）。
- `ActivitySink`：事件上报接口（`start / complete / fail / emitProgress / finishTurn / cancelAll`）。GenerationHandler 与 Provider 层通过本接口上报，不直接依赖实现，便于测试注入 fake。
- `ActivityTracker(turnId)`：`ActivitySink` 的内存态实现，维护本回合事件列表与「当前活动」推导。

UI 侧数据流（与聊天消息流并行，互不污染）：

```
GenerationHandler ──ActivitySink──▶ ActivityTracker ──┐
Provider 进度 (MessageChunk.progress) ────────────────┤
                                                      ▼
                              ChatService.activityTrackers (Map<Uuid, ActivityTracker>)
                                                      │
                                          ChatVM.currentActivity / activityEvents
                                                      │
                                          ChatPage → ChatList → ChatMessageTurn
                                                      │
                                          ActivityPill（当前活动+计时）/ ActivityTimelineSheet（时间线）
```

- `turnId` 由 `ChatService` 生成：`"turn_${conversationId}_${System.currentTimeMillis()}"`。
- tracker 以 `conversationId` 为 key 存入 `ChatService.activityTrackers`，新一轮生成时覆盖旧值，避免上一轮污染下一轮。
- UI 侧仅在 `loading && index == 0` 的回合注入实时活动，历史回合不受影响。

### 1.3 ActivityEvent 数据结构

```kotlin
@Serializable data class ActivityEvent(
    eventId: String,          // 事件唯一标识
    turnId: String,           // 所属回合
    activityType: AgentActivityType,
    source: ActivitySource,   // HARNESS / PROVIDER / MESSAGE
    status: ActivityStatus,   // RUNNING / COMPLETED / FAILED / CANCELLED
    title: String,            // 兜底标题（数据层硬编码中文；UI 层能解析出本地化文案时不直接展示）
    detail: String? = null,   // 可选详情（结构化信息：搜索词 / URL / 文件路径；Provider 进度文本）
    startTimeMs: Long,
    endTimeMs: Long? = null,  // null 表示仍在运行
    toolName: String? = null,
    param: String? = null,    // 操作对象（MCP / 扩展的内层工具名），供 UI 层生成参数化文案
    parentEventId: String? = null,
) {
    val durationMs: Long?   // endTimeMs - startTimeMs，运行中为 null
    val isRunning: Boolean
}
```

枚举：

- `ActivitySource`：`HARNESS` / `PROVIDER` / `MESSAGE`。
- `ActivityStatus`：`RUNNING` / `COMPLETED` / `FAILED` / `CANCELLED`。
- `AgentActivityType`：`CONTEXT_BUILDING`、`CONTEXT_COMPACTING`、`WAITING_MODEL`、`REASONING`、`PROVIDER_PROGRESS`、`TOOL_EXECUTING`、`TOOL_PROCESSING`、`REPLYING`、`COMPLETED`、`FAILED`、`CANCELLED`。

> 注意：`AgentActivityType`（进行中的活动阶段）与 UI 层 `ActivityType`（已完成活动的展示聚合分类）是两套独立枚举，不要混用。

### 1.4 当前活动的推导优先级与工具最短展示

tracker 提供两条流，职责不同，不要混用。

**`ActivityTracker.currentActivity`（真实当前活动）** 按 `computeCurrent` 推导，永远是真相：

1. 最新的 **RUNNING 且 source=HARNESS** 事件；
2. 否则最新的 **RUNNING 且 source=PROVIDER** 进度事件；
3. 否则 `null`。

**`ActivityTracker.displayActivity`（胶囊展示活动）** 供 UI 使用，在真实当前活动之上叠加「工具最短展示时长」（`DEFAULT_MIN_TOOL_DISPLAY_MS = 600`）。快速工具毫秒级完成，不保留的话胶囊一帧都抓不到：

- 最近一个 **已完成（COMPLETED）的工具事件**，从其真实开始时刻起不足 600ms 的，继续展示到满 600ms，再切回真实当前活动；
- 只保留成功完成的工具，失败 / 取消的不保留；
- 有新工具开始执行时立即切换到新工具（不排队、不累加）；
- `finishTurn` / `cancelAll` 之后不再保留；
- **只影响展示，不延迟任何真实执行**：工具执行完、下一轮模型请求照常立刻进行。事件的状态与时间戳都是真实值，保留期间事件是 `COMPLETED`。

UI 覆盖规则（`ChatMessageV2`）：当 `loading && isLastTurn && liveActivity != null` 时（`liveActivity` 来自 `ChatVM.displayActivity`），用 `ActivityState.LiveActivity(liveActivity)` 覆盖 `deriveActivityState` 的推导结果；展示流变 `null` 后自动回退到消息推导，因此现有思考胶囊与工具聚合展示不受影响。这里只判非空、**不判 `isRunning`**——保留展示期间的事件是已完成状态。

### 1.5 Harness 各执行阶段的上报位置

全部在 `GenerationHandler` / `ChatService` 中，通过 `activity: ActivitySink?` 参数上报（无 tracker 时为 `null`，所有调用均安全）：

| 阶段 | 位置 | 事件 |
|------|------|------|
| 上下文构建 | `GenerationHandler.generateText`，`computeContextSnapshot` 前后 | `start(CONTEXT_BUILDING)` → `complete` |
| 上下文压缩 | `ChatService.summarizeAndRefresh`（仅真实发生压缩时） | `start(CONTEXT_COMPACTING)` → `finally { complete }` |
| 等待模型响应 | `GenerationHandler.generateInternal`，`providerImpl.streamText` 发起前；首 chunk 到达时 `complete`；重试时重启 | `start(WAITING_MODEL)` → `complete`（非流式分支同理） |
| 工具执行 | 工具真实执行入口 `runCatching` 之前 `start`，成功 `complete`，异常 `fail` | `start(TOOL_EXECUTING, toolName=工具名, detail/param=extractToolActivityInfo 从 args 提取)` → `complete/fail` |
| Provider 进度 | `generateInternal` 流式收集器 / 非流式分支读取 `chunk.progress` | `emitProgress(title=进度文本)` |
| 回合正常结束 | `ChatService` 收集 Flow 的 `.onCompletion { cause -> }`，`cause == null` | `finishTurn()`（所有 RUNNING → COMPLETED） |
| 回合被取消/异常 | 同上，`cause != null` | `cancelAll()`（所有 RUNNING → CANCELLED） |

关键约束：

- 工具事件必须以**真实执行入口**为开始时间，不能在模型提出 ToolCall 意图时就提前显示。
- `toolActivityId` 必须声明在 `runCatching {}` **之外**（`var`），否则 `.onFailure {}` 看不到该变量。
- `WAITING_MODEL` 在收到首个 chunk 时立即完成；若流异常未到达任何 chunk，有兜底 `complete`，避免 pill 卡住。
- 取消/异常/页面退出必须走 `cancelAll()`，不得让 ActivityPill 永久停留在「正在执行」。
- 最短展示保留只在 `displayActivity` 里实现。**严禁**为了让胶囊多停留而在 `complete()` 或工具执行链路上 `delay`——那会拖慢真实生成（一轮连调多个工具还会累加）。

### 1.6 Provider Progress Update 的处理

- `MessageChunk` 新增可空字段 `progress: String? = null`（`ai/.../ui/Message.kt`）。Provider 在解析 SSE 时，若模型主动发送进度事件，将文本填入该字段；默认 `null`，不影响任何现有行为。
- `GenerationHandler` 在流收集器中读取 `chunk.progress`，非空时调用 `activity?.emitProgress(title = p)`。
- `ActivityTracker.emitProgress` 自带**节流**：与上一条 PROVIDER_PROGRESS 文本相同则忽略；否则完成上一条运行中的进度、再追加新的 RUNNING 进度事件，避免流式高频刷新导致列表重组。
- 无独立能力标识：`ModelAbility` 不再定义进度更新能力，`MessageChunk.progress` 路径已就绪但当前内置 Provider 均未填充；所有模型统一走 Harness 基础活动状态，功能完整。
- **安全处理**：进度文本直接来自模型，展示前做长度控制（UI 层 `take(...)`）；不要把 Provider 的内部签名、隐藏推理数据等非展示字段暴露给用户。
- 当前内置 Provider（OpenAI / Claude / Google 等）尚未解析并填充 `progress`，路径已就绪，后续可按各 Provider 的 SSE 格式接入。

### 1.7 四种内容的区别（不要混淆）

> 下表是数据类型的区分，不是 `ModelAbility` 枚举成员。内测阶段 `ModelAbility` 仅保留 `TOOL` / `REASONING`。

| 类型 | 含义 | 来源 | 去向 |
|------|------|------|------|
| 思考摘要（Thought Summary） | 模型整理后的思考摘要 | 模型消息 | 现有思考胶囊 / Summary 展示逻辑 |
| 推理原文（reasoning_content） | Provider 原始推理文本 | Provider 响应 | Reasoning 消息 part，思考胶囊 |
| 进度更新（Progress Update） | 模型自报的实时进度描述 | Provider 响应 → `MessageChunk.progress` | `ActivityEvent(PROVIDER_PROGRESS)` → ActivityPill 补充 |
| Harness 活动（Harness Activity） | Evolia 真实执行阶段 | Harness（GenerationHandler/ChatService） | `ActivityEvent` → ActivityPill 当前活动 + 时间线 |

Progress Update 不能替代 Harness 真实事件；Thought Summary 与 Reasoning Content 继续由原有展示逻辑负责，**不塞入 ActivityPill**。

### 1.8 ActivityPill 的状态数据来源

- 已完成活动的聚合展示：`deriveActivityState(group.allParts, ...)`（`ChatMessageV2`）从消息 part 推导，走原有 `ActivityState` 各子类型。
- 当前进行中的活动：`ActivityState.LiveActivity(event)`（`ActivityPill.kt` 新增子类型），数据来自 `ChatVM.displayActivity`（即 `ActivityTracker.displayActivity`，含工具最短展示保留，见 §1.4）。`LiveActivityContent` 用 `LaunchedEffect(eventId, startTimeMs)` 每 100ms 刷新已耗时，不因列表重组重置。
- 活动计时以 `startTimeMs` 为准，与整个 Agent 回合耗时相互独立。
- 计时器与加载微光只在 `event.isRunning` 时显示：最短展示保留期间事件已完成，不显示计时、停止微光，不伪装成仍在执行。
- 实时活动的展示文案不是 `event.title`，而是 `liveActivityTitle(event)`（`ToolActivityCopy.kt`）按 §1.11 解析出的本地化文案；文案规范见 §1.11。
- 胶囊宽度有限：`LiveActivityContent` 是 `RowScope` 扩展，标题 + 副标题包在带 `weight(1f, fill = false)` 的内层 Row 里，外层先量图标与计时器，保证计时器始终可见；标题 / 副标题单行省略。

### 1.9 活动时间线

- 点击 ActivityPill 打开 `ActivityTimelineSheet`。
- 时间线条目 = `buildTimelineEntries(parts)`（消息推导：Reasoning / ToolCall / MemoryAction / Reply）**+** `mergeTimelineEntries` 合并的 Harness 活动阶段（`TimelineEntry.Phase` 新子类型）。
- 合并规则：早期阶段（上下文整理/压缩、等待模型、Provider 进度）前置，最终阶段（组织回答、失败、取消）后置，中间保留消息推导的工具与思考顺序；工具调用与思考内容由消息 part 承载，`Phase` 不重复生成。
- 运行中事件的耗时用「当前时间 - 开始时间」近似展示（打开 sheet 时计算）。
- 行标签：`Phase` 行用 `activityPhaseLabel(entry.phaseType) ?: entry.title`；工具行用中性记录标签 `toolActionLabel(toolName, param)`（网关类工具带内层工具名，如「调用「get_weather」」）。时间线是「记录」，不用进行中的可爱文案。

### 1.10 数据持久化与性能

- **不写数据库**：活动事件纯内存态（`ActivityTracker`），不落库、不写入聊天消息。回合结束后 tracker 被新一轮覆盖或随页面销毁回收。
- 历史活动时间线依赖消息节点中已保留的 ToolCall / ToolResult / Reasoning 信息；纯 Harness 阶段（上下文、等待）不持久化（当前架构无此需求，避免为计时而加表）。
- 高频更新控制：`emitProgress` 文本相同则忽略；UI 仅在 `currentActivity` / `activityEvents` 真正变化时重组。

### 1.11 活动文案规范（文案与数据分离）

单一来源：`app/.../ui/components/chat/ToolActivityCopy.kt`。所有活动文案都是 `strings.xml` 资源（6 个语言目录同步：`values` / `values-zh` / `values-zh-rTW` / `values-ja` / `values-ko-rKR` / `values-ru`），**禁止在数据层或 UI 层硬编码展示文案**。

| 函数 | 用途 | 字符串 key |
|------|------|------|
| `activityPhaseLabel(type)` | 非工具阶段文案（上下文整理/压缩、等待模型） | `chat_activity_phase_*` |
| `activityToolRunningLabel(toolName, param)` | 工具执行中的「脑内独白」文案（胶囊） | `chat_activity_tool_*` |
| `toolActionLabel(toolName, param)` | 中性记录标签（推导态 ToolUse 胶囊、时间线工具行） | `chat_tool_label_*` |
| `toolActivityIcon(toolName)` | 工具图标（胶囊与时间线共用） | — |
| `liveActivityTitle(event)` | 实时事件 → 展示标题的总入口 | — |

分工约束：

- **数据层只传结构化信息**：`GenerationHandler` 上报 `toolName` + `detail` / `param`（`extractToolActivityInfo` 从 args 提取搜索词、URL、路径、内层工具名，纯函数有单测），不生成任何面向用户的文案。`title` 字段是硬编码中文，仅作 UI 无法解析时的兜底。
- **UI 层负责文案**：按 `activityType` / `toolName` 查表取 `stringResource`。`PROVIDER_PROGRESS` 与终态事件直接显示 `event.title`（模型自报文本不映射）。
- **新工具不需要新增活动状态**：未命中逐工具映射时自动落入通用句式 `chat_activity_tool_generic`（「使用「{工具名}」工具中…」）。想让某个工具有专属文案时，在 `activityToolRunningLabel` / `toolActionLabel` / `toolActivityIcon` 各加一行分支，并补 6 个语言的字符串即可。
- **网关类工具**（`call_mcp_tool` / `call_extension_tool`）：从 args 取内层工具名填入 `param`，显示「调用「{工具名}」…」；取不到时退回各自的通用句，不要把 `call_mcp_tool` 这类原始标识符暴露给用户。
- 三套文案不要混用：胶囊用进行中文案，时间线用中性记录标签；已完成聚合文案（「已联网搜索」等）沿用原有 `ActivityType` 体系。

---

## 2. 新增 Agent 执行阶段时如何接入 Activity 事件

1. 在 `AgentActivityType` 中追加类型（仅当真实流程能准确识别时）。
2. 在 `GenerationHandler` / `ChatService` 的真实执行位置，用 `activity?.start(type, source, title)` 上报开始，保存返回的 `eventId`；在结束/异常处调用 `complete(eventId)` / `fail(eventId, detail)`。
3. UI 无需改动：`currentActivity` 自动按优先级推导；若该阶段需要在时间线展示，在 `ChatMessageV2.mergeTimelineEntries` 的 `skipped` 集合中**不包含**它（工具/思考除外，它们由消息 part 承载）。
4. 若新增状态需要专属图标/文案，在 `ToolActivityCopy.kt` 补充（阶段文案 → `activityPhaseLabel`；工具文案 → `activityToolRunningLabel`；图标 → `toolActivityIcon`），并同步 6 个语言的 `strings.xml`（规范见 §1.11）。
5. 确保异常/取消路径能结束该事件（走 `finishTurn` / `cancelAll` 兜底），避免 pill 卡住。

---

## 3. 开发约束（本次需求确立，长期有效）

- 复用现有 `ActivityState` / `ActivityPill` / 消息结构，优先增量修改。
- 不增加用于生成状态的 AI 模型，不增加额外模型调用来生成活动文案。
- 活动展示文案一律走 `strings.xml` 资源并同步 6 个语言目录，不在数据层 / UI 层硬编码（见 §1.11）。
- 不把 Agent Activity 当作普通聊天消息。
- 不把 Provider Progress Update 当作真实工具执行事件。
- 不将思考摘要与进度更新合并为同一种数据。
- 不伪造无法从实际执行流程确认的状态。
- 工具最短展示时长只作用于展示层（`displayActivity`）：不延迟真实执行流，不把已完成的事件伪装成运行中（保留期间不显示计时）。
- 不为了显示更多状态而人为拆分过多执行阶段。
- 不进行与需求无关的 UI 大改造，不破坏已有工具调用、多轮对话、思考内容展示和语音等功能。
- 调整核心执行循环或消息数据结构前，先说明影响范围再实施；不覆盖用户已有的未提交修改。
