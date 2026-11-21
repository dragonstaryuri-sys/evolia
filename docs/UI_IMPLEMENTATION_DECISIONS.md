# Evolia UI 实施决策与计划修订（UI Implementation Decisions）

| 项目 | 内容 |
|---|---|
| 文档日期 | 2026-11-21 |
| 性质 | 实施前设计决策梳理、审查结论复核、计划修订。**不含任何业务代码修改** |
| 上游文档 | [UI_CONSISTENCY_AUDIT_AND_OPTIMIZATION.md](UI_CONSISTENCY_AUDIT_AND_OPTIMIZATION.md)（审查报告，保留全部历史发现，本文档不覆盖其证据） |
| 复核方式 | 两路并行核查（60 处分组色三元逐处变体分类；共享组件源码 vs 裸调用点逐对比对）+ 主审 4 项关键语义自核（HomePage 会话定位、Provider 列表项动画、AMOLED 黑分支、轻量查询排序语义） |
| 代码基线 | master `438885df`（与审查报告一致） |

**本文档回答三个问题**：原审查结论哪些可直接采纳、哪些必须修订；Q1~Q11 推荐怎么决策；修订后的实施计划与护栏是什么。

---

## 目录

1. [复核结论：原审查报告修正清单](#1-复核结论原审查报告修正清单)
2. [设计决策表 Q1~Q11](#2-设计决策表-q1q11)
3. [复核中新增的决策项 Q12~Q17](#3-复核中新增的决策项-q12q17)
4. [卡片语义分类（替代「一刀切统一」）](#4-卡片语义分类)
5. [UI 视觉基线验证方案](#5-ui-视觉基线验证方案)
6. [修订后的分阶段实施计划](#6-修订后的分阶段实施计划)
7. [实施护栏](#7-实施护栏)
8. [暂缓决策与待验证事项](#8-暂缓决策与待验证事项)
9. [需产品负责人拍板的决策清单（精简版）](#9-需产品负责人拍板的决策清单精简版)

---

## 1. 复核结论：原审查报告修正清单

### 1.1 结论总览

| 原报告结论 | 复核结果 | 处置 |
|---|---|---|
| P0×3（WebDAV 删除无确认 / 记忆删除无确认 / 搜索高亮黑字） | **成立**。ConfirmDialog 接入均约 15 行、无异步时序风险（复核确认） | 直接采纳 |
| groupContainerColor 手写三元 60 处「全部机械替换」 | **不成立**。第二轮核定 64 位置/66 三元；**第三轮全量 Lowest 扫描再修正：实际约 69 位置/73 三元**（新发现 SearchPicker×3、ContextSourcesSheet×3 共 6 处遗漏 + 死代码 UsedLorebooksSheet:145 共 1 处）。真正可机械替换 40 处（严格）~47 处（宽口径）不变；**23 处活代码不可机械替换**（15 处 Lowest/High 弹层内嵌套下沉设计、2 处 AMOLED 族、2 处 Low/Low 退化、2 处 disabled 复合态、1 处 Lowest/Highest 注释明示有意、1 处条件源不同）+1 处死代码随删 | 修订（见 §1.2） |
| 裸 TopAppBar 16 处中 14 处待统一 OneUITopAppBar | **不成立**。仅 4~5 处纯文本标题页可换；**11 处被组件 API 硬阻塞**（String-only title / 无 colors 参数 / 搜索框内嵌标题 / 透明背景） | 修订（见 Q12） |
| 裸 Switch 13 处替换 HapticSwitch「零风险」 | **修订为分级迁移（第三轮逐处核查）**。7 处本地/运行时态（乐观安全）；**6 处异步持久化（Room/DataStore），写入链全程无 try-catch、无任何错误提示**——乐观迁移会造成 UI 与真实状态分叉。HapticSwitch 现无严格受控模式，须增加 `optimistic` 参数；DiaryListPage:150 已有手动触觉，直接替换会**双触觉** | 修订（见 Q13，第三轮） |
| 页面 Toast 10 处 + Snackbar 5 文件全部收敛 AppToaster | **部分成立（第三轮按用途逐处核定）**。AppToaster Host 已在 RouteActivity 全局挂载；豁免 3 处：①SettingSandboxFilePage:175（弹窗遮挡，源码注释明示）②SettingCallRingtonePage:272（同）③**SettingPage:464「感谢支持」为跳转支付宝瞬间的临别提示，依赖系统浮层跨应用可见性**（新发现）。有效迁移 4 处 Toast + 5 处 Snackbar；Export.kt 需穿参改造；时长必须按用途映射（见 Q14 时长标准） | 修订（见 Q14） |
| 自造空态 17 处替换 EmptyPlaceholder | **部分成立**。组件无副标题参数——SettingMiniAppsPage/SettingProviderDetailPage 直接替换会**丢引导文案**；ConversationList 是卡片式内嵌提示（异构形态）不可替换；约 10 处可零损失替换 | 修订（见 Q15） |
| AssistantAgentTaskPage 自造时间弹窗绕开共享组件 | **成立**。语义与 EvoliaTimePickerDialog 完全一致（与 SettingTTSPage:859「清除」受限案例不同），可直接替换且顺带修复浮层配色 | 直接采纳 |
| HomePage 全量水合修复（P1-X1）有行为风险 | **风险解除**。已核实 `getFirstConversationMetaIdOfAssistant` 注释明示「置顶优先，与 getConversationsOfAssistant 列表序一致」——替换后选中的会话相同，纯性能修复 | 直接采纳（风险标注为低） |
| 四套 Provider 列表项「结构同构可抽共享」 | **有条件成立**。已核实 TTS/ASR 用 `animateColorAsState` 选中动画（背景+文字双动画），Provider/Search 用静态三元——统一组件**必须先决策选中动画行为**，否则会静默改变 4 页中至少 2 页的视觉行为 | 修订（见 Q16） |
| Phase 0「零风险」 | **修订为分级风险**。视觉类修复（颜色替换）是**可见变化**需双主题截图验收；行为类修复（确认弹窗）需回归；仅死代码删除与纯函数替换接近零风险 | 修订（见 §6） |

### 1.2 groupContainerColor 复核明细（最重要的勘误）

原报告「60 处」清单与实际不符：

- **幽灵条目**：SettingProviderDetailPage:1433-1442 不存在（该区域是 `SecondaryTabRow(containerColor = Color.Transparent)`）；
- **漏列**：SettingProviderPage:943（BottomSheet 预设项，Lowest/High）；
- **第三轮全量 Lowest 扫描再勘误**：首轮复核同样存在遗漏——新发现 SearchPicker.kt:374,450,506、ContextSourcesSheet.kt:212,304,427 共 **6 处 Lowest/High 三元**（全部为弹层内嵌套项，逐一 Read 上下文核实）+ 死代码 UsedLorebooksSheet.kt:145 共 1 处。修订后总计约 **69 处位置 / 73 个三元表达式**（活代码 68/72，死代码 1/1）。

变体精确分类（第三轮修订版）：

| 变体 | 定义 | 数量 | 处置 |
|---|---|---|---|
| A-containerColor | Low/High 且用于卡片/Surface 背景 | **40** | 可机械替换（零视觉变化） |
| A-background | Low/High 但用于 `.background()`/渐隐 scrim/animateColorAsState 分支 | **7** | 色值逐像素等价，可替换；其中 2 组 scrim（SettingSearchPage:811+866、ConversationList:274+293）**必须成对替换**并加注释 |
| B | Lowest/High（弹层内嵌套项**有意下沉**形成层级对比） | **15 处活代码**（清单见 Q17）+ 1 处死代码 | 禁止并入 groupContainerColor；新建 `sheetNestedItemColor()` token 收编（Q17）；死代码随 Q7 删除 |
| C | Low/Low 退化（ChatInput:347,713，亮色疑似笔误）/ Lowest/Highest（MinimalChatInput:393-397 注释明示）/ isSystemInDarkTheme 条件源 | **4** | 逐处单独决策，禁止机械替换 |
| D | Black/High（SettingTTSPage:1253、SettingSearchPage:746） | **2** | 属 AMOLED 族但**未判 amoledMode 就上纯黑**——仍是违规（原判定保留），但修复方向不是 groupContainerColor，而是接入 `rememberAmoledDarkMode` 判定（与 ChatInput:546/988/2118 同族模式） |
| E | 复合双三元（normalCardColor + disabledBackground，McpPage/ProviderPage 各 1 块） | **2 块** | 仅 normalCardColor 子表达式可换 groupContainerColor()（保留变量名与注释）；disabledBackground 保留 |

另登记的非三元 Lowest 用点（语义各异，均**不属于** sheetNestedItemColor/groupContainerColor 收编范围）：
- `SettingMcpPage.kt:207`：无条件 `surfaceContainerLowest` = 滑动删除露出底色（swipe reveal zone），独立语义，登记保留；
- `SettingMcpPage.kt:468` / `SettingProviderPage.kt:1048`：E 类块内 disabledBackground 的暗色分支（随 E 类处置）；
- `ContextStackIndicator.kt:112`：`Lowest else Color.White` 覆盖层（原「需人工复核」项维持）。

**修正后结论**：Phase 0-B 的迁移目标为「**40 处严格机械替换 + 7 处宽口径（成对注释）= 47 处**；23 处活代码 + 1 处死代码排除，按 §3 决策处置」。机械替换 B 类 15 处会把暗色从 Lowest 提亮到 Low、抹掉弹层内层级对比，**违反 AGENTS.md「深色下层级仍需可辨」验收标准**——这是复核拦下的最大隐患。

### 1.3 原报告中判定正确、直接采纳的核心结论

以下结论经复核全部成立，可按原报告执行：

1. P0×3 及修复方式（ConfirmDialog 状态模式接入，详见 §1.1）；
2. 60 处中 A 类 47 处的色对判定（Low/High 与 groupContainerColor 一致）；
3. HapticSwitch 参数兼容性（13 处均只传 checked + onCheckedChange）；
4. AppToaster 已全局挂载、5 个自建 SnackbarHostState 均无 action 按钮（能力覆盖无损失）；
5. EvoliaTimePickerDialog 可替换 AssistantAgentTaskPage 弹窗；
6. HomePage 水合修复语义等价；
7. 死代码 8 处零调用判定；
8. 形状/间距/字号/文案类的统计结论（本轮未发现口径错误）。

---

## 2. 设计决策表 Q1~Q11

> 决策状态说明：✅ 已定案（可直接执行）/ 🟡 建议方案待确认（给出推荐，需产品负责人点头）/ ⏸ 暂缓（依赖视觉验证）。

### Q1：MinimalChatInput 顶层 Picker 的 40dp 圆角 + surfaceContainerLow

| 字段 | 内容 |
|---|---|
| 问题背景 | 原报告将该处列为 P1 浮层基线离群；但代码注释（MinimalChatInput.kt:210-212,535）明示「光学圆角：外 40dp = 按钮 24dp 角 + 16dp 内边距」「Sheet 恒用 surfaceContainerLow，按钮内部自理 OLED」——是**有意识的设计**而非笔误 |
| 当前代码实现 | `pickerSheetShape = RoundedCornerShape(topStart=40.dp, topEnd=40.dp)`；`pickerSheetColor = surfaceContainerLow`；dragHandle=null |
| 涉及页面与组件 | MinimalChatInput 顶层功能 picker（模型/搜索/文件入口面板）；同流程子 sheet（ModelList.kt:204-205 等）为 AppShapes.BottomSheet(28dp)+High |
| 可选方案 | A. 对齐基线：28dp + High（与子 sheet 一致）B. 保留并收编 token `AppShapes.PickerSheet`(40dp) + 登记「面板型 picker」语义 C. 维持现状散值 |
| 对视觉和交互的影响 | A 会让顶层 picker 变浅（Low→High）圆角变小，面板感减弱；B 保持视觉不变、消除散值；C 不变但规范外散值继续存在 |
| 推荐方案及理由 | **B**（暂定，待视觉验证后定案）。理由：40dp 是自洽的光学系统（40=24+16 有注释依据），面板型 picker（按钮网格承载）与列表型子 sheet（滚动列表）形态不同，允许不同圆角属合理差异；但散值必须收编 token 防漂移。若截图对比后认为 40dp 与全 App 大圆角语言冲突，再降级为 A |
| 是否需要运行时截图验证 | **需要**（LIGHT/DARK 各一张，与 ModelList 子 sheet 同框对比） |
| 是否需要产品负责人确认 | 🟡 需要（B vs A 的取向） |

### Q2：Modes/Lorebooks/Reasoning 三个选择 sheet 的 surfaceContainerLow

| 字段 | 内容 |
|---|---|
| 问题背景 | 聊天模块 14 处 ModalBottomSheet 用 High，仅这 3 处用 Low；复核又发现 **15 处** B 类弹层嵌套项用 Lowest（Q17 清单）——浮层底色实际存在 High/Low/Lowest 三档并存 |
| 当前代码实现 | ChatInput.kt:2191,2330、ReasoningPicker.kt:127 用 `surfaceContainerLow`；其余浮层用 High |
| 涉及页面与组件 | 聊天输入区模式/世界书/推理强度三个选择弹层 |
| 可选方案 | A. 统一浮层容器=High，Low/Lowest 仅允许用于浮层内嵌套项 B. 承认 Low 为「轻量选择器」合法档位 C. 逐个保留现状 |
| 对视觉和交互的影响 | A 使所有浮层容器统一、层级语义清晰（容器=High，嵌套项=Lowest 下沉）；B 容忍两档容器并存；C 不一致继续 |
| 推荐方案及理由 | **A**。理由：容器底色统一 High 后，「嵌套项下沉（Lowest）」的 B 类设计才能成立为体系（容器 High vs 嵌套 Lowest 形成稳定两级）；Low 作为容器色与 High 竞争只会继续扩散歧义。3 处改动小 |
| 是否需要运行时截图验证 | 需要（DARK 模式对比三档观感） |
| 是否需要产品负责人确认 | 🟡 需要 |

### Q3：消息操作弹层深色底（纯黑 vs Lowest）

| 字段 | 内容 |
|---|---|
| 问题背景 | ChatMessageActionsSheet（ChatMessageActions.kt:253-351）深色用 surfaceContainerLowest；VoiceMessageActionsSheet（ChatMessageV2.kt:1965-2095）深色直写 Color.Black；同语义组件两种深色观感 |
| 当前代码实现 | 两份逐行雷同的操作卡结构，色对分叉 |
| 涉及页面与组件 | 聊天消息长按操作弹层（文本消息/语音消息） |
| 可选方案 | A. 统一 Lowest（列表下沉设计）B. 统一 Color.Black（沉浸黑卡）C. 抽 SheetActionCard 时按弹层容器配色派生 |
| 对视觉和交互的影响 | A 与 Q2 的「容器 High + 嵌套 Lowest」体系自洽；B 黑卡更沉浸但与弹层容器割裂（原报告观点）；C 结构统一后取色随容器 |
| 推荐方案及理由 | **A + C 组合**：抽共享 SheetActionCard，深色统一 Lowest。理由：Lowest 保层级可辨（AGENTS.md 验收标准）；顺带解决 ChatMessageV2 微信弹窗 4 处 Color.Black 应改用同文件 WeChatAiDark 成对常量的问题（C9） |
| 是否需要运行时截图验证 | 需要（微信模式 + 普通模式 DARK 各一张） |
| 是否需要产品负责人确认 | 🟡 低争议，建议默认 A 执行、截图留档供否决 |

### Q4：列表卡片家族基线（CardLarge+Low vs CardMedium+High）

| 字段 | 内容 |
|---|---|
| 问题背景 | 原报告列为 P2「同语义不同形」；用户特别要求**先建立卡片语义分类，不要一刀切** |
| 当前代码实现 | 通话列表卡 CardMedium+High（HistoryCallPage.kt:181-184）；电台/拓展/备份内容卡 CardLarge+surfaceContainerLow（RadioHomePage.kt:487、EpisodeCard.kt:95、ExtensionWorkshopPage.kt:707）；设置分组卡 groupContainerColor；ConversationList 内嵌提示卡异构 |
| 涉及页面与组件 | 全 App 列表卡 |
| 可选方案 | 见 §4 卡片语义分类表（方案即分类本身） |
| 对视觉和交互的影响 | 按 §4 分类后，每类卡片有自己的形状/容器色规范，不再追求全局同形 |
| 推荐方案及理由 | **采用 §4 分类**：内容流卡=CardLarge+Low（主流现状）；分组列表卡=groupContainerColor+组位形状；紧凑列表卡=CardMedium+High 仅限信息密集行（通话记录）；内嵌提示卡独立。理由：三种现状各有信息密度依据，强行统一会破坏某一场景的可读性 |
| 是否需要运行时截图验证 | 需要（三类卡片 DARK/LIGHT 各一张对照） |
| 是否需要产品负责人确认 | 🟡 需要（确认分类框架） |

### Q5：InlineSpinner 是否增设 20dp 档

| 字段 | 内容 |
|---|---|
| 问题背景 | 规范仅 24/16 两档，但实际使用 20dp×6、18dp×7——两档规范与现实脱节 |
| 当前代码实现 | InlineSpinner 组件两档；散布 15 处非标尺寸 |
| 涉及页面与组件 | 全 App 行内加载（密集列表行、配置面板、按钮旁） |
| 可选方案 | A. 严守两档（20→16 或 24）B. 增设 20dp 档（24 默认 / 20 紧凑 / 16 micro）C. 增设但仅限登记场景 |
| 对视觉和交互的影响 | A 在密集列表行内 24dp 偏大、16dp 偏小；B 匹配实际布局；C 折中但增加管理成本 |
| 推荐方案及理由 | **B**。理由：18dp 的 7 处与 20dp 的 6 处合并为 20 档后，非标尺寸归零且符合真实布局需求；16dp 保留给按钮内/极紧凑场景。组件改动一个 when 分支 |
| 是否需要运行时截图验证 | 轻度（三档同框对照一张） |
| 是否需要产品负责人确认 | 🟡 低争议，建议默认 B |

### Q6：i18n 语言基线与规范

| 字段 | 内容 |
|---|---|
| 问题背景 | 约 20 文件 200+ 处硬编码文案（中英混排）；无既定规范导致新代码持续引入 |
| 当前代码实现 | `values/`（英文默认）+ `values-zh/`（中文）双目录结构已存在（common 模块含 values-zh）；新页面持续硬编码 |
| 涉及页面与组件 | 全 App（重灾区：助手导入族、BackgroundTaskCard、电台播放设置、通话历史/详情、WebView、拓展中心） |
| 可选方案 | A. 英文基线+中文翻译（维持现有 res 结构）B. 中文基线+英文翻译（需翻转 res 结构）C. 双语并行维护 |
| 对视觉和交互的影响 | 切换系统语言后文案正确性；对纯中文用户无感知差异 |
| 推荐方案及理由 | **A**。理由：现有 values/（英文默认）+ values-zh/ 结构即是 A，翻转成本高且无收益。配套规范：①新代码/重构代码禁止字面量 UI 文案（含 toast/contentDescription）②同一控件在不同页面必须引用同一资源 key（反例：「播放队列」RadioHomePage 资源化 vs RadioChannelPage 硬编码）③迁移按模块分批，每批先补 key 再替换 |
| 是否需要运行时截图验证 | Phase 4 末做英文环境全量走查 |
| 是否需要产品负责人确认 | 🟡 需要（语言方向是产品决策） |

### Q7：死代码 8 处处置

| 字段 | 内容 |
|---|---|
| 问题背景 | UserMessageDropdown.kt（133 行）、LorebookStackIndicator.kt（216 行）、UsedLorebooksSheet.kt（306 行）、MinimalFileButton（MinimalChatInput.kt:1209-1275）、ActivityPill 旧壳（:605-623,731-745）、ReasoningLevelCard（ReasoningPicker.kt:283-345）、SearchBarWithToggle（SettingProviderPage.kt:297-333）、BackupPage 注释代码（:254）——全部经全仓 grep 验证零调用 |
| 当前代码实现 | 源码树内死文件/死段，含旧样式（会误导后续开发抄错基线） |
| 涉及页面与组件 | 无运行时影响 |
| 可选方案 | A. 直接删除 B. 移入 legacy/ 目录保留 C. 保留不动 |
| 对视觉和交互的影响 | 无 |
| 推荐方案及理由 | **A**。理由：git 历史可回溯；死代码中的旧样式（UsedLorebooksSheet 的 "Lorebook Entries Used" 硬编码、旧弹层配色）正是新代码抄错基线的污染源 |
| 是否需要运行时截图验证 | 不需要（删除后编译+冒烟即可） |
| 是否需要产品负责人确认 | ✅ 不需要（建议默认 A，无需等待） |

### Q8：ChatInput 悬浮输入条 35dp 圆角

| 字段 | 内容 |
|---|---|
| 问题背景 | ChatInput.kt:302-303,346 `cornerRadius = 35.dp` 非 token，是聊天页悬浮输入条的视觉特色 |
| 当前代码实现 | 局部 val 35dp + RoundedCornerShape(cornerRadius) |
| 涉及页面与组件 | 普通模式悬浮输入条（MinimalChatInput 不涉及） |
| 可选方案 | A. 收编 token `AppShapes.InputBar`(35dp) B. 归并 ButtonRounded(20)/CardLarge(28) C. 保留散值 |
| 对视觉和交互的影响 | A 视觉不变、消除散值；B 改变聊天页核心视觉（不建议）；C 不变 |
| 推荐方案及理由 | **A**。理由：聊天输入条是产品核心辨识元素，35dp 有存在价值；收编 token 后语义明确且全局唯一 |
| 是否需要运行时截图验证 | 不需要（视觉不变） |
| 是否需要产品负责人确认 | ✅ 低争议，建议默认 A |

### Q9：助手行组件合并（AssistantPage 卡片式 vs HomePage 简洁行）

| 字段 | 内容 |
|---|---|
| 问题背景 | 原报告 P1-R4 建议抽公共 AssistantRow；用户特别提示**不应仅因结构相似就合并** |
| 当前代码实现 | AssistantPage.kt:546-669（groupContainerColor 背景 + 40dp 圆头像 + Tag 行 + 拖拽排序/滑动删除，管理语义）；HomePage.kt:431-526（透明背景 + 48dp 方圆头像 + 未读角标 + 拖拽，入口语义）；AssistantSearchPage 复用 AgentItem |
| 涉及页面与组件 | 助手管理页 / 首页 / 助手搜索页 |
| 可选方案 | A. 合并为参数化组件 B. 不合并，登记为有意分治 C. 部分共享（仅头像+名字+Tag 行子组件） |
| 对视觉和交互的影响 | A 需要大量 boolean/样式参数，参数爆炸风险高，且两场景信息密度差异（管理页显示 Tag/描述行）会被参数化稀释；C 共享子部件可消除头像/Tag 行的重复而不强制整体同构 |
| 推荐方案及理由 | **C（弱共享）**：不合并整体组件；把「头像+名称+Tag 行」抽为小组件共享，外围布局（背景/手势/角标）各自保留。理由：管理列表与入口网格是两种信息架构（用户判断一致）；整体合并属过度抽象。原报告 P1-R4 降级为 P2-C |
| 是否需要运行时截图验证 | 不需要（维持现状视觉） |
| 是否需要产品负责人确认 | ✅ 建议默认 C（无需等待） |

### Q10：语音气泡 18dp 圆角

| 字段 | 内容 |
|---|---|
| 问题背景 | VoiceMessageBubble.kt:156 用 18dp，全 App 消息气泡体系为 20/6dp |
| 当前代码实现 | Surface(shape = RoundedCornerShape(18.dp)) |
| 涉及页面与组件 | 聊天语音消息条（微信模式/普通模式均用） |
| 可选方案 | A. 对齐 20dp（MessageOutgoing/Incoming token）B. 保留 18dp 并注释 C. 收编 token |
| 对视觉和交互的影响 | A 语音条与文本气泡完全同构；B 保持略紧凑的语音条形态 |
| 推荐方案及理由 | **⏸ 暂缓至视觉验证**：截图对比 18dp vs 20dp 在语音条（含波形）上的实际观感差异；若无显著差异取 A 归一 |
| 是否需要运行时截图验证 | **需要**（DARK 下语音条+文本气泡同框） |
| 是否需要产品负责人确认 | ⏸ 验证后再定 |

### Q11：CircularWavyProgressIndicator 与 InlineSpinner 语义分界

| 字段 | 内容 |
|---|---|
| 问题背景 | 原报告将 BackupPage 5 处裸 CircularWavy 列为双轨违规；用户特别要求**先明确两者语义区别** |
| 当前代码实现 | InlineSpinner（common，24/16 两档）用于行内状态；CircularWavyProgressIndicator（M3E 波浪，M3 新组件）在 BackupPage 5 处 16/18/24dp 多档裸用、SettingProviderDetailPage:1031 线型波浪 |
| 涉及页面与组件 | 备份页、Provider 详情页（连接测试）、全 App 行内加载 |
| 可选方案 | A. 全部收敛 InlineSpinner B. 建立语义分界：行内/按钮内状态=InlineSpinner，区块级过程等待=CircularWavy（统一 24dp）C. 全部换 CircularWavy |
| 对视觉和交互的影响 | A 备份页波浪观感消失；B 两者各司其职、消除尺寸散值；C 与聊天模块 LoadingIndicator 混入问题对齐但改动面大 |
| 推荐方案及理由 | **B**。理由：波浪指示器是 M3E 的「过程表达」语言（更大面积、更强的活动感），适合区块级等待（备份上传/连接测试）；InlineSpinner 是「状态标记」语言（小、静）。语义分界 + 尺寸统一 24dp 即消除散值又不抹掉 M3E 表达。ContextRefreshDialog:27,224 的 LoadingIndicator 归入 B 的 CircularWavy 语义或换 InlineSpinner 视位置 |
| 是否需要运行时截图验证 | 需要（备份页上传中 DARK/LIGHT 各一张） |
| 是否需要产品负责人确认 | 🟡 需要（确认语义分界框架） |

---

## 3. 复核中新增的决策项 Q12~Q17

复核发现的原报告未覆盖决策点：

### Q12：OneUITopAppBar API 扩展 vs 登记豁免（修正原「14 处待统一」）

| 字段 | 内容 |
|---|---|
| 背景 | 复核证实 16 处裸 TopAppBar 中 11 处依赖组件不支持的特性：String-only title（AssistantDetailPage 动画标题、RadioHomePage/ChatHistorySearch/AssistantSearch/DiarySearch 搜索框标题、SettingProviderDetailPage 图标+文字、TemporaryChatPage 双行标题）、无 colors 参数（HomePage/ImgGen/DiaryListPage 透明背景） |
| 当前实现 | OneUITopAppBar(title: String, scrollBehavior 必填, largeTitle, navigationIcon, actions)；背景硬编码 colorScheme.surface |
| 可选方案 | A. 扩展组件：`title: String` + 可选 `titleContent: @Composable?()` 重载 + `colors` 参数 B. 11 处登记豁免，仅 4~5 处纯文本页替换 C. A+B 组合（先换 4~5 处，扩展 API 后再消化搜索框/透明类） |
| 影响 | A 扩展组件有回归风险（49 个现有采用页面受影响）；B 维持现状差异；C 渐进 |
| 推荐方案及理由 | **C**：Phase 1 先替换 4~5 处纯文本页（SettingAboutPage/SettingPermissionCheckPage/SettingUserProfilePage/MenuPage，注意 64→56dp 高度微变需截图）；API 扩展（titleContent 重载 + colors 参数）单独作为组件任务排期，验证 49 个存量页面零回归后再消化剩余 11 处。**禁止在未扩展 API 前强行替换** |
| 截图验证 | 替换的 4~5 页各一张（替换前后对比） |
| 产品确认 | ✅ 技术决策，无需产品 |

### Q13：HapticSwitch 分级迁移（第三轮逐处核查修订）

| 字段 | 内容 |
|---|---|
| 问题背景 | HapticSwitch（HapticSwitch.kt:32）用 `remember(checked)` 乐观本地态实现「滑块即时移动」——**无严格受控模式**。乐观时序在本地态场景无问题，但在异步持久化场景会造成 UI 与真实数据状态分叉 |
| 当前代码实现 | 组件签名：`checked / onCheckedChange / modifier / thumbContent / enabled / colors`，无 interactionSource、无 optimistic 参数；滑块翻转先于 onCheckedChange 执行 |
| 涉及页面与组件 | 13 处裸 Switch（第三轮逐处追踪写入路径后重新分类） |
| 可选方案 | A. 全量乐观替换 B. 组件增加 `optimistic: Boolean = true` 参数：本地态 7 处默认乐观、异步持久化 6 处显式传 `optimistic = false` 严格受控，且在迁移任务内**同步补齐**写入失败处理 C. 仅替换本地态 7 处，异步 6 处保留裸 Switch |
| 对视觉和交互的影响 | A 异步 6 处在写入失败时出现「开关显示已开但实际未生效」的状态分叉，且失败路径完全静默；B 视觉零变化、行为按场景分级，写入失败有明确反馈；C 留下 6 处无触觉孤例 |
| 推荐方案及理由 | **B**。逐处核查证据：①**本地/运行时态 7 处（乐观安全）**：TTSProviderConfigure:553,1871,1892（`local* = it` 编辑态，点保存才落库）、ExtensionWorkshopPage:576（卸载弹窗本地态）、AssistantImportDoubaoPage:235（`vm.isMainAgent` 是 `mutableStateOf` 编辑态，导入时才消费）、RadioEpisodePage:554,618（`player.setSpeedOnlyCurrent/setSleepTimerEndOfEpisode` → MediaPlaybackController.kt:232,319 内存 StateFlow）；②**异步持久化 6 处（必须严格受控）**：SettingMiniAppsPage:175,211,261 与 ExtensionWorkshopPage:410（`registry.setExtensionEnabled/setToolEnable` → Room `extensionDAO.setEnabled`，**调用点 `scope.launch{}` 无 try-catch、注册表与仓库链路无 runCatching、无任何失败提示**）、DiaryListPage:986（`vm.toggleAutoDiary` → `settingsStore.update` DataStore，且 **DiaryListPage:150 已手动 `haptics.perform(HapticPattern.Pop)`——直接替换会双触觉，迁移时须移除手动调用**）、BackupPage:455（`vm.updateSettings` → `settingsStore.update`，BackupVM.kt:64-68 无 try-catch）。**原则落地**：不得把尚未实现的错误提示当作既有补偿机制——失败处理是本次迁移任务的一部分（每处补 try-catch + AppToaster Error 提示），不是「已有机制可依赖」。严格模式实现成本低（组件内按参数跳过本地态直传 checked，约 5 行） |
| 是否需要运行时截图验证 | 静态截图不需要；**需要手工行为验证**：异步 6 处在断网/异常场景下滑块应回弹（严格态生效）+ 出现失败提示 |
| 是否需要产品负责人确认 | ✅ 交互技术决策（分级原则：本地态乐观、持久化严格，已定案留档） |

### Q14：AppToaster 弹窗遮挡豁免与迁移口径修正

| 字段 | 内容 |
|---|---|
| 背景 | ①AppToasterHost 已全局挂载（RouteActivity:428/667 + LocalToaster），无需逐页改造 ②AppToaster 渲染在 Activity 窗口内，会被 Compose Dialog/BottomSheet 窗口遮挡；系统 widget.Toast 是独立浮层不受影响 ③AppToaster 时长为裸毫秒 `duration: Long = 6000L`（AppToast.kt:91,116），无语义档位 |
| 逐处核定（第三轮，按真实用途） | 见下方时长映射表 |
| 可选方案 | A. 全部按 3000ms 替换 B. 按用途建立时长标准并逐处映射；豁免 3 处；Export.kt 随 Phase 2 穿参 |
| 推荐方案及理由 | **B**。理由：错误提示需要更长停留时间（系统 LENGTH_LONG≈3.5s 的意图就是「重要内容多停留」），统一 3000ms 会压缩错误可读时间；跨应用跳转场景必须保留系统 Toast |

**AppToaster 时长标准（新增规范，写入 §8 组件规范沿用）**：

| 档位 | 值 | 用途 |
|---|---|---|
| SHORT | 2500ms | 轻量确认（已复制/已保存/检查中）——略长于系统 LENGTH_SHORT≈2s，补偿顶部卡片需阅读时间 |
| MEDIUM | 4000ms | 一般操作结果（导入成功/设置生效） |
| DEFAULT/LONG | 6000ms | 错误、失败、需要用户行动的提示（组件默认值） |

**逐处映射表（活迁移 4 处 Toast + 5 处 Snackbar）**：

| 调用点 | 原实现/用途 | 迁移后 |
|---|---|---|
| SettingAboutPage.kt:246 | Toast SHORT「检查更新中」（过程提示） | AppToaster Info + SHORT |
| SettingAboutPage.kt:254 | Toast SHORT「已是最新版本」（结果） | AppToaster Success + SHORT |
| SettingAboutPage.kt:258 | Toast SHORT「检查更新失败: …」（**错误却用了 SHORT**，属原实现不当） | AppToaster Error + LONG（修正原缺陷） |
| SettingCallRingtonePage.kt:147 | Toast SHORT 导入成功（launcher 回调，无弹窗遮挡） | AppToaster Success + MEDIUM |
| SettingCallRingtonePage.kt:158 | Toast LONG 导入失败（TOO_LARGE/TOO_LONG/INVALID） | AppToaster Error + LONG |
| AssistantDetailPage.kt:199 | Snackbar VM snackbarMessage（操作结果流） | AppToaster，按消息来源 type 映射（结果 Success+MEDIUM / 错误 Error+LONG） |
| SettingMiniAppsPage.kt:70 | Snackbar 抽屉操作反馈 | 同上 |
| ExtensionCreatorPage.kt:181 | Snackbar 草稿保存/校验反馈 | 同上 |
| SettingPrinterPage.kt:63 | Snackbar vm.resultMessage（打印结果） | 同上 |
| SettingMcpToolDescPage.kt:67 | Snackbar vm.errorEvent（**批量简化错误**） | AppToaster Error + LONG |

**豁免登记（3 处，保留系统 widget.Toast）**：

| 调用点 | 豁免理由 | 类型 |
|---|---|---|
| SettingSandboxFilePage.kt:175 | 预览 Dialog 打开期间需可见（源码注释明示） | 弹窗遮挡豁免 |
| SettingCallRingtonePage.kt:272 | 裁剪 Dialog 未关闭时弹出 | 弹窗遮挡豁免 |
| SettingPage.kt:464 | 「感谢支持」在跳转支付宝瞬间发出，**依赖系统浮层跨应用可见性**（App 退后台后 AppToaster 不可见）——第三轮新识别 | 跨应用豁免 |

Export.kt:339,404 推迟至 Phase 2 穿参改造（成功 MEDIUM / 失败 LONG）。

| 截图验证 | 替换页各一张（顶部卡片样式留档）；豁免项不截图 |
| 产品确认 | ✅ 技术决策（豁免登记即可；SettingPage:464 若产品希望改为应用内提示需另行设计） |

### Q15：EmptyPlaceholder 组件扩展后迁移

| 字段 | 内容 |
|---|---|
| 背景 | 组件签名 `EmptyPlaceholder(text, modifier, icon?)` 无副标题/引导按钮；SettingMiniAppsPage（引导行「前往 发现 → 拓展中心」）、SettingProviderDetailPage（hint 行）直接替换会丢信息；ConversationList:176 卡片式提示是异构形态不可替换 |
| 可选方案 | A. 组件加 `subText: String?` 参数后全量迁移（ConversationList 除外）B. 仅迁移 10 处零损失点，2 处丢副标题的等组件扩展 C. 不迁移 |
| 推荐方案及理由 | **B → A 两步**：Phase 1 先做 10 处零损失替换（FavoritesPage、ChatHistorySearchPage、SettingMcpPage、SettingMcpToolDescPage、SettingRpOptimizationsPage、SettingModesPage、SettingTTSPage、TTSProviderConfigure×2、ImgGenPage——注意 ImgGen 图标 64→48dp 视觉微变需截图）；`subText` 扩展进入组件待办，扩展后再消化 2 处。ConversationList 登记异构豁免 |
| 截图验证 | ImgGenPage 空态前后对比 |
| 产品确认 | ✅ 无需 |

### Q16：ProviderListItem 统一前的行为决策（选中动画与禁用态）

| 字段 | 内容 |
|---|---|
| 背景 | 已核实四套列表项行为差异：TTS/ASR 选中时 `animateColorAsState` 双动画（背景+文字，spring 同参）；Provider/Search 静态色三元；Provider/Search 有 disabledBackground 双三元禁用态，TTS/ASR 无（或不同实现）；ColorMatrix 置灰在 Provider/MCP 两处逐字复制 |
| 可选方案 | A. 统一组件默认带选中动画（改变 Provider/Search 现状）B. 统一组件动画可选参数（`animated: Boolean`），各页保持现状 C. 不统一 |
| 推荐方案及理由 | **B + 决策动画最终态**：组件带 `animatedSelection: Boolean = true` 参数，迁移时 Provider/Search 显式传 false 保持现状；随后作为独立视觉决策（是否让四页统一带动画）交产品拍板。**禁止静默改变任何一页现状**。禁用置灰抽 `grayscaleModifier()` 扩展函数（纯函数零风险） |
| 截图验证 | 四页列表 DARK/LIGHT 各一张（迁移前后对照） |
| 产品确认 | 🟡 动画是否全页统一需产品点头 |

### Q17：弹层嵌套下沉 `sheetNestedItemColor()` token 化（第三轮修正为 15 处）

| 字段 | 内容 |
|---|---|
| 问题背景 | 原文档 Q17 写「9 处」但枚举误含 TTS:1253（实为 D 类纯黑）计成 10；第三轮全量 `surfaceContainerLowest` 扫描后确定最终清单——首轮枚举还**遗漏了 SearchPicker×3 与 ContextSourcesSheet×3**。逐处 Read 上下文核实容器归属后定案 |
| 当前代码实现 | 见下表（表达式均为 `if (dark) surfaceContainerLowest else surfaceContainerHigh` 变体） |
| 涉及页面与组件 | 聊天操作弹层、各「添加服务」弹层、两个 Picker 弹层、上下文来源弹层 |
| 可选方案 | A. 新建 `sheetNestedItemColor()`（暗 Lowest/亮 High）收编 B. 各处保留散值 C. 全部取消下沉改用 groupContainerColor |
| 对视觉和交互的影响 | A 消除散值、保留下沉层级；C 会抹掉弹层内层级对比（违反深色验收标准） |
| 推荐方案及理由 | **A**。下沉设计在 5 个模块独立出现，是隐性设计共识，升格为显式 token；token 定义放 Theme.kt 与 groupContainerColor 并列，注释写明「仅用于浮层内嵌套卡片/列表项」。SearchPicker:450 为三支变体（selected→primaryContainer），仅替换其暗/亮未选中分支；SearchPicker:506 的 contentColor 含 AMOLED 白字分支，迁移时保留 |
| 是否需要运行时截图验证 | 与 Q2 合并验证（弹层开态 DARK/LIGHT） |
| 是否需要产品负责人确认 | ✅ 设计系统内部收敛，无需产品 |

**完整迁移清单（15 处活代码，全部核实为 ModalBottomSheet/弹层内嵌套项）**：

| # | 文件:行号 | 所属弹层（已核实容器） | 组件 | 迁移 |
|---|---|---|---|---|
| 1 | ChatMessageActions.kt:253 | ChatMessageActionsSheet | 操作卡（引用/多选族） | ✓ |
| 2 | ChatMessageActions.kt:288 | 同上 | 操作卡 | ✓ |
| 3 | ChatMessageActions.kt:320 | 同上 | 操作卡 | ✓ |
| 4 | ChatMessageActions.kt:351 | 同上 | 操作卡 | ✓ |
| 5 | SettingLorebookDetailPage.kt:1447 | AssistantLorebookToggleSheet（ModalBottomSheet） | 分组卡 | ✓ |
| 6 | SettingMcpPage.kt:407 | McpServerAddSheet | 预设项卡 | ✓ |
| 7 | SettingProviderPage.kt:943 | AddButton 添加弹层 | 预设项卡 | ✓ |
| 8 | McpPicker.kt:179 | McpPickerButton→ModalBottomSheet(:113) | 服务器卡 | ✓ |
| 9 | ExtensionPicker.kt:228 | ExtensionPickerButton→ModalBottomSheet(:117) | 扩展卡 | ✓ |
| 10 | SearchPicker.kt:374 | SearchPicker→ModalBottomSheet(:161) | 服务行卡 | ✓ |
| 11 | SearchPicker.kt:450 | 同上 | 服务项（三支：选中 primaryContainer/暗 Lowest/亮 High） | ✓ 仅暗/亮分支 |
| 12 | SearchPicker.kt:506 | 同上 | 服务配置卡（contentColor 含 AMOLED 白字分支保留） | ✓ |
| 13 | ContextSourcesSheet.kt:212 | ContextSourcesSheet | 来源行卡 | ✓ |
| 14 | ContextSourcesSheet.kt:304 | 同上 | 来源行卡 | ✓ |
| 15 | ContextSourcesSheet.kt:427 | 同上 | 来源行卡 | ✓ |
| — | UsedLorebooksSheet.kt:145 | 死代码文件（零调用） | — | **不迁移**，随 Q7 删除 |

**排除项勘误**：SettingTTSPage:1253 / SettingSearchPage:746 是 D 类 Black/High（Phase 0-B AMOLED 修复处理），**不属于本清单**——此即原文档「9 vs 枚举 10」矛盾的根源。

---

## 4. 卡片语义分类

替代原报告「列表卡片基线二选一」的一刀切方案。**同一语义类内部必须一致，跨类允许差异**：

| 类别 | 语义 | 形状 | 容器色 | 现状代表（第三轮实态核查） | 规范动作 |
|---|---|---|---|---|---|
| **K1 分组列表卡** | 设置项/表单分组、可拖拽排序列表 | 组位形状 `groupedShape()`（CardMedium 24 + ListItemSmall 10 系） | `groupContainerColor()` | 设置中心全部页面、首页智能体卡（HomePage AgentItem 包裹层） | 已有规范，迁移 40 处三元即可 |
| **K2 内容流卡** | 信息浏览流（媒体/应用/文件条目） | `AppShapes.CardLarge`(28) | `surfaceContainerLow` | RadioHomePage、EpisodeCard、ExtensionWorkshopPage 应用卡、BackupPage WebDAV 文件卡；**HistoryCallPage 通话列表卡（实态：CardMedium+High，HistoryCallPage.kt:181-184）** | 定为该类唯一基线；通话列表卡**对齐迁移**为 CardLarge+Low |
| **K3 强调信息卡** | 详情页重点功能块（播放器、录音回放） | **形状随内容体量，不固定** | `surfaceContainerHigh`（强调语义） | CallDetailPage 播放器卡（实态：**CardLarge + High**，CallDetailPage.kt:238-243） | 保留；限登记场景使用，禁止扩散。形状不设硬性 token（CardLarge/CardMedium 均可，按内容密度选） |
| **K4 内嵌提示卡** | 列表/表单/详情内的轻提示与状态条（非居中空态） | `AppShapes.CardSmall`(16) 或 CardMedium | `groupContainerColor()` 或 `surfaceContainerLow` | ConversationList:176 空态提示卡、CallDetailPage:161「未接通/已挂断」状态卡（实态：CardMedium+Low） | 登记为独立形态，不并入 EmptyPlaceholder |
| **K5 弹层嵌套项卡** | Sheet/Dialog 内部的列表项/操作卡 | 组位形状或 CardMedium | `sheetNestedItemColor()`（暗 Lowest/亮 High，Q17，15 处） | ChatMessageActions 操作卡、各「添加服务」弹层预设项、两个 Picker 卡 | Q17 token 化 |

**第三轮实态修正**：原文档 K3 写「CallDetailPage 播放器卡 CardMedium+High」与代码不符——实态为 **CardLarge + surfaceContainerHigh**（CallDetailPage.kt:238-243）；同页 :161 的「未接通/已挂断」信息卡实为 CardMedium+Low，归 K4。K3 的定义据此修正为「容器色 High（强调语义）+ 形状随内容」，不再是固定 CardMedium。HistoryCallPage 通话列表卡实态核实为 CardMedium+surfaceContainerHigh（HistoryCallPage.kt:181-184），属 K2，迁移方向不变。

---

## 5. UI 视觉基线验证方案

> 本节回答「静态审查无法验证的部分怎么验证」。所有视觉结论以本方案产出的截图为准；在此之前，原报告中的视觉判断一律视为「待验证的代码推断」。

### 5.1 设备与环境

| 项 | 值 |
|---|---|
| 设备 | 现有模拟器 Pixel_9_2（或同级 1080×2400） |
| 系统字体缩放 | 1.0x（基线）/ 1.3x（Phase 4 专项） |
| 主题档位 | LIGHT / DARK / AMOLED（设置→显示→深色模式 + AMOLED 开关） |
| 动态主题 | 关闭（基线用预设主题樱花粉）；动态取色链路另行单独验证（Phase 3） |
| 截图命令 | `adb exec-out screencap -p > file.png`（**禁止 adb shell screencap + pull**，二进制会损坏——项目实测教训） |

### 5.2 核心页面 × 状态矩阵（基线集，约 70 张）

每个页面至少覆盖三主题各 1 张；标注 ★ 的状态为原报告问题直接关联态：

| 模块 | 页面 | 必截状态 |
|---|---|---|
| 全局 | HomePage | 默认；★ 长按/滑动手势中间态可省略 |
| 全局 | MenuPage | 默认 |
| 全局 | DiscoverPage | 默认 |
| 聊天 | ChatPage | 有消息+工具调用展开；★ 微信模式（品牌色成对常量验证） |
| 聊天 | ChatList 搜索 | ★ 搜索命中高亮（P0-3 修复前后各一张，DARK 必截） |
| 聊天 | 消息长按弹层 | ★ ChatMessageActionsSheet 开（Q3 修复前后） |
| 聊天 | 输入区 | ChatInput 悬浮条（Q8）；★ Minimal picker 打开（Q1，含子 sheet 同框） |
| 聊天 | TemporaryChatPage | 默认（豁免登记页留档） |
| 设置 | SettingPage | 默认 |
| 设置 | SettingProviderPage / DetailPage | 列表；★ 添加服务弹层开（Q17 B 类验证） |
| 设置 | SettingTTSPage | 列表；★ 添加弹层开（P1-C1 Black 修复前后） |
| 设置 | SettingSearchPage | ★ 添加弹层开（同上） |
| 设置 | SettingMcpPage / ModesPage / AboutPage | 默认各一 |
| 助手 | AssistantPage / AssistantSearchPage | 默认（Q9 分治留档） |
| 助手 | AssistantDetailPage | 默认（豁免登记页留档） |
| 电台 | RadioHomePage / RadioEpisodePage | 默认；★ 播放中（K2/K3 卡片对照） |
| 拓展 | ExtensionWorkshopPage / SettingMiniAppsPage | 默认；★ 卸载确认弹窗开（P1-D1/D2 修复前后） |
| 备份 | BackupPage | 列表；★ 删除确认弹窗开（P0-1 修复后必截）；★ 上传中（Q11 波浪指示器） |
| 生图 | ImgGenPage | 默认 + ★ 图库空态（Q15 图标尺寸微变） |
| 通话 | HistoryCallPage / CallDetailPage | 默认（K2 迁移前后） |
| 收藏 | FavoritesPage | ★ 空态（Q15） |

### 5.3 截图判定流程（三分类）

每张截图按以下流程判定并登记：

1. **代码问题**：grep 模式命中（如硬编码色、非 token 圆角）且截图可见异常 → 进问题清单修复；
2. **实际视觉问题**：grep 未命中但截图可见（对比度不足、层级不可辨、溢出、错位）→ 新增问题条目（标注「运行时发现」）；
3. **合理业务差异**：截图可见差异但属 §4 卡片分类/豁免登记场景 → 登记「有意设计」留档，后续审计跳过。

判定记录表（每张截图一行）：`页面 | 主题 | 状态 | 判定(1/2/3) | 关联问题编号或豁免编号 | 备注`。

### 5.4 可复用验收清单模板

后续每个 Phase 的截图验收直接复用以下清单（勾选制）：

```markdown
## Phase N 视觉验收
- [ ] 涉及页面三主题（LIGHT/DARK/AMOLED）截图已产出并归档 docs/visual-baseline/phaseN/
- [ ] 修复点前后对比图各 1 张（DARK 必截）
- [ ] 无新增「白底黑字/浅底白字不可见」判定（判定流程 5.3）
- [ ] 深色下容器层级（Lowest→Low→High→Highest）同屏可辨
- [ ] 弹窗/Sheet/DropdownMenu 打开态截图配色符合 §2/§3 决策
- [ ] 1.3x 字体缩放抽查（涉及表单页必截）
- [ ] 判定记录表已更新（三分类登记完整）
```

### 5.5 重点截图验收卡（每张截图必须有明确验证目标，不为凑数截图）

> 仅对「修复类」截图建立验收卡；纯留档类截图（页面默认态）只需三主题齐全即可。每卡执行时填入实际截图路径。

| 卡号 | 截图对象 | 验证目标 | 对照对象 | 通过标准 | 阶段 |
|---|---|---|---|---|---|
| V-01 | ChatList 搜索态（命中词高亮）DARK | P0-3 高亮可读性 | 修复前同态截图 | 命中词与 tertiaryContainer 底对比度肉眼清晰可辨（目标 ≥4.5:1），LIGHT 模式不劣化 | 0-A |
| V-02 | BackupPage 删除按钮点击后 | P0-1 确认拦截 | 无（新行为） | 点删除→弹出 ConfirmDialog(dangerous=true)→确认后才执行删除；取消不删 | 0-A |
| V-03 | 工具预览 sheet 内记忆删除点击后 | P0-2 确认拦截 | 无 | 点删除→ConfirmDialog(dangerous)→确认才删；取消不删；确认失败时外层 Sheet 不关闭 | 0-A |
| V-04 | SettingTTS/Search「添加服务」弹层 DARK+AMOLED 各一张 | 0.6 纯黑修复 | 修复前（无条件纯黑） | DARK（非 AMOLED）预设项=groupContainerColor 与同页其他卡一致；AMOLED 开=纯黑保留 | 0-B |
| V-05 | groupContainerColor 迁移页抽样（SettingsModes/Backup/Home）DARK+LIGHT | 0.5 迁移等价性 | 迁移前同页 | 逐像素观感一致（暗 Low/亮 High 不变） | 0-B |
| V-06 | 消息操作弹层（文本+语音消息）DARK+微信模式 | Q3 双实现统一 | ChatMessageActionsSheet 现状 | 两套弹层深色底一致（Lowest）；微信弹窗无裸 Color.Black（用 WeChatAiDark） | Phase 2 |
| V-07 | MinimalChatInput 顶层 picker 打开（与 ModelList 子 sheet 同框）DARK | Q1 视觉取向判定 | ModelList 子 sheet | 产出对比图供产品拍板 40dp 保留 vs 对齐 28dp | 0-A（拍板用） |
| V-08 | 拓展/MiniApp 任一确认弹窗 DARK | Phase 1 D1/D2 配色合规 | ExtensionWorkshop 现状 | 三色显式 + AppShapes.Dialog(28dp)；深色无默认白/黑残留 | Phase 1 |
| V-09 | 空态迁移页抽样（ImgGenPage/FavoritesPage） | Q15 信息无损 | 迁移前 | 引导文案/副标题无丢失（subText 扩展落地后）；ImgGen 图标 64→48 变化已确认接受 | Phase 1/2 |
| V-10 | BackupPage 上传中态 | Q11 波浪语义 | 现状 | 区块级等待用 CircularWavy 24dp；行内小场景仍 InlineSpinner；两语义同屏可区分 | Phase 1 |
| V-11 | HapticSwitch 异步场景手工行为验证（SettingMiniAppsPage 开关） | Q13 严格态生效 | 无（行为验证非截图） | 模拟写入失败（如断网/异常注入）：滑块回弹 + 出现失败提示；成功路径滑块即时翻转 | Phase 1 |
| V-12 | K2 迁移后 HistoryCallPage 列表 | §4 卡片分类落地 | 迁移前（CardMedium+High） | 通话列表卡=CardLarge+surfaceContainerLow；CallDetailPage 播放器卡保持 High 强调 | Phase 3 |
| V-13 | 语音消息条 + 文本气泡同框（DARK） | Q10 圆角 18 vs 20dp 观感 | 18dp 现状 | 2dp 差异肉眼不可辨，语音条与文本气泡圆角同构（20dp） | Phase 1.10 |
| V-14 | Evolia 输入条（LIGHT，Low vs High） | D-3 退化三元亮色取值 | Low（现状） | High 下输入条整体与页面背景形成可见层级；Low 下外框与背景几乎同色 | Phase 1 |

### 5.5a 验收结果登记（2026-11-21，模拟器实测）

| 卡号 | 结果 | 证据 |
|---|---|---|
| V-01 | **修订后通过**：实测发现原修复路径（ChatListPreview）运行时不可达（previewMode 死状态，onClickMenu 从未被调用）；按产品拍板方案 a 实施了新功能——ChatHistorySearchPage 结果命中词高亮（tertiaryContainer/onTertiaryContainer）+ 删除死预览链。实测 DARK 模式命中词高亮清晰可读 | chat-history-search-nohighlight.png（旧证据）/ chat-history-search-highlight-NEW.png（新功能生效） |
| V-02 | **通过（用户实测）**：删除弹出「删除云端备份」dangerous 确认弹窗，取消保留、确认删除 | 用户手工实测确认 |
| V-03 | **通过（用户实测）**：删除记忆弹出「删除记忆？」dangerous 确认弹窗 | 用户手工实测确认 |
| V-04 | **通过**：TTS 添加弹层预设项纯黑→Lowest，与容器层级过渡自然 | tts-add-sheet-prefix/postfix.png 前后对比 |
| V-05 | **通过（部分）**：迁移页 DARK 抽样观感一致；全矩阵留 Phase V | settings-home / tts-tab DARK 前后对照 |
| V-13 | **通过，结案采纳 A（20dp）**：DARK 下语音条+文本气泡同框，18dp 与 20dp 观感无显著差异；语音条归一 20dp 与消息气泡同构 | visual-baseline/q10/dark-voice-18dp.png / dark-voice-20dp.png |
| V-14 | **通过，结案采纳 High**：动态取色（樱花）下 LIGHT 实测——Low 外框 #FFF0F1 与页面 #FFF8F7 几乎同色；High 外框 #F6E4E5 形成清晰层级。原三元两分支相同属笔误，改为 暗 Low / 亮 High | visual-baseline/d3/light-chat-input-low.png / light-chat-input-high.png |

### 5.6 基线建立时机

- **Phase 0 之前**先建立基线集（问题态截图，即「修复前证据」）；
- 每阶段完成后重截涉及页面（「修复后对比」）并勾选对应验收卡；
- 基线目录按 phase 组织，前后对比图成对存放；
- **验收卡未通过的修复不得合入主干**（判定流程 5.3 记录不通过原因）。

---

## 6. 修订后的分阶段实施计划

> 与原报告差异：①Phase 0 从「零风险机械替换」修订为「分级风险 + 语义先行」；②新增 Phase V（全 App 视觉回归，独立阶段）；③颜色迁移改为「先分类再替换」两步；④组件抽取改为「先梳理行为差异 → 决策 → 独立实施独立回归」；⑤i18n 规范前置到 Phase 0 定案。

### Phase 0：安全修复 + 规范定案（2~4 天，拆三个独立批次）

**目标**：消除 P0；定案全部设计口径；建立视觉基线。**三个批次各自独立编译、测试、提交，任一批次可单独 revert 回滚，不牵连其他批次。**

#### 批次 0-A：视觉基线 + P0 安全修复

| # | 事项 | 风险级 | 前置 |
|---|---|---|---|
| 0.1 | 视觉基线集截图（§5.2 全矩阵，修复前证据，含重点截图验收卡 §5.5） | — | 模拟器可用 |
| 0.2 | P0-1 WebDAV 删除接入 ConfirmDialog(dangerous=true)：`itemToDelete` state 模式，删除协程原样搬入 onConfirm | 低（复核确认无时序问题） | — |
| 0.3 | P0-2 记忆删除接入 ConfirmDialog：`showDeleteConfirm` state；保留「失败静默且外层 Sheet 不关闭」既有语义 | 低 | — |
| 0.4 | P0-3 搜索高亮改 `onTertiaryContainer`：**先运行确认深色对比度**（验收卡 V-01），色值若仍不足再定 | 低（视觉变化需截图验收） | 0.1 |

- **允许文件**：BackupPage.kt / BackupVM.kt（仅删除确认相关）、ChatMessageTools.kt、ChatList.kt、visual-baseline 截图目录
- **回滚边界**：独立 commit「fix(ui): P0 destructive-action confirmations + search highlight (P0-1/2/3)」；0.1 截图不入代码库主干争议区（放 docs/visual-baseline/phase0/）
- **批次验收**：编译+单测绿；三个 P0 对应验收卡 V-01~V-03 通过

#### 批次 0-B：颜色迁移 + AMOLED 修复 + 性能修复

| # | 事项 | 风险级 | 前置 |
|---|---|---|---|
| 0.5 | groupContainerColor 迁移：**仅 A 类**——containerColor 40 处（严格机械）+ A-background 7 处（成对 scrim 加注释），合计 47 处（清单见 §1.2） | 低（逐像素等价） | 0.1 基线 |
| 0.6 | D 类两处 Black/High：接入 `rememberAmoledDarkMode` 判定（AMOLED 开→Black，未开→groupContainerColor），**不是**简单替换 groupContainerColor | 低-中（需 DARK/AMOLED 双验证，验收卡 V-04） | 0.1 |
| 0.7 | DiaryEditorPage Color.White→onError、BackupPage Color.Red→error（等价语义替换） | 低 | — |
| 0.8 | HomePage 非主智能体路径改 `getFirstConversationMetaIdOfAssistant`（已核实注释明示「置顶优先，与列表序一致」，行为等价） | 低（行为等价） | — |

- **允许文件**：§1.2 A 类 47 处清单所列文件、SettingTTSPage.kt/SettingSearchPage.kt（仅 :1253/:746）、DiaryEditorPage.kt（仅 ：587 一处）、BackupPage.kt（仅 ：642 一处）、HomePage.kt（仅 ：320-326）
- **回滚边界**：三个独立 commit——「refactor(ui): migrate groupContainerColor (47 sites)」「fix(ui): AMOLED-aware sheet preset colors」「perf(ui): lightweight conversation lookup on HomePage」；迁移 commit 若出问题可单独 revert 而不回退 AMOLED 修复
- **批次验收**：编译+单测绿；grep 审计 A 类清单归零；深浅双模式走查设置中心/备份页/首页

#### 批次 0-C：死代码清理 + 规范定案

| # | 事项 | 风险级 | 前置 |
|---|---|---|---|
| 0.9 | 死代码 8 处删除（Q7）：3 个整文件 + 5 处死段；含死代码中的 B 类三元 UsedLorebooksSheet:145（随之消失） | 低 | — |
| 0.10 | i18n 规范定案（Q6）+ AGENTS.md 增补约束：禁裸 Switch（含 optimistic 分级原则）、页面 Toast 口径（Q14 三类豁免 + 时长标准）、顶栏豁免登记制、sheetNestedItemColor/groupContainerColor/surfaceContainer 语义分界 | — | Q6 拍板 |

- **允许文件**：8 处死代码文件/死段、AGENTS.md、docs
- **回滚边界**：两个独立 commit「chore(ui): remove dead UI components (8 sites)」「docs: UI 规范增补」
- **批次验收**：编译+单测绿+全 App 冒烟（死代码删除后）；grep 零引用确认

**明确不做**（防顺手扩散）：B/C/D/E 类三元 23 处活代码（§1.2，留 Phase 1 按 Q17/Q2 处置；D 类 2 处已在 0-B 处理）；HapticSwitch/AppToaster/TopAppBar/EmptyPlaceholder 替换（Phase 1）；任何共享组件抽取（Phase 2）。

### Phase 1：基础组件统一（1~1.5 周）

**目标**：共享组件绕开归零（按复核修正后的口径）。

| # | 事项 | 行为变化 | 前置 |
|---|---|---|---|
| 1.1 | `sheetNestedItemColor()` token 新建 + B 类 **15 处**收编（Q17 完整清单）；ChatInput:347/713 Low/Low 退化三元单独定案后处理（亮色 Low→High 是可见变化，需产品确认） | 2 处亮色可能变化 | Q2/Q17 |
| 1.2 | Modes/Lorebooks/Reasoning 3 处 sheet 对齐 High + BottomSheet 28dp（Q2） | 3 处深浅容器变化 | Q2 拍板 |
| 1.3 | 裸 Switch 13 处分级迁移（Q13-B 修订版）：①组件增加 `optimistic: Boolean = true` 参数（约 5 行）；②本地/运行时态 7 处乐观迁移；③异步持久化 6 处 `optimistic = false` 严格受控迁移 + **同任务补 try-catch + AppToaster Error 失败提示**（当前写入链无任何错误处理）；④DiaryListPage:150 移除手动 haptics 防双触觉 | 新增触觉；异步 6 处获得失败反馈（新行为）；严格态滑块可回弹 | Q13 |
| 1.4 | AppToaster 迁移 4 处 Toast + 5 处 Snackbar（Q14 逐处映射表：SHORT=2500ms/MEDIUM=4000ms/LONG=6000ms 按用途分档）；**豁免 3 处**（SettingSandboxFilePage:175、SettingCallRingtonePage:272 弹窗遮挡；SettingPage:464 跨应用跳转）；Export.kt 穿参改造推迟到 Phase 2 | 位置底部→顶部；错误提示时长修正（原 SHORT 不当→LONG） | Q14 |
| 1.5 | OneUITopAppBar 替换 4~5 处纯文本页（Q12-C 第一步；64→56dp 高度微变截图留档）；API 扩展立项不在本阶段 | 高度微变 | Q12 |
| 1.6 | EmptyPlaceholder 迁移 10 处零损失点（Q15-B 第一步） | ImgGen 图标 64→48 微变 | Q15 |
| 1.7 | 拓展家族 12 个裸 AlertDialog 补三色 + AppShapes.Dialog；卸载确认改 ConfirmDialog（支持自定义 content 扩展）；InputDialog 接入 3 处 | 视觉规范化 | — |
| 1.8 | AssistantAgentTaskPage 时间弹窗 → EvoliaTimePickerDialog（复核确认可直接替换） | 按钮配色规范化 | — |
| 1.9 | PrintStatusBadge → Tag(type)（按需扩 TagType）；BackupPage CircularWavy 5 处统一 24dp（Q11-B 语义落地） | 徽章配色统一 | Q11 |
| 1.10 | 非 token 圆角归并：4dp/2dp/6dp→Indicator(8dp)、100dp→ButtonPill、18dp 语音气泡→20dp（Q10 已结案）、40dp picker（Q1）、35dp InputBar 收编（Q8） | 部分视觉变化 | Q1/Q8/Q10 |
| 1.11 | 手写键盘避让 3 处 → ImeAware；InlineSpinner 尺寸收敛三档（Q5-B） | — | Q5 |
| 1.12 | `groupedShape()` 纯函数抽取 + 组位形状 18 处替换（先单测后替换）；Export.kt 成功 toast 时序修复；结束原因映射统一（HistoryCallPage 补 timeout/error 分支）；formatDateTime util 统一 | — | — |

**阶段验收**：§5.4 清单 + 涉及页面修复前后对比图。

### Phase 2：高价值共享组件沉淀（1.5~2 周，逐家族独立）

**目标**：消除 6 大复制家族。**每个家族独立实施、独立回归、独立提交**，一个家族出问题不阻塞其他家族。

| # | 家族 | 前置行为决策 | 独立回归范围 |
|---|---|---|---|
| 2.1 | `ServiceListSkeleton`（视觉骨架共享：图标+名称+Tag 行+拖拽手柄+容器色；含 grayscaleModifier 纯函数） | **Q16-B 已拍板**：`animatedSelection` 参数仅 TTS/ASR 传 true（单选器语义）；Provider/Search 不传选中态（管理入口语义，保持现状无高亮）——禁止给管理类页面加选中动画 | Provider/TTS/ASR/Search 四页增删改查+拖拽+选中（仅 TTS/ASR）+禁用；截图对照 docs/visual-baseline/q16/ |
| 2.2 | `PresetPickerSheet` | 弹层嵌套项色用 sheetNestedItemColor（Q17 已定） | 三页「添加服务」全流程 |
| 2.3 | `FullScreenPickerDialog` | 五套 picker 过滤维度参数化；行为逐项对照原实现 | TTS 音色/风格选择全流程 |
| 2.4 | `PasswordTextField` | 无（纯组合） | 各 Provider/搜索服务配置保存 |
| 2.5 | `SheetActionCard` + 消息操作弹层统一（Q3） | 深色 Lowest 定案；微信弹窗 4 处 Color.Black→WeChatAiDark | 长按文本/语音消息操作、微信模式 |
| 2.6 | `MediaFileInputRow` + `ChatSuggestionsRow` 统一 | 样式分叉二选一需产品确认（ButtonPill+outline vs CardSmall+background，截图对比） | 两种输入组件附件/建议流程 |
| 2.7 | 杂项：ModelPickerSheet 合并、LorebookCard 合并、SliderSettingCard 合并、权限弹窗合并、drag handle 抽取 | 各自对照原实现 | 对应页面 |

### Phase 3：核心页面打磨（1~2 周）

与原报告一致，叠加复核修正：

- 聊天页：浮层基线按 Q1/Q2 决策落地；ChatInput 29 处圆角专项；TopBar haptics；点击热区 ≥48dp；
- 设置中心：Phase 2 组件落地收尾；About/PermissionCheck 页改 SettingsGroup；EmailPage 表单范式；menuAnchor API 统一；
- 助手管理：SubPage 三断层收口（Profile/Import/MemoryConsolidation 对齐 PromptSubPage）；助手行按 Q9-C 弱共享落地；
- OneUITopAppBar API 扩展（titleContent 重载 + colors）→ 验证 49 个存量页面零回归 → 消化剩余 11 处裸 TopAppBar；
- 动态主题链路视觉验证（取色后的聊天页三主题走查）。

### Phase 4：i18n + 适配与无障碍（1~2 周，可与 Phase 3 并行）

- i18n 按模块分批迁移（Q6 规范：先补 key 再替换；新代码禁入硬编码）；
- 极小字号 8/9sp→≥10sp；BottomSheet 固定高度→弹性约束 ×4；
- 字体缩放 1.3x/2.0x 走查；深色实机走查（Markdown/代码块/AMOLED 层级）。

### Phase V（新增）：全 App 视觉回归（0.5~1 周）

**独立阶段，不在业务改造中夹带**：

1. 重截 §5.2 全矩阵（修复后态），与 Phase 0 基线成对归档；
2. 按判定流程 5.3 三分类复核全部差异，输出《视觉回归报告》：确认修复项关闭、豁免登记项留档、新发现问题进 backlog；
3. 三主题 + AMOLED + 动态主题四档全页面过一遍（含 Phase 1~4 未覆盖的次级页面）；
4. 产出修订版豁免登记表（作为后续开发的「有意设计」权威清单）。

### 依赖关系（修订版）

```
Phase 0（P0 修复 + 基线截图 + 口径定案）
   ├─→ Phase 1（依赖 Q1/Q2/Q5/Q11~Q15 拍板 + 基线截图）
   │      └─→ Phase 2（依赖 groupedShape/sheetNestedItemColor token）
   │             └─→ Phase 3（依赖 Phase 2 组件）
   └─→ Phase 4（依赖 Q6 i18n 规范；可与 2/3 并行）
Phase V（依赖 Phase 1~4 全部完成）
```

---

## 7. 实施护栏

### 7.1 通用护栏（全阶段）

| 项 | 要求 |
|---|---|
| 修改范围 | 仅当前阶段任务清单内的问题；**任何不属于当前阶段的业务问题不顺手修改**，登记到 backlog |
| 允许文件 | 每阶段任务列出明确文件清单（见各阶段）；共享组件新增放 common `ui/components/`（纯 Composable 无 Android 依赖）或 app `ui/components/`；token 只放 `ui/theme/Theme.kt` 与 `common/.../ui/theme/Shape.kt` |
| 禁止修改的业务行为 | 交互逻辑（点击/手势/导航/数据流）、数据持久化、工具/MCP/记忆链路、AGENTS.md 声明的硬约束行为（临时会话守卫、未读规则等）；涉及行为变化必须先在决策表登记 |
| 兼容性要求 | DataStore/Room 零改动（本计划全部为 UI 层）；共享组件新增参数必须带默认值且默认值=现主流行为 |
| 编译与单测 | 每个提交点 `./gradlew :app:compileDebugKotlin` + `:app:testDebugUnitTest` 全绿；纯函数抽取（groupedShape/formatDateTime/grayscaleModifier/结束原因映射）**先写单测再替换调用点** |
| 页面回归 | 每家族/每页改动后走「涉及页面主流程冒烟」（文档 §12 各阶段回归范围）；聊天链路改动必须覆盖普通/微信/临时会话三模式 |
| 双主题截图 | 视觉变化项必须产出修复前后对比（DARK 必截），按 §5.4 清单勾选 |
| Git 策略 | 每个家族/每批机械替换独立 commit（feat/refactor 前缀 + 问题编号，如 `refactor(ui): migrate groupContainerColor (P1, 40 sites)`）；**禁止混合多个家族于一个 commit**；每阶段结束打 tag（`ui-phase0` 等）；回滚策略：单 commit revert 即可回退单家族，阶段 tag 之间可整体回退 |

### 7.2 阶段专项护栏

| 阶段 | 额外护栏 |
|---|---|
| Phase 0 | **按 0-A/0-B/0-C 三批次独立执行**：每批次单独编译+单测+commit，回滚边界=批次内单 commit revert；颜色迁移**先确认语义再替换**（每处替换前核对 §1.2 分类表，A 类才动）；严禁把 B/C/D/E 类「顺手」替换；0.4 高亮色值必须过验收卡 V-01 才合入；0-B 三个 commit（迁移/AMOLED/性能）互不混合 |
| Phase 1 | HapticSwitch 替换逐处核对写入失败提示；AppToaster 替换点显式传 duration；TopAppBar 替换点截图对比高度；EmptyPlaceholder 迁移点核对无信息丢失 |
| Phase 2 | **先梳理原有功能差异再抽组件**：每家族产出「行为差异对照表」（参数/动画/状态差异逐项列出）→ 决策表登记 → 组件带参数覆盖差异 → 迁移时显式传参保持各页现状；迁移前保留原实现为对照（迁移 commit 单独于删除 commit） |
| Phase 3 | 聊天链路改动必须三模式冒烟（普通/微信/临时）；OneUITopAppBar API 扩展必须先跑 49 存量页面零回归验证 |
| Phase 4 | i18n 每模块一个 commit；补 key 与替换分两个 commit；英文环境全量走查 |
| Phase V | 只读验收阶段，禁止任何代码修改（发现问题只登记） |

### 7.3 新建组件登记表（职责边界）

每个 Phase 2 新组件创建时同步登记：

| 组件 | 职责 | 适用范围 | **不适用范围** |
|---|---|---|---|
| ProviderListItem | Provider 族列表行（图标+名称+状态+拖拽） | 四套 Provider/搜索/TTS/ASR 列表 | MCP 服务卡（结构差异大）、助手行（Q9 分治） |
| PresetPickerSheet | 「标题+搜索+预设列表」添加弹层 | 三套添加服务弹层 | 任意通用 Sheet |
| FullScreenPickerDialog | 全屏选择器（搜索+过滤+列表+完成） | 五套音色/风格 picker | 非全屏选择场景 |
| SheetActionCard | 弹层内操作行卡片 | 消息操作弹层族 | 页面级列表项 |
| PasswordTextField | 密码/API Key 输入+可见性切换 | 凭证输入 | 普通文本输入（用 InputDialog/FormItem） |
| groupedShape() | 组位圆角纯函数 | 连体分组卡 | 独立卡（无组位语义） |

---

## 8. 暂缓决策与待验证事项

| 编号 | 事项 | 暂缓原因 | 恢复条件 |
|---|---|---|---|
| D-1 | ~~Q1 Minimal picker 40dp~~ **已结案（2026-11-21 产品拍板）**：采纳方案 B——收编 token `AppShapes.PickerSheet`(40dp) + 登记「面板型 picker」语义；V-07 截图降级为留档项 | — | — |
| D-2 | ~~Q10 语音气泡 18dp~~ **已结案（2026-11-21 模拟器实测）**：采纳 A——语音条 18→20dp，与消息气泡圆角同构；V-13 证据见 `visual-baseline/q10/` | — | — |
| D-3 | ~~ChatInput:347/713 Low/Low 退化三元亮色取值~~ **已结案（2026-11-21 模拟器实测）**：改为暗 Low / 亮 High；V-14 证据见 `visual-baseline/d3/`（Low 与背景几乎同色，High 层级清晰；如需回退为单行改动） | — | — |
| D-4 | ~~McpPicker:179 / ExtensionPicker:228 的 Lowest 是否笔误~~ **已解决（第三轮）**：两者均核实位于 McpPickerButton/ExtensionPickerButton 的 ModalBottomSheet 内，属 K5 弹层嵌套项，归入 Q17 清单 | — | — |
| D-5 | ~~Q6 i18n 语言基线~~ **已结案（2026-11-21 产品拍板）**：采纳方案 A——英文基线+中文翻译，维持现有 res 结构；Phase 0-C 可执行 | — | — |
| D-6 | OneUITopAppBar API 扩展排期 | 需先验证 49 存量页面影响面 | Phase 3 立项 |
| D-7 | Export.kt AppToaster 穿参改造 | 需改顶层函数签名，随 Phase 2 输入组件统一一起做 | Phase 2 |
| D-8 | EmptyPlaceholder subText 扩展 | 组件变更需评估 14 个存量采用页面 | Phase 2 组件任务 |
| D-9 | 原报告遗留运行时验证项（Markdown 深色对比度、动态主题协调性、AMOLED 层级、8/9sp 低分屏可读性、UserProfile 键盘避让实测） | 静态审查无法验证 | Phase V 全矩阵覆盖 |
| D-10 | SettingPage:464「感谢支持」是否改为应用内提示 | 当前依赖系统浮层跨应用可见性（Q14 第三类豁免）；若产品希望迁移需重新设计提示时机（如返回 App 后补发） | 产品确认豁免登记或提出改造方向 |
| D-11 | SearchPicker:506 contentColor 的 AMOLED 白字分支 | 与 Q17 token 迁移无关（contentColor 非 containerColor），保留原样 | 随 Phase 1.1 迁移时一并复核 |
| D-12 | ~~Q16 Provider 族列表项共享方式~~ **已结案（2026-11-21 产品拍板）**：采纳方案 B——视觉骨架共享（图标+名称+Tag 行+拖拽手柄+卡片容器），「选中高亮+动画」参数化仅 TTS/ASR 单选页开启；Provider/Search 保持无选中态（实测证实加动画会误导交互语义） | — | — |

---

## 9. 需产品负责人拍板的决策清单（精简版）

> **2026-11-21 更新：Q1~Q11 已全部拍板（见附 3），本节仅余 Q16 待定（D-12）。**

| # | 决策 | 推荐选项 | 不拍板的后果 |
|---|---|---|---|
| 1 | Q1 Minimal picker 40dp | 收编 token 保留（待截图） | 散值继续存在 |
| 2 | Q2 浮层容器统一 High | 执行 | 三档容器并存扩散 |
| 3 | Q4 卡片语义分类（§4） | 采纳框架 | 一致性标准悬空 |
| 4 | Q5 InlineSpinner 三档 | 增设 20dp | 15 处尺寸漂移无法归档 |
| 5 | Q6 i18n 语言基线 | 英文基线+中文翻译 | Phase 4 无法启动 |
| 6 | Q11 波浪/Spinner 语义分界 | 采纳（区块级允许 CircularWavy 24dp） | 备份页整改方向不明 |
| 7 | Q16 四页选中动画是否统一 | 先参数化保持现状，动画统一另议 | 组件抽取被阻塞 |
| 8 | Phase 2 输入组件建议 chips 样式二选一 | 截图对比后定 | 家族合并阻塞 |

其余决策（Q3/Q7/Q8/Q9/Q12~Q15/Q17）按推荐方案默认执行，无需等待。

---

## 附 1：修订记录

| 轮次 | 日期 | 内容 |
|---|---|---|
| 第 1 轮 | 2026-11-21 | 基于审查报告产出初版决策文档：Q1~Q11 决策表 + 复核修正（60 处三元分类、组件替换行为差异）+ Phase 0~4 计划 + 护栏 + 视觉验证方案框架 |
| 第 2 轮 | 2026-11-21 | 复核修正落实：Q12~Q17 新增、卡片语义分类 §4、Phase V 视觉回归阶段 |
| 第 3 轮 | 2026-11-21 | 实施前最终核查修订（本轮）：①**Q13 重写**——13 处 Switch 逐处追踪写入路径，7 处本地态/6 处异步持久化（Room/DataStore，写入链无任何 try-catch 与提示），HapticSwitch 增加严格受控参数，DiaryListPage 双触觉修正，废除「依赖既有失败 toast」的错误假设；②**Q17 重写**——全量 Lowest 扫描发现首轮遗漏 6 处（SearchPicker×3、ContextSourcesSheet×3）+ 死代码 1 处，最终 **15 处活代码**迁移清单（逐处核实弹层容器），解决「9 vs 枚举 10」矛盾（根源=误含 TTS:1253 D 类）；③**Q14 重写**——AppToaster 时长分档标准（SHORT=2500/MEDIUM=4000/LONG=6000）+ 逐处用途映射表 + 新识别第三类豁免（SettingPage:464 跨应用跳转）；④**§4 卡片分类实态修正**——CallDetailPage 播放器卡实为 CardLarge+High（原写 CardMedium+High 有误），:161 状态卡实为 CardMedium+Low 归 K4，K3 定义改为「容器 High 强调 + 形状随内容」；⑤**Phase 0 拆分 0-A/0-B/0-C 三批次**（各自独立编译/测试/提交/回滚边界）；⑥**新增 §5.5 重点截图验收卡 V-01~V-12**（验证目标/对照对象/通过标准）；⑦§1.1/§1.2 统计勘误（69 位置/73 三元）；⑧D-4 结案、新增 D-10/D-11 |

## 附 3：产品拍板记录（2026-11-21，Q1~Q11 全部定案）

以下决策由产品负责人逐项确认，相关 Q 节的「推荐方案」即为最终采用方案：

| Q | 决策 | 落地要点 |
|---|---|---|
| Q1 Minimal picker 40dp | **方案 B** | 收编 token `AppShapes.PickerSheet`(40dp，top 圆角)；在 AppShapes 注释登记「面板型 picker 专用」语义；仅 MinimalChatInput 顶层 picker 使用；V-07 截图降级为留档 |
| Q2 浮层容器口径 | **方案 A** | 所有 ModalBottomSheet 容器统一 `surfaceContainerHigh + AppShapes.BottomSheet`；Low/Lowest 仅允许作为弹层内嵌套项（K5/sheetNestedItemColor）；Modes/Lorebooks/Reasoning 3 处对齐 |
| Q3 消息操作弹层深色 | **方案 A** | 统一 Lowest；随 Phase 2 SheetActionCard 抽取落地；微信弹窗 4 处 Color.Black→WeChatAiDark |
| Q4 卡片家族 | **采纳 §4 分类** | K1~K5 语义分类为唯一标准，不做全局一刀切；HistoryCallPage 通话列表卡对齐 K2（CardLarge+Low） |
| Q5 InlineSpinner | **方案 B** | 增设 20dp 档，规范为 24 默认 / 20 紧凑 / 16 micro 三档；15 处尺寸漂移归档 |
| Q6 i18n | **方案 A** | 英文基线（values/）+ 中文翻译（values-zh/），维持现有 res 结构；规范见 Q6 节，Phase 0-C 定案生效 |
| Q7 死代码 | **方案 A** | 直接删除 8 处（git 历史可回溯），Phase 0-C 执行 |
| Q8 ChatInput 35dp | **方案 A** | 收编 token `AppShapes.InputBar`(35dp)，视觉不变 |
| Q9 助手行 | **方案 C** | 弱共享「头像+名称+Tag 行」子组件；AssistantPage/HomePage 整体保持分治 |
| Q10 语音气泡 18dp | **方案 A（已实测结案）** | 18→20dp 与消息气泡同构；DARK 同框截图无显著差异（V-13） |
| Q11 波浪/Spinner | **方案 B** | 语义分界：行内/按钮内状态=InlineSpinner，区块级过程等待=CircularWavy 统一 24dp |

**影响**：Phase 1 全部前置决策（Q2/Q5/Q11/Q13~Q15/Q17）已齐备，可开工；Phase 0-C 的 i18n 规范定案生效；仅剩 Q10（D-2）、Q16（D-12）、D-3 三项待定，均不阻塞 Phase 0/1 主体。

**Q16 已结案（2026-11-21 产品拍板：方案 B）**：已按用户要求完成四页实测截图（存档 `docs/visual-baseline/q16/`，含 TTS/ASR 选中态与 Provider/Search 无选中态对照），实测确认四页交互语义分两类——TTS/ASR 为单选器（选中项粉色胶囊高亮 + animateColorAsState 平滑过渡 + ASR 带勾选），Provider/Search 为管理入口（连体分组卡 + 拖拽手柄，无选中态概念）。据此采纳方案 B：共享组件只统一视觉骨架（图标+名称+Tag 行+拖拽手柄+卡片容器），「选中高亮+动画」作为可选参数仅单选类页面开启；Provider/Search 保持现状。原方案 A（四页统一加动画）经实测证实与「点击进入编辑」语义冲突，废弃。落地细节同步修订 Phase 2 任务 2.1：ProviderListItem 改名建议为 `ServiceListSkeleton`（或保留原名但参数语义为 skeleton），`animatedSelection` 参数仅 TTS/ASR 传 true。

## 附 2：本文档与原报告的关系

- 原报告 [UI_CONSISTENCY_AUDIT_AND_OPTIMIZATION.md](UI_CONSISTENCY_AUDIT_AND_OPTIMIZATION.md) **保留全部历史审查发现与行号证据**，仅在文末追加「修订记录」章节指向本文档；
- 本文档的 §1.2 分类表是 groupContainerColor 迁移的唯一执行依据（取代原报告的 60 处清单）；Q17 的 15 处清单是 sheetNestedItemColor 迁移的唯一执行依据；
- 后续实施以本文档 §6 修订版计划 + §7 护栏为准；原报告 §12 的阶段结构仍有效但细节以本文档修订为准。
