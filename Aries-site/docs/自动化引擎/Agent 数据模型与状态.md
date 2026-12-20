# Agent 状态与配置

一次任务共享一份 `TaskSnapshot`。在悬浮窗确认后，Flutter 任务页会显示同一步的结果。切换页面不会重新启动引擎，也不会让已用过的授权再次生效。

## 从指令到任务

1. `AutomationViewModel` 接收本次目标、可选的 `background` 参数和确认档位。`ExecutionPlan.resolve` 向 Rust 的 `entry.rs` 请求入口方案，按需检查设备能力。系统时钟和保存后核验列表的专用流程无需设备规划模型。
2. `AutomationRuntime.reserve` 取得唯一的任务占用权。同时提交的第二条任务会收到忙碌提示。模型、配置和档位在启动时固定。
3. 一次 `NativeAgent.run` 调用持有一个 Rust 会话。普通任务缺少 `background` 时先调用 `select_display`，随后只绑定这一块屏幕。`AndroidTaskHost` 为每次请求返回一个事件，接受暂停、答复和取消。
4. 结果保存后销毁悬浮窗、关闭命令队列、释放设备。系统时钟的本地请求使用同一项任务占用权，通过 `AlarmPrompt` 收取一次时间答复。

## 界面读取哪些字段

| 字段 | 含义 |
|---|---|
| `runId`、`goal`、`startedAt` | 标识本次任务、用户目标和启动时间。重试会得到新 ID。 |
| `level`、`isolated` | 本次任务的确认档位、是否已选择虚拟屏。选屏前 `Turn.background` 为空，界面尚未启用虚拟屏预览。 |
| `status`、`steps`、`maxSteps` | 当前阶段、执行步数与引擎报告的上限。悬浮窗只在已知上限时显示分母。等待缺失画面和重新定位失效按钮不会增加步数。 |
| `sequence` | 每次状态机返回结果时递增。即使步数相同，两次画面也可能对应不同指令。 |
| `promptId` | 等待答复时标记具体问题。零表示当前没有可回答的问题。 |
| `message`、`log` | 当前提示或结论、进度摘要。进度日志不收录模型原文、界面树或用户答复。 |

Flutter 通过 `flutter_module/pigeons/task_api.dart` 定义的接口同步快照。修改接口后运行 `python3 scripts/build_android.py --check`，一起提交生成的 Kotlin 和 Dart 文件。

## 等待与恢复

| 状态 | 界面操作 |
|---|---|
| `RUNNING` | 查看进度、暂停或停止。 |
| `PAUSED` | 继续后重新观察。隔离任务可以在悬浮窗中手动操作预览。 |
| `WAITING_INPUT` | 填写缺失信息或取消。闹钟时间接受 `0730` 和 `07:30`，并预览下一次响铃日期。 |
| `WAITING_CONFIRM` | 允许本次操作，或拒绝并停止。接受后还会复核目标。 |
| `TAKE_OVER` | 在设备上完成需要人工处理的步骤，再继续。 |
| `VERIFY` | 核实一次结果未知的操作。继续时重新观察，不自动重放原动作。 |

屏幕任务的答复必须匹配运行 ID、快照序号和问题 ID。来自两个界面的答复中只有第一条有效。停止指令只要求运行 ID 仍匹配，便于用户在画面刷新时及时停止。

## 终态与历史

- `SUCCEEDED` 表示引擎已确认成功。`MODEL_REPORTED_COMPLETE` 表示模型发出 `finish`，界面单独标明结果来自模型。
- `OBSERVED` 表示设备按 `report_visible` 提供的编号返回本次画面的文字摘录，回执的 `verified` 为 `false`。摘录不写入执行日志，主助手在对话里引用的内容会随普通回复保存。
- `SUBMITTED` 表示请求已交给 Android 时钟。系统没有提供保存回执，请在时钟应用核实。
- `CANCELLED`、`STOP`、`FAILED` 分别表示用户取消、停止和失败。只有 `TIMEOUT` 显示已超时。`INTERRUPTED` 表示未执行或未能保存有效终态，例如同批后续任务被跳过、进程退出或恢复时无法识别旧状态。

`AutomationResultsRepository` 保存进度和结果。已有明确状态时按状态判断是否成功，旧记录中 `SUBMITTED` 旁的成功标记不会覆盖它。重新打开应用时，未结束的记录只用于显示中断状态。应用不会从持久化记录恢复待点击按钮、用户授权或待提交文字。

## 调整配置

用户可以在「设置 → 自动化偏好 → 操作确认方式」选择谨慎、均衡、便捷或完全。修改在下一次任务生效。默认预算由 `aries-core::Config` 定义。默认最多 100 步，模型请求最多重试 3 次，网络重试共用同一轮时限。设备模型历史默认最多保留 6 轮，上下文预算为 20 000 个 token。Android 的 `AgentConfiguration.kt` 保留设备输入与等待配置。思考强度随任务固定。读取工具不消耗设备步数，调用 ID 和最近的配对历史仅在任务内有效。设备暂时没有画面时使用 `aries-agent/src/recovery.rs` 中的等待序列。

参见[自动化 Agent 主循环](./自动化%20Agent%20主循环.md)了解日常用法和各阶段的恢复条件。
