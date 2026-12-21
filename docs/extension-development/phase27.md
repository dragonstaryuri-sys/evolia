# 阶段 27　扩展开发的分文件写入、批量自测和重启续做

2026-12-20 · 基于 `88ed825f` 的本地 Debug 版 · Android 16 API 36 arm64 模拟器

**固定记账升级用例可以在 11 次操作到达待审，原路径需要 16 次。** 两条路径执行相同五组测试，均要求用户分别决定四项豁免。宿主重启后可以从同一会话取回普通用例，在新候选上重新执行。继续保留 Debug 开关，真实模型能否稳定用好这些能力仍待验证。

## 从上次试跑确定改动

[阶段 20–26 记录](autonomy-results.md)中的 DeepSeek Flash 试跑共 201 次请求和 2,704,330 Token。日期工具经测试者审阅后安装，两个记账任务未交付。阶段 27 没有新增付费请求。已用 [measure-autonomy.py](../../tools/extension-runtime/measure-autonomy.py) 复算首次基线和上轮试跑，聚合输出与归档逐字节一致。

| 原停点 | 这次的修改 | 边界 |
|---|---|---|
| C1 单页正文超长，转入反复修补 | Agent 创建默认 Mini App 时返回实际清单，入口已加载 CSS 与延迟脚本，JS 可直接在 `#app` 下渲染。长文本可逐片追加 | 单片上限仍为 8,192 UTF-8 字节。每次用返回的 rev，禁止追加清单、二进制或缺失文件。手工模板、显式模板及存量安装不变 |
| C2 失败用例和运行 ID 易混淆 | 新测试省略 `suite_id`，改正失败套件才用该 ID。对 `rerunnable=true` 的原始普通运行可用其 `run_id` 作为 `rerun_id` | 只用于重新执行。更改输入或预期时仍需用户审阅。旧报告不会直接恢复 PASS |
| C3 多组测试挤占轮次，漏报例外 | 同一次 `test` 最多串行六组，汇总上限为 48 步、24 个工具用例。提前检查引用，再逐组校验和执行。当前回执直接返回进度、必测缺口和适用时的条件提议 | 一组页面和一个工具用例可共享临时数据，其他组独立。测试中断可能已产生部分真实证据，重新查 `status`。不自动退役失败用例或批准例外 |
| 待审或轮次耗尽后难以恢复 | 同回合拦截仅提示已确认草稿的 `status` 查询。批量失败进入按组保留的上下文。待审时拒绝批量或历史复测 | 原始完整单组重测继续使旧审阅失效。无后台自动续发，不增加 16 轮上限 |
| 重启后测试计划丢失 | 开发授权代次与开关同事务保存。当前会话带回旧工具回执后，返回可复测项 | 未加载历史、已接管、已撤销、原报告被淘汰或摘要不符时须重新提供用例。用户关闭再开启后不恢复旧授权 |

批量计划使用原生 `ext_dev` 的同一入口。以下示例省略外层调用 ID，使用合成参数，草稿 ID、修订、工具名和预期要与实际候选相符。

```json
{"op":"test","args":{"draft":"d1","rev":5,"suites":[
  {"tool_id":"total","cases":[{"input":{"category":"A"},"expect":{"equals":0}},{"input":{},"expect":{"code":"INVALID_ARGUMENTS"}}]},
  {"steps":[{"action":"click","selector":"#save"},{"action":"assert","selector":"#state","equals":"saved"}],"tool_id":"total","cases":[{"input":{"category":"A"},"expect":{"equals":7}}]}
]}}
```

## 证据和权限

[DevTestPlans.kt](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevTestPlans.kt) 在当前会话最近 256 条消息中查找正常可见的工具回执。只接受同草稿的原始普通测试，重新检查参数结构。批量场景按运行 ID 找到对应的原始组。找不到就要求提交完整新用例。不会从用户文本、另一会话或先前的复测回执恢复输入。

[WorkspaceService.kt](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceService.kt) 在工作区锁内核对设备本地带密钥摘要。摘要绑定草稿、任务、助手、会话、授权代次、运行 ID、套件及输入指纹。每次重新执行必须持有当前修订的有效检查，结束时复核候选。归档只新增摘要和原运行引用，不另存原始用例。原来的聊天历史仍按既有规则保存工具调用。声明网络权限的包、携带模拟网络响应的用例、使用真实数据或凭证的试跑均排除在批量和历史复测之外。

[DevAccessStore.kt](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevAccessStore.kt) 原来在进程重建时恢复开关，却将代次从 2 重置到 1。JVM 重建偏好存储和模拟器强停后都复现了同一断言失败。改为在开发开关所属的 noBackup 偏好保存代次，主助手一致且授权未撤销时才恢复。旧格式首次绑定时补入代次。Python 网络权限不启用此选项。没有新增数据库表、依赖或构建变更。

## 回归如何解读

- [工作区和复测单测](../../app/src/test/java/me/rerere/rikkahub/data/extensions/development/DevTestPlansTest.kt) 覆盖错误 ID、跳过上下文、伪造输入、外部会话、切换授权、失效修订、待审、超额和含敏感字段的计划。第二组工具 ID 无效时，第一组的脚本也未启动。同一调用重试不重复追加文件或启动新执行。
- [WebView 与 QuickJS](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageEngineTest.kt) 用超过 8 KiB 的两段脚本创建四月和五月三条合成记录。五月结余为 38，页面重载仍为 38，按宿主 ID 删除支出后重载为 50，剩两条，随后提出预览。未验证完整记账 UI、实际用户预览、深色和窄屏适配。
- 同一文件中的两条升级路径各用 4 次发现和读取、4 次写入、1 次检查。原路径再用 5 次测试、1 次状态和 1 次申请。新路径只用 1 次批量测试和 1 次申请。五个运行 ID 各自独立，三组工具和两组混合测试全部执行。都停在待审，保留新增工具共享读取和三个工具异常路径的四项逐条确认，安装清单未改变。固定脚本只测新增、计数和分类求和，未覆盖完整日期范围查询和真实升级。
- [跨进程交付回放](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/development/ExtensionDeliveryLoopTest.kt) 的首进程保存合成温度工具的对话和草稿。第二进程重载原会话，先确认旧通过状态失效，再改稿、检查、复测、审阅、安装、调用和导出。跨进程交接文件只传路由、授权代次和旧运行标识，不传测试正文。此用例与 DeepSeek 日期题分别计分。

## 构建、开销与复测

最终构建使用 `:app:assembleDebug`、`:app:assembleDebugAndroidTest`、`:app:testDebugUnitTest` 和 `:ai:testDebugUnitTest`。app 1,011 项、ai 87 项，错误、失败、跳过均为零。模拟器上共 50 次测试执行通过，包括协议和交付回放 11 次、追加待审调用的交付变体 1 次、Android 组件回归 36 次，以及跨进程交付的两次启动。变体与多次启动按执行次数计，不作 50 个独立场景解释。

[measure-replay.py](../../tools/extension-runtime/measure-replay.py) 以 o200k_base 估算同一合成工具交付脚本的开销。两版均有 19 次请求、15 次工具调用、0 次帮助查询。各次使用随机标识，数值包含标识差异。下表的工具历史累计值统计每个请求实际携带的工具回执，包含重复发送的历史。各列不能相加作为总账单。

| 构建 | Chat / Responses / Claude / Google 声明 | 全部调用参数 | 单次回执累计 | 各请求所带工具历史累计 |
|---|---|---:|---:|---:|
| 阶段 26 最终回放 | 132 / 129 / 126 / 125 | 871 | 2,139 | 26,988 |
| 阶段 27 精简前 | 143 / 140 / 137 / 136 | 886 | 2,675 | 33,947 |
| 阶段 27 最终回放 | 140 / 137 / 134 / 133 | 926 | 2,249 | 28,279 |

精简时去掉了重复的运行 ID、已打开草稿的重复引导、无缺口时重复携带候选 ID 的完整申请。完整测试帮助共用一份步骤与用例定义。最终固定回放的工具历史比阶段 26 多 1,291 个估算 Token。批量路径另做操作数对照，不能用它推断真实模型在其他任务上会节省 Token。

在已装 Debug 主包和测试包的空白专用模拟器上，跨进程变体必须按顺序完整执行。第一步会保留合成会话、开发开关和草稿供第二步加载。中断时应重置该临时模拟器，禁止使用日常设备。

```sh
pkg=ailand.lastchat.rikkafork.cocolal.debug
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
testClass=me.rerere.rikkahub.data.extensions.development.ExtensionDeliveryLoopTest
adb shell am instrument -w -e deliveryFixture true -e restartPhase save -e class "$testClass" "$runner"
adb shell am force-stop "$pkg"
adb shell am instrument -w -e deliveryFixture true -e restartPhase resume -e class "$testClass" "$runner"
```

交付包为 arm64-v8a Debug 4.9.0.2，versionCode 44，v2 签名验证通过。APK 与本次模拟器安装文件的 SHA-256 一致。

```text
df6fede4373f6b0df4cb3e8d883e767f8677d8d1c0a9964d950707cf17b9880a
```

## 仍待判断

保持[原验收口径](flash-autonomy-review.md#52-再做受控真实模型对照)。同一最终构建下分别判断三题能否在无技术提示时独立完成，业务结果单独验证，不把待审记成交付。上轮每题只有一次试跑，不能与本轮本地回放合并计算成功率。每题至少 4/5 是推广建议门槛，当前没有达到门槛的证据。后续真实对照应明确新增累计费用或 Token 上限，分别记录每次实际账单用量、未命中输入、轮次、用户决定和失败原因。未执行真机、真实流式、旧安装数据的真实模型跨版本升级或 Release 验收。
