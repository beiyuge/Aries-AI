use aries_core::Event;
use serde_json::{Value, json};
use std::sync::atomic::{AtomicUsize, Ordering};

pub fn call(name: &str, args: Value) -> Event {
    static NUM: AtomicUsize = AtomicUsize::new(1);
    let id = format!("fixture_{}", NUM.fetch_add(1, Ordering::Relaxed));
    Event::Model {
        message: json!({
            "role":"assistant","content":null,
            "tool_calls":[{"type":"function","id":id,"function":{"name":name,"arguments":args.to_string()}}]
        }),
    }
}
