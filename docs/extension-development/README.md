# Evolia 主 Agent 扩展开发　技术设计与实施路线

**设计结论**　沿用用户确认的 `ext_dev(op, args)` 单入口。主 Agent 通过 `open` 真正创建或恢复草稿，宿主返回当前阶段用法。编辑、自测和用户体验共用一个由宿主管理的工作区。校验、运行证据、授权和安装共同指向一份不可变候选内容。发布沿用现有扩展体系，默认不向其他助手授予使用权。

基线为 [master · 2742ee89](https://github.com/dragonstaryuri-sys/evolia/commit/2742ee8927254c49902f570e62630571e4efbd26)。[备份恢复、迁移与双草稿验证](backup-and-migration.md) 记录阶段 16、18、19 的实现与限制。[阶段 12–15 修复与验收](phase12-15.md) 保留此前 Debug 验收基线。[前期交付记录](delivery.md) 保留阶段 0–7 的测量和文件清单。下文保留最初设计与职责划分，历史审查和分阶段记录仅描述当时的代码。首次运行只需安装匹配设备的 Debug 主 APK，在主助手工具中启用扩展开发。详见[单 APK Python 验证](../../tools/python-single-apk/README.md)。

| 阅读目的 | 文档 |
|---|---|
| 查证现有能力、关键缺口和回归基线 | [01　架构审查与源码证据](architecture-review.md) |
| 对接模型、工作区、界面和状态恢复 | [02　工具协议、数据结构与授权流程](protocol.md) |
| 落实隔离、交互自测、数据迁移和安装恢复 | [03　运行隔离与发布一致性](runtime-release.md) |
| 排实施顺序、分支、测试和验收 | [04　分阶段实施计划](implementation-plan.md) |
| 查看最初设备实测、协议样本和开放限制 | [05　阶段 0 技术可行性验证](phase0-results.md) |
| 复核本机开关、在途撤销、生成回放与安装恢复 | [06　阶段 1 实现及复测](phase1-results.md) |
| 查看草稿修订、接管、冲突与写入恢复 | [07　阶段 2A 工作区](phase2a-results.md) |
| 复核文件、资源授权、混合包与校验回放 | [08　阶段 2B 候选校验](phase2b-results.md) |
| 复核中断恢复、Python 隔离、页面交互和脚本测试 | [09　阶段 2C 与运行验证](runtime-results.md) |
| 使用、验收、复查变更及风险 | [10　前期交付与验收](delivery.md) |
| 查看第一次审查后的修正 | [11　阶段 8–11 优化](optimization-results.md) |
| 复审反例与分发条件 | [12　阶段 12–15 修复与验收](phase12-15.md) |
| 个人备份、缺包处置、大批量迁移与草稿复测 | [13　阶段 16、18、19](backup-and-migration.md) |
| 查看真实模型开发失败原因、改进优先级与验收标准 | [14　DeepSeek Flash 自主开发审查与阶段 20–26 建议](flash-autonomy-review.md) |
| 核对已实施的优化、真实试跑和验收缺口 | [15　阶段 20–26 实施与复测](autonomy-results.md) |
| 核对分文件页面、批量自测、跨进程恢复及开销 | [16　阶段 27 自测与续做](phase27.md) |
| 核对三题业务结果、安装一致性和批量测试开销 | [17　阶段 28 业务回放与注册表修复](phase28.md) |
| 复核重复生成、安装缺口和实际聊天界面回放 | [18　阶段 29 聊天发送与自测纠错](phase29.md) |
| 核对 DeepSeek Flash 两轮实测、触屏预览与安装结果 | [19　阶段 30 真实模型复测](phase30.md) |
| 核对状态栏、缺包卸载、测试接管、聊天快捷栏和 13 条 SDK 建议 | [20　阶段 30 外部反馈核验](phase30-feedback.md) |
| 核对缺包卸载、试用反馈、失败诊断、聊天快捷栏及三题复测 | [21　阶段 31 至 35](phase35.md) |

## 1. 产品范围和成功条件

依据《工具调用升级.txt》L27–111、L236–354、L453–527、L594–611 及后续确认。后续答复决定以下边界。

| ID | 交付行为 |
|---|---|
| R1 | 只有主 Agent 在普通会话且用户开启开发能力时能开发。临时会话禁止。关闭后停止新注入，保留旧消息。普通助手继续使用获得授权的正式扩展。 |
| R2 | 一个常驻短入口。Agent 按需自行进入任务，常用操作直接调，详细参数按需查。没有已安装扩展也能从零开始。 |
| R3 | 支持新建 Mini App、独立 Tool Extension、带工具的 Mini App。允许修改的旧扩展只能在开发副本编辑。保护人工草稿，支持文本、二进制资源、复制、移动、删除、冲突检测和断点续接。 |
| R4 | Agent 先自行验证。页面执行真实交互并检查结果，工具运行真实脚本并验证参数、结果与异常。混合包两侧都要通过。可由用户体验和反馈，修改后重新验证。 |
| R5 | 草稿可联网。使用已有密钥和使用真实数据各自须事先征得用户同意。测试权限不自动继承正式授权，测试结果不污染正式数据。 |
| R6 | WARN 由用户确认继续，FAIL 阻断。新装、更新、扩大权限均有明确的人机确认。用户决定是否为当前助手启用。拒绝或普通更新失败留住草稿和原版本。 |
| R7 | 业务数据结构变化时，选择补齐迁移代码并保留数据，或放弃数据并卸载重装。清除旧数据须用户二次确认。不能因迁移失败自动转为清除。 |
| R8 | 用户选择导出包是否允许二次开发。标准 `.evolia` 包不含用户数据、凭证、开发记录及测试状态，可在干净环境重新导入。 |
| R9 | Python、文件工具及其他执行入口都不能绕过工作区规则。保留旧包、人工开发、原有助手设置、文件工具、MCP 及聊天行为。失败可定位、可恢复。 |

首次交付不含云商店、自动对外发送、通用自主卸载、外部任意 Shell、独立模型调度平台。API 调研继续使用已有搜索和网页读取能力，受原有工具配置约束。页面内容和工具返回按不可信数据处理，不授予操作权限。

## 2. 从一次对话看完整流程

```mermaid
sequenceDiagram
    participant U as 用户
    participant H as ChatService 与生成循环
    participant D as ext_dev 与任务协调器
    participant W as 工作区与候选快照
    participant R as 页面和工具运行器
    participant P as 发布协调器
    U->>H: 制作带记账查询工具的 Mini App
    H->>D: open 创建或恢复
    D->>W: 核对来源与归属，准备模板或副本
    W-->>H: draft、rev、目录摘要、短用法
    loop 开发与修复
        H->>D: 编辑文件或导入资源
        D->>W: 比较修订，写入并产生新 rev
        H->>D: check
        D->>W: 冻结同一文件集并校验
        H->>D: test 页面与工具
        D->>R: 只读快照与测试策略
        opt 需要已有密钥或真实数据
            R-->>U: 宿主展示用途、范围和接收方
            U-->>R: 授权或拒绝
        end
        R-->>H: 断言结果、故障位置、未测项
        opt 用户体验
            D-->>U: 打开同版本预览
            U->>H: 反馈修改需求
        end
    end
    H->>D: request_install
    D->>P: 预检目标、差异、测试证据和迁移路径
    P-->>U: 展示版本、权限、警告和数据影响
    U->>P: 选择安装、助手启用范围或拒绝
    opt 用户选择丢弃旧数据
        P-->>U: 单独列出将清除的旧数据
        U->>P: 再次确认或取消
    end
    P->>P: 再核对授权，切换文件并提交 Room
    P-->>U: 显示安装、授权、可用性和导出入口
```

图中省略拒绝分支。任何授权被拒绝，只结束相应操作。用户确认保存在宿主端，不能由模型构造。等待体验或确认时释放本轮生成资源，后续通过显式继续或查看结果衔接，不在后台反复请求模型。

## 3. 模块边界与依赖

```mermaid
flowchart TD
    Chat[聊天与助手设置] --> Gate[开发资格检查]
    Gate --> Gateway[ext_dev 入口]
    Gateway --> Coordinator[开发任务协调器]
    Editor[人工编辑器] --> Workspace[工作区服务]
    Coordinator --> Workspace
    Workspace --> Snapshot[只读候选快照]
    Snapshot --> Checks[静态校验与分项验证]
    Checks --> Web[Mini App WebView]
    Checks --> JS[QuickJS 工具]
    Web --> Broker[受控存储与网络服务]
    JS --> Broker
    Coordinator --> Approval[宿主确认和授权]
    Approval --> Publish[发布协调器]
    Snapshot --> Publish
    Workshop[手动安装和导入] --> Publish
    Publish --> Installer[ExtensionInstaller]
    Installer --> DB[Room 与安装目录]
    DB --> Registry[ExtensionRegistry]
    Registry --> Installed[正式页面与已安装工具入口]
    Registry --> Export[按发布清单导出]
```

| 所属层 | 新增或调整 | 只负责 |
|---|---|---|
| `:app` 聊天与设置 | `AssistantToolsSubPage`、`ChatService`、`TemporarySessionToolRules`、`GenerationHandler` | 设置入口、可信来源、工具注册、运行时撤销和消息配对。不在 UI 拼路径或生成许可。 |
| `:app/data/ai/tools` | `ExtensionDevTools`、`DevOperationCatalog` | 唯一外层 Tool，生成短帮助和按需 Schema，解析与限制输出，传递可信调用上下文。 |
| `:app/data/extensions/dev` | `DevCoordinator`、`DevAccessPolicy`、`DevTaskStore`、`ApprovalCoordinator` | 任务归属、状态转换、冲突、结果查询、审批请求和单次消费。业务状态独立于聊天视图。 |
| `:app/data/extensions` | 以 `ExtensionCreator` 为基础抽出 `WorkspaceService`、`CandidateStore`、`ReleaseFilePolicy` | 手工和 Agent 操作共享身份、修订、文件校验与发布文件集。现有 Creator 作为兼容门面。 |
| `:app` 测试执行 | `DraftTestCoordinator`、`MiniAppTestDriver`、`ToolTestRunner`、`HostCapabilityBroker` | 真实运行、存储隔离、联网、限时、取消、证据和脱敏。正式运行不读取草稿。 |
| `:app` 发布与数据 | `PublishCoordinator`、`MigrationPlanner`、`ExtensionInstaller`、`ExtensionImportExport`、`AppDatabase` | 预检、版本和权限差异、数据变换、切换与恢复、实际可用性、用户选择导出。 |
| `:core-data` | `ExtensionRepository`、相关 DAO、数据版本元数据 | 读写记录、分页和条件更新。数据库事务由 `:app` 的 Room 实例主持，不向 JS 暴露 DAO。 |
| `:ai` | 保持 `Tool`、`UIMessage`、`ActivitySink` 协议 | 只有发现具体供应商协议不兼容时才增量改适配器，不加入扩展业务依赖。 |

沿用 [Koin 装配点](../../app/src/main/java/me/rerere/rikkahub/di/DataSourceModule.kt#L211)。工作区锁、发布协调、任务存储为进程内单例。测试运行器和授权按运行创建，使用结束释放。UI 由生命周期持有 WebView，单例只持运行 ID 和可取消通道。新增类型时注册所需验证能力，例如带工具的 Mini App 组合 Web 与 Tool 两个验证器，不再按顶层类型二选一。

## 4. 关键决策及取舍

| 决策 | 评估过的做法 | 选择、成本和重评条件 |
|---|---|---|
| 任务入口 | 每项独立 Tool、动态变更整组工具、固定入口 | 固定入口对现有快照改动小，减少常驻声明。通用参数约束较弱，由宿主补验。若目标模型持续漏字段，优先为高错操作增加明确定义。 |
| 文件能力 | 新增 `sandbox_command` 工作区路径、独立工作区服务 | 保持权限域与工作目录分离，复用合适的搜索、截断和校验纯函数。代价是增加薄适配层。 |
| 创建 | 空目录手写、从模板创建后修改 | 复用脚手架保证基本结构，提供空白模板。额外用例必须超出模板自带行为。 |
| 状态存储 | 整个任务建表、文件元数据加本机记录 | 文档草稿随原有工作区保存，授权和证据索引不进备份。仅跨正式数据和安装事务的事实进 Room。代价是需要启动对账。 |
| 校验与安装 | 在可变目录上加锁直到用户确认、冻结候选文件 | 冻结快照，跨用户等待不占锁。多一份受限磁盘开销，以容量预检和按引用清理控制。 |
| 执行 | 复用正式存储和进程、共用解释器协议但隔离后端与运行 | 选后者。增加 IPC、启动成本和设备验证，换取可撤销的能力与失败隔离。若隔离探针失败，保留已验证子能力的研发，暂停完整发布。 |
| 数据升级 | 覆盖安装后再迁移、先准备转换结果再事务提交 | 选预演和事务提交，降低新代码读旧数据的风险。大数据集需临时空间，超限明确阻断。 |
| 导出 | 遍历安装目录、按发布清单重建并复验 | 选清单导出。旧包首次导出需重建清单并确认不明文件。多一次归档检查。 |

## 5. 实施顺序与发布判断

首先并行验证三个技术问题的可行性，分别是跨入口隔离、跨供应商参数透传和中断恢复。随后实现入口与工作区，用“无已安装扩展时创建记账草稿并校验”做第一个纵向可演示版本。两类自测齐备后，接入迁移、发布、正式可用性检查和导出。详细拆分见[实施计划](implementation-plan.md)。

**不能以编译通过、打开预览、返回执行成功或安装目录存在替代产品验收。** 完成交付需要用户需求对应的运行证据、授权记录、升级前后数据对照、干净环境重导入和旧版本回归。若某个目标设备或模型尚未验证，单列支持范围和失败原因。
