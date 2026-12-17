# 动作解析器 (ActionParser)

自动化会话通过工具调用交换信息。Rust 的 `aries-model/src/catalog.rs` 定义每个工具的参数、类型和可用阶段，既生成模型收到的 JSON Schema，也校验返回的实参。`aries-agent/src/planner.rs` 在当前画面和用户授权范围内决定怎样处理调用。

## 执行前选屏

普通界面任务在启动时没有指定屏幕，就只提供 `select_display`。模型应显式传入布尔值 `background`，可附上目标应用 `app`。这次请求只包含目标和后台能力。选定后，屏幕固定到任务结束。后台不可用时，应用会说明缺少的条件。

## 返回格式

下面演示如何查询屏幕上的「闹钟」按钮。同一轮可以组合多项只读查询。需要修改设备状态的操作应单独发送。

```json
{
  "role": "assistant",
  "tool_calls": [{
    "id": "call_find",
    "type": "function",
    "function": {
      "name": "find_element",
      "arguments": "{\"query\":\"闹钟\"}"
    }
  }]
}
```

Android 重新读取当前屏幕，通过读取策略后返回匹配项。Rust 用同一调用 ID 关联结果。

```json
{
  "role": "tool",
  "tool_call_id": "call_find",
  "content": "{\"ok\":true,\"code\":\"matches\",\"message\":\"已查询当前可见元素\",\"data\":{\"matches\":[{\"id\":7,\"label\":\"闹钟\"}]}}"
}
```

模型下一轮可以用 `tap` 和参数 `{"id":7}` 选择该元素。派发前还要复核窗口、目标和权限。操作后重新读取结果，再决定下一步。调用 ID 和屏幕元素 ID 用途不同，前者在任务内唯一，后者只在当前画面有效。

## 读取内容

| 工具 | 返回内容 |
|---|---|
| `read_screen` | 当前可见文字、元素 ID、列表概况、焦点和可用的时间读数。使用返回的 `next_offset` 作为下一页的 `offset`。 |
| `find_element` | 用 `query` 在应用当前暴露的可见标签中查找。 |
| `read_list` | 返回 `list` 指定列表的当前行、列和文字。列表编号从 1 开始，行列为 0 表示未知。 |
| `read_clock` | 读取选中的小时、分钟、新建状态以及是否能确认单次保存。 |
| `observe_image` | 在界面文字不足时请求截图。截图只附在这次请求中，坐标输入前需要当前截图。 |
| `get_current_package`、`get_page_info` | 查询当前应用的包名，或页面尺寸和元素数量。只允许当前屏幕的元数据。 |

普通模型请求首先获得任务和页面概况。完整界面内容由读取工具按需提供。上一轮的详细页面数据在下一次结果到达时移除。历史按完整的请求和结果配对截断，调用 ID 在整个任务内防重。

## 设备工具

| 操作 | 参数和约束 |
|---|---|
| `launch` | `app` 可以是应用名称或完整包名，必须能解析为可启动应用。 |
| `tap` | 使用读到的 `id` 或截图中的 `element` 二选一。 |
| `long_press`、`double_tap` | 使用 `element`，如 `[500,260]`。坐标从左上角到右下角，范围为 0 至 1000。 |
| `type` | 输入 `text`，可指定已读取的输入框 `id`。输入前先核实焦点。 |
| `swipe` | 手指方向 `direction`，或完整的 `start`、`end` 两点。可给出整数毫秒 `duration_ms`。 |
| `scroll` | 按内容方向浏览一页。`down` 查看下方，`up` 查看上方。多个列表时指定 `list`。 |
| `scroll_to` | 如 `{"list":2,"position":37}`，可加 `column`。也可使用 `{"list":2,"text":"隐私","direction":"down"}` 查找完整文字。 |
| `set_time` | 24 小时制整数 `hour`、`minute`。引擎逐列调整并回读，模型调用这一工具只会调整时间。 |
| `back`、`home` | 返回或回到桌面。 |
| `wait` | `duration_ms` 在 1 到 60000 之间，等待结束后重新观察。 |

识别到闹钟编辑器时，引擎收起列表和手势工具。`adjust_time` 和 `save_alarm` 只由本地流程生成。模型不能传入列表内部标识、其他显示屏 ID 或系统授权状态。

## 协作和结束

- `note` 用 `text` 保存本次任务内的短笔记，最多保留 8 条。
- `interact` 用 `message` 询问缺少的信息。用户答复会作为工具结果交还模型。
- `take_over` 用 `message` 请求用户处理当前步骤。继续时先刷新页面。
- `finish` 用 `message` 汇报结果。缺少新观察、目标未确认或仍停留在需要保存的编辑页时，模型不能直接宣告完成。

## 接口兼容

在线模型使用 Chat Completions 工具协议。已知仅支持文本的模型、明确拒绝工具参数的服务以及本地模型使用同一工具表的 JSON 文本表示，例如 `{"name":"read_screen","arguments":{}}`。两种接口共用 Rust 的参数校验、权限判断和执行路径。

原生接口返回空调用、缺失或重复 ID、多个操作或读写混合时，本轮不会执行任何请求。引擎提示模型重选，再按独立的重试上限处理。只读组最多 8 项，每项有自己的回执。文本适配器也支持只读 JSON 数组。有效请求遇到目标不匹配等问题时，可返回 `read_required`、`list_blocked` 或 `replay_blocked`。普通回复和推理文字不能触发设备动作。

参见[自动化 Agent 主循环](./自动化%20Agent%20主循环.md)了解任务如何恢复和结束。
