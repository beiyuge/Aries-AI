//! Smart mode evaluates the immediate effect of the proposed input. A
//! shopping task can involve dozens of controls before any money moves.
use super::{Action, Decision, Observation, action_prompt, credentials};
use aries_core::TaskMessage;
use aries_core::gesture::{Pixel, Swipe};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Default)]
pub enum Impact {
    #[default]
    Ordinary,
    Send,
    Pay,
    Grant,
    Destructive,
    Credential,
}

impl Impact {
    pub fn decision(self, a: &Action, o: &Observation) -> Decision {
        use aries_core::task::Warning;
        let warning = match self {
            Self::Ordinary => return Decision::Allow,
            Self::Credential => {
                return Decision::Manual(TaskMessage::CredentialManual);
            }
            Self::Send => Warning::Send,
            Self::Pay => Warning::Pay,
            Self::Grant => Warning::Grant,
            Self::Destructive => Warning::Destructive,
        };
        Decision::Confirm(action_prompt(a, o, Some(warning)))
    }
}

pub(crate) fn compact(s: &str) -> String {
    s.chars()
        .filter_map(|c| match c {
            c if c.is_whitespace() || c.is_control() => None,
            '\u{200b}'..='\u{200f}'
            | '\u{202a}'..='\u{202e}'
            | '\u{2066}'..='\u{2069}'
            | '\u{feff}' => None,
            '！'..='～' => char::from_u32(c as u32 - 0xfee0).map(|v| v.to_ascii_lowercase()),
            _ => Some(c.to_ascii_lowercase()),
        })
        .collect()
}

fn has(s: &str, markers: &[&str]) -> bool {
    markers.iter().any(|m| s.contains(m))
}

fn payment(s: &str) -> bool {
    // A status, a payment-method picker or an unpaid order is not a charge.
    let s = [
        "待支付",
        "待付款",
        "未支付",
        "未付款",
        "取消支付",
        "取消付款",
        "暂不支付",
        "无需支付",
        "货到付款",
        "支付方式",
        "付款方式",
        "支付详情",
        "支付记录",
        "支付设置",
        "支付宝",
        "paymentmethod",
        "unpaid",
        "cancelpayment",
    ]
    .into_iter()
    .fold(std::borrow::Cow::Borrowed(s), |s, word| {
        if s.contains(word) {
            std::borrow::Cow::Owned(s.replace(word, ""))
        } else {
            s
        }
    });
    has(
        &s,
        &[
            "支付",
            "付款",
            "扣款",
            "转账",
            "打款",
            "汇款",
            "充值",
            "提现",
            "发红包",
            "免密下单",
            "自动续费",
            "签约扣费",
            "购买并扣费",
            "立即扣费",
            "buywithoneclick",
            "confirmpayment",
            "confirmpay",
            "andpay",
            "&pay",
            "paynow",
            "paywith",
            "payfor",
            "sendmoney",
            "transfermoney",
            "confirmtransfer",
        ],
    ) || matches!(s.as_ref(), "pay" | "payment" | "transfer")
        || s.strip_prefix("pay").is_some_and(|amount| {
            amount.starts_with(|c: char| c.is_ascii_digit() || "¥$€£₹".contains(c))
        })
}

fn immediate(label: &str) -> Impact {
    let s = compact(label);
    if credentials(&s)
        || has(
            &s,
            &[
                "passcode",
                "securitycode",
                "one-timecode",
                "动态码",
                "口令",
                "私钥",
                "助记词",
            ],
        )
        || matches!(s.as_str(), "pin" | "otp")
    {
        return Impact::Credential;
    }
    if matches!(
        s.as_str(),
        "发送记录"
            | "已发送"
            | "发送设置"
            | "清空输入"
            | "清空输入框"
            | "清空搜索框"
            | "清空搜索词"
            | "支付帮助"
            | "付款记录"
            | "支付管理"
            | "支付安全"
            | "取消发送"
            | "取消订单"
            | "订单详情"
            | "转账记录"
            | "取消授权"
            | "授权管理"
            | "发消息"
            | "写消息"
            | "撰写邮件"
            | "newmessage"
            | "compose"
            | "paymenthistory"
    ) {
        return Impact::Ordinary;
    }
    if payment(&s) {
        return Impact::Pay;
    }
    if has(
        &s,
        &[
            "发送",
            "发给",
            "发出消息",
            "转发",
            "发布",
            "发表",
            "发帖",
            "发朋友圈",
            "分享给",
            "立即分享",
            "群发",
            "拨打",
            "拨号",
            "呼叫",
            "sendmessage",
            "sendnow",
            "sendto",
            "sendemail",
            "replyall",
            "publish",
            "forwardto",
            "sharewith",
            "postnow",
        ],
    ) || s
        .strip_prefix("send")
        .is_some_and(|suffix| suffix.starts_with(|c: char| c.is_ascii_digit() || c == '('))
        || matches!(
            s.as_str(),
            "分享"
                | "回复"
                | "发出"
                | "提交评论"
                | "send"
                | "sendmail"
                | "reply"
                | "share"
                | "post"
                | "call"
                | "dial"
                | "forward"
        )
    {
        return Impact::Send;
    }
    if has(
        &s,
        &[
            "授权",
            "授予",
            "允许访问",
            "允许安装",
            "安装应用",
            "确认安装",
            "允许所有",
            "允许使用相机",
            "允许使用麦克风",
            "开启无障碍",
            "关闭安全",
            "设为默认",
            "grantpermission",
            "allowaccess",
            "authorize",
            "allowinstallation",
        ],
    ) || matches!(
        s.as_str(),
        "安装" | "install" | "grant" | "alwaysallow" | "始终允许"
    ) {
        return Impact::Grant;
    }
    if has(
        &s,
        &[
            "删除",
            "清空",
            "注销",
            "恢复出厂",
            "抹掉",
            "格式化",
            "卸载",
            "彻底移除",
            "delete",
            "eraseall",
            "factoryreset",
            "uninstall",
        ],
    ) {
        return Impact::Destructive;
    }
    Impact::Ordinary
}

// Match the code label, including common field suffixes, without blocking
// a search for "hotpot". Check before and after whitespace folding.
fn otp_marker(text: &str) -> bool {
    text.split(|c: char| !c.is_ascii_alphabetic()).any(|word| {
        word.starts_with("otp")
            || word.ends_with("otp")
            || has(
                word,
                &[
                    "otpcode",
                    "otpinput",
                    "otptoken",
                    "otppassword",
                    "otpverification",
                ],
            )
    })
}

/// An approval question must be replaced by an actual, bound tool call.
/// Do not ask the user to type a credential into a conversation.
pub fn credential_request(text: &str) -> bool {
    let otp = otp_marker(&text.to_ascii_lowercase());
    let text = compact(text);
    (credentials(&text)
        || otp
        || otp_marker(&text)
        || has(
            &text,
            &["securitycode", "passcode", "助记词", "动态码", "口令"],
        ))
        && has(
            &text,
            &[
                "输入",
                "提供",
                "告诉",
                "填写",
                "发给我",
                "发送给我",
                "是多少",
                "验证码",
                "enter",
                "provide",
                "type",
                "give",
                "share",
                "what",
            ],
        )
}

fn is_order(s: &str) -> bool {
    has(
        s,
        &[
            "下单",
            "提交订单",
            "创建订单",
            "建立订单",
            "确认订单",
            "生成订单",
            "立即购买",
            "placeorder",
            "createorder",
            "submitorder",
            "confirmorder",
            "buynow",
        ],
    )
}

fn context(o: &Observation, label: &str) -> Impact {
    // Use dialog wording only for a matching affirmative/opaque control.
    // Never taint every action with a risk mentioned elsewhere on a page.
    let s = compact(label);
    let generic = matches!(
        s.as_str(),
        "" | "确定"
            | "确认"
            | "继续"
            | "好"
            | "是"
            | "允许"
            | "同意"
            | "提交"
            | "完成"
            | "下一步"
            | "ok"
            | "confirm"
            | "yes"
            | "allow"
            | "accept"
            | "continue"
            | "submit"
            | "done"
    );
    if !generic && !is_order(&s) {
        return Impact::Ordinary;
    }
    let labels = o
        .targets
        .iter()
        .map(|(id, text)| (o.controls.get(id), text));
    for (control, raw) in std::iter::once((None, &o.text)).chain(labels) {
        if raw.is_empty() || control.is_some_and(|c| c.checked == Some(false)) {
            continue;
        }
        let t = compact(raw);
        if !has(
            &t,
            &[
                "未开通",
                "未开启",
                "不开启",
                "已关闭",
                "不使用",
                "不会扣款",
                "不开通",
                "立即开通",
                "点击开通",
                "无需扣款",
                "已取消",
            ],
        ) && has(
            &t,
            &[
                "免密支付",
                "免密付款",
                "免密下单",
                "自动扣款",
                "自动付款",
                "直接扣款",
                "下单即扣",
                "下单即付",
                "取消后扣费",
                "签约扣款",
                "自动续费",
                "autopay",
                "automaticpayment",
                "autodebit",
                "oneclickpayment",
            ],
        ) {
            return Impact::Pay;
        }
        // A sibling button (including one labelled by a passive child)
        // is not a dialog prompt for this input. A real hit on that
        // button is evaluated independently by control_impact.
        if !generic || control.is_some_and(|c| c.clickable || c.editable || c.long_clickable) {
            continue;
        }
        if has(
            &t,
            &[
                "确认支付",
                "确认付款",
                "确认转账",
                "是否支付",
                "是否付款",
                "立即支付",
                "立即付款",
                "支付金额",
                "将扣款",
                "支付此订单",
                "confirmpayment",
                "confirmtransfer",
                "paynow",
            ],
        ) && !o
            .controls
            .values()
            .any(|c| c.clickable && c.caption.as_ref() == Some(raw))
        {
            return Impact::Pay;
        }
        if has(
            &t,
            &[
                "是否发送",
                "确定发送",
                "确认发送",
                "是否发布",
                "确认发布",
                "确定发布",
                "是否分享",
                "是否转发",
                "确认转发",
                "是否拨打",
                "sendthis",
                "sendmessage?",
                "confirmsend",
                "publishnow",
            ],
        ) {
            return Impact::Send;
        }
        if has(
            &t,
            &[
                "是否删除",
                "确认删除",
                "确定删除",
                "不可撤销",
                "无法恢复",
                "permanentlydelete",
                "confirmdelete",
            ],
        ) {
            return Impact::Destructive;
        }
        if has(
            &t,
            &[
                "请求访问",
                "申请权限",
                "是否授权",
                "授予权限",
                "获取你的",
                "允许访问",
                "安装此应用",
                "allowaccess",
                "grantpermission",
            ],
        ) {
            return Impact::Grant;
        }
    }
    Impact::Ordinary
}

// An icon can have no visible text. Only recognise specific action
// identifiers; strings such as "order_status" or "payment_method" are inert.
pub(super) fn control_impact(o: &Observation, id: &str) -> Impact {
    let label = o.action_label(id).unwrap_or_default();
    let primary = immediate(label);
    let Some(c) = o.controls.get(id) else {
        return primary;
    };
    let hint = c
        .action_hint
        .as_deref()
        .unwrap_or_default()
        .to_ascii_lowercase()
        .replace(['_', '-'], "");
    let hint = hint
        .strip_prefix("btn")
        .or_else(|| hint.strip_prefix("iv"))
        .unwrap_or(&hint);
    let hint = hint
        .strip_suffix("button")
        .or_else(|| hint.strip_suffix("btn"))
        .unwrap_or(hint);
    let secondary = c.description.as_deref().map(immediate).unwrap_or_default();
    if primary == Impact::Credential
        || secondary == Impact::Credential
        || matches!(
            hint,
            "password" | "passwordinput" | "passcode" | "otp" | "pinentry" | "verificationcode"
        )
    {
        return Impact::Credential;
    }
    if primary != Impact::Ordinary {
        return primary;
    }
    if secondary != Impact::Ordinary {
        return secondary;
    }
    match hint {
        "send" | "sendmsg" | "sendmessage" | "sendmail" | "publish" | "sendcomment"
        | "sendpost" => Impact::Send,
        "pay" | "paynow" | "confirmpay" | "confirmpayment" | "submitpayment" | "transfermoney" => {
            Impact::Pay
        }
        "authorize" | "grantpermission" | "allowpermission" => Impact::Grant,
        "delete" | "deleteforever" | "eraseall" => Impact::Destructive,
        _ => Impact::Ordinary,
    }
}

fn at(o: &Observation, a: &Action) -> Option<Pixel> {
    if a.fields.contains_key("element") {
        return Pixel::plan(a.field("element"), o.width, o.height).ok();
    }
    let [l, t, r, b] = o.controls.get(a.field("id"))?.bounds?;
    Some(Pixel {
        x: u32::try_from(l.midpoint(r)).ok()?,
        y: u32::try_from(t.midpoint(b)).ok()?,
    })
}

pub fn impact(a: &Action, o: &Observation) -> Impact {
    let id = a.field("id");
    let label = o.action_label(id).unwrap_or_default();
    match a.name.as_str() {
        "type" => {
            // Typing a draft is distinct from pressing Send. Never quote
            // credentials in a confirmation or send them to the reviewer.
            if control_impact(o, id) == Impact::Credential
                || credentials(a.field("text"))
                || o.controls.iter().any(|(id, c)| {
                    c.focused && c.editable && control_impact(o, id) == Impact::Credential
                })
            {
                return Impact::Credential;
            }
            if a.field("text").contains(['\n', '\r'])
                && o.targets.values().any(|s| immediate(s) == Impact::Send)
            {
                return Impact::Send;
            }
            return Impact::Ordinary;
        }
        "tap" | "longpress" | "doubletap" => {}
        "swipe" => {
            // Regular scrolling remains silent even with a payment button
            // pinned to the bottom of the screen.
            if Swipe::plan(a, o.width, o.height).is_ok_and(|p| p.scroll.is_some()) {
                return Impact::Ordinary;
            }
            for raw in o.targets.values() {
                let s = compact(raw);
                if has(&s, &["滑动支付", "滑动付款", "滑动转账", "slidetopay"]) {
                    return Impact::Pay;
                }
                if has(&s, &["滑动发送", "slidetosend"]) {
                    return Impact::Send;
                }
            }
            return Impact::Ordinary;
        }
        _ => return Impact::Ordinary,
    }
    let direct = control_impact(o, id);
    if direct != Impact::Ordinary {
        return direct;
    }
    // A passive child ID or a coordinate must not bypass its enclosing
    // button. Check all actionable hits instead of trusting a claimed intent.
    if let Some(p) = at(o, a) {
        for (other, c) in &o.controls {
            if other == id || c.disabled || !(c.clickable || c.long_clickable || c.editable) {
                continue;
            }
            if c.bounds.is_some_and(|[l, t, r, b]| {
                (l..r).contains(&(p.x as i32)) && (t..b).contains(&(p.y as i32))
            }) {
                let hit = o.action_label(other).unwrap_or_default();
                let risk = control_impact(o, other);
                if risk != Impact::Ordinary {
                    return risk;
                }
                let risk = context(o, hit);
                if risk != Impact::Ordinary {
                    return risk;
                }
            }
        }
    }
    context(o, label)
}
