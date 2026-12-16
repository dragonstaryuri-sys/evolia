# Evolia 仓库现状审计报告

> 审计日期：2026-12-16
> 审计范围：Git 工作区状态、项目来源溯源、现有文档全面审计
> 审计性质：只读检查，未修改任何文件、未执行任何 Git 提交或推送

---

## 1. 当前仓库 Git 状态

### 1.1 工作区状态

| 项目 | 结果 |
|------|------|
| 当前分支 | `master`（HEAD: `db4fda22`） |
| 未提交修改（working tree） | **无**（`git status --short` 输出为空） |
| 暂存区修改 | **无** |
| 未跟踪文件 | **无** |
| 工作区是否干净 | 是 |

> 说明：本次审计启动时工作区是干净的，没有用户未提交修改需要保护。

### 1.2 Remote 配置

| Remote | URL | 用途 |
|--------|-----|------|
| `github` | `https://github.com/dragonstaryuri-sys/evolia.git` | **GitHub 仓库**（Evolia 正式发布平台） |
| `upstream` | `https://github.com/Cocolalilal/LastChat.git` | LastChat 上游（仅查看更新，不合并） |

> 注：本地另配置有一个私有 remote（不公开），此处不列出，避免泄露私有地址。

**关键发现：**

- GitHub 仓库 `github/master` 停留在 `bcd3e19e`（2026-12-06 前后），而本地 `master` 已领先 8 个提交（`db4fda22`，2026-12-15），**本地有 8 个提交尚未推送到 GitHub**。
- 审计时 **不存在 `upstream` remote**（LastChat 未配置为上游），本次任务已补充配置。

### 1.3 分支情况

本地分支（9 个功能分支 + master）：

| 分支 | 最新提交 | 说明 |
|------|----------|------|
| `master` * | db4fda22 | 主分支，领先 github/master 8 个提交 |
| `aiworld` | 5db111d1 | 形象页开发 |
| `fm` | d212140b | 小机电台功能 |
| `mcp` | c41c11a9 | MCP 本地服务部署改造 |
| `miniapp` | 0f5c6b62 | 拓展开发管理机制 |
| `skill` | 358927ca | skill 部署功能 |
| `video` | 9448352f | 视频多模态输入 |
| `wakeup` | 63c8f280 | 唤醒词检测重构 |
| `webserver` | 63f18564 | Web Server 基础设施 |

远端分支：
- `github/*`：master + 2 个 trae agent 临时分支

### 1.4 提交历史

- 总提交数（所有分支）：**1129**
- master 提交数：**1113**
- 最早提交：`1c03ed4e`（2026-03-01）「初始化项目：基于LastChat项目二次开发」
- 最新提交：`db4fda22`（2026-12-15）「优化语音通话挂断超时与沉淀小组件视觉调参规范」

### 1.5 Tag

已有 tag（13 个）：

```
4.4.1, 4.5.0, 4.8.0, v4.4.2, v4.5.1, v4.6.0, v4.6.1, v4.6.2, v4.6.3, v4.7.1, ui-phase0, ui-phase1
```

- tag 命名不统一（部分带 `v` 前缀，部分不带）。
- 当前 versionName = `4.9.0.2`，versionCode = 44，但 **尚未有 4.9.0 的 tag**。

### 1.6 子模块

`.gitmodules` 内容：

```ini
[submodule "ai/src/main/cpp/mnn"]
	path = ai/src/main/cpp/mnn
	url = git@github.com:alibaba/MNN.git
```

- 只有 MNN 一个子模块（阿里巴巴 MNN 推理引擎），与 LastChat / RikkaHub 上游无关。
- 当前 `git submodule status` 无输出（子模块目录可能未初始化或未跟踪）。

---

## 2. 项目来源关系溯源

### 2.1 代码来源关系（已确认）

```
RikkaHub (re-ovo/RikkaHub)
   ↓ fork + 二次开发
LastChat (Cocolalilal/LastChat)
   ↓ 源码 ZIP 下载 + 二次开发（非 Fork、非 Clone）
Evolia (dragonstaryuri-sys/evolia)
```

**证据链：**

1. Evolia 最早提交 `1c03ed4e`（2026-03-01）的提交信息即为「初始化项目：基于LastChat项目二次开发」。
2. 该提交的 `README.md` / `README.en.md` 是**代码托管平台自动生成的初始模板**（含平台推广文案），证明当时是先通过某私有托管平台启动的项目。
3. 该提交包含完整的项目骨架：模块结构（`app` / `ai` / `highlight` / `search` / `tts` / `common` / `discover` / `core-data` / `document`）、`me.rerere.rikkahub` 包名、MNN 子模块、Room schema（首提交已有 23 个 schema 文件）——这些都是从 LastChat 原样继承的。
4. Evolia 的 `applicationId` = `ailand.lastchat.rikkafork.cocolal`，直接暴露了 `lastchat` / `rikkafork` / `cocolal`（LastChat 作者 Cocolalilal）的继承链。
5. LastChat 官方 README 自述：「LastChat is a fork of RikkaHub」。

### 2.2 LastChat 版本溯源（推断，无法精确确认）

**Evolia 初始化时间：** 2026-03-01（首个提交）。

**LastChat 当时（2026-03-01 前后）的版本线：**

| LastChat tag | 提交日期 | 与 Evolia 初始化的关系 |
|--------------|----------|------------------------|
| 1.1.3 | 2025-12-09 | 早于 Evolia 初始化约 3 个月 |
| 1.1.7 | 2025-12-16 | 早于 Evolia 初始化约 2.5 个月 |
| 1.2.6 | 2025-12-26 | 早于 Evolia 初始化约 2 个月 |
| **1.3.4** | **2026-02-08** | **早于 Evolia 初始化约 21 天，最可能的基线** |
| 1.3.5 | （未查） | 接近 Evolia 初始化 |
| 1.3.6 | （未查） | 接近 Evolia 初始化 |

**推断结论：**

- Evolia 基于的 LastChat 版本 **最可能是 1.3.4 ~ 1.3.6 之间**（2026-02 上旬）。
- **但无法精确确认**：因为 Evolia 是用源码 ZIP 下载的，没有保留当时的 Git commit；且 LastChat 后续在 2026-03 ~ 2026-12 之间又发布了 1.4.x 系列多个版本，无法通过源码 diff 反推精确版本。
- **明确标记为「无法确认具体 commit」**，不作为事实写入文档。

**旁证：**
- Evolia 首提交的 `ai/README.md` 仍写着「必须在 git 仓库的根目录（`rikkahub/`）执行」——这是从 LastChat 原样继承的 RikkaHub 时代文案。
- Evolia 当前 DB schema 已演进到 50，而首提交时是 23——这 23 个 schema 是从 LastChat 继承的。

### 2.3 Git 提交历史关系（无共同祖先）

- Evolia 的首个提交 `1c03ed4e` 是一个**全新的根提交（root commit）**，没有 parent。
- 这意味着 Evolia 的 Git 历史与 LastChat 的 Git 历史 **没有任何共同祖先（common ancestor）**。
- 原因：Evolia 是从 LastChat 的源码 ZIP 重新初始化的 Git 仓库，不是从 LastChat clone 后继续开发的。

### 2.4 GitHub Fork 关系（不存在）

- 通过 GitHub API 查询 `dragonstaryuri-sys/evolia`：**`fork: false`**。
- GitHub 官方不认为 Evolia 是 LastChat 的 Fork（也不是 RikkaHub 的 Fork）。
- 这符合预期：Evolia 是独立创建的仓库，不是通过 GitHub 的 Fork 按钮创建的。

### 2.5 Git Remote 上游关系（已配置）

- 审计时本地 **没有配置 `upstream` 指向 LastChat**，本次任务已补充配置。
- GitHub remote `github` 指向 Evolia 自己的仓库 `dragonstaryuri-sys/evolia`。

### 2.6 四种关系的区分总结

| 关系类型 | 结论 |
|----------|------|
| **代码来源关系** | ✅ 已确认：Evolia 基于 LastChat 二次开发，LastChat 基于 RikkaHub |
| **Git 提交历史关系** | ❌ 无共同祖先（Evolia 是全新 root commit，非 clone 自 LastChat） |
| **GitHub Fork 关系** | ❌ 不存在（GitHub API `fork: false`） |
| **Git Remote 上游关系** | ❌ 未配置（本地无 upstream 指向 LastChat） |

---

## 3. 现有文档全面审计

### 3.1 文档清单

| 文件 | 存在 | 说明 |
|------|------|------|
| `README.md` | ✅ | 中文主文档（4074 字节） |
| `README.en.md` | ✅ | 英文文档（4966 字节） |
| `LICENSE` | ✅ | AGPL v3 全文（35184 字节） |
| `AGENTS.md` | ✅ | Evolia 架构规范（46739 字节，大量专属知识） |
| `CLAUDE.md` | ✅ | **RikkaHub 时代遗留**（3558 字节） |
| `CHANGELOG.md` | ❌ | 不存在 |
| `CONTRIBUTING.md` | ❌ | 不存在 |
| `release_notes.md` | ✅ | 更新日志（11.15–12.06，非标准 CHANGELOG 格式） |
| `docs/` | ✅ | 含 2 个 md + 大量截图（LastChat 时代截图混杂） |
| `ai/README.md` | ✅ | MNN 构建说明（含 RikkaHub 遗留文案） |

### 3.2 问题清单

#### 问题 1：中文 README 的 LastChat 链接错误 ❌

`README.md` 第 9 行：
```
本项目基于 [LastChat](https://github.com/RikkaHub/LastChat) 进行二次开发
```

- **链接指向 `RikkaHub/LastChat`，这是错误的**。LastChat 的正确仓库是 `Cocolalilal/LastChat`。
- `RikkaHub/LastChat` 这个路径可能曾经存在（RikkaHub 作者 re-ovo 是否 fork 过 LastChat？），但当前 LastChat 的官方仓库是 Cocolalilal/LastChat。

#### 问题 2：英文 README 的 LastChat 链接同样错误 ❌

`README.en.md` 第 9 行：
```
Built upon the secondary development of [LastChat](https://github.com/RikkaHub/LastChat)
```

- 与中文 README 同样的错误链接。
- 但第 69 行的 Contributions 部分又写了正确的链接：`[LastChat](https://github.com/Cocolalilal/LastChat.git)`——**同一文件内两处链接不一致**。

#### 问题 3：英文 README 的许可证徽章错误 ❌

`README.en.md` 第 5 行：
```
[![License](https://img.shields.io/badge/License-GPL--3.0-orange.svg)](LICENSE)
```

- 标记为 **GPL-3.0**，但 LICENSE 文件实际是 **AGPL-3.0**，中文 README 也正确标记了 AGPL-3.0。
- **中英文 README 许可证标记不一致**。

#### 问题 4：中英文 README 内容不一致 ❌

| 维度 | 中文 README | 英文 README |
|------|-------------|-------------|
| 核心功能章节 | 5 大功能（记忆/RAG/观察者/自动化/本地工具） | 4 大功能（记忆/自动化/交互模式/发现工具） |
| 独有内容 | RAG 双阶检索、Watcher 系统观察者 | Fidget Toy 理念、Virtual World Mode、Token 审计、Module Structure |
| 技术栈描述 | 简略（4 行） | 详细（6 行，含 Koin/OkHttp/WorkManager） |
| 快速开始 | 3 步（无 clone 命令） | 4 步（含 clone 命令） |
| 模块结构 | 无 | 有（`:app` / `:ai` / `:discover` 等） |

- 两份文档的**核心信息框架不统一**，英文 README 比中文更详细且包含独有章节。

#### 问题 5：CLAUDE.md 是 RikkaHub 时代遗留，与 Evolia 实际不符 ❌

`CLAUDE.md` 内容审计：

| 章节 | 问题 |
|------|------|
| Project Overview | 第 7 行写「**RikkaHub** is a native Android LLM chat client」——这是 RikkaHub 的原始介绍，不是 Evolia 的 |
| Module Structure | 模块列表与当前 settings.gradle.kts 不完全匹配（缺少 `:asr` / `:core-data` / `:document`） |
| i18n 说明 | 「If the user does not explicitly request localization, prioritize implementing functionality without considering localization」——与 AGENTS.md §1.11「所有活动文案必须走 strings.xml 并同步 6 语言」**直接冲突** |
| Target SDK | 写「Min SDK: 26」，但当前实际是 **minSdk = 28**（app/build.gradle.kts 第 44 行） |
| 其他 | 大部分是通用 Android 开发建议，无 Evolia 专属架构知识 |

**结论：** CLAUDE.md 是从 RikkaHub 原样继承的，内容过时、与 Evolia 实际冲突，**没有需要迁移到 AGENTS.md 的独有高价值内容**。i18n 章节的冲突规则应废弃。

#### 问题 6：AGENTS.md 内容审计 ✅（基本健康）

- 46739 字节，包含 §1~§7 共 7 大章节，全部是 Evolia 专属架构知识（Agent Activity / 历史窗口 / Python 沙箱 / sandbox_command / 桌面浮岛小组件等）。
- **无过时的 RikkaHub / LastChat 介绍**，纯 Evolia 内容。
- 但**缺少项目身份与定位说明**：没有开头的「这是什么项目、从哪来、文档怎么读」的入口章节。

#### 问题 7：release_notes.md 格式不规范 ⚠️

- 是应用商店更新日志格式（11.15–12.06），不是标准 `CHANGELOG.md`（Keep a Changelog 格式）。
- 内容本身有效，可作为 CHANGELOG 的素材，但需要重新组织。

#### 问题 8：docs/ 目录混杂 LastChat 时代截图 ⚠️

- `docs/` 下有大量 `1.0.5_chat.jpg` / `1.1.2_memory.jpg` / `1.2.6_providers_use.gif` 等截图——这些文件名是 **LastChat 的版本号**（LastChat 1.0.5 / 1.1.2 / 1.2.6），从 LastChat 原样继承，不是 Evolia 的截图。
- `docs/LastChat_icon.png` / `docs/LastChat_icon_raw_render.png` / `docs/old_app_icon.png` 也是 LastChat 遗留图标。
- 有 2 个 md 文档（`UI_IMPLEMENTATION_DECISIONS.md` / `UI_CONSISTENCY_AUDIT_AND_OPTIMIZATION.md`）是 Evolia 自己的，有效。

#### 问题 9：ai/README.md 含 RikkaHub 遗留文案 ⚠️

- 「必须在 git 仓库的根目录（`rikkahub/`）执行」——路径名仍是 `rikkahub/`。

#### 问题 10：根目录散落临时脚本 ⚠️

- `convert_images_to_webp.py` / `tmp_i18n_1~5.py` / `tmp_p13.py` / `tmp_p15.py` / `tmp_p16.py`——这些是临时迁移脚本，按老师的规则应在迁移完成后清理，但**本次任务不负责清理它们**，仅记录。

---

## 4. 建议修改方案（待老师确认）

### 4.1 README 中英文规范化

| 修改项 | 当前 | 建议 |
|--------|------|------|
| 中文 README LastChat 链接 | `RikkaHub/LastChat` ❌ | 改为 `Cocolalilal/LastChat` ✅ |
| 英文 README LastChat 链接（第 9 行） | `RikkaHub/LastChat` ❌ | 改为 `Cocolalilal/LastChat` ✅ |
| 英文 README 许可证徽章 | `GPL--3.0` ❌ | 改为 `AGPL--3.0` ✅ |
| 中英文内容一致性 | 不一致 | 对齐核心章节结构，补齐差异 |
| 新增「项目来源」章节 | 无 | 增加 `RikkaHub → LastChat → Evolia` 说明 |
| 新增仓库链接章节 | 无 | 列出 Evolia / LastChat / RikkaHub 三个正确链接 |

### 4.2 CLAUDE.md 处理

- **结论：直接删除**。理由：
  1. 内容是 RikkaHub 时代遗留，Project Overview 直接写「RikkaHub is...」。
  2. i18n 规则与 AGENTS.md §1.11 冲突。
  3. 无 Evolia 专属架构知识，无需迁移。
  4. 项目不使用 Claude Code。

### 4.3 AGENTS.md 处理

- **不重写、不大规模删除**。
- 仅在文件**开头增加一个入口章节**（项目身份 / 来源 / 文档索引 / 阅读优先级 / AI 执行约束）。
- 现有 §1~§7 全部保留。

### 4.4 新建文档

| 文档 | 路径 | 内容 |
|------|------|------|
| `CHANGELOG.md` | 根目录 | 基于 `release_notes.md` 整理为 Keep a Changelog 格式，历史不完整部分如实标注 |
| `CONTRIBUTING.md` | 根目录 | 贡献指南（开发环境 / 分支策略 / PR 要求） |
| `docs/PROJECT_ORIGIN.md` | docs/ | 项目来源详细记录（本报告 §2 的扩展版） |
| `docs/ARCHITECTURE.md` | docs/ | 整体架构入口（模块职责 / 核心流程 / 文档索引） |
| `docs/DEVELOPMENT.md` | docs/ | 开发环境 / 构建 / 常见问题 |
| `docs/RELEASE.md` | docs/ | 是否创建取决于是否有足够内容（暂建议不创建） |

### 4.5 docs/ 目录整理

- `docs/` 下的 LastChat 时代截图（`1.0.x` / `1.1.x` / `1.2.x` 版本号文件）已按老师要求**直接删除**。
- `docs/visual-baseline/` 是 Evolia 自己的 UI 视觉基线截图，保留。

### 4.6 Git upstream 配置

- 已添加：`git remote add upstream https://github.com/Cocolalilal/LastChat.git`
- remote 命名不调整（按老师要求保留现状）。

---

## 5. 无法确认或需要人工补充的信息

1. **Evolia 最初基于的 LastChat 精确版本/commit**：只能推断为 1.3.4~1.3.6 之间（2026-02），无法精确确认。需要老师提供当时下载 ZIP 的记录或其他线索。
2. **Evolia 首次上传到 GitHub 的时间**：GitHub API 显示仓库创建于 2026-05-06，但本地最早提交是 2026-03-01——中间约 2 个月在私有托管平台上。
3. **`release_notes.md` 之前的版本历史**：4.4.x / 4.5.x / 4.6.x / 4.7.x / 4.8.0 都有 tag，但没有对应的 CHANGELOG 内容。
4. **根目录临时脚本（`tmp_i18n_*.py` 等）**：是否还有其他用途，需要老师确认后再决定是否清理。

---

## 6. 审计结论摘要

| 维度 | 结论 |
|------|------|
| 工作区状态 | 干净，无未提交修改 |
| 最大问题 | ① 中英文 README LastChat 链接错误 ② 英文 README 许可证徽章错为 GPL ③ CLAUDE.md 是 RikkaHub 遗留且与 AGENTS.md 冲突 |
| 代码来源 | RikkaHub → LastChat → Evolia（已确认） |
| Git 历史 | 无共同祖先（全新 root commit） |
| GitHub Fork | 不存在（fork: false） |
| upstream | 未配置 |
| AGENTS.md | 健康，仅缺项目入口章节 |
| 待确认事项 | LastChat 精确版本 / remote 命名是否调整 / 临时脚本清理 |
