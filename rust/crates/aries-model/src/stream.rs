//! Chat SSE and automation tool calls are different wire protocols. Chat
//! deltas are display-only and must never dispatch a tool or synthesize XML.
use serde_json::Value;

#[derive(Debug, PartialEq, Eq)]
pub enum Event {
    Skip,
    Done,
    Delta { reasoning: String, content: String },
}

pub fn decode(line: &str) -> Event {
    let Some(data) = line.strip_prefix("data:").map(str::trim) else {
        return Event::Skip;
    };
    if data == "[DONE]" {
        return Event::Done;
    }
    let Ok(chunk) = serde_json::from_str::<Value>(data) else {
        return Event::Skip;
    };
    if !chunk["error"].is_null() {
        return Event::Skip;
    }
    let first = &chunk["choices"][0];
    let message = match &first["delta"] {
        Value::Null => &first["message"],
        delta => delta,
    };
    let reasoning = message["reasoning_content"]
        .as_str()
        .or_else(|| message["reasoning"].as_str())
        .unwrap_or_default();
    let content = message["content"].as_str().unwrap_or_default();
    if reasoning.is_empty() && content.is_empty() {
        return Event::Skip;
    }
    Event::Delta {
        reasoning: reasoning.into(),
        content: content.into(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ignores_tool_markup_and_invalid_or_empty_events() {
        for line in [
            "",
            "data:",
            "event: delta",
            ": ping",
            "data: {",
            r#"data: {"choices":[{"delta":{"tool_calls":[{"name":"tap"}]}}]}"#,
            r#"data: {"choices":[{"delta":{"content":4}}]}"#,
            r#"data: {"error":{},"choices":[{"delta":{"content":"do not use"}}]}"#,
            r#"data: {"choices":[]}"#,
        ] {
            assert_eq!(decode(line), Event::Skip);
        }
        assert_eq!(decode("data: [DONE]\r"), Event::Done);
    }

    #[test]
    fn preserves_whitespace_unicode_and_separate_channels() {
        let expected = Event::Delta {
            reasoning: "a".into(),
            content: " 🍏\n".into(),
        };
        for line in [
            r#"data:{"choices":[{"delta":{"reasoning":"a","content":" 🍏\n"}}]}"#,
            r#"data: {"choices":[{"delta":{"reasoning_content":"a","reasoning":"b","content":" 🍏\n"}}]}"#,
            r#"data: {"choices":[{"message":{"reasoning_content":"a","content":" 🍏\n"}}]}"#,
        ] {
            assert_eq!(decode(line), expected);
        }
    }
}
