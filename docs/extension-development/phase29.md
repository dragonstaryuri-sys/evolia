# 阶段 29　聊天发送、自测纠错与安装恢复

2026-12-21 · 本地分支基于 `88ed825f` · Android 16 API 36 arm64 专用模拟器

**修复了一次发送可能触发两次生成的问题。** 另有两项与自主开发直接相关的改动。自测找错工具时，宿主在启动前指出出错字段并保留原有待审申请。安装申请缺少测试证据时，宿主尽可能在同一回执中给出当前候选还缺哪些证据。审批和例外确认仍由用户决定。

本轮只使用合成数据和本地固定响应。真实模型上次经普通续做交付 1/3，首次发送均未独立到达申请或预览。参见[阶段 20–26](autonomy-results.md)。本轮没有产生新的模型请求费用，也没有测得新版的真实自主交付率。

## 聊天界面发现的重复生成

[聊天界面测试](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/development/ExtensionDeliveryLoopTest.kt)两次在第 13、17 个固定响应后发现已完成的回复被标记为中断。测试没有发出停止指令。临时诊断记录到一次发送后，第一个任务被取消，第二个任务完成。

[ChatService.sendMessage](../../app/src/main/java/me/rerere/rikkahub/service/ChatService.kt) 已在 `answer=true` 时启动生成。原 [ChatVM](../../app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt) 在更新消息列表后又调用了一次生成。后者会取消前者，取消处理有机会误标已经完成的回复。[TemporaryChatVM](../../app/src/main/java/me/rerere/rikkahub/ui/pages/chat/TemporaryChatVM.kt) 也存在这两处调用。此前直接调用 ChatService 的测试绕过了这一层，不能用本次发现解释此前的 Token 总量，也无法推算节省的费用。

现在文字发送只由服务层按 `answer` 触发一次。明确静默发送保持静默。同一会话若有新发语音正在转写，后续文字先入列，最后一条语音处理正常收尾后统一回复。[PendingVoiceReplies](../../app/src/main/java/me/rerere/rikkahub/ui/pages/chat/PendingVoiceReplies.kt) 按会话跟踪新发语音，取消或抛错时清理登记。历史语音重转不参与等待。保持原有发送防重、历史窗口恢复以及临时会话禁止开发的规则。语音合并、异常清理和跨会话行为有单元测试，未做真实语音识别或临时聊天界面端到端测试。

[测试驱动](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/development/DeliveryChatUi.kt) 在普通聊天页操作实际输入框、发送按钮和审阅对话框。测试替换模型响应并使用合成助手，结束时恢复服务。测试每次输入前刷新无障碍节点，确认输入框内容与本轮要求一致，避免把旧节点当成已输入的新消息。

| 发送 | 操作与核对 | 累计固定响应 |
|---|---|---:|
| 1 | 创建温度转换工具并自测有效、缺失和不可能的温度 | 6 |
| 2 | 改成保留一位小数，复测后申请安装。在界面勾选助手并确认安装 | 13 |
| 3 | 核实安装后调用正式网关，12.34 °C 得到 54.2 °F。申请导出后在界面取消 | 17 |
| 4 | 核对导出结果为 `declined` | 19 |

最终界面回放连续 3 次通过，分别耗时 15.600、15.555、15.624 秒。12 次发送每次均观察到 1 个活动生成任务，任务正常结束，用户消息按顺序各出现一次，未出现异常中断标志。一次生成可以包含多次模型请求。这里测的是任务调度与真实界面操作，不能把 12 次发送计作模型自主开发成功 12 次。

## 自测失败与安装申请

| 复现 | 修复 | 回归断言 |
|---|---|---|
| 混合自测引用不存在的工具，页面已执行一次。单组错填目标会使已有审阅失效，批量缺少出错字段 | [WorkspaceService](../../app/src/main/java/me/rerere/rikkahub/data/extensions/WorkspaceService.kt) 在工作区锁内检查清单工具、页面和测试引用。有效的单组重测取得候选租约后才撤下旧审阅 | 修复前 7 项中 3 项失败。修复后错误目标不会启动页面或撤下申请。预检失败能定位时返回 `field` 或 `suite_number` 与 `suite_field`，并标记 `started=false`。执行中断仍须查报告 |
| `request_install` 返回 `TEST_REQUIRED` 时缺少当前证据，容易重复提交相同请求 | [ExtensionDevTools](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevTools.kt) 在拒绝后复核授权、归属、修订与候选。匹配时附上只读 `progress`，无法确认时仍返回拒绝并引导查询 | 新增反例在修复前失败。修复后覆盖基本证据不足、不适用项、待审、拒绝和其他会话。宿主不会代替用户批准、豁免或重提 |

[业务回放](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionBusinessFlowTest.kt)沿用[阶段 28](phase28.md)的合成页面与代码。在 412 CSS 像素浅色和 320 CSS 像素深色两种配置下，各运行一次创建与强停重启后的升级。脚本在工具入口指定操作并模拟审阅决定，和上面的聊天界面测试分开计数。

- **C1 记账页面**　安装、增删、跨月汇总、宽度检查通过。强停重启后，原有三笔记录的宿主 ID 和全部业务字段一致。
- **C2 日期工具**　在有待审申请时故意填错 `tool_id`。回执准确定位字段，测试未启动，原申请仍可审阅。安装后四项日期检查全部通过。
- **C3 原地升级**　在五组基础测试通过后，故意遗漏三个工具的异常用例和新增工具的共享读取证明。首次申请被拒，回执指出四项缺口，没有创建待审申请，版本仍为 1.0.0，原数据不变。
- **C3 补测**　脚本批量补充三条预期异常，每组均执行 1 条、匹配 1 条。仅含异常的组保留 `NOT_RUN`，避免冒充新增的正常路径。只写工具不适用共享读取，测试者仅对 `tool:add:shared` 这一项作了明确确认。升级至 1.0.1 后核对原三笔记录，验证聊天写页面读、页面写聊天读、含首尾日期的查询和分类支出。餐饮 47.5、交通 20，合计 67.5。

从发现目标到提交有效升级申请，含被拒申请及一次补测共 13 次 `ext_dev` 操作。计数不含批准后的查询，也不代表模型请求数。纠错路径由测试提供，尚无证据证明 DeepSeek 会自行选择同样的补测和豁免。

## 复现方法

使用已安装配套主包和测试包的空白专用模拟器。测试会替换运行中的助手配置、创建应用并写入合成记录，不应在日常使用的设备上操作。两组测试分别从空白快照开始。第二组创建和升级之间只强停，不清除数据。

```sh
pkg=ailand.lastchat.rikkafork.cocolal.debug
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
base=me.rerere.rikkahub.data.extensions

# 第一组，普通聊天输入、安装与取消导出
adb shell am instrument -w -e deliveryFixture true -e deliveryUi true \
    -e class "$base.development.ExtensionDeliveryLoopTest" "$runner"

# 第二组，独立空白快照，常规宽度浅色，批量自测与安装纠错
for phase in create upgrade; do
    adb shell am force-stop "$pkg"
    adb shell am instrument -w -e businessFixture "$phase" -e exerciseRecovery true \
        -e expectedViewport "'[412,false]'" -e class "$base.ExtensionBusinessFlowTest" "$runner"
done
```

窄屏深色配置和无故障的逐组与批量对照见[阶段 28 复现方法](phase28.md#复现)。每次仪器测试须核对输出中的 `OK` 和业务断言。跨进程聊天恢复使用第一组命令，去掉 `deliveryUi` 参数，两次分别设置 `-e restartPhase save` 和 `-e restartPhase resume`，两次之间强停应用。

## 最终复核

| 范围 | 结果 |
|---|---|
| Debug 单元测试 | 应用模块 1,018 项、AI 模块 87 项，共 1,105 项。失败、错误、跳过均为 0 |
| 模拟器 | 67 次通过，含参数变体和重复运行。聊天界面 3 次，业务纠错 4 次，常规业务对照 8 次，跨进程聊天保存和恢复 2 次，协议与交付回放 11 次，同一响应中待审后续写入拦截 1 次，工作区、运行时、权限、迁移和重导入等 38 次 |
| 正常升级 | 两种视口下逐组自测均需 15 次开发操作，批量自测均需 11 次。均执行相同的五组测试，保留三条原记录并通过升级后的双向读写与汇总检查 |
| 计量范围 | 用 [measure-business-tests.py](../../tools/extension-runtime/measure-business-tests.py) 以 `o200k_base` 估算两组正常升级的自测参数与回执。逐组共 5,721，批量共 2,823，减少约 50.7%。不含上下文重发、模型输出、缓存或失败修复。不能换算成 DeepSeek 的账单降幅 |
| 构建与交付 | 主包和测试包构建成功。主包为 arm64-v8a Debug 4.9.0.2，版本码 44，v2 签名通过。构建源码与工作区一致，六个语言目录的九项资源占位符一致。六份业务素材仅进入测试包。两个 APK 均未检出临时模型驱动或诊断探针 |

主包与模拟器已安装文件的 SHA-256 均为 `0a57b9d42c9f273e986f7c2d84ac3bb1f4c8a25804d1ffe01b2c2fdd3368ecfa`。本轮没有修改构建配置、版本、签名或数据库结构。未向远程分支提交，未做真机或 Release 验收。

**推广决定仍待真实对照。** 按[真实模型验收方法](flash-autonomy-review.md#52-再做受控真实模型对照)固定构建、模型、初始数据、费用和停止上限。先核对模型能否根据缺口自主补测，单列无技术提示完成数、审批、成本和预算中断。单轮三题不能证明达到每题至少 4/5 的建议推广门槛。
