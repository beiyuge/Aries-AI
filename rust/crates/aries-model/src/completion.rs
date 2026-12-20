//! Validation shared by the streaming parent and the non-streaming device
//! client. Transport metadata is never interpreted as a tool instruction.
use serde::Serialize;
use serde_json::{Value, json};

pub(crate) fn single_choice(response: &Value) -> Option<&Value> {
    if !response["error"].is_null() {
        return None;
    }
    let [choice] = response["choices"].as_array()?.as_slice() else {
        return None;
    };
    (choice.is_object()
        && (choice["index"].is_null() || choice["index"] == 0)
        && (choice["delta"].is_null() || choice["message"].is_null()))
    .then_some(choice)
}

pub(crate) fn assistant(message: &Value) -> bool {
    message.is_object()
        && (message["role"].is_null() || message["role"] == "assistant")
        && message["refusal"].is_null()
        && message["function_call"].is_null()
}

#[derive(Serialize)]
pub struct Reply {
    message: Value,
    // Only the provider adapter can attach this to an exact ordered set of
    // call IDs. The task loop receives just the sanitized message.
    continuation: Option<String>,
}

/// A completed native response without tools becomes an empty group so the
/// planner can repair it. Never reinterpret native content as JSON commands.
pub fn decode(raw: &str, text: bool, preserve_reasoning: bool) -> Option<Reply> {
    let response: Value = serde_json::from_str(raw).ok()?;
    let choice = single_choice(&response)?;
    let message = &choice["message"];
    if !assistant(message) {
        return None;
    }
    let calls = &message["tool_calls"];
    let empty = calls.is_null() || calls.as_array().is_some_and(Vec::is_empty);
    let reason = &choice["finish_reason"];
    if !reason.is_null() && !(reason == "stop" && empty || reason == "tool_calls" && !text) {
        return None;
    }
    if text {
        if !empty {
            return None;
        }
        let content = message["content"].as_str().unwrap_or_default().trim();
        return Some(Reply {
            message: json!({"role":"assistant","content":content}),
            continuation: None,
        });
    }
    let continuation = if preserve_reasoning && !empty && calls.is_array() {
        message["reasoning_content"].as_str().map(str::to_owned)
    } else {
        None
    };
    Some(Reply {
        message: json!({"role":"assistant","tool_calls":calls.as_array().map(Vec::as_slice).unwrap_or_default()}),
        continuation,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wire(choice: Value) -> String {
        json!({"choices":[choice]}).to_string()
    }

    #[test]
    fn native_and_text_channels_do_not_substitute_for_each_other() {
        let raw = wire(
            json!({"message":{"content":" {\"name\":\"tap\"} ","reasoning_content":"private"}}),
        );
        let native = decode(&raw, false, true).unwrap();
        assert_eq!(native.message, json!({"role":"assistant","tool_calls":[]}));
        assert!(native.continuation.is_none());
        let text = decode(&raw, true, true).unwrap();
        assert_eq!(text.message["content"], r#"{"name":"tap"}"#);
        assert!(text.continuation.is_none());
        let missing = wire(json!({"message":{},"finish_reason":"tool_calls"}));
        assert_eq!(
            decode(&missing, false, true).unwrap().message,
            native.message
        );
        assert!(decode(&missing, true, true).is_none());
    }

    #[test]
    fn an_ambiguous_or_refused_completion_is_never_a_device_event() {
        let call = json!({"id":"one","type":"function","function":{"name":"tap","arguments":"{}"}});
        let choice = json!({"message":{"tool_calls":[call],"reasoning_content":"  prior\n "},"finish_reason":"tool_calls"});
        let reply = decode(&wire(choice.clone()), false, true).unwrap();
        assert!(reply.message.get("reasoning_content").is_none());
        assert_eq!(reply.continuation, Some("  prior\n ".to_owned()));
        assert!(
            decode(&wire(choice.clone()), false, false)
                .unwrap()
                .continuation
                .is_none()
        );
        assert!(decode(&wire(choice.clone()), true, false).is_none());
        for (key, value) in [
            ("index", json!(1)),
            ("delta", json!({})),
            ("finish_reason", json!(false)),
            ("finish_reason", json!("length")),
            ("finish_reason", json!("stop")),
            ("finish_reason", json!("content_filter")),
        ] {
            let mut wrong = choice.clone();
            wrong[key] = value;
            assert!(decode(&wire(wrong), false, true).is_none());
        }
        for (key, value) in [
            ("role", json!("user")),
            ("refusal", json!({"reason":"no"})),
            ("function_call", json!({"name":"tap"})),
        ] {
            let mut wrong = choice.clone();
            wrong["message"][key] = value;
            assert!(decode(&wire(wrong), false, true).is_none());
        }
    }
}
