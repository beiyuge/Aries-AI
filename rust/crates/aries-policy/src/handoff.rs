//! A focused OS window is not a general-purpose app surface. Admit only
//! recognisable app routing prompts, never the window behind a modal.
use super::{
    Action, Decision, Impact, Level, Observation, confirmation, credentials,
    smart::{compact, control_impact},
};
use aries_core::TaskMessage;

fn has(s: &str, markers: &[&str]) -> bool {
    markers.iter().any(|m| s.contains(m))
}

fn chooser(s: &str) -> bool {
    has(
        s,
        &[
            "打开方式",
            "选择应用打开",
            "选择打开方式",
            "选择一个应用打开",
            "选择要打开的应用",
            "使用以下应用打开",
            "使用其他应用打开",
            "选择打开此链接的应用",
            "选择浏览器",
            "openwith",
            "completeactionusing",
            "chooseanapptoopen",
            "openthislinkwith",
        ],
    ) || (s.starts_with("使用") && s.ends_with("打开"))
}

fn prompt(s: &str) -> bool {
    chooser(s)
        || has(
            s,
            &[
                "即将打开",
                "请求打开",
                "想要打开",
                "尝试打开",
                "将要打开",
                "希望打开",
                "申请打开",
                "是否打开",
                "是否要打开",
                "是否继续打开",
                "正在打开",
                "即将跳转",
                "应用跳转提醒",
                "正在跳转",
                "跳转至",
                "跳转到",
                "应用启动提醒",
                "尝试跳转",
                "是否跳转",
                "是否允许跳转",
                "请求启动",
                "请求跳转",
                "即将前往",
                "是否前往",
                "尝试启动",
                "请求唤起",
                "想要启动",
                "打开此链接",
                "wantstoopen",
                "tryingtoopen",
                "requeststoopen",
                "wouldliketoopen",
                "openthislink",
                "openinapp",
                "allowthissitetoopen",
            ],
        )
        || (has(s, &["打开", "跳转", "启动", "唤起"])
            && (s.contains("允许") || s.ends_with("吗?") || s.ends_with("吗")))
        || s.starts_with("allow") && s.contains("toopen")
        || (s.starts_with("openin") && s.ends_with('?'))
}

fn once(s: &str) -> bool {
    matches!(
        s,
        "打开"
            | "允许"
            | "允许一次"
            | "本次允许"
            | "仅此一次"
            | "仅限这一次"
            | "仅限本次"
            | "仅一次"
            | "本次打开"
            | "允许本次"
            | "仅允许一次"
            | "继续访问"
            | "立即打开"
            | "允许跳转"
            | "允许启动"
            | "继续"
            | "继续打开"
            | "确认"
            | "确定"
            | "同意"
            | "跳转"
            | "前往"
            | "启动"
            | "是"
            | "好"
            | "open"
            | "allow"
            | "allowonce"
            | "justonce"
            | "onlyonce"
            | "justthistime"
            | "openthislink"
            | "continue"
            | "ok"
            | "yes"
            | "openapp"
    ) || s.starts_with("打开应用")
        || s.starts_with("openin")
}

fn persistent(s: &str) -> bool {
    matches!(
        s,
        "始终"
            | "总是"
            | "始终允许"
            | "始终打开"
            | "始终使用"
            | "设为默认"
            | "always"
            | "alwaysallow"
            | "setasdefault"
    ) || s.starts_with("始终使用")
        || s.starts_with("始终允许")
        || s.starts_with("alwaysuse")
        || s.starts_with("alwaysallow")
}

fn cancel(s: &str) -> bool {
    matches!(
        s,
        "取消"
            | "拒绝"
            | "不允许"
            | "留在当前应用"
            | "暂不"
            | "否"
            | "cancel"
            | "deny"
            | "no"
            | "stay"
    )
}

/// One classification per read, shared by all buttons on the same page.
pub struct Handoff<'a> {
    screen: &'a Observation,
    picker: bool,
}

pub fn handoff(o: &Observation) -> Option<Handoff<'_>> {
    if !o.system_window
        || o.host
        || o.protected
        || o.focused
        || o.window_key.is_empty()
        || o.key.is_empty()
        || o.package.is_empty()
        || o.controls.values().any(|c| c.editable)
        || !matches!(
            o.package.as_str(),
            "android"
                | "com.android.intentresolver"
                | "com.google.android.intentresolver"
                | "com.android.systemui"
                | "com.miui.securitycenter"
                | "com.miui.securitycore"
                | "com.miui.systemui"
                | "com.huawei.systemmanager"
                | "com.oplus.safecenter"
                | "com.coloros.safecenter"
                | "com.vivo.permissionmanager"
                | "com.iqoo.secure"
        )
    {
        return None;
    }
    let mut title = false;
    let mut picker = false;
    let mut generic_picker = false;
    let mut once_option = false;
    for raw in std::iter::once(&o.text)
        .chain(o.targets.values())
        .chain(o.controls.values().filter_map(|c| c.caption.as_ref()))
    {
        let s = compact(raw);
        // ResolverActivity also handles ACTION_SEND. A share target can send
        // immediately, so a generic app picker alone is not proof of navigation.
        if credentials(&s)
            || matches!(s.as_str(), "分享" | "共享" | "share" | "sendto")
            || has(
                &s,
                &[
                    "分享至",
                    "分享到",
                    "分享给",
                    "发送至",
                    "发送到",
                    "sharewith",
                    "sharevia",
                    "shareto",
                    "directshare",
                    "权限",
                    "授权",
                    "允许访问",
                    "允许使用相机",
                    "允许录制",
                    "麦克风",
                    "摄像头",
                    "照片和视频",
                    "精确位置",
                    "通讯录",
                    "无障碍",
                    "安装",
                    "卸载",
                    "管理员",
                    "录屏",
                    "投射",
                    "屏幕共享",
                    "屏幕内容",
                    "解锁",
                    "锁屏",
                    "通知栏",
                    "验证码",
                    "确认付款",
                    "支付密码",
                    "扣款",
                    "转账",
                    "立即支付",
                    "确认支付",
                    "发送消息",
                    "删除",
                    "清空",
                    "permission",
                    "allowaccess",
                    "accessyour",
                    "accessthisdevice",
                    "recordaudio",
                    "microphone",
                    "camera",
                    "location",
                    "accessibility",
                    "install",
                    "administrator",
                    "screencapture",
                    "recording",
                    "startcasting",
                    "unlock",
                    "password",
                    "passcode",
                    "sendmessage",
                    "confirmpayment",
                    "paynow",
                    "delete",
                ],
            )
        {
            return None;
        }
        title |= prompt(&s);
        picker |= chooser(&s);
        generic_picker |= matches!(s.as_str(), "选择一个应用" | "选择其他应用");
        once_option |= matches!(
            s.as_str(),
            "仅此一次" | "仅限这一次" | "仅一次" | "本次打开" | "justonce" | "onlyonce"
        );
    }
    picker |= generic_picker && once_option;
    if !title && !picker {
        return None;
    }
    let dialog = Handoff { screen: o, picker };
    let positive = o.controls.keys().any(|id| {
        let label = compact(o.action_label(id).unwrap_or_default());
        !cancel(&label) && !persistent(&label) && dialog.permits(id)
    });
    positive.then_some(dialog)
}

impl Handoff<'_> {
    pub fn permits(&self, id: &str) -> bool {
        let Some(control) = self.screen.controls.get(id) else {
            return false;
        };
        let label = compact(self.screen.action_label(id).unwrap_or_default());
        if !control.clickable || control.disabled || control.checked.is_some() || label.is_empty() {
            return false;
        }
        match control_impact(self.screen, id) {
            Impact::Ordinary => once(&label) || cancel(&label) || persistent(&label) || self.picker,
            Impact::Grant => persistent(&label),
            _ => false,
        }
    }
}

pub fn handoff_target(o: &Observation, a: &Action) -> bool {
    a.name == "tap"
        && a.fields.len() == 1
        && handoff(o).is_some_and(|dialog| dialog.permits(a.field("id")))
}

fn changes_default(o: &Observation, label: &str) -> bool {
    persistent(label)
        || !cancel(label)
            && o.controls.iter().any(|(id, c)| {
                c.checked == Some(true)
                    && has(
                        &compact(o.action_label(id).unwrap_or_default()),
                        &[
                            "记住",
                            "不再询问",
                            "设为默认",
                            "始终",
                            "remember",
                            "always",
                            "dontaskagain",
                            "don'taskagain",
                        ],
                    )
            })
}

pub(crate) fn action(a: &Action, o: &Observation, level: Level) -> Decision {
    if !handoff_target(o, a) {
        return Decision::Manual(TaskMessage::HandoffManual);
    }
    let label = compact(o.action_label(a.field("id")).unwrap_or_default());
    if level == Level::Full || level == Level::Smart && !changes_default(o, &label) {
        return Decision::Allow;
    }
    Decision::Confirm(confirmation(a, o))
}
