//! Match a complete one-off alarm request. Android normalizes Unicode and
//! binds relative days to the user's local calendar before any confirmation.
use aries_core::clock::Time;
use regex_lite::Regex;
use serde::Serialize;
use std::sync::LazyLock;

#[derive(Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Alarm {
    pub time: Option<Time>,
    pub day: Option<u8>,
    pub verify_list: bool,
}

const PERIOD: &str = r"(?:凌晨|早上|早晨|上午|中午|下午|傍晚|晚上)";
const NUMBER: &str = r"(?:[0-9]{1,2}|[零〇一二两三四五六七八九十]{1,3})";
const APP: &str = r"(?:(?:用|使用|在)(?:系统|手机(?:自带的?)?)?时钟(?:应用)?(?:里|中)?)?";
static OPEN: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(r"^请?(?:帮我|给我)?(?:打开|进入)(?:(?:手机|系统)(?:自带)?的?)?(?:时钟|闹钟)(?:应用|App|APP)?(?:后)?,?(?:然后|并且|并|再)?").unwrap()
});
fn clock_pattern() -> String {
    format!(r"(?:[0-9]{{1,2}}:[0-9]{{2}}|{NUMBER}[点时](?:整|钟|半|一刻|三刻|{NUMBER}分?)?)")
}
static TIME: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(&format!(r"^(今天|明天)?({PERIOD})?({})?$", clock_pattern())).unwrap()
});
static COMMAND: LazyLock<Regex> = LazyLock::new(|| {
    // Day, period and clock may occur in three positions. Revalidate their
    // concatenation so two complete times or days can never be merged.
    let slot = format!(r"((?:今天|明天)?{PERIOD}?{}?)", clock_pattern());
    Regex::new(&format!(
        r"^请?(?:帮我|给我|我想|帮忙|麻烦)?{APP}在?{slot}(?:设置|设定|预定|新建|创建|添加|定|订|设|加)(?:一下)?(?:一个|个)?在?{slot}的?闹[钟铃][,:]?(?:定在|设为|设在|时间[是为]?:?|设置在)?{slot}吧?[。!]*$"
    )).unwrap()
});
static VERIFY: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(concat!(
        r"^(?:进入闹钟(?:页面|列表|页)?,?)?(?:新建|添加|创建)(?:一个|个)?闹钟,?",
        r"(?:时间)?(?:设置为|设为|为|定在|设置在)?([^,]+?),?",
        r"(?:重复(?:方式)?(?:设置为|设为|为)?(?:仅一次|只响一次|仅响一次|不重复)(?:\(不重复\))?,?)?",
        r"保存(?:后|并|,)?(?:返回|回到)闹钟列表,?(?:再|并|并且)?(?:确认|核实)(?:该|这个)?闹钟已(?:创建|添加|保存)(?:成功)?[。!]*$"
    )).unwrap()
});

pub fn parse(raw: &str, editor: bool) -> Option<Alarm> {
    let limit = if editor { 128 } else { 96 };
    if raw.len() > 1024 || !raw.contains('闹') || raw.encode_utf16().count() > limit {
        return None;
    }
    let compact: String = raw.chars().filter(|c| !c.is_whitespace()).collect();
    let text = compact
        .replace("今早", "今天早上")
        .replace("明早", "明天早上")
        .replace("今晚", "今天晚上")
        .replace("明晚", "明天晚上");
    let mut command = text.as_str();
    if editor {
        if let Some(prefix) = OPEN.find(command) {
            command = &command[prefix.end()..];
        }
        if let Some(verified) = VERIFY.captures(command) {
            return slots(&verified[1], true).filter(|alarm| alarm.time.is_some());
        }
    }
    let parts = COMMAND.captures(command)?;
    let when = format!("{}{}{}", &parts[1], &parts[2], &parts[3]);
    slots(&when, false).filter(|alarm| !editor || alarm.time.is_some())
}

fn slots(input: &str, verify_list: bool) -> Option<Alarm> {
    let parts = TIME.captures(input)?;
    let day = parts.get(1).map(|v| u8::from(v.as_str() == "明天"));
    let period = parts.get(2).map_or("", |v| v.as_str());
    let time = match parts.get(3) {
        None => None,
        Some(v) => Some(clock(v.as_str(), period)?),
    };
    Some(Alarm {
        time,
        day,
        verify_list,
    })
}

fn clock(value: &str, period: &str) -> Option<Time> {
    let (prefix, suffix) = value.split_once([':', '点', '时'])?;
    let hour = number(prefix)?;
    let minute = match suffix {
        "" | "整" | "钟" => 0,
        "一刻" => 15,
        "半" => 30,
        "三刻" => 45,
        _ => number(suffix.trim_end_matches('分'))?,
    };
    let hour = match (period, hour) {
        ("", h)
        | ("凌晨" | "早上" | "早晨" | "上午", h @ 0..=11)
        | ("中午", h @ 11..=14)
        | ("下午" | "傍晚" | "晚上", h @ 13..=23) => h,
        ("中午", h @ 1..=2) | ("下午" | "傍晚" | "晚上", h @ 1..=11) => h + 12,
        _ => return None,
    };
    let time = Time { hour, minute };
    time.valid().then_some(time)
}

fn number(value: &str) -> Option<u8> {
    if let Ok(number) = value.parse() {
        return Some(number);
    }
    let digit = |c: char| {
        "零一二三四五六七八九"
            .chars()
            .position(|n| n == c)
            .map(|i| i as u8)
    };
    let normalized = value.replace('两', "二").replace('〇', "零");
    match normalized.chars().collect::<Vec<_>>().as_slice() {
        ['十'] => Some(10),
        [n] | ['零', n] => digit(*n),
        ['十', n] => Some(10 + digit(*n)?),
        [t, '十', ones @ ..] if ones.len() <= 1 => {
            let tens = digit(*t).filter(|n| *n != 0)?;
            let ones = if ones.is_empty() { 0 } else { digit(ones[0])? };
            Some(10 * tens + ones)
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn single_request_is_distinct_from_editor_and_verification() {
        let goal = "打开手机的时钟应用,进入闹钟页面,新建一个闹钟,时间设置为明天上午10点,重复方式设为仅一次(不重复),保存后返回闹钟列表并确认该闹钟已创建";
        assert_eq!(parse(goal, false), None);
        assert_eq!(
            parse(goal, true),
            Some(Alarm {
                day: Some(1),
                time: Some(Time {
                    hour: 10,
                    minute: 0
                }),
                verify_list: true
            })
        );
        for changed in [
            goal.replace("新建", "编辑"),
            goal.replace("明天", "后天"),
            goal.replace("仅一次(不重复)", "每天"),
            goal.replace("10点", "25点"),
            goal.replace("保存后", "不要保存后"),
            format!("{goal},再删除其他闹钟"),
        ] {
            assert_eq!(parse(&changed, true), None, "{changed}");
        }
        assert_eq!(parse("定个闹钟", false).unwrap().time, None);
        assert_eq!(parse("设置闹钟", true), None);
        assert_eq!(
            parse("打开时钟再定个晚上七点的闹钟", true).unwrap().time,
            Some(Time {
                hour: 19,
                minute: 0
            })
        );
    }

    #[test]
    fn accepts_one_time_across_slots_but_rejects_multiple_commands() {
        for text in [
            "明天早上设个七点半的闹钟",
            "定个闹钟,时间是明早7:30",
            "帮我设置一个明天早上七点三十的闹钟",
        ] {
            let alarm = parse(text, false).unwrap();
            assert_eq!(
                alarm.time,
                Some(Time {
                    hour: 7,
                    minute: 30
                })
            );
            assert_eq!(alarm.day, Some(1));
        }
        for text in [
            "明天设今天7点的闹钟",
            "不要设个闹钟",
            "每天定个闹钟",
            "定个闹钟并发消息",
            "定个七点的闹钟八点",
            "定个闹钟下午12点",
            "设个闹钟25:59",
        ] {
            assert_eq!(parse(text, false), None, "{text}");
        }
    }
}
