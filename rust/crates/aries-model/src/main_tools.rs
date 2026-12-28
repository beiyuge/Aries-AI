//! Tools offered by the main conversation. The model can supply arguments,
//! never request endpoints, shell text, display privileges or new tools.
use crate::{
    Call, MAX_CALLS,
    delegation::{self, Delegation},
};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use std::collections::HashSet;

#[derive(Serialize, Deserialize, Debug, Clone, Default)]
pub struct Catalog {
    pub web: bool,
    pub shizuku: bool,
    pub search: Option<Search>,
}

#[derive(Serialize, Deserialize, Debug, Clone)]
#[serde(rename_all = "snake_case")]
pub enum Search {
    Zhipu,
    OpenAi(String),
    DashScope(String),
}

impl Search {
    pub fn supported(host: &str, model: &str) -> Option<Self> {
        let id = model.to_ascii_lowercase();
        match host {
            "open.bigmodel.cn" => Some(Self::Zhipu),
            "api.openai.com"
                if ["gpt-4.1", "gpt-4o", "gpt-5", "o3", "o4-mini"]
                    .iter()
                    .any(|s| id.starts_with(s))
                    && ![
                        "nano",
                        "audio",
                        "realtime",
                        "image",
                        "search-preview",
                        "codex",
                    ]
                    .iter()
                    .any(|s| id.contains(s)) =>
            {
                Some(Self::OpenAi(model.into()))
            }
            "dashscope.aliyuncs.com" | "dashscope-intl.aliyuncs.com" if id.starts_with("qwen") => {
                Some(Self::DashScope(model.into()))
            }
            _ => None,
        }
    }
    fn request(&self, query: &str) -> Value {
        match self {
            Self::Zhipu => json!({"path":"/api/paas/v4/web_search","body":{
                "search_engine":"search_std","search_query":query,"count":5
            }}),
            Self::OpenAi(model) => json!({"path":"/v1/responses","body":{
                "model":model,"tools":[{"type":"web_search"}],"tool_choice":"required",
                "input":query,"include":["web_search_call.action.sources"],"store":false
            }}),
            Self::DashScope(model) => json!({"path":"/compatible-mode/v1/chat/completions","body":{
                "model":model,"messages":[{"role":"user","content":query}],
                "enable_search":true, "search_options":{"forced_search":true,"enable_source":true},"stream":false
            }}),
        }
    }
}

fn tool(name: &str, description: &str, properties: Value, required: &[&str]) -> Value {
    json!({"type":"function","function":{"name":name,"description":description,
        "parameters":{"type":"object","properties":properties,"required":required,"additionalProperties":false}}})
}

const SYSTEM: &[(&str, &[&str])] = &[
    ("display_size", &["wm", "size"]),
    ("display_density", &["wm", "density"]),
    (
        "brightness",
        &["settings", "get", "system", "screen_brightness"],
    ),
    ("battery", &["dumpsys", "battery"]),
    ("android_version", &["getprop", "ro.build.version.release"]),
    ("sdk", &["getprop", "ro.build.version.sdk"]),
];

#[derive(Serialize, Debug)]
pub struct Invocation {
    #[serde(flatten)]
    pub call: Call,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub io: Option<Value>,
}

fn text<'a>(call: &'a Call, key: &str, max: usize) -> Option<&'a str> {
    let value = call.arguments.get(key)?.as_str()?;
    (call.arguments.len() == 1
        && !value.trim().is_empty()
        && value.len() <= max
        && !value.chars().any(char::is_control))
    .then_some(value)
}

impl Catalog {
    pub fn schemas(&self) -> Vec<Value> {
        let mut out = vec![
            delegation::tool(),
            tool(
                "get_time",
                "读取当前日期、时间、星期和时区。默认手机时区，可用 IANA 时区名。",
                json!({"timezone":{"type":"string","description":"例如 Asia/Shanghai"}}),
                &[],
            ),
        ];
        if self.web {
            out.push(tool("fetch_webpage","读取公开 HTTPS 网页的正文。只传用户给出的链接或公开搜索结果，不传登录信息或个人数据。",
                json!({"url":{"type":"string","maxLength":2048}}),&["url"]));
            if self.search.is_some() {
                out.push(tool(
                    "web_search",
                    "通过当前模型提供商联网搜索公开信息。用简短关键词，回答标注来源。",
                    json!({"query":{"type":"string","maxLength":256}}),
                    &["query"],
                ));
            }
        }
        if self.shizuku {
            out.push(tool("shizuku_query","完全档下通过已授权的 Shizuku 查询手机显示、电池或 Android 版本。需要操作手机时交给自动化。",
                json!({"item":{"type":"string","enum":SYSTEM.iter().map(|entry|entry.0).collect::<Vec<_>>()}}),&["item"]));
        }
        out
    }

    /// Checks every call against the *offered* capabilities before the first
    /// read or device delegation. Wire order, not fragment arrival, is used.
    pub fn plan(&self, calls: Vec<Call>) -> Option<Vec<Invocation>> {
        if !(1..=MAX_CALLS).contains(&calls.len()) {
            return None;
        }
        let mut ids = HashSet::new();
        calls
            .into_iter()
            .map(|mut call| {
                if !ids.insert(call.id.clone()) {
                    return None;
                }
                let io = match call.name.as_str() {
                    "run_automation" => {
                        let task = Delegation::from_call(call.clone())?;
                        call.arguments
                            .insert("instruction".into(), json!(task.instruction));
                        None
                    }
                    "get_time" => {
                        if !call.arguments.is_empty() {
                            text(&call, "timezone", 100)?;
                        }
                        None
                    }
                    "fetch_webpage" if self.web => {
                        let url = text(&call, "url", 2048)?;
                        if !url.starts_with("https://") {
                            return None;
                        }
                        None
                    }
                    "web_search" if self.web => {
                        let query = text(&call, "query", 1024)?;
                        if query.chars().count() > 256 {
                            return None;
                        }
                        Some(self.search.as_ref()?.request(query))
                    }
                    "shizuku_query" if self.shizuku => {
                        let item = text(&call, "item", 40)?;
                        let (_, args) = SYSTEM.iter().find(|entry| entry.0 == item)?;
                        Some(json!({"args":args}))
                    }
                    _ => return None,
                };
                Some(Invocation { call, io })
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn call(name: &str, args: Value) -> Call {
        Call {
            id: name.into(),
            name: name.into(),
            arguments: args.as_object().unwrap().clone(),
        }
    }

    #[test]
    fn only_authorized_system_queries_produce_fixed_arguments() {
        let catalog = Catalog {
            shizuku: true,
            ..Catalog::default()
        };
        for (item, args) in SYSTEM {
            let query = call("shizuku_query", json!({"item":item}));
            assert!(Catalog::default().plan(vec![query.clone()]).is_none());
            let plan = catalog.plan(vec![query]).unwrap();
            assert_eq!(plan[0].io, Some(json!({"args":args})));
        }
        for invalid in [
            json!({"item":"sdk","args":["id"]}),
            json!({"item":"sdk; id"}),
            json!({"shell":"id"}),
            json!({}),
        ] {
            let group = vec![call("get_time", json!({})), call("shizuku_query", invalid)];
            assert!(catalog.plan(group).is_none());
        }
    }

    #[test]
    fn search_uses_only_the_current_providers_supported_request() {
        for (host, model, path) in [
            ("api.openai.com", "gpt-5-mini", "/v1/responses"),
            ("open.bigmodel.cn", "glm-5", "/api/paas/v4/web_search"),
            (
                "dashscope.aliyuncs.com",
                "qwen-plus",
                "/compatible-mode/v1/chat/completions",
            ),
            (
                "dashscope-intl.aliyuncs.com",
                "qwen3",
                "/compatible-mode/v1/chat/completions",
            ),
        ] {
            let mut catalog = Catalog {
                web: true,
                shizuku: false,
                search: Search::supported(host, model),
            };
            let search = call("web_search", json!({"query":"例子"}));
            let plan = catalog.plan(vec![search.clone()]).unwrap();
            let io = plan[0].io.as_ref().unwrap();
            assert_eq!(io["path"], path);
            assert!(io["body"].to_string().contains("例子"));
            assert!(!io.to_string().contains("Authorization"));
            catalog.web = false;
            assert!(catalog.plan(vec![search]).is_none());
        }
        for (host, model) in [
            ("api.openai.com.example", "gpt-5"),
            ("api.openai.com", "gpt-5-nano"),
            ("api.deepseek.com", "deepseek-v4-pro"),
            ("custom.org", "glm-5"),
            ("dashscope.aliyuncs.com", "other"),
        ] {
            assert!(Search::supported(host, model).is_none());
        }
    }
}
