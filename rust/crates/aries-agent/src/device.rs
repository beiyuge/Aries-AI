//! The sole path to an Android input. Validation and policy apply equally
//! to planner calls, local procedures and confirmations from the overlay.
use super::guard::{Operation, same_input};
use super::{
    Action, Agent, Dispatch, Effect, Navigation, Pending, Prompt, Recovery, Sent, Terminal, Time,
    Workflow, clock, done, failed,
};
use aries_core::gesture::{Pixel, Swipe};
use aries_model::Receipt;
use aries_policy::Decision;
use serde_json::json;

impl Agent {
    pub(super) fn authorize(&mut self, action: Action) -> Effect {
        if self.evidence.blocked.iter().any(|(key, prior)| {
            (key.is_empty() || key == self.observation.progress_key()) && same_input(prior, &action)
        }) {
            return self.reject(
                "replay_blocked",
                "此操作结果尚未核实，已拦截重复提交，请选择其他工具",
            );
        }
        let visited = self.access.visited.contains(action.field("package"));
        match aries_policy::action(&action, &self.observation, self.config.level, visited) {
            Decision::Allow if self.needs_step_review(&action) => {
                let message = aries_policy::confirmation(&action, &self.observation);
                self.confirm_device(action, message)
            }
            Decision::Allow => self.dispatch(action),
            Decision::Manual(m) => self.manual(m),
            Decision::Deny(m) => failed(m),
            Decision::Confirm(m) => self.confirm_device(action, m),
        }
    }

    pub(super) fn dispatch(&mut self, action: Action) -> Effect {
        if self.config.inspect_app.is_some()
            && (action.name != "launch"
                || self.steps != 0
                || action.field("package") != self.config.launch)
        {
            return done(Terminal::Stop, "本次只查看指定应用，未执行额外操作");
        }
        if action.name == "set_time" {
            let (Some(picker), Some(target)) = (&self.observation.picker, Time::parse(&action))
            else {
                return done(Terminal::Stop, "闹钟时间或滚轮不可用");
            };
            return self.drive_time(clock::Edit::new(&self.observation, picker, target, false));
        }
        if self.steps >= self.config.max_steps {
            return failed("达到最大步数限制");
        }
        let o = &self.observation;
        let swipe = if action.name == "swipe" {
            match Swipe::plan(&action, o.width, o.height) {
                Ok(plan) => Some(plan),
                Err(msg) => return self.reject("invalid_swipe", msg),
            }
        } else {
            None
        };
        let point = match action
            .fields
            .get("element")
            .map(|raw| Pixel::plan(raw, o.width, o.height))
            .transpose()
        {
            Ok(point) => point,
            Err(msg) => return self.reject("invalid_point", msg),
        };
        let tap_key = self.stable_tap(o, &action).map(str::to_owned);
        self.planner.invalidate();
        Effect::Dispatch {
            tap_key,
            point,
            swipe,
            action,
            key: o.key.clone(),
        }
    }

    pub(super) fn retry_frame(&mut self, exhausted: &str) -> Effect {
        match self.recovery.frame_delay() {
            Some(millis) => Effect::Wait { millis },
            None if self.config.verify_alarm_list => done(Terminal::Stop, exhausted),
            None => self.manual(exhausted),
        }
    }
    pub(super) fn stale(&mut self, reason: &str) -> Effect {
        self.planner.invalidate();
        self.planner.record(Receipt::error("stale", reason));
        match self.recovery.target_delay() {
            Some(0) => self.observe(false),
            Some(millis) => Effect::Wait { millis },
            None => done(Terminal::Stop, "多次读取后操作目标仍在变化，未派发操作"),
        }
    }

    pub(super) fn executed(&mut self, action: Action, result: Dispatch) -> Effect {
        let sent = matches!(
            result,
            Dispatch::Dispatched | Dispatch::Scrolled | Dispatch::OutcomeUnknown
        );
        if sent {
            self.steps += 1;
            self.access.retargeted = false;
            self.recovery = Recovery::default();
        }
        match action.name.as_str() {
            "save_alarm" => return self.saved_alarm(result),
            "adjust_time" => {
                return if result == Dispatch::Dispatched {
                    self.observe(false)
                } else {
                    done(Terminal::Stop, "滚轮操作未确认，已停止，未重复滑动或保存")
                };
            }
            "swipe" if matches!(result, Dispatch::Dispatched | Dispatch::OutcomeUnknown) => {
                if let Some(nav) = Navigation::watch_swipe(
                    &action,
                    &self.observation,
                    self.intent.single().is_some(),
                ) {
                    self.flow = Workflow::List(nav);
                }
            }
            _ => {}
        }
        if let Workflow::List(nav) = &mut self.flow {
            if sent {
                if result == Dispatch::OutcomeUnknown {
                    nav.verify_only();
                }
                self.evidence.sent = None;
                return self.observe(false);
            }
            if result == Dispatch::Denied {
                return failed("执行通道未接受列表操作，已停止");
            }
            let standalone = nav.standalone;
            let dest = nav.destination.clone();
            self.flow = Workflow::Idle;
            return self.list_failed(
                standalone,
                dest,
                "无法在原列表执行指定操作，未切换列表或改用手势",
            );
        }
        if action.name == "swipe" && sent {
            self.evidence.unverified_scroll = result != Dispatch::Scrolled
                && Swipe::plan(&action, self.observation.width, self.observation.height)
                    .is_ok_and(|plan| plan.scroll.is_some());
            if self.intent.single().is_some() {
                self.flow = Workflow::SingleSwipe {
                    package: self.observation.package.clone(),
                    confirmed: result == Dispatch::Scrolled,
                };
                return self.observe(false);
            }
        }
        if matches!(result, Dispatch::Scrolled | Dispatch::Dispatched) {
            self.evidence.reached = None;
            if action.name != "swipe" {
                self.evidence.unverified_scroll = false;
            }
        }
        match result {
            Dispatch::Stale => return self.stale("目标已过期，请根据最新画面重新定位"),
            Dispatch::Denied => return failed("执行通道未接受这次操作，已停止"),
            Dispatch::OutcomeUnknown => self.evidence.sent = Some(Sent::Unknown(action)),
            Dispatch::Scrolled => {
                self.evidence.uncertain = false;
                self.evidence.sent = None;
                self.planner.progress();
                self.planner
                    .record(Receipt::ok("scrolled", "列表已滚动，请读取新内容"));
            }
            Dispatch::Dispatched => {
                self.evidence.sent = Some(Sent::Awaiting {
                    action,
                    before: self.observation.progress_key().to_owned(),
                });
            }
            other => {
                let (code, message) = match other {
                    Dispatch::TargetNotFound => ("not_found", "目标不存在或已变化"),
                    Dispatch::FocusRequired => {
                        ("focus_required", "输入框未正确聚焦，请先点击目标输入框")
                    }
                    Dispatch::InvalidArgument => ("invalid_arguments", "设备未接受操作参数"),
                    Dispatch::Unsupported => ("unsupported", "当前通道不支持这项能力"),
                    _ => unreachable!(),
                };
                if self.config.verify_alarm_list || self.config.reviewed_alarm.is_some() {
                    return done(Terminal::Stop, message);
                }
                self.evidence.uncertain = true;
                self.planner.record(Receipt::error(code, message));
            }
        }
        self.observe(false)
    }

    pub(super) fn answer(&mut self, accepted: bool, text: &str) -> Effect {
        if !accepted {
            return done(Terminal::Cancelled, "用户已拒绝或结束交互");
        }
        match self.access.pending.take() {
            Some(Pending::Read(pkg)) => {
                self.access.consent.insert(pkg);
            }
            Some(Pending::Approve(op, _)) => {
                if let Operation::Device(a) = &op
                    && a.name == "launch"
                {
                    // App entry and cloud disclosure are separate decisions.
                    if !self.config.cloud || !aries_policy::private_package(a.field("package")) {
                        self.access.consent.insert(a.field("package").into());
                    }
                    self.access.visited.insert(a.field("package").into());
                    return self.dispatch(a.clone());
                }
                self.access.approved = Some(op);
                return self.observe(self.observation.has_image);
            }
            Some(Pending::Input) => {
                if text.trim().is_empty() {
                    return self.ask(Pending::Input, Prompt::Input, "请填写回答");
                }
                self.planner.progress();
                self.planner.record(
                    Receipt::ok("answered", "已收到用户补充")
                        .data(json!({"answer":text.chars().take(1024).collect::<String>()})),
                );
            }
            Some(Pending::TakeOver) => {
                self.recovery = Recovery::default();
                self.planner.progress();
                self.planner.invalidate();
                self.planner
                    .record(Receipt::ok("resumed", "用户已接管并恢复，请重新读取界面"));
            }
            Some(Pending::Verify) => {
                self.evidence.uncertain = false;
                self.planner.record(Receipt::ok(
                    "verified_by_user",
                    "用户已核查上一步，不能重放相同操作",
                ));
            }
            None => return failed("交互已失效"),
        }
        self.observe(false)
    }
}
