//! Consume exactly one response on the HTTP worker. Only display deltas are
//! emitted during streaming. A fully validated call is released at EOF.
use crate::{
    Call, MAX_CALLS,
    main_tools::{Catalog, Invocation},
};
use serde::Serialize;
use serde_json::{Value, json};
use std::collections::BTreeMap;

#[derive(Debug, PartialEq, Eq)]
pub enum Event {
    Skip,
    Done,
    Delta { reasoning: String, content: String },
}

#[derive(Default)]
struct Fragments {
    id: String,
    kind: String,
    name: String,
    arguments: String,
}

impl Fragments {
    fn extend(&mut self, part: &Value) -> Option<()> {
        if !part.is_object() {
            return None;
        }
        let function = &part["function"];
        if !function.is_null() && !function.is_object() {
            return None;
        }
        for (target, value, limit) in [
            (&mut self.id, &part["id"], 160),
            (&mut self.kind, &part["type"], 8),
            (&mut self.name, &function["name"], 64),
            (&mut self.arguments, &function["arguments"], 65536),
        ] {
            if value.is_null() {
                continue;
            }
            let text = value.as_str()?;
            if target.len() + text.len() > limit {
                return None;
            }
            target.push_str(text);
        }
        Some(())
    }

    fn complete(self) -> Option<Call> {
        let raw = json!({"tool_calls":[{"type":self.kind, "id":self.id,
            "function":{"name":self.name,"arguments":self.arguments}}]});
        Call::decode(&raw, 0).ok()
    }
}

#[derive(Default)]
pub struct Decoder {
    fragments: BTreeMap<usize, Fragments>,
    proposed: bool,
    invalid: bool,
    invalid_tools: bool,
    finished: bool,
    received: bool,
}

#[derive(Serialize, Debug)]
#[serde(rename_all = "camelCase")]
pub struct End {
    pub received: bool,
    pub calls: Vec<Invocation>,
    pub invalid_handoff: bool,
    /// Only a complete, trusted assistant envelope may be replanned. Never
    /// repair a refusal, truncated answer, disabled catalog or transport error.
    #[serde(skip)]
    pub(crate) retry_tools: bool,
}

impl Decoder {
    pub fn push(&mut self, line: &str) -> Event {
        let raw = line.trim();
        let data = if let Some(data) = raw.strip_prefix("data:") {
            data.trim()
        } else if raw.starts_with('{') {
            raw // Some providers return a non-streaming JSON completion.
        } else {
            return Event::Skip;
        };
        if data == "[DONE]" {
            self.finished = true;
            return Event::Done;
        }
        if data.is_empty() {
            return Event::Skip;
        }
        let Ok(chunk) = serde_json::from_str::<Value>(data) else {
            self.invalid = true;
            return Event::Skip;
        };
        if !chunk["error"].is_null() {
            self.invalid = true;
            return Event::Skip;
        }
        if chunk["choices"].as_array().is_some_and(Vec::is_empty) {
            return Event::Skip;
        }
        let first = &chunk["choices"][0];
        if self.finished
            || !first.is_object()
            || chunk["choices"].as_array().is_none_or(|a| a.len() != 1)
            || (!first["index"].is_null() && first["index"] != 0)
        {
            self.invalid = true;
        }
        let message = match &first["delta"] {
            Value::Null => &first["message"],
            delta => delta,
        };
        if (!message["role"].is_null() && message["role"] != "assistant")
            || !message["refusal"].is_null()
            || !message["function_call"].is_null()
        {
            self.invalid = true;
        }
        let calls = &message["tool_calls"];
        if !calls.is_null() && !calls.as_array().is_some_and(Vec::is_empty) {
            self.proposed = true;
            let parts = calls.as_array().filter(|a| a.len() <= MAX_CALLS);
            if parts.is_none() {
                self.invalid_tools = true;
            }
            let mut seen = [false; MAX_CALLS];
            for (position, part) in parts.into_iter().flatten().enumerate() {
                let index = if part["index"].is_null() {
                    position
                } else {
                    part["index"]
                        .as_u64()
                        .and_then(|v| usize::try_from(v).ok())
                        .unwrap_or(MAX_CALLS)
                };
                if index >= MAX_CALLS
                    || seen[index]
                    || self
                        .fragments
                        .entry(index)
                        .or_default()
                        .extend(part)
                        .is_none()
                {
                    self.invalid_tools = true;
                    break;
                }
                seen[index] = true;
            }
        }
        if !first["finish_reason"].is_null() {
            self.finished = true;
            if first["finish_reason"] == "tool_calls" {
                // A provider can send finish_reason=tool_calls without any calls.
                self.proposed = true;
            } else {
                self.invalid = true;
            }
        }
        let reasoning = message["reasoning_content"]
            .as_str()
            .or_else(|| message["reasoning"].as_str())
            .unwrap_or_default();
        let content = message["content"].as_str().unwrap_or_default();
        if reasoning.is_empty() && content.is_empty() {
            return Event::Skip;
        }
        self.received = true;
        Event::Delta {
            reasoning: reasoning.into(),
            content: content.into(),
        }
    }

    pub fn finish(self, catalog: Option<&Catalog>) -> End {
        let calls = catalog
            .and_then(|allowed| {
                if self.invalid
                    || self.invalid_tools
                    || !self.finished
                    || !self.fragments.keys().copied().eq(0..self.fragments.len())
                {
                    return None;
                }
                let calls = self
                    .fragments
                    .into_values()
                    .map(Fragments::complete)
                    .collect::<Option<Vec<_>>>()?;
                allowed.plan(calls)
            })
            .unwrap_or_default();
        let invalid_handoff = self.proposed && calls.is_empty();
        End {
            received: self.received || self.proposed,
            retry_tools: invalid_handoff && self.finished && !self.invalid && catalog.is_some(),
            invalid_handoff,
            calls,
        }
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
            assert_eq!(Decoder::default().push(line), Event::Skip);
        }
        assert_eq!(Decoder::default().push("data: [DONE]\r"), Event::Done);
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
            assert_eq!(Decoder::default().push(line), expected);
        }
    }

    fn line(part: Value) -> String {
        format!(
            "data: {}",
            json!({"choices":[{"index":0,"delta":{"tool_calls":[part]}}]})
        )
    }

    fn first() -> Value {
        json!({"id":"call_17","index":0,"type":"function","function":{
          "name":"run_automation","arguments":r#"{"instruction":"打开时钟","background":false}"#}})
    }

    #[test]
    fn fragmented_tool_is_assembled_without_rendering_or_executing_it() {
        let mut d = Decoder::default();
        assert_eq!(
            d.push(&line(json!({"id":"call_17","index":0,"type":"function",
          "function":{"name":"run_","arguments":"{\"instruction\":\"打开"}}))),
            Event::Skip
        );
        d.push(&line(json!({"index":0,"function":{"name":"automation","arguments":"时钟\",\"background\":true}"}})));
        d.push(r#"data: {"choices":[{"delta":{},"finish_reason":"tool_calls"}]}"#);
        d.push(r#"data: {"choices":[],"usage":{"total_tokens":42}}"#);
        let result = d.finish(Some(&Catalog::default()));
        assert!(result.received && !result.invalid_handoff);
        let call =
            crate::delegation::Delegation::from_call(result.calls.into_iter().next().unwrap().call)
                .unwrap();
        assert_eq!(call.id, "call_17");
        assert_eq!(call.instruction, "打开时钟");
        assert!(call.background);
    }

    #[test]
    fn fragmented_lookup_preserves_only_the_explicit_application_and_selected_display() {
        for bg in [false, true] {
            let mut d = Decoder::default();
            let mut first = first();
            first["function"]["arguments"] =
                json!(r#"{"instruction":"打开美团查看推荐","inspect_"#);
            d.push(&line(first));
            let suffix = format!("app\":\"美团\",\"background\":{bg}}}");
            d.push(&line(json!({"index":0,"function":{"arguments":suffix}})));
            d.push(r#"data: {"choices":[{"delta":{},"finish_reason":"tool_calls"}]}"#);
            let result = d.finish(Some(&Catalog::default()));
            assert!(!result.invalid_handoff && !result.retry_tools);
            let task = crate::delegation::Delegation::from_call(
                result.calls.into_iter().next().unwrap().call,
            )
            .unwrap();
            assert_eq!(task.inspect_app.as_deref(), Some("美团"));
            assert_eq!(task.background, bg);
        }
    }

    #[test]
    fn malformed_truncated_disabled_or_duplicate_calls_are_never_dispatchable() {
        let valid = line(first());
        let done = "data: [DONE]";
        let parallel = json!({"choices":[{"delta":{"tool_calls":[first(),first()]}}]}).to_string();
        for lines in [
            vec![&valid[..]],
            vec![&valid, &valid, done],
            vec![&parallel, done],
            vec![&valid, "data: {", done],
            vec![&valid, r#"data: {"error":{"message":"broken"}}"#, done],
            vec![
                &valid,
                r#"data: {"choices":[{"finish_reason":"length"}]}"#,
                done,
            ],
            vec![
                &valid,
                r#"data: {"choices":[{"finish_reason":"stop"}]}"#,
                done,
            ],
        ] {
            let mut d = Decoder::default();
            for line in lines {
                d.push(line);
            }
            let end = d.finish(Some(&Catalog::default()));
            assert!(end.invalid_handoff && end.calls.is_empty());
        }
        let mut d = Decoder::default();
        d.push(&valid);
        d.push(done);
        assert!(d.finish(None).calls.is_empty());
        for (key, value) in [
            ("index", json!(1)),
            ("id", json!("")),
            ("type", json!("custom")),
        ] {
            let mut part = first();
            part[key] = value;
            let mut d = Decoder::default();
            d.push(&line(part));
            d.push(done);
            assert!(d.finish(Some(&Catalog::default())).invalid_handoff);
        }
    }

    #[test]
    fn only_complete_invalid_tool_turns_are_recoverable() {
        let catalog = Catalog::default();
        for calls in [json!([]), json!([{"id":"x"}]), json!([first(), first()])] {
            let mut d = Decoder::default();
            d.push(
                &json!({"choices":[{"message":{"tool_calls":calls},"finish_reason":"tool_calls"}]})
                    .to_string(),
            );
            let result = d.finish(Some(&catalog));
            assert!(result.received && result.invalid_handoff && result.retry_tools);
            assert!(result.calls.is_empty());
        }
        let blocked = line(first()).replace("run_automation", "shizuku_query");
        for failure in ["refusal", "length", "content_filter", "stop"] {
            let mut d = Decoder::default();
            d.push(&blocked);
            d.push(&json!({"choices":[{"finish_reason":failure}]}).to_string());
            d.push("data: [DONE]");
            assert!(!d.finish(Some(&catalog)).retry_tools);
        }
        let mut d = Decoder::default();
        d.push(&blocked);
        assert!(!d.finish(Some(&catalog)).retry_tools);
        let mut d = Decoder::default();
        d.push(&blocked);
        d.push("data: [DONE]");
        assert!(!d.finish(None).retry_tools);
        let mut d = Decoder::default();
        d.push(&blocked);
        d.push("data: [DONE]");
        assert!(d.finish(Some(&catalog)).retry_tools);
    }

    #[test]
    fn arguments_are_strict_and_cannot_grant_permissions() {
        for args in [
            r#"{"instruction":"打开","background":true,"confirm":true}"#,
            r#"{"instruction":"打开","background":true,"background":false}"#,
            r#"{"instruction":"打开","background":"true"}"#,
            r#"{"instruction":""}"#,
            r#"{"instruction":"   ","background":true}"#,
            r#"{"instruction":"[[AUTO_EXECUTE:应用]]","background":true}"#,
        ] {
            let mut part = first();
            part["function"]["arguments"] = json!(args);
            let mut d = Decoder::default();
            d.push(&line(part));
            d.push("data: [DONE]");
            assert!(d.finish(Some(&Catalog::default())).invalid_handoff);
        }
        let mut d = Decoder::default();
        d.push(&line(first()).replace("run_automation", "tap"));
        d.push("data: [DONE]");
        assert!(d.finish(Some(&Catalog::default())).invalid_handoff);
    }

    #[test]
    fn accepts_complete_json_and_never_interprets_example_text() {
        let mut d = Decoder::default();
        d.push(&json!({"choices":[{"message":{"role":"assistant","tool_calls":[first()]},"finish_reason":"tool_calls"}]}).to_string());
        assert_eq!(
            d.finish(Some(&Catalog::default())).calls[0].call.id,
            "call_17"
        );
        let mut d = Decoder::default();
        d.push(&json!({"choices":[{"delta":{"content":line(first())}}]}).to_string());
        d.push("data: [DONE]");
        assert!(d.finish(Some(&Catalog::default())).calls.is_empty());
    }

    #[test]
    fn parallel_calls_use_index_not_arrival_order_and_fail_atomically() {
        let mut d = Decoder::default();
        d.push(&line(json!({"index":1,"id":"clock","type":"function","function":{"name":"get_","arguments":"{"}})));
        d.push(&line(first()));
        d.push(&line(
            json!({"index":1,"function":{"name":"time","arguments":"}"}}),
        ));
        d.push("data: [DONE]");
        let reply = d.finish(Some(&Catalog::default()));
        assert_eq!(reply.calls.len(), 2);
        assert_eq!(reply.calls[0].call.id, "call_17");
        assert_eq!(reply.calls[1].call.id, "clock");
        for bad in ["bogus", "shizuku_query", "web_search", "fetch_webpage"] {
            let mut d = Decoder::default();
            d.push(&line(first()));
            d.push(&line(json!({"index":1,"id":"two","type":"function","function":{"name":bad,"arguments":"{}"}})));
            d.push("data: [DONE]");
            let reply = d.finish(Some(&Catalog::default()));
            assert!(reply.calls.is_empty() && reply.invalid_handoff);
        }
    }

    #[test]
    fn array_of_complete_calls_without_indices_works_but_no_duplicate_ids() {
        for second in ["two", "call_17"] {
            let mut d = Decoder::default();
            let mut another = first();
            another.as_object_mut().unwrap().remove("index");
            another["id"] = json!(second);
            d.push(&json!({"choices":[{"message":{"tool_calls":[first(),another]},"finish_reason":"tool_calls"}]}).to_string());
            let result = d.finish(Some(&Catalog::default()));
            assert_eq!(result.calls.len(), if second == "two" { 2 } else { 0 });
        }
    }
}
