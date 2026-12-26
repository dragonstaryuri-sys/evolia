# 阶段 0 技术可行性验证

[技术设计](README.md) · [实施计划](implementation-plan.md) · [四种请求样本](phase0-samples.json) · [复测脚本](../../tools/extension-phase0/run-device.sh)

**结论**　保留 `ext_dev(op, args)`。阶段 1 可以在内部实现入口、权限和协议测试。现阶段保持 `developmentRuntimeReady=false`，不向真实会话开放开发工具。独立身份启动 Python、页面跨运行隔离和现有安装恢复均未达到开放条件。

2026-12-18，基线 `2742ee89`，分支 `codex/extension-phase0`，Evolia 4.9.0.2 Debug。所有输入均为合成样本。测试未使用用户模型密钥、真实业务数据或外部模型服务。没有修改生产代码、构建文件、依赖、版本、数据库结构或正式清单。

| 工作项 | 实测 | 对下一阶段的影响 |
|---|---|---|
| 0A　回归基线 | 修订前 326/328，修订后 328/328。默认测试包可构建，WebP 两台设备各 8/8 | 以修订后的筛选集作为回归基线 |
| 0B　协议 | 两台设备分别回放四种适配器，每种六轮，参数与历史一致 | 无需为这组样本改变适配器。真实模型效果尚未测量 |
| 0C　独立执行 | QuickJS 可启动、超时回收并重新运行。Chaquopy 初始化失败。两种 WebView 均有阻断项 | 在隔离条件满足前，阶段 1–2 只做内部开发和合成数据验证 |
| 0D　安装恢复 | 两台设备均有 4/7 个中断点不一致。仅在测试里改变写入和恢复顺序后各 7/7 | 建议提前处理现有更新恢复缺陷。正式安装器尚未修复 |

## 0A　校准旧测试

保留[原始基线及筛选命令](architecture-review.md#5-设计评审时的原始基线)。同一组 18 份 XML 覆盖 `:ai` 15 项和 `:app` 313 项，最终零失败、零跳过。没有执行全仓所有测试。

- [路径语义](../../app/src/test/java/me/rerere/rikkahub/data/ai/tools/sandbox/SandboxPathSecurityTest.kt)　前导斜杠映射到虚拟根。现在同时断言精确映射、根目录包含关系和外部目标不相等，保留盘符及 UNC 拒绝检查。
- [文本白名单](../../app/src/test/java/me/rerere/rikkahub/data/sandboxfile/SandboxFileRulesTest.kt)　按当前实现确认 Python、JSON 可编辑，PNG、ZIP 仍不可编辑。
- [设备测试](../../app/src/androidTest/java/me/rerere/rikkahub/data/ai/tools/WebpImportInstrumentedTest.kt)　旧测试引用已移除的 `convertedRelativePath`。按实际行为检查原样导入、显式 `sandbox_command convert`、Pillow 读取、重名和失败处理。每次使用独立临时目录。

构建期间另遇到两份同名类的 KSP 输出。逐字节比对一致后，将生成目录中的 `MiniAppVersionDAO_Impl 2.kt` 移至本地报告目录留存，未改 DAO 源文件。最终默认应用清单包含 `EvoliaApp`，默认 arm64 Debug APK 和测试 APK 的 DEX 均不含 `me.rerere.rikkahub.phase0`。

## 0B　单入口协议回放

[回放夹具](../../tools/extension-phase0/androidTest/ProtocolReplayTest.kt) 在 OkHttp 发出网络请求之前截获请求体并返回固定响应。实际调用四个适配器的非流式 `generateText`。依次检查出站名称、描述、完整 Schema、响应解析后的调用对象、下一轮的历史参数和结果标记。

| 适配器 | 出站定义所在字段 | 原始调用参数 |
|---|---|---|
| OpenAI Chat Completions | `tools[].function.parameters` | `function.arguments`，JSON 字符串 |
| OpenAI Responses | `tools[].parameters` | `function_call.arguments`，JSON 字符串 |
| Claude | `tools[].input_schema` | `tool_use.input`，对象 |
| Google | `tools[].functionDeclarations[].parameters` | `functionCall.args`，对象 |

每种适配器回放 `open → write → check → test`。样本含中文、引号、换行、修订号、嵌套数组、小数和空对象。再发送缺 `content` 和缺 `args` 的两次 `write`。两项缺失保持原样，夹具调用现有 `JsonSchemaValidator` 拒绝。两台设备全部 24 对记录逐项相等。[样本文件](phase0-samples.json) 保存第四轮，含前三轮历史、原始模拟响应和解析结果。

通过范围限于本地序列化和解析。未调用真实写入、`GenerationHandler` 参数修复或完整开发分发器，未验证流式增量、端点对开放对象 Schema 的接受度、模型选参、Token 或 CLI 对照。真实端点仍按授权单独验证。

## 0C　Android 执行与资料隔离

两台独立 arm64-v8a 模拟器分别运行 Android 9 和 Android 16。仅 `-I tools/extension-phase0/probe.init.gradle -Pphase0Runtime=true` 启用[临时清单](../../tools/extension-phase0/AndroidManifest.xml)。用最小 Application 跳过 [EvoliaApp 的无条件初始化](../../app/src/main/java/me/rerere/rikkahub/EvoliaApp.kt#L56)。接入生产时仍要在初始化 Koin、Python、数据库及调度任务之前区分进程。

| 最终复跑观测 | API 28 | API 36 |
|---|---:|---:|
| WebView | 66.0.3359.158 | 133.0.6943.137 |
| 宿主 UID → 忙任务 UID → 重启 UID | 10073 → 99009 → 99010 | 10213 → 99077 → 99078 |
| 首次绑定至 JS 开始回调 | 934 ms | 340 ms |
| JS 开始后 350 ms 请求终止，至 Binder 死亡的总耗时 | 354 ms | 357 ms |
| 忙任务 PID → 新 PID | 3571 → 3589 | 9003 → 9018 |
| 新进程 JS 探针前后 PSS，KiB | 80070 → 81376 | 82255 → 83644 |
| 宿主 Python 文件与绘图耗时 | 413 ms | 530 ms |
| 宿主 Python 前后 PSS，KiB | 197026 → 269016 | 203969 → 288083 |
| 首次页面探针前后宿主 PSS，KiB | 197228 → 221979 | 204219 → 256334 |

以上是一次复跑的 `Debug.getPss()` 和单调时钟读数。页面路径不同，未计入全部渲染进程，不能据此推断真机峰值、耗时分布或长期资源泄漏。

### QuickJS 与 Python

[固定任务服务](../../tools/extension-phase0/debug/IsolatedProbeService.kt) 仅接收测试编号，独立 UID、禁止外部绑定。[控制端](../../tools/extension-phase0/runtimeTest/RuntimeTest.kt) 等待 JS 内回调，再让固定任务执行最长约 4 秒的忙循环。达到时限后经 Binder 通知隔离服务主线程终止自身，观察旧 Binder 死亡并重新绑定，新进程计算 `6 * 7` 得到 42。已证明工作线程忙、控制线程仍可响应时可以回收，尚未覆盖整个进程失去响应、内存耗尽或并发取消。

两端宿主均可运行仓库 `executor.execute`，读写合成 UTF-8 文本，生成 830 × 619、28443 字节的 PNG。两端隔离进程在 `AndroidPlatform.<init> → ContextImpl.getSharedPreferences` 失败。API 28 提示 `UserManager` 为空，API 36 明确抛出 `IllegalStateException`。解释器未完成初始化，隔离态的文件及绘图均未执行。

**建议**　保留 QuickJS 短生命周期服务方向。下一轮优先评估独立应用身份的 Python 执行组件，利用其自有存储初始化解释器，仅通过受限通道交换任务副本和结果。代价包括独立安装、版本匹配、调用方认证和数据回收。该备选尚未实现。继续保留现有 Python 功能，禁止自动切回宿主运行草稿。

### WebView 对照

[页面探针](../../tools/extension-phase0/runtimeTest/WebRuntimeTest.kt) 使用本地拦截 HTML、仓库 `evolia-sdk.js` 和固定的原生回复，禁用网络。每份资料指定独立随机名称，核对实际名称。按 A、B、A 顺序加载同一来源，记录 `localStorage` 中的标记。`empty` 表示空，`self` 表示当前资料的标记，`foreign` 表示其他标记。

- API 28 的 WebView 66 能执行基础页面脚本。`MULTI_PROFILE`、`DOCUMENT_START_SCRIPT`、`WEB_MESSAGE_LISTENER` 均不可用。该组合不支持自动页面验证，按实际 WebView 能力判断。
- API 36 的 WebView 133 三项均可用。首次 A/B/A 为 `empty, empty, self`。真实 SDK 能收发受限桥消息，另一个来源未获得桥。`destroy()` 后立即删除已用资料报 `Cannot delete in-use profile`。

| API 36 对照 | 观测 | 判定 |
|---|---|---|
| 全新数据目录，快速结束测试进程，再在同一目录中创建两个新名称 | 第二轮 A/B/A 为 `foreign, foreign, self`。三组独立目录和最终脚本复跑均复现。四个待清理名称均不可枚举 | 仅凭随机资料名无法保证跨运行隔离 |
| 同样快速退出，每次运行改用独立 HTTPS 来源 | 两轮均为 `empty, empty, self`，两轮 SDK 均可用。待清理的四个名称仍不可枚举 | 可继续验证独立来源，尚未证明清除成功 |
| 首次页面完成后保留进程 12 秒，再启动清理进程 | 能枚举并删除两份资料 | 结果与退出时机有关。具体落盘机制待查，12 秒仅是实验变量 |

这里观察到的是专用测试目录中的合成标记。不能据此断定所有 WebView、存储类型或正式应用都有相同行为。建议下一轮以每次运行独立来源和可核实销毁的临时数据目录为基础，覆盖异常退出、Cookie、IndexedDB、Cache Storage 与 Service Worker。清理记录应保留到可验证的回收完成。

## 0D　更新中断与版本一致性

[安装恢复夹具](../../tools/extension-phase0/androidTest/InstallRecoveryTest.kt) 在独立目录和随机命名的磁盘 Room 数据库内，用现有安装器安装 `1.0.0` Mini App，写入合成数据。按[更新顺序](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt#L184)执行真实目录移动、操作记录及关键版本表写入，停在各持久化边界。关闭重开数据库后，连续两次调用[正式恢复方法](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionInstaller.kt#L368)。两端结果一致。

| 中断点 | 应保留 | 现有恢复后的目录 / 数据库 | 测试候选 |
|---|---|---|---|
| 暂存完成 | 旧 | 旧 / 旧 | 通过 |
| 旧目录移走，备份路径尚未记入 | 旧 | **缺失 / 旧** | 通过 |
| 备份路径已记入，尚未移入新目录 | 旧 | **缺失 / 旧** | 通过 |
| 新目录已移入，仍记为 `FILES_STAGED` | 旧 | **新 / 旧** | 通过 |
| 已记 `FILES_SWITCHED` | 旧 | 旧 / 旧 | 通过 |
| Room 刚提交，尚未记 `DATABASE_COMMITTED` | 新 | **旧 / 新** | 通过 |
| 已记 `DATABASE_COMMITTED` | 新 | 新 / 新 | 通过 |

旧、新分别为 `1.0.0` 和 `1.0.1`。数据库同时检查扩展注册表和 Mini App 最新版本。每个点的合成数据行均保留。已证实安装文件缺失和版本错配，未观察到业务数据行丢失。

[当前恢复决策](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionRules.kt#L200) 对 `FILES_STAGED` 只执行清理，在已提交但仍标为 `FILES_SWITCHED` 时会恢复旧文件。测试候选在第一次改名之前记录备份路径，恢复时校验备份的应用 ID 和旧版本，数据库版本更新与提交标记放入同一事务。候选只验证了这些边界下的顺序，未覆盖真实断电、异常文件系统、全量权限配置和数据迁移。阶段 5 还需覆盖恢复本身再次中断、备份损坏或缺失、容量不足以及失效时保留证据。

## 复跑和验收

在仓库根目录执行。需要已配置本项目的 Android 工具链和离线依赖，`adb` 在 PATH 中。使用名称为 `Evolia_Phase0_28` 和 `Evolia_Phase0_36` 的专用模拟器，示例假定序列号为 `emulator-5582` 和 `emulator-5584`。脚本核对模拟器身份后安装匹配的 Debug 包并写入 `local-dev/reports/extension-phase0/`。

```sh
probe=tools/extension-phase0
sh gradlew --offline -I "$probe/probe.init.gradle" :app:assembleDebug :app:assembleDebugAndroidTest
sh "$probe/run-device.sh" host emulator-5582
sh "$probe/run-device.sh" host emulator-5584

sh gradlew --offline -I "$probe/probe.init.gradle" -Pphase0Runtime=true :app:assembleDebug :app:assembleDebugAndroidTest
sh "$probe/run-device.sh" runtime emulator-5582
sh "$probe/run-device.sh" runtime emulator-5584

# 恢复默认构建并复跑原筛选集
sh gradlew --offline :ai:testDebugUnitTest --rerun --tests '*ActivityTrackerTest' \
  :app:testDebugUnitTest --rerun --tests '*Extension*Test' --tests '*ZipPackageReaderTest' \
  --tests '*JsonSchemaValidatorTest' --tests '*Temporary*Test' --tests '*ToolLoop*Test' \
  --tests '*ToolActivityInfoTest' --tests '*Sandbox*Test' \
  :app:assembleDebug :app:assembleDebugAndroidTest --continue
```

**当前脚本的非零退出符合已复现的阻断项。** 每个设备独立运行，按 `CHECK` 指向的原始断言定位失败。不要把 Android 测试命令进程返回 0 直接计为通过。`host` 分组保留当前恢复一致性断言，`runtime` 分组保留隔离 Python、页面能力及跨进程复验断言。普通构建不加载这两组探针。
