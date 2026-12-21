# Evolia 开发指南

> 本文档记录本地开发环境、构建方式与常见问题。所有命令与路径已对照项目实际配置核实。

---

## 1. 环境要求

| 工具 | 版本 | 说明 |
|------|------|------|
| Android Studio | Ladybug (2024.2.1) 或更高 | 官方推荐 |
| JDK | **17**（Temurin） | CI 与本地构建统一使用 17 |
| Gradle | **8.14**（wrapper 自带） | 无需单独安装，用 `./gradlew` 即可 |
| Android SDK | compileSdk = 36 | 需安装 API 36 平台 |
| Python | **3.11** | Chaquopy 构建工具与 APK 内解释器的主、次版本须一致 |
| NDK | 按需 | 仅修改 `ai/src/main/cpp/` 下 MNN C++ 代码时需要 |

**环境变量**：

- `local.properties` 中配置 `sdk.dir` 指向 Android SDK 目录（已在本地配置，不入库）。
- 若需构建 MNN 原生库，另需配置 `ANDROID_NDK` 环境变量（见 `ai/README.md`）。

---

## 2. 获取源码

```bash
git clone https://github.com/dragonstaryuri-sys/evolia.git
cd evolia
```

**子模块初始化**（MNN 推理引擎，仅修改 C++ 时需要）：

```bash
git submodule update --init --recursive
```

> 注意：必须在仓库根目录执行，不要在 `ai/src/main/cpp/mnn` 目录下执行。

---

## 3. 常用构建命令

Windows PowerShell（本仓库开发环境）：

```powershell
# 编译 Debug APK
.\gradlew :app:assembleDebug

# 编译 Release APK（需要签名配置）
.\gradlew assembleRelease

# 运行全部单元测试
.\gradlew test

# 运行特定模块的单元测试
.\gradlew :app:testDebugUnitTest
.\gradlew :ai:testDebugUnitTest

# 清理构建产物
.\gradlew clean
```

macOS / Linux：

```bash
sh gradlew :app:assembleDebug
sh gradlew :app:testDebugUnitTest :ai:testDebugUnitTest :app:assembleDebugAndroidTest
sh gradlew test
```

`:app:assembleDebug` 生成主应用 Debug APK。运行 `sh gradlew assembleDebug` 可覆盖 CI 的完整构建范围，包括各库的 AAR。`:common` 通过本地仓库传递 `common/libs/libwebrtc.aar`，由应用打包 WebRTC。请保留仓库中的该文件，避免将其作为直接文件依赖嵌入 `common.aar`。全仓示例测试的已知问题见[扩展开发验收记录](extension-development/phase12-15.md)。

GitHub Actions 直接从官方仓库解析 KSP 等插件和依赖，跳过本机 Maven 缓存仓库和阿里云镜像。本地构建仍可使用镜像。排查仓库差异时可设置 `GITHUB_ACTIONS=true` 并使用独立的 `GRADLE_USER_HOME`。

---

## 4. 签名与密钥

- Release 从根目录的 `local.properties` 读取 `storeFile`、`storePassword`、`keyAlias` 和 `keyPassword`。缺少有效签名配置时，构建会中止。
- **不要**将 `local.properties`、真实的 `secrets.properties` 或密钥文件提交到仓库。
- Debug 首次构建时，Android Gradle 插件会在默认路径创建调试密钥。即使文件尚不存在，也要保留该路径。

---

## 5. 代码规范（与 AGENTS.md 对齐）

### 5.1 文案国际化

- 所有新增/修改的 UI 文案必须走 `strings.xml` 资源。
- 必须同步 **6 个语言目录**：`values` / `values-zh` / `values-zh-rTW` / `values-ja` / `values-ko-rKR` / `values-ru`。
- **禁止**在 Kotlin 代码或 Compose 中硬编码展示文案（调试日志除外）。

### 5.2 数据库

- 所有数据库 I/O 必须在 `Dispatchers.IO` 执行。
- Room Schema 变更必须提供 **非破坏性 Migration**（禁止 `fallbackToDestructiveMigration`）。
- Schema 导出文件在 `app/schemas/me.rerere.rikkahub.data.db.AppDatabase/`，新增版本时必须同步生成对应 JSON。

### 5.3 UI

- 遵循 Material 3 设计原则，复用 `ui/components/` 下已有组件。
- 所有新增/修改 UI 必须检查浅色与深色模式。
- Compose 状态管理遵循项目现有 ViewModel + StateFlow 模式。

### 5.4 AI 工具与活动事件

- 新增工具时，活动展示文案走 `ToolActivityCopy.kt` 的逐工具映射或通用句式，不要硬编码。
- 活动事件上报走 `ActivitySink`，禁止伪造无法从真实执行流程确认的状态（详见 `AGENTS.md` §1）。

---

## 6. 常见问题

### Q1：构建时提示 SDK / NDK 版本不匹配

检查 `local.properties` 的 `sdk.dir` 是否指向正确的 Android SDK；若涉及 MNN C++，确认 `ANDROID_NDK` 已配置。

### Q2：单元测试失败但本地手动运行正常

可能是 Room schema 校验失败。确认新增 Migration 后已运行 `./gradlew :app:testDebugUnitTest` 生成最新 schema JSON，并提交到 `app/schemas/`。

### Q3：Chaquopy / Python 沙盒相关报错

构建提示找不到 Python 3.11 时，可用 `CHAQUOPY_BUILD_PYTHON` 指定解释器绝对路径。GitHub Actions 的 Linux 构建在未指定解释器时会查找 `RUNNER_TOOL_CACHE` 中与运行器架构匹配的 Python 3.11。运行 `sh gradlew :app:findDebugPythonCommand` 后可在 `app/build/python/findCommand/debug/command.txt` 核对实际命令。

Chaquopy 的 Pillow **未编译 libwebp**，无法直接打开 webp 文件。需要 PNG 时由 agent 调用 `sandbox_command convert <file>`（详见 `AGENTS.md` §5.3）。

Python 已打入主 APK。以 ARM64 Debug 为例，先将 `ANDROID_SERIAL` 设为专用测试设备，再执行以下命令。

```sh
sh gradlew :app:assembleDebug
python3 tools/python-single-apk/verify.py app/build/outputs/apk/debug/*.apk
adb -s "$ANDROID_SERIAL" install -r -t app/build/outputs/apk/debug/*_arm64-v8a-debug.apk
```

匹配设备 ABI 的主 APK 只需安装一份。旧独立组件不会被调用，升级不需要清空主应用数据。开发者运行仪器测试才需要另装 Android 测试包。遇到加载失败先检查构建期的 Python 3.11、原生库和 ABI 索引，禁止在主进程重试。参见[单包运行和验证](../tools/python-single-apk/README.md)。

主助手的工具设置中有两个独立授权。执行环境下的 Python 联网默认关闭，只支持受限的公网 HTTPS 请求。扩展分组的“扩展开发”仅 Debug 提供，关闭后停止新增注入，保留对话、已安装版本和历史草稿。

### Q4：如何添加上游 LastChat 的更新参考

```bash
git fetch upstream --tags
# 仅查看，不合并
git log upstream/LastChat --oneline -20
```

> 由于 Evolia 与 LastChat 无共同 Git 历史，**不要**直接 `git merge upstream/LastChat`。如需移植上游特性，以文件为单位手工挑选。

---

## 7. CI / CD

- GitHub Actions 配置：`.github/workflows/android.yml`（push 到 master / tag `v*` / PR 触发 Debug 构建）。
- Release 构建：`.github/workflows/release.yml`（手动触发，`workflow_dispatch`）。
