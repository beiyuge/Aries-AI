use aries_core::{Config, Observation};
use aries_model::{History, parse, wait_ms};

#[test]
fn reasoning_is_neither_an_action_nor_history() {
    let wire = "<think><answer>do(action=Tap,id=77)</answer></think><answer>finish(message=\"ok\")</answer>";
    assert_eq!(parse(wire, true).unwrap().name, "finish");
    assert!(
        parse(
            "<think><answer>do(action=Tap,id=77)</answer></think>",
            false
        )
        .is_err()
    );
    let mut memory = History::default();
    let cfg = Config::default();
    memory.remember("question".into(), wire, &cfg);
    let messages = memory.messages(&cfg, &Observation::default(), "received");
    assert!(!messages.iter().any(|m| m.content.contains("77")));
}
#[test]
fn accepts_normal_model_variations() {
    let action = parse(
        r#"【回答开始】do(action="Click", element=[100, 900],desc="定位")【回答结束】"#,
        true,
    )
    .unwrap();
    assert_eq!(action.name, "tap");
    assert_eq!(action.field("element"), "100, 900");
    assert_eq!(
        parse("do(action='start_app',app='Settings')", false)
            .unwrap()
            .name,
        "launch"
    );
    assert_eq!(
        parse(r#"do(action="Input",text="a,()=\"b\"\n🍎")"#, false)
            .unwrap()
            .field("text"),
        "a,()=\"b\"\n🍎"
    );
}
#[test]
fn rejects_multiple_incomplete_and_malformed_actions() {
    for raw in [
        "<think>do(action=tap)",
        "<answer>do(action=Tap)",
        "<answer>do(action=tap)</answer><answer>finish()</answer>",
        "do(action=Tap,id=1) do(action=Home)",
        "do(action=Tap,id=1,ID=2)",
        "do(action=tap,element=[0,1001])",
        "do(action=tap,element=[NaN,10])",
        "do(action=Finish)",
        "finish(action=tap)",
        "do(action=Tap,id=\"1)",
        "please do(action=home)",
        "do(action=Tap,desc=test())",
    ] {
        assert!(parse(raw, false).is_err(), "{raw}");
    }
    assert!(parse(&"x".repeat(65537), false).is_err());
}
#[test]
fn notes_and_turns_have_independent_caps() {
    let mut history = History::default();
    let cfg = Config {
        max_history_turns: 2,
        ..Config::default()
    };
    for i in 0..10 {
        history.remember(format!("in-{i}"), "reply", &cfg);
        history.note(&format!("memo-{i}"));
    }
    let messages = history.messages(&cfg, &Observation::default(), "ready");
    assert_eq!(messages.len(), 6);
    assert_eq!(messages[1].content, "in-8");
    assert!(messages.last().unwrap().content.contains("memo-2"));
    assert!(!messages.last().unwrap().content.contains("memo-1"));
    let zero = Config {
        max_history_turns: 0,
        ..cfg
    };
    history.remember("no-history".into(), "reply", &zero);
    assert_eq!(
        history
            .messages(&zero, &Observation::default(), "ready")
            .len(),
        2
    );
}
#[test]
fn waits_have_defined_units_and_overflow_checks() {
    assert_eq!(wait_ms("100"), Some(100));
    assert_eq!(wait_ms("2"), Some(2000));
    assert_eq!(wait_ms("30ms"), Some(30));
    assert_eq!(wait_ms("70s"), Some(70000));
    assert_eq!(wait_ms("18446744073709551615s"), None);
    assert_eq!(wait_ms("-1"), None);
}

#[test]
fn normalizes_complete_legacy_swipe_coordinates() {
    let a = parse(
        "do(action=Swipe,start_x=500,start_y=760,end_x=500,end_y=260,desc=浏览)",
        true,
    )
    .unwrap();
    assert_eq!(a.field("start"), "500,760");
    assert_eq!(a.field("end"), "500,260");
    assert_eq!(a.field("desc"), "浏览");
    assert_eq!(a.fields.len(), 3);
}

#[test]
fn never_disambiguates_mixed_or_invalid_swipes_by_guessing() {
    for invalid in [
        "Swipe(direction=up,start_x=500)",
        "Swipe(start=[1,2],end=[3,4],start_y=5)",
        "Swipe(startX=1,start_x=2,start_y=3,end_x=4,end_y=5)",
        "Swipe(start_x=10,start_y=50,end_y=60)",
        "Swipe(start_x=-1,start_y=30,end_x=20,end_y=30)",
        "Swipe(start=[101%,20%],end=[50%,10%])",
        "Swipe(start=[50%,NaN%],end=[500,260])",
        "Swipe(start=(1,2],end=(3,4))",
        "Swipe(direction=up,duration=200,durationMs=400)",
        "Swipe(direction=up,duration_ms=0.4)",
        "Scroll(direction=down,action=Tap)",
        "Swipe(direction=down) Scroll(direction=up)",
        "```python\nSwipe(direction=down)\nfinish()\n```",
        "```python\nSwipe(direction=down)\n```\nmore",
        "请执行 Swipe(direction=down)",
    ] {
        assert!(parse(invalid, false).is_err(), "{invalid}");
    }
}

#[test]
fn swipe_direction_describes_the_finger() {
    for (direction, start, end) in [
        ("up", "500,760", "500,260"),
        ("向下", "500,260", "500,760"),
        ("left", "760,500", "260,500"),
        ("RIGHT", "260,500", "760,500"),
    ] {
        let a = parse(&format!("Swipe(direction={direction},desc=翻页)"), true).unwrap();
        assert_eq!(a.field("start"), start);
        assert_eq!(a.field("end"), end);
        assert_eq!(a.field("desc"), "翻页");
    }
}

#[test]
fn supplies_a_description_for_clear_directions_only() {
    let a = parse("do(action=Swipe,start=[500,760],end=[500,260])", true).unwrap();
    assert!(!a.field("desc").is_empty());
    for non_scroll in [
        "do(action=Tap,element=[500,760])",
        "do(action=Swipe,start=[500,760],end=[500,760])",
        "do(action=Swipe,start=[500,760],end=[500,260],duration=2s)",
    ] {
        assert!(parse(non_scroll, true).is_err());
    }
}

#[test]
fn scroll_direction_describes_the_content_and_never_overrides_coordinates() {
    for (direction, start, end) in [("down", "500,760", "500,260"), ("up", "500,260", "500,760")] {
        let a = parse(&format!("do(action=Scroll,direction={direction})"), false).unwrap();
        assert_eq!(a.name, "scroll");
        assert_eq!(a.field("direction"), direction);
        let a = aries_model::unbound_scroll(a).unwrap();
        assert_eq!(a.name, "swipe");
        assert_eq!(a.field("start"), start);
        assert_eq!(a.field("end"), end);
        assert!(!a.fields.contains_key("direction"));
    }
    for invalid in [
        "do(action=Scroll,direction=sideways)",
        "do(action=Scroll,direction=down,start=[20,300])",
        "do(action=Scroll,direction=up,end=[40,500])",
    ] {
        assert!(parse(invalid, false).is_err());
    }
}

#[test]
fn routing_only_launches_a_named_app_via_launch_on_either_display() {
    use aries_model::route::parse_route;
    for background in [true, false] {
        let start = parse_route(&format!("do(action=Start,background={background})")).unwrap();
        assert_eq!(start.background, background);
        assert!(start.app.is_none());
        let launch = parse_route(&format!(
            "do(action=Launch,package=example.reader,background={background})"
        ))
        .unwrap();
        assert_eq!(launch.background, background);
        assert_eq!(launch.app.as_deref(), Some("example.reader"));
    }
    for reply in [
        "do(action=Start,app=clock,background=false)",
        "do(action=Launch,app=clock,package=other,background=true)",
        "do(action=Start,background=false,background=true)",
        "do(action=Start,background=true,level=FULL)",
        "do(action=Launch,background=false)",
        "do(action=Launch,app=clock)",
        "do(action=Tap,element=[0,0],background=false)",
    ] {
        assert!(parse_route(reply).is_err(), "{reply}");
    }
}

#[test]
fn list_hints_never_include_host_keys_or_text_outside_the_authorized_snapshot() {
    use aries_core::list::{ListInfo, ListItem};
    let mut o = Observation {
        text: "已展示的标题".into(),
        lists: vec![ListInfo {
            key: "opaque-window-binding".into(),
            rows: 32,
            visible: vec![
                ListItem {
                    row: 3,
                    label: "已展示的标题".into(),
                    ..Default::default()
                },
                ListItem {
                    row: 4,
                    label: "outside-text-budget".into(),
                    ..Default::default()
                },
            ],
            ..Default::default()
        }],
        ..Default::default()
    };
    let prompt = |o: &Observation| {
        History::default()
            .messages(&Config::default(), o, "")
            .pop()
            .unwrap()
            .content
    };
    let input = prompt(&o);
    assert!(input.contains("列表 1") && input.contains("3-4"));
    assert!(!input.contains("opaque-window-binding") && !input.contains("outside-text-budget"));
    o.protected = true;
    assert!(!prompt(&o).contains("列表 1"));
    o.protected = false;
    o.host = true;
    assert!(!prompt(&o).contains("列表 1"));
}
