//! Decide what a proposed task means before probing permissions or opening a
//! model session. Android supplies a normalized goal and a local wall-clock
//! minute. It binds calendar dates and rechecks the occurrence at dispatch.
use crate::alarm::{self, Alarm};
use aries_core::Level;
use serde::{Deserialize, Serialize};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct Request {
    goal: String,
    background: Option<bool>,
    inspection: bool,
    minute: u16,
    level: Level,
}

#[derive(Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
enum Path {
    SystemAlarm,
    Screen,
    VerifyAlarm,
    WrongOccurrence,
}

#[derive(Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
enum Start {
    Manual,
    Countdown,
    Review,
    Immediate,
}

#[derive(Debug, Serialize)]
pub struct Plan {
    path: Path,
    alarm: Option<Alarm>,
    start: Start,
}

impl Request {
    pub fn resolve(self) -> Option<Plan> {
        if self.minute >= 1440 {
            return None;
        }
        // Inspection scope always wins over words resembling an alarm command.
        // A background request must never open the foreground system editor.
        let system = !self.inspection && self.background != Some(true);
        let (path, alarm) = if system && let Some(alarm) = alarm::parse(&self.goal, false) {
            (Path::SystemAlarm, Some(alarm))
        } else if !self.inspection
            && let Some(alarm) = alarm::parse(&self.goal, true)
        {
            let time = alarm.time?;
            let minute = u16::from(time.hour) * 60 + u16::from(time.minute);
            let day = u8::from(minute <= self.minute);
            let path = if alarm.day.is_some_and(|target| day != target) {
                Path::WrongOccurrence
            } else if alarm.verify_list {
                Path::VerifyAlarm
            } else {
                Path::Screen
            };
            (path, Some(alarm))
        } else {
            (Path::Screen, None)
        };

        // This is eligibility only. The host must also have a live, visible,
        // unchanged proposal and the user's auto-start preference enabled.
        let start = match path {
            Path::WrongOccurrence => Start::Manual,
            _ if self.level == Level::Full => Start::Immediate,
            _ if self.level == Level::Smart => Start::Review,
            Path::Screen if alarm.is_none() && aries_policy::can_use_countdown(&self.goal) => {
                Start::Countdown
            }
            _ => Start::Manual,
        };
        Some(Plan { path, alarm, start })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn request(goal: &str) -> Request {
        Request {
            goal: goal.into(),
            background: None,
            inspection: false,
            minute: 11 * 60 + 37,
            level: Level::Balanced,
        }
    }

    #[test]
    fn scoped_and_background_calls_cannot_use_the_system_handoff() {
        let goal = "定个明早7点的闹钟";
        let local = request(goal).resolve().unwrap();
        assert_eq!(local.path, Path::SystemAlarm);
        assert_eq!(local.start, Start::Manual);
        for background in [None, Some(false), Some(true)] {
            let mut check = request(goal);
            check.background = background;
            check.inspection = true;
            let plan = check.resolve().unwrap();
            assert!(plan.alarm.is_none());
            assert_eq!(plan.path, Path::Screen);
        }
        let mut isolated = request(goal);
        isolated.background = Some(true);
        let plan = isolated.resolve().unwrap();
        assert_eq!(plan.path, Path::Screen);
        assert!(plan.alarm.is_some());
        assert_eq!(plan.start, Start::Manual);
    }

    #[test]
    fn verified_clock_flow_requires_a_representable_next_occurrence() {
        let goal = "打开手机的时钟应用,进入闹钟页面,新建一个闹钟,时间设置为明天上午10点,重复方式设为仅一次(不重复),保存后返回闹钟列表并确认该闹钟已创建";
        let plan = request(goal).resolve().unwrap();
        assert_eq!(plan.path, Path::VerifyAlarm);
        assert_eq!(plan.start, Start::Manual);
        for (minute, path) in [(599, Path::WrongOccurrence), (600, Path::VerifyAlarm)] {
            let mut check = request(goal);
            check.minute = minute;
            check.level = Level::Full;
            let plan = check.resolve().unwrap();
            assert_eq!(plan.path, path);
            assert_eq!(
                plan.start == Start::Immediate,
                path != Path::WrongOccurrence
            );
        }
        let mut invalid = request(goal);
        invalid.minute = 1440;
        assert!(invalid.resolve().is_none());
    }

    #[test]
    fn countdown_is_for_ordinary_goals_and_full_must_be_explicit() {
        let ordinary = request("打开设置").resolve().unwrap();
        assert_eq!(ordinary.start, Start::Countdown);
        for goal in [
            "打开应用并转账",
            "打开时钟,新建一个明早七点的闹钟",
            "定个闹钟",
        ] {
            assert_eq!(request(goal).resolve().unwrap().start, Start::Manual);
            let mut full = request(goal);
            full.level = Level::Full;
            assert_eq!(full.resolve().unwrap().start, Start::Immediate);
        }
    }
}
