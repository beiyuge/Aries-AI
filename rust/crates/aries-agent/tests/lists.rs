mod common;
use aries_agent::Agent;
use aries_core::{Config, Dispatch, Effect, Event, Terminal};
use common::call;
use serde_json::{Value, json};

fn list(key: &str, from: u32, direct: bool) -> Value {
    json!({
        "key": key, "bounds":[500,100,1000,900], "rows":60, "columns":1,
        "canPosition":direct, "up":from>1, "down":from+4<60,
        "visible": (from..from+5).map(|i| json!({
            "row":i, "column":1, "label":format!("项目{i}"), "top":i-from
        })).collect::<Vec<_>>()
    })
}
fn frame(key: &str, lists: Vec<Value>) -> Event {
    serde_json::from_value(json!({"type":"observed", "observation":{
        "key":key, "package":"example.reader", "width":1080, "height":2400,
        "text":"阅读器", "lists":lists
    }}))
    .unwrap()
}
fn read(a: &mut Agent, frame: Event) -> String {
    messages(a.advance(frame.clone()));
    assert_eq!(
        a.advance(call("read_screen", json!({}))),
        Effect::Observe { image: false }
    );
    messages(a.advance(frame))
}
fn image(a: &mut Agent, mut frame: Event) {
    assert_eq!(
        a.advance(call("observe_image", json!({}))),
        Effect::Observe { image: true }
    );
    if let Event::Observed { observation } = &mut frame {
        observation.has_image = true;
    }
    messages(a.advance(frame));
}
fn sent() -> Event {
    Event::Executed {
        result: Dispatch::Dispatched,
    }
}
fn start(goal: &str) -> Agent {
    let mut a = Agent::new(Config {
        run_id: "list".into(),
        goal: goal.into(),
        ..Config::default()
    });
    assert_eq!(a.advance(Event::Start), Effect::Observe { image: false });
    a
}
fn messages(e: Effect) -> String {
    let Effect::Request { messages, .. } = e else {
        panic!("{e:?}")
    };
    messages.last().unwrap().content.clone()
}
fn plan(e: Effect) -> Value {
    let Effect::Dispatch {
        action,
        swipe,
        point,
        ..
    } = e
    else {
        panic!("{e:?}")
    };
    assert_eq!(action.name, "scroll");
    assert!(swipe.is_none() && point.is_none());
    serde_json::to_value(action).unwrap()["list"].clone()
}
fn settled(a: &mut Agent, frame: Event) -> Effect {
    for _ in 0..4 {
        let e = a.advance(frame.clone());
        if !matches!(e, Effect::Wait { .. }) {
            return e;
        }
        assert_eq!(a.advance(Event::Wake), Effect::Observe { image: false });
    }
    panic!("unbounded observation loop")
}

#[test]
fn select_second_list_and_verify_row_before_releasing_the_model() {
    let mut a = start("在右边列表找到第37项再打开详情");
    let prompt = read(
        &mut a,
        frame("A", vec![list("left", 35, true), list("right", 1, true)]),
    );
    assert!(prompt.contains(r#""list":2"#) && prompt.contains("[1,5]") && prompt.contains("60"));
    assert!(!prompt.contains("right") && !prompt.contains("left"));
    assert_eq!(
        a.advance(call("read_list", json!({"list":2}))),
        Effect::Observe { image: false }
    );
    let detail = messages(a.advance(frame(
        "A",
        vec![list("left", 35, true), list("right", 1, true)],
    )));
    assert!(detail.contains("项目1") && !detail.contains("项目35"));
    let p = plan(a.advance(call("scroll_to", json!({"list": 2, "position": 37}))));
    assert_eq!(p["id"], 2);
    assert_eq!(p["key"], "right");
    assert_eq!(p["position"], 37);
    assert_eq!(a.advance(sent()), Effect::Observe { image: false });
    let next = messages(a.advance(frame(
        "B",
        vec![list("left", 35, true), list("right", 36, true)],
    )));
    assert!(next.contains("第37行") && next.contains("可见"));
    assert_eq!(a.steps, 1);
}

#[test]
fn missing_position_support_pages_only_the_chosen_list_until_target_is_visible() {
    let mut a = start("将第2个列表滑到第12项");
    let page = |n| {
        frame(
            "same",
            vec![list("first", 11, true), list("wanted", n, false)],
        )
    };
    for from in [1, 6] {
        let p = plan(a.advance(page(from)));
        assert_eq!(p["id"], 2);
        assert_eq!(p["direction"], "down");
        assert!(p["position"].is_null());
        assert_eq!(a.advance(sent()), Effect::Observe { image: false });
    }
    assert!(matches!(
        a.advance(page(11)),
        Effect::Done {
            status: Terminal::Succeeded,
            ..
        }
    ));
    assert_eq!(a.steps, 2);
}

#[test]
fn no_progress_or_replaced_list_cannot_be_reported_as_success_or_replayed() {
    for key in ["right", "replacement"] {
        let mut a = start("查找指定项目");
        read(
            &mut a,
            frame("A", vec![list("left", 1, true), list("right", 1, false)]),
        );
        plan(a.advance(call(
            "scroll_to",
            json!({"list": 2, "text": "项目37", "direction": "down"}),
        )));
        a.advance(sent());
        let end = settled(
            &mut a,
            frame(
                "unrelated clock tick",
                vec![list("left", 36, true), list(key, 1, false)],
            ),
        );
        assert!(messages(end).contains("list_blocked"));
        assert!(
            messages(a.advance(call("finish", json!({"message":"已成功"}))))
                .contains("not_verified")
        );
        assert_eq!(a.steps, 1);
    }
}

#[test]
fn a_dispatched_but_unmoved_swipe_cannot_be_completed_by_the_model() {
    let mut a = start("在文章里找一个标题");
    messages(a.advance(frame("A", vec![])));
    assert!(matches!(
        a.advance(call("swipe", json!({"direction": "up"}))),
        Effect::Dispatch { .. }
    ));
    a.advance(sent());
    messages(a.advance(frame("A", vec![])));
    assert!(!matches!(
        a.advance(call("finish", json!({"message": "成功"}))),
        Effect::Done {
            status: Terminal::ModelReportedComplete | Terminal::Succeeded,
            ..
        }
    ));
}

fn stopped(e: Effect) {
    assert!(
        matches!(
            e,
            Effect::Done {
                status: Terminal::Stop,
                ..
            }
        ),
        "{e:?}"
    );
}
fn succeeded(e: Effect) {
    assert!(
        matches!(
            e,
            Effect::Done {
                status: Terminal::Succeeded,
                ..
            }
        ),
        "{e:?}"
    );
}

#[test]
fn direct_command_only_matches_the_whole_instruction_and_already_visible_is_free() {
    let visible = frame("a", vec![list("left", 1, true), list("right", 35, true)]);
    for goal in [
        "请帮我把第二个列表滚动到第37行。",
        "将第 2 个列表滑到第 37 项",
        "第2个列表滑到“项目37”",
    ] {
        let mut a = start(goal);
        succeeded(a.advance(visible.clone()));
        assert_eq!(a.steps, 0);
    }
    for goal in [
        "不要滑到第37行",
        "滚动到第37行并点击",
        "把第2个列表滑到第37项后返回",
        "请解释怎么上滑一下",
    ] {
        let mut a = start(goal);
        messages(a.advance(visible.clone()));
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn ambiguous_missing_conflicting_and_out_of_range_targets_never_inject() {
    for raw in [
        call("scroll_to", json!({"position": 37})),
        call("scroll_to", json!({"list": 0, "position": 1})),
        call("scroll_to", json!({"list": 3, "position": 4})),
        call("scroll_to", json!({"list": 1, "position": 0})),
        call("scroll_to", json!({"list": 1, "position": 61})),
        call("scroll_to", json!({"list": 1, "row": 2, "column": 2})),
        call(
            "scroll_to",
            json!({"list": 1, "position": 3, "text": "项目3"}),
        ),
        call("scroll_to", json!({"list": 1, "position": 3, "row": 2})),
        call(
            "scroll_to",
            json!({"list": 2, "position": 37, "direction": "down"}),
        ),
        call(
            "scroll_to",
            json!({"list": 2, "position": 37, "key": "left"}),
        ),
        call("scroll_to", json!({"list": 2, "direction": "down"})),
        call("scroll_to", json!({"list": 2, "text": ""})),
        call(
            "scroll",
            json!({"list": 1, "direction": "down", "start": [0, 0]}),
        ),
    ] {
        let mut a = start("浏览项目");
        let o = frame("a", vec![list("left", 1, true), list("right", 1, true)]);
        read(&mut a, o);
        let e = a.advance(raw);
        assert!(
            matches!(
                e,
                Effect::Observe { .. }
                    | Effect::Request { .. }
                    | Effect::Done {
                        status: Terminal::Stop,
                        ..
                    }
            ),
            "{e:?}"
        );
        assert_eq!(a.steps, 0);
    }
    let mut a = start("滑到第37行");
    stopped(a.advance(frame("empty", vec![])));
    let mut a = start("滑到第37行");
    let mut raw = list("unknown", 1, false);
    for row in raw["visible"].as_array_mut().unwrap() {
        row["row"] = json!(0);
    }
    stopped(a.advance(frame("unknown", vec![raw])));
}

#[test]
fn grid_requires_the_exact_column_and_directional_events_do_not_prove_arrival() {
    let mut a = start("查看指定单元格");
    let grid = |col| {
        let mut l = list("grid", 35, true);
        l["columns"] = json!(3);
        l["visible"][2]["column"] = json!(col);
        frame("a", vec![l])
    };
    read(&mut a, grid(1));
    let p = plan(a.advance(call(
        "scroll_to",
        json!({"list": 1, "position": 37, "column": 2}),
    )));
    assert_eq!(p["column"], 2);
    assert_eq!(p["position"], 37);
    a.advance(Event::Executed {
        result: Dispatch::Scrolled,
    });
    assert!(matches!(a.advance(grid(1)), Effect::Wait { .. }));
    a.advance(Event::Wake);
    assert!(messages(a.advance(grid(2))).contains("第37行第2列已可见"));
    assert_eq!(
        a.advance(call("read_screen", json!({}))),
        Effect::Observe { image: false }
    );
    messages(a.advance(grid(2)));
    assert!(
        messages(a.advance(call(
            "scroll_to",
            json!({"list":1,"position":37,"column":2})
        )))
        .contains("already_visible")
    );
    assert_eq!(a.steps, 1);
}

#[test]
fn rebind_only_the_same_container_and_continue_in_the_correct_direction() {
    let mut a = start("将第2个列表滑到第7项");
    let p = plan(a.advance(frame(
        "a",
        vec![list("left", 6, true), list("right", 16, false)],
    )));
    assert_eq!(p["direction"], "up");
    a.advance(sent());
    let p = plan(a.advance(frame(
        "b",
        vec![list("right", 11, false), list("other", 6, true)],
    )));
    assert_eq!(p["id"], 1);
    assert_eq!(p["key"], "right");
    assert_eq!(p["direction"], "up");
    a.advance(sent());
    succeeded(a.advance(frame("c", vec![list("right", 6, false)])));
}

#[test]
fn cancelled_ambiguous_and_wrong_way_movements_are_never_replayed() {
    for (result, from) in [(Dispatch::Dispatched, 2), (Dispatch::OutcomeUnknown, 14)] {
        let mut a = start("滚动到第37行");
        plan(a.advance(frame("a", vec![list("r", 8, false)])));
        a.advance(Event::Executed { result });
        stopped(settled(
            &mut a,
            frame("changed", vec![list("r", from, false)]),
        ));
        assert_eq!(a.steps, 1);
    }
    let mut a = start("滚动到第37行");
    plan(a.advance(frame("a", vec![list("r", 8, false)])));
    a.advance(sent());
    assert!(matches!(
        a.advance(Event::Cancel),
        Effect::Done {
            status: Terminal::Cancelled,
            ..
        }
    ));
    assert!(matches!(
        a.advance(frame("b", vec![list("r", 36, false)])),
        Effect::Done {
            status: Terminal::Cancelled,
            ..
        }
    ));
}

#[test]
fn content_search_is_exact_bounded_and_does_not_replan_each_page() {
    let mut a = start("往下找项目");
    read(&mut a, frame("a", vec![list("right", 11, false)]));
    let p = plan(a.advance(call(
        "scroll_to",
        json!({"list": 1, "text": "项目1", "direction": "down"}),
    )));
    assert_eq!(p["direction"], "down");
    for from in 12..24 {
        a.advance(sent());
        let e = a.advance(frame("a", vec![list("right", from, false)]));
        if from == 23 {
            assert!(messages(e).contains("list_blocked"));
        } else {
            plan(e);
        }
    }
    assert_eq!(a.steps, 12);
}

#[test]
fn a_new_page_is_a_valid_scroll_target_after_verified_progress() {
    let mut a = start("翻两页找到信息");
    let down = || call("scroll", json!({"list": 1, "direction": "down"}));
    read(&mut a, frame("a", vec![list("r", 1, false)]));
    for n in [6, 11] {
        plan(a.advance(down()));
        a.advance(sent());
        messages(a.advance(frame("b", vec![list("r", n, false)])));
        assert_eq!(
            a.advance(call("read_screen", json!({}))),
            Effect::Observe { image: false }
        );
        messages(a.advance(frame("b", vec![list("r", n, false)])));
    }
    assert_eq!(a.steps, 2);
}

#[test]
fn a_single_swipe_uses_the_bound_viewport_if_android_drops_the_event() {
    for (other, from) in [(1, 6), (6, 1)] {
        let mut a = start("向上滑动一下");
        let o = |x, y| {
            let mut left = list("other", y, false);
            left["bounds"] = json!([0, 100, 500, 900]);
            frame("tree", vec![list("right", x, false), left])
        };
        messages(a.advance(o(1, 1)));
        image(&mut a, o(1, 1));
        assert!(matches!(
            a.advance(call(
                "swipe",
                json!({"start": [750, 760], "end": [750, 260]})
            )),
            Effect::Dispatch { .. }
        ));
        a.advance(sent());
        let end = settled(&mut a, o(from, other));
        if from == 6 {
            succeeded(end);
        } else {
            stopped(end);
        }
        assert_eq!(a.steps, 1);
    }
}

#[test]
fn a_row_and_its_indented_children_do_not_count_as_movement() {
    let mut a = start("下翻一页");
    let mut rows = list("r", 1, false);
    rows["visible"] = json!([
        {"row":1,"column":1,"label":"","top":100},
        {"row":1,"column":1,"label":"同一行的标题","top":120},
        {"row":1,"column":1,"label":"同一行的副标题","top":140}
    ]);
    messages(a.advance(frame("before", vec![rows.clone()])));
    plan(a.advance(call("scroll", json!({"list": 1, "direction": "down"}))));
    a.advance(sent());
    rows["visible"][2]["label"] = json!("仅副标题刷新");
    stopped(settled(&mut a, frame("changed", vec![rows])));
    assert_eq!(a.steps, 1);
}

#[test]
fn a_standalone_swipe_can_recover_from_an_unavailable_tool_before_input() {
    for invalid in [
        call("drag_list", json!({})),
        call("swipe", json!({"direction":"sideways"})),
    ] {
        let mut a = start("上滑一下");
        messages(a.advance(frame("a", vec![list("left", 1, true)])));
        let cue = messages(a.advance(invalid));
        assert!(cue.contains("retry_tools") && !cue.contains("drag_list"));
        assert_eq!(a.steps, 0);
        plan(a.advance(call("scroll", json!({"list":1,"direction":"down"}))));
        assert_eq!(a.advance(sent()), Effect::Observe { image: false });
        succeeded(settled(&mut a, frame("b", vec![list("left", 6, true)])));
        assert_eq!(a.steps, 1);
    }
}

#[test]
fn one_swipe_cannot_finish_before_input_or_from_a_different_direction() {
    for raw in [
        call("finish", json!({"message": "ok"})),
        call("swipe", json!({"direction": "down"})),
        call("scroll", json!({"list": 1, "direction": "up"})),
    ] {
        let mut a = start("上滑一下");
        messages(a.advance(frame("a", vec![list("left", 1, true)])));
        stopped(a.advance(raw));
        assert_eq!(a.steps, 0);
    }
}

#[test]
fn no_frame_reuse_after_unconfirmed_swipe_with_small_coordinate_jitter() {
    let mut a = start("在资讯页查找新闻");
    let o = frame("same", vec![]);
    messages(a.advance(o.clone()));
    assert!(matches!(
        a.advance(call("swipe", json!({"direction": "up"}))),
        Effect::Dispatch { .. }
    ));
    a.advance(sent());
    messages(a.advance(o.clone()));
    image(&mut a, o);
    assert!(!matches!(
        a.advance(call(
            "swipe",
            json!({"start": [504, 758], "end": [503, 263]})
        )),
        Effect::Dispatch { .. }
    ));
    assert_eq!(a.steps, 1);
}

#[test]
fn native_position_animation_is_observed_without_adding_any_page_actions() {
    let mut a = start("滚动到第37项");
    let read = |from| frame("moving", vec![list("r", from, true)]);
    let p = plan(a.advance(read(1)));
    assert_eq!(p["position"], 37);
    a.advance(sent());
    for from in [3, 9, 15, 21, 27, 32] {
        let e = a.advance(read(from));
        assert!(matches!(e, Effect::Wait { .. }), "{e:?}");
        assert_eq!(a.advance(Event::Wake), Effect::Observe { image: false });
    }
    succeeded(a.advance(read(33)));
    assert_eq!(a.steps, 1);
}

#[test]
fn spatial_list_selection_follows_the_screen_not_tree_order_and_never_guesses() {
    let mut left = list("first", 35, true);
    left["bounds"] = json!([0, 100, 480, 900]);
    let right = list("second", 1, true);
    let mut a = start("请把右侧列表滚到第37项");
    let p = plan(a.advance(frame("a", vec![right.clone(), left.clone()])));
    assert_eq!(p["id"], 1);
    assert_eq!(p["key"], "second");
    assert_eq!(p["position"], 37);
    let mut a = start("左边的列表定位到第37项");
    succeeded(a.advance(frame("a", vec![right.clone(), left])));
    let mut a = start("右侧列表滑到第37项");
    stopped(a.advance(frame("a", vec![right, list("overlap", 16, false)])));
    assert_eq!(a.steps, 0);
}
