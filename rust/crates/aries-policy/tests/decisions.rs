use aries_core::{Action, Level, Observation};
use aries_policy::{Decision, action, can_use_countdown, read};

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
    assert!(prompt.contains("备注") && prompt.contains("杭州 上海"));
    assert!(!prompt.contains('\u{202e}'));
    assert_eq!(prompt.lines().count(), 2);
    edit.fields.insert("text".into(), "输入验证码".into());
    assert!(matches!(
        action(&edit, &obs, Level::Convenient, false),
        Decision::Manual(_)
    ));
}
