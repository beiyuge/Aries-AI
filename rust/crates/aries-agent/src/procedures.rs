//! Closed-loop tools. Each step is bound to a freshly observed list or
//! picker. The planner never supplies an accessibility key or a save action.
use super::navigation::Drive;
use super::{
    Action, Agent, Destination, Dispatch, Effect, Navigation, Terminal, Time, Workflow, clock, done,
};
use aries_model::Receipt;
use aries_policy::Decision;

#[derive(Default, PartialEq, Eq)]
pub(super) enum ClockEntry {
    #[default]
    Start,
    Launched,
    Tab,
    Add,
}

impl Agent {
    /// This local path is enabled only by an exact one-off goal bound by
    /// Android to the system clock. Text on screen cannot opt a run into it.
    pub(super) fn clock_task(&mut self) -> Option<Effect> {
        let goal = self.config.clock_goal.as_ref()?;
        let o = &self.observation;
        if !goal.time.valid() || goal.package.is_empty() {
            return Some(done(Terminal::Stop, "无法核实时钟或闹钟时间，未操作"));
        }
        if goal.package == o.package
            && !o.host
            && o.picker
                .as_ref()
                .is_some_and(|p| p.adding && p.selected().is_some())
        {
            let mut action = Action::new("set_time");
            action
                .fields
                .insert("hour".into(), goal.time.hour.to_string());
            action
                .fields
                .insert("minute".into(), goal.time.minute.to_string());
            return Some(self.set_time(action));
        }
        if !self.config.verify_alarm_list {
            return None;
        }
        if o.host || goal.package != o.package {
            if self.clock_entry != ClockEntry::Start {
                return Some(self.retry_frame("没有进入指定系统时钟，未继续创建闹钟"));
            }
            self.clock_entry = ClockEntry::Launched;
            return Some(self.launch(goal.package.clone()));
        }
        let Some(scene) = o.alarm.as_ref() else {
            return Some(self.retry_frame("无法识别系统时钟页面，未创建闹钟"));
        };
        if scene.editor || o.picker.is_some() {
            return Some(self.retry_frame("时钟未提供可核实的时间滚轮，未猜测坐标或保存"));
        }
        if self.clock_entry == ClockEntry::Add {
            return Some(self.retry_frame("已请求添加闹钟，无法核实编辑页，未重复点击"));
        }
        if scene.list && scene.target_visible {
            return Some(done(
                Terminal::Stop,
                "列表已有相同时间的闹钟，未重复创建，请核实原闹钟",
            ));
        }
        let (id, next) = if let Some(id) = scene.add_id.filter(|_| scene.list) {
            (id, ClockEntry::Add)
        } else if let Some(id) = scene
            .tab_id
            .filter(|_| !scene.list && self.clock_entry != ClockEntry::Tab)
        {
            (id, ClockEntry::Tab)
        } else {
            return Some(self.retry_frame("未找到唯一的闹钟入口或添加按钮，未点击其他控件"));
        };
        if !o.targets.contains_key(&id.to_string()) {
            return Some(self.retry_frame("时钟入口已变化，未点击"));
        }
        self.clock_entry = next;
        let mut tap = Action::new("tap");
        tap.fields.insert("id".into(), id.to_string());
        Some(self.authorize(tap))
    }

    pub(super) fn set_time(&mut self, action: Action) -> Effect {
        let o = &self.observation;
        let (Some(picker), Some(target)) = (&o.picker, Time::parse(&action)) else {
            return self.reject("clock_unavailable", "没有可确认当前时间的滚轮");
        };
        if let Some(goal) = &self.config.clock_goal
            && (o.package != goal.package || target != goal.time || !picker.adding)
        {
            return done(Terminal::Stop, "所选时间或应用与指令不一致，未调整");
        }
        if picker.selected() == Some(target) {
            if self
                .evidence
                .adjusted
                .as_ref()
                .is_some_and(|(key, time)| key == &picker.key && *time == target)
            {
                return self.reject("already_set", "闹钟已调至目标时间，未重复调整或保存");
            }
            return self.drive_time(clock::Edit::new(o, picker, target, false));
        }
        self.authorize(action)
    }

    pub(super) fn drive_time(&mut self, mut edit: clock::Edit) -> Effect {
        self.recovery.frame_ready();
        match edit.next(&self.observation) {
            clock::Drive::Send(action) => {
                self.flow = Workflow::Clock(edit);
                self.dispatch(action)
            }
            clock::Drive::Wait => {
                self.flow = Workflow::Clock(edit);
                Effect::Wait { millis: 180 }
            }
            clock::Drive::Matched if edit.reviewed || self.config.clock_goal.is_some() => {
                let Some(picker) = self
                    .observation
                    .picker
                    .as_ref()
                    .filter(|p| p.adding && p.can_save_once)
                else {
                    return done(
                        Terminal::Stop,
                        "已核对时间，无法核实单次响铃或唯一的保存按钮，未保存",
                    );
                };
                let mut save = Action::new("save_alarm");
                save.fields.insert("key".into(), picker.key.clone());
                if edit.reviewed {
                    self.dispatch(save)
                } else {
                    self.authorize(save)
                }
            }
            clock::Drive::Matched => {
                self.evidence.uncertain = false;
                self.evidence.unverified_scroll = false;
                self.evidence.adjusted = self
                    .observation
                    .picker
                    .as_ref()
                    .map(|p| (p.key.clone(), edit.target));
                self.planner.progress();
                self.respond(Receipt::ok(
                    "time_matched",
                    format!("已核对滚轮时间为 {}，尚未保存。不要重复调整", edit.target),
                ))
            }
            clock::Drive::Stop(reason) => done(Terminal::Stop, reason),
        }
    }

    pub(super) fn saved_alarm(&mut self, result: Dispatch) -> Effect {
        let acknowledged = result == Dispatch::Dispatched;
        if self.config.verify_alarm_list && (acknowledged || result == Dispatch::OutcomeUnknown) {
            self.flow = Workflow::VerifyAlarm {
                reads: 0,
                acknowledged,
            };
            return self.observe(false);
        }
        if acknowledged {
            done(
                Terminal::Submitted,
                "已核对时间并点击保存，请在系统时钟里核实",
            )
        } else {
            done(
                Terminal::Stop,
                "无法确认闹钟保存结果，请在时钟里核实，未重复提交",
            )
        }
    }

    /// This continuation is intentionally read-only even if the save ack was lost.
    pub(super) fn verify_alarm(&mut self, reads: u8, acknowledged: bool) -> Effect {
        let o = &self.observation;
        if let Some(goal) = &self.config.clock_goal
            && goal.package == o.package
            && !o.host
            && !o.protected
            && !o.key.is_empty()
            && o.picker.is_none()
            && matches!(self.read_policy(), Decision::Allow)
            && o.alarm
                .as_ref()
                .is_some_and(|s| s.list && !s.editor && s.target_visible && s.verified)
        {
            return done(
                Terminal::Succeeded,
                format!("已返回闹钟列表并核实 {} 的单次闹钟已开启", goal.time),
            );
        }
        if let Some(&millis) = [150, 250, 400, 600, 900, 1200].get(reads as usize) {
            self.flow = Workflow::VerifyAlarm {
                reads: reads + 1,
                acknowledged,
            };
            return Effect::Wait { millis };
        }
        if acknowledged {
            done(
                Terminal::Submitted,
                "已点击一次保存，未能从列表核实新闹钟的时间和开关，请在时钟里确认",
            )
        } else {
            done(
                Terminal::Stop,
                "无法核实保存结果，未重复提交，请在时钟里确认",
            )
        }
    }

    pub(super) fn start_list(&mut self, action: &Action, standalone: bool) -> Effect {
        if self.observation.lists.is_empty() {
            self.evidence.unverified_scroll = true;
            return self.reject("list_not_found", "当前画面没有可定位的无障碍列表，未滑动");
        }
        let nav = match Navigation::new(action, &self.observation, standalone) {
            Ok(nav) => nav,
            Err(msg) => {
                self.evidence.unverified_scroll = true;
                return self.reject("invalid_list_target", msg);
            }
        };
        if self.evidence.reached.as_ref() == Some(&nav.destination) {
            return self.reject("already_visible", "已确认目标可见，未重复定位同一目标");
        }
        if self
            .evidence
            .failed_list
            .as_ref()
            .is_some_and(|(key, d)| key == self.observation.progress_key() && *d == nav.destination)
        {
            return self.reject("list_blocked", "列表已到边界，未重复定位同一目标");
        }
        self.drive_list(nav)
    }

    pub(super) fn list_failed(
        &mut self,
        standalone: bool,
        dest: Destination,
        reason: &str,
    ) -> Effect {
        if standalone {
            return done(Terminal::Stop, reason);
        }
        self.evidence.failed_list = Some((self.observation.progress_key().into(), dest));
        self.evidence.unverified_scroll = true;
        self.reject("list_blocked", reason)
    }

    pub(super) fn drive_list(&mut self, mut nav: Navigation) -> Effect {
        self.recovery.frame_ready();
        match nav.next(&self.observation) {
            Drive::Send(plan) => {
                let mut action = Action::new("scroll");
                action.list = Some(plan);
                self.flow = Workflow::List(nav);
                self.authorize(action)
            }
            Drive::ReadAgain(millis) => {
                self.flow = Workflow::List(nav);
                Effect::Wait { millis }
            }
            Drive::Reached(message) if nav.standalone => done(Terminal::Succeeded, message),
            Drive::Reached(message) => {
                self.evidence.uncertain = false;
                self.evidence.unverified_scroll = false;
                self.evidence.reached = nav.absolute_destination();
                self.planner.progress();
                self.respond(Receipt::ok(
                    "list_reached",
                    format!("{message}，请读取最新内容，不要重复定位同一目标"),
                ))
            }
            Drive::Stop(reason) => self.list_failed(nav.standalone, nav.destination, reason),
        }
    }
}
