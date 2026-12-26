# 工具调用升级　阶段 12–15 修复与验收

[开发协议](protocol.md) · [运行与发布](runtime-release.md) · [实施计划](implementation-plan.md) · [阶段 8–11 历史记录](optimization-results.md)

**结论**　复审的六组重点问题和六组其他缺陷已有修复及正式回归用例。通过范围为 Debug、合成数据、本地固定响应及 ARM64 模拟器。建议维持 Debug 手动开启，普通 Release 暂缓开放。仓库级附加构建仍有独立模块的旧测试配置失败，见第 4 节。

基线为 `2742ee8927254c49902f570e62630571e4efbd26` 加本地阶段 0–11 的工作区。以下 R01–R15 对应复审时的 JVM 特征用例。新测试断言修复后的预期行为。页面别名复现来自设备用例，单独列出。

## 1　阶段 12　权限、数据和交付

| 复审项 | 当前规则和验证 |
|---|---|
| P1-1，R06 | `ExtensionRules.uses` 按使用方计算权限。页面只用顶层声明，各工具可以申请顶层和自身声明的能力。工具显式要求的权限缺失会阻断调用，未获准的可选能力不会交给 SDK。新增使用方需重新授权。Agent、编辑器和 ZIP 均展示使用方。验证只给原工具授权，再扩到页面和另一工具，分别拒绝、同意和撤销。 |
| P1-4，R10 | 对已有安装、可信恢复备份、核验一致的保留原件，仅在 Schema 位置去除重复 `required` 和 `enum`。新装、修改后安装仍执行严格规则。已测外部 Schema 的工具调用、切换中断与重复恢复、提交后清理、原件恢复。错误字段类型或不可信备份仍保留待处理状态，管理页提供重试及处置提示。 |
| P1-5，R02 | 按 UTF-8 序列化后的整条记录分批。超过普通消息长度时，宿主迁移和新版读回通过 `MigrationPayload` 使用只读共享内存。单条业务数据上限 256 KiB，传输含外层字段最多 288 KiB。大批次可再拆分，不截断单条内容。两台设备均走过 40,000 个 ASCII 字符、包含中文和转义的 108,000 字符、精确 256 KiB 的单条记录。逐条核对原 ID、内容及新旧集合。 |
| P1-6，R01 | 导出清单预检、实际写包和解包后均基于隐私过滤后的文件集复验页面依赖。引用 `web/data/chart.js` 时拒绝保存，移动到 `web/assets/chart.js` 并更新引用后可在另一临时库重新导入。未放宽数据、日志、凭证和工作区排除策略。 |

[权限规则测试](../../app/src/test/java/me/rerere/rikkahub/data/extensions/ScopedPermissionTest.kt) · [工具与页面授权](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionPermissionScopeTest.kt) · [旧包与迁移恢复](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionInstallRecoveryRegressionTest.kt) · [导出与重装](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionAssetExportTest.kt) · [隐私过滤](../../app/src/test/java/me/rerere/rikkahub/data/extensions/ExtensionPackageExportTest.kt)

**兼容和回退**　沿用现有权限表。页面键为能力名，工具键为能力名加 `@` 和工具 ID。旧行按原来清单的使用者展开，新增行使用独立主键。权限重建与安装在同一事务。手工首次分域编辑一次写入全部对应记录。未增加 Room 版本。新旧程序对分域键的解释不同，不承诺直接降级后仍能保持所有授权。需要回退时先关闭开发入口，保留数据和安装日志，使用理解分域键的修复版本。

**用户决定**　手工编辑器即使没有新增权限也进入审阅。数据结构变化时仍须迁移并通过读回，或由用户另行选择放弃数据并确认清除。清空重装不沿用本次勾选或旧授权，弹窗会明确提示重新授权与启用。旧格式原件的兼容恢复不能转为清空安装。

## 2　阶段 13　测试结论与覆盖

| 复审项 | 当前规则和验证 |
|---|---|
| P1-2，页面别名 | 用实际 DOM 节点排除同一输入或选择控件的回显。仅将 `#title` 换成 `input` 不能满足核心交互。支持显式 `reload` 后断言。API 36 用例先证明无保存逻辑的页面被拦，再证明真正保存并重载可读回。 |
| P1-3，R05 | 授权数据验证只认本次投影的实际对象和返回字段。读取临时自写行，即使内容与授权行相同，也不能证明覆盖真实投影。 |
| P1-3，R03、R04、R11 | 失败绑定安装文件摘要和脱敏范围，改测试说明、变修订、重启、重新拒绝授权均不能冲掉。切换其他版本后再还原同样受限。改期望值或断言路径后即使通过，审阅还须接受变化。不同范围的批准、状态和审阅共用可区分的编号。切换任务不继承通过状态。 |
| 第 7 项，R09 | `canRejectToolInput` 判断对象入参能否被当前约束拒绝。开放的可选 metadata 可申请「错误入参不适用」，仍需用户确认。有实际拒绝约束时继续要求测试。 |

[页面运行验证](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageEngineTest.kt) · [授权投影](../../app/src/test/java/me/rerere/rikkahub/data/extensions/runtime/DraftTestAccessTest.kt) · [场景、上次失败和安装审阅](../../app/src/test/java/me/rerere/rikkahub/data/extensions/WorkspacePublicationTest.kt)

试跑使用单次授权。通过仅说明该次访问和断言成功，安装版不继承试跑凭证。宿主保留范围标识和脱敏断言信息，不将响应正文、用户行或凭证写入历史。验证业务含义仍需有针对性的断言。

## 3　阶段 14　工作区和协议

| 复审项 | 当前规则和验证 |
|---|---|
| 第 8 项，R08 | 解析 HTML 元素，忽略注释及脚本中的标签文本，检查内联样式、样式块、相对样式表和引用的本地页面。动态代码生成的路径仍需运行验证。 |
| 第 9 项，R07、R15 | 同名安装版与草稿分列。旧副本失效时可指定当前安装版本重开，旧稿仍保留。禁止修改的安装版只可在导出查询中返回必要身份。导出和接管共用最近 128 条本地结果。中断后未知结果不自动重放。 |
| 第 10 项，R12 | 同草稿不同文件的确认不能互相覆盖，后到的冲突操作得到 `CONFIRMATION_BUSY`。批准、拒绝及修订变化均有测试。资源别名由用户标签和临时编号组成，不能替代来源引用或引入文件路径。 |
| 第 11 项，R13 | 自定义工具数组仍决定其他工具的替换行为。文本请求只保留本轮获准的宿主开发声明。Chat、Responses、Claude、Google 逐一验证正常覆盖、冒名声明和授权检查。历史消息不重写。 |
| 第 12 项，R14 | `help(test)` 的错误码从执行器同一集合生成，验证六个合法值及非法的 `INVALID_INPUT`。未扩大日常声明为完整 Schema。 |

[静态资源](../../app/src/test/java/me/rerere/rikkahub/data/extensions/WorkspaceCandidateTest.kt) · [草稿与回执](../../app/src/test/java/me/rerere/rikkahub/data/extensions/WorkspaceServiceTest.kt) · [文件与别名](../../app/src/test/java/me/rerere/rikkahub/data/extensions/WorkspaceFilesTest.kt) · [查询协议](../../app/src/test/java/me/rerere/rikkahub/data/extensions/development/WorkspaceDiscoveryProtocolTest.kt) · [错误码](../../app/src/test/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevWorkspaceTest.kt) · [四种协议](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevGenerationTest.kt)

## 4　阶段 15　验证结果

本轮复用本机离线 Debug Python 依赖缓存，Gradle 产物和项目缓存写入单独临时目录。未更改项目依赖、构建配置、包名、版本号、签名或数据库结构。Android 使用独立空白模拟器，样本只含合成数据，不调用真实服务或用户账户。

| 范围 | 实际结果 |
|---|---|
| 应用构建与 JVM | `:app:testDebugUnitTest` 993 项，`:ai:testDebugUnitTest` 87 项，共 1,080 项，无失败或跳过。Debug 主包和 Android 测试包构建完成。 |
| Android 16 ARM64，API 36，WebView 133.0.6943.137 | 主应用 103 项通过，无跳过。包含 WebView 页面反例和正例、安装、实际打开、导出取消及受控回放。 |
| Android 9 ARM64，API 28，WebView 66.0.3359.158 | 主应用 102 项通过，1 项要求 API 36 的界面测试跳过。旧版 WebView 缺少受限桥的场景验收的是拒绝执行，未证明老内核能进行完整页面开发。 |
| 中断恢复 | 每台 7 个安装中断点分别恢复，另有 4 个连续草稿中断点，重启模拟器后统一核对。仅用于测试进程的故障注入，不对用户设备操作。 |
| 包与文案 | ARM64、ARMv7、x86_64 和通用 Debug 产物通过单 APK 资产与类检查，每 ABI 147 个索引项。ARM64 与通用 APK 通过签名检查，仅 ARM64 上机。六个语言目录相对于 HEAD 新增 163 个键，名称唯一、占位符相符。未做逐屏排版验收。 |
| 其他模块 | `:tts` 和 `:document` 各 1 个示例单测通过。两台模拟器另各运行 `:ai`、`:document`、`:tts` 的 3 个独立示例，各通过。上述示例未混入主应用计数。 |

**仓库级附加检查未全绿。** 执行 `testDebugUnitTest` 和独立库测试包组装时，`:highlight`、`:search` 的示例单测缺少 JUnit，`:common`、`:highlight` 的示例设备测试缺少 AndroidX Test 和 JUnit，`:search` 的测试包要求 minSdk 23，与所依赖的 `:ai` 的 26 冲突。五个任务在编译或合并清单时失败，未把未执行用例计为通过。这些模块的相关测试和构建配置相对 HEAD 均未改动。本轮没有更改依赖或最低系统版本。

**工具开销**　同一套合成回放、`tiktoken 0.14.0` 和 `o200k_base`。Chat、Responses、Claude、Google 四种文本协议的单次开发声明分别为 152、149、146、145 Token，各比阶段 11 多 2。可按安装版本重新打开副本，常驻描述包含 `open(app_id,version?)`。每台固定脚本共 19 个 Chat 请求、15 次工具调用，累计开发声明 2,888 Token。API 36 和 28 随请求重复携带的工具历史分别为 24,452 和 24,358 Token。脚本预设无需调用帮助，不代表真实模型不会重复查用法。计数项存在重叠，不能推导实际费用或调用准确率。

### 复跑入口

1. 使用已准备的 Android 和 Python 环境运行 `./gradlew :app:testDebugUnitTest :ai:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest`。本轮离线环境复用既有 Python 目录，未实测空缓存联网构建。
2. 只在空白专用模拟器上安装 ARM64 主包和测试包。按[回放入口](optimization-results.md#复测入口)带齐 `phase1Fixture`、`reviewUi`、`deliveryFixture`、`measureDeclaration`。统计每个用例的终态，`-4` 为条件跳过。不能仅以运行器的 OK 总数判断。
3. 分别按[安装恢复](../../tools/extension-runtime/install-restart-test.sh)和[工作区恢复](../../tools/extension-runtime/restart-test.sh)运行。脚本只接受指定名称的专用设备，本轮在临时副本中将名称匹配到本轮空白 AVD，保留序列号、API、检查点和重启核对。服务被故意中断后须检查实际写入的检查点和下一次启动结果。
4. 用[单包检查器](../../tools/python-single-apk/verify.py)核对包内容，`apksigner verify --verbose` 核对签名。回放计数使用[测量脚本](../../tools/extension-runtime/measure-replay.py)。

## 5　正式版开放评估

**建议继续保留 Debug 限制。** [DevAccessStore](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevAccessStore.kt) 同时要求 Debug 和可用的单 APK 隔离执行服务。用户授权默认关闭，临时会话和非主助手仍不能开启。关闭后保留历史结果。阶段 15 只评估发布条件，未改正式版开关，也未生成或发布签名 Release。

后续评估正式开放前建议补齐以下证据。

- 在拟发布构建和不同厂商真机上核实隔离 UID、进程回收、WebView 能力、低存储与升级中断。用旧包、保留数据和跨版本授权样本确认向前升级及回退处置。
- 只有用户另行批准服务、输入和预算后再做真实模型任务。分开测自主规划、重复帮助率、业务完成率、总费用与受限联调。真实业务数据和密钥仍各自授权。
- 导出保留人工审阅。静态分析无法证明任意动态引用都能运行，也不能保证识别藏在任意手写代码或媒体内的私人内容。敏感内容应放在宿主存储，禁止硬编码进发布文件。
- 若把全仓库示例测试作为发布检查条件，需另行处理前述三个模块的测试依赖和最低系统版本兼容问题。
