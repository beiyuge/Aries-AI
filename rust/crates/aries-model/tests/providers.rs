use aries_core::ReasoningEffort;
use aries_model::provider::Profile;
use serde_json::{Value, json};

fn plan(profile: &Value) -> Option<Value> {
    let config: Profile = serde_json::from_value(profile.clone()).unwrap();
    Some(serde_json::to_value(config.plan()?).unwrap())
}

fn setup(host: &str, model: &str, effort: &str) -> Value {
    json!({
        "host": host, "model": model, "effort": effort,
        "temperature": 0, "topP": 0.85, "frequencyPenalty": 0.2, "maxTokens": 4096,
    })
}

#[test]
fn transport_defaults_are_owned_by_the_provider_plan() {
    let mut input = json!({"model":"test","host":"example.org","effort":"default"});
    let child = plan(&input).unwrap()["fields"].take();
    assert_eq!(child["temperature"], 0.0);
    assert_eq!(child["max_tokens"], 4096);
    assert_eq!(child["top_p"], 0.85);
    assert_eq!(child["frequency_penalty"], 0.2);
    input["stream"] = json!(true);
    let parent = plan(&input).unwrap()["fields"].take();
    assert!(parent.get("temperature").is_none());
    assert_eq!(parent["max_tokens"], 4096);
    input["temperature"] = json!(0.7);
    assert_eq!(plan(&input).unwrap()["fields"]["temperature"], 0.7);
    input["host"] = json!("api.deepseek.com");
    let thinking = plan(&input).unwrap()["fields"].take();
    for key in ["temperature", "top_p", "frequency_penalty"] {
        assert!(thinking.get(key).is_none());
    }
}

#[test]
fn effort_has_a_single_task_timeout() {
    for (effort, budget) in [
        ("default", 45),
        ("none", 45),
        ("minimal", 45),
        ("low", 60),
        ("medium", 90),
        ("high", 150),
        ("xhigh", 180),
        ("max", 240),
        ("ultra", 300),
    ] {
        let parsed: ReasoningEffort = serde_json::from_value(json!(effort)).unwrap();
        assert_eq!(parsed.timeout_ms(), budget * 1000);
    }
    assert!(serde_json::from_value::<ReasoningEffort>(json!("unbounded")).is_err());
}

#[test]
fn native_and_toggle_providers_get_distinct_options() {
    for host in [
        "open.bigmodel.cn",
        "api.z.ai",
        "api.deepseek.com",
        "dashscope.aliyuncs.com",
    ] {
        let p = plan(&setup(host, "glm-4.6v-flash", "medium")).unwrap();
        let qwen = host.starts_with("dashscope");
        let key = if qwen { "enable_thinking" } else { "thinking" };
        assert_eq!(
            p["reasoning"],
            if host == "api.deepseek.com" {
                "effort"
            } else {
                "toggle"
            }
        );
        assert_eq!(p["preserveReasoning"], host == "api.deepseek.com");
        assert!(p["fields"]["temperature"].is_null());
        assert_eq!(
            p["fields"][key],
            if qwen {
                json!(true)
            } else {
                json!({"type":"enabled"})
            }
        );
        let off = plan(&setup(host, "model", "none")).unwrap();
        assert_eq!(
            off["fields"][key],
            if qwen {
                json!(false)
            } else {
                json!({"type":"disabled"})
            }
        );
        let default = plan(&setup(host, "model", "default")).unwrap();
        assert!(default["fields"][key].is_null());
        assert_eq!(default["reasoning"], "default");
    }
    let p = plan(&setup("api.deepseek.com.example", "gpt-5", "high")).unwrap();
    assert_eq!(p["reasoning"], "effort");
    assert_eq!(p["preserveReasoning"], false);
    assert_eq!(p["fields"]["reasoning_effort"], "high");
    assert_eq!(p["fields"]["max_completion_tokens"], 4096);
    assert!(p["fields"]["temperature"].is_null());
    assert!(p["fields"]["max_tokens"].is_null());
    let legacy = plan(&setup("api.deepseek.com", "autoglm-phone", "high")).unwrap();
    assert_eq!(legacy["text"], true);
    assert_eq!(legacy["reasoning"], "unsupported");
    assert_eq!(legacy["preserveReasoning"], false);
}

#[test]
fn home_streams_share_reasoning_options_but_never_request_tools() {
    for (host, key) in [
        ("api.deepseek.com", "thinking"),
        ("dashscope.aliyuncs.com", "enable_thinking"),
        ("example.org", "reasoning_effort"),
    ] {
        let mut profile = setup(host, "chat", "high");
        profile["stream"] = json!(true);
        let stream = plan(&profile).unwrap();
        assert_eq!(stream["fields"]["stream"], true);
        assert!(!stream["fields"][key].is_null());
        assert_eq!(stream["preserveReasoning"], false);
        for field in ["tools", "tool_choice", "parallel_tool_calls"] {
            assert!(stream["fields"].get(field).is_none());
        }
        profile["rejection"] = json!({"status":400,"body":"unsupported tools"});
        assert!(plan(&profile).is_none());
        profile["rejection"] = json!({"status":422,"body":format!("unsupported {key}")});
        let fallback = plan(&profile).unwrap();
        assert!(fallback["fields"].get(key).is_none());
        assert_eq!(fallback["fields"]["stream"], true);
        profile["disabled"] = fallback["disabled"].clone();
        assert!(plan(&profile).is_none());
    }
}

#[test]
fn negotiation_only_removes_sent_options_and_cannot_loop() {
    let mut p = setup("example.org", "chat", "low");
    for (body, field) in [
        (
            json!({"detail":[{"loc":["body","parallel_tool_calls"],"type":"extra_forbidden"}]}),
            "parallel_tool_calls",
        ),
        (
            json!({"error":{"message":"tool_choice is unsupported when tools are supplied"}}),
            "tool_choice",
        ),
        (
            json!({"error":{"param":"reasoning_effort","code":"invalid_value"}}),
            "reasoning_effort",
        ),
        (json!({"error":{"message":"不支持参数 tools"}}), "tools"),
    ] {
        p["rejection"] = json!({"status":422, "body":body.to_string()});
        let next = plan(&p).unwrap();
        assert!(next["fields"][field].is_null());
        assert_eq!(next["text"], field == "tools");
        p["disabled"] = next["disabled"].clone();
        assert!(plan(&p).is_none());
    }
    assert_eq!(
        plan(&setup("example.org", "chat", "low")).unwrap()["text"],
        false
    );
}

#[test]
fn nested_errors_and_malformed_or_non_client_replies_are_never_retried() {
    let mut p = setup("example.org", "chat", "default");
    for (status, body) in [
        (403, "unsupported tools"),
        (500, "unsupported tools"),
        (400, "unsupported tools[0].function"),
        (400, "unsupported tools.parameters"),
        (400, "unsupported tools_schema"),
        (400, "unsupported toolset"),
        (400, "unsupported reasoning_effort"),
        (400, "invalid tools format"),
        (
            422,
            r#"{"detail":[{"loc":["body","tools",0],"type":"extra_forbidden"}]}"#,
        ),
        (
            422,
            r#"{"error":{"message":"Unsupported schema for tools","param":"tools"}}"#,
        ),
        (400, r#"{"input":"tool_choice is unsupported"#),
        (
            400,
            r#"{"error":{"param":"content","message":"tools not supported"}}"#,
        ),
    ] {
        p["rejection"] = json!({"status":status, "body":body});
        assert!(plan(&p).is_none(), "{status} {body}");
    }
    for body in [
        "tools are not supported",
        "Unsupported parameter: 'tools'",
        "不支持 tools",
        "tools 参数不支持",
    ] {
        p["rejection"] = json!({"status":400, "body":body});
        assert_eq!(plan(&p).unwrap()["text"], true, "{body}");
    }
}

#[test]
fn seven_levels_reach_both_chat_and_device_plans() {
    for level in ["minimal", "low", "medium", "high", "xhigh", "max", "ultra"] {
        for stream in [true, false] {
            let mut request = setup("model.example", "reasoner", level);
            request["stream"] = json!(stream);
            request["delegate"] = json!(stream);
            let wire = plan(&request).unwrap();
            assert_eq!(wire["fields"]["reasoning_effort"], level);
            assert_eq!(wire["reasoning"], "effort");
        }
    }
}

#[test]
fn deepseek_keeps_the_requested_alias_and_negotiates_each_field_independently() {
    for effort in ["minimal", "low", "medium", "high", "xhigh", "max", "ultra"] {
        for stream in [false, true] {
            let mut request = setup("api.deepseek.com", "deepseek-v4-pro", effort);
            request["stream"] = json!(stream);
            request["delegate"] = json!(stream);
            let p = plan(&request).unwrap();
            assert_eq!(p["fields"]["thinking"]["type"], "enabled");
            assert_eq!(p["fields"]["reasoning_effort"], effort);
            assert_eq!(p["preserveReasoning"], true);
            for key in ["temperature", "top_p", "frequency_penalty"] {
                assert!(p["fields"].get(key).is_none());
            }
            for key in ["thinking", "reasoning_effort"] {
                request["rejection"] = json!({"status":400,"body":json!({"error":{"param":key,"code":"unsupported_parameter"}}).to_string()});
                let next = plan(&request).unwrap();
                assert!(next["fields"].get(key).is_none());
                assert_eq!(
                    next["reasoning"],
                    if key == "thinking" {
                        "effort"
                    } else {
                        "toggle"
                    }
                );
            }
        }
    }
}

#[test]
fn only_the_reviewer_uses_a_short_single_decision_profile() {
    let mut p = setup("api.deepseek.com", "deepseek-flash", "ultra");
    let ordinary = plan(&p).unwrap();
    assert_eq!(ordinary["fields"]["reasoning_effort"], "ultra");
    assert_eq!(ordinary["preserveReasoning"], true);
    p["review"] = json!(true);
    let r = plan(&p).unwrap();
    let f = &r["fields"];
    assert_eq!(f["thinking"]["type"], "disabled");
    assert_eq!(f["tool_choice"], "required");
    assert_eq!(f["max_tokens"], 1024);
    assert_eq!(r["preserveReasoning"], false);
    assert!(f.get("reasoning_effort").is_none() && f.get("parallel_tool_calls").is_none());
    p["rejection"] = json!({"status":400, "body":"tool_choice is not supported"});
    let retry = plan(&p).unwrap();
    assert!(retry["fields"].get("tool_choice").is_none());
    assert_eq!(retry["fields"]["thinking"]["type"], "disabled");
    p["rejection"] = Value::Null;
    p["host"] = json!("custom.test");
    let generic = plan(&p).unwrap();
    for key in [
        "temperature",
        "top_p",
        "frequency_penalty",
        "thinking",
        "reasoning_effort",
    ] {
        assert!(generic["fields"].get(key).is_none());
    }
    for key in ["stream", "web", "delegate", "shizuku"] {
        p[key] = json!(true);
        assert!(plan(&p).is_none());
        p[key] = json!(false);
    }
}
