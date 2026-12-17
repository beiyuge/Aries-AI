//! Per-generation MNN token filter. Only the unfinished tag, counters and
//! bounded tail cross between callbacks. No session handle or global buffer.
use serde::{Deserialize, Serialize};

#[derive(Serialize, Deserialize, Default)]
pub struct Decoder {
    thinking: bool,
    partial: String,
    tail: String,
    count: usize,
    previous: String,
    streak: usize,
}

#[derive(Serialize, Debug)]
pub struct Delta {
    state: String,
    reasoning: String,
    content: String,
    limited: bool,
}

impl Decoder {
    pub fn restore(raw: &str) -> Option<Self> {
        if raw.is_empty() {
            return Some(Self::default());
        }
        serde_json::from_str(raw).ok()
    }

    fn guard(&mut self, chunk: &str) -> bool {
        if chunk.is_empty() {
            return false;
        }
        self.streak = if self.previous == chunk {
            self.streak + 1
        } else {
            0
        };
        self.previous = chunk.chars().take(128).collect();
        self.count += chunk.chars().count();
        self.tail.push_str(chunk);
        let suffix: Vec<_> = self.tail.chars().rev().take(256).collect();
        self.tail = suffix.iter().rev().collect();
        if self.streak >= 22 || self.count >= 3600 {
            return true;
        }
        suffix.len() >= 96
            && [12, 16, 20, 24, 32, 40, 48, 64].into_iter().any(|n| {
                suffix.len() >= 4 * n && suffix[..n * 4].chunks_exact(n).all(|v| v == &suffix[..n])
            })
    }

    pub fn push(mut self, fragment: &str, elapsed: u64, finish: bool) -> Option<Delta> {
        let chunk: String = fragment
            .chars()
            .take(3600usize.saturating_sub(self.count))
            .collect();
        let limited = elapsed > 75_000 || self.guard(&chunk);
        let mut reasoning = String::new();
        let mut content = String::new();
        let mut buffer = std::mem::take(&mut self.partial);
        buffer.push_str(&chunk);
        let mut text = buffer.as_str();
        while !text.is_empty() {
            let (marker, channel) = if self.thinking {
                ("</think>", &mut reasoning)
            } else {
                ("<think>", &mut content)
            };
            if let Some((head, tail)) = text.split_once(marker) {
                channel.push_str(head);
                self.thinking = !self.thinking;
                text = tail;
                continue;
            }
            let keep = if finish || limited {
                0
            } else {
                (1..marker.len())
                    .rev()
                    .find(|&n| text.ends_with(&marker[..n]))
                    .unwrap_or(0)
            };
            let (head, tail) = text.split_at(text.len() - keep);
            channel.push_str(head);
            self.partial = tail.into();
            break;
        }
        let state = if finish || limited {
            String::new()
        } else {
            serde_json::to_string(&self).ok()?
        };
        Some(Delta {
            state,
            reasoning,
            content,
            limited,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn boundaries_and_unclosed_thinking_never_leak_into_actions() {
        let input = "前<think>中文🍵</think>正文<think>未结束";
        for (index, _) in input.char_indices() {
            let mut state = String::new();
            let mut body = String::new();
            let mut thought = String::new();
            for part in [&input[..index], &input[index..]] {
                let delta = Decoder::restore(&state)
                    .unwrap()
                    .push(part, 5, false)
                    .unwrap();
                body += &delta.content;
                thought += &delta.reasoning;
                state = delta.state;
            }
            let end = Decoder::restore(&state)
                .unwrap()
                .push("", 10, true)
                .unwrap();
            assert_eq!(body + &end.content, "前正文");
            assert_eq!(thought + &end.reasoning, "中文🍵未结束");
            assert!(end.state.is_empty());
        }
    }

    #[test]
    fn bounded_state_detects_both_token_and_suffix_repetition() {
        let mut state = String::new();
        for i in 0..23 {
            let next = Decoder::restore(&state)
                .unwrap()
                .push("哈", 1, false)
                .unwrap();
            assert_eq!(next.limited, i == 22);
            state = next.state;
        }
        assert!(
            Decoder::default()
                .push(&"abcdefghijklmnopqrstuvwx".repeat(4), 0, false)
                .unwrap()
                .limited
        );
        assert!(
            Decoder::default()
                .push("ok", 75_001, false)
                .unwrap()
                .limited
        );
        let long = Decoder::default()
            .push(&"🍣".repeat(9000), 0, false)
            .unwrap();
        assert_eq!(long.content.chars().count(), 3600);
        assert!(long.limited);
        let partial = Decoder::default().push("x <thi", 0, false).unwrap();
        assert_eq!(partial.content, "x ");
        assert_eq!(
            Decoder::restore(&partial.state)
                .unwrap()
                .push("", 0, true)
                .unwrap()
                .content,
            "<thi"
        );
    }
}
