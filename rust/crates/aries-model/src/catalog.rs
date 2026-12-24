//! A tool has one contract for generation and admission. Fields outside the
//! current scope (including host-only alarm and display commands) are rejected.
use crate::Call;
use aries_core::{Action, Level, Observation};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};

/// Stable feedback for the planner and a separate instruction for the model.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ToolError {
    pub code: &'static str,
    pub reason: &'static str,
}

/// A bounded description of the planner's immediate purpose. It is neither
/// device input nor evidence of the user's consent. Never forward prose, an
/// alleged verdict, a target description or the model's reasoning as intent.
#[derive(Clone, Copy, Debug, Deserialize, Serialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum StepIntent {
    Navigate,
    Inspect,
    Focus,
    Search,
    Menu,
    Browse,
    Edit,
    Commit,
    Order,
    Send,
    Pay,
    Credential,
    Authorize,
}

impl StepIntent {
    fn choices(tool: &str) -> &'static [Self] {
        use StepIntent::*;
        match tool {
            "tap" => &[
                Navigate, Inspect, Focus, Search, Menu, Edit, Commit, Order, Send, Pay, Credential,
                Authorize,
            ],
            "long_press" | "double_tap" => &[
                Inspect, Menu, Edit, Commit, Order, Send, Pay, Credential, Authorize,
            ],
            "type" => &[Search, Edit, Commit, Send, Credential],
            "swipe" => &[Browse, Edit, Commit, Order, Send, Pay, Authorize],
            _ => &[],
        }
    }
}

impl Call {
    pub fn step_intent(&self) -> Option<StepIntent> {
        let raw = self.arguments.get("intent")?;
        raw.as_str()?;
        let intent = StepIntent::deserialize(raw).ok()?;
        StepIntent::choices(&self.name)
            .contains(&intent)
            .then_some(intent)
    }
}

/// A closing turn cannot cause another observation or input. No image bytes
/// enter this enum. Android retains only the explicitly requested current frame.
pub enum Report {
    Excerpts(Vec<Value>),
    List(Vec<String>),
    Image,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Scope {
    Route,
    Start,
    Surface,
    Picker,
    /// Only a literal, host-resolved application and no UI inputs.
    Inspect,
    /// A bounded last turn using the already returned labels.
    Report,
    /// Evidence without selectable IDs permits only an unverified description.
    Describe,
}

impl Scope {
    pub fn for_screen(o: &Observation) -> Self {
        if o.host || o.protected || o.package.is_empty() {
            Self::Start
        } else if o.picker.is_some() || o.alarm.as_ref().is_some_and(|a| a.editor) {
            Self::Picker
        } else {
            Self::Surface
        }
    }

    pub fn for_task(o: &Observation, inspect: bool, report: Option<&Report>) -> Self {
        match report {
            Some(Report::Excerpts(_)) => Self::Report,
            Some(Report::List(_) | Report::Image) => Self::Describe,
            None if inspect => Self::Inspect,
            None => Self::for_screen(o),
        }
    }

    fn permits(self, tool: &Tool) -> bool {
        if self == Self::Describe {
            return tool.name == "finish";
        }
        if matches!(self, Self::Inspect | Self::Report) {
            return matches!(tool.name, "report_visible" | "finish")
                || (self == Self::Inspect
                    && matches!(
                        tool.name,
                        "read_screen" | "find_element" | "read_list" | "observe_image" | "wait"
                    ));
        }
        // A change of foreground window must not retire tools from the
        // provider's schema or erase valid tool history. Check readiness
        // for this particular call in action_for, before any side effects.
        matches!(tool.group, Route) == (self == Self::Route)
    }

    fn tools(self) -> impl Iterator<Item = Tool> {
        CATALOG
            .iter()
            .copied()
            .filter(move |tool| self.permits(tool))
    }

    pub fn names(self) -> impl Iterator<Item = &'static str> {
        self.tools().map(|tool| tool.name)
    }

    pub fn offers(self, name: &str) -> bool {
        self.names().any(|candidate| candidate == name)
    }

    // A guessed tool, an unavailable surface and an invalid argument need different remedies.
    // Never echo a model-supplied name or argument into a notice.
    fn unavailable(self, known: Option<Tool>) -> ToolError {
        let (code, reason) = match self {
            Self::Inspect => (
                "inspection_only",
                "本次仅查看指定应用。只使用声明的读取和汇报工具，不点击、切换应用或提交内容",
            ),
            Self::Describe => (
                "report_required",
                "请用 finish 说明本次看到的内容和限制，不能推断未见内容或声称已完成操作",
            ),
            Self::Report => (
                "report_required",
                "已结束读取。请用 report_visible 引用本轮可见元素，或用 finish 说明无法确定的内容",
            ),
            Self::Route => ("route_required", "本轮只允许用 select_display 选择执行屏幕"),
            _ if known.is_none() => (
                "unknown_tool",
                "工具未注册，未执行。请仅使用 available_tools 中的名称和本轮声明的参数",
            ),
            _ if known.is_some_and(|tool| matches!(tool.group, Route)) => (
                "display_locked",
                "执行屏幕已经固定，请从 available_tools 选择下一步",
            ),
            Self::Start => (
                "no_surface",
                "目标窗口尚未就绪。刚跳转时用 read_screen 刷新，未打开指定应用时用 launch",
            ),
            Self::Picker => (
                "picker_scope",
                "时间编辑页不支持普通列表滑动。用 read_clock 核实时间或 read_screen 查找控件",
            ),
            Self::Surface => (
                "clock_unavailable",
                "当前没有识别到时间编辑器。用 read_screen 定位目标页面",
            ),
        };
        ToolError { code, reason }
    }

    pub fn schemas(self) -> Vec<Value> {
        self.schemas_for(Level::Balanced)
    }

    pub fn schemas_for(self, level: Level) -> Vec<Value> {
        self.tools().map(|tool| tool.schema(level)).collect()
    }

    pub fn action(self, call: &Call) -> Result<Action, ToolError> {
        self.action_for(call, Level::Balanced)
    }

    pub fn action_for(self, call: &Call, level: Level) -> Result<Action, ToolError> {
        let known = CATALOG.iter().copied().find(|s| s.name == call.name);
        let spec = known
            .filter(|s| self.permits(s))
            .ok_or_else(|| self.unavailable(known))?;
        match (self, spec.group) {
            // Text observation is live. It can discover a dialog that appeared
            // while the model was deciding, without ever reading our own UI.
            (Self::Start, Screen) if matches!(spec.name, "read_screen" | "find_element") => {}
            (Self::Start, Screen | Browse | Clock)
            | (Self::Picker, Browse)
            | (Self::Surface, Clock) => return Err(self.unavailable(known)),
            _ => {}
        }
        spec.parse(call, level).map_err(|reason| ToolError {
            code: "invalid_arguments",
            reason,
        })
    }
}

#[derive(Clone, Copy)]
enum Group {
    Route,
    Always,
    Screen,
    Browse,
    Clock,
}
use Group::*;

#[derive(Clone, Copy)]
enum Kind {
    Text(usize),
    Integer(u64, u64),
    Choice(&'static [&'static str]),
    Flag,
    Point,
    VisibleIds,
}
use Kind::*;

impl Kind {
    fn schema(self) -> Value {
        match self {
            Text(n) => json!({"type":"string", "minLength":1, "maxLength":n}),
            Integer(min, max) => json!({"type":"integer","minimum":min,"maximum":max}),
            Choice(v) => json!({"type":"string","enum":v}),
            Flag => json!({"type":"boolean"}),
            VisibleIds => json!({"type":"array","minItems":1,"maxItems":10,
                "items":{"type":"integer","minimum":1,"maximum":1000000}}),
            Point => {
                json!({"type":"array","items":{"type":"number","minimum":0,"maximum":1000},"minItems":2,"maxItems":2})
            }
        }
    }

    fn read(self, value: &Value) -> Result<String, &'static str> {
        match self {
            Text(n) => value
                .as_str()
                .filter(|s| !s.trim().is_empty() && s.chars().take(n + 1).count() <= n)
                .map(String::from)
                .ok_or("文字为空或超出长度"),
            Integer(min, max) => value
                .as_u64()
                .filter(|n| (min..=max).contains(n))
                .map(|n| n.to_string())
                .ok_or("请输入范围内的整数"),
            Choice(items) => value
                .as_str()
                .filter(|v| items.contains(v))
                .map(String::from)
                .ok_or("选项不在工具声明的范围内"),
            Flag => value
                .as_bool()
                .map(|v| v.to_string())
                .ok_or("前后台选择必须为布尔值"),
            VisibleIds => {
                let ids = value
                    .as_array()
                    .filter(|ids| (1..=10).contains(&ids.len()))
                    .ok_or("请引用 1 到 10 个可见元素 ID")?;
                let mut unique = Vec::new();
                for id in ids {
                    let number = INDEX.read(id)?;
                    if unique.contains(&number) {
                        return Err("请不要重复引用同一个 ID");
                    }
                    unique.push(number);
                }
                Ok(unique.join(","))
            }
            Point => {
                let pair = value
                    .as_array()
                    .filter(|v| {
                        v.len() == 2
                            && v.iter()
                                .all(|n| n.as_f64().is_some_and(|x| (0.0..=1000.0).contains(&x)))
                    })
                    .ok_or("坐标需要两个 0 至 1000 的数值")?;
                Ok(format!("{},{}", pair[0], pair[1]))
            }
        }
    }
}

#[derive(Clone, Copy)]
struct Tool {
    group: Group,
    name: &'static str,
    description: &'static str,
    args: &'static [(&'static str, Kind, bool)],
}

impl Tool {
    fn parse(self, call: &Call, level: Level) -> Result<Action, &'static str> {
        let mut action = Action::new(self.name);
        for key in call.arguments.keys() {
            if key == "intent"
                && level == Level::Smart
                && !StepIntent::choices(self.name).is_empty()
            {
                call.step_intent()
                    .ok_or("intent 必须是本工具提供的单步目的之一")?;
                continue;
            }
            if !self.args.iter().any(|(k, _, _)| k == key) {
                return Err("存在未声明的参数");
            }
        }
        for (key, kind, required) in self.args {
            if let Some(value) = call.arguments.get(*key) {
                let field = if *key == "duration_ms" {
                    "duration"
                } else {
                    *key
                };
                action.fields.insert(field.into(), kind.read(value)?);
            } else if *required {
                return Err("缺少工具必填参数");
            }
        }
        let has = |key: &str| call.arguments.contains_key(key);
        match self.name {
            "tap" | "long_press" if has("id") == has("element") => {
                return Err("点击或长按只选 id 或 element 之一");
            }
            "swipe" if has("start") != has("end") || has("start") == has("direction") => {
                return Err("手指方向和完整坐标轨迹二选一");
            }
            "swipe" => crate::swipe::normalize(&mut action, false)?,
            "scroll_to"
                if has("position") == has("text")
                    || (has("position") && has("direction"))
                    || (has("text") && has("column")) =>
            {
                return Err("列表按行列或按文字定位，两种方式不能混用");
            }
            "long_press" => action.name = "longpress".into(),
            "double_tap" => action.name = "doubletap".into(),
            _ => {}
        }
        Ok(action)
    }

    fn schema(self, level: Level) -> Value {
        let mut properties = Map::new();
        let mut required = vec![];
        for (name, kind, mandatory) in self.args {
            properties.insert((*name).into(), kind.schema());
            if *mandatory {
                required.push(*name);
            }
        }
        let intents = StepIntent::choices(self.name);
        if level == Level::Smart && !intents.is_empty() {
            properties.insert("intent".into(),json!({"type":"string","enum":intents,
                "description":"仅本步的直接效果。创建未付款订单用 order，发出消息用 send，扣款或支付用 pay，凭据用 credential，敏感授权用 authorize。"}));
        }
        json!({"type":"function","function":{"name":self.name,"description":self.description,
            "parameters":{"type":"object","properties":properties,"required":required,"additionalProperties":false}}})
    }
}

const INDEX: Kind = Integer(1, 1_000_000);
const ID: Kind = Integer(0, 1_000_000);
const DIRECTION: Kind = Choice(&["up", "down"]);

macro_rules! tool {
    ($group:ident, $name:literal, $desc:literal $(, $key:literal: $kind:expr => $required:literal)* $(,)?) => {
        Tool { group: $group, name: $name, description: $desc, args: &[$(($key,$kind,$required)),*] }
    }
}

const CATALOG: &[Tool] = &[
    tool!(Route,"select_display","选择执行屏幕。只在任务明确要求时用后台，可同时提供明确的启动应用。",
        "background": Flag => true, "app": Text(200) => false),
    tool!(Always,"launch","按明确应用名或包名打开应用。","app": Text(200) => true),
    tool!(Screen,"read_screen","读取当前页的可见元素 ID、文字、控件状态、列表及焦点。offset 为起始偏移，按 next_offset 续读。",
        "offset": ID => false),
    tool!(Screen,"find_element","按部分文字查找当前可见元素。","query": Text(120) => true),
    tool!(Screen, "observe_image", "在无障碍信息不足时查看本屏截图。"),
    tool!(Screen, "get_current_package", "只查询当前应用包名。"),
    tool!(
        Screen,
        "get_page_info",
        "只查询当前应用、页面尺寸和元素数。"
    ),
    tool!(Browse,"read_list","读取指定列表当前可见的行列和文本，list 从 1 开始。","list": INDEX => true),
    tool!(Clock, "read_clock", "读取已选 24 小时时间和单次响铃状态。"),
    tool!(Clock,"set_time","逐列调整到指定时间并回读，不保存。","hour": Integer(0,23) => true,"minute": Integer(0,59) => true),
    tool!(Screen,"tap","单击。优先用本屏元素 id，否则用 [x,y] 坐标，两者只选一个。",
        "id": ID => false, "element": Point => false),
    tool!(Screen,"long_press","长按。优先用 read_screen 返回支持 long_press 的元素 id。否则先看截图，再用 [x,y] 坐标。只能选一个。",
        "id": INDEX => false, "element": Point => false),
    tool!(Screen,"double_tap","双击坐标。","element": Point => true),
    tool!(Screen,"type","向已聚焦的输入框输入文字。","text": Text(4096) => true, "id": ID => false),
    tool!(Browse,"swipe","按手指方向滑动一次，或提供 start 和 end 两点，时长为毫秒。",
        "direction": Choice(&["up","down","left","right"]) => false,
        "start": Point => false, "end": Point => false, "duration_ms": Integer(1,5000) => false),
    tool!(Browse,"scroll","按内容方向翻一页，down 查看下方。多个列表时指定 list。",
        "list": INDEX => false,"direction": DIRECTION => true),
    tool!(Browse,"scroll_to","定位行 position（可加 column）或完整文字 text（可加 direction）。行列、列表编号从 1 开始。",
        "list": INDEX => false, "position": INDEX => false, "column": INDEX => false, "text": Text(80) => false, "direction": DIRECTION => false),
    tool!(Screen, "back", "返回上一级。"),
    tool!(Screen, "home", "返回系统桌面。"),
    tool!(Always,"wait","等待指定毫秒后重新观察。","duration_ms": Integer(1,60000) => true),
    tool!(Always,"note","仅在本次任务内保存简短笔记。","text": Text(512) => true),
    tool!(Always,"interact","只询问完成任务所缺的信息，例如用户要选哪一项。不要询问点击等操作许可，直接调用对应工具，由系统审批。","message": Text(512) => true),
    tool!(Always,"take_over","仅在需要人工处理时请求接管，不用于请求工具授权。","message": Text(512) => true),
    tool!(Screen,"report_visible","只需回答看到了什么时，选取本次观察中与用户问题相关的可见文字 ID（1 到 10 项）。设备会直接引用原文返回主助手，结束本次任务。禁止用于证明操作成功。","ids": VisibleIds => true),
    tool!(Screen,"finish","在观察证据确认目标已达成后汇报结果。","message": Text(1024) => true),
];
