# 阶段 1　主助手扩展开发入口与安装恢复复测

[技术设计](README.md) · [实施计划](implementation-plan.md) · [阶段 0 证据](phase0-results.md)

**允许进入阶段 2A 的合成数据开发。普通构建仍不开放扩展开发。** 主助手的开关、来源判定、在途撤销、单入口分发和活动展示已接入。只读 `help` 在独立测试环境中可用。共用安装器的恢复修复已进入应用代码，适用于原有安装路径。

验证日期为 2026-12-18。基于 `2742ee89` 的本地工作区，沿用阶段 0 的测试修订。版本为 Evolia 4.9.0.2 Debug，设备为两台临时 ARM64 模拟器。未改 Gradle 配置、包名、版本、依赖或数据库结构。测试只使用合成样本和本地响应，未调用外部模型、使用现有密钥或接入用户业务数据。

## 一、可以复核的结果

| 验证 | API 28 | API 36 | 覆盖范围 |
|---|---:|---:|---|
| 默认 Debug 全部 Android 测试 | 45/45 | 45/45 | 已传入 `phase1Fixture=true`，每台均有 45 个成功状态，无跳过 |
| 加载阶段 0 主机测试的专项回放 | 26/26 | 26/26 | 生成循环 6、安装恢复 6、WebP 8、原协议回放 4、原安装矩阵 2 |
| 旧安装日志的 7 个中断点 | 7/7 | 7/7 | 使用正式恢复逻辑，每个点连续恢复两次。阶段 0 基线各为 3/7 |

默认 Debug 的 45 项与专项回放有重叠，不能相加计算独立用例数。JVM 全量执行 `:app:testDebugUnitTest` 和 `:ai:testDebugUnitTest`，分别为 **870/870**、**87/87**，均无跳过。其中 12 项专门覆盖开发入口、授权存储和协议，相关筛选集为 342/342。

应用和测试 APK 均构建成功。检查了默认 ARM64 应用和测试 APK 的 DEX 与清单，均不含阶段 0 探针包或 `IsolatedProbeService`。六个语言目录逐项核对了 8 个新增资源键。首次跑完整设备集时，两台都只有 [ExampleInstrumentedTest](../../app/src/androidTest/java/me/rerere/rikkahub/ExampleInstrumentedTest.kt) 失败。原断言用源码命名空间比较运行包名，已改为核对当前变体生成的 `BuildConfig.APPLICATION_ID`。

## 二、开发入口的权限与协议

- **授权**　[DevAccessStore](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevAccessStore.kt) 将本机授权绑定唯一主助手。具备运行条件时使用 `noBackupFilesDir` 下的独立 Preferences DataStore。当前 `runtimeVerified=false`，普通设置页隐藏开关，模型无法自行开启。JVM 测试用独立文件验证重启、换主助手、撤销与过期 UI 回调。
- **来源**　[ChatVM](../../app/src/main/java/me/rerere/rikkahub/ui/pages/chat/ChatVM.kt) 的用户发送入口传入 `USER_CHAT`。[ChatService](../../app/src/main/java/me/rerere/rikkahub/service/ChatService.kt) 在消息合并等待前记录授权代次。仅凭 `NORMAL` 不能判断来源。主助手之外、临时会话、通话、定时任务、回调、重生成、未知来源、会话归属不明或模型无工具能力均被拒绝。`USER_EXPLICIT_RESUME` 只保留来源定义，尚无继续按钮。
- **注入与撤销**　[GenerationHandler](../../app/src/main/java/me/rerere/rikkahub/data/ai/GenerationHandler.kt) 在每次 Provider 请求和重试时检查资格。[分发器](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevTools.kt) 在执行前再次检查，拒绝迟到请求并配对返回 `DENIED`。关后重开只对新请求生效，不清除历史结果。`FORCE_FINAL` 保持无工具。保留名称 `ext_dev`，过滤同名工具、同名自定义声明和指向该名称的工具选择配置。
- **协议**　[DevOperationCatalog](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevOperationCatalog.kt) 仅发布 `help`。示例可直接获取协议和用法，日常请求不注入长篇说明。

```json
{"op":"help","args":{"topics":["protocol","help"],"api_version":1}}
```

`topic` 和 `topics` 二选一。当前只接受上述两个主题，版本可省略。分发器在通用参数修复前检查输入，拒绝未知操作、额外字段、重复键、错误类型和无效组合。当前只读输入限制为 16,384 个 UTF-16 代码单元和 16 层嵌套。该限制需在文件写入阶段重新评估。动作通过校验并实际执行时才产生 `TOOL_EXECUTING`，活动参数限 `help`。关闭、拦截和参数错误不会伪造成功活动。

## 三、回放发现及边界

[生成循环测试](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/development/ExtensionDevGenerationTest.kt) 运行实际 `GenerationHandler` 和 Provider 序列化、解析逻辑，用 OkHttp 拦截器捕获请求并直接返回固定响应。测试向这一轮传入合成身份，不改变应用级开关。

| 观察 | 修复与验证 |
|---|---|
| Google 适配器在当前样本中给出空调用 ID，阶段 0 只检查了参数 | 流式拼接结束后，仅为本次 Google 响应中缺 ID 的 `ext_dev` 调用生成宿主 ID。保留签名、已知 ID 和历史消息，发回 Google 时仍按名称配对 |
| 四种适配器在工具列表序列化后合并自定义请求体 | Chat Completions、Responses、Claude、Google 都回放了同名覆盖，核对无权时的出站列表和返回的拒绝结果。单测另外检查混合声明保留其他工具 |
| 请求已经发出后关闭再开启 | Chat Completions 的流式和非流式都验证了前一条合法结果仍在，迟到调用被拒绝，下一次请求移除入口。模拟网络失败重试也会重新检查授权 |

回放用同名占位声明检查 `sandbox_command`、`call_mcp_tool` 和 `call_extension_tool` 的顺序及保留情况。真实 MCP 服务、真实模型调用准确率、Token 节省、设置页点击至发送的整条交互链尚未测量。参数严格检查从适配器交付的 `ToolCall.arguments` 开始。若上游已把 JSON 对象解析为键值映射，重复键可能已丢失，未来开放写操作前需逐适配器复核原始输入边界。

## 四、提前处理阶段 5A 的安装恢复

[安装器](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt) 在第一次移动前持久化备份意图，在同一 Room 事务中写注册信息、版本和 `DATABASE_COMMITTED`。启动、更新失败和提交失败共用[恢复判定](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionRules.kt)。兼容旧版本漏记备份路径、数据库已提交而日志仍为 `FILES_SWITCHED` 的情况。

| 阶段 0 旧日志中断点 | 期望版本 | 两台复测 |
|---|---|---|
| 暂存完成、旧目录移走、备份路径补记、新目录移入、记录文件切换 | 1.0.0 | 均保留或恢复旧版本 |
| 数据库提交、记录提交标记 | 1.0.1 | 均保留已提交版本 |

[原矩阵](../../tools/extension-phase0/androidTest/InstallRecoveryTest.kt) 逐步构造持久化状态，关闭重开独立 Room 数据库，核对目录、注册表、Mini App 最新版本、合成数据行和日志清理。表格取 `candidate=false` 的真实恢复结果。`candidate=true` 为阶段 0 的对照路径，未用来替代正式断言。

[新增设备测试](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionInstallRecoveryRegressionTest.kt) 在测试库用触发器检查备份意图并主动中止提交标记写入，核对版本记录与文件回滚，再验证重试安装。另覆盖恢复再次中断、首次安装未提交、备份缺失、备份损坏和日志路径冲突。证据不足时保留日志与文件，阻止对同一扩展继续安装或卸载，[注册快照](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionRegistry.kt) 排除未完成操作。

该验证模拟持久化边界和真实事务回滚，未覆盖物理断电、容量耗尽、运行中旧句柄撤销以及人工修复入口。没有实施数据迁移、丢弃旧数据、清除重装、完整候选核验和权限清理。

## 五、复测

在已配置项目 Android 工具链和离线依赖的仓库根目录运行。设备命令适用于专用、无用户数据的 ARM64 模拟器。先用 `adb devices` 确认序列号，分别运行 API 28 与 36。`phase1Fixture` 只让设备测试使用合成授权。

```sh
sh gradlew --offline :app:assembleDebug :app:assembleDebugAndroidTest \
  :app:testDebugUnitTest --rerun :ai:testDebugUnitTest --rerun --continue

runner=ailand.lastchat.rikkafork.cocolal.debug.test/androidx.test.runner.AndroidJUnitRunner
for serial in emulator-5582 emulator-5584; do
  adb -s "$serial" install -r -t app/build/outputs/apk/debug/*_arm64-v8a-debug.apk
  adb -s "$serial" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
  adb -s "$serial" shell am instrument -w -r -e phase1Fixture true "$runner"
done
```

如需重放旧日志七个中断点，再显式加载阶段 0 主机测试。省略 `phase0Runtime`。下列命令沿用上一段的 `runner` 和已安装的正常应用。

```sh
sh gradlew --offline -I tools/extension-phase0/probe.init.gradle :app:assembleDebugAndroidTest
cases=me.rerere.rikkahub.data.extensions.development.ExtensionDevGenerationTest
cases=$cases,me.rerere.rikkahub.data.ai.tools.WebpImportInstrumentedTest
cases=$cases,me.rerere.rikkahub.data.extensions.ExtensionInstallRecoveryRegressionTest
cases=$cases,me.rerere.rikkahub.phase0.InstallRecoveryTest,me.rerere.rikkahub.phase0.ProtocolReplayTest
for serial in emulator-5582 emulator-5584; do
  adb -s "$serial" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
  adb -s "$serial" shell am instrument -w -r -e phase1Fixture true -e class "$cases" "$runner"
done
sh gradlew --offline :app:assembleDebugAndroidTest
```

核对 `OK (45 tests)`、`OK (26 tests)`、逐例 `INSTRUMENTATION_STATUS_CODE: 0` 和七条 `candidate=false … ok=true`。测试进程退出码不能单独证明断言通过。

**下一阶段**　先在合成数据下做旧草稿兼容、工作区归属、修订互斥和脏编辑保护。沿用[阶段 0 的开放限制](phase0-results.md)，在 Python 独立初始化和 WebView 跨运行隔离、清理通过验证前，真实会话仍不开启开发入口。
