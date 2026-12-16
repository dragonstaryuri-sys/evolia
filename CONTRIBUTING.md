# 贡献指南

感谢你关注 Evolia！本文档说明如何参与本项目的开发。

---

## 1. 项目简介

Evolia 是一款基于 [LastChat](https://github.com/Cocolalilal/LastChat) 二次开发的 AI 陪伴 Android 应用，使用 Kotlin + Jetpack Compose 构建。详细背景见 [docs/PROJECT_ORIGIN.md](docs/PROJECT_ORIGIN.md)。

---

## 2. 开发环境准备

详见 [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)。快速摘要：

- Android Studio Ladybug (2024.2.1)+
- JDK 17
- Gradle 8.14（wrapper 自带）
- compileSdk = 36

```bash
git clone https://github.com/dragonstaryuri-sys/evolia.git
cd evolia
./gradlew assembleDebug
```

---

## 3. 分支策略

当前仓库的主要分支：

| 分支 | 用途 |
|------|------|
| `master` | 主分支，日常开发集成分支 |
| 功能分支（如 `fm` / `video` / `mcp`） | 单一功能开发，完成后合入 master |

**建议**：

- 新功能从 `master` 切出，命名格式：`feat/<简短描述>` 或沿用项目现有的短单词命名（如 `radio` / `wakeup`）。
- Bug 修复从 `master` 切出，命名格式：`fix/<问题描述>`。
- 不直接向 `master` 推送未经评审的改动。

---

## 4. 提交规范

项目现有提交风格以中文描述为主，常见格式：

```
### <模块/功能>：<一句话描述>
```

或简短中文一句话。建议提交信息清晰说明「做了什么」与「为什么」，避免模糊的「优化」「修复」而不说明对象。

---

## 5. Pull Request 要求

提交 PR 前请确认：

1. **构建通过**：`./gradlew assembleDebug` 与相关单元测试（`./gradlew test`）在本地通过。
2. **文案国际化**：新增/修改的 UI 文案已走 `strings.xml` 并同步 6 个语言目录（见 [docs/DEVELOPMENT.md §5.1](docs/DEVELOPMENT.md)）。
3. **深浅色模式**：涉及 UI 的改动已检查浅色与深色两种主题。
4. **数据库变更**：如涉及 Room Schema，已提供非破坏性 Migration 并更新 `app/schemas/` 导出文件。
5. **文档同步**：如新增了用户可感知的功能，已在 `CHANGELOG.md` 的 `[Unreleased]` 小节追加条目，并在需要时更新 README 中英文版的功能描述（详见 `AGENTS.md` §0.4）。
6. **不包含**：`secrets.properties`、签名密钥、本地个人配置等敏感文件。
7. **关联 Issue**：如修复已知问题，在 PR 描述中关联对应 Issue。

---

## 6. Bug 反馈与功能建议

- 通过 GitHub Issues 提交：<https://github.com/dragonstaryuri-sys/evolia/issues>
- Bug 反馈请附上：设备型号、Android 版本、应用版本号（`versionName`）、复现步骤、相关日志（如有）。

---

## 7. 许可证

- 本项目采用 **GNU AGPL v3.0** 许可证（详见 [LICENSE](LICENSE)）。
- 提交的代码默认遵循同一许可证。
- **请注意**：AGPL-3.0 的传染性条款要求衍生作品同样以 AGPL-3.0 开源。如果你提交的代码来自其他许可证的项目，请先确认兼容性。
