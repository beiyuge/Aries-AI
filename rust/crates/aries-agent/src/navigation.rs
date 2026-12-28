//! One bound list per search. The model chooses a goal, not each attempt.
//! Dispatch receipts never prove a row is visible, nor does the whole-screen hash.
use aries_core::TaskMessage;
use aries_core::gesture::{Scroll, Swipe, point};
use aries_core::list::{ListInfo, ListItem, ListPlan};
use aries_core::{Action, Observation};
use std::collections::HashSet;
use std::hash::{DefaultHasher, Hash, Hasher};

const PAGE_LIMIT: usize = 12;
const SETTLE_MS: [u64; 3] = [150, 300, 550];
// AbsListView may emit a sequence of intermediate ranges during smoothScrollToPosition.
const POSITION_MS: [u64; 8] = [120, 180, 220, 300, 400, 550, 700, 1000];

#[derive(Debug, PartialEq, Eq, Clone)]
enum Target {
    Row(u32, Option<u32>),
    Text(String, Scroll),
    Page(Scroll),
}

fn number(a: &Action, name: &str) -> Result<Option<u32>, &'static str> {
    a.fields
        .get(name)
        .map(|v| {
            v.trim()
                .parse::<u32>()
                .ok()
                .filter(|n| (1..=i32::MAX as u32).contains(n))
                .ok_or("列表编号、行号和列号必须是从 1 开始的整数")
        })
        .transpose()
}

#[derive(Clone, PartialEq, Eq)]
pub(super) struct Destination {
    key: String,
    package: String,
    target: Target,
}

pub(super) struct Navigation {
    pub(super) destination: Destination,
    pub(super) standalone: bool,
    last: Option<ListPlan>,
    before: Vec<ListItem>,
    range: Option<(u32, u32)>,
    seen: HashSet<u64>,
    checks: usize,
    verify_only: bool,
}

pub(super) enum Drive {
    Send(ListPlan),
    ReadAgain(u64),
    // Only the model consumes the receipt. The host receives the structured result.
    Reached(TaskMessage, String),
    Stop(TaskMessage),
}

fn viewport(items: &[ListItem]) -> u64 {
    let mut h = DefaultHasher::new();
    items.hash(&mut h);
    h.finish()
}

fn moved(before: &[ListItem], old: Option<(u32, u32)>, list: &ListInfo, direction: Scroll) -> bool {
    let forward = |old: i32, new: i32| match direction {
        Scroll::Down => new > old,
        Scroll::Up => new < old,
    };
    if let (Some(a), Some(b)) = (old, list.range())
        && a != b
    {
        return match direction {
            Scroll::Down => b.0 > a.0 || (b.0 == a.0 && b.1 > a.1),
            Scroll::Up => b.0 < a.0 || (b.0 == a.0 && b.1 < a.1),
        };
    }
    // A shared row or unique label must have moved in the expected direction.
    // For disjoint, unnumbered pages compare the item labels, never other widgets.
    let mut shared = false;
    for item in before {
        let same = |other: &&ListItem| {
            if item.row > 0 {
                item.row == other.row && item.column == other.column
            } else {
                !item.label.is_empty() && item.label == other.label
            }
        };
        let Some(new_top) = list.visible.iter().filter(same).map(|v| v.top).min() else {
            continue;
        };
        shared = true;
        if item.row == 0
            && (before.iter().filter(same).count() != 1
                || list.visible.iter().filter(same).count() != 1)
        {
            continue;
        }
        // Children inherit the same row. Compare each row's leading edge on
        // both frames, never a subtitle's offset against its parent's top.
        let old_top = before
            .iter()
            .filter(same)
            .map(|v| v.top)
            .min()
            .unwrap_or(item.top);
        if new_top.abs_diff(old_top) > 1 && forward(new_top, old_top) {
            return true;
        }
    }
    !shared
        && old.is_none()
        && list.range().is_none()
        && before.iter().filter(|v| !v.label.is_empty()).count() >= 2
        && list.visible.iter().filter(|v| !v.label.is_empty()).count() >= 2
}

impl Navigation {
    pub(super) fn new(a: &Action, o: &Observation, standalone: bool) -> Result<Self, &'static str> {
        if a.fields.keys().any(|k| {
            !matches!(
                k.as_str(),
                "list"
                    | "position"
                    | "row"
                    | "column"
                    | "text"
                    | "direction"
                    | "desc"
                    | "description"
            )
        }) {
            return Err("列表定位不接受坐标或其他选择器，请用 list 和 position 或 text");
        }
        let id = match number(a, "list")? {
            Some(n) => n,
            None if o.lists.len() == 1 => 1,
            _ => return Err("页面有多个列表，请根据位置和内容明确指定 list 编号"),
        };
        let list = o
            .lists
            .get((id - 1) as usize)
            .filter(|v| !v.key.is_empty())
            .ok_or("当前画面没有该列表编号")?;
        let row = match (number(a, "position")?, number(a, "row")?) {
            (Some(_), Some(_)) => return Err("position 和 row 只能提供一个"),
            (r, c) => r.or(c),
        };
        let column = number(a, "column")?;
        let direction = match a.fields.get("direction").map(String::as_str) {
            Some("down") => Some(Scroll::Down),
            Some("up") => Some(Scroll::Up),
            None => None,
            _ => return Err("列表方向只能是 up 或 down"),
        };
        let target = match (row, column, a.fields.get("text"), direction) {
            (Some(r), col, None, None) => {
                if (list.rows > 0 && r > list.rows)
                    || (list.columns > 0 && col.is_some_and(|c| c > list.columns))
                {
                    return Err("指定的行或列超出了当前列表范围");
                }
                Target::Row(r, col)
            }
            (None, None, Some(t), d) if !t.trim().is_empty() && t.trim().chars().count() <= 80 => {
                Target::Text(t.trim().to_string(), d.unwrap_or(Scroll::Down))
            }
            (None, None, None, Some(d)) if a.name == "scroll" => Target::Page(d),
            _ => {
                return Err(
                    "ScrollTo 需要 position（可加 column）或完整 text（可加 direction），翻页用 Scroll(direction=down 或 up)",
                );
            }
        };
        Ok(Self::bind(o, list, target, standalone))
    }

    fn bind(o: &Observation, list: &ListInfo, target: Target, standalone: bool) -> Self {
        Self {
            destination: Destination {
                key: list.key.clone(),
                package: o.package.clone(),
                target,
            },
            standalone,
            last: None,
            before: Vec::new(),
            range: None,
            seen: HashSet::new(),
            checks: 0,
            verify_only: false,
        }
    }

    // A page request is relative to the new viewport. Only an absolute destination
    // can be a redundant command once we have positively verified movement.
    pub(super) fn absolute_destination(self) -> Option<Destination> {
        (!matches!(self.destination.target, Target::Page(_))).then_some(self.destination)
    }

    /// If an explicit stroke has no receipt, use the innermost list beneath
    /// its actual start point for evidence. This path must never send input.
    pub(super) fn watch_swipe(a: &Action, o: &Observation, standalone: bool) -> Option<Self> {
        let direction = Swipe::plan(a, o.width, o.height).ok()?.scroll?;
        let (x, y) = point(a.field("start"))?;
        let (idx, list) = o
            .lists
            .iter()
            .enumerate()
            .filter(|(_, list)| {
                let [l, t, r, b] = list.bounds;
                !list.key.is_empty()
                    && (l as f32..r as f32).contains(&x)
                    && (t as f32..b as f32).contains(&y)
            })
            .min_by_key(|(_, list)| {
                let [l, t, r, b] = list.bounds;
                (r - l) as u64 * (b - t) as u64
            })?;
        let mut nav = Self::bind(o, list, Target::Page(direction), standalone);
        nav.last = Some(ListPlan {
            id: idx as u32 + 1,
            key: list.key.clone(),
            direction: Some(direction),
            position: None,
            column: None,
        });
        nav.before.clone_from(&list.visible);
        nav.range = list.range();
        nav.verify_only = true;
        Some(nav)
    }

    pub(super) fn verify_only(&mut self) {
        self.verify_only = true;
    }

    fn settle(&mut self, why: TaskMessage) -> Drive {
        let delays: &[u64] = if self.last.as_ref().is_some_and(|p| p.position.is_some()) {
            &POSITION_MS
        } else {
            &SETTLE_MS
        };
        let Some(&delay) = delays.get(self.checks) else {
            return Drive::Stop(why);
        };
        self.checks += 1;
        Drive::ReadAgain(delay)
    }

    pub(super) fn next(&mut self, o: &Observation) -> Drive {
        let dest = &self.destination;
        if o.package != dest.package || o.host || o.protected {
            return Drive::Stop(TaskMessage::ListWindowChanged);
        }
        let mut matches = o
            .lists
            .iter()
            .enumerate()
            .filter(|(_, l)| l.key == dest.key);
        let Some((index, list)) = matches.next() else {
            return self.settle(TaskMessage::ListLost);
        };
        if matches.next().is_some() {
            return Drive::Stop(TaskMessage::ListAmbiguous);
        }
        let id = index as u32 + 1;
        let range = list.range();
        match &dest.target {
            Target::Row(row, col) => {
                if list
                    .visible
                    .iter()
                    .any(|v| v.row == *row && col.is_none_or(|c| v.column == c))
                {
                    let column = col.map_or_else(String::new, |n| format!("第{n}列"));
                    return Drive::Reached(
                        TaskMessage::ListRow {
                            list: id,
                            row: *row,
                            column: *col,
                        },
                        format!("列表 {id} 第{row}行{column}已可见"),
                    );
                }
            }
            Target::Text(text, _) if list.visible.iter().any(|v| v.label.trim() == text) => {
                return Drive::Reached(
                    TaskMessage::ListText { list: id },
                    format!("列表 {id} 中的目标文字已可见"),
                );
            }
            _ => {}
        }
        if let Some(last) = &self.last {
            if let Some(direction) = last.direction {
                if !moved(&self.before, self.range, list, direction) {
                    return self.settle(TaskMessage::ListUnmoved);
                }
                if matches!(dest.target, Target::Page(_)) {
                    return Drive::Reached(
                        TaskMessage::ListScrolled { list: id },
                        format!("列表 {id} 已按指定方向滚动"),
                    );
                }
            } else {
                // A native position request owns the complete scroll animation.
                // Never add a page command to an in-flight or unverified jump.
                return self.settle(TaskMessage::ListUnverified);
            }
        }
        if self.verify_only {
            return self.settle(TaskMessage::ListUnknown);
        }
        if self.seen.len() >= PAGE_LIMIT {
            return Drive::Stop(TaskMessage::ListLimit);
        }
        let mut plan = ListPlan {
            id,
            key: dest.key.clone(),
            position: None,
            column: None,
            direction: None,
        };
        match &dest.target {
            Target::Row(r, col) if list.can_position && self.last.is_none() => {
                plan.position = Some(*r);
                plan.column = *col;
            }
            Target::Row(r, _) => {
                plan.direction = Some(match range {
                    Some((lo, _)) if *r < lo => Scroll::Up,
                    Some((_, hi)) if *r > hi => Scroll::Down,
                    Some(_) => return self.settle(TaskMessage::ListCellMissing),
                    None => {
                        return Drive::Stop(TaskMessage::ListNoRows);
                    }
                });
            }
            Target::Page(d) | Target::Text(_, d) => plan.direction = Some(*d),
        }
        if let Some(d) = plan.direction {
            if self
                .last
                .as_ref()
                .and_then(|p| p.direction)
                .is_some_and(|prev| prev != d)
            {
                return self.settle(TaskMessage::ListOvershot);
            }
            if !(if d == Scroll::Down {
                list.down
            } else {
                list.up
            }) {
                return Drive::Stop(TaskMessage::ListBoundary);
            }
        }
        if !self.seen.insert(viewport(&list.visible)) {
            return Drive::Stop(TaskMessage::ListRepeated);
        }
        self.before.clone_from(&list.visible);
        self.range = range;
        self.last = Some(plan.clone());
        self.checks = 0;
        Drive::Send(plan)
    }
}
