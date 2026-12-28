//! Routing precedes observation. It exposes no other tools and accepts no screen data.
use crate::{Call, Scope};
use aries_core::Message;

#[derive(Debug, PartialEq, Eq)]
pub struct Route {
    pub background: bool,
    pub app: Option<String>,
}

pub fn messages(goal: &str, available: bool) -> Vec<Message> {
    vec![
        Message::text(
            "system",
            "仅调用一次 select_display。没有明确要求时选择前台（background=false）。要求后台、虚拟屏或不占用主屏时必须用 true，即使不可用也不能改为前台。需要先打开明确的应用时可指定 app。不要猜应用名。",
        ),
        Message::text("user", format!("后台能力可用={available}，任务：{goal}")),
    ]
}

pub fn select(call: &Call) -> Result<Route, &'static str> {
    let a = Scope::Route.action(call).map_err(|error| error.reason)?;
    Ok(Route {
        background: a.field("background") == "true",
        app: a.fields.get("app").map(|s| s.trim().to_owned()),
    })
}
