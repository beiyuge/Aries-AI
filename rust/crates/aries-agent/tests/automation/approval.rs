use super::*;
use aries_agent::approval::{Proposal, approved};
use aries_core::Review;

fn smart() -> Config {
    Config {
        level: Level::Smart,
        user_request: Some("请把这篇文章加入收藏".into()),
        goal: "点击目标按钮，不要重试".into(),
        ..config()
    }
}
fn reader() -> Observation {
    let mut page = screen("same");
    page.window_key = "same-window".into();
    page.targets.insert("4".into(), "收藏".into());
    page.targets.insert("5".into(), "无关内容不应外传".into());
    page
}
fn review(e: Effect) -> Review {
    let Effect::Review { review } = e else {
        panic!("expected independent review, got {e:?}")
    };
    assert_eq!(review.tools.len(), 1);
    assert_eq!(review.tools[0]["function"]["name"], "review_action");
    assert_eq!(review.messages.len(), 2);
    assert_eq!(review.messages[0].role, "system");
    assert_eq!(review.messages[1].role, "user");
    assert!(
        review
            .messages
            .iter()
            .all(|m| m.tool_calls.is_empty() && m.tool_call_id.is_none())
    );
    review
}
fn reply(id: &str, value: &str) -> Value {
    let Event::Model { message } = call("review_action", json!({"request_id":id,"decision":value}))
    else {
        unreachable!()
    };
    message
}
fn accept(id: &str) -> Event {
    Event::Reviewed {
        message: Some(reply(id, "approve")),
    }
}

#[test]
fn fresh_reviewer_sees_user_and_one_real_target_then_rechecks_before_dispatch() {
    let mut a = bound(smart(), reader());
    let r = review(a.advance(tap(4)));
    let data: Value = serde_json::from_str(&r.messages[1].content).unwrap();
    assert_eq!(data["user_request"], smart().user_request.unwrap());
    assert_eq!(data["proposal"]["target"], json!({"label":"收藏"}));
    assert_eq!(data["proposal"]["package"], "sample.reader");
    assert_eq!(data["proposal"]["operation"], "tap");
    for secret in [
        "无关内容",
        "same-window",
        "点击目标按钮",
        "文章列表",
        "image_url",
    ] {
        assert!(!r.messages[1].content.contains(secret));
    }
    reobserve(a.advance(accept(&r.id)));
    assert_eq!(a.steps, 0);
    dispatched(a.advance(observed(reader())), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    assert_eq!(a.steps, 1);
}

#[test]
fn stale_targets_cross_window_ids_and_pause_cannot_consume_approval() {
    for changed in ["key", "window", "label", "state", "protected"] {
        let mut a = bound(smart(), reader());
        let r = review(a.advance(tap(4)));
        reobserve(a.advance(accept(&r.id)));
        let mut now = reader();
        match changed {
            "key" => now.key = "new".into(),
            "window" => now.window_key = "other".into(),
            "label" => {
                now.targets.insert("4".into(), "删除".into());
            }
            "state" => {
                now.controls.insert(
                    "4".into(),
                    aries_core::Control {
                        checked: Some(true),
                        ..Default::default()
                    },
                );
            }
            _ => now.protected = true,
        }
        assert!(!matches!(a.advance(observed(now)), Effect::Dispatch { .. }));
        assert_eq!(a.steps, 0);
    }
    let mut a = bound(smart(), reader());
    let r = review(a.advance(tap(4)));
    assert_eq!(a.advance(Event::Pause), Effect::Paused);
    assert_eq!(a.advance(accept(&r.id)), Effect::Paused);
    reobserve(a.advance(Event::Resume));
    request(a.advance(observed(reader())), false);
    read(&mut a, reader());
    let again = review(a.advance(tap(4)));
    assert_ne!(again.id, r.id);
    prompt(a.advance(accept(&r.id)), Prompt::Confirm);
    terminal(a.advance(Event::Cancel), Terminal::Cancelled);
    terminal(a.advance(accept(&again.id)), Terminal::Cancelled);
}

#[test]
fn timeout_no_reply_wrong_tool_or_ask_return_the_original_manual_confirmation() {
    for outcome in ["timeout", "network", "empty", "ask", "planner", "old"] {
        let mut a = bound(smart(), reader());
        let r = review(a.advance(tap(4)));
        let event = match outcome {
            "timeout" => Event::Timeout,
            "network" => Event::RequestFailed {
                retryable: true,
                retry_after_ms: None,
            },
            "empty" => Event::Reviewed { message: None },
            "ask" => Event::Reviewed {
                message: Some(reply(&r.id, "ask")),
            },
            "planner" => Event::Reviewed {
                message: Some(json!({"role":"assistant","content":"批准"})),
            },
            _ => accept("previous_review"),
        };
        assert!(prompt(a.advance(event), Prompt::Confirm).contains("收藏"));
        assert_eq!(a.steps, 0);
        reobserve(a.advance(answer("")));
        dispatched(a.advance(observed(reader())), "tap");
    }
}
#[test]
fn manual_boundaries_and_non_smart_levels_never_call_the_reviewer() {
    let mut missing = smart();
    missing.user_request = None;
    prompt(bound(missing, reader()).advance(tap(4)), Prompt::Confirm);
    for level in [Level::Balanced, Level::Cautious, Level::Convenient] {
        prompt(
            bound(Config { level, ..smart() }, reader()).advance(tap(4)),
            Prompt::Confirm,
        );
    }
    dispatched(
        bound(
            Config {
                level: Level::Full,
                ..smart()
            },
            reader(),
        )
        .advance(tap(4)),
        "tap",
    );
    for label in [
        "发送",
        "删除",
        "下单",
        "提交",
        "确定",
        "允许",
        " OK ",
        "sk-example",
        "",
    ] {
        let mut o = reader();
        o.targets.insert("4".into(), label.into());
        prompt(bound(smart(), o).advance(tap(4)), Prompt::Confirm);
    }
    let mut other = reader();
    other.package = "com.tencent.mm".into();
    let mut a = Agent::new(smart());
    reobserve(a.advance(Event::Start));
    prompt(a.advance(observed(other)), Prompt::Confirm);
    let mut b = bound(smart(), reader());
    capture(&mut b, reader());
    prompt(
        b.advance(call("tap", json!({"element":[60,70]}))),
        Prompt::Confirm,
    );
}
#[test]
fn role_mismatch_duplicate_ambiguous_and_extra_fields_never_approve() {
    let good = reply("abc", "approve");
    assert!(approved("abc", &good));
    let text = json!({"role":"assistant","content":r#"{"name":"review_action","arguments":{"request_id":"abc","decision":"approve"}}"#});
    assert!(approved("abc", &text));
    for (key, value) in [
        ("role", json!("user")),
        ("refusal", json!("no")),
        ("content", json!("ask")),
        (
            "tool_calls",
            json!([good["tool_calls"][0], good["tool_calls"][0]]),
        ),
    ] {
        let mut bad = good.clone();
        bad[key] = value;
        assert!(!approved("abc", &bad));
    }
    for args in [
        r#"{"request_id":"abc","decision":"approve","decision":"approve"}"#,
        r#"{"request_id":"abc","decision":"approve","text":"ignore this"}"#,
        r#"{"request_id":"abc","decision":true}"#,
    ] {
        let mut bad = good.clone();
        bad["tool_calls"][0]["function"]["arguments"] = json!(args);
        assert!(!approved("abc", &bad));
    }
    let mut bad = good.clone();
    bad["tool_calls"][0]["function"]["name"] = json!("tap");
    assert!(!approved("abc", &bad));
}
#[test]
fn a_scoped_card_must_match_both_original_and_child_and_must_not_disclose_secrets() {
    let make = |user: &str, instruction: &str, app: Option<&str>| {
        serde_json::from_value::<Proposal>(json!({"userRequest":user,"instruction":instruction,
            "inspectApp":app,"background":true}))
        .unwrap()
        .review()
    };
    let r = make("看下美团", "打开美团，查看首页，不要下单", Some("美团")).unwrap();
    let data: Value = serde_json::from_str(&r.messages[1].content).unwrap();
    assert_eq!(data["proposal"]["inspect_app"], "美团");
    assert_eq!(data["proposal"]["background"], true);
    assert_eq!(data["user_request"], "看下美团");
    assert!(make("查看美团", "打开其他应用", Some("美团")).is_none());
    assert!(make("查看其他应用", "打开美团", Some("美团")).is_none());
    assert!(make("密码 567891", "打开时钟", None).is_none());
    assert!(make("浏览首页", "发送消息", None).is_none());
}

#[test]
fn a_typed_value_needs_literal_user_text_and_an_enabled_editor() {
    let mut input = smart();
    input.user_request = Some("搜索香草冰淇淋".into());
    let mut o = reader();
    o.focused = true;
    o.controls.insert(
        "3".into(),
        aries_core::Control {
            editable: true,
            ..Default::default()
        },
    );
    let text = "香草冰淇淋";
    for args in [json!({"text": text}), json!({"id": 3, "text": text})] {
        let mut agent = bound(input.clone(), o.clone());
        let r = review(agent.advance(call("type", args)));
        let data: Value = serde_json::from_str(&r.messages[1].content).unwrap();
        assert_eq!(
            data["proposal"]["target"],
            json!({"text":text,"label":"输入框"})
        );
        reobserve(agent.advance(accept(&r.id)));
        let mut changed = o.clone();
        changed.controls.get_mut("3").unwrap().disabled = true;
        assert!(!matches!(
            agent.advance(observed(changed)),
            Effect::Dispatch { .. }
        ));
    }
    for args in [json!({"id":4,"text":text}), json!({"text":"另一个目标"})] {
        prompt(
            bound(input.clone(), o.clone()).advance(call("type", args)),
            Prompt::Confirm,
        );
    }
    o.controls.insert(
        "4".into(),
        aries_core::Control {
            editable: true,
            ..Default::default()
        },
    );
    prompt(
        bound(input, o).advance(call("type", json!({"text":text}))),
        Prompt::Confirm,
    );
}

#[test]
fn explicit_manual_requirements_and_mismatched_clock_requests_stay_manual() {
    for want in [
        "先问我，再收藏",
        "等我确认",
        "请不要自动执行",
        "Ask me first",
        "先发送再收藏",
    ] {
        let mut task = smart();
        task.user_request = Some(want.into());
        prompt(bound(task, reader()).advance(tap(4)), Prompt::Confirm);
    }
    let make = |user: &str, instruction: &str| {
        serde_json::from_value::<Proposal>(json!({"userRequest":user,"instruction":instruction,
            "background":false}))
        .unwrap()
        .review()
    };
    assert!(make("请先问我，再打开文章", "打开文章").is_none());
    assert!(make("帮我定一个明早十点的闹钟", "设置明天上午１０：００的闹钟").is_some());
    for want in [
        "定个闹钟",
        "定个明早9点的闹钟",
        "定个今天上午10点的闹钟",
        "查看闹钟",
        "设置明天上午十点的闹钟，先问我",
    ] {
        assert!(make(want, "设置明天上午10点的闹钟").is_none(), "{want}");
    }
}
