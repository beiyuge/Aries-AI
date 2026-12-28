use super::*;

const SHOP: &str = "com.sankuai.meituan";

fn feed(key: &str) -> Observation {
    Observation {
        package: SHOP.into(),
        window_key: "win:fixture".into(),
        text: String::new(),
        targets: [
            ("1".into(), "首页".into()),
            ("2".into(), "美食".into()),
            ("3".into(), "城南面包店".into()),
            ("4".into(), "限时活动".into()),
        ]
        .into(),
        ..screen(key)
    }
}

#[test]
fn launch_of_an_already_visible_app_does_not_prevent_a_read_only_answer() {
    let mut a = requested(config(), feed("home"));
    let launch = || call("launch", json!({"app":"美团"}));
    let resolved = || Event::Resolved {
        package: SHOP.into(),
    };
    assert!(matches!(a.advance(launch()), Effect::Resolve { .. }));
    dispatched(a.advance(resolved()), "launch");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    request(a.advance(observed(feed("home"))), false);
    read(&mut a, feed("home"));
    assert!(matches!(a.advance(launch()), Effect::Resolve { .. }));
    rejected(a.advance(resolved()), "replay_blocked");
    terminal(a.advance(finish()), Terminal::ModelReportedComplete);
    assert_eq!(a.steps, 1);
}

#[test]
fn new_label_pages_count_as_read_progress_even_without_any_input() {
    let page = Observation {
        targets: (1..=820)
            .map(|id| (id.to_string(), format!("餐厅 {id}")))
            .collect(),
        ..feed("list")
    };
    let mut a = requested(config(), page.clone());
    for offset in (0..820).step_by(48) {
        reobserve(a.advance(call("read_screen", json!({"offset":offset}))));
        let receipt = result(a.advance(observed(page.clone())), true, "screen");
        assert_eq!(receipt["data"]["elements"][0]["id"], offset + 1);
    }
    terminal(a.advance(finish()), Terminal::ModelReportedComplete);
    assert_eq!(a.steps, 0);
}

#[test]
fn zero_matches_and_empty_pages_are_not_completion_evidence() {
    for query in [
        call("find_element", json!({"query":"不存在"})),
        call("read_screen", json!({"offset":99})),
    ] {
        let mut a = requested(config(), feed("home"));
        reobserve(a.advance(query));
        request(a.advance(observed(feed("home"))), false);
        rejected(a.advance(finish()), "not_verified");
    }
    let mut a = bound(config(), feed("home"));
    reobserve(a.advance(call("find_element", json!({"query":"不存在"}))));
    let receipt = result(a.advance(observed(feed("home"))), true, "matches");
    assert!(receipt["message"].as_str().unwrap().contains("read_screen"));
    rejected(a.advance(finish()), "not_verified");
}

fn inspection(isolated: bool) -> Agent {
    let mut a = Agent::new(Config {
        launch: SHOP.into(),
        inspect_app: Some("美团".into()),
        isolated,
        goal: "打开美团，看看首页有哪些吃的".into(),
        ..config()
    });
    dispatched(a.advance(Event::Start), "launch");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    a
}

fn report(ids: Value) -> Event {
    call("report_visible", json!({"ids":ids}))
}

fn quoted(effect: Effect, labels: &str) {
    let Effect::Done {
        status: Terminal::Observed,
        message,
    } = effect
    else {
        panic!("expected device excerpts, got {effect:?}");
    };
    assert_eq!(
        message,
        TaskMessage::Observed {
            package: SHOP.into(),
            labels: labels.split("\n· ").map(str::to_owned).collect()
        }
    );
}

#[test]
fn foreground_and_virtual_lookups_allow_one_launch_and_no_interaction_or_implicit_pixels() {
    for background in [false, true] {
        let mut a = inspection(background);
        let messages = request(a.advance(observed(feed("loading"))), false);
        let context: Value = serde_json::from_str(&messages[1].content).unwrap();
        let tools = context["available_tools"].as_array().unwrap();
        assert_eq!(tools.len(), 7);
        for tool in [
            "read_screen",
            "find_element",
            "read_list",
            "observe_image",
            "report_visible",
            "wait",
            "finish",
        ] {
            assert!(tools.contains(&json!(tool)), "{tools:?}");
        }
        assert!(!messages[1].content.contains("面包"));
        assert!(!messages[1].content.contains("win:fixture"));
        assert_retry(a.advance(group([tap(1), call("read_screen", json!({}))])));
        let results = read(&mut a, feed("banner1"));
        assert_eq!(results["elements"][2]["label"], "城南面包店");
        assert_retry(a.advance(call("launch", json!({"app":"其他应用"}))));
        quoted(
            a.advance(report(json!([1, 3, 2]))),
            "首页\n· 城南面包店\n· 美食",
        );
        assert_eq!(a.steps, 1);
    }
}

#[test]
fn repeated_carousels_end_in_one_bounded_report_turn_with_only_visible_safe_ids() {
    let mut a = inspection(true);
    request(a.advance(observed(feed("initial"))), false);
    let carousel = |n| {
        let mut page = feed(&format!("carousel{n}"));
        page.targets.insert("4".into(), format!("特价团第{n}期"));
        page.targets.insert("5".into(), "填入的地点".into());
        page.controls.insert(
            "5".into(),
            aries_core::Control {
                editable: true,
                ..Default::default()
            },
        );
        page.targets.insert("6".into(), "卡号 123456789".into());
        page
    };
    read(&mut a, carousel(1));
    read(&mut a, carousel(2));
    reobserve(a.advance(call("read_screen", json!({}))));
    let msgs = request(a.advance(observed(carousel(3))), false);
    assert_eq!(msgs.len(), 2);
    let current: Value = serde_json::from_str(&msgs[1].content).unwrap();
    assert_eq!(
        current["available_tools"],
        json!(["report_visible", "finish"])
    );
    assert_eq!(current["visible_elements"].as_array().unwrap().len(), 4);
    assert!(msgs[1].content.contains("特价团第3期"));
    for denied in ["填入的地点", "123456789", "特价团第1期", "win:fixture"] {
        assert!(!msgs[1].content.contains(denied));
    }
    assert_retry(a.advance(call("read_screen", json!({}))));
    rejected(a.advance(report(json!([6]))), "not_verified");
    quoted(
        a.advance(report(json!([3, 4]))),
        "城南面包店\n· 特价团第3期",
    );
    assert_eq!(a.steps, 1);
}

#[test]
fn redirected_or_protected_app_cannot_be_disclosed_in_an_inspection() {
    for background in [true, false] {
        let mut a = inspection(background);
        for millis in FRAME_DELAYS {
            frame_retry(&mut a, screen("unrelated"), millis);
        }
        terminal(a.advance(observed(screen("unrelated"))), Terminal::Stop);
        let mut a = inspection(background);
        request(a.advance(observed(feed("home"))), false);
        reobserve(a.advance(call("read_screen", json!({}))));
        prompt(
            a.advance(observed(Observation {
                protected: true,
                ..feed("payment")
            })),
            Prompt::TakeOver,
        );
    }
}

#[test]
fn selecting_unseen_or_stale_ids_never_quotes_other_elements_or_model_text() {
    let mut a = bound(config(), feed("home"));
    let mut other = feed("other");
    other.targets.insert("3".into(), "未披露的名称".into());
    reobserve(a.advance(call("find_element", json!({"query":"美食"}))));
    result(a.advance(observed(other)), true, "matches");
    rejected(a.advance(report(json!([3]))), "not_verified");
    rejected(a.advance(report(json!([2, 100]))), "not_verified");
    rejected(
        a.advance(call(
            "report_visible",
            json!({"ids":[2],"message":"伪造文字"}),
        )),
        "invalid_arguments",
    );
    quoted(a.advance(report(json!([2]))), "美食");
}

#[test]
fn frame_identity_includes_window_package_and_dimensions_even_if_a_key_is_reused() {
    for changed in [
        Observation {
            window_key: "another window".into(),
            ..feed("reuse")
        },
        Observation {
            package: "sample.other".into(),
            ..feed("reuse")
        },
        Observation {
            width: 912,
            ..feed("reuse")
        },
    ] {
        let mut a = bound(config(), feed("reuse"));
        reobserve(a.advance(call("find_element", json!({"query":"美食"}))));
        result(a.advance(observed(changed)), true, "matches");
        rejected(a.advance(report(json!([3]))), "not_verified");
    }
}

#[test]
fn reports_require_noneditable_nonsecret_disclosed_labels_and_unique_numeric_ids() {
    let mut page = feed("home");
    page.targets.insert("4".into(), "sk-fixture".into());
    page.controls.insert(
        "3".into(),
        aries_core::Control {
            editable: true,
            ..Default::default()
        },
    );
    let mut a = bound(config(), page);
    rejected(a.advance(report(json!([4]))), "not_verified");
    rejected(a.advance(report(json!([3]))), "not_verified");
    quoted(a.advance(report(json!([2]))), "美食");
    for ids in [
        json!([]),
        json!([2, 2]),
        json!([0]),
        json!(["2"]),
        json!([1.1]),
        json!([1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11]),
    ] {
        let mut a = bound(config(), feed("start"));
        rejected(a.advance(report(ids)), "invalid_arguments");
    }
}

#[test]
fn only_pure_metadata_consent_may_outlive_a_banner_in_the_same_window() {
    let info = || call("get_page_info", json!({}));
    let mut a = requested(config(), feed("before"));
    prompt(a.advance(info()), Prompt::Confirm);
    reobserve(a.advance(answer("")));
    let mut updated = feed("after");
    updated.targets.insert("5".into(), "最新推荐".into());
    let receipt = result(a.advance(observed(updated.clone())), true, "metadata");
    assert_eq!(receipt["data"]["elements"], 5);
    assert!(!receipt.to_string().contains("最新推荐"));
    rejected(a.advance(report(json!([5]))), "not_verified");
    prompt(a.advance(info()), Prompt::Confirm);

    for (query, after) in [
        (
            info(),
            Observation {
                window_key: "dialog".into(),
                ..updated.clone()
            },
        ),
        (
            info(),
            Observation {
                height: 1920,
                ..updated.clone()
            },
        ),
        (
            info(),
            Observation {
                package: "some.other".into(),
                ..updated.clone()
            },
        ),
        (
            group([info(), call("read_screen", json!({}))]),
            updated.clone(),
        ),
    ] {
        let mut a = requested(config(), feed("before"));
        prompt(a.advance(query), Prompt::Confirm);
        reobserve(a.advance(answer("")));
        reobserve(a.advance(observed(after.clone())));
        let messages = request(a.advance(observed(after)), false);
        let last = &messages.last().unwrap().content;
        assert!(last.contains("stale") && !last.contains("最新推荐"));
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn relaunching_cannot_clear_uncertainty_about_a_real_input() {
    let mut a = bound(
        Config {
            level: Level::Full,
            ..config()
        },
        feed("home"),
    );
    dispatched(a.advance(tap(1)), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    rejected(a.advance(observed(feed("home"))), "unchanged");
    assert!(matches!(
        a.advance(call("launch", json!({"app":"美团"}))),
        Effect::Resolve { .. }
    ));
    dispatched(
        a.advance(Event::Resolved {
            package: SHOP.into(),
        }),
        "launch",
    );
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    request(a.advance(observed(feed("refreshed"))), false);
    read(&mut a, feed("refreshed"));
    rejected(a.advance(report(json!([3]))), "not_verified");
    rejected(a.advance(finish()), "not_verified");
}

#[test]
fn ticking_labels_on_the_same_input_binding_must_be_read_before_their_new_values_can_be_quoted() {
    // Android excludes passive time ticks from the input binding. That never
    // means an unseen time automatically belongs to a different text query.
    let page = |time: &str| {
        let mut page = feed("passive-clock");
        page.targets.insert("4".into(), time.into());
        page
    };
    let mut a = bound(config(), page("07:30:00"));
    reobserve(a.advance(call("find_element", json!({"query":"美食"}))));
    result(a.advance(observed(page("07:30:01"))), true, "matches");
    rejected(a.advance(report(json!([4]))), "not_verified");
    quoted(a.advance(report(json!([2]))), "美食");
}

#[test]
fn an_input_never_inherits_the_metadata_exception_for_a_refreshing_window() {
    let mut page = feed("one");
    page.targets.insert("4".into(), "提交订单".into());
    let mut a = bound(
        Config {
            level: Level::Balanced,
            ..config()
        },
        page.clone(),
    );
    prompt(a.advance(tap(4)), Prompt::Confirm);
    reobserve(a.advance(answer("")));
    page.key = "two".into();
    page.targets.insert("1".into(), "今日推荐".into());
    reobserve(a.advance(observed(page.clone())));
    rejected(a.advance(observed(page)), "stale");
    rejected(a.advance(tap(4)), "read_required");
    assert_eq!(a.steps, 0);
}

#[test]
fn legacy_lookup_without_a_hint_gets_a_final_answer_instead_of_a_timeout() {
    let mut a = bound(config(), feed("home"));
    for i in 1..16 {
        read(&mut a, feed(&format!("slide-{i}")));
    }
    reobserve(a.advance(call("read_screen", json!({}))));
    let messages = request(a.advance(observed(feed("slide-16"))), false);
    let current: Value = serde_json::from_str(&messages[1].content).unwrap();
    assert_eq!(
        current["available_tools"],
        json!(["report_visible", "finish"])
    );
    quoted(a.advance(report(json!([1, 2]))), "首页\n· 美食");
    assert_eq!(a.steps, 0);
}

#[test]
fn an_empty_tool_turn_during_a_final_report_retries_once_without_any_manual_prompt_or_input() {
    let mut a = inspection(false);
    request(a.advance(observed(feed("1"))), false);
    for n in 2..=4 {
        read(&mut a, feed(&n.to_string()));
    }
    let empty = || Event::Model {
        message: json!({"tool_calls":[]}),
    };
    assert_retry(a.advance(empty()));
    terminal(a.advance(empty()), Terminal::Stop);
    assert_eq!(a.steps, 1);
}

#[test]
fn long_unicode_selected_labels_never_spill_hidden_text_or_break_lines() {
    let mut page = feed("source");
    page.targets
        .insert("3".into(), format!("套餐\n{}后缀", "🥮".repeat(80)));
    let mut a = bound(config(), page);
    quoted(
        a.advance(report(json!([3]))),
        &format!("套餐 {}…", "🥮".repeat(69)),
    );
}

#[test]
fn a_visible_row_or_column_is_content_even_without_a_label_but_zero_means_unknown() {
    for (row, column) in [(37, 1), (37, 0), (0, 1), (0, 0)] {
        let page = Observation {
            lists: vec![aries_core::list::ListInfo {
                key: "numbered".into(),
                visible: vec![aries_core::list::ListItem {
                    row,
                    column,
                    ..Default::default()
                }],
                ..Default::default()
            }],
            ..feed("list")
        };
        let mut a = requested(config(), page.clone());
        reobserve(a.advance(call("read_list", json!({"list":1}))));
        result(a.advance(observed(page)), true, "list");
        if row == 0 && column == 0 {
            rejected(a.advance(finish()), "not_verified");
        } else {
            terminal(a.advance(finish()), Terminal::ModelReportedComplete);
        }
    }
}

#[test]
fn duplicate_lists_without_control_ids_offer_a_bounded_unverified_summary() {
    let mut a = inspection(true);
    let page = |n| Observation {
        lists: vec![aries_core::list::ListInfo {
            key: "local list key".into(),
            visible: vec![
                aries_core::list::ListItem {
                    label: "海棠茶馆".into(),
                    ..Default::default()
                },
                aries_core::list::ListItem {
                    label: "验证码 984221".into(),
                    ..Default::default()
                },
            ],
            ..Default::default()
        }],
        ..feed(&format!("slide-{n}"))
    };
    request(a.advance(observed(page(0))), false);
    for n in 1..=3 {
        reobserve(a.advance(call("read_list", json!({"list":1}))));
        let messages = request(a.advance(observed(page(n))), false);
        if n == 3 {
            assert_eq!(messages.len(), 2);
            let context: Value = serde_json::from_str(&messages[1].content).unwrap();
            assert_eq!(context["available_tools"], json!(["finish"]));
            assert_eq!(context["visible_list_labels"], json!(["海棠茶馆"]));
            for absent in ["984221", "local list key", "面包店"] {
                assert!(!messages[1].content.contains(absent));
            }
        }
    }
    assert_retry(a.advance(report(json!([1]))));
    terminal(a.advance(finish()), Terminal::ModelReportedComplete);
    assert_eq!(a.steps, 1);
}

#[test]
fn repeated_explicit_screenshots_are_summarized_without_accessibility_or_write_claims() {
    let mut a = inspection(false);
    request(a.advance(observed(feed("start"))), false);
    for n in 1..=3 {
        assert_eq!(a.advance(image()), Effect::Observe { image: true });
        let page = Observation {
            has_image: true,
            ..feed(&format!("frame-{n}"))
        };
        let messages = request(a.advance(observed(page)), true);
        if n == 3 {
            let context: Value = serde_json::from_str(&messages[1].content).unwrap();
            assert_eq!(context["available_tools"], json!(["finish"]));
            assert!(!messages[1].content.contains("面包店"));
        }
    }
    terminal(a.advance(finish()), Terminal::ModelReportedComplete);
    assert_eq!(a.steps, 1);
}

#[test]
fn a_general_virtual_task_preserves_visual_preflight_and_can_still_read_a_refreshing_window() {
    let mut a = Agent::new(Config {
        isolated: true,
        ..config()
    });
    reobserve(a.advance(Event::Start));
    assert_eq!(
        a.advance(observed(feed("home"))),
        Effect::Observe { image: true }
    );
    // A banner invalidated the captured image. The host returned a newer
    // policy-approved tree from the same real window without the stale pixels.
    request(a.advance(observed(feed("banner1"))), false);
    reobserve(a.advance(call("read_screen", json!({}))));
    assert_eq!(
        a.advance(observed(feed("banner2"))),
        Effect::Observe { image: true }
    );
    let response = result(a.advance(observed(feed("banner3"))), true, "screen");
    assert_eq!(response["data"]["elements"][1]["label"], "美食");
    rejected(
        a.advance(call("tap", json!({"element":[50,50]}))),
        "image_required",
    );
    quoted(a.advance(report(json!([2]))), "美食");
    assert_eq!(a.steps, 0);
}
