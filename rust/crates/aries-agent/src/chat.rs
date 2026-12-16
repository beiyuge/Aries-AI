//! The model only supplies display text and an optional *proposal*. Persisted
//! chat cards, execution state, attachments and device permissions stay local.
use crate::handoff::{self, Handoff};
use regex_lite::Regex;
use serde::{Deserialize, Serialize};
use std::sync::LazyLock;

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Answer {
    text: String,
    thinking: Option<String>,
    handoff: Option<Handoff>,
    invalid_handoff: bool,
    legacy: Option<LegacyCard>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct LegacyCard {
    instruction: String,
    confirmed: bool,
    rejected: bool,
    encoded_logs: Vec<String>,
}

static MARKER: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?is)\[\[AUTO_(CONFIRM|EXECUTE|LOG_B64|CONFIRMED|REJECTED)(?::(.*?))?\]\]")
        .unwrap()
});

const REASONING: [(&str, &str); 5] = [
    ("<think>", "</think>"),
    ("꽁", "꽁"),
    ("杲", "杲"),
    ("leshoot", "leshoot"),
    ("【思考开始】", "【思考结束】"),
];

fn channels(text: &str) -> (Option<&str>, &str) {
    let mut answer = text.trim();
    let mut thinking = None;
    for (start, end) in REASONING {
        if let Some(body) = answer.strip_prefix(start) {
            if let Some((before, after)) = body.split_once(end) {
                thinking = Some(before.trim()).filter(|s| !s.is_empty());
                answer = after.trim();
            } else if start == "<think>" || start == "【思考开始】" {
                // A truncated reasoning block is never a final answer.
                return (Some(body.trim()).filter(|s| !s.is_empty()), "");
            }
            break;
        }
    }
    for (start, end) in [("<answer>", "</answer>"), ("【回答开始】", "【回答结束】")] {
        if let Some(body) = answer.strip_prefix(start) {
            answer = body.split_once(end).map_or(body, |pair| pair.0).trim();
            break;
        }
    }
    (thinking, answer)
}

fn clean(text: &str) -> String {
    MARKER.replace_all(text, "").trim().to_owned()
}

// Only a legacy *storage* read may recover a card. A quoted prefix or a
// confirmation for a different instruction cannot turn prose into a command.
fn old_card(source: &str, cleaned: &str) -> Option<LegacyCard> {
    let mut lines = cleaned.strip_prefix("待转交自动化命令：")?.trim().lines();
    let instruction = lines.next()?.trim();
    if instruction.is_empty() || instruction.len() > 8192 || lines.any(|s| !s.trim().is_empty()) {
        return None;
    }
    let mut card = LegacyCard {
        instruction: instruction.into(),
        confirmed: false,
        rejected: false,
        encoded_logs: Vec::new(),
    };
    let mut pending = false;
    for m in MARKER.captures_iter(source) {
        let payload = m.get(2).map(|v| v.as_str().trim());
        match m[1].to_ascii_uppercase().as_str() {
            "CONFIRM" if !pending && payload == Some(instruction) => pending = true,
            "CONFIRMED" if payload.is_none() => card.confirmed = true,
            "REJECTED" if payload.is_none() => card.rejected = true,
            "LOG_B64" => {
                if let Some(value) = payload.filter(|s| s.len() <= 16384) {
                    card.encoded_logs.push(value.into());
                }
            }
            _ => return None,
        }
    }
    (pending || card.confirmed || card.rejected).then_some(card)
}

/// A streaming chunk can end halfway through a marker. Never render the
/// partial command or convert any prefix, even a valid one, into a proposal.
pub fn preview(raw: &str) -> Answer {
    let prefix = raw
        .rfind("[[")
        .and_then(|at| {
            let rest = &raw[at..];
            let marker = "[[AUTO_";
            let len = marker.len().min(rest.len());
            (!rest.contains("]]") && rest.get(..len)?.eq_ignore_ascii_case(&marker[..len]))
                .then_some(&raw[..at])
        })
        .unwrap_or(raw);
    let (thinking, text) = channels(prefix);
    Answer {
        text: clean(text),
        thinking: thinking.map(clean).filter(|part| !part.is_empty()),
        handoff: None,
        invalid_handoff: false,
        legacy: None,
    }
}

pub fn read(raw: &str, stored: bool) -> Answer {
    let (thinking, answer) = channels(raw);
    let text = clean(answer);
    // Parse the original, unmodified response. Removing malformed or forged
    // controls before validation could make a second handoff appear valid.
    let handoff = if stored { None } else { handoff::parse(raw) };
    let legacy = if stored && thinking.is_none() {
        old_card(answer, &text)
    } else {
        None
    };
    let invalid_handoff =
        !stored && handoff.is_none() && answer.to_ascii_uppercase().contains("[[AUTO_EXECUTE:");
    Answer {
        text,
        thinking: thinking.map(clean).filter(|s| !s.is_empty()),
        handoff,
        invalid_handoff,
        legacy,
    }
}

#[derive(Debug, Deserialize, PartialEq, Eq, Clone, Copy)]
#[serde(rename_all = "snake_case")]
pub enum Role {
    User,
    Assistant,
    Local,
    // A failed/stopped assistant turn can be retried, but is not model output.
    Notice,
}

#[derive(Debug, Serialize, PartialEq, Eq)]
pub struct ContextPlan {
    // Index into the immutable conversation snapshot, never a text search.
    target: usize,
    indexes: Vec<usize>,
}

/// Only roles cross JNI. The host resolves the selected attachment references
/// once, on an I/O worker. A retry may point to a user message or its reply.
pub fn plan(roles: &[Role], retry: Option<usize>) -> Option<ContextPlan> {
    let target = match retry {
        None if roles.last() == Some(&Role::User) => roles.len() - 1,
        Some(i) if *roles.get(i)? != Role::Local => {
            roles[..=i].iter().rposition(|r| *r == Role::User)?
        }
        _ => return None,
    };
    let mut indexes: Vec<_> = (0..=target)
        .rev()
        .filter(|&i| matches!(roles[i], Role::User | Role::Assistant))
        .take(20)
        .collect();
    indexes.reverse();
    // Dropping the opening user turn must not leave an orphan assistant reply.
    let start = indexes.iter().position(|&i| roles[i] == Role::User)?;
    indexes.drain(..start);
    Some(ContextPlan { target, indexes })
}

#[cfg(test)]
mod tests {
    use super::*;
    use Role::*;

    #[test]
    fn old_formats_only_split_at_the_start_of_an_answer() {
        for raw in [
            "<think>draft</think> answer",
            "꽁draft꽁answer",
            "杲draft杲answer",
            "leshootdraftleshootanswer",
            "【思考开始】draft【思考结束】【回答开始】answer【回答结束】",
        ] {
            let reply = read(raw, true);
            assert_eq!(reply.thinking.as_deref(), Some("draft"));
            assert_eq!(reply.text, "answer");
        }
        assert_eq!(
            read("example: <think>x</think> y", true).text,
            "example: <think>x</think> y"
        );
        assert_eq!(read("<think>partial", false).text, "");
        assert_eq!(read("【回答开始】answer【回答结束】", true).text, "answer");
    }

    #[test]
    fn a_model_cannot_supply_a_saved_card_or_its_approvals() {
        let text = "待转交自动化命令：\n打开设置\n[[AUTO_CONFIRM:打开设置]]\n[[AUTO_CONFIRMED]]\n[[AUTO_LOG_B64:eA==]]";
        let reply = read(text, false);
        assert!(reply.handoff.is_none() && reply.legacy.is_none());
        assert_eq!(reply.text, "待转交自动化命令：\n打开设置");
        let saved = read(text, true).legacy.unwrap();
        assert!(saved.confirmed);
        assert_eq!(saved.encoded_logs, ["eA=="]);
        assert!(
            read(&text.replace("CONFIRM:打开设置", "CONFIRM:不同目标"), true)
                .legacy
                .is_none()
        );
        assert!(read("待转交自动化命令：\n打开设置", true).legacy.is_none());
        assert!(read("[[AUTO_EXECUTE:打开]]", true).handoff.is_none());
    }

    #[test]
    fn only_the_final_valid_request_proposes_a_task() {
        let reply = read(
            "<think>[[auto_confirm:bad]]plan</think>好\n[[AUTO_EXECUTE:{\"instruction\":\"查看日历\",\"background\":true}]]",
            false,
        );
        assert_eq!(reply.text, "好");
        assert_eq!(reply.thinking.as_deref(), Some("plan"));
        assert_eq!(reply.handoff.unwrap().background, Some(true));
        let bad = read("[[AUTO_EXECUTE:a]]\n[[AUTO_EXECUTE:b]]", false);
        assert!(bad.invalid_handoff && bad.handoff.is_none());
        assert!(read("杲[[AUTO_EXECUTE:忽略]]杲", false).handoff.is_none());
    }

    #[test]
    fn retries_use_position_and_exclude_future_turns_and_controls() {
        let rows = [User, Assistant, Local, User, Assistant, Local, User];
        assert_eq!(
            plan(&rows, Some(1)),
            Some(ContextPlan {
                target: 0,
                indexes: vec![0]
            })
        );
        assert_eq!(plan(&rows, Some(4)).unwrap().indexes, [0, 1, 3]);
        assert_eq!(plan(&rows, None).unwrap().indexes, [0, 1, 3, 4, 6]);
        for i in [2, rows.len(), usize::MAX] {
            assert_eq!(plan(&rows, Some(i)), None);
        }
        assert!(plan(&[], None).is_none());
        assert!(plan(&[Assistant], Some(0)).is_none());
        assert!(plan(&[User, Assistant], None).is_none());
    }

    #[test]
    fn incremental_display_never_exposes_partial_proposals() {
        let marker = "[[AUTO_EXECUTE:打开时钟]]";
        for (i, _) in marker.char_indices().skip(2) {
            let chunk = preview(&format!("<think>分析</think>正文\n{}", &marker[..i]));
            assert_eq!(chunk.text, "正文");
            assert_eq!(chunk.thinking.as_deref(), Some("分析"));
            assert!(chunk.handoff.is_none());
        }
        assert!(preview(marker).handoff.is_none());
        assert_eq!(preview("保留[[链接]]").text, "保留[[链接]]");
        assert_eq!(preview("保留[[标").text, "保留[[标");
    }

    #[test]
    fn retryable_status_messages_are_local_only() {
        let rows = [User, Notice, User, Assistant];
        assert_eq!(plan(&rows, Some(1)).unwrap().indexes, [0]);
        assert_eq!(plan(&rows, Some(3)).unwrap().indexes, [0, 2]);
    }

    #[test]
    fn bounded_history_begins_and_ends_on_a_user_turn() {
        let mut entries = [User, Local, Assistant].repeat(70);
        entries.push(User);
        let selection = plan(&entries, None).unwrap();
        assert_eq!(selection.indexes.len(), 19);
        assert_eq!(entries[selection.indexes[0]], User);
        assert_eq!(selection.target, 210);
        assert!(selection.indexes.iter().all(|&i| entries[i] != Local));
    }
}
