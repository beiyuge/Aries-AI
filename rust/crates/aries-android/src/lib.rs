//! One JNI invocation owns one Rust task. Local references and the model host
//! stay on the calling worker thread. There are no global handles or locks.
use aries_agent::runtime::{self, Host, Task, Turn};
use aries_core::Event;
use jni::{
    JNIEnv,
    objects::{JObject, JString, JValue},
    sys::{jboolean, jstring},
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
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_launchPlan(
    mut env: JNIEnv,
    _object: JObject,
    input: JString,
) -> jstring {
    json_reply(&mut env, input, |raw| {
        serde_json::from_str::<aries_agent::entry::Request>(raw)
            .ok()?
            .resolve()
    })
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

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_webData(
    mut env: JNIEnv,
    _object: JObject,
    raw: JString,
    search: jboolean,
    html: jboolean,
) -> jstring {
    json_reply(&mut env, raw, |s| {
        if search != 0 {
            aries_model::web::search(s)
        } else {
            aries_model::web::page(s, html != 0)
        }
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_readCompletion(
    mut env: JNIEnv,
    _object: JObject,
    body: JString,
    text: jboolean,
    preserve_reasoning: jboolean,
    review: jboolean,
) -> jstring {
    json_reply(&mut env, body, |raw| {
        if review != 0 {
            return aries_model::completion::decode_review(raw, text != 0);
        }
        aries_model::completion::decode(raw, text != 0, preserve_reasoning != 0)
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_textMessages(
    mut env: JNIEnv,
    _object: JObject,
    raw: JString,
) -> jstring {
    json_reply(&mut env, raw, |s| {
        serde_json::from_str::<aries_model::adapter::Projection>(s)
            .ok()?
            .text()
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_localDelta(
    mut env: JNIEnv,
    _object: JObject,
    state: JString,
    chunk: JString,
    elapsed: jni::sys::jlong,
    finish: jboolean,
) -> jstring {
    catch_unwind(AssertUnwindSafe(|| {
        let previous: String = env.get_string(&state).ok()?.into();
        let raw: String = env.get_string(&chunk).ok()?.into();
        let delta = aries_model::local::Decoder::restore(&previous)?.push(
            &raw,
            elapsed.try_into().ok()?,
            finish != 0,
        )?;
        Some(
            env.new_string(serde_json::to_string(&delta).ok()?)
                .ok()?
                .into_raw(),
        )
    }))
    .ok()
    .flatten()
    .unwrap_or(ptr::null_mut())
}

/// One stack-owned decoder per request. Kotlin owns OkHttp and cancellation;
/// no stream handle, JVM reference or fragment can escape into another turn.
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_readStream<'local>(
    mut env: JNIEnv<'local>,
    _object: JObject<'local>,
    port: JObject<'local>,
    catalog: JString,
    progress: JString,
) -> jstring {
    use aries_model::stream::{Decoder, Event};
    catch_unwind(AssertUnwindSafe(|| {
        let cursor: String = env.get_string(&progress).ok()?.into();
        let turn: aries_model::main_turn::Progress = serde_json::from_str(&cursor).ok()?;
        let tools: String = env.get_string(&catalog).ok()?.into();
        let catalog: Option<aries_model::main_tools::Catalog> =
            serde_json::from_str(&tools).ok()?;
        let mut stream = Decoder::default();
        loop {
            let more = env
                .with_local_frame(8, |env| -> jni::errors::Result<bool> {
                    let line = env
                        .call_method(&port, "line", "()Ljava/lang/String;", &[])?
                        .l()?;
                    if line.is_null() {
                        return Ok(false);
                    }
                    let raw: String = env.get_string(&JString::from(line))?.into();
                    match stream.push(&raw) {
                        Event::Skip => (),
                        Event::Done => return Ok(false),
                        Event::Delta { reasoning, content } => {
                            let a = env.new_string(reasoning)?;
                            let b = env.new_string(content)?;
                            env.call_method(
                                &port,
                                "delta",
                                "(Ljava/lang/String;Ljava/lang/String;)V",
                                &[JValue::Object(&a), JValue::Object(&b)],
                            )?;
                        }
                    }
                    Ok(true)
                })
                .ok()?;
            if !more {
                break;
            }
        }
        let result = serde_json::to_string(&turn.advance(stream, catalog.as_ref())).ok()?;
        Some(env.new_string(result).ok()?.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(ptr::null_mut())
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_reviewProposal(
    mut env: JNIEnv,
    _object: JObject,
    input: JString,
) -> jstring {
    json_reply(&mut env, input, |raw| {
        serde_json::from_str::<aries_agent::approval::Proposal>(raw)
            .ok()?
            .review()
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_reviewApproved(
    mut env: JNIEnv,
    _object: JObject,
    id: JString,
    response: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let key: String = env.get_string(&id).ok()?.into();
        let raw: String = env.get_string(&response).ok()?.into();
        Some(aries_agent::approval::approved(
            &key,
            &serde_json::from_str(&raw).ok()?,
        ))
    }))
    .ok()
    .flatten()
    .unwrap_or(false) as jboolean
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_nextDevice(
    mut env: JNIEnv,
    _object: JObject,
    input: JString,
) -> jstring {
    json_reply(&mut env, input, |raw| {
        serde_json::from_str::<aries_model::delegation::Batch>(raw)
            .ok()?
            .next()
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_toolReceipt(
    mut env: JNIEnv,
    _object: JObject,
    input: JString,
) -> jstring {
    json_reply(&mut env, input, |raw| {
        serde_json::from_str::<aries_model::delegation::Receipt>(raw)
            .ok()?
            .messages()
    })
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_chatPrompt(
    env: JNIEnv,
    _object: JObject,
) -> jstring {
    env.new_string(aries_model::delegation::PROMPT)
        .map_or(ptr::null_mut(), JString::into_raw)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ai_phoneagent_automation_NativeAgent_probeOk(
    mut env: JNIEnv,
    _object: JObject,
    raw: JString,
) -> jboolean {
    catch_unwind(AssertUnwindSafe(|| {
        let reply: String = env.get_string(&raw).ok()?.into();
        Some(aries_model::provider::probe_ok(&reply))
    }))
    .ok()
    .flatten()
    .unwrap_or(false) as jboolean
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
