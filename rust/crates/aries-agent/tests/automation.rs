//! Behavioral regressions for the shared engine on foreground and isolated surfaces.
//! Exercise native tool calls and their actual receipts. No phone or network required.
use aries_agent::Agent;
use aries_core::task::{Input, Target, Warning};
use aries_core::{
    Config, Dispatch, Effect, Event, Level, Message, Observation, Prompt, TaskMessage, Terminal,
};
use serde_json::{Value, json};

mod common;
use common::call;

#[path = "automation/approval.rs"]
mod approval;
#[path = "automation/handoff.rs"]
mod handoff;

#[path = "automation/recovery.rs"]
mod recovery;

#[path = "automation/feed.rs"]
mod feed;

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

fn observed(observation: Observation) -> Event {
    Event::Observed {
        observation: Box::new(observation),
    }
}

fn tap(id: u32) -> Event {
    call("tap", json!({"id":id}))
}

fn scroll() -> Event {
    call("scroll", json!({"direction":"down"}))
}

fn image() -> Event {
    call("observe_image", json!({}))
}

fn finish() -> Event {
    call("finish", json!({"message":"已找到"}))
}

fn executed(result: Dispatch) -> Event {
    Event::Executed { result }
}

fn answer(text: &str) -> Event {
    Event::Answer {
        accepted: true,
        text: text.into(),
    }
}

#[track_caller]
fn request(effect: Effect, image: bool) -> Vec<Message> {
    let Effect::Request {
        messages,
        tools,
        image: attached,
        ..
    } = effect
    else {
        panic!("expected model request, got {effect:?}")
    };
    assert_eq!(attached, image);
    assert!(!tools.is_empty());
    assert_eq!(messages[0].role, "system");
    assert_eq!(messages[1].role, "user");
    // Never truncate a batch between its assistant turn and any receipt.
    let mut history = messages[2..].iter();
    while let Some(turn) = history.next() {
        assert_eq!(turn.role, "assistant");
        assert!(!turn.tool_calls.is_empty());
        for call in &turn.tool_calls {
            assert_eq!(call["type"], "function");
            assert!(
                tools
                    .iter()
                    .any(|t| t["function"]["name"] == call["function"]["name"])
            );
            let reply = history.next().unwrap();
            assert_eq!(reply.role, "tool");
            assert_eq!(reply.tool_call_id.as_deref(), call["id"].as_str());
        }
    }
    messages
}

#[track_caller]
fn result(effect: Effect, ok: bool, code: &str) -> Value {
    let messages = request(effect, code == "image");
    let latest = messages.last().unwrap();
    let body: Value = serde_json::from_str(&latest.content).unwrap();
    let receipt = match latest.role.as_str() {
        "tool" => body,
        "user" if messages.len() == 2 => body["previous_result"].clone(),
        _ => panic!("missing paired tool receipt or scope transition"),
    };
    assert_eq!(receipt["code"], code, "{receipt}");
    assert_eq!(receipt["ok"], ok, "{receipt}");
    receipt
}

#[track_caller]
fn rejected(effect: Effect, code: &str) {
    let receipt = result(effect, false, code);
    assert!(receipt["data"].is_null());
    assert!(!receipt["message"].as_str().unwrap().is_empty());
}

#[track_caller]
fn read(a: &mut Agent, o: Observation) -> Value {
    let steps = a.steps;
    reobserve(a.advance(call("read_screen", json!({}))));
    let page = result(a.advance(observed(o)), true, "screen");
    assert_eq!(a.steps, steps);
    page["data"].clone()
}

#[track_caller]
fn capture(a: &mut Agent, mut o: Observation) {
    let steps = a.steps;
    assert_eq!(a.advance(image()), Effect::Observe { image: true });
    o.has_image = true;
    result(a.advance(observed(o)), true, "image");
    assert_eq!(a.steps, steps);
}

fn requested(c: Config, o: Observation) -> Agent {
    let mut a = Agent::new(c);
    reobserve(a.advance(Event::Start));
    let initial = request(a.advance(observed(o)), false);
    assert_eq!(initial.len(), 2);
    a
}

fn bound(c: Config, o: Observation) -> Agent {
    let mut a = requested(c, o.clone());
    read(&mut a, o);
    a
}

fn ready() -> Agent {
    bound(config(), screen("A"))
}

#[track_caller]
fn terminal(e: Effect, s: Terminal) {
    let Effect::Done { status, .. } = e else {
        panic!("expected terminal, got {e:?}")
    };
    assert_eq!(s, status);
}

#[track_caller]
fn prompt(e: Effect, p: Prompt) -> TaskMessage {
    let Effect::Ask { kind, message } = e else {
        panic!("expected {p:?}, got {e:?}")
    };
    assert_eq!(p, kind);
    assert!(!matches!(&message, TaskMessage::Model { text } if text.is_empty()));
    message
}

#[track_caller]
fn reobserve(e: Effect) {
    assert_eq!(e, Effect::Observe { image: false });
}

const FRAME_DELAYS: [u64; 6] = [100, 200, 300, 500, 800, 1000];

#[track_caller]
fn frame_retry(a: &mut Agent, o: Observation, millis: u64) {
    let steps = a.steps;
    assert_eq!(a.advance(observed(o)), Effect::Wait { millis });
    reobserve(a.advance(Event::Wake));
    assert_eq!(a.steps, steps);
}

#[track_caller]
fn dispatched(e: Effect, name: &str) {
    let Effect::Dispatch { action, .. } = e else {
        panic!("expected dispatch, got {e:?}")
    };
    assert_eq!(action.name, name);
}

#[test]
fn surface_metadata_is_not_a_read_or_permission_to_act() {
    let mut a = Agent::new(config());
    reobserve(a.advance(Event::Start));
    let messages = request(a.advance(observed(screen("private-signature"))), false);
    let body = messages[1].content.as_str();
    assert!(body.contains("sample.reader"));
    for private in ["private-signature", "详情", "文章列表"] {
        assert!(!body.contains(private));
    }
    rejected(a.advance(tap(1)), "read_required");
    rejected(a.advance(finish()), "not_verified");
    let data = read(&mut a, screen("private-signature"));
    assert_eq!(data["text"], "文章列表");
    assert!(!data.to_string().contains("private-signature"));
    terminal(a.advance(finish()), Terminal::ModelReportedComplete);
    assert_eq!(a.steps, 0);
}

#[test]
fn invalid_target_requires_new_evidence_before_dispatch() {
    let mut a = ready();
    rejected(a.advance(tap(42)), "read_required");
    let mut o = screen("B");
    o.text = "新界面".into();
    o.targets.remove("1");
    o.targets.insert("42".into(), "详情".into());
    assert_eq!(read(&mut a, o)["text"], "新界面");
    rejected(a.advance(tap(1)), "read_required");
    let effect = a.advance(tap(42));
    assert!(matches!(&effect, Effect::Dispatch { key, .. } if key == "B"));
    dispatched(effect, "tap");
    assert_eq!(a.steps, 0);
}

#[test]
fn find_only_authorizes_matching_ids_and_does_not_upload_the_whole_page() {
    let mut a = requested(config(), screen("A"));
    reobserve(a.advance(call("find_element", json!({"query":"详情"}))));
    let receipt = result(a.advance(observed(screen("A"))), true, "matches");
    assert_eq!(
        receipt["data"],
        json!({"matches":[{"id":1,"label":"详情"}]})
    );
    rejected(a.advance(tap(2)), "read_required");
    dispatched(a.advance(tap(1)), "tap");
}

#[test]
fn read_tools_preserve_control_state_and_numeric_order_across_pages() {
    let mut o = screen("A");
    for id in [3, 11, 53] {
        o.targets.insert(id.to_string(), "在此选择".into());
        o.controls.insert(
            id.to_string(),
            aries_core::Control {
                role: "开关".into(),
                checked: Some(id == 3),
                clickable: true,
                disabled: id == 11,
                ..Default::default()
            },
        );
    }
    let mut a = requested(config(), o.clone());
    let first = read(&mut a, o.clone());
    assert_eq!(first["elements"][2]["checked"], true);
    assert_eq!(first["elements"][2]["actions"], json!(["tap"]));
    reobserve(a.advance(call("find_element", json!({"query":"在此选择"}))));
    let receipt = result(a.advance(observed(o)), true, "matches");
    let hits = &receipt["data"]["matches"];
    assert_eq!(hits[0]["id"], 3);
    assert_eq!(hits[1]["id"], 11);
    assert_eq!(hits[1]["disabled"], true);
    assert!(hits[1]["actions"].is_null());
    assert_eq!(hits[2]["id"], 53);
}

#[test]
fn paginated_reads_expose_only_visible_page_ids_and_compact_previous_results() {
    let mut o = screen("A");
    for id in 4..=49 {
        o.targets.insert(id.to_string(), format!("第{id}项"));
    }
    let mut a = requested(config(), o.clone());
    let first = read(&mut a, o.clone());
    assert_eq!(first["next_offset"], 48);
    assert_eq!(first["elements"].as_array().unwrap().len(), 48);
    rejected(a.advance(tap(49)), "read_required");
    reobserve(a.advance(call("read_screen", json!({"offset":48}))));
    let effect = a.advance(observed(o));
    let transcript = request(effect.clone(), false);
    assert!(!transcript.iter().any(|m| m.content.contains("文章列表")));
    let second = result(effect, true, "screen");
    assert_eq!(second["data"]["elements"][0]["id"], 49);
    assert!(second["data"]["next_offset"].is_null());
    prompt(a.advance(tap(49)), Prompt::Confirm);
}

#[test]
fn missing_focus_is_actionable() {
    let mut a = ready();
    let error = result(
        a.advance(call("type", json!({"text":"hello"}))),
        false,
        "focus_required",
    );
    assert!(error["message"].as_str().unwrap().contains("聚焦"));
    dispatched(a.advance(tap(1)), "tap");
}

#[test]
fn unsupported_controls_and_conflicting_selectors_never_reach_device_io() {
    for candidate in [
        call("tap", json!({})),
        call("tap", json!({"id":1,"element":[60,70]})),
        call("tap", json!({"element":[1,2],"x":950})),
        call("type", json!({"text":"test","id":"7"})),
        call("type", json!({"text":"x","extra":"y"})),
        call("swipe", json!({"start":[1,2],"end":[1,3],"extra":44})),
        call("swipe", json!({"start":[1,2],"end":[1,3],"duration_ms":-1})),
        call("swipe", json!({"start":[1,2],"end":[1,3],"direction":"up"})),
        call("back", json!({"text":"x"})),
        call("wait", json!({"duration_ms":60001})),
    ] {
        let mut a = bound(
            config(),
            Observation {
                focused: true,
                ..screen("A")
            },
        );
        rejected(a.advance(candidate), "invalid_arguments");
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn conflicting_swipe_coordinates_require_a_new_tool_before_any_device_io() {
    let mut a = ready();
    rejected(
        a.advance(call(
            "swipe",
            json!({"start":[1,2],"end":[1,3],"start_y":44}),
        )),
        "invalid_arguments",
    );
    assert_eq!(a.steps, 0);
    dispatched(a.advance(scroll()), "swipe");
}

#[test]
fn pre_dispatch_refusal_returns_a_specific_error_and_invalidates_old_ids() {
    for (r, code) in [
        (Dispatch::TargetNotFound, "not_found"),
        (Dispatch::FocusRequired, "focus_required"),
        (Dispatch::InvalidArgument, "invalid_arguments"),
        (Dispatch::Unsupported, "unsupported"),
    ] {
        let mut a = ready();
        dispatched(a.advance(tap(1)), "tap");
        reobserve(a.advance(executed(r)));
        rejected(a.advance(observed(screen("B"))), code);
        rejected(a.advance(tap(1)), "read_required");
        read(&mut a, screen("B"));
        dispatched(a.advance(tap(1)), "tap");
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn unknown_outcome_verifies_before_another_model_request() {
    let mut a = ready();
    dispatched(a.advance(tap(1)), "tap");
    reobserve(a.advance(executed(Dispatch::OutcomeUnknown)));
    prompt(a.advance(observed(screen("B"))), Prompt::Verify);
    reobserve(a.advance(answer("")));
    result(a.advance(observed(screen("B"))), true, "verified_by_user");
    read(&mut a, screen("B"));
    rejected(a.advance(tap(1)), "replay_blocked");
    assert_eq!(a.steps, 1);
}

#[test]
fn denied_is_terminal_even_after_retry_event() {
    let mut a = ready();
    dispatched(a.advance(tap(1)), "tap");
    let denied = a.advance(executed(Dispatch::Denied));
    terminal(denied.clone(), Terminal::Failed);
    assert_eq!(a.advance(tap(1)), denied);
}

#[test]
fn stale_target_can_be_replanned_and_finish_requires_a_fresh_read() {
    let mut a = ready();
    dispatched(a.advance(tap(1)), "tap");
    reobserve(a.advance(executed(Dispatch::Stale)));
    rejected(a.advance(observed(screen("B"))), "stale");
    read(&mut a, screen("B"));
    dispatched(a.advance(tap(1)), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    result(a.advance(observed(screen("C"))), true, "dispatched");
    rejected(a.advance(finish()), "not_verified");
    read(&mut a, screen("C"));
    terminal(a.advance(finish()), Terminal::ModelReportedComplete);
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
    request(a.advance(observed(screen("ok"))), false);
}

#[test]
fn single_window_change_never_spends_a_step() {
    let mut a = Agent::new(config());
    reobserve(a.advance(Event::Start));
    frame_retry(&mut a, Observation::default(), 100);
    request(a.advance(observed(screen("stable"))), false);
    assert_eq!(a.steps, 0);
}

#[test]
fn no_effect_cannot_be_reported_complete_or_silently_replayed() {
    let mut a = ready();
    dispatched(a.advance(tap(1)), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    rejected(a.advance(observed(screen("A"))), "unchanged");
    read(&mut a, screen("A"));
    rejected(a.advance(finish()), "not_verified");
    rejected(a.advance(tap(1)), "replay_blocked");
    assert_eq!(a.steps, 1);
}

#[test]
fn equivalent_swipe_cannot_replay_a_scroll_that_did_not_move() {
    let mut a = ready();
    dispatched(a.advance(scroll()), "swipe");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    rejected(a.advance(observed(screen("A"))), "unchanged");
    capture(&mut a, screen("A"));
    rejected(
        a.advance(call(
            "swipe",
            json!({"start":[500,760],"end":[500,260],"duration_ms":300}),
        )),
        "replay_blocked",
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
    let mut a = bound(config(), before);
    dispatched(a.advance(tap(1)), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    frame_retry(&mut a, Observation::default(), 100);
    rejected(a.advance(observed(screen("A"))), "unchanged");
    read(&mut a, screen("A"));
    rejected(a.advance(tap(1)), "replay_blocked");
}

#[test]
fn transient_preflight_failure_cannot_erase_the_last_unverified_input() {
    let mut a = ready();
    dispatched(a.advance(tap(1)), "tap");
    reobserve(a.advance(executed(Dispatch::OutcomeUnknown)));
    prompt(a.advance(observed(screen("A"))), Prompt::Verify);
    reobserve(a.advance(answer("")));
    result(a.advance(observed(screen("A"))), true, "verified_by_user");
    dispatched(a.advance(scroll()), "swipe");
    reobserve(a.advance(executed(Dispatch::Stale)));
    rejected(a.advance(observed(screen("A"))), "stale");
    read(&mut a, screen("A"));
    rejected(a.advance(tap(1)), "replay_blocked");
}

#[test]
fn changing_coordinate_format_does_not_reauthorize_a_repeat() {
    let mut a = ready();
    let point = || call("tap", json!({"element":[20,30]}));
    rejected(a.advance(point()), "image_required");
    capture(&mut a, screen("A"));
    prompt(a.advance(point()), Prompt::Confirm);
    assert_eq!(a.advance(answer("")), Effect::Observe { image: true });
    dispatched(
        a.advance(observed(Observation {
            has_image: true,
            ..screen("A")
        })),
        "tap",
    );
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    rejected(a.advance(observed(screen("A"))), "unchanged");
    capture(&mut a, screen("A"));
    rejected(
        a.advance(call("tap", json!({"element":[20.0,30.0]}))),
        "replay_blocked",
    );
    assert_eq!(a.steps, 1);
}

#[test]
fn image_substep_and_readback_work_on_last_action_step() {
    let mut a = requested(
        Config {
            max_steps: 1,
            ..config()
        },
        screen("A"),
    );
    capture(&mut a, screen("A"));
    read(&mut a, screen("A"));
    dispatched(a.advance(tap(1)), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    result(a.advance(observed(screen("B"))), true, "dispatched");
    read(&mut a, screen("B"));
    terminal(a.advance(finish()), Terminal::ModelReportedComplete);
    assert_eq!(a.steps, 1);
}

#[test]
fn only_explicit_image_receipts_upload_a_frame_on_either_surface() {
    for isolated in [false, true] {
        let mut a = Agent::new(Config {
            isolated,
            ..config()
        });
        reobserve(a.advance(Event::Start));
        let mut o = Observation {
            poor_tree: true,
            ..screen("poor")
        };
        let mut effect = a.advance(observed(o.clone()));
        if isolated {
            assert_eq!(effect, Effect::Observe { image: true });
            o.has_image = true;
            effect = a.advance(observed(o.clone()));
        }
        request(effect, false);
        capture(&mut a, o.clone());
        let retry = a.advance(Event::RequestFailed {
            retryable: true,
            retry_after_ms: Some(20),
        });
        result(retry, true, "image");
        result(
            a.advance(call("note", json!({"text":"已核对"}))),
            true,
            "noted",
        );
        assert_eq!(a.steps, 0);
        terminal(a.advance(finish()), Terminal::ModelReportedComplete);
    }
}

#[test]
fn repeated_image_requests_are_bounded_without_spending_steps_or_manual_takeover() {
    let mut a = requested(config(), screen("A"));
    for _ in 0..15 {
        capture(&mut a, screen("A"));
    }
    assert_eq!(a.advance(image()), Effect::Observe { image: true });
    terminal(
        a.advance(observed(Observation {
            has_image: true,
            ..screen("A")
        })),
        Terminal::Stop,
    );
    assert_eq!(a.steps, 0);
}

#[test]
fn missing_image_with_text_can_recover_by_reading() {
    let mut a = requested(config(), screen("A"));
    assert_eq!(a.advance(image()), Effect::Observe { image: true });
    rejected(a.advance(observed(screen("A"))), "image_unavailable");
    rejected(
        a.advance(call("tap", json!({"element":[20,30]}))),
        "image_required",
    );
    read(&mut a, screen("A"));
    dispatched(a.advance(tap(1)), "tap");
    assert_eq!(a.steps, 0);
}

#[test]
fn unreadable_screen_never_guesses_coordinates() {
    let mut a = requested(config(), screen("A"));
    assert_eq!(a.advance(image()), Effect::Observe { image: true });
    let mut o = screen("A");
    o.text.clear();
    o.targets.clear();
    o.poor_tree = true;
    rejected(a.advance(observed(o)), "image_unavailable");
    for name in ["tap", "long_press", "double_tap"] {
        let effect = a.advance(call(name, json!({"element":[300,500]})));
        if name == "double_tap" {
            terminal(effect, Terminal::Stop);
        } else {
            rejected(effect, "image_required");
        }
    }
    assert_eq!(a.steps, 0);
}

#[test]
fn virtual_screen_requires_its_own_image() {
    let mut a = Agent::new(Config {
        isolated: true,
        ..config()
    });
    reobserve(a.advance(Event::Start));
    for delay in FRAME_DELAYS {
        assert_eq!(
            a.advance(observed(screen("A"))),
            Effect::Observe { image: true }
        );
        frame_retry(&mut a, screen("A"), delay);
    }
    assert_eq!(
        a.advance(observed(screen("A"))),
        Effect::Observe { image: true }
    );
    prompt(a.advance(observed(screen("A"))), Prompt::TakeOver);
    assert_eq!(a.steps, 0);
}

#[test]
fn virtual_display_without_a_target_allows_launch_but_not_input() {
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
    rejected(a.advance(scroll()), "no_surface");
    assert_eq!(
        a.advance(call("launch", json!({"app":"Browser"}))),
        Effect::Resolve {
            app: "Browser".into()
        }
    );
    assert_eq!(a.steps, 0);
}

#[test]
fn host_content_is_never_shared_or_automated() {
    let mut a = Agent::new(config());
    reobserve(a.advance(Event::Start));
    let effect = a.advance(observed(Observation {
        host: true,
        ..screen("host")
    }));
    let messages = request(effect.clone(), false);
    assert!(!messages[1].content.contains("sample.reader"));
    let Effect::Request { tools, .. } = effect else {
        unreachable!()
    };
    for available in ["read_screen", "observe_image", "tap", "finish"] {
        assert!(tools.iter().any(|t| t["function"]["name"] == available));
    }
    rejected(a.advance(tap(1)), "no_surface");
    assert_eq!(a.steps, 0);
}

#[test]
fn note_is_scoped_and_does_not_use_a_device_step() {
    let mut a = ready();
    let effect = a.advance(call("note", json!({"text":"blue"})));
    let messages = request(effect.clone(), false);
    let current: Value = serde_json::from_str(&messages[1].content).unwrap();
    assert_eq!(current["notes"], json!(["blue"]));
    result(effect, true, "noted");
    assert_eq!(a.steps, 0);
    terminal(a.advance(finish()), Terminal::ModelReportedComplete);
    let mut other = ready();
    let second = request(other.advance(call("note", json!({"text":"red"}))), false);
    assert!(!second.iter().any(|m| m.content.contains("blue")));
}

#[test]
fn interaction_can_be_answered_in_the_same_virtual_session() {
    let o = Observation {
        has_image: true,
        ..screen("A")
    };
    let mut a = requested(
        Config {
            isolated: true,
            ..config()
        },
        o.clone(),
    );
    assert_eq!(
        prompt(
            a.advance(call("interact", json!({"message":"时间"}))),
            Prompt::Input
        ),
        TaskMessage::Model {
            text: "时间".into()
        }
    );
    prompt(a.advance(answer(" ")), Prompt::Input);
    reobserve(a.advance(answer("明早")));
    let reply = result(a.advance(observed(o)), true, "answered");
    assert_eq!(reply["data"]["answer"], "明早");
    assert_eq!(a.steps, 0);
}

#[test]
fn answer_survives_window_gaps_and_retry_but_is_not_repeated_as_new_input() {
    let mut a = ready();
    prompt(
        a.advance(call("interact", json!({"message":"出发地"}))),
        Prompt::Input,
    );
    reobserve(a.advance(answer("上海虹桥")));
    frame_retry(&mut a, Observation::default(), 100);
    let first = a.advance(observed(Observation {
        poor_tree: true,
        ..screen("B")
    }));
    let retry = a.advance(Event::RequestFailed {
        retryable: true,
        retry_after_ms: None,
    });
    assert_eq!(request(first.clone(), false), request(retry, false));
    assert_eq!(
        result(first, true, "answered")["data"]["answer"],
        "上海虹桥"
    );
    let current = request(a.advance(call("note", json!({"text":"已记下"}))), false);
    assert!(!current.iter().any(|m| m.content.contains("上海虹桥")));
    assert_eq!(a.steps, 0);
}

#[test]
fn unknown_api_is_not_executed_and_model_can_replan() {
    for (candidate, reason) in [
        (
            call("call_api", json!({"url":"https://invalid.invalid"})),
            "unknown_tool",
        ),
        (call("clipboard", json!({"set":"test"})), "unknown_tool"),
        (call("notify", json!({"text":"test"})), "unknown_tool"),
        (
            call("select_display", json!({"background":true})),
            "display_locked",
        ),
        (call("save_alarm", json!({})), "unknown_tool"),
    ] {
        let mut a = ready();
        rejected(a.advance(candidate), reason);
        assert_eq!(a.steps, 0);
        dispatched(a.advance(scroll()), "swipe");
    }
}

#[test]
fn approved_queries_are_bound_to_one_frame_and_do_not_dispatch_inputs() {
    for name in ["get_current_package", "get_page_info"] {
        for level in [Level::Cautious, Level::Balanced, Level::Convenient] {
            let mut a = requested(Config { level, ..config() }, screen("A"));
            assert!(
                matches!(prompt(a.advance(call(name, json!({}))), Prompt::Confirm), TaskMessage::ConfirmQuery { package, count: 1, page } if package == "sample.reader" && page == (name == "get_page_info"))
            );
            reobserve(a.advance(answer("")));
            let response = result(a.advance(observed(screen("A"))), true, "metadata");
            let data = &response["data"];
            if name == "get_current_package" {
                assert_eq!(data, &json!({"package":"sample.reader"}));
            } else {
                assert_eq!(
                    data,
                    &json!({"package":"sample.reader","width":1080,"height":2400,"elements":3})
                );
            }
            assert_eq!(a.steps, 0);
            prompt(a.advance(call(name, json!({}))), Prompt::Confirm);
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
        a.advance(call("get_current_package", json!({}))),
        Prompt::Confirm,
    );
    reobserve(a.advance(answer("")));
    reobserve(a.advance(observed(screen("B"))));
    rejected(a.advance(observed(screen("B"))), "stale");
    rejected(
        a.advance(call(
            "get_page_info",
            json!({"url":"https://invalid.invalid"}),
        )),
        "invalid_arguments",
    );
    prompt(a.advance(call("get_page_info", json!({}))), Prompt::Confirm);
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
            o.clone(),
        );
        reobserve(a.advance(call("read_screen", json!({}))));
        rejected(a.advance(observed(o)), "no_surface");
        for tool in ["get_page_info", "observe_image"] {
            rejected(a.advance(call(tool, json!({}))), "no_surface");
        }
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn manual_hand_off_can_resume_or_cancel() {
    for accepted in [true, false] {
        let mut a = ready();
        let ask = a.advance(call("take_over", json!({"message":"手动完成"})));
        assert_eq!(
            prompt(ask, Prompt::TakeOver),
            TaskMessage::Model {
                text: "手动完成".into()
            }
        );
        let response = a.advance(Event::Answer {
            accepted,
            text: String::new(),
        });
        if accepted {
            reobserve(response);
            result(a.advance(observed(screen("A"))), true, "resumed");
            rejected(a.advance(tap(1)), "read_required");
        } else {
            terminal(response, Terminal::Cancelled)
        }
    }
}

#[test]
fn changes_need_explicit_consent_even_in_convenient_mode() {
    for level in [Level::Cautious, Level::Balanced, Level::Convenient] {
        let mut a = bound(Config { level, ..config() }, screen("A"));
        assert!(
            matches!(prompt(a.advance(tap(2)), Prompt::Confirm), TaskMessage::ConfirmAction { target: Target::Label(label), .. } if label.contains("提交"))
        );
        reobserve(a.advance(answer("")));
        dispatched(a.advance(observed(screen("A"))), "tap");
        reobserve(a.advance(executed(Dispatch::Dispatched)));
        result(a.advance(observed(screen("B"))), true, "dispatched");
        read(&mut a, screen("B"));
        prompt(a.advance(tap(2)), Prompt::Confirm);
    }
}

#[test]
fn confirmation_rechecks_the_same_image_before_dispatch() {
    let o = Observation {
        has_image: true,
        ..screen("A")
    };
    let mut a = bound(config(), o.clone());
    prompt(a.advance(tap(2)), Prompt::Confirm);
    assert_eq!(a.advance(answer("")), Effect::Observe { image: true });
    dispatched(a.advance(observed(o)), "tap");
}

#[test]
fn changed_page_consumes_approval_without_dispatch() {
    let mut a = ready();
    prompt(a.advance(tap(2)), Prompt::Confirm);
    reobserve(a.advance(answer("")));
    reobserve(a.advance(observed(screen("B"))));
    let feedback = result(a.advance(observed(screen("B"))), false, "stale");
    assert!(feedback["message"].as_str().unwrap().contains("授权失效"));
    read(&mut a, screen("B"));
    prompt(a.advance(tap(2)), Prompt::Confirm);
    assert_eq!(a.steps, 0);
}

#[test]
fn explicit_rejection_cannot_replan() {
    let mut a = ready();
    prompt(a.advance(tap(2)), Prompt::Confirm);
    terminal(
        a.advance(Event::Answer {
            accepted: false,
            text: String::new(),
        }),
        Terminal::Cancelled,
    );
    terminal(a.advance(tap(1)), Terminal::Cancelled);
}

#[test]
fn configuration_levels_control_reading_and_editing_independently() {
    for (level, confirmed) in [
        (Level::Cautious, true),
        (Level::Balanced, true),
        (Level::Convenient, false),
    ] {
        let o = Observation {
            focused: true,
            ..screen("A")
        };
        let mut a = bound(Config { level, ..config() }, o);
        let result = a.advance(call("type", json!({"id":3,"text":"hello"})));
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
        dispatched(a.advance(scroll()), "swipe");
    }
}

#[test]
fn explicit_path_requires_current_visual_evidence_and_a_direction_does_not() {
    let mut a = ready();
    let stroke = || call("swipe", json!({"start":[500,750],"end":[500,250]}));
    rejected(a.advance(stroke()), "image_required");
    capture(&mut a, screen("A"));
    // A newer text receipt replaces the image, even if the window key stayed stable.
    read(&mut a, screen("A"));
    rejected(a.advance(stroke()), "image_required");
    dispatched(a.advance(call("swipe", json!({"direction":"up"}))), "swipe");
    assert_eq!(a.steps, 0);
}

#[test]
fn unavailable_image_cannot_reuse_the_previous_successful_capture() {
    let mut a = requested(
        Config {
            level: Level::Full,
            ..config()
        },
        screen("A"),
    );
    capture(&mut a, screen("A"));
    assert_eq!(a.advance(image()), Effect::Observe { image: true });
    rejected(a.advance(observed(screen("A"))), "image_unavailable");
    rejected(
        a.advance(call("tap", json!({"element":[500,480]}))),
        "image_required",
    );
    assert_eq!(a.steps, 0);
}

#[test]
fn horizontal_swipes_keep_their_approval_policy() {
    for (explicit, args) in [
        (false, json!({"direction":"left"})),
        (true, json!({"start":[240,500],"end":[760,500]})),
    ] {
        let mut a = ready();
        if explicit {
            capture(&mut a, screen("A"));
        }
        let text = prompt(a.advance(call("swipe", args)), Prompt::Confirm);
        assert!(
            matches!(text, TaskMessage::ConfirmAction { input: Input::Swipe { start, end }, .. } if !start.is_empty() && !end.is_empty() && start!=end)
        );
        assert_eq!(a.steps, 0);
        assert_eq!(a.advance(answer("")), Effect::Observe { image: explicit });
        let effect = a.advance(observed(Observation {
            has_image: explicit,
            ..screen("A")
        }));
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
    capture(&mut a, screen("A"));
    prompt(
        a.advance(call("swipe", json!({"start":[500,500],"end":[500,500]}))),
        Prompt::Confirm,
    );
}

#[test]
fn relaunching_the_same_unchanged_window_cannot_reset_progress_or_replay() {
    let mut a = requested(config(), screen("A"));
    let resolved = || Event::Resolved {
        package: "sample.reader".into(),
    };
    let launch = || call("launch", json!({"app":"Reader"}));
    assert!(matches!(a.advance(launch()), Effect::Resolve { .. }));
    dispatched(a.advance(resolved()), "launch");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    rejected(a.advance(observed(screen("A"))), "unchanged");
    read(&mut a, screen("A"));
    assert!(matches!(a.advance(launch()), Effect::Resolve { .. }));
    rejected(a.advance(resolved()), "replay_blocked");
    assert_eq!(a.steps, 1);
    // Changing strategy still works on the same observation.
    dispatched(a.advance(tap(1)), "tap");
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
            assert_eq!(
                model.advance(call("launch", json!({"app":"App"}))),
                Effect::Resolve { app: "App".into() }
            );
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
                    request(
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
    request(a.advance(observed(o)), false);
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
    assert!(matches!(
        prompt(a.advance(observed(o.clone())), Prompt::Confirm),
        TaskMessage::ConfirmRead { cloud: true, .. }
    ));
    reobserve(a.advance(answer("")));
    request(a.advance(observed(o.clone())), false);
    capture(&mut a, o);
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
    request(a.advance(observed(o.clone())), false);
    read(&mut a, o);
    prompt(a.advance(tap(2)), Prompt::Confirm);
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
        for level in [Level::Convenient, Level::Full] {
            let mut a = Agent::new(Config { level, ..config() });
            reobserve(a.advance(Event::Start));
            prompt(a.advance(observed(o.clone())), Prompt::TakeOver);
            assert_eq!(a.steps, 0);
        }
    }
}

#[test]
fn confirmation_cannot_override_sensitive_target() {
    let mut o = screen("A");
    o.targets.insert("2".into(), "确认转账".into());
    let mut a = bound(config(), o);
    prompt(a.advance(tap(2)), Prompt::TakeOver);
    reobserve(a.advance(answer("")));
    assert_eq!(a.steps, 0);
}

#[test]
fn resumed_confirmation_and_cancel_are_idempotent() {
    let mut a = ready();
    let question = a.advance(tap(2));
    prompt(question.clone(), Prompt::Confirm);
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
    assert_eq!(a.advance(tap(1)), Effect::Paused);
    reobserve(a.advance(Event::Resume));
    request(a.advance(observed(screen("B"))), false);
    rejected(a.advance(tap(1)), "read_required");
    assert_eq!(a.steps, 0);
}

#[test]
fn pause_during_dispatch_treats_the_operation_as_uncertain() {
    let mut a = ready();
    dispatched(a.advance(tap(1)), "tap");
    assert_eq!(a.advance(Event::Pause), Effect::Paused);
    reobserve(a.advance(Event::Resume));
    prompt(a.advance(observed(screen("A"))), Prompt::Verify);
}

#[test]
fn wait_input_model_and_dispatch_have_explicit_timeout_states() {
    let mut waiting = ready();
    assert_eq!(
        waiting.advance(call("wait", json!({"duration_ms":60000}))),
        Effect::Wait { millis: 60000 }
    );
    terminal(waiting.advance(Event::Timeout), Terminal::Timeout);
    let mut asking = ready();
    prompt(
        asking.advance(call("interact", json!({"message":"when"}))),
        Prompt::Input,
    );
    terminal(asking.advance(Event::Timeout), Terminal::Timeout);
    let mut pending = ready();
    terminal(pending.advance(Event::Timeout), Terminal::Timeout);
    let mut sending = ready();
    dispatched(sending.advance(tap(1)), "tap");
    let timeout = sending.advance(Event::Timeout);
    terminal(timeout.clone(), Terminal::Timeout);
    assert_eq!(sending.advance(executed(Dispatch::Dispatched)), timeout);
    assert_eq!(sending.advance(tap(1)), timeout);
}

#[test]
fn wait_does_not_claim_success_and_reobserves() {
    let mut a = ready();
    assert_eq!(
        a.advance(call("wait", json!({"duration_ms":200}))),
        Effect::Wait { millis: 200 }
    );
    reobserve(a.advance(Event::Wake));
    result(a.advance(observed(screen("B"))), true, "waited");
    rejected(a.advance(finish()), "not_verified");
    assert_eq!(a.steps, 1);
}

#[test]
fn invalid_envelopes_report_no_execution_and_replan_with_current_tools() {
    let f =
        json!({"type":"function","id":"first","function":{"name":"tap","arguments":"{\"id\":1}"}});
    for message in [
        json!({"role":"assistant","content":"点击完成"}),
        json!({"role":"assistant","tool_calls":[],"content":"{\"name\":\"tap\",\"arguments\":{\"id\":1}}"}),
        json!({"role":"assistant","tool_calls":[f.clone(),f.clone()]}),
        json!({"role":"assistant","tool_calls":[{"type":"function","function":f["function"]}]}),
        json!({"role":"assistant","tool_calls":[{"id":"x","type":"function","function":{"name":"tap","arguments":"{\"id\":1,\"id\":2}"}}]}),
        json!({"role":"user","tool_calls":[f]}),
    ] {
        let mut a = ready();
        assert_retry(a.advance(Event::Model { message }));
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn duplicate_call_ids_cannot_replay_inputs_even_after_history_eviction() {
    let mut a = bound(
        Config {
            max_history_turns: 1,
            ..config()
        },
        screen("A"),
    );
    let selected = tap(1);
    dispatched(a.advance(selected.clone()), "tap");
    reobserve(a.advance(executed(Dispatch::Dispatched)));
    result(a.advance(observed(screen("B"))), true, "dispatched");
    read(&mut a, screen("B"));
    assert_retry(a.advance(selected));
    assert_eq!(a.steps, 1);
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
        let retry = a.advance(Event::RequestFailed {
            retryable: true,
            retry_after_ms,
        });
        assert!(matches!(retry,Effect::Request{delay_ms,..} if delay_ms==expected));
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
    let note = || call("note", json!({"text":"x"}));
    for _ in 0..15 {
        result(a.advance(note()), true, "noted");
    }
    terminal(a.advance(note()), Terminal::Stop);
    assert_eq!(a.steps, 0);
}

#[test]
fn repeated_invalid_arguments_have_a_bound_without_manual_repair() {
    let mut a = ready();
    for _ in 0..3 {
        rejected(a.advance(call("tap", json!({}))), "invalid_arguments");
    }
    terminal(a.advance(call("tap", json!({}))), Terminal::Stop);
    assert_eq!(a.steps, 0);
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
    let o = Observation {
        has_image: true,
        ..screen("A")
    };
    for turn in 0..2 {
        assert_eq!(
            a.advance(observed(screen("A"))),
            Effect::Observe { image: true }
        );
        let effect = a.advance(observed(o.clone()));
        if turn == 0 {
            request(effect, false);
            prompt(
                a.advance(call("interact", json!({"message":"时间"}))),
                Prompt::Input,
            );
            reobserve(a.advance(answer("明早")));
        } else {
            assert_eq!(result(effect, true, "answered")["data"]["answer"], "明早");
        }
    }
    read(&mut a, o);
    terminal(a.advance(finish()), Terminal::ModelReportedComplete);
}

#[test]
fn full_runs_valid_writes_and_local_queries_without_approval_but_rechecks_the_target() {
    let o = Observation {
        package: "com.tencent.mm".into(),
        ..screen("A")
    };
    let mut a = requested(
        Config {
            level: Level::Full,
            cloud: true,
            ..config()
        },
        o.clone(),
    );
    reobserve(a.advance(call("get_current_package", json!({}))));
    let data = result(a.advance(observed(o.clone())), true, "metadata");
    assert_eq!(data["data"]["package"], "com.tencent.mm");
    read(&mut a, o);
    dispatched(a.advance(tap(2)), "tap");
    reobserve(a.advance(executed(Dispatch::Stale)));
    assert_eq!(a.steps, 0);
    rejected(a.advance(observed(screen("B"))), "stale");
    read(&mut a, screen("B"));
    dispatched(a.advance(tap(2)), "tap");
    reobserve(a.advance(executed(Dispatch::OutcomeUnknown)));
    prompt(a.advance(observed(screen("B"))), Prompt::Verify);
    assert_eq!(a.steps, 1);
    prompt(ready().advance(tap(2)), Prompt::Confirm);
}

#[test]
fn full_never_invents_missing_input_or_approves_a_protected_window() {
    let mut a = requested(
        Config {
            level: Level::Full,
            ..config()
        },
        screen("A"),
    );
    prompt(
        a.advance(call("interact", json!({"message":"when"}))),
        Prompt::Input,
    );
    reobserve(a.advance(answer("tomorrow")));
    prompt(
        a.advance(observed(Observation {
            protected: true,
            ..screen("A")
        })),
        Prompt::TakeOver,
    );
    assert_eq!(a.steps, 0);
}

#[test]
fn a_resolver_cannot_substitute_another_app_for_a_label_or_package() {
    for app in ["微信", "com.tencent.mm"] {
        let mut agent = requested(config(), screen("A"));
        assert!(matches!(
            agent.advance(call("launch", json!({"app":app}))),
            Effect::Resolve { .. }
        ));
        rejected(
            agent.advance(Event::Resolved {
                package: "com.example.lookalike".into(),
            }),
            "app_not_found",
        );
        assert_eq!(agent.steps, 0);
    }
}

#[test]
fn recovering_a_read_precondition_resets_only_the_consecutive_failure_budget() {
    let mut agent = requested(config(), screen("A"));
    for _ in 0..4 {
        rejected(agent.advance(tap(42)), "read_required");
        read(&mut agent, screen("A"));
    }
    assert_eq!(agent.steps, 0);
    for _ in 0..7 {
        rejected(agent.advance(tap(42)), "read_required");
        if agent.steps != 0 {
            panic!("no action should be dispatched");
        }
        reobserve(agent.advance(call("read_screen", json!({}))));
        let effect = agent.advance(observed(screen("A")));
        if matches!(effect, Effect::Done { .. }) {
            terminal(effect, Terminal::Stop);
            return;
        }
        result(effect, true, "screen");
    }
    panic!("read-only loops must remain bounded")
}

fn assert_retry(effect: Effect) {
    let messages = request(effect, false);
    let context: Value = serde_json::from_str(&messages[1].content).unwrap();
    assert_eq!(context["previous_result"]["code"], "retry_tools");
    assert!(
        context["status"]
            .as_str()
            .unwrap()
            .contains("未执行任何工具")
    );
    assert!(
        context["available_tools"]
            .as_array()
            .is_some_and(|a| !a.is_empty())
    );
}

fn group(events: impl IntoIterator<Item = Event>) -> Event {
    let calls: Vec<_> = events
        .into_iter()
        .map(|event| {
            let Event::Model { message } = event else {
                unreachable!()
            };
            message["tool_calls"][0].clone()
        })
        .collect();
    Event::Model {
        message: json!({"role":"assistant","tool_calls":calls}),
    }
}

#[test]
fn simultaneous_reads_share_one_frame_and_keep_each_receipt_and_image() {
    let mut a = requested(config(), screen("A"));
    let batch = group([
        image(),
        call("find_element", json!({"query":"详情"})),
        call("read_list", json!({"list":1})),
        call("read_screen", json!({})),
    ]);
    assert_eq!(a.advance(batch), Effect::Observe { image: true });
    let mut o = screen("B");
    o.has_image = true;
    let out = request(a.advance(observed(o)), true);
    assert_eq!(out.len(), 7);
    assert_eq!(out[2].tool_calls.len(), 4);
    let results: Vec<Value> = out[3..]
        .iter()
        .map(|r| serde_json::from_str(&r.content).unwrap())
        .collect();
    assert_eq!(results[0]["code"], "image");
    assert_eq!(results[1]["data"]["matches"][0]["id"], 1);
    assert_eq!(results[2]["code"], "list_not_found");
    assert_eq!(results[3]["data"]["elements"][1]["id"], 2);
    assert_eq!(a.steps, 0);
    prompt(a.advance(tap(2)), Prompt::Confirm);
}

#[test]
fn mixed_or_multiple_actions_are_atomic_then_a_corrected_request_can_run() {
    for events in [
        vec![tap(1), tap(2)],
        vec![call("read_screen", json!({})), tap(1)],
        vec![tap(2), image()],
        vec![call("note", json!({"text":"SECRET"})), finish()],
        vec![
            call("interact", json!({"message":"SECRET"})),
            call("get_page_info", json!({})),
        ],
        vec![
            call("wait", json!({"duration_ms":1})),
            call("launch", json!({"app":"SECRET"})),
        ],
        vec![image(), call("find_element", json!({}))],
    ] {
        let mut a = ready();
        let effect = a.advance(group(events));
        assert!(!format!("{effect:?}").contains("SECRET"));
        assert_retry(effect);
        assert_eq!(a.steps, 0);
        dispatched(a.advance(tap(1)), "tap");
    }
}

#[test]
fn metadata_gets_one_approval_and_cannot_escape_its_frame_in_batches() {
    let mut a = requested(config(), screen("A"));
    let batch = group([
        call("get_current_package", json!({})),
        call("read_screen", json!({})),
        call("get_page_info", json!({})),
    ]);
    let question = prompt(a.advance(batch.clone()), Prompt::Confirm);
    assert!(matches!(
        question,
        TaskMessage::ConfirmQuery {
            count: 3,
            page: true,
            ..
        }
    ));
    reobserve(a.advance(answer("")));
    reobserve(a.advance(observed(screen("B"))));
    let feedback = request(a.advance(observed(screen("B"))), false);
    assert_eq!(feedback.len(), 6);
    for row in &feedback[3..] {
        assert!(row.content.contains("stale") && !row.content.contains("sample.reader"));
    }
    assert_retry(a.advance(batch));
    prompt(
        a.advance(group([
            call("get_current_package", json!({})),
            call("get_page_info", json!({})),
        ])),
        Prompt::Confirm,
    );
    reobserve(a.advance(answer("")));
    let out = request(a.advance(observed(screen("B"))), false);
    assert!(out.last().unwrap().content.contains("1080"));
    rejected(a.advance(finish()), "not_verified");
}

#[test]
fn text_arrays_work_empty_tools_recover_and_retries_stop_at_a_prompt() {
    let mut a = requested(
        Config {
            max_model_retries: 0,
            ..config()
        },
        screen("A"),
    );
    let empty = Event::Model {
        message: json!({"tool_calls":[]}),
    };
    assert_retry(a.advance(empty.clone()));
    reobserve(a.advance(Event::Model{message:json!({"content":r#"[{"name":"read_screen","arguments":{}},{"name":"find_element","arguments":{"query":"详情"}}]"#})}));
    let out = request(a.advance(observed(screen("A"))), false);
    assert_eq!(out[2].tool_calls.len(), 2);
    assert_retry(a.advance(empty.clone()));
    prompt(a.advance(empty), Prompt::TakeOver);
    assert_eq!(a.steps, 0);
}
