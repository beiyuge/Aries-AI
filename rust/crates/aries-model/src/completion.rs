//! Validation shared by the streaming parent and the non-streaming device
//! client. Transport metadata is never interpreted as a tool instruction.
use serde::{Deserialize, Serialize};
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

/// Approval is a single exchange. Validate the original envelope before
/// dropping prose or adding the default assistant role used by the planner.
/// Typed fields also reject duplicate decisions, messages and call arguments.
pub fn decode_review(raw: &str, text: bool) -> Option<Reply> {
    #[derive(Deserialize)]
    struct Envelope {
        error: Option<Value>,
        choices: [Choice; 1],
    }
    #[derive(Deserialize)]
    struct Choice {
        index: Option<u32>,
        delta: Option<Value>,
        finish_reason: Option<String>,
        message: Message,
    }
    #[derive(Deserialize)]
    struct Message {
        role: String,
        refusal: Option<Value>,
        function_call: Option<Value>,
        content: Option<String>,
        tool_calls: Option<Vec<Tool>>,
    }
    #[derive(Deserialize, Serialize)]
    struct Tool {
        id: String,
        r#type: String,
        function: Function,
    }
    #[derive(Deserialize, Serialize)]
    struct Function {
        name: String,
        arguments: ReviewArguments,
    }
    // Compatible endpoints can use either of the argument shapes accepted
    // by Call::native. Inspect object keys *before* converting to Value so
    // duplicate decisions cannot silently replace one another.
    #[derive(Deserialize, Serialize)]
    #[serde(untagged)]
    enum ReviewArguments {
        Encoded(String),
        Object(#[serde(deserialize_with = "crate::arguments")] serde_json::Map<String, Value>),
    }

    let Envelope {
        error,
        choices: [choice],
    } = serde_json::from_str(raw).ok()?;
    let m = choice.message;
    if error.is_some()
        || choice.index.unwrap_or(0) != 0
        || choice.delta.is_some()
        || m.role != "assistant"
        || m.refusal.is_some()
        || m.function_call.is_some()
    {
        return None;
    }
    let reason = choice.finish_reason.as_deref();
    let calls = m.tool_calls.unwrap_or_default();
    let message = if text && calls.is_empty() && matches!(reason, None | Some("stop")) {
        json!({"role":"assistant","content":m.content?})
    } else if !text
        && calls.len() == 1
        && m.content.is_none_or(|c| c.trim().is_empty())
        && matches!(reason, None | Some("tool_calls" | "stop"))
    {
        json!({"role":"assistant","tool_calls":calls})
    } else {
        return None;
    };
    Some(Reply {
        message,
        continuation: None,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wire(choice: Value) -> String {
        json!({"choices":[choice]}).to_string()
    }

    #[test]
    fn reviews_require_unambiguous_single_channel_replies() {
        let m = json!({"role":"assistant","reasoning_content":"private", "tool_calls":[{
            "id":"r","type":"function","function":{"name":"review_action","arguments":"{}"}}]});
        let raw = wire(json!({"message":m,"finish_reason":"tool_calls"}));
        let review = decode_review(&raw, false).unwrap();
        assert!(review.continuation.is_none());
        assert!(!review.message.to_string().contains("private"));
        assert!(decode_review(&raw, true).is_none());
        let mut wrapped = m.clone();
        wrapped["content"] = json!(" \n");
        let compatible = wire(json!({"message":wrapped,"finish_reason":"stop"}));
        assert_eq!(
            decode_review(&compatible, false).unwrap().message,
            review.message
        );
        for bad in [
            raw.replace("\"assistant\"", "\"user\""),
            raw.replace("\"role\":", "\"content\":\"ask\",\"role\":"),
            raw.replace("\"role\":", "\"role\":\"user\",\"role\":"),
            raw.replace("\"role\":\"assistant\",", ""),
            raw.replace("\"arguments\":", "\"arguments\":\"ask\",\"arguments\":"),
            raw.replace(
                "\"finish_reason\":\"tool_calls\"",
                "\"finish_reason\":\"length\"",
            ),
            json!({"choices":[{"message":m},{"message":m}]}).to_string(),
        ] {
            assert!(decode_review(&bad, false).is_none(), "{bad}");
        }
        let text = wire(json!({"message":{"role":"assistant","content":"{}"}}));
        assert!(decode_review(&text, true).is_some());
        assert!(decode_review(&text, false).is_none());
    }

    #[test]
    fn review_accepts_structured_arguments_without_collapsing_duplicate_decisions() {
        let object = r#"{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","tool_calls":[{"id":"r","type":"function","function":{"name":"review_action","arguments":{"request_id":"review_7","decision":"approve"}}}]}}]}"#;
        let reply = decode_review(object, false).unwrap();
        let call = crate::Call::decode(&reply.message, 0).unwrap();
        assert_eq!(call.name, "review_action");
        assert_eq!(call.arguments["request_id"], "review_7");
        assert_eq!(call.arguments["decision"], "approve");
        for key in ["decision", "request_id"] {
            let duplicate = object.replace(
                r#""arguments":{"#,
                &format!(r#""arguments":{{"{key}":"ask","#),
            );
            assert!(decode_review(&duplicate, false).is_none());
        }
        assert!(decode_review(object, true).is_none());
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
