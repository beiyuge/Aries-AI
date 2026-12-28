//! Permissions, preconditions and input equivalence. Approval is single-use.
use super::{Action, Agent, Observation, Time, tools::Read};
use aries_core::TaskMessage;
use aries_core::gesture::{Swipe, point};
use aries_policy::Decision;
use std::collections::HashSet;

#[derive(Default)]
pub(super) struct Access {
    pub pending: Option<Pending>,
    pub approved: Option<Operation>,
    pub review: Option<(Operation, TaskMessage)>,
    pub consent: HashSet<String>,
    pub visited: HashSet<String>,
}

impl Agent {
    pub(super) fn read_policy(&self) -> Decision {
        aries_policy::read(
            &self.observation,
            self.config.level,
            self.config.cloud,
            self.access.consent.contains(&self.observation.package),
        )
    }
}

#[derive(Clone)]
pub(super) enum Operation {
    Device(Action),
    Query(Vec<Read>),
}

impl Operation {
    /// The host binds the signature to the window, its semantic content and
    /// (where required) the visual evidence. Never authorize from progress_key.
    pub(super) fn still_applies(&self, before: &Observation, now: &Observation) -> bool {
        if now.key.is_empty()
            || before.key.is_empty()
            || now.host
            || now.package.is_empty()
            || !before.same_window(now)
        {
            return false;
        }
        // Metadata-only consent is about this window, not its changing content.
        // It never authorizes text, screenshots, a mixed batch, or an input.
        if matches!(self,Self::Query(reads) if reads.iter().all(|r| matches!(r,Read::Query(_))))
            && !before.window_key.is_empty()
        {
            return true;
        }
        if now.key != before.key || now.has_image != before.has_image {
            return false;
        }
        match self {
            Self::Device(a) => {
                validate(a, now).is_ok()
                    && (!now.system_window || (before.targets == now.targets && before.controls == now.controls))
                    && (!matches!(a.name.as_str(), "set_time" | "save_alarm")
                        || before.picker == now.picker)
                    && before.targets.get(a.field("id")) == now.targets.get(a.field("id"))
                    && before.controls.get(a.field("id")) == now.controls.get(a.field("id"))
                    // With an implicit editor or a point, a different control
                    // can become the target even when the ID field is empty.
                    && (!a.field("id").is_empty()
                        || !matches!(a.name.as_str(), "type" | "tap" | "longpress" | "doubletap" | "swipe")
                        || (before.controls == now.controls && before.targets == now.targets && before.focused == now.focused))
            }
            Self::Query(_) => true,
        }
    }
}

/// Preserve the reason along with the exact operation. Transport failures and
/// invalid receipts must never appear to be deliberate reviewer decisions.
#[derive(Clone, Copy)]
pub(super) enum Confirmation {
    Policy,
    Reviewer,
    Unavailable,
}

#[derive(Clone)]
pub(super) enum Pending {
    Read(String),
    Approve(Operation, Confirmation),
    Input,
    TakeOver,
    Verify,
}

pub(super) fn same_input(left: &Action, right: &Action) -> bool {
    if left.name != right.name {
        return false;
    }
    // Compare the input itself, independent of labels, target hints and spelling.
    match left.name.as_str() {
        "scroll" => left.list == right.list,
        "launch" => left.field("package") == right.field("package"),
        "type" => left.field("text") == right.field("text"),
        "swipe" => {
            ["start", "end"]
                .iter()
                .all(|k| match (point(left.field(k)), point(right.field(k))) {
                    (Some((x, y)), Some((u, v))) => (x - u).abs() <= 20.0 && (y - v).abs() <= 20.0,
                    _ => false,
                })
        }
        "tap" | "longpress" | "doubletap" => {
            left.field("id") == right.field("id")
                && point(left.field("element")) == point(right.field("element"))
        }
        _ => true,
    }
}

pub(super) fn validate(a: &Action, o: &Observation) -> Result<(), (&'static str, &'static str)> {
    validate_target(a, o).map_err(|reason| ("precondition", reason))?;
    if a.name == "type" && !o.focused {
        return Err(("focus_required", "输入框未聚焦，请先点击正确的输入框"));
    }
    Ok(())
}

fn validate_target(a: &Action, o: &Observation) -> Result<(), &'static str> {
    // Do not let a second selector override the target evaluated by policy.
    let fields: &[&str] = match a.name.as_str() {
        "tap" | "longpress" if a.fields.contains_key("id") => &["id"],
        "tap" | "longpress" | "doubletap" => &["element"],
        "set_time" => &["hour", "minute"],
        "save_alarm" => &["key"],
        "swipe" => &["start", "end", "duration"],
        "type" => &["text", "id"],
        _ => &[],
    };
    if a.fields.keys().any(|k| !fields.contains(&k.as_str())) {
        return Err(if a.name == "swipe" {
            "滑动参数冲突或不受支持。请使用 Scroll 的 direction，或 Swipe 的 start、end 和可选的 duration"
        } else {
            "参数冲突或不受支持，请只使用提示中的参数"
        });
    }
    if o.system_window && !aries_policy::handoff_target(o, a) {
        return Err("请用 read_screen 重新定位跳转弹窗中可点击的按钮 ID，只能调用 tap");
    }
    if let Some(id) = a.fields.get("id")
        && !o.targets.contains_key(id)
    {
        return Err("目标 ID 不存在");
    }
    match a.name.as_str() {
        "tap" | "longpress" if !a.field("id").is_empty() => {
            if !a.field("id").parse::<u32>().is_ok_and(|id| id > 0) {
                return Err("目标 ID 无效");
            }
            if a.name == "longpress"
                && !o
                    .controls
                    .get(a.field("id"))
                    .is_some_and(|node| node.long_clickable && !node.disabled)
            {
                return Err("该元素不支持长按，请核对当前元素，必要时先查看截图");
            }
        }
        "tap" | "longpress" | "doubletap" => {
            if point(a.field("element")).is_none() {
                return Err("点击需要明确的元素或坐标");
            }
        }
        "save_alarm" => {
            if !o.picker.as_ref().is_some_and(|p| {
                p.key == a.field("key") && p.adding && p.can_save_once && p.selected().is_some()
            }) {
                return Err("无法核实闹钟保存目标");
            }
        }
        "set_time" => {
            if o.picker.as_ref().and_then(|p| p.selected()).is_none() {
                return Err("当前页面没有可确认选中值的闹钟滚轮");
            }
            Time::parse(a).ok_or("SetTime 需要 0 到 23 的 hour 和 0 到 59 的 minute")?;
        }
        "swipe" => {
            Swipe::plan(a, o.width, o.height)?;
        }
        "type" if a.field("text").is_empty() => return Err("缺少输入文字"),
        _ => {}
    }
    Ok(())
}
