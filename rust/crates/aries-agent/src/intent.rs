//! Only complete, standalone commands are eligible for local execution.
//! Negations, app names, descriptions and compound tasks stay with the planner.
use aries_core::TaskMessage;
use aries_core::gesture::Scroll;
use aries_core::{Action, Observation};

pub(super) enum Intent {
    General,
    Once(Scroll),
    List(Action, Option<Side>),
}

#[derive(Clone, Copy)]
pub(super) enum Side {
    Left,
    Right,
    Top,
    Bottom,
}

impl Intent {
    pub(super) fn parse(goal: &str) -> Self {
        let text = goal.trim().trim_end_matches(['。', '！', '!']);
        let text = text.strip_prefix("请").unwrap_or(text);
        let text = text.strip_prefix("帮我").unwrap_or(text).trim();
        if let Some(direction) = one_swipe(text) {
            return Self::Once(direction);
        }
        list_goal(text).unwrap_or(Self::General)
    }

    pub(super) fn single(&self) -> Option<Scroll> {
        if let Self::Once(direction) = self {
            Some(*direction)
        } else {
            None
        }
    }

    pub(super) fn bind(&self, o: &Observation) -> Result<Option<Action>, TaskMessage> {
        let Self::List(action, side) = self else {
            return Ok(None);
        };
        let mut bound = action.clone();
        if let Some(side) = side {
            // Tree order is not visual order. Require unambiguous, disjoint extents.
            let error = TaskMessage::ListPosition;
            let [a, b] = o.lists.as_slice() else {
                return Err(error);
            };
            let axis = usize::from(matches!(side, Side::Top | Side::Bottom));
            if [a, b].iter().any(|l| l.bounds[axis] >= l.bounds[axis + 2]) {
                return Err(error);
            }
            let (first, last) = if a.bounds[axis + 2] <= b.bounds[axis] {
                (1, 2)
            } else if b.bounds[axis + 2] <= a.bounds[axis] {
                (2, 1)
            } else {
                return Err(error);
            };
            let id = if matches!(side, Side::Left | Side::Top) {
                first
            } else {
                last
            };
            bound.fields.insert("list".into(), id.to_string());
        }
        Ok(Some(bound))
    }
}

fn one_swipe(goal: &str) -> Option<Scroll> {
    let s = goal
        .strip_suffix("一下")
        .or_else(|| goal.strip_suffix("一次"))
        .unwrap_or(goal);
    match s {
        "向上滑" | "往上滑" | "向上滑动" | "往上滑动" | "上滑" | "向下滚动" | "往下滚动"
        | "下翻一页" => Some(Scroll::Down),
        "向下滑" | "往下滑" | "向下滑动" | "往下滑动" | "下滑" | "向上滚动" | "往上滚动"
        | "上翻一页" => Some(Scroll::Up),
        _ => None,
    }
}

fn index(s: &str) -> Option<u32> {
    match s.trim() {
        "一" => Some(1),
        "两" | "二" => Some(2),
        "三" => Some(3),
        "四" => Some(4),
        "五" => Some(5),
        "六" => Some(6),
        "七" => Some(7),
        "八" => Some(8),
        "九" => Some(9),
        "十" => Some(10),
        n if n.bytes().all(|v| v.is_ascii_digit()) => n.parse().ok(),
        _ => None,
    }
}

fn list_goal(goal: &str) -> Option<Intent> {
    let s = goal.strip_prefix(['把', '将']).unwrap_or(goal).trim_start();
    let mut a = Action::new("scroll_to");
    let verbs = ["滑到", "滑动到", "滚到", "滚动到", "定位到", "翻到"];
    let (subject, target) = verbs
        .iter()
        .filter_map(|verb| s.split_once(verb))
        .min_by_key(|(sub, _)| sub.len())?;
    let subject = subject.trim();
    let which = if subject.is_empty() {
        ""
    } else {
        subject.strip_suffix("列表")?.trim_end_matches('的')
    };
    let side = match which {
        "" | "当前" | "这个" => None,
        "左边" | "左侧" => Some(Side::Left),
        "右边" | "右侧" => Some(Side::Right),
        "上面" | "上方" => Some(Side::Top),
        "下面" | "下方" => Some(Side::Bottom),
        _ => {
            let n = which.strip_prefix('第')?;
            let n = index(n.strip_suffix('个').unwrap_or(n))?;
            a.fields.insert("list".into(), n.to_string());
            None
        }
    };
    let target = target.trim();
    if let Some(row) = target.strip_prefix('第') {
        let row = row
            .strip_suffix('行')
            .or_else(|| row.strip_suffix('项'))
            .or_else(|| row.strip_suffix('条'))?;
        a.fields.insert("position".into(), index(row)?.to_string());
    } else {
        let text = target
            .strip_prefix('“')
            .and_then(|t| t.strip_suffix('”'))
            .or_else(|| target.strip_prefix('「')?.strip_suffix('」'))?;
        if text.contains(['“', '”', '「', '」']) {
            return None;
        }
        a.fields.insert("text".into(), text.to_string());
    }
    Some(Intent::List(a, side))
}
