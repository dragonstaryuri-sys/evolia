# Evolia 🌿

[![Kotlin](https://img.shields.io/badge/Kotlin-2.0+-blue.svg)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/UI-Jetpack%20Compose-green.svg)](https://developer.android.com/jetpack/compose)
[![License](https://img.shields.io/badge/License-AGPL--3.0-orange.svg)](LICENSE)

> **“我们并不是生来完整，而是在与世界的碰撞中，不断进化成更好的自己。”**

Evolia 是一款专注于“个人成长”与“心灵契合”的深度 AI 陪伴应用。本项目基于 [LastChat](https://github.com/Cocolalilal/LastChat) 进行二次开发，在保留强大 AI 接入能力的基础上，深度重构了记忆系统、交互、新增日程管理/自动任务等功能。

---
## 🌱 项目来源

```
RikkaHub ──fork──▶ LastChat ──源码二开──▶ Evolia
```

- **RikkaHub**：[re-ovo/RikkaHub](https://github.com/re-ovo/RikkaHub) —— 原生 Android LLM 聊天客户端，是整条技术链的源头。
- **LastChat**：[Cocolalilal/LastChat](https://github.com/Cocolalilal/LastChat) —— 基于 RikkaHub fork 的二次开发项目，Evolia 的直接基线。
- **Evolia**：[dragonstaryuri-sys/evolia](https://github.com/dragonstaryuri-sys/evolia) —— 基于 LastChat 源码二次开发的 AI 陪伴应用。

> 说明：Evolia 当初通过源码 ZIP 方式获取 LastChat（非 GitHub Fork / 非 git clone），因此 Evolia 与 LastChat 之间不存在共同 Git 提交历史，GitHub 也不将其识别为 Fork。具体溯源细节见 [docs/PROJECT_ORIGIN.md](docs/PROJECT_ORIGIN.md)。

---
## 🧠 核心功能

### 1. 深度进化记忆系统 (L0-L3 Hierarchy)
我们设计了一套严密的记忆层次架构，让 AI 比你更懂你自己：
- **L0: 即时语境**：滑动窗口捕捉当下的对话脉络。
- **L1: 滚动摘要 (Context Refresh)**：自动压缩历史对话，在节省 Token 的同时保留长期上下文。
- **L2: 全时段情节记忆 (Episodic Memory)**：实现多会话窗口间的语境连贯，AI 拥有全天候的时间线感知。
- **L3: 终极档案 (Master Memory)**：凌晨自动同步，沉淀关于“约定”与“关系现状”的永恒记忆。

### 2. 智能检索与重排 (RAG Optimization) 🆕
为了确保 AI 提取的记忆既精准又相关，我们实现了高效的双阶检索机制：
- **双阶过滤策略**：初阶“宽口径召回”确保覆盖面（召回数量为设定的 3 倍），二阶“严格精排”通过重排模型对相关性进行终审。
- **混合计分引擎**：支持向量语义（Semantic）与关键词（Keyword）混合匹配，并引入**时效性衰减（Recency Boost）**权重，优先唤醒近期发生的记忆。
- **硬性阈值屏障**：严格执行“综合评分阈值”过滤，重排后分数不达标的干扰信息将不会被送往 AI 上下文，彻底告别无关记忆的干扰。

### 3. 用户观察者与系统控制 (The Watcher)
Evolia 的 AI 不再仅仅被动等待回复，而是拥有了“感知”与“行动”的能力：
- **手机状态观察者 (Peek User)**：高精度监控前台 App、使用时长（含单次持续时长统计）、屏幕文字上下文及近期点击动作。
- **主动干预触发**：AI 可设定复杂的监控任务（如：刷抖音超过 30 分钟、深夜仍在玩手机等），并以隐藏指令形式主动触发提醒。
- **设备级交互 (Device Control)**：支持锁定屏幕、返回桌面、管理系统闹钟与计时器，实现深度的陪伴与行为引导。

### 4. 智能代理与自动化 (Agent Automation)
- **“给未来的指令”**：AI 可以为未来的自己规划复杂的“行动指南”（如：根据明早天气决定是否发送提醒邮件）。
- **后台持续运行**：基于 `WorkManager` 的可靠调度，即使应用关闭也能准时在后台执行逻辑。

### 5. 本地算力与扩展工具 (Local Tools)
- **扩展开发**　主助手可协助开发和测试小应用与工具。手动预览时可切回聊天再继续预览，审阅后可选择把结果发给助手。
- **Python 算力引擎**：内置 Python 3.11 沙盒，支持绘图与数据处理。
- **画像实时更新**：AI 可主动维护用户档案（饮食禁忌、性格习惯等）。
- **日程管理**：内部日程与 **Android 系统日历** 双向同步。
- **全能通讯工具**：集成 QQ 邮箱服务，实现代发与摘要功能。

---
## 🛠️ 技术栈
- **语言**: Kotlin (2.0+, 使用 `kotlin.uuid.Uuid`)
- **UI**: Jetpack Compose (Material 3 Expressive)
- **算力**: Chaquopy + QuickJS
- **核心权限**: Accessibility Service (用于高精度状态感知)
- **数据**: Room Database + Kotlinx Serialization

## 🚀 快速开始
1. **环境准备**：推荐使用 Android Studio **Ladybug** (2024.2.1) 或更高版本。
2. **克隆源码**：`git clone https://github.com/dragonstaryuri-sys/evolia.git`
3. **配置密钥**：在设置中配置 AI 模型的 API Key。
4. **开启服务**：若需开启监控功能，请根据提示开启“无障碍服务”权限。

---
## 📄 许可证

本项目基于 [LastChat](https://github.com/Cocolalilal/LastChat)（AGPL-3.0）二次开发，延续采用 **GNU AGPL v3.0** 许可证。详见 [LICENSE](LICENSE)。

> 注意：AGPL-3.0 的传染性条款要求基于本项目的衍生作品同样以 AGPL-3.0 开源。本项目内置的第三方依赖、图标、字体、模型等素材各有其独立许可证，使用前请自行确认。

## 🔗 相关链接

| 项目 | 链接 |
|------|------|
| Evolia（本项目） | <https://github.com/dragonstaryuri-sys/evolia> |
| LastChat（上游） | <https://github.com/Cocolalilal/LastChat> |
| RikkaHub（源头） | <https://github.com/re-ovo/RikkaHub> |
| 更新日志 | [CHANGELOG.md](CHANGELOG.md) |
| 项目来源溯源 | [docs/PROJECT_ORIGIN.md](docs/PROJECT_ORIGIN.md) |
| 架构总览 | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) |

---
*祝你和你的 AI 都能越来越好！*
