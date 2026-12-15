//! The only request allowed before a display is bound. It contains neither an
//! application snapshot nor a screenshot, and it can never carry a device input.
use crate::parse;
use aries_core::Message;

#[derive(Debug, PartialEq, Eq)]
pub struct Route {
    pub background: bool,
    pub app: Option<String>,
}

pub fn messages(goal: &str, available: bool, correction: Option<&str>) -> Vec<Message> {
    vec![
        Message {
            role: "system".into(),
            content: r#"为 Android 任务选择一次执行屏幕。选择一个动作。Start 表示从当前界面开始，Launch 表示先打开明确的应用。两者都必须传入布尔参数 background。只返回一条 do，例如 do(action="Start",background=false)、do(action="Launch",app="日历",background=false) 或 do(action="Launch",app="日历",background=true)。前台操作、当前页面、没有指定后台时用 false。要求后台、虚拟屏或不占用主屏时用 true，即使不可用也不能改为前台。应用名明确时可以用 Launch，不能猜测。不要在这一步点击、滑动或声明完成。"#.into(),
        },
        Message {
            role: "user".into(),
            content: format!(
                "后台能力可用={available}，任务：{goal}\n{}",
                correction.unwrap_or_default()
            ),
        },
    ]
}

pub fn parse_route(reply: &str) -> Result<Route, &'static str> {
    let a = parse(reply, false)?;
    if !matches!(a.name.as_str(), "start" | "launch")
        || a.fields.keys().any(|k| {
            !matches!(
                k.as_str(),
                "background" | "app" | "package" | "desc" | "description"
            )
        })
    {
        return Err("请只使用 Start 或 Launch 选择执行屏幕");
    }
    let background = a
        .field("background")
        .parse::<bool>()
        .map_err(|_| "需明确传入 background=true 或 background=false")?;
    let app = match (a.fields.get("app"), a.fields.get("package")) {
        (None, None) if a.name == "start" => None,
        _ if a.name == "start" => return Err("Start 不接受应用参数，打开应用请使用 Launch"),
        (Some(v), None) | (None, Some(v)) if !v.trim().is_empty() => Some(v.trim().to_owned()),
        _ => return Err("Launch 需要一个明确的应用名或包名"),
    };
    Ok(Route { background, app })
}
