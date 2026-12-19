# 架构审查　从聊天请求到正式扩展

[技术设计总览](README.md) · [接口与状态](protocol.md) · [运行隔离与发布](runtime-release.md) · [实施计划](implementation-plan.md)

**结论**　Evolia 已有可以复用的手动开发和安装体系。需要新增的是跨回合的开发任务、受限的草稿运行与可核对的交付记录。先处理权限来源、跨执行环境隔离和安装恢复，再开放自动发布。最危险的组合是让未验证的草稿复用正式权限，同时把 UI 中先前的校验和确认当作当前安装依据。

## 1. 基线和证据边界

- 2026-12-18 只读核对上游，`master` 与 `upstream/master` 均为 [2742ee8927254c49902f570e62630571e4efbd26](https://github.com/dragonstaryuri-sys/evolia/commit/2742ee8927254c49902f570e62630571e4efbd26)。审查前工作树干净。文中源码行号固定在此版本。
- 核对范围包括[项目规范](../../AGENTS.md)、[架构索引](../../docs/ARCHITECTURE.md)、应用和 SDK 源码、安装存储、备份恢复、相关 JVM 测试。`:app` 持有业务编排和 Android 实现，`:core-data` 提供实体、DAO、仓库和助手模型，`:ai` 持有通用 Tool、Provider 和活动跟踪。当前 [AppDatabase](../../app/src/main/java/me/rerere/rikkahub/data/db/AppDatabase.kt#L58) 位于 `:app`，版本 50。
- 本文的“已具备”指对应局部职责能在源码中找到完整路径。单测结果列于第 5 节。涉及设备、进程死亡、隔离强度和真实供应商的结论是设计风险或待验证项，未当作运行结果。

## 2. 现有十条调用路径

| 环节 | 已有事实及证据 | 复用或调整 |
|---|---|---|
| 配置与注册 | [助手工具页](../../app/src/main/java/me/rerere/rikkahub/ui/pages/assistant/detail/AssistantToolsSubPage.kt#L197) 修改 [Assistant.localTools](../../core-data/src/main/java/me/rerere/rikkahub/core/data/model/Assistant.kt#L76)。[ChatService](../../app/src/main/java/me/rerere/rikkahub/service/ChatService.kt#L2074) 分主助手与普通助手构造选项，过滤临时会话后组装本地工具，再添加 MCP、电台和已安装扩展。 | 复用设置交互。新增开发开关和独立注册条件，不依赖 Python 或已安装目录。 |
| 上下文与工具定义 | [GenerationHandler](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L416) 在用户请求开始时创建上下文快照，[拼入工具 systemPrompt](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L1714)，[固定列表](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L449) 供模型请求与执行查找。OpenAI [Chat](../../ai/src/main/java/me/rerere/ai/provider/providers/openai/ChatCompletionsAPI.kt#L603) 和 [Responses](../../ai/src/main/java/me/rerere/ai/provider/providers/openai/ResponseAPI.kt#L272)、[Claude](../../ai/src/main/java/me/rerere/ai/provider/providers/ClaudeProvider.kt#L372)、[Google](../../ai/src/main/java/me/rerere/ai/provider/providers/GoogleProvider.kt#L433) 分别序列化。 | 入口稳定，细节随工具结果返回。开关变化时处理在途请求。 |
| 执行和历史 | [循环](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L859) 读取模型 ToolCall，通过轮次保护、临时会话及通话规则，[按名查找](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L954)，在真实执行时上报活动，[写入 TOOL 消息](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L1092)。[重复指纹](../../app/src/main/java/me/rerere/rikkahub/data/ai/ToolLoopGuard.kt#L54) 连续超过 2 次或超过配置轮次后触发收尾，默认 16 轮。 | 不另建模型循环。授权等待不得反复轮询。活动内存态不能承担断点恢复。 |
| 使用正式扩展 | [双工具](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/ExtensionAgentTools.kt#L40) 仅在目录非空时可用。查询时和[执行前](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/ExtensionAgentTools.kt#L220) 查 [Registry](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionRegistry.kt#L184)，再校验参数、读取安装入口、调用运行时。[MCP](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/McpAgentTools.kt#L52) 也通过目录按需发现。 | 保留已授权助手原有用法。新开发入口必须能创建用户第一个扩展。 |
| 通用文件与 Python | [LocalTools](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/LocalTools.kt#L394) 提供内嵌 Python 和模拟 CLI。[命令入口](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/SandboxCommandTool.kt#L28) 从助手绑定工作目录，[路径解析](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/sandbox/SandboxPathSecurity.kt#L32) 在根内解析。[Python 执行器](../../app/src/main/python/executor.py#L32) 切换当前目录并[执行代码](../../app/src/main/python/executor.py#L78)。 | 查询、定位、限量输出可以复用。CLI 路径检查的有效范围不包括任意 Python 运行过程。 |
| 工作区与校验 | [创建模板](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionCreator.kt#L132)、[从安装版复制](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionCreator.kt#L217)、[文本文件操作](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionCreator.kt#L352)、[校验记录](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionCreator.kt#L467) 已存在。[校验器](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionDraftValidator.kt#L104) 使用 Manifest 校验、资源和代码扫描、QuickJS 编译检查、内容摘要。 | 补归属、修订、操作日志、二进制、复制移动和候选快照。静态校验不能证明运行及交互成功。 |
| Mini App 预览 | [预览页](../../app/src/main/java/me/rerere/rikkahub/ui/pages/miniapp/MiniAppPreviewPage.kt#L45) 从草稿读取、使用内存存储和声明权限。[正式页](../../app/src/main/java/me/rerere/rikkahub/ui/pages/miniapp/MiniAppPage.kt#L59) 连接 Registry 和正式存储。两者使用 [WebView](../../app/src/main/java/me/rerere/rikkahub/ui/components/miniapp/MiniAppWebView.kt#L54)、[页面 SDK](../../app/src/main/assets/evolia/evolia-sdk.js#L75) 和 [Bridge](../../app/src/main/java/me/rerere/rikkahub/data/extensions/MiniAppBridge.kt#L118)。 | 复用渲染、消息和存储接口。新增隔离执行、动作、断言、刷新、失败取证和一致的网络通道。 |
| Tool Extension 运行 | [运行器](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionToolRuntime.kt#L153) 新建 QuickJS 上下文，注入 [同步 SDK](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionSdkPrelude.kt#L5) 与冻结的 `arguments`，对入口脚本求值并序列化结果。当前[注入服务](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionToolRuntime.kt#L270) 使用安装态存储和网络。 | 复用脚本协议与结果封装，抽出宿主接口。草稿按声明和测试授权运行，无需先安装。 |
| 安装、权限与可用性 | [编辑页](../../app/src/main/java/me/rerere/rikkahub/ui/pages/extension/ExtensionCreatorPage.kt#L281) 复查校验后目录安装，成功删除草稿。[包导入](../../app/src/main/java/me/rerere/rikkahub/ui/pages/extension/ExtensionWorkshopPage.kt#L152) 经 ZIP 入口。两者进入[安装器](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt#L67)，切换目录并写 Room。[Registry](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionRegistry.kt#L73) 合并扩展、配置及授权 Flow 后在 IO 读取清单。 | 收敛到同一发布协调器。区分文件已提交、Registry 已刷新、当前助手已选用和正式可调用。 |
| 导出、备份与恢复 | [导出](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionTemplates.kt#L36) 遍历安装目录，并重写包内二次开发标记。[WebDAV](../../app/src/main/java/me/rerere/rikkahub/data/sync/WebdavSync.kt#L377) 对 FILES 备份草稿，不含安装目录。[数据库清理器](../../app/src/main/java/me/rerere/rikkahub/data/sync/DatabaseSanitizer.kt#L91) 的恢复白名单含扩展、权限、业务数据和安装操作表。 | 发布包、用户备份和本机授权各用自己的清单。恢复记录不直接当成可执行操作。 |

## 3. 优先风险

以下按触发条件和后果分级。P0 表示开放相应能力前需解决，P1 表示完整交付前需解决。分级是本方案的工程建议。

### P0 · 身份、执行与数据完整性

1. **请求来源存在歧义。** [定时任务](../../app/src/main/java/me/rerere/rikkahub/service/ChatService.kt#L775) 和[后台回调](../../app/src/main/java/me/rerere/rikkahub/service/ChatService.kt#L936) 都可进入 `handleMessageComplete`，且回复来源可为 `NORMAL`。只检查 `isMain` 和回复来源，无法证明用户主动发起了本轮开发。需从调用点传明确来源，未知来源不给开发能力。当前[临时会话规则](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/TemporarySessionToolRules.kt#L74) 按具体工具名拦截，新增入口需同时覆盖注册和执行。
2. **隔离不能只在开发工具中做。** [应用启动](../../app/src/main/java/me/rerere/rikkahub/EvoliaApp.kt#L86) 初始化 Python，随后在同一应用调用 [executor](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/LocalTools.kt#L421)。只给开发会话关闭 Python 无法约束其他助手或并发会话。QuickJS [超时路径](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionToolRuntime.kt#L116) 也明确指出放弃等待不能保证终止原生代码。需分别验证隔离和资源回收，未做越权实验。
3. **校验、确认和交付尚未绑定。** [校验新鲜度检查](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionCreator.kt#L526) 后再由[安装器递归复制](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt#L103)，中间若编辑器保存，暂存内容可能改变。目录分支将包摘要置空，未沿用 [ZIP 读取器](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ZipPackageReader.kt#L37) 的全部限额。应从同一份冻结文件集校验、运行和发布，并在切换前对照实际暂存内容。
4. **安装中断时存在恢复窗口。** [旧目录先重命名](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt#L208)，随后补写备份路径。若此时中断，[恢复规则](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionRules.kt#L200) 对 `FILES_STAGED` 只选择清理。[启动恢复](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt#L368) 处理后还遍历清理备份。另一个窗口是 [Room 事务](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt#L270) 提交后才[写入已提交标记](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt#L316)。中断可能使新数据库状态匹配旧文件。恢复前需以持久化意图、目录实况与事务内标记共同判定，未确定的备份不能清理。
5. **草稿或安装状态不完整时不能推定可写。** [requireEditable](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionCreator.kt#L449) 在元数据缺失、无基包或找不到安装版时返回。无基包可能合法，丢失关联则需核查。[保存文本](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionCreator.kt#L383) 归一版本，未像创建和删除那样显式排除 `workspace.json`。Agent 入口必须绑定不可由请求修改的目标身份、来源及基础版本。
6. **旧授权和旧数据可能跨版本残留。** [更新权限](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt#L295) 只逐项 upsert，未见同一事务删除不再声明的权限。[Registry](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionRegistry.kt#L84) 聚合全部已授予行。需回归“删除权限 → 再次声明”，执行时取当前声明和实际授权的交集。[卸载](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt#L347) 默认保留数据却删除版本记录，重装可能遇到没有源版本的数据。不得用空版本推断没有数据。

### P1 · 一致性、成本和可维护性

- **混合扩展容易漏验。** [校验分支](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionDraftValidator.kt#L113) 对 Mini App 扫描所有 JS，但这不等于执行其中声明的工具。工具参数 Schema [允许缺省](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ManifestValidator.kt#L98)，需明确无参工具和未声明约束的区别。每个声明工具和前端分别记录运行证据。
- **内存存储只覆盖一条路径。** [WebView](../../app/src/main/java/me/rerere/rikkahub/ui/components/miniapp/MiniAppWebView.kt#L69) 开启 DOM 存储，预览与正式页都使用[同一资源来源](../../app/src/main/java/me/rerere/rikkahub/data/extensions/MiniAppBridge.kt#L80)。页内状态、缓存、导航及原生桥需分别验证。预览页注释提及真实网络，但[实际分派](../../app/src/main/java/me/rerere/rikkahub/data/extensions/MiniAppBridge.kt#L179) 只有存储、UI 和导航。不能从注释推出存在受管的页面网络 SDK，也不能据此推断页面无法联网。
- **网络和日志的限额要在读取时生效。** [网络服务](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionNetworkService.kt#L89) 先整读响应再检查 5 MiB。改为流式限量，拒绝越限内容进入模型。生成过程把消息传给 [AI 日志管理器](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L2460)，敏感值须在进入 ToolResult、活动或日志前处理。此处没有认定日志已经泄漏信息。
- **预览刷新和安装缓存存在时序差。** [预览页](../../app/src/main/java/me/rerere/rikkahub/ui/pages/miniapp/MiniAppPreviewPage.kt#L66) 以草稿 ID 记忆清单，正式 Registry 又是异步快照。新修订需重新创建会话，安装后应等待目标版本可观察再判断可调用。
- **沙盒目录名不能当身份。** [PythonSandbox](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/PythonSandbox.kt#L45) 使用助手 ID 前四位定位目录，短前缀可能相同。开发草稿、资源授权和任务归属使用完整 ID。跨区引用须另查资源所有权，不能仅凭短目录确定来源。
- **导出范围过宽。** [现有校验摘要](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionDraftValidator.kt#L278) 排除工作区元数据，但目录安装和导出都递归处理目录文件。需对实际归档内容做白名单验证。未认定某个已导出的包包含敏感数据。

## 4. 能力归类与改动边界

| 类别 | 结论 |
|---|---|
| 已具备的局部能力 | 模板、人工编辑、静态检查、手动预览、安装包读取、已安装工具调用、助手选择、导出标记 |
| 可直接复用 | Tool 与消息协议、ActivitySink、模板与 SemVer 规则、Schema 子集校验、包限制、MiniAppStorage 接口、现有助手启用集合 |
| 需要扩展 | Creator、校验器、Bridge、QuickJS 注入、安装和恢复、授权同步、包导出、备份恢复、工具活动文案 |
| 尚缺的端到端能力 | 单一开发入口、任务续接与冲突检测、可验证的隔离、自测驱动、同版证据和人工授权、业务数据迁移、受管清除重装 |
| 应保持原行为 | 普通助手的已授权工具、MCP、文件管理合法操作、历史工具消息、人工编辑、旧包导入、聊天窗口和发送语义 |

## 5. 设计评审时的原始基线

下文保留修订前的记录。后续 [阶段 0 验证](phase0-results.md) 已复跑同一筛选集、修订旧测试并补充设备实验。

离线复跑现有 JVM 筛选集，Gradle 因两项失败返回非零。依据 `ai/build/test-results/testDebugUnitTest` 与 `app/build/test-results/testDebugUnitTest` 共 18 个 XML 测试套件统计。

| 范围 | 通过 / 总数 |
|---|---:|
| ActivityTracker | 15 / 15 |
| ExtensionAgentTools、ExtensionDraftValidator、ExtensionRules、JsonSchemaValidator、ZipPackageReader | 76 / 76 |
| 临时会话、循环保护、收尾、活动信息 | 49 / 49 |
| Sandbox 系列 | 186 / 188 |
| **合计** | **326 / 328** |

- [SandboxPathSecurityTest](../../app/src/test/java/me/rerere/rikkahub/data/ai/tools/sandbox/SandboxPathSecurityTest.kt#L58) 期望拒绝传入的系统绝对路径。当前[实现](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/sandbox/SandboxPathSecurity.kt#L40) 把前导斜杠解释为虚拟根，与 [AGENTS 第 6.3](../../AGENTS.md#L434) 一致。下一步应断言解析后的真实位置仍在指定根内，并对照原始外部目标。失败本身不能证明读到了外部文件。
- [SandboxFileRulesTest](../../app/src/test/java/me/rerere/rikkahub/data/sandboxfile/SandboxFileRulesTest.kt#L354) 期望 `py` 和 `json` 不可编辑，当前[白名单](../../app/src/main/java/me/rerere/rikkahub/data/sandboxfile/SandboxFileRules.kt#L154) 含两者。先独立核对文件管理产品规则，避免为了新功能收紧原有合法能力。

**可复跑命令**（在已配置 Android SDK、JDK 和 Chaquopy 构建环境、依赖已缓存时，从仓库根目录运行）。

```sh
sh gradlew --offline --console=plain --max-workers=4 \
  :ai:testDebugUnitTest --tests '*ActivityTrackerTest' \
  :app:testDebugUnitTest --tests '*Extension*Test' --tests '*ZipPackageReaderTest' \
  --tests '*JsonSchemaValidatorTest' --tests '*Temporary*Test' \
  --tests '*ToolLoop*Test' --tests '*ToolActivityInfoTest' --tests '*Sandbox*Test' --continue
```

本机使用已有开发脚本配置环境后运行同一组 Gradle 任务。未修改断言。未执行全量构建、设备自测、真实 API 联调、进程故障注入或新功能测试。历史环境记录的 WebP 导入设备测试编译不一致需要在第一阶段复核。
