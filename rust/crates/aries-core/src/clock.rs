//! An alarm editor is a set of coupled wheels, not a scrollable collection.
use crate::Action;
use serde::Deserialize;

#[derive(Debug, Clone, Copy, Deserialize, serde::Serialize, PartialEq, Eq)]
pub struct Time {
    pub hour: u8,
    pub minute: u8,
}

impl Time {
    pub fn valid(self) -> bool {
        self.hour < 24 && self.minute < 60
    }

    pub fn parse(action: &Action) -> Option<Self> {
        fn number(raw: &str) -> Option<u8> {
            (raw.len() <= 2 && raw.bytes().all(|c| c.is_ascii_digit())).then(|| raw.parse().ok())?
        }
        let time = Self {
            hour: number(action.field("hour"))?,
            minute: number(action.field("minute"))?,
        };
        time.valid().then_some(time)
    }
}

impl std::fmt::Display for Time {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{:02}:{:02}", self.hour, self.minute)
    }
}

/// An exact clock request routed to the screen engine. Still subject to action policy.
#[derive(Debug, Clone, Deserialize)]
pub struct ClockGoal {
    pub package: String,
    pub time: Time,
}

/// A visible, non-password cell from the bound clock's accessibility tree.
#[derive(Debug, Default, Clone, Deserialize)]
#[serde(default)]
pub struct AlarmCell {
    pub id: u32,
    pub path: Vec<u32>,
    pub text: String,
    pub resource: String,
    pub anchor: bool,
    pub clickable: bool,
    pub selected: bool,
    pub checkable: bool,
    pub checked: bool,
}

#[derive(Debug, Default, Clone)]
pub struct AlarmScene {
    pub editor: bool,
    pub list: bool,
    pub add_id: Option<u32>,
    pub tab_id: Option<u32>,
    pub target_visible: bool,
    pub verified: bool,
}

/// Host-only continuation of a confirmed, one-off SET_ALARM request.
/// Neither model text nor a screen label can opt into this path.
#[derive(Debug, Clone, Deserialize)]
pub struct ReviewedAlarm {
    pub package: String,
    pub key: String,
    pub time: Time,
}

#[derive(Debug, Clone, Copy, Deserialize, PartialEq, Eq)]
pub struct Wheel {
    pub value: u8,
    pub forward: bool,
    pub backward: bool,
}

#[derive(Debug, Clone, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Picker {
    pub key: String,
    pub hour: Wheel,
    pub minute: Wheel,
    /// 0 = AM, 1 = PM. No period control means a 24-hour clock.
    pub period: Option<Wheel>,
    pub adding: bool,
    pub can_save_once: bool,
}

impl Picker {
    pub fn selected(&self) -> Option<Time> {
        if self.key.is_empty() {
            return None;
        }
        let hour = match self.period {
            Some(period) if period.value < 2 && (1..=12).contains(&self.hour.value) => {
                self.hour.value % 12 + period.value * 12
            }
            Some(_) => return None,
            None => self.hour.value,
        };
        let time = Time {
            hour,
            minute: self.minute.value,
        };
        time.valid().then_some(time)
    }
}
