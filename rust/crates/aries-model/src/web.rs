//! A bounded projection of untrusted web data. Neither HTML nor provider
//! envelopes are ever interpreted as assistant messages or tool calls.
use serde_json::{Value, json};
use std::collections::HashSet;

fn bounded(text: &str, limit: usize) -> String {
    text.trim()
        .chars()
        .filter(|c| !c.is_control() || c.is_whitespace())
        .take(limit)
        .collect()
}

fn entity(name: &str) -> Option<char> {
    Some(match name {
        "amp" => '&',
        "lt" => '<',
        "gt" => '>',
        "quot" => '"',
        "apos" => '\'',
        "nbsp" => ' ',
        "hellip" => '…',
        "mdash" => '—',
        "ndash" => '–',
        _ => {
            let code = name.strip_prefix('#')?;
            let n = if let Some(hex) = code.strip_prefix(['x', 'X']) {
                u32::from_str_radix(hex, 16).ok()?
            } else {
                code.parse().ok()?
            };
            char::from_u32(n).filter(|c| !c.is_control())?
        }
    })
}

fn visible_html(text: &str) -> String {
    let mut input = text;
    let mut out = String::new();
    let lower = text.to_ascii_lowercase();
    while !input.is_empty() {
        if let Some(comment) = input.strip_prefix("<!--") {
            let Some((_, tail)) = comment.split_once("-->") else {
                break;
            };
            input = tail;
            continue;
        }
        if let Some(tag) = input.strip_prefix('<') {
            let mut quote = None;
            let end = tag.char_indices().find_map(|(i, c)| {
                if quote == Some(c) {
                    quote = None;
                } else if quote.is_none() {
                    if c == '>' {
                        return Some(i);
                    }
                    if matches!(c, '\'' | '"') {
                        quote = Some(c);
                    }
                }
                None
            });
            let Some(end) = end else {
                break;
            };
            let name = tag[..end]
                .split_ascii_whitespace()
                .next()
                .unwrap_or("")
                .trim_end_matches('/')
                .to_ascii_lowercase();
            input = &tag[end + 1..];
            if matches!(
                name.as_str(),
                "script" | "style" | "svg" | "template" | "noscript" | "iframe"
            ) {
                let start = text.len() - input.len();
                let closing = format!("</{name}");
                let Some(relative) = lower[start..].match_indices(&closing).find_map(|(i, _)| {
                    let rest = &lower[start + i + closing.len()..];
                    rest.as_bytes()
                        .first()
                        .is_some_and(|c| c.is_ascii_whitespace() || matches!(*c, b'>' | b'/'))
                        .then_some(i)
                }) else {
                    break;
                };
                input = &input[relative..];
            } else if matches!(
                name.trim_start_matches('/'),
                "p" | "div"
                    | "br"
                    | "li"
                    | "tr"
                    | "td"
                    | "h1"
                    | "h2"
                    | "h3"
                    | "title"
                    | "section"
                    | "article"
            ) {
                out.push(' ');
            }
            continue;
        }
        let next = input.find('<').unwrap_or(input.len());
        {
            let mut body = &input[..next];
            while let Some((prefix, tail)) = body.split_once('&') {
                out.push_str(prefix);
                let semi = tail.as_bytes().iter().take(12).position(|&c| c == b';');
                if let Some(end) = semi
                    && let Some(ch) = entity(&tail[..end])
                {
                    out.push(ch);
                    body = &tail[end + 1..];
                } else {
                    out.push('&');
                    body = tail;
                }
            }
            out.push_str(body);
        }
        input = &input[next..];
    }
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

pub fn page(text: &str, html: bool) -> Option<Value> {
    if text.len() > 2_097_152 {
        return None;
    }
    let body = if html {
        visible_html(text)
    } else {
        text.into()
    };
    let excerpt = bounded(&body, 8192);
    if excerpt.is_empty() {
        return None;
    }
    Some(json!({"text":excerpt,"truncated":body.trim().chars().nth(8192).is_some()}))
}

fn source(entry: &Value) -> Option<Value> {
    let url = entry["url"].as_str().or_else(|| entry["link"].as_str())?;
    if url.len() > 2048
        || !(url.starts_with("https://") || url.starts_with("http://"))
        || url.chars().any(char::is_whitespace)
    {
        return None;
    }
    Some(
        json!({"url":url, "title": bounded(entry["title"].as_str().unwrap_or_default(),150),
      "snippet":bounded(entry["content"].as_str().or_else(||entry["snippet"].as_str()).unwrap_or_default(),650)}),
    )
}

pub fn search(raw: &str) -> Option<Value> {
    let body: Value = serde_json::from_str(raw).ok()?;
    if !body["error"].is_null() {
        return None;
    }
    let mut refs = Vec::new();
    let mut urls = HashSet::new();
    let mut answer = String::new();
    let mut include = |rows: &Value| {
        for row in rows.as_array().into_iter().flatten() {
            if refs.len() >= 6 {
                break;
            }
            if let Some(entry) = source(row)
                && urls.insert(entry["url"].as_str().unwrap_or_default().to_owned())
            {
                refs.push(entry);
            }
        }
    };
    if let Some(output) = body["output"].as_array() {
        if body["status"] != "completed"
            || !output
                .iter()
                .any(|item| item["type"] == "web_search_call" && item["status"] == "completed")
        {
            return None;
        }
        for item in output {
            if item["type"] == "web_search_call" {
                include(&item["action"]["sources"]);
            }
            if item["type"] == "message" {
                for part in item["content"]
                    .as_array()
                    .into_iter()
                    .flatten()
                    .filter(|v| v["type"] == "output_text")
                {
                    include(&part["annotations"]);
                    answer.push_str(part["text"].as_str().unwrap_or_default());
                }
            }
        }
    } else if body["search_result"].is_array() {
        include(&body["search_result"]);
    } else {
        let message = &body["choices"][0]["message"];
        include(&body["search_info"]["search_results"]);
        include(&message["search_info"]["search_results"]);
        include(&message["annotations"]);
        answer.push_str(message["content"].as_str().unwrap_or_default());
    }
    if refs.is_empty() {
        return None;
    }
    Some(json!({"sources":refs,"excerpt":bounded(&answer,2800)}))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pages_only_expose_bounded_visible_text() {
        let html = "<!doctype html><title>天气</title><script>alert('x')</script><style>secret</style><!-- x --><p title='1 > 2'>今&#22825; &amp; 明天&nbsp;晴</p>";
        assert_eq!(page(html, true).unwrap()["text"], "天气 今天 & 明天 晴");
        assert_eq!(page(&"草".repeat(12000), false).unwrap()["truncated"], true);
        assert!(page("<script>no text</script>", true).is_none());
        let hidden = "<script>let t = '</scriptX>'; hidden</SCRIPT ><p>可见</p>";
        assert_eq!(page(hidden, true).unwrap()["text"], "可见");
        assert_eq!(page("a < b", false).unwrap()["text"], "a < b");
    }

    #[test]
    fn only_explicit_search_evidence_with_sources_is_returned() {
        let entry = json!({"title":"来源","url":"https://example.org","authorization":"private"});
        for v in [
            json!({"search_result":[{"title":"来源","link":"https://example.org","content":"摘要"}]}),
            json!({"search_info":{"search_results":[entry.clone(),entry.clone()]}}),
            json!({"status":"completed","output":[{"type":"web_search_call","status":"completed","action":{"sources":[entry]}}]}),
        ] {
            let evidence = search(&v.to_string()).unwrap();
            assert_eq!(evidence["sources"].as_array().unwrap().len(), 1);
            assert!(!evidence.to_string().contains("private"));
        }
        assert!(search(r#"{"choices":[{"message":{"content":"no web evidence"}}]}"#).is_none());
        assert!(search(r#"{"search_result":[{"url":"file:///tmp/private"}]}"#).is_none());
    }
}
