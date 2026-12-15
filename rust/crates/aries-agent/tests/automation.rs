//! Behavioral regressions for the shared engine on foreground and isolated surfaces. No phone or network required.
use aries_agent::Agent;
use aries_core::{Config, Dispatch, Effect, Event, Level, Observation, Prompt, Terminal};

#[path = "automation/recovery.rs"]
mod recovery;

fn config() -> Config {
    Config {
        run_id: "a".into(),
        goal: "查找资料".into(),
        ..Config::default()
    }
}
fn screen(key: &str) -> Observation {
    Observation {
        key: key.into(),
        package: "sample.reader".into(),
        width: 1080,
        height: 2400,
        text: "文章列表".into(),
        targets: [
            ("1".into(), "详情".into()),
            ("2".into(), "提交".into()),
            ("3".into(), "输入框".into()),
        ]
        .into(),
        ..Observation::default()
    }
}
fn observed(o: Observation) -> Event {
    Event::Observed { observation: o }
}
fn reply(s: &str) -> Event {
    Event::Reply { text: s.into() }
}
fn executed(r: Dispatch) -> Event {
    Event::Executed { result: r }
}
fn answer(text: &str) -> Event {
    Event::Answer {
        accepted: true,
        text: text.into(),
    }
}
fn messages(effect: Effect, image: bool) -> String {
    let Effect::Request {
        messages,
        image: attached,
        ..
    } = effect
    else {
        panic!("expected model request, got {effect:?}")
    };
    assert_eq!(attached, image);
    messages.last().unwrap().content.clone()
}
fn requested(c: Config, o: Observation) -> Agent {
    let img = o.has_image;
    let mut a = Agent::new(c);
    assert_eq!(a.advance(Event::Start), Effect::Observe { image: false });
    messages(a.advance(observed(o)), img);
    a
}
fn ready() -> Agent {
    requested(config(), screen("A"))
}
fn terminal(e: Effect, s: Terminal) {
    let Effect::Done { status, .. } = e else {
        panic!("expected terminal, got {e:?}")
    };
    assert_eq!(s, status);
}
fn prompt(e: Effect, p: Prompt) -> String {
    let Effect::Ask { kind, message } = e else {
        panic!("expected {p:?}, got {e:?}")
    };
    assert_eq!(p, kind);
    assert!(!message.is_empty());
    message
}
fn reobserve(e: Effect) {
    assert_eq!(e, Effect::Observe { image: false })
}
const FRAME_DELAYS: [u64; 6] = [100, 200, 300, 500, 800, 1000];
fn frame_retry(a: &mut Agent, o: Observation, millis: u64) {
    let steps = a.steps;
    assert_eq!(a.advance(observed(o)), Effect::Wait { millis });
    reobserve(a.advance(Event::Wake));
    assert_eq!(a.steps, steps);
}
fn exhaust_required_images(a: &mut Agent, o: Observation) {
    for delay in FRAME_DELAYS {
        frame_retry(a, o.clone(), delay);
        assert_eq!(
            a.advance(observed(o.clone())),
            Effect::Observe { image: true }
        );
    }
    prompt(a.advance(observed(o)), Prompt::TakeOver);
}
fn dispatched(e: Effect, name: &str) {
    let Effect::Dispatch { action, .. } = e else {
        panic!("expected dispatch, got {e:?}")
    };
    assert_eq!(action.name, name);
}
const TAP: &str = r#"do(action="Tap",id=1)"#;
const SUBMIT: &str = r#"do(action="Tap",id=2)"#;
const IMAGE: &str = r#"do(action="observe_image")"#;
const FINISH: &str = r#"finish(message="已找到")"#;
const SCROLL: &str = r#"do(action="Scroll",start=[500,800],end=[500,200],desc="浏览支付帮助")"#;

#[test]
fn invalid_target_repairs_from_new_observation() {
    let mut a = ready();
    reobserve(a.advance(reply("do(action=tap,id=42)")));
    let mut o = screen("B");
    o.text = "新界面".into();
    let input = messages(a.advance(observed(o)), false);
    assert!(input.contains("ID 不存在") && input.contains("新界面"));
    dispatched(a.advance(reply(TAP)), "tap");
    assert_eq!(a.steps, 0);
}
#[test]
fn missing_focus_is_actionable() {
    let mut a = ready();
    reobserve(a.advance(reply("do(action=Type,text=hello)")));
    assert!(messages(a.advance(observed(screen("A"))), false).contains("聚焦"));
    dispatched(a.advance(reply(TAP)), "tap");
}
#[test]
fn missing_coordinate_does_not_dispatch() {
    let mut a = ready();
    reobserve(a.advance(reply("do(action=tap)")));
    assert_eq!(a.steps, 0);
}
#[test]
fn unsupported_controls_and_conflicting_selectors_are_repaired() {
    for candidate in [
        "tap,id=1,element=[60,70]",
        "tap,element=[1,2],x=950",
        "type,text=test,id=7",
        "type,text=x,extra=y",
        "swipe,start=[1,2],end=[1,3],extra=44",
        "swipe,start=[1,2],end=[1,3],duration=-1",
        "back,text=x",
        "clipboard,set=test",
        "notify,text=test",
    ] {
        let mut o = screen("A");
        o.focused = true;
        let mut a = requested(config(), o);
        reobserve(a.advance(reply(&format!("do(action={candidate})"))));
        assert_eq!(a.steps, 0);
    }
}
#[test]
fn conflicting_swipe_coordinates_require_a_new_reply_before_any_device_io() {
    let mut a = ready();
    let feedback = messages(
        a.advance(reply("do(action=swipe,start=[1,2],end=[1,3],start_y=44)")),
        false,
    );
    assert!(feedback.contains("start 和 end"));
    assert_eq!(a.steps, 0);
    dispatched(
        a.advance(reply("do(action=Scroll,direction=down)")),
        "swipe",
    );
}
#[test]
fn device_refusals_before_dispatch_have_separate_repair_budget() {
    for r in [
        Dispatch::TargetNotFound,
        Dispatch::FocusRequired,
        Dispatch::InvalidArgument,
        Dispatch::Unsupported,
    ] {
        let mut a = ready();
        dispatched(a.advance(reply(TAP)), "tap");
        reobserve(a.advance(executed(r)));
        messages(a.advance(observed(screen("B"))), false);
        prompt(a.advance(reply("do(action=tap)")), Prompt::TakeOver);
        assert_eq!(a.steps, 0);
        reobserve(a.advance(answer("")));
    }
}
#[test]
fn unknown_outcome_verifies_before_another_model_request() {
    let mut a = ready();
    dispatched(a.advance(reply(TAP)), "tap");
    reobserve(a.advance(executed(Dispatch::OutcomeUnknown)));
    prompt(a.advance(observed(screen("B"))), Prompt::Verify);
    reobserve(a.advance(answer("")));
    assert!(messages(a.advance(observed(screen("B"))), false).contains("核查"));
    prompt(
        a.advance(reply("do(action=tap,id=1,desc=retry)")),
        Prompt::TakeOver,
    );
    assert_eq!(a.steps, 1);
}
#[test]
fn denied_is_terminal_even_after_retry_event() {
    let mut a = ready();
    dispatched(a.advance(reply(TAP)), "tap");
    let denied = a.advance(executed(Dispatch::Denied));
    terminal(denied.clone(), Terminal::Failed);
    assert_eq!(a.advance(reply(TAP)), denied);
}
#[test]
fn stale_target_can_be_replanned() {
    let mut a = ready();
    dispatched(a.advance(reply(TAP)), "tap");
    reobserve(a.advance(executed(Dispatch::Stale)));
    let mut o = screen("B");
    o.text = "界面二".into();
    assert!(messages(a.advance(observed(o)), false).contains("界面二"));
    dispatched(a.advance(reply(TAP)), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    messages(a.advance(observed(screen("C"))), false);
    terminal(a.advance(reply(FINISH)), Terminal::ModelReportedComplete);
    assert_eq!(a.steps, 1);
}
#[test]
fn consecutive_unstable_frames_offer_takeover() {
    let mut a = Agent::new(config());
    reobserve(a.advance(Event::Start));
    for delay in FRAME_DELAYS {
        frame_retry(&mut a, Observation::default(), delay);
    }
    prompt(
        a.advance(observed(Observation::default())),
        Prompt::TakeOver,
    );
    reobserve(a.advance(answer("")));
    messages(a.advance(observed(screen("ok"))), false);
}
#[test]
fn single_window_change_never_spends_a_step() {
    let mut a = Agent::new(config());
    reobserve(a.advance(Event::Start));
    frame_retry(&mut a, Observation::default(), 100);
    messages(a.advance(observed(screen("stable"))), false);
    assert_eq!(a.steps, 0);
}
#[test]
fn no_effect_cannot_be_silently_replayed() {
    let mut a = ready();
    dispatched(a.advance(reply(TAP)), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    assert!(messages(a.advance(observed(screen("A"))), false).contains("未变化"));
    prompt(a.advance(reply(TAP)), Prompt::TakeOver);
}
#[test]
fn aliases_cannot_replay_a_swipe_that_did_not_move() {
    let mut a = ready();
    dispatched(
        a.advance(reply("do(action=Scroll,direction=down)")),
        "swipe",
    );
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    assert!(messages(a.advance(observed(screen("A"))), false).contains("未变化"));
    prompt(
        a.advance(reply(
            "Swipe(start_x=50%,start_y=76%,end_x=50%,end_y=26%,duration=300)",
        )),
        Prompt::TakeOver,
    );
    assert_eq!(a.steps, 1);
}
#[test]
fn text_only_followup_is_not_evidence_that_an_image_based_action_worked() {
    let before = Observation {
        has_image: true,
        content_key: "A".into(),
        ..screen("A-with-image")
    };
    let mut a = requested(config(), before);
    dispatched(a.advance(reply(TAP)), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    frame_retry(&mut a, Observation::default(), 100);
    assert!(messages(a.advance(observed(screen("A"))), false).contains("未变化"));
    prompt(a.advance(reply(TAP)), Prompt::TakeOver);
}

#[test]
fn transient_preflight_failure_cannot_erase_the_last_unverified_input() {
    let mut a = ready();
    dispatched(a.advance(reply(TAP)), "tap");
    reobserve(a.advance(executed(Dispatch::OutcomeUnknown)));
    prompt(a.advance(observed(screen("A"))), Prompt::Verify);
    reobserve(a.advance(answer("")));
    messages(a.advance(observed(screen("A"))), false);
    dispatched(a.advance(reply(SCROLL)), "swipe");
    reobserve(a.advance(executed(Dispatch::Stale)));
    messages(a.advance(observed(screen("A"))), false);
    prompt(a.advance(reply(TAP)), Prompt::TakeOver);
}

#[test]
fn changing_coordinate_format_does_not_reauthorize_a_repeat() {
    let mut a = ready();
    prompt(
        a.advance(reply("do(action=tap,element=[20,30])")),
        Prompt::Confirm,
    );
    reobserve(a.advance(answer("")));
    dispatched(a.advance(observed(screen("A"))), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    messages(a.advance(observed(screen("A"))), false);
    prompt(
        a.advance(reply("do(action=tap,element=[20.0, 30.0])")),
        Prompt::TakeOver,
    );
}

#[test]
fn image_substep_works_on_last_action_step() {
    let mut a = requested(
        Config {
            max_steps: 1,
            ..config()
        },
        screen("A"),
    );
    assert_eq!(a.advance(reply(IMAGE)), Effect::Observe { image: true });
    let mut o = screen("A");
    o.has_image = true;
    messages(a.advance(observed(o)), true);
    assert_eq!(a.steps, 0);
    dispatched(a.advance(reply(TAP)), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    messages(a.advance(observed(screen("B"))), false);
    terminal(a.advance(reply(FINISH)), Terminal::ModelReportedComplete);
}
#[test]
fn already_attached_image_is_reused_across_surfaces_and_aliases() {
    for isolated in [false, true] {
        let mut a = Agent::new(Config {
            isolated,
            ..config()
        });
        reobserve(a.advance(Event::Start));
        let mut o = screen("poor");
        o.poor_tree = true;
        assert_eq!(
            a.advance(observed(o.clone())),
            Effect::Observe { image: true }
        );
        o.has_image = true;
        messages(a.advance(observed(o)), true);
        assert!(messages(a.advance(reply("do(action=screenshot)")), true).contains("已"));
        assert_eq!(a.steps, 0);
        terminal(a.advance(reply(FINISH)), Terminal::ModelReportedComplete);
    }
}
#[test]
fn repeated_image_request_offers_help_with_no_step_leak() {
    let mut a = ready();
    assert_eq!(a.advance(reply(IMAGE)), Effect::Observe { image: true });
    let mut o = screen("B");
    o.has_image = true;
    messages(a.advance(observed(o)), true);
    messages(a.advance(reply(IMAGE)), true);
    prompt(a.advance(reply(IMAGE)), Prompt::TakeOver);
    assert_eq!(a.steps, 0);
}
#[test]
fn missing_image_with_text_uses_text_once() {
    let mut a = ready();
    assert_eq!(a.advance(reply(IMAGE)), Effect::Observe { image: true });
    assert!(messages(a.advance(observed(screen("A"))), false).contains("截图不可用"));
    prompt(a.advance(reply(IMAGE)), Prompt::TakeOver);
    assert_eq!(a.steps, 0);
}
#[test]
fn unreadable_screen_never_guesses_coordinates() {
    let mut a = ready();
    assert_eq!(a.advance(reply(IMAGE)), Effect::Observe { image: true });
    let mut o = screen("A");
    o.text.clear();
    o.poor_tree = true;
    exhaust_required_images(&mut a, o);
}
#[test]
fn virtual_screen_requires_its_own_image() {
    let mut a = Agent::new(Config {
        isolated: true,
        ..config()
    });
    reobserve(a.advance(Event::Start));
    assert_eq!(
        a.advance(observed(screen("A"))),
        Effect::Observe { image: true }
    );
    exhaust_required_images(&mut a, screen("A"));
}
#[test]
fn virtual_display_without_a_target_allows_only_launch_or_metadata() {
    let mut a = requested(
        Config {
            isolated: true,
            ..config()
        },
        Observation {
            key: "empty".into(),
            ..Observation::default()
        },
    );
    reobserve(a.advance(reply(SCROLL)));
    messages(
        a.advance(observed(Observation {
            key: "empty".into(),
            ..Observation::default()
        })),
        false,
    );
    assert_eq!(
        a.advance(reply("do(action=Launch,app=Browser)")),
        Effect::Resolve {
            app: "Browser".into()
        }
    );
}
#[test]
fn host_content_is_never_automated() {
    let mut a = requested(
        config(),
        Observation {
            host: true,
            ..screen("host")
        },
    );
    reobserve(a.advance(reply(TAP)));
    assert_eq!(a.steps, 0);
}
#[test]
fn note_is_scoped_and_does_not_use_a_device_step() {
    let mut a = ready();
    let msg = messages(a.advance(reply("do(action=Note,text=blue)")), false);
    assert!(msg.contains("笔记：blue"));
    assert_eq!(a.steps, 0);
    terminal(a.advance(reply(FINISH)), Terminal::ModelReportedComplete);
    let mut other = ready();
    assert!(!messages(other.advance(reply("do(action=Note,text=red)")), false).contains("blue"));
}
#[test]
fn interaction_can_be_answered_in_the_same_virtual_session() {
    let mut o = screen("A");
    o.has_image = true;
    let mut a = requested(
        Config {
            isolated: true,
            ..config()
        },
        o.clone(),
    );
    assert_eq!(
        prompt(
            a.advance(reply("do(action=interact,text=时间)")),
            Prompt::Input
        ),
        "时间"
    );
    prompt(a.advance(answer(" ")), Prompt::Input);
    reobserve(a.advance(answer("明早")));
    assert!(messages(a.advance(observed(o)), true).contains("明早"));
    assert_eq!(a.steps, 0);
}
#[test]
fn answer_reaches_the_model_after_a_stale_window_and_is_not_repeated_as_new_input() {
    let mut a = ready();
    prompt(
        a.advance(reply("do(action=interact,message=出发地)")),
        Prompt::Input,
    );
    reobserve(a.advance(answer("上海虹桥")));
    // Re-entering the target can produce a transient null window before the host settles.
    frame_retry(&mut a, Observation::default(), 100);
    let mut o = screen("B");
    o.poor_tree = true;
    assert_eq!(
        a.advance(observed(o.clone())),
        Effect::Observe { image: true }
    );
    let message = messages(a.advance(observed(o)), false);
    assert!(message.contains("截图不可用"));
    assert!(message.contains("用户补充：上海虹桥"));
    let retry = messages(a.advance(reply("invalid")), false);
    assert!(retry.contains("用户补充：上海虹桥"));
    let current = messages(a.advance(reply("do(action=note,text=已记下)")), false);
    assert!(!current.contains("用户补充：上海虹桥"));
    assert_eq!(a.steps, 0);
}

#[test]
fn unknown_api_is_not_executed_and_model_can_replan() {
    let mut a = ready();
    reobserve(a.advance(reply(
        r#"do(action="call_api",url="https://invalid.invalid")"#,
    )));
    assert!(messages(a.advance(observed(screen("A"))), false).contains("未注册"));
    dispatched(a.advance(reply(SCROLL)), "swipe");
}
#[test]
fn approved_tools_are_bound_to_one_frame_and_do_not_dispatch_inputs() {
    for name in ["get_current_package", "get_page_info"] {
        for level in [Level::Cautious, Level::Balanced, Level::Convenient] {
            let mut a = requested(Config { level, ..config() }, screen("A"));
            let call = format!("do(action=call_api,name={name})");
            assert!(prompt(a.advance(reply(&call)), Prompt::Confirm).contains("sample.reader"));
            reobserve(a.advance(answer("")));
            let response = messages(a.advance(observed(screen("A"))), false);
            assert!(response.contains(&format!("{name} 返回：sample.reader")));
            assert_eq!(a.steps, 0);
            prompt(a.advance(reply(&call)), Prompt::Confirm);
            terminal(
                a.advance(Event::Answer {
                    accepted: false,
                    text: String::new(),
                }),
                Terminal::Cancelled,
            );
        }
    }
}

#[test]
fn tool_requests_do_not_reuse_approval_after_target_changes_or_accept_urls() {
    let mut a = ready();
    prompt(
        a.advance(reply("do(action=call_api,name=get_current_package)")),
        Prompt::Confirm,
    );
    reobserve(a.advance(answer("")));
    reobserve(a.advance(observed(screen("B"))));
    let fresh = messages(a.advance(observed(screen("B"))), false);
    assert!(!fresh.contains("get_current_package 返回"));
    reobserve(a.advance(reply(
        r#"do(action=call_api,name=get_page_info,url="https://invalid.invalid")"#,
    )));
    let denied = messages(a.advance(observed(screen("B"))), false);
    assert!(denied.contains("未注册"));
    assert_eq!(a.steps, 0);
}

#[test]
fn tools_never_query_the_host_or_an_empty_virtual_display() {
    for o in [
        Observation {
            host: true,
            ..screen("host")
        },
        Observation {
            key: "no-virtual-target".into(),
            ..Observation::default()
        },
    ] {
        let mut a = requested(
            Config {
                isolated: true,
                ..config()
            },
            o,
        );
        reobserve(a.advance(reply("do(action=call_api,name=get_page_info)")));
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn manual_hand_off_can_resume_or_cancel() {
    for accepted in [true, false] {
        let mut a = ready();
        assert_eq!(
            prompt(
                a.advance(reply("do(action=take_over,message=手动完成)")),
                Prompt::TakeOver
            ),
            "手动完成"
        );
        let response = a.advance(Event::Answer {
            accepted,
            text: String::new(),
        });
        if accepted {
            reobserve(response)
        } else {
            terminal(response, Terminal::Cancelled)
        }
    }
}

#[test]
fn changes_need_explicit_consent_even_in_convenient_mode() {
    for level in [Level::Cautious, Level::Balanced, Level::Convenient] {
        let mut a = requested(Config { level, ..config() }, screen("A"));
        assert!(prompt(a.advance(reply(SUBMIT)), Prompt::Confirm).contains("提交"));
        reobserve(a.advance(answer("")));
        dispatched(a.advance(observed(screen("A"))), "tap");
        reobserve(a.advance(executed(Dispatch::Dispatched)));
        messages(a.advance(observed(screen("B"))), false);
        prompt(a.advance(reply(SUBMIT)), Prompt::Confirm);
    }
}
#[test]
fn confirmation_rechecks_the_same_image_before_dispatch() {
    let mut o = screen("A");
    o.has_image = true;
    let mut a = requested(config(), o.clone());
    prompt(a.advance(reply(SUBMIT)), Prompt::Confirm);
    assert_eq!(a.advance(answer("")), Effect::Observe { image: true });
    dispatched(a.advance(observed(o)), "tap");
}
#[test]
fn changed_page_consumes_approval_without_dispatch() {
    let mut a = ready();
    prompt(a.advance(reply(SUBMIT)), Prompt::Confirm);
    reobserve(a.advance(answer("")));
    reobserve(a.advance(observed(screen("B"))));
    let feedback = messages(a.advance(observed(screen("B"))), false);
    assert!(feedback.contains("授权失效"));
    prompt(a.advance(reply(SUBMIT)), Prompt::Confirm);
    assert_eq!(a.steps, 0);
}
#[test]
fn explicit_rejection_cannot_replan() {
    let mut a = ready();
    prompt(a.advance(reply(SUBMIT)), Prompt::Confirm);
    terminal(
        a.advance(Event::Answer {
            accepted: false,
            text: "".into(),
        }),
        Terminal::Cancelled,
    );
    terminal(a.advance(reply(TAP)), Terminal::Cancelled);
}
#[test]
fn configuration_levels_control_reading_and_editing_independently() {
    for (level, confirmed) in [
        (Level::Cautious, true),
        (Level::Balanced, true),
        (Level::Convenient, false),
    ] {
        let mut o = screen("A");
        o.focused = true;
        let mut a = requested(Config { level, ..config() }, o);
        let result = a.advance(reply("do(action=Type,id=3,text=hello)"));
        if confirmed {
            prompt(result, Prompt::Confirm);
        } else {
            dispatched(result, "type")
        }
    }
}
#[test]
fn ordinary_settings_and_help_lists_scroll() {
    for pkg in ["com.android.settings", "normal.app"] {
        let o = Observation {
            package: pkg.into(),
            text: "支付帮助\nPasswords & accounts".into(),
            ..screen("A")
        };
        let mut a = requested(config(), o);
        dispatched(a.advance(reply(SCROLL)), "swipe");
    }
}
#[test]
fn horizontal_swipes_without_descriptions_keep_their_approval_policy() {
    for raw in [
        "Swipe(direction=left)",
        "do(action=Swipe,start=[240,500],end=[760,500])",
    ] {
        let mut a = requested(
            Config {
                require_description: true,
                ..config()
            },
            screen("A"),
        );
        let text = prompt(a.advance(reply(raw)), Prompt::Confirm);
        assert!(text.contains("滑到"));
        assert_eq!(a.steps, 0);
        reobserve(a.advance(answer("")));
        let effect = a.advance(observed(screen("A")));
        let Effect::Dispatch {
            swipe: Some(plan), ..
        } = effect
        else {
            panic!("expected a confirmed gesture");
        };
        assert!(plan.scroll.is_none());
        assert_eq!(plan.start_y, plan.end_y);
        assert_ne!(plan.start_x, plan.end_x);
    }
}
#[test]
fn tap_disguised_as_swipe_requires_confirmation() {
    let mut a = ready();
    prompt(
        a.advance(reply("do(action=swipe,start=[500,500],end=[500,500])")),
        Prompt::Confirm,
    );
}
#[test]
fn launch_shortcut_and_model_use_same_decisions() {
    for pkg in [
        "com.android.settings",
        "com.android.permissioncontroller",
        "sample.app",
    ] {
        for level in [Level::Balanced, Level::Cautious] {
            let mut direct = Agent::new(Config {
                launch: pkg.into(),
                level,
                ..config()
            });
            let shortcut = direct.advance(Event::Start);
            let mut model = requested(Config { level, ..config() }, screen("A"));
            assert!(matches!(
                model.advance(reply("do(action=launch,app=App)")),
                Effect::Resolve { .. }
            ));
            let proposed = model.advance(Event::Resolved {
                package: pkg.into(),
            });
            match shortcut {
                Effect::Dispatch { action, .. } => {
                    assert_eq!(action.field("package"), pkg);
                    dispatched(proposed, "launch");
                }
                Effect::Ask {
                    kind: Prompt::Confirm,
                    ..
                } => {
                    assert_eq!(pkg, "com.android.settings");
                    prompt(proposed, Prompt::Confirm);
                    dispatched(direct.advance(answer("")), "launch");
                    reobserve(direct.advance(executed(Dispatch::Dispatched)));
                    messages(
                        direct.advance(observed(Observation {
                            package: pkg.into(),
                            ..screen("B")
                        })),
                        false,
                    );
                }
                _ => {
                    assert_eq!(pkg, "com.android.permissioncontroller");
                    terminal(shortcut, Terminal::Failed);
                    terminal(proposed, Terminal::Failed);
                }
            }
        }
    }
}
#[test]
fn wrong_foreground_after_launch_does_not_go_to_model() {
    let mut a = Agent::new(Config {
        launch: "com.android.settings".into(),
        ..config()
    });
    dispatched(a.advance(Event::Start), "launch");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    for delay in FRAME_DELAYS {
        frame_retry(&mut a, screen("wrong"), delay);
    }
    prompt(a.advance(observed(screen("wrong"))), Prompt::TakeOver);
    reobserve(a.advance(answer("")));
    frame_retry(&mut a, screen("still-wrong"), 100);
    let o = Observation {
        package: "com.android.settings".into(),
        ..screen("right")
    };
    messages(a.advance(observed(o)), false);
    assert_eq!(a.steps, 1);
}
#[test]
fn cloud_read_consent_precedes_screenshot_for_private_packages() {
    let mut a = Agent::new(config());
    reobserve(a.advance(Event::Start));
    let o = Observation {
        package: "com.tencent.mm".into(),
        poor_tree: true,
        ..screen("A")
    };
    assert!(prompt(a.advance(observed(o.clone())), Prompt::Confirm).contains("云端"));
    reobserve(a.advance(answer("")));
    assert_eq!(a.advance(observed(o)), Effect::Observe { image: true });
}
#[test]
fn contact_consent_never_approves_an_action() {
    let mut a = Agent::new(config());
    reobserve(a.advance(Event::Start));
    let o = Observation {
        package: "com.android.contacts".into(),
        ..screen("A")
    };
    prompt(a.advance(observed(o.clone())), Prompt::Confirm);
    reobserve(a.advance(answer("")));
    messages(a.advance(observed(o)), false);
    prompt(a.advance(reply(SUBMIT)), Prompt::Confirm);
}
#[test]
fn protected_data_is_checked_before_request_or_screenshot() {
    for o in [
        Observation {
            protected: true,
            ..screen("A")
        },
        Observation {
            package: "com.android.systemui".into(),
            ..screen("A")
        },
        Observation {
            text: "请输入验证码".into(),
            poor_tree: true,
            ..screen("A")
        },
    ] {
        let mut a = Agent::new(Config {
            level: Level::Convenient,
            ..config()
        });
        reobserve(a.advance(Event::Start));
        prompt(a.advance(observed(o)), Prompt::TakeOver);
        assert_eq!(a.steps, 0);
    }
}
#[test]
fn confirmation_cannot_override_sensitive_target() {
    let mut o = screen("A");
    o.targets.insert("2".into(), "确认转账".into());
    let mut a = requested(config(), o);
    prompt(a.advance(reply(SUBMIT)), Prompt::TakeOver);
    reobserve(a.advance(answer("")));
}
#[test]
fn resumed_confirmation_and_cancel_are_idempotent() {
    let mut a = ready();
    let question = a.advance(reply(SUBMIT));
    assert_eq!(a.advance(Event::Pause), Effect::Paused);
    assert_eq!(a.advance(Event::Pause), Effect::Paused);
    assert_eq!(a.advance(Event::Resume), question);
    terminal(a.advance(Event::Cancel), Terminal::Cancelled);
    terminal(a.advance(answer("")), Terminal::Cancelled);
}
#[test]
fn paused_request_refreshes_without_replaying_output() {
    let mut a = ready();
    assert_eq!(a.advance(Event::Pause), Effect::Paused);
    assert_eq!(a.advance(reply(TAP)), Effect::Paused);
    reobserve(a.advance(Event::Resume));
    assert_eq!(a.steps, 0);
}
#[test]
fn pause_during_dispatch_treats_the_operation_as_uncertain() {
    let mut a = ready();
    dispatched(a.advance(reply(TAP)), "tap");
    assert_eq!(a.advance(Event::Pause), Effect::Paused);
    reobserve(a.advance(Event::Resume));
    prompt(a.advance(observed(screen("A"))), Prompt::Verify);
}
#[test]
fn wait_and_input_have_explicit_timeout_states() {
    let mut a = ready();
    assert_eq!(
        a.advance(reply("do(action=wait,duration=70s)")),
        Effect::Wait { millis: 70000 }
    );
    terminal(a.advance(Event::Timeout), Terminal::Stop);
    let mut b = ready();
    prompt(
        b.advance(reply("do(action=interact,message=when)")),
        Prompt::Input,
    );
    terminal(b.advance(Event::Timeout), Terminal::Stop);
}
#[test]
fn wait_does_not_claim_success_and_reobserves() {
    let mut a = ready();
    assert_eq!(
        a.advance(reply("do(action=wait,duration=200ms)")),
        Effect::Wait { millis: 200 }
    );
    reobserve(a.advance(Event::Wake));
    assert_eq!(a.steps, 1);
}
#[test]
fn custom_parse_budget_requires_description_on_every_repair() {
    let mut a = requested(
        Config {
            max_parse_repairs: 2,
            require_description: true,
            ..config()
        },
        screen("A"),
    );
    for _ in 0..2 {
        assert!(messages(a.advance(reply(TAP)), false).contains("desc"));
    }
    terminal(a.advance(reply(TAP)), Terminal::Failed);
    assert_eq!(a.steps, 0);
}
#[test]
fn retryable_request_failures_follow_budget_and_server_delay() {
    let mut a = requested(
        Config {
            max_model_retries: 2,
            retry_delay_ms: 230,
            ..config()
        },
        screen("A"),
    );
    for (retry_after_ms, expected) in [(Some(470), 470), (None, 460)] {
        assert!(
            matches!(a.advance(Event::RequestFailed{retryable:true,retry_after_ms}),Effect::Request{delay_ms,..} if delay_ms==expected)
        );
    }
    terminal(
        a.advance(Event::RequestFailed {
            retryable: true,
            retry_after_ms: None,
        }),
        Terminal::Failed,
    );
    let mut other = ready();
    terminal(
        other.advance(Event::RequestFailed {
            retryable: false,
            retry_after_ms: None,
        }),
        Terminal::Failed,
    );
}
#[test]
fn unlimited_control_loops_have_a_total_bound() {
    let mut a = requested(
        Config {
            max_steps: 1,
            ..config()
        },
        screen("A"),
    );
    for _ in 0..8 {
        messages(a.advance(reply("do(action=note,text=x)")), false);
    }
    terminal(a.advance(reply("do(action=note,text=x)")), Terminal::Failed);
    assert_eq!(a.steps, 0);
}
#[test]
fn repair_count_zero_never_dispatches_or_loops() {
    let mut a = requested(
        Config {
            max_action_repairs: 0,
            ..config()
        },
        screen("A"),
    );
    prompt(a.advance(reply("do(action=Type,text=x)")), Prompt::TakeOver);
}
#[test]
fn unexpected_events_fail_closed() {
    let mut a = ready();
    terminal(a.advance(executed(Dispatch::Dispatched)), Terminal::Failed);
    terminal(a.advance(Event::Start), Terminal::Failed);
}
#[test]
fn real_virtual_text_first_pass_after_prompt_is_not_a_capture_failure() {
    let mut a = Agent::new(Config {
        isolated: true,
        ..config()
    });
    reobserve(a.advance(Event::Start));
    for turn in 0..2 {
        assert_eq!(
            a.advance(observed(screen("A"))),
            Effect::Observe { image: true }
        );
        let msg = messages(
            a.advance(observed(Observation {
                has_image: true,
                ..screen("A")
            })),
            true,
        );
        if turn == 0 {
            prompt(
                a.advance(reply("do(action=interact,text=时间)")),
                Prompt::Input,
            );
            reobserve(a.advance(answer("明早")));
        } else {
            assert!(msg.contains("明早"));
        }
    }
    terminal(a.advance(reply(FINISH)), Terminal::ModelReportedComplete);
}

#[test]
fn full_runs_valid_writes_and_local_queries_without_approval_but_rechecks_the_target() {
    let mut o = screen("A");
    o.package = "com.tencent.mm".into();
    let mut a = requested(
        Config {
            level: Level::Full,
            cloud: true,
            ..config()
        },
        o.clone(),
    );
    reobserve(a.advance(reply("do(action=call_api,name=get_current_package)")));
    assert!(
        messages(a.advance(observed(o.clone())), false)
            .contains("get_current_package 返回：com.tencent.mm")
    );
    dispatched(a.advance(reply(SUBMIT)), "tap");
    reobserve(a.advance(executed(Dispatch::Stale)));
    assert_eq!(a.steps, 0);
    messages(a.advance(observed(screen("B"))), false);
    dispatched(a.advance(reply(SUBMIT)), "tap");
    reobserve(a.advance(executed(Dispatch::OutcomeUnknown)));
    prompt(a.advance(observed(screen("B"))), Prompt::Verify);
    assert_eq!(a.steps, 1);
    // A different run still uses its own policy.
    prompt(ready().advance(reply(SUBMIT)), Prompt::Confirm);
}

#[test]
fn full_never_invents_missing_input_or_approves_a_protected_window() {
    let cfg = Config {
        level: Level::Full,
        ..config()
    };
    let mut a = requested(cfg, screen("A"));
    prompt(
        a.advance(reply("do(action=interact,message=when)")),
        Prompt::Input,
    );
    reobserve(a.advance(answer("tomorrow")));
    let mut protected = screen("A");
    protected.protected = true;
    prompt(a.advance(observed(protected)), Prompt::TakeOver);
    assert_eq!(a.steps, 0);
}
