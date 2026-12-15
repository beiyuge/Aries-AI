use super::*;

#[test]
fn launch_is_pinned_through_consent_and_capture_until_the_first_usable_frame() {
    let mut a = Agent::new(Config {
        launch: "com.tencent.mm".into(),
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
    let input = messages(
        a.advance(observed(Observation {
            has_image: true,
            ..target
        })),
        true,
    );
    assert!(input.contains("com.tencent.mm"));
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
    dispatched(a.advance(reply("do(action=back)")), "back");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    let empty = Observation {
        key: "no-virtual-target".into(),
        ..Observation::default()
    };
    for delay in FRAME_DELAYS {
        frame_retry(&mut a, empty.clone(), delay);
    }
    assert!(messages(a.advance(observed(empty.clone())), false).contains("尚无目标"));
    reobserve(a.advance(reply(TAP)));
    messages(a.advance(observed(empty)), false);
    assert_eq!(
        a.advance(reply("do(action=Launch,app=时钟)")),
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
            a.advance(reply("do(action=interact,message=时间)")),
            Prompt::Input,
        );
        reobserve(a.advance(answer("07:30")));
        for delay in FRAME_DELAYS {
            frame_retry(&mut a, Observation::default(), delay);
        }
        let input = messages(a.advance(observed(screen(&step.to_string()))), false);
        assert!(input.contains("07:30"));
    }
    dispatched(a.advance(reply(TAP)), "tap");
    assert_eq!(a.steps, 0);
}

#[test]
fn target_replanning_and_frame_retries_are_independent_and_bounded() {
    let mut a = ready();
    for (i, millis) in [0, 150, 300, 600].into_iter().enumerate() {
        dispatched(a.advance(reply(TAP)), "tap");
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
        let input = messages(a.advance(observed(screen(&i.to_string()))), false);
        assert!(input.contains("重新定位"));
    }
    dispatched(a.advance(reply(TAP)), "tap");
    prompt(a.advance(executed(Dispatch::Stale)), Prompt::TakeOver);
    assert_eq!(a.steps, 0);
    reobserve(a.advance(answer("")));
    messages(a.advance(observed(screen("new"))), false);
    dispatched(a.advance(reply(TAP)), "tap");
    reobserve(a.advance(executed(Dispatch::Stale)));
}

#[test]
fn missing_frames_do_not_consume_action_repairs_or_lose_the_error() {
    let mut a = ready();
    dispatched(a.advance(reply(TAP)), "tap");
    reobserve(a.advance(executed(Dispatch::TargetNotFound)));
    for delay in FRAME_DELAYS {
        frame_retry(&mut a, Observation::default(), delay);
    }
    assert!(messages(a.advance(observed(screen("B"))), false).contains("目标不存在"));
    dispatched(a.advance(reply(SCROLL)), "swipe");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    frame_retry(&mut a, Observation::default(), 100);
    messages(a.advance(observed(screen("C"))), false);
    reobserve(a.advance(reply("do(action=tap,id=42)")));
    assert_eq!(a.steps, 1);
}

#[test]
fn unavailable_frame_invalidates_prior_approval_even_if_same_window_returns() {
    for request in [SUBMIT, "do(action=call_api,name=get_current_package)"] {
        let mut a = ready();
        prompt(a.advance(reply(request)), Prompt::Confirm);
        reobserve(a.advance(answer("")));
        reobserve(a.advance(observed(Observation::default())));
        let input = messages(a.advance(observed(screen("A"))), false);
        assert!(input.contains("授权失效"));
        assert!(!input.contains("get_current_package 返回"));
        prompt(a.advance(reply(request)), Prompt::Confirm);
        assert_eq!(a.steps, 0);
    }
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
    ] {
        let mut a = requested(config(), old.clone());
        prompt(a.advance(reply(SUBMIT)), Prompt::Confirm);
        assert_eq!(a.advance(answer("")), Effect::Observe { image: true });
        reobserve(a.advance(observed(new)));
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn interrupted_image_request_repeats_read_policy_before_capture() {
    let mut a = ready();
    assert_eq!(a.advance(reply(IMAGE)), Effect::Observe { image: true });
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
    messages(a.advance(observed(private)), false);
    assert_eq!(a.steps, 0);
}

#[test]
fn transient_missing_isolated_frame_neither_switches_surfaces_nor_relaunches() {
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
    dispatched(a.advance(reply(TAP)), "tap");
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
    messages(
        a.advance(observed(Observation {
            has_image: true,
            ..screen("B")
        })),
        true,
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
    terminal(b.advance(Event::Timeout), Terminal::Stop);
    assert_eq!(b.steps, 0);
}

#[test]
fn unknown_outcomes_require_verification_even_when_capture_fails() {
    let mut a = ready();
    dispatched(a.advance(reply(TAP)), "tap");
    reobserve(a.advance(executed(Dispatch::OutcomeUnknown)));
    prompt(a.advance(observed(Observation::default())), Prompt::Verify);
    reobserve(a.advance(answer("")));
    frame_retry(&mut a, Observation::default(), 100);
    assert!(messages(a.advance(observed(screen("A"))), false).contains("核查"));
    prompt(a.advance(reply(TAP)), Prompt::TakeOver);
    assert_eq!(a.steps, 1);
}
