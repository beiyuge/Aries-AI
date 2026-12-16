//! A deterministic, run-scoped state machine. The host performs one effect at a time.
//! No Android objects, threads, file handles or image buffers enter the reducer.
mod clock;
pub mod handoff;
mod intent;
mod navigation;
mod recovery;
pub mod runtime;
mod tools;
use aries_core::clock::Time;
use aries_core::gesture::{Pixel, Swipe, point};
use aries_core::{Action, Config, Dispatch, Effect, Event, Level, Observation, Prompt, Terminal};
use aries_model::{History, parse, valid_point, wait_ms};
use aries_policy::Decision;
use intent::Intent;
use navigation::{Destination, Drive, Navigation};
use recovery::Recovery;
use std::collections::HashSet;
use tools::Query;

#[derive(Clone)]
enum Operation {
    Device(Action),
    Query(Query),
}

impl Operation {
    /// The host binds the signature to the window, its semantic content and
    /// (where required) the visual evidence. Never authorize from progress_key.
    fn still_applies(&self, before: &Observation, now: &Observation) -> bool {
        if now.key.is_empty()
            || now.key != before.key
            || now.host
            || now.package.is_empty()
            || now.package != before.package
            || now.has_image != before.has_image
            || (now.width, now.height) != (before.width, before.height)
        {
            return false;
        }
        match self {
            Self::Device(a) => {
                validate(a, now).is_ok()
                    && (!matches!(a.name.as_str(), "set_time" | "save_alarm")
                        || before.picker == now.picker)
                    && before.targets.get(a.field("id")) == now.targets.get(a.field("id"))
            }
            Self::Query(_) => true,
        }
    }
}

#[derive(Clone)]
enum Pending {
    Read(String),
    Approve(Operation),
    Input,
    TakeOver,
    Verify,
}

enum Capture {
    Ready,
    Requested(String),
    Unavailable,
    Reminded,
}

/// Only an input that may actually have reached Android replaces this guard.
/// Failed preflight checks and transient observations leave it intact.
struct DeviceInput {
    action: Action,
    outcome: Outcome,
}

enum Outcome {
    AwaitingObservation { before: String },
    Unknown,
    BlockReplay,
}

pub struct Agent {
    config: Config,
    intent: Intent,
    pub steps: u32,
    last: Option<Effect>,
    suspended: Option<Effect>,
    observation: Observation,
    history: History,
    feedback: String,
    // Keep the user's answer separate from transient screen diagnostics until a
    // parsed model turn has consumed it. It is never part of a host checkpoint.
    pending_input: Option<String>,
    pending: Option<Pending>,
    approved: Option<Operation>,
    consent: HashSet<String>,
    visited: HashSet<String>,
    last_input: Option<DeviceInput>,
    navigation: Option<Navigation>,
    edit: Option<clock::Edit>,
    adjusted: Option<(String, Time)>,
    reached: Option<Destination>,
    unverified_scroll: bool,
    single_swipe_result: Option<(String, bool)>,
    had_target: bool,
    recovery: Recovery,
    repairs: u32,
    parse_repairs: u32,
    requests: u32,
    retries: u32,
    capture: Capture,
    no_progress: u32,
}

fn done(status: Terminal, message: impl Into<String>) -> Effect {
    Effect::Done {
        status,
        message: message.into(),
    }
}
fn failed(message: impl Into<String>) -> Effect {
    done(Terminal::Failed, message)
}

impl Agent {
    pub fn new(config: Config) -> Self {
        Self {
            intent: Intent::parse(&config.goal),
            config,
            steps: 0,
            last: None,
            suspended: None,
            observation: Observation::default(),
            history: History::default(),
            feedback: "任务已开始".into(),
            pending_input: None,
            pending: None,
            approved: None,
            consent: HashSet::new(),
            visited: HashSet::new(),
            last_input: None,
            navigation: None,
            edit: None,
            adjusted: None,
            reached: None,
            unverified_scroll: false,
            single_swipe_result: None,
            had_target: false,
            recovery: Recovery::default(),
            repairs: 0,
            parse_repairs: 0,
            requests: 0,
            retries: 0,
            capture: Capture::Ready,
            no_progress: 0,
        }
    }
    pub fn run_id(&self) -> &str {
        &self.config.run_id
    }
    pub fn advance(&mut self, event: Event) -> Effect {
        let next = self.transition(event);
        self.last = Some(next.clone());
        next
    }
    fn transition(&mut self, event: Event) -> Effect {
        if let Some(last @ Effect::Done { .. }) = &self.last {
            return last.clone();
        }
        match event {
            Event::Cancel => done(Terminal::Cancelled, "用户已停止任务"),
            Event::Timeout => done(Terminal::Stop, "任务等待超时，已停止"),
            Event::Pause => {
                if !matches!(self.last, Some(Effect::Paused)) {
                    self.suspended = self.last.take();
                    self.approved = None;
                }
                Effect::Paused
            }
            Event::Resume if matches!(self.last, Some(Effect::Paused)) => {
                match self.suspended.take() {
                    Some(ask @ Effect::Ask { .. }) => ask,
                    Some(Effect::Dispatch { action, .. }) => {
                        self.executed(action, Dispatch::OutcomeUnknown)
                    }
                    _ => {
                        self.feedback = "已恢复，请根据最新界面重新决策".into();
                        self.observe(false)
                    }
                }
            }
            _ if matches!(self.last, Some(Effect::Paused)) => Effect::Paused,
            Event::Start if self.last.is_none() => {
                if self.config.goal.trim().is_empty() {
                    return failed("请输入任务");
                }
                if !self.config.launch.is_empty() {
                    let mut action = Action::new("launch");
                    action
                        .fields
                        .insert("package".into(), self.config.launch.clone());
                    self.authorize(action)
                } else {
                    self.observe(false)
                }
            }
            Event::Observed { observation }
                if matches!(self.last, Some(Effect::Observe { .. })) =>
            {
                self.observed(observation)
            }
            Event::Reply { text } if matches!(self.last, Some(Effect::Request { .. })) => {
                self.reply(&text)
            }
            Event::RequestFailed {
                retryable,
                retry_after_ms,
            } if matches!(self.last, Some(Effect::Request { .. })) => {
                match self.retry_delay(retryable, retry_after_ms) {
                    Some(delay) => self.request(delay),
                    None => failed("模型请求失败，已停止"),
                }
            }
            Event::Resolved { package } if matches!(self.last, Some(Effect::Resolve { .. })) => {
                if package.is_empty() {
                    return self.repair("未找到该应用，请检查名称");
                }
                let mut action = Action::new("launch");
                action.fields.insert("package".into(), package);
                self.authorize(action)
            }
            Event::Executed { result } => {
                let Some(Effect::Dispatch { action, swipe, .. }) = self.last.take() else {
                    return failed("没有等待结果的操作，已停止");
                };
                if result == Dispatch::Scrolled
                    && swipe.and_then(|plan| plan.scroll).is_none()
                    && action.list.is_none()
                {
                    return failed("无效的滚动回执");
                }
                self.executed(action, result)
            }
            Event::Answer { accepted, text } if matches!(self.last, Some(Effect::Ask { .. })) => {
                self.answer(accepted, &text)
            }
            Event::Wake if matches!(self.last, Some(Effect::Wait { .. })) => {
                // All timed recovery paths re-enter through the text/policy
                // pass, never by replaying a dispatch or skipping a read gate.
                self.observe(false)
            }
            _ => failed("任务事件顺序不正确，已停止"),
        }
    }

    fn observe(&self, image: bool) -> Effect {
        Effect::Observe { image }
    }
    fn capture(&mut self) -> Effect {
        self.capture = Capture::Requested(self.observation.package.clone());
        self.observe(true)
    }
    fn ask(&mut self, p: Pending, kind: Prompt, msg: impl Into<String>) -> Effect {
        self.pending = Some(p);
        Effect::Ask {
            kind,
            message: msg.into(),
        }
    }
    fn manual(&mut self, msg: &str) -> Effect {
        self.ask(Pending::TakeOver, Prompt::TakeOver, msg)
    }
    fn observed(&mut self, obs: Observation) -> Effect {
        let requested_image = matches!(self.last, Some(Effect::Observe { image: true }));
        let previous = std::mem::replace(&mut self.observation, obs);
        let o = &self.observation;
        if let Some(alarm) = &self.config.reviewed_alarm {
            // This path is local, foreground-only and cannot fall through to the model.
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
                return done(Terminal::Stop, "无法核对系统时钟的添加页，未自动保存");
            };
            let edit = self
                .edit
                .take()
                .unwrap_or_else(|| clock::Edit::new(o, picker, alarm.time, true));
            return self.drive_time(edit);
        }
        if self.edit.is_some()
            && (o.key.is_empty()
                || o.host
                || o.package != previous.package
                || !matches!(self.read_policy(), Decision::Allow))
        {
            return done(Terminal::Stop, "无法确认原闹钟编辑窗口，未继续操作");
        }
        if let Some(input) = &mut self.last_input
            && matches!(input.outcome, Outcome::Unknown)
        {
            input.outcome = Outcome::BlockReplay;
            return self.ask(
                Pending::Verify,
                Prompt::Verify,
                "上次操作可能已执行。请先在目标设备核实结果，确认后继续观察，原动作不会自动重试。",
            );
        }
        // A one-shot approval cannot be carried across an unavailable
        // frame, a screen change, a protected page or a new private app.
        if let Some(operation) = self.approved.take() {
            if !operation.still_applies(&previous, o)
                || !matches!(self.read_policy(), Decision::Allow)
            {
                if matches!(&operation, Operation::Device(a) if a.name == "save_alarm") {
                    return done(Terminal::Stop, "确认后闹钟编辑页发生变化，未保存");
                }
                return self.stale("确认后目标已变，原授权失效");
            }
            return match operation {
                Operation::Device(action) => self.dispatch(action),
                Operation::Query(query) => {
                    self.feedback = query.result(o);
                    self.request(0)
                }
            };
        }
        if let Some(input) = &self.last_input
            && matches!(input.outcome, Outcome::AwaitingObservation { .. })
            && input.action.name == "launch"
            && o.package != input.action.field("package")
        {
            // Never send the launcher or an unrelated foreground app to the model.
            return self.retry_frame("未能确认已进入指定应用，请手动打开目标应用后继续");
        }
        if o.key.is_empty() || (o.package.is_empty() && !self.config.isolated) {
            return self.retry_frame("暂时无法读取目标窗口，请确认目标应用已打开并可见");
        }
        // An isolated display can start or end up empty. Give a disappearing
        // app time to return before planning from an explicitly empty display.
        if o.package.is_empty()
            && self.had_target
            && let Some(millis) = self.recovery.frame_delay()
        {
            return Effect::Wait { millis };
        }
        self.had_target = !o.package.is_empty();
        match self.read_policy() {
            Decision::Deny(m) => return failed(m),
            Decision::Manual(m) => return self.manual(m),
            Decision::Confirm(m) => {
                return self.ask(Pending::Read(o.package.clone()), Prompt::Confirm, m);
            }
            Decision::Allow => {}
        }
        if o.host && (self.navigation.is_some() || self.single_swipe_result.is_some()) {
            return done(Terminal::Stop, "目标窗口已切换，无法确认滚动结果");
        }
        if o.host {
            self.capture = Capture::Ready;
            self.feedback =
                "当前是任务控制页，不可操作。请直接 Launch 目标应用，或请用户切换页面".into();
            return self.plan_from_frame();
        }
        if !o.package.is_empty() {
            self.visited.insert(o.package.clone());
        }
        // An interrupted image request is resumed only after a fresh read
        // check for that same application.
        let retry_capture = matches!(&self.capture, Capture::Requested(pkg) if pkg == &o.package);
        if (o.poor_tree || self.config.isolated || retry_capture)
            && !o.has_image
            && !o.package.is_empty()
            && !requested_image
        {
            return self.capture();
        }
        if requested_image && !o.has_image {
            if self.config.isolated || o.text.trim().is_empty() {
                return self.retry_frame("无法获取目标画面，请检查目标应用是否可见并允许截图");
            }
            self.capture = Capture::Unavailable;
            self.feedback = "截图不可用，请使用界面文字定位，不要再次请求同一截图".into();
        } else {
            self.capture = Capture::Ready;
        }
        if o.package.is_empty() {
            self.feedback = "尚无目标，先使用 Launch 启动所需应用".into();
        }
        self.plan_from_frame()
    }

    fn plan_from_frame(&mut self) -> Effect {
        if let Some(edit) = self.edit.take() {
            return self.drive_time(edit);
        }
        if let Some(nav) = self.navigation.take() {
            return self.drive_list(nav);
        }
        if let Some((package, confirmed)) = self.single_swipe_result.take() {
            return if confirmed && self.observation.package == package {
                done(Terminal::Succeeded, "已确认页面按指定方向滚动一次")
            } else {
                done(
                    Terminal::Stop,
                    "已派发一次滑动，未确认页面按指定方向移动，未重复操作",
                )
            };
        }
        // Only a usable observation can settle a sent input. In particular,
        // hold a launch target through consent prompts and image preflights.
        if let Some(input) = &mut self.last_input
            && let Outcome::AwaitingObservation { before } = &input.outcome
        {
            if input.action.name != "launch" && before == self.observation.progress_key() {
                input.outcome = Outcome::BlockReplay;
                self.feedback = "已发出操作，画面未变化。请核实效果，禁止直接重复提交".into();
                self.no_progress += 1;
                if self.no_progress >= 3 {
                    return self.manual("连续操作未观察到进展，请手动检查页面");
                }
            } else {
                self.last_input = None;
                self.no_progress = 0;
            }
        }
        if !self.observation.host && !self.observation.package.is_empty() {
            // A complete user instruction already specifies the time. No model round trip
            // is needed to choose a column, and this hint never grants save permission.
            if let Some(goal) = &self.config.clock_goal
                && self.observation.package == goal.package
                && goal.time.valid()
                && let Some(picker) = self.observation.picker.as_ref().filter(|p| p.adding)
                && let Some(selected) = picker.selected()
            {
                if selected == goal.time {
                    return self.drive_time(clock::Edit::new(
                        &self.observation,
                        picker,
                        goal.time,
                        false,
                    ));
                }
                let mut action = Action::new("set_time");
                action
                    .fields
                    .insert("hour".into(), goal.time.hour.to_string());
                action
                    .fields
                    .insert("minute".into(), goal.time.minute.to_string());
                return self.authorize(action);
            }
            match self.intent.bind(&self.observation) {
                Ok(Some(a)) => return self.start_list(&a, true),
                Err(reason) => return done(Terminal::Stop, reason),
                Ok(None) => {}
            }
        }
        self.request(0)
    }

    fn drive_time(&mut self, mut edit: clock::Edit) -> Effect {
        self.recovery.frame_ready();
        match edit.next(&self.observation) {
            clock::Drive::Send(action) => {
                self.edit = Some(edit);
                self.dispatch(action)
            }
            clock::Drive::Wait => {
                self.edit = Some(edit);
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
                    // The local alarm form has already authorized this exact occurrence.
                    self.dispatch(save)
                } else {
                    // A screen task has no handoff authorization. Apply the normal save policy.
                    self.authorize(save)
                }
            }
            clock::Drive::Matched => {
                self.repairs = 0;
                self.no_progress = 0;
                self.last_input = None;
                self.unverified_scroll = false;
                self.adjusted = self
                    .observation
                    .picker
                    .as_ref()
                    .map(|p| (p.key.clone(), edit.target));
                self.feedback = format!(
                    "已核对滚轮时间为 {}，尚未保存。不要重复调整，按任务要求继续。",
                    edit.target
                );
                self.request(0)
            }
            clock::Drive::Stop(reason) => done(Terminal::Stop, reason),
        }
    }

    fn start_list(&mut self, a: &Action, standalone: bool) -> Effect {
        if self.observation.lists.is_empty() {
            return done(Terminal::Stop, "当前画面没有可定位的无障碍列表，未滑动");
        }
        let nav = match Navigation::new(a, &self.observation, standalone) {
            Ok(nav) => nav,
            Err(msg) if standalone => return done(Terminal::Stop, msg),
            Err(msg) => {
                self.unverified_scroll = true;
                return self.repair(msg);
            }
        };
        if self.reached.as_ref() == Some(&nav.destination) {
            return done(Terminal::Stop, "已确认目标可见，未重复定位同一目标");
        }
        self.drive_list(nav)
    }

    fn drive_list(&mut self, mut nav: Navigation) -> Effect {
        self.recovery.frame_ready();
        match nav.next(&self.observation) {
            Drive::Send(plan) => {
                let mut action = Action::new("scroll");
                action.list = Some(plan);
                self.navigation = Some(nav);
                self.authorize(action)
            }
            Drive::ReadAgain(millis) => {
                self.navigation = Some(nav);
                Effect::Wait { millis }
            }
            Drive::Reached(message) if nav.standalone => done(Terminal::Succeeded, message),
            Drive::Reached(message) => {
                self.unverified_scroll = false;
                self.repairs = 0;
                self.no_progress = 0;
                self.reached = nav.absolute_destination();
                self.feedback = format!("{message}，请继续后续任务，不要重复定位同一目标");
                self.request(0)
            }
            Drive::Stop(reason) => done(Terminal::Stop, reason),
        }
    }

    fn read_policy(&self) -> Decision {
        aries_policy::read(
            &self.observation,
            self.config.level,
            self.config.cloud,
            self.consent.contains(&self.observation.package),
        )
    }

    fn retry_delay(&mut self, retryable: bool, retry_after_ms: Option<u64>) -> Option<u64> {
        if !retryable || self.retries >= self.config.max_model_retries {
            return None;
        }
        let delay = retry_after_ms.unwrap_or_else(|| {
            self.config
                .retry_delay_ms
                .saturating_mul(1 << self.retries.min(6))
        });
        self.retries += 1;
        Some(delay)
    }

    fn request(&mut self, delay_ms: u64) -> Effect {
        self.recovery.frame_ready();
        let c = &self.config;
        if self.requests >= c.max_steps.saturating_mul(5).saturating_add(4) {
            return failed("达到模型调用上限");
        }
        self.requests += 1;
        let feedback = match &self.pending_input {
            Some(answer) => format!("{}\n用户补充：{answer}", self.feedback),
            None => self.feedback.clone(),
        };
        Effect::Request {
            messages: self.history.messages(c, &self.observation, &feedback),
            image: self.observation.has_image,
            delay_ms,
        }
    }

    fn reply(&mut self, text: &str) -> Effect {
        self.retries = 0;
        let mut a = match parse(text, self.config.require_description) {
            Ok(a) => a,
            Err(e) => {
                if self.parse_repairs >= self.config.max_parse_repairs {
                    return failed(format!("动作格式修正次数已用完，本次操作未执行。{e}"));
                }
                self.parse_repairs += 1;
                self.feedback =
                    format!("本次操作未执行。{e}。请只返回一个完整的 do 或 finish，不要附加解释");
                return self.request(0);
            }
        };
        self.parse_repairs = 0;
        self.pending_input = None;
        if let Some(Effect::Request { messages, .. }) = &self.last
            && let Some(input) = messages.last()
        {
            self.history
                .remember(input.content.clone(), text, &self.config);
        }
        // A model may echo the selected surface but can never redirect an in-flight action.
        if let Some(value) = a.fields.remove("background")
            && value.parse::<bool>().ok() != Some(self.config.isolated)
        {
            return self.repair("本次任务的执行屏幕已固定，不能切换前后台");
        }
        if a.name == "finish" {
            if self.observation.picker.as_ref().is_some_and(|p| p.adding)
                && (self.config.clock_goal.is_some() || clock::creates_alarm(&self.config.goal))
            {
                return done(Terminal::Stop, "仍在添加闹钟页面，无法确认已保存");
            }
            if self.unverified_scroll || !matches!(self.intent, Intent::General) {
                return done(Terminal::Stop, "滚动目标尚未核实，未标记完成");
            }
            return done(
                Terminal::ModelReportedComplete,
                if a.message().is_empty() {
                    "模型报告已完成"
                } else {
                    a.message()
                },
            );
        }
        if self.observation.picker.is_some()
            && (self.config.clock_goal.is_some() || clock::creates_alarm(&self.config.goal))
            && self.intent.single().is_none()
            && matches!(a.name.as_str(), "swipe" | "scroll" | "scroll_to")
        {
            return self.repair(
                "闹钟滚轮需要 SetTime(hour=小时,minute=分钟)，按用户指定的 24 小时制时间调整",
            );
        }
        match a.name.as_str() {
            "observe_image" => {
                if self.observation.host || self.observation.package.is_empty() {
                    return self.repair("当前没有可截图的目标，请先打开目标应用");
                }
                if self.observation.has_image && !matches!(self.capture, Capture::Reminded) {
                    self.capture = Capture::Reminded;
                    self.feedback = "已经提供当前画面，请使用该图片做出下一步决策".into();
                    return self.request(0);
                }
                if matches!(self.capture, Capture::Ready) && !self.observation.has_image {
                    self.feedback = "请求补充当前截图".into();
                    return self.capture();
                }
                return self.manual("模型重复请求同一张截图，请检查画面后继续");
            }
            "note" => {
                if a.message().is_empty() {
                    return self.repair("记事内容为空");
                }
                self.history.note(a.message());
                self.feedback = "已保存到本次任务笔记".into();
                return self.request(0);
            }
            "interact" => {
                return self.ask(
                    Pending::Input,
                    Prompt::Input,
                    if a.message().is_empty() {
                        "请补充任务信息"
                    } else {
                        a.message()
                    },
                );
            }
            "take_over" => {
                return self.manual(if a.message().is_empty() {
                    "请手动完成当前步骤后继续"
                } else {
                    a.message()
                });
            }
            "wait" => {
                let Some(millis) = wait_ms(a.field("duration")) else {
                    return self.repair("等待时间无效");
                };
                if self.steps >= self.config.max_steps {
                    return failed("达到最大步数限制");
                }
                self.steps += 1;
                self.feedback = "等待结束，检查页面是否已就绪".into();
                return Effect::Wait {
                    millis: millis.min(86_400_000),
                };
            }
            "launch" => {
                if !a.field("package").is_empty() && !a.field("app").is_empty() {
                    return self.repair("请只指定一个启动目标");
                }
                let app = if a.field("package").is_empty() {
                    a.field("app")
                } else {
                    a.field("package")
                };
                if app.trim().is_empty() {
                    return self.repair("缺少应用名");
                }
                return Effect::Resolve {
                    app: app.to_string(),
                };
            }
            "scroll" | "scroll_to" => {
                if self.observation.host || self.observation.package.is_empty() {
                    return self.repair("请先明确列表所在的目标应用");
                }
                let single = self.intent.single();
                if let Some(direction) = single {
                    let expected = match direction {
                        aries_core::gesture::Scroll::Up => "up",
                        aries_core::gesture::Scroll::Down => "down",
                    };
                    if a.field("direction") != expected
                        || a.name != "scroll"
                        || ["text", "position", "row"]
                            .iter()
                            .any(|k| a.fields.contains_key(*k))
                    {
                        return done(Terminal::Stop, "滚动方向或目标与单次滑动指令不符，未操作");
                    }
                }
                if !self.observation.lists.is_empty()
                    || a.name == "scroll_to"
                    || a.fields.contains_key("list")
                {
                    return self.start_list(&a, single.is_some());
                }
                a = match aries_model::unbound_scroll(a) {
                    Ok(action) => action,
                    Err(msg) => {
                        self.unverified_scroll = true;
                        return self.repair(msg);
                    }
                };
            }
            "tap" | "longpress" | "doubletap" | "type" | "swipe" | "back" | "home" | "set_time" => {
            }
            "call_api" => {
                let query = match Query::parse(&a) {
                    Ok(query) => query,
                    Err(reason) => return self.repair(reason),
                };
                let o = &self.observation;
                if o.package.is_empty() || o.host || o.protected {
                    return self.repair("没有可供工具查询的目标页面");
                }
                if self.config.level == Level::Full {
                    self.approved = Some(Operation::Query(query));
                    return self.observe(self.observation.has_image);
                }
                return self.ask(
                    Pending::Approve(Operation::Query(query)),
                    Prompt::Confirm,
                    query.confirmation(&o.package),
                );
            }
            _ => return self.repair("当前能力未注册，请使用系统提示列出的设备动作"),
        }
        if self.observation.host || self.observation.package.is_empty() {
            return self.repair("未确定目标，请先启动应用");
        }
        if let Some(direction) = self.intent.single()
            && (a.name != "swipe"
                || Swipe::plan(&a, self.observation.width, self.observation.height)
                    .ok()
                    .and_then(|p| p.scroll)
                    != Some(direction))
        {
            return done(Terminal::Stop, "手势与单次滑动指令不符，未操作");
        }
        if let Err(reason) = validate(&a, &self.observation) {
            return self.repair(reason);
        }
        if a.name == "set_time"
            && let Some(goal) = &self.config.clock_goal
            && (self.observation.package != goal.package
                || Time::parse(&a) != Some(goal.time)
                || !self.observation.picker.as_ref().is_some_and(|p| p.adding))
        {
            return done(
                Terminal::Stop,
                "模型选择的闹钟时间或应用与指令不一致，未调整",
            );
        }
        if a.name == "set_time"
            && let Some(picker) = &self.observation.picker
            && let Some(target) = Time::parse(&a)
            && picker.selected() == Some(target)
        {
            if self
                .adjusted
                .as_ref()
                .is_some_and(|(key, time)| key == &picker.key && *time == target)
            {
                return done(Terminal::Stop, "闹钟已调至目标时间，未重复调整或保存");
            }
            return self.drive_time(clock::Edit::new(&self.observation, picker, target, false));
        }
        self.authorize(a)
    }

    fn authorize(&mut self, a: Action) -> Effect {
        if let Some(input) = &self.last_input
            && matches!(input.outcome, Outcome::BlockReplay)
            && same_input(&input.action, &a)
        {
            return self.manual("检测到相同操作，无法核实上次结果，请检查后继续");
        }
        let visited = self.visited.contains(a.field("package"));
        match aries_policy::action(&a, &self.observation, self.config.level, visited) {
            Decision::Allow => self.dispatch(a),
            Decision::Manual(m) => self.manual(m),
            Decision::Deny(m) => failed(m),
            Decision::Confirm(m) => {
                self.ask(Pending::Approve(Operation::Device(a)), Prompt::Confirm, m)
            }
        }
    }

    fn dispatch(&mut self, a: Action) -> Effect {
        if a.name == "set_time" {
            let (Some(picker), Some(target)) = (&self.observation.picker, Time::parse(&a)) else {
                return done(Terminal::Stop, "闹钟时间或滚轮不可用");
            };
            return self.drive_time(clock::Edit::new(&self.observation, picker, target, false));
        }
        if self.steps >= self.config.max_steps {
            return failed("达到最大步数限制");
        }
        let swipe = if a.name == "swipe" {
            match Swipe::plan(&a, self.observation.width, self.observation.height) {
                Ok(plan) => Some(plan),
                Err(message) => return self.repair(message),
            }
        } else {
            None
        };
        let point = match a.fields.get("element") {
            Some(raw) => match Pixel::plan(raw, self.observation.width, self.observation.height) {
                Ok(p) => Some(p),
                Err(message) => return self.repair(message),
            },
            None => None,
        };
        Effect::Dispatch {
            point,
            swipe,
            action: a,
            key: self.observation.key.clone(),
        }
    }
    fn retry_frame(&mut self, exhausted: &str) -> Effect {
        match self.recovery.frame_delay() {
            Some(millis) => Effect::Wait { millis },
            None => self.manual(exhausted),
        }
    }
    fn stale(&mut self, msg: &str) -> Effect {
        self.feedback = msg.into();
        match self.recovery.target_delay() {
            Some(0) => self.observe(false),
            Some(millis) => Effect::Wait { millis },
            None => self.manual("多次重新定位后操作目标仍已改变，未执行该操作。请检查页面后继续"),
        }
    }
    fn repair(&mut self, msg: &str) -> Effect {
        if self.repairs >= self.config.max_action_repairs {
            return self.manual(&format!("{msg}。自动修正次数已用完，请手动处理"));
        }
        self.repairs += 1;
        self.feedback = format!("操作未派发。{msg}，请根据新界面重新规划");
        self.observe(false)
    }

    fn executed(&mut self, action: Action, r: Dispatch) -> Effect {
        if action.name == "save_alarm" {
            self.steps += 1;
            return if r == Dispatch::Dispatched {
                done(
                    Terminal::Submitted,
                    "已核对时间并点击保存，请在系统时钟里核实",
                )
            } else {
                done(
                    Terminal::Stop,
                    "无法确认闹钟保存结果，请在时钟里核实，未重复提交",
                )
            };
        }
        if action.name == "adjust_time" {
            if r != Dispatch::Dispatched {
                return done(Terminal::Stop, "滚轮操作未确认，已停止，未重复滑动或保存");
            }
            self.steps += 1;
            self.recovery = Recovery::default();
            self.capture = Capture::Ready;
            return self.observe(false);
        }
        if action.name == "swipe" && r == Dispatch::Dispatched {
            self.navigation =
                Navigation::watch_swipe(&action, &self.observation, self.intent.single().is_some());
        }
        if let Some(nav) = &mut self.navigation {
            match r {
                Dispatch::Dispatched | Dispatch::Scrolled | Dispatch::OutcomeUnknown => {
                    if r == Dispatch::OutcomeUnknown {
                        nav.verify_only();
                    }
                    self.steps += 1;
                    self.capture = Capture::Ready;
                    self.recovery = Recovery::default();
                    self.last_input = None;
                    return self.observe(false);
                }
                Dispatch::Denied => return failed("权限或策略拒绝了列表操作"),
                _ => {
                    return done(
                        Terminal::Stop,
                        "无法在原列表执行指定操作，未切换列表或改用手势",
                    );
                }
            }
        }
        if action.name == "swipe" {
            self.unverified_scroll = r != Dispatch::Scrolled
                && Swipe::plan(&action, self.observation.width, self.observation.height)
                    .is_ok_and(|plan| plan.scroll.is_some());
            if self.intent.single().is_some()
                && matches!(
                    r,
                    Dispatch::Dispatched | Dispatch::Scrolled | Dispatch::OutcomeUnknown
                )
            {
                self.steps += 1;
                self.single_swipe_result =
                    Some((self.observation.package.clone(), r == Dispatch::Scrolled));
                return self.observe(false);
            }
        }
        if matches!(r, Dispatch::Scrolled | Dispatch::Dispatched) {
            self.reached = None;
            if action.name != "swipe" {
                self.unverified_scroll = false;
            }
        }
        match r {
            Dispatch::Stale => self.stale("目标已过期，请根据最新画面重新定位"),
            Dispatch::TargetNotFound => self.repair("目标不存在或已变化"),
            Dispatch::FocusRequired => self.repair("输入框未正确聚焦，请先点击目标输入框"),
            Dispatch::InvalidArgument => self.repair("参数不正确"),
            Dispatch::Unsupported => self.repair("当前通道不支持这项能力"),
            Dispatch::Denied => failed("权限或策略拒绝了操作"),
            Dispatch::OutcomeUnknown => {
                self.steps += 1;
                self.last_input = Some(DeviceInput {
                    action,
                    outcome: Outcome::Unknown,
                });
                self.no_progress += 1;
                self.observe(false)
            }
            Dispatch::Scrolled | Dispatch::Dispatched => {
                self.steps += 1;
                self.repairs = 0;
                self.recovery = Recovery::default();
                self.capture = Capture::Ready;
                if r == Dispatch::Scrolled {
                    // A matching scroll delta is evidence of movement even when
                    // a recycling list presents exactly the same accessibility tree.
                    self.no_progress = 0;
                    self.last_input = None;
                    self.feedback = "列表已滚动，请检查新内容再决定下一步".into();
                    return self.observe(false);
                }
                self.last_input = Some(DeviceInput {
                    action,
                    outcome: Outcome::AwaitingObservation {
                        before: self.observation.progress_key().to_owned(),
                    },
                });
                self.feedback = "操作已派发，请用新界面验证结果".into();
                self.observe(false)
            }
        }
    }
    fn answer(&mut self, accepted: bool, text: &str) -> Effect {
        if !accepted {
            return done(Terminal::Cancelled, "用户已拒绝或结束交互");
        }
        match self.pending.take() {
            Some(Pending::Read(pkg)) => {
                self.consent.insert(pkg);
                self.feedback = "已获得本次任务的页面读取授权".into()
            }
            Some(Pending::Approve(operation)) => {
                if let Operation::Device(a) = &operation
                    && a.name == "launch"
                {
                    // Entry consent is distinct from transmitting private content to a cloud model.
                    if !self.config.cloud || !aries_policy::private_package(a.field("package")) {
                        self.consent.insert(a.field("package").to_string());
                    }
                    self.visited.insert(a.field("package").to_string());
                    return self.dispatch(a.clone());
                }
                self.approved = Some(operation);
                return self.observe(self.observation.has_image);
            }
            Some(Pending::Input) => {
                if text.trim().is_empty() {
                    return self.ask(Pending::Input, Prompt::Input, "请填写回答");
                }
                self.pending_input = Some(text.chars().take(1024).collect());
                self.feedback = "已收到回答，请结合最新界面继续".into();
            }
            Some(Pending::TakeOver) => {
                self.feedback = "用户已接管并恢复，请检查目前进度".into();
                self.repairs = 0;
                self.recovery = Recovery::default();
                self.capture = Capture::Ready;
            }
            Some(Pending::Verify) => {
                self.feedback = "用户已核查上一步，请根据当前状态继续，不能重放相同操作".into()
            }
            None => return failed("交互已失效"),
        }
        self.observe(false)
    }
}

fn same_input(left: &Action, right: &Action) -> bool {
    if left.name != right.name {
        return false;
    }
    // Compare the input itself, independent of labels, target hints and spelling.
    match left.name.as_str() {
        "launch" => left.field("package") == right.field("package"),
        "type" => left.field("text") == right.field("text"),
        "swipe" => {
            ["start", "end"]
                .iter()
                .all(|k| match (point(left.field(k)), point(right.field(k))) {
                    (Some((x, y)), Some((u, v))) => (x - u).abs() <= 20.0 && (y - v).abs() <= 20.0,
                    _ => false,
                })
        }
        "tap" | "longpress" | "doubletap" => {
            left.field("id") == right.field("id")
                && point(left.field("element")) == point(right.field("element"))
        }
        _ => true,
    }
}

fn validate(a: &Action, o: &Observation) -> Result<(), &'static str> {
    // Do not let a second selector override the target evaluated by policy.
    let fields: &[&str] = match a.name.as_str() {
        "tap" if a.fields.contains_key("id") => &["id"],
        "tap" | "longpress" | "doubletap" => &["element"],
        "set_time" => &["hour", "minute"],
        "save_alarm" => &["key"],
        "swipe" => &["start", "end", "duration"],
        "type" => &[
            "text",
            "id",
            "element",
            "resourceid",
            "resource_id",
            "contentdesc",
            "content_desc",
            "classname",
            "class_name",
            "elementtext",
            "element_text",
            "targettext",
            "target_text",
        ],
        _ => &[],
    };
    if a.fields
        .keys()
        .any(|k| !matches!(k.as_str(), "desc" | "description") && !fields.contains(&k.as_str()))
    {
        return Err(if a.name == "swipe" {
            "滑动参数冲突或不受支持。请使用 Scroll 的 direction，或 Swipe 的 start、end 和可选的 duration"
        } else {
            "参数冲突或不受支持，请只使用提示中的参数"
        });
    }
    if let Some(id) = a.fields.get("id")
        && !o.targets.contains_key(id)
    {
        return Err("目标 ID 不存在");
    }
    match a.name.as_str() {
        "tap" if !a.field("id").is_empty() => {
            if a.field("id").parse::<u32>().is_err() {
                return Err("目标 ID 无效");
            }
        }
        "tap" | "longpress" | "doubletap" => {
            if !valid_point(a.field("element")) {
                return Err("点击需要明确的元素或坐标");
            }
        }
        "save_alarm" => {
            if !o.picker.as_ref().is_some_and(|p| {
                p.key == a.field("key") && p.adding && p.can_save_once && p.selected().is_some()
            }) {
                return Err("无法核实闹钟保存目标");
            }
        }
        "set_time" => {
            if o.picker.as_ref().and_then(|p| p.selected()).is_none() {
                return Err("当前页面没有可确认选中值的闹钟滚轮");
            }
            Time::parse(a).ok_or("SetTime 需要 0 到 23 的 hour 和 0 到 59 的 minute")?;
        }
        "swipe" => {
            Swipe::plan(a, o.width, o.height)?;
        }
        "type" => {
            if a.fields
                .get("element")
                .is_some_and(|point| !valid_point(point))
            {
                return Err("输入目标无效");
            }
            if a.field("text").is_empty() {
                return Err("缺少输入文字");
            }
            if !o.focused {
                return Err("输入框未聚焦，请先点击正确的输入框");
            }
        }
        _ => {}
    }
    Ok(())
}
