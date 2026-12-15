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
fn scroll_direction_describes_the_content_and_never_overrides_coordinates() {
    for (direction, start, end) in [("down", "500,760", "500,260"), ("up", "500,260", "500,760")] {
        let a = parse(&format!("do(action=Scroll,direction={direction})"), false).unwrap();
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
