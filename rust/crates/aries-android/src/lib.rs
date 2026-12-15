//! One JNI invocation owns one Rust task. Local references and the model host
//! stay on the calling worker thread. There are no global handles or locks.
use aries_agent::runtime::{self, Host, Task, Turn};
use aries_core::Event;
use jni::{
    JNIEnv,
    objects::{JObject, JString, JValue},
    sys::{jboolean, jstring},
};
use serde::Deserialize;
use std::{
    panic::{AssertUnwindSafe, catch_unwind},
    ptr,
    time::Instant,
};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct Reply {
    run_id: String,
    sequence: u64,
    event: Event,
}

fn decode(raw: &str, id: &str, sequence: u64) -> Result<Event, ()> {
    let reply: Reply = serde_json::from_str(raw).map_err(|_| ())?;
    if reply.run_id != id || reply.sequence != sequence || matches!(reply.event, Event::Start) {
        return Err(());
    }
    Ok(reply.event)
}

struct Android<'a, 'local> {
    env: &'a mut JNIEnv<'local>,
    port: JObject<'local>,
    start: Instant,
}

impl Host for Android<'_, '_> {
    type Error = ();

    fn now_ms(&self) -> u64 {
        self.start.elapsed().as_millis() as u64
    }

    fn exchange(&mut self, turn: &Turn) -> Result<Event, ()> {
        let payload = serde_json::to_string(turn).map_err(|_| ())?;
        // Release Java strings on every turn, including long-running tasks.
        let reply: String = self
            .env
            .with_local_frame(8, |env| -> jni::errors::Result<String> {
                let input = env.new_string(payload)?;
                let output = env
                    .call_method(
                        &self.port,
                        "exchange",
                        "(Ljava/lang/String;)Ljava/lang/String;",
                        &[JValue::Object(&input)],
                    )?
                    .l()?;
                Ok(env.get_string(&JString::from(output))?.into())
            })
            .map_err(|_| ())?;
        decode(&reply, &turn.run_id, turn.sequence)
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_run<'local>(
    mut env: JNIEnv<'local>,
    _object: JObject<'local>,
    json: JString<'local>,
    port: JObject<'local>,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let s: String = env.get_string(&json).ok()?.into();
        let task: Task = serde_json::from_str(&s).ok()?;
        let terminal = runtime::run(
            task,
            &mut Android {
                env: &mut env,
                port,
                start: Instant::now(),
            },
        )
        .ok()?;
        let result = serde_json::to_string(&terminal).ok()?;
        Some(env.new_string(result).ok()?.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_chatHandoff(
    mut env: JNIEnv,
    _object: JObject,
    answer: JString,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw: String = env.get_string(&answer).ok()?.into();
        let handoff = aries_agent::handoff::parse(&raw)?;
        let json = serde_json::to_string(&handoff).ok()?;
        Some(env.new_string(json).ok()?.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(ptr::null_mut())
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn replies_are_valid_only_for_the_current_exchange() {
        let input = r#"{"runId":"task","sequence":3,"event":{"type":"prepared","ready":true}}"#;
        assert!(matches!(
            decode(input, "task", 3),
            Ok(Event::Prepared { ready: true })
        ));
        assert!(decode(input, "task", 4).is_err());
        assert!(decode(input, "other", 3).is_err());
        assert!(decode(&input.replace("prepared", "start"), "task", 3).is_err());
        assert!(decode("invalid", "task", 3).is_err());
    }
}
