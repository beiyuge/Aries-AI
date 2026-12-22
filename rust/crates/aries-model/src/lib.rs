//! Wire boundary for one complete assistant turn. No free-form model response,
//! reasoning block or screen label is interpreted as a device command.
pub mod adapter;
mod catalog;
pub mod completion;
mod conversation;
pub mod delegation;
pub mod local;
pub mod main_tools;
pub mod main_turn;
pub mod provider;
pub mod registry;
pub mod route;
pub mod stream;
mod swipe;
pub mod web;

pub use catalog::{Report, Scope, StepIntent, ToolError};
pub use conversation::{Conversation, Receipt};
pub use swipe::unbound_scroll;

use serde::{
    Deserialize, Deserializer,
    de::{MapAccess, Visitor},
};
use serde_json::{Map, Value, json};

#[derive(Debug, Clone, serde::Serialize, Deserialize)]
pub struct Call {
    pub id: String,
    pub name: String,
    pub arguments: Map<String, Value>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct TextCall {
    name: String,
    #[serde(deserialize_with = "arguments")]
    arguments: Map<String, Value>,
}

#[derive(Deserialize)]
struct Arguments(#[serde(deserialize_with = "arguments")] Map<String, Value>);

fn arguments<'de, D: Deserializer<'de>>(d: D) -> Result<Map<String, Value>, D::Error> {
    struct Fields;
    impl<'de> Visitor<'de> for Fields {
        type Value = Map<String, Value>;
        fn expecting(&self, fmt: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
            fmt.write_str("an argument object with unique keys")
        }
        fn visit_map<A: MapAccess<'de>>(self, mut map: A) -> Result<Self::Value, A::Error> {
            let mut args = Map::new();
            while let Some((key, value)) = map.next_entry::<String, Value>()? {
                if args.insert(key, value).is_some() {
                    return Err(serde::de::Error::custom("duplicate tool argument"));
                }
            }
            Ok(args)
        }
    }
    d.deserialize_map(Fields)
}

/// Bound the amount of work and evidence in one turn, including text adapters.
pub const MAX_CALLS: usize = 8;

#[derive(Deserialize)]
#[serde(untagged)]
enum TextTurn {
    One(TextCall),
    Several(Vec<TextCall>),
}

impl Call {
    pub fn decode(message: &Value, sequence: u32) -> Result<Self, &'static str> {
        let mut calls = Self::decode_turn(message, sequence)?;
        if calls.len() != 1 {
            return Err("此处只允许调用一个工具");
        }
        Ok(calls.remove(0))
    }

    pub fn decode_turn(message: &Value, sequence: u32) -> Result<Vec<Self>, &'static str> {
        if message.get("role").is_some_and(|v| v != "assistant") {
            return Err("模型返回的工具角色无效");
        }
        let calls = if let Some(raw) = message.get("tool_calls") {
            let calls = raw.as_array().ok_or("模型工具列表无效")?;
            if calls.len() > MAX_CALLS {
                return Err("一次读取过多，请分批读取");
            }
            calls
                .iter()
                .map(Self::native)
                .collect::<Result<Vec<_>, _>>()?
        } else {
            // Only the explicit text adapter supplies content without tool_calls.
            let text = message["content"]
                .as_str()
                .filter(|s| s.len() <= 65536)
                .ok_or("缺少工具请求")?
                .trim();
            let answer = if let Some(rest) = text.strip_prefix("<think>") {
                rest.split_once("</think>")
                    .ok_or("模型未给出工具选择")?
                    .1
                    .trim()
            } else {
                text
            };
            let calls = match serde_json::from_str::<TextTurn>(answer)
                .map_err(|_| "文本模型未返回有效的 JSON 工具请求")?
            {
                TextTurn::One(call) => vec![call],
                TextTurn::Several(calls) => calls,
            };
            calls
                .into_iter()
                .enumerate()
                .map(|(i, call)| Self {
                    id: format!("local_{}", sequence.saturating_add(i as u32)),
                    name: call.name,
                    arguments: call.arguments,
                })
                .collect()
        };
        if calls.is_empty() {
            return Err("未选中任何工具");
        }
        if calls.len() > MAX_CALLS {
            return Err("一次读取过多，请分批读取");
        }
        for call in &calls {
            if call.name.is_empty()
                || call.name.len() > 64
                || !call
                    .name
                    .bytes()
                    .all(|c| c.is_ascii_lowercase() || c == b'_' || c.is_ascii_digit())
            {
                return Err("无效工具名称");
            }
        }
        Ok(calls)
    }

    fn native(call: &Value) -> Result<Self, &'static str> {
        if call["type"] != "function" {
            return Err("仅支持函数工具");
        }
        let id = call["id"]
            .as_str()
            .filter(|s| !s.is_empty() && s.len() <= 160 && s.bytes().all(|c| c.is_ascii_graphic()))
            .ok_or("模型未提供有效的工具调用 ID")?;
        let function = &call["function"];
        let name = function["name"].as_str().ok_or("缺少工具名称")?;
        let arguments = match &function["arguments"] {
            Value::String(s) if s.len() <= 65536 => {
                serde_json::from_str::<Arguments>(s)
                    .map_err(|_| "工具参数不是有效的 JSON 对象")?
                    .0
            }
            Value::Object(args)
                if args.len() <= 32 && function["arguments"].to_string().len() <= 65536 =>
            {
                args.clone()
            }
            _ => return Err("模型工具参数缺失或超长"),
        };
        Ok(Self {
            id: id.into(),
            name: name.into(),
            arguments,
        })
    }

    pub fn wire(&self) -> Value {
        json!({"id":self.id,"type":"function","function":{"name":self.name,"arguments":Value::Object(self.arguments.clone()).to_string()}})
    }
}
