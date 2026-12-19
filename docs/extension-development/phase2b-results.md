# 阶段 2B　文件操作、授权资源与候选校验

[总览](README.md) · [实施计划](implementation-plan.md) · [协议](protocol.md) · [运行与发布](runtime-release.md) · [阶段 2A](phase2a-results.md)

**内部实现已完成，下一步进入 2C 恢复验证。** 基线为 `2742ee89` 加阶段 2A 本地工作区。本轮沿用 `ext_dev(op,args)` 和既有消息、工具活动及安装入口，未更改数据库结构、依赖或构建配置。

普通构建继续保持 `DevAccessStore.runtimeVerified=false`。人工编辑器可以新建带工具的 Mini App。Agent 的文件、资源和候选操作仅在合成授权下验证，未连接真实模型、访问业务数据或使用真实密钥。

## 一、可调用范围

`DevOperationCatalog` 保存操作名与参数组合。常用短签名随入口提供，其他动作通过 `help(topic)` 或 `help(topics)` 查询。操作帮助包括参数 Schema、示例与限制。没有工作区的内部回合仍只提供原有帮助。

| 调用 | 宿主行为 |
|---|---|
| `open(type,name,template?)` | 可使用 `empty_miniapp`、`empty_tool`、`mixed_miniapp`、`weather_tool`、`pomodoro_miniapp`。新工具模板带对象参数定义。 |
| `open(app_id)`、`open(draft)` | 核对安装版和允许二次开发标记，创建独立副本并递增补丁版本。其他会话或人工草稿仍需接管确认。 |
| `status(draft)` | 获取修订、文件概览、当前候选摘要、有效资源引用，以及本任务的文件确认结果。 |
| `list(draft,path?,cursor?)` | 每页 16 个文件，附路径、媒体类型提示、长度和 SHA-256。 |
| `read(draft,path,range?,cursor?)` | `range` 的 `start` 从 1 起算，`end` 可省略且包含末行。单页最多 8,192 个 UTF-8 字节，可续读长行。二进制只返回元数据。 |
| `search(draft,query,path?,cursor?)` | 按字面量、区分大小写搜索，每页至多 12 条匹配行及片段。翻页须沿用原条件。 |
| `write`、`patch` | 整文件写入仍有 8,192 字节限制。局部替换要求非空 `old` 恰好出现一次，含重叠匹配。`old` 与 `new` 分别限 8,192 字节。 |
| `copy`、`move`、`delete` | 单个草稿内按文件操作，目的路径不得已存在。不能移动或删除根清单。移动使用同卷原子重命名。 |
| `asset(draft,rev,path,source_ref)` | 在宿主签发的资源引用范围内导入或替换文件。拒绝任意 URI、宿主路径和模型伪造的用户确认。 |
| `check(draft,rev)` | 生成或复核固定候选，返回 `candidate_id`、文件集摘要、策略版本、`level`、分项结果、问题和必需运行测试。 |

所有变更和校验均须携带当前 `rev`。分页游标绑定任务、修订和查询条件。单文件 10 MiB、总量 50 MiB、最多 2,000 个文件。受控导入按流计量，核对暂存文件大小及摘要后替换原件。压缩包限制仍由包导入链路处理。

**SDK 帮助**　已核对 `app/src/main/assets/evolia/evolia-sdk.js` 与 `ExtensionSdkPrelude.kt`。页面使用异步 `window.Evolia`，工具使用同步 `evolia`，两者暴露的方法不同。`help` 可分别查询 `manifest`、`mini_app.sdk`、`tool.sdk`、`storage`、`network`、`assets`。页面 SDK 当前没有工具侧的网络方法。帮助不授予任何权限。

## 二、用户确认与内容一致性

1. 编辑器在打开系统选择器前锁定接收任务，返回后复核草稿、助手、活动会话与授权代次。选定文件先流式计量并绑定摘要。`status.assets` 返回短期引用，使用时重新读取校验。有效期为 10 分钟，最多保留 32 个引用。引用只在当前进程有效，成功导入后消费。
2. 请求删除非空文件、替换非空资源时返回 `pending` 和 `request_id`。用户在编辑器决定，`status.decision.state` 区分 `pending`、`approved`、`declined`。批准后再次提交相同操作方可写入。决定绑定任务、授权代次、原修订和输入摘要，10 分钟后失效。待确认时不持有工作区锁。
3. `check` 先在工作区锁内构造 `noBackupFilesDir/extension-dev/candidates/<draft>/<candidate>/`。`files.json` 记录策略、身份、修订、基础版本指纹、源摘要、候选摘要及排序文件清单。`package/` 中的文件单独复制并设置只读。候选缓存再次使用和记录结果时均复核内容。
4. 筛选允许发布的文件类型和显式工具入口，排除工作区元数据、测试夹具、日志、备份、临时目录及已知数据和凭证文件名。排除文件导致摘要不同时产生 `FILES_EXCLUDED` 警告。被引用的必需文件缺失时阻断。此处按路径和类型筛选，不能识别写入源码或普通配置的所有敏感内容。正式导出须另做内容审计。
5. 在锁外对只读候选检查清单、Schema、页面本地引用、脚本编译和 SDK 权限。混合包同时给出前端和各工具结果。同一脚本路径只编译一次。新工具要求对象 Schema 及 `properties`，已安装旧工具原本缺少 Schema 的情况保持兼容。
6. 复核当前任务和修订后才登记结果。编辑使旧结果失效，在途读者释放后回收旧副本。`status=ok` 表示成功返回报告，检查等级另看 `PASS`、`WARN`、`FAIL`、`NOT_RUN`。缺失编译器或扫描不完整不能视为通过。静态报告不产生试运行、发布或授权证据。

## 三、验证结果

| 验证 | 实测结果 |
|---|---|
| Debug 应用与测试包 | 构建成功。ARM64 应用 41 个 DEX、101,321 个类。测试包 7 个 DEX、1,972 个类。各包均未检出重复类或阶段 0 探针类。 |
| JVM | `:app` 908 项、`:ai` 87 项，共 995 项全部通过，零跳过。比 2A 增加 20 项。 |
| Android API 28 与 API 36 | 两台临时 ARM64 模拟器各 51 项全部通过，逐例核对成功状态，无跳过。 |
| 语言资源 | 六个目录各新增 28 个键，名称、数量和格式占位符一致。 |

**生成回放**　OpenAI Chat Completions、Responses、Claude、Google 都经过真实 `GenerationHandler`，使用本地固定响应。依次创建带工具的记账应用，用 `patch` 引入工具语法错误，`check` 得到 `FAIL` 和 `JS_SYNTAX`，`write` 修复后复查得到 `PASS`，前端和工具均在必测清单。两次候选 ID 不同，`status` 指向修复后的候选。设备夹具仅注入 QuickJS 编译检查器，不执行草稿。该回放不能推算线上准确率或 Token 成本。

**专项测试**　覆盖大文本分页、唯一替换、二进制复制和移动、超限或中断的流、过期引用、接管与撤销、确认后更换来源、缓存篡改、校验并发编辑和旧版复制。首轮发现无后缀工具入口被筛掉，已修正并验证两个工具共用同一入口只编译一次。

**构建环境**　Gradle 读取旧测试输出时遇到标记为 `dataless` 的编号副本。已经将存在对应原件的冲突生成物单独保存，重新构建并检查实际安装的 APK。副本产生原因尚未确定。

## 四、复测与剩余工作

以下命令需要已配置好 Android SDK、JDK、离线依赖和两台空白 ARM64 测试模拟器。按实际设备替换序列号，核对每台 `OK (51 tests)` 和 51 个成功状态。`phase1Fixture` 只影响测试进程。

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

系统选择器与弹窗已编译，授权逻辑用合成流覆盖，未逐屏点击。附件、生成物和下载可复用宿主流接口，尚未分别接入真实来源。资源与 SDK 扫描属于静态检查，不能证明动态依赖与页面行为正确。校验报告和短期授权目前保存在进程内，重启后须重新校验和授权。2C 将验证强制终止、重启和继续编辑。隔离运行、真实数据与密钥授权、人工与 Agent 发布统一复核仍按后续阶段处理。
