//! One JNI invocation owns one Rust task. Local references and the model host
//! stay on the calling worker thread. There are no global handles or locks.
use aries_agent::runtime::{self, Host, Task, Turn};
use aries_core::Event;
use jni::{
    JNIEnv,
    objects::{JObject, JString, JValue},
    sys::{jboolean, jobjectArray, jstring},
};
use serde::{Deserialize, Serialize};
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

fn json_reply<T: Serialize>(
    env: &mut JNIEnv,
    input: JString,
    handler: impl FnOnce(&str) -> Option<T>,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let raw: String = env.get_string(&input).ok()?.into();
        let json = serde_json::to_string(&handler(&raw)?).ok()?;
        Some(env.new_string(json).ok()?.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_pickerLayout(
    mut env: JNIEnv,
    _object: JObject,
    snapshot: JString,
) -> jstring {
    json_reply(&mut env, snapshot, |s| {
        aries_agent::picker::read(serde_json::from_str(s).ok()?)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_parseAlarm(
    mut env: JNIEnv,
    _object: JObject,
    goal: JString,
    editor: jboolean,
) -> jstring {
    json_reply(&mut env, goal, |s| {
        aries_agent::alarm::parse(s, editor != 0)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_readChat(
    mut env: JNIEnv,
    _object: JObject,
    raw: JString,
    stored: jboolean,
) -> jstring {
    json_reply(&mut env, raw, |s| {
        Some(aries_agent::chat::read(s, stored != 0))
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_previewChat(
    mut env: JNIEnv,
    _object: JObject,
    raw: JString,
) -> jstring {
    json_reply(&mut env, raw, |s| Some(aries_agent::chat::preview(s)))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_chatContext(
    mut env: JNIEnv,
    _object: JObject,
    input: JString,
    retry: i32,
) -> jstring {
    json_reply(&mut env, input, |s| {
        let roles: Vec<aries_agent::chat::Role> = serde_json::from_str(s).ok()?;
        let retry = match retry {
            -1 => None,
            0.. => Some(retry as usize),
            _ => return None,
        };
        aries_agent::chat::plan(&roles, retry)
    })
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
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_providerPlan(
    mut env: JNIEnv,
    _object: JObject,
    profile: JString,
) -> jstring {
    json_reply(&mut env, profile, |raw| {
        let config: aries_model::provider::Profile = serde_json::from_str(raw).ok()?;
        config.plan()
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_changeProviders(
    mut env: JNIEnv,
    _object: JObject,
    request: JString,
) -> jstring {
    json_reply(&mut env, request, |raw| {
        let change: aries_model::registry::Change = serde_json::from_str(raw).ok()?;
        change.apply()
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_discoverModels(
    mut env: JNIEnv,
    _object: JObject,
    listing: JString,
) -> jstring {
    json_reply(&mut env, listing, aries_model::registry::discover)
}

/// No JSON round-trip per token. Null skips an event, an empty array ends
/// the stream and a pair is the two independent display channels.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_chatDelta(
    mut env: JNIEnv,
    _object: JObject,
    line: JString,
) -> jobjectArray {
    use aries_model::stream::{self, Event};
    catch_unwind(AssertUnwindSafe(|| {
        let raw: String = env.get_string(&line).ok()?.into();
        let pair = match stream::decode(&raw) {
            Event::Skip => return None,
            Event::Done => None,
            Event::Delta { reasoning, content } => Some([reasoning, content]),
        };
        let values = env
            .new_object_array(
                if pair.is_some() { 2 } else { 0 },
                "java/lang/String",
                JObject::null(),
            )
            .ok()?;
        if let Some(items) = pair {
            for (i, item) in items.iter().enumerate() {
                let value = env.new_string(item).ok()?;
                env.set_object_array_element(&values, i as i32, value)
                    .ok()?;
            }
        }
        Some(values.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(ptr::null_mut())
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
