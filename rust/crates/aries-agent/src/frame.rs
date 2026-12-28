//! Every observation crosses the read policy before local interpretation
//! or model disclosure, including after resume, approval and screenshot I/O.
use super::guard::Operation;
use super::tools::Read;
use super::{
    Agent, Effect, Observation, Pending, Prompt, Sent, Terminal, Workflow, clock, done, failed,
};
use aries_core::TaskMessage;
use aries_model::Receipt;
use aries_policy::Decision;

impl Agent {
    pub(super) fn observed(&mut self, obs: Observation, requested_image: bool) -> Effect {
        let previous = std::mem::replace(&mut self.observation, obs);
        // A lookup never follows a redirect or sends a different app to the model.
        // The first launch can briefly show the previous activity.
        if self.config.inspect_app.is_some()
            && (self.observation.host
                || self.observation.system_window
                || self.observation.package != self.config.launch)
        {
            self.planner.invalidate();
            return if let Some(millis) = self.recovery.frame_delay() {
                Effect::Wait { millis }
            } else {
                done(Terminal::Stop, TaskMessage::InspectionWrongApp)
            };
        }
        let cells = self.observation.alarm_cells.take();
        self.observation.alarm = None;
        if self.config.verify_alarm_list
            && let (Some(goal), Some(cells)) = (&self.config.clock_goal, cells)
            && !goal.package.is_empty()
            && goal.package == self.observation.package
            && !self.observation.host
            && !self.observation.protected
            && !self.observation.key.is_empty()
            && matches!(self.read_policy(), Decision::Allow)
        {
            self.observation.alarm = Some(super::alarm_scene::read(
                cells,
                goal.time,
                self.observation.picker.is_some(),
            ));
        }
        let o = &self.observation;
        // Even if a provider of observations reuses a key, an element ID
        // may never cross a window, package, display geometry or input mask.
        if previous.key != o.key
            || !previous.same_window(o)
            || previous.protected != o.protected
            || previous.host != o.host
            || previous.has_image != o.has_image
            // The action signature deliberately ignores passive clocks. Their
            // new text still has to be read before it is eligible for quotation.
            || previous.targets != o.targets
        {
            self.planner.invalidate();
        }
        if let Workflow::VerifyAlarm {
            reads,
            acknowledged,
        } = self.flow
        {
            return self.verify_alarm(reads, acknowledged);
        }
        if let Some(alarm) = &self.config.reviewed_alarm {
            // A reviewed Android handoff can never enter the model path.
            let Some(picker) = o.picker.as_ref().filter(|p| {
                !self.config.isolated
                    && !o.host
                    && !o.key.is_empty()
                    && !alarm.package.is_empty()
                    && alarm.package == o.package
                    && alarm.key == p.key
                    && p.adding
                    && p.can_save_once
                    && alarm.time.valid()
                    && matches!(self.read_policy(), Decision::Allow)
            }) else {
                return done(Terminal::Stop, TaskMessage::AlarmEditorMissing);
            };
            let edit = match std::mem::take(&mut self.flow) {
                Workflow::Clock(edit) => edit,
                _ => clock::Edit::new(o, picker, alarm.time, true),
            };
            return self.drive_time(edit);
        }
        if matches!(self.flow, Workflow::Clock(_))
            && (o.key.is_empty()
                || o.host
                || o.package != previous.package
                || !matches!(self.read_policy(), Decision::Allow))
        {
            return done(Terminal::Stop, TaskMessage::AlarmEditorLost);
        }
        if matches!(self.evidence.sent, Some(Sent::Unknown(_)))
            && let Some(Sent::Unknown(action)) = self.evidence.sent.take()
        {
            self.evidence.blocked.push((String::new(), action));
            self.evidence.uncertain = true;
            return self.ask(Pending::Verify, Prompt::Verify, TaskMessage::VerifyAction);
        }
        if let Some(op) = self.access.approved.take() {
            if !matches!(self.read_policy(), Decision::Allow)
                || !(op.still_applies(&previous, o) || self.same_navigation(&op, &previous))
            {
                if matches!(&op,Operation::Device(a) if a.name == "save_alarm") {
                    return done(Terminal::Stop, TaskMessage::AlarmEditorChanged);
                }
                return self.stale("确认后目标已变，原授权失效");
            }
            return match op {
                Operation::Device(action) => self.dispatch(action),
                Operation::Query(reads) => self.return_reads(reads),
            };
        }
        if let Some(Sent::Awaiting { action, .. }) = &self.evidence.sent
            && action.name == "launch"
        {
            self.evidence.pending_package = Some(action.field("package").into());
        }
        if let Some(package) = &self.evidence.pending_package
            && !o.system_window
        {
            if o.host || package != &o.package {
                return self.retry_frame(TaskMessage::AppNotOpen);
            }
            self.evidence.pending_package = None;
        }
        if o.key.is_empty() || (o.package.is_empty() && !self.config.isolated) {
            return self.retry_frame(TaskMessage::WindowUnreadable);
        }
        // During an activity transition Android can briefly report our own
        // window even though the target app has already been launched. Do not
        // discard the target for a transient gap.
        if (o.host || o.package.is_empty())
            && self.had_target
            && let Some(millis) = self.recovery.frame_delay()
        {
            return Effect::Wait { millis };
        }
        self.had_target = !o.host && !o.package.is_empty();
        match self.read_policy() {
            Decision::Deny(m) => return failed(m),
            Decision::Manual(m) => return self.manual(m),
            Decision::Confirm(m) => {
                return self.ask(Pending::Read(o.package.clone()), Prompt::Confirm, m);
            }
            Decision::Allow => {}
        }
        if o.host && matches!(self.flow, Workflow::List(_) | Workflow::SingleSwipe { .. }) {
            return done(Terminal::Stop, TaskMessage::ScrollWindowChanged);
        }
        if o.system_window {
            // The OS dialog has its own verified accessibility root. Never
            // capture the underlying app or route an opaque gesture to it.
            if matches!(self.flow, Workflow::List(_) | Workflow::SingleSwipe { .. }) {
                self.flow = Workflow::Idle;
                self.evidence.unverified_scroll = true;
                self.planner.record(Receipt::error(
                    "handoff",
                    "应用跳转打断了滚动，请先核对当前弹窗",
                ));
            }
        } else if !o.host && !o.package.is_empty() {
            self.access.visited.insert(o.package.clone());
            // A host-bound accessibility window can answer reads on its own.
            // Opaque displays still need visual binding. No input can be sent
            // from a tree-only virtual pass without a fresh device-side check.
            let image_tool = matches!(&self.flow, Workflow::Read(reads) if reads.iter().any(|r|matches!(r,Read::Image(p) if p == &o.package)));
            let needs_binding = self.config.isolated
                && (o.window_key.is_empty()
                    || !matches!(
                        self.flow,
                        Workflow::Read(_) | Workflow::RefreshTools | Workflow::Idle
                    ));
            // Ordinary tasks may next need an exact pixel comparison, even
            // for a target without a clickable node. Preserve that local
            // preflight, but do not discard readable text on a lost frame.
            let prefer_binding = self.config.isolated && self.config.inspect_app.is_none();
            if !o.has_image && !requested_image && (needs_binding || prefer_binding || image_tool) {
                return self.observe(true);
            }
            if !o.has_image && needs_binding {
                return self.retry_frame(TaskMessage::BackgroundUnreadable);
            }
        }
        self.resume_flow()
    }

    fn resume_flow(&mut self) -> Effect {
        match std::mem::take(&mut self.flow) {
            Workflow::Read(reads) => {
                if Read::metadata(&reads).is_some() && self.config.level != aries_core::Level::Full
                {
                    return self.query(reads);
                }
                return self.return_reads(reads);
            }
            Workflow::RefreshTools => return self.refreshed_tools(),
            Workflow::Clock(edit) => return self.drive_time(edit),
            Workflow::List(nav) => return self.drive_list(nav),
            Workflow::SingleSwipe { package, confirmed } => {
                return if confirmed && self.observation.package == package {
                    done(Terminal::Succeeded, TaskMessage::SwipeVerified)
                } else {
                    done(Terminal::Stop, TaskMessage::SwipeUnverified)
                };
            }
            Workflow::VerifyAlarm { .. } => unreachable!("verification cannot resume input"),
            Workflow::Idle => {}
        }
        if let Some(Sent::Awaiting { action, before }) = self.evidence.sent.take() {
            // Being in the requested package confirms routing, not progress.
            // Reopening an unchanged window must never replenish the retry budget.
            if action.name == "launch" && self.observation.system_window {
                self.planner.record(Receipt::ok("handoff","应用尚未打开。请用 read_screen 核对系统弹窗和目标应用，点击对应 ID，优先选择仅此一次"));
            } else if before == self.observation.progress_key() {
                let launch = action.name == "launch";
                self.evidence.blocked.push((before, action));
                // An unchanged target after launch proves location, not a write.
                // It never resolves uncertainty about an earlier input.
                self.evidence.uncertain |= !launch;
                self.planner.record(Receipt::error(
                    "unchanged",
                    if launch {
                        "已在指定应用内，界面未变化。请直接读取并汇报可见内容，不要重复启动"
                    } else {
                        "已派发操作，画面未变化。请读取当前状态，禁止重复提交"
                    },
                ));
            } else {
                if action.name != "launch" {
                    self.evidence.uncertain = false;
                }
                self.planner.progress();
                self.planner.record(Receipt::ok(
                    "dispatched",
                    "操作已派发，请读取新界面并核对结果",
                ));
            }
        }
        if self.config.inspect_app.is_some() || self.observation.system_window {
            return self.request(0);
        }
        if let Some(next) = self.clock_task() {
            return next;
        }
        if !self.observation.host && !self.observation.package.is_empty() {
            match self.intent.bind(&self.observation) {
                Ok(Some(a)) => return self.start_list(&a, true),
                Err(reason) => return done(Terminal::Stop, reason),
                Ok(None) => {}
            }
        }
        self.request(0)
    }
}
