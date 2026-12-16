# Evolia 架构总览

> 本文档是 Evolia 整体架构的入口索引。详细架构约定（Agent Activity / 历史窗口 / Python 沙箱 / 桌面浮岛等）见根目录 `AGENTS.md`。
> 审计日期：2026-12-16。所有模块信息已对照 `settings.gradle.kts` 与源码目录核实。

---

## 1. 技术栈

| 维度 | 选型 |
|------|------|
| 语言 | Kotlin 2.0+（使用 `kotlin.uuid.Uuid`） |
| UI | Jetpack Compose + Material 3 Expressive |
| DI | Koin |
| 持久化 | Room Database + DataStore + Kotlinx Serialization |
| 网络 | OkHttp + SSE（Server-Sent Events） |
| 后台任务 | WorkManager + AlarmManager |
| 脚本引擎 | Chaquopy（Python 3.11 沙盒）+ QuickJS |
| 本地推理 | MNN（子模块 `ai/src/main/cpp/mnn`） |

**SDK 配置**（`app/build.gradle.kts`，已核实）：

- compileSdk = 36，targetSdk = 36，minSdk = 28
- applicationId = `ailand.lastchat.rikkafork.cocolal`（沿用 LastChat 包名）
- versionCode = 44，versionName = `4.9.0.2`

---

## 2. 模块结构（已对照 settings.gradle.kts 核实）

| 模块 | 职责 |
|------|------|
| `:app` | 主应用模块。包含全部 UI（`ui/pages/` 与 `ui/components/`）、ViewModel、Service、工具实现、数据仓库 |
| `:ai` | AI 接口抽象层。Provider 定义、消息结构（`Message` / `Tool` / `Reasoning`）、SSE 解析、`me.rerere.ai.activity` 活动事件体系、MNN 本地推理封装 |
| `:core-data` | 持久化层。DAO、Room Entity、L0-L3 记忆流管理、窗口分页规则 |
| `:common` | 跨模块工具与扩展。含 `libwebrtc.aar`、共享 UI 主题、ImeAware、导航组件 |
| `:discover` | 发现页。日程规划、AI 书架、Token 审计等生产力工具 |
| `:document` | 文档解析与处理核心库 |
| `:highlight` | 代码语法高亮 |
| `:search` | 联网搜索 SDK（Exa / Tavily / 智谱等） |
| `:tts` | 文本转语音 Provider 实现 |
| `:asr` | 语音识别 Provider 实现 |
| `:app:baselineprofile` | 启动性能基线配置生成器 |

---

## 3. App 模块内部结构（已对照源码核实）

包根：`me.rerere.rikkahub`（沿用 RikkaHub 命名）。

### 3.1 数据层（`app/src/main/java/me/rerere/rikkahub/data/`）

| 子包 | 职责 |
|------|------|
| `db/` | Room 数据库、Entity、DAO、Migration |
| `datastore/` | PreferencesStore 键值存储 |
| `ai/` | AI 相关实现：`provider/`（多模型 Provider）、`tools/`（工具实现）、`mcp/`（MCP 协议）、`rag/`（记忆检索）、`sandboxfile/`（沙箱文件管理）、`radio/`（电台） |
| `extensions/` | 拓展中心 |
| `sync/` | WebDAV 备份与恢复 |
| `widget/` | 桌面小组件数据 |
| `planner/` | 日程规划 |
| `backgroundtask/` | 后台任务 |

### 3.2 UI 层（`app/src/main/java/me/rerere/rikkahub/ui/pages/`）

主要页面目录：`chat`（对话）、`home`（首页）、`assistant`（助手管理）、`setting`（设置）、`discover`（发现）、`extension`（拓展中心）、`call`（语音通话）、`radio`（电台）、`imggen`（生图）、`favorites`（收藏）、`miniapp`（小程序）、`developer`（开发者）、`webview`、`backup`、`markdown`、`share`、`menu`。

### 3.3 服务层（`app/src/main/java/me/rerere/rikkahub/service/`）

`ChatService`（对话生成核心）、`AgentTaskScheduler` / `AgentTaskWorker`（Agent 定时任务）、`DiaryWorker` / `DiarySchedulerWorker`（日记生成）、`BackupWorker`（WebDAV 备份）、`VoiceCallForegroundService`（语音通话前台服务）、`EvoliaMonitorService`（应用状态观察）等。

### 3.4 DI（`di/`）

`AppModule` / `DataSourceModule` / `RepositoryModule` / `ViewModelModule`——Koin 依赖注入模块。

---

## 4. 核心业务流程索引

以下流程的详细约定见 `AGENTS.md` 对应章节，本文仅做索引：

| 流程 | 详见 |
|------|------|
| Agent 执行过程实时活动（ActivityPill / 时间线） | `AGENTS.md` §1（含 §1.4 工具最短展示、§1.5 上报位置、§1.11 文案规范） |
| 历史消息浏览窗口与发送 | `AGENTS.md` §4（`ChatWindowRules` / `MessagePaginationManager`） |
| Python 沙箱与分层存储 | `AGENTS.md` §5（`PythonSandbox` / `upload` / `images` 目录） |
| 统一沙盒命令工具 `sandbox_command` | `AGENTS.md` §6（解析器 / 安全层 / 执行器） |
| 桌面浮岛小组件与关系记忆 | `AGENTS.md` §7（Glance / 纪念日 / 每日寄语 / 里程碑） |

---

## 5. 文档与代码冲突时的处理

**铁律**：如果本文档或 `AGENTS.md` 的描述与实际代码不一致，**以代码为准**。发现冲突时：

1. 先验证源码（`Read` / `Grep`），确认是文档过时而非代码 bug。
2. 向用户报告差异，不擅自修改业务代码。
3. 经用户确认后，更新对应文档章节。
