# Evolia UI 一致性审查与优化方案

| 项目 | 内容 |
|---|---|
| 审查对象 | Evolia（Paradise of Evolution）Android 客户端，master 分支 `438885df`，工作区干净 |
| 审查日期 | 2026-11-21 |
| 审查方式 | **纯静态代码审查**（全量 grep 扫描 + 逐文件精读 + 6 处高优先级问题人工复核），未在模拟器/真机运行截图验证 |
| 审查范围 | `app` 模块 `ui/pages/`（122 文件）、`ui/components/`（91 文件）、`common` 模块 UI 代码，约 4.7 万行 UI 代码 |
| 文档性质 | 只审查与设计方案，不修改任何业务代码 |

**可信度声明**：文中标注「已确认」的问题均指**代码层面已核实**（给出了真实文件与行号），不代表已在运行时复现视觉效果；标注「潜在风险」的问题为代码结构推断，需运行验证；标注「主观建议」非实现错误，属设计打磨意见。

---

## 目录

1. [项目当前 UI 架构概览](#1-项目当前-ui-架构概览)
2. [当前 UI 设计体系现状评价](#2-当前-ui-设计体系现状评价)
3. [全 App 页面覆盖清单](#3-全-app-页面覆盖清单)
4. [UI 一致性问题汇总](#4-ui-一致性问题汇总)
5. [具体问题明细及代码定位](#5-具体问题明细及代码定位)
6. [问题优先级与影响分析](#6-问题优先级与影响分析)
7. [统一 Design Tokens 设计方案](#7-统一-design-tokens-设计方案)
8. [通用组件规范](#8-通用组件规范)
9. [页面布局与交互规范](#9-页面布局与交互规范)
10. [深浅色主题优化建议](#10-深浅色主题优化建议)
11. [UI 架构优化建议](#11-ui-架构优化建议)
12. [分阶段实施计划](#12-分阶段实施计划)
13. [各阶段验收标准](#13-各阶段验收标准)
14. [尚未验证的问题及待确认事项](#14-尚未验证的问题及待确认事项)

---

## 1. 项目当前 UI 架构概览

### 1.1 技术栈与模块结构

- **UI 框架**：Jetpack Compose + Material You 3 Expressive（Android 16 目标），Kotlin
- **模块布局**：
  - `app/src/main/java/me/rerere/rikkahub/ui/` — 业务 UI（pages 17 个子目录 / components 12 个子目录 / theme / context / hooks / modifier / activity）
  - `common/src/main/java/me/rerere/rikkahub/ui/` — 跨模块共享（theme/Shape.kt、components 8 个、ime/ImeAware、nav/OneUITopAppBar + BackButton、context）
- **DI**：Koin；**持久化**：Room v49 + DataStore

### 1.2 主题系统（已成型）

| 层 | 实现位置 | 说明 |
|---|---|---|
| ColorScheme | `ui/theme/Theme.kt` → `RikkahubTheme` | 预设主题 6 套（Sakura/Ocean/Spring/Autumn/NightskyBlue/Black，`theme/presets/`）；动态颜色从主智能体聊天背景图取色生成（`DynamicThemeColors.kt`），失败回退樱花粉 |
| AMOLED | `DynamicThemeColors.kt` → `withAmoledDarkCanvas` | 纯黑画布唯一入口 |
| 扩展语义色 | `ui/theme/Color.kt` → `ExtendColors` | red/orange/green/blue/gray × 1~10 共 50 色，浅深成对，经 `MaterialTheme.extendColors` 取用 |
| 深浅判定 | `LocalDarkMode`（app）/ `LocalDarkTheme`（common） | 双 CompositionLocal，Theme.kt:105-110 同时提供 |
| 分组容器色 | `Theme.kt:135` → `groupContainerColor()` | 暗 surfaceContainerLow / 亮 surfaceContainerHigh，注释明确「新代码禁止再内联该判断」 |
| 形状 | `common/.../ui/theme/Shape.kt` → `AppShapes` | 26 个 token（见 §7.2）+ `Shapes` 全局映射 |
| 排版 | `ui/theme/Type.kt` | Google Sans Flex 可变字体（ROND/GRAD/wdth 轴），M3E 15 档 Typography，支持用户自定义字体（header/content 双轨、字号/行高/字距倍率） |
| 主题覆盖 | `ui/theme/AssistantChatTheme.kt` | 聊天页按会话助手背景图生成色板，不反向覆盖全局 |

### 1.3 共享组件体系（已沉淀）

**common 模块**（`common/ui/components/`）：
`ConfirmDialog`（dangerous=true 时确认钮 error 色）、`InputDialog`、`EmptyPlaceholder`、`InlineSpinner`（24/16dp 两档）、`AppFab`、`ExpandableCard`、`FullscreenLoadingOverlay`、`Pickers.kt`（EvoliaDatePickerDialog / EvoliaTimePickerDialog）

**app 模块共享层**（`ui/components/ui/` + `ui/components/ime/` + `ui/components/nav/`）：
`Tag`（TagType: DEFAULT/SUCCESS/ERROR/WARNING/INFO，自带 haptics）、`HapticSwitch`、`OneUITopAppBar`、`BackButton`、`AppToaster`（AppToasterHost/rememberAppToasterState）、`Select`、`Input.kt`（FormItem）、`Form.kt`、`PhysicsSwipeToDelete`、`UIAvatar`、`ImeAwareScrollColumn` / `ImeAwareEditorColumn` / `DialogImeResizeEffect`、`PremiumHaptics`、`DebouncedTextField`、`WarningBanners`、`StickyHeader` 等 30+ 个。

**业务共享组件**（`ui/components/chat|ai|message/`）：`ChatInput` / `MinimalChatInput`、`ChatMessageV2`、`ChatMessageActions`、`QuotePreviewCard`、`BackgroundTaskCard`、`PrintTaskCard`、`RadioShareCard`、`CallRecordCard`、`TypingIndicator`、`VoiceMessageBubble`、`ModelList`、`SearchPicker`、`McpPicker`、`ContextSourcesSheet`、`ContextStackIndicator` 等。

### 1.4 强制规范（AGENTS.md 第 5 节，本次审查依据）

- 浮层配色合规路径：ModalBottomSheet 必须 `containerColor=surfaceContainerHigh + shape=AppShapes.BottomSheet`；DropdownMenu 必须 `containerColor=surfaceContainerHigh + shape=AppShapes.ButtonSquared`；裸 AlertDialog 必须显式三色 + 按钮色。
- 禁止 `Color.White / Color.Black / Color(0xFF…)` 直用（豁免清单：CallScreen 固定深色画布、相机/裁剪遮罩、图片预览器、渐变 scrim、`Color.Black.copy` 遮罩浮层、品牌图标）；确需固有色必须浅/深成对常量 + `LocalDarkMode` 选择。
- 形状 token 映射：10dp→ListItemSmall、6dp→Indicator(8dp)、40/44/50dp 胶囊→ButtonPill、分组容器 24dp→CardMedium。
- 行内加载用 InlineSpinner、空态用 EmptyPlaceholder、确认弹窗用 ConfirmDialog、文本输入弹窗用 InputDialog、日期时间用 Evolia 系列、FAB 用 AppFab。
- 键盘避让必须用 ImeAware 组件，禁止手写 Modifier 组合与 graphicsLayer 整页上移。
- 语义状态标签用 `Tag(type=…)`，交互 chip 用 M3 InputChip/FilterChip。

---

## 2. 当前 UI 设计体系现状评价

### 2.1 结论摘要

**Evolia 已经存在一套相当成熟的统一设计系统，且主体执行率较高**——这与「无设计系统、各页面自由发挥」的常见状况完全不同。问题不是「缺规范」，而是三类：

1. **规范扩散滞后**：规范写进了 AGENTS.md 与共享组件，但存量代码（尤其 2026-09 之前的老页面与拓展中心等新功能）没有跟着迁移，形成「新代码合规、旧代码欠账」的双层结构。
2. **组件沉淀不足**：大量「同构但未共享」的组件家族靠复制粘贴维持一致（设置中心 4 套 Provider 列表项、5 套音色选择器、10 套 API Key 输入框；聊天模块 2 套消息操作弹层、2 套附件预览行），一致性靠人肉对齐，任何规范调整都要改 5+ 个文件。
3. **口径存在内部分歧**：少数场景（深色弹层底色 Lowest/Black、顶层 picker 圆角 40dp、列表卡片 24/28dp）存在两套并存取值，说明规范本身在个别点上未定死。

### 2.2 执行率数据（横切面全量扫描）

| 检查项 | 总量 | 合规 | 违规 | 合规率 |
|---|---|---|---|---|
| DropdownMenu 显式配色 | 16 | 14 | 2 | 88% |
| ModalBottomSheet 显式配色（抽样 20+ 处精读） | — | 除下述 6 处外 | 6 | ~92% |
| AlertDialog 配色显式性（裸用 36 处中） | 36 | 15 | 21（其中拓展家族 12 处集体缺三色） | 42% |
| android.app 平台对话框 | — | — | **0** | 100% |
| 裸 CircularProgressIndicator | 3 | 2（共享组件内部） | 1（TTSController） | 67% |
| Color.White/Black 直用分类 | 148 | 139（豁免+成对常量） | 3 硬违规 + 6 待复核 | 94% |
| Color(0xFF…) 直用 | 22 | 19（主题/高亮/品牌图标） | 3（非豁免场景） | 86% |
| RoundedCornerShape 直用 | 101 | 88（token 复用或命名常量参数化） | 12 非 token 值 + 7 同值未复用 | 87% |
| groupContainerColor() 手写三元复制 | 60 | — | 60 | 0%（函数已存在但存量未迁移） |
| OneUITopAppBar | 65 处顶栏 | 49 文件采用 | 16 处裸 TopAppBar | 75% |
| HapticSwitch | 13 | 0 | **13 全部裸 Switch** | 0% |
| EmptyPlaceholder | 31 处空态 | 14 | 17 自造 | 45% |
| Toast 提示收敛 | 41 | 26 | 10 页面内违规 + 5 个自建 SnackbarHost | 63% |
| 裸 Switch（含封装缺失） | 13 | 0 | 13 | 0% |
| Tag(type=…) 采用 | 27 调用点 | 27 | 手写徽章 1 处核心（PrintStatusBadge） | — |
| 裸 fontSize 直用 | 64 | ~25 豁免 | ~20 指示器小字号风险 + ~19 应归 token | — |

### 2.3 主要缺口（按严重度）

1. **破坏性操作确认缺口**（P0）：云端备份文件删除、记忆删除 2 处无二次确认。
2. **深色模式个别硬伤**（P0/P1）：搜索高亮黑字、设置弹层纯黑底、Color.Red/Color.White 散点。
3. **groupContainerColor() 存量未迁移**（P1，60 处）：最大体量的机械欠账，但修复零风险。
4. **同构组件未沉淀**（P1 架构债）：约 15 个组件家族存在 2~10 份拷贝（明细见 §5.6-M）。
5. **i18n 系统性欠账**（P1）：约 20 个文件存在硬编码中/英文文案，覆盖 200+ 处，同一页面甚至同一控件一半 stringResource 一半字面量。
6. **死代码堆积**（P2）：5+ 个零调用组件仍在源码树，其旧样式会持续误导后续开发抄错基线。

---

## 3. 全 App 页面覆盖清单

共 122 个页面文件 + 91 个组件文件，本次全部纳入扫描，其中约 60 个核心页面逐文件精读（标 ★），其余经横切面 grep 全量扫描覆盖（标 ○）。

### 全局框架
- ★ `ui/activity/RouteActivity.kt`（导航宿主、全局弹窗挂载）
- ★ `ui/pages/home/HomePage.kt`（首页、智能体卡片、未读角标）
- ★ `ui/pages/menu/MenuPage.kt`（菜单页）
- ○ `applock/AppLockOverlayActivity.kt`、`widget/WidgetConfigActivity.kt`

### 对话与 AI 交互
- ★ `ui/pages/chat/ChatPage.kt`、`ChatList.kt`、`TemporaryChatPage.kt`、`ChatHistorySearchPage.kt`、`ConversationList.kt`、`Export.kt`、`ExportDialog.kt`、`ExportOptionsDialog.kt`、`Background.kt`
- ★ `ui/components/chat/`：`ChatMessageV2`、`GroupedMessageBubble`、`CallScreen`、`TypingIndicator`、`VoiceMessageBubble`、`UserMessageDropdown`、`ActivityPill`、`ActivityTimelineSheet`、`BackgroundTaskCard`、`PrintTaskCard`、`RadioShareCard`、`CallRecordCard`
- ★ `ui/components/ai/`：`ChatInput`、`MinimalChatInput`、`SearchPicker`、`McpPicker`、`ModelList`、`ReasoningPicker`、`ExtensionPicker`、`ContextRefreshDialog`
- ★ `ui/components/message/`：`ChatMessageActions`、`ChatMessageBranch`、`ChatMessageTools`、`ContextSourcesSheet`、`ContextStackIndicator`、`UsedLorebooksSheet`、`LorebookStackIndicator`（死代码）
- ○ `ui/components/richtext/`（Markdown 渲染族：Markdown、HighlightCodeBlock、MathBlock、LatexText、SimpleHtmlBlock）

### Agent 与工具管理
- ★ `ui/pages/assistant/AssistantPage.kt`、`AssistantSearchPage.kt`、`ImportConfigDialog.kt`、`AssistantImportDoubaoPage.kt`、`AssistantImportMemoryPage.kt`
- ★ `ui/pages/assistant/detail/` 全部 19 文件（AssistantDetailPage、Advanced/AgentMonitor/AgentTask/ContextManagement/ExtendedEdit/Import/Lorebooks/MemoryConsolidation/Memory/Model/Profile/Prompt/SettingsComponents/Tools/UI/Voice 各 SubPage、BackgroundPicker、PropertyEditor）
- ○ MCP 工具管理（`SettingMcpPage`、`SettingMcpToolDescPage` 归入设置中心）

### 发现 / 日记 / 收藏 / 媒体
- ★ `ui/pages/discover/DiscoverPage.kt`、`DiaryListPage.kt`、`DiaryDetailPage.kt`、`DiaryEditorPage.kt`、`DiarySearchPage.kt`、`HourLightPage.kt`
- ★ `ui/pages/favorites/FavoritesPage.kt`、`FavoriteDetailPage.kt`
- ★ `ui/pages/radio/`：RadioHomePage、RadioChannelPage、RadioEpisodePage、EpisodeCard、PlaylistSheet、AssistantAvatar
- ★ `ui/pages/imggen/ImgGenPage.kt`
- ★ `ui/pages/markdown/MarkdownViewerPage.kt`
- ○ `ui/pages/call/HistoryCallPage.kt`、`CallDetailPage.kt`（逐文件精读）

### 拓展体系
- ★ `ui/pages/extension/ExtensionWorkshopPage.kt`、`ExtensionCreatorPage.kt`、`SettingMiniAppsPage.kt`
- ★ `ui/pages/miniapp/MiniAppPage.kt`、`MiniAppPreviewPage.kt`
- ★ `ui/components/extension/ExtensionPermissionDialog.kt`、`ui/components/miniapp/MiniAppWebView.kt`

### 设置中心
- ★ `SettingPage.kt`、`SettingDisplayPage.kt`、`SettingProviderPage.kt`、`SettingProviderDetailPage.kt`、`SettingModelPage.kt`、`SettingTTSPage.kt`、`SettingAsrTab.kt`、`SettingMcpPage.kt`、`SettingMcpToolDescPage.kt`、`SettingSearchPage.kt`、`SettingLorebooksPage.kt`、`SettingLorebookDetailPage.kt`、`SettingModesPage.kt`、`SettingFontsPage.kt`、`SettingEmailPage.kt`、`SettingNotificationPage.kt`、`SettingPrinterPage.kt`、`SettingSandboxFilePage.kt`、`SettingWakeWordPage.kt`、`SettingCallRingtonePage.kt`、`SettingAboutPage.kt`、`SettingPermissionCheckPage.kt`、`SettingPromptInjectionsPage.kt`、`SettingRpOptimizationsPage.kt`、`SettingUICustomizationPage.kt`、`SettingUserProfilePage.kt`、`SettingExtensionPage.kt`
- ★ `setting/components/`：SettingsGroup、ProviderConfigure、TTSProviderConfigure、ASRProviderConfigure、McpPresets、ProviderPresets、PresetThemeButton、BalanceOption、ProfileHistorySection

### 其他业务
- ★ `ui/pages/backup/BackupPage.kt`、`ui/pages/share/handler/ShareHandlerPage.kt`、`ui/pages/webview/WebViewPage.kt`、`ui/pages/developer/DeveloperPage.kt`
- ○ 相机/裁剪族（camera/crop 组件，深色画布豁免场景，横切扫描覆盖）

---

## 4. UI 一致性问题汇总

### 4.1 总量统计

| 优先级 | 问题条目数（按问题归并） | 涉及调用点数（按代码出现处） | 类型分布 |
|---|---|---|---|
| P0 | 3 | 3 | 数据安全 ×2、可读性 ×1 |
| P1 | 28 类 | 约 130 处 | 颜色 ×8、浮层 ×8、共享组件绕开 ×7、重复实现 ×6、性能红线 ×2、键盘避让 ×2 |
| P2 | 30 类 | 约 180 处 | 形状 ×8、间距 ×4、排版 ×4、死代码 ×7、文案/i18n ×4、交互细节 ×3 |

> 统计口径：同一「模式」在多个文件出现归为 1 类问题（如 groupContainerColor 三元 60 处 = 1 类）；修复工作量按调用点数评估。

### 4.2 P0 清单（3 项）

| 编号 | 问题 | 位置 | 影响 |
|---|---|---|---|
| P0-1 | WebDAV 云端备份文件**删除无任何确认**，单击 TextButton 即永久删除远端备份 | `ui/pages/backup/BackupPage.kt:758-765`（按钮）+ `:577-597`（调用点直通 `vm.deleteWebDavBackupFile`）+ `BackupVM.kt:137-139` | 用户数据不可逆丢失；违反「删除类必须 ConfirmDialog(dangerous=true)」 |
| P0-2 | 工具预览 sheet 内「删除记忆」**无确认弹窗**，IconButton 直接 `memoryRepo.deleteMemory` | `ui/components/message/ChatMessageTools.kt:816-830` | 误触即删核心记忆数据；同类操作在 `ActivityTimelineSheet.kt:448-471` 已正确走 ConfirmDialog |
| P0-3 | 会话历史搜索高亮文字硬编码 `Color.Black`，深色模式下与 tertiaryContainer 深底近乎不可读 | `ui/pages/chat/ChatList.kt:728` | 搜索是核心功能，深色模式下命中词可读性严重受损 |

### 4.3 P1 清单（28 类，按类别分组）

**颜色与深浅色适配（8 类）**

| 编号 | 问题 | 代表位置 | 处数 |
|---|---|---|---|
| P1-C1 | 设置弹层预设项深色纯黑 `Color.Black`（同源公式复制 2 处） | `SettingTTSPage.kt:1253`、`SettingSearchPage.kt:746` | 2 |
| P1-C2 | 错误态文字硬编码 `Color.Red` | `BackupPage.kt:642` | 1 |
| P1-C3 | 图片删除角标 `tint = Color.White` 应为 onError | `DiaryEditorPage.kt:587` | 1 |
| P1-C4 | 生图输入框背景 `Color.Black.copy` 深浅分支直写 | `ImgGenPage.kt:620-624` | 1 |
| P1-C5 | 录音遮罩取消区红色内联 hex `Color(0x99FF4D4F)` | `VoiceMessageBubble.kt:526` | 1 |
| P1-C6 | `isSystemInDarkTheme()` 判色不跟随应用内颜色模式覆盖 | `SettingProviderPage.kt:411` | 1 |
| P1-C7 | 聊天输入顶层 picker `surfaceContainerLow` 与全 App 浮层基线（High）分歧 | `MinimalChatInput.kt:211-212,540-541` | 1 |
| P1-C8 | Modes/Lorebooks/Reasoning 三个选择 sheet `surfaceContainerLow` 离群（其余 14 处全 High） | `ChatInput.kt:2191,2330`、`ReasoningPicker.kt:127` | 3 |
| P1-C9 | 微信模式弹窗深色分支直写 `Color.Black` 而未用同文件 WeChatAiDark 成对常量（待复核） | `ChatMessageV2.kt:1965,1996,2062,2095` | 4 |

**浮层与弹窗规范（8 类）**

| 编号 | 问题 | 代表位置 | 处数 |
|---|---|---|---|
| P1-D1 | 拓展/MiniApp 家族 12 个裸 AlertDialog 全部缺 `titleContentColor/textContentColor` 且 shape 用 CardMedium 非 Dialog(28dp) | `ExtensionWorkshopPage.kt:459,563,626`、`SettingMiniAppsPage.kt:303,338`、`ExtensionCreatorPage.kt:118,480,556,590`、`MiniAppPage.kt:142,168`、`MiniAppPreviewPage.kt:171` | 12 |
| P1-D2 | 拓展「卸载」删除类操作手写裸 AlertDialog 绕开 ConfirmDialog（同文件草稿删除已正确用 ConfirmDialog，双标准） | `ExtensionWorkshopPage.kt:563-621` | 1 |
| P1-D3 | 文本输入弹窗手写 AlertDialog 绕开共享 InputDialog | `SettingMiniAppsPage.kt:303,338`、`ExtensionCreatorPage.kt:589-621` | 3 |
| P1-D4 | 自造时间选择弹窗绕开 EvoliaTimePickerDialog（同文件日期已正确用 EvoliaDatePickerDialog） | `AssistantAgentTaskPage.kt:380-403` | 1 |
| P1-D5 | DiaryListPage 3 个 ModalBottomSheet 用 `surface` 且未显式 shape | `DiaryListPage.kt:142,160,194` | 3 |
| P1-D6 | DropdownMenu 缺显式 containerColor/shape | `ASRProviderConfigure.kt:276` 及 SettingAsrTab 同源 | 2 |
| P1-D7 | ExportDialog/ExportOptionsDialog 按钮色未显式，取消键非 onSurfaceVariant；ExportDialog 把 Cancel 放 confirmButton 槽 | `ExportDialog.kt:43-47`、`ExportOptionsDialog.kt:91-102` | 2 |
| P1-D8 | ContextRefreshDialog 容器色用 groupContainerColor() 与其余 AlertDialog(High) 基线不一致 | `ContextRefreshDialog.kt:90` | 1 |

**共享组件绕开（7 类）**

| 编号 | 问题 | 处数 |
|---|---|---|
| P1-S1 | 裸 Switch（无统一 haptics）| 13 处：`AssistantImportDoubaoPage.kt:235`、`BackupPage.kt:455`、`DiaryListPage.kt:986`、`ExtensionWorkshopPage.kt:410,576`、`RadioEpisodePage.kt:554,618`、`SettingMiniAppsPage.kt:175,211,261`、`TTSProviderConfigure.kt:553,1871,1892` |
| P1-S2 | 自造空态未用 EmptyPlaceholder | 17 处（明细见 §5.6-E） |
| P1-S3 | 页面内 android.widget.Toast 违规 + 自建 SnackbarHostState 未收敛 AppToaster | 10 + 5 文件（Export.kt:339,404、SettingAboutPage:246,254,258、SettingCallRingtonePage:147,158,272、SettingPage:464、SettingSandboxFilePage:175；Snackbar：AssistantDetailPage、SettingMiniAppsPage、ExtensionCreatorPage、SettingPrinterPage、SettingMcpToolDescPage） |
| P1-S4 | 裸 TopAppBar 不走 OneUITopAppBar | 14 处（排除 TemporaryChatPage:306 与 WidgetConfigActivity:90 两个有依据特例；清单见 §5.6-G） |
| P1-S5 | 语义状态标签手写（PrintStatusBadge 7 态自造配色，未走 Tag(type=…)） | 1 组件（`PrintTaskCard.kt:225-279`）；另 `BackgroundTaskCard.kt:120-135` 彩色 icon 裸文本、`ExtensionWorkshopPage.kt:826-837` 裸彩色文本 |
| P1-S6 | 手写键盘避让 Modifier（禁令明确） | `BackupPage.kt:229-234`、`AssistantProfileSubPage.kt:52-56`、`SettingUserProfilePage.kt:66-76` |
| P1-S7 | 裸 CircularProgressIndicator（InlineSpinner 之外） | `TTSController.kt:2 处`；另 material3 `LoadingIndicator` 混入 `ContextRefreshDialog.kt:27,224`、BackupPage 5 处裸 `CircularWavyProgressIndicator` 多档尺寸 |

**重复实现（6 类，架构债）**

| 编号 | 问题 | 份数 |
|---|---|---|
| P1-R1 | 消息操作弹层双实现，深色卡片配色分叉（一份纯黑、一份 Lowest） | `ChatMessageV2.kt:1965-2095`（VoiceMessageActionsSheet）vs `ChatMessageActions.kt:253-351`（ChatMessageActionsSheet） |
| P1-R2 | 附件预览行 + 建议 chips 双实现且样式已分叉（ButtonPill+outline vs CardSmall+background） | `ChatInput.kt:1057-1338` vs `MinimalChatInput.kt:1403-1653` |
| P1-R3 | 设置中心四套 Provider 列表项 + 三套「添加服务」弹层 + 五套音色/风格选择器 + 十处 API Key 输入框 + 两套模型选择弹窗 | `SettingProviderPage/TTSPage/AsrTab/SearchPage`、`TTSProviderConfigure.kt:2032-3030`、`ProviderConfigure/TTSProviderConfigure/ASRProviderConfigure/SettingEmailPage`、`SettingProviderDetailPage.kt:1780-1996 与 2095-2320` |
| P1-R4 | 助手行双实现（头像形状/背景/尺寸三处分歧） | `AssistantPage.kt:546-669`（AssistantItemContent）vs `HomePage.kt:431-526`（AgentItem，AssistantSearchPage 已站队 AgentItem） |
| P1-R5 | 日期格式化三套、通话结束原因映射两套且已漂移（HistoryCallPage 版缺 timeout/error 分支）、权限弹窗两份逐字重复、SliderSettingCard 两份逐行相同、LorebookCard 两份 | `RadioChannelPage.kt:215` / `HistoryCallPage.kt:226` / `ExtensionWorkshopPage.kt:339`；`HistoryCallPage.kt:231-240` vs `CallDetailPage.kt:364-375`；`BackupPage.kt:659-699 与 994-1035`；`AssistantContextManagementSubPage.kt:321-367` vs `AssistantToolsSubPage.kt:575-621`；`SettingLorebooksPage.kt:375-479` vs `SettingModesPage.kt:1138-1244` |
| P1-R6 | 24/10（及 28/8）分组连体圆角公式 8+ 处手写重复，零共享函数 | `ContextSourcesSheet.kt:62-63`、`SearchPicker.kt:272`、`ModelList.kt:717`、`ChatInput.kt:2159-2228`、`MinimalChatInput.kt:651`、`AssistantMemorySubPage.kt:516-1157（6 处）`、`SettingProviderPage.kt:928`、`SettingTTSPage.kt:1227`、`SettingSearchPage.kt:731` |

**性能红线与交互（2 类）**

| 编号 | 问题 | 位置 |
|---|---|---|
| P1-X1 | HomePage 非主智能体点击路径全量水合会话仅取一条 ID（违反 AGENTS.md 8.7「禁止为取一条会话 ID 全量水合」） | `HomePage.kt:320-326`（主智能体路径 269 行已用轻量查询，两分支不一致） |
| P1-X2 | SnapshotStateList 直接传 LazyColumn itemsIndexed（AGENTS.md 性能红线） | `ImgGenPage.kt:310,424-427` |

### 4.4 P2 清单（30 类摘要）

| 类别 | 内容 | 处数 |
|---|---|---|
| 非 token 圆角 | 4dp×5（进度条/权限弹窗）、2dp×3、18dp×1（语音气泡）、40dp×2（拍摄按钮）、32dp×1、25%×1；另有 14dp×1、24/10 组位 18 处、6dp 书封 2 处 | ~34 |
| token 同值未复用 | MaterialTheme.shapes.medium/extraLarge 直用 19 处、topStart=16/28 各 1 处、24dp×1 | ~22 |
| 间距非档位 | 14dp×15、18dp×11、6dp×104（部分合理微调） | ~130（14/18 归并 26 处优先） |
| fontSize 直用 | 64 处（豁免约 25；8-11sp 极小字号指示器约 20 处可读性风险；其余应归 typography） | 64 |
| InlineSpinner 尺寸漂移 | 20dp×6、18dp×7、28dp×1、36dp×1（规范仅 24/16 两档） | 15 |
| 死代码 | `UserMessageDropdown.kt`（133 行）、`LorebookStackIndicator.kt`（216 行）、`UsedLorebooksSheet.kt`（306 行）、`MinimalChatInput.kt:1209-1275`、`ActivityPill.kt:605-745`、`ReasoningPicker.kt:283-345`、`SettingProviderPage.kt:297-333`（SearchBarWithToggle）、`BackupPage.kt:254` 注释代码 | 8 处 |
| 硬编码文案（中英混排） | 约 20 文件 200+ 处（BackgroundTaskCard 整卡 vs PrintTaskCard 整卡资源化形成同族对照反差；CallScreen 状态文本一半资源化一半硬编码；电台 PlaylistSheet/播放设置抽屉整段硬编码；WebViewPage 全英文；助手导入/记忆整合页近乎整页未接资源） | 200+ |
| 点击区域 | ChatMessageActions 16dp 图标+8dp padding（≈32dp 热区）、AssistantPage 复制按钮 20dp 裸 Icon、Branch 箭头 32dp | ~8 |
| 点击反馈缺失 | ChatPage TopBar 全部按钮无 PremiumHaptics（而 ConversationItem/Tag/CallScreen 处处有） | 1 族 |
| 交互双轨 | 三种点击惯用法并存：`Surface(onClick=)`（radio）vs `Card+clickable{}`（extension/setting）vs `Card+combinedClickable{}`（call） | 全局 |
| 深浅色三元杂散 | 手写 Lowest/Highest 变体（MinimalChatInput.kt:393-397 等）、AMOLED 黑判定内联三元 15+ 处可抽 helper | 17+ |
| 溢出风险 | BottomSheet 内容固定高度 `height(640/600/360/280.dp)` 小屏+大字体溢出 | 4 |
| 对齐细节 | 卡片家族 CardLarge+Low vs CardMedium+High 同语义不同形；LazyColumn `spacedBy(12)` vs 卡片 `padding(bottom=12)` 混用；padding(14) 孤例；DeveloperPage 8dp 内容边距孤例+空壳卡片渲染 | ~15 |
| 死写法 | ChatInput 两处三元两分支相同（`if(dark) Low else Low`）；ExposedDropdownMenuBox menuAnchor 两种 API 写法并存 | 3 |
| 文案兜底 | 角色名兜底 "Assistant"/"Character"/"我" 三种（ChatMessageV2:1268、TemporaryChatPage:320,345、CallRecordCard:117,131） | 6 |
| 错误展示 | MarkdownViewerPage 读取失败把错误串写进正文伪装成文档内容 | 1 |
| i18n 无障碍 | contentDescription 硬编码英文 10+ 处 | 10+ |

---

## 5. 具体问题明细及代码定位

> 本章按模块列出明细。每个问题标注 [优先级][确认状态]。已抽查复核的问题标注 ✓（2026-11-21 主审查者人工核对代码）。

### 5.1 聊天模块（pages/chat + components/chat|ai|message）

**[P0-3][已确认]✓ 搜索高亮黑字深色不可读** — `ChatList.kt:728`
```kotlin
withStyle(style = SpanStyle(background = highlightColor, color = Color.Black)) { ... }
```
建议：`color = MaterialTheme.colorScheme.onTertiaryContainer`（同文件 693 行背景取自 tertiaryContainer）。

**[P1-R1][已确认] 消息操作弹层双实现深色分叉** — `ChatMessageV2.kt:1965,1996,2062,2095` vs `ChatMessageActions.kt:253,288,320,351`
```kotlin
// ChatMessageV2 (VoiceMessageActionsSheet)
containerColor = if (isDark) Color.Black else MaterialTheme.colorScheme.surfaceContainerHigh
// ChatMessageActions (ChatMessageActionsSheet)
containerColor = if(LocalDarkMode.current) surfaceContainerLowest else surfaceContainerHigh
```
建议：抽共享 SheetActionCard；深色统一 surfaceContainerLowest；顺带解决 P1-C9（微信弹窗 Black 应用同文件 WeChatAiDark 常量）。

**[P1-C7][已确认]✓ Minimal 顶层 picker 40dp/Low 离群** — `MinimalChatInput.kt:211-212,540-541`
```kotlin
val pickerSheetColor = MaterialTheme.colorScheme.surfaceContainerLow
val pickerSheetShape = RoundedCornerShape(topStart = 40.dp, topEnd = 40.dp)
```
注：代码注释自称「光学圆角：40dp 外 = 24dp 按钮角 + 16dp 内边距」，属**有意识的设计决定**而非笔误——是否保留需产品确认（§14-Q1）。同流程内 model/search 子 sheet 却是 AppShapes.BottomSheet(28dp)+High（ModelList.kt:204-205），同抽屉内外不一致是客观事实。

**[P1-C8][已确认] Modes/Lorebooks/Reasoning sheet Low 离群** — `ChatInput.kt:2191,2330`、`ReasoningPicker.kt:127`。其余 14 处 ModalBottomSheet 全 High（SearchPicker:161、McpPicker:116、ExtensionPicker:120、ActivityTimelineSheet:315、ChatMessageActions:234 等）。

**[P0-2][已确认]✓ 删除记忆无确认** — `ChatMessageTools.kt:816-830`
```kotlin
IconButton(onClick = { scope.launch { try { memoryRepo.deleteMemory(memoryId); onDismissRequest() } ...
```
建议：接入 ConfirmDialog(dangerous=true)（ActivityTimelineSheet.kt:448-471 是同模块正确样板）。

**[P1-R2][已确认] 附件行/建议 chips 双实现** — `ChatInput.kt:1057-1179,1181-1338` vs `MinimalChatInput.kt:1403-1513,1517-1653`
```kotlin
// ChatInput 建议chip: ButtonPill + outline 边框
shape = AppShapes.ButtonPill, color = surface, border = BorderStroke(1.dp, outline.copy(alpha=0.5f))
// MinimalChatInput 建议chip: CardSmall + background 边框
shape = AppShapes.CardSmall, color = surfaceContainer, border = BorderStroke(1.dp, background)
```
建议：提升为 components/ai 单一共享 Composable（QuotePreviewCard 已是共享先例）。

**[P1-E1][已确认] 图片导出先弹成功 toast** — `Export.kt:215-241`
```kotlin
scope.launch { runCatching { exportToImage(...) }.onFailure { ... toaster.show("Failed to export image...") } }
toaster.show(imageSuccessMessage, type = ToastType.Success)  // launch 外立即执行
```
✓ 已复核：成功提示在 launch 之后同步执行，失败时用户先后收到矛盾提示。建议：成功 toast 移入 onSuccess。

**[P2] 语音气泡 18dp 非 token** — `VoiceMessageBubble.kt:156`；悬浮输入条 35dp — `ChatInput.kt:302-303,346`；导出长图气泡 16/4dp 与主气泡 20/6dp 不一致 — `Export.kt:535-540`；气泡 20/6 魔法数三处重复 — `GroupedMessageBubble.kt:55-56`、`ActivityPill.kt:192-193`。

**[P2] 分组圆角 24/10 手写 8 处** — ContextSourcesSheet.kt:62-63、UsedLorebooksSheet.kt:49-50（死代码）、SearchPicker.kt:272-273、ModelList.kt:717-726、ReasoningPicker.kt:222-241、ChatInput.kt:2159-2160,2228-2239、MinimalChatInput.kt:651-653。

**[P2] ConversationList 手写分组色三元 3 处** — `ConversationList.kt:182,274,293` → groupContainerColor()。

**[P2] 空态自造 2 处** — `ChatHistorySearchPage.kt:159-165`、`ConversationList.kt:176-191`。

**[P2] 硬编码文案约 60 处**（均已核实行号）：ChatList.kt:207-208,583,587；ChatPage.kt:301,306,314,381,1000,1382；ChatMessageV2.kt:1629；BackgroundTaskCard.kt:111-257（整卡中文，对照 PrintTaskCard 全资源化）；CallRecordCard.kt:59-166；CallScreen.kt:169-690（同页 628-633 已资源化，一半一半）；McpPicker.kt:206-221；MinimalChatInput.kt:760-1028；ChatMessageTools.kt:265-792（中英混排）；ContextRefreshDialog.kt:129-327。

**[P2] 加载态漂移** — `ContextRefreshDialog.kt:27,224` 用 material3 LoadingIndicator 违反 InlineSpinner 规范；InlineSpinner 非 24/16 两档尺寸 5 处（ChatList.kt:410(20dp),570(28dp),754(36dp)、McpPicker.kt:89,191(20dp)、ChatMessageTools.kt:104(20dp)）。

**[P2] 死代码 5 处**（全仓 grep 验证零调用）：`UserMessageDropdown.kt` 整文件、`LorebookStackIndicator.kt` 整文件、`UsedLorebooksSheet.kt` 整文件、`MinimalChatInput.kt:1209-1275`、`ActivityPill.kt:605-623,731-745`、`ReasoningPicker.kt:283-345`。

**[P2] 点击区域** — `ChatMessageActions.kt:140-202`（16dp 图标+8dp padding）、`ChatMessageBranch.kt:38-87`；ChatPage.kt:1355-1557 TopBar 无 haptics。

**[P2] 超小字号** — `ContextStackIndicator.kt:196,390`（9sp/8sp "+N"/"#N"）、`Export.kt:458`（10sp 水印，合理）。

### 5.2 设置中心（pages/setting + components）

**[P1-C1][已确认]✓ 弹层预设项深色纯黑 2 处** — `SettingTTSPage.kt:1253`、`SettingSearchPage.kt:746`
```kotlin
color = if (LocalDarkMode.current) Color.Black else MaterialTheme.colorScheme.surfaceContainerHigh
```
✓ 已复核。对比 SettingProviderPage.kt:943 同结构弹层用 surfaceContainerLowest——三页三种深色底（Black/Lowest/Low），同语义不同色。建议统一 groupContainerColor() 或 Lowest 并注释。

**[P1][已确认] groupContainerColor 三元绕开约 40 处（设置中心部分）** — 逐条核实清单：SettingProviderDetailPage.kt:425,515,876,1915,2219,2635,2724；SettingProviderPage.kt:1041-1050（normalCardColor/disabledBackground 与 McpPage:461-470 逐字复制两份）；SettingModelPage.kt:714；SettingTTSPage.kt:598,623,652,681,720,944,1349；SettingMcpPage.kt:407,461-470,1079；SettingSearchPage.kt:811,866；SettingLorebooksPage.kt:233,260,383；SettingLorebookDetailPage.kt:494,709,1447；SettingModesPage.kt:320,347,540,996,1023,1163；SettingRpOptimizationsPage.kt:117,191,244,324；SettingFontsPage.kt:332,679；SettingAboutPage.kt:309；SettingAsrTab.kt:200。

**[P1-C6][已确认] isSystemInDarkTheme 判色** — `SettingProviderPage.kt:411`（同文件 943/1041 用 LocalDarkMode，双标）。

**[P2] 组位圆角公式复制 4 处** — SettingProviderPage.kt:928-929、SettingTTSPage.kt:1227-1228、SettingSearchPage.kt:731-732（24/10dp）、SettingProviderDetailPage.kt:1433-1442（28/8dp 变体）、SettingLorebooksPage.kt:396-408 + SettingModesPage.kt:1144-1157（书封 6dp）。

**[P2] 选中态 100dp 圆角 + 动画逻辑复制** — `SettingTTSPage.kt:302`（`if (isSelected) 100.dp else 24.dp`）、`SettingAsrTab.kt:217`（同公式，注释自述「对齐 TTS」属复制对齐）→ ButtonPill + CardMedium。

**[P2] 四套 Provider 列表项** — ProviderItemContent（SettingProviderPage.kt:1032-1179）、TTSProviderItemContent（SettingTTSPage.kt:1337-1474）、ASRProviderItem（SettingAsrTab.kt:188-301）、SearchServiceItemContent（SettingSearchPage.kt:798-876）。结构同构（40dp 图标+名称/Tag+drag handle），背景色逻辑三种，禁用置灰 ColorMatrix 在 ProviderPage:1075-1099 与 McpPage:473-497 逐字复制。

**[P2] 三套添加弹层** — SettingProviderPage.kt:750-981、SettingTTSPage.kt:1104-1333、SettingSearchPage.kt:606-794（标题+搜索框+组位形状+LazyColumn 全结构复制）。

**[P2] 五套全屏音色/风格选择器** — TTSProviderConfigure.kt:2032,2088,2174,2338,3030（均为 BasicAlertDialog+搜索+SegmentedButton 过滤+LazyColumn+Done，仅过滤维度不同）→ 抽 FullScreenPickerDialog。

**[P2] API Key 可见性切换 10+ 处重复** — ProviderConfigure.kt:286,418,513、TTSProviderConfigure.kt:301,703,832,1196,2439,2568,2646,2883、ASRProviderConfigure.kt:381、SettingEmailPage.kt:84-106 → 抽 PasswordTextField。

**[P2] 模型选择弹窗两套近同构** — SettingProviderDetailPage.kt:1780-1996 与 2095-2320。

**[P2] LorebookCard 逐行复制两份** — SettingLorebooksPage.kt:375-479 vs SettingModesPage.kt:1138-1244。

**[P2] AboutItem 复刻 SettingGroupItem + 裸 TopAppBar** — SettingAboutPage.kt:284-367、:87；SettingPermissionCheckPage.kt:48 同裸 TopAppBar。

**[P2] SearchBarWithToggle 死代码** — SettingProviderPage.kt:297-333（全文件无调用）。

**[P2] 空态自造 10 处** — SettingMcpPage.kt:278-290、SettingMcpToolDescPage.kt:117-127、SettingRpOptimizationsPage.kt:189-207、SettingModesPage.kt:344-373、SettingProviderDetailPage.kt:1307-1332,1882-1908,2186-2213、SettingTTSPage.kt:679-697、TTSProviderConfigure.kt:2296-2305,3128-3140。

**[P2] InlineSpinner 非标尺寸 12 处（设置部分）** — 20dp：SettingEmailPage.kt:124、SettingPrinterPage.kt:196、SettingCallRingtonePage.kt:406、SettingWakeWordPage.kt:354、TTSProviderConfigure.kt:367；18dp：ASRProviderConfigure.kt:424、TTSProviderConfigure.kt:613,1456,1574,1778,1827,1950、SettingWakeWordPage.kt:601。

**[P2] 删除确认文案硬编码英文 2 处** — SettingMcpPage.kt:313、SettingSearchPage.kt:433（对比 SettingProviderPage.kt:287 已资源化）；中文弹窗 1 处 SettingModelPage.kt:611-618。

**[P2] TimePicker 借壳 DatePickerDialog**（潜在风险，注释已声明豁免理由）— SettingTTSPage.kt:859-900，建议在共享组件文档登记例外。

**[P2] i18n** — SettingPage.kt:357-358,164,464、SettingUserProfilePage.kt:290、SettingAboutPage.kt:240,258、SettingTTSPage.kt:211-256,894,195、SettingSearchPage.kt:477,538,909-1422（全部 FormItem label）、TTSProviderConfigure.kt、ASRProviderConfigure.kt 多处。

**[P2] FormItem 排列脱离范式** — SettingEmailPage.kt:60-168（裸 Column 散排，对照 MCP/Provider 表单用 FormItem/SettingsGroup）。

**[P2] menuAnchor API 两种写法** — TTSProviderConfigure.kt:1446,1651（无参）vs 其余显式 anchor 类型。

### 5.3 助手管理（pages/assistant）

**[P1][已确认] i18n 硬编码 11 文件**（本模块最集中问题）：AssistantProfileSubPage.kt:79,88,91,131；AssistantMemoryConsolidationSubPage.kt:62-205（整页英文未接资源）；AssistantImportPage.kt:148-342（约 20 处中文）；AssistantToolsSubPage.kt:439-546；AssistantAgentTaskPage.kt:188-190（预置指令会写入任务数据）；AssistantMemorySubPage.kt:1662,1811；AssistantPromptSubPage.kt:1095；AssistantVoicePage.kt:77-99,369；AssistantSearchPage（对照 DiarSearchPage 结构不一致）。

**[P1-D4][已确认] 自造时间弹窗** — AssistantAgentTaskPage.kt:380-403（同文件 :349 日期选择已正确用 EvoliaDatePickerDialog）。

**[P1-S6][已确认] 手写键盘避让** — AssistantProfileSubPage.kt:52-56（同家族 AssistantPromptSubPage.kt:131 已正确用 ImeAwareScrollColumn）。

**[P1-X1][已确认] HomePage 非主智能体全量水合** — HomePage.kt:320-326
```kotlin
val lastConv = repo.getConversationsOfAssistant(assistant.id).firstOrNull()?.firstOrNull()
```
建议改 `getFirstConversationMetaIdOfAssistant`（AssistantSearchPage.kt:100 已是正确写法；主智能体分支 269 行已修）。

**[P2] 同语义卡片两种形状** — AssistantImportMemoryPage.kt:112（Card 默认）vs :198（CardMedium）。

**[P2] 非 token 圆角** — AssistantImportDoubaoPage.kt:308、AssistantImportMemoryPage.kt:227（4dp 进度条）；AssistantLorebooksSubPage.kt:176-188（书封 6dp）。

**[P2] shapes.medium/extraLarge 直用 19 处** — AssistantAgentTaskPage.kt:221,227,255,281,287,381,445,616,671；AssistantAgentMonitorPage.kt:107,230；AssistantDetailPage.kt:643；AssistantMemorySubPage.kt:579,1780；DiaryListPage.kt:723,792；DiaryDetailPage.kt:370,601,626。

**[P2] AssistantMemorySubPage 组位圆角手写 6 处** — :516-521,771-776,897,1030,1152-1157,1649-1654,1747（24/10dp）；Lorebooks 页另写 28/8dp 一套——三套参数零共享。

**[P2] AlertDialog 按钮色未显式（取消键落默认 primary）** — ImportConfigDialog.kt:127-140、AssistantImportDoubaoPage.kt:440-445、AssistantAgentTaskPage.kt:317-344,646-655、AssistantAgentMonitorPage.kt:211-215、AssistantMemorySubPage.kt:314-323,1295-1317。正面样板：BackgroundPicker.kt:264-273。

**[P2] 裸 TopAppBar** — AssistantSearchPage.kt:58、AssistantDetailPage.kt:229（大标题需求可豁免）、MenuPage.kt:74、HomePage.kt:198。

**[P1-R4][已确认] 助手行双实现** — AssistantPage.kt:546-669（groupContainerColor 背景+40dp 圆头像+20dp 复制按钮热区不足）vs HomePage.kt:431-526（透明背景+48dp 方圆头像+48dp IconButton）。

**[P2] SliderSettingCard 逐行复制** — AssistantContextManagementSubPage.kt:321-367 vs AssistantToolsSubPage.kt:575-621。

**[P2] AssistantVoicePage 条目背景偏离** — :228,288（直写 surfaceContainerLow，浅色下与 groupContainerColor()=High 不一致）。

**[P2] 裸 Switch** — AssistantImportDoubaoPage.kt:235。

**[P2] 非档位间距** — AssistantVoicePage.kt:205（14dp）、AssistantMemorySubPage.kt:1225（10dp）。

**[P2] 错误串写进正文** — MarkdownViewerPage.kt:41-45（`markdownContent = "Error loading file: ..."`）。

### 5.4 发现/日记/收藏/菜单/首页

**[P1-D5][已确认] DiaryListPage 3 个 sheet 用 surface** — :142-146,160-164,194-198（正确样板 AssistantPage.kt:460-468）。

**[P1][已确认] i18n** — DiaryListPage.kt:565,700,832,836（月份/星期表头/日期模式）；DiaryDetailPage.kt:144,386,501；DiaryEditorPage.kt:239,241,248,401,428,468,475；DiscoverPage.kt:171-172（同列表 7 个条目资源化仅此 1 个硬编码）。

**[P1-S6][确认] MenuPage 手写分组色三元** — MenuPage.kt:312-316 → groupContainerColor()。

**[P2] 删除角标 Color.White** — DiaryEditorPage.kt:580-589（error 底 alpha0.8 + 白叉）→ onError。

**[P2] drag handle 手绘两份** — DiaryListPage.kt:1031-1037 与 1157-1162。

**[P2] 空态** — FavoritesPage.kt:56-59（裸 Text 居中，且用 outline 色应为 onSurfaceVariant）。

**[P2] 裸 TopAppBar** — DiarySearchPage.kt:41、DiaryListPage.kt:1039。

**[P2] 裸 Switch** — DiaryListPage.kt:986。

**[P2] 非档位间距** — DiaryListPage.kt:1148（spacedBy 14dp）、:511（start=12,end=16 非对称）。

**[P2] HomePage fontSize 11sp 口号** — HomePage.kt:372。

### 5.5 电台/拓展/MiniApp/生图/通话/备份/分享/WebView/开发者

**[P0-1][已确认]✓ WebDAV 备份删除无确认** — BackupPage.kt:758-765（TextButton 直通 onDelete）+ :577-597（调用点直接 `vm.deleteWebDavBackupFile` + toast）。✓ 已复核：无任何 ConfirmDialog 拦截。同页通话录音删除已正确走 CallRecordDeleteDialog(dangerous=true)。

**[P1][已确认] 拓展家族 12 个裸 AlertDialog 缺三色 + CardMedium shape** — 明细见 P1-D1。正面样板：BackupPage.kt:659-699 权限弹窗（AppShapes.Dialog + 三色显式）。

**[P1-D2][已确认] 卸载确认绕开 ConfirmDialog** — ExtensionWorkshopPage.kt:563-621（同文件 :523-537 草稿删除已正确用 ConfirmDialog，同文件双标准）。

**[P1][已确认] BackupPage 5 处分组色三元** — :240,311,723,918,957。

**[P1-C2][已确认] Color.Red 错误态** — BackupPage.kt:642 → colorScheme.error。

**[P1-C4][已确认] 生图输入框 Color.Black** — ImgGenPage.kt:620-624。

**[P1-S3][确认] Toast/Snackbar 违规** — Export.kt:339,404；SettingAboutPage.kt:246,254,258；SettingCallRingtonePage.kt:147,158,272；SettingPage.kt:464；SettingSandboxFilePage.kt:175；自建 SnackbarHostState 5 文件（AssistantDetailPage.kt:199,227、SettingMiniAppsPage.kt:70,111、ExtensionCreatorPage.kt:181,394、SettingPrinterPage.kt:63,107、SettingMcpToolDescPage.kt:67,110）。

**[P1-S1][确认] 裸 Switch** — BackupPage.kt:455、ExtensionWorkshopPage.kt:410,576、RadioEpisodePage.kt:554,618、SettingMiniAppsPage.kt:175,211,261、TTSProviderConfigure.kt:553,1871,1892。

**[P1-S6][确认] BackupPage 手写键盘避让** — :229-234（4 个输入框表单页）→ ImeAwareScrollColumn。

**[P2] 备份页加载双轨** — BackupPage.kt:529,650,773,942,980（裸 CircularWavyProgressIndicator 16/18/24dp 三档，其余模块 InlineSpinner）。

**[P2] 卡片家族形状/容器不一致** — HistoryCallPage.kt:181-184（CardMedium+High）vs RadioHomePage.kt:487-488、EpisodeCard.kt:95-96、ExtensionWorkshopPage.kt:707-710（CardLarge/Low）。

**[P2] 状态徽章三套** — PrintTaskCard.kt:225-270（自造 PrintStatusBadge）vs BackgroundTaskCard.kt:120-135（icon+裸文本）vs EpisodeCard.kt:54-62（EpisodeVisibilityTag 正确包装 Tag）。

**[P2] 固定高度溢出风险** — ExtensionWorkshopPage.kt:312（height 640dp）、SettingMiniAppsPage.kt:201（600dp）、PlaylistSheet.kt:156（360dp）、ExtensionCreatorPage.kt:495（280dp）→ weight/fraction。

**[P2] 日期格式化 ×3 / 结束原因映射 ×2 已漂移** — RadioChannelPage.kt:215-218（SimpleDateFormat）、HistoryCallPage.kt:226-229（DateTimeFormatter）、ExtensionWorkshopPage.kt:339-341,827-828；HistoryCallPage.kt:231-240（缺 timeout/error 分支，会把原始串直接显示给用户）vs CallDetailPage.kt:364-375（完整）。

**[P2] 手写截断与 Ellipsis 双重** — EpisodeCard.kt:46,86-90（13 字符截断+maxLines 并存）；ImgGenPage.kt:792（take(20)+"..."）。

**[P2] i18n 重灾区** — 电台：RadioEpisodePage.kt:213-616、PlaylistSheet.kt:84-228、EpisodeCard.kt:58-152、RadioChannelPage.kt:139,172-173（同一动作「播放队列」一处资源化一处硬编码）；拓展：ExtensionWorkshopPage.kt:117-450 大面积；ImgGenPage.kt:577,594,612,809；WebViewPage.kt:103-206（全英文）；DeveloperPage.kt:43,54；HistoryCallPage.kt:83-240 + CallDetailPage.kt:116-327（两页整页硬编码）。

**[P2] 顶栏** — ImgGenPage.kt:214-215（全 App 唯一裸 TopAppBar + Color.Transparent）；ShareHandlerPage.kt:49-53（无返回按钮）。

**[P2] 性能红线** — ImgGenPage.kt:310,424-427（SnapshotStateList 直传 itemsIndexed）。

**[P2] padding 孤例** — HistoryCallPage.kt:189（vertical 14dp）、RadioEpisodePage.kt:191（14dp）、CallDetailPage.kt:347（horizontal 14dp）、DeveloperPage.kt:81（8dp 全 App 内容边距孤例）。

**[P2] 死代码/死写法** — BackupPage.kt:254（注释代码）、:714 vs :1108（两个同名 BackupItemCard 且形状不同 CardLarge/CardMedium）、全限定名内联 5 处；DeveloperPage.kt:87-95（空壳 Card 渲染）。

**[P2] WebView 日志 WARNING 用 secondary 色** — WebViewPage.kt:193-197 → extendColors.orange 系与 Tag.WARNING 同源。

**[P2] 拓展列表间距写法** — ExtensionWorkshopPage.kt:713,800、SettingMiniAppsPage.kt:140（卡片 padding(bottom=12) vs 电台 spacedBy(12)）。

**[P2] 空态自造 4 处（本模块）** — SettingMiniAppsPage.kt:113-126、MiniAppPage.kt:119-126、MiniAppPreviewPage.kt:135-142、ImgGenPage.kt:725-746（同文件 :407 已用 EmptyPlaceholder）。

**[P2] token 未复用** — ShareHandlerPage.kt:61,97、DeveloperPage.kt:87。

### 5.6 横切面全量数据

**C. RoundedCornerShape 直用值域统计**（排除 Shape.kt，总量 101）：
- token 复用或命名常量参数化 88 处（合规）
- 非 token 值 12 处：4dp×5（PermissionRationaleDialog.kt:203,219、AssistantImportMemoryPage.kt:227、AssistantImportDoubaoPage.kt:308、SettingRpOptimizationsPage.kt:169）、2dp×3（ChatInput.kt:1017、VoiceMessageBubble.kt:675、Markdown.kt:495）、18dp×1（VoiceMessageBubble.kt:156）、40dp×2（ChatInput.kt:712,211）、32dp×1（ChatInput.kt:1744）、25%×1（Favicon.kt:29）
- 同值未复用 7 处 + 组位形状 18 处
- ChatInput.kt 全项目最多（29 处），建议专项 token 化

**D. groupContainerColor 三元复制精确总数 60 处**（52 处同行 + 8 处多行）：

| 文件 | 数 | 文件 | 数 |
|---|---|---|---|
| SettingTTSPage | 7 | SettingLorebooksPage | 3 |
| SettingProviderDetailPage | 7 | SettingLorebookDetailPage | 3 |
| SettingModesPage | 6 | ConversationList | 3 |
| BackupPage | 5 | SettingFontsPage | 2 |
| SettingRpOptimizationsPage | 4 | SettingSearchPage | 2 |
| ChatMessageActions | 4 | SettingMcpPage | 3 |
| ChatInput | 2 | SettingProviderPage | 2 |
| 各 1 | SettingModelPage、SettingAsrTab、SettingAboutPage、McpPicker、MenuPage、DependentToggle、ExtensionPicker | | |

需人工复核：MinimalChatInput.kt:393-397 为 Lowest/Highest 配对变体（语义不同，不建议机械替换）。

**E. 空态**：EmptyPlaceholder 采用 14 文件；自造 17 处确认 + 边界场景（DropdownMenu/弹层内空提示）4 处需复核（ASRProviderConfigure.kt:281,438、TTSProviderConfigure.kt:1438,1471,1643,1676、ExtensionPicker.kt:166-173）。

**F. Toast**：页面内 android.widget.Toast 违规 10 处；自建 SnackbarHostState 5 文件；AppToaster 仅 4 文件采用——收敛率极低。

**G. 顶栏**：OneUITopAppBar 49 文件采用；裸 TopAppBar 16 处，其中 2 处有依据特例（TemporaryChatPage:306 定制布局、WidgetConfigActivity:90 独立 Activity），其余 14 处待统一。

**H. Switch**：裸 Switch 13 处全违规（HapticSwitch 封装已存在但零存量迁移）。

**I. Tag**：27 调用点/12 文件采用；手写徽章核心违规 1 处（PrintStatusBadge）+ 2 处裸彩色文本。

**K. 间距**：6dp×104（多为指示条/图标间距，部分合理）、14dp×15、18dp×11。Top 文件：TTSProviderConfigure(12)、SettingModesPage(7)、SettingLorebooksPage(7)、ChatInput(7)、AssistantLorebooksSubPage(6)、CallScreen(6)、ActivityPill(6)。

**L. fontSize 直用 64 处**：12sp×8、24sp×7、20sp×6、11sp×6、14/10sp×4、28sp×2、18/16/9/8sp×2、72/39sp×1。豁免合理：Markdown.kt（10 处富文本）、SettingFontsPage（4 处预览）、代码/公式/emoji、大数字。风险：8-11sp 指示器约 20 处。

---

## 6. 问题优先级与影响分析

### 6.1 P0（立即修复，3 项）

| 编号 | 影响 | 修复成本 | 风险 |
|---|---|---|---|
| P0-1 WebDAV 删除无确认 | 远端备份数据不可逆丢失，且备份是用户最后防线 | 极低（接入现有 ConfirmDialog） | 零 |
| P0-2 记忆删除无确认 | 核心记忆数据误触即删 | 极低 | 零 |
| P0-3 搜索高亮黑字 | 深色模式核心搜索流程可读性受损 | 极低（改一个 Color 引用） | 零 |

### 6.2 P1 影响矩阵

| 类别 | 用户感知 | 修复成本 | 建议时序 |
|---|---|---|---|
| 颜色散点（C1-C8） | 深色模式局部刺眼/离群 | 低（每处 1-3 行） | 随 Phase 0/1 批量 |
| 浮层规范（D1-D8） | 拓展中心弹窗观感与全 App 割裂；同入口弹层深浅不一 | 中（D1 需 12 处逐个补参数） | Phase 1 |
| 共享组件绕开（S1-S7） | 交互反馈（haptics/提示样式）不一致 | 低-中（机械替换为主） | Phase 0-1 |
| 重复实现（R1-R6） | 用户不可见，但任何样式调整需改 5+ 文件，是最大的可维护性风险 | 高（需抽组件+回归验证） | Phase 2 |
| 性能红线（X1-X2） | 潜在卡顿（大助手全量水合） | 低 | Phase 1 |

### 6.3 与 AGENTS.md 规范的符合度总结

- **完全达标**：平台对话框禁令（0 违规）、ConfirmDialog 在删除确认主路径（除 2 处 P0 外全覆盖）、InlineSpinner 主体采用、ImeAware 在聊天/编辑器链路、CallScreen 信号色命名常量、微信模式成对常量、SandboxFilePage 豁免声明。
- **部分达标**：浮层配色（聊天/电台/备份页样板优秀，拓展家族集体欠账）、AppShapes（87%）、OneUITopAppBar（75%）。
- **基本未迁移**：groupContainerColor()（60 处手写）、HapticSwitch（0%）、AppToaster（15%）、EmptyPlaceholder（45%）。

---

## 7. 统一 Design Tokens 设计方案

> 原则：**不推翻现有体系**。Evolia 的 M3E + AppShapes + extendColors 三层体系已经成熟且具辨识度，方案以「补齐缺口、收编散值、固化为唯一取值来源」为目标。所有 Token 继续以 Kotlin 常量/函数形式存在（与现状一致，不引入 XML/外部 DSL）。

### 7.1 颜色 Token

| Token | 取值 | 用途 | 全局/场景 |
|---|---|---|---|
| 背景层 | `MaterialTheme.colorScheme.background / surface` | 页面背景 | 全局 |
| 容器层 1 | `surfaceContainerLowest` | 弹层内最深色卡片（AMOLED 友好） | 全局 |
| 容器层 2 | `groupContainerColor()`（暗 Low/亮 High） | **设置分组容器/列表卡片的唯一取值** | 全局 |
| 容器层 3 | `surfaceContainerHigh` | 浮层（Sheet/Menu/Dialog）容器 | 全局 |
| 主色 | `primary / onPrimary / primaryContainer` | 强调、选中 | 全局 |
| 错误 | `error / onError / errorContainer` | 删除、失败 | 全局 |
| 成功 | `extendColors.green5(亮)/green6(暗)` | 成功提示、Tag.SUCCESS | 全局 |
| 警告 | `extendColors.orange5(亮)/orange6(暗)` | 警告标签、WARNING 日志 | 全局 |
| 信息 | `extendColors.blue5(亮)/blue6(暗)` | 信息标签 | 全局 |
| 文字 | `onSurface / onSurfaceVariant / outline` | 主文/辅文/占位 | 全局 |
| 描边 | `outlineVariant.copy(alpha = 0.5f)` | 卡片描边（统一现在 outline/background/无 三种散乱取法） | 全局 |
| 品牌固有 | 文件内浅/深成对常量 + LocalDarkMode 选择 | 微信气泡、品牌图标 | 场景豁免 |
| 固定深色画布 | Color.Black/White | 仅豁免清单场景 | 场景豁免 |

**需废除的取值**：`Color.Red`（→error）、非豁免 `Color.White`（→onError/onSurface 系）、非豁免 `Color.Black` 背景分支（→groupContainerColor/surfaceContainerLowest）、`isSystemInDarkTheme()` 判色（→LocalDarkMode）。

### 7.2 形状 Token（AppShapes 现状 + 3 项收编建议）

现有 26 个 token 全部保留。新增/修订建议：

| 建议 | 现状散值 | 归并方向 |
|---|---|---|
| 新增 `AppShapes.groupFirst/groupMiddle/groupLast/groupOnly` 或共享函数 `groupedShape(index, total)` | 24/10、28/8、16/6 三套手写公式 18+ 处 | 24=CardMedium + 10=ListItemSmall 组合函数，单实现 |
| 4dp/2dp → `AppShapes.Indicator`(8dp) | 进度条底、小色块 8 处 | 按 AGENTS.md 既定映射 |
| 6dp → `AppShapes.Indicator`(8dp) | 书封 2 处 | 同上 |
| 40dp 顶层 picker（MinimalChatInput） | 待产品确认（§14-Q1）：若保留则收编 `AppShapes.PickerSheet`；否则归 BottomSheet | 1 处 |
| 35dp 悬浮输入条（ChatInput） | 收编 `AppShapes.InputBar` 或改 ButtonRounded(20)/CardLarge(28) | 1 处 |
| 18dp 语音气泡 | 统一 20dp（与 MessageOutgoing/Incoming 对齐） | 1 处 |
| 100dp 选中态 → `ButtonPill`(50%) | SettingTTSPage:302、SettingAsrTab:217 | 2 处 |
| MaterialTheme.shapes.medium/extraLarge → 显式 AppShapes | 19 处 | 防主题 Shapes 调整时脱钩 |

### 7.3 排版 Token

- **主体**：全部走 `MaterialTheme.typography.*`（现状 15 档已足够）。
- **新增 `Mono` 语义档**（建议）：等宽日志/模板/代码预览现状 6 处 fontSize 直用（11/12/20sp），建议在 Type.kt 增加 `MaterialTheme.typography` 扩展（如 `monoSmall = 12sp GoogleSansCode`）统一管理。
- **字号下限**：10sp（现状 8/9sp 指示器 20 处需上调至 labelSmall 11sp 或新增 10sp 档）。
- **豁免清单固化**：Markdown 渲染、SettingFontsPage 预览、Emoji、大数字统计、水印——写入规范注释，审计时直接跳过。

### 7.4 间距 Token

| Token | 值 | 用途 |
|---|---|---|
| SpaceXS | 4.dp | 紧凑图标间、行内微调 |
| SpaceS | 8.dp | 组件内元素间 |
| SpaceM | 12.dp | 列表项内、卡片间 |
| SpaceL | 16.dp | 页面水平边距、卡片内边距（**全 App 内容边距基准**） |
| SpaceXL | 20.dp | 区块间 |
| SpaceXXL | 24.dp | 大区块 |
| SpaceHuge | 32.dp | 页面级留白 |

**规则**：14dp→12 或 16；18dp→16 或 20；6dp 仅允许用于**尺寸**（指示条厚度等），用于 padding 时归 8dp；列表统一 `Arrangement.spacedBy(12.dp)`，废弃卡片 `padding(bottom=12)` 拉距写法。

### 7.5 图标与点击区域 Token

- 图标：行内 16dp / 默认 20dp / 独立按钮 24dp / 空态 48dp+。
- 最小点击热区：**48dp**（IconButton 默认达标；现状 8 处 20-32dp 热区需加 padding 补足，如 `Modifier.minimumInteractiveComponentSize()` 或 padding(12.dp)）。
- 触觉反馈：全部可点组件走 `PremiumHaptics`（Switch 经 HapticSwitch、Tag/AppFab 已内置、TopBar 按钮补齐）。

### 7.6 阴影/描边规范

现状为 M3 扁平 + tonal 风格，**基本无阴影**，继续保持；卡片层区分靠容器色阶（Lowest→Low→High→Highest）而非阴影，禁止新增零散 shadow；描边统一 §7.1 outlineVariant 定义。

---

## 8. 通用组件规范

### 8.1 已有共享组件（盘点 + 使用规则强化）

| 组件 | 位置 | 使用规则 | 本次审查发现的绕开情况 |
|---|---|---|---|
| ConfirmDialog(dangerous) | common | 一切删除/清空/重置确认；危险操作 dangerous=true | 绕开 2 处（P0-1/P0-2）+1 处（卸载） |
| InputDialog | common | 一切文本输入弹窗（多行需求加 minLines 参数） | 绕开 3 处 |
| EmptyPlaceholder | common | 一切列表/页面空态（弹层内轻提示可给紧凑变体） | 绕开 17 处 |
| InlineSpinner | common | 一切行内加载；仅 24/16 两档 | 尺寸漂移 15 处 |
| FullscreenLoadingOverlay | common | 全屏阻塞加载 | 合规 |
| AppFab | common | 唯一 FAB 实现 | 合规 |
| EvoliaDatePicker/TimePickerDialog | common | 唯一日期时间选择 | 绕开 1 处 |
| ImeAware 三件套 | common | 唯一键盘避让 | 绕开 3 处 |
| Tag(type) | app | 语义状态标签唯一实现；不够用先扩 TagType | 绕开 1 组件 + 2 处 |
| HapticSwitch | app | 唯一开关实现 | **存量 13 处全未迁移** |
| OneUITopAppBar + BackButton | common | 默认页面顶栏 | 14 处裸 TopAppBar |
| AppToaster | app | 唯一应用内提示 | 10 处 Toast + 5 处自建 Snackbar |
| SettingsGroup/SettingGroupItem | app | 设置分组唯一实现 | AboutPage 复刻 1 处 |
| groupContainerColor() | app | 分组容器色唯一取值 | **60 处手写未迁移** |
| PhysicsSwipeToDelete | app | 列表滑动删除 | 合规 |

### 8.2 需新建/沉淀的共享组件（收益排序）

| 优先 | 组件 | 收编对象 | 预计削减 |
|---|---|---|---|
| 1 | `groupedShape(index, total)` 纯函数（放 AppShapes 同文件） | 24/10、28/8、16/6 三套公式 18+ 处 | ~20 处 → 1 处 |
| 2 | `ProviderListItem`（列表项 + 禁用置灰 grayscaleModifier） | 4 套 Provider 列表项 + 2 份 ColorMatrix | ~6 处 → 1 处 |
| 3 | `PresetPickerSheet(title, items, onAdd)` | 3 套「添加服务」弹层 | 3 → 1 |
| 4 | `FullScreenPickerDialog(搜索+过滤+列表槽)` | 5 套音色/风格选择器 | 5 → 1 |
| 5 | `PasswordTextField(label, value, onValueChange)` | 10+ 处 API Key 输入 | 10 → 1 |
| 6 | `SheetActionCard`（消息操作弹层行卡片） | 消息操作弹层 2 套（含死代码 UserMessageDropdown） | 3 → 1 |
| 7 | `MediaFileInputRow` + `ChatSuggestionsRow` | 输入组件附件行/建议 chips 各 2 套 | 4 → 2 |
| 8 | Tag 扩展（如需要 PENDING/QUEUED 态）+ PrintStatusBadge 退役 | 状态徽章 3 套 | 3 → 1 |
| 9 | `SheetDragHandle` | DiaryListPage 2 份手绘 | 2 → 1 |
| 10 | `formatDateTime(epochMs)` util（common） | 日期格式化 3 套、结束原因映射 2 套 | 5 → 2 |
| 11 | `ModelPickerSheet`（合并 ProviderDetailPage 两套） | 2 套模型选择弹窗 | 2 → 1 |
| 12 | `LorebookCard`（合并 SettingLorebooksPage/SettingModesPage） | 2 套书卡 | 2 → 1 |
| 13 | `SliderSettingCard`（合并两 SubPage） | 2 份逐行相同 | 2 → 1 |
| 14 | `RestorePermissionDialog`（BackupPage 内两份） | 2 份逐字重复 | 2 → 1 |
| 15 | EmptyPlaceholder 紧凑变体（`compact=true`） | 弹层内轻提示边界场景 | — |

**不应过度抽象的**：电台播放控制条 vs 通话录音播放器（媒体场景合理差异）；CallScreen（豁免场景自成体系）；GroupedMessageBubble/ActivityPill 的组位形状（已参数化，只换引用不重构）；Markdown 渲染族（richtext 域自治）。

### 8.3 组件状态规范（统一各组件的状态口径）

- **按钮**：确认 = `Button`（primary；删除类确认 error）；取消 = `TextButton` + `ButtonDefaults.textButtonColors(contentColor = onSurfaceVariant)`（现状 10+ 处取消键落默认 primary 需对齐）。
- **加载**：行内 InlineSpinner(24/16)；区块进度 LinearWavy（如连接测试）；全屏 FullscreenLoadingOverlay。
- **空态**：EmptyPlaceholder(fillMaxSize 居中)；弹层内 compact 变体。
- **错误**：文案 error 色；操作失败 AppToaster(ToastType.Error)。
- **禁用**：enabled=false + grayscaleModifier（抽共享，替代 2 份复制 ColorMatrix）。
- **选中**：容器色切换 + spring(0.6f, 400f) 动画（TTS/ASR 页已有同参动画，抽共享）。

---

## 9. 页面布局与交互规范

### 9.1 页面骨架

```
Scaffold
├─ OneUITopAppBar(title, navigationIcon = BackButton(), scrollBehavior)   ← 默认顶栏
├─ content: Column/Box + padding(horizontal = 16.dp)
│   ├─ SettingsGroup(title = …) + SettingGroupItem…                       ← 设置类页面
│   ├─ LazyColumn(verticalArrangement = spacedBy(12.dp))                  ← 列表类页面
│   └─ 表单页根容器 = ImeAwareScrollColumn                                ← 表单类页面
└─ FAB: AppFab
```

- 顶栏豁免登记：TemporaryChatPage（定制标识布局）、AssistantDetailPage/HomePage（大标题/透明需求）、WidgetConfigActivity（独立 Activity）。
- 底部操作区：表单确认按钮固定页尾或随表单末尾，禁散落。

### 9.2 列表与卡片

- **列表卡片基线**（需产品确认二选一，§14-Q4）：建议 **CardLarge + surfaceContainerLow**（电台/拓展主流），通话列表卡对齐。
- 列表间距统一 spacedBy(12)；组位圆角走 groupedShape()。
- 同页同名同义卡片禁止双形状（BackupPage 两个 BackupItemCard 改名区分）。

### 9.3 弹窗与浮层选择树

```
需要用户确认？ ─ 是 ─ 危险？ ─ 是 ─ ConfirmDialog(dangerous=true)
│                        └ 否 ─ ConfirmDialog
├ 需要输入文本？ ─ 是 ─ InputDialog
├ 选日期/时间？  ─ 是 ─ EvoliaDatePickerDialog / EvoliaTimePickerDialog
├ 展示列表/表单大集合？ ─ 是 ─ ModalBottomSheet(surfaceContainerHigh + AppShapes.BottomSheet)
├ 少量菜单操作？ ─ 是 ─ DropdownMenu(surfaceContainerHigh + AppShapes.ButtonSquared)
└ 信息展示/复杂自定义 ─ AlertDialog(显式三色 + AppShapes.Dialog(28dp) + 按钮色)
```

### 9.4 交互一致性规则

1. **删除/清空/重置**一律 ConfirmDialog(dangerous=true)，无例外（本次 3 处 P0/绕开全部补齐）。
2. **操作结果反馈**一律 AppToaster（Success/Error 两态），成功 toast 只能在操作确证成功后发出（Export.kt 反例）。
3. **页面返回**：BackButton 或系统手势；弹窗取消键文本统一「取消」资源串。
4. **危险区点击热区 ≥48dp**、可点组件带 PremiumHaptics。
5. **长文本**：交给 maxLines + TextOverflow.Ellipsis，禁手写字符数截断（EpisodeCard/ImgGenPage 反例）。

---

## 10. 深浅色主题优化建议

1. **清理 3 处硬违规 + 6 处待复核**（§4.2、§5.1）：P0-3 高亮黑字、C1 纯黑弹层 ×2、C2 Color.Red、C3 Color.White、C4 生图输入框、C9 微信弹窗 Black→WeChatAiDark。
2. **60 处三元 → groupContainerColor()**：这是深浅色一致性的最大单点收益——迁移后深浅切换容器色由单点控制。
3. **AMOLED 判定收敛**：现状 15+ 处内联 `if (amoledMode && dark) Black else X`（ChatInput×9 等），建议抽 `rememberAmoledContainerColor(base: Color)` helper 统一判定。
4. **静态审查无法覆盖的**（需运行时验证）：深色下 Markdown 图片/代码块对比度、动态主题取色后的整体协调、AMOLED 纯黑下 Lowest 层级可辨性——列入 Phase 4 实机走查清单。
5. **双模式自检机制建议**：沿用 AGENTS.md 既有强制条款，新增「UI PR 检查单」（见 §13）。

---

## 11. UI 架构优化建议

### 11.1 值得抽象（按 ROI 排序）

见 §8.2 前 6 项——共同特征：**多页面同构 + 已出现样式分叉（分叉即腐化的证据）**。其中 `groupedShape`/`grayscaleModifier`/`formatDateTime` 是纯函数，抽取零风险、建议最先做。

### 11.2 不应过度抽象

- 業務卡片（RadioShareCard/BackgroundTaskCard/CallRecordCard）：信息结构不同，共享一个「卡片基类」只会制造参数爆炸。
- 聊天气泡族：MessageOutgoing/Incoming token 已足够，GroupedMessageBubble 的分组圆角已参数化。
- 主题/动态取色：刚重构完（2026-11），动它会违反 AGENTS.md 硬约束。

### 11.3 可直接复用 / 需逐步迁移

- **直接复用**：全部 common 组件（合规率已 100% 的 ConfirmDialog/FullscreenLoadingOverlay/ImeAware 等）。
- **逐步迁移（存量替换）**：HapticSwitch←13 处裸 Switch；groupContainerColor()←60 处；EmptyPlaceholder←17 处；AppToaster←15 处；OneUITopAppBar←14 处。**迁移策略：禁止一次性大迁移**，按「谁改谁迁」+ 阶段性专项（§12）推进。

### 11.4 避免重构影响业务的护栏

1. 每个共享组件迁移前先建「迁移核对单」（调用点清单 + 视觉对照项）。
2. 纯函数抽取（groupedShape/formatDateTime/结束原因映射）先写单测再替换调用点（项目已有 `mergeSyncedTools` 等先例）。
3. 死代码先删再抽（UsedLorebooksSheet/UserMessageDropdown 等会误导组件设计）。
4. `./gradlew :app:compileDebugKotlin` + `:app:testDebugUnitTest` 为每阶段最低验证线；视觉改动需模拟器双主题走查。

### 11.5 防复发的机制建议

- **AGENTS.md 增补 3 条硬约束**：①禁止裸 Switch（必须 HapticSwitch）；②应用内提示禁止 android.widget.Toast/自建 Snackbar（必须 AppToaster）；③新页面顶栏必须 OneUITopAppBar（豁免需登记）。
- **Lint/脚本守护**（可选）：CI 增加自定义 grep 脚本检查 `if (LocalDarkMode.current) ... surfaceContainer` 模式与裸 `CircularProgressIndicator`，命中即失败。

---

## 12. 分阶段实施计划

> 总原则：先零风险机械替换（消除 60% 计数），再抽共享组件（消除复制），最后逐页打磨。每阶段独立可交付、可回滚，不阻塞业务开发。

### Phase 0：安全修复 + 零风险机械替换（预计 2~3 天）

**目标**：消除全部 P0 + 最大体量机械欠账。

| 事项 | 涉及 | 类型 |
|---|---|---|
| WebDAV 删除接入 ConfirmDialog(dangerous=true) | BackupPage.kt | P0 |
| 记忆删除接入 ConfirmDialog | ChatMessageTools.kt | P0 |
| 搜索高亮色改 onTertiaryContainer | ChatList.kt:728 | P0 |
| Color.Black/Red/White 硬违规 8 处替换 | SettingTTSPage、SettingSearchPage、BackupPage、DiaryEditorPage、ImgGenPage、VoiceMessageBubble、ChatMessageV2 | P1 |
| isSystemInDarkTheme → LocalDarkMode | SettingProviderPage.kt:411 | P1 |
| groupContainerColor() 迁移 60 处 | §5.6-D 清单 | P1 |
| HomePage 全量水合改轻量查询 | HomePage.kt:320-326 | P1 |
| 死代码删除 8 处 | §5.1/§5.2/§5.5 清单 | P2 |

**风险**：极低。全部为等价替换或局部组件接入。
**验收**：编译+单测绿；模拟器深浅双模式抽查设置中心/备份/聊天搜索；删除操作全部弹确认。

### Phase 1：基础组件统一（预计 1 周）

**目标**：全部共享组件绕开归零。

| 事项 | 数量 |
|---|---|
| 裸 Switch → HapticSwitch | 13 |
| 自造空态 → EmptyPlaceholder（+compact 变体） | 17+ |
| Toast/Snackbar → AppToaster | 10 + 5 文件 |
| 裸 TopAppBar → OneUITopAppBar（除 2 特例） | 14 |
| 拓展家族 12 个裸 AlertDialog 补三色 + AppShapes.Dialog | 12 |
| InputDialog / EvoliaTimePickerDialog 接入 | 3 + 1 |
| PrintStatusBadge → Tag(type)（按需扩 TagType） | 1 组件 |
| 手写键盘避让 → ImeAware | 3 |
| InlineSpinner 尺寸收敛 24/16 两档 | 15 |
| 非 token 圆角归并（4dp/2dp/6dp/100dp/18dp） | 12 |
| groupedShape() 抽取 + 18 处替换 | 1 新增 + 18 |
| Export.kt 成功 toast 时序修复、结束原因映射统一、formatDateTime 统一 | 3 |

**风险**：低。组件替换需逐处确认参数兼容；Tag 扩展需检查 7 态打印状态映射。
**验收**：grep 审计脚本（§11.5）零命中；深浅双模式全设置页走查。

### Phase 2：高价值共享组件沉淀（预计 1~2 周）

**目标**：消除 6 大复制家族（§8.2 项 2-8）。

顺序：ProviderListItem → PresetPickerSheet → FullScreenPickerDialog → PasswordTextField → SheetActionCard（消息操作弹层统一，含微信弹窗常量修正）→ MediaFileInputRow/ChatSuggestionsRow 统一。

**风险**：中。TTS/ASR/Provider 三页交互行为（拖拽排序、选中动画、禁用置灰）参数化时需逐项对照原实现；建议每收编一个家族做一轮该页回归。
**前置依赖**：Phase 1 的 groupedShape（组位圆角是这些组件的公共部分）。
**验收**：对应页面功能回归（增删改查/排序/选中）+ 双主题走查；代码行数净减（预期 -1500 行以上）。

### Phase 3：核心页面打磨（预计 1~2 周）

| 页面族 | 事项 |
|---|---|
| 聊天页 | 浮层基线对齐（Minimal 顶层 40dp/Low、Modes/Lorebooks/Reasoning Low、ContextRefreshDialog）——依赖 §14-Q1/Q2 产品结论；ChatInput 29 处圆角专项；TopBar haptics 补齐；点击热区补足 |
| 设置中心 | 四套 Provider 家族结构统一（Phase 2 组件落地）；About/PermissionCheck 页改 SettingsGroup；EmailPage 表单范式对齐；menuAnchor API 统一 |
| 助手管理 | SubPage 三断层收口（Profile/Import/MemoryConsolidation 对齐 PromptSubPage 基准）；助手行组件二选一（§14-Q9） |
| 拓展中心 | 权限弹窗/输入弹窗迁移后复检；卡片间距 spacedBy 统一；固定高度改弹性 |
| 杂项 | ImgGen 顶栏/快照列表、DeveloperPage 空壳卡、ShareHandler 返回键、WebView WARNING 色、卡片家族基线（§14-Q4） |

**风险**：中。聊天页是核心链路，浮层改动需真实对话流程回归（微信模式、临时会话）。
**验收**：聊天全流程冒烟（普通/微信/临时会话/语音）+ 各设置页走查。

### Phase 4：i18n 专项 + 适配与无障碍（预计 1~2 周，可与 Phase 3 并行）

| 事项 | 数量 |
|---|---|
| 硬编码文案迁移 strings.xml（按模块分批：助手导入族 → BackgroundTaskCard → 电台 → 通话历史 → 拓展 → WebView/Developer → 聊天散点） | 200+ |
| contentDescription 资源化 | 10+ |
| 极小字号 8/9sp → ≥10sp | 20 |
| 底部弹层固定高度 → 弹性约束 | 4 |
| 字体缩放 1.3x/2.0x 走查 + 大字号溢出修复 | 全 App 抽查 |
| 深色模式实机走查（Markdown/代码块/动态主题协调/AMOLED 层级） | 全 App |

**验收**：切换系统语言后无中英混排；1.3x 字号无溢出截断；双主题+AMOLED 三档截图归档。

### 依赖关系图

```
Phase 0（独立，立即可做）
    └→ Phase 1（独立）
          ├→ Phase 2（依赖 groupedShape）
          │     └→ Phase 3（依赖 Phase 2 组件落地）
          └→ Phase 4（i18n/适配，可与 2/3 并行，互不依赖）
```

---

## 13. 各阶段验收标准

### 通用验收门（每阶段必过）

1. `./gradlew :app:compileDebugKotlin` 通过；
2. `./gradlew :app:testDebugUnitTest` 全绿；
3. 深色（DARK）/浅色（LIGHT）/系统跟随三档 + AMOLED 开启共 4 组走查无刺眼/不可见/割裂色块；
4. 模拟器实操走查涉及页面主流程。

### 阶段专项验收

| 阶段 | 量化标准 |
|---|---|
| Phase 0 | grep `if (LocalDarkMode.current) ... surfaceContainerLow ... surfaceContainerHigh` 命中 0；grep `Color.Red\|Color.Black` 非豁免命中 0；全部删除路径弹确认 |
| Phase 1 | grep 裸 `Switch(` 0；grep `android.widget.Toast` 页面层 0；grep `TopAppBar(` 非 OneUITopAppBar 命中 ≤2（登记特例）；InlineSpinner 非 24/16 尺寸 0；grep `RoundedCornerShape(4\|RoundedCornerShape(2\|RoundedCornerShape(6` 0 |
| Phase 2 | §8.2 项 2-8 组件全部存在且旧拷贝删除；对应页面功能回归通过；ui 目录净行数下降 |
| Phase 3 | 聊天全流程冒烟通过；同语义浮层同屏无两种底色/圆角；AGENTS.md 浮层规则全量符合 |
| Phase 4 | grep 硬编码中文文案（页面层）≈0（豁免注释除外）；1.3x 字号走查无溢出；截图归档 |

---

## 14. 尚未验证的问题及待确认事项

### 14.1 运行时未验证项（静态审查局限）

以下问题在代码层面确认存在，但**视觉效果/复现路径未经模拟器验证**：

1. P0-3 搜索高亮在深色动态主题（取色后 tertiaryContainer 色相不定）下的实际对比度——建议实机确认后再定修复色值。
2. 全部「深色下纯黑/纯白」问题的实际观感（是否已影响阅读 vs 仅不协调）。
3. BottomSheet 固定高度 4 处在小屏/大字体下的实际溢出表现。
4. 8/9sp 字号在低分屏上的实际可读性。
5. SettingUserProfilePage 手写 imePadding 是否实际复现「输入框滚不进可视区」（AGENTS.md 曾两次实测翻车的同款写法）。

### 14.2 需产品负责人拍板的设计口径（决策后才能动码）

| 编号 | 问题 | 建议 |
|---|---|---|
| Q1 | MinimalChatInput 顶层 picker 40dp 圆角 + surfaceContainerLow：代码注释自称「光学圆角」的有意设计，是否保留为正式 token（如 AppShapes.PickerSheet）？ | 若保留则收编 token 并全 App 只此一处；否则对齐 BottomSheet(28dp)+High |
| Q2 | Modes/Lorebooks/Reasoning 三处 sheet 用 surfaceContainerLow：是修订浮层口径（允许 Low），还是修代码对齐 High？ | 建议 High 统一，Low 仅用于卡片容器 |
| Q3 | 消息操作弹层深色底：Lowest（ChatMessageActions 现状）还是纯黑（VoiceMessageActions 现状）？ | 建议 Lowest（保层级可辨，AGENTS.md 深色层级要求） |
| Q4 | 列表卡片家族基线：CardLarge(28)+Low（电台/拓展主流）还是 CardMedium(24)+High（通话列表）？ | 建议 CardLarge+Low |
| Q5 | InlineSpinner 是否增设 20dp 第三档（现状 6 处 20dp 使用，多数在密集列表行内）？ | 建议增设，比强压到 16dp 更符合实际布局 |
| Q6 | i18n 目标语言范围：当前中英混排，目标态是「英文基线 + 中文翻译」还是「中文基线 + 英文翻译」？strings.xml 命名规范？ | 影响约 200 处迁移的组织方式 |
| Q7 | 死代码 8 处是否直接删除？ | 建议删除（有 git 历史可回溯） |
| Q8 | ChatInput 悬浮输入条 35dp 圆角收编为 token 还是归并现有档位？ | 建议 InputBar token（视觉特色保留） |
| Q9 | 助手行组件（AssistantPage 卡片式 vs HomePage 简洁行）是否合并为一个参数化组件？ | 建议合并（AssistantSearchPage 已站队 AgentItem） |
| Q10 | 语音气泡 18dp 是否有独立设计意图？ | 建议对齐 20dp |
| Q11 | 备份页 CircularWavyProgressIndicator 5 处：M3E 波浪是否为全局新基线？若是应封进共享组件。 | 建议统一 InlineSpinner，波浪线型仅用于过程条 |

### 14.3 本审查的已知盲区

1. **未运行 App 截图比对**——所有视觉结论来自代码推断，颜色对比度、动画表现、真实排版密度需实机复核。
2. **richtext 渲染族**（Markdown/HTML/公式）仅做横切扫描，未逐行审查排版规则。
3. **widget（WidgetConfigActivity）与 Wear/平板适配**未深入。
4. **横竖屏/窗口尺寸变化**未审查（项目未声明支持，按手机竖屏假设）。
5. 无障碍（TalkBack 语义、contentDescription 完整性）仅抽查文案硬编码，未做系统性可达性审查。

---

## 附录 A：审查方法与数据可信度

- 五路并行审查：聊天模块（44 文件精读）、设置中心（41 文件精读）、助手/发现族（35 文件精读）、电台/拓展/工具族（16 文件精读）、横切面全量 grep（12 项模式扫描）。
- 主审查者对 6 处最高优先级问题逐一人工复核代码（P0×2、C1、C7、Export toast、高亮），**6/6 证实**。
- 行号基于 master `438885df`；后续提交可能使行号漂移，按「文件 + Composable 名 + 代码片段」三重定位使用。
- 少量「需人工复核」标记的条目（约 12 处）已在文中显式标注，未计入违规总数。

---

## 附录 B：修订记录（2026-11-21 实施前复核勘误）

> 本附录为实施前复核的结果汇总。**正文第 1~14 章的历史审查证据原样保留**；以下勘误项在执行时以修订版结论为准。完整决策表、视觉验证方案、修订版阶段计划与实施护栏见 **[UI_IMPLEMENTATION_DECISIONS.md](UI_IMPLEMENTATION_DECISIONS.md)**（下称「决策文档」）。

### B.1 统计口径勘误

| 原报告表述 | 勘误 | 影响范围 |
|---|---|---|
| groupContainerColor 手写三元「60 处」 | 第二轮核定 64 位置/66 三元（SettingProviderDetailPage:1433-1442 为**幽灵条目**、SettingProviderPage:943 漏列）；**第三轮全量 Lowest 扫描再修正为约 69 位置/73 三元**（新发现 SearchPicker×3、ContextSourcesSheet×3 遗漏 + 死代码 UsedLorebooksSheet:145） | §4.1 / §5.6-D / §12 Phase 0 |
| 60 处「全部等价替换、零风险」 | **仅 47 处色对等价**（40 处 containerColor 严格机械替换 + 7 处 background/动画类需成对替换并加注释）；**23 处活代码不可机械替换**（15 处 Lowest/High 为弹层内嵌套项**有意下沉设计**、2 处 AMOLED 族纯黑、2 处 Low/Low 退化三元、2 处 disabled 复合态、1 处 Lowest/Highest 注释明示有意、1 处 isSystemInDarkTheme 条件源不同）+ 1 处死代码随删。机械替换 B 类 15 处会抹掉深色弹层层级对比，违反 AGENTS.md「深色下层级仍需可辨」 | §4.2 / §12 Phase 0 |
| 裸 TopAppBar「14 处待统一」 | 实测 16 处中**仅 4~5 处**（纯文本标题页）可直接替换；**11 处被 OneUITopAppBar API 硬阻塞**（String-only title 不收 Composable、无 colors 参数背景硬编码 surface、搜索框内嵌标题、透明背景）。须先扩展组件 API（决策文档 Q12） | §4.3 P1-S4 / §5.6-G / §12 Phase 1 |
| 页面 Toast 违规 10 处 | **3 处实为有意豁免**（第三轮按用途逐处核定）：SettingSandboxFilePage:175 与 SettingCallRingtonePage:272（弹窗遮挡）、**SettingPage:464「感谢支持」为跳转支付宝瞬间的临别提示，依赖系统浮层跨应用可见性**。有效迁移 4 处 Toast + 5 处 Snackbar；Export.kt 2 处需函数穿参改造非即插即用；时长须按用途分档（SHORT=2500/MEDIUM=4000/LONG=6000ms）不得统一 3000ms | §4.3 P1-S3 / 决策文档 Q14 |
| 自造空态 17 处「直接替换」 | EmptyPlaceholder 无副标题参数：SettingMiniAppsPage/SettingProviderDetailPage 直接替换会**丢引导文案**；ConversationList:176 卡片式提示为异构形态不可替换。零损失可直接替换约 10 处 | §4.3 P1-S2 / 决策文档 Q15 |
| Phase 0「零风险」 | 修订为**分级风险 + 三批次（0-A/0-B/0-C）独立提交**：纯函数/死代码删除接近零风险；颜色替换是**可见变化**需双主题截图验收；ConfirmDialog 接入需回归确认；HapticSwitch **第三轮逐处核查后改为分级迁移**——7 处本地/运行时态乐观安全；**6 处异步持久化（Room/DataStore）写入链全程无 try-catch、无错误提示**，须先给组件增加严格受控参数并在迁移任务内补失败处理，DiaryListPage:150 已有手动触觉须防双触觉 | §12 / 决策文档 Q13、§6 |

### B.2 结论修订

1. **列表卡片不做一刀切统一**：改为卡片语义分类（K1 分组列表卡 / K2 内容流卡 / K3 紧凑信息卡 / K4 内嵌提示卡 / K5 弹层嵌套项卡），每类内部一致、跨类允许差异。原报告将 CallDetailPage 播放器卡（CardMedium+High）并列「离群值」表述过宽——按分类它属 K3 强调语义，非违规。见决策文档 §4。
2. **助手行组件不合并**（原 P1-R4 降级为 P2-C）：AssistantPage（管理列表：Tag 行/描述/40dp 圆头像）与 HomePage（入口网格：未读角标/48dp 方圆头像）是两种信息架构，仅弱共享「头像+名称+Tag 行」子部件。见决策文档 Q9。
3. **InlineSpinner 增设 20dp 档**（原两档规范与现实脱节：20dp×6、18dp×7），规范改三档 24/20/16。见决策文档 Q5。
4. **CircularWavyProgressIndicator 与 InlineSpinner 语义分界**：行内/按钮内状态=InlineSpinner；区块级过程等待（备份上传/连接测试）=CircularWavy 统一 24dp，不再列为双轨违规。见决策文档 Q11。
5. **SettingTTSPage:1253 / SettingSearchPage:746 的纯黑修复方向修正**：两处属 AMOLED 族但未判 `rememberAmoledDarkMode` 就上纯黑（仍是违规），修复方式为接入 AMOLED 判定（AMOLED 开→Black / 未开→groupContainerColor），**不是**直接替换 groupContainerColor。
6. **需要新 token**：`sheetNestedItemColor()`（暗 Lowest/亮 High，收编 B 类 **15 处**弹层嵌套下沉设计——第三轮核定，含首轮遗漏的 SearchPicker×3 与 ContextSourcesSheet×3）与 `AppShapes.InputBar`(35dp)、`AppShapes.PickerSheet`(40dp，待视觉验证)。见决策文档 Q17/Q8/Q1。
7. **新增独立阶段 Phase V（全 App 视觉回归）**：修复后全矩阵重截 + 三分类判定（代码问题/实际视觉问题/合理业务差异）+ 修订版豁免登记表。
8. **新增可复用视觉基线验证方案**（三主题 × 状态矩阵约 70 张 + adb exec-out 截图规范 + 判定流程 + 验收清单模板），见决策文档 §5；静态审查中的视觉结论在此方案产出截图前一律视为待验证推断。

### B.3 维持不变的结论

P0×3 及修复方式、A 类 47 处色对判定、HapticSwitch 参数兼容性、AppToaster 已全局挂载、EvoliaTimePickerDialog 可替换 AssistantAgentTaskPage、HomePage 水合修复语义等价（`getFirstConversationMetaIdOfAssistant` 注释明示「置顶优先，与 getConversationsOfAssistant 列表序一致」）、死代码 8 处零调用、形状/间距/字号/文案统计——经复核全部成立，按原报告执行。
