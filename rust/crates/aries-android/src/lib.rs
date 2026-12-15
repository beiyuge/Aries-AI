//! Opaque handles, not raw addresses. The locked section never calls platform or model code.
use aries_agent::Agent;
use aries_core::{Config, Event};
use jni::{
    JNIEnv,
    objects::{JObject, JString},
    sys::{jboolean, jlong, jstring},
};
use serde::Deserialize;
use std::{
    collections::HashMap,
    panic::{AssertUnwindSafe, catch_unwind},
    ptr,
    sync::{
        LazyLock, Mutex,
        atomic::{AtomicI64, Ordering},
    },
};

static NEXT: AtomicI64 = AtomicI64::new(1);
static RUNS: LazyLock<Mutex<HashMap<i64, (Agent, u64)>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Input {
    run_id: String,
    sequence: u64,
    event: Event,
}

fn open(json: &str) -> Option<i64> {
    let config: Config = serde_json::from_str(json).ok()?;
    if config.run_id.is_empty() {
        return None;
    }
    let handle = NEXT.fetch_add(1, Ordering::Relaxed);
    RUNS.lock().ok()?.insert(handle, (Agent::new(config), 0));
    Some(handle)
}

fn step(handle: i64, input: &str) -> Option<String> {
    let Input {
        run_id,
        sequence,
        event,
    } = serde_json::from_str(input).ok()?;
    let mut runs = RUNS.lock().ok()?;
    let (agent, counter) = runs.get_mut(&handle)?;
    if run_id != agent.run_id() || sequence != counter.checked_add(1)? {
        return None;
    }
    let effect = agent.advance(event);
    *counter = sequence;
    Some(
        serde_json::json!({"runId":run_id,"sequence":sequence,"steps":agent.steps,"effect":effect})
            .to_string(),
    )
}

fn close(handle: i64) {
    if let Ok(mut runs) = RUNS.lock() {
        runs.remove(&handle);
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_canUseCountdown(
    mut env: JNIEnv,
    _object: JObject,
    instruction: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let goal: String = env.get_string(&instruction).ok()?.into();
        Some(aries_policy::can_use_countdown(&goal) as jboolean)
    }))
    .ok()
    .flatten()
    .unwrap_or(0)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_open(
    mut env: JNIEnv,
    _object: JObject,
    json: JString,
) -> jlong {
    catch_unwind(AssertUnwindSafe(|| {
        let s: String = env.get_string(&json).ok()?.into();
        open(&s)
    }))
    .ok()
    .flatten()
    .unwrap_or(0)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_step(
    mut env: JNIEnv,
    _object: JObject,
    handle: jlong,
    json: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let s: String = env.get_string(&json).ok()?.into();
        let reply = step(handle, &s)?;
        Some(env.new_string(reply).ok()?.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_close(
    _env: JNIEnv,
    _object: JObject,
    handle: jlong,
) {
    let _ = catch_unwind(|| close(handle));
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn host_only_describes_isolation_not_an_input_driver() {
        for isolated in [true, false] {
            let h = open(&format!(
                r#"{{"runId":"surface","goal":"demo","isolated":{isolated}}}"#
            ))
            .unwrap();
            step(
                h,
                r#"{"runId":"surface","sequence":1,"event":{"type":"start"}}"#,
            )
            .unwrap();
            let output = step(h, r#"{"runId":"surface","sequence":2,"event":{"type":"observed","observation":{"key":"A","package":"app","text":"ready"}}}"#).unwrap();
            let result: serde_json::Value = serde_json::from_str(&output).unwrap();
            assert_eq!(
                result["effect"]["type"],
                if isolated { "observe" } else { "request" }
            );
            assert_eq!(result["effect"]["image"], isolated);
            close(h);
        }
    }

    #[test]
    fn guard_against_replay_and_misrouted_input() {
        let h = open(r#"{"runId":"run-a","goal":"demo"}"#).unwrap();
        let start = r#"{"runId":"run-a","sequence":1,"event":{"type":"start"}}"#;
        assert!(step(h, &start.replace("run-a", "run-b")).is_none());
        assert!(step(h, start).unwrap().contains("observe"));
        assert!(step(h, start).is_none());
        close(h);
        assert!(step(h, start).is_none());
    }
}
