# 开发工具协议、数据结构与授权流程

[总览](README.md) · [审查证据](architecture-review.md) · [运行与发布](runtime-release.md) · [实施计划](implementation-plan.md)

本节按当前 Debug 源码更新，状态模型与演进目标另列。首次安装只需匹配 ABI 的主 APK。宿主核对包内 Python 隔离服务声明后，用户才能在主助手设置开启开发。Release 暂未开放。详见[单 APK 方案](../../tools/python-single-apk/README.md)和[阶段 12–15 回归](phase12-15.md)。

## 1. 注册和撤销

**用户授权与任务激活分开。** 在主助手工具页增加“扩展开发”开关，初始关闭。沿用现有设置交互，授权按本机和主助手 ID 保存，由本机 noBackup 目录下的独立 DataStore 保存，避免导入助手模板或旧备份时自动开启。换主助手后需重新开启。开发入口由 ChatService 单独装配，不依赖 `LocalToolOption.PythonEngine`，不串入 `ExtensionAgentTools` 的已安装目录。

模型可见入口的判定如下。`origin` 由宿主调用点传入，默认 `UNKNOWN`，不能从回复角色或模型文本推导。

```text
eligible = currentMainId == requestingAssistantId
        && localDevelopmentEnabled(currentMainId)
        && origin in {USER_CHAT, USER_EXPLICIT_RESUME}
        && !isTemporary && !isCall && modelSupportsTools
        && developmentRuntimeReady
```

- 目前 UI 接入的是用户主动的常规聊天，显式继续来源已在策略中预留。定时任务、后台回调、自动重生成、通话、未标明来源的调用默认无开发入口。用户主动重生成不重放先前操作，可显式继续原任务。普通助手继续使用授权的安装版工具。
- 在 [ChatService](../../app/src/main/java/me/rerere/rikkahub/service/ChatService.kt#L2064) 装配时判断一次，在 [GenerationHandler](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L912) 临时会话及通话守卫覆盖 `ext_dev`，在入口、帮助、每次读写、SDK 请求和正式提交前读取最新资格。依赖 `settingsFlow` 的最新主助手身份和实际会话注册表，不信任模型参数或旧闭包。
- [工具列表和系统提示](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L449) 在用户请求内固定。为 `ext_dev` 保持 `systemPrompt` 为空，只用简短工具声明。关闭开关时增加授权代次，撤销本轮开发句柄和未使用确认。对当前请求中已经注册的入口，在下一轮组装 Provider 参数和执行查找时应用同一过滤结果。保留 `FORCE_FINAL` 清空工具的原规则，不修改历史消息。用户自定义 `tools` 数组仍决定其他自定义工具。四种文本协议在合并后只补回本次宿主实际声明且获准保留的开发入口，Google 复用分组。重试、撤销和终轮均独立判断。
- 已发给模型的请求无法收回。迟到的调用仍产生匹配原 call ID 的受限 ToolResult，不执行。尚未提交的运行取消，越过提交点的事务依日志完成对账。重新开启从下一次用户请求装配，不在同一轮追加新工具。
- 宿主上下文至少有 `assistantId, conversationId, origin, turnId, toolCallId, authorizationEpoch`。在执行分发位置为开发入口增加窄适配层传入调用信息，保留 [通用 Tool.execute](../../ai/src/main/java/me/rerere/ai/core/Tool.kt#L11) 签名。不可让通用闭包在没有宿主上下文时直接执行写操作。

## 2. 模型所见协议

**名称**　`ext_dev`。**工具说明草案**如下。

> 仅用于在 Evolia 内创建、修改、自测和交付 Mini App 或工具扩展。使用已安装工具请走原入口。新建用 open(type=mini_app|tool,name)，修改用 open(app_id)，继续用 open(draft)。详见返回或 help(topic)。

```json
{
  "type": "object",
  "properties": {
    "op": {"type": "string"},
    "args": {"type": "object"}
  },
  "required": ["op", "args"]
}
```

宿主从唯一 `DevOperationCatalog` 派生短签名、示例、按需 Schema、参数类型检查、状态前置条件和敏感字段过滤。拒绝未知动作、未知字段、重复键、超深结构、错误类型和含糊的互斥组合。进入 [通用参数修复](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt#L980) 前保存开发调用的原始解析判定，无法无歧义解析时不修补后执行写操作。严禁接受模型提供的 `confirmed`、`grantedPermissions`、授权主体、宿主目录、系统绝对路径或可直接使用的密钥。

### 操作目录

表中 `draft` 为宿主已授权的草稿引用，`rev` 是向该草稿提交的期望修订。所有草稿操作都检查归属，读操作返回修订，写操作、校验、测试和安装请求显式携带 `rev`。`?` 为可选参数。

| op | args 主要字段 | 成功结果与约束 |
|---|---|---|
| `discover` | `name?,cursor?,scope?` | 默认按 `kind` 区分安装版和草稿。`scope=export` 只列已安装版本，禁改版仅显示身份和 `editable=false`，不能取得源码。名称重合时先确认目标，再用 `app_id` 或 `draft` 打开。 |
| `open` | `type,name,template?`、`app_id,version?`、`draft` 三组互斥 | 新建、从可修改的安装版创建副本、恢复。返回身份、修订、文件名摘要及本阶段用法。旧稿显示 `stale=true` 时可保留旧稿并显式指定安装版本创建新副本。已有检查和测试结果由 `status` 查询。模板必须匹配类型。 |
| `help` | `topic` 或 `topics[]`，可带 `api_version` | 提供指定操作或 SDK 章节的参数、一个最小示例及限制。仅返回当前可用项。 |
| `status` | `draft,cursor?`、`app_id,version` 或 `request_id` | 依次读取草稿及安装回执、会话导出进度或同一主助手的接管决定。测试各项每页最多 8 条，沿用顶层游标。不得用它等待轮询。 |
| `list`、`read`、`search` | `draft,path?,cursor?`，读取另有 `range?`，搜索需 `query` | 分页列表、按行读文本、返回匹配行及少量上下文。`read` 行号从 1 开始，`range={start:1,end:20}` 包含第 1 行和第 20 行。二进制默认只返回媒体类型、大小和引用。 |
| `write`、`patch` | `draft,rev,path` 加 `content` 或 `old,new` | 新增或覆盖 UTF-8 文件。JSON 字符串 `content` 内用 `\n` 表示换行，直接插入换行符会触发 `INVALID_JSON_OBJECT`。patch 仅允许唯一匹配。返回修订和变化摘要，不回显源码。 |
| `asset` | `draft,rev,path,source_ref` | 从用户在编辑器授权的文件流导入或替换，返回大小和摘要。不发送任意 URI 或大段 Base64。 |
| `copy`、`move`、`delete` | `draft,rev,path`，复制和移动加 `to` | 限草稿内文件，禁止隐式覆盖和递归删目录。信任草稿内删除/覆盖直接放行，仍核对归属与修订。 |
| `check` | `draft,rev,cursor?` | 返回 `candidate_id,level,issues,issue_count,required_tests`。诊断每页最多 12 条，使用游标读取已有结果。过多诊断按失败处理，禁止截断后放行。 |
| `test` | `draft,rev` 加 `steps[]`、`tool_id,cases[]` 或二者。普通测试可附 `suite_id?`，单独执行工具可带 `synthetic?` 或申请 `access?` | 针对当前候选运行，返回本次测试的结果、`suite_id` 和 `run_id`。敏感试跑先返回待授权，不能同时传 `steps`、`synthetic` 或 `suite_id`。 |
| `preview` | `draft,rev` | 向当前会话提供体验入口，显示版本、数据环境和反馈入口。仅打开页面不生成通过记录。 |
| `report` | `draft,run_id,cursor?` | 每页最多 8 项。返回原修订和候选、动作、断言、预期、实际值摘要、错误码及截断标志。旧记录只供复查。 |
| `request_install` | `draft,rev,candidate_id` 可附 `retire_suites[]?,exemptions[]?` 或 `review_ref` | 宿主预检同一候选。模型可以提议退役已失效的失败场景、标明不适用的测试项，用户在审阅时逐项决定。没有模型可用的批准、卸载或清库动作。 |
| `request_export` | `app_id,version` | 针对正式版本打开用户导出界面。用户选二次开发标记和保存位置，完成后返回状态。 |

`help` 的主题包括 `manifest`、`mini_app.sdk`、`tool.sdk`、`storage`、`network`、`migration`、`assets` 和具体动作。示例与内置模板同源校验。文件夹由父路径按需创建。二进制通过生成或导入新内容替换，复制、移动和删除均按文件处理。`source_ref` 由用户在编辑器选择文件后签发，绑定任务、内容和有效期。通过 `status(draft).assets` 读取。`alias` 对应用户看到的临时标识，不能作为来源路径或替代 `source_ref`。生成图片仍须用户选择文件才可作为资产导入。多项变更首版顺序执行，每项返回新修订，不能把相同旧修订的并发请求合并成最后一次写入。

**用户审阅**　`request_export` 返回 `pending` 后可通过 `status(app_id,version)` 读取进度。`preview`、`request_install` 和带 `access` 的 `test` 返回 `pending` 后结束本轮。同一主助手的任意会话均可审阅，请求十分钟后失效。审阅结果仅通知发起本次请求的会话。用户可在该会话手动发送结果，也可在本次预览、安装或授权试跑时选择完成后发送并继续。回执包含操作、请求号、结果、完成时间 `completed_at_ms`，以及适用的修订和安装时可用性。无需轮询。必要时在下一轮用 `status.review` 核实，同一主助手的其他会话也能查询。`installed` 只代表当时成功，当前可用性由正式目录重新判断。`viewed` 仅表示用户已体验。没有模型可调用的批准参数。

接管请求返回 `next=wait_for_user`，待确认弹窗在当前聊天会话与草稿编辑器展示。获准后重试原操作；接管完成前没有查看草稿状态的权限。用 `status(request_id)` 查询该请求，同一主助手的会话均可读取。文件删除/覆盖不再逐次确认，也不返回 `CONFIRMATION_REQUIRED`/`CONFIRMATION_BUSY`。接管和导出在本机共用最近 128 条结果。服务重建后，未完成的导出会显示 `outcome_unknown`，不得凭回执自动重试。不要将这类确认与聊天内的安装审阅混用。

安装回执会区分 `pending`、`awaiting_data_decision`、`expired`、`declined`、`revoked`、`failed`、`interrupted`、`outcome_unknown` 以及 `installed`。若旧草稿的基础版本已变化，原会话仍可读取历史回执和 `draft_state`。结果未知时先核对正式版本和恢复日志，不自动重发。

**敏感测试**　先通过该工具的合成测试。仅隔离脚本允许单条用例带 `access={purpose,collection?,fields?,url?,response_fields?}`。同应用旧版的 `collection+fields` 取最近最多十条、最多八个标量字段，写入只修改临时副本。`url+response_fields` 申请从用户选择的 OpenAI 兼容服务配置代用一次 Bearer 凭证，仅允许原 HTTPS 主机和基础路径内的固定 GET，允许 SDK 默认空头对象，禁止查询参数、自定义请求头、重定向和自动重试。两项独立选择，请求了两种能力时缺一不执行。`status.tests.trials` 的 `scope_id` 对应用户批准时的范围编号，不传原值。只有实际读到本次授权投影且覆盖授权字段才计入数据验证。`assertion_failed` 阻断相同安装内容的发布，改测试说明、换修订、拒绝授权均不会消除。修正预期并重新授权联调通过后，`expectation_changed` 标明差异，用户需单独接受。新安装内容的旧成功标为 `stale`，旧失败标为 `previous_failure`，还原原内容后重新检查对应失败。其他未验证项需要用户明确知悉。中断后不得自动重发。真实数据外发、正式写入和页面敏感测试没有开放。

**当前自测参数**　页面接受 1–24 步。`wait/click/read` 使用 CSS `selector`，`input/select` 另传字符串 `value`。每次至少一个 `assert`，按表单值或去除首尾空白的文本比较字符串 `equals`。`{"action":"reload"}` 重载同一入口，保留本次临时存储，重载后应再 `assert` 检查读回。`count` 按 `collection` 核对宿主临时集合的整数条数。纯工具测试支持 1–8 例，`input` 为对象，`expect` 使用 `equals` 和可选的点分 `path`，或预期错误 `code`。`help(test)` 从执行端枚举生成允许值，参数错误使用 `INVALID_ARGUMENTS`。用 `synthetic={url,method?,status,body:{...}}` 提供固定离线响应，未匹配时拒绝请求。混合测试同时传 `steps`、`tool_id` 和一条 `cases`，页面通过后工具在同一临时存储中运行。

**预览与聊天**　手动预览加载完毕才可返回聊天，再从原会话恢复同一预览。返回聊天不代表预览结束，暂存记录与三分钟总时限不变。修改草稿、撤销授权或过期后不能继续旧预览。自动测试只允许停止。

**增量复测**　每次编辑后仍要 `check`。校验通过后，`status.tests.reused_suites` 按套件 ID 列出仍适用的原运行 ID，`progress.reused_suite_count` 为复用数量。只限同一进程、任务、授权代次、基础版本和校验策略下的独立离线工具通过记录。整个清单、当前工具入口、外部输入和存储 Schema 都必须相同。文件实际依赖优先于目录名。页面、联合用例、联网包、模拟网络、授权试跑和曾失败的套件仍需复测。归档不提供通过凭证。

**覆盖判定**　一次测试通过仅表示该组预期与结果相符。发布前读取 `status.tests`，按 `missing_scenarios` 补齐当前候选缺项。

- 页面至少完成一次 DOM 断言。交互还要在点击、输入或选择后断言相对操作前发生变化的结果，可用 DOM 值或临时记录数。同一个输入或选择节点用另一选择器读取仍属回显。静态标题或直接回读输入框不足以证明交互。未检测到交互控件的只读页面可提议豁免交互项。
- 对话框要求声明 `ui.dialog` 权限。自动测试在触发动作后紧接 `{"action":"dialog","title":"Save","message":"Continue?","confirm":false}`，宿主仅为文字和顺序完全匹配的请求返回预设选择，运行标记为模拟。末步 `{"action":"close","equals":true}` 核对真实的 `navigation.close()` 请求。两种检查都不能替代 DOM 断言或业务交互。手动预览使用宿主固定标题和按钮，选择只返回给当前预览，关闭请求只结束该页面。
- 每个工具分别核对正常结果、参数错误及执行异常。`INVALID_ARGUMENTS` 只有在 Schema 拦截且脚本未执行时计作错误参数。`EXECUTION_FAILED` 必须由脚本实际抛出，SDK 拒绝和超时单独记录。若工具无可触发拒绝的参数约束，或不存在适合测试的异常路径，先核对 `exemptible` 再提议豁免。不得为通过测试专门制造异常分支。
- 混合包逐项核对页面及所有工具。对具备页面写入和工具读取条件的包，需在同一次运行中证明工具在自身写入前读取到页面创建的记录。两侧没有共享业务数据时可提议豁免。已观察到同一集合的读写时必须联合复测。

**失败与复测**　`missing_suites` 列出当前候选尚未通过的既有失败。修代码后原样复跑可直接匹配旧 ID。若错误在预期或选择器，重测时显式传原 `suite_id`，同一目标通过后出现 `replace` 审阅项。删除工具等使原场景失效时可提议 `retire_suites`。两种操作都保留失败，直到用户逐项批准并完成安装。更改修订后须重新校验，按增量复测规则补齐测试。重启进程后须重新校验和测试。当任一提议清单超过 64 项且都可由用户裁定时，分页核查后可用 `status.tests.review_ref` 引用当前候选的两份完整清单。任何一项变化都会使引用失效，每一项仍需用户批准。

**疑似过时**　`failed_suites` 中的 `suspected_obsolete` 只作提示。依据为组件移除、工具输入结构变化，或同输入同目标下修改失败断言预期的另一组测试通过。当前候选已复测仍失败时不提示。仅在全部缺失套件均疑似过时、普通覆盖已达标、其余场景可提议豁免且两份清单各不超过 8 条时，`progress.proposal_if_obsolete` 提供完整建议参数。审阅时逐条核对，不自动批准。

**脱敏摘要**　`status.tests.history` 从场景 ID 指向可查询的 `run_id`，失败场景优先指向最初失败。宿主在不参与备份的目录保存最近 64 次普通测试的摘要及每个失败场景的首次失败。摘要保留动作、类别、错误码、短数值与布尔值，隐藏自由文本、输入和响应正文。普通断言失败的 `expected_type` 给出 JSON 类型，`expected_length` 统计字符串的 Unicode 码点、数组元素或对象字段。适用于即时、批量、跨页首错及归档报告。敏感试跑独立记录授权范围与验证状态。安装成功或删除草稿时清理对应记录。

**保留数据升级**　为每个结构版本提供 `migrations/N_to_N+1.js`，例如 `1_to_2.js`。在真实记录副本上预演前由用户授权。新版声明 `storage.read`，小应用在入口页用 `<script src="readback.js"></script>` 引入同目录的独立读取函数，纯工具扩展在恰好一个有读取权限的工具入口内定义该函数。预演以隔离脚本执行，无 DOM 或网络。每批最多 32 条，按序列化后的 UTF-8 大小拆批。记录本身上限 256 KiB。仅迁移和读取脚本可用有界只读共享内存传送较大的记录。宿主按目标记录逐条调用，必须返回布尔值 true。工具入口使用以下模式隔开正常调用与读回。

```js
function verifyMigrated(collection, id, data) {
  return collection === "costs" && typeof data.amount === "number";
}
if (!Array.isArray(globalThis.arguments.readback)) run(arguments);
```

缺少脚本、来源不明或读回失败时停止保留升级。用户另行决定是否放弃旧数据并二次确认。保留数据卸载后先用可核验的原包恢复，再升级。

**响应约定**　所有操作带 `status`。`ok` 表示本次请求成功，具体校验和运行结果读 `level` 或 `result`。`pending` 带 `request_id` 和待处理动作，`conflict` 或 `error` 带稳定的 `code`、字段和允许的下一步。协议中的具体状态码独立于 UI 翻译。`test` 可以返回 `result=FAIL`，不得只读取外层调用成功标记。`request_install` 的终态必须以宿主回执为准。

### 联合自测最小示例

页面不能直接用 `tool_id` 调用工具。页面和工具通过同一扩展的共享存储交换数据。清单的 `permissions` 和 `tools[].permissions` 都是字符串数组，可声明 `storage.read`、`storage.write`、`network.request`、`ui.toast`、`ui.dialog`。声明本身不授予权限。

先用 `open(type="mini_app",name="Shared",template="mixed_miniapp")` 建立草稿。沿用模板的 `app_id`、版本、`my_tool` 和读写权限。用 `patch` 将 `manifest.json` 的 `storage.collections` 从空数组改成 `[{"name":"records"}]`，按读取到的唯一上下文定位。每次修改成功后用最新修订号。

将 `web/index.html` 写成以下页面。

```html
<!doctype html>
<meta charset="utf-8">
<button id="save">Save</button><output id="state"></output>
<script>
document.querySelector('#save').onclick = async () => {
  await window.Evolia.storage.insert('records', {n: 7})
  document.querySelector('#state').textContent = 'saved'
}
</script>
```

将 `tools/my_tool.js` 写成以下同步脚本。页面和工具都可用 `listEntries`。修改或删除记录时使用 `entry.id`，无须回填业务字段。

```js
const entry = evolia.storage.listEntries('records', 1, 1).items[0]
entry ? entry.data : null
```

执行 `check(draft,rev)` 后，将下例中的 `DRAFT` 和 `4` 换成已检查草稿的真实标识和修订号。若有警告先检查内容。

```json
{"op":"test","args":{"draft":"DRAFT","rev":4,"steps":[{"action":"click","selector":"#save"},{"action":"assert","selector":"#state","equals":"saved"}],"tool_id":"my_tool","cases":[{"input":{},"expect":{"path":"n","equals":7}}]}}
```

同组页面先写入，随后一条工具用例在自己写入前读到该集合的非空数据。检查 `result=PASS`、工具用例的 `shared_read=true` 以及当前覆盖清单是否已消除 `tool:my_tool:shared`。这只证明本次临时存储的读写。单独的工具用例互相隔离。正式库读写及旧数据保留需安装后独立验证。

离线自测参数组合错误时查看 `test_forms` 和 `example`。对能定位的错误，`suite_number`、`step_number` 和 `case_number` 从 1 开始计数。若单组首屏未见失败，先读 `first_unmatched`，再按游标翻页。若当前候选仍欠失败用例，`progress.missing_suite_count` 与 `first_failed_suite` 提供核对起点。可用 `report(draft,run_id)` 查原始失败的可用摘要，用同一 `suite_id` 复测。新增通过的测试不会消掉原失败。改动断言后仍须用户审阅。

### 一条可以测试的对话

```json
{"op":"open","args":{"type":"mini_app","name":"每日记账"}}
```

```json
{"status":"ok","api_version":1,"draft":"d1","rev":1,"usage":"check(draft,rev) → test(draft,rev,steps|tool_id+cases) → request_install(draft,rev,candidate_id)"}
```

```json
{"op":"test","args":{"draft":"d1","rev":4,"steps":[{"action":"input","selector":"#amount","value":"12.50"},{"action":"click","selector":"#save"},{"action":"assert","selector":"#total","equals":"12.50"},{"action":"count","collection":"items","equals":1}]}}
```

此处假定中间已完成编辑和校验。若人工编辑器已经保存了第 5 版，应返回以下结果，且不能启动旧测试。

```json
{"status":"conflict","code":"REV_CONFLICT","draft":"d1","expected_rev":4,"current_rev":5,"next":["status","read"]}
```

工具参数采用用例数组，测试运行器区分预期失败和未执行。

```json
{"op":"test","args":{"draft":"d2","rev":3,"tool_id":"convert_temp","cases":[{"input":{"c":20},"expect":{"path":"f","equals":68}},{"input":{},"expect":{"code":"INVALID_ARGUMENTS"}}]}}
```

## 3. 状态与幂等

```mermaid
stateDiagram-v2
    [*] --> Editing: open
    Editing --> Checked: check 收到候选
    Checked --> Verified: 所有必需运行验证通过
    Checked --> Editing: 修复或重新编辑
    Verified --> Editing: 反馈修改
    Verified --> AwaitingApproval: request_install 预检通过
    AwaitingApproval --> Verified: 拒绝或超时
    AwaitingApproval --> Editing: 内容变化
    AwaitingApproval --> Publishing: 宿主确认且最终复核通过
    Publishing --> Installed: 数据和目录提交完成
    Publishing --> Recovering: 状态不确定
    Recovering --> Installed: 提交已生效
    Recovering --> Editing: 旧版已恢复
    Installed --> [*]
```

任务状态由草稿事实和检查记录推导。`Checked` 可附 WARN，用户需要在放行前明确确认。`FAIL` 不进入 Checked。测试失败保留候选和报告，修复产生新修订。体验、授权和导出是独立运行或请求，它们不会直接改变校验等级。暂停、冲突与等待权限是附加状态，恢复后按当前证据重新判断。

| 对象 | 关键字段 | 保存与失效 |
|---|---|---|
| `WorkspaceMeta` | 原有 version、baseAppId、baseVersion、updatedAt、lastValidation，新增格式版本、固定 appId、类型、rev、来源指纹 | 保持旧字段可读。旧草稿首次载入核对清单与安装态，未能确定来源时只读待接管。不能由模型修改元数据。 |
| `WorkspaceTask` | taskId、draft、owner.assistant、owner.conversation、rev、digest | 本机私有记录，可恢复。不进入草稿、发布包或聊天正文。跨会话或换助手需显式接管。 |
| `Candidate` | candidateId、draftId、rev、appId、类型、版本、baseFingerprint、fileDigest、policyVersion、manifest 摘要 | 本机只读候选。摘要相同可复用内容。授权必须匹配全部身份。文件丢失后重新生成并校验。 |
| `RunEvidence` | runId、候选、runnerVersion、SDK 版本、环境标签、用例摘要、预期、实际、耗时、状态、截断 | 本机只存脱敏结果。用例或环境变化按分项失效。源码变化后旧确认失效，独立工具按上述规则重新核对依赖。 |
| `PendingDecision` | requestId、种类、请求来源、候选、资源范围、授权代次、过期时间、消费状态 | UI 宿主生成。持久化待处理事实，不落密钥、可重放许可或敏感原始值。进程重启尚未提交的决定重新确认。 |
| `OperationReceipt` | invocationId、请求指纹、目标修订、效果摘要、operationId、阶段 | 写前记录意图，完成后记录结果。发布结果还查正式事务标记。重复请求返回相同结果或状态未知，不盲目重试。 |

**并发和恢复约定**

- 调用标识由宿主组合会话、回合和稳定 toolCallId，缺失时在第一次分发前生成并关联调用记录。同标识异参数拒绝。不同调用 ID 的重试还需修订约束、草稿绑定、未决请求去重及单次授权。未确定是否生效的联网写操作返回 `OUTCOME_UNKNOWN`，不自动重发。
- 每个会话仅有一个活动草稿指针，可显式切换。每个已安装 appId 延续一个活动工作区的惯例。遇到人工作业时可选择接管或保留并停止本次编辑。跨会话引用先验证归属，不因能猜到 ID 就允许读取。
- 任务记录、工作日志、候选和报告位于 `noBackupFilesDir/extension-dev/`，分区保存，不存原始凭证。配置依据见 [Android Context](https://developer.android.com/reference/android/content/Context#getNoBackupFilesDir())。WebDAV 使用自定义打包规则，需要单独排除。工作区仍在现有位置。
- 中断、取消、工具轮次用尽、切换主助手都保留最后已提交的草稿。恢复时检查归属、修订、基础版本、运行器版本和正式安装记录。失效的证据标为过期，未完成的测试标为中断。未判明的发布进入对账。用户拒绝安装后可继续编辑。

### 编辑器中的草稿归属

编辑器标题下方显示绑定的助手和会话，点按可查看操作说明。切换活动草稿或关闭开发开关不会清除绑定。只查看、预览、单独校验或在没有修改时点击保存，也不会解除绑定。

- 绑定期间手动安装会返回 `REVIEW_REQUIRED`。可回到原会话完成测试并请求安装，或在编辑器修改内容并成功保存。自动保存同样生效。
- 原会话已删除时，点按编辑器顶部的“解除绑定”并确认，无需修改或删除草稿。原任务失去访问权，挂起的测试和安装请求失效，文件和修订不变。随后可重新校验并手动安装。
- 空标题仍是有效会话。会话查询失败时不提供解绑。会话恢复、草稿已转交或修订变化时，旧确认不能解除当前绑定。此入口仅供用户操作，`ext_dev` 不提供解绑指令。

## 4. 错误与 UI

- `write` 或 `patch` 修改 `manifest.json` 时，解码或身份检查失败会返回 `code=INVALID_MANIFEST`、`field` 和 `expected`。例如 `field=tools[0].permissions[0]`、`expected=a string` 表示第一个工具的第一项权限应是字符串。无法可靠定位字段时返回 `field=manifest.json`。本次没有写入，修正后可用原 `rev` 重试。
- 权限是字符串但超出白名单时，草稿仍会保存。`status=ok` 的回执用 `issues[]` 返回最多 5 个字段及其期望值，超出时标记 `truncated=true`。用回执的 `rev` 修正后再执行 `check`。
- `patch` 返回 `NO_UNIQUE_MATCH` 时，`reason=NO_MATCH` 表示未匹配，`MULTIPLE_MATCHES` 表示重复匹配。前者重新读取并保留空白，后者增加唯一上下文。两者均未写入。单次文本字段超过限制时对照 `utf8_bytes` 和 `max_utf8_bytes`，不能只数字符。
- 非法工具用例给出 `pointer`，如 `/args/suites/1/cases/0/expect/code`，对应第 2 组第 1 条。返回的 `allowed_codes` 来自实际校验器。Schema 拒绝发生在执行前，匹配 `INVALID_ARGUMENTS`。代码自己返回错误对象要断言对象内容。只有实际脚本异常才用 `EXECUTION_FAILED`。
- 新增通过组不能替代原失败。先查 `progress.first_failed_suite` 或翻页查 `status(draft).tests.failed_suites`，再用 `report(draft,run_id)` 查看原始失败。修复后以当前修订、原 `suite_id`、原工具和相同的页面模式重测。混合组的 `case_number` 从工具用例开始计数，`step_number` 从页面步骤开始计数。换断言仍须用户审阅，场景豁免不能代替修复失败。

| 返回状态或错误 | 处理方式 |
|---|---|
| `DENIED / NOT_AVAILABLE` | 无权时不返回目标信息、路径或敏感目录。停止该分支。 |
| `INVALID_ARGUMENTS / UNKNOWN_OP` | 返回字段名、短用法和必要示例，不执行副作用。字段类型不符（如 `rev` 传了字符串）另带固定 `reason` 说明期望形式，不回显原值。被拒调用保留可解析的原始参数，便于对照改正；只有解析不了的输入才置空。 |
| `REV_CONFLICT / BASE_CHANGED / TAKEOVER_REQUIRED` | 展示当前差异，人工决定接管、保留或基于新版本重做。 |
| `QUOTA_EXCEEDED / UNSAFE_RESOURCE` | 报出限额、已用量或不合规文件，保留原文件。 |
| `CHECK_FAILED / STALE_CANDIDATE / TEST_INCOMPLETE` | 给出缺失项和修复入口，禁止安装。 |
| `AWAITING_USER / DECLINED / EXPIRED` | 返回请求号和原因。结束当前等待，不自动重提，用户可主动继续。 |
| `RUNNER_UNAVAILABLE / TIMED_OUT / CANCELLED` | 释放资源，记录未完成项，不计通过。 |
| `OUTCOME_UNKNOWN / RECOVERY_REQUIRED` | 冻结相关副作用，提供查询和对账入口。禁止模型用重试代替恢复。 |

界面落点包括助手开发开关、聊天里的草稿与测试结果卡、用户试用页、宿主授权页和扩展中心的继续开发入口。结果卡只读当前任务状态，历史消息中旧卡不可重放。关联 `requestId` 和工具调用，不把待确认状态写成新聊天内容。用户在宿主界面完成操作后显示真实结果，可主动继续当前任务。

[ToolActivityInfo](../../app/src/main/java/me/rerere/rikkahub/data/ai/ToolActivityInfo.kt#L31) 仅提取已知操作名和安全短标识，[ToolActivityCopy](../../app/src/main/java/me/rerere/rikkahub/ui/components/chat/ToolActivityCopy.kt#L110) 负责本地化。继续使用真实 `TOOL_EXECUTING` 生命周期，返回待用户决定后结束此次工具事件。取消、异常与重入不会伪造等待、工具或测试通过事件。所有新增用户展示资源同步 `values`、`values-zh`、`values-zh-rTW`、`values-ja`、`values-ko-rKR`、`values-ru`。

## 5. 上下文成本和兼容性

- 按前阶段 `o200k_base` 静态样本，六个独立操作声明为 349 Token，单入口 CLI 为 104，单入口 JSON 为 107。六次参数分别为 139 和 174。该对照只统计样本文本，不能推断任务总成本、准确率或真实费用。单入口选择基于稳定注册、嵌套参数和校验可维护性。
- 已知操作允许直接执行。仅 `open`、新阶段和明确请求返回所需用法，优先短签名。`help` 可批量查相关操作。避免每轮回显完整目录、源码、日志和重复 Schema。宿主缓存不能替代模型可见的上下文。压缩、协议更新或字段错误时只补缺失部分。
- 单个工具声明目标不超过 150 个样本 Token，计数范围见[交付报告](delivery.md)。`read` 一次最多 8192 字节，`list` 每页最多 16 项，有下一页时返回 `cursor`。游标与任务、修订和查询条件关联。`report` 对实际值标注 `truncated`，每页最多 8 条，游标绑定运行 ID。
- [Google 适配器](../../ai/src/main/java/me/rerere/ai/provider/providers/GoogleProvider.kt#L443) 会移除 `enum` 等字段。[OpenAI 严格模式](https://developers.openai.com/api/docs/guides/function-calling) 限制开放对象。验证真实出站请求和回传结果，不能只查看 Kotlin 声明。某端点不能透传时，优先适配该端点单个入口的外层字段，不全局放宽其他工具，也不静默丢弃参数。
- [OpenAI](https://developers.openai.com/api/docs/guides/prompt-caching)、[Gemini](https://ai.google.dev/gemini-api/docs/caching) 的缓存与匹配前缀相关。[Anthropic](https://platform.claude.com/docs/en/build-with-claude/prompt-caching) 说明变更工具定义影响缓存层级。保持工具顺序与说明稳定，按供应商记录实际缓存数据，未提供的统计记为不可用。
