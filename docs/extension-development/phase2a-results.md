# 阶段 2A　统一草稿工作区与并发保护

[总览](README.md) · [实施计划](implementation-plan.md) · [协议目标](protocol.md) · [上阶段](phase1-results.md)

**人工编辑器与主 Agent 的内部回放已共用一套草稿服务，可以进入阶段 2B。** 本次以 `2742ee89` 加阶段 1 工作区为起点。普通构建的 `runtimeVerified` 仍为 `false`。真实会话没有新增开发工具，临时会话继续禁用。没有用真实凭证、用户数据或在线模型。

## 一、可用操作

沿用 `ext_dev(op, args)`。宿主只在符合授权条件、配有工作区的回合给出以下短签名。常用操作可直接调用，`help` 支持一次查询多个主题。没有工作区的内部回合仍只有帮助。

| 动作 | 本轮行为 |
|---|---|
| `open(type,name,template?)` | 从工具或 Mini App 模板创建新草稿并绑定当前会话，初始 `rev=1`。 |
| `open(draft)` | 恢复本人草稿。人工草稿或其他会话的草稿须由用户在编辑器确认接管。确认前不返回文件内容。 |
| `status(draft)` | 检查归属与基础版本，返回当前修订、文件数和最多 16 个文件名。 |
| `read(draft,path)` | 返回当前修订和单个 UTF-8 文本文件。 |
| `write(draft,rev,path,content)` | 按已读修订创建或替换单个文本文件。过期写入返回 `REV_CONFLICT` 与当前修订，须先核对新版。 |
| `help(topic)` 或 `help(topics)` | 查询入口、操作用法、模板或文本字节上限。 |

Agent 单次文本上限为 8,192 个 UTF-8 字节。二进制文件和超限旧文件不能通过整文件写入被覆盖。文件路径须在工作区内，拒绝链接、越界路径、受管文件和规范化后重名。宿主管理应用 ID、类型和版本。人工仍可从允许修改的安装版创建副本，Agent 按安装版 ID 创建副本留到 2B。

## 二、数据和并发

- `ExtensionCreator` 保留人工编辑入口。`WorkspaceService` 在 `Dispatchers.IO` 上用同一把进程内互斥锁处理工作区操作。读取也要计算文件摘要。当前优先保证修订和调用回执一致，大草稿延迟尚未测量。
- `WorkspaceDisk` 在原有 `workspaces/<draft>/workspace.json` 中增加 `format_version=2`、`app_id`、`rev`、`base_fingerprint`、`file_digest`。可核验的旧草稿首次加载时升级，保留未知字段。缺少元数据时依据有效清单恢复。损坏或格式过新的元数据不会被静默重建，能安全读取的文件可在草稿箱只读查看。
- 已安装副本每次加载均核对登记信息、实际目录、版本、类型、修改许可和文件摘要。基础版本被替换或卸载后暂停编辑。新建时还检查未完成的安装记录和保留的 Mini App 数据。只新增查询，无 Room 表结构变动。
- 助手、会话、回合和调用标识由宿主传入。任务归属、活动指针、操作意图、暂存文件及回执保存在 `noBackupFilesDir/extension-dev/`。接管确认要匹配待处理请求、授权代次、修订和摘要。实际人工写入会解除原归属并让旧校验结果失效。
- 创建和写入先记录意图，再原子替换目录或文件，最后落元数据、归属及回执。恢复时以变更前后摘要判断进度，不匹配就保留现场并停止写入。同一调用重试不会重复创建或推进修订，复用调用标识却改变参数会被拒绝。
- `DraftEditorState` 在用户输入时登记未保存状态，阻止 Agent 同时读写。保存失败时保留输入，停止切换、预览和安装。修订冲突时提示首个不同的行，用户可丢弃本地输入并重新加载，或保留输入、以最新版本为基准继续编辑。后者会暂停自动保存，直到手动保存。这是整文件替换，不会自动合并。
- 人工安装前再次检查修订、未保存状态及 PASS/WARN 校验摘要。目录安装和导出排除 `workspace.json`。完整候选清单、数据与凭证排除审计仍须后续验证。

## 三、验证记录

| 验证 | 结果 | 覆盖范围 |
|---|---|---|
| 默认 Debug 应用与测试 APK | 构建成功 | ARM64 应用 41 个 DEX、101,235 个类，测试包 7 个 DEX、1,972 个类。逐包未检出重复类或阶段 0 探针类。 |
| `:app` / `:ai` JVM | 888 / 87 全部通过 | 共 975 项，无跳过。新增工作区服务 16 项、协议分发 2 项。 |
| Android API 28 / 36 | 各 50 项通过 | 两台独立 ARM64 模拟器，无跳过。新增编辑器与独立 Room 测试 4 项、生成回放 1 项。 |

并发用例让 12 个写入者提交同一修订，只有一个成功。故障注入覆盖写入意图后、替换文件后和更新元数据后三个位置，并通过重新创建服务验证恢复和重试。另有撤销、内容不明、旧格式与超限文件用例。设备测试核对人工冲突选择、安装前内容变化、基础包卸载与保留数据。

生成回放使用真实 `GenerationHandler` 和四个适配器，分别为 OpenAI Chat Completions、Responses、Claude 和 Google。固定响应依次创建记账 Mini App、读取 `manifest.json`、写入 `README.md`、查看状态。四条路径均得到 `[1, 1, 2, 2]`，并核对文件及真实工具事件。该回放未测量在线模型的调用准确率或 Token 成本。设备用例直接验证编辑状态与存储，没有逐屏点击测试。

构建期间发现带 ` 2.dex` 等后缀的重复生成物，已将冲突的构建产物移出活动目录并重建。设备只安装下列标准文件名的 APK。副本来源尚未确定，后续构建若再次出现应复查实际安装包。

## 四、复测与下一步

在备齐 Android 工具链、离线依赖的仓库执行。将序列号替换为两台空白测试模拟器的实际值。`phase1Fixture` 只启用测试内合成授权。每台核对 50 个成功状态和 `OK (50 tests)`。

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

**阶段 2B** 将补齐资源操作、分段读取、SDK 帮助、从安装版复制、不可变候选清单和分项校验。进程强制退出、重启及外部恢复并发仍需单独验证。Agent 运行、安装、网络和真实数据授权均未开放，继续遵守[阶段 0 的隔离限制](phase0-results.md)。
