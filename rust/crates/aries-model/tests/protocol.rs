use aries_core::{Config, Observation};
use aries_model::{Call, Conversation, Receipt, Scope, route};
use serde_json::{Value, json};

fn message(id: &str, name: &str, args: Value) -> Value {
    json!({"role":"assistant","tool_calls":[{"type":"function","id":id,
        "function":{"name":name,"arguments":args.to_string()}}]})
}
fn decode(name: &str, args: Value) -> Call {
    Call::decode(&message("c", name, args), 1).unwrap()
}

#[test]
fn only_one_function_may_cross_the_wire() {
    let good = message("a", "tap", json!({"id":3}));
    let call = &good["tool_calls"][0];
    for bad in [
        json!({"role":"user","tool_calls":[call]}),
        json!({"tool_calls":[call,call]}),
        json!({"tool_calls":[],"content":"{\"name\":\"back\",\"arguments\":{}}"}),
        json!({"tool_calls":[{"id":"ok","type":"other","function":call["function"]}]}),
        json!({"tool_calls":[{"type":"function","function":call["function"]}]}),
        message("", "tap", json!({"id":1})),
        message("id\ninjection", "tap", json!({"id":1})),
        message("a", "tap", json!([{"id":1}])),
        message("a", "", json!({})),
    ] {
        assert!(Call::decode(&bad, 0).is_err(), "{bad}");
    }
    for args in ["{\"id\":1,\"id\":2}", "{\"id\":1} {}", "[]", "null", "{"] {
        let mut bad = good.clone();
        bad["tool_calls"][0]["function"]["arguments"] = json!(args);
        assert!(Call::decode(&bad, 0).is_err());
    }
}

#[test]
fn text_compatibility_requires_a_complete_json_envelope() {
    for text in [
        "do(action=tap,id=1)",
        "finish(message=ok)",
        "<think>{}</think>",
        r#"{"name":"tap","arguments":{"id":1,"id":2}}"#,
        r#"{"name":"back","arguments":{},"id":"a"}"#,
        r#"{"name":"back","arguments":{}} {}"#,
        r#"执行 {"name":"home","arguments":{}}"#,
    ] {
        assert!(Call::decode(&json!({"content":text}), 5).is_err(), "{text}");
    }
    let call = Call::decode(&json!({"content":r#"<think>ignored</think>{"name":"type","arguments":{"text":"a,()=\"b\"\n🍎"}}"#}),5).unwrap();
    assert_eq!(call.id, "local_5");
    assert_eq!(
        Scope::Surface.action(&call).unwrap().field("text"),
        "a,()=\"b\"\n🍎"
    );
}

#[test]
fn schema_and_validator_share_one_allowlist_per_phase() {
    for scope in [Scope::Route, Scope::Start, Scope::Surface, Scope::Picker] {
        let schemas = scope.schemas();
        let mut names = std::collections::HashSet::new();
        for s in &schemas {
            assert_eq!(s["type"], "function");
            let f = &s["function"];
            assert!(names.insert(f["name"].as_str().unwrap()));
            assert_eq!(f["parameters"]["additionalProperties"], false);
            assert!(f["parameters"]["properties"].is_object());
        }
        for name in [
            "save_alarm",
            "adjust_time",
            "call_api",
            "shell",
            "fetch",
            "http_get",
            "http_post",
            "download",
            "ping",
            "get_ip",
            "dns_lookup",
            "read_file",
            "write_file",
            "delete",
            "list_dir",
            "create_dir",
            "exists",
            "copy",
            "move",
            "file_info",
            "compress",
            "get_installed_apps",
            "launch_app",
            "press_key",
            "click_element",
            "get_ui_tree",
            "screenshot",
        ] {
            assert!(!names.contains(name));
            assert!(scope.action(&decode(name, json!({}))).is_err());
        }
        assert_eq!(names.contains("select_display"), scope == Scope::Route);
        for op in [
            "read_screen",
            "tap",
            "set_time",
            "swipe",
            "scroll",
            "scroll_to",
        ] {
            assert_eq!(names.contains(op), scope != Scope::Route);
        }
    }
}

#[test]
fn rejects_extra_selectors_ranges_and_wrong_types_before_dispatch() {
    for (name, args) in [
        ("tap", json!({})),
        ("tap", json!({"id":"1"})),
        ("tap", json!({"id":1,"element":[1,2]})),
        ("tap", json!({"id":1,"background":true})),
        ("tap", json!({"element":[1,1001]})),
        ("swipe", json!({"start":[1,2]})),
        (
            "swipe",
            json!({"direction":"down","start":[1,2],"end":[3,4]}),
        ),
        ("swipe", json!({"start":[-1,2],"end":[3,4]})),
        ("swipe", json!({"direction":"up","duration_ms":5001})),
        ("scroll_to", json!({"position":10,"text":"no"})),
        ("scroll_to", json!({"position":0})),
        ("wait", json!({"duration_ms":"3s"})),
        ("wait", json!({"duration_ms":0})),
        ("get_page_info", json!({"url":"https://invalid.invalid"})),
        ("note", json!({"text":"x".repeat(513)})),
    ] {
        assert!(
            Scope::Surface.action(&decode(name, args.clone())).is_err(),
            "{name}: {args}"
        );
    }
}

#[test]
fn direction_and_precise_gesture_remain_distinct() {
    let act = |name, args| Scope::Surface.action(&decode(name, args)).unwrap();
    let finger = act("swipe", json!({"direction":"up"}));
    let page = aries_model::unbound_scroll(act("scroll", json!({"direction":"down"}))).unwrap();
    assert_eq!(finger, page);
    assert_eq!(finger.field("start"), "500,760");
    let custom = act(
        "swipe",
        json!({"start":[800,425],"end":[100,344],"duration_ms":300}),
    );
    assert_eq!(custom.field("end"), "100,344");
    assert_eq!(custom.field("duration"), "300");
    assert_eq!(
        act("wait", json!({"duration_ms":20})).field("duration"),
        "20"
    );
}

#[test]
fn route_requires_a_boolean_and_cannot_consume_a_device_action() {
    for background in [true, false] {
        let route = route::select(&decode(
            "select_display",
            json!({"background":background,"app":"阅读器"}),
        ))
        .unwrap();
        assert_eq!(route.background, background);
        assert_eq!(route.app.as_deref(), Some("阅读器"));
    }
    for args in [
        json!({}),
        json!({"background":"true"}),
        json!({"background":false,"id":1}),
    ] {
        assert!(route::select(&decode("select_display", args)).is_err());
    }
    assert!(route::select(&decode("tap", json!({"id":1}))).is_err());
}

#[test]
fn history_keeps_atomic_pairs_but_discards_old_data_and_reasoning() {
    let mut c = Conversation::default();
    let cfg = Config::default();
    let o = Observation {
        package: "reader".into(),
        key: "private frame".into(),
        text: "private tree".into(),
        ..Default::default()
    };
    for i in 0..10 {
        let mut msg = message(&format!("c{i}"), "read_screen", json!({}));
        msg["reasoning_content"] = json!("private reasoning");
        msg["content"] = json!("untrusted prose");
        c.begin(&msg).unwrap();
        assert!(c.begin(&msg).is_err());
        c.complete(
            Receipt::ok("screen", "ok").data(json!({"body":format!("page-{i}")})),
            2,
        );
        c.note(&format!("memo-{i}"));
    }
    let history = c.messages(&cfg, &o, "ok");
    assert_eq!(history.len(), 6);
    for (i, pair) in history[2..].as_chunks::<2>().0.iter().enumerate() {
        assert_eq!(pair[0].role, "assistant");
        assert_eq!(pair[1].role, "tool");
        let id = format!("c{}", i + 8);
        assert_eq!(pair[0].tool_calls[0]["id"], id);
        assert_eq!(pair[1].tool_call_id.as_ref(), Some(&id));
    }
    let text = serde_json::to_string(&history).unwrap();
    for private in ["private", "untrusted prose", "page-8", "memo-1"] {
        assert!(!text.contains(private));
    }
    assert!(text.contains("page-9") && text.contains("memo-2"));
    assert!(
        c.begin(&message("c0", "home", json!({}))).is_err(),
        "old ID replayed after eviction"
    );
}

#[test]
fn zero_history_still_delivers_the_latest_receipt() {
    let mut c = Conversation::default();
    for id in ["a", "b"] {
        c.begin(&message(id, "note", json!({"text":"v"}))).unwrap();
        c.complete(Receipt::ok("ok", "noted"), 0);
    }
    let out = c.messages(&Config::default(), &Observation::default(), "");
    assert_eq!(out.len(), 4);
    assert_eq!(out[3].tool_call_id.as_deref(), Some("b"));
}

#[test]
fn each_prompt_names_only_tools_present_in_its_schema() {
    for (o, examples, excluded) in [
        (
            Observation::default(),
            vec!["launch", "interact"],
            vec!["select_display"],
        ),
        (
            Observation {
                host: true,
                package: "private-host".into(),
                ..Default::default()
            },
            vec!["launch"],
            vec!["private-host", "select_display"],
        ),
        (
            Observation {
                protected: true,
                package: "private-host".into(),
                ..Default::default()
            },
            vec!["launch"],
            vec!["private-host", "select_display"],
        ),
        (
            Observation {
                package: "reader".into(),
                ..Default::default()
            },
            vec!["read_screen", "observe_image"],
            vec!["select_display"],
        ),
    ] {
        let messages = Conversation::default().messages(&Config::default(), &o, "");
        let current: Value = serde_json::from_str(&messages[1].content).unwrap();
        let names: Vec<_> = Scope::for_screen(&o)
            .schemas()
            .into_iter()
            .map(|s| s["function"]["name"].clone())
            .collect();
        assert_eq!(current["available_tools"], json!(names));
        for hint in examples {
            assert!(messages[0].content.contains(hint));
            assert!(names.contains(&json!(hint)));
        }
        for name in excluded {
            assert!(!serde_json::to_string(&messages).unwrap().contains(name));
        }
    }
}

#[test]
fn retired_or_unregistered_tools_do_not_poison_the_next_request_or_release_ids() {
    let o = Observation {
        package: "reader".into(),
        ..Default::default()
    };
    let mut c = Conversation::default();
    for name in ["select_display", "invented_tool"] {
        let msg = message(name, name, json!({"text":"private-arguments"}));
        c.begin(&msg).unwrap();
        c.complete(Receipt::error("scope", "try again"), 10);
        let out = c.messages(&Config::default(), &o, "");
        assert_eq!(out.len(), 2);
        let wire = serde_json::to_string(&out).unwrap();
        assert!(!wire.contains(name) && !wire.contains("private-arguments"));
        let current: Value = serde_json::from_str(&out[1].content).unwrap();
        assert_eq!(current["previous_result"]["code"], "scope");
        assert!(c.begin(&msg).is_err());
    }
    c.begin(&message("new", "read_screen", json!({}))).unwrap();
    c.complete(Receipt::ok("screen", "ok"), 10);
    let out = c.messages(&Config::default(), &o, "");
    assert_eq!(out.len(), 4);
    assert_eq!(out[3].tool_call_id.as_deref(), Some("new"));
    assert!(!out[1].content.contains("previous_result"));
}

#[test]
fn an_unavailable_tool_cannot_resurface_when_its_scope_returns() {
    let config = Config::default();
    let start = Observation::default();
    let page = Observation {
        package: "reader".into(),
        ..Default::default()
    };
    let mut c = Conversation::default();
    let msg = message("declined", "type", json!({"text": "private-query"}));
    let call = c.begin(&msg).unwrap();
    let error = Scope::Start.action(call).unwrap_err();
    assert_eq!(error.code, "no_surface");
    c.complete(Receipt::error(error.code, error.reason), 10);
    for screen in [&start, &start, &page] {
        let out = c.messages(&config, screen, "");
        assert_eq!(out.len(), 2);
        let current: Value = serde_json::from_str(&out[1].content).unwrap();
        assert_eq!(current["previous_result"]["code"], "no_surface");
        assert!(!out[1].content.contains("private-query"));
    }
    c.begin(&message("valid", "read_screen", json!({})))
        .unwrap();
    c.complete(Receipt::ok("screen", "read"), 10);
    let out = c.messages(&config, &page, "");
    assert_eq!(out.len(), 4);
    assert!(!out[1].content.contains("previous_result"));
    assert!(c.begin(&msg).is_err());
}

#[test]
fn admission_and_prompt_share_one_scope_and_invalid_arguments_never_reenter_history() {
    let mut c = Conversation::default();
    let msg = message("invalid", "launch", json!({"url":"private-value"}));
    let error = Scope::Start.action(c.begin(&msg).unwrap()).unwrap_err();
    assert_eq!(error.code, "invalid_arguments");
    c.complete(Receipt::error(error.code, error.reason), 10);
    let out = c.messages(&Config::default(), &Observation::default(), "");
    assert_eq!(out.len(), 2);
    assert!(out[1].content.contains("invalid_arguments"));
    assert!(!out[1].content.contains("private-value"));
    assert!(c.begin(&msg).is_err());
    for scope in [Scope::Start, Scope::Picker, Scope::Surface] {
        for (name, code) in [
            ("invented", "unknown_tool"),
            ("select_display", "display_locked"),
        ] {
            let error = scope.action(&decode(name, json!({}))).unwrap_err();
            assert_eq!(error.code, code);
        }
    }
}

#[test]
fn step_intents_are_smart_only_and_never_become_android_arguments() {
    use aries_core::Level;
    use aries_model::StepIntent;
    let base = Scope::Surface;
    let schemas = base.schemas_for(Level::Smart);
    let intents = |name: &str| {
        schemas
            .iter()
            .find(|v| v["function"]["name"] == name)
            .unwrap()["function"]["parameters"]["properties"]["intent"]
            .clone()
    };
    assert_eq!(
        intents("type")["enum"],
        json!(["search", "edit", "commit", "send", "credential"])
    );
    assert!(
        intents("tap")["enum"]
            .as_array()
            .unwrap()
            .contains(&json!("inspect"))
    );
    assert!(intents("read_screen").is_null());
    let tap = decode("tap", json!({"id":8,"intent":"inspect"}));
    assert_eq!(tap.step_intent(), Some(StepIntent::Inspect));
    assert!(base.action(&tap).is_err());
    assert_eq!(
        base.action_for(&tap, Level::Smart).unwrap(),
        base.action(&decode("tap", json!({"id":8}))).unwrap()
    );
    for (name, args) in [
        ("tap", json!({"id":8,"intent":"approve"})),
        ("tap", json!({"id":8,"intent":{"inspect":null}})),
        ("tap", json!({"id":8,"tapKey":"guessed"})),
        (
            "tap",
            json!({"id":8,"intent":"navigate","decision":"approve"}),
        ),
        ("type", json!({"text":"query","intent":"inspect"})),
        ("read_screen", json!({"intent":"inspect"})),
        ("swipe", json!({"direction":"left","intent":"focus"})),
    ] {
        assert!(base.action_for(&decode(name, args), Level::Smart).is_err());
    }
    for level in [
        Level::Balanced,
        Level::Convenient,
        Level::Cautious,
        Level::Full,
    ] {
        assert_eq!(base.schemas_for(level), base.schemas());
    }
}

#[test]
fn all_general_tasks_keep_the_same_tool_schemas_during_handoffs() {
    use aries_core::Level;
    for level in [Level::Balanced, Level::Smart, Level::Full] {
        let surface = Scope::Surface.schemas_for(level);
        for scope in [Scope::Start, Scope::Picker] {
            assert_eq!(scope.schemas_for(level), surface);
            assert!(scope.offers("read_screen") && scope.offers("tap"));
        }
    }
    assert!(
        Scope::Start
            .action(&decode("read_screen", json!({})))
            .is_ok()
    );
    assert_eq!(
        Scope::Start
            .action(&decode("tap", json!({"id":1})))
            .unwrap_err()
            .code,
        "no_surface"
    );
    assert_eq!(
        Scope::Surface
            .action(&decode("set_time", json!({"hour":8,"minute":40})))
            .unwrap_err()
            .code,
        "clock_unavailable"
    );
    assert_eq!(
        Scope::Picker
            .action(&decode("scroll", json!({"direction":"up"})))
            .unwrap_err()
            .code,
        "picker_scope"
    );
    for scope in [Scope::Inspect, Scope::Route, Scope::Report, Scope::Describe] {
        assert!(!scope.offers("tap"));
    }
}
