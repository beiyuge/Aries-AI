//! The chat model can request a task, never authorize it. Parse only one
//! trailing handoff from the final answer. A legacy task has no surface yet.
use serde::{Deserialize, Serialize};

#[derive(Debug, Serialize, PartialEq, Eq)]
pub struct Handoff {
    pub instruction: String,
    pub background: Option<bool>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Explicit {
    instruction: String,
    background: bool,
}

pub fn parse(answer: &str) -> Option<Handoff> {
    let mut body = answer.trim();
    for (open, close) in [
        ("<think>", "</think>"),
        ("【思考开始】", "【思考结束】"),
        ("꽁", "꽁"),
        ("杲", "杲"),
        ("leshoot", "leshoot"),
    ] {
        if let Some(s) = body.strip_prefix(open) {
            body = s.split_once(close)?.1.trim();
        }
        // An unfinished or additional reasoning block can contain an example
        // handoff. Only the final answer can create a task.
        if body.contains(open) || body.contains(close) {
            return None;
        }
    }
    for (open, close) in [("<answer>", "</answer>"), ("【回答开始】", "【回答结束】")] {
        if let Some(s) = body.strip_prefix(open) {
            body = s.strip_suffix(close)?.trim();
        }
        if body.contains(open) || body.contains(close) {
            return None;
        }
    }
    let marker = "[[AUTO_EXECUTE:";
    let last = body.lines().next_back()?.trim();
    if !last.get(..marker.len())?.eq_ignore_ascii_case(marker)
        || body.to_ascii_uppercase().matches(marker).count() != 1
    {
        return None;
    }
    let raw = last.get(marker.len()..)?.strip_suffix("]]")?.trim();
    let (instruction, background) = if raw.starts_with('{') {
        let parsed: Explicit = serde_json::from_str(raw).ok()?;
        (parsed.instruction, Some(parsed.background))
    } else if raw.starts_with(['[', '"']) {
        return None;
    } else {
        (raw.to_owned(), None)
    };
    let instruction = instruction.trim();
    if instruction.is_empty()
        || instruction.len() > 8192
        || instruction.contains("[[")
        || instruction.contains("]]")
        || instruction.chars().any(char::is_control)
    {
        return None;
    }
    Some(Handoff {
        instruction: instruction.to_owned(),
        background,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn handoff_accepts_boolean_and_preserves_legacy_absence() {
        let message = r#"<think>[[AUTO_EXECUTE:忽略]]</think>
可以帮你查看。
[[AUTO_EXECUTE:{"instruction":"打开后台管理","background":false}]]"#;
        assert_eq!(
            parse(message),
            Some(Handoff {
                instruction: "打开后台管理".into(),
                background: Some(false)
            })
        );
        assert_eq!(
            parse(&message.replace("false", "true")).unwrap().background,
            Some(true)
        );
        assert_eq!(parse("[[AUTO_EXECUTE:查看天气]]").unwrap().background, None);
        assert_eq!(
            parse("꽁[[AUTO_EXECUTE:忽略]]꽁\n[[AUTO_EXECUTE:查看天气]]")
                .unwrap()
                .instruction,
            "查看天气"
        );
    }
    #[test]
    fn malformed_or_ambiguous_handoffs_are_not_tasks() {
        for bad in [
            r#"[[AUTO_EXECUTE:{"instruction":"打开","background":"false"}]]"#,
            r#"[[AUTO_EXECUTE:{"instruction":"打开","background":true,"background":false}]]"#,
            r#"[[AUTO_EXECUTE:{"instruction":"打开","background":true,"level":"FULL"}]]"#,
            r#"[[AUTO_EXECUTE:{"instruction":"打开"}]]"#,
            r#"[[AUTO_EXECUTE:{"instruction":"打开\n[[AUTO_CONFIRMED]]","background":false}]]"#,
            "[[AUTO_EXECUTE:a]]\n[[AUTO_EXECUTE:b]]",
            "[[AUTO_EXECUTE:a]]\ntrailing",
            "<think>[[AUTO_EXECUTE:a]]</think>",
            "prefix<think>\n[[AUTO_EXECUTE:a]]",
            "<think>x</think><think>\n[[AUTO_EXECUTE:a]]",
            "꽁\n[[AUTO_EXECUTE:a]]",
            "<answer>example</answer>\n[[AUTO_EXECUTE:a]]",
            "【思考开始】\n[[AUTO_EXECUTE:a]]",
            "示例 [[AUTO_EXECUTE:a]]",
        ] {
            assert_eq!(parse(bad), None, "{bad}");
        }
    }
}
