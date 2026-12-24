//! Read capabilities use only the currently bound, policy-approved frame.
//! They cannot address another display, hit the network or invoke Android's
//! general tool registry. Opaque window keys are never included in a result.
use aries_core::{Action, Observation};
use aries_model::Receipt;
use serde_json::{Value, json};

#[derive(Clone)]
pub(super) enum Read {
    Query(Query),
    Screen(usize),
    Find(String),
    List(usize),
    Clock,
    Image(String),
}

fn targets(o: &Observation) -> Vec<(u32, &str)> {
    // The host can bind a single visible child caption to a blank button.
    // Offer the same labelled, actionable ID in both read_screen and
    // find_element that the local action policy will evaluate.
    let mut nodes: Vec<_> = o
        .targets
        .iter()
        .filter_map(|(id, label)| {
            let visible = if label.trim().is_empty() {
                o.action_label(id)
                    .filter(|s| aries_policy::reportable(s))
                    .unwrap_or(label)
            } else {
                label
            };
            Some((id.parse::<u32>().ok()?, visible))
        })
        .collect();
    nodes.sort_unstable_by_key(|(id, _)| *id);
    nodes
}

fn element(
    o: &Observation,
    id: u32,
    label: &str,
    dialog: Option<&aries_policy::Handoff<'_>>,
) -> Value {
    let mut item = json!({"id":id,"label":limited(label, 160)});
    let key = id.to_string();
    if let Some(info) = o.controls.get(&key) {
        if !info.role.is_empty() && info.role != "文本" {
            item["role"] = json!(limited(&info.role, 24));
        }
        if info.disabled {
            item["disabled"] = json!(true);
        } else if o.system_window {
            if dialog.is_some_and(|d| d.permits(&key)) {
                item["actions"] = json!(["tap"]);
            }
        } else {
            let actions: Vec<_> = [
                (info.clickable, "tap"),
                (info.long_clickable, "long_press"),
                (info.editable, "type"),
            ]
            .into_iter()
            .filter_map(|(ok, name)| ok.then_some(name))
            .collect();
            if !actions.is_empty() {
                item["actions"] = json!(actions);
            }
        }
        if let Some(checked) = info.checked {
            item["checked"] = json!(checked);
        }
        if info.selected {
            item["selected"] = json!(true);
        }
    }
    item
}

fn clock(o: &Observation) -> Option<Value> {
    let picker = o.picker.as_ref()?;
    let time = picker.selected()?;
    Some(
        json!({"hour":time.hour,"minute":time.minute,"adding":picker.adding,
        "can_save_once":picker.can_save_once}),
    )
}

fn lists(o: &Observation) -> Vec<Value> {
    o.lists
        .iter()
        .take(24)
        .enumerate()
        .map(|(i, l)| {
            json!({"list":i+1,"bounds":l.bounds,"rows":l.rows,"columns":l.columns,
            "visible_range":l.range(),"can_position":l.can_position,"up":l.up,"down":l.down})
        })
        .collect()
}

fn limited(s: &str, n: usize) -> String {
    s.chars().take(n).collect()
}

impl Read {
    pub fn parse(a: &Action, o: &Observation) -> Option<Self> {
        match a.name.as_str() {
            "get_current_package" => Some(Self::Query(Query::CurrentPackage)),
            "get_page_info" => Some(Self::Query(Query::PageInfo)),
            "read_screen" => Some(Self::Screen(a.field("offset").parse().unwrap_or(0))),
            "find_element" => Some(Self::Find(a.field("query").trim().to_lowercase())),
            "read_list" => Some(Self::List(a.field("list").parse().ok()?)),
            "read_clock" => Some(Self::Clock),
            "observe_image" => Some(Self::Image(o.package.clone())),
            _ => None,
        }
    }

    pub fn metadata(reads: &[Self]) -> Option<Query> {
        reads
            .iter()
            .filter_map(|r| {
                if let Self::Query(q) = r {
                    Some(*q)
                } else {
                    None
                }
            })
            .max_by_key(|q| matches!(q, Query::PageInfo))
    }

    pub fn result(&self, o: &Observation) -> Receipt {
        if o.host || o.protected || o.package.is_empty() {
            return Receipt::error("no_surface", "没有可读取的目标应用");
        }
        let dialog = aries_policy::handoff(o);
        match self {
            Self::Query(query) => query.result(o),
            Self::Screen(offset) => {
                const PAGE: usize = 48;
                let targets = targets(o);
                let elements: Vec<_> = targets
                    .iter()
                    .skip(*offset)
                    .take(PAGE)
                    .map(|&(id, label)| element(o, id, label, dialog.as_ref()))
                    .collect();
                let next = offset.saturating_add(elements.len());
                let status = if elements.is_empty() && *offset > 0 {
                    "本页没有更多元素，请使用上一页的 next_offset 或从头读取，不要猜测结果"
                } else if o.text.trim().is_empty()
                    && elements
                        .iter()
                        .all(|e| e["label"].as_str().is_none_or(|s| s.trim().is_empty()))
                {
                    "当前无可读文字，可用 observe_image 查看画面，或等待加载后重读一次"
                } else {
                    "已读取当前页，元素 ID 仅本次画面有效"
                };
                Receipt::ok("screen", status).data(json!({
                    "package":o.package, "focused":o.focused,"elements":elements,
                    "next_offset":(next<targets.len()).then_some(next),
                    "text":if *offset==0 {limited(&o.text,3500)} else {String::new()},
                    "lists":lists(o),"clock":clock(o),"poor_tree":o.poor_tree,
                }))
            }
            Self::Find(query) => {
                let hits: Vec<_> = targets(o)
                    .into_iter()
                    .filter(|(_, label)| label.to_lowercase().contains(query))
                    .take(32)
                    .map(|(id, label)| element(o, id, label, dialog.as_ref()))
                    .collect();
                let status = if hits.is_empty() {
                    "未找到匹配的可见文字，请换用 read_screen 检查实际内容，不要重复同一查询"
                } else {
                    "已查询当前可见元素"
                };
                Receipt::ok("matches", status).data(json!({"matches":hits}))
            }
            Self::List(id) => {
                let Some(list) = id.checked_sub(1).and_then(|i| o.lists.get(i)) else {
                    return Receipt::error(
                        "list_not_found",
                        "指定列表不存在，请读取当前页列表编号",
                    );
                };
                let items: Vec<_> = list
                    .visible
                    .iter()
                    .take(64)
                    .map(|v| json!({"row":v.row,"column":v.column,"label":limited(&v.label,120)}))
                    .collect();
                Receipt::ok("list", "可见列表项，行列为 0 表示应用没有提供编号").data(json!({
                    "list":id,"rows":list.rows,"columns":list.columns,"up":list.up,"down":list.down,
                    "can_position":list.can_position,"items":items
                }))
            }
            Self::Clock => match clock(o) {
                Some(value) => Receipt::ok("clock", "当前选中的闹钟时间").data(value),
                None => Receipt::error("clock_unavailable", "无法读取滚轮选中值，未调整时间"),
            },
            Self::Image(package) if o.has_image && *package == o.package => {
                Receipt::ok("image", "附图为本次读取的当前页面，坐标使用 0 至 1000")
            }
            Self::Image(_) => Receipt::error(
                "image_unavailable",
                "截图不可用或应用已切换，请读取界面文字",
            ),
        }
    }
}

#[derive(Clone, Copy)]
pub(super) enum Query {
    CurrentPackage,
    PageInfo,
}

impl Query {
    pub fn confirmation(self, package: &str, count: usize) -> String {
        let scope = match self {
            Self::CurrentPackage => "当前应用的包名",
            Self::PageInfo => "当前页面的包名、尺寸和可见元素数量",
        };
        if count > 1 {
            format!("允许本次对 {package} 的 {count} 项读取，包括{scope}，并将结果返回给模型？")
        } else {
            format!("允许本次工具查询 {package} 的{scope}并返回给模型？")
        }
    }

    pub fn result(self, o: &Observation) -> Receipt {
        let data = match self {
            Self::CurrentPackage => json!({"package":o.package}),
            Self::PageInfo => {
                json!({"package":o.package,"width":o.width,"height":o.height,"elements":o.targets.len()})
            }
        };
        Receipt::ok("metadata", "已读取当前页元数据").data(data)
    }
}
