# 动作解析器 (ActionParser)

模型一次只返回一个请求。`rust/crates/aries-model/src/lib.rs` 中的 `parse` 把文本转换为 `aries_core::Action`。Android 仅接收通过能力、参数、目标和策略检查的设备动作。

## 执行前选屏

聊天模型可在最终回复末尾单独输出 `[[AUTO_EXECUTE:{"instruction":"打开日历","background":true}]]`。Rust 只接受这两个字段，`background` 必须为布尔值。缺少参数的旧式纯文本标记仍可启动选屏请求。

直接提交的界面任务通过 `aries-model/src/route.rs` 先请求选屏。只接受 `Start` 或 `Launch`，例如 `do(action="Start",background=false)`。明确目标应用时可用 `do(action="Launch",app="日历",background=true)`。选屏时不给模型看屏幕。运行中再次传入不同的 `background` 会触发修正，不会把操作发到另一块屏幕。

## 返回格式

下面是三轮独立的模型回复。第一轮请求启动时钟，第二轮使用这一轮观察到的按钮编号，第三轮报告结果。

```text
do(action="Launch", app="时钟", desc="打开时钟")
do(action="Tap", id=7, desc="打开闹钟列表")
finish(message="已看到闹钟列表")
```

每轮输出可使用 `<answer>…</answer>` 或 `【回答开始】…【回答结束】` 包裹。解析器忽略 `</think>` 之前的推理文本。未闭合标签、重复参数、在同一轮输出多个动作以及超过 64 KiB 的回答都会触发修正。

- 参数名统一转为小写。字符串可以用单引号或双引号，含有换行、引号或逗号的文本建议使用 JSON 字符串。
- `do` 必须包含 `action`。启用说明检查时还需 `desc` 或 `description`。方向明确的常规滑动缺少说明时，Rust 根据轨迹补上方向。水平滑动仍按原策略确认，点击、长按、慢速拖动等仍需提供说明。
- `finish` 仅允许 `message`。执行器会将它标为「模型报告已完成」，便于用户区分模型结论和系统回执。

## 设备动作

| 动作 | 参数与约束 |
|---|---|
| `Launch` | `app` 或 `package` 二选一。Android 解析可启动的唯一应用，再交给策略检查。 |
| `Tap` | 优先使用当前界面提供的 `id`。也可用 `element=[x,y]`，不能同时指定两者。 |
| `LongPress`、`DoubleTap` | 使用 `element=[x,y]`。双击第二次输入前会复查目标。 |
| `SetTime` | 用 24 小时制指定完整的闹钟时间。仅限能读到选中项的闹钟编辑页。不会点击保存。 |
| `ScrollTo` | `list` 指定列表。`position` 指定行号，网格可加 `column`。也可改用 `text` 精确查找文字，默认向下查找，用 `direction="up"` 向上查找。 |
| `Scroll` | 在 `list` 中翻一页。`direction="down"` 浏览下方内容，`direction="up"` 浏览上方。 |
| `Swipe` | 提供 `start=[x,y]` 和 `end=[x,y]`，或仅提供手指移动的 `direction`（`up`、`down`、`left`、`right`）。可选 `duration="400ms"` 或 `duration="0.4s"`，有效范围 1 至 5000 毫秒。 |
| `Type` | 提供 `text`。先点击目标输入框，确保实际焦点与预期相符。 |
| `Back`、`Home` | 在当前驱动绑定的显示屏上返回或回到桌面。 |
| `Wait` | 可用 `duration="1s"` 或 `duration="500ms"` 指明单位。等待可取消。 |

坐标两个分量都必须在 0 至 1000 之间。前台坐标基于当前旋转方向下的完整屏幕，包含状态栏、屏幕开孔和导航栏区域。后台坐标使用虚拟显示屏自身的内容尺寸。`click`、`start_app`、`input` 等兼容名称会在解析时转换为标准动作。解析器不会执行模型返回的代码。

### 调整闹钟时间

观察中出现「闹钟滚轮当前选中」时，使用一个动作给出完整目标时间。例如，下午七点五十分写成

```text
do(action="SetTime",hour=19,minute=50)
```

`hour` 取 0 至 23，`minute` 取 0 至 59。不要传列表号、屏幕坐标或滑动次数。Rust 会处理 12 小时制和上下午切换，在同一窗口内连续两次读到目标值后才把结果交给模型。若当前时间已匹配，不再派发调整动作。需要保存的界面任务仍按普通操作策略确认。模型不能直接调用内部的滚轮单步动作或系统请求的保存动作。

### 指定列表和位置

每轮观察会列出可操作列表的区域、可见行号、行列总数、可用方向和部分可见文字。列表编号和元素 ID 各自独立。列表编号、行号和列号都从 1 开始，编号仅对当前画面有效。只有一个列表时可以省略 `list`。以下三条分别定位第 2 个列表第 37 行、网格第 4 行第 2 列，以及在第 1 个列表向上找完整文字「隐私」。

```text
do(action="ScrollTo",list=2,position=37)
do(action="ScrollTo",list=1,position=4,column=2)
do(action="ScrollTo",list=1,text="隐私",direction="up")
```

定位只要求目标进入可见区域。Android 支持 `ACTION_SCROLL_TO_POSITION` 时，执行器会把行列号转换为系统索引。缺少直达能力时，Rust 按可见行号推断翻页方向，或按指定方向查找文字。列表不公开行号时，不能从当前画面第几个子控件猜出全局序号。指定的列表不存在、目标越界或未能验证时，引擎不会改滑屏幕中间。

### 滑动方向与参数兼容

浏览下方内容对应手指上滑。第一行请求列表翻页，后两行都指定了手指轨迹。每轮只返回其中一条。

```text
do(action="Scroll",direction="down",desc="查看下方内容")
do(action="Swipe",start=[500,760],end=[500,260],duration=400,desc="手指上滑")
do(action="Swipe",start_x=500,start_y=760,end_x=500,end_y=260,desc="手指上滑")
```

显式 `Swipe` 保留轨迹和时长。仅当页面没有可操作列表且没有指定目标时，`Scroll(direction=...)` 使用默认手势。解析器也接受单独的 `Swipe(...)`、`ScrollTo(...)` 或 `Scroll(...)`、完整的驼峰坐标字段、括号坐标点和显式百分比。时长可用整数毫秒 `duration_ms`。无单位的 `duration=0.4` 按 0.4 秒处理。混用方向和坐标、缺少部分坐标、重复时长或坐标越界都会要求模型修正。不同写法在执行前统一为同一条轨迹，无法通过改写字段重复执行未经核实的滑动。

## 观察和交互

| 回复示例 | 引擎下一步 |
|---|---|
| `do(action="observe_image",desc="查看图标")` | 对当前页面按需补图。已有图或截图不可用时反馈原因，避免反复抓取。 |
| `do(action="note",text="已核实日期",desc="记录日期")` | 写入本次任务的短期笔记，继续规划。 |
| `do(action="interact",message="几点响铃？",desc="补充时间")` | 等待用户答复。悬浮窗和 Flutter 任务页可处理同一个问题。 |
| `do(action="take_over",message="请先登录",desc="需要本人操作")` | 暂停等待本人操作，继续时获取新画面。 |
| `do(action="call_api",name="get_page_info",desc="查询页面")` | 查询当前观察的包名、尺寸和元素数量。另一项只读查询是 `get_current_package`。 |

工具范围由 `aries-agent/src/tools.rs` 固定。查询会重新检查页面。完全档免去逐次确认，其他档位由本人批准。工具名、网址、文件和额外参数不会被转给通用执行器。

## 出错时如何定位

若请求未能解析，先检查标签、引号、操作数量和参数重复。若已解析但目标不存在、焦点错误或能力不支持，检查 `aries-agent/src/lib.rs` 的 `validate` 和 Android 的 `DeviceAction`。引擎会反馈失败原因，按预算请求新方案。列表定位在结果不明时只复查目标，不重发。其他已发送且结果不明的动作需要人工核实。

解析用例在 `rust/crates/aries-model/tests/protocol.rs`。可在 `rust` 目录运行 `cargo test --locked -p aries-model -p aries-agent`。
