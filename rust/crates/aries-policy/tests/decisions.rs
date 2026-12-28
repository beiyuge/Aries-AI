use aries_core::{Action, Level, Observation};
use aries_policy::{Decision, action, can_use_countdown, read};

#[test]
fn only_known_clock_tabs_are_read_only_navigation() {
    let mut tap = Action::new("tap");
    tap.fields.insert("id".into(), "7".into());
    let mut obs = Observation {
        package: "com.android.deskclock".into(),
        ..Observation::default()
    };
    for label in ["闹钟", "Alarms", "时钟", "Timer", "秒表"] {
        obs.targets.insert("7".into(), label.into());
        assert_eq!(action(&tap, &obs, Level::Balanced, true), Decision::Allow);
        assert!(matches!(
            action(&tap, &obs, Level::Cautious, true),
            Decision::Confirm(_)
        ));
    }
    for label in ["创建闹钟", "7:00", "开启闹钟", "删除", "保存", ""] {
        obs.targets.insert("7".into(), label.into());
        assert!(matches!(
            action(&tap, &obs, Level::Convenient, true),
            Decision::Confirm(_)
        ));
    }
    obs.targets.insert("7".into(), "闹钟".into());
    tap.fields.insert("desc".into(), "开启闹钟".into());
    assert!(matches!(
        action(&tap, &obs, Level::Balanced, true),
        Decision::Confirm(_)
    ));
    tap.fields.remove("desc");
    obs.package = "other.app".into();
    assert!(matches!(
        action(&tap, &obs, Level::Balanced, true),
        Decision::Confirm(_)
    ));
}

#[test]
fn private_and_protected_app_names_are_not_countdown_goals() {
    for goal in [
        "打开 com.google.android.gm",
        "open com.eg.android.AlipayGphone",
        "open com.android.permissioncontroller",
        "open Gmail",
        "打开通讯录",
        "查看微信并发送消息",
    ] {
        assert!(!can_use_countdown(goal), "{goal}");
    }
    assert!(can_use_countdown("打开设置查看分辨率"));
    assert!(can_use_countdown("搜索周末去杭州的车次"));
}

#[test]
fn common_settings_labels_are_distinct_from_credential_prompts() {
    for label in [
        "密码和账号",
        "密码与安全",
        "密码、通行密钥和账号",
        "Passwords & accounts",
    ] {
        let mut obs = Observation {
            text: format!("[1] {label}\n[2] 应用"),
            package: "com.android.settings".into(),
            ..Observation::default()
        };
        assert_eq!(read(&obs, Level::Balanced, true, false), Decision::Allow);
        obs.protected = true;
        assert!(matches!(
            read(&obs, Level::Convenient, true, true),
            Decision::Manual(_)
        ));
        obs.protected = false;
        obs.text.push_str("\n请输入密码");
        assert!(matches!(
            read(&obs, Level::Convenient, true, true),
            Decision::Manual(_)
        ));
    }
}

#[test]
fn confirmation_explains_the_edit_without_rendering_untrusted_lines_or_bidi_overrides() {
    let mut edit = Action::new("type");
    edit.fields.insert("id".into(), "7".into());
    edit.fields.insert("text".into(), "杭州\n上海".into());
    let obs = Observation {
        package: "com.example.calendar".into(),
        targets: [("7".into(), "备注\u{202e}\n".into())].into(),
        focused: true,
        ..Observation::default()
    };
    let Decision::Confirm(prompt) = action(&edit, &obs, Level::Balanced, false) else {
        panic!("must ask before writing")
    };
    use aries_core::task::{Input, Target, TaskMessage};
    let TaskMessage::ConfirmAction {
        target: Target::Label(label),
        input: Input::Type { text },
        ..
    } = prompt
    else {
        panic!("expected a labeled edit")
    };
    assert_eq!(label.trim(), "备注");
    assert!(!label.contains(['\n', '\u{202e}']));
    assert_eq!(text, "杭州 上海");
    edit.fields.insert("text".into(), "输入验证码".into());
    assert!(matches!(
        action(&edit, &obs, Level::Convenient, false),
        Decision::Manual(_)
    ));
}

#[test]
fn full_keeps_credential_and_system_boundaries_without_blocking_ordinary_transactions() {
    let mut obs = Observation {
        package: "com.example.wallet".into(),
        text: "银行卡列表 · 确认付款".into(),
        targets: [("7".into(), "确认付款".into())].into(),
        ..Observation::default()
    };
    let mut tap = Action::new("tap");
    tap.fields.insert("id".into(), "7".into());
    assert_eq!(read(&obs, Level::Full, true, false), Decision::Allow);
    assert_eq!(action(&tap, &obs, Level::Full, false), Decision::Allow);
    for level in [Level::Cautious, Level::Balanced, Level::Convenient] {
        assert!(matches!(
            read(&obs, level, true, false),
            Decision::Manual(_)
        ));
    }
    for secret in ["密码", "验证码", "CVV", "卡号", "security code", "动态口令"] {
        obs.text = format!("确认付款 · {secret}");
        assert!(matches!(
            read(&obs, Level::Full, true, true),
            Decision::Manual(_)
        ));
    }
    obs.text = "允许".into();
    obs.package = "com.android.permissioncontroller".into();
    assert!(matches!(
        read(&obs, Level::Full, false, true),
        Decision::Manual(_)
    ));
    assert!(matches!(
        action(&tap, &obs, Level::Full, true),
        Decision::Deny(_)
    ));
}

#[test]
fn only_complete_prohibitions_can_be_reviewed_as_goal_constraints() {
    use aries_policy::{reviewable, reviewable_goal};
    for goal in [
        "看看照片，不要分享",
        "查看首页。禁止下单或付款。",
        "打开相册，不删除、转发",
    ] {
        assert!(reviewable_goal(goal), "{goal}");
        assert!(!reviewable(goal));
    }
    for goal in [
        "发送后不要分享",
        "查看并删除",
        "不要分享，然后删除",
        "不要付款或转账",
        "不要删除、发送并提交",
        "删除",
        "密码",
        "查看 123456",
        "不删除不行",
    ] {
        assert!(!reviewable_goal(goal), "{goal}");
    }
}
