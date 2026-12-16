//! Normalize model spellings once, before validation, policy and replay checks.
use aries_core::Action;
use aries_core::gesture::{FingerDirection, SwipeIntent};

const SPLIT: [&str; 4] = ["start_x", "start_y", "end_x", "end_y"];

// Older clients also sent explicit percentages. Never infer a coordinate
// system from the screen dimensions or clamp an out-of-range value.
pub(super) fn endpoint(pair: &str) -> Result<String, &'static str> {
    if super::valid_point(pair) {
        return Ok(pair.into());
    }
    let coordinate = |s: &str| {
        let raw = s.trim();
        let n = if let Some(percent) = raw.strip_suffix('%') {
            percent.parse::<f32>().ok()? * 10.0
        } else {
            raw.parse::<f32>().ok()?
        };
        (0.0..=1000.0).contains(&n).then_some(n)
    };
    let error = "滑动坐标应为 0 到 1000 的两个数或有效百分比";
    let (x, y) = pair.split_once(',').ok_or(error)?;
    Ok(format!(
        "{},{}",
        coordinate(x).ok_or(error)?,
        coordinate(y).ok_or(error)?
    ))
}

pub(super) fn normalize(a: &mut Action, scroll: bool) -> Result<(), &'static str> {
    let fields = &mut a.fields;
    for (alias, key) in [
        ("startx", "start_x"),
        ("starty", "start_y"),
        ("endx", "end_x"),
        ("endy", "end_y"),
        ("durationms", "duration_ms"),
    ] {
        if let Some(value) = fields.remove(alias)
            && fields.insert(key.into(), value).is_some()
        {
            return Err("滑动参数重复");
        }
    }
    if let Some(ms) = fields.remove("duration_ms") {
        let ms = ms
            .trim()
            .parse::<u64>()
            .map_err(|_| "duration_ms 需要整数毫秒")?;
        if fields.insert("duration".into(), ms.to_string()).is_some() {
            return Err("滑动时长重复");
        }
    }
    let paired = fields.contains_key("start") || fields.contains_key("end");
    let split = SPLIT.iter().any(|k| fields.contains_key(*k));
    if let Some(direction) = fields.remove("direction") {
        if paired || split {
            return Err("滑动方向与坐标不能同时指定");
        }
        // Scroll describes the requested content. Swipe describes finger motion.
        let (start, end) = match (scroll, direction.trim().to_ascii_lowercase().as_str()) {
            (true, "down" | "下" | "向下") | (false, "up" | "上" | "向上") => {
                ("500,760", "500,260")
            }
            (true, "up" | "上" | "向上") | (false, "down" | "下" | "向下") => {
                ("500,260", "500,760")
            }
            (false, "left" | "左" | "向左") => ("760,500", "260,500"),
            (false, "right" | "右" | "向右") => ("260,500", "760,500"),
            _ => return Err("Scroll 方向使用 up 或 down，Swipe 也支持 left 或 right"),
        };
        fields.insert("start".into(), start.into());
        fields.insert("end".into(), end.into());
    } else if split {
        if paired || !SPLIT.iter().all(|k| fields.contains_key(*k)) {
            return Err("请只提供完整的 start 和 end 两个坐标点");
        }
        for (key, x, y) in [("start", "start_x", "start_y"), ("end", "end_x", "end_y")] {
            let value = format!("{},{}", fields[x].trim(), fields[y].trim());
            fields.insert(key.into(), endpoint(&value)?);
        }
        for key in SPLIT {
            fields.remove(key);
        }
    } else {
        for key in ["start", "end"] {
            if let Some(value) = fields.get_mut(key) {
                let raw = value.trim();
                let pair = raw
                    .strip_prefix('[')
                    .and_then(|s| s.strip_suffix(']'))
                    .or_else(|| raw.strip_prefix('(').and_then(|s| s.strip_suffix(')')))
                    .unwrap_or(raw);
                *value = endpoint(pair)?;
            }
        }
    }
    Ok(())
}

/// Legacy content-direction command on a surface that exposes no list.
pub fn unbound_scroll(mut action: Action) -> Result<Action, &'static str> {
    if action.name != "scroll"
        || action
            .fields
            .keys()
            .any(|k| !matches!(k.as_str(), "direction" | "desc" | "description"))
        || action.field("direction").is_empty()
    {
        return Err("当前页面没有可定位的列表，请核实列表或目标");
    }
    action.name = "swipe".into();
    normalize(&mut action, true)?;
    Ok(action)
}

pub(super) fn describe_direction(a: &mut Action) -> Result<(), &'static str> {
    let desc = match SwipeIntent::parse(a)?.direction() {
        Some(FingerDirection::Up) => "查看下方内容",
        Some(FingerDirection::Down) => "查看上方内容",
        Some(FingerDirection::Left) => "手指向左滑动",
        Some(FingerDirection::Right) => "手指向右滑动",
        None => return Err("缺少 desc，请补充滑动或拖动的目的"),
    };
    a.fields.insert("desc".into(), desc.into());
    Ok(())
}
