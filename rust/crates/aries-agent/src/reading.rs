//! A read can advance a lookup without changing the screen. Keep the lookup's
//! coverage separate from the frame-bound IDs used for input. A moving banner
//! must neither grant permission nor buy an unlimited number of model turns.
use aries_core::Observation;
use aries_core::TaskMessage;
use aries_model::{Receipt, Report};
use serde_json::{Value, json};
use std::collections::HashSet;

#[derive(Clone, Copy, PartialEq)]
enum Source {
    Text,
    List,
    Image,
}

#[derive(Default)]
pub(super) struct Reading {
    pub frame: String,
    pub ids: HashSet<u32>,
    pub content: bool,
    pub report: Option<Report>,
    last: Option<Source>,
    covered: HashSet<u32>,
    lists: HashSet<u64>,
    repeated: u8,
}

impl Reading {
    pub fn invalidate(&mut self) {
        self.frame.clear();
        self.ids.clear();
        self.content = false;
        self.report = None;
    }

    pub fn end_streak(&mut self) {
        self.repeated = 0;
        self.last = None;
    }

    pub fn progress(&mut self) {
        self.covered.clear();
        self.lists.clear();
        self.end_streak();
    }

    /// The frame key and the label bytes can change on every repaint. Count
    /// newly returned visible slots and lists, not events or model calls.
    pub fn record(&mut self, o: &Observation, results: &[Receipt]) -> bool {
        if self.frame != o.key {
            self.invalidate();
        }
        let mut useful = false;
        let mut advanced = false;
        let mut source = None;
        for result in results.iter().filter(|r| r.ok && r.code != "metadata") {
            self.frame.clone_from(&o.key);
            let data = &result.data;
            match result.code {
                "image" => {
                    source.get_or_insert(Source::Image);
                    useful = true;
                }
                "clock" => useful = true,
                "list" => {
                    if source != Some(Source::Text) {
                        source = Some(Source::List);
                    }
                    if let Some(id) = data["list"].as_u64()
                        && data["items"]
                            .as_array()
                            .is_some_and(|items| items.iter().any(visible_list_item))
                    {
                        useful = true;
                        advanced |= self.lists.insert(id);
                    }
                }
                "screen" | "matches" => {
                    source = Some(Source::Text);
                    useful |= data["clock"].is_object()
                        || data["text"].as_str().is_some_and(|s| !s.trim().is_empty());
                    for item in ["elements", "matches"]
                        .iter()
                        .filter_map(|field| data[*field].as_array())
                        .flatten()
                    {
                        if let Some(id) = item["id"].as_u64().and_then(|n| u32::try_from(n).ok()) {
                            self.ids.insert(id);
                            if nonempty(item)
                                || item["checked"].is_boolean()
                                || item["selected"] == true
                            {
                                useful = true;
                                advanced |= self.covered.insert(id);
                            }
                        }
                    }
                }
                _ => {}
            }
        }
        self.repeated = if !advanced && source.is_some() && self.last == source {
            self.repeated.saturating_add(1)
        } else {
            0
        };
        self.last = source;
        // Metadata cannot supply content. A later empty page or unsuccessful
        // search must not turn a previous non-empty read into a positive match.
        if results.iter().any(|r| r.code != "metadata") {
            self.content = useful;
        }
        advanced
    }

    /// Only the latest approved read, never the raw window or hidden controls.
    /// Restrict a final answer turn to the small set it actually receives.
    pub fn focus(
        &mut self,
        o: &Observation,
        results: &[Receipt],
        inspect: bool,
        exhausted: bool,
    ) -> Option<&'static str> {
        if !self.content || self.frame != o.key || self.last.is_none() {
            return None;
        }
        if (exhausted || inspect) && self.repeated >= 2 {
            let mut labels = Vec::new();
            let mut ids = HashSet::new();
            for result in results {
                for id in ["elements", "matches"]
                    .iter()
                    .filter_map(|k| result.data[*k].as_array())
                    .flatten()
                    .filter_map(|item| item["id"].as_u64())
                    .map(|n| n as u32)
                {
                    if labels.len() < 96
                        && let Some(label) = self.label(o, id)
                        && ids.insert(id)
                    {
                        labels.push(json!({"id":id,"label":label}));
                    }
                }
            }
            if !labels.is_empty() {
                self.report = Some(Report::Excerpts(labels));
                self.ids = ids;
                return Some("已取得可见文字，请引用相关 ID 汇报，缺少的内容如实说明");
            }
            if inspect {
                let labels: Vec<_> = results
                    .iter()
                    .filter(|r| r.ok && r.code == "list")
                    .filter_map(|r| r.data["items"].as_array())
                    .flatten()
                    .filter_map(|item| item["label"].as_str().and_then(excerpt))
                    .take(32)
                    .collect();
                self.report = if !labels.is_empty() {
                    Some(Report::List(labels))
                } else if results.iter().any(|r| r.ok && r.code == "image") && o.has_image {
                    Some(Report::Image)
                } else {
                    None
                };
                if self.report.is_some() {
                    self.ids.clear();
                    return Some("请用 finish 汇报最后一次读取的内容和限制");
                }
            }
        }
        if self.repeated == 0 {
            None
        } else if self.last == Some(Source::Text) && !self.ids.is_empty() {
            Some(
                "当前范围已读取。仅查看时请直接 report_visible，更多文字按 next_offset 续读；需要操作时按目标选择下一步，不要反复读取同一范围",
            )
        } else {
            Some("仅查看时请用 finish 如实说明已看到的内容，不要反复读取同一范围")
        }
    }

    fn label(&self, o: &Observation, id: u32) -> Option<String> {
        let key = id.to_string();
        if !self.ids.contains(&id) || o.controls.get(&key).is_some_and(|c| c.editable) {
            return None;
        }
        excerpt(o.action_label(&key)?)
    }

    pub fn quote(&self, o: &Observation, ids: &str) -> Option<TaskMessage> {
        if !self.content
            || o.host
            || o.protected
            || o.package.is_empty()
            || o.key.is_empty()
            || self.frame != o.key
        {
            return None;
        }
        let labels: Vec<_> = ids
            .split(',')
            .map(|s| self.label(o, s.parse().ok()?))
            .collect::<Option<_>>()?;
        if !(1..=10).contains(&labels.len()) {
            return None;
        }
        Some(TaskMessage::Observed {
            package: o.package.clone(),
            labels,
        })
    }
}

// Accessibility may expose only a position after scroll_to. A real row or
// column can confirm that position, but zero and an empty label reveal nothing.
fn visible_list_item(item: &Value) -> bool {
    nonempty(item)
        || ["row", "column"]
            .iter()
            .any(|key| item[*key].as_u64().is_some_and(|n| n > 0))
}

fn nonempty(item: &Value) -> bool {
    item["label"].as_str().is_some_and(|s| !s.trim().is_empty())
}

fn excerpt(text: &str) -> Option<String> {
    if text.trim().is_empty() || !aries_policy::reportable(text) {
        return None;
    }
    // Never copy a suffix beyond what read_screen/find_element disclosed.
    let mut chars = text.chars().take(160).map(|ch| match ch {
        '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}' | '\u{2028}' | '\u{2029}' => ' ',
        ch if ch.is_control() => ' ',
        ch => ch,
    });
    let mut label: String = chars.by_ref().take(72).collect();
    if label.trim().is_empty() {
        return None;
    }
    if chars.next().is_some() {
        label.push('…');
    }
    Some(label)
}
