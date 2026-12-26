# 阶段 2C 与运行验证

[实施计划](implementation-plan.md) · [协议](protocol.md) · [阶段 0 对照](phase0-results.md) · [阶段 2B](phase2b-results.md)

**当前仍为内部验证。** 基线为 `2742ee89` 和工作区内的阶段 1、2A、2B。使用专用 ARM64 模拟器，测试 App 与测试包均为 Debug。详细结果和复现边界见[交付报告](delivery.md)。模型请求走本机固定响应，测试数据为合成数据。没有使用真实模型账户、个人凭证或业务记录。Debug 启动时确认同一 APK 内的隔离服务声明有效才显示主助手开关。默认关闭，Release 暂不开放。

## 1. 从草稿中断恢复

[重启脚本](../../tools/extension-runtime/restart-test.sh) 只接受名为 `Evolia_Runtime_28` 或 `Evolia_Runtime_36` 的专用模拟器。分别验证脚手架准备完成、意图写入、文件替换和元数据写入后立即终止进程。最后重启设备，核对内核启动 ID 确实改变。

两台设备都通过四个中断点和重启后的核对。首次创建在意图之前退出时，重试只回收没有正式目标和意图的临时目录。已有意图按前后文件摘要对账。重放相同调用后草稿和修订不重复，混合包从语法失败修复到通过。脚本只验证工作区，安装中断和数据迁移另行验收。

## 2. QuickJS 和页面测试

- [隔离引擎](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/IsolatedDraftEngine.kt) 每个脚本使用一次 [Android 隔离服务](https://developer.android.com/guide/topics/manifest/service-element#isolated)。主进程通过只读管道传源码，通过受限消息代理 SDK。前后复核授权，超时、取消及撤权后终止并核对 Binder。未确认退出会阻止下一次执行。设备验证涵盖 400 KB 脚本、语法错误、输出超限、连续超时、取消、撤销、参数缺失和临时集合隔离。
- 工具自测先校验入参，再运行真实 QuickJS 并对 JSON 结果做逐项断言。只通过预期拒绝的负例不足以证明工具可用。固定温度换算输入 20°C，错误公式先失败，修复后同一用例得到 68°F。四个 Provider 适配器回放均从编辑、校验走到工具执行和报告查询。
- [页面执行器](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/AndroidDraftPageEngine.kt) 使用独立命名进程、单次数据目录和随机 HTTPS 来源。只允许主框架使用受限的 SDK 消息桥。外部跳转、文件 URL、系统下载和直接网络加载均关闭。WebView 数据与缓存目录的分离可参照 [AndroidX 进程配置说明](https://developer.android.com/reference/androidx/webkit/ProcessGlobalConfig)。进程仍共享主应用 UID。测试仅限合成数据。
- API 28 的 WebView 66 缺少文档起始脚本和受限消息桥，返回 `BLOCKED / WORKER_WEBVIEW_UNSUPPORTED`。API 36 的 WebView 133 运行真实页面。记账场景录入 12.50、7.50，核对两条宿主记录、合计 20.00、单类筛选 12.50 和恢复全部 20.00。随后运行同包工具读取临时集合，确认能分别识别页面成功与工具失败。另一轮检查 localStorage 和记录均未沿用。设备测试显式注入前台资格，仍需在实际聊天页验证切换、旋转和用户中止。
- 自动化动作由固定脚本设置输入值、触发 DOM 事件及读取元素，模型不能传任意驱动脚本。最多 24 步，每步 4 秒，总计 35 秒。当前自动化支持存储、受控网络和模拟 toast，原生对话框与关闭页面仍需单独验收。
- `Evolia.network.request` 已接入页面 SDK 和正式页桥，主应用核对权限后使用独立 HTTP 客户端。草稿只允许公共 HTTPS 443 的 GET/HEAD，响应限 24 KiB，不继承宿主 Cookie 和请求头，不跟随重定向。单测验证地址、请求头、声明与模拟响应。公开联网不附带凭证和用户数据。另行授权的隔离脚本试用见第 4 节。
- 该阶段按用例组合追踪失败。后续已扩展为稳定场景编号和脱敏历史，支持修正、重测及用户确认退役。只有当前候选新执行的证据可参与安装判定。详见[最新协议](protocol.md)。

## 3. Python 隔离运行

阶段 0 使用 Chaquopy 的 AndroidPlatform 在隔离进程中启动失败，曾以不同 UID 的第二个 APK 验证工具兼容性。该组件已经移除。现使用同一个主 APK，解释器从 APK 只读资产和系统解压的原生库启动，运行时只接收当前助手工作副本。执行失败不会在宿主重试。详见[方案 C 实现与证据](../../tools/python-single-apk/README.md)。

- [PythonExecution](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/PythonExecution.kt) 统一处理所有助手的 `eval_python`。目录保留原四位短哈希分区。交换最多 4096 项、32 层、128 MiB，代码和 JSON 结果各 1 MiB。拒绝链接、特殊文件、重复路径、越界及截断。
- [写回逻辑](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/PythonWorktree.kt) 在临时目录校验返回内容，确认解释器退出和宿主输入未变后同卷切换。中断时使用旧目录、新目录和摘要判定恢复。提交失败时保留必要的恢复材料。
- 公网权限默认关闭，仅支持限定请求。主助手切换、关闭 Python 引擎或撤销联网授权，会使旧授权失效。只使用本地回放验证网络桥。

## 4. 用户审阅和正式交付

- [会话审阅](../../app/src/main/java/me/rerere/rikkahub/ui/pages/extension/DevelopmentReviewDialog.kt) 绑定当前主助手、本机会话、修订和有效期。`test` 申请敏感资源时，授权代理只接受脚本读取按字段投影的临时副本，或固定服务路径的一次凭证代用。两类确认互相独立。验证采用本地合成响应，不代表真实端点已验证。`preview` 在前台离线体验，不产生测试通过记录。用户修改意见沿用正常对话渠道。
- [发布](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionDelivery.kt) 要求与测试相同的候选，WARN 单独勾选。正式工具的调用路径按主机请求固定应用 ID。设备测试在新建安装库中执行同一工具，先确认未选用的助手没有入口，再选择目标助手并通过 `call_extension_tool` 读回数值 42，另一个助手仍然没有入口。
- [数据迁移](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionDataUpgrade.kt) 按 `migrations/1_to_2.js` 约定执行。`function migrate(r){return {collection:'costs',data:r.data}}` 可保留原数据并修改集合名。逐条检查确定性、字段值保留、目标约束与合并冲突。后续增加目标版本只读断言。仅用户可批准本机预演和后续正式写入。没有迁移链时可返回继续开发，放弃旧数据还需第二次确认。自动核验无法证明改名或转换符合任意业务语义。
- [安装恢复脚本](../../tools/extension-runtime/install-restart-test.sh) 在专用 API 28 和 36 设备逐一终止主进程并重启测试，验证准备完成、意图写入、备份移走、文件切换、事务内清除后、事务提交、临时文件清理后共七处。前五个保留旧版及原记录，后两个保留新版且不再授予已清除的旧权限。各恢复两次均通过。首次测试发现日志前遗留暂存目录，改为相对宿主规范目录核对且不跟随嵌套链接，复测通过。覆盖进程终止，不等同于断电持久性验证。
- [导出](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionPackageExport.kt) 仅按发布文件集打包，排除调试和开发文件，检查本机已知凭证及常见敏感内容，在私有目录重新解包核对。用户自行选二次开发标志和目标文件。干净库导入复核无原有授权和业务记录。已知值与规则匹配无法识别任意伪装在源码或媒体资源中的私密内容，导出前仍应审阅源文件。

## 5. 复测入口

```sh
sh gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :ai:testDebugUnitTest
```

在专用空白 ARM64 模拟器安装同一构建的主应用与 Android 测试包。`ANDROID_SERIAL` 指向该模拟器。Python 专项测试直接检查应用内隔离服务。

```sh
adb -s "$ANDROID_SERIAL" shell am instrument -w -r -e phase1Fixture true -e reviewUi true -e measureDeclaration true ailand.lastchat.rikkafork.cocolal.debug.test/androidx.test.runner.AndroidJUnitRunner
sh tools/extension-runtime/restart-test.sh "$ANDROID_SERIAL"
sh tools/extension-runtime/install-restart-test.sh "$ANDROID_SERIAL"
```

`reviewUi` 在 API 36 专用模拟器中用合成会话驱动真实审阅界面，`measureDeclaration` 仅记录静态工具定义。中断脚本会终止测试进程，其中工作区脚本还会重启测试机，勿用于个人设备。测试成功不授予正式安装或数据清除许可。真实模型、用户账户、真实服务计费、物理设备和 Release 签名包未验证。
