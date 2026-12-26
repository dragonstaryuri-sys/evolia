# 私人备份、数据迁移与草稿复测

本轮覆盖阶段 16、18，以及阶段 19 的本地验证。沿用单 APK、Room 51 和现有安装日志。测试范围为 ARM64 Debug、断网模拟器和受控调用。开发开关、联网策略及 Release 分发条件维持原状。

## 16　把扩展带到新设备

个人备份建议同时选择 **数据库** 和 **文件**。数据库保存扩展登记和业务记录，文件包含工作区和可备份的扩展代码。只恢复文件时只对接本机已有的匹配登记。个人备份还可能含聊天记录、设置和服务凭据，请妥善保存。对外分享请从扩展详情导出单独的扩展包。

1. [WebdavSync](../../app/src/main/java/me/rerere/rikkahub/data/sync/WebdavSync.kt) 在安装锁内读取登记并生成快照。文件选项下，非内置扩展逐个经过 [ExtensionPackageExport](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionPackageExport.kt) 的发布文件过滤、已知敏感值筛查、静态依赖检查和解包复核，保留原有二次开发标记。归档路径为 `extension_packages/v1/<登记摘要>/<包摘要>.evolia`。同一份备份还可以包含旧设备上待审的有效副本。
2. 安装操作未完成、文件缺失、代码包未通过检查或超过体积限制时，跳过该项并在结果中汇总。单包沿用 20 MiB 压缩上限，扩展归档合计最多 512 MiB。上限只针对归档的扩展包。数据库、工作区、头像等按各自规则处理。
3. 恢复先在私有目录中暂存所选文件，核对清洗后的数据库与本机安装。发现未完成安装或同 ID 的本机安装身份、代码不匹配时，停止覆盖。先重试安装恢复或保存本机内容并处理冲突。常规文件条目只允许写入预定目录，不能直接写入安装区。切换出错时回退已切换的目录、数据库文件和待审包。该处理覆盖可捕获的异常，不能保证进程在整机恢复期间被强制终止时所有宿主数据跨文件原子切换。
4. [ExtensionPackageBackup](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionPackageBackup.kt) 按登记查找候选包，核对摘要、清单、版本、类型、发布文件集与页面依赖。仅恢复数据库、还原老备份或收到损坏包时，保留仍能匹配的上次待审副本。摘要可以发现损坏和错配，来源可信度由用户判断。
5. 按提示重启应用，进入 **拓展中心 → 我的拓展 → 审阅并恢复**。审阅前候选仅存于 `noBackupFilesDir/extension-restore`。取消后保留副本。确认时使用既有 ZIP 审阅、独立数据授权和 `REIMPORT` 事务，成功后清理副本。权限和助手选用需要重新确认。旧备份缺少有效副本时，仍可手动选择同 ID、同类型、同版本或更高版本的可信安装包。

## 18　迁移与异常记录

- **预演。** [ExtensionDataUpgrade](../../app/src/main/java/me/rerere/rikkahub/data/extensions/ExtensionDataUpgrade.kt) 分页读取旧表，按 UTF-8 字节及调用次数分批。每批在隔离进程逐版转换并核对两次结果，再通过新版读取逻辑逐条验证。输入或输出过大时按完整记录拆分。界面显示已核验记录数。
- **暂存。** [MigrationStage](../../app/src/main/java/me/rerere/rikkahub/data/extensions/MigrationStage.kt) 使用宿主私有缓存中的独立 SQLite 文件。唯一索引检查跨批的记录冲突，内存仅保存当前批次和校验状态。临时库不会作为扩展资源导出或进入备份。取消、到期、提交结束或进程重建后清理。
- **应用。** 授权仅供当前登记、候选、版本和数据修订使用。宿主在 Room 事务中按 ID 顺序写入，复核总数、摘要、授权及修订。脚本在事务外执行。暂存被改动、空间耗尽、授权撤销或复核失败时停止安装，保留原数据。
- **边界。** 已移除原先的 10,000 行、16 MiB 结果总量和 120 秒整体预演限制。单行仍限 256 KiB，隔离调用各有时限。5 分钟授权从显示本次审阅时起计算，包含用户考虑、预演和提交。超时需重新审阅。数据规模、读回脚本和设备性能都会影响能否在有效期内完成。
- **异常旧记录。** 缺包且结构匹配时，用户单独允许接续后才校验已有记录。若记录不符合声明，显示首个异常的序号。取消保留旧数据，用户可以先修复或补齐迁移脚本。若决定丢弃，必须另行选择重装并再次确认清除。权限失效和读写失败不能触发清除。保留原件的兼容恢复仍遵守原有限制。

## 19　本地验证方法

使用空白、断网的专用模拟器。仅复制两份计时器草稿到临时工作区备份，保留原始文件和原有交互。原始草稿、测试副本、业务数据与生成的安装包均不入库。固定脚本调用真实 `ext_dev` 接口，由测试宿主模拟明确授权。

| 顺序 | 验证点 |
|---|---|
| 恢复与接管 | 导入工作区，核对原始文件，发现两份草稿，分别请求并批准接管 |
| 原功能与迭代 | 校验并执行原计时交互，预览，增加短时模式，重跑原功能与新增功能，重新预览 |
| 发布与导出 | 审阅并安装，运行正式页面，分别选择允许和禁止二次开发，核对导出内容 |
| 干净重导 | 仅携带两个导出包进入空白环境，核实权限和二开标记，再次运行开始、暂停、重置 |
| 持久化 | 实际运行一次一分钟计时，核对休息状态和新增记录。重开页面并强停重启后再次读回 |

仓库中的合成回归入口为 [ExtensionPackageBackupTest](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionPackageBackupTest.kt)、[ExtensionReimportTest](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionReimportTest.kt) 和 [ExtensionInstallRecoveryRegressionTest](../../app/src/androidTest/java/me/rerere/rikkahub/data/extensions/ExtensionInstallRecoveryRegressionTest.kt)。大批量用例使用 10,001 条合成记录，实际经过隔离转换、读回和事务提交。运行时预留数分钟。双草稿复测需要本地样本，未在常规测试中嵌入私人内容。

本轮不验证真实模型的自主规划、真实账户、远程 WebDAV 服务、真机或 Release。旧 WebView 的拒绝执行行为沿用[此前验证范围](phase12-15.md)。
