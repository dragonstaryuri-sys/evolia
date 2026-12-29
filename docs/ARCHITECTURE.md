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
| 主助手扩展开发 | [AGENTS.md 第 8 节](../AGENTS.md#8-主助手扩展开发与安装恢复) · [实施与验收](extension-development/delivery.md) |
| 扩展安装与恢复 | `ExtensionInstaller` → `ExtensionRules.decideRecovery` → `ExtensionDAO.observeRegistry` → `ExtensionRegistry` |
| 人工编辑与 Agent 草稿读写 | `DraftEditorState` / `ExtensionDevTools` → `WorkspaceService` → `WorkspaceDisk` · [阶段 2A](extension-development/phase2a-results.md) |
| 授权资源和候选校验 | `WorkspaceOperations` → `WorkspaceService` → `WorkspaceCandidates` → `CandidateValidator` · [阶段 2B](extension-development/phase2b-results.md) |
| 候选自测和报告 | `WorkspaceService` → `DraftToolTests` / `DraftPageTests` → `IsolatedDraftEngine` / `AndroidDraftPageEngine`。主应用中的 `DraftCapabilities` 代理临时存储与公共网络，混合测试可共享一个临时集合 |
| 用户审阅 | `WorkspaceReview` / `ExportReview` → `DevelopmentReviewDialog`。用当前聊天目标和授权代次复核，工具调用与用户决定分离。敏感测试由 `PrivateTestSession` 代理本机数据投影和一次性服务请求 |
| 正式交付 | `WorkspaceService.publish` → `ExtensionInstaller` → `ExtensionRegistry` → `SettingsStore`。助手选用与安装分开确认，备份恢复不重放决策。人工及会话导出共用 `ExtensionExportDialog` 和 `ExtensionPackageExport` |
| Python 单 APK 隔离 | `LocalTools.eval_python` → `PythonExecution` → `PythonWorkerClient` → 未导出、独立 UID 的 `IsolatedPythonService`。通过 `PythonExchange` 传工作副本，按需交给 `PythonNetwork` 代理。见[构建与回归](../tools/python-single-apk/README.md) |
| 业务数据升级 | `AppDatabase.MIGRATION_50_51` → `extension_data_state`。变更由 `MiniAppDataDAO` 同事务推进修订。安装器核对 `ExtensionDataPlan`、文件集、业务修订及提交 ID。备份恢复不复制安装操作日志 |

`ChatVM` 标明用户发送来源，`ChatService` 捕获本机授权并在主助手会话中装配开发入口。`GenerationHandler` 在每次请求、重试和工具执行前复核资格。`ext_dev` 与已安装扩展的 `call_extension_tool` 分开，沿用现有 ToolCall、ToolResult 和 Activity 结构。Debug 在检查应用内隔离服务声明并得到本机用户授权后提供入口。Python 联网另行授权。Release 暂不开放。

`ExtensionAgentTools.withCheckedTool` 为已安装工具的 Schema 查询和执行分别取得读锁，复查助手选用、扩展及工具开关、安装身份和分域权限。两条路径返回相同的拒绝原因。助手未选用、助手身份失效、缺少工具权限和扩展更新中分别返回 `ASSISTANT_NOT_ENABLED`、`ASSISTANT_NOT_AUTHORIZED`、`PERMISSION_DENIED` 和 `EXTENSION_CHANGED`。安装回执中的 `NOT_SELECTED` 仅说明安装时的选用状态，不替代调用时的检查。

页面异步使用 `Evolia.storage`，工具同步使用 `evolia.storage`。`listEntries` 提供记录 ID，`list` 保持纯数据结构。集合约束由 `storage.collections[].schema` 定义，`CandidateValidator` 针对会被忽略的集合直属 `fields` 发出警告。离线工具测试逐例隔离，页面步骤与同组的唯一工具用例可共享本次临时存储。

扩展列表与注册表共用安装日志过滤条件。注册表通过 Room 事务和 `@Relation` 同时读取已完成安装的扩展、工具开关和权限，再在 IO 线程解析安装目录。执行入口仍需复查授权与版本。预览首次加载成功后才允许结束并记录已查看。自动测试刷新入口前先发送待处理的 SDK 回执。批量测试参数错误可按组定位，已运行的组独立记录结果。详见[阶段 28 业务回放与注册表修复](extension-development/phase28.md)。

普通聊天与临时聊天共用 `PendingVoiceReplies` 的调度规则。每次文字发送只走一次 `ChatService.sendMessage`，同一会话有新语音时并入转写完成后的回复。单组和批量自测先验证目标。安装缺少证据时，工具可在重新核对当前候选后返回只读进度。详见[阶段 29 聊天发送与自测纠错](extension-development/phase29.md)。

草稿自测在执行前定位参数错误所在组、步骤或用例。单组回执保留分页，并在首屏补充后页首个失败的受限摘要。进度中的首个未解决测试组通过归档关联原始报告，新增一组通过记录仍需处理原失败。`WorkspaceOperations` 将文件拒绝与当前候选的自测、安装进度分开报告。`DraftPageActivity` 根据系统栏、挖孔和输入法调整预览可用区域。详见[阶段 30 真实模型复测](extension-development/phase30.md)。

[扩展开发反馈 #5](https://github.com/dragonstaryuri-sys/evolia/issues/5) 的手动预览通过 `AndroidDraftPageEngine` 恢复原任务，聊天和页面不交换内容。自动测试仍禁止人工介入。同一主助手可跨会话审阅和查询结果。`WorkspaceReview.requester` 标明发起本次审阅的会话，终态通知只发给它，独立于草稿创建会话。用户可选择让 `ChatVM.sendDevelopmentNotice` 发送一次结果，复用现有窗口恢复与发送流程。数据迁移等待决定期间没有安装成功回执。清除重装先展开高级选项，再进入永久删除确认。

`OfflineToolEvidence` 只缓存独立离线工具的依赖摘要和受限的运行观察值。候选重新校验后，`WorkspaceService.reportsFor` 核对依赖后汇总可复用证据与当前测试，安装前再次核对。过时提示沿用首次失败档案与当前实现或新断言的可比信息，保留逐项审阅。详见[扩展开发协议](extension-development/protocol.md)。

`HomeMiniAppsOverlay` 挂在 Home 聊天页：默认隐藏，在列表顶部下拉唤出（嵌套滚动手势，阈值外松手展开，点击空白或返回收起），按启用状态和前端筛选，排版为微信小程序式图标网格。点击进入 `MiniAppPage` 并复核当前版本与使用权。自动测试保持输入隔离。手动试用结束后，`DevelopmentReviewDialog` 通过 `WorkspaceService.canGiveFeedback` 查验原任务和候选，向当前聊天的空输入框提供可编辑文字。失败诊断按原测试组给出位置，仍须用同组、同范围复测。

缺包卸载由 `ExtensionInstaller` 在安装锁、使用锁和 Room 事务内核对登记。原 ZIP 身份可验证时，`ExtensionDataPlan` 绑定数据修订和原包，重新导入仍走用户审阅。无法验证时保留数据但拒绝复用。已卸载且无待恢复事务的数据通过 `MiniAppDataDAO` 独立列出并支持二次确认清理。详见[阶段 31 至 35](extension-development/phase35.md)。

开发请求用 `DevelopmentHistory` 按调用组估算并保留任务、用户锚点和近期失败。裁剪仅影响请求副本，开发授权停止后不再新注入。待审回执使 `GenerationHandler` 跳过同响应余下调用并逐项回执，以不同于轮次耗尽的无工具提示收尾。宿主依据真实审批状态继续，不使用模型文本作为确认。

页面和脚本在草稿与正式环境均经 `ExtensionStorageCall` 校验写入对象，`listEntries` 返回独立于业务字段的宿主 ID。自测对比用例输入、目标、预期及增删，用本机摘要避免在历史中存放原始参数。覆盖差量和审阅提议只用于指导下一步，单独审批每项变更。详见[自主开发改进与复测](extension-development/autonomy-results.md)。

Agent 新建默认 Mini App 时，`ExtensionTemplates.splitMiniApp` 提供独立页面、样式和脚本。长文本可在 `write` 中逐次传 `append=true`，每次使用上一回执的修订。宿主继续拒绝清单追加、二进制追加和超额片段。中断后按本轮的 `on_resume` 查询最新工作区。

`discover` 按可二开的安装版本及草稿列出身份摘要。`open` 请求接管时绑定申请会话与当前修订，同名或冲突时须明确目标。人工编辑和对话开发共享 `ExtensionCreator` 持有的工作区服务。助手与会话身份来自宿主，独立于草稿文件。写入按加载时的修订提交，发生冲突时人工编辑器保留输入。工作区摘要用于核对写入中断后的文件状态。安装和导出均排除 `workspace.json`。

编辑器的 `DraftBindingRow` 订阅 `WorkspaceService.observeBinding`，同一修订上的会话接管也会刷新。助手名来自本机设置，原会话标题由 `ConversationRepository.observeConversationTitle` 只查询对应行的标题列。会话缺失时经用户确认，`releaseDeletedConversation` 在工作区锁内核对原任务、修订和文件摘要，重新查库并拒绝有未保存输入或正在测试的草稿。解绑清理当前任务的访问、候选与待审请求，保留文件和修订，其他草稿的活动指针不变。手动安装仍须通过校验、内容比对和权限确认。

清单写入通过 `WorkspaceService.mutate` 校验本次提交。解码失败时，`ManifestValidator` 按 `ExtensionManifest` 的序列化描述定位字段，身份不匹配由工作区定位。失败时文件和修订保持不变。`WorkspaceOperations` 在保存后检查清单和各工具的权限声明，提示超出白名单的字段。完整包校验仍以 `check` 的候选快照为准。诊断格式见[开发协议](extension-development/protocol.md#4-错误与-ui)。

`ext_dev` 的设备回放使用合成数据。文本分页绑定任务和修订，资源引用由宿主签发并绑定原始文件摘要。`check` 先在锁内复制并核对文件清单，随后在锁外校验只读副本，最后重新核对任务、修订和摘要。缺少必需检查时返回 `NOT_RUN`。静态结果不等同于运行、安装或授权记录。

`GenerationHandler` 将本会话消息交给获准的 `handleDevCall`。`DevTestPlans` 解析单个和批量离线测试。显式复测时仅以原工具回执寻找输入，`WorkspaceService` 根据本机摘要核对任务、授权、运行及用例，再在当前已校验候选上执行。`DevAccessStore` 将开发授权代次与开关同事务保存在 noBackup 偏好，避免重启时回退或重复使用。过程不向模型回传旧测试输入，不恢复旧通过状态，也不替用户完成审阅。见[阶段 27 的恢复和批量自测](extension-development/phase27.md)。

自测报告分成两类。当前候选的运行证据由 `WorkspaceService` 持有。换版后只有通过依赖复核的独立离线工具测试可以复用，进程结束后所有通过凭证失效。`WorkspaceTestArchive` 持久保存脱敏历史及场景首次失败，供复测和用户核对变更。工具按正常、参数拦截、执行异常分别覆盖，页面断言应证明可观察变化，联合测试核对实际读写。模拟网络和对话框会标明，敏感试跑的授权范围及状态单独记录。

安装器先记录备份意图，再切换文件。数据库版本和提交标记同事务更新。启动和异常恢复都核对数据库与目录，未完成操作从注册快照排除，保留无法确定归属或版本的文件。当前为 Room 51。正式页面及工具持有 `ExtensionUse` 读租约，升级和卸载申请独占。正式存储由宿主绑定应用 ID，超时后拒绝新的宿主回调。

本地和 WebDAV 私人备份共用 `WebdavSync`。选择文件时，`ExtensionPackageBackup` 在安装锁内构建已安装扩展的独立代码包，保留原二开标记，复用发布文件过滤和静态依赖检查。登记和业务数据随数据库保存。恢复先解到私有暂存区，核对本机冲突，禁止普通 ZIP 条目写入安装目录。匹配的包只进入待审区，用户可在“我的拓展”审阅恢复。

备份恢复后，`ExtensionInstaller.missingPackages()` 从无待办日志的登记中筛出确实缺少安装目录的非内置扩展。拓展中心单列缺包项，常规 ZIP 导入和定向重新导入共用 `ExtensionZipReview`。审阅绑定原登记与所选包，安装时复核。零权限包也须确认。新包的权限、工具配置和助手选用按首次安装处理。数据库有业务行时，结构一致仍须单独确认和逐条校验。结构变更沿用迁移预览或二次确认清除。旧结构不明时不得仅按 ID 交给新包。

重导使用 `REIMPORT` 操作，文件切换没有旧目录可备份。相同版本的重导依靠操作 ID 和事务提交状态区分回滚与清理，目标摘要不符时保留现场。常规同版本安装限制保持不变。参见[缺包重导测试](../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionReimportTest.kt)。

更新通过目标身份和包摘要复核。保留数据卸载把可验证的包标识写入原有数据状态，恢复须由用户确认，原包恢复后再进行异构升级。`RecordMigration` 在隔离服务分批转换，`MigrationReadback` 使用新版入口逐条读回。宿主按批写入临时库 `MigrationStage`，提交时在 Room 事务内复核行数、摘要、业务修订和审阅有效期。临时库随取消、过期、提交或进程回收清理。详见[备份恢复与大批量迁移](extension-development/backup-and-migration.md)。清空重装需二次确认。升级保留助手选择，重新安装须重新选择。提交结果不明确时保留原会话回执，禁止凭回执授予权限。详见[阶段 12–15 回归](extension-development/phase12-15.md)。

- 组装模型请求时只把该次允许保留的工具名交给文本协议适配器。自定义数组替换后保留宿主真实声明，关闭或撤销不在新请求中补回。助手、会话和工具执行检查不变。
- `WorkspaceService` 分开返回安装版与草稿，版本过期时保留原件。接管与导出分别记录结果，草稿内文件修改按主助手、任务和修订校验。页面按节点排除自回显，授权联调按实际投影来源、安装内容和断言历史判定，授权试跑结果和用户授权不可跨候选复用。
- `PermissionUse` 以页面或工具 ID 区分能力使用方。旧表权限按旧清单映射，升级不扩大到其他使用方。旧安装读取时仅兼容重复列表，新包严格验证。宿主迁移与读回通过 `MigrationPayload` 传输有界大记录，不放宽普通脚本限制。导出按过滤后的文件树检查静态依赖，保存前与重新解包后分别校验。

---

## 5. 文档与代码冲突时的处理

**铁律**：如果本文档或 `AGENTS.md` 的描述与实际代码不一致，**以代码为准**。发现冲突时：

1. 先验证源码（`Read` / `Grep`），确认是文档过时而非代码 bug。
2. 向用户报告差异，不擅自修改业务代码。
3. 经用户确认后，更新对应文档章节。
