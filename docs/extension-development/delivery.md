# Evolia 主助手扩展开发 · 实施总结

本文保留阶段 0–7 的验收快照。后续实现、测试数量和工具声明开销见[审查后优化](optimization-results.md)。

**本阶段交付为可安装的 Debug 版本。** 在支持的设备上，用户可让主助手开发 Mini App、独立工具和带工具的 Mini App。草稿、校验、自测、预览、审阅、安装与导出已接入应用。模型部分采用固定响应回放，页面、脚本、数据库和安装使用真实 Android 组件。尚未用付费模型自由生成项目，未开放 Release。

[设计记录](README.md) · [工具用法](protocol.md) · [设备及运行记录](runtime-results.md) · [构建与安装](../DEVELOPMENT.md)

## 1. 架构与决策

- **入口和权限。** 主助手在获准的普通会话中只增加 `ext_dev(op,args)`。`open` 直接建立或继续任务，常用签名随声明提供，`help(topics)` 可一次查多个操作和 SDK 片段。这样减少固定输入，同时保留结构化参数校验。查询次数仍由模型决定。已安装工具继续使用 `call_extension_tool`。模型无权自行开启开发。
- **身份和撤销。** `ChatVM` 标记用户发送来源，`ChatService` 捕获主助手、会话和授权代次，`GenerationHandler` 在提交请求、重试和分发时复核。切换主助手和关闭开关会撤销旧权限，已有消息照常保留。普通助手、临时会话、重生成、通话和后台任务不获开发入口。继续沿用原有消息和 Activity 事件。
- **工作区。** 人工编辑器和 Agent 共用 `WorkspaceService`。草稿和已安装目录分开，写入核对归属、修订和文件摘要。遇到未保存编辑或接管冲突时保留现场。`check` 冻结可发布文件，`test` 和安装复核同一候选，用户体验不计入测试。
- **运行隔离。** [单 APK 方案](../../tools/python-single-apk/README.md)在未导出的 Android 隔离进程加载 Python。主应用校验文件交换并代理经授权的受限公网请求。QuickJS 每例运行在隔离服务。页面使用专用进程和独立 WebView 数据目录，进程仍与宿主共享 UID，页面只接收受限桥接和临时数据。
- **正式交付。** 安装器结合文件操作日志、Room 事务提交标记和启动恢复，阻止正在使用的扩展被替换。UI 独立处理警告、授予权限、助手选用、数据变更与导出。安装回执与当前能否调用分开核对。

## 2. 使用与人工验收

1. 在专用 ARM64 测试机按[安装说明](../DEVELOPMENT.md)只安装匹配 ABI 的主应用。进入主助手的工具设置，在扩展分组开启“扩展开发”。默认关闭。Android 版本本身不能证明 WebView 能力，页面验收应选用满足受限消息桥及文档起始脚本要求的设备。
2. 在有授权的模型环境中打开普通对话。建议先用合成数据提出“创建一个带汇总工具的记账应用，录入餐饮 12.50 和交通 7.50，验证合计并让我体验”。核对真实测试结果，体验后反馈“加入分类筛选”。应重测合计 20.00、餐饮 12.50、清除筛选 20.00 及工具读数。若一轮耗尽，回到原会话继续。进程重启后重新校验和测试。
3. 先拒绝一次安装，确认草稿可继续编辑。再次申请并检查版本、权限、WARN 和助手选项。选用后从正式入口打开并调用。换到未选用的助手核实无权限。关闭开发开关后再对话，历史结果应保留，临时会话没有开发工具。
4. 单独新建温度换算工具，验证正常输入、错误输入与修复复测。草稿可访问受限公共 HTTPS。若要试用现有密钥或数据，需在宿主分别批准用途、目标与字段。只用专门的合成账户和记录验收，分别验证同意、拒绝及中途撤销。
5. 用可丢弃的样本升级业务结构。先缺少迁移脚本，确认不会默认清除。补齐 `migrations/1_to_2.js` 和新版的 [verifyMigrated 读回函数](protocol.md) 后预演并核对记录。另用独立副本尝试放弃数据，在第二次确认时取消，检查旧版仍可用。只有明确同意清除才执行卸载重装。
6. 在正式版本发起导出，先取消一次，再分别选择允许和禁止二次开发并通过系统文件选择器保存。用两个全新测试环境导入，检查源码、资源和相应编辑权限，并确认不存在原有记录、密钥、开发日志与授权。外部文件提供方的真实写入和重新读取仍需人工验收。

上述为复现步骤。实际执行范围见第 4 节。没有使用用户账号、已有凭证或业务数据，也没有代替用户批准对外发布。

## 3. 核心接口与存储变化

| 入口或数据 | 当前作用 |
|---|---|
| `DevAccessStore`、`DevAccessPolicy`、`ExtensionDevTools` | 本机开关、来源与代次检查。`DevOperationCatalog` 统一声明、帮助和参数校验。 |
| `open / status / list / read / search` | 创建、恢复、查看归属、文件和审阅进度。`status(draft)` 查草稿或安装回执，`status(app_id,version)` 查导出。 |
| `write / patch / copy / move / delete / asset` | 受修订约束的修改。文本片段最多 8192 字节，资产由用户选择后提供限时引用。每个草稿上限 2000 个文件、50 MiB。 |
| `WorkspaceDisk`、`WorkspaceSnapshot`、`CandidateIndex` | 维护草稿版本、基础包与文件摘要。操作意图、回执、归属和候选保存在本机私有目录。 |
| `check / test / report`、`TestCoverage` | 分开检查前端和每个工具。脚本至少一次正向执行，失败组合须复测。报告限当前候选和进程。 |
| `preview / request_install / request_export`、`WorkspaceReview`、`ReviewReceipt` | 返回待审阅状态，用户决定后读取回执。WARN 需要用户确认，FAIL 阻断，选择当前助手不自动选用其他助手。 |
| `ExtensionDataStateEntity`、`MIGRATION_50_51` | Room 50 → 51，新增 `extension_data_state`，记录业务结构版本、摘要、修订和提交标识，扩充安装操作日志并回填旧数据。业务结构变化另走脚本预演或两次确认后清除重装。 |
| `WorkspaceService.deliver`、`ExtensionUse`、`ExtensionPackageExport` | 管理安装交付、运行占用和导出。导出采用可发布文件清单、敏感内容检查及解包复验，二次开发标志和保存位置由用户选择。 |

[AGENTS.md 第 8 节](../../AGENTS.md#8-主助手扩展开发与安装恢复)补充了开发资格、工作区写入、候选核验、隔离运行、迁移、审阅与导出约束。[架构索引](../ARCHITECTURE.md)和开发说明同步更新。已移除原独立 Python 安装模块，主应用包名、版本和签名配置保持原样。

## 4. 实测结果

本次按用户确认只使用本地回放和 Android 模拟器。以下结果来自最终回归和分阶段故障测试。命令及运行条件见[复测入口](runtime-results.md#5-复测入口)。

| 验证项 | 结果和证据范围 |
|---|---|
| 构建 | 离线 Debug 构建通过。ARM64、armeabi-v7a、x86_64 及通用主 APK 均核验签名、ABI 索引和 DEX 类。没有重复定义、旧服务或探针。仅 ARM64 做运行测试。 |
| 升级与启动 | 两台模拟器从上一版主 APK 覆盖安装，沙箱合成文件在升级和回归后内容一致。卸载仪器测试包后只保留 Evolia 主 APK，两台均冷启动至前台。 |
| JVM | `:app` 936 项，`:ai` 87 项，合计 1023 项通过，无失败、错误或跳过。 |
| Android 16 / API 36 / ARM64 | 79 项通过。真实 Compose 审阅弹窗使用合成会话，点击预览、退出、确认安装，核对助手未选用、正式页标题和取消导出。 |
| Android 9 / API 28 / ARM64 | 78 项通过，1 项因测试要求 API ≥ 36 跳过。旧版 WebView 66 缺少所需消息桥，另一个测试验证返回 `WORKER_WEBVIEW_UNSUPPORTED`。测试通过表示正确阻断，不能在该环境完成页面自测。 |
| 四种 Provider | 在真实生成循环回放 Chat Completions、Responses、Claude 和 Google 固定响应。验证工具定义、嵌套参数、历史消息、撤销、重试、权限与草稿修复。未衡量模型自主选参。 |
| 页面与脚本 | WebView 133 执行记账输入、持久化到临时集合、筛选、恢复和混合工具读取。QuickJS 验证异常、超时、权限、错误公式与复测，20°C 得 68°F。正式工具在选用后读回 42，未选用助手没有入口。 |
| 隔离与授权 | 两台设备检验独立 Python UID、主应用私有标记不可读、文件交换、Pandas、Excel、绘图、Pillow、Word、PPT、PDF、超时、取消、并发变更和下一次运行。网络桥使用合成响应验证授权与撤销。以合成记录验证字段投影，凭证代用使用模拟响应。 |
| 恢复 | 两台设备各通过四个草稿中断点和设备重启。安装另测七处进程终止，各恢复两次。提交前五处恢复旧版及记录，提交后两处保留新版和已确认清除的结果。 |
| 导出 | 测试发布文件筛选、已知敏感标记拦截、解包比对、导入干净测试库及 UI 取消。未在系统文件提供方完成手动保存。 |

**修复和复测。** 较早的失败与修复记录见[基线](phase0-results.md)、[工作区](phase2a-results.md)和[运行记录](runtime-results.md)。安装故障注入发现日志写入前留下暂存目录，已在恢复时安全核对并清理。构建输出出现重复 DEX 文件，隔离生成物并重新生成后检查通过。最终回归中，活动测试曾误读上个执行态，增加对中间完成态和原开始时间的断言。API 28 测试关闭 SQLite 时曾有权限查询未退出，改为等待该测试的观察协程结束再关闭临时库。两项时序修复仅涉及测试。最终回归没有失败项。

**未执行的验证。** 没有人工操作真机、系统文件保存、真实模型、真实网络服务、真实凭证与真实数据试用、Release 或其他 ABI 的运行验证。未穷尽旧扩展、外部 MCP、WebDAV、低存储、设备突然断电、页面旋转切换和全部六种语言的人工视觉检查。自动化不会替代第 2 节的人工验收。

## 5. 成本、风险和后续建议

用 `tiktoken 0.14.0` 的 `o200k_base` 对出站请求中单独取出并紧凑序列化的 `ext_dev` 定义计数。两个系统版本中同一协议的字符串一致。保留示例、操作与批量帮助，压缩描述和分隔符。未获授权的请求新增定义为零。

| 协议 | 调整前 Token | 当前 Token | 当前 UTF-8 字节 |
|---|---:|---:|---:|
| Chat Completions | 158 | 150 | 589 |
| Responses | 155 | 147 | 576 |
| Claude | 152 | 144 | 560 |
| Google | 151 | 143 | 558 |

仅描述文本为 103 个样本 Token。未计其余工具、外层数组、消息、代码、帮助和报告，不能外推为服务商账单、完整任务成本或模型准确率。没有做 CLI 对照。日常对话关掉开关即可停止新增定义。开发时应先复用已有帮助，按片段查阅、改动和验证，避免重复返回整份源码。

- **环境与性能。** ARM64 Debug 单 APK 约 387.4 MiB。隔离服务失败不会回退到宿主。执行前后复制并核验当前助手沙箱，每轮最多 4096 项、128 MiB，保留助手 ID 前四位目录约定。大目录、前缀冲突及低内存设备仍需关注。具体样本见[单包运行记录](../../tools/python-single-apk/README.md#本轮记录)。
- **安全与兼容性。** 页面自动化限定固定 DOM 动作，离线体验不提供真实记录。草稿公共网络限 HTTPS 443 GET/HEAD，不跟随重定向。敏感试用限通过合成用例的隔离工具，指定字段复制最多 10 行，凭证仅可由宿主对用户所选匹配服务路径代发一次 GET。未提供页面密钥、任意私密数据外发、真实数据直接写回或通用凭证注入。旧版已安装工具仍使用原 QuickJS 执行器，超时后不能保证立即终止原生循环。
- **数据与回退。** 本阶段的 10,000 行、16 MiB 和 120 秒限制已在[阶段 18](backup-and-migration.md)替换为分批暂存和审阅有效期检查。自动核验不能保证业务语义。没有通过迁移或两次确认就保留原版。关闭开发入口不会降级 Room。部署前保留可恢复备份，数据库问题优先前向修复。导出不会自动带入数据目录和凭证，扫描无法可靠识别人为混淆在源码或媒体中的任意隐私信息，分发前应审阅文件。
- **后续。** 在正式开放前补齐物理设备和文件提供方的手工回归，验证其他 ABI、真机内存占用和 Release 打包。若未来单独授权真实端点，再以同组任务记录首次成功率、参数修复次数、总轮次及实际计费。

## 6. Git 状态和文件清单

工作分支 `codex/extension-phase0`，基线 `2742ee8927254c49902f570e62630571e4efbd26`。交付保留在本地工作区，没有暂存、创建新提交、推送或开 PR。下列清单包含前期阶段和本报告，不包括本机构建产物和忽略的验证包。

共 148 个路径，修改 55 个，新增 93 个。

<details>
<summary>修改文件（55）</summary>

```text
AGENTS.md
ai/src/test/java/me/rerere/ai/activity/ActivityTrackerTest.kt
app/build.gradle.kts
app/src/androidTest/java/me/rerere/rikkahub/ExampleInstrumentedTest.kt
app/src/androidTest/java/me/rerere/rikkahub/data/ai/tools/WebpImportInstrumentedTest.kt
app/src/main/AndroidManifest.xml
app/src/main/assets/evolia/evolia-sdk.js
app/src/main/java/me/rerere/rikkahub/EvoliaApp.kt
app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt
app/src/main/java/me/rerere/rikkahub/data/ai/ToolActivityInfo.kt
app/src/main/java/me/rerere/rikkahub/data/ai/tools/ExtensionAgentTools.kt
app/src/main/java/me/rerere/rikkahub/data/ai/tools/LocalTools.kt
app/src/main/java/me/rerere/rikkahub/data/ai/tools/PythonSandbox.kt
app/src/main/java/me/rerere/rikkahub/data/ai/tools/TemporarySessionToolRules.kt
app/src/main/java/me/rerere/rikkahub/data/datastore/PreferencesStore.kt
app/src/main/java/me/rerere/rikkahub/data/db/AppDatabase.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionCreator.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionDraftValidator.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionRegistry.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionRules.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionTemplates.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionToolRuntime.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/InMemoryMiniAppStorage.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/MiniAppBridge.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/MiniAppStorageService.kt
app/src/main/java/me/rerere/rikkahub/data/sync/DatabaseSanitizer.kt
app/src/main/java/me/rerere/rikkahub/di/DataSourceModule.kt
app/src/main/java/me/rerere/rikkahub/service/ChatService.kt
app/src/main/java/me/rerere/rikkahub/ui/components/chat/ToolActivityCopy.kt
app/src/main/java/me/rerere/rikkahub/ui/pages/assistant/detail/AssistantToolsSubPage.kt
app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatPage.kt
app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt
app/src/main/java/me/rerere/rikkahub/ui/pages/extension/ExtensionCreatorPage.kt
app/src/main/java/me/rerere/rikkahub/ui/pages/extension/ExtensionWorkshopPage.kt
app/src/main/java/me/rerere/rikkahub/ui/pages/miniapp/MiniAppPage.kt
app/src/main/java/me/rerere/rikkahub/ui/pages/miniapp/MiniAppPreviewPage.kt
app/src/main/python/executor.py
app/src/main/res/values-ja/strings.xml
app/src/main/res/values-ko-rKR/strings.xml
app/src/main/res/values-ru/strings.xml
app/src/main/res/values-zh-rTW/strings.xml
app/src/main/res/values-zh/strings.xml
app/src/main/res/values/strings.xml
app/src/test/java/me/rerere/rikkahub/data/ai/TemporarySessionToolRulesTest.kt
app/src/test/java/me/rerere/rikkahub/data/ai/tools/sandbox/SandboxPathSecurityTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/ExtensionRulesTest.kt
app/src/test/java/me/rerere/rikkahub/data/sandboxfile/SandboxFileRulesTest.kt
core-data/src/main/java/me/rerere/rikkahub/core/data/db/dao/ExtensionDAO.kt
core-data/src/main/java/me/rerere/rikkahub/core/data/db/dao/ExtensionToolConfigDAO.kt
core-data/src/main/java/me/rerere/rikkahub/core/data/db/dao/MiniAppDataDAO.kt
core-data/src/main/java/me/rerere/rikkahub/core/data/db/entity/ExtensionInstallOperationEntity.kt
core-data/src/main/java/me/rerere/rikkahub/core/data/repository/ExtensionRepository.kt
docs/ARCHITECTURE.md
docs/DEVELOPMENT.md
```

</details>

<details>
<summary>新增文件（93）</summary>

```text
app/schemas/me.rerere.rikkahub.data.db.AppDatabase/51.json
app/src/androidTest/java/me/rerere/rikkahub/data/ai/tools/python/PythonWorkerCompatibilityTest.kt
app/src/androidTest/java/me/rerere/rikkahub/data/extensions/DevelopmentReviewUiTest.kt
app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionDataMigrationTest.kt
app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionInstallRecoveryRegressionTest.kt
app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionInstallRestartTest.kt
app/src/androidTest/java/me/rerere/rikkahub/data/extensions/WorkspaceEditorTest.kt
app/src/androidTest/java/me/rerere/rikkahub/data/extensions/WorkspaceRestartTest.kt
app/src/androidTest/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevGenerationTest.kt
app/src/androidTest/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageEngineTest.kt
app/src/androidTest/java/me/rerere/rikkahub/data/extensions/runtime/IsolatedDraftEngineTest.kt
app/src/isolated/bootstrap.py
app/src/isolated/package_runtime.py
app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/IsolatedPythonService.kt
app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/PythonExecution.kt
app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/PythonNetwork.kt
app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/PythonWorkerClient.kt
app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/PythonWorktree.kt
app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/wire/PythonExchange.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/CandidateValidator.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionDataPlan.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionDataUpgrade.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionDelivery.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionPackageExport.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionUse.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceCandidates.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceDisk.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceFiles.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceReview.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceService.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevAccessPolicy.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevAccessStore.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevOperationCatalog.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevSdkHelp.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevTools.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/development/WorkspaceOperations.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/AndroidDraftPageEngine.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftCapabilities.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftNetwork.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageActivity.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageTests.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftScriptEngine.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftScriptService.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftTestAccess.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftToolTests.kt
app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/IsolatedDraftEngine.kt
app/src/main/java/me/rerere/rikkahub/ui/pages/extension/DevelopmentReviewDialog.kt
app/src/main/java/me/rerere/rikkahub/ui/pages/extension/DraftEditorState.kt
app/src/main/java/me/rerere/rikkahub/ui/pages/extension/ExtensionDataUpgradeDialog.kt
app/src/main/java/me/rerere/rikkahub/ui/pages/extension/ExtensionExportDialog.kt
app/src/main/python/isolated_files.py
app/src/main/python/isolated_http.py
app/src/main/python/isolated_runtime.py
app/src/test/java/me/rerere/rikkahub/data/ai/tools/python/PythonExchangeTest.kt
app/src/test/java/me/rerere/rikkahub/data/ai/tools/python/PythonNetworkTest.kt
app/src/test/java/me/rerere/rikkahub/data/ai/tools/python/PythonWorktreeTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/ExtensionPackageExportTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/WorkspaceCandidateTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/WorkspaceFilesTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/WorkspaceReviewTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/WorkspaceServiceTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevAccessTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevToolsTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevWorkspaceTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageTestsTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/runtime/DraftTestAccessTest.kt
app/src/test/java/me/rerere/rikkahub/data/extensions/runtime/DraftToolTestsTest.kt
core-data/src/main/java/me/rerere/rikkahub/core/data/db/entity/ExtensionDataStateEntity.kt
docs/extension-development/README.md
docs/extension-development/architecture-review.md
docs/extension-development/delivery.md
docs/extension-development/implementation-plan.md
docs/extension-development/phase0-results.md
docs/extension-development/phase0-samples.json
docs/extension-development/phase1-results.md
docs/extension-development/phase2a-results.md
docs/extension-development/phase2b-results.md
docs/extension-development/protocol.md
docs/extension-development/runtime-release.md
docs/extension-development/runtime-results.md
tools/extension-phase0/AndroidManifest.xml
tools/extension-phase0/androidTest/Evidence.kt
tools/extension-phase0/androidTest/InstallRecoveryTest.kt
tools/extension-phase0/androidTest/ProtocolReplayTest.kt
tools/extension-phase0/debug/IsolatedProbeService.kt
tools/extension-phase0/probe.init.gradle
tools/extension-phase0/run-device.sh
tools/extension-phase0/runtimeTest/RuntimeTest.kt
tools/extension-phase0/runtimeTest/WebRuntimeTest.kt
tools/extension-runtime/install-restart-test.sh
tools/extension-runtime/restart-test.sh
tools/python-single-apk/README.md
tools/python-single-apk/verify.py
```

</details>
