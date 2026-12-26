# 阶段 30　外部反馈核验与优先级

2026-12-21 · Evolia 当前工作区 · [两轮 DeepSeek Flash 复测](phase30.md)

> 本文保留阶段 30 当时的核验结果。缺包卸载、测试说明与试用反馈、失败诊断及快捷栏的后续实现和实测见[阶段 31 至 35](phase35.md)。

**应优先处理缺包卸载和失败用例的纠错。** 预览遮挡已复现并修复。正式页面已有宿主留白。建议增加明确的自动测试提示和独立试用反馈入口，暂缓在运行中接管同一测试。聊天快捷栏适合做成可选的小范围改动。

本次核对以实际代码和合成测试为准。没有 MiniMax 当时的调用原文、安装版本或运行日志，也未调用 MiniMax。以下对该模型建议的判断限于当前版本。

## 一、四项产品反馈

### 1　系统栏与离线预览

**正式小应用已有留白，离线预览存在已修复的遮挡。**

- [正式运行页](../../app/src/main/java/me/rerere/rikkahub/ui/pages/miniapp/MiniAppPage.kt#L142)和[预览页](../../app/src/main/java/me/rerere/rikkahub/ui/pages/miniapp/MiniAppPreviewPage.kt#L140)通过 `Scaffold` 预留顶部和内容区域。[顶部栏](../../common/src/main/java/me/rerere/rikkahub/ui/components/nav/OneUITopAppBar.kt#L70)计算实际状态栏高度，并在导航行之前放置同高占位。正式记账页浅色截图中标题和内容均在状态栏下。生成页面不应再次估算手机通知栏高度。
- Agent 的离线预览与自动测试另走 [DraftPageActivity](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageActivity.kt#L165)。原按钮 y=0–125，状态栏 y=0–127，模拟点击超时。现在由根布局统一应用系统栏、挖孔与输入法的实际边距，按钮在 WebView 前。修复后同一台模拟器上按钮 y=128–253，WebView 从 y=254 开始，点击中心成功结束预览。[触摸测试](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/DevelopmentReviewUiTest.kt)使用实际输入事件。
- 仍需真机覆盖横屏侧挖孔、分屏、手势导航与三键导航、输入法、字体放大。现有证据不足以断言所有厂商机型都正常。

### 2　我的扩展中无法卸载缺包项

**确认缺陷，建议列为下一个高优先级修复。** [缺包列表](../../app/src/main/java/me/rerere/rikkahub/ui/pages/extension/ExtensionWorkshopPage.kt#L767)单独渲染 `ExtensionEntity`，只有备份恢复和重新导入入口。普通卸载回调收的是有完整安装信息的 `InstalledExtension`。缺失安装目录的条目已从普通列表中过滤。

在测试专属 Room 库和目录中，使用带工具的合成小应用安装后移走代码目录，分别执行三次独立验证。

| 条件 | 实际结果 |
|---|---|
| 无业务行，调用底层卸载 | 安装行、权限、工具配置均移除 |
| 有记录，调用默认保留数据卸载 | `NOT_FOUND`，记录和安装行原样保留 |
| 有记录，取得删除审阅后再确认 | 合成记录及安装行移除 |

[卸载实现](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt#L686)在有数据和状态时会调用 `packageTree` 读取原目录，再生成[保留数据的身份标记](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionDataPlan.kt#L37)。缺少目录时此步骤无法成功。普通无数据工具只缺入口，有数据的工具还涉及未来谁能读取旧数据。上述底层验证没有操作用户备份或真实扩展。

建议按以下顺序实现。

1. 给缺包卡片同时提供「卸载」和原有恢复入口。提交时在安装锁及使用锁内重新验证原安装行、安装时间、版本、包摘要、路径和目录仍缺失。期间若已恢复或变更，要求刷新。损坏目录、符号链接或不可读路径不能按缺包处理。
2. 无数据时清理登记、配置、权限和助手选择。有数据默认保留并撤销运行资格。若原件身份无法验证，保留为不可被新安装直接读取的待恢复数据。不可只凭相同 app_id、版本或 Schema 给新包授权。先明确待恢复记录的展示、恢复及彻底清理流程。
3. 选择删除数据时展示名称、记录数量和不可撤销影响，沿用两次确认。提交前核对数据修订和授权有效期。分别验证中途取消、记录并发变化、旧确认重放、备份恢复竞争及同名新包。不能用清空数据解决默认卸载失败。

### 3　自动测试状态、退出与人工接管

**建议加提示，支持单独的人工试用反馈，暂缓直接接管。** [自动测试页](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageActivity.kt#L144)阻止触摸进入脚本页面，并保留停止按钮。目前中文按钮为「停止小应用测试」，手动模式为「结束离线预览」。没有独立的 Agent 测试说明，用户退出会影响运行。当前已能请求离线试用，用户可在原会话发送体验反馈。

| 方式 | 能验证什么 | 代价与风险 |
|---|---|---|
| 自动脚本独立执行 | 固定输入、DOM 变化、存储写入、工具读回，可复跑 | 无法充分判断美观、手势顺手程度和业务意图 |
| 用户在独立预览中试用 | 布局、可读性、真实操作习惯和业务偏差 | 需要一次明确交接和反馈，反馈主观，需由 Agent 转成可重复断言 |
| 直接接管运行中的自动测试 | 可以立即探索故障现场 | 手动写入与脚本竞争，超时和断言归属不明。联网测试还可能触发额外副作用，人工结果不能证明原用例已通过 |

建议自动测试顶部常驻「Agent 正在测试，退出会中断本次测试」，保留明显的停止操作。返回键可确认中断，不能阻止紧急停止。需要协助时，先结束本次运行并如实标记，再允许用户选择「单独试用并反馈」。新预览用相同候选、全新离线临时数据，绑定草稿、修订、候选和原会话，用户主动提交文字。草稿改变后标明反馈对应旧版本，禁止自动附加截图、密钥、聊天历史或真实记录。人工反馈不抵扣任何自动化失败，复测和安装仍走原审阅。

### 4　聊天页顶部的小应用快捷栏

**当前普通聊天页没有该栏。建议实现为默认折叠的快捷入口。** [ChatPage](../../app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatPage.kt)负责会话与浏览状态，[ExtensionRegistry](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionRegistry.kt#L78)已有已安装扩展流，可复用正式运行路由。

- 展示已完成安装、可运行、具备页面的应用。带工具的小应用可进入，纯工具、缺包、未审核草稿和待恢复版本不应混入。用户手动打开与授权助手调用是两个决定，沿用现有正式入口的权限校验。
- 顶部标题旁用小应用按钮展开一排横向图标，空列表不占空间。先显示最近使用，再提供「全部」。不建议首版引入下拉手势，避免与历史翻页及返回手势争用。
- 展开与返回不新建会话，不重绑 ChatVM，不中断生成，不改变输入草稿或历史定位。覆盖前后台切换、生成中、历史搜索、键盘、语音、卸载后即时消失和无障碍焦点。临时会话不开放扩展开发。快捷栏、接管和缺包卸载在本轮只完成核验与设计。

## 二、MiniMax 提出的 13 条建议

优先级按实际影响重新判断。反馈编号沿用原顺序。

| 编号 | 核验结论 | 处理建议 |
|---|---|---|
| 1　列表带 ID | **已有等价能力**。`list` 只返回业务数据。`listEntries` 返回 `items:[{id,data}]`，页面与工具均可用。本次升级模型也自行改用了该入口。 | 用 `entry.id` 更新或删除。不要在业务对象注入 `_id` 或二次回填 sid，避免和用户字段冲突。 |
| 2　统一同步异步 | **调用方式确实不同，已有说明**。页面是 `await window.Evolia.storage…`，QuickJS 工具是同步 `evolia.storage…`，最后一个表达式产生结果。 | 保留现有运行语义，补两份独立类型声明和成对示例。工具端改 Promise 会影响现有脚本返回、超时、取消与隔离进程生命周期。 |
| 3　错误定位 | **部分实现**。检查结果有 `code/path/detail`，部分 Schema 错误有字段路径。`description` 是允许的注解，反馈示例不能当作已复现错误。超长内容有字段与 8,192 字节上限。补丁零匹配或多匹配均返回 `NO_UNIQUE_MATCH`。 | 优先区分零次与多次匹配。补 UTF-8 实际字节、总量上限、有限的文件统计与安全 JSON 路径。避免回显原正文、未授权路径或密钥。 |
| 4　合法测试组合 | **实测会卡住，已补诊断**。页面必须含 DOM `assert`。混合用例必须有步骤、一个工具和恰好一条用例。单纯 `count` 不够。 | 本轮在参数校验失败时增加 `test_forms`，混合条数错误附同类有效示例。可定位时给组号、步号或例号。通过本地校验，真实模型纠错效果待复测。 |
| 5　多个用例共享存储 | **未提供跨用例共享**。普通用例各自为空。一个联合组中页面先写、随后一个工具读取，已经能证明共享。 | 保持用例隔离。多步业务需要时另设计有顺序和重置边界的场景测试。允许任意前序用例写入会把工具之间的共享误计为页面与工具共享。 |
| 6　统一场景名 | **报告字段和缺口名称有层级差异**。用例 `scenario=normal` 并且 `shared_read=true` 才可能满足 `tool:<id>:shared`，还要整组有效。 | 本轮补充说明，并把原始失败用例的标识放进当前进度。仍建议提供显式对应关系及未满足原因。不可把业务返回错误、Schema 拒绝和脚本异常合并。 |
| 7　增量测试 | **已有复用计划，没有跨候选继承通过记录**。可用 `rerun_id` 重跑原计划。 | 优先缩短复跑与定位耗时。页面、工具、共享存储、权限和 SDK 都可能互相影响。未证明依赖闭包前，仅按文件未变化跳过测试容易错放。 |
| 8　未引用文件及强制删除 | **无通用未引用告警，无免审强删**。日期题两轮均申请删除模板文件。 | 建议对确定未引用的模板给低优先级提示，允许保留。动态引用可能导致误判。拒绝新增模型可调用的免审强删选项。 |
| 9　审批完成通知 | **已有应用内审阅和状态回执**，待决时结束本轮，下轮读取结果。未发现自动恢复模型执行的通用回调。 | 优先做本地结果卡与用户主动「继续」。自动发起模型请求会产生费用，还需解决重启重放、会话切换、授权撤销和重复提交。 |
| 10　能力探测 | **有按需帮助，没有统一 doctor 操作**。`help` 可一次取最多 8 个主题。 | 先基于同一份 SDK 定义生成简明能力表。只对实际存在环境差异的能力做本地探针，避免每次开发前执行一轮脚本。 |
| 11　模板注释 | **部分已有**。工具模板已说明同步调用。默认页面和混合模板缺少完整的 ID 获取与分页范例。 | 在示例和帮助中强调 `listEntries`、分页、整行替换以及不回填 ID。本轮补充分页提示和可运行联合示例。 |
| 12　空数组和对象 | **当前版本未复现**。隔离 QuickJS 返回顶层 `[]`、`{}`、嵌套数组及对象、对象字段换序，五条预期全部匹配。把 `[]` 与 `{}` 比较时正确失败。 | 保持结构比较。仍要区分字符串 `"[]"`、路径缺失、空值和真实空数组。若再现，记录脱敏后的实际返回类型、投影路径和用例。 |
| 13　共享读取示例 | **已有简例，本轮补齐可运行版本**。 | 见[联合自测最小示例](protocol.md#联合自测最小示例)。从文档提取 HTML、脚本和 JSON，在模拟器上创建混合模板、更新集合、检查、运行，断言通过且共享缺口消失。 |

## 三、关键源码与后续顺序

- 存储形状见[统一存储调用](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionStorageCall.kt#L28)、[页面 SDK](../../app/src/main/assets/evolia/evolia-sdk.js#L86)和[工具 SDK](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionSdkPrelude.kt)。[模板](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionTemplates.kt#L106)与[模型帮助](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevSdkHelp.kt)决定模型最先看到什么。
- 错误与证据见[参数校验](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevOperationCatalog.kt#L109)、[工具用例](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftToolTests.kt#L120)、[场景判定](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceCandidates.kt#L112)、[进度回执](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/WorkspaceOperations.kt#L75)、[Schema 校验](../../app/src/main/java/me/rerere/rikkahub/data/extensions/JsonSchemaValidator.kt#L31)和[补丁匹配](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceService.kt#L1184)。
- 安装、预览与反馈见[审阅入口](../../app/src/main/java/me/rerere/rikkahub/ui/pages/extension/DevelopmentReviewDialog.kt#L54)和[工具协议](protocol.md)。空结构回归见[隔离引擎测试](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/runtime/IsolatedDraftEngineTest.kt#L125)。

建议先处理缺包卸载的数据保留策略及自动测试提示，同时用升级题验证真实模型能否按原用例纠错。第二批再做聊天快捷栏与独立预览反馈。调整 SDK 执行方式、跨用例共享、免审删除和跨候选复用通过记录，均没有足够收益证据支持本轮实施。
