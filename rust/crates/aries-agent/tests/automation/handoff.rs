use super::*;
use aries_core::Control;

fn task(isolated: bool) -> Config {
    Config {
        level: Level::Smart,
        isolated,
        goal: "打开阅读器，进入文章列表".into(),
        user_request: Some("打开阅读器".into()),
        ..config()
    }
}

fn chooser() -> Observation {
    Observation {
        key: "modal/1".into(),
        window_key: "system/4".into(),
        system_window: true,
        package: "android".into(),
        text: String::new(),
        width: 1080,
        height: 2400,
        targets: [
            ("1".into(), "打开方式".into()),
            ("2".into(), "阅读器".into()),
            ("3".into(), "仅此一次".into()),
            ("4".into(), "始终".into()),
        ]
        .into(),
        controls: ["2", "3", "4"]
            .into_iter()
            .map(|id| {
                (
                    id.into(),
                    Control {
                        clickable: true,
                        ..Default::default()
                    },
                )
            })
            .collect(),
        ..Default::default()
    }
}

fn launch(isolated: bool) -> Agent {
    let mut a = Agent::new(Config {
        launch: "sample.reader".into(),
        ..task(isolated)
    });
    dispatched(a.advance(Event::Start), "launch");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    a
}

#[test]
fn launch_can_pause_at_a_chooser_then_proceed_only_to_the_bound_destination() {
    for isolated in [false, true] {
        let mut a = launch(isolated);
        let messages = request(a.advance(observed(chooser())), false);
        let state: Value = serde_json::from_str(&messages[1].content).unwrap();
        assert_eq!(state["surface"]["app_handoff"], true);
        for tool in ["read_screen", "tap", "observe_image", "swipe"] {
            assert!(
                state["available_tools"]
                    .as_array()
                    .unwrap()
                    .contains(&json!(tool))
            );
        }
        rejected(a.advance(tap(2)), "read_required");
        assert_eq!(
            read(&mut a, chooser())["elements"][1]["actions"],
            json!(["tap"])
        );
        rejected(a.advance(finish()), "not_verified");
        dispatched(a.advance(tap(2)), "tap");
        reobserve(a.advance(executed(Dispatch::Dispatched)));
        let mut next = chooser();
        next.key = "modal/2".into();
        next.controls.get_mut("2").unwrap().selected = true;
        result(a.advance(observed(next.clone())), true, "dispatched");
        rejected(a.advance(tap(3)), "read_required");
        read(&mut a, next);
        dispatched(
            a.advance(call("tap", json!({"id":3,"intent":"navigate"}))),
            "tap",
        );
        reobserve(a.advance(executed(Dispatch::Dispatched)));
        frame_retry(
            &mut a,
            Observation {
                package: "unrelated.app".into(),
                ..screen("other")
            },
            FRAME_DELAYS[0],
        );
        let mut page = screen("reader");
        page.has_image = isolated;
        result(a.advance(observed(page.clone())), true, "dispatched");
        rejected(a.advance(finish()), "not_verified");
        read(&mut a, page);
        terminal(a.advance(finish()), Terminal::ModelReportedComplete);
        assert_eq!(a.steps, 3);
    }
}

#[test]
fn only_one_time_semantic_buttons_are_automatic_on_a_system_dialog() {
    for (pkg, title, label) in [
        ("com.miui.securitycenter", "浏览器尝试打开美团", "允许"),
        ("com.android.systemui", "是否要打开阅读器？", "打开"),
        ("android", "是否允许跳转至阅读器？", "继续"),
        ("com.android.intentresolver", "Open with", "Just once"),
        (
            "com.google.android.intentresolver",
            "Complete action using",
            "Reader",
        ),
    ] {
        let mut o = chooser();
        o.package = pkg.into();
        o.targets = [
            ("1".into(), title.into()),
            ("2".into(), label.into()),
            ("3".into(), "取消".into()),
        ]
        .into();
        let mut a = bound(task(false), o.clone());
        rejected(a.advance(tap(1)), "precondition");
        rejected(
            a.advance(call("swipe", json!({"direction":"up"}))),
            "precondition",
        );
        rejected(
            a.advance(call("long_press", json!({"id":2}))),
            "precondition",
        );
        dispatched(a.advance(tap(2)), "tap");
    }
    let mut a = bound(task(false), chooser());
    prompt(a.advance(tap(4)), Prompt::Confirm);
    reobserve(a.advance(answer("")));
    let mut changed = chooser();
    changed.targets.insert("2".into(), "另一个应用".into());
    assert!(!matches!(
        a.advance(observed(changed)),
        Effect::Dispatch { .. }
    ));
    assert_eq!(a.steps, 0);
}

#[test]
fn a_dialog_lists_only_dispatchable_taps_and_does_not_silently_remember_them() {
    let mut o = chooser();
    o.targets = [
        ("1".into(), "浏览器请求跳转到阅读器".into()),
        ("2".into(), "允许".into()),
        ("3".into(), "记住我的选择".into()),
        ("4".into(), "了解详情".into()),
    ]
    .into();
    o.controls.get_mut("2").unwrap().long_clickable = true;
    o.controls.get_mut("3").unwrap().checked = Some(false);
    let mut a = requested(task(false), o.clone());
    let data = read(&mut a, o.clone());
    assert_eq!(data["elements"][1]["actions"], json!(["tap"]));
    assert!(data["elements"][2]["actions"].is_null());
    assert!(data["elements"][3]["actions"].is_null());
    dispatched(a.advance(tap(2)), "tap");

    o.controls.get_mut("3").unwrap().checked = Some(true);
    let mut a = bound(task(false), o);
    prompt(a.advance(tap(2)), Prompt::Confirm);
    let mut o = chooser();
    o.targets.insert("4".into(), "始终使用此应用打开".into());
    prompt(bound(task(false), o).advance(tap(4)), Prompt::Confirm);
}

#[test]
fn share_targets_and_ambiguous_choosers_are_not_open_with_prompts() {
    for (title, extra) in [
        ("选择一个应用", "分享至"),
        ("选择其他应用", "发送到"),
        ("Complete action using", "Share with"),
        ("打开方式", "分享到微信"),
        ("选择一个应用", ""),
    ] {
        let mut o = chooser();
        o.targets = [
            ("1".into(), title.into()),
            ("2".into(), "阅读器".into()),
            ("3".into(), extra.into()),
        ]
        .into();
        assert!(aries_policy::handoff(&o).is_none(), "{title} {extra}");
    }
    let mut ordinary = chooser();
    ordinary.targets.insert("1".into(), "选择一个应用".into());
    dispatched(bound(task(false), ordinary).advance(tap(2)), "tap");
}

#[test]
fn a_named_app_row_cannot_hide_a_different_action_from_smart_mode() {
    for (hint, description) in [("btn_send", ""), ("", "阅读器 立即支付")] {
        let mut o = chooser();
        let c = o.controls.get_mut("2").unwrap();
        c.action_hint = Some(hint.into());
        c.description = Some(description.into());
        let dialog = aries_policy::handoff(&o).expect("ordinary one-time button");
        assert!(!dialog.permits("2"));
    }
}

#[test]
fn no_disclosure_or_input_on_unknown_system_windows_or_permission_prompts() {
    for level in [Level::Smart, Level::Full, Level::Balanced] {
        for problem in [
            "password",
            "protected",
            "permission",
            "install",
            "background",
            "editable",
            "untrusted",
            "empty",
            "no_window",
            "blank",
            "disabled",
            "lock",
            "capture",
        ] {
            let mut o = chooser();
            match problem {
                "password" => o.text = "请输入密码".into(),
                "permission" => o.package = "com.android.permissioncontroller".into(),
                "install" => o.text = "是否安装此应用？".into(),
                "background" => o.host = true,
                "editable" => o.controls.get_mut("2").unwrap().editable = true,
                "untrusted" => o.package = "untrusted.app".into(),
                "empty" => o.controls.clear(),
                "no_window" => o.window_key.clear(),
                "blank" => {
                    o.targets.insert("1".into(), "通知中心".into());
                }
                "disabled" => o.controls.values_mut().for_each(|c| c.disabled = true),
                "lock" => o.text = "请解锁".into(),
                "capture" => o.text = "是否允许共享屏幕内容".into(),
                _ => o.protected = true,
            }
            let mut a = Agent::new(Config {
                level,
                ..task(false)
            });
            reobserve(a.advance(Event::Start));
            let msg = prompt(a.advance(observed(o)), Prompt::TakeOver);
            assert_eq!(msg, TaskMessage::SystemManual);
            assert_eq!(a.steps, 0);
        }
    }
}

#[test]
fn a_read_can_discover_a_new_modal_without_ever_exposing_the_host() {
    let host = Observation {
        host: true,
        ..screen("home")
    };
    let mut a = requested(task(false), host);
    let page = read(&mut a, chooser());
    assert_eq!(page["package"], "android");
    assert!(!page.to_string().contains("文章列表"));
    dispatched(a.advance(tap(2)), "tap");
}

#[test]
fn private_and_scoped_reads_keep_their_existing_boundaries() {
    let mut a = Agent::new(Config {
        goal: "打开美团看看首页".into(),
        launch: "com.sankuai.meituan".into(),
        inspect_app: Some("美团".into()),
        ..task(false)
    });
    dispatched(a.advance(Event::Start), "launch");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    for delay in FRAME_DELAYS {
        frame_retry(&mut a, chooser(), delay);
    }
    terminal(a.advance(observed(chooser())), Terminal::Stop);
}
