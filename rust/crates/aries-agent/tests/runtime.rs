//! End-to-end scripted turns through the same loop as the JNI entry point.
use aries_agent::runtime::{self, Host, Status, Task, Turn};
use aries_core::{Dispatch, Effect, Event, Observation, Terminal};
use serde_json::{Value, json};
use std::collections::VecDeque;

#[derive(Default)]
struct Script {
    now: u64,
    turns: Vec<Value>,
    replies: VecDeque<Event>,
}

impl Host for Script {
    type Error = ();
    fn now_ms(&self) -> u64 {
        self.now
    }
    fn exchange(&mut self, turn: &Turn) -> Result<Event, ()> {
        assert_eq!(turn.run_id, "r");
        assert_eq!(turn.sequence, self.turns.len() as u64 + 1);
        self.turns.push(serde_json::to_value(turn).unwrap());
        self.now += 100;
        self.replies.pop_front().ok_or(())
    }
}

fn request(background: Option<bool>, available: bool) -> Task {
    serde_json::from_value(json!({
        "goal":"打开后台管理", "runId":"r", "background":background,
        "backgroundAvailable":available, "level":"FULL",
    }))
    .unwrap()
}
fn reply(text: &str) -> Event {
    Event::Reply {
        text: text.to_owned(),
    }
}
fn ready() -> Event {
    Event::Prepared { ready: true }
}
fn frame(image: bool) -> Event {
    Event::Observed {
        observation: Observation {
            package: "example.reader".into(),
            key: "target".into(),
            has_image: image,
            width: 1080,
            height: 2400,
            ..Default::default()
        },
    }
}
fn script(task: Task, events: Vec<Event>) -> (Vec<Value>, Turn) {
    let mut host = Script {
        replies: events.into(),
        ..Default::default()
    };
    let end = runtime::run(task, &mut host)
        .unwrap_or_else(|_| panic!("unexpected host request {:?}", host.turns.last()));
    assert!(host.replies.is_empty());
    assert_eq!(end.sequence as usize, host.turns.len() + 1);
    (host.turns, end)
}

#[test]
fn chat_selects_either_display_without_a_keyword_or_extra_request() {
    for background in [false, true] {
        let mut events = vec![ready(), frame(false)];
        if background {
            events.push(frame(true));
        }
        events.push(reply("finish(message=done)"));
        let (turns, end) = script(request(Some(background), true), events);
        assert_eq!(
            turns[0]["effect"],
            json!({"type":"prepare","background":background})
        );
        assert!(turns.iter().all(|t| t["background"] == background));
        assert_eq!(turns.last().unwrap()["effect"]["image"], background);
        assert_eq!(
            serde_json::to_value(&end).unwrap()["status"],
            "MODEL_REPORTED_COMPLETE"
        );
    }
}

#[test]
fn direct_task_selects_background_and_launches_once_before_observing() {
    let (turns, end) = script(
        request(None, true),
        vec![
            reply(r#"do(action="Launch",app="阅读器",background=true)"#),
            ready(),
            Event::Resolved {
                package: "example.reader".into(),
            },
            Event::Executed {
                result: Dispatch::Dispatched,
            },
            frame(false),
            frame(true),
            reply("finish(message=done)"),
        ],
    );
    let steps: Vec<_> = turns
        .iter()
        .map(|t| t["progress"].as_str().unwrap())
        .collect();
    assert_eq!(
        steps,
        [
            "route",
            "background",
            "resolve",
            "dispatch",
            "verify",
            "image",
            "model"
        ]
    );
    assert!(turns[0]["background"].is_null());
    assert_eq!(turns[0]["effect"]["image"], false);
    assert_eq!(turns[1]["effect"]["background"], true);
    assert_eq!(turns[2]["effect"]["app"], "阅读器");
    assert_eq!(
        turns[3]["effect"]["action"]["fields"]["package"],
        "example.reader"
    );
    assert_eq!(end.steps, 1);
}

#[test]
fn unavailable_or_failed_virtual_display_never_reads_the_foreground() {
    for (task, events) in [
        (request(Some(true), false), vec![]),
        (
            request(None, false),
            vec![reply("do(action=Start,background=true)")],
        ),
        (
            request(Some(true), true),
            vec![Event::Prepared { ready: false }],
        ),
    ] {
        let (turns, end) = script(task, events);
        assert!(
            turns
                .iter()
                .all(|t| matches!(t["progress"].as_str(), Some("route" | "background")))
        );
        assert_eq!(end.status, Status::End(Terminal::Failed));
        assert!(matches!(end.effect,Effect::Done {message,..} if message.contains("未切换到主屏")));
    }
}

#[test]
fn invalid_route_is_repaired_without_a_device_effect_or_default_display() {
    let (turns, end) = script(
        request(None, true),
        vec![
            reply("do(action=Tap,element=[12,13],background=true)"),
            reply("do(action=Start,background=maybe)"),
            reply("do(action=Launch,app=weather)"),
        ],
    );
    assert!(turns.iter().all(|t| t["progress"] == "route"));
    assert_eq!(end.status, Status::End(Terminal::Failed));
    assert_eq!(end.steps, 0);
}

#[test]
fn a_screen_cannot_redirect_followup_input_to_another_display() {
    let (turns, end) = script(
        request(Some(true), true),
        vec![
            ready(),
            frame(false),
            frame(true),
            reply("do(action=Tap,element=[1,2],background=false)"),
            frame(false),
            frame(true),
            reply("finish(message=done)"),
        ],
    );
    assert_eq!(end.steps, 0);
    assert!(!turns.iter().any(|t| t["effect"]["type"] == "dispatch"));
    assert!(
        turns.last().unwrap()["effect"]
            .to_string()
            .contains("不能切换前后台")
    );
}

#[test]
fn decisions_share_a_budget_and_pausing_resets_it_without_reading_the_phone() {
    let (turns, end) = script(
        request(None, true),
        vec![
            Event::RequestFailed {
                retryable: true,
                retry_after_ms: Some(1000),
            },
            Event::Pause,
            Event::Resume,
            reply("do(action=Start,background=false)"),
            ready(),
            frame(false),
            reply("do(action=interact,message=which)"),
            Event::Cancel,
        ],
    );
    assert_eq!(turns[0]["timeoutMs"], 45000);
    assert_eq!(turns[1]["timeoutMs"], 44900);
    assert_eq!(turns[1]["effect"]["delayMs"], 1000);
    assert_eq!(turns[2]["status"], "PAUSED");
    assert!(turns[2]["timeoutMs"].is_null());
    assert_eq!(turns[3]["timeoutMs"], 45000);
    let ask = turns.last().unwrap();
    assert_eq!(ask["status"], "WAITING_INPUT");
    assert_eq!(ask["promptId"], ask["sequence"]);
    assert_eq!(ask["timeoutMs"], 300000);
    assert_eq!(end.status, Status::End(Terminal::Cancelled));
}

#[test]
fn exhausted_idle_time_stops_before_requesting_another_effect() {
    let mut task = request(Some(false), false);
    task.idle_timeout_ms = 150;
    let (turns, end) = script(task, vec![ready(), frame(false)]);
    assert_eq!(turns[1]["timeoutMs"], 50);
    assert_eq!(end.status, Status::End(Terminal::Stop));
}

#[test]
fn broken_host_aborts_without_replaying_a_dispatched_effect() {
    let mut host = Script {
        replies: vec![ready(), frame(false), reply("do(action=Tap,element=[1,2])")].into(),
        ..Default::default()
    };
    assert!(runtime::run(request(Some(false), false), &mut host).is_err());
    assert_eq!(host.turns.last().unwrap()["progress"], "dispatch");
}

#[test]
fn swipe_variants_dispatch_once_without_a_model_repair() {
    for raw in [
        "do(action=Swipe,start_x=500,start_y=760,end_x=500,end_y=260,desc=浏览)",
        "do(action=Swipe,start=[500,760],end=[500,260])",
        "do(action=Scroll,direction=down)",
        "do(action=Swipe,direction=up)",
        "Swipe(direction=向上)",
        "Scroll(direction=DOWN)",
        "do(action=Swipe,startX=500,startY=760,endX=500,endY=260,durationMs=400)",
        "do(action=Swipe,start=(500,760),end=(500,260),duration=0.4)",
        "do(action=Swipe,start=[50%,76%],end=[50%,26%],duration=400MS)",
        "```python\ndo(action=Scroll,direction=down)\n```",
        r#"do(action="Swipe",start="[500,760]",end="[500,260]",duration_ms=400)"#,
    ] {
        let mut task = request(Some(false), false);
        task.config.goal = "向上滑动一下".into();
        task.config.require_description = true;
        task.config.level = aries_core::Level::Balanced;
        let (turns, end) = script(
            task,
            vec![
                ready(),
                frame(false),
                reply(raw),
                Event::Executed {
                    result: Dispatch::Scrolled,
                },
                frame(false),
                reply("finish(message=done)"),
            ],
        );
        assert_eq!(turns[3]["progress"], "swipe", "{raw} {turns:?}");
        assert_eq!(
            turns[3]["effect"]["swipe"],
            json!({"startX":540,"startY":1824,"endX":540,"endY":624,"durationMs":400,"scroll":"down"})
        );
        assert_eq!(turns[4]["progress"], "scrolled");
        assert_eq!(end.steps, 1);
        assert_eq!(end.status, Status::End(Terminal::ModelReportedComplete));
    }
}

#[test]
fn malformed_swipes_explain_what_failed_without_leaking_the_reply_or_injecting_input() {
    let mut task = request(Some(false), false);
    task.config.max_parse_repairs = 1;
    let invalid =
        || reply("do(action=Swipe,start=[500,760],end=[500,260],direction=up,desc=private)");
    let (turns, end) = script(task, vec![ready(), frame(false), invalid(), invalid()]);
    assert_eq!(turns[3]["progress"], "format");
    assert_eq!(turns.len(), 4);
    assert_eq!(end.steps, 0);
    assert_eq!(end.status, Status::End(Terminal::Failed));
    assert!(
        matches!(end.effect, Effect::Done {message, ..} if message.contains("方向与坐标") && !message.contains("private"))
    );
}

#[test]
fn unsupported_swipe_fields_are_repaired_once_before_dispatch() {
    let (turns, end) = script(
        request(Some(false), false),
        vec![
            ready(),
            frame(false),
            reply("do(action=Swipe,direction=up,extra=4)"),
            frame(false),
            reply("do(action=Scroll,direction=down)"),
            Event::Executed {
                result: Dispatch::Scrolled,
            },
            frame(false),
            reply("finish(message=done)"),
        ],
    );
    assert_eq!(turns[3]["progress"], "repair");
    assert_eq!(turns[4]["progress"], "model");
    assert!(
        turns[4]["effect"]["messages"]
            .as_array()
            .unwrap()
            .last()
            .unwrap()["content"]
            .as_str()
            .unwrap()
            .contains("滑动参数冲突")
    );
    assert_eq!(turns[5]["progress"], "swipe");
    assert_eq!(end.steps, 1);
}

#[test]
fn recycled_rows_need_verified_movement_to_allow_the_same_scroll() {
    let down = || reply("do(action=Scroll,direction=down)");
    let (turns, end) = script(
        request(Some(false), false),
        vec![
            ready(),
            frame(false),
            down(),
            Event::Executed {
                result: Dispatch::Scrolled,
            },
            frame(false),
            down(),
            Event::Executed {
                result: Dispatch::Dispatched,
            },
            frame(false),
            down(),
            Event::Cancel,
        ],
    );
    let plan =
        json!({"startX":540,"startY":1824,"endX":540,"endY":624,"durationMs":400,"scroll":"down"});
    assert_eq!(turns[3]["progress"], "swipe");
    assert_eq!(turns[3]["effect"]["swipe"], plan);
    assert_eq!(turns[4]["progress"], "scrolled");
    assert_eq!(turns[6]["effect"]["swipe"], plan);
    assert_eq!(turns[7]["progress"], "verify");
    assert_eq!(turns[9]["status"], "TAKE_OVER");
    assert_eq!(end.steps, 2);
}

#[test]
fn a_scroll_event_cannot_certify_an_unrelated_action() {
    for action in [
        "do(action=Tap,element=[250,300])",
        "do(action=Swipe,start=[100,200],end=[600,200])",
    ] {
        let (_, end) = script(
            request(Some(false), false),
            vec![
                ready(),
                frame(false),
                reply(action),
                Event::Executed {
                    result: Dispatch::Scrolled,
                },
            ],
        );
        assert_eq!(end.status, Status::End(Terminal::Failed));
        assert_eq!(end.steps, 0);
    }
}

#[test]
fn pausing_while_preparing_never_chooses_another_display() {
    let (turns, end) = script(
        request(None, true),
        vec![
            reply("do(action=Start,background=true)"),
            Event::Pause,
            Event::Resume,
            ready(),
            frame(false),
            frame(true),
            reply("finish(message=done)"),
        ],
    );
    assert_eq!(turns[2]["status"], "PAUSED");
    assert_eq!(turns[1]["effect"], turns[3]["effect"]);
    assert_eq!(turns[3]["settleMs"], 0);
    assert!(turns[1..].iter().all(|t| t["background"] == true));
    assert_eq!(end.status, Status::End(Terminal::ModelReportedComplete));
}

#[test]
fn selection_retries_are_bounded_and_independent_of_the_first_action() {
    let failure = || Event::RequestFailed {
        retryable: true,
        retry_after_ms: None,
    };
    let mut task = request(None, true);
    task.config.max_model_retries = 1;
    let (turns, end) = script(
        task,
        vec![
            failure(),
            reply("do(action=Start,background=false)"),
            ready(),
            frame(false),
            failure(),
            reply("finish(message=done)"),
        ],
    );
    assert_eq!(turns[1]["effect"]["delayMs"], 700);
    assert_eq!(turns[5]["effect"]["delayMs"], 700);
    assert_eq!(end.status, Status::End(Terminal::ModelReportedComplete));
    let mut task = request(None, true);
    task.config.max_model_retries = 1;
    let (turns, end) = script(task, vec![failure(), failure()]);
    assert_eq!(turns.len(), 2);
    assert!(
        turns
            .iter()
            .all(|t| t["background"].is_null() && t["effect"]["image"] == false)
    );
    assert_eq!(end.status, Status::End(Terminal::Failed));
}

#[test]
fn the_model_cannot_send_normalized_tap_coordinates_directly_to_android() {
    let (turns, _) = script(
        request(Some(false), false),
        vec![
            ready(),
            frame(false),
            reply("do(action=Tap,element=[1000,250])"),
            Event::Cancel,
        ],
    );
    assert_eq!(turns[3]["effect"]["point"], json!({"x":1079,"y":600}));
    assert!(turns[3]["effect"].get("swipe").is_none());
}
