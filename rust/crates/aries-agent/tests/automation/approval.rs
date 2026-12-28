use super::*;
use aries_agent::approval::{Proposal, approved};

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
fn reply(id: &str, value: &str) -> Value {
    let Event::Model { message } = call("review_action", json!({"request_id":id,"decision":value}))
    else {
        unreachable!()
    };
    message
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
fn explicit_manual_requirements_and_mismatched_clock_requests_stay_manual() {
    for want in [
        "先问我，再收藏",
        "等我确认",
        "请不要自动执行",
        "Ask me first",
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
        dispatched(a.advance(call("long_press", json!({"id":4}))), "longpress");
    }
    let mut a = requested(search(), chrome());
    capture(&mut a, chrome());
    let question = || call("interact", json!({"message":"可不可以点击这张照片？"}));
    for _ in 0..3 {
        request(a.advance(question()), true);
    }
    assert_eq!(
        prompt(a.advance(question()), Prompt::TakeOver),
        TaskMessage::InvalidTools
    );
    assert_eq!(a.steps, 0);
    for text in ["请选择打开哪张照片", "能否提供要输入的内容？"] {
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
    dispatched(a.advance(tap(4)), "tap");
    o.controls.get_mut("4").unwrap().caption = Some("sk-secret".into());
    let mut a = requested(search(), o.clone());
    assert!(!read(&mut a, o).to_string().contains("sk-secret"));
}

#[test]
fn confirmed_tap_survives_only_unrelated_updates_to_the_same_physical_target() {
    fn manual() -> Config {
        Config {
            user_request: Some("用 Chrome 点击雷军照片，先问我".into()),
            ..search()
        }
    }
    {
        let mut a = bound(manual(), fixed("雷军照片"));
        prompt(a.advance(planned("inspect")), Prompt::Confirm);
        reobserve(a.advance(answer("")));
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
        let mut a = bound(manual(), o.clone());
        prompt(a.advance(planned("inspect")), Prompt::Confirm);
        reobserve(a.advance(answer("")));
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
fn routine_controls_never_call_a_reviewer_even_without_intent_or_a_live_origin() {
    for label in [
        "收藏",
        "保存",
        "允许",
        "同意",
        "确认",
        "OK",
        "完成",
        "提交",
        "选择地址",
        "加入购物车",
        "立即购买",
        "创建订单",
        "建立订单",
        "下单",
        "提交订单",
        "确认订单",
        "立即下单",
        "支付方式",
        "待付款订单",
        "清空输入框",
        "去结算",
        "Place Order",
        "",
    ] {
        for intent in [
            None,
            Some("navigate"),
            Some("edit"),
            Some("commit"),
            Some("order"),
        ] {
            for user_request in [None, Some("帮我下单，停在付款前".into())] {
                let task = Config {
                    user_request,
                    ..smart()
                };
                let mut o = fixed(label);
                o.targets.insert("6".into(), "支付方式".into());
                let event = intent.map_or_else(|| tap(4), planned);
                let mut a = bound(task, o);
                dispatched(a.advance(event), "tap");
            }
        }
    }
    for level in [Level::Cautious, Level::Balanced, Level::Convenient] {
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
            fixed("确认支付"),
        )
        .advance(tap(4)),
        "tap",
    );
}

#[test]
fn a_scoped_unpaid_order_can_start_but_explicit_payment_stays_separate() {
    for goal in [
        "在美团下单，到支付页面停下",
        "提交未付款订单，到付款前停下",
        "创建未支付的订单，停在付款前",
        "帮我下单，停在支付页",
        "帮我购买一份早餐，只创建订单，不支付",
        "提交订单",
        "建立订单",
        "place an order",
    ] {
        let proposal: Proposal = serde_json::from_value(
            json!({"userRequest":goal,"instruction":goal,"background":false}),
        )
        .unwrap();
        let review = proposal.review().unwrap_or_else(|| panic!("{goal}"));
        assert_eq!(review.messages.len(), 2);
        assert!(review.messages[0].content.contains("未付款订单"));
        assert_eq!(review.tools.len(), 1);
        assert_eq!(review.tools[0]["function"]["name"], "review_action");
        assert!(approved(&review.id, &reply(&review.id, "approve")));
        assert!(!approved("different", &reply(&review.id, "approve")));
        assert!(!approved(&review.id, &reply(&review.id, "ask")));
    }
    for goal in [
        "提交订单并确认支付",
        "帮我下单并付款",
        "提交待付款订单后开通免密支付",
        "建立未付款订单后立即付款",
        "先问我再下单",
        "免密下单",
    ] {
        let proposal: Proposal = serde_json::from_value(
            json!({"userRequest":goal,"instruction":goal,"background":true}),
        )
        .unwrap();
        assert!(proposal.review().is_none(), "{goal}");
    }
}

#[test]
fn a_separate_pay_button_is_not_the_context_for_a_coupon_or_an_unpaid_order() {
    for label in ["确定", "完成", "提交订单"] {
        let mut o = fixed(label);
        o.targets.insert("5".into(), "立即支付".into());
        o.controls.insert(
            "5".into(),
            aries_core::Control {
                clickable: true,
                bounds: Some([0, 1300, 500, 1500]),
                ..Default::default()
            },
        );
        o.targets.insert("6".into(), "免密支付".into());
        o.controls.insert(
            "6".into(),
            aries_core::Control {
                checked: Some(false),
                ..Default::default()
            },
        );
        dispatched(bound(smart(), o.clone()).advance(tap(4)), "tap");
        prompt(bound(smart(), o.clone()).advance(tap(5)), Prompt::Confirm);

        o.controls.get_mut("5").unwrap().caption = Some("立即支付".into());
        o.targets.insert("5".into(), String::new());
        o.targets.insert("7".into(), "立即支付".into());
        dispatched(bound(smart(), o.clone()).advance(tap(4)), "tap");
        prompt(bound(smart(), o.clone()).advance(tap(5)), Prompt::Confirm);
        o.controls.get_mut("6").unwrap().checked = Some(true);
        prompt(bound(smart(), o).advance(tap(4)), Prompt::Confirm);
    }
}

#[test]
fn payment_send_and_permission_controls_cannot_be_downgraded_by_the_model() {
    for label in [
        "立即支付",
        "去付款",
        "支付 ¥12.9",
        "确认转账",
        "提交订单并支付",
        "免密下单",
        "一键扣款",
        "发送",
        "转发",
        "发布",
        "授权登录",
        "删除",
        "Pay now",
        "Confirm & pay",
        "Place order and pay $15",
        "Send",
        "Send (2)",
        "确认支付",
    ] {
        for intent in [None, Some("navigate"), Some("order")] {
            let mut a = bound(smart(), fixed(label));
            let question = prompt(
                a.advance(intent.map_or_else(|| tap(4), planned)),
                Prompt::Confirm,
            );
            assert!(
                matches!(question, TaskMessage::ConfirmAction { target: Target::Label(actual), .. } if actual == label)
            );
            assert_eq!(a.steps, 0);
            terminal(
                a.advance(Event::Answer {
                    accepted: false,
                    text: "".into(),
                }),
                Terminal::Cancelled,
            );
        }
    }
    for intent in ["send", "pay", "authorize"] {
        let mut a = bound(smart(), fixed("下一步"));
        prompt(a.advance(planned(intent)), Prompt::Confirm);
        reobserve(a.advance(answer("")));
        let Effect::Dispatch {
            tap_key, action, ..
        } = a.advance(observed(fixed("下一步")))
        else {
            panic!()
        };
        assert!(tap_key.is_none());
        assert_eq!(action.field("id"), "4");
        assert!(action.field("intent").is_empty());
    }
    for (button, body) in [
        ("确认", "是否发送此消息？"),
        ("继续", "是否支付给商家？"),
        ("提交订单", "已开通免密支付，下单即付"),
        ("下单", "自动扣款"),
        ("确定", "确定删除吗？"),
    ] {
        let mut o = fixed(button);
        o.targets.insert("6".into(), body.into());
        prompt(
            bound(smart(), o).advance(planned("navigate")),
            Prompt::Confirm,
        );
    }
}

#[test]
fn critical_approval_must_rebind_and_is_single_use() {
    for change in ["window", "key", "label", "state", "protected", "system"] {
        let mut page = fixed("立即付款");
        let mut a = bound(search(), page.clone());
        prompt(a.advance(planned("navigate")), Prompt::Confirm);
        reobserve(a.advance(answer("")));
        match change {
            "window" => page.window_key = "other".into(),
            "key" => page.key = "different".into(),
            "label" => {
                page.targets.insert("4".into(), "支付给别人".into());
            }
            "state" => page.controls.get_mut("4").unwrap().disabled = true,
            "system" => page.system_window = true,
            _ => page.protected = true,
        }
        assert!(
            !matches!(a.advance(observed(page)), Effect::Dispatch { .. }),
            "{change}"
        );
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn approval_questions_do_not_turn_food_names_into_credentials() {
    for ordinary in ["请输入 Hotpot", "Please type Hot picks", "输入 footprint"] {
        assert!(!aries_policy::credential_request(ordinary), "{ordinary}");
    }
    for prompt in [
        "请输入 OTP",
        "Please give your OTP code",
        "输入TOTP",
        "输入 otpCode",
    ] {
        assert!(aries_policy::credential_request(prompt), "{prompt}");
    }
}

#[test]
fn typing_a_draft_is_free_but_credentials_and_secret_editors_require_takeover() {
    let mut o = reader();
    o.focused = true;
    o.controls.insert(
        "3".into(),
        aries_core::Control {
            editable: true,
            focused: true,
            ..Default::default()
        },
    );
    o.targets.insert("4".into(), "发送".into());
    for text in [
        "帮我下单",
        "输入普通备注",
        "查一下付款方式",
        "发送",
        "商家旁边的路口",
    ] {
        dispatched(
            bound(smart(), o.clone()).advance(call("type", json!({"text":text,"intent":"edit"}))),
            "type",
        );
    }
    prompt(
        bound(smart(), o.clone()).advance(call("type", json!({"text":"正文\n"}))),
        Prompt::Confirm,
    );
    for (label, intent) in [
        ("登录密码", "edit"),
        ("验证码", "search"),
        ("输入框", "credential"),
    ] {
        o.targets.insert("3".into(), label.into());
        let question = prompt(
            bound(smart(), o.clone())
                .advance(call("type", json!({"text":"528748","intent":intent}))),
            Prompt::TakeOver,
        );
        assert_eq!(question, TaskMessage::CredentialManual);
    }
    o.focused = false;
    rejected(
        bound(smart(), o).advance(call("type", json!({"text":"abc"}))),
        "focus_required",
    );
}

#[test]
fn critical_hits_include_wrappers_overlaps_points_and_passive_children() {
    let mut o = fixed("");
    o.controls.get_mut("4").unwrap().caption = Some("立即支付".into());
    prompt(bound(search(), o.clone()).advance(tap(4)), Prompt::Confirm);
    o.controls.insert(
        "3".into(),
        aries_core::Control {
            bounds: Some([0, 0, 200, 400]),
            ..Default::default()
        },
    );
    prompt(bound(search(), o.clone()).advance(tap(3)), Prompt::Confirm);
    o.controls.insert("1".into(), o.controls["4"].clone());
    for name in ["tap", "long_press", "double_tap"] {
        let mut a = requested(search(), o.clone());
        let point = || call(name, json!({"element":[60,70]}));
        rejected(a.advance(point()), "image_required");
        capture(&mut a, o.clone());
        prompt(a.advance(point()), Prompt::Confirm);
        let mut a = requested(search(), chrome());
        capture(&mut a, chrome());
        assert!(matches!(
            a.advance(point()),
            Effect::Dispatch { point: Some(_), .. }
        ));
    }
}

#[test]
fn private_read_is_separate_from_ordinary_taps_and_metadata() {
    let mut o = reader();
    o.package = "com.tencent.mm".into();
    let mut a = Agent::new(Config {
        cloud: true,
        ..smart()
    });
    reobserve(a.advance(Event::Start));
    prompt(a.advance(observed(o.clone())), Prompt::Confirm);
    reobserve(a.advance(answer("")));
    request(a.advance(observed(o.clone())), false);
    read(&mut a, o.clone());
    dispatched(a.advance(tap(4)), "tap");
    for name in ["get_current_package", "get_page_info"] {
        let mut a = requested(
            Config {
                user_request: None,
                ..search()
            },
            chrome(),
        );
        reobserve(a.advance(call(name, json!({}))));
        let data = result(a.advance(observed(chrome())), true, "metadata");
        assert_eq!(data["data"]["package"], "com.android.chrome");
        rejected(a.advance(tap(4)), "read_required");
    }
}

#[test]
fn media_navigation_uses_real_actions_without_an_extra_review_request() {
    let (c, o) = gallery();
    for id in [4, 5, 6] {
        dispatched(bound(c.clone(), o.clone()).advance(tap(id)), "tap");
    }
    dispatched(
        bound(c, o).advance(call("swipe", json!({"direction":"left"}))),
        "swipe",
    );
    let mut a = requested(search(), chrome());
    let long = || call("long_press", json!({"id":4,"intent":"menu"}));
    rejected(a.advance(long()), "read_required");
    let page = read(&mut a, chrome());
    assert_eq!(page["elements"][3]["actions"], json!(["tap", "long_press"]));
    assert!(!page.to_string().contains("bounds"));
    dispatched(a.advance(long()), "longpress");
}

#[test]
fn only_ordinary_navigation_can_use_a_fixed_android_anchor() {
    for (label, intent, allowed) in [
        ("图片", "inspect", true),
        ("雷军照片", "navigate", true),
        ("提交订单", "order", false),
        ("确定", "inspect", false),
        ("图片", "commit", false),
    ] {
        let Effect::Dispatch { tap_key, .. } =
            bound(search(), fixed(label)).advance(planned(intent))
        else {
            panic!("{label}")
        };
        assert_eq!(tap_key.is_some(), allowed, "{label}");
    }
}

#[test]
fn a_permission_question_about_an_order_is_replaced_by_the_actual_tool() {
    for text in [
        "是否能点击提交订单？",
        "能否下单？",
        "是否允许我打开目标应用？",
    ] {
        let mut a = bound(search(), fixed("提交订单"));
        let msgs = request(a.advance(call("interact", json!({"message":text}))), false);
        assert!(msgs[1].content.contains("approval_by_tool"));
        dispatched(a.advance(planned("order")), "tap");
    }
}

#[test]
fn human_confirmation_occurs_once_on_the_tool_not_on_permission_prose() {
    for (title, question) in [
        ("立即支付", "是否能点击支付？"),
        ("发送", "是否允许发送消息？"),
        ("删除", "是否允许我点击删除？"),
    ] {
        let mut a = bound(search(), fixed(title));
        let retry = request(
            a.advance(call("interact", json!({"message":question}))),
            false,
        );
        assert!(retry[1].content.contains("approval_by_tool"));
        let confirm = prompt(a.advance(tap(4)), Prompt::Confirm);
        assert!(
            matches!(confirm, TaskMessage::ConfirmAction { target: Target::Label(label), .. } if label == title)
        );
        reobserve(a.advance(answer("")));
        dispatched(a.advance(observed(fixed(title))), "tap");
    }
    for text in [
        "是否可以输入验证码？",
        "请提供登录密码",
        "Please enter your password",
    ] {
        let mut a = bound(search(), chrome());
        let msg = prompt(
            a.advance(call("interact", json!({"message":text}))),
            Prompt::TakeOver,
        );
        assert_eq!(msg, TaskMessage::EnterSecret);
    }
}

#[test]
fn asking_only_before_payment_does_not_require_permission_for_every_step() {
    for goal in [
        "帮我下单，付款前先问我",
        "提交订单，支付前请先问我",
        "加入购物车并下单，不要自动付款",
        "建立订单，付款时再问我",
        "Place an order, ask before paying",
    ] {
        let task = Config {
            user_request: Some(goal.into()),
            goal: goal.into(),
            ..smart()
        };
        assert!(!aries_policy::manual_requested(goal), "{goal}");
        assert!(aries_policy::reviewable_goal(goal), "{goal}");
        dispatched(
            bound(task.clone(), fixed("提交订单")).advance(planned("commit")),
            "tap",
        );
        prompt(
            bound(task, fixed("去支付")).advance(planned("navigate")),
            Prompt::Confirm,
        );
    }
    for goal in [
        "付款前先问我，搜索前也先问我",
        "先问我再点下单",
        "请先询问我，不要自动付款",
    ] {
        assert!(aries_policy::manual_requested(goal), "{goal}");
    }
}

#[test]
fn send_only_condition_does_not_interrupt_writing_a_draft() {
    let goal = "写好草稿，发送消息前先问我";
    let task = Config {
        user_request: Some(goal.into()),
        goal: goal.into(),
        ..smart()
    };
    dispatched(bound(task.clone(), fixed("写消息")).advance(tap(4)), "tap");
    prompt(bound(task, fixed("发送")).advance(tap(4)), Prompt::Confirm);
    assert!(aries_policy::manual_requested(
        "发送前先问我，打开草稿前也先问我"
    ));
}

#[test]
fn unnamed_buttons_use_local_facts_without_disclosing_them_to_the_model() {
    for (label, hint, extra, expected) in [
        ("", "btn_send_message", "", Warning::Send),
        ("", "ivSend", "", Warning::Send),
        ("立即下单", "checkout", "立即下单并支付", Warning::Pay),
        ("继续", "confirm_pay_button", "", Warning::Pay),
        ("确定", "delete_forever", "", Warning::Destructive),
        ("", "allow_permission", "", Warning::Grant),
    ] {
        let mut o = fixed(label);
        let c = o.controls.get_mut("4").unwrap();
        c.action_hint = Some(hint.into());
        c.description = Some(extra.into());
        let mut a = requested(search(), o.clone());
        let data = read(&mut a, o);
        assert!(!data.to_string().contains(hint));
        if !extra.is_empty() {
            assert!(!data.to_string().contains(extra));
        }
        let question = prompt(a.advance(planned("navigate")), Prompt::Confirm);
        assert!(
            matches!(&question, TaskMessage::ConfirmAction { warning:Some(actual), .. } if *actual == expected),
            "{question:?}"
        );
        assert!(!serde_json::to_string(&question).unwrap().contains(hint));
    }
    for (label, hint) in [
        ("发消息", "compose"),
        ("付款记录", "payment_history"),
        ("支付方式", "payment_method"),
        ("发送记录", "sent_history"),
        ("订单详情", "order_status"),
    ] {
        let mut o = fixed(label);
        o.controls.get_mut("4").unwrap().action_hint = Some(hint.into());
        dispatched(bound(smart(), o).advance(tap(4)), "tap");
    }
}
