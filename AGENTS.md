# agents.md

> 本文件记录 Evolia 项目中对后续开发有长期价值的架构约定与接入方式。
> 修改核心执行流程、消息结构或 Activity 展示前，请先阅读相关章节。

---

## 0. 项目身份与文档索引（AI Coding Agent 入口）

### 0.1 这是什么项目

**Evolia** 是一款专注于「个人成长」与「心灵契合」的深度 AI 陪伴 Android 应用。技术栈：Kotlin + Jetpack Compose + Material 3，多模块 Android 工程。

**项目来源**：`RikkaHub → LastChat → Evolia`。Evolia 基于 LastChat 源码二次开发，LastChat 基于 RikkaHub fork。三者之间不存在共同 Git 提交历史（Evolia 是全新 root commit），GitHub 也不识别为 Fork。详见 [docs/PROJECT_ORIGIN.md](docs/PROJECT_ORIGIN.md)。

### 0.2 文档分工（优先级从高到低）

| 文档 | 职责 | 何时读 |
|------|------|--------|
| **本文件 AGENTS.md** | 项目统一 AI 开发规范、架构约定、接入约束 | 每次会话开始必读 |
| `docs/ARCHITECTURE.md` | 整体模块结构与核心业务流程索引 | 跨模块改动前 |
| `docs/DEVELOPMENT.md` | 构建、运行、常见问题 | 环境/构建相关 |
| 各功能文档（`docs/` 或 `.trae/documents/`） | 单一功能的设计与修复记录 | 涉及对应功能时 |
| 源码本身 | 最终事实来源 | 文档与代码冲突时**以代码为准** |

**冲突处理铁律**：如果本文档或 docs/ 下任何描述与实际代码冲突，**先检查代码并向用户报告差异，不得直接按过时文档修改业务代码**。

### 0.3 AI Coding Agent 执行约束（长期有效）

- 本项目使用 Trae、Codex 等 AI Coding Agent 辅助开发，**不使用 Claude Code**（仓库根目录已无 CLAUDE.md）。
- 所有新增/修改的 UI 文案必须走 `strings.xml` 资源，并同步 6 个语言目录（`values` / `values-zh` / `values-zh-rTW` / `values-ja` / `values-ko-rKR` / `values-ru`），**禁止**在数据层或 UI 层硬编码展示文案。
- 所有数据库 I/O 必须在 `Dispatchers.IO` 执行；Room Schema 变更必须提供 Migration，禁止 destructive migration。
- 不修改业务代码以外的：Gradle 依赖、构建配置、应用版本号、应用包名、签名配置——除非用户明确要求。
- 不为了显示更多状态而伪造事件；不为了视觉调参而拆分执行阶段（见 §1.1）。

### 0.4 文档同步义务（架构调整 + 功能开发，长期有效）

为避免文档逐渐过时，**每完成一次功能开发或架构改造后**，必须按下表同步更新对应文档。不要把文档更新留到「以后统一整理」——那时细节已经记不清了。

#### A. 架构性调整 → 更新 AGENTS.md + docs/ARCHITECTURE.md

当发生以下任一情况时，**必须同步更新本文档对应章节**（及 `docs/ARCHITECTURE.md`）：

1. 新增核心模块（如新增 `:xxx` Gradle module）。
2. 修改关键业务流程（对话生成循环、工具执行链、上下文组装、消息持久化）。
3. 新增 Agent 执行阶段（Activity 事件类型）。
4. 数据库 Schema 发生非破坏性迁移。
5. 项目来源或许可证信息发生变化。

#### B. 新功能 / 改造 → 更新 CHANGELOG.md + README 功能描述

每完成一个**可被用户感知的新功能或重要改造**后，必须同步更新：

1. **`CHANGELOG.md`**：在顶部 `[Unreleased]` 小节追加本次变更条目（功能 / 优化 / 修复分类）。版本发布时把 `[Unreleased]` 改成对应版本号与日期。
2. **`README.md` / `README.en.md` 的「核心功能」章节**：如果本次新增了 README 尚未提及的能力，把它补充进中英文 README 的功能列表（两份保持一致）。

**判断标准**：这个变化是否会让用户觉得「应用变了」？是 → 更新 CHANGELOG + README；只是内部重构 / bug 修复且用户无感知 → 只在 CHANGELOG 记一条 Fix 即可，不动 README。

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

**`ActivityTracker.displayActivity`（胶囊展示活动）** 供 UI 使用，在真实当前活动之上叠加两条展示层规则：

规则一「工具后等待延续」（2026-12-02）：工具结果发回模型、等待下一轮响应（`WAITING_MODEL`）期间，继续展示刚才那个已成功的工具——以**运行态副本**（`status=RUNNING`、`endTimeMs=null`）发出，`eventId`/`startTimeMs` 保持真实值，UI 计时器从工具真实开始时刻继续累计。目的：用户只发了一条消息，不应看到多次「等待响应」。

- 首轮等待（尚无任何工具）与工具失败时不延续，回退真实当前活动；
- 模型开始输出（等待完成）、新工具启动、`finishTurn` / `cancelAll` 时延续立即结束。

规则二「工具最短展示时长」（`DEFAULT_MIN_TOOL_DISPLAY_MS = 600`）：快速工具毫秒级完成，不保留的话胶囊一帧都抓不到：

- 最近一个 **已完成（COMPLETED）的工具事件**，从其真实开始时刻起不足 600ms 的，继续展示到满 600ms，再切回真实当前活动（保留期间不显示计时）；
- 只保留成功完成的工具，失败 / 取消的不保留；
- 有新工具开始执行时立即切换到新工具（不排队、不累加）。

共同约束：**只影响展示，不延迟任何真实执行**；工具执行完、下一轮模型请求照常立刻进行。存储事件（`events`）与真实当前活动（`currentActivity`）的状态与时间戳永远真实——延续只在展示流里以副本呈现，600ms 保留期间事件是 `COMPLETED`。

UI 覆盖规则（`ChatMessageV2`）：当 `loading && isLastTurn && liveActivity != null` 时（`liveActivity` 来自 `ChatVM.displayActivity`），用 `ActivityState.LiveActivity(liveActivity)` 覆盖 `deriveActivityState` 的推导结果；展示流变 `null` 后自动回退到消息推导，因此现有思考胶囊与工具聚合展示不受影响。这里只判非空、**不判 `isRunning`**——延续副本与保留态事件都走同一覆盖路径，计时/微光由 `LiveActivityContent` 按 `isRunning` 区分。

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
- 最短展示保留与工具后等待延续都只在 `displayActivity` 里实现。**严禁**为了让胶囊多停留而在 `complete()` 或工具执行链路上 `delay`——那会拖慢真实生成（一轮连调多个工具还会累加）。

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
- 计时器与加载微光跟随 `event.isRunning`：最短展示保留期间事件是 `COMPLETED`，不显示计时、停止微光；工具后等待延续期间展示的是工具的运行态副本（`isRunning=true`），计时与微光继续——这是有意行为（见 §1.4 规则一）。
- 实时活动的展示文案不是 `event.title`，而是 `liveActivityTitle(event)`（`ToolActivityCopy.kt`）按 §1.11 解析出的本地化文案；文案规范见 §1.11。
- 胶囊宽度有限：`LiveActivityContent` 是 `RowScope` 扩展，标题 + 副标题包在带 `weight(1f, fill = false)` 的内层 Row 里，外层先量图标与计时器，保证计时器始终可见；标题 / 副标题单行省略。

### 1.9 活动时间线

- 点击 ActivityPill 打开 `ActivityTimelineSheet`。
- 时间线条目 = `buildTimelineEntries(parts)`（消息推导：Reasoning / ToolCall / MemoryAction / Reply）**+** `mergeTimelineEntries` 合并的 Harness 活动阶段（`TimelineEntry.Phase` 新子类型）。
- 合并规则：早期阶段（上下文整理/压缩、等待模型、Provider 进度）前置，最终阶段（组织回答、失败、取消）后置，中间保留消息推导的工具与思考顺序；工具调用与思考内容由消息 part 承载，`Phase` 不重复生成。
- **首个工具执行之后**的 `WAITING_MODEL` 不单独成行（2026-12-02）：工具循环内每轮等待会在时间线顶部堆叠多条「等待响应」，只保留首段等待（首个工具之前的那次）。仅影响展示，`activityEvents` 原始数据不动。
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
- 工具最短展示时长与工具后等待延续都只作用于展示层（`displayActivity`）：不延迟真实执行流。600ms 保留期间事件是 `COMPLETED`、不显示计时；等待延续期间展示运行态副本、计时延续（产品决策，2026-12-02）——两者的存储事件状态与时间戳都保持真实，不得在事件数据上伪造。
- 不为了显示更多状态而人为拆分过多执行阶段。
- 不进行与需求无关的 UI 大改造，不破坏已有工具调用、多轮对话、思考内容展示和语音等功能。
- 调整核心执行循环或消息数据结构前，先说明影响范围再实施；不覆盖用户已有的未提交修改。

---

## 4. 历史消息浏览窗口与发送（2026-11-27，硬约束）

> 核心文件：
> - `core-data/.../data/repository/ChatWindowRules.kt`：窗口模式、返回最新窗口的执行计划、节点合并规则（纯函数，单测 `app/src/test/.../ChatWindowRulesTest.kt`）。
> - `core-data/.../data/repository/ConversationRepository.kt`：`MessagePaginationManager`（窗口状态与 `restoreLatestWindow`）。
> - `app/.../ui/pages/chat/ChatVM.kt`、`ChatPage.kt`、`ChatList.kt`、`ChatHistorySearchPage.kt`。

### 4.1 两个互相独立的概念（禁止耦合）

- **聊天会话 = 发送目标**：`ChatVM._currentActiveId`，由路由会话解析（`resolveChatTarget`）决定。文字 / 附件 / 引用 / 语音一律发给它。
- **消息浏览窗口 = 展示位置**：`MessagePaginationManager.windowMode`
  - `LATEST`：最新消息窗口（`loadInitial` / `injectNewNode` 维护，含在最新窗口内手动上翻分页）。
  - `HISTORY`：以某条消息为中心定位出的历史窗口（`loadAroundMessage`：搜索命中、引用卡片跳转）。
- 浏览历史只切换窗口。**禁止**为此新建 `ChatVM`、重绑会话、调用 `initializeConversation`、中断生成、改变 Context / Memory、重建 `ChatInputState`。
- 发送目标不得由搜索目标、窗口位置或历史消息所在的会话隐式决定。
- 窗口模式的事实源只在分页管理器（`windowMode: StateFlow<ChatWindowMode>`，仅在 mutex 内变更）。
  `ChatVM.browseWindow`（`ChatBrowseWindow.Latest` / `History(jump, fromSearch)`）= 管理器模式 + 定位请求（`resolveBrowseWindow`，纯函数）。
  任何让管理器回到 `LATEST` 的路径（`loadInitial` / `restoreLatestWindow` / `clear`）都自动退出历史浏览，VM 不另行维护一份窗口状态。

### 4.2 进入历史窗口

- 历史搜索：`ChatHistorySearchPage` 把命中消息 id 写入 `previousBackStackEntry.savedStateHandle[CHAT_SEARCH_HIT_MESSAGE_ID_KEY]` 后 `popBackStack`；原 `ChatPage` 消费后立即清空，再调用 `ChatVM.jumpToSearchResult`。
  **禁止**再用 `Screen.Chat` 路由参数新开聊天页实现历史浏览（`targetMessageId` / `searchQuery` 路由参数已删除，不要恢复）。
- 引用卡片跳转：`ChatVM.jumpToMessage`。两者共用 `loadAroundMessage`；定位请求带递增的 `requestId`（同一条消息被重复命中也会重新定位滚动）。
- `conversationRepo.getConversationById(id, targetMessageId)` 的 `targetMessageId` 只服务于删除 / 重生成的定向水合（`ChatService.hydrateTargetNodes`），与历史浏览无关，不要误删。

### 4.3 返回最新窗口：只走 `restoreLatestWindow`

- 唯一入口：`MessagePaginationManager.restoreLatestWindow(conversationId, memoryNodes)`，执行计划由 `resolveLatestWindowPlan(mode, hasNewer)` 决定：

| 计划 | 条件 | 动作 |
|------|------|------|
| `ALREADY_LATEST` | `LATEST` 且 `hasNewer=false` | 不动 |
| `KEEP_WINDOW` | `HISTORY` 且 `hasNewer=false` | 窗口已含最新端：只清定位态并叠加内存节点，不重载 DB |
| `RELOAD_FROM_DB` | `hasNewer=true`（任意模式） | DB 重建最新窗口，再在**同一把锁内**叠加内存节点 |

- **为什么不能只用 `loadInitial`**：DB 只含已落库的节点，生成中的流式 partial、ToolCall / ToolResult 可能尚未写库（增量落库有节流）。只靠 DB 重建会丢节点，而且「稍后还有一次流发射把它补回」并不成立（TTS 等工具阻塞期间会话流没有新发射）。这与「内存节点同步 collector 必须在 `loadInitial` 之后启动」是同一个约束的两面。
- `hasNewer=true` 时必须重载，即使模式是 `LATEST`（最新窗口内上翻超过窗口上限）：此时 `injectNewNode` / `syncConversationNodes` 的缺节点追加都会被跳过，新消息进不了窗口。
- 不发布 `Loading`：窗口一次性换成最终内容，不出现「清空 → 重建」的闪失。
- DB 读取失败时窗口与状态流原样保留（仍是历史窗口），返回 `ChatWindowRestoreResult.Failed`。
- 内存叠加与节点同步共用 `mergeConversationNodesIntoWindow`：按 id 替换 / 空壳不覆盖 / 定位目标版本保持 / 物理删除 / 仅在窗口覆盖最新端时追加缺节点。两处规则必须一致，不要各写一套。

### 4.4 发送流程

- 文字与语音共用 `prepareSend` → `dispatchSend`，顺序硬约束：
  通话限制检查 → 发送目标取 `_currentActiveId` → `restoreLatestWindow()`（等待完成）→ `ChatService.sendMessage` → `injectNewNode` + 滚动到底部。
  **禁止**「异步重载窗口 + 立即发送」并行发起。
- `restoreLatestWindow` 返回 `Failed` 时不得发送；输入原样保留并 toast。
- 防重复：`sendInFlight`（CAS）包住提交段。窗口恢复期间输入尚未清空，连续点击的第二个请求返回 `DUPLICATE`（静默丢弃）。
- 输入清空规则：输入框发送按钮使用可等待的 `ChatVM.sendMessage`，仅在返回 `Accepted`（且在途期间输入内容未变化）后才 `clearInput()`。
  `handleMessageSend`（fire-and-forget）只给不涉及输入框内容的调用方使用（如建议 chips）。**禁止**改回「调用后立即清空输入」。
- `ChatService.sendMessage` 自身会取消目标会话进行中的生成（原有规则），历史窗口发送同样适用。
- 普通会话和临时会话的文字发送只由 `ChatService.sendMessage(answer=true)` 触发一次回复。禁止 VM 在发送后再次生成。明确静默发送仍传 false。同一会话有新语音尚在转写时，`PendingVoiceReplies` 让新文字只入列，最后一条转写正常收尾后统一触发。手动重转历史语音不占用该队列。临时会话沿用本会话设置，不启用扩展开发。

### 4.5 历史窗口内的 UI 规则

- 输入框照常渲染，浏览 / 上下分页 / 引用 / 文字 / 附件 / 发送都可用；浏览历史窗口时不展示「新对话」空态。
- 重生成按钮显隐规则不变（只有最新一组 USER / ASSISTANT 回合）。历史窗口里「最新」的回合是历史消息而非 Agent 最新消息，因此不显示重生成入口；不要通过改显隐规则或放宽操作权限来实现历史发送。编辑沿用原规则。
- 生成态只落在覆盖最新端的窗口：`generatingTurnInWindow = loading && hasNewer != true`。
  浏览被裁剪的历史窗口时 AI 仍在后台生成，但不在历史回合上显示生成态 / 实时活动，不插入幻影加载回合，也不改变浏览位置（`syncConversationNodes` 在 `hasNewer=true` 时只做原地按 id 替换）。
- 返回键：搜索命中的历史窗口先 `ChatVM.returnToLatestWindow()`（回到最新窗口，停留在本页），再次返回才回主页；引用卡片跳转保持原有返回行为。标题「搜索结果」只用于搜索来源的历史窗口。
- 新增用户可见文案走 `strings.xml` 并同步 6 个语言目录（`chat_window_restore_failed` / `chat_send_failed`）。

---

## 5. Python 沙箱文件与分层存储（2026-12-05 修订）

> 核心文件：`app/.../data/ai/tools/PythonSandbox.kt`（沙箱目录/导入/迁移）、
> `app/.../data/ai/tools/LocalTools.kt`（附件命名、生图落盘、list_sandbox_files）、
> `app/.../data/ai/tools/sandbox/`（convert 子命令）、
> `app/.../data/sandboxfile/`（文件管理仓库与分组）。

### 5.1 沙箱目录命名：助手 id 前 4 位短哈希

- 沙箱工作目录 = `python_sandbox/<assistantId.take(4).lowercase()>/`（如 `a1b2/`）。
  所有按助手定位沙箱的入口（importFile / saveOutputFile / getFileUri / SandboxCommandTool /
  LocalTools）都经 `PythonSandbox.getWorkDir(assistantId)`，不要另造路径拼接。
- 升级迁移（`versionCode 42→43`，见 `checkVersionAndMigrate`）把旧完整 UUID 目录
  **各自归位**到 `take(4)` 短哈希目录（不再平铺主助手）。迁移纯函数
  `migrateLegacyDirsToOwnHash` 有单测。幂等、同名追加序号、单目录失败跳过不阻断。

### 5.2 三类目录各管各（无副本）

最终形态：附件、生图、agent 产物各自落一个目录，**不再自动复制沙箱副本**。

| 类型 | 目录 | 命名 | 说明 |
|---|---|---|---|
| 用户发的图片 | `upload/` | `user_img_<时间戳>_N.webp` | 压缩 webp，消息引用它；文件管理「我的附件」组可见 |
| 用户发的非图片 | `upload/` | `user_file_<时间戳>_N.<ext>` | 按 MIME 推断扩展名；消息引用 |
| agent 生图 | `images/` 根（平铺） | `<timestamp>_<model>_N.png` | **保留原 png，不再转 webp、不再分 UUID 子目录、无双写** |
| agent 自己产出 | `python_sandbox/<hash>/` | 自由 | eval_python 成功后提交，sandbox_command 直接写 |

- **附件不再预加载进沙箱**：`getPythonTools` 不再复制附件副本。agent 要用附件时，
  通过 `import_attachment` 按需导入沙箱（导入历史消息引用的文件）。
- **发送消息时拼 md 链接**：`ChatVM.sendMessageInternal` 把本轮附件的
  `![](file://...)` / `[文件名](file://...)` 拼进消息文本末尾，作为 agent 上下文
  可读取的引用链接；UI 气泡按原 part 渲染，不受拼接影响。

### 5.3 WebP 处理：导入不自动转换，agent 主动 convert

- `PythonSandbox.importFile` **不再自动做 WebP→PNG 转换**（原 `convertWebpToPng` 链路下线）。
- Chaquopy 的 Pillow 11.0.0 **未编译 libwebp**（`features.check('webp')=False`，真机实测），
  Pillow 打不开 webp。需要 PNG 时由 agent 调 `sandbox_command convert <file>`：
  Kotlin 侧 `BitmapFactory` 解码 → 写 `<stem>_converted.png`（原件保留、重名追加序号、
  `.tmp` 再 rename、OOM 兜底）。转换能力从「导入自动」改为「按需主动」。
- `import_attachment` 结果 JSON 不再透出 `converted_path/converted_uri`，描述提示改用 convert。

### 5.4 生图目录平铺 + DB 同步迁移

- **新生成**：生图直接落 `images/` 根平铺（不分 UUID 子目录），GenMedia `path` =
  `images/<filename>`，图片页签按 path 拼路径正常显示。
- **历史迁移**：`flattenLegacyImagesToRoot()` 把 `images/<旧UUID>/xxx` 平铺到 `images/` 根，
  返回旧→新 path 映射；升级（`checkVersionAndMigrate`）与 WebDAV 恢复（`restoreFromBackupFile`）
  两个入口都会调用，并在同事务内批量 `updateMediaPath` 同步 GenMedia DB，避免裂图。
- **list_sandbox_files type=image**：扫 `images/` 根（平铺 + `walkTopDown` 兼容旧子目录），
  描述明确「仅返回生图工具创建的图，不含用户上传/沙箱其他图」。

### 5.5 文件管理分组展示

- 数据源三类：`python_sandbox/`（PYTHON_SANDBOX）、`images/`（GENERATED_IMAGE）、
  `upload/`（USER_UPLOAD，新增）。
- **图片 Tab**：按文件内容类型（`category == IMAGE`）聚合所有图片，含生图。
- **其他文件 Tab**：沙箱 + upload 来源的所有文件（含沙箱内图片，按普通文件行显示），
  **排除生图源**（生图只在图片 Tab）。
- **分组标签**：新布局短哈希目录显示 `3e21(楼西)`（短哈希 + 括号助手名，纯展示、路径不变）；
  upload 组标签「我的附件」（`sandbox_file_group_upload`，需同步 6 语言目录）。

### 5.6 清理缓存语义

- `clearCache` 清理：你发送的文件与图片（`deleteAllChatFiles` 删 upload/）+ 未永久保存的
  通话录音 + Coil 内存/磁盘缓存。**沙箱、生图 images/、GenMedia 不受影响**，归「文件管理」。
- 文案走 `setting_page_clear_cache_*`，面向用户写「你发送的文件与图片」，不暴露 upload 等路径。

---

## 6. sandbox_command 统一沙盒命令工具（2026-12-01）

> 核心文件：`app/.../data/ai/tools/sandbox/`（纯 JVM 包：解析器 / 安全层 / 命名规则 /
> 执行器 / help / Markdown 定位，均有单测）、`app/.../data/ai/tools/SandboxCommandTool.kt`
> （execute + 诊断日志 + 文件组织策略 Prompt）、`LocalTools.getPythonTools`（Tool 注册）。

### 6.1 工具定位与旧工具兼容

- Agent 的沙盒文件管理统一走单一工具 `sandbox_command`（参数 `command: string`，
  模拟 CLI 语法），替代原 `read_sandbox_file` / `write_sandbox_file` /
  `delete_sandbox_file` 及 `list_sandbox_files` 的文件部分；`list_sandbox_files`
  收窄为仅 `type=image`（列生图产物），文件模式返回引导说明，不再双暴露文件列表能力。
- `eval_python` / `import_attachment` 保持不变（import_attachment 新增 ASCII 命名校验，
  见 §6.6）；文件下载能力通过 write/append 成功结果中的 `uri` / `markdown_link` 延续
  （原 write_sandbox_file 行为）。
- UI 层（ToolActivityCopy / ChatMessageTools / ToolActivityInfo）保留旧工具名映射
  用于渲染历史消息，不得删除；`sandbox_command` 的活动展示走 `ActivityType.PYTHON`。

### 6.2 支持的命令与语法

| 命令 | 语法 | 说明 |
|---|---|---|
| `help` | `help [命令名]` | 总览 / 单命令详细说明，按需返回 |
| `ls` | `ls [目录] [-R]` | 目录列表（不读内容），条目/递归有上限 |
| `find` | `find [路径] [-name Glob] [-type f\|d]` | 递归文件/目录查找，上限 200 条 |
| `rg` | `rg [选项] <模式> [路径]` | 关键词/正则全文搜索；`-n`（行号始终返回）`-i` `-C/-A/-B` 上下文 `-g` 文件过滤；短选项支持组合与附值（`-ni`、`-A6`/`-C3`/`-g*.md` 等价分离写法）；跳过二进制与隐藏目录；上限 60 命中 + 时间预算 5s |
| `cat` | `cat <文件> [--lines a:b] [--section "标题"]` | 全文/行范围/Markdown 章节（含子标题）读取；`--lines` 支持 `--lines 20:50` 与 `--lines=20:50` 两种写法，`--lines20:50`（缺分隔符）明确报错 |
| `mkdir` | `mkdir <目录1> [目录2] ...` | 递归创建，支持一次多个；单个失败不影响其余 |
| `mv` | `mv <源文件...> <目标路径>` | 仅文件移动/重命名；目标为已存在目录时并入（`mv a dir/`）；源支持 `*`/`?` 通配（单参数上限 200，多源要求目标为已存在目录）；覆盖一律拒绝 |
| `rm` | `rm <文件>` | 仅删除文件，拒绝目录与沙盒根 |
| `write` | `write <文件> --content=正文` | 覆盖写入，自动建父目录 |
| `append` | `append <文件> --content=正文` | 追加写入，文件不存在则创建 |
| `convert` | `convert <源文件> [--format png]` | 图片格式转换（当前仅 webp→png）；输出 `<stem>_converted.png`，重名追加序号，源文件保留；产物名遵循 ASCII 命名规范，源名含非 ASCII 时拒绝并引导先 mv 重命名。Chaquopy Pillow 不支持 webp，agent 需要 PNG 时主动调此命令 |
| `stat` | `stat [路径]` | 文件/目录元信息（类型、大小、修改时间）；目录不递归统计 |
| `tree` | `tree [路径] [-L N] [--dirs-only]` | 树状目录浏览（├──/└── 缩进），节点上限 500 |
| `cp` | `cp <源文件> <目标路径>` | 普通文件复制；目标为已存在目录时并入 `dst/src.name`；拒绝覆盖 |
| `replace` | `replace <文件> --old=旧文本 --new=新文本` | 唯一匹配替换；0 次返回未找到，多次不修改并提示 |
| `batch` | `batch\n  <子命令1>\n  <子命令2>\n...` | 顺序执行多条白名单子命令（mkdir/cp/mv/rm/find/stat），最多 20 条；任一失败立即停止后续，已成功保留不回滚 |

### 6.3 解析器与安全层原则（修改前必读）

- 解析与执行全部在纯 JVM 包 `data.ai.tools.sandbox`，不依赖 Android、不执行
  Shell / 外部进程；新增命令时在 `SandboxCommandParser.COMMAND_OPTIONS`、
  `SandboxCommandHelp`、`SandboxCommandExecutor.dispatch` 三处同步扩展。
- `--content=` 边界：write/append 首次出现 `--content=` 之后的**全部原始文本**
  作为内容（含空格/引号/换行/Markdown），不再进入选项解析；边界内出现反引号、
  `$( )`、`|` 等字符是合法正文，不算 Shell 语法。
- 解析器明确拒绝：未知命令/选项、未闭合引号、管道 `|`、重定向 `> <`、串联 `; &&`、
  反引号、`$( )`。
- 短选项解析（2026-12-18 增强）：带值短选项支持**附值**（`-A6`/`-B2`/`-C3`/`-g*.md`
  等价 `-A 6` 等分离写法），布尔选项可连写（`-ni`）且不会被误判为带值选项；
  组合串中带值选项吃掉剩余字符作为附值，末尾无剩余字符时取下一个 token。
  长选项与值之间必须有空格或等号（`--lines 20:50` / `--lines=20:50`），
  `--lines20:50` 缺分隔符时给出正确示例报错，不做模糊长选项前缀匹配；
  引号内空格、带空格文件名/搜索词、反斜杠转义均正常保留（见 §6.2 rg / cat 行）。
- 路径一律经 `SandboxPathSecurity.resolve`，按 chroot 语义解析：`/` 即沙盒根（等价于 `.`），
  `/a/b.md` 等价于沙盒内 `a/b.md`——模型按 Unix 直觉写 `find /`、`cat /a/b.md` 都能直接用，
  不依赖 prompt 教它「用 `.` 不要用 `/`」。拒绝 Windows 盘符（`C:\…` / `C:/…`）、UNC 路径
  （`\\server\…`）与任何 `..` 段（沙盒内无合法场景，直接拒绝优于规范化）；以 canonicalPath +
  `root + File.separator` 边界判断（防 assistant_1 vs assistant_10 前缀混淆），
  同时解析已存在符号链接，逃逸一律拒绝。**禁止**新增绕过该层的文件操作路径。
- 输出限制：ls 2000 条 / find 200 条 / rg 60 命中 + 单侧上下文 ≤5 行 + 5s 时间预算 /
  cat 20000 字符（截断均明确标注并给出继续定位方式，不静默截断）；write/append
  内容上限 300k 字符（超限报错不截断）。
- cat 唯一文件名匹配：当指定路径不存在时，在沙盒内按 **basename 精确相等**搜索，
  walk 节点上限 2000；1 个匹配自动读取（输出标注「实际路径：xxx」），多个返回候选列表
  不自动选，0 个正常返回文件不存在。
- batch 白名单：mkdir / cp / mv / rm / find / stat；**不允许 write/append/replace/convert**
  （原因：write 的 `--content=正文` 含换行会被按行切碎）。最多 20 条；任一失败立即停止
  后续，已成功操作保留不回滚；每条子命令输出截断到 500 字符；不支持嵌套 batch、管道、
  重定向、&&、||。

### 6.4 文件组织策略注入

- 通过 `sandbox_command` 的 `Tool.systemPrompt` 注入（`SANDBOX_FILE_ORGANIZATION_PROMPT`，
  定义在 SandboxCommandTool.kt）：普通文件模式 vs 长期项目模式、先检索再读取、
  更新后维护索引。仅在 PythonEngine 开启时生效，是唯一注入点，**不要**在
  其他 Prompt 位置重复注入文件管理指导。

### 6.5 后续开发约束

- 新增工具能力时优先考虑作为 sandbox_command 的新子命令，而不是新增独立工具；
  若必须新增，检查是否与现有命令能力重复暴露。
- 单测入口：`app/src/test/.../data/ai/tools/sandbox/`（解析 / 路径安全 / 命名规则 /
  执行器 / Markdown 定位）；改解析器、命名规则或安全层后必须跑全量该目录测试。
- 临时会话**整组禁用 PythonEngine**（`eval_python` / `sandbox_command` /
  `list_sandbox_files` / `import_attachment`）与后台任务双工具
  （`get_background_task` / `cancel_background_task`）（2026-12-18 用户确认，
  废止原「临时会话允许沙盒命令」豁免）：沙箱工作目录按助手跨会话共享，
  临时会话写入的文件会残留在正式沙箱目录；后台任务落 `background_tasks` 正式表。
  拦截仍走 `TemporarySessionToolRules` 双层（装配层 `blockedOptions` 过滤选项 +
  ChatService 不注册后台任务工具；执行层 `blockedToolNames` 兜底），
  新增沙盒命令不改变该禁用语义。

### 6.6 ASCII 命名规范、CLI 参数解析与图片列表（2026-12-18）

#### 文件命名规范（SandboxFileNameRule）

- 背景：中文文件名 URI 编码后产生大量 `%E4..` 字符，模型输出链接时无法准确复制导致
  链接失效。Agent **新建**的文件与目录名统一限制为 ASCII。
- 允许字符：英文字母 / 数字 / `_` `-` `.` `(` `)` 与空格（空格需引号包裹，推荐下划线）；
  禁止中文及其他非 ASCII、控制字符、URL 编码字符（`%`，防编码绕过）、首尾空白与
  `.` / `..` 段。不自动转换拼音，非法名称返回明确错误并给出示例
  （`今日收藏.md → jinri_shoucang.md`）。
- **只校验新建路径段**：`validateNewSegments(rootDir, target)` 从沙盒根逐段向磁盘检查，
  已存在的段（历史中文文件/目录）跳过——历史中文文件的读取 / 搜索 / 删除 / 移动 /
  覆盖写入不受影响。接入点：`write` / `append`（新建或覆盖，含父目录）、`mkdir`、
  `mv` 重命名目标、`cp` 目标、`convert` 产物名、`import_attachment` 的 filename 参数
  （`validatePath`，同时拒绝 `..` 段）。
- 例外：`mv` / `cp` **并入已存在目录**沿用源文件名，属移动而非新命名，不校验
  （中文改英文重命名合法、英文改中文拒绝）。
- 命名规范同步注入三处：`sandbox_command` 工具描述、`SANDBOX_FILE_ORGANIZATION_PROMPT`
  （§6.4 策略 Prompt 第 4 条）、`SandboxCommandHelp.overview` 通用规则。修改规则时三处同步。
- `eval_python` 内 Python 代码自建的文件名不受此约束（无法在 Kotlin 侧拦截，已知限制）。

#### sandbox_command 诊断日志（空格缺失类问题定位）

- `getSandboxCommandExecute` 在执行前输出 Debug 日志（TAG `SandboxCommand`）：
  原始 command → 转义可视化（`\n` / `\t` / 全角空格显形）→ 解析结果（name/args/options）。
- `--content=` 之后的正文在日志中脱敏（只保留长度），命令超长截断到 300 字符；
  不把完整文件内容写进日志。
- 归因约定：原始输入已缺空格 → 模型生成或上游参数传递问题，**不修改解析器猜测原意**；
  原始输入正确但解析结果错误 → 修解析器。

#### list_sandbox_files 图片返回（type=image）

- 仅返回 `images/`（生图目录）中 `walkTopDown` 匹配 png/jpg/jpeg/webp 的文件（含历史
  UUID 子目录），不含用户上传（upload/）与沙盒内图片；按修改时间倒序，上限 50 张。
- 每条字段：`name` / `relative_path` / `size` / `prompt`（GenMedia 按 basename 反查，
  可选）/ `uri`（`Uri.fromFile`）/ `markdown_link`（`![name](uri)`，URI 已编码）。
- 图片 URI 走 `file://`，与聊天 Markdown 渲染附件链路一致；不要改为 `content://`。
- 已知限制：生图文件名 `${timestamp}_${model.displayName}_$index.png` 依赖模型显示名，
  若显示名含中文/括号同样产生长编码链接（GenMedia path 耦合此命名，改动需迁移，
  未在本次处理）。

---

## 7. 桌面浮岛小组件与关系记忆模块（2026-12）

> 核心包：`app/.../data/widget/`（业务入口与纯规则）、
> `app/.../widget/island/`（Glance 渲染层）。

### 7.1 小组件类型与绑定

- 两种四类，全部基于 Jetpack Glance，注册在 Manifest：
  - 纪念日：`AnniversarySmallWidget`（2×2）、`AnniversaryMediumWidget`（4×2）；
  - 每日寄语：`QuoteMediumWidget`（4×2）、`QuoteLargeWidget`（4×3）。
- **自动绑定主 Agent**：每次渲染取当前主 Agent ID 写入实例 Glance 状态；主 Agent
  变化后下次刷新自动重绑，**禁止**写死某 Agent ID。点击经
  `evolia://assistant/{id}` 深链进入主 Agent 对话页。
- 应用级配置（相伴日期 / 倒计时开关 / 形象 / 寄语）按主 Agent 解析，**不按桌面实例
  重复保存**；每个实例只存绑定的主 Agent ID。旧 `AssistantWidget` /
  `WidgetConfigActivity` 已存在，不受本模块影响。

### 7.2 业务入口与数据

- 统一入口：`IslandWidgetController`（Koin single）。渲染快照
  `IslandWidgetSnapshot` 一次性算好相伴天数、最近纪念日、寄语、形象位图；
  写入（相伴日期 / 开关 / 寄语 / 形象）后按类型刷新对应小组件。
- 纯规则（JVM 单测固化）：`CompanionDateRules`（相伴日期/天数）、
  `AnniversaryRules`（纪念日计算）、`DailyQuoteRules`（寄语校验）。
  两个待产品确认口径已做成开关：闰日非闰年规则（暂 FEB_28）、
  相伴首日是否算第 1 天（暂 false），改一处即可生效。
- 相伴日期默认取主 Agent 第一条对话时间（`ChatMessageDAO.getEarliestNodeTimeOfAssistant`，
  只取聚合时间不加载消息）；**取不到不猜日期**，小组件显示引导文案。
- 纪念日只计算 `isAnniversary = true` 的里程碑，按年重复，同日多名聚合，当天为 0。
- 每日寄语只存最新一条（`dailyQuote/dailyQuoteAuthor/dailyQuoteUpdatedAt`，
  空串表示未更新、UI 展示默认寄语），不保留历史。

### 7.3 形象存储

- `IslandFigureStorage`：用户上传的透明 PNG 落 `filesDir/widget/island_figure_*.png`，
  设置里只存相对文件名。URI 不长期可访问，一律复制为应用私有文件；
  解码限最长边 1024px、源文件 ≤25MB、透明边距裁剪、原子写盘、OOM 兜底。
- 替换时先提交新文件再删旧文件；清除后 prune 残留。小组件读位图时再按目标尺寸
  二次降采样（RemoteViews 传输体积受限，单图最长边 ≤320px）。
- WebDAV 备份：用户勾选「文件」分类时，`filesDir/widget/` 随 FILES 项一起备份
  （zip 条目 = `widget/<文件名>`）；只打包 `island_figure_*.png` 合法命名，
  跳过 `.tmp` 残留。恢复侧先清空 `filesDir/widget/` 再解压，`settings.json` 里的
  `widgetIslandFigure` 与恢复出来的同名 PNG 天然对应，无需额外路径修复。

### 7.4 视觉资源与浮岛背景

- 资源映射单一来源：`IslandVisuals`（业务代码不直接引用具体文件名）。
  - 岛体：`drawable-nodpi/widget_island_body.png`（正式 3D 浮岛，1536×1024，
    宽高比 3:2，自带云朵底座，不再叠加独立阴影占位）；
  - 背景：`widget_island_bg_placeholder`（浅色 / 深色两套），按
    `IslandTimeStyle`（清晨/午后/傍晚）解析，正式三套素材接入时只需把
    `IslandVisualAssets` 的 morning/afternoon/evening 槽位填上 drawable，
    **不改业务逻辑**；
  - 原矢量占位 `widget_island_body_placeholder` / `widget_island_shadow_placeholder`
    保留在工程内，便于回退与对照。
- 形象缩放与位置（`IslandScene` / `figureDisplaySize`）集中在 Glance 层，
  各小组件只传岛高，不各自拼布局。

### 7.5 寄语更新链路与定时任务

- Agent 更新寄语：`device_control` 新增 `UPDATE_DAILY_QUOTE` 命令（参数 `quote` /
  可选 `signature`，署名空默认 Evolia）。校验不过不写入、旧寄语保留，
  成功后只刷新寄语类小组件。
- 定时任务快捷预设：`AssistantAgentTaskPage` 新建任务弹窗里，仅主 Agent 增加
  「每日寄语」预设（默认每天、建议时刻下一个 23:59、指令预填生成寄语并经
  `device_control` 更新）。复用现有 AgentTask 体系，**不新建 WorkManager**。

### 7.6 里程碑数据结构

- `MilestoneEntity` 新增 `is_anniversary`（DEFAULT 0），Migration 49→50 非破坏性加列，
  schema 已导出 50.json，versionCode 43→44。
- 用户在里程碑管理页创建的记录 `assistant_id = "user"`（`MilestoneEntity.USER_SOURCE_ID`）。
  主 Agent 视角统一走 `MilestoneRepository.getMilestonesWithUser*`（Agent 自己的 +
  user 的）；**禁止**只用 `getMilestones(assistantId)`，否则用户记录对 Agent 不可见。
- 删除权限（2026-12 调整）：页面允许删除任意来源的记录，删除前有二次确认弹窗兜底；
  Agent 创建的记录在弹窗里多一句来源提示。数据层按主 Agent 视角作用域
  （`deleteMilestoneInScope`）删除，防止误删其他 Agent 的记录。
- `milestone_manager` 已支持 `isAnniversary`（add / update / list），list 不返回
  assistantId / createdAt 等内部字段；主 Agent 系统提示词注入里程碑时带纪念日标记。

### 7.7 主 Agent 详情页「关系与记忆」

- 新增分组「关系与记忆」：主 Agent 三个入口（里程碑管理 / 关系档案管理 / 记忆管理），
  普通 Agent 只有后两个。原记忆卡片改名「记忆设置」（配置规则与参数），
  与「记忆管理」（管理已存储内容）职责分开。
- 记忆页按 `AssistantMemorySection`（SETTINGS / MASTER / MANAGE）拆区块复用，
  已有功能不丢失。

### 7.8 文案与刷新

- 新增字符串全部走 `strings.xml` 并同步 6 个语言目录（`values` / `values-zh` /
  `values-zh-rTW` / `values-ja` / `values-ko-rKR` / `values-ru`）。
- 自动刷新：`GlanceIslandWidgetRefresher` 在 `EvoliaApp` 启动（幂等），观察设置与
  主 Agent 纪念日数据签名，debounce 500ms 重绘；Receiver 同时监听
  `DATE_CHANGED / TIME_SET / TIMEZONE_CHANGED` 跨零点刷新。

### 7.9 视觉调参规则（2026-12-13 复盘沉淀）

> 来自 12-12 ~ 12-13 这一轮「岛宽/形象宽/Y 偏移/预览布局」多次返工的复盘。
> 核心教训：**「同一个概念的多个实现必须用同一组常量」**、**「可逆性差的拆分先问会不会合并」**、**「先试后定，不要编译-猜-真机循环」**。

1. **尺寸常量集中**：所有岛高、形象宽、Y 偏移范围/默认值必须在
   `IslandWidgetContent.kt` / `IslandVisuals.kt` 顶部以 `internal const val` 定义，
   Composable / 设置页预览内禁止硬编码 `dp` 字面量。新增档位时先在常量区占位。
2. **档位复用优先**：新增小组件类型时必须复用现有档位常量
   （`MEDIUM_ISLAND_HEIGHT_COMPACT / MEDIUM_ISLAND_HEIGHT_REGULAR`），不允许自定义岛高。
   预览必须调用 widget 的尺寸推导函数（`ISLAND_BODY_ASPECT` / `FIGURE_WIDTH_RATIO` /
   `ISLAND_WIDTH_BOOST_DP` / `FIGURE_WIDTH_BOOST_DP`），禁止独立硬编码。
3. **范围/默认值单点定义**：可调参数（如 Y 偏移范围）用常量定义
   （`FIGURE_Y_OFFSET_RANGE = 30..60`），Controller 读取兜底 coerceIn、
   Controller 写入 coerceIn、VM 读取 coerceIn、UI Slider `valueRange`、
   UI Slider `steps` 全部引用同一常量，**禁止字面量分散**——每改一次范围要改 5 处，
   漏改一处会编译通过但运行时上下界不一致。
4. **「分档位调节」先问可逆性**：加「小号/中号分别调节」类设置前，先评估
   「未来会不会又合并？」。如果可能合并，用 `Map<WidgetSize, T>` 结构而不是拆字段
   （这次 `widgetFigureYOffsetSmall/Medium` 拆字段后又合并回单字段，DataStore / Snapshot /
   Controller / Refresher / VM / UI / 6 语言字符串全部回退，等于双倍工资）。
5. **视觉调参三步法**：改视觉参数时（1）先集中常量 →（2）设置页预览实时跟手 →
   （3）老师真机看一眼再提交。禁止「改一次编译一次装包一次」的循环。
6. **预览与 widget 是两套渲染**：Compose 预览（`SettingWidgetPage.IslandFigurePreview`）
   与 Glance widget（`IslandWidgetContent`）布局代码独立，每次改 widget 布局必须同步预览，
   反之亦然。预览的岛高/形象宽/Y 偏移必须调用同一套常量推导函数，不允许独立计算。

---

## 8. 主助手扩展开发与安装恢复

入口在 `app/.../data/extensions/development/`。`DevAccessStore.forApp` 启动时检查应用内 Python 服务已启用、未导出且声明隔离进程后提供设置。用户仍需在本机明确开启；Release 与 Debug 一致注册入口（2026-12-26 起，此前 Release 暂不注册）。旧版 WebView 若无所需能力，拒绝自动页面测试与预览。详见[阶段 1 验证记录](docs/extension-development/phase1-results.md)和[阶段 2A 工作区](docs/extension-development/phase2a-results.md)。

### 8.1 开发入口与撤销

- `ChatVM` 的用户发送路径传入 `USER_CHAT`。`ChatService` 在等待合并消息前捕获本机授权代次，按会话与主助手身份、触发来源创建 `DevTurn`。`MessageSource.NORMAL` 也可能来自后台。未标注来源、普通助手、临时会话、通话、重生成、定时任务和回调均没有开发能力。`USER_EXPLICIT_RESUME` 仅供用户在发起审阅的会话点按发送回执，或在该会话为本次审阅显式选择完成后发送。
- `DevAccessPolicy` 同时检查原授权与当前状态。换主助手或撤销后不能靠重新开启恢复旧回合。开关仅由宿主设置页控制，不写入助手模板、共享设置或模型参数。
- `GenerationHandler` 在每次交给 Provider 时重新检查入口，包括流式、非流式和重试。`FORCE_FINAL` 始终不带工具。保留 `ext_dev` 名称，过滤同名声明、系统提示来源和自定义工具字段。历史消息保持原样。`TextGenerationParams.retainedToolNames` 仅在本次发出请求时指定宿主保留的声明，不持久化。自定义 `tools` 仍可替换其他声明，四种文本协议都必须保留本次获准的宿主 `ext_dev`，撤销后不再补回。
- `handleDevCall` 在通用参数修复前判定输入，拒绝时仍返回配对结果。Google 的缺失 ID 只在当次响应组装后补齐，保留签名和原有 ID。新增动作须同步 `DevOperationCatalog`、参数校验、帮助、执行与六语活动文案。只有真实执行才上报 `TOOL_EXECUTING`，活动参数限已知动作名。
- **被拒调用保留可解析的参数**（2026-12-19）：只要原始参数能通过 `parseDevArguments`（有界 JSON 对象），拒绝结果的 `arguments` 就带上它，`GenerationHandler` 只在 `arguments` 为空（即解析不了）时才把这次调用替换成 `{}`。模型必须看见自己实际发了什么才能改正；此前一律清空，模型看到空调用配一条「缺 rev」，会判定是传输丢参数而反复重试同一种错误写法（2026-12-19 真机截图实测循环，与普通工具路径「回写参数」的修复同一个教训）。`rev` 等字段类型不符时返回固定 `reason`，不回显原值；校验口径不变（仍不接受字符串数字，不做参数修复）。

- 真实开发回合与紧随其后的续做使用 `DevelopmentHistory` 在请求副本上估算声明、参数和回执开销。按整个响应及其所有回执选取，保留任务、当前用户要求、同草稿检查点和近期失败。可选历史按块收缩，必需组放不下即停止。不得为压缩改写数据库、签名或全局 `toText()`。
- 进入待用户决定的状态后，同响应剩余调用只配对 `WAIT_FOR_DECISION`，不执行、不上报执行事件。此轮以无工具请求收尾。轮次上限与重复保护分别返回 `ROUND_LIMIT` 和 `REPEATED`。仅在强制终轮的展示和保存边界过滤意外的 DSML 调用封套。

- 开发开关的授权代次与主助手 ID 保存在同一份本机 noBackup 偏好中。首次加载且主助手相符时恢复同一代次。切换主助手、撤销或重新授权时递增。Python 公网授权仍使用自身的独立规则。轮次中断仅给出本回合宿主已确认的草稿查询入口，禁止自动续发或执行被拦截的调用。

### 8.2 安装恢复

- `ExtensionInstaller` 用同一把锁串行执行安装、卸载与恢复。先写操作记录和预期备份路径，再移动正式目录。注册、版本信息和 `DATABASE_COMMITTED` 必须在同一个 Room 事务内写入。
- 恢复要兼容旧日志的路径缺失和提交标记滞后。按宿主目录规则核对路径、包身份、入口、版本和数据库记录，再调用 `ExtensionRules.decideRecovery`。无法确认时保留文件和日志，暂停对该扩展的安装与卸载。扩展列表的 `observeSettledExtensions` 和注册表的 `observeRegistry` 共用未完成日志过滤条件。注册表在同一 Room 事务中读取扩展、工具配置和权限，禁止拼接独立 Flow 的不同提交。快照异步刷新，执行前仍需核对当前授权。
- 不批量删除备份，不在恢复时清空 Mini App 数据。覆盖升级中断的复测需同时检查正式目录、注册表、最新版本记录、合成数据行及再次恢复的结果。
- 个人备份勾选文件时，草稿走 `extensions/workspaces`。非内置扩展按登记逐个生成保留原二开标记的过滤包，写入归档的 `extension_packages/v1/`。与数据库一起备份时持有同一安装锁。未完成安装、过滤不通过、缺包或超限时在备份结果中报告跳过。禁止把安装目录当普通文件还原。
- 恢复先核对现有安装身份，冲突时保留本机内容并提示。缺包候选核对登记、包摘要和结构后放入 `noBackupFilesDir/extension-restore`，禁止自动执行。仅恢复数据库也要保留仍匹配的待审包。普通扩展登记存在、宿主安装目录确实不存在且没有未完成日志时，在“我的拓展”提供审阅恢复和手动选包。目标目录损坏、指向链接或归属不明时禁止当作缺包覆盖。仅允许用户审阅过的同 ID、同类型、同版或更高版本 ZIP 补装，重新请求权限，清除原助手选用和工具配置。
- 缺包重导使用 `REIMPORT` 日志，原登记保留到事务提交。旧版与目标版本可能相同，必须核验目标文件摘要、事务状态和 `lastCommitId`。未提交只回收本次写入的文件，已提交须先清理助手选用再解除日志隔离。旧数据接续必须单独征得用户确认并核验结构、记录与修订，不能凭同 ID 自动授权。

### 8.3 草稿工作区

- `ExtensionCreator` 保留人工入口，`ChatService` 给授权回合传入同一实例的 `WorkspaceService`。草稿操作在 `Dispatchers.IO` 上串行执行。编辑、校验、安装和删除均须携带实际加载的修订，禁止临写前重新取版本替代基线。
- `DraftEditorState` 在首次输入时登记未保存编辑。保存期间有新输入只推进基线，继续保留新文本。冲突时不切换文件、预览或安装。用户选择基于新版继续后，只有明确点保存才能写盘。宿主确认接管时复查授权代次、接收身份、文件摘要与修订。人工实际保存保留助手级绑定并推进任务修订与摘要，不再解除归属（2026-12-26 仓库决定）。
- 草稿归属为主助手级（2026-12-26 仓库决定）：`WorkspaceOwner` 的 conversation 仅作展示与审计，同一主助手的任意会话可直接继续已绑定草稿，不再触发接管；不同主助手仍须接管或拒绝。编辑器的归属以 `WorkspaceTask` 为准。切换活动草稿、关闭开发开关、人工保存和单独校验都不解绑。手动安装在开始校验及实际安装前均检查绑定。只有查询确认原会话不存在，编辑器才显示“解除绑定”。空标题、查库失败和助手名称缺失均不能证明会话已删除。用户确认后在工作区锁内复查任务、修订、文件摘要和会话，存在未保存编辑或测试进行中时不得解绑。该操作仅供宿主界面使用，保留草稿及修订，不授予安装权限。
- `WorkspaceDisk` 在 `filesDir/extensions/workspaces/<draft>/workspace.json` 保留旧字段，并维护固定身份、基础包指纹、文件摘要与修订。日志、回执、归属和活动指针位于 `noBackupFilesDir/extension-dev/`。禁止在模型参数里传入执行身份或批准结果。禁止把工作区元数据放入安装目录或导出包。
- 先写意图，再原子替换文件，最后推进元数据和回执。恢复仅接受变更前或变更后的摘要。两者都不匹配时保留现场。基础扩展缺失、已变化或禁止修改时只允许人工查看，不能当成全新草稿。

- `discover(name?,cursor?,scope?)` 分列草稿和安装版的身份摘要，不授予访问权。仅 `scope=export` 可见禁止二开的安装条目，不允许以此打开源码。若草稿基础过期，可用明确的 `open(app_id,version)` 从指定版本重建副本，保留旧稿。重名先由用户明确目标。接管绑定主助手、任务和修订，已有其他申请时不得挪用其请求 ID。人工编辑器仅在文件选择和编辑序列没有变化且无脏输入时跟进 Agent 的修订。接管待确认入口在聊天会话与草稿编辑器；`status(request_id)` 对同一主助手的会话返回接管决议。草稿内的文件删除/覆盖直接放行，不再有逐文件确认队列与 `CONFIRMATION_BUSY`，仍核对主助手归属、任务、修订与幂等回执。资源在编辑器及 `status` 里共用不含路径的别名，只有绑定任务的 `source_ref` 可用于写入。

- 仅 Agent 新建且未指定模板的 Mini App 默认拆分为 web/index.html、web/style.css、web/app.js。write 的 append=true 只追加到已有可读文本，单片最多 8192 UTF-8 字节，不补换行，不允许追加清单。与 patch 一样核对基线修订、调用身份和整包配额。整体覆盖仍受原有大小限制。

- `write` / `patch` 写入 `manifest.json` 时，针对本次提交的内容诊断。解码或身份检查失败时不写盘、不推进修订。诊断只用宿主定义的字段路径、数组下标和期望格式，禁止透传异常原文、未知键名和输入值。可保存的未知权限在成功回执中提示，完整校验仍由 `check` 执行。帮助和诊断共用 `ExtensionPermissions.KNOWN_PERMISSIONS`。

### 8.4 授权资源和候选校验

- 页面和工具共用存储方法及返回结构，页面要 `await Evolia.storage` 的方法，工具同步调用 `evolia.storage`。集合约束写在 `storage.collections[].schema` 的 JSON Schema 中。兼容解码会忽略集合直属的 `fields`，草稿 `check` 对此返回 `IGNORED_COLLECTION_FIELDS` 警告。合法的同名业务属性不受影响。
- 自定义工具的小应用可直接使用无模板的 `open(type=mini_app,name)`，自行添加 `tools[]` 和入口。显式 `mixed_miniapp` 保留示例，改 `tool_id` 时可以复用原入口，改路径时先 `move` 再更新清单。未引用文件不自动删除；信任草稿内的删除/覆盖直接放行，仍核对归属与修订。多余的操作参数仅在字段名属于宿主协议时点名，未知键和输入值不进入诊断。
- 操作签名、参数组合、帮助示例和按需参数 Schema 由 `DevOperationCatalog` 维护。实际分发在 `WorkspaceOperations.kt`。列表、搜索和分段读取的游标绑定任务、修订与查询条件。分页不绕过逐次授权。
- 宿主选择的资源在打开选择器之前绑定接收任务，返回后重新核实，模型只持有 `source_ref`。流式读取限制大小并复查摘要。信任草稿（由主助手创建或用户批准接管）内的删除/覆盖直接放行，不再逐次确认（2026-12-26 仓库决定）；仍校验主助手归属、任务、修订与幂等回执。来源引用仍绑定任务、修订与摘要，禁止用路径、URI 或模型传入的许可代替。
- `check` 先在锁内冻结 `noBackupFilesDir/extension-dev/candidates/` 下的只读副本，在锁外扫描后再核对当前任务、修订和文件摘要。旧副本须等读者释放才能回收。校验结果只适用于对应策略、基础版本及候选内容。混合包分别检查前端与每个工具，共享脚本只编译一次。缺少编译能力返回 `NOT_RUN`，禁止推断已测试或允许发布。详见[阶段 2B](docs/extension-development/phase2b-results.md)。

### 8.5 草稿自测及独立运行环境

- 自测参数组合错误用 `test_forms` 说明可用形式。进度中的 `first_failed_suite` 只引导查询原失败与复测，不能取代完整的审阅清单。参数校验能定位到用例时，以从 1 开始的 `step_number` 或 `case_number` 标出首个错误，批量附组号。不要回显非法输入。单组首屏 8 项全通过、后面有失败时，`first_unmatched` 补充首个失败的位置和受限摘要，保留原游标。独立工具用例各自从空存储开始，同组页面步骤和配对工具共享临时存储。
- 文件删除/覆盖不再进入待决确认，`status` 不再返回 `decision`/`file_decision`。安装、数据迁移、带真实数据/网络凭证的隐私试跑与导出仍须用户确认。预览操作栏须避开系统栏和挖孔，界面回归须验证触摸可达。

- 离线自测可通过 test.suites 顺序执行 1–6 组，总计至多 48 个页面步骤和 24 条工具用例。参数校验能定位到组时，返回从 1 开始的 `suite_number`、`suite_field` 和 `started=false`。整批先检查引用，再逐组复查任务、修订、候选和授权。每组独立出报告、保留失败。仅同组的页面和单个工具用例共享临时数据。待审时拒绝新批次或历史复测。单组和批量在启动页面或脚本前均核对工具、页面与测试引用。引用无效不得撤下待审申请。单组显式重测取得有效候选租约后仍使旧审阅失效。
- test.rerun_id 必须由模型明确提交。DevTestPlans 只从当前会话最近 256 条可见范围内的工具消息找普通用例，WorkspaceService 在执行前核对本机带密钥摘要，绑定草稿、任务、归属、授权代次、运行、用例组和输入。旧回执没有通过效力。联网包、私有试跑、网络模拟响应都不能用这条路径。历史缺失时重新提供完整用例。工作区归档不得额外保存原始输入。

- `WorkspaceService` 只向当前已校验的 PASS/WARN 候选发放读租约。执行不持工作区锁，回收时重新检查身份、授权、修订和内容。安装证据绑定当前候选和调用 ID，仅在内存有效。`WorkspaceTestArchive` 单独保存最近 64 次普通测试的脱敏摘要及每个场景首次失败，旧报告只能复查。取消、设备能力缺失和未执行均不能当成运行通过。
- `EvoliaApp` 在隔离进程与专用 `:draft_web` 进程跳过主应用初始化。草稿脚本通过 `IsolatedDraftEngine` 在非导出的 `:draft_script` 隔离服务中逐例编译或执行。源码走只读管道，SDK 仅调用主应用中的权限代理。严禁在失败时改用主进程执行。
- `DraftPageActivity` 只接收宿主发起的一次前台测试。每次使用不同的 WebView 数据目录和来源。只允许固定动作和来源受限的主框架消息桥。命名进程共享主应用 UID，禁止向页面传入真实数据或凭证。网页动作成功、DOM 断言、宿主记录数量、工具执行结果分别验证。页面与工具联合测试只共享本次合成数据。自动对话框须匹配预定文字与顺序，关闭只能在末步核实。预览仅用宿主固定标题和按钮，不能代替授权。入口页完成加载并发送 `LOADED` 后才能点按结束预览并发送 `VIEWED`，加载期间允许返回取消。自动测试中的 `reload` 若遇到待回执的 SDK 请求，等待回执发出后再刷新固定入口。宿主等待加载期间继续处理请求，沿用原超时和授权检查。
- 所有助手的 `eval_python` 必须经过 `PythonExecution → PythonWorkerClient → IsolatedPythonService`。只使用主 APK 中未导出的 `:python` 隔离服务。启动解释器前核对发送 UID、`Process.isIsolated()`，每次调用使用全新进程，进程退出后才允许提交。不在宿主启动解释器，不重放脚本，不使用旧伴随包，禁止清除宿主应用数据。
- `app/src/isolated/` 负责把当前构建变体的 Chaquopy 资产、ABI 索引和原生模块打入 APK。升级 Chaquopy、Python 或 ABI 前复核生成器、加载顺序和[单包测试](tools/python-single-apk/README.md)。Python 文件适配只提供路径兼容性。隔离依赖系统 UID 和宿主校验。只交换当前助手工作目录的快照，排除缓存，拒绝链接、越界、重复与超额数据，脚本报错、超时、取消或输入摘要变化时丢弃暂存结果。遵守第 5 节目录约定。
- Python 公网权限独立于扩展开发和草稿授权。默认关闭，保存在本机 noBackup 目录，绑定启用 Python 的唯一主助手及授权代次。请求由宿主限制为公网 HTTPS 443 GET/HEAD，禁止重定向、宿主凭证和任意请求头。撤销后旧任务不能重新获取权限。

- 正式页面与脚本、草稿页面与脚本共用 `ExtensionStorageCall`。插入或覆盖必须提供 JSON 对象，旧 `list` 只返回业务字段。`listEntries` 在每项外层单列宿主 ID，敏感试跑只能返回临时投影 ID。脚本异常不得包含原文或栈。捕获过的 SDK 拒绝仅作观察记录，不能覆盖后续独立异常。
- `test` 的覆盖差量针对当前候选，`status.progress` 只给建议。复测比较对象键规范化后的本机带密钥摘要，保留数组顺序、用例数量和断言目标。旧档缺少可比信息时明确要求复核。混合运行中的真实失败要单独保留，后续环境阻塞不能抹去。逐项确认仍由安装服务在发布时复核。

- 只有同一进程内、同一任务与授权代次下的独立离线工具通过记录可按依赖复用。每次编辑照常撤销候选与审阅。新候选通过完整校验后，`OfflineToolEvidence` 逐一核对基础版本、校验策略、整个清单、实际入口、外部输入及存储 Schema。保留原运行和候选 ID，审阅及发布时复核。联网包、模拟网络、页面、混合组、授权试跑、失败及替换组均不复用。运行器若新增文件读取能力，须同步扩大依赖集合或关闭复用。
- 普通断言失败只增加预期类型与长度。字符串按 Unicode 码点计数，数组和对象按元素和字段数量计数。`suspected_obsolete` 仅提示核查工具或页面移除、输入结构改变、相同输入与目标的不同预期。旧失败及当前复测失败都不能自动退役。

### 8.6 业务数据版本与恢复

- 缺包卸载以原始登记和安装目录确实不存在为前提。持有安装锁与独占使用权，在事务内复核，禁止沿缺包路径删除目录。保留记录时，无法读取原代码树只能用原 ZIP 摘要及数据版本绑定，必须验证原件并经用户确认才能恢复。没有原件证明时隔离保留。已卸载记录的清除需要两次确认和一次性快照，重装、数据变更及待恢复事务会使旧确认失效。

- Room 51 新增 `extension_data_state`。按 appId 记录业务结构版本、解析后结构摘要、数据修订和上次提交 ID。`MIGRATION_50_51` 按扩展、历史和数据的并集回填。无法判明旧版本时保留未知，不猜测为 v1。保留数据卸载时须保留结构信息。
- `MiniAppDataDAO` 对每次真实变更在同一事务推进修订。只读、插入冲突、未命中、事务失败均不推进。升级预检以持久化数据修订为准，不能仅比较应用版本。不要在 Room 事务内执行迁移脚本或等待用户确认。
- `ExtensionInstaller` 核对新旧文件摘要、业务版本和修订，提交时删除已不再声明的权限。启动恢复兼容旧日志，新日志要求校验文件集和提交 ID。备份恢复保留业务版本，禁止重放其他设备的安装日志。详见[运行验证](docs/extension-development/runtime-results.md)。

- 保留卸载在 `lastCommitId` 记录可核验的原包标识，恢复须核对原包、结构和记录修订并取得用户确认。缺少可信标识时不自动接入。升级前复核手动选择的目标、类型、版本和安装身份。保留数据后仍不得降级结构。卸载及重新安装时清理旧助手选择，普通升级保留。
- 卸载重装入口默认折叠在高级选项内。展开和进入清除确认页都不授予清除权。只有再次确认才调用 `confirmDiscard`。从会话发起的迁移取消会结束该次安装申请。
- 迁移预演需可核验的旧结构、完整逐版脚本和新版 `MigrationReadback`。缺包时可使用持久化的旧结构版本及摘要。在隔离进程按批转换副本，调用新版读取逻辑逐条断言，宿主只开放对本批目标行的一次读取。预演开始、读回、提交前持续复查原审阅。清空重装仍需二次确认，且重新选择权限和助手。迁移按 UTF-8 序列化后的大小划分完整记录。只允许宿主发起的迁移与新版读回走受限只读共享内存，单条业务数据仍限 256 KiB，普通脚本和 SDK 消息保留原限额。

- 已读回的批次写入宿主私有临时 SQLite 文件 `MigrationStage`。安装事务逐条核对摘要、总数、授权和修订，失败回滚。不得把迁移脚本移入 Room 事务，也不得将临时库带入备份。取消、到期、失败、成功或进程重建均回收暂存。5 分钟有效期包含审阅、预演和提交。过期后须重新审阅。
- 缺包且结构相同时，用户允许接续后才校验旧行。记录不符合结构时提示序号并保留数据，若用户选择丢弃，还须二次确认。I/O 失败、过期或撤销不能转入清除流程。参见[备份、迁移与本地验证](docs/extension-development/backup-and-migration.md)。

### 8.7 审阅、交付与导出

- `status.review.availability_at_install` 是安装时的快照。`NOT_SELECTED` 表示当时尚未为该助手选用，后续可从助手详情的「工具与搜索」开启。已安装工具的 Schema 查询和执行均经过 `ExtensionAgentTools.withCheckedTool`。当前助手未选用返回 `ASSISTANT_NOT_ENABLED`，助手身份失效返回 `ASSISTANT_NOT_AUTHORIZED`，缺少作用域权限返回 `PERMISSION_DENIED`。安装切换或快照与库态不一致时拒绝使用旧入口，不能借用历史授权。
- 独立离线工具用例逐例使用新的空存储，同组同一工具也不共享。跨页面和工具验证需在同一组内先做页面交互、断言，再运行一个读取用例。仅不适用的场景可用 `progress.proposal_if_inapplicable.args.exemptions` 中的原始 ID 提议豁免，仍需用户逐项确认。
- 手动预览加载完后可用宿主按钮返回原聊天，`DraftPageActivity` 暂留在独立任务，原聊天可恢复同一 WebView。切回聊天不发 `VIEWED`，原 3 分钟时限和授权复查持续生效。自动测试仍由 `FLAG_ACTIVITY_NO_HISTORY` 和 `onPause` 保证离开即取消。禁止通过页面 SDK 发送聊天、读取聊天或控制切换。
- 自动测试页面明确提示退出会中断脚本。结束离线试用后，可在原会话按修订和候选填写反馈。回填前复核授权、活动任务和已完成的预览凭证，只写空白输入框，由用户决定是否发送。禁止混合人工操作与自动测试证据。
- 普通聊天页的小应用栏只展示已启用且具备前端的安装项，走已有的 `Screen.MiniApp`。收起、展开、打开与返回不得切换会话、打开开发开关、授权或替助手启用工具。
- `progress.first_failed_suite` 和 `status.tests.failed_suites` 指向原始失败。只显示机器码、范围和位置。用例指针以零为起点，展示编号从一开始。历史失败用于安排复测，不能算作新候选通过。

- `PermissionUse` 按页面或工具 ID 和权限名计算新增作用域、展示与授权。页面只使用清单顶层权限。存量无分域记录只能按原始清单解释，不能把工具权限转给新增页面或新工具。旧安装和可核对的原件恢复仅在 Schema 位置去除重复 `required`、`enum`。新包严格校验。

- `DevelopmentReviewDialog` 使用当前会话 ID、主助手、本机授权代次和通话状态复核资格。`preview`、带 `access` 的 `test`、`request_install`、`request_export` 立即返回 `pending`，禁止挂起生成循环等用户。关闭开关后保留历史结果。过期、撤销、重启后不能重放旧许可。
- 同一主助手可在各会话审阅和查询状态。`WorkspaceReview.requester` 单独记录发起审阅的会话，重复申请不得改变它。终态通知经 `WorkspaceService.notices` 仅送回发起请求的会话，展示、领取和提交均检查会话身份。通知仅在内存中保留，限 32 条、10 分钟。安装、试跑和预览可逐次选择把结果发送给助手，默认只展示。迁移预演或等待二次决定期间不提前上报成功。发送走 `ChatVM` 的互斥提交和最新窗口恢复，复查当前授权、输入、生成、通话与语音状态，一条通知只能领取一次。回执不授予新权限，重启不得补发。
- 页面预览只用离线临时存储，不产生通过记录。敏感测试只允许隔离 QuickJS，主机分别征求集合字段与密钥代用授权。只可使用用户选择的服务，按固定路径执行单次 GET，模型结果仅含状态。禁止记录请求头、原始数据及凭证。
- `request_install` 被 `TEST_REQUIRED` 拒绝后可只读补充当前草稿、修订和候选的 `progress`。重新核查归属和授权，状态变化时不沿用旧提议。不得自动补交、豁免或授权。
- Agent 草稿只能发布完成必要测试的同一候选。页面核对动作和可观察变化，工具区分正常、参数拦截及脚本异常，混合包核对共享记录。修正预期、退役旧用例、不适用项和未验证的敏感试跑均需用户逐项决定。真实断言失败按安装内容保留，拒绝授权或仅修改测试说明均不能消除。改期望复测通过需另行确认。授权投影仅在工具读取到本次投影且覆盖申请字段时才可算作验证成功。页面按实际节点排除输入回显，`reload` 仅重载当前入口并保留本次临时存储。`ExtensionInstaller` 在切换和提交前复核权限。处理清除或迁移时先返回 UI，再持新批准执行。助手选用在 Registry 核对后独立更新，失败保留已安装版本。区分等待数据决策、失败、过期、撤销、结果未知、已安装及启用情况。回执仅供原会话查询，不能用于授权。
- `ExtensionUse` 按 appId 保护正式 WebView、工具及其宿主回调。安装和卸载遇到使用中的版本时拒绝切换。正式工具的存储目标来自宿主，脚本不接受 `app_id` 参数。
- `ExtensionExportDialog` 复用人工与会话入口。先核对用户审阅的版本和文件集，再按可发布文件规则生成包、检查敏感值并解包复验。导出标记和目标 URI 只能由用户决定。核对可见源码、资源清单和已知敏感标记，不能承诺识别媒体或混淆代码内的任意信息。隐私过滤后要按页面和样式的相对路径重验静态引用，缺失时先提示修正，禁止为补齐资源而放宽过滤。导出与接管只落盘有界状态回执，不落地授权。详见[阶段 12–15 验证](docs/extension-development/phase12-15.md)。

---

## 9. Markdown 文档阅读体系（2026-12-16）

> 核心文件：
> - `app/.../ui/components/richtext/MarkdownDocumentParser.kt`（纯解析层：标题提取、章节树、全文搜索）
> - `app/.../ui/components/richtext/MarkdownDocumentSync.kt`（阅读联动挂载点：块位置映射 + 搜索高亮）
> - `app/.../ui/components/richtext/MarkdownDocumentViewer.kt`（共享阅读组件：目录抽屉 + 搜索 + 正文 + 联动）
> - `app/.../ui/components/richtext/Markdown.kt`（`MarkdownBlock` 渲染入口，新增可选 `documentSync` 参数）
> - 单测：`app/src/test/.../ui/components/richtext/MarkdownDocumentParserTest.kt`

### 9.1 入口与适用范围

- `MarkdownDocumentViewer` 是唯一的 Markdown 阅读组件接入点。两个预览入口共用它：
  - `SandboxFileEditorPage` 预览模式（md/markdown 文件）。
  - `MarkdownViewerPage` 独立查看页（聊天里点击 .md 文件链接）。
- **TXT 不接入**：保持原 `ReadOnlyTextPreview` 只读文本预览。
- **编辑模式不接入**：`SandboxFileEditorPage` 编辑态仍走原 `OutlinedTextField` + Markdown 快捷条，不加目录/搜索。

### 9.2 AST 解析入口与偏移空间

- 复用项目现有 JetBrains Markdown Parser + GFM  flavour（`MarkdownElementTypes.ATX_1..6` / `SETEXT_1..2`）。
- **偏移空间统一是 preProcess 后文本**：`MarkdownBlock` 渲染前会先调 `preProcess(content)`（处理 LaTeX / `<think>` 标签），阅读组件解析时也必须先 `preProcess` 再喂给 parser，保证 AST 偏移与渲染、滚动定位、搜索高亮全部在同一坐标系。
- `preProcess` 已改为 `internal`（原 private），供 `MarkdownDocumentViewer` 复用。

### 9.3 目录（章节树）数据结构

- 标题提取严格基于 AST，不在原文跑正则：代码块 / 行内代码 / 段落中的 `#` 天然不会被识别为标题。
- `MarkdownHeading(id, title, level, startOffset, endOffset, parentId)`：
  - `id` 形如 `h1_0` / `h2_3`（按层级计数），**稳定唯一**，同名标题可区分。
  - `parentId` 由「最近一个 level 更小的标题」决定，支持层级跳跃（H1 → H3 不丢节点）。
- 目录抽屉用 Material3 `ModalNavigationDrawer`，默认关闭；目录按钮**始终显示**，无标题文档显示空状态（`md_reader_toc_empty`）。
- 父级展开/收起状态由 `collapsedIds` 本地维护；无子节点的标题不显示箭头。

### 9.4 全文搜索匹配规则

- `MarkdownDocumentParser.search(document, query)`：大小写不敏感子串匹配，无编辑距离 / 拼写纠错。
- 搜索范围基于 AST 叶子级正文（TEXT / ATX_CONTENT）+ 代码块整块原文，覆盖段落 / 标题 / 列表 / 表格 / 引用 / 代码块。
- `MarkdownSearchResult(startOffset, endOffset, blockStartOffset, headingId, snippet)`：
  - `blockStartOffset` 是命中叶子所属「顶层块」的起始偏移，用于定位滚动目标（不用估算行高）。
  - `headingId` 是命中叶子所属最近祖先标题 id（可能为 null）。
  - `snippet` 是前后各 24 字符的上下文，供结果列表展示。
- 输入侧 300ms 防抖（`LaunchedEffect(query, document) + delay(300L)`）；文档变化或关键词变化时后台线程（`Dispatchers.Default`）重新搜索。

### 9.5 正文定位机制

- **不估算行高**：`MarkdownBlock` 在每个顶层块（段落 / 标题 / 代码块 / 表格 / 引用 / 分割线）的 `onGloballyPositioned` 里上报 `startOffset → yInColumn`（相对正文 Column 顶部的 Y），写入 `MarkdownDocumentSync.blockOffsets`（`SnapshotStateMap`）。
- 跳转入口统一为 `scrollToOffset(scrollState, sync, offset)`：
  - 目录点击 → 传标题 `startOffset`。
  - 搜索结果点击 → 传 `result.blockStartOffset`（不是 `result.startOffset`，避免命中紧贴块顶）。
- 当前章节高亮：`LaunchedEffect(scrollState.value, blockOffsets, document)` 里找「最后一个 Y <= 当前滚动位置 + 20px 阈值」的标题 id，同步给目录抽屉。
- 文档内容变化时 `sync.clearPositions()` 清空旧 Y，避免 stale 坐标。

### 9.6 搜索高亮实现

- `MarkdownDocumentSync.highlightRanges` 是当前所有命中的 `IntRange` 列表（preProcess 文本空间）。
- `Markdown.kt` 的 `appendMarkdownNodeContent` 在 LeafASTNode 分支：写完文本后，用 `highlightRangesForLeaf(leafStartOffset, text.length)` 算出本地坐标区间，叠加 `SpanStyle(background = tertiaryContainer, color = onTertiaryContainer)`。
- **仅在「未 trim 且无 `<br>` 改写」时做精确偏移映射**，避免本地坐标漂移（标题 trim、<br/> 替换的叶子不高亮，宁可不亮也不能错位）。
- 清空搜索 / 退出搜索 → `highlightRanges` 为空 → 自动恢复正常文本。

### 9.7 性能与状态管理

- 文档解析只在 `content` 变化时重新执行（`LaunchedEffect(content)` + 后台线程）。
- 搜索只在 `query` / `document` 变化时重新执行（300ms 防抖）。
- 块位置映射用 `SnapshotStateMap`，不会因为每个块位置变化触发整个正文重组；正文滚动监听只读 `scrollState.value`，不写回文档。
- `sync` 只在 `content` 变化时重建；高亮变化时重建 `syncWithHighlight`（`blockOffsets` 保留，不会因此丢位置映射）。

### 9.8 文案与 6 语言同步

- 所有新增字符串走 `strings.xml` 并同步 6 个语言目录（`values` / `values-zh` / `values-zh-rTW` / `values-ja` / `values-ko-rKR` / `values-ru`）。
- 新增 key 前缀统一为 `md_reader_*`（`md_reader_toc_cd` / `md_reader_search_hint` / `md_reader_toc_empty` / `md_reader_search_empty` / `md_reader_search_count` / `md_reader_toc_title` 等）。

### 9.9 编辑模式与预览模式的状态隔离

- `SandboxFileEditorPage` 用 `useDocumentViewer = previewMode && isMarkdownFile && textState != null && loadError == null` 切两套布局：
  - true → 渲染 `MarkdownDocumentViewer`（自带顶栏：目录 / 搜索 / 切编辑 / 保存）。
  - false → 保留原 `Scaffold + OneUITopAppBar`（处理编辑态 / txt 预览 / 加载失败 / 加载中）。
- `textState` 由 VM 持有（`SandboxFileEditUiState.textFieldState`），旋转屏幕与预览/编辑切换不丢失；预览模式每次都读取 `textState.text.toString()`，保证编辑后切回预览看到最新内容。
- `未保存修改退出确认` / `手动保存` / `文件加载错误` 全部沿用原 `SandboxFileEditVM` 逻辑，本次未改动。

---

## 10. 电台 query_episodes 创建日期筛选（2026-12-19）

> 涉及：`app/.../data/ai/tools/RadioAgentTools.kt`（工具 Schema 与日期解析入口）、
> `app/.../data/radio/RadioAudioRules.kt`（纯函数 `RadioEpisodeRules.resolveCreatedAtRange`）、
> `app/.../data/radio/RadioRepository.kt`（`EpisodeQuery` 时间区间字段 + `applyEpisodeQuery` 过滤管线）。
> 单测：`app/src/test/.../RadioEpisodeDateFilterTest.kt`。

### 10.1 工具参数

- `query_episodes` 新增两个可选参数，均为字符串：
  - `start_date`：创建日期起始，格式 `YYYY-MM-DD`（含当天）；
  - `end_date`：创建日期结束，格式 `YYYY-MM-DD`（含当天）。
- 筛选依据节目 `createdAt`（毫秒时间戳）；只传其一表示单边界（该日期及之后 / 及之前）。
- 与 `channel_id` / `creator_name` / `status` / `title_query` 组合使用，不替代、不改变默认 `PUBLISHED` 行为。

### 10.2 解析与边界规则（`resolveCreatedAtRange`）

- 严格解析：正则限定 `YYYY-MM-DD`（月/日必须两位），`LocalDate.parse` 校验日历合法性，
  不自动纠正；格式错误 / `2026-02-30` / `2026-12` / start 晚于 end 均返回明确参数错误（不静默忽略）。
- 闭区间语义：`startTimeMs = 起始日 00:00`（含）、`endTimeExclusiveMs = 结束日次日 00:00`（不含），
  完整覆盖结束日期全天，不用 `23:59:59.999` 处理边界。
- 时区用设备当前时区（`ZoneId.systemDefault()`），纯函数带 `zoneId` 参数供单测固定时区。

### 10.3 分层约定

- **工具层负责解析日期字符串，Repository 只接收毫秒时间戳**（`EpisodeQuery.startTimeMs` /
  `endTimeExclusiveMs`，均可空带默认值，UI 侧 `EpisodeQuery` 构造不受影响）。
- `applyEpisodeQuery`（Repository 内部纯函数）执行顺序固定：创作者 → 状态 → 标题 → 创建时间 →
  排序 → 分页；日期过滤必须发生在排序与分页之前。
- 可见性过滤仍由 `RadioService.queryEpisodes` 在仓库层之后统一执行，日期筛选不改变权限边界。

---

## 11. Agent 扩展资料编辑与持久化（2026-12-21，硬约束）

> 核心文件：
> - `core-data/.../db/entity/AssistantExtendedField.kt`：字段枚举（`key` 与 AI 工具 fieldKey 一致）、
>   `AssistantExtendedFieldUpdate` 类型化更新结构、`applyFieldUpdates` / `withFieldValues` 纯函数。
> - `core-data/.../repository/AssistantExtendedStateRepository.kt`：统一字段级更新入口 `updateFieldsWithHistory`。
> - `app/.../ui/pages/assistant/detail/AssistantDetailVM.kt`：自动保存协调（防抖 / 批次 / 冲突 / 兜底）。
> - `app/.../ui/pages/assistant/detail/ExtendedEditRules.kt`：草稿合并与冲突检测纯函数（有单测）。
> - `app/.../ui/pages/assistant/detail/AssistantExtendedEditPage.kt`：编辑页（保存状态行 + 冲突提示）。
> - `app/.../data/ai/tools/LocalTools.kt`：`update_profile` 工具（assistant 分支走统一入口）。

### 11.1 统一字段级更新入口（硬约束）

- 用户手动编辑与 AI 工具更新 `assistant_extended_state` **必须**走
  `AssistantExtendedStateRepository.updateFieldsWithHistory(assistantId, updates, batchId)`，
  updates 用 `AssistantExtendedFieldUpdate`（枚举字段 + 值），**禁止**用无类型
  `Map<String, String>`，**禁止**拿调用方持有的旧实体做整行覆盖写入。
- 旧整行覆盖入口 `updateState` 已删除；新写入路径一律增量。事务内以**数据库最新实体**
  为基线合并指定字段（`DbTransactionRunner`，见 core-data 同名接口），因此用户与 AI
  并发改不同字段互不覆盖；无实际差异时不写库、不写历史（防抖重复触发幂等）。
- 历史快照（`profile_history`，复用 `ProfileHistoryRepository.saveSnapshotBeforeUpdate`，
  按字段保留最近 3 条）与主数据在**同一事务**内原子提交：不会出现主数据保存失败但
  历史已记录的情况。同批次同字段多次更新只记录「最初旧值 → 最终生效值」。

### 11.2 自动保存协调（AssistantDetailVM）

- 编辑页不再用 `remember(extendedState)` 初始化本地状态（旧实现会被 Room Flow 发射
  覆盖草稿）。VM 持有 `editDirty`（未保存草稿）+ `savedBaseline`（每字段最近一次以库
  为准的值），`extendedEditState` = 数据库最新值与草稿**按字段合并**：dirty 字段固定
  草稿值，其余字段实时跟随数据库（AI 更新自动同步进来）。
- 防抖 500ms：`onFieldEdited` 重启计时，到期取 dirty 快照提交一个批次；保存循环全程
  保持 Saving、dirty 清空后才显示 Saved（避免连续输入状态闪烁），保存期间的新编辑由
  下一批拾取。一次防抖批次 = 一个历史版本（batchId 共享）。
- 同字段外部冲突：库值 ≠ 草稿值 且 ≠ 保存基线 时判定冲突（纯函数
  `detectFieldConflicts`），不覆盖草稿，字段下方提示「继续编辑以你的为准 / 采用
  Agent 版本」（`adoptExternalValue` 放弃草稿同步库值，不产生写库）。
- 保存失败：状态 Failed + 重试按钮，草稿保留在 `editDirty`，不得丢弃也不得误报已保存。
- **退出兜底不走 viewModelScope、也不用 NonCancellable**：`flushPendingEdits()`（页面
  `onDispose` 调用）把剩余 dirty 交给 `AppScope`（应用级 SupervisorJob 作用域），
  join 等待 VM 内保存循环自然结束后接管，详情页退出 / VM 清理不影响兜底保存。

### 11.3 后续扩展约束

- 新增扩展资料字段时：`AssistantExtendedStateEntity` 加列（需 Migration）→
  `AssistantExtendedField` 枚举加 key（与 update_profile 工具 Schema、
  `toHistoryFieldMap` 渲染键同步）→ `fieldValue` / `withFieldValues` 加分支 →
  编辑页加输入框。字段 key 改动必须跑 `ExtendedEditRulesTest` 与
  `ProfileHistoryDiffTest`（工具键一致性有回归测试）。
- 其他需要写扩展资料的入口（未来新增）一律通过 `updateFieldsWithHistory`，
  不得直接持有 DAO 写入。
