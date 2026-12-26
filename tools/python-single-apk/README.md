# 方案 C · 单 APK 的 Python 隔离运行

普通用户只安装一份匹配设备的 Evolia 主 APK。ARM64 设备可选 `*_arm64-v8a-debug.apk`，不确定架构时可选 `*_universal-debug.apk`。测试 APK 仅供自动化测试。曾经安装的独立 Python 组件不会被新版本调用，也不会自动卸载。保留主应用数据即可升级。

## 运行链

| 阶段 | 行为和边界 |
|---|---|
| C1 构建与加载 | [Gradle 任务](../../app/build.gradle.kts) 将 Chaquopy 当次变体的合并资产交给[打包脚本](../../app/src/isolated/package_runtime.py)。Python 3.11 通过 zipimport 读取 APK 的 `assets/py`，原生模块由[索引加载器](../../app/src/isolated/bootstrap.py)在安装器提供的库目录中解析。依赖现有 Chaquopy 17.1.0 的归档布局，升级需重跑下列检查。 |
| C2 文件 | [文件适配](../../app/src/main/python/isolated_files.py) 在内存中维护 `/work` 与临时目录 `/tmp`，适配常用的 open、pathlib、目录操作、临时文件及部分描述符接口。主应用只发送当前助手工作目录的快照，原始附件仍须显式导入。 |
| C3 联网 | 在主助手设置的执行环境中开启 Python 后，可单独允许联网。权限默认关闭，保存在本机独立 DataStore，绑定完整助手 ID 和授权代次。关闭 Python、切换主助手、撤销授权后，旧任务不能借重新授权恢复资格。 |
| C4 工具与开发设置 | `eval_python` 统一走 [PythonExecution](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/PythonExecution.kt)。Debug 的扩展开发开关另行授权，既不需要启动 Python 也不授予 Python 网络权限。保留原有临时会话、历史消息和主助手限制。 |
| C5 回归 | 普通计算按需加载绘图库。每个任务单独建立进程，失败、取消和超时均需回收该进程。下文记录测试范围。 |
| C6 移除双包 | 原独立 APK 模块、跨包签名权限、包查询、旧的宿主执行分支和需要旧安装包的探针均已移除。保留主应用包名、版本号和签名配置。 |

### 隔离和提交

早期实验中，默认 AndroidPlatform 在 API 28 和 36 的隔离进程内都未能初始化。正式方案避免访问宿主偏好设置和私有解压目录。安全边界由 [Android 隔离服务](https://developer.android.com/guide/topics/manifest/service-element#isolated) 和主应用校验共同提供。Python 层路径适配只解决文件兼容性。

1. [客户端](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/PythonWorkerClient.kt) 检查服务启用、未导出及隔离标记，显式绑定同 APK 的 `:python` 服务。服务检查调用 UID 和 `Process.isIsolated()`，每个实例只接受一次运行。仅绑定握手可重试。
2. [交换协议](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/wire/PythonExchange.kt) 使用套接字流，不传宿主目录句柄。代码和结果各限 1 MiB，文件树限 4096 项、32 层、128 MiB。临时文件及绘图配置也消耗进程内存配额，不返回主应用。路径使用标准 UTF-8，拒绝越界、重复、链接和特殊文件。
3. [执行服务](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/IsolatedPythonService.kt) 启动全新解释器。通信超时默认 75 秒。主应用取消会中断通信并回收进程，未确认旧进程退出时拒绝下一次执行。失败不会在宿主重放。
4. 主应用校验暂存目录。仅成功结果可发布，执行期间原目录发生变化时拒绝覆盖。[工作目录事务](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/PythonWorktree.kt) 使用摘要、切换日志及旧目录完成恢复。只有新增或内容变化的文件生成链接。

### 兼容范围

- `/work` 可在成功调用之间保留文件，Python 对象和进程状态不保留。沿用原助手 ID 前四位的目录规则，前缀冲突仍可能共用文件目录。不能把它当作区分两个不可信用户的安全边界。
- 不提供通用 POSIX 文件系统，依赖真实路径的原生库、mmap、外部进程和任意系统文件描述符不保证可用。对原生库优先使用字节流。Pillow 仍需先用 `sandbox_command convert` 转换 WebP。离线依赖由构建决定。
- [网络代理](../../app/src/main/java/me/rerere/rikkahub/data/ai/tools/python/PythonNetwork.kt) 适配 `requests` 和 `urllib.request.urlopen` 常见读取。只接受公网域名的 HTTPS 443 GET/HEAD，限制头部，拒绝 IP 字面量、非公网解析地址和重定向。不提供宿主 Cookie、凭证、任意套接字或上传接口。每次脚本最多 8 次请求，单个响应最多 4 MiB，累计最多 8 MiB，单次请求超时 10 秒。Python 端读取完整受限响应，不提供真正的流式传输。
- 联网后 URL 和允许的请求头仍可携带沙箱数据。只应为可信脚本开启。撤销会阻止后续请求和未返回的响应，无法撤回已经外发的内容。草稿测试的敏感数据确认与此权限分离。
- 沙箱会整体复制和校验，较大文件和临时数据会增加内存及磁盘开销。交换配额不等同于解释器内存上限。未验证真机内存峰值、所有第三方库、非 ARM64 运行、真实网络或 Release 混淆包。

## 复测

```sh
sh gradlew :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :ai:testDebugUnitTest
python3 tools/python-single-apk/verify.py app/build/outputs/apk/debug/*.apk
```

以下使用无个人数据的 ARM64 测试模拟器，`ANDROID_SERIAL` 指向该设备。不要在日用手机上运行专用测试。

```sh
adb -s "$ANDROID_SERIAL" install -r -t app/build/outputs/apk/debug/*_arm64-v8a-debug.apk
adb -s "$ANDROID_SERIAL" install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s "$ANDROID_SERIAL" shell am instrument -w -r -e phase1Fixture true \
    -e class me.rerere.rikkahub.data.ai.tools.python.PythonWorkerCompatibilityTest \
    ailand.lastchat.rikkafork.cocolal.debug.test/androidx.test.runner.AndroidJUnitRunner
```

参见[完整回放和重启恢复命令](../../docs/extension-development/runtime-results.md#5-复测入口)。[专项用例](../../app/src/androidTest/java/me/rerere/rikkahub/data/ai/tools/python/PythonWorkerCompatibilityTest.kt)使用合成文件和本地网络响应，覆盖两种 Excel 写入器、Word、PPT、PDF、Pandas、NumPy、绘图、Pillow、私有标记不可读、直接套接字受阻、受控联网和撤销、跨任务持久化、目录清理、中文及表情文件名、2 MiB 随机读写、只读描述符、配额拒绝、宿主并发修改、脚本失败回滚、忙循环超时、取消、连续调用和真实工具链接。

## 本轮记录

- ARM64 的 Android 9、16 模拟器均通过全部 7 项 Python 专项测试。回归时仅安装主应用和仪器测试包。覆盖安装保留了沙箱合成标记。随后卸载测试包，两台设备都能单独冷启动主 APK。早期用于验证加载器的固定探针已归档，以上用例直接走正式代码。
- 最终构建的 4 次简单任务端到端耗时在 API 28 为 1285、1420、1318、1463 ms，在 API 36 为 478、535、465、450 ms。计时包含进程绑定、执行、回收和文件核对。该样本只描述当次环境，不能用于估算真机分位数。
- [产物检查](verify.py)逐包检查主要资源、ABI、原生依赖、索引目标、重复 DEX 类及历史探针。每个 ABI 有 147 个索引条目。其余结果见[实施总结](../../docs/extension-development/delivery.md#4-实测结果)。
