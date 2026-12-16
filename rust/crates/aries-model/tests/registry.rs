use aries_model::registry::{Change, discover};
use serde_json::{Value, json};

fn initial() -> Value {
    json!({"revision":0,"selected":"official","services":[
        {"id":"official","name":"智谱官方","endpoint":"https://example.org/v1/","model":"model",
         "active":"first","keys":[{"id":"first","name":"个人"}]}
    ]})
}

fn apply(book: &Value, edit: Value) -> Option<Value> {
    let req: Change = serde_json::from_value(json!({"registry":book,"edit":edit})).ok()?;
    serde_json::to_value(req.apply()?).ok()
}

fn second() -> Value {
    apply(
        &initial(),
        json!({"op":"create","id":"second","name":"工作服务",
        "endpoint":"https://work.example/v1/","model":"",
        "key":{"id":"work","name":"公司"}}),
    )
    .unwrap()
}

#[test]
fn switching_preserves_models_and_never_reuses_another_credential() {
    let b = second();
    assert!(apply(&b, json!({"op":"select_key","id":"first"})).is_none());
    assert!(apply(&b, json!({"op":"remove_key","id":"first"})).is_none());
    assert!(apply(&b, json!({"op":"select","id":"first"})).is_none());
    assert!(
        apply(
            &b,
            json!({"op":"update","name":"changed","endpoint":"https://other.example/"})
        )
        .is_none()
    );
    let b = apply(&b, json!({"op":"set_model","model":"org/model:free"})).unwrap();
    let b = apply(&b, json!({"op":"select","id":"official"})).unwrap();
    assert_eq!(b["revision"], 3);
    assert_eq!(b["services"][0]["active"], "first");
    assert_eq!(b["services"][0]["model"], "model");
    assert_eq!(b["services"][1]["model"], "org/model:free");
    assert!(apply(&b, json!({"op":"remove"})).is_none());
    let b = apply(&b, json!({"op":"select","id":"second"})).unwrap();
    let b = apply(&b, json!({"op":"remove"})).unwrap();
    assert_eq!(b["selected"], "official");
    assert_eq!(b["services"], initial()["services"]);
}

#[test]
fn local_and_managed_accounts_never_accept_remote_edits() {
    for id in ["local", "aries"] {
        let b = apply(&second(), json!({"op":"select","id":id})).unwrap();
        assert!(
            apply(
                &b,
                json!({"op":"save_key","key":{"id":"new","name":"test"}})
            )
            .is_none()
        );
        assert!(apply(&b, json!({"op":"set_model","model":"override"})).is_none());
        assert!(apply(&b, json!({"op":"remove"})).is_none());
    }
}

#[test]
fn replace_rename_and_revoke_require_explicit_selection() {
    let b = apply(
        &second(),
        json!({"op":"save_key","key":{"id":"spare","name":"备用"}}),
    )
    .unwrap();
    assert_eq!(b["services"][1]["active"], "spare");
    assert!(
        apply(
            &b,
            json!({"op":"save_key","key":{"id":"another","name":"备用"}})
        )
        .is_none()
    );
    let b = apply(
        &b,
        json!({"op":"save_key","previous":"spare","key":{"id":"updated","name":"新"}}),
    )
    .unwrap();
    assert_eq!(b["services"][1]["active"], "updated");
    let b = apply(&b, json!({"op":"remove_key","id":"updated"})).unwrap();
    assert_eq!(b["services"][1]["active"], "");
    let b = apply(&b, json!({"op":"select_key","id":"work"})).unwrap();
    assert_eq!(b["services"][1]["active"], "work");
    assert!(
        apply(
            &b,
            json!({"op":"save_key","key":{"id":"first","name":"重复"}})
        )
        .is_none()
    );
}

#[test]
fn no_secret_fields_or_url_credentials_are_accepted() {
    let b = initial();
    for edit in [
        json!({"op":"save_key","key":{"id":"a","name":"k","secret":"never"}}),
        json!({"op":"select","id":"official","credential":"never"}),
        json!({"op":"create","id":"a","name":"ok","endpoint":"https://example.org/v1/?key=foo","model":""}),
        json!({"op":"create","id":"a","name":"ok","endpoint":"https://evil@example.org/","model":""}),
        json!({"op":"set_model","model":"foo\nbar"}),
    ] {
        assert!(apply(&b, edit).is_none());
    }
}

#[test]
fn model_listing_limits_untrusted_response_and_keeps_valid_order() {
    let listing = json!({"data":[{"id":"b"},{"id":" a "},{"id":"a"},{"id":"b"},
        {"id":"hidden","enabled":false},{"id":"disabled","status":"offline"},
        {"id":"gone","deleted":true},null,1,{"name":"星环 Pro"},{"id":"bad\nid"},
        {"id":"x".repeat(257)},{"model":"vendor/chat:1"}]});
    assert_eq!(
        discover(&listing.to_string()).unwrap(),
        ["b", "a", "星环 Pro", "vendor/chat:1"]
    );
    assert_eq!(discover(r#"{"models":["q","q","x"]}"#).unwrap(), ["q", "x"]);
    assert_eq!(discover(r#"["z"]"#).unwrap(), ["z"]);
    assert!(discover(r#"{"data":[],"error":"no"}"#).is_none());
    assert!(discover("<html>").is_none());
    assert!(discover(&" ".repeat(2_097_153)).is_none());
    let many: Vec<_> = (0..2500).map(|i| i.to_string()).collect();
    assert_eq!(discover(&json!(many).to_string()).unwrap().len(), 2048);
}
