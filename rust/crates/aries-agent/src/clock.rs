//! One approved SetTime drives bounded, one-notch accessibility actions.
//! Re-plan from the selected values after every move (including clock carry).
use aries_core::TaskMessage;
use aries_core::clock::{Picker, Time, Wheel};
use aries_core::{Action, Observation};

/// Used only to withhold an unverified completion, never to generate an input.
pub(super) fn creates_alarm(goal: &str) -> bool {
    (goal.contains("闹钟") || goal.contains("闹铃"))
        && [
            "定个", "定一", "设个", "设置", "设定", "添加", "创建", "新建", "保存",
        ]
        .iter()
        .any(|v| goal.contains(v))
        && !["不保存", "不要保存", "只看", "查看", "不要添加", "不要设置"]
            .iter()
            .any(|v| goal.contains(v))
}

pub(super) enum Drive {
    Send(Action),
    Wait,
    Matched,
    Stop(TaskMessage),
}

pub(super) struct Edit {
    package: String,
    key: String,
    twelve: bool,
    pub target: Time,
    pub reviewed: bool,
    last_move: Option<Move>,
    reads: u8,
    matched: bool,
    moves: u8,
    // A non-wrapping wheel can advertise both directions until we reach its edge.
    linear_minutes: bool,
    linear_hours: bool,
}

struct Move {
    previous: Time,
    part: &'static str,
    direction: &'static str,
    expected: u8,
}

impl Move {
    fn new(
        previous: Time,
        part: &'static str,
        wheel: Wheel,
        target: u8,
        modulus: u8,
        linear: &mut bool,
    ) -> Option<Self> {
        let value = wheel.value % modulus;
        let delta = (target + modulus - value) % modulus;
        // For a 12-hour wheel, displayed 12 (not zero) is the upper limit.
        let increasing = if modulus == 12 {
            wheel.value < if target == 0 { 12 } else { target }
        } else {
            value < target
        };
        let prefer_forward = if *linear || delta * 2 == modulus {
            increasing
        } else {
            delta * 2 < modulus
        };
        let forward = if (prefer_forward && !wheel.forward) || (!prefer_forward && !wheel.backward)
        {
            *linear = true;
            increasing
        } else {
            prefer_forward
        };
        if (forward && !wheel.forward) || (!forward && !wheel.backward) {
            return None;
        }
        Some(Self {
            previous,
            part,
            direction: if forward { "forward" } else { "backward" },
            expected: (value + if forward { 1 } else { modulus - 1 }) % modulus,
        })
    }

    fn matches(&self, now: Time, twelve: bool) -> bool {
        match self.part {
            // A minute wrap can carry into the hour. A 12-hour wrap can toggle AM/PM.
            "minute" => {
                now.minute == self.expected
                    && (now.hour == self.previous.hour
                        || (self.previous.minute == 59
                            && now.minute == 0
                            && now.hour == (self.previous.hour + 1) % 24)
                        || (self.previous.minute == 0
                            && now.minute == 59
                            && now.hour == (self.previous.hour + 23) % 24))
            }
            "hour" => {
                let modulus = if twelve { 12 } else { 24 };
                let crossed_noon =
                    matches!((self.previous.hour % 12, now.hour % 12), (11, 0) | (0, 11));
                now.minute == self.previous.minute
                    && now.hour % modulus == self.expected
                    && (!twelve || crossed_noon || self.previous.hour / 12 == now.hour / 12)
            }
            "period" => {
                now.minute == self.previous.minute && now.hour == (self.previous.hour + 12) % 24
            }
            _ => false,
        }
    }
}

impl Edit {
    pub fn new(o: &Observation, picker: &Picker, target: Time, reviewed: bool) -> Self {
        Self {
            package: o.package.clone(),
            key: picker.key.clone(),
            twelve: picker.period.is_some(),
            target,
            reviewed,
            last_move: None,
            reads: 0,
            matched: false,
            moves: 0,
            linear_minutes: false,
            linear_hours: false,
        }
    }

    pub fn next(&mut self, o: &Observation) -> Drive {
        let Some(picker) = o.picker.as_ref().filter(|p| {
            !o.host
                && !o.protected
                && self.package == o.package
                && self.key == p.key
                && self.twelve == p.period.is_some()
                && (!self.reviewed || (p.adding && p.can_save_once))
        }) else {
            return Drive::Stop(TaskMessage::PickerChanged);
        };
        let Some(now) = picker.selected() else {
            return Drive::Stop(TaskMessage::PickerUnknown);
        };
        if let Some(sent) = &self.last_move {
            if now == sent.previous {
                self.reads += 1;
                return if self.reads <= 4 {
                    Drive::Wait
                } else {
                    Drive::Stop(TaskMessage::PickerUnmoved)
                };
            }
            if !sent.matches(now, self.twelve) {
                return Drive::Stop(TaskMessage::PickerUnexpected);
            }
            self.last_move = None;
            self.reads = 0;
        }
        if self.matched {
            return if now == self.target {
                Drive::Matched
            } else {
                Drive::Stop(TaskMessage::PickerTimeChanged)
            };
        }
        if now == self.target {
            self.matched = true;
            return Drive::Wait;
        }
        if self.moves >= 90 {
            return Drive::Stop(TaskMessage::PickerLimit);
        }
        // Some Android pickers change the hour on minute carry and period at noon.
        let step = if now.minute != self.target.minute {
            Move::new(
                now,
                "minute",
                picker.minute,
                self.target.minute,
                60,
                &mut self.linear_minutes,
            )
        } else if let Some(period) = picker.period
            && now.hour % 12 == self.target.hour % 12
        {
            Move::new(now, "period", period, self.target.hour / 12, 2, &mut true)
        } else {
            Move::new(
                now,
                "hour",
                picker.hour,
                self.target.hour,
                if self.twelve { 12 } else { 24 },
                &mut self.linear_hours,
            )
        };
        let Some(step) = step else {
            return Drive::Stop(TaskMessage::PickerDirection);
        };
        let mut action = Action::new("adjust_time");
        action.fields.insert("part".into(), step.part.into());
        action
            .fields
            .insert("direction".into(), step.direction.into());
        action.fields.insert("key".into(), self.key.clone());
        self.last_move = Some(step);
        self.moves += 1;
        Drive::Send(action)
    }
}
