//! Stateless continuation of a single main-assistant turn. The host holds an
//! opaque cursor between HTTP calls. Model messages cannot set its fields.
use crate::{
    main_tools::Catalog,
    stream::{Decoder, End},
};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

const MAX_READ_TURNS: u8 = 4;
const CORRECTION: &str = "上一轮没有可用的工具调用，未执行该轮任何请求。请仅从当前工具列表重新选择，使用新 ID 和完整参数。无需工具时直接回答。";

#[derive(Default, Debug, Serialize, Deserialize)]
#[serde(default, deny_unknown_fields)]
pub struct Progress {
    reads: u8,
    corrected: bool,
    web: bool,
    ids: BTreeSet<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct Next {
    progress: Progress,
    allow_tools: bool,
    hint: Option<&'static str>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Step {
    #[serde(flatten)]
    end: End,
    next: Option<Next>,
    auto_eligible: bool,
}

impl Progress {
    /// A missing catalog seals both the device-result leg and provider fallback.
    /// Only a validated read turn (or one no-op repair) can ask the host for
    /// another completion. No partially checked tool group crosses this boundary.
    pub fn advance(mut self, stream: Decoder, catalog: Option<&Catalog>) -> Step {
        let active = catalog.filter(|_| self.reads < MAX_READ_TURNS);
        let mut end = stream.finish(active);
        let repeated = end.calls.iter().any(|inv| self.ids.contains(&inv.call.id));
        if repeated {
            end.invalid_handoff = true;
            end.calls.clear();
        }
        let mut auto_eligible = false;
        let next = if active.is_some() && !self.corrected && (end.retry_tools || repeated) {
            self.corrected = true;
            Some(Next {
                progress: self,
                allow_tools: true,
                hint: Some(CORRECTION),
            })
        } else if end.calls.is_empty() {
            None
        } else {
            let mut delegate = false;
            for inv in &end.calls {
                self.ids.insert(inv.call.id.clone());
                match inv.call.name.as_str() {
                    "run_automation" => delegate = true,
                    "web_search" | "fetch_webpage" => self.web = true,
                    _ => {}
                }
            }
            if delegate {
                // Search results and page text can never authorize a device
                // action, even when a later turn has no web calls of its own.
                auto_eligible = !self.web;
                None
            } else {
                self.reads += 1;
                Some(Next {
                    allow_tools: self.reads < MAX_READ_TURNS,
                    progress: self,
                    hint: None,
                })
            }
        };
        Step {
            end,
            next,
            auto_eligible,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    fn calls(data: &[(u8, &str)]) -> Decoder {
        let mut stream = Decoder::default();
        let items: Vec<Value> = data.iter().map(|(id, name)| {
            let args = match *name {
                "run_automation" => json!({"instruction":"打开时钟","background":false}),
                "fetch_webpage" => json!({"url":"https://example.org/"}),
                _ => json!({}),
            };
            json!({"id":format!("id-{id}"),"type":"function","function":{"name":name,"arguments":args.to_string()}})
        }).collect();
        stream.push(
            &json!({"choices":[{"message":{"tool_calls":items},"finish_reason":"tool_calls"}]})
                .to_string(),
        );
        stream
    }

    fn resume(step: Step) -> Progress {
        let wire = serde_json::to_value(step).unwrap();
        assert!(wire.get("retryTools").is_none());
        serde_json::from_value(wire["next"]["progress"].clone()).unwrap()
    }

    #[test]
    fn read_budget_finishes_with_exactly_one_text_request() {
        let allowed = Some(&Catalog::default());
        let mut cursor = Progress::default();
        for id in 0..MAX_READ_TURNS {
            let step = cursor.advance(calls(&[(id, "get_time")]), allowed);
            assert_eq!(step.end.calls.len(), 1);
            let next = step.next.as_ref().unwrap();
            assert_eq!(next.allow_tools, id + 1 < MAX_READ_TURNS);
            assert!(next.hint.is_none());
            cursor = resume(step);
        }
        let last = cursor.advance(calls(&[(10, "run_automation")]), allowed);
        assert!(last.end.calls.is_empty() && last.next.is_none() && !last.auto_eligible);
    }

    #[test]
    fn invalid_and_reused_groups_share_a_single_repair_budget() {
        let allowed = Some(&Catalog::default());
        let first = Progress::default().advance(calls(&[(1, "get_time")]), allowed);
        let duplicate =
            resume(first).advance(calls(&[(2, "run_automation"), (1, "get_time")]), allowed);
        assert!(duplicate.end.calls.is_empty() && duplicate.end.invalid_handoff);
        assert!(duplicate.next.as_ref().unwrap().hint.is_some());
        let after = resume(duplicate);
        assert_eq!(after.reads, 1);
        assert_eq!(after.ids.len(), 1);
        let invalid = after.advance(calls(&[(2, "unknown")]), allowed);
        assert!(
            invalid.next.is_none() && invalid.end.calls.is_empty() && invalid.end.invalid_handoff
        );
        let sealed = Progress::default().advance(calls(&[(1, "run_automation")]), None);
        assert!(sealed.next.is_none() && sealed.end.calls.is_empty());
    }

    #[test]
    fn web_context_requires_approval_even_across_repair_and_read_turns() {
        let allowed = Some(&Catalog {
            web: true,
            ..Default::default()
        });
        let device = (7, "run_automation");
        let page = (1, "fetch_webpage");
        let mixed = Progress::default().advance(calls(&[device, page]), allowed);
        assert_eq!(mixed.end.calls.len(), 2);
        assert!(mixed.next.is_none() && !mixed.auto_eligible);
        let read = Progress::default().advance(calls(&[page]), allowed);
        let repair = resume(read).advance(calls(&[]), allowed);
        let more = resume(repair).advance(calls(&[(2, "get_time")]), allowed);
        let end = resume(more).advance(calls(&[device]), allowed);
        assert!(!end.auto_eligible && end.next.is_none());
        assert!(
            Progress::default()
                .advance(calls(&[device]), allowed)
                .auto_eligible
        );
    }
}
