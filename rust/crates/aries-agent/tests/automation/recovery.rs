use super::*;

#[test]
fn launch_is_pinned_through_consent_and_capture_until_the_first_usable_frame() {
    let mut a = Agent::new(Config {
        launch: "com.tencent.mm".into(),
        isolated: true,
        ..config()
    });
    dispatched(a.advance(Event::Start), "launch");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    let target = Observation {
        package: "com.tencent.mm".into(),
        poor_tree: true,
        ..screen("target")
    };
    prompt(a.advance(observed(target.clone())), Prompt::Confirm);
    reobserve(a.advance(answer("")));
    frame_retry(&mut a, screen("wrong-after-consent"), 100);
    assert_eq!(
        a.advance(observed(target.clone())),
        Effect::Observe { image: true }
    );
    frame_retry(
        &mut a,
        Observation {
            has_image: true,
            ..screen("wrong-after-capture")
        },
        200,
    );
    assert_eq!(
        a.advance(observed(target.clone())),
        Effect::Observe { image: true }
    );
    let input = request(
        a.advance(observed(Observation {
            has_image: true,
            ..target
        })),
        false,
    );
    assert!(input[1].content.contains("com.tencent.mm"));
    assert!(!input[1].content.contains("sample.reader"));
    assert_eq!(a.steps, 1);
}

#[test]
fn empty_isolated_display_after_back_can_replan_without_using_a_main_screen() {
    let mut a = requested(
        Config {
            isolated: true,
            ..config()
        },
        Observation {
            has_image: true,
            ..screen("A")
        },
    );
    dispatched(a.advance(call("back", json!({}))), "back");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    let empty = Observation {
        key: "no-virtual-target".into(),
        ..Observation::default()
    };
    for delay in FRAME_DELAYS {
        frame_retry(&mut a, empty.clone(), delay);
    }
    let messages = request(a.advance(observed(empty)), false);
    let current: Value = serde_json::from_str(&messages[1].content).unwrap();
    assert_eq!(current["background"], true);
    assert!(current["surface"].is_null());
    rejected(a.advance(tap(1)), "no_surface");
    assert_eq!(
        a.advance(call("launch", json!({"app":"时钟"}))),
        Effect::Resolve {
            app: "时钟".into()
        }
    );
    assert_eq!(a.steps, 1);
}

#[test]
fn brief_window_gaps_do_not_accumulate_across_decisions() {
    let mut a = ready();
    for step in 1..=5 {
        prompt(
            a.advance(call("interact", json!({"message":"时间"}))),
            Prompt::Input,
        );
        reobserve(a.advance(answer("07:30")));
        for delay in FRAME_DELAYS {
            frame_retry(&mut a, Observation::default(), delay);
        }
        let input = result(
            a.advance(observed(screen(&step.to_string()))),
            true,
            "answered",
        );
        assert_eq!(input["data"]["answer"], "07:30");
    }
    read(&mut a, screen("5"));
    dispatched(a.advance(tap(1)), "tap");
    assert_eq!(a.steps, 0);
}

#[test]
fn target_replanning_and_frame_retries_are_independent_and_bounded() {
    let mut a = ready();
    for (i, millis) in [0, 150, 300, 600].into_iter().enumerate() {
        dispatched(a.advance(tap(1)), "tap");
        let next = a.advance(executed(Dispatch::Stale));
        if millis == 0 {
            reobserve(next);
        } else {
            assert_eq!(next, Effect::Wait { millis });
            reobserve(a.advance(Event::Wake));
        }
        for delay in FRAME_DELAYS {
            frame_retry(&mut a, Observation::default(), delay);
        }
        let o = screen(&i.to_string());
        rejected(a.advance(observed(o.clone())), "stale");
        // A new user answer resets the model's progress budget, not the stale target budget.
        prompt(
            a.advance(call("interact", json!({"message":"目标"}))),
            Prompt::Input,
        );
        reobserve(a.advance(answer("详情")));
        result(a.advance(observed(o.clone())), true, "answered");
        read(&mut a, o);
    }
    dispatched(a.advance(tap(1)), "tap");
    terminal(a.advance(executed(Dispatch::Stale)), Terminal::Stop);
    assert_eq!(a.steps, 0);
}

#[test]
fn missing_frames_do_not_consume_steps_or_lose_the_tool_error() {
    let mut a = ready();
    dispatched(a.advance(tap(1)), "tap");
    reobserve(a.advance(executed(Dispatch::TargetNotFound)));
    for delay in FRAME_DELAYS {
        frame_retry(&mut a, Observation::default(), delay);
    }
    rejected(a.advance(observed(screen("B"))), "not_found");
    dispatched(a.advance(scroll()), "swipe");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    frame_retry(&mut a, Observation::default(), 100);
    result(a.advance(observed(screen("C"))), true, "dispatched");
    read(&mut a, screen("C"));
    rejected(a.advance(finish()), "not_verified");
    rejected(a.advance(tap(42)), "read_required");
    assert_eq!(a.steps, 1);
}

#[test]
fn unavailable_frame_invalidates_prior_approval_even_if_same_window_returns() {
    for query in [false, true] {
        let op = || {
            if query {
                call("get_current_package", json!({}))
            } else {
                tap(2)
            }
        };
        let mut a = ready();
        prompt(a.advance(op()), Prompt::Confirm);
        reobserve(a.advance(answer("")));
        reobserve(a.advance(observed(Observation::default())));
        rejected(a.advance(observed(screen("A"))), "stale");
        read(&mut a, screen("A"));
        prompt(a.advance(op()), Prompt::Confirm);
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn pause_after_approval_and_before_recheck_does_not_dispatch() {
    let mut a = ready();
    prompt(a.advance(tap(2)), Prompt::Confirm);
    reobserve(a.advance(answer("")));
    assert_eq!(a.advance(Event::Pause), Effect::Paused);
    reobserve(a.advance(Event::Resume));
    rejected(a.advance(observed(screen("A"))), "interrupted");
    read(&mut a, screen("A"));
    prompt(a.advance(tap(2)), Prompt::Confirm);
    assert_eq!(a.steps, 0);
}

#[test]
fn visible_target_and_image_are_rechecked_even_with_matching_host_signature() {
    let old = Observation {
        has_image: true,
        ..screen("A")
    };
    let mut label_changed = old.clone();
    label_changed.targets.insert("2".into(), "删除".into());
    for new in [
        label_changed,
        Observation {
            package: "other.app".into(),
            ..old.clone()
        },
        Observation {
            protected: true,
            ..old.clone()
        },
        Observation {
            has_image: false,
            ..old.clone()
        },
        Observation {
            width: 123,
            ..old.clone()
        },
        Observation {
            host: true,
            ..old.clone()
        },
    ] {
        let mut a = bound(config(), old.clone());
        prompt(a.advance(tap(2)), Prompt::Confirm);
        assert_eq!(a.advance(answer("")), Effect::Observe { image: true });
        reobserve(a.advance(observed(new)));
        rejected(a.advance(observed(screen("B"))), "stale");
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn interrupted_image_request_repeats_read_policy_before_capture() {
    let mut a = ready();
    assert_eq!(a.advance(image()), Effect::Observe { image: true });
    frame_retry(&mut a, Observation::default(), 100);
    assert_eq!(
        a.advance(observed(screen("A"))),
        Effect::Observe { image: true }
    );
    frame_retry(&mut a, Observation::default(), 200);
    let private = Observation {
        package: "com.tencent.mm".into(),
        ..screen("B")
    };
    prompt(a.advance(observed(private.clone())), Prompt::Confirm);
    reobserve(a.advance(answer("")));
    // The old screenshot request cannot follow the user to a different app.
    rejected(a.advance(observed(private)), "image_unavailable");
    assert_eq!(a.steps, 0);
}

#[test]
fn transient_missing_isolated_frame_neither_switches_surfaces_nor_relaunches() {
    let mut a = bound(
        Config {
            isolated: true,
            ..config()
        },
        Observation {
            has_image: true,
            ..screen("A")
        },
    );
    dispatched(a.advance(tap(1)), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    frame_retry(
        &mut a,
        Observation {
            key: "no-target".into(),
            ..Observation::default()
        },
        100,
    );
    assert_eq!(
        a.advance(observed(screen("B"))),
        Effect::Observe { image: true }
    );
    frame_retry(&mut a, screen("B"), 200);
    assert_eq!(
        a.advance(observed(screen("B"))),
        Effect::Observe { image: true }
    );
    result(
        a.advance(observed(Observation {
            has_image: true,
            ..screen("B")
        })),
        true,
        "dispatched",
    );
    assert_eq!(a.steps, 1);
}

#[test]
fn recovery_wait_can_be_paused_cancelled_or_timed_out_without_input() {
    let mut a = Agent::new(config());
    reobserve(a.advance(Event::Start));
    assert_eq!(
        a.advance(observed(Observation::default())),
        Effect::Wait { millis: 100 }
    );
    assert_eq!(a.advance(Event::Pause), Effect::Paused);
    assert_eq!(a.advance(Event::Wake), Effect::Paused);
    reobserve(a.advance(Event::Resume));
    frame_retry(&mut a, Observation::default(), 200);
    assert_eq!(
        a.advance(observed(Observation::default())),
        Effect::Wait { millis: 300 }
    );
    terminal(a.advance(Event::Cancel), Terminal::Cancelled);
    terminal(a.advance(Event::Wake), Terminal::Cancelled);
    assert_eq!(a.steps, 0);

    let mut b = Agent::new(config());
    reobserve(b.advance(Event::Start));
    assert_eq!(
        b.advance(observed(Observation::default())),
        Effect::Wait { millis: 100 }
    );
    terminal(b.advance(Event::Timeout), Terminal::Timeout);
    assert_eq!(b.steps, 0);
}

#[test]
fn unknown_outcomes_require_verification_even_when_capture_fails() {
    let mut a = ready();
    dispatched(a.advance(tap(1)), "tap");
    reobserve(a.advance(executed(Dispatch::OutcomeUnknown)));
    prompt(a.advance(observed(Observation::default())), Prompt::Verify);
    reobserve(a.advance(answer("")));
    frame_retry(&mut a, Observation::default(), 100);
    result(a.advance(observed(screen("A"))), true, "verified_by_user");
    read(&mut a, screen("A"));
    rejected(a.advance(tap(1)), "replay_blocked");
    assert_eq!(a.steps, 1);
}

const MISSING_TOOLS: &str = "已打开 Chrome 浏览器，但本次会话仅提供 launch/wait/note/interact/take_over，缺少读取屏幕（read_screen/observe_image）和点击（tap/long_press）等工具。请人工接管。";

#[test]
fn launch_refreshes_the_catalog_and_false_handoff_rechecks_without_an_input() {
    for isolated in [false, true] {
        let start = Observation {
            host: true,
            ..screen("host")
        };
        let target = Observation {
            package: "com.android.chrome".into(),
            has_image: isolated,
            ..screen("chrome")
        };
        let mut a = requested(
            Config {
                isolated,
                ..config()
            },
            start,
        );
        assert!(matches!(
            a.advance(call("launch", json!({"app":"com.android.chrome"}))),
            Effect::Resolve { .. }
        ));
        dispatched(
            a.advance(Event::Resolved {
                package: target.package.clone(),
            }),
            "launch",
        );
        reobserve(a.advance(executed(Dispatch::Dispatched)));
        let page = result(a.advance(observed(target.clone())), true, "dispatched");
        for name in ["read_screen", "observe_image", "tap", "long_press"] {
            assert!(
                page["data"]["available_tools"]
                    .as_array()
                    .unwrap()
                    .contains(&json!(name))
            );
        }
        reobserve(a.advance(call("take_over", json!({"message":MISSING_TOOLS}))));
        let out = request(a.advance(observed(target.clone())), false);
        let state: Value = serde_json::from_str(&out[1].content).unwrap();
        assert_eq!(state["previous_result"]["code"], "retry_tools");
        assert!(state["status"].as_str().unwrap().contains("read_screen"));
        assert!(
            state["available_tools"]
                .as_array()
                .unwrap()
                .contains(&json!("long_press"))
        );
        assert!(
            !out.iter()
                .any(|m| m.content.contains("请人工接管") || m.content.contains("文章列表"))
        );
        assert_eq!(a.steps, 1);
        read(&mut a, target);
        dispatched(a.advance(tap(1)), "tap");
    }
}

#[test]
fn stale_catalog_recovery_is_bounded_and_does_not_publish_the_host_or_answer_real_prompts() {
    for tool in ["take_over", "interact"] {
        let host = Observation {
            host: true,
            ..screen("host")
        };
        let mut a = requested(config(), host.clone());
        reobserve(a.advance(call(tool, json!({"message":"没有可用的点击工具，请接管"}))));
        let out = request(a.advance(observed(host)), false);
        let current: Value = serde_json::from_str(&out[1].content).unwrap();
        assert!(current["surface"].is_null());
        assert!(
            !out.iter()
                .any(|m| m.content.contains("sample.reader") || m.content.contains("read_screen"))
        );
        prompt(
            a.advance(call(tool, json!({"message":MISSING_TOOLS}))),
            if tool == "take_over" {
                Prompt::TakeOver
            } else {
                Prompt::Input
            },
        );
        assert_eq!(a.steps, 0);
    }
    let mut a = ready();
    prompt(
        a.advance(call(
            "take_over",
            json!({"message":"验证码需要手动处理，工具没有权限读取"}),
        )),
        Prompt::TakeOver,
    );
    let mut a = ready();
    prompt(
        a.advance(call(
            "interact",
            json!({"message":"缺少下载目录，要保存到哪里？"}),
        )),
        Prompt::Input,
    );
}

#[test]
fn returning_to_host_briefly_after_launch_does_not_downgrade_the_tool_list() {
    let mut a = ready();
    assert!(matches!(
        a.advance(call("wait", json!({"duration_ms":50}))),
        Effect::Wait { .. }
    ));
    reobserve(a.advance(Event::Wake));
    frame_retry(
        &mut a,
        Observation {
            host: true,
            ..screen("host")
        },
        100,
    );
    let out = request(a.advance(observed(screen("chrome"))), false);
    assert!(out[1].content.contains("read_screen"));
    assert_eq!(a.steps, 1);
}
