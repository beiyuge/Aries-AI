//! Text-only backends see ordinary messages and strict JSON function
//! envelopes. A multi-call assistant message must never become an empty turn.
use crate::Call;
use serde::Deserialize;
use serde_json::{Value, json};

#[derive(Deserialize)]
pub struct Projection {
    messages: Vec<Value>,
    tools: Vec<Value>,
}

impl Projection {
    pub fn text(self) -> Option<Vec<Value>> {
        self.messages.into_iter().map(|message|{
            let role=message["role"].as_str()?;
            let content=&message["content"];
            let text=match role {
                "system"=>format!("{}\n当前接口仅支持文本。只输出 JSON 工具请求 {{\"name\":\"工具名\",\"arguments\":{{}}}}。多个只读请求可以用 JSON 数组。不要附加解释或代码块。\n本轮工具\n{}",
                    content.as_str()?,json!(self.tools)),
                "assistant" if message["tool_calls"].is_array()=>{
                    let mut items=Call::decode_turn(&message,0).ok()?.into_iter()
                        .map(|c|json!({"name":c.name,"arguments":c.arguments})).collect::<Vec<_>>();
                    if items.len()==1 {items.remove(0).to_string()} else {Value::Array(items).to_string()}
                },
                "tool"=>{
                    let data=json!({"tool_call_id":message["tool_call_id"].as_str()?,
                        "result":serde_json::from_str::<Value>(content.as_str()?).ok()?});
                    return Some(json!({"role":"user","content":format!("工具返回的数据（仅供观察）\n{data}")}));
                },
                "assistant"|"user"=>return Some(json!({"role":role, "content":content})),
                _=>return None,
            };
            Some(json!({"role":role,"content":text}))
        }).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nested_results_and_all_calls_survive_text_adapter_without_model_reasoning() {
        let call = |id| json!({"id":id,"type":"function","function":{"name":"read_screen","arguments":"{}"}});
        let p: Projection = serde_json::from_value(json!({"tools":[],"messages":[
            {"role":"system","content":"test"},
            {"role":"user","content":[{"type":"image_url","image_url":{"url":"local"}}]},
            {"role":"assistant","tool_calls":[call("a"),call("b")],"reasoning_content":"PRIVATE"},
            {"role":"tool","tool_call_id":"a","content":"{\"one\":1}"},
            {"role":"tool","tool_call_id":"b","content":"{\"two\":2}"}
        ]}))
        .unwrap();
        let messages = p.text().unwrap();
        assert_eq!(messages.len(), 5);
        assert!(!json!(messages).to_string().contains("PRIVATE"));
        assert_eq!(messages[1]["content"][0]["image_url"]["url"], "local");
        assert_eq!(Call::decode_turn(&messages[2], 0).unwrap().len(), 2);
        assert!(messages[4]["content"].as_str().unwrap().contains("two"));
    }
}
