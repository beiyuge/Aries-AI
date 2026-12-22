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

fn chrome() -> Observation {
    let mut page = reader();
    page.package = "com.android.chrome".into();
    page.targets.insert("4".into(), "雷军照片".into());
    page.controls.insert(
        "4".into(),
        aries_core::Control {
            role: "图片".into(),
            clickable: true,
            long_clickable: true,
            bounds: Some([0, 0, 300, 500]),
            ..Default::default()
        },
    );
    page
}

fn search() -> Config {
    Config {
        goal: "在浏览器搜索雷军的图片".into(),
        user_request: Some("用 Chrome 搜索雷军，长按查看图片菜单".into()),
        ..smart()
    }
}

#[test]
fn long_press_is_advertised_by_its_real_tool_name_and_binds_a_fresh_device_id() {
    let o = chrome();
    let mut a = requested(search(), o.clone());
    let args = || call("long_press", json!({"id":4}));
    rejected(a.advance(args()), "read_required");
    let page = read(&mut a, o.clone());
    let image = &page["elements"][3];
    assert_eq!(image["actions"], json!(["tap", "long_press"]));
    assert!(image.get("bounds").is_none());
    let r = review(a.advance(args()));
    assert!(r.messages[1].content.contains("雷军照片"));
    reobserve(a.advance(accept(&r.id)));
    let next = a.advance(observed(o.clone()));
    let Effect::Dispatch { action, point, .. } = next else {
        panic!("{next:?}")
    };
    assert_eq!(action.field("id"), "4");
    assert_eq!(action.name, "longpress");
    assert!(point.is_none());
    let mut a = bound(search(), o.clone());
    let r = review(a.advance(args()));
    reobserve(a.advance(accept(&r.id)));
    let mut other = o.clone();
    other.controls.get_mut("4").unwrap().long_clickable = false;
    assert!(!matches!(
        a.advance(observed(other.clone())),
        Effect::Dispatch { .. }
    ));
    rejected(bound(search(), other).advance(args()), "precondition");
    for args in [json!({}), json!({"id":4,"element":[60,70]})] {
        rejected(
            bound(search(), o.clone()).advance(call("long_press", args)),
            "invalid_arguments",
        );
    }
}

#[test]
fn smart_reviews_unique_point_controls_but_not_ambiguous_or_sensitive_hits() {
    for name in ["tap", "long_press", "double_tap"] {
        let mut o = chrome();
        let mut a = requested(search(), o.clone());
        capture(&mut a, o.clone());
        let point = || call(name, json!({"element":[60,70]}));
        let r = review(a.advance(point()));
        let input = &r.messages[1].content;
        assert!(
            input.contains("雷军照片") && !input.contains("无关内容") && !input.contains("bounds")
        );
        assert_eq!(a.advance(accept(&r.id)), Effect::Observe { image: true });
        o.has_image = true;
        let dispatch = a.advance(observed(o.clone()));
        assert!(matches!(dispatch, Effect::Dispatch { point: Some(_), .. }));
        for problem in [
            "overlap", "missing", "disabled", "danger", "window", "unknown",
        ] {
            let mut bad = o.clone();
            match problem {
                "overlap" => {
                    bad.controls.insert("2".into(), o.controls["4"].clone());
                }
                "missing" => bad.controls.get_mut("4").unwrap().bounds = None,
                "disabled" => bad.controls.get_mut("4").unwrap().disabled = true,
                "window" => bad.window_key.clear(),
                "unknown" => {
                    bad.targets.insert("4".into(), String::new());
                }
                _ => {
                    bad.targets.insert("4".into(), "发送".into());
                }
            };
            let mut a = requested(search(), bad.clone());
            capture(&mut a, bad);
            prompt(a.advance(point()), Prompt::Confirm);
        }
        let mut a = requested(search(), o.clone());
        capture(&mut a, o.clone());
        let r = review(a.advance(point()));
        assert_eq!(a.advance(accept(&r.id)), Effect::Observe { image: true });
        o.controls.get_mut("4").unwrap().bounds = Some([0, 0, 2, 2]);
        assert!(!matches!(a.advance(observed(o)), Effect::Dispatch { .. }));
    }
}

#[test]
fn smart_review_identifies_the_focused_editor_and_real_horizontal_pager() {
    let mut o = chrome();
    o.focused = true;
    for id in ["2", "3"] {
        o.controls.insert(
            id.into(),
            aries_core::Control {
                editable: true,
                focused: id == "3",
                ..Default::default()
            },
        );
    }
    o.targets.insert("3".into(), "搜索或输入网址".into());
    let r = review(bound(search(), o.clone()).advance(call("type", json!({"text":"雷军"}))));
    assert!(r.messages[1].content.contains("搜索或输入网址"));
    prompt(
        bound(search(), o.clone()).advance(call("type", json!({"id":2,"text":"雷军"}))),
        Prompt::Confirm,
    );
    prompt(
        bound(search(), o.clone()).advance(call("type", json!({"text":"雷军\n"}))),
        Prompt::Confirm,
    );
    let swipe = || call("swipe", json!({"direction":"left"}));
    prompt(bound(search(), o.clone()).advance(swipe()), Prompt::Confirm);
    o.targets.insert("6".into(), "图片轮播".into());
    o.controls.insert(
        "6".into(),
        aries_core::Control {
            bounds: Some([0, 500, 1080, 1800]),
            pager: true,
            ..Default::default()
        },
    );
    let mut a = bound(search(), o.clone());
    let r = review(a.advance(swipe()));
    assert!(r.messages[1].content.contains("horizontal_pager"));
    reobserve(a.advance(accept(&r.id)));
    dispatched(a.advance(observed(o)), "swipe");
}

#[test]
fn smart_metadata_already_in_the_prompt_does_not_duplicate_consent() {
    for name in ["get_current_package", "get_page_info"] {
        let mut a = requested(search(), chrome());
        reobserve(a.advance(call(name, json!({}))));
        let r = result(a.advance(observed(chrome())), true, "metadata");
        assert_eq!(r["data"]["package"], "com.android.chrome");
        assert_eq!(a.steps, 0);
        rejected(a.advance(tap(4)), "read_required");
        for task in [
            Config {
                user_request: None,
                ..search()
            },
            Config {
                user_request: Some("先问我再搜索".into()),
                ..search()
            },
        ] {
            prompt(
                requested(task, chrome()).advance(call(name, json!({}))),
                Prompt::Confirm,
            );
        }
        let mut a = requested(search(), chrome());
        reobserve(a.advance(call(name, json!({}))));
        assert!(!matches!(
            a.advance(observed(reader())),
            Effect::Request { .. }
        ));
    }
}

fn gallery() -> (Config, Observation) {
    let mut o = reader();
    o.package = "com.miui.gallery".into();
    for (id, x, label) in [
        ("4", 0, "Screenshot_20261221_144500.jpg"),
        ("5", 360, ""),
        ("6", 720, "私人照片"),
    ] {
        o.controls.insert(
            id.into(),
            aries_core::Control {
                role: "图片".into(),
                clickable: true,
                bounds: Some([x, 270, x + 353, 624]),
                ..Default::default()
            },
        );
        o.targets.insert(id.into(), label.into());
    }
    (
        Config {
            goal: "打开相册，查看第一张照片，不要分享或删除。".into(),
            user_request: Some("打开相册，点开第一张照片".into()),
            ..smart()
        },
        o,
    )
}

#[test]
fn gallery_review_binds_actual_visible_order_without_sending_filenames() {
    let (c, o) = gallery();
    let proposal: Proposal = serde_json::from_value(json!({
        "userRequest":c.user_request, "instruction":c.goal, "background":false
    }))
    .unwrap();
    assert!(
        proposal.review().unwrap().messages[1]
            .content
            .contains("不要分享或删除")
    );
    for (id, index) in [(4, 1), (5, 2)] {
        let mut a = bound(c.clone(), o.clone());
        let r = review(a.advance(tap(id)));
        let body = &r.messages[1].content;
        let input: Value = serde_json::from_str(body).unwrap();
        assert_eq!(
            input["proposal"]["target"],
            json!({"control":"image_thumbnail",
            "visible_index":index, "visible_count":3})
        );
        assert!(
            !body.contains("20261221") && !body.contains("私人照片") && !body.contains("bounds")
        );
        if index == 1 {
            reobserve(a.advance(accept(&r.id)));
            dispatched(a.advance(observed(o.clone())), "tap");
        } else {
            prompt(
                a.advance(Event::Reviewed {
                    message: Some(reply(&r.id, "ask")),
                }),
                Prompt::Confirm,
            );
        }
    }
    let mut a = requested(c.clone(), o.clone());
    capture(&mut a, o.clone());
    review(a.advance(call("tap", json!({"element":[120,170]}))));
    for problem in [
        "ambiguous",
        "not_gallery",
        "no_window",
        "toolbar",
        "share",
        "token",
        "checked",
    ] {
        let mut bad = o.clone();
        match problem {
            "ambiguous" => {
                bad.controls.insert("5".into(), o.controls["4"].clone());
            }
            "not_gallery" => bad.package = "unknown".into(),
            "no_window" => bad.window_key.clear(),
            "toolbar" => bad.controls.get_mut("4").unwrap().bounds = Some([0, 0, 82, 82]),
            "share" => {
                bad.targets.insert("4".into(), "分享照片".into());
            }
            "token" => {
                bad.targets.insert("4".into(), "token=ABC".into());
            }
            _ => bad.controls.get_mut("4").unwrap().checked = Some(true),
        }
        prompt(bound(c.clone(), bad).advance(tap(4)), Prompt::Confirm);
    }
    let mut a = bound(c, o.clone());
    let r = review(a.advance(tap(4)));
    reobserve(a.advance(accept(&r.id)));
    let mut changed = o;
    changed.targets.insert("4".into(), "另一张照片".into());
    assert!(!matches!(
        a.advance(observed(changed)),
        Effect::Dispatch { .. }
    ));
}

#[test]
fn permission_retries_retain_screen_evidence_and_never_approve_prose() {
    for name in ["interact", "take_over", "finish"] {
        let mut a = bound(search(), chrome());
        for message in [
            "是否能点击？",
            "我 可 以 点 击 这张图片吗？",
            "是否允许我长按这张图片？",
        ] {
            let messages = request(a.advance(call(name, json!({"message":message}))), false);
            let context: Value = serde_json::from_str(&messages[1].content).unwrap();
            assert_eq!(context["previous_result"]["code"], "approval_by_tool");
            assert_eq!(messages.last().unwrap().role, "tool");
            assert!(messages.last().unwrap().content.contains("雷军照片"));
            assert!(!messages.iter().any(|m| m.content.contains(message)));
        }
        assert_eq!(a.steps, 0);
        let r = review(a.advance(call("long_press", json!({"id":4}))));
        reobserve(a.advance(accept(&r.id)));
        dispatched(a.advance(observed(chrome())), "longpress");
    }
    let mut a = requested(search(), chrome());
    capture(&mut a, chrome());
    let question = || call("interact", json!({"message":"可不可以点击这张照片？"}));
    for _ in 0..3 {
        request(a.advance(question()), true);
    }
    assert!(prompt(a.advance(question()), Prompt::TakeOver).contains("未执行"));
    assert_eq!(a.steps, 0);
    for text in [
        "请选择打开哪张照片",
        "能否提供要输入的内容？",
        "是否允许我点击删除？",
        "是否可以输入验证码？",
    ] {
        prompt(
            bound(search(), chrome()).advance(call("interact", json!({"message":text}))),
            Prompt::Input,
        );
    }
    let mut manual = search();
    manual.user_request = Some("点击之前先问我".into());
    prompt(
        bound(manual, chrome()).advance(call("interact", json!({"message":"是否允许我点击？"}))),
        Prompt::Input,
    );
}

#[test]
fn captioned_wrappers_and_a_single_empty_editor_can_be_reviewed_and_are_rebound() {
    let mut o = chrome();
    o.targets.insert("4".into(), String::new());
    o.controls.get_mut("4").unwrap().caption = Some("图片".into());
    let mut a = bound(search(), o.clone());
    let r = review(a.advance(tap(4)));
    let data: Value = serde_json::from_str(&r.messages[1].content).unwrap();
    assert_eq!(data["proposal"]["target"]["label"], "图片");
    reobserve(a.advance(accept(&r.id)));
    let mut changed = o.clone();
    changed.controls.get_mut("4").unwrap().caption = Some("删除".into());
    assert!(!matches!(
        a.advance(observed(changed.clone())),
        Effect::Dispatch { .. }
    ));
    let question = prompt(bound(search(), changed).advance(tap(4)), Prompt::Confirm);
    assert!(question.contains("删除"));
    let control = o.controls.get_mut("4").unwrap();
    control.caption = None;
    control.editable = true;
    control.role = "输入框".into();
    let r = review(bound(search(), o.clone()).advance(tap(4)));
    assert!(r.messages[1].content.contains("single_editor"));
    o.controls.insert("5".into(), o.controls["4"].clone());
    prompt(bound(search(), o).advance(tap(4)), Prompt::Confirm);
}

#[test]
fn navigation_is_reviewed_separately_from_commits_and_private_screen_consent() {
    let mut c = search();
    c.goal = "查找图片，选好之后发送".into();
    let mut o = chrome();
    o.targets.insert("4".into(), "图片".into());
    let mut a = bound(c.clone(), o.clone());
    let r = review(a.advance(tap(4)));
    reobserve(a.advance(accept(&r.id)));
    dispatched(a.advance(observed(o.clone())), "tap");
    for label in ["发送", "确认", "付款码", "删除", "雷军图片"] {
        o.targets.insert("4".into(), label.into());
        assert!(matches!(
            bound(c.clone(), o.clone()).advance(tap(4)),
            Effect::Ask { .. }
        ));
    }
    o.package = "com.tencent.mm".into();
    o.targets.insert("4".into(), "发现".into());
    c.user_request = Some("查看微信发现页".into());
    c.goal = "查看微信发现页".into();
    let mut a = Agent::new(c);
    reobserve(a.advance(Event::Start));
    assert!(prompt(a.advance(observed(o.clone())), Prompt::Confirm).contains("读取"));
    reobserve(a.advance(answer("")));
    request(a.advance(observed(o.clone())), false);
    read(&mut a, o.clone());
    let r = review(a.advance(tap(4)));
    assert!(r.messages[1].content.contains("发现"));
    assert!(!r.messages[1].content.contains("无关内容"));
}

#[test]
fn smart_separates_read_scope_from_consequential_goals_and_checks_unlabelled_editors() {
    let mut c = search();
    c.goal = "搜索后发送".into();
    let mut a = requested(c, chrome());
    reobserve(a.advance(call("get_page_info", json!({}))));
    result(a.advance(observed(chrome())), true, "metadata");
    read(&mut a, chrome());
    prompt(a.advance(tap(4)), Prompt::Confirm);
    let mut o = chrome();
    o.focused = true;
    o.targets.insert("3".into(), String::new());
    o.controls.insert(
        "3".into(),
        aries_core::Control {
            editable: true,
            focused: true,
            ..Default::default()
        },
    );
    let typed = || call("type", json!({"text":"雷军"}));
    let r = review(bound(search(), o.clone()).advance(typed()));
    assert!(r.messages[1].content.contains("focused_editor"));
    o.controls.get_mut("3").unwrap().focused = false;
    prompt(bound(search(), o).advance(typed()), Prompt::Confirm);
}

#[test]
fn gallery_swipes_distinguish_photo_viewers_from_row_actions_and_nested_pagers() {
    let (mut cfg, mut o) = gallery();
    cfg.user_request = Some("在相册左滑查看下一张照片".into());
    cfg.goal = "左滑查看下一张照片".into();
    let swipe = || call("swipe", json!({"direction":"left"}));
    o.controls.get_mut("4").unwrap().bounds = Some([0, 200, 1080, 2090]);
    let r = review(bound(cfg.clone(), o.clone()).advance(swipe()));
    assert!(r.messages[1].content.contains("photo_viewer"));
    assert!(!r.messages[1].content.contains("20261221"));
    o.controls.get_mut("4").unwrap().bounds = Some([0, 1100, 1080, 1300]);
    prompt(
        bound(cfg.clone(), o.clone()).advance(swipe()),
        Prompt::Confirm,
    );
    o.controls.get_mut("4").unwrap().bounds = Some([0, 200, 1080, 2090]);
    o.controls.insert(
        "3".into(),
        aries_core::Control {
            pager: true,
            bounds: Some([0, 200, 1080, 2090]),
            ..Default::default()
        },
    );
    o.targets.insert("3".into(), "图片轮播".into());
    let r = review(bound(cfg, o).advance(swipe()));
    assert!(r.messages[1].content.contains("horizontal_pager"));
}

fn fixed(label: &str) -> Observation {
    let mut o = chrome();
    o.targets.insert("4".into(), label.into());
    let node = o.controls.get_mut("4").unwrap();
    node.role = "按钮".into();
    node.tap_key = Some("native-only-anchor".into());
    o
}
fn planned(intent: &str) -> Event {
    call("tap", json!({"id":4,"intent":intent}))
}

#[test]
fn a_captioned_button_is_searchable_by_its_own_id_without_disclosing_host_keys() {
    let mut o = fixed("");
    o.controls.get_mut("4").unwrap().caption = Some("图片".into());
    o.targets.insert("6".into(), "图片".into());
    let mut a = requested(search(), o.clone());
    let screen = read(&mut a, o.clone());
    assert_eq!(screen["elements"][3]["label"], "图片");
    assert!(!screen.to_string().contains("native-only-anchor"));
    reobserve(a.advance(call("find_element", json!({"query":"图片"}))));
    let found = result(a.advance(observed(o.clone())), true, "matches");
    let first = &found["data"]["matches"][0];
    assert_eq!(first["id"], 4);
    assert_eq!(first["actions"][0], "tap");
    assert_eq!(first["label"], "图片");
    assert!(!found.to_string().contains("native-only-anchor"));
    let r = review(a.advance(tap(4)));
    assert!(r.messages[1].content.contains("图片"));
    o.controls.get_mut("4").unwrap().caption = Some("sk-secret".into());
    let mut a = requested(search(), o.clone());
    assert!(!read(&mut a, o).to_string().contains("sk-secret"));
}

#[test]
fn review_sees_the_purpose_of_one_step_in_a_mixed_task_but_not_the_planner_transcript() {
    let mut task = search();
    task.goal = "在浏览器查找附近餐厅，选好后下单".into();
    task.user_request = Some("在 Chrome 看看附近餐厅然后下单".into());
    let o = fixed("美食推荐");
    let mut a = bound(task.clone(), o.clone());
    let r = review(a.advance(planned("navigate")));
    let body = &r.messages[1].content;
    let input: Value = serde_json::from_str(body).unwrap();
    assert_eq!(input["proposal"]["model_intent"], "navigate");
    assert_eq!(input["proposal"]["target"]["label"], "美食推荐");
    assert_eq!(input["proposal"]["target"]["control"], "button");
    assert!(
        !body.contains("native-only-anchor")
            && !body.contains(&task.goal)
            && !body.contains("无关内容")
    );
    reobserve(a.advance(accept(&r.id)));
    let Effect::Dispatch {
        action: command, ..
    } = a.advance(observed(o))
    else {
        panic!("expected reviewed tap")
    };
    assert_eq!(command.name, "tap");
    assert_eq!(command.fields.len(), 1);
    assert_eq!(command.field("id"), "4");
    for label in [
        "下单",
        "提交订单",
        "删除",
        "发送",
        "确认",
        "同意",
        "安装",
        "登录",
    ] {
        prompt(
            bound(task.clone(), fixed(label)).advance(planned("navigate")),
            Prompt::Confirm,
        );
    }
    // Even a generally allowed search/navigation label cannot downgrade a commit.
    prompt(
        bound(search(), fixed("搜索")).advance(planned("commit")),
        Prompt::Confirm,
    );
    let mut other = fixed("餐厅对话");
    other.package = "com.tencent.mm".into();
    task.cloud = false;
    prompt(
        bound(task, other).advance(planned("navigate")),
        Prompt::Confirm,
    );
}

#[test]
fn confirmed_tap_survives_only_unrelated_updates_to_the_same_physical_target() {
    for human in [false, true] {
        let mut a = bound(search(), fixed("雷军照片"));
        let r = review(a.advance(planned("inspect")));
        if human {
            prompt(
                a.advance(Event::Reviewed {
                    message: Some(reply(&r.id, "ask")),
                }),
                Prompt::Confirm,
            );
            reobserve(a.advance(answer("")));
        } else {
            reobserve(a.advance(accept(&r.id)));
        }
        let mut fresh = fixed("雷军照片");
        fresh.key = "banner-replaced".into();
        fresh.targets.insert("5".into(), "促销倒计时 58 秒".into());
        let Effect::Dispatch {
            action,
            key,
            tap_key,
            ..
        } = a.advance(observed(fresh))
        else {
            panic!("asked again about an unchanged tap");
        };
        assert_eq!(key, "banner-replaced");
        assert_eq!(tap_key.as_deref(), Some("native-only-anchor"));
        assert_eq!(action.field("id"), "4");
        assert_eq!(a.steps, 0);
        reobserve(a.advance(executed(Dispatch::Dispatched)));
        assert_eq!(a.steps, 1);
    }
    for problem in [
        "key",
        "window",
        "bounds",
        "selected",
        "private",
        "protected",
        "absent",
        "label",
        "image",
    ] {
        let mut o = fixed("雷军照片");
        let mut a = bound(search(), o.clone());
        let r = review(a.advance(planned("inspect")));
        reobserve(a.advance(accept(&r.id)));
        o.key = "new".into();
        let node = o.controls.get_mut("4").unwrap();
        match problem {
            "key" => node.tap_key = Some("different-view".into()),
            "window" => o.window_key = "other-window".into(),
            "bounds" => node.bounds = Some([5, 10, 300, 500]),
            "selected" => node.selected = true,
            "private" => o.package = "com.tencent.mm".into(),
            "protected" => o.protected = true,
            "absent" => node.tap_key = None,
            "image" => o.has_image = true,
            _ => {
                o.targets.insert("4".into(), "另一张照片".into());
            }
        }
        assert!(
            !matches!(a.advance(observed(o)), Effect::Dispatch { .. }),
            "{problem}"
        );
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn navigation_shortcut_requires_user_app_control_and_intent_agreement() {
    let o = fixed("图片");
    let mut a = bound(search(), o.clone());
    reobserve(a.advance(planned("navigate")));
    let mut fresh = o.clone();
    fresh.key = "unrelated change".into();
    dispatched(a.advance(observed(fresh)), "tap");
    for user in [
        "在 Chrome 搜索，别点图片",
        "用其他软件查看图片",
        "用 Chrome 查新闻",
    ] {
        let mut task = search();
        task.user_request = Some(user.into());
        review(bound(task, o.clone()).advance(planned("navigate")));
    }
    let mut manual = search();
    manual.user_request = Some("用 Chrome 打开图片之前先问我".into());
    prompt(
        bound(manual, o.clone()).advance(planned("navigate")),
        Prompt::Confirm,
    );
    let mut a = bound(search(), fixed("图片"));
    reobserve(a.advance(planned("navigate")));
    let mut changed = fixed("删除");
    changed.key = "new".into();
    assert!(!matches!(
        a.advance(observed(changed)),
        Effect::Dispatch { .. }
    ));
}

#[test]
fn an_ambiguous_visual_tap_gets_one_automatic_retarget_without_consuming_an_input() {
    let mut o = chrome();
    o.controls.insert("6".into(), o.controls["4"].clone());
    o.targets.insert("6".into(), "重叠背景".into());
    let mut a = requested(search(), o.clone());
    capture(&mut a, o.clone());
    let point = || call("tap", json!({"element":[60,70],"intent":"inspect"}));
    let messages = request(a.advance(point()), true);
    let context: Value = serde_json::from_str(&messages[1].content).unwrap();
    assert_eq!(context["previous_result"]["code"], "review_retarget");
    assert_eq!(a.steps, 0);
    read(&mut a, o.clone());
    let r = review(a.advance(planned("inspect")));
    assert_eq!(
        r.tools[0]["function"]["parameters"]["properties"]["decision"]["enum"],
        json!(["approve", "ask"])
    );
    reobserve(a.advance(accept(&r.id)));
    dispatched(a.advance(observed(o.clone())), "tap");
    let mut b = requested(search(), o.clone());
    capture(&mut b, o);
    request(b.advance(point()), true);
    prompt(b.advance(point()), Prompt::Confirm);
    assert_eq!(b.steps, 0);
}

#[test]
fn reviewer_can_request_a_better_target_but_never_override_ask_or_retry_forever() {
    let o = fixed("雷军照片");
    let mut a = bound(search(), o.clone());
    let r = review(a.advance(planned("inspect")));
    assert!(r.tools[0].to_string().contains("retarget"));
    assert!(!approved(&r.id, &reply(&r.id, "retarget")));
    let messages = request(
        a.advance(Event::Reviewed {
            message: Some(reply(&r.id, "retarget")),
        }),
        false,
    );
    assert!(messages[1].content.contains("review_retarget"));
    assert!(
        !messages
            .iter()
            .any(|m| m.content.contains("native-only-anchor"))
    );
    let again = review(a.advance(planned("inspect")));
    assert_ne!(again.id, r.id);
    assert!(!again.tools[0].to_string().contains("retarget"));
    prompt(
        a.advance(Event::Reviewed {
            message: Some(reply(&again.id, "retarget")),
        }),
        Prompt::Confirm,
    );
    assert_eq!(a.steps, 0);
    for decision in ["ask", "unknown"] {
        let mut a = bound(search(), o.clone());
        let r = review(a.advance(planned("inspect")));
        prompt(
            a.advance(Event::Reviewed {
                message: Some(reply(&r.id, decision)),
            }),
            Prompt::Confirm,
        );
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn search_intent_needs_a_focused_search_field_and_keywords_from_the_user() {
    let mut c = search();
    c.goal = "搜索图片，再发送".into();
    let mut o = chrome();
    o.focused = true;
    o.targets.insert("3".into(), "搜索或输入网址".into());
    o.controls.insert(
        "3".into(),
        aries_core::Control {
            editable: true,
            focused: true,
            ..Default::default()
        },
    );
    let query = |text: &str| call("type", json!({"id":3,"text":text,"intent":"search"}));
    let r = review(bound(c.clone(), o.clone()).advance(query("雷军 图片")));
    assert!(r.messages[1].content.contains("搜索或输入网址"));
    for text in ["雷军 新内容", "雷军\n图片"] {
        prompt(
            bound(c.clone(), o.clone()).advance(query(text)),
            Prompt::Confirm,
        );
    }
    prompt(
        bound(c.clone(), o.clone()).advance(query("验证码")),
        Prompt::TakeOver,
    );
    o.targets.insert("3".into(), "聊天框".into());
    prompt(bound(c, o).advance(query("雷军 图片")), Prompt::Confirm);
}

#[test]
fn a_declared_change_or_a_manual_request_cannot_use_the_navigation_shortcut() {
    let mut manual = search();
    manual.user_request = Some("用 Chrome 搜索图片，每次点击前先问我".into());
    let o = fixed("搜索");
    prompt(
        bound(manual, o.clone()).advance(planned("search")),
        Prompt::Confirm,
    );
    let r = review(bound(search(), o.clone()).advance(planned("edit")));
    assert!(r.messages[1].content.contains("edit"));
    dispatched(bound(search(), o).advance(planned("search")), "tap");
}
