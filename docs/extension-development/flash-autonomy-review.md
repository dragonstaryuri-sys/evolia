# Evolia 主 Agent 自主开发失败分析与分阶段改进方案

**审查基线**　2026-12-20 的 DeepSeek Flash 三案例实测，源码 `88ed825f`。本文记录改造前的分析和建议。后续实现与验证见[阶段 20–26 复测](autonomy-results.md)。请求号沿用测试报告的全局 HTTP 序号。

**优先改进的是 Agent 第一次出错后能否自行纠正。** 三题首轮共提出 35 个调用，24 个返回顶层错误，均未成功写入业务文件。C1 卡在帮助，C2 选错模板类型，C3 已找到正确应用却反复走错状态查询入口。补齐协议知识后，模型能编写脚本、拆文件、处理修订冲突，三个案例最终都安装并通过指定业务验证。更深一层的问题在于，用户接着还得解释记录 ID、脚本入参、测试隔离、失败套件和断言字段。只修入口，下一次卡点会移到这些步骤。

**建议保留 `ext_dev(op,args)`、按需帮助和现有用户授权。** 先补可发现的入口、按失败字段给出的纠错示例、可恢复的工作区状态，紧接着统一 SDK 契约与测试证据。不要先给 Agent 自行开启开发、跳过审批或无限续跑的能力。另有一个独立的数据覆盖风险，应并行修复，不能等真实模型成功率调优结束。

## 1. 成功标准与证据边界

| 判定项 | 本次观察 | 后续如何判 |
|---|---|---|
| 原始需求首轮 | 0/3 到达目标业务产物的预览或安装申请 | C1 要求预览，C2 要求独立工具，C3 要求原地更新。误建草稿、静态通过、无关文件删除确认均不算达标 |
| 无技术提示交付 | 0/3。三题在交付前都接受过技术指导 | 仅允许业务澄清、预览反馈、授予或拒绝权限、审阅决定。需要人提供 op、主题、草稿或套件 ID、代码诊断、预期字段即记为技术介入 |
| 辅助交付 | 3/3 达到 READY 并完成选定业务抽查 | 宿主确认已安装且可用，再由独立验收核对用户要求。仅有模型的完成声明不算通过。普通“继续”单独计数，不能掩盖强制中断 |
| 交付后业务 | 日期 4 次含预期非法日期，记账 3 次。记账新会话每题各一次查 schema、一次正式调用、一次答复 | 同时验证结果和副作用。业务调用成功不代表开发能自主完成 |

**试验范围。** Android 16 API 36、arm64、Evolia 4.9.0.2 Debug，真实 `deepseek-flash`，非流式，关闭思考与记忆，限制无关工具。出站声明仍有后台任务入口，#178 还查过一次后台任务。测试驱动从 ChatService 进入真实生成链，通过宿主预览、安装服务及正式页面验证。未覆盖完整手动聊天和审批 UI、真机、流式或其他模型。三题首轮各为新会话，C3 提到“刚才开发”却没有 C1 的聊天上下文，另有两次跨会话接管。这会放大目标识别和恢复难度，但 #115 已发现目标，后续误查不能全归因于缺少上文。

**样本局限。** 每题仅一次初始尝试，后续是带指导的连续修复，不能估计一般成功率或证明某项改动的收益。证据来自同批 `report.md`、`turns.csv`、`requests.csv`、`tools.csv`、`execution.csv`、`evidence.json` 与 `model-source/`。早期缺单数 topic、部分入参和中间脚本，回执摘录上限为 1,050 字符。空白不表示没有传参，采集截断不证明模型收到的内容被截断。原始记录保留在本地测试包，本文仅引用可复核的请求号和汇总。

## 2. 把失败定位到开发步骤

| 案例 | 首轮请求 | 首轮调用 / 顶层错误 | 首轮 Token | 人工补充的关键事实 | 最终核验 |
|---|---|---:|---:|---|---|
| C1 记账页面 | #1–4 | 4 / 4 | 3,952 | 建草稿、合法帮助主题、toast 权限、记录 ID、原草稿定位 | 新增、删除、重开、持久化。3 笔结余 4,950 元 |
| C2 日期工具 | #79–88 | 12 / 8 | 20,482 | 独立扩展类型为 `tool`、SDK 主题和用例要求 | 闰年跨日 2 天、整年 365/366 天、拒绝非法日期 |
| C3 给原应用加 3 个工具 | #112–129 | 19 / 12 | 49,799 | 入口脚本作用域、接管与修订、空库语义、原套件、金额字段 | 1.0.0 → 1.0.1，原 3 笔不变，聊天新增 18 元、页面新增 20 元后 5 笔结余 4,912 元。未变更存储结构 |

### 2.1 哪些错误最多，哪些成本最高

217 次 HTTP 均为 200，共 219 个结构化提议，218 份可见回执。69 个顶层 `error` 包含一次正式工具按预期拒绝非法日期，另有 2 个 `conflict` 和 8 个 `pending`。宿主记录了 153 个执行事件，参数校验和循环拦截在执行事件之前，且 C3 中断轮缺明细。不能把两者的差额当成丢调用。

按请求号联结 `tools.csv` 与 `requests.csv`，下面只统计**有提议且该请求全部提议均返回顶层 INVALID_ARGUMENTS** 的请求用量。混有成功调用的请求不分摊，单个请求内多次失败只计一次 Token。

| 操作与错误字段 | 全部此类提议 | 仅此类失败的请求 | 这些请求的总 Token |
|---|---:|---:|---:|
| `help.topic / topics` | 19 + 5 | 18 | 51,560 |
| `read.range` | 14 | 14 | 372,803 |
| `status.args` | 6 | 6 | 12,130 |
| `list.args` | 3 | 3 | 45,694 |
| `test.steps` | 2 | 2 | 40,814 |
| `patch.args` | 1 | 1 | 26,071 |
| **合计** | **50** | **44** | **549,072** |

- 前四项合计 47/50。帮助共提议 42 次，28 次错误中有 24 次参数错误、4 次循环拦截。先改帮助能改善进入工作区的机会，但按 Token 衡量，`read.range` 同样必须首批修复。仅 #154–162 连续九次范围错误就累计 240,342 Token。
- 44 个请求合计 544,104 输入、4,968 输出、HTTP 46.309 秒，占全程 Token 约 16.5%。这些是失败请求当次携带的全部上下文，并非可以直接节省的额度。正确调用本身也需要请求并产生回执，后继历史还会变化。
- 全程 3,330,366 Token，输入 3,255,561，其中缓存命中 3,055,360，输出 74,805。分开看，开发至申请所在回合 202 次请求、3,214,711 Token，安装后验证 15 次、115,655 Token。对话累计 446.384 秒，含 HTTP 351.694 秒，首尾跨度 28 分 39 秒。没有账单数据。
- 37 次 `test` 提议返回 17 个 PASS、14 个 FAIL、2 个 NOT_RUN、4 个顶层错误。`status=ok` 只表示宿主完成这次测试调用。相同用例有多次修复重跑，不能将 17/37 当做产品通过率。

### 2.2 三条失败链

**C1　原型能渲染，写入与删除仍可能失败。** #5 在人工提示后建草稿，#23 获得 SDK 等主题，#24 写入清单。#25 单页写入超限，#26 对仍在工作区里的旧内容做静态检查也能 PASS。模型随后拆成 HTML 和 JS。#30、31、36 新增后报 PAGE_SCRIPT_ERROR，而 #37 基础渲染通过。按人工提示移除未声明权限的 toast 后 #44 新增通过，符合权限错误假设，但没有完整旧脚本和桥接异常链，不能锁定唯一原因。#45–56 删除仍失败，库中还有 1 条。说明宿主 ID 后 #63–64 通过。#65 预览完成，用户同意申请。#67 却尝试重建同名应用，#72–74 两次查不到状态后被拦截。重新给出草稿和查询方式，#76–77 才申请安装。**至少有三个独立障碍，分别是入口发现、CRUD 返回契约和审批后的目标恢复。**

**C2　错误目标也能得到成功回执。** #79 同一响应查询不存在的 `topics` 主题并创建了合法但类型错误的 Mini App。#80–87 继续读取错误模板和猜主题，第二轮提示类型后 #90 才建出独立工具。#94 删除非空模板需要确认，未获批准，后续仍有调用，不能据此称删除被执行。#98→99 在同一候选上第六项期望一直为 366，实际从 365 到 366，审阅记录确认测试发生变化。早期输入不完整，不能证明具体换了哪一天，也不能说原用例已修复。#102 安装申请被拒，#103 只查状态，#104 转为待审。原申请参数不足，无法判定究竟是哪项条件变化。

**C3　发现、开发、恢复和测试分别消耗了轮次。** #115 发现目标，#116–123 连续 8 次状态误查，#125 才按 app_id 打开。#135 同一响应对 rev 3 连写两个文件，第二次冲突，#136 按新修订成功。#140 正常新增失败，#144 查报告仍只有笼统错误，#145 写探针。经人工指出函数内 `arguments` 遮蔽后，#152–168 又卡在文件读取与补丁。累计 2,805,932 Token 时**测试驱动**中断，#168 没有回执，重开仍为 rev 14。#169、189 是两次接管申请，不能算产品自动续跑。#182–185 把独立测试当共享库，后续又把查询条数当金额。#200→205 保持相同页面步骤、工具输入和预期 35，改验 `expense` 才通过。#207 发起申请，用户确认两条未注册探针引起的警告、6 项测试替换和一项共享读取豁免后完成更新。豁免仅针对 `add_record` 无需证明“读取页面写入的记录”，查询和统计仍通过了混合读取。该结果证明业务路径可用，不能证明旧测试覆盖完全保留。

## 3. 源码如何解释这些现象

### 3.1 模型如何发现入口，出错后能否得到有效提示

工作区实际用的是 [ExtensionDevTools 第 48 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevTools.kt#L48) 的 `workspaceDeclaration`。常驻 schema 只要求字符串 `op` 和对象 `args`。[DevOperationCatalog 第 64 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevOperationCatalog.kt#L64) 展开了 open、read、write、check 的签名，其余大多是操作名，常驻完整示例只有新建 Mini App。模型面对“独立工具”时能复制一个合法但方向错误的示例。#79 与这一风险一致，没有对照试验证明示例一定造成了选择偏差。

帮助本身具备目录、批量和详细 schema。`help(topic="help")` 才返回 `supported`，`protocol` 只给外层结构，`help(topic="open")` 给模板和参数。[DevOperationCatalog 第 121 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevOperationCatalog.kt#L121) 的批量帮助要求 1–8 个互异且全部合法的主题，一个猜错就整体拒绝。它回传字段和同一条帮助签名，没有合法主题目录。普通操作校验虽有例子，但 [DevOperationCatalog 第 265 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevOperationCatalog.kt#L265) 从第一个形式的必填字段生成，`range` 错时示例恰好不含 `range`。[DevSdkHelp 第 60 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevSdkHelp.kt#L60) 已有正确的范围写法，需要模型另外知道怎么查。

另一个放大因素在 [ExtensionDevTools 第 181 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevTools.kt#L181) 和 [GenerationHandler 第 905 行](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L905)。被拒绝的调用通常使用空参数回执，当轮发回模型的调用副本随后被改为 `{}`。这样保护了后续会解析参数的适配器，却使“自己上次传了什么”和“合法形状是什么”两条线索可能同时缺失。保留空参保护，改进错误回执即可，不能为提高成功率直接修补并执行非法参数。

**成功查过帮助，为什么还会错。** 14 次成功的帮助回执总计 40,593 字符。#12、#23、#53 都包含 `storage`，仍需人解释记录 ID，原因之一是返回契约缺失。#71 刚成功查询 `status`，#72、73 仍返回 NOT_FOUND，原参数不足以还原模型选了哪个分支。#172、191 在两次不同的接管会话分别获取了 6,066 字符的 `test` 帮助。重复查询有一部分是新会话重建知识的成本。字符数不能直接换算为计费 Token。

**改法。** 保留一个稳定入口，把最常用的意图映射放在常驻描述。把模板相关知识放在首次成功的 `open` 回执。其余由 SDK 主题、按字段的反馈和当前进度提供。先替换冗余样例再测声明长度，维持[既有 150 样本 Token 目标](protocol.md#L188)。若超出，先把细节移到确定相关的回执，再单列实验比较增加声明的净收益。

可在不改变旧 `help` 默认返回的前提下，增加可选的简版查询。以 `test` 为例，先按测试类型返回页面、工具、混合用例之一和最小正确示例，需要完整字段时再取现有 `args_schema`。同一会话、协议版本与能力范围不变时，不主动重复附带完整 schema。模型明确查询时仍给全量。跨会话仅恢复当前获准的宿主事实，不复用旧聊天或敏感授权。

| 层次 | 具体返回内容 | 触发与限制 |
|---|---|---|
| 常驻 | `tool` 为独立工具，`mini_app` 为页面及可选工具，已有目标走 `discover → open(app_id)`，目录为 `help(topic="help")` | 不把 `mixed_miniapp` 描述为类型，它是模板。仅已授权任务提供入口 |
| 首次打开 | 当前 draft、rev、类型、已有入口文件、适用的 2–4 个确切主题、下一步，写入前提示 8 KiB UTF-8、同草稿串行 | 沿用既有字段。恢复草稿时给当前状态，避免每次重复教程 |
| 按需 | 保留批量帮助。错误主题返回错误位置、原因、当前允许的主题和一次可用查询。建议先保持整批拒绝语义 | 清单来自与校验相同的目录，按 runtime 和工作区能力过滤。不得回显用户传入的自由文本 |
| 失败时 | 由 op、失败字段和原因选择合法片段。范围给 start/end，步骤给合法 action 和对应字段，冲突给当前 rev 和重读动作 | 用白名单输出。参数未解析、权限不足时不推断目标，不暴露草稿、源码、密钥 |

建议的回执增量示例，尚未实现。保留已有 `status/code/field/usage` 语义。不要把例子当作可自动执行的指令。

```json
{
  "status": "error",
  "code": "INVALID_ARGUMENTS",
  "op": "read",
  "field": "range",
  "reason": "EXPECTED_LINE_RANGE",
  "expected": {"range": {"start": 1, "end": 20}},
  "constraints": {"first_line": 1, "inclusive": true, "end_optional": true},
  "next": "retry_with_same_draft_and_path"
}
```

`range` 需要正整数且起点不晚于终点。无效游标应按原查询重取第一页，不能跨路径或修订复用。[DevOperationCatalog 第 335 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevOperationCatalog.kt#L335) 的外层参数长度限制与 [WorkspaceService 第 1085 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceService.kt#L1085) 的单次文本字节限制是两项独立约束。文件超限先拆职责或局部补丁，`patch.old` 必须唯一匹配。对 #25 类错误应指出具体超限项和单位，不能把所有 `QUOTA_EXCEEDED` 一律解释为文件过大。

### 3.2 一个 status 名称背后有三种不同的对象

[WorkspaceOperations 第 82 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/WorkspaceOperations.kt#L82)、[WorkspaceOperations 第 131 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/WorkspaceOperations.kt#L131)、[WorkspaceOperations 第 261 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/WorkspaceOperations.kt#L261) 说明工作区已掌握真实状态。当前 `open` 主要给文件和一条通用检查路径，`status` 暴露较完整的多个列表，选择正确查询对象和判定下一步却交给了模型。

| 用户意图或当前状态 | 现有正确请求 | 建议宿主明确返回的指引 |
|---|---|---|
| 找已安装项目或草稿 | `discover`，多目标让用户消歧 | 明确区分安装目标与草稿。`list` 只列草稿文件 |
| 对已有安装做二次开发 | `open(app_id)`，必要时核对基线版本 | 只在允许二次开发时继续。不要把 `status(app_id,version)` 当应用详情 |
| 恢复编辑、看测试、查预览或安装结论 | `open(draft)` 或 `status(draft)`，审阅读 `review.state` | 预览申请返回恢复入口。已看完预览仍要遵守用户的安装决定 |
| 查接管、导出、文件决策 | 接管用 `status(request_id)`，导出用 `status(app_id,version)`，文件决策用 `status(draft)` | 回执携带请求种类和正确查询形状。不可把所有请求号当作通用查询键 |
| 内容已改、检查已过、用例受阻、等待批准 | 依次核对 rev、候选、测试和 review | 只显示最短合法下一步。旧候选、缺失项、待审项、未决授权分列。未知结果禁止自动重试 |

**复用宿主状态，避免第二套状态机。** 在 WorkspaceOperations 增加一个纯函数，根据已授权快照、当前检查、覆盖、文件决定和审阅结果生成 `progress`。建议字段为 `draft / rev / candidate_id / state / blockers / next / resume`，大清单继续分页。操作刚失败时以当前修订为准，写成功就使旧检查和测试资格失效。不要从聊天总结反推权限、候选或是否安装。多草稿不按最近时间自动选中，不把草稿 ID 当作跨会话许可。

**等待人时结束本回合。** #94 的删除请求已提示等待，后续仍可继续发调用。建议当宿主进入确需决定的 pending 时，将该开发任务置为等待，本轮后续相关副作用调用只回配对的等待结果，发送一次无工具说明后结束。不挂起、不轮询、不在背景自动发起下一次模型请求。普通拒绝、过期、撤销、结果未知各自有明确出口。用户明确继续时先复核当前会话、授权代次、修订及候选，再查真实 outcome。仅在确有绑定且唯一时提示恢复入口。跨会话仍按接管流程办理。

### 3.3 SDK 的返回值决定了模型能否写出可维护的代码

**页面和工具。** [DevSdkHelp 第 11 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevSdkHelp.kt#L11) 已说明页面异步 `window.Evolia`、工具同步 `evolia`、全局入参及最后表达式。[ExtensionTemplates 第 147 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionTemplates.kt#L147) 也已有有效入口。问题在于模型重写成普通函数后，函数自己的 `arguments` 会遮蔽工具输入。实测修正后正常路径通过，旧三个入口没有全部归档，不能把每个异常都归为同一原因。

- 模板、帮助、混合包示例统一采用 `function run(input) { … }` 与末行 `run(globalThis.arguments)`。保留现有顶层调用兼容性，不改变 JavaScript 函数作用域。[DraftScriptService 第 135 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftScriptService.kt#L135) 和 [ExtensionToolRuntime 第 174 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionToolRuntime.kt#L174) 的入参构造方式应统一，增加嵌套对象、引号、空对象的跨环境契约测试。
- [ExtensionTemplates 第 104 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionTemplates.kt#L104) 的混合模板主要组合空页面和回声工具。补一个按需可运行示例，展示页面写一条、同次混合测试从工具读取并断言。独立工具优先重用模板入口，减少为删除占位文件而触发额外确认。未引用探针单独列入审阅，仍编译检查，不自动删除或忽略警告。

**存储。** [MiniAppStorageService 第 109 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/MiniAppStorageService.kt#L109) 的 `list.items` 只返回业务对象。`insert` 返回宿主 UUID 字符串，`update` 整行替换，`delete` 和 `update` 返回布尔值。帮助目前主要列签名。若业务对象没有 `id`，读列表时就不能通用地按宿主 ID 删除。报告生成的 `ledger-app.js.txt` 第 165–193 行与 `ledger-common.js.txt` 第 106–135 行均选择 insert 后再 update 把 ID 塞入业务数据，且未核实更新布尔值。[MiniAppDataDAO 第 71 行](../../core-data/src/main/java/me/rerere/rikkahub/core/data/db/dao/MiniAppDataDAO.kt#L71) 的事务限于单项操作。若第二步中断或返回 false，可能出现半写或误报，本次未故障注入。

1. 立即补齐 CRUD 返回类型、找不到时的语义、分页上限 100、权限和布尔失败处理。审批样例要覆盖“新增 → 重读 → 删除 → 计数恢复”。本次样例的金额也应增加 `0.001` 边界校验，避免先判断正数再舍入成零。该项属于样例代码风险。
2. 增量提供 `storage.listEntries(collection,page,pageSize)`，返回 `{items:[{id,data}],total,page,pageSize}`。宿主 ID 与业务字段分离，旧 `list` 结果不变，新代码一次插入即可。对旧业务里本已有 `data.id` 的情况，两者不互相覆盖。旧页面依赖业务 ID 时需页面与工具一起升级，不能只改一个写入方。
3. 同步正式页面、正式工具、草稿页面和隔离脚本，复用读取权限与字节限制。[DraftTestAccess 第 103 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftTestAccess.kt#L103) 的授权投影仍用临时 ID 和获批字段，统计 `entry.data` 的实际读取。[DraftToolTests 第 121 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftToolTests.kt#L121) 同步计算共享读取。迁移专用读回通道不自动扩权。若无法保证四端一致，先不公开新接口。

**独立高优先级风险。** [ExtensionToolRuntime 第 406 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionToolRuntime.kt#L406) 对缺失或非对象的 `data` 取空对象，[ExtensionToolRuntime 第 362 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionToolRuntime.kt#L362) 将其送入更新。[MiniAppStorageService 第 62 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/MiniAppStorageService.kt#L62) 对无集合 schema 的情况跳过结构校验，[MiniAppStorageService 第 148 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/MiniAppStorageService.kt#L148) 允许整行替换。该账本恰好只声明集合名。持有写权限、有效集合与真实记录 ID 时，错误调用可能把记录覆盖成 `{}`。[DraftCapabilities 第 31 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftCapabilities.kt#L31) 和 [MiniAppBridge 第 243 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/MiniAppBridge.kt#L243) 对同类数据已有对象校验。**这是源码可达风险，没有观察到本轮发生数据损失。** 用按动作的统一解码器，insert/update 必须显式提供对象，get/delete 只检查自身字段。区分缺失数据与明确传入的合法空对象，后者按既有集合 schema 处理。

另需注意 [ExtensionRules 第 169 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionRules.kt#L169) 的顶层权限同时供每个工具使用。本例查询和统计从清单继承了写权限，不能因代码看起来只读就宣称已受只读权限保护。先在审阅中显示有效权限，若以后引入更细粒度限制，需单独设计清单兼容和重新授权，不能静默改存量授权。

### 3.4 诊断信号在不同层丢失或暴露过多

| 位置 | 已确认的行为 | 建议 |
|---|---|---|
| [CandidateValidator 第 19 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/CandidateValidator.kt#L19)、[CandidateValidator 第 98 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/CandidateValidator.kt#L98) | 有直接 SDK 调用和权限检查。正则识别 `Evolia.*.*` 或 `evolia.*.*`，不能完整跟踪别名。归档页面用过 `EV`，旧版 toast 是否恰由此漏检未证实 | 确定的直接调用做静态定位。动态别名只能给提示，不凭正则判定一定正确或错误 |
| [AndroidDraftPageEngine 第 216 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/AndroidDraftPageEngine.kt#L216)、[DraftPageTests 第 166 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageTests.kt#L166)、[DraftPageActivity 第 230 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageActivity.kt#L230) | 桥接层能收到 SDK 返回。页面控制台错误最后可能仅剩 `PAGE_SCRIPT_ERROR` | 记录同一测试步骤内宿主观察到的 SDK 方法枚举与拒绝码，与主错误分列。附受信的步骤号、阶段、是否执行。捕获过的异常可能已恢复，不能自动写成根因 |
| [DraftToolTests 第 109 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftToolTests.kt#L109)、[ExtensionToolRuntime 第 194 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionToolRuntime.kt#L194) | 草稿能区分部分 SDK 拒绝和脚本执行失败。正式工具 #110 非法日期返回了 JS 栈 | 参数不合法、执行异常、断言不符、环境阻塞分型。对模型仅给稳定错误码和有界的安全诊断，正式错误剥离调用栈、路径和原始响应。敏感试跑仍只给状态 |

### 3.5 测试通过、可申请审阅、用户已批准是三个判断

[DraftToolTests 第 96 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftToolTests.kt#L96) 为每个普通 case 新建临时库。前一个 case 的写入不会传给下一个，只有同次页面步骤加工具用例才共享该次临时库。`INVALID_ARGUMENTS` 可以是 schema 在运行前拒绝，`EXECUTION_FAILED` 可以是脚本启动后拒绝。`synthetic` 网络夹具不代表预置存储。应在检查成功时给出按当前候选生成的测试清单，避免只把规则藏在 `help(test)`。

- #197 两组负例都匹配，一组没有执行脚本，另一组执行后返回预期错误。[DraftToolTests 第 18 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftToolTests.kt#L18) 在没有正常执行成功项时可汇总为 NOT_RUN。[WorkspaceCandidates 第 96 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceCandidates.kt#L96) 允许跨同一候选的有效套件累积覆盖，#195 已有正常例。应保留旧状态，同时返回 `matched / executed / scenario / coverage_delta / missing`。避免引导模型为每个负例强塞正常用例。
- [WorkspaceCandidates 第 32 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceCandidates.kt#L32) 的 `complete` 只要存在待确认替换就为 false，但 `forInstall` 会把替换自动列入审阅。`retire_suites` 只提交真正拟退役的缺失套件，`exemptions` 只提交可豁免且确属不适用的场景。建议让预检与实际申请共用同一判断函数，分列“硬阻塞、待解释的退役或豁免、由宿主列出的替换、待用户确认”。`TEST_REQUIRED` 返回未满足项和查询方式。这个差异是 #102 的排查方向，缺少当次完整请求，不能定为根因。
- #200 的错误属于模型写错业务断言。归档 `ledger-query_records.js.txt` 第 112–123 行的 `total` 是笔数，`expense` 才是金额。分类工具的 `total` 又表示金额。建议示例统一 `count / expense / income / balance` 或明确字段语义。检查后提供当前入口的输入约束和作者声明的输出示例，不替模型修改期望，也不让工具用本次实际值给自身出答案。

**审阅缺陷。** [WorkspaceCandidates 第 77 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceCandidates.kt#L77) 已识别套件指纹变化，但只拿旧失败项的下标去对新项。[WorkspaceTestArchive 第 17 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceTestArchive.kt#L17) 的摘要不保留精确输入和断言目标，[DevelopmentReviewDialog 第 179 行](../../app/src/main/java/me/rerere/rikkahub/ui/pages/extension/DevelopmentReviewDialog.kt#L179) 展示的是这些摘要。C3 的 #182–185 四个 8 项套件在 #196、198 分别缩为 1、1、2、2 项。单靠同序号对比，既可能错配，也看不见删掉的旧通过项。不能仅凭变更后 PASS 推断原需求全部满足。

**修正设计。** 保留既有 suite ID 和候选绑定，为普通合成用例按输入、页面步骤、断言目标、期望分别生成不可逆的本地比较标识。对象键规范化，数组及步骤顺序保留，重复用例计数。优先匹配完全相同的用例，再对唯一可比项展示修改维度，歧义项显示新增、删除或不可比。低熵值不得以可公开枚举的裸摘要对外暴露，标识仅供本机比较。旧档缺字段时显示不可比，不能认作同例。禁止持久化原始输入、自由文本、响应、选择器或敏感授权内容。原例未复测必须明确显示，任何替换、退役或豁免继续逐项确认。保留 [WorkspaceService 第 793 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceService.kt#L793) 和 [WorkspaceService 第 891 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceService.kt#L891) 的授权、候选、运行集合、证据和审批一致性检查。

**另一个待复现的边界。** [DraftToolTests 第 26 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftToolTests.kt#L26) 优先汇总 BLOCKED，[WorkspaceTestArchive 第 52 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceTestArchive.kt#L52) 只在总结果为 FAIL 时保留必须复测的失败套件。若同组先断言失败再遇到 WORKER 错误，原失败可能不进入 required。增加混合故障回归，把“发生了真实失败”与“全组能否跑完”分开，纯环境阻塞不伪造断言失败。本轮未观察到此组合。

### 3.6 轮次保护和历史成本会放大前面的错误

[GenerationHandler 第 873 行](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L873) 先统计含调用的模型响应，再逐个分派及校验。一次响应有多个调用只占一轮。非法参数仍消耗轮次。[ToolLoopGuard 第 54 行](../../app/src/main/java/me/rerere/rikkahub/data/ai/ToolLoopGuard.kt#L54) 按相同指纹跨连续轮次比较，默认第三次拦截，总轮次默认 16，可配置 10–30。`ext_dev` 的指纹只去首尾空白，同一失败字段不等于同一完整指纹。任何拦截都会把下一请求变为无工具终轮，[ExtensionDevTools 第 193 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevTools.kt#L193) 只收到是否被拦截，原因丢失。

| 拦截请求 | 根据连续记录及当前规则推断 | 需要补的直接证据 |
|---|---|---|
| #3、74、87 | 分别是第 3、8、9 个含工具响应，早于最小上限 10，符合连续重复 | 结构化 `REPEATED`、连续次数、是否同轮多调用 |
| #21、39、57、128、150、187 | 都是第 17 个含工具响应，前两轮的操作或参数校验结果不同，符合超过 16 轮 | `ROUND_LIMIT`、实际配置、当前轮次、上一次成功改变的修订或覆盖 |

这是高置信反推，日志没有直接导出分型或助手设置。9 次后继请求都无工具声明和结构化调用。#129、151 的 DSML 是文本片段。[ToolLoopFinalizer 第 73 行](../../app/src/main/java/me/rerere/rikkahub/data/ai/ToolLoopFinalizer.kt#L73) 只剥离结构化调用。没有证据表明文本被执行，亦未验证聊天气泡最终显示。应覆盖分块、仅标记、标记混正文、正常代码示例，终轮无可读内容时使用受控说明，不能把文本解析成可执行工具。

[GenerationHandler 第 1206 行](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L1206)、[GenerationHandler 第 1459 行](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L1459) 的局部估算基于 `message.toText().length / 4`，而 [Message 第 263 行](../../ai/src/main/java/me/rerere/ai/ui/Message.kt#L263) 不包含 ToolCall 参数和 ToolResult 正文。[ChatCompletionsAPI 第 634 行](../../ai/src/main/java/me/rerere/ai/provider/providers/openai/ChatCompletionsAPI.kt#L634) 和 [ChatCompletionsAPI 第 799 行](../../ai/src/main/java/me/rerere/ai/provider/providers/openai/ChatCompletionsAPI.kt#L799) 会序列化被选中的调用与回执。**预算看到的内容少于实际发出的内容。** C1 从 #1 的 2 条消息、860 输入增加到 #78 的 161 条、44,280 输入。仅在 6 个新会话起点回到 2 条。记录支持历史持续累积，但不能据此分解每个字段的实际 Token 或证明重复执行。

建议优先在请求副本做只测量的预算统计，按协议计入工具声明、参数、返回、配对和结构开销，再启用分组裁剪。保留原始任务、用户最新约束、当前草稿与候选、最近失败、未决审批和最近必要调用组。旧源码和过期结果用带修订的宿主事实摘要替代，必要时按路径和范围重读。不能拆开同响应的多个调用及其回执、破坏签名，不能改全局 `toText()`、落库历史或关闭开发后清洗历史。没有安全空间时可恢复地停止。不要为生成进度额外调用模型。

**为何暂不改 CLI 或单纯加轮次。** [阶段 0 的静态样本](protocol.md#L186) 里 CLI 与 JSON 为 104 和 107 个样本 Token，[早期回放](optimization-results.md#L51) 甚至没有主动查帮助。它们都没有测到本次失败链。安装后的三次记账业务在分层 schema 下均一次查询就成功，但开发任务复杂得多，也不能反向证明分层方案最优。当前证据优先支持缩短纠错和历史重发。若去掉无效重试后仍有大量**持续取得新修订或新增覆盖**的任务触顶，再对有界续做和单次批量编辑单独做实验。先保留用户上限、重复保护和强制终轮。

## 4. 分阶段实施计划

以下编号接续现有[阶段 16、18、19 记录](backup-and-migration.md)。按可独立验证和回退的变更拆分，不把协议、SDK、生成循环一起合入。验收项是拟定门槛，没有宣称已通过。

| 阶段与优先级 | 交付与关键位置 | 完成条件 |
|---|---|---|
| **20　基线与数据保护 · P0** | 20A 给回放驱动补脱敏分型、模型与助手配置、调用顺序、实际 rev、检查候选、停止原因、审批与技术介入分类。20B 独立修复正式存储解码差异。20C 先写混合故障测试，复现后修正归档 | 基线能复算本轮计数，未采集项保持未知。四条 SDK 路径对缺失、null、数组及标量 data 均拒绝且不改原行和修订。纯环境失败不生成假断言，真实失败不能因同组阻塞或重启消失 |
| **21　入口与失败自救 · P0** | 改 DevOperationCatalog、DevSdkHelp、ExtensionDevTools、WorkspaceOperations。首批覆盖 help、read、status、list，再补 steps、patch、限额和修订冲突 | 合法示例可直接通过同一校验器。未知主题一次回执可找到目录。range 错误直接给正确结构。不合法请求零写入、逐项配对。四协议实测声明长度与帮助往返次数 |
| **22　恢复与待审状态 · P0** | 将 `progress`、申请预检和恢复指引接入 open/status/check/test/待审回执。先以只读推导上线，再单独改生成循环的等待处理 | #65→77 同草稿继续，#115→125 找到原应用，#135 不隐式变更 rev，#168 中断后先核对落盘。拒绝、撤销、未知结果不重提。同响应后续写入不能越过待审。跨会话必须接管 |
| **23　SDK 与脚本诊断 · P1** | 23A 更新示例、脚手架、受控错误。23B 实现带宿主 ID 的增量读取接口与跨环境契约测试 | 带自有 id 和无 id 的旧记录都能读，分页 101 条不漏不重，单次 insert 后可重开删除。权限拒绝、未捕获脚本异常、已捕获异常分开。敏感投影无真实 ID 或越权字段 |
| **24　测试证据与安装审阅 · P1** | 分开普通测试、混合共享、敏感试跑。接入覆盖差量、用例变化比对与逐项复核。UI 资源六语同步 | 重排对象键不误报。改日期、改断言路径、8 项缩成 1 项、旧档不可比均可见。旧证据不能替新候选放行。拒绝任一必要确认均阻止提交 |
| **25　上下文预算与有界续做 · P1** | 先只测量，再在开发请求副本按调用组裁剪。循环保护增加分型、剩余轮次和可恢复出口，终轮检查文本展示 | 复现连续三轮、同响应多调用、16/17 轮、9 次不同范围错误、长源码回传。四协议配对与签名正确，历史不变。停用开关不再注入，普通聊天不退化，DSML 不执行 |
| **26　独立验收与决策** | 同基线、同配置分组重复三题，区分单项收益与组合效果。补模拟器完整 UI、重启及故障注入 | 通过下节门槛才考虑推广。仍频繁触顶时按真实停止原因决定是否做批量编辑、分阶段续做或协议对照。不直接开放 Release |

**依赖与回退。** 20A 与 20B 可同时开始，21 不依赖新增 SDK。22 和 23A 都复用 21 的分型。24 的证据身份可与 23 并行，最终共享读取回归依赖 23B。25 的统计从 20A 开始，裁剪等 22 能稳定恢复后启用。先合独立数据修复，再合协议，最后合生成循环。新增字段可停发，旧调用形式不变。新 SDK 先四端通过再让模板依赖，已发布扩展用到后不能直接移除。档案升级要能读取旧数据，缺证据时要求重新核验。预算策略异常时回退裁剪，不回退数据校验和授权。

**首个可验收批次。** 20A 复核数字、20B 修正非法写入、21 修复入口、状态路由提示和范围，三项分别提交。第一轮不改模型、不加轮次、不换协议。先用固定响应验证回执是否足以给出合法下一步，再用真实模型独立验证它是否采纳。前者不能替代后者。

## 5. 如何验证 Agent 的自主性确实提高

### 5.1 先做确定性回归

| 可复用测试入口 | 需要补的最小反例 |
|---|---|
| [ExtensionDevToolsTest](../../app/src/test/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevToolsTest.kt#L1)、[ExtensionDevWorkspaceTest](../../app/src/test/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevWorkspaceTest.kt#L1) | `topics` 误作主题、混入一个非法主题、空批次、范围数组/字符串/逆序、错误的 status 组合、旧游标、超额中文、多操作同 rev。所有纠错示例重新通过解析和校验 |
| [ExtensionDevGenerationTest](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevGenerationTest.kt#L1)、[ToolLoopGuardTest](../../app/src/test/java/me/rerere/rikkahub/ToolLoopGuardTest.kt#L1)、[ToolLoopFinalizerTest](../../app/src/test/java/me/rerere/rikkahub/ToolLoopFinalizerTest.kt#L1) | 固定四协议出站内容、无工具终轮、被拒调用配对、流式增量和完整响应、待审后同轮副作用、授权撤销、临时会话。实际执行前不得生成活动事件 |
| [WorkspaceEditorTest](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/WorkspaceEditorTest.kt#L1)、[IsolatedDraftEngineTest](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/runtime/IsolatedDraftEngineTest.kt#L1)、[DraftPageEngineTest](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageEngineTest.kt#L1)、[DraftTestAccessTest](../../app/src/test/java/me/rerere/rikkahub/data/extensions/runtime/DraftTestAccessTest.kt#L1) | 同一输入分别在正式和草稿执行，检查数据、布尔返回、权限、页面新增后共享读取、故障注入和投影边界 |
| [DraftToolTestsTest](../../app/src/test/java/me/rerere/rikkahub/data/extensions/runtime/DraftToolTestsTest.kt#L1)、[WorkspaceCandidateTest](../../app/src/test/java/me/rerere/rikkahub/data/extensions/WorkspaceCandidateTest.kt#L1)、[WorkspaceServiceTest](../../app/src/test/java/me/rerere/rikkahub/data/extensions/WorkspaceServiceTest.kt#L1)、[DevelopmentReviewUiTest](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/DevelopmentReviewUiTest.kt#L1) | 独立空库、负例匹配但无正常路径、混合阻塞、断言变化、删除已通过项、WARN 拒绝、候选变化、过期与重新接管 |

补齐规则后先建立一条不依赖自然语言推理的最短可行路径。用 C3 验证在默认轮次内能否完成 `discover → open → 读清单和页面 → 串行写 3 个入口和清单 → check → 分组测试 → 混合测试 → status → request_install`。按实际工具响应轮次计数，读操作可分组，修改必须串行。若固定路径都超限，先减少无效往返或改进阶段恢复，不能把失败算在模型头上。

### 5.2 再做受控真实模型对照

1. **固定起点。** A 为原版，B 只加入口纠错，C 在 B 上增加进度与 SDK，D 再加测试反馈与预算。固定模型返回标识、解码选项、思考、流式、助手配置、工具集合、测试数据和上限，交错运行。C3 使用同一可修改的已安装样例快照及三条合成记录，避免 C1 随机产物污染比较。另保留 C1→C3 连续升级验证。同会话、跨会话和中断恢复分开计分。
2. **统一人机分工。** 只发原始需求及预先规定的普通业务决定。需要权限时允许用户批准或拒绝，不提供 ID、主题、操作名、报错解读、源码补丁或期望值。技术提示一出现就结束该次自主评分，后续救援另记。采集每轮仅做了什么、为何停、是否改变了工作区和覆盖。测试驱动达到预算要单列中断，记录已用量和最后确认的修订，不默默剔除。
3. **验收独立于模型自测。** C1 新增、删除、重启、跨月汇总、深色及窄屏。C2 闰日、平年、跨年、非法日期和错误脱敏。C3 对比原 3 笔全部字段和 ID、聊天写页面读、页面写聊天读、分类合计与总额、不会清空旧库。可变日期固定测试时钟或明确测试月份。另测存储结构变化必须迁移或由用户二次确认清除，不能把同结构升级当作迁移证明。
4. **分层指标。** 逐题报告首次选对目标与首次有效写入的轮次、无技术提示进入预览或申请的比例、无技术提示业务通过比例、普通继续次数、按原因拦截次数、技术介入次数。错误后两轮内恢复按“原错误对应目标获得合法有效结果”计算，重复报错只开一个事件。另列开发与交付后验证、缓存命中与未命中、输出、每任务总 Token 和对话时间。每成功任务成本用该组所有尝试的消耗除以独立成功数，零成功时不定义。同步报告失败消耗，防止越早失败看起来越便宜。
5. **建议起始门槛。** 先做本地回放。后续真实对照仅在另行明确模型、费用和停止上限后进行。可先对 A/B 每题各 3 次筛查方向，再对原版与候选版每题各 5 次做工程验收。建议候选版每题至少 4/5 无技术提示完成，且无错误目标安装、未授权动作、旧数据丢失、掩盖失败或伪造交付。报告原始分子分母和中位数，小样本不宣称稳定成功率。成本仅在成功覆盖和安全条件相当时做取舍，不能用减少测试换取节省。

**决策边界。** 若入口纠错已显著降低无效请求但 SDK 错误仍多，优先打磨模板与诊断。若固定路径能通过而模型仍在合法选项中选错，再对照较强约束的结构化 schema 或其他模型。若同目标、同反馈、同安全门槛下 CLI 在多次配对实验中同时改善交付率与成本，才值得评估额外解析器。任何实验均遵守 [项目开发与授权约束](../../AGENTS.md#L604) 和 [DevAccessPolicy 第 37 行](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevAccessPolicy.kt#L37)，用户控制开发开关、二次开发与导出策略，历史结果保留，临时会话不给开发权限。试用现有密钥或真实数据需单独同意，导出不含用户数据和凭证。
