//! Only the currently proposed call can raise the risk of its own input.
//! The planner cannot lower a risk observed on the device.
use super::{Action, Agent, Level, Observation, Operation, clean, navigation_tap};
use crate::guard::{Confirmation, Pending, validate};
use aries_model::StepIntent::{self, *};
use aries_policy::{Decision, Impact, private_package, reviewable, reviewable_goal};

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

    pub(super) fn explicitly_manual(&self) -> bool {
        self.config
            .user_request
            .as_deref()
            .is_some_and(aries_policy::manual_requested)
            || aries_policy::manual_requested(&self.config.goal)
    }

    pub(crate) fn step_policy(&self, action: &Action, device: Decision) -> Decision {
        if self.config.level != Level::Smart
            || !matches!(
                action.name.as_str(),
                "tap" | "longpress" | "doubletap" | "type" | "swipe"
            )
            || matches!(device, Decision::Manual(_) | Decision::Deny(_))
        {
            return device;
        }
        let intent = match self.step_intent(action) {
            Some(Credential) => Impact::Credential,
            Some(Pay) => Impact::Pay,
            Some(Send) => Impact::Send,
            Some(Authorize) => Impact::Grant,
            _ => Impact::Ordinary,
        };
        if intent == Impact::Credential || (device == Decision::Allow && intent != Impact::Ordinary)
        {
            return intent.decision(action, &self.observation);
        }
        if device == Decision::Allow && self.explicitly_manual() {
            return Decision::Confirm(aries_policy::confirmation(action, &self.observation));
        }
        device
    }

    pub(crate) fn confirm_notice(&self) -> &'static str {
        match &self.access.pending {
            Some(Pending::Read(_)) => "smart_read_consent",
            Some(Pending::Approve(_, Confirmation::Reviewer)) => "smart_manual",
            Some(Pending::Approve(_, Confirmation::Unavailable)) => "smart_unavailable",
            _ if self.explicitly_manual() => "smart_requested",
            Some(Pending::Approve(Operation::Device(a), _))
                if matches!(
                    a.name.as_str(),
                    "tap" | "longpress" | "doubletap" | "type" | "swipe"
                ) =>
            {
                "smart_critical"
            }
            _ if self.config.user_request.is_none() => "smart_no_origin",
            _ => "smart_required",
        }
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
            || o.system_window
            || !matches!(
                self.step_intent(a),
                Some(Navigate | Inspect | Focus | Search | Menu)
            )
            || aries_policy::impact(a, o) != Impact::Ordinary
        {
            return None;
        }
        let user = self.config.user_request.as_deref()?;
        if !clean(user, 8192) {
            return None;
        }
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
}
