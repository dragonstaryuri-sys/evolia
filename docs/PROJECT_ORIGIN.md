# Evolia 项目来源溯源

> 本文档记录 Evolia 的代码来源、继承关系与历史背景，供后续开发者快速理解项目血统。
> 审计日期：2026-12-16。所有结论均有可验证的证据，无法确认的部分已明确标注。

---

## 1. 继承关系总览

```
RikkaHub ──fork──▶ LastChat ──源码 ZIP 二开──▶ Evolia
(re-ovo)        (Cocolalilal)        (dragonstaryuri-sys)
```

| 项目 | 仓库 | 角色 | 许可证 |
|------|------|------|--------|
| RikkaHub | <https://github.com/re-ovo/RikkaHub> | 整条技术链的源头：原生 Android LLM 聊天客户端 | AGPL-3.0 |
| LastChat | <https://github.com/Cocolalilal/LastChat> | 基于 RikkaHub fork 的二次开发项目 | AGPL-3.0 |
| **Evolia** | <https://github.com/dragonstaryuri-sys/evolia> | **本项目**：基于 LastChat 源码二次开发的 AI 陪伴应用 | AGPL-3.0 |

---

## 2. 四种「关系」的严格区分

这是本项目最容易混淆的一点，必须分开理解：

| 关系类型 | 是否成立 | 说明 |
|----------|----------|------|
| **代码来源关系** | ✅ 成立 | Evolia 的代码确实基于 LastChat 二次开发，LastChat 基于 RikkaHub |
| **Git 提交历史关系** | ❌ 不成立 | Evolia 的首个提交 `1c03ed4e`（2026-03-01）是**全新 root commit**，与 LastChat 的 Git 历史**没有共同祖先** |
| **GitHub Fork 关系** | ❌ 不成立 | 通过 GitHub API 查询 `dragonstaryuri-sys/evolia`，`fork: false`。GitHub 不将其识别为任何上游的 Fork |
| **Git Remote 上游关系** | ⚠️ 已配置 | 本仓库已将 `upstream` remote 指向 LastChat（仅用于查看上游更新，不用于合并） |

**为什么代码同源但 Git 无共同祖先？**

因为 Evolia 当初是通过 **LastChat 源码 ZIP**（而非 `git clone` / GitHub Fork）获取的代码，随后在本地 `git init` 重新初始化了仓库。这意味着：

- ✅ 代码层面：Evolia 与 LastChat 同源，可以追溯模块、包名、架构的继承。
- ❌ Git 层面：无法通过 `git merge upstream/master` 直接合并上游更新（会产生 unrelated histories 问题）。
- ❌ GitHub 层面：仓库主页不会显示「Forked from Cocolalilal/LastChat」标识。

---

## 3. 代码继承的证据

以下证据均可在当前仓库中直接验证：

| 证据 | 位置 | 说明 |
|------|------|------|
| 应用 applicationId | `app/build.gradle.kts` 第 43 行 | `ailand.lastchat.rikkafork.cocolal` —— 直接包含 `lastchat` / `rikkafork` / `cocolal`（LastChat 作者 ID） |
| 首个提交信息 | `git show 1c03ed4e` | 「初始化项目：基于LastChat项目二次开发」（2026-03-01） |
| 首提交 README | `git show 1c03ed4e:README.md` | 代码托管平台自动生成的初始模板（含平台推广文案），证明项目先在某私有托管平台启动 |
| 包名结构 | `app/src/main/java/me/rerere/rikkahub/` | 沿用 RikkaHub 的 `me.rerere.rikkahub` 包名未改 |
| MNN 子模块 | `.gitmodules` | `ai/src/main/cpp/mnn` 指向 `alibaba/MNN`，从 LastChat 原样继承 |
| DB Schema | `app/schemas/me.rerere.rikkahub.data.db.AppDatabase/` | 首提交已有 23 个 schema 文件（从 LastChat 继承），当前已演进到 50 |

---

## 4. LastChat 基线版本溯源

### 4.1 时间线对照

| 事件 | 日期 |
|------|------|
| Evolia 首个提交（`1c03ed4e`） | **2026-03-01** |
| LastChat tag `1.3.4` 发布 | 2026-02-08 |
| LastChat tag `1.3.6` | 2026-02（接近） |
| LastChat tag `1.4.0` | 2026 年中 |
| LastChat 当前 HEAD（`LastChat` 分支） | 2026-12-15 |

### 4.2 推断结论

- Evolia 获取 LastChat 源码 ZIP 的时间窗口是 **2026-02-08 ~ 2026-03-01** 之间。
- 对应的 LastChat 版本 **最可能是 1.3.4 ~ 1.3.6**。
- **但无法精确确认具体 commit**：因为当时是 ZIP 下载，没有保留 Git commit hash；且 LastChat 在 2026-03 之后又快速迭代了 1.4.x 系列，无法通过源码 diff 反推精确基线。

### 4.3 明确不做的事

- ❌ 不在 README 或任何文档中填写「基于 LastChat 1.3.5」这类未经证实的版本号。
- ❌ 不通过 `git merge upstream` 强行制造共同历史。
- ❌ 不将 Evolia 仓库在 GitHub 上重新创建为 Fork。

---

## 5. Evolia 自身的发布历史

| 阶段 | 平台 | 说明 |
|------|------|------|
| 2026-03 ~ 2026-05 | 私有托管平台（不公开） | 项目早期在私有平台启动，地址不公开 |
| 2026-05-06 起 | **GitHub**（`github.com/dragonstaryuri-sys/evolia`） | GitHub 仓库创建日期（API 可查），当前正式发布平台 |

**当前 remote 配置（公开部分）**：

| Remote | URL | 指向 |
|--------|-----|------|
| `github` | `https://github.com/dragonstaryuri-sys/evolia.git` | GitHub（当前正式发布） |
| `upstream` | `https://github.com/Cocolalilal/LastChat.git` | LastChat（仅查看上游更新） |

> 注：本地另配置有一个私有 remote（不公开），此处不列出，避免泄露私有地址。

---

## 6. 许可证说明

- **Evolia**：AGPL-3.0（与 LastChat / RikkaHub 保持一致）。
- **传染性条款**：AGPL-3.0 要求基于本项目的衍生作品同样以 AGPL-3.0 开源，且网络服务场景也触发开源义务。
- **第三方素材**：Evolia 内置的第三方依赖、图标、字体（如 `assets/fonts/` 下的 GWMSansUI）、模型文件（`assets/sensevoice/`、`assets/kws/`）各有独立许可证，**不随本项目的 AGPL-3.0 自动授权**。商用前请逐一确认。

---

## 7. 无法确认 / 需要人工补充的信息

1. **LastChat 精确基线版本**：仅能推断为 1.3.4~1.3.6，需要用户提供当时下载 ZIP 的记录。
2. **私有托管平台的早期提交历史**：项目 2026-03 ~ 2026-05 期间在私有平台上的发布记录，如需补充到 CHANGELOG.md，由用户决定是否公开。
