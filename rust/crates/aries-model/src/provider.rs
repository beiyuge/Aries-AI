//! Stateless negotiation for a streaming reply or a task's chat/completions endpoint.
//! The caller retains only the returned disabled set. There are no credentials,
//! messages, screenshots or provider reasoning continuations in a profile.
use aries_core::ReasoningEffort;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Number, Value, json};
use std::collections::BTreeSet;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Profile {
    host: String,
    model: String,
    effort: ReasoningEffort,
    #[serde(default)]
    stream: bool,
    /// A short, isolated decision with one tool and no reasoning continuation.
    #[serde(default)]
    review: bool,
    /// Only a tool-enabled main-agent turn can delegate device work.
    #[serde(default)]
    delegate: bool,
    #[serde(default)]
    web: bool,
    #[serde(default)]
    shizuku: bool,
    max_tokens: Option<u32>,
    temperature: Option<Number>,
    top_p: Option<Number>,
    frequency_penalty: Option<Number>,
    #[serde(default)]
    disabled: BTreeSet<String>,
    rejection: Option<Rejection>,
}

#[derive(Deserialize)]
struct Rejection {
    status: u16,
    body: String,
}

#[derive(Serialize, Debug, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
enum Support {
    Default,
    Unsupported,
    Toggle,
    Effort,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Plan {
    fields: Map<String, Value>,
    disabled: BTreeSet<String>,
    text: bool,
    reasoning: Support,
    preserve_reasoning: bool,
    main_tools: Option<crate::main_tools::Catalog>,
}

impl Profile {
    fn glm(&self) -> bool {
        matches!(self.host.as_str(), "open.bigmodel.cn" | "api.z.ai")
    }

    fn reasoning_key(&self) -> &'static str {
        if self.glm() || self.host == "api.deepseek.com" {
            "thinking"
        } else if self.host.ends_with(".aliyuncs.com") && self.host.contains("dashscope") {
            "enable_thinking"
        } else {
            "reasoning_effort"
        }
    }

    fn build(&self) -> Plan {
        let key = self.reasoning_key();
        let model = self.model.to_ascii_lowercase();
        let phone = model == "autoglm-phone";
        let openai = ["gpt-5", "o1", "o3", "o4"]
            .iter()
            .any(|prefix| model.starts_with(prefix));
        let text = (self.stream && !self.delegate) || phone || self.disabled.contains("tools");
        let mut fields = Map::new();
        fields.insert("model".into(), json!(self.model));
        fields.insert("stream".into(), Value::Bool(self.stream));
        let main_tools = (!text && self.stream).then(|| crate::main_tools::Catalog {
            web: self.web,
            shizuku: self.shizuku,
            search: self
                .web
                .then(|| crate::main_tools::Search::supported(&self.host, &self.model))
                .flatten(),
        });
        if let Some(catalog) = &main_tools {
            fields.insert("tools".into(), json!(catalog.schemas()));
        }
        if !text && !self.glm() {
            for (name, value) in [
                (
                    "tool_choice",
                    json!(if self.stream { "auto" } else { "required" }),
                ),
                ("parallel_tool_calls", json!(true)),
            ] {
                if !self.disabled.contains(name) && !(self.review && name == "parallel_tool_calls")
                {
                    fields.insert(name.into(), value);
                }
            }
        }
        let reasoning = if self.effort == ReasoningEffort::Default {
            Support::Default
        } else if self.host == "api.deepseek.com" && !phone {
            // Chat Completions accepts all seven aliases. Never send
            // sampling controls alongside a thinking request.
            let enabled = self.effort != ReasoningEffort::None;
            if !self.disabled.contains("thinking") {
                fields.insert(
                    "thinking".into(),
                    json!({"type":if enabled{"enabled"}else{"disabled"}}),
                );
            }
            if enabled && !self.disabled.contains("reasoning_effort") {
                fields.insert("reasoning_effort".into(), json!(self.effort));
                Support::Effort
            } else if self.disabled.contains("thinking") {
                Support::Unsupported
            } else if enabled {
                Support::Toggle
            } else {
                Support::Effort
            }
        } else if phone || self.disabled.contains(key) {
            Support::Unsupported
        } else {
            let enabled = self.effort != ReasoningEffort::None;
            let value = match key {
                "thinking" => json!({"type": if enabled { "enabled" } else { "disabled" }}),
                "enable_thinking" => json!(enabled),
                _ => json!(self.effort),
            };
            fields.insert(key.into(), value);
            if key == "reasoning_effort" || !enabled {
                Support::Effort
            } else {
                Support::Toggle
            }
        };
        let limit_key = if openai {
            "max_completion_tokens"
        } else {
            "max_tokens"
        };
        let limit = self.max_tokens.unwrap_or(4096);
        fields.insert(
            limit_key.into(),
            json!(if self.review { limit.min(1024) } else { limit }),
        );
        if !self.review
            && !openai
            && !self.glm()
            && self.host != "api.deepseek.com"
            && matches!(reasoning, Support::Default | Support::Unsupported)
        {
            if let Some(temperature) = &self.temperature {
                fields.insert("temperature".into(), json!(temperature));
            } else if !self.stream {
                fields.insert("temperature".into(), json!(0.0));
            }
            for (key, value, default) in [
                ("top_p", &self.top_p, 0.85),
                ("frequency_penalty", &self.frequency_penalty, 0.2),
            ] {
                fields.insert(
                    key.into(),
                    value.as_ref().map_or_else(|| json!(default), |v| json!(v)),
                );
            }
        }
        Plan {
            fields,
            main_tools,
            disabled: self.disabled.clone(),
            text,
            reasoning,
            preserve_reasoning: !text
                && self.host == "api.deepseek.com"
                && self.effort != ReasoningEffort::None,
        }
    }

    /// A retry must strictly shrink the set of sent optional fields. Repeated
    /// and unrelated errors are terminal for this request, even in Full mode.
    pub fn plan(mut self) -> Option<Plan> {
        if self.review {
            if self.stream || self.delegate || self.web || self.shizuku {
                return None;
            }
            // Independent of the user's planning effort. The one-shot reviewer
            // must fit its own 30 s deadline, including provider negotiation.
            self.effort = match self.reasoning_key() {
                "thinking" | "enable_thinking" => ReasoningEffort::None,
                _ if self.host == "api.openai.com"
                    && ["gpt-5", "o1", "o3", "o4"]
                        .iter()
                        .any(|prefix| self.model.to_ascii_lowercase().starts_with(prefix)) =>
                {
                    ReasoningEffort::Low
                }
                _ => ReasoningEffort::Default,
            };
        }
        let previous = self.build();
        let Some(error) = self.rejection.take() else {
            return Some(previous);
        };
        if !matches!(error.status, 400 | 422) || error.body.len() > 65536 {
            return None;
        }
        let options = [
            "tools",
            "tool_choice",
            "parallel_tool_calls",
            self.reasoning_key(),
            "reasoning_effort",
        ];
        for name in rejected(&error.body, &options) {
            if previous.fields.contains_key(name) || (name == "tools" && !previous.text) {
                self.disabled.insert(name.into());
            }
        }
        (self.disabled != previous.disabled).then(|| self.build())
    }
}

fn rejected<'a>(body: &str, keys: &[&'a str]) -> Vec<&'a str> {
    let root = serde_json::from_str::<Value>(body).ok();
    if root.is_none() && body.trim_start().starts_with(['{', '[']) {
        return vec![]; // A truncated diagnostic may echo the original request.
    }
    let error = root
        .as_ref()
        .map(|v| v.get("error").filter(|e| e.is_object()).unwrap_or(v));
    if let Some(items) = error.and_then(|e| e["detail"].as_array()) {
        return items
            .iter()
            .filter_map(|e| {
                let name = match e["loc"].as_array()?.as_slice() {
                    [name] => name,
                    [parent, name] if parent == "body" => name,
                    _ => return None,
                };
                let key = keys.iter().copied().find(|&k| k == name)?;
                match e["type"].as_str()? {
                    "extra_forbidden" | "value_error.extra" => Some(key),
                    "literal_error" if key != "tools" => Some(key),
                    _ => None,
                }
            })
            .collect();
    }
    let field = |key: &str| error.and_then(|e| e[key].as_str());
    let message = match error {
        None => body,
        Some(_) => field("message")
            .or_else(|| field("detail"))
            .or_else(|| field("error"))
            .unwrap_or_default(),
    }
    .to_lowercase();
    let code = field("code").unwrap_or_default();
    let param = field("param").filter(|p| !p.trim().is_empty());
    if let Some(p) = param {
        let Some(key) = keys.iter().copied().find(|&k| k == p) else {
            return vec![];
        };
        if matches!(code, "unsupported_parameter" | "unknown_parameter")
            || (key != "tools"
                && (code == "invalid_value" || unsupported(&message) || unsupported(code)))
        {
            return vec![key];
        }
    }
    if !(unsupported(code) || unsupported(&message)) {
        return vec![];
    }
    // "tool_choice is unsupported when tools are supplied" rejects only tool_choice.
    let optional: Vec<_> = keys
        .iter()
        .copied()
        .filter(|&name| {
            name != "tools"
                && message
                    .split(|ch: char| !ch.is_ascii_alphanumeric() && ch != '_')
                    .any(|part| part == name)
        })
        .collect();
    if !optional.is_empty() {
        return optional;
    }
    if rejects_tools(&message) {
        vec!["tools"]
    } else {
        vec![]
    }
}

fn unsupported(text: &str) -> bool {
    [
        "unsupported",
        "not supported",
        "does not support",
        "doesn't support",
        "not allowed",
        "not permitted",
        "unknown field",
        "unknown argument",
        "unknown parameter",
        "unknown_parameter",
        "unrecognized",
        "unexpected keyword argument",
        "extra_forbidden",
        "only support",
        "must be set to",
        "supported values",
        "不支持",
        "未知参数",
        "不允许",
        "仅支持",
        "只支持",
    ]
    .iter()
    .any(|part| text.contains(part))
}

/// Only a rejection of the top-level option permits text mode. A bad schema
/// at tools[0].function or a mention of a tool in another error is insufficient.
fn rejects_tools(message: &str) -> bool {
    let trim = |c: char| c.is_whitespace() || matches!(c, ':' | '\'' | '"');
    message.match_indices("tools").any(|(index, _)| {
        let before = &message[..index];
        let after = &message[index + 5..];
        let word = |c: char| c.is_ascii_alphanumeric() || c == '_';
        if before.ends_with(word)
            || before.ends_with('.')
            || after.starts_with(word)
            || after.starts_with('[')
            || after.strip_prefix('.').is_some_and(|s| s.starts_with(word))
        {
            return false;
        }
        let left = before.trim_end_matches(trim);
        let left = ["parameter", "field", "argument", "参数"]
            .iter()
            .find_map(|part| left.strip_suffix(part))
            .unwrap_or(left)
            .trim_end_matches(trim);
        let right = after.trim_start_matches(trim);
        let right = ["is ", "are ", "参数"]
            .iter()
            .find_map(|part| right.strip_prefix(part))
            .unwrap_or(right)
            .trim_start_matches(trim);
        [
            "unsupported",
            "does not support",
            "doesn't support",
            "unknown",
            "unrecognized",
            "unexpected keyword",
            "不支持",
            "未知参数",
        ]
        .iter()
        .any(|part| left.ends_with(part))
            || [
                "not supported",
                "unsupported",
                "not allowed",
                "not permitted",
                "不支持",
            ]
            .iter()
            .any(|part| right.starts_with(part))
    })
}

/// Never surface a gateway's raw answer or echoed credential to the UI.
pub fn probe_ok(raw: &str) -> bool {
    let Ok(v) = serde_json::from_str::<Value>(raw) else {
        return false;
    };
    let message = &v["choices"][0]["message"];
    v["error"].is_null()
        && message.is_object()
        && (message["content"].is_string()
            || message["content"].is_array()
            || message["reasoning_content"].is_string())
        && (message["role"].is_null() || message["role"] == "assistant")
}

#[cfg(test)]
mod tests {
    #[test]
    fn validate_probes_without_echoing_server_text() {
        for raw in [
            r#"{"choices":[{"message":{"role":"assistant","content":"OK"}}]}"#,
            r#"{"choices":[{"message":{"content":null,"reasoning_content":"ok"}}]}"#,
        ] {
            assert!(super::probe_ok(raw));
        }
        for raw in [
            "<html/>",
            r#"{"choices":[{}]}"#,
            r#"{"error":{},"choices":[{"message":{"content":"ok"}}]}"#,
        ] {
            assert!(!super::probe_ok(raw));
        }
    }
}
