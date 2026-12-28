//! End-to-end scripted turns through the same loop as the JNI entry point.
use aries_agent::runtime::{self, Host, Status, Task, Turn};
use aries_core::{Dispatch, Effect, Event, Observation, TaskMessage, Terminal};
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
mod common;
use common::call;

#[test]
fn host_defaults_and_reported_budget_match_the_running_task() {
    let mut task = request(Some(false), false);
    assert_eq!(task.config.max_steps, 100);
    assert_eq!(task.config.max_model_retries, 3);
    assert_eq!(task.config.retry_delay_ms, 700);
    assert_eq!(task.config.max_context_tokens, 20_000);
    assert_eq!(task.config.max_history_turns, 6);
    assert_eq!(task.idle_timeout_ms, 180_000);

    task.config.max_steps = 25;
    let mut host = Script::default();
    host.replies.push_back(Event::Cancel);
    let end = runtime::run(task, &mut host).unwrap();
    assert_eq!(host.turns[0]["maxSteps"], 25);
    assert_eq!(end.max_steps, 25);
}

fn route(background: bool) -> Event {
    call("select_display", json!({"background":background}))
}
fn finish() -> Event {
    call("finish", json!({"message":"done"}))
}
fn image() -> Event {
    call("observe_image", json!({}))
}
fn read() -> Event {
    call("read_screen", json!({}))
}
fn ready() -> Event {
    Event::Prepared { ready: true }
}
fn frame(image: bool) -> Event {
    Event::Observed {
        observation: Box::new(Observation {
            package: "example.reader".into(),
            key: "target".into(),
            // A lookup can only finish after the tool exposes actual content.
            targets: [("1".into(), "文章列表".into())].into(),
            has_image: image,
            width: 1080,
            height: 2400,
            ..Default::default()
        }),
    }
}
fn script(task: Task, events: Vec<Event>) -> (Vec<Value>, Turn) {
    let mut host = Script {
        replies: events.into(),
        ..Default::default()
    };
    let end = runtime::run(task, &mut host).unwrap_or_else(|_| {
        panic!(
            "unexpected host request {:?}",
            host.turns.last().unwrap()["progress"]
        )
    });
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
        events.extend([read(), frame(false)]);
        if background {
            events.push(frame(true));
        }
        events.push(finish());
        let (turns, end) = script(request(Some(background), true), events);
        assert_eq!(
            turns[0]["effect"],
            json!({"type":"prepare","background":background})
        );
        assert!(turns.iter().all(|t| t["background"] == background));
        assert_eq!(turns.last().unwrap()["effect"]["image"], false);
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
            call("select_display", json!({"app":"阅读器","background":true})),
            ready(),
            Event::Resolved {
                package: "example.reader".into(),
            },
            Event::Executed {
                result: Dispatch::Dispatched,
            },
            frame(false),
            frame(true),
            image(),
            frame(true),
            finish(),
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
            "model",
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
        (request(None, false), vec![route(true)]),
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
        assert!(matches!(
            end.effect,
            Effect::Done {
                message: TaskMessage::BackgroundUnavailable
                    | TaskMessage::BackgroundRequiresShizuku,
                ..
            }
        ));
    }
}

#[test]
fn invalid_route_retries_only_the_selector_without_defaulting_to_a_display() {
    for event in [
        call("tap", json!({"element":[12,13],"background":true})),
        call("select_display", json!({"background":"maybe"})),
        call("select_display", json!({"app":"weather"})),
    ] {
        let (turns, end) = script(request(None, true), vec![event; 4]);
        assert_eq!(turns.len(), 4);
        assert!(
            turns
                .iter()
                .all(|turn| turn["effect"]["type"] == "request" && turn["background"].is_null())
        );
        assert!(
            turns[1]["effect"]["messages"][0]["content"]
                .as_str()
                .unwrap()
                .contains("重新调用")
        );
        assert_eq!(
            turns[0]["effect"]["tools"][0]["function"]["name"],
            "select_display"
        );
        assert_eq!(end.status, Status::End(Terminal::Failed));
        assert_eq!(end.steps, 0);
    }
}

#[test]
fn a_screen_cannot_redirect_followup_input_to_another_display() {
    let (turns, end) = script(
        request(Some(true), true),
        vec![
            ready(),
            frame(false),
            frame(true),
            call("tap", json!({"element":[1,2],"background":false})),
            Event::Cancel,
        ],
    );
    assert_eq!(end.steps, 0);
    assert!(!turns.iter().any(|t| t["effect"]["type"] == "dispatch"));
    assert!(
        turns.last().unwrap()["effect"]["messages"]
            .to_string()
            .contains("invalid_arguments")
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
            route(false),
            ready(),
            frame(false),
            call("interact", json!({"message":"which"})),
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
    assert_eq!(end.status, Status::End(Terminal::Timeout));
}

#[test]
fn broken_host_aborts_without_replaying_a_dispatched_effect() {
    let mut host = Script {
        replies: vec![
            ready(),
            frame(false),
            image(),
            frame(true),
            call("tap", json!({"element":[1,2]})),
        ]
        .into(),
        ..Default::default()
    };
    assert!(runtime::run(request(Some(false), false), &mut host).is_err());
    assert_eq!(host.turns.last().unwrap()["progress"], "dispatch");
}

#[test]
fn directional_and_explicit_swipes_share_one_verified_pixel_plan() {
    for args in [
        json!({"direction":"up"}),
        json!({"start":[500,760],"end":[500,260],"duration_ms":400}),
    ] {
        let (turns, end) = script(
            request(Some(false), false),
            vec![
                ready(),
                frame(false),
                image(),
                frame(true),
                call("swipe", args),
                Event::Executed {
                    result: Dispatch::Scrolled,
                },
                frame(false),
                Event::Cancel,
            ],
        );
        let plans: Vec<_> = turns.iter().filter(|t| t["progress"] == "swipe").collect();
        assert_eq!(plans.len(), 1);
        assert_eq!(
            plans[0]["effect"]["swipe"],
            json!({"startX":540,"startY":1824,"endX":540,"endY":624,"durationMs":400,"scroll":"down"})
        );
        assert_eq!(end.steps, 1);
    }
}

#[test]
fn unsupported_fields_and_conflicting_swipes_return_errors_without_dispatch() {
    for args in [
        json!({"direction":"up","start":[500,760],"end":[500,260]}),
        json!({"direction":"up","extra":1}),
    ] {
        let (turns, end) = script(
            request(Some(false), false),
            vec![
                ready(),
                frame(false),
                call("swipe", args),
                call("swipe", json!({"direction":"up"})),
                Event::Executed {
                    result: Dispatch::Scrolled,
                },
                frame(false),
                Event::Cancel,
            ],
        );
        assert_eq!(turns[3]["progress"], "tool_error");
        assert_eq!(turns[4]["progress"], "swipe");
        assert_eq!(end.steps, 1);
    }
}

#[test]
fn long_reasoning_requests_use_the_remaining_idle_budget() {
    use aries_core::ReasoningEffort::{Max, Ultra, Xhigh};

    for effort in [Xhigh, Max, Ultra] {
        let mut task = request(Some(false), false);
        task.config.reasoning_effort = effort;
        let (turns, end) = script(task, vec![ready(), frame(false), Event::Cancel]);
        // The scripted clock advances 100 ms each for preparation and observation.
        assert_eq!(turns[2]["effect"]["type"], "request");
        assert_eq!(turns[2]["timeoutMs"], 180_000 - 200);
        assert_eq!(end.status, Status::End(Terminal::Cancelled));
    }
}

#[test]
fn high_effort_and_retries_are_bounded_per_model_turn() {
    let mut task = request(Some(false), false);
    task.config.reasoning_effort = aries_core::ReasoningEffort::High;
    let (turns, end) = script(
        task,
        vec![
            ready(),
            frame(false),
            Event::RequestFailed {
                retryable: true,
                retry_after_ms: None,
            },
            call("note", json!({"text":"memo"})),
            Event::Timeout,
        ],
    );
    assert_eq!(turns[2]["timeoutMs"], 150000);
    assert_eq!(turns[3]["timeoutMs"], 149900);
    assert_eq!(turns[4]["timeoutMs"], 150000);
    assert_eq!(end.status, Status::End(Terminal::Timeout));
    assert_eq!(
        turns[2]["effect"]["messages"],
        turns[3]["effect"]["messages"]
    );
}

#[test]
fn recycled_rows_need_verified_movement_to_allow_the_same_scroll() {
    let down = || call("scroll", json!({"direction":"down"}));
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
    assert_eq!(turns[9]["progress"], "tool_no_repeat");
    assert!(
        turns[9]["effect"]["messages"]
            .to_string()
            .contains("replay_blocked")
    );
    assert_eq!(end.steps, 2);
}

#[test]
fn a_scroll_event_cannot_certify_an_unrelated_action() {
    for action in [
        call("tap", json!({"element":[250,300]})),
        call("swipe", json!({"start":[100,200],"end":[600,200]})),
    ] {
        let (_, end) = script(
            request(Some(false), false),
            vec![
                ready(),
                frame(false),
                image(),
                frame(true),
                action,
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
            route(true),
            Event::Pause,
            Event::Resume,
            ready(),
            frame(false),
            frame(true),
            image(),
            frame(true),
            finish(),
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
            route(false),
            ready(),
            frame(false),
            failure(),
            read(),
            frame(false),
            finish(),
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
            image(),
            frame(true),
            call("tap", json!({"element":[1000,250]})),
            Event::Cancel,
        ],
    );
    assert_eq!(turns[5]["effect"]["point"], json!({"x":1079,"y":600}));
    assert!(turns[5]["effect"].get("swipe").is_none());
}

#[test]
fn selecting_a_display_never_dispatches_or_reads_an_app_substituted_for_a_pinned_target() {
    for background in [true, false] {
        let (turns, end) = script(
            request(None, true),
            vec![
                call(
                    "select_display",
                    json!({"app":"微信","background":background}),
                ),
                ready(),
                Event::Resolved {
                    package: "another.app".into(),
                },
            ],
        );
        assert_eq!(turns[2]["effect"]["pin"], "com.tencent.mm");
        assert_eq!(turns.len(), 3);
        assert_eq!(end.steps, 0);
        assert_eq!(end.status, Status::End(Terminal::Stop));
    }
}

#[test]
fn unavailable_tool_recovers_by_launching_without_replaying_a_retired_route() {
    let host = Event::Observed {
        observation: Box::new(Observation {
            package: "private.host".into(),
            host: true,
            key: "hidden".into(),
            ..Default::default()
        }),
    };
    let (turns, end) = script(
        request(None, false),
        vec![
            route(false),
            ready(),
            host.clone(),
            read(),
            host,
            call("launch", json!({"app":"阅读器"})),
            Event::Resolved {
                package: "example.reader".into(),
            },
            Event::Executed {
                result: Dispatch::Dispatched,
            },
            frame(false),
            read(),
            frame(false),
            finish(),
        ],
    );
    assert_eq!(turns[5]["progress"], "tool_no_surface");
    assert_eq!(end.steps, 1);
    assert_eq!(end.status, Status::End(Terminal::ModelReportedComplete));
    for turn in [&turns[3], &turns[5]] {
        let messages = &turn["effect"]["messages"];
        assert_eq!(messages.as_array().unwrap().len(), 2);
        assert!(messages.to_string().contains("read_screen"));
        for hidden in ["private.host", "select_display"] {
            assert!(!messages.to_string().contains(hidden));
        }
    }
    assert_eq!(
        turns
            .iter()
            .filter(|turn| turn["effect"]["type"] == "dispatch")
            .count(),
        1
    );
}

#[test]
fn model_access_failures_are_distinct_from_device_permissions_and_never_retried() {
    for cause in [
        "model_credentials",
        "model_access",
        "system_permission",
        "accessibility_lost",
        "shizuku_lost",
        "protected_surface",
        "review_changed",
    ] {
        let blocked: Event =
            serde_json::from_value(json!({"type":"blocked","cause":cause})).unwrap();
        let (turns, end) = if cause.starts_with("model") {
            script(request(None, false), vec![blocked])
        } else {
            script(
                request(Some(false), false),
                vec![ready(), frame(false), call("back", json!({})), blocked],
            )
        };
        assert_eq!(turns.len(), if cause.starts_with("model") { 1 } else { 4 });
        assert_eq!(end.status, Status::End(Terminal::Failed));
        assert_eq!(end.progress, "blocked");
        assert_eq!(
            serde_json::to_value(end.effect).unwrap()["message"],
            json!({"code":"blocked","cause":cause})
        );
    }
    assert!(
        serde_json::from_value::<Event>(json!({"type":"blocked","cause":"arbitrary-content"}))
            .is_err()
    );
}

#[test]
fn chat_inspects_a_pinned_app_in_place_on_both_displays() {
    for background in [false, true] {
        let task = serde_json::from_value(json!({
            "goal":"打开美团查看推荐", "runId":"r","inspectApp":"美团",
            "background":background, "backgroundAvailable":true,"level":"FULL"
        }))
        .unwrap();
        let pkg = "com.sankuai.meituan";
        let page = |key: &str| Event::Observed {
            observation: Box::new(Observation {
                package: pkg.into(),
                key: key.into(),
                window_key: "fixture window".into(),
                targets: [("1".into(), "早餐".into()), ("2".into(), "美食".into())].into(),
                width: 1080,
                height: 2400,
                ..Default::default()
            }),
        };
        let (turns, end) = script(
            task,
            vec![
                ready(),
                Event::Resolved {
                    package: pkg.into(),
                },
                Event::Executed {
                    result: Dispatch::Dispatched,
                },
                page("loading"),
                read(),
                page("visible"),
                call("report_visible", json!({"ids":[2]})),
            ],
        );
        assert_eq!(
            turns[0]["effect"],
            json!({"type":"prepare","background":background})
        );
        assert_eq!(
            turns[1]["effect"],
            json!({"type":"resolve","app":"美团","kind":"label","pin":pkg})
        );
        assert_eq!(turns[2]["effect"]["action"]["name"], "launch");
        assert_eq!(turns[4]["progress"], "inspect");
        assert_eq!(turns[6]["progress"], "inspect");
        assert_eq!(
            turns
                .iter()
                .filter(|t| t["effect"]["type"] == "dispatch")
                .count(),
            1
        );
        assert!(
            turns
                .iter()
                .all(|t| t["background"] == background && t["effect"]["image"] != true)
        );
        assert_eq!(serde_json::to_value(&end).unwrap()["status"], "OBSERVED");
        assert!(
            matches!(end.effect,Effect::Done{message: TaskMessage::Observed { labels, package },..} if labels == ["美食"] && package == pkg)
        );
    }
}

#[test]
fn inspection_never_falls_back_to_an_unrelated_app_or_display() {
    for package in ["", "com.sankuai.meituan.takeoutnew", "other.app"] {
        let mut task = request(Some(true), true);
        task.config.goal = "打开美团看看".into();
        task.config.inspect_app = Some("美团".into());
        let (turns, end) = script(
            task,
            vec![
                ready(),
                Event::Resolved {
                    package: package.into(),
                },
            ],
        );
        assert_eq!(turns.len(), 2);
        assert!(matches!(
            end.effect,
            Effect::Done {
                status: Terminal::Failed,
                ..
            }
        ));
    }
    for (bg, available) in [(None, true), (Some(true), false)] {
        let mut task = request(bg, available);
        task.config.goal = "打开美团看看".into();
        task.config.inspect_app = Some("美团".into());
        let (turns, end) = script(task, vec![]);
        assert!(turns.is_empty());
        assert!(matches!(
            end.effect,
            Effect::Done {
                status: Terminal::Failed,
                ..
            }
        ));
    }
}

#[test]
fn smart_progress_distinguishes_everyday_actions_and_manual_or_critical_requests() {
    for (user, intent, reason) in [
        (
            "打开文章列表，点击前先问我",
            "navigate",
            Some("smart_requested"),
        ),
        ("打开文章列表", "pay", Some("smart_critical")),
        ("打开文章列表", "send", Some("smart_critical")),
        ("打开文章列表", "inspect", None),
        ("打开文章列表", "commit", None),
    ] {
        let mut task = request(Some(false), false);
        task.config.level = aries_core::Level::Smart;
        task.config.user_request = Some(user.into());
        let (turns, end) = script(
            task,
            vec![
                ready(),
                frame(false),
                read(),
                frame(false),
                call("tap", json!({"id":1,"intent":intent})),
                Event::Cancel,
            ],
        );
        assert!(!turns.iter().any(|t| t["progress"] == "smart_review"));
        if let Some(code) = reason {
            assert_eq!(turns[5]["progress"], code);
            assert_eq!(turns[5]["status"], "WAITING_CONFIRM");
        } else {
            assert_eq!(turns[5]["effect"]["type"], "dispatch");
        }
        assert_eq!(end.steps, 0);
        assert_eq!(end.status, Status::End(Terminal::Cancelled));
    }
}

fn smart_editor(idle: u64) -> (Task, Event) {
    let goal = "设置明天上午10点的闹钟";
    let task = serde_json::from_value(json!({
        "runId":"r","goal":goal,"userRequest":goal,"level":"SMART","verifyAlarmList":true,
        "clockGoal":{"package":"com.android.deskclock","time":{"hour":10,"minute":0}},
        "background":false,"idleTimeoutMs":idle,
    }))
    .unwrap();
    let page=serde_json::from_value(json!({"type":"observed","observation":{
        "key":"clock","windowKey":"clock","package":"com.android.deskclock","width":1080,"height":2400,
        "picker":{"key":"picker","adding":true,"canSaveOnce":true,
            "hour":{"value":8,"forward":true,"backward":true},
            "minute":{"value":0,"forward":true,"backward":true}}
    }})).unwrap();
    (task, page)
}

#[test]
fn clock_review_errors_yield_one_bound_prompt_and_never_auto_approve() {
    for idle in [20_000, 180_000] {
        for error in [
            Event::Timeout,
            Event::RequestFailed {
                retryable: true,
                retry_after_ms: None,
            },
            Event::Reviewed { message: None },
            Event::Reviewed {
                message: Some(json!({"role":"assistant","content":"approve"})),
            },
            Event::Reviewed {
                message: Some(
                    json!({"role":"assistant","content":json!({"name":"review_action","arguments":{"request_id":"old","decision":"approve"}}).to_string()}),
                ),
            },
        ] {
            let (task, page) = smart_editor(idle);
            let (turns, end) = script(task, vec![ready(), page, error, Event::Cancel]);
            assert_eq!(turns[2]["progress"], "smart_review");
            // Prepare and first capture consumed 100 ms each from the idle budget.
            assert_eq!(turns[2]["timeoutMs"], (idle - 200).min(30_000));
            assert_eq!(turns[3]["progress"], "smart_unavailable");
            assert_eq!(turns[3]["status"], "WAITING_CONFIRM");
            assert_eq!(turns[3]["timeoutMs"], 300_000);
            assert_eq!(end.steps, 0);
            assert_eq!(end.status, Status::End(Terminal::Cancelled));
        }
    }
}

#[test]
fn expired_budget_before_a_clock_review_still_bounds_the_user_prompt() {
    let (task, list) = smart_editor(150);
    let (turns, end) = script(task, vec![ready(), list, Event::Cancel]);
    assert_eq!(turns[2]["progress"], "smart_unavailable");
    assert_eq!(turns[2]["timeoutMs"], 300_000);
    assert_eq!(turns[2]["status"], "WAITING_CONFIRM");
    assert_eq!(end.steps, 0);
}
