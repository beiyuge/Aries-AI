//! The planner describes a purpose. Device facts determine whether that purpose
//! is plausible, and the user's live request bounds what may be approved.
use super::{
    Action, Agent, Effect, Level, Observation, Operation, Time, clean, editor, gallery,
    navigation_tap, page_turn, parsed_alarm, point_target,
};
use crate::guard::{Confirmation, Pending, validate};
use aries_model::StepIntent::{self, *};
use aries_policy::{private_package, reviewable, reviewable_goal};
use serde_json::{Value, json};

pub(super) enum Route {
    Navigate,
    Check(Value),
    Retarget,
    Ask,
}

fn sensitive_app(o: &Observation) -> bool {
    private_package(&o.package) || o.package == "com.android.settings"
}

fn confirmation(label: &str) -> bool {
    matches!(
        label.trim().to_ascii_lowercase().as_str(),
        "确定"
            | "确认"
            | "允许"
            | "继续"
            | "是"
            | "好"
            | "保存"
            | "完成"
            | "yes"
            | "ok"
            | "allow"
            | "accept"
            | "confirm"
            | "continue"
            | "save"
            | "done"
    )
}

fn search_field(label: &str) -> bool {
    let label = label.trim().to_ascii_lowercase();
    label.contains("搜索") || label.contains("search") || label == "查找"
}

// The shortcut is optional. In the presence of a constraint use the isolated
// reviewer, which sees the original wording and can reason about its scope.
fn explicit_destination(user: &str, package: &str, label: &str) -> bool {
    let user = user.to_ascii_lowercase();
    user.contains(&label.trim().to_ascii_lowercase())
        && aries_core::apps::requested_alias(package, &user).is_some()
        && !user.contains(['不', '别', '禁', '勿', '莫', '除', '避', '拒', '先', '仅'])
        && !user
            .split(|ch: char| !ch.is_ascii_alphabetic() && ch != '\'')
            .any(|w| {
                matches!(
                    w,
                    "no" | "not" | "never" | "don't" | "avoid" | "except" | "without" | "only"
                )
            })
}

impl Agent {
    /// Match the currently admitted call only. A note, a previous turn or a
    /// model-provided argument on another tool cannot affect a device action.
    pub(crate) fn step_intent(&self, action: &Action) -> Option<StepIntent> {
        if self.config.level != Level::Smart {
            return None;
        }
        let call = self.planner.conversation.pending()?;
        let name = match action.name.as_str() {
            "longpress" => "long_press",
            "doubletap" => "double_tap",
            name => name,
        };
        if call.name != name {
            return None;
        }
        call.step_intent()
    }

    /// A normally safe shortcut (e.g. Search) cannot bypass an explicit
    /// request to ask first, or the planner declaring a consequential action.
    pub(crate) fn needs_step_review(&self, action: &Action) -> bool {
        self.config.level == Level::Smart
            && matches!(
                action.name.as_str(),
                "tap" | "longpress" | "doubletap" | "type" | "swipe"
            )
            && (matches!(self.step_intent(action), Some(Edit | Commit))
                || self
                    .config
                    .user_request
                    .as_deref()
                    .is_some_and(aries_policy::manual_requested)
                || aries_policy::manual_requested(&self.config.goal))
    }

    pub(crate) fn confirm_notice(&self) -> &'static str {
        match &self.access.pending {
            Some(Pending::Read(_)) => return "smart_read_consent",
            Some(Pending::Approve(_, Confirmation::Reviewer)) => return "smart_manual",
            Some(Pending::Approve(_, Confirmation::Unavailable)) => return "smart_unavailable",
            _ => {}
        }
        let Some(user) = self.config.user_request.as_deref() else {
            return "smart_no_origin";
        };
        if aries_policy::manual_requested(user) || aries_policy::manual_requested(&self.config.goal)
        {
            return "smart_requested";
        }
        if let Some(Pending::Approve(Operation::Device(a), _)) = &self.access.pending {
            let label = self.observation.action_label(a.field("id")).unwrap_or("");
            if self.step_intent(a) == Some(Commit) || confirmation(label) || !reviewable(label) {
                return "smart_critical";
            }
            if matches!(a.name.as_str(), "tap" | "longpress" | "doubletap")
                && (label.is_empty() || self.access.retargeted)
            {
                return "smart_target";
            }
        }
        "smart_required"
    }

    pub(super) fn can_retarget(&self, a: &Action) -> bool {
        !self.access.retargeted
            && self.smart_request().is_some()
            && matches!(a.name.as_str(), "tap" | "longpress" | "doubletap")
            && matches!(
                self.step_intent(a),
                Some(Navigate | Inspect | Focus | Search | Menu)
            )
    }

    pub(super) fn retarget(&mut self) -> Effect {
        self.access.retargeted = true;
        self.retry_proposal("review_retarget",
            "本步目标不明确，尚未批准或执行。请核对 read_screen 或 find_element，优先选有明确文字且符合原任务的控件 ID，说明本步 intent。不要重复猜坐标或代替用户确认")
    }

    /// Even a navigation claim cannot relax checks for row actions, unknown
    /// icons, edits or final confirmations. Only the host can mint a tap key.
    pub(crate) fn stable_tap<'o>(&self, o: &'o Observation, a: &Action) -> Option<&'o str> {
        if a.name != "tap"
            || a.field("id").is_empty()
            || o.window_key.is_empty()
            || o.key.is_empty()
            || o.host
            || o.protected
            || sensitive_app(o)
            || matches!(self.step_intent(a), Some(Edit | Commit))
        {
            return None;
        }
        let user = self.smart_request()?;
        let id = a.field("id");
        let node = o.controls.get(id)?;
        let key = node.tap_key.as_deref().filter(|s| !s.is_empty())?;
        let label = o.action_label(id)?.trim();
        let lower = label.to_ascii_lowercase();
        let named_view = matches!(self.step_intent(a), Some(Inspect | Navigate))
            && label.chars().count() >= 2
            && (user.contains(label)
                || aries_core::apps::requested_alias(&o.package, user).is_some())
            && reviewable_goal(user)
            && reviewable_goal(&self.config.goal)
            && ![
                "收藏", "保存", "下载", "关注", "点赞", "加入", "添加", "设置", "开启", "关闭",
                "确认", "save", "download", "follow", "like", "add ", "enable", "confirm",
            ]
            .iter()
            .any(|s| lower.contains(s));
        if !node.clickable
            || node.disabled
            || node.editable
            || node.checked.is_some()
            || !node.bounds.is_some_and(|[l, t, r, b]| {
                l >= 0 && t >= 0 && l < r && t < b && r as u32 <= o.width && b as u32 <= o.height
            })
            || !clean(label, 256)
            || !reviewable(label)
            || confirmation(label)
            || !(navigation_tap(label, node) || named_view)
        {
            return None;
        }
        Some(key)
    }

    pub(crate) fn same_navigation(&self, op: &Operation, before: &Observation) -> bool {
        let Operation::Device(a) = op else {
            return false;
        };
        let now = &self.observation;
        let id = a.field("id");
        before.same_window(now)
            && before.has_image == now.has_image
            && self
                .stable_tap(before, a)
                .is_some_and(|key| self.stable_tap(now, a) == Some(key))
            && before.controls.get(id) == now.controls.get(id)
            && before.targets.get(id) == now.targets.get(id)
            && validate(a, now).is_ok()
    }

    fn assess_tap(&self, a: &Action, user: &str, intent: Option<StepIntent>, mixed: bool) -> Route {
        let o = &self.observation;
        let private = sensitive_app(o);
        let id = if a.fields.contains_key("element") {
            let Some(id) = point_target(o, a) else {
                return Route::Retarget;
            };
            id
        } else {
            a.field("id")
        };
        let Some(label) = o.action_label(id) else {
            return Route::Retarget;
        };
        let node = o.controls.get(id);
        if node.is_some_and(|c| c.disabled) || confirmation(label) {
            return Route::Ask;
        }
        let known = a.name == "tap" && node.is_some_and(|c| navigation_tap(label, c));
        // Do not disclose contacts, messages or arbitrary titles from private apps.
        // In a mixed task the reviewer may inspect necessary intermediate steps,
        // even when the final write must be confirmed by a human.
        let intermediate = matches!(intent, Some(Navigate | Inspect | Focus | Search | Menu))
            && node.is_some_and(|c| {
                c.checked.is_none() && (c.clickable || c.editable || c.long_clickable)
            });
        if (private || mixed && !intermediate) && !known {
            return Route::Ask;
        }
        if known
            && matches!(intent, Some(Navigate | Inspect | Search))
            && self.stable_tap(o, a).is_some()
            && !mixed
            && explicit_destination(user, &o.package, label)
        {
            return Route::Navigate;
        }
        let thumbnail = (a.name == "tap" && !private)
            .then(|| gallery::thumbnail(o, user, id, label))
            .flatten();
        let mut target = if let Some(tile) = thumbnail {
            tile
        } else if label.trim().is_empty() {
            if a.name == "tap"
                && !o.window_key.is_empty()
                && node.is_some_and(|c| c.editable && c.checked.is_none())
                && o.controls.values().filter(|c| c.editable).count() == 1
            {
                json!({"control":"single_editor","purpose":"focus"})
            } else {
                return Route::Retarget;
            }
        } else if clean(label, 256) && reviewable(label) {
            json!({"label":label})
        } else {
            return Route::Ask;
        };
        if let Some(checked) = node.and_then(|c| c.checked) {
            target["checked"] = json!(checked);
        }
        if node.is_some_and(|c| c.selected) {
            target["selected"] = json!(true);
        }
        if intent.is_some()
            && target.get("label").is_some()
            && let Some(c) = node
        {
            // Only forward categories that come from the Android adapter.
            // Never leak a class name, view identifier or image filename.
            let control = match c.role.as_str() {
                _ if c.editable && search_field(label) => "search_editor",
                _ if c.editable => "editor",
                _ if known => "navigation",
                "图片" => "image",
                "按钮" => "button",
                "标签" => "tab",
                _ => return Route::Check(target),
            };
            target["control"] = json!(control);
        }
        Route::Check(target)
    }

    fn assess_typing(
        &self,
        a: &Action,
        user: &str,
        intent: Option<StepIntent>,
        mixed: bool,
    ) -> Route {
        let o = &self.observation;
        let text = a.field("text");
        if !o.focused || !clean(text, 512) || !reviewable(text) || text.contains('\n') {
            return Route::Ask;
        }
        let Some(id) = editor(o, a) else {
            return Route::Ask;
        };
        let Some(label) = o.targets.get(id) else {
            return Route::Ask;
        };
        let search = intent == Some(Search) && o.controls[id].focused && search_field(label);
        if mixed && !search
            || !(user.contains(text)
                || search && text.split_whitespace().all(|term| user.contains(term)))
        {
            return Route::Ask;
        }
        if label.trim().is_empty() && o.controls[id].focused {
            Route::Check(json!({"text":text,"control":"focused_editor"}))
        } else if clean(label, 256) && reviewable(label) {
            Route::Check(json!({"text":text,"label":label}))
        } else {
            Route::Ask
        }
    }

    pub(super) fn assess(&self, a: &Action, user: &str, intent: Option<StepIntent>) -> Route {
        let o = &self.observation;
        let mixed = !reviewable_goal(user) || !reviewable_goal(&self.config.goal);
        let private = sensitive_app(o);
        if intent == Some(Commit) || private && a.name != "tap" {
            return Route::Ask;
        }
        match a.name.as_str() {
            "tap" | "longpress" | "doubletap" => self.assess_tap(a, user, intent, mixed),
            "type" => self.assess_typing(a, user, intent, mixed),
            "swipe" if !mixed || intent == Some(Browse) => {
                page_turn(o, a, user).map_or(Route::Ask, Route::Check)
            }
            "set_time" | "save_alarm" if !mixed => {
                let Some(goal) = self.config.clock_goal.as_ref() else {
                    return Route::Ask;
                };
                let time = if a.name == "save_alarm" {
                    o.picker.as_ref().and_then(|p| p.selected())
                } else {
                    Time::parse(a)
                };
                if goal.package != o.package
                    || time != Some(goal.time)
                    || parsed_alarm(user).and_then(|alarm| alarm.time) != time
                {
                    return Route::Ask;
                }
                Route::Check(json!({"time":goal.time.to_string(),"once":true}))
            }
            _ => Route::Ask,
        }
    }
}
