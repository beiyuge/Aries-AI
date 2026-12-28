//! Pure, per-run policy. Never share approvals between runs or infer consent from model text.
mod handoff;
mod smart;
pub use handoff::{Handoff, handoff, handoff_target};
pub use smart::{Impact, credential_request, impact};

use aries_core::TaskMessage;
use aries_core::{Action, Level, Observation};

#[derive(Debug, PartialEq, Eq)]
pub enum Decision {
    Allow,
    Confirm(TaskMessage),
    Manual(TaskMessage),
    Deny(TaskMessage),
}

const PRIVATE_PACKAGES: &[&str] = &[
    "com.android.contacts",
    "com.google.android.contacts",
    "com.android.dialer",
    "com.google.android.dialer",
    "com.tencent.mm",
    "com.tencent.mobileqq",
    "com.android.mms",
    "com.google.android.apps.messaging",
    "com.android.phone",
    "com.android.messaging",
    "com.eg.android.AlipayGphone",
    "com.google.android.apps.walletnfcrel",
    "com.android.email",
    "com.google.android.gm",
];
pub fn private_package(p: &str) -> bool {
    PRIVATE_PACKAGES.contains(&p)
}

const PROTECTED_PACKAGES: &[&str] = &[
    "com.android.systemui",
    "com.android.permissioncontroller",
    "com.google.android.permissioncontroller",
    "com.android.packageinstaller",
    "com.google.android.packageinstaller",
    "com.android.providers.telephony",
    "com.miui.securitycenter",
    "com.netease.mail.security",
];
pub fn protected_package(p: &str) -> bool {
    PROTECTED_PACKAGES.contains(&p)
}

fn credentials(s: &str) -> bool {
    let lower = s.to_ascii_lowercase();
    [
        "密码",
        "验证码",
        "安全码",
        "卡号",
        "动态口令",
        "password",
        "security code",
        "passcode",
        "cvv",
        "one-time code",
    ]
    .iter()
    .any(|k| lower.contains(k))
}

fn sensitive(s: &str) -> bool {
    credentials(s)
        || [
            "银行卡",
            "信用卡",
            "确认支付",
            "确认付款",
            "确认转账",
            "confirm payment",
        ]
        .iter()
        .any(|k| s.to_ascii_lowercase().contains(k))
}

/// Optional device-sourced excerpts have a smaller disclosure scope than the
/// current frame. Never include credentials, secret markers or payment text.
pub fn reportable(label: &str) -> bool {
    let lower = label.to_ascii_lowercase();
    !sensitive(label)
        && ![
            "bearer ",
            "sk-",
            "data:image/",
            "api_key",
            "api key",
            "token=",
            "密钥",
            "[[",
            "]]",
        ]
        .iter()
        .any(|marker| lower.contains(marker))
        && !label
            .split(|ch: char| !ch.is_ascii_digit())
            .any(|part| part.len() >= 6)
}

// These conditions already require a human decision on the critical tool.
// Preserve any independent instruction to ask about other steps.
fn without_scoped_conditions(text: &str) -> String {
    let mut s = smart::compact(text);
    for op in [
        "付款",
        "支付",
        "扣款",
        "转账",
        "发送消息",
        "发送",
        "发布",
        "转发",
        "删除",
    ] {
        if !s.contains(op) {
            continue;
        }
        for when in ["前", "时", "之前", "的时候"] {
            let prefix = format!("{op}{when}");
            if !s.contains(&prefix) {
                continue;
            }
            for ask in [
                "先问我",
                "先询问我",
                "让我确认",
                "我来确认",
                "等我确认",
                "手动确认",
                "先让我确认",
                "再问我",
                "再让我确认",
                "停下",
                "停止",
            ] {
                s = s
                    .replace(&format!("{prefix}{ask}"), "")
                    .replace(&format!("{prefix}请{ask}"), "");
            }
        }
        for avoid in ["不要自动", "禁止自动", "别自动"] {
            s = s.replace(&format!("{avoid}{op}"), "");
        }
    }
    s.replace("askbeforepaying", "")
        .replace("askmebeforepaying", "")
        .replace("askbeforesending", "")
        .replace("askmebeforesending", "")
}

/// An explicit request for human review takes precedence even over a
/// matching proposal. The reviewer must also check natural-language variants.
pub fn manual_requested(request: &str) -> bool {
    let compact = without_scoped_conditions(request);
    [
        "先问我",
        "先询问",
        "先征得",
        "先让我确认",
        "等我确认",
        "我来确认",
        "手动确认",
        "手动批准",
        "别自动",
        "不要自动",
        "禁止自动",
        "不要执行",
        "不要操作",
        "不要动手",
        "只做计划",
        "只给方案",
        "askmefirst",
        "askbefore",
        "waitformy",
        "donotexecute",
        "donotautomatically",
        "don'tautomatically",
        "manualconfirmation",
    ]
    .iter()
    .any(|marker| compact.contains(marker))
}

/// A reviewer can reduce ordinary confirmation prompts, never expand the
/// authority of a planner or substitute for a private-data consent prompt.
pub fn reviewable(text: &str) -> bool {
    let s = text.to_ascii_lowercase();
    reportable(text)
        && ![
            "支付",
            "付款",
            "转账",
            "充值",
            "授权",
            "权限",
            "发给",
            "发送",
            "转发",
            "发布",
            "分享",
            "删除",
            "移除",
            "清空",
            "注销",
            "卸载",
            "安装",
            "下单",
            "购买",
            "拨号",
            "拨打",
            "提交",
            "同意",
            "登录",
            "确认订单",
            "结账",
            "结算",
            "买入",
            "卖出",
            "清除",
            "恢复出厂",
            "抹掉",
            "格式化",
            "签约",
            "订阅",
            "发红包",
            "提现",
            "开通",
            "免密",
            "修改密码",
            "purchase",
            "buy",
            "pay",
            "transfer",
            "checkout",
            "order",
            "install",
            "delete",
            "remove",
            "erase",
            "submit",
            "post ",
            "publish",
            "send",
            "share",
            "call",
            "agree",
            "grant",
            "permission",
            "authorize",
            "sign in",
            "login",
            "subscribe",
        ]
        .iter()
        .any(|marker| s.contains(marker))
}

/// The task reviewer checks that the requested *unpaid* order matches the
/// user's instruction. It cannot approve a later debit or a combined pay button.
fn reviewable_clause(clause: &str) -> bool {
    if reviewable(clause) {
        return true;
    }
    let mut rest = without_scoped_conditions(clause);
    // Normalise the state of the order before checking the operation.
    // Keep any subsequent instruction to pay or enable automatic billing.
    for state in ["未付款", "未支付", "待付款", "待支付"] {
        rest = rest
            .replace(&format!("{state}的订单"), "订单")
            .replace(&format!("{state}订单"), "订单");
    }
    for order in [
        "创建订单",
        "建立订单",
        "提交订单",
        "确认订单",
        "生成订单",
        "下单",
        "购买",
        "结算",
        "结账",
        "到支付页面停下",
        "到支付页停下",
        "到付款页面停下",
        "到付款页停下",
        "停在付款前",
        "停在支付前",
        "停在支付页面",
        "停在付款页面",
        "停在支付页",
        "停在付款页",
        "仅下单",
        "不付款",
        "不支付",
        "不要付款",
        "不要支付",
        "placeanorder",
        "placeorder",
        "createorder",
        "submitorder",
        "confirmorder",
        "unpaidorder",
        "checkout",
        "buynow",
    ] {
        rest = rest.replace(order, "");
    }
    reviewable(&rest)
}

/// A prohibition is a constraint, not a request to perform that operation.
/// Recognize only whole, unambiguous clauses. The reviewer still receives the
/// unmodified request and device labels are always checked with reviewable().
pub fn reviewable_goal(text: &str) -> bool {
    reportable(text)
        && text
            .split(['。', '，', ',', '；', ';', '\n', '.', '！', '!'])
            .all(|clause| {
                let clause = clause.trim();
                reviewable_clause(clause)
                    || ["不要", "不得", "禁止", "不进行", "无需", "不"]
                        .iter()
                        .filter_map(|prefix| clause.strip_prefix(prefix))
                        .any(|rest| {
                            rest.split(['、', '或']).all(|op| {
                                matches!(
                                    op.trim(),
                                    "分享"
                                        | "删除"
                                        | "发送"
                                        | "转发"
                                        | "发布"
                                        | "付款"
                                        | "支付"
                                        | "下单"
                                        | "购买"
                                        | "提交"
                                )
                            })
                        })
            })
}

/// The legacy preference can only opt ordinary, read-only goals into a home countdown.
/// It never supplies the answer to an in-run prompt.
pub fn can_use_countdown(goal: &str) -> bool {
    let s = goal.trim().to_ascii_lowercase();
    [
        "打开", "查看", "浏览", "查找", "搜索", "查询", "看看", "open ", "view ", "search ",
    ]
    .iter()
    .any(|v| s.starts_with(v))
        && !sensitive(&s)
        && !PRIVATE_PACKAGES
            .iter()
            .chain(PROTECTED_PACKAGES)
            .any(|p| s.contains(&p.to_ascii_lowercase()))
        && ![
            "支付",
            "付款",
            "转账",
            "发送",
            "发给",
            "转发",
            "删除",
            "下单",
            "修改",
            "设置为",
            "下载",
            "安装",
            "购买",
            "提交",
            "发布",
            "保存",
            "授权",
            "权限",
            "登录",
            "拨打",
            "通讯录",
            "短信",
            "微信",
            "邮箱",
            "联系人",
            "银行",
            "payment",
            "send",
            "transfer",
            "install",
            "delete",
            "login",
            "submit",
            "buy",
            "grant",
            "permission",
            "password",
            "account",
            "bank",
            "gmail",
            "wechat",
            "alipay",
            "contacts",
            "wallet",
            "message",
            "dialer",
            "call_api",
        ]
        .iter()
        .any(|k| s.contains(k))
}

pub fn read(obs: &Observation, level: Level, cloud: bool, consented: bool) -> Decision {
    if obs.system_window {
        return if handoff(obs).is_some() {
            Decision::Allow
        } else {
            Decision::Manual(TaskMessage::SystemManual)
        };
    }
    // Navigation labels such as “Passwords & accounts” on the settings index are not
    // evidence of a secret input. Password widgets are checked across the whole tree.
    let content = obs
        .text
        .to_ascii_lowercase()
        .replace("passwords & accounts", "")
        .replace("passwords and accounts", "")
        .replace("密码和帐号", "")
        .replace("密码和账号", "")
        .replace("密码与账号", "")
        .replace("密码与安全", "")
        .replace("密码、通行密钥和账号", "");
    if obs.protected
        || protected_package(&obs.package)
        || (if level == Level::Smart {
            credentials(&content) || content.contains("银行卡") || content.contains("信用卡")
        } else if level == Level::Full {
            credentials(&content)
        } else {
            sensitive(&content)
        })
        || [
            "允许访问此设备",
            "授予此权限",
            "无障碍权限",
            "安装此应用",
            "允许该应用",
            "allow access to",
        ]
        .iter()
        .any(|p| content.contains(p))
    {
        return Decision::Manual(TaskMessage::ProtectedManual);
    }
    // Full is selected explicitly by the user, never by model output or the countdown.
    // Protected surfaces and secrets remain outside the normal device action interface.
    if level == Level::Full {
        return Decision::Allow;
    }
    if !consented
        && ((cloud && private_package(&obs.package))
            || (level == Level::Cautious
                && (private_package(&obs.package) || obs.package == "com.android.settings")))
    {
        return Decision::Confirm(TaskMessage::ConfirmRead {
            package: obs.package.clone(),
            cloud,
        });
    }
    Decision::Allow
}

// A "Clock" label in a third-party app or an alarm time/switch never
// establishes navigation. Match just the tabs of known system clock apps.
fn clock_tab(package: &str, target: &str, details: &str) -> bool {
    matches!(
        package,
        "com.android.deskclock"
            | "com.google.android.deskclock"
            | "com.sec.android.app.clockpackage"
            | "com.huawei.deskclock"
            | "com.coloros.alarmclock"
    ) && [
        "闹钟",
        "时钟",
        "世界时钟",
        "计时器",
        "秒表",
        "alarm",
        "alarms",
        "clock",
        "world clock",
        "timer",
        "stopwatch",
    ]
    .iter()
    .any(|s| target.eq_ignore_ascii_case(s))
        && ![
            "设置闹钟",
            "添加",
            "修改",
            "创建",
            "开启",
            "启用",
            "关闭",
            "停用",
            "取消",
            "开关",
            "set alarm",
            "set an alarm",
            "add",
            "edit",
            "create",
            "enable",
            "disable",
            "toggle",
            "cancel",
        ]
        .iter()
        .any(|k| details.contains(k))
}

// Labels and model-supplied text are untrusted. Keep them on one line, outside
// the trusted question, and make truncation explicit.
fn excerpt(text: &str, max: usize) -> String {
    let mut chars = text.chars().map(|c| match c {
        '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}' | '\u{2028}' | '\u{2029}' => ' ',
        '「' | '」' => '"',
        c if c.is_control() => ' ',
        _ => c,
    });
    let mut result: String = chars.by_ref().take(max).collect();
    if chars.next().is_some() {
        result.push('…');
    }
    result
}

pub fn action(a: &Action, obs: &Observation, level: Level, visited: bool) -> Decision {
    let pkg = if a.name == "launch" {
        a.field("package")
    } else {
        &obs.package
    };
    if obs.system_window && a.name != "launch" {
        return handoff::action(a, obs, level);
    }
    if protected_package(pkg) {
        return Decision::Deny(TaskMessage::SystemDenied);
    }
    if a.name == "launch" {
        if level == Level::Cautious
            && !visited
            && (pkg == "com.android.settings" || private_package(pkg))
        {
            return Decision::Confirm(TaskMessage::ConfirmLaunch {
                package: pkg.to_owned(),
            });
        }
        return Decision::Allow;
    }
    if obs.protected {
        return Decision::Manual(TaskMessage::SensitiveManual);
    }
    // Validation, target binding and replay prevention are independent of the approval preference.
    if level == Level::Full {
        return Decision::Allow;
    }
    if level == Level::Smart
        && matches!(
            a.name.as_str(),
            "tap" | "longpress" | "doubletap" | "type" | "swipe"
        )
    {
        return impact(a, obs).decision(a, obs);
    }
    if matches!(a.name.as_str(), "back" | "home")
        || (a.name == "scroll" && a.list.is_some())
        || (a.name == "swipe"
            && aries_core::gesture::Swipe::plan(a, obs.width, obs.height)
                .is_ok_and(|p| p.scroll.is_some()))
    {
        return Decision::Allow;
    }
    let target = obs.action_label(a.field("id")).unwrap_or("");
    let details =
        format!("{} {} {}", a.field("desc"), a.field("description"), target).to_ascii_lowercase();
    if sensitive(&details)
        || sensitive(a.field("text"))
        || [
            "支付",
            "付款",
            "转账",
            "授权",
            "安装应用",
            "payment",
            "confirm transfer",
        ]
        .iter()
        .any(|s| details.contains(s))
    {
        return Decision::Manual(TaskMessage::SensitiveAction);
    }
    // A coordinate or an icon alone does not prove a button's effect. Never
    // classify it as navigation merely because a model calls it 'view'.
    let editing = a.name == "type";
    let consequential = [
        "发送", "提交", "删除", "清空", "发布", "下单", "购买", "拨号", "保存", "分享", "转发",
        "移除", "同意", "send", "submit", "delete", "publish", "order", "save", "share", "call",
    ]
    .iter()
    .any(|k| details.contains(k));
    let identified_nav = a.name == "tap"
        && !target.is_empty()
        && obs
            .targets
            .get(a.field("id"))
            .is_some_and(|label| label == target)
        && ([
            "返回",
            "详情",
            "搜索",
            "查看更多",
            "下一页",
            "上一页",
            "帮助",
            "关于",
            "back",
            "search",
            "details",
        ]
        .iter()
        .any(|s| target.trim().eq_ignore_ascii_case(s))
            || (level != Level::Cautious && clock_tab(pkg, target.trim(), &details)));
    if !consequential
        && (identified_nav
            || (editing
                && level == Level::Convenient
                && !private_package(pkg)
                && pkg != "com.android.settings"
                && obs.focused
                && !a.field("text").contains(['\n', '\r'])))
    {
        return Decision::Allow;
    }
    if a.name == "save_alarm" {
        let Some(time) = obs
            .picker
            .as_ref()
            .filter(|p| p.adding && p.can_save_once && p.key == a.field("key"))
            .and_then(|p| p.selected())
        else {
            return Decision::Deny(TaskMessage::AlarmSaveUnverified);
        };
        return Decision::Confirm(TaskMessage::ConfirmSave {
            package: pkg.to_owned(),
            time: time.to_string(),
        });
    }
    if a.name == "set_time" {
        let Some(time) = aries_core::clock::Time::parse(a) else {
            return Decision::Deny(TaskMessage::AlarmInvalidTime);
        };
        return Decision::Confirm(TaskMessage::ConfirmTime {
            package: pkg.to_owned(),
            time: time.to_string(),
        });
    }
    Decision::Confirm(confirmation(a, obs))
}

/// Only device facts appear in a prompt. A model-declared final action
/// needs confirmation even when its label resembles a navigation button.
pub fn confirmation(a: &Action, obs: &Observation) -> TaskMessage {
    action_prompt(a, obs, None)
}

fn action_prompt(
    a: &Action,
    obs: &Observation,
    warning: Option<aries_core::task::Warning>,
) -> TaskMessage {
    use aries_core::task::{Input, Target};
    let input = match a.name.as_str() {
        "type" => Input::Type {
            text: excerpt(a.field("text"), 80),
        },
        "longpress" => Input::LongPress,
        "doubletap" => Input::DoubleTap,
        "tap" => Input::Tap,
        "swipe" => Input::Swipe {
            start: a.field("start").to_owned(),
            end: a.field("end").to_owned(),
        },
        _ => Input::Other,
    };
    let label = excerpt(obs.action_label(a.field("id")).unwrap_or(""), 40);
    let target = if !label.is_empty() {
        Target::Label(label)
    } else if !a.field("element").is_empty() {
        Target::Position(a.field("element").to_owned())
    } else {
        Target::None
    };
    TaskMessage::ConfirmAction {
        package: obs.package.clone(),
        input,
        target,
        warning,
    }
}
