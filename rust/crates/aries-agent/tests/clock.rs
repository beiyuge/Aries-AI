use serde_json::json;
mod common;
use aries_agent::Agent;
use aries_core::clock::{Picker, ReviewedAlarm, Time, Wheel};
use aries_core::{Action, Config, Dispatch, Effect, Event, Level, Observation, Prompt, Terminal};
use common::call;

fn wheel(value: u8) -> Wheel {
    Wheel {
        value,
        forward: true,
        backward: true,
    }
}
fn editor(hour: u8, minute: u8, period: Option<u8>) -> Observation {
    Observation {
        package: "com.android.deskclock".into(),
        key: format!("{hour}/{minute}/{period:?}"),
        text: "添加闹钟 23小时58分钟后响铃 只响一次".into(),
        picker: Some(Picker {
            key: "window/columns".into(),
            hour: wheel(hour),
            minute: wheel(minute),
            period: period.map(wheel),
            adding: true,
            can_save_once: true,
        }),
        ..Observation::default()
    }
}
fn start(reviewed: Option<Time>, level: Level) -> Agent {
    let mut agent = Agent::new(Config {
        goal: "帮我添加晚上七点五十的闹钟".into(),
        level,
        reviewed_alarm: reviewed.map(|time| ReviewedAlarm {
            key: "window/columns".into(),
            package: "com.android.deskclock".into(),
            time,
        }),
        ..Config::default()
    });
    assert_eq!(
        agent.advance(Event::Start),
        Effect::Observe { image: false }
    );
    agent
}
fn observe(agent: &mut Agent, frame: &Observation) -> Effect {
    agent.advance(Event::Observed {
        observation: Box::new(frame.clone()),
    })
}
fn wake(agent: &mut Agent, frame: &Observation) -> Effect {
    assert_eq!(agent.advance(Event::Wake), Effect::Observe { image: false });
    observe(agent, frame)
}
fn read_clock(a: &mut Agent, frame: &Observation) -> String {
    assert_eq!(
        a.advance(call("read_clock", json!({}))),
        Effect::Observe { image: false }
    );
    let Effect::Request { messages, .. } = observe(a, frame) else {
        panic!()
    };
    messages.last().unwrap().content.clone()
}
fn dispatched(effect: Effect, op: &str) -> Action {
    let Effect::Dispatch {
        action,
        swipe: None,
        point: None,
        ..
    } = effect
    else {
        panic!("{effect:?}")
    };
    assert_eq!(action.name, op);
    assert_eq!(action.field("key"), "window/columns");
    assert!(action.list.is_none());
    action
}
fn step(agent: &mut Agent, frame: &Observation, part: &str, direction: &str) {
    let a = dispatched(observe(agent, frame), "adjust_time");
    assert_eq!((a.field("part"), a.field("direction")), (part, direction));
    assert_eq!(
        agent.advance(Event::Executed {
            result: Dispatch::Dispatched
        }),
        Effect::Observe { image: false }
    );
}
fn stopped(effect: Effect) {
    assert!(
        matches!(
            effect,
            Effect::Done {
                status: Terminal::Stop,
                ..
            }
        ),
        "{effect:?}"
    );
}
const EVENING: Time = Time {
    hour: 19,
    minute: 50,
};

#[test]
fn a_reviewed_add_page_uses_no_model_and_saves_only_after_two_matching_reads() {
    let mut a = start(Some(EVENING), Level::Balanced);
    step(&mut a, &editor(8, 48, Some(0)), "minute", "forward");
    step(&mut a, &editor(8, 49, Some(0)), "minute", "forward");
    step(&mut a, &editor(8, 50, Some(0)), "hour", "backward");
    step(&mut a, &editor(7, 50, Some(0)), "period", "forward");
    let time = editor(7, 50, Some(1));
    assert!(matches!(observe(&mut a, &time), Effect::Wait { .. }));
    dispatched(wake(&mut a, &time), "save_alarm");
    let result = a.advance(Event::Executed {
        result: Dispatch::Dispatched,
    });
    assert!(matches!(
        result,
        Effect::Done {
            status: Terminal::Submitted,
            ..
        }
    ));
    assert_eq!(a.steps, 5);
    assert_eq!(observe(&mut a, &time), result);
}

#[test]
fn model_asks_for_complete_24h_time_once_with_one_confirmation_and_no_implicit_save() {
    let mut a = start(None, Level::Balanced);
    let frame = editor(7, 49, Some(1));
    let Effect::Request { tools, .. } = observe(&mut a, &frame) else {
        panic!()
    };
    assert!(tools.iter().any(|t| t["function"]["name"] == "set_time"));
    assert!(tools.iter().any(|t| t["function"]["name"] == "scroll_to"));
    let prompt = read_clock(&mut a, &frame);
    assert!(prompt.contains(r#""hour":19"#) && prompt.contains(r#""minute":49"#));
    let Effect::Ask {
        kind: Prompt::Confirm,
        message,
    } = a.advance(call("set_time", json!({"hour": 19, "minute": 50})))
    else {
        panic!()
    };
    assert!(
        matches!(message, aries_core::TaskMessage::ConfirmTime { time, .. } if time == "19:50")
    );
    assert_eq!(
        a.advance(Event::Answer {
            accepted: true,
            text: String::new()
        }),
        Effect::Observe { image: false }
    );
    step(&mut a, &frame, "minute", "forward");
    let target = editor(7, 50, Some(1));
    assert!(matches!(observe(&mut a, &target), Effect::Wait { .. }));
    let Effect::Request { messages, .. } = wake(&mut a, &target) else {
        panic!()
    };
    assert!(
        messages
            .last()
            .unwrap()
            .content
            .contains("已核对滚轮时间为 19:50")
    );
    assert!(matches!(
        a.advance(call("finish", json!({"message":"已设置"}))),
        Effect::Request { .. }
    ));
}

#[test]
fn midnight_carry_and_independent_hours_are_both_checked() {
    for carry in [true, false] {
        let mut a = start(Some(Time { hour: 0, minute: 0 }), Level::Full);
        step(&mut a, &editor(11, 59, Some(1)), "minute", "forward");
        if !carry {
            step(&mut a, &editor(11, 0, Some(1)), "hour", "forward");
            step(&mut a, &editor(12, 0, Some(1)), "period", "backward");
        }
        let midnight = editor(12, 0, Some(0));
        assert!(matches!(observe(&mut a, &midnight), Effect::Wait { .. }));
        dispatched(wake(&mut a, &midnight), "save_alarm");
    }
    let mut a = start(
        Some(Time {
            hour: 23,
            minute: 59,
        }),
        Level::Full,
    );
    step(&mut a, &editor(0, 0, None), "minute", "backward");
    let almost = editor(23, 59, None);
    assert!(matches!(observe(&mut a, &almost), Effect::Wait { .. }));
    dispatched(wake(&mut a, &almost), "save_alarm");
}

#[test]
fn a_missing_editor_unchanged_wheel_wrong_jump_or_interrupted_write_is_never_replayed() {
    let original = editor(19, 49, None);
    let mut a = start(Some(EVENING), Level::Full);
    step(&mut a, &original, "minute", "forward");
    let mut result = observe(&mut a, &original);
    for _ in 0..4 {
        assert!(matches!(result, Effect::Wait { .. }));
        result = wake(&mut a, &original);
    }
    stopped(result);
    assert_eq!(a.steps, 1);

    for bad in [
        editor(19, 51, None),
        editor(20, 50, None),
        editor(7, 50, Some(1)),
        Observation::default(),
    ] {
        let mut a = start(Some(EVENING), Level::Balanced);
        step(&mut a, &original, "minute", "forward");
        stopped(observe(&mut a, &bad));
    }
    let mut a = start(Some(EVENING), Level::Full);
    dispatched(observe(&mut a, &original), "adjust_time");
    assert_eq!(a.advance(Event::Pause), Effect::Paused);
    stopped(a.advance(Event::Resume));
}

#[test]
fn a_changed_or_untrusted_add_page_never_receives_a_save() {
    let at_target = editor(19, 50, None);
    for mutation in 0..7 {
        let mut a = start(Some(EVENING), Level::Full);
        assert!(matches!(observe(&mut a, &at_target), Effect::Wait { .. }));
        let mut changed = at_target.clone();
        let p = changed.picker.as_mut().unwrap();
        match mutation {
            0 => p.adding = false,
            1 => p.can_save_once = false,
            2 => p.key = "another window".into(),
            3 => p.hour.value = 20,
            4 => changed.protected = true,
            5 => changed.package = "other".into(),
            _ => p.minute.value = 60,
        }
        stopped(wake(&mut a, &changed));
    }
    let mut a = start(Some(EVENING), Level::Full);
    assert!(matches!(observe(&mut a, &at_target), Effect::Wait { .. }));
    dispatched(wake(&mut a, &at_target), "save_alarm");
    stopped(a.advance(Event::Executed {
        result: Dispatch::OutcomeUnknown,
    }));
}

#[test]
fn model_cannot_inject_a_wheel_move_save_or_invalid_time() {
    for command in [
        call(
            "adjust_time",
            json!({"part": "hour", "direction": "forward"}),
        ),
        call("save_alarm", json!({})),
        call("set_time", json!({"hour": 24, "minute": 10})),
        call("set_time", json!({"hour": 12, "minute": 60})),
        call("set_time", json!({"hour": -1, "minute": 0})),
        call("set_time", json!({"hour": 8})),
        call("set_time", json!({"hour": 8, "minute": 50, "id": 1})),
        call("scroll", json!({"direction": "up"})),
    ] {
        let mut a = start(None, Level::Full);
        assert!(matches!(
            observe(&mut a, &editor(8, 48, Some(0))),
            Effect::Request { .. }
        ));
        let Event::Model { message } = &command else {
            unreachable!()
        };
        let name = &message["tool_calls"][0]["function"]["name"];
        let expected = match name.as_str().unwrap() {
            "set_time" => "invalid_arguments",
            "scroll" => "picker_scope",
            _ => "unknown_tool",
        };
        let Effect::Request { messages, .. } = a.advance(command) else {
            panic!("invalid command sent")
        };
        let payload: serde_json::Value =
            serde_json::from_str(&messages.last().unwrap().content).unwrap();
        assert_eq!(payload["previous_result"]["code"], expected);
        assert!(messages.iter().all(|m| m.tool_calls.is_empty()));
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn explicit_screen_alarm_uses_the_instruction_before_planning_without_approving_save() {
    let config = Config {
        run_id: "clock-ui".into(),
        goal: "打开时钟，帮我添加晚上7点50分的闹钟".into(),
        clock_goal: Some(aries_core::clock::ClockGoal {
            package: "com.android.deskclock".into(),
            time: EVENING,
        }),
        level: Level::Balanced,
        ..Config::default()
    };
    let mut a = Agent::new(config.clone());
    a.advance(Event::Start);
    let original = editor(19, 49, None);
    let Effect::Ask {
        kind: Prompt::Confirm,
        message,
    } = observe(&mut a, &original)
    else {
        panic!()
    };
    assert!(
        matches!(message, aries_core::TaskMessage::ConfirmTime { time, .. } if time == "19:50")
    );
    assert_eq!(
        a.advance(Event::Answer {
            accepted: true,
            text: String::new()
        }),
        Effect::Observe { image: false }
    );
    step(&mut a, &original, "minute", "forward");
    let frame = editor(19, 50, None);
    assert!(matches!(observe(&mut a, &frame), Effect::Wait { .. }));
    let Effect::Ask {
        kind: Prompt::Confirm,
        message,
    } = wake(&mut a, &frame)
    else {
        panic!()
    };
    assert!(
        matches!(message, aries_core::TaskMessage::ConfirmSave { time, .. } if time == "19:50")
    );
    a.advance(Event::Answer {
        accepted: true,
        text: String::new(),
    });
    stopped(observe(&mut a, &editor(19, 51, None)));

    let mut full = Agent::new(Config {
        level: Level::Full,
        ..config.clone()
    });
    full.advance(Event::Start);
    assert!(matches!(observe(&mut full, &frame), Effect::Wait { .. }));
    dispatched(wake(&mut full, &frame), "save_alarm");

    let mut a = Agent::new(config);
    a.advance(Event::Start);
    let mut other = editor(7, 47, Some(0));
    other.package = "other.clock".into();
    assert!(matches!(observe(&mut a, &other), Effect::Request { .. }));
    stopped(a.advance(call("set_time", json!({"hour": 7, "minute": 50}))));
    assert_eq!(a.steps, 0);
}

#[test]
fn a_non_wrapping_control_can_change_direction_at_an_advertised_boundary() {
    let mut a = start(
        Some(Time {
            hour: 12,
            minute: 0,
        }),
        Level::Full,
    );
    step(&mut a, &editor(12, 58, None), "minute", "forward");
    let mut end = editor(12, 59, None);
    end.picker.as_mut().unwrap().minute.forward = false;
    step(&mut a, &end, "minute", "backward");
    step(&mut a, &editor(12, 58, None), "minute", "backward");
    step(&mut a, &editor(12, 57, None), "minute", "backward");
}

#[test]
fn viewing_the_add_alarm_screen_does_not_imply_a_request_to_save() {
    let mut a = Agent::new(Config {
        goal: "打开时钟，查看添加闹钟页面".into(),
        ..Config::default()
    });
    a.advance(Event::Start);
    assert!(matches!(
        observe(&mut a, &editor(8, 48, Some(0))),
        Effect::Request { .. }
    ));
    read_clock(&mut a, &editor(8, 48, Some(0)));
    assert!(matches!(
        a.advance(call("finish", json!({"message": "已打开"}))),
        Effect::Done {
            status: Terminal::ModelReportedComplete,
            ..
        }
    ));
    assert_eq!(a.steps, 0);
}

/// Replay the screenshot's selection against every time of day. Some pickers carry
/// across columns like a clock, others just wrap the edited column independently.
#[test]
fn every_target_from_0848_is_reachable_on_wrapping_12_and_24_hour_clocks() {
    for twelve in [true, false] {
        for carry in [true, false] {
            for minutes in 0..1440 {
                let target = Time {
                    hour: (minutes / 60) as u8,
                    minute: (minutes % 60) as u8,
                };
                let mut a = start(Some(target), Level::Full);
                let (mut h, mut m) = (8_i32, 48_i32);
                loop {
                    let hour = if twelve { (h + 11) % 12 + 1 } else { h };
                    let frame = editor(hour as u8, m as u8, twelve.then_some((h / 12) as u8));
                    let result = observe(&mut a, &frame);
                    if matches!(result, Effect::Wait { .. }) {
                        assert_eq!((h * 60 + m, a.steps <= 43), (minutes, true));
                        dispatched(wake(&mut a, &frame), "save_alarm");
                        break;
                    }
                    let action = dispatched(result, "adjust_time");
                    let dir = if action.field("direction") == "forward" {
                        1
                    } else {
                        -1
                    };
                    match action.field("part") {
                        "minute" => {
                            m += dir;
                            if carry && !(0..60).contains(&m) {
                                h = (h + dir).rem_euclid(24);
                            }
                            m = m.rem_euclid(60);
                        }
                        "hour" if twelve && !carry => h = h / 12 * 12 + (h + dir).rem_euclid(12),
                        "hour" => h = (h + dir).rem_euclid(24),
                        "period" if twelve => h = (h + 12) % 24,
                        _ => panic!("{action:?}"),
                    }
                    assert_eq!(
                        a.advance(Event::Executed {
                            result: Dispatch::Dispatched
                        }),
                        Effect::Observe { image: false }
                    );
                }
            }
        }
    }
}
