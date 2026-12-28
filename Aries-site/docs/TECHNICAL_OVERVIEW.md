# TECHNICAL_OVERVIEW

本文档是 Aries AI 新文档体系下保留下来的 **技术总览兼容页**。旧链接仍然可以使用，但详细技术说明已经拆分到多个专题文档中。

如果你希望理解项目的总体技术方案，建议把这页当成导航页，而不是终点页。

---

## 推荐阅读顺序

### 预览分支的职责划分

- Rust 主循环持有会话、工具范围、回复校验、应用别名、闹钟读数、策略和回执。模型参数协商与聊天 SSE 解析位于 `aries-model`。
- Flutter 绘制对话、任务、设置、引导和更新页面。Pigeon 协议同步视图状态，用户操作携带任务标识或页面版本。
- Android 保留原有顶部导航，负责密钥加密、网络传输、系统时钟、权限、无障碍、隔离屏和悬浮窗。模型列表的解析与提供商编辑规则位于 `aries-model`。
- 在有完整历史的仓库中运行 `python3 scripts/migration_stats.py 988748b HEAD` 可比较两次提交中的源文件大小。GitHub 首页的语言栏按默认分支统计。

### 从任务入口检查核心

判断一段代码的作用，可以跟随一次「打开一个应用，读出首屏推荐」请求，依次检查谁选工具、谁能触碰设备、谁能声称成功。以下路径以预览分支的生产入口为准。Kotlin 文件位于 `app/src/main/java/com/ai/phoneagent/`，Rust 包位于 `rust/crates/`，Flutter 页面位于 `flutter_module/lib/`。

| 阶段 | 正在执行的代码 | 负责的决策或副作用 |
| --- | --- | --- |
| 发送请求 | `home/HomeRouter.submit` → `viewmodel/ChatViewModel.generate` → `home/ChatClient` | Android 管理会话、附件、密钥与网络。本地聊天模型返回文字。配置在线服务时，主助手从本轮工具中选择。无附件且离线时，能精确识别的单次系统闹钟或保存后核验列表的任务有本地入口。 |
| 解析主助手回复 | `home/ChatStream` → `net/AutoGlmClient` → `aries-model` 的 `stream.rs`、`main_turn.rs`、`main_tools.rs` | Rust 组装流式分片，检查重复 ID、参数和当轮工具。每组至多 8 项，纯读取最多 4 轮。工具可用时，遇到完整但无效的工具请求可纠正一次，该组没有副作用。普通文字可以直接结束。 |
| 读取与委托 | `ConversationTools.kt`、`aries-model/src/delegation.rs` | 时间来自设备。启用网页工具后只读取公共 HTTPS 页面，搜索还须匹配提供商和模型。Shizuku 查询要求完全档、独立开关和有效授权，仅执行固定查询。设备委托逐个生成任务卡。网页内容不能触发自动执行。 |
| 选择入口 | `aries-agent/src/entry.rs` → `core/automation/ExecutionPlan.kt` → `viewmodel/AutomationViewModel.kt` | Rust 选择系统时钟、界面、核验列表或拒绝错误日期，决定启动方式。Android 核对本地日期、时钟应用、权限和设备占用。指定查看应用时禁用时钟快捷方式，显式后台请求不会启动前台时钟编辑器。 |
| 智能审批 | `aries-agent/src/approval.rs` → `automation/ApprovalAgent.kt` → `aries-model/src/completion.rs` | 可选独立会话，仅核对本轮用户原话与单个提议。Rust 校验操作范围和一次性回执。Android 绑定有效卡片、当前提供商和设备。超时或不确定时转为手动确认。 |
| 运行与操作 | `automation/AutomationRuntime` → `AndroidTaskHost` → `NativeAgent.run` → `aries-agent/src/runtime.rs`、`lib.rs` | Android 持有设备、命令队列和系统资源。Rust 会话处理模型轮次、限时、重试与状态转移。`planner.rs` 对多项读取、操作和混合调用分别处理。`device.rs` 协调策略、授权与派发。Android 在实际输入前复核窗口和目标。 |
| 提取证据 | `frame.rs`、`procedures.rs`、`aries-model/src/completion.rs` | 观察、设备回执和模型回答有不同来源。指定应用的查看任务只能报告当前目标画面中的有效条目。读取返回 `OBSERVED`。交给系统时钟返回 `SUBMITTED`。模型自报完成单列，只有 `SUCCEEDED` 才设置 `verified=true`。 |
| 返回原会话 | `AutomationRuntime.completions` → `ChatViewModel.receive` → `ConversationBook.receipt`、`Batch::next`、`Receipt::messages` | 运行标识和目标匹配后才能写回原卡。Rust 校验实际完成的任务是否按原调用顺序排列，并把每个结果配回原 ID。Android 复查提供商，再请求一次禁用工具的总结。进程恢复只还原显示内容。 |
| 显示 | `home/MessageWindow.kt`、`home/HomeTranscript.kt` → `features/conversation/task_card.dart` | 历史正文、指令和查看范围可分页缓存。Android 推送变化的状态和允许的动作，Flutter 展示结果、倒计时与交互。卡片倒计时归零不能单独授权设备。 |

#### 需要持续检查的边界

- **自动启动与执行审批。** `ChatViewModel.offerAutoStart` 对第一张和后续排队卡片复用同一份启动条件。用户修改档位后，先前请求不能套用新的自动启动设置。设置首页只读显示 `SettingsAutomation`，编辑只在自动化偏好页接受。`AlarmPickerDeviceTest` 用独立测试时钟核对智能审批后只保存一次，以及人工拒绝后不保存。
- **连续查看与操作。** 主助手可一次委托两个指定应用的查看。首项返回摘录后，下一项也必须限定查看范围。同批随后要求点击、下单或其他通用操作时，返回未执行的回执。子 Agent 一轮混用读取和操作时，先纠正调用，避免只执行半组。见 `aries-model/src/delegation.rs` 的测试、`ChatViewModelTest` 和 `aries-agent/tests/`。
- **结果可靠性。** 进度允许只显示最新帧，终态另行传递。前一项刚结束、下一项立即占用设备时，原卡仍须收到自己的结果。离线启动通知也保留本次运行的快照。见 `AutomationRuntimeTest`、`HomeRouterTest`、`AutomationResultIdentityTest`。
- **接口差异。** 主助手走流式协议，设备规划通常走普通响应。两者共用单候选和助手身份检查。拒答、互相矛盾的结束原因或多个候选都不能驱动设备。见 `AutomationTransportTest`、`ChatStreamTest` 和 `aries-model/src/completion.rs`。
- **仍在 Android 的职责。** 主对话的协程编排、父子任务绑定、归档和部分界面状态仍在 Kotlin。后续迁移可先分离会话的纯状态转换。无障碍节点、输入注入、虚拟屏、密钥、系统时钟、悬浮窗和语音设备仍需要平台实现。模拟器和固定回复能验证调用顺序，真实应用的节点质量、厂商系统的隔离屏支持及模型选工具的准确率仍需分别实测。

### 阅读入口

1. [项目概览 / 简介与核心特性](./项目概览/简介与核心特性.md)
2. [技术架构 / 整体架构设计](./技术架构/整体架构设计.md)
3. [技术架构 / 数据流与核心链路](./技术架构/数据流与核心链路.md)
4. [自动化引擎 / 自动化 Agent 主循环](./自动化引擎/自动化%20Agent%20主循环.md)
5. [虚拟屏隔离系统 / 虚拟屏完全隔离总览](./虚拟屏隔离系统/虚拟屏完全隔离总览.md)
6. [多模型接入 / 多模型接入总览](./多模型接入/多模型接入总览.md)

## 技术域地图

### 一、整体架构与模块划分

- [项目概览 / 简介与核心特性](./项目概览/简介与核心特性.md)
- [技术架构 / 整体架构设计](./技术架构/整体架构设计.md)
- [技术架构 / 模块组织结构](./技术架构/模块组织结构.md)
- [技术架构 / DI 依赖注入 (Koin)](./技术架构/DI%20依赖注入%20(Koin).md)
- [技术架构 / 导航与路由系统](./技术架构/导航与路由系统.md)

### 二、对话与 UI 系统

- [对话系统 / 主对话界面 (HomeScreen)](./对话系统/对话历史与会话管理.md)
- [对话系统 / 流式 Markdown 渲染](./对话系统/流式%20Markdown%20渲染.md)
- [对话系统 / 输入栏与语音波形](./对话系统/输入栏与语音波形.md)
- [UI 组件与设计系统 / Material 3 主题系统](./UI%20组件与设计系统/Material%203%20主题系统.md)
- [UI 组件与设计系统 / 设置界面体系](./UI%20组件与设计系统/设置界面体系.md)

### 三、自动化执行链路

- [自动化引擎 / 自动化 Agent 主循环](./自动化引擎/自动化%20Agent%20主循环.md)
- [自动化引擎 / Agent 数据模型与状态](./自动化引擎/Agent%20数据模型与状态.md)
- [自动化引擎 / 动作解析器 (ActionParser)](./自动化引擎/动作解析器%20(ActionParser).md)
- [自动化引擎 / 动作执行器 (ActionExecutor)](./自动化引擎/动作执行器%20(ActionExecutor).md)
- [自动化引擎 / 配置管理 (AgentConfiguration)](./自动化引擎/Agent%20数据模型与状态.md)

### 四、虚拟屏与系统交互

- [虚拟屏隔离系统 / 虚拟屏完全隔离总览](./虚拟屏隔离系统/虚拟屏完全隔离总览.md)
- [虚拟屏隔离系统 / 焦点管理与输入注入链路](./虚拟屏隔离系统/虚拟屏完全隔离总览.md)
- [系统服务与权限 / 设备控制器 (DeviceController)](./系统服务与权限/设备控制器%20(DeviceController).md)
- [常见问题与支持 / 虚拟屏调试提示](./常见问题与支持/故障排查指南.md)

### 五、模型、工具与数据层

- [多模型接入 / 多模型接入总览](./多模型接入/多模型接入总览.md)
- [多模型接入 / 模型模式切换与配置链路](./多模型接入/多模型接入总览.md)
- [AI 工具框架 / 工具系统架构](./AI%20工具框架/工具系统架构.md)
- [AI 工具框架 / 工具注册与权限管理](./AI%20工具框架/工具系统架构.md)
- [数据持久化 / Room 数据库 (AriesDatabase)](./数据持久化/会话存储与仓储.md)
- [数据持久化 / 偏好设置仓储 (Preferences)](./数据持久化/偏好设置仓储%20(Preferences).md)

## 你可以按哪条路线阅读

| 你的关注点 | 推荐路线 |
|------------|----------|
| 想理解整体设计 | 简介与核心特性 → 整体架构设计 → 数据流与核心链路 |
| 想看 Agent 如何工作 | 自动化 Agent 主循环 → 动作解析器 → 动作执行器 |
| 想看虚拟屏核心技术 | 虚拟屏完全隔离总览 → 焦点管理与输入注入链路 → 虚拟屏调试提示 |
| 想看模型与工具体系 | 多模型接入总览 → 模型模式切换与配置链路 → 工具系统架构 |
| 想看 UI 与产品层 | 主对话界面 → 流式 Markdown 渲染 → Material 3 主题系统 |

## 兼容说明

旧的 `TECHNICAL_OVERVIEW.md` 现在保留为“技术入口页”，原因与 `BUILDING.md` 类似：

- 新文档已经细分为架构、对话、自动化、虚拟屏、工具、数据等多个域。
- README、Issue 和讨论统一引用 `Aries-site/docs/TECHNICAL_OVERVIEW.md`。
- 保留同名入口可以兼顾旧链接稳定性与新文档体系的可导航性。

如果你只给新同事一条链接，请优先给这页；如果你要定位某个模块的具体实现，再进入对应专题文档。


## DeepWiki 专题补充（2026-10-14）

- [应用入口与生命周期](./技术架构/整体架构设计.md)
- [本地推理](./多模型接入/多模型接入总览.md)
- [语音输入与波形](./对话系统/输入栏与语音波形.md)
- [屏幕采集与 UI 树提取](./自动化引擎/动作执行器%20(ActionExecutor).md)
- [遥测心跳与 Worker](./更新与分发/版本发布说明.md)
