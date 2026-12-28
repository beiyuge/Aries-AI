use aries_core::Action;

// Finger motion and content navigation have opposite vertical semantics.
// Always produce one canonical trajectory before binding it to a display.
pub(super) fn normalize(a: &mut Action, content: bool) -> Result<(), &'static str> {
    if let Some(direction) = a.fields.remove("direction") {
        let (start, end) = match (content, direction.as_str()) {
            (true, "down") | (false, "up") => ("500,760", "500,260"),
            (true, "up") | (false, "down") => ("500,260", "500,760"),
            (false, "left") => ("760,500", "260,500"),
            (false, "right") => ("260,500", "760,500"),
            _ => return Err("无法识别滑动方向"),
        };
        a.fields.insert("start".into(), start.into());
        a.fields.insert("end".into(), end.into());
    }
    Ok(())
}

pub fn unbound_scroll(mut action: Action) -> Result<Action, &'static str> {
    if action.name != "scroll" || action.fields.len() != 1 || action.field("direction").is_empty() {
        return Err("当前页面没有可定位的列表，请核实列表或目标");
    }
    action.name = "swipe".into();
    normalize(&mut action, true)?;
    Ok(action)
}
