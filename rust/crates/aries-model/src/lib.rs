//! Wire boundary for a single function call. No free-form model response,
//! reasoning block or screen label is interpreted as a device command.
mod catalog;
mod conversation;
pub mod provider;
pub mod registry;
pub mod route;
pub mod stream;
mod swipe;

pub use catalog::{Scope, ToolError};
pub use conversation::{Conversation, Receipt};
pub use swipe::unbound_scroll;

use serde::{
    Deserialize, Deserializer,
    de::{MapAccess, Visitor},
};
use serde_json::{Map, Value, json};

#[derive(Debug, Clone)]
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

impl Call {
    pub fn decode(message: &Value, sequence: u32) -> Result<Self, &'static str> {
        if message.get("role").is_some_and(|v| v != "assistant") {
            return Err("模型返回的工具角色无效");
        }
        let call = if let Some(raw) = message.get("tool_calls") {
            let calls = raw.as_array().ok_or("模型工具列表无效")?;
            let [call] = calls.as_slice() else {
                return Err(if calls.is_empty() {
                    "模型未调用工具，请检查模型是否支持工具调用"
                } else {
                    "模型一次请求了多个工具，未执行并行操作"
                });
            };
            if call["type"] != "function" {
                return Err("仅支持函数工具");
            }
            let id = call["id"]
                .as_str()
                .filter(|s| {
                    !s.is_empty() && s.len() <= 160 && s.bytes().all(|c| c.is_ascii_graphic())
                })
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
            Self {
                id: id.into(),
                name: name.into(),
                arguments,
            }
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
            let TextCall { name, arguments } = serde_json::from_str(answer)
                .map_err(|_| "当前文本模型未返回单个 JSON 工具请求，未执行操作")?;
            Self {
                id: format!("local_{sequence}"),
                name,
                arguments,
            }
        };
        if call.name.is_empty()
            || call.name.len() > 64
            || !call
                .name
                .bytes()
                .all(|c| c.is_ascii_lowercase() || c == b'_' || c.is_ascii_digit())
        {
            return Err("无效工具名称");
        }
        Ok(call)
    }

    pub fn wire(&self) -> Value {
        json!({"id":self.id,"type":"function","function":{"name":self.name,"arguments":Value::Object(self.arguments.clone()).to_string()}})
    }
}
