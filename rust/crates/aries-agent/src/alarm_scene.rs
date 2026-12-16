//! Interpret clock accessibility evidence locally. The host never supplies a
//! verdict, and raw paths and check states are discarded before model turns.
use aries_core::clock::{AlarmCell, AlarmScene, Time};
use regex_lite::Regex;
use std::collections::HashMap;
use std::sync::LazyLock;

static CLOCK: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"(?:(上午|下午|早上|晚上|am|pm|a\.m\.|p\.m\.)\s*)?([0-9]{1,2}):([0-9]{2})(?:\s*(am|pm|a\.m\.|p\.m\.))?")
        .unwrap()
});
static ONCE: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"只响一次|仅响一次|仅一次|不重复|(?:^|\W)(?:once|never repeat)(?:$|\W)").unwrap()
});
static REPEATS: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"每天|工作日|周末|每周|周[一二三四五六日天]|星期[一二三四五六日天]|daily|weekdays?|weekends?|weekly").unwrap()
});

pub(super) fn repeats(label: &str) -> bool {
    REPEATS.is_match(label)
}

#[derive(Clone, Copy, Default)]
struct Period {
    am: bool,
    pm: bool,
}

impl Period {
    fn include(&mut self, label: &str) {
        match label {
            "上午" | "早上" | "am" | "a.m." => self.am = true,
            "下午" | "晚上" | "pm" | "p.m." => self.pm = true,
            _ => {}
        }
    }
}

fn times(text: &str, row: Period) -> Vec<Time> {
    let mut values = Vec::new();
    for parts in CLOCK.captures_iter(text) {
        let Some(clock) = parts.get(0) else { continue };
        let boundary = |c: char| c == ':' || c.is_ascii_digit();
        if text[..clock.start()].ends_with(boundary) || text[clock.end()..].starts_with(boundary) {
            continue;
        }
        let (Ok(hour), Ok(minute)) = (parts[2].parse::<u8>(), parts[3].parse::<u8>()) else {
            continue;
        };
        let mut period = row;
        for label in [parts.get(1), parts.get(4)].into_iter().flatten() {
            period.include(label.as_str());
        }
        let time = Time { hour, minute };
        if !time.valid() {
            continue;
        }
        if !period.am && !period.pm {
            values.push(time);
        } else if (1..=12).contains(&hour) {
            // Conflicting periods keep both candidates visible to prevent
            // duplicates. The row cannot verify either time as a saved alarm.
            if period.am {
                values.push(Time {
                    hour: hour % 12,
                    minute,
                });
            }
            if period.pm {
                values.push(Time {
                    hour: hour % 12 + 12,
                    minute,
                });
            }
        }
    }
    values
}

struct Cell {
    node: AlarmCell,
    times: Vec<Time>,
}

impl Cell {
    fn action(&self) -> bool {
        self.node.anchor && self.node.clickable && !self.node.checkable
    }
    fn tab(&self) -> bool {
        matches!(
            self.node.text.as_str(),
            "闹钟" | "闹铃" | "alarm" | "alarms"
        )
    }
    fn add(&self) -> bool {
        matches!(
            self.node.text.as_str(),
            "添加闹钟" | "新增闹钟" | "新建闹钟" | "创建闹钟" | "add alarm" | "new alarm"
        )
    }
    fn editor(&self) -> bool {
        !self.action()
            && (self.add()
                || matches!(
                    self.node.text.as_str(),
                    "编辑闹钟" | "修改闹钟" | "edit alarm"
                ))
    }
    fn add_control(&self, selected: bool) -> bool {
        let id = self.node.resource.to_ascii_lowercase().replace('_', "");
        self.action()
            && (self.add()
                || matches!(
                    id.as_str(),
                    "addalarm" | "alarmadd" | "btnaddalarm" | "addalarmbutton" | "alarmaddbutton"
                )
                || (selected && matches!(self.node.text.as_str(), "添加" | "+" | "add")))
    }

    fn matches_time(&self, target: Time) -> bool {
        self.times.contains(&target)
            && !self.node.text.contains("后响铃")
            && !self.node.text.contains("倒计时")
    }

    /// Never borrow a switch or repeat label from a different row. The only
    /// permitted scopes are the cell itself and its immediate non-root parent.
    fn verified(&self, target: Time, cells: &[Cell]) -> bool {
        let path = &self.node.path;
        if path.is_empty() {
            return false;
        }
        let scope = &path[..path.len().saturating_sub(1).max(1)];
        let mut label = String::new();
        let mut switch = None;
        for cell in cells.iter().filter(|c| c.node.path.starts_with(scope)) {
            if cell.times.iter().any(|&t| t != target) {
                return false;
            }
            if cell.node.checkable && switch.replace(cell.node.checked).is_some() {
                return false;
            }
            label.push(' ');
            label.push_str(&cell.node.text);
        }
        if repeats(&label)
            || ["已关闭", "已停用", " disabled", "倒计时", "后响铃"]
                .iter()
                .any(|s| label.contains(s))
        {
            return false;
        }
        let enabled = switch.unwrap_or_else(|| {
            ["已开启", "已启用", " enabled"]
                .iter()
                .any(|s| self.node.text.contains(s))
        });
        enabled && ONCE.is_match(&label)
    }
}

fn only<'a>(mut nodes: impl Iterator<Item = &'a Cell>) -> Option<u32> {
    let first = nodes.next()?;
    nodes.next().is_none().then_some(first.node.id)
}

pub(super) fn read(mut raw: Vec<AlarmCell>, target: Time, picker: bool) -> AlarmScene {
    let mut periods = HashMap::<Vec<u32>, Period>::new();
    for node in &mut raw {
        let text = node.text.trim().to_lowercase();
        // Accessibility text and content description may repeat the same label.
        node.text = match text.split_at_checked(text.len() / 2) {
            Some((a, b)) if b.starts_with(' ') && a.trim_end() == b.trim_start() => {
                a.trim_end().to_owned()
            }
            _ => text,
        };
        if node.path.len() > 1 {
            let mut period = Period::default();
            period.include(&node.text);
            if period.am || period.pm {
                let parent = &node.path[..node.path.len() - 1];
                periods
                    .entry(parent.to_owned())
                    .or_default()
                    .include(&node.text);
            }
        }
    }
    let cells: Vec<_> = raw
        .into_iter()
        .map(|node| {
            let row = node
                .path
                .split_last()
                .and_then(|(_, parent)| periods.get(parent))
                .copied()
                .unwrap_or_default();
            Cell {
                times: times(&node.text, row),
                node,
            }
        })
        .collect();
    if picker || cells.iter().any(Cell::editor) {
        return AlarmScene {
            editor: true,
            ..AlarmScene::default()
        };
    }
    let selected = cells
        .iter()
        .any(|c| c.tab() && (c.node.selected || !c.node.clickable));
    let add_id = only(cells.iter().filter(|c| c.add_control(selected)));
    let list = add_id.is_some() || selected;
    let tab_id = if list {
        None
    } else {
        only(cells.iter().filter(|c| c.tab() && c.action()))
    };
    let mut matching = cells.iter().filter(|c| c.matches_time(target)).peekable();
    let target_visible = list && matching.peek().is_some();
    AlarmScene {
        editor: false,
        list,
        add_id,
        tab_id,
        target_visible,
        verified: target_visible && matching.any(|c| c.verified(target, &cells)),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    const TEN: Time = Time {
        hour: 10,
        minute: 0,
    };
    fn scene(rows: Value) -> AlarmScene {
        read(serde_json::from_value(rows).unwrap(), TEN, false)
    }

    #[test]
    fn only_an_unambiguous_control_is_addressable() {
        let title = json!({"text":"闹钟"});
        let add = json!({"id":7,"text":"添加闹钟","clickable":true,"anchor":true});
        assert_eq!(scene(json!([title, add])).add_id, Some(7));
        assert!(
            scene(json!([{"text":"添加闹钟"},{"text":"保存","clickable":true,"anchor":true}]))
                .editor
        );
        assert!(scene(json!([title,add,{"id":8,"resource":"btn_add_alarm","clickable":true,"anchor":true}])).add_id.is_none());
        assert_eq!(
            scene(json!([{"text":"闹钟","clickable":true,"anchor":true,"id":5}])).tab_id,
            Some(5)
        );
        assert!(!scene(json!([{"text":"+","clickable":true,"anchor":true}])).list);
        assert!(
            read(
                serde_json::from_value(json!([title, add])).unwrap(),
                TEN,
                true
            )
            .editor
        );
    }

    #[test]
    fn only_an_enabled_one_off_row_verifies_a_save() {
        let title = json!({"text":"闹钟"});
        let time = json!({"text":"上午 10:00","path":[2,0,0]});
        let once = json!({"text":"只响一次","path":[2,0,1]});
        let toggle = json!({"text":"开关","path":[2,0,2],"checkable":true,"checked":true});
        let off = json!({"text":"开关","path":[2,0,2],"checkable":true,"checked":false});
        assert!(scene(json!([title, time, once, toggle])).verified);
        assert!(!scene(json!([title, time, once, off])).verified);
        assert!(!scene(json!([title, time, once, toggle, off])).verified);
        assert!(
            !scene(json!([title,time,once,{"path":[2,1,0],"checkable":true,"checked":true}]))
                .verified
        );
        assert!(!scene(json!([title,time,toggle,{"path":[2,0,4],"text":"每周五"}])).verified);
        for conflict in ["每天", "11:00", "已停用", "weekends"] {
            let other = json!({"text":conflict,"path":[2,0,4]});
            assert!(!scene(json!([title, time, once, toggle, other])).verified);
            assert!(
                !scene(json!([title,{"text":"10:00 只响一次 已启用","path":[2,0,0]},other]))
                    .verified
            );
        }
        assert!(!scene(json!([title,{"text":"10:00 只响一次","path":[2]}])).verified);
        assert!(!scene(json!([title,{"text":"10:00 只响一次 已启用"}])).verified);
    }

    #[test]
    fn merge_repeated_text_and_description_only_when_identical() {
        assert_eq!(
            scene(json!([{"text":"Add alarm  Add alarm","id":8,"anchor":true,"clickable":true}]))
                .add_id,
            Some(8)
        );
        assert!(scene(json!([{"text":"闹钟 闹钟"}])).list);
        assert!(!scene(json!([{"text":"闹钟 关闭闹钟"}])).list);
    }

    #[test]
    fn period_belongs_only_to_the_sibling_alarm() {
        let title = json!({"text":"闹钟"});
        let time = json!({"text":"10:00","path":[2,0,0]});
        let once = json!({"text":"只响一次","path":[2,0,1],"checkable":true,"checked":true});
        let evening = Time {
            hour: 22,
            minute: 0,
        };
        for label in ["下午", "PM", "p.m."] {
            let pm = json!({"text":label,"path":[2,0,2]});
            let rows = json!([title, time, pm, once]);
            assert!(!scene(rows.clone()).target_visible, "{label}");
            assert!(read(serde_json::from_value(rows).unwrap(), evening, false).verified);
            let am = json!({"text":"上午","path":[2,0,3]});
            let conflict = scene(json!([title, time, am, pm, once]));
            assert!(conflict.target_visible && !conflict.verified);
            let explicit = json!({"text":"上午10:00","path":[2,0,0]});
            assert!(!scene(json!([title, explicit, pm, once])).verified);
        }
        assert!(scene(json!([title, time, {"text":"下午","path":[2,1,2]},once])).verified);
    }

    #[test]
    fn compact_labels_must_match_a_real_clock_and_period() {
        let check = |text: &str| {
            scene(
                json!([{"text":"Alarms"},{"text":text,"path":[2],"checkable":true,"checked":true}]),
            )
            .verified
        };
        for label in ["10:00 AM 不重复", "10:00 once", "上午10:00 仅一次"] {
            assert!(check(label), "{label}");
        }
        for label in [
            "10:00 PM 不重复",
            "上午10:00 PM 不重复",
            "10:00:59 不重复",
            "110:00 不重复",
            "10:000 once",
            "10:00 后响铃 不重复",
            "倒计时 10:00 不重复",
            "10:00 once daily",
            "10:00 11:00 不重复",
            "10:00",
        ] {
            assert!(!check(label), "{label}");
        }
        assert_eq!(
            times("12:00 am 12:00 pm", Period::default()),
            [
                Time { hour: 0, minute: 0 },
                Time {
                    hour: 12,
                    minute: 0
                }
            ]
        );
        assert!(times("24:00 10:60 13:15 pm", Period::default()).is_empty());
    }
}
