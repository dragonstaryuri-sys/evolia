# 阶段 28　扩展开发业务回放与安装一致性

2026-12-21 · 本地分支基于 `88ed825f` · Android 16 API 36 arm64 专用模拟器

**在固定输入下，记账页面、日期工具和已安装记账应用的原地升级均能交付并通过业务检查。** 本轮没有调用真实模型。上次 DeepSeek Flash 试跑交付 1/3，本轮不改变这项记录。真实模型能否从一句需求自主选对操作、写出有效代码并完成安装申请，仍需单独验证。

## 改动和证据

| 现象 | 定位 | 处理与验证 |
|---|---|---|
| 快速结束预览时报告运行环境不可用 | 临时诊断记录到宿主尚在等 `LOADED` 时收到 `VIEWED` | [DraftPageActivity](../../app/src/main/java/me/rerere/rikkahub/data/extensions/runtime/DraftPageActivity.kt) 只在目标入口加载完并发出通知后启用结束按钮。去掉 UI 测试中的固定等待，保留返回取消、自动测试停止和超时 |
| 删除记录后第二次刷新偶发 `WORKER_PROTOCOL` | 原用例单独第 2 次复现，入口已加载，仍有 1 个 SDK 回执待发送。宿主已看见记录数变化，页面还在回读 | 自动测试让刷新等当前请求收到回执。宿主继续处理 SDK 请求。仍只刷新固定入口，拒绝重复刷新。修复后原用例单独连续通过 8 次 |
| 日志显示升级已提交，交付却返回 `TOOL_DISABLED` | 旧注册表拼接独立数据流。独立事务测试复现首次发出的开关和权限已变、扩展时间戳仍旧。该缺陷可导致交付误判，原现场没有完整数据库快照，无法排除其他并发因素 | [ExtensionDAO](../../core-data/src/main/java/me/rerere/rikkahub/core/data/db/dao/ExtensionDAO.kt) 通过 `@Transaction` 与 `@Relation` 一次取回同一提交的扩展、配置和权限。与列表共用未完成安装过滤。生成代码确认监听四张表，含安装日志。修复后 3 次各 12 笔事务通过。另测只改工具开关、只改日志和回滚后仍禁用 |
| 批量自测参数错误无法定位到组 | 外层只知道 `suites` 不合法 | [DevOperationCatalog](../../app/src/main/java/me/rerere/rikkahub/data/extensions/development/DevOperationCatalog.kt) 对能定位的组返回从 1 开始的 `suite_number`、受控字段 `suite_field`、`started=false` 及合法示例。拒绝回显未知键和输入内容。运行时中断仍需查真实报告 |

注册表快照只保证数据库读取一致。文件系统、助手选用与 Room 没有统一事务，仍保留安装日志恢复、包身份校验和执行前的权限复查。没有改变用户开关、安装确认、数据结构、构建配置或版本号。

## 三个业务案例

[ExtensionBusinessFlowTest](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionBusinessFlowTest.kt) 直接调用 `ext_dev` 处理入口。测试脚本提供代码、参数和预期结果，按合成审阅条件调用宿主交付服务。安装后使用正式 Compose 页面、WebView、SDK、Room 和聊天扩展工具网关。全程只用合成数据。安装确认由测试驱动执行，完整聊天界面和模型决策不在这条路径内。

| 案例 | 独立业务检查 |
|---|---|
| C1 记账 Mini App | 从空草稿写入分文件页面，检查、自测、预览、安装。正式库初始为空。录入工资 5,000、餐饮 35、交通 15，2026 年 12 月结余 4,950。加入上月支出不改变当月汇总，删除后核对三笔原记录和 ID。检查无横向溢出。强停应用进程，重启后再核对 |
| C2 日期工具 | 安装后通过工具网关验证闰年跨度 2 天、平年 1 天、跨年 7 天及相应周数。非法闰日被拒绝且错误不包含脚本中的内部标记 |
| C3 原地升级 | 发现并打开 C1 的 1.0.0，读取清单和页面，增加录入、日期范围、支出汇总三个工具，提交 1.0.1。自测与安装后原三笔字段及 ID 均保留。工具写入餐饮 12.5，页面显示变更。页面写入 12 月末交通 5 和次年 1 月支出 40。工具查询含边界的 12 月 2–3 日共三笔，单日查询能读到月末新增。共六笔，12 月支出 67.5，含餐饮 47.5 和交通 20，结余 4,932.5 |

C3 的存储结构保持不变。普通测试覆盖三个工具的正常、参数拒绝与执行异常。两组共享存储测试分别核对页面写入后两个查询工具的结果。纯写入的 `add` 仍需明确审阅 `tool:add:shared` 一项豁免。审批不属于模型能力。结构变更和清除数据走独立迁移测试。

## 单组与批量的配对结果

四次独立运行分别使用空白应用目录，先创建 C1、C2，强停进程再完成 C3。窄屏先跑批量，常规宽度先跑单组。每对测试的五个计划、套件标识、断言结果、覆盖分区和申请豁免一致。运行 ID 和草稿 ID 独立生成，分词结果会略有变化。

| 页面视口和配色 | 自测提交 | 至申请操作数 | 自测参数 | 自测回执 | 两者合计 | 升级测试耗时 |
|---|---|---:|---:|---:|---:|---:|
| 320 CSS px 深色 | 逐组 5 次 | 15 | 789 | 2,073 | 2,862 | 9.774 秒 |
| 320 CSS px 深色 | 批量 1 次 | 11 | 622 | 787 | 1,409 | 9.718 秒 |
| 412 CSS px 浅色 | 逐组 5 次 | 15 | 789 | 2,059 | 2,848 | 9.766 秒 |
| 412 CSS px 浅色 | 批量 1 次 | 11 | 623 | 790 | 1,413 | 9.778 秒 |

操作数从 `discover` 到 `request_install`，均直接使用最后一次测试返回的提议，不计审批后的状态查询。相比[阶段 27](phase27.md)的简化用例，本次逐组路径少一次申请前的状态查询。批量路径仍需跑完五组，省下四次调用。两条路径的本地升级耗时接近，样本不支持提速结论。

[计量脚本](../../tools/extension-runtime/measure-business-tests.py) 用 `o200k_base` 对每次自测的紧凑 JSON 参数和回执分别分词。两对合计从 5,710 降至 2,822，约减少 50.6%。统计不含系统提示、工具定义、历史重发、模型输出或缓存。时间来自 Android 仪器测试，包含重启后的读取、审阅、安装和安装后业务断言，不含网络和模型延迟。

## 复现

仅在已装主包和测试包的空白专用模拟器上运行。每种模式从相同空白快照开始。两步之间保留应用数据，确保命令使用同一台设备，勿在日常环境执行。示例为窄屏深色逐组路径，切换为批量时将 `individual` 改为 `false`，输出另存为 `batch.json`。常规宽度恢复 1080×2400、420 dpi、浅色，预期视口改成 `[412,false]`。

```sh
pkg=ailand.lastchat.rikkafork.cocolal.debug
runner="$pkg.test/androidx.test.runner.AndroidJUnitRunner"
testClass=me.rerere.rikkahub.data.extensions.ExtensionBusinessFlowTest
adb shell wm size 780x1680
adb shell wm density 390
adb shell cmd uimode night yes
for phase in create upgrade; do
    adb shell am force-stop "$pkg"
    adb shell am instrument -w -e businessFixture "$phase" -e measureBusiness true \
        -e expectedViewport "'[320,true]'" -e individual true -e class "$testClass" "$runner"
done
adb exec-out run-as "$pkg" cat cache/ledger-tests.json > single.json
# 两次均显示 OK，并已完成对应的批量路径后，用装有 tiktoken 的环境复算
python3 tools/extension-runtime/measure-business-tests.py single.json batch.json
```

## 最终构建与回归

- JVM 共 1,099 项通过。应用模块 1,012 项，AI 模块 87 项，失败、错误和跳过均为零。
- 模拟器共 105 次成功执行。包括 11 次协议及交付回放、1 次同响应余下调用拦截、38 次工作区和运行时回归、38 次安装恢复及备份迁移回归、8 次业务脚本分段运行、2 次跨进程聊天任务保存和恢复、7 次安装中断后的恢复核验。包含同一测试在不同参数下的运行，排除定位缺陷时的单独复跑和主动杀进程步骤。
- 迁移覆盖 10,001 条合成记录。独立安装恢复测试在预备、写日志、备份、目录切换和事务内分别杀进程，重启后保留旧版及数据。在提交后和清理阶段杀进程，重启后保留已确认清除旧数据的新版。每次核对数据库、文件版本、业务数据、待办日志和暂存目录。
- 计量脚本拒绝修改计划、重复运行 ID、改变豁免、匹配数不足、执行数错误、模拟结果以及申请与候选不一致的七组变体。脚本处理的是受控测试记录，单组回执最多包含前八条明细，余下步骤依赖完整报告中的总体判定及交付后的业务断言。
- 交付物为 arm64-v8a Debug 4.9.0.2，versionCode 44，v2 签名校验通过。主包和模拟器安装文件的 SHA-256 均为 `cb10f5f9a564c22637f5f4404cdb8024673f8c073a69ae5f3ae4a99430c90f14`。六份业务素材仅进入测试包。主包和测试包均不含临时模型驱动和排查日志探针。六个语言目录的九个新增或变更资源占位符一致。
- 未在真机、Release 或新版付费端点上验收。沿用[真实模型对照方法](flash-autonomy-review.md#52-再做受控真实模型对照)。上次试跑记录见[阶段 20–26](autonomy-results.md)。本地固定输入的四组成功不计入每题 4/5 的建议推广门槛。
