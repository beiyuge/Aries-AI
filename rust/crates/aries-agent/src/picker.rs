//! Interpret the visible geometry of a time editor. Node indexes only live in
//! this snapshot. Android retains the bindings and revalidates before input.
use regex_lite::Regex;
use serde::{Deserialize, Serialize};
use std::sync::LazyLock;

#[derive(Deserialize, Copy, Clone)]
struct Bounds(i32, i32, i32, i32);
impl Bounds {
    fn x(self) -> i32 {
        self.0.midpoint(self.2)
    }
    fn y(self) -> i32 {
        self.1.midpoint(self.3)
    }
    fn intersects(self, b: Self) -> bool {
        self.0 < b.2 && self.2 > b.0 && self.1 < b.3 && self.3 > b.1
    }
    fn contains(self, x: i32, y: i32) -> bool {
        (self.0..self.2).contains(&x) && (self.1..self.3).contains(&y)
    }
}

/// Click and scroll values are opaque host capabilities. We can only return
/// one supplied by that very node. Page scrolls are never used on row lists.
#[derive(Default, Deserialize)]
#[serde(default, rename_all = "camelCase")]
struct Traits {
    native: bool,
    list: bool,
    button: bool,
    scrollable: bool,
    editor: bool,
    selected: bool,
    children: u32,
    click: Option<i32>,
    forward: Option<i32>,
    backward: Option<i32>,
}

#[derive(Deserialize)]
struct Node {
    path: Vec<u32>,
    bounds: Bounds,
    labels: Vec<String>,
    resource: String,
    #[serde(flatten)]
    traits: Traits,
}
#[derive(Deserialize)]
pub struct Snapshot {
    display: Bounds,
    cells: Vec<Node>,
}

#[derive(Serialize, Debug, PartialEq)]
struct Input {
    index: usize,
    action: Option<i32>,
    drag: Option<[i32; 3]>,
}
#[derive(Serialize, Debug)]
struct Column {
    index: usize,
    value: u8,
    forward: Option<Input>,
    backward: Option<Input>,
}
#[derive(Serialize, Debug)]
pub struct Layout {
    adding: bool,
    hour: Column,
    minute: Column,
    period: Option<Column>,
    save: Option<Input>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Part {
    Hour,
    Minute,
    Period,
}

static ID: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r"^(?:picker|numberpicker|time)?(hour|minute|ampm|period)s?(?:picker|wheel|spinner)?$",
    )
    .unwrap()
});
static NUMBER: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^(?:(?:小时|时|分钟|分)\s*)?([0-9]{1,2})(?:\s*(?:小时|时|分钟|分))?$").unwrap()
});
const NEW: &[&str] = &[
    "添加闹钟",
    "新增闹钟",
    "新建闹钟",
    "创建闹钟",
    "add alarm",
    "new alarm",
];
const EDIT: &[&str] = &[
    "编辑闹钟",
    "修改闹钟",
    "设置闹钟",
    "edit alarm",
    "set alarm",
];
const SAVE: &[&str] = &[
    "确定",
    "保存",
    "完成",
    "确认",
    "保存闹钟",
    "save",
    "done",
    "ok",
];
const SAVE_ID: &[&str] = &[
    "save",
    "savealarm",
    "actionsave",
    "buttonsave",
    "btnsave",
    "actiondone",
    "btnconfirm",
];
const ONCE: &[&str] = &[
    "只响一次",
    "仅响一次",
    "仅一次",
    "不重复",
    "once",
    "ring once",
    "never repeat",
];

fn single<T>(mut iter: impl Iterator<Item = T>) -> Option<T> {
    let first = iter.next()?;
    iter.next().is_none().then_some(first)
}
/// Missing evidence permits a fallback. Conflicting evidence rejects the snapshot.
fn consistent<T: Copy + Eq>(mut iter: impl Iterator<Item = T>) -> Option<Option<T>> {
    let first = iter.next();
    iter.all(|v| Some(v) == first).then_some(first)
}
fn period(label: &str) -> Option<u8> {
    match label {
        "上午" | "am" | "a.m." => Some(0),
        "下午" | "pm" | "p.m." => Some(1),
        _ => None,
    }
}
fn number(label: &str) -> Option<u8> {
    NUMBER.captures(label)?[1].parse().ok()
}
impl Node {
    fn has(&self, labels: &[&str]) -> bool {
        self.labels.iter().any(|l| labels.contains(&l.as_str()))
    }
    fn is_save(&self) -> bool {
        if self.labels.is_empty() {
            SAVE_ID.contains(&self.resource.as_str())
        } else {
            self.labels.iter().all(|l| SAVE.contains(&l.as_str()))
        }
    }
}
struct Cell {
    index: usize,
    node: Node,
    part: Option<Part>,
    wheel: bool,
    rows: bool,
    number: Option<u8>,
    period: Option<u8>,
}
impl Cell {
    fn new(index: usize, node: Node) -> Option<Self> {
        let kind = ID.captures(&node.resource).map(|m| match &m[1] {
            "hour" => Part::Hour,
            "minute" => Part::Minute,
            _ => Part::Period,
        });
        let parts = kind.into_iter().chain(node.labels.iter().filter_map(|s| {
            Some(match s.as_str() {
                "时" | "小时" | "hour" | "hours" => Part::Hour,
                "分" | "分钟" | "minute" | "minutes" => Part::Minute,
                l if l.contains('时') && number(l).is_some() => Part::Hour,
                l if l.contains('分') && number(l).is_some() => Part::Minute,
                l if period(l).is_some() => Part::Period,
                _ => return None,
            })
        }));
        let part = consistent(parts)?;
        let number = consistent(node.labels.iter().filter_map(|l| number(l)))?;
        let period = consistent(node.labels.iter().filter_map(|l| period(l)))?;
        let t = &node.traits;
        let wheel = t.native
            || !t.editor
                && (kind.is_some() && t.children > 0
                    || t.scrollable && (part.is_some() || number.is_some()));
        // A resource name or state description identifies the column,
        // but says nothing about the distance of a generic scroll action.
        let rows = t.scrollable && t.children >= 2 && (!t.native || t.list);
        Some(Self {
            index,
            node,
            part,
            wheel,
            rows,
            number,
            period,
        })
    }
    fn rect(&self) -> Bounds {
        self.node.bounds
    }
    fn inside(&self, parent: &Self) -> bool {
        self.node.path.len() > parent.node.path.len()
            && self.node.path.starts_with(&parent.node.path)
            && self.rect().intersects(parent.rect())
    }
    fn value(&self, part: Part) -> Option<u8> {
        if part == Part::Period {
            self.period
        } else {
            self.number
        }
    }
    fn bind(&self, capability: Option<i32>) -> Option<Input> {
        Some(Input {
            index: self.index,
            action: Some(capability?),
            drag: None,
        })
    }
    fn click(&self) -> Option<Input> {
        self.bind(self.node.traits.click)
    }
    fn is_wheel(&self, cells: &[Cell]) -> bool {
        if self.wheel {
            return true;
        }
        if !self.rows {
            return false;
        }
        let mut count = 0;
        let mut periods = vec![];
        for c in cells.iter().filter(|c| c.inside(self)) {
            if c.wheel || c.rows {
                return false;
            }
            count += usize::from(c.number.is_some());
            periods.extend(c.period);
        }
        (3..=7).contains(&count) || matches!(periods.as_slice(), [0, 1] | [1, 0])
    }
}

struct Wheel<'a> {
    node: &'a Cell,
    values: Vec<&'a Cell>,
    part: Part,
    value: u8,
    display: Bounds,
    twelve: bool,
}
impl Wheel<'_> {
    fn middle(&self) -> Option<&Cell> {
        single(
            self.values
                .iter()
                .copied()
                .filter(|row| (row.rect().1..row.rect().3).contains(&self.node.rect().y())),
        )
        .filter(|row| row.value(self.part) == Some(self.value))
    }
    fn nearest(&self, down: bool) -> Option<&Cell> {
        let center = self.node.rect().y();
        let candidates = self.values.iter().copied().filter(|row| {
            if down {
                row.rect().1 > center
            } else {
                row.rect().3 <= center
            }
        });
        let distance = candidates
            .clone()
            .map(|row| row.rect().y().abs_diff(center))
            .min()?;
        single(candidates.filter(|row| row.rect().y().abs_diff(center) == distance))
    }
    fn adjacent(&self, forward: bool) -> Option<Input> {
        let step = if forward { 1 } else { -1 };
        let next = self.nearest(forward)?;
        let expected = match self.part {
            Part::Hour if self.twelve => (i32::from(self.value) - 1 + step).rem_euclid(12) + 1,
            Part::Hour => (i32::from(self.value) + step).rem_euclid(24),
            Part::Minute => (i32::from(self.value) + step).rem_euclid(60),
            Part::Period => i32::from(self.value) + step,
        };
        if i32::from(next.value(self.part)?) != expected {
            return None;
        }
        if let Some(input) = next.click() {
            return Some(input);
        }
        // Touch-only wheels must expose an unambiguous adjacent row. Do not
        // extrapolate a gesture from screen dimensions or scroll the whole list.
        let middle = self.middle()?;
        let x = self.node.rect().x();
        let from = next.rect().y();
        let to = middle.rect().y();
        for row in [next, middle] {
            let y = row.rect().y();
            if !row.rect().contains(x, y)
                || !self.node.rect().contains(x, y)
                || !self.display.contains(x, y)
            {
                return None;
            }
        }
        if self.part != Part::Period {
            let opposite = self.nearest(!forward)?;
            let pitch = from.abs_diff(to);
            if pitch.abs_diff(opposite.rect().y().abs_diff(to)) > pitch / 4 {
                return None;
            }
        }
        Some(Input {
            index: self.node.index,
            action: None,
            drag: Some([x, from, to]),
        })
    }
    fn column(self) -> Option<Column> {
        let t = &self.node.node.traits;
        let (forward, backward) = if self.node.rows {
            self.middle()?;
            let next = self.adjacent(true);
            let prev = self.adjacent(false);
            if next.is_none() && prev.is_none() {
                return None;
            }
            (next, prev)
        } else {
            (
                self.node.bind(t.forward).or_else(|| self.adjacent(true)),
                self.node.bind(t.backward).or_else(|| self.adjacent(false)),
            )
        };
        Some(Column {
            index: self.node.index,
            value: self.value,
            forward,
            backward,
        })
    }
}

fn column(
    node: &Cell,
    cells: &[Cell],
    top: i32,
    display: Bounds,
    twelve: bool,
) -> Option<(Part, Column)> {
    let children = cells.iter().filter(|c| c.inside(node));
    let b = node.rect();
    if b.y() <= top {
        return None;
    }
    let part = if let Some(kind) = node.part {
        kind
    } else if children.clone().any(|c| c.part == Some(Part::Period)) {
        Part::Period
    } else {
        // Header alignment is independent of traversal order and locale.
        consistent(
            cells
                .iter()
                .filter(|c| {
                    c.part != Some(Part::Period)
                        && (b.0..b.2).contains(&c.rect().x())
                        && (top..b.y()).contains(&c.rect().y())
                })
                .filter_map(|c| c.part),
        )??
    };
    let values: Vec<_> = children.filter(|c| c.value(part).is_some()).collect();
    let explicit = node.value(part).into_iter().chain(
        values
            .iter()
            .filter(|c| c.node.traits.selected || c.node.traits.editor)
            .filter_map(|c| c.value(part)),
    );
    let value = if let Some(value) = consistent(explicit)? {
        value
    } else {
        single(
            values
                .iter()
                .filter(|c| (c.rect().1..c.rect().3).contains(&b.y())),
        )?
        .value(part)?
    };
    let wheel = Wheel {
        node,
        values,
        part,
        value,
        display,
        twelve,
    };
    Some((part, wheel.column()?))
}

/// Ambiguous roles or geometry yield no editor. Save additionally requires an
/// add screen, explicit non-repeating status and a single enabled save action.
pub fn read(snapshot: Snapshot) -> Option<Layout> {
    if snapshot.cells.len() > 256 || !snapshot.cells.iter().any(|n| n.has(NEW) || n.has(EDIT)) {
        return None;
    }
    let cells: Vec<_> = snapshot
        .cells
        .into_iter()
        .enumerate()
        .map(|(i, node)| Cell::new(i, node))
        .collect::<Option<_>>()?;
    let title = single(cells.iter().filter(|c| c.node.has(NEW) || c.node.has(EDIT)))?;
    let adding = title.node.has(NEW);
    if adding && title.node.has(EDIT) {
        return None;
    }
    let twelve = cells.iter().any(|c| c.part == Some(Part::Period));
    let (mut hour, mut minute, mut period) = (None, None, None);
    let mut boxes = vec![];
    for wheel in cells.iter().filter(|c| c.is_wheel(&cells)) {
        let (part, col) = column(wheel, &cells, title.rect().y(), snapshot.display, twelve)?;
        let slot = match part {
            Part::Hour => &mut hour,
            Part::Minute => &mut minute,
            Part::Period => &mut period,
        };
        if slot.replace(col).is_some() {
            return None;
        }
        boxes.push(wheel.rect());
    }
    let hour = hour?;
    let minute = minute?;
    if twelve && period.is_none() {
        let button = single(cells.iter().filter(|c| c.part == Some(Part::Period)))?;
        if !button.node.traits.button {
            return None;
        }
        let value = button.period?;
        let click = Some(button.click()?);
        let (forward, backward) = if value == 0 {
            (click, None)
        } else {
            (None, click)
        };
        period = Some(Column {
            index: button.index,
            value,
            forward,
            backward,
        });
        boxes.push(button.rect());
    }
    if minute.value >= 60 || (twelve && !(1..=12).contains(&hour.value)) || hour.value >= 24 {
        return None;
    }
    let center = cells[hour.index].rect().y();
    for (i, b) in boxes.iter().enumerate() {
        if !(b.1..b.3).contains(&center) || boxes[..i].iter().any(|&other| b.intersects(other)) {
            return None;
        }
    }
    let save = if adding
        && cells.iter().any(|c| c.node.has(ONCE))
        && !cells
            .iter()
            .any(|c| c.node.labels.iter().any(|s| super::alarm_scene::repeats(s)))
    {
        single(
            cells
                .iter()
                .filter(|c| c.node.is_save())
                .filter_map(Cell::click),
        )
    } else {
        None
    };
    Some(Layout {
        adding,
        hour,
        minute,
        period,
        save,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::{Value, json};

    fn cell(path: &[usize], label: &str, x: i32, y: i32) -> Value {
        json!({"path":path,"bounds":[x-44,y-22,x+44,y+22],"labels":[label],"resource":""})
    }

    // Reversed traversal order, three columns. A scrollable list advertises
    // a page operation and must use only the measured pitch of the rows.
    fn editor() -> Vec<Value> {
        let mut cells = vec![
            cell(&[0], "添加闹钟", 294, 120),
            cell(&[1], "08:49", 70, 30),
            cell(&[2], "23小时58分钟后响铃", 294, 151),
            cell(&[3], "时", 312, 243),
            cell(&[4], "分", 477, 243),
            cell(&[5], "只响一次", 480, 830),
            cell(&[6], "保存", 534, 133),
            cell(&[7], "上午", 130, 432),
        ];
        cells[6]["click"] = json!(9);
        cells[7]["button"] = json!(true);
        cells[7]["click"] = json!(8);
        for (i, x, v) in [(8, 477, 48), (9, 312, 8)] {
            cells.push(
                json!({"path":[i],"bounds":[x-68,272,x+68,592],"labels":[],"resource":"",
                "native":i==9,"list":i==8,"scrollable":true,"children":5,"forward":4,"backward":5}),
            );
            for j in 0..5 {
                cells.push(cell(
                    &[i, j],
                    &format!("{:02}", v + j - 2),
                    x,
                    432 + (j as i32 - 2) * 67,
                ));
            }
        }
        cells
    }
    fn parse(cells: Vec<Value>) -> Option<Layout> {
        read(serde_json::from_value(json!({"display":[0,0,588,1280],"cells":cells})).unwrap())
    }
    #[test]
    fn page_actions_are_never_used_on_a_row_list() {
        let layout = parse(editor()).unwrap();
        assert_eq!((layout.hour.value, layout.minute.value), (8, 48));
        assert_eq!(layout.hour.forward.unwrap().action, Some(4));
        assert_eq!(layout.minute.forward.unwrap().drag, Some([477, 499, 432]));
        assert_eq!(layout.minute.backward.unwrap().drag, Some([477, 365, 432]));
        let am = layout.period.unwrap();
        assert_eq!(am.value, 0);
        assert_eq!(am.forward.unwrap().action, Some(8));
        assert!(am.backward.is_none());
        assert_eq!(layout.save.unwrap().action, Some(9));
    }
    #[test]
    fn column_name_and_value_do_not_imply_single_step_scroll() {
        let mut cells = editor();
        cells[8]["list"] = json!(false);
        cells[8]["resource"] = json!("minute");
        cells[8]["labels"] = json!(["48", "48分"]);
        let col = parse(cells).unwrap().minute;
        assert_eq!(col.forward.unwrap().drag, Some([477, 499, 432]));
        assert_eq!(col.backward.unwrap().drag, Some([477, 365, 432]));
    }

    #[test]
    fn ambiguous_column_labels_cannot_fall_back_to_row_geometry() {
        let mut cells = editor();
        cells[8]["labels"] = json!(["48", "49"]);
        assert!(parse(cells).is_none());
        let mut cells = editor();
        cells[7]["labels"] = json!(["上午", "下午"]);
        assert!(parse(cells).is_none());
    }

    #[test]
    fn click_only_the_known_next_row_including_a_wrap() {
        let mut cells = editor();
        for (i, n) in ["57", "58", "59", "00", "01"].iter().enumerate() {
            cells[9 + i]["labels"] = json!([n]);
        }
        cells[12]["click"] = json!(7);
        let layout = parse(cells.clone()).unwrap();
        assert_eq!(
            layout.minute.forward,
            Some(Input {
                index: 12,
                action: Some(7),
                drag: None
            })
        );
        cells[12]["labels"] = json!(["04"]);
        let layout = parse(cells).unwrap();
        assert!(layout.minute.forward.is_none());
    }
    #[test]
    fn conflicting_headers_row_geometry_and_selection_fail_closed() {
        let mut cells = editor();
        cells.push(cell(&[11], "小时", 477, 242));
        assert!(parse(cells).is_none());
        let mut cells = editor();
        cells[10]["selected"] = json!(true);
        assert!(parse(cells).is_none());
        let mut cells = editor();
        cells[12]["bounds"] = json!([435, 535, 510, 578]);
        assert!(parse(cells).is_none());
        let mut cells = editor();
        cells[4]["labels"] = json!(["时"]);
        assert!(parse(cells).is_none());
        let mut cells = editor();
        cells[11]["labels"] = json!(["48", "49"]);
        assert!(parse(cells).is_none());
    }
    #[test]
    fn save_requires_unique_non_conflicting_evidence() {
        for label in ["每天", "工作日", "weekly"] {
            let mut cells = editor();
            cells.push(cell(&[12], label, 315, 830));
            assert!(parse(cells).unwrap().save.is_none());
        }
        let mut cells = editor();
        cells[0]["labels"] = json!(["编辑闹钟"]);
        assert!(parse(cells).unwrap().save.is_none());
        let mut cells = editor();
        cells.push(cells[6].clone());
        assert!(parse(cells).unwrap().save.is_none());
    }
}
