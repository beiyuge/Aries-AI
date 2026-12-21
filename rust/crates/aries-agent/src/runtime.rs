//! The portable task loop. Android implements one cancellable I/O operation per
//! turn. No task state, continuations or JNI references live beyond run().
use super::{Agent, Workflow, done, failed};
use aries_core::{Config, Dispatch, Effect, Event, Prompt, Terminal};
use aries_model::route::{self, Route};
use aries_model::{Receipt, Scope};
use serde::{Deserialize, Serialize};

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Task {
    #[serde(flatten)]
    pub config: Config,
    /// Set by the chat handoff. Direct tasks ask the model before any display I/O.
    pub background: Option<bool>,
    #[serde(default)]
    pub background_available: bool,
    #[serde(default = "default_idle")]
    pub idle_timeout_ms: u64,
}

fn default_idle() -> u64 {
    180_000
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Turn {
    pub run_id: String,
    pub sequence: u64,
    pub steps: u32,
    pub max_steps: u32,
    pub background: Option<bool>,
    pub status: Status,
    pub prompt_id: u64,
    pub progress: &'static str,
    pub timeout_ms: Option<u64>,
    pub settle_ms: u64,
    pub effect: Effect,
}

#[derive(Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Status {
    Running,
    Paused,
    WaitingConfirm,
    WaitingInput,
    TakeOver,
    Verify,
    #[serde(untagged)]
    End(Terminal),
}

pub trait Host {
    type Error;
    /// Monotonic milliseconds. Model retries share one deadline.
    fn now_ms(&self) -> u64;
    fn exchange(&mut self, turn: &Turn) -> Result<Event, Self::Error>;
}

fn status(effect: &Effect) -> Status {
    match effect {
        Effect::Done { status, .. } => Status::End(*status),
        Effect::Paused => Status::Paused,
        Effect::Ask { kind, .. } => match kind {
            Prompt::Confirm => Status::WaitingConfirm,
            Prompt::Input => Status::WaitingInput,
            Prompt::TakeOver => Status::TakeOver,
            Prompt::Verify => Status::Verify,
        },
        _ => Status::Running,
    }
}

#[derive(Clone, Copy)]
enum Trigger {
    User,
    Review,
    ReviewUnavailable,
    Retry,
    Tool,
    Executed(Dispatch),
    Blocked,
    Other,
}

impl Trigger {
    fn from_event(event: &Event, agent: &Agent) -> Self {
        match event {
            Event::Timeout | Event::RequestFailed { .. }
                if matches!(agent.awaiting, super::Await::Review(_)) =>
            {
                Self::ReviewUnavailable
            }
            Event::Reviewed { message: None } => Self::ReviewUnavailable,
            Event::Answer { accepted: true, .. } | Event::Resume => Self::User,
            Event::RequestFailed { .. } => Self::Retry,
            Event::Blocked { .. } => Self::Blocked,
            Event::Model { .. } => Self::Tool,
            Event::Reviewed { .. } => Self::Review,
            Event::Executed { result } => Self::Executed(*result),
            _ => Self::Other,
        }
    }
}

/// These identifiers map to Android resources. They never contain screen text,
/// model output, user input, coordinates or application identifiers.
fn progress(effect: &Effect, trigger: Trigger, session: &Session) -> &'static str {
    match effect {
        Effect::Review { .. } => "smart_review",
        Effect::Observe { .. } if matches!(trigger, Trigger::Review) => "smart_approved",
        Effect::Ask { .. } if matches!(trigger, Trigger::ReviewUnavailable) => "smart_unavailable",
        Effect::Ask { .. } if matches!(trigger, Trigger::Review) => "smart_manual",
        Effect::Ask {
            kind: Prompt::Confirm,
            ..
        } if session.agent.config.level == aries_core::Level::Smart => {
            if session.agent.config.user_request.is_none() {
                "smart_no_origin"
            } else {
                "smart_required"
            }
        }
        Effect::Request { .. } if matches!(trigger, Trigger::Retry) => "retry",
        Effect::Request { .. } if matches!(session.phase, Phase::Select) => "route",
        Effect::Request { .. } => session.agent.planner.notice().unwrap_or(
            if session.agent.config.inspect_app.is_some() {
                "inspect"
            } else {
                "model"
            },
        ),
        Effect::Prepare { background: true } => "background",
        Effect::Prepare { background: false } => "foreground",
        Effect::Observe { .. } | Effect::Wait { .. }
            if matches!(
                session.agent.flow,
                Workflow::Clock(_) | Workflow::VerifyAlarm { .. }
            ) =>
        {
            "clock_verify"
        }
        Effect::Dispatch { action, .. } if action.name == "adjust_time" => "clock_adjust",
        Effect::Dispatch { action, .. } if action.name == "save_alarm" => "clock_save",
        Effect::Observe { .. } | Effect::Wait { .. }
            if matches!(session.agent.flow, Workflow::List(_)) =>
        {
            "list_verify"
        }
        Effect::Observe { image } => match trigger {
            Trigger::Executed(Dispatch::Stale) => "stale",
            Trigger::Executed(Dispatch::OutcomeUnknown) => "unknown",
            Trigger::Executed(Dispatch::Scrolled) => "scrolled",
            Trigger::Executed(Dispatch::Dispatched) => "verify",
            Trigger::Executed(_) => session.agent.planner.notice().unwrap_or("tool_error"),
            _ if matches!(session.agent.flow, Workflow::Read(_)) && !image => "tool_read",
            _ if *image => "image",
            _ => "read",
        },
        Effect::Resolve { .. } => "resolve",
        Effect::Dispatch { action, .. } if let Some(plan) = &action.list => {
            if plan.position.is_some() {
                "list_position"
            } else {
                "list_page"
            }
        }
        Effect::Dispatch { action, .. } if action.name == "swipe" => "swipe",
        Effect::Dispatch { .. } => "dispatch",
        Effect::Wait { .. } if matches!(trigger, Trigger::Executed(Dispatch::Stale)) => "stale",
        Effect::Wait { .. } => "wait",
        Effect::Ask { .. } => "ask",
        Effect::Paused => "paused",
        Effect::Done { .. } if matches!(trigger, Trigger::Blocked) => "blocked",
        Effect::Done { .. } => "end",
    }
}

struct Deadlines {
    last_activity: u64,
    idle: u64,
    decision: Option<u64>,
    model_ms: u64,
}

impl Deadlines {
    fn budget(&mut self, now: u64, trigger: Trigger, effect: &Effect) -> Option<u64> {
        if matches!(
            trigger,
            Trigger::User
                | Trigger::Tool
                | Trigger::Executed(Dispatch::Dispatched | Dispatch::Scrolled)
        ) {
            self.last_activity = now;
        }
        if !matches!(trigger, Trigger::Retry) || !matches!(effect, Effect::Request { .. }) {
            self.decision = None;
        }
        let idle = if self.idle == 0 {
            u64::MAX
        } else {
            self.idle
                .saturating_sub(now.saturating_sub(self.last_activity))
        };
        match effect {
            Effect::Paused | Effect::Done { .. } => None,
            Effect::Ask { .. } => Some(300_000),
            Effect::Review { .. } => Some(idle.min(30_000)),
            Effect::Request { .. } => {
                let end = self
                    .decision
                    .get_or_insert_with(|| now.saturating_add(self.model_ms));
                Some(idle.min(end.saturating_sub(now)))
            }
            _ => (idle != u64::MAX).then_some(idle),
        }
    }
}

enum Phase {
    Select,
    Prepare,
    Resolve,
    Active,
}

struct Session {
    agent: Agent,
    available: bool,
    route: Option<Route>,
    phase: Phase,
    paused: bool,
}

impl Session {
    fn startup(&self, delay_ms: u64) -> Effect {
        // A reviewed handoff must never ask for routing or prepare another display.
        if self.agent.config.reviewed_alarm.is_some()
            && self.route.as_ref().is_none_or(|r| r.background)
        {
            return done(Terminal::Stop, "无法在其他屏幕继续系统闹钟请求");
        }
        let Some(route) = &self.route else {
            let mut messages = route::messages(&self.agent.config.goal, self.available);
            if self.agent.planner.invalid_turns > 0 {
                messages[0].content.push_str(" 上次没有得到唯一有效的工具请求，未执行任何操作。请重新调用一次 select_display，必须提供布尔参数 background。");
            }
            return Effect::Request {
                messages,
                tools: Scope::Route.schemas(),
                image: false,
                delay_ms,
            };
        };
        if route.background && !self.available {
            return failed("后台执行需要已连接并授权的 Shizuku，未切换到主屏");
        }
        if let Phase::Resolve = self.phase
            && let Some(app) = &route.app
        {
            return Effect::Resolve {
                app: app.as_str().into(),
            };
        }
        Effect::Prepare {
            background: route.background,
        }
    }

    fn activate(&mut self, package: String) -> Effect {
        self.phase = Phase::Active;
        self.agent.config.isolated = self.route.as_ref().is_some_and(|r| r.background);
        self.agent.config.launch = package;
        self.agent.advance(Event::Start)
    }

    fn advance(&mut self, event: Event) -> Effect {
        if matches!(self.phase, Phase::Active) {
            return self.agent.advance(event);
        }
        let config = &self.agent.config;
        match event {
            Event::Blocked { cause } => super::blocked(cause),
            Event::Cancel => done(Terminal::Cancelled, "用户已停止任务"),
            Event::Timeout => done(Terminal::Timeout, "任务等待超时，已停止"),
            Event::Pause => {
                self.paused = true;
                Effect::Paused
            }
            Event::Resume if self.paused => {
                self.paused = false;
                self.startup(0)
            }
            _ if self.paused => Effect::Paused,
            Event::Start => {
                if config.goal.trim().is_empty() || config.run_id.is_empty() {
                    return failed("任务或任务标识为空");
                }
                if let Some(app) = &config.inspect_app
                    && (self.route.is_none()
                        || !aries_core::apps::inspection_target(&config.goal, app)
                        || config.clock_goal.is_some()
                        || config.reviewed_alarm.is_some()
                        || config.verify_alarm_list)
                {
                    return failed("查看任务缺少明确的应用或屏幕，未启动应用");
                }
                self.startup(0)
            }
            Event::RequestFailed {
                retryable,
                retry_after_ms,
            } if matches!(self.phase, Phase::Select) => {
                match self.agent.retry_delay(retryable, retry_after_ms) {
                    Some(delay) => self.startup(delay),
                    None => failed("模型未能选择执行屏幕"),
                }
            }
            Event::Model { message } if matches!(self.phase, Phase::Select) => {
                self.agent.planner.retries = 0;
                match self
                    .agent
                    .planner
                    .conversation
                    .begin(&message)
                    .and_then(route::select)
                {
                    Ok(route) => {
                        self.agent.planner.invalid_turns = 0;
                        self.route = Some(route);
                        self.phase = Phase::Prepare;
                        self.agent.planner.record(Receipt::ok(
                            "display_bound",
                            "执行屏幕已固定，请按本轮可用工具继续",
                        ));
                        self.startup(0)
                    }
                    Err(reason) => {
                        let p = &mut self.agent.planner;
                        p.conversation.retry(reason);
                        p.invalid_turns += 1;
                        if p.invalid_turns <= self.agent.config.max_model_retries.clamp(1, 3) {
                            self.startup(0)
                        } else {
                            failed(format!("重试后仍未能选择执行屏幕，未操作设备。{reason}"))
                        }
                    }
                }
            }
            Event::Prepared { ready } if matches!(self.phase, Phase::Prepare) => {
                let Some(route) = &self.route else {
                    return failed("未选择执行屏幕");
                };
                if !ready {
                    return failed(if route.background {
                        "后台虚拟屏不可用，未切换到主屏"
                    } else {
                        "无法连接主屏，请检查无障碍服务和设备权限"
                    });
                }
                if route.app.is_some() {
                    self.phase = Phase::Resolve;
                    self.startup(0)
                } else {
                    self.activate(String::new())
                }
            }
            Event::Resolved { package } if matches!(self.phase, Phase::Resolve) => {
                let requested = self.route.as_ref().and_then(|route| route.app.as_deref());
                if !requested
                    .is_some_and(|app| aries_core::apps::LaunchTarget::from(app).accepts(&package))
                {
                    if config.inspect_app.is_some() {
                        return failed("无法核对指定应用，未读取其他页面");
                    }
                    // An absent app is recoverable. An unexpected non-empty reply
                    // violates the launch binding. Do not observe an unrelated app.
                    if !package.is_empty() {
                        return done(Terminal::Stop, "返回的应用与目标不匹配，未启动应用");
                    }
                    self.agent.planner.record(Receipt::error(
                        "app_not_found",
                        "未找到指定应用，请核实名称并重新选择",
                    ));
                }
                self.activate(package)
            }
            _ => failed("启动事件顺序不正确，已停止"),
        }
    }
}

/// One native invocation owns one task. An exchange only returns after
/// completion or cancellation, so a second effect cannot race a prior one.
pub fn run<H: Host>(task: Task, host: &mut H) -> Result<Turn, H::Error> {
    let mut deadlines = Deadlines {
        last_activity: host.now_ms(),
        idle: task.idle_timeout_ms,
        decision: None,
        model_ms: task.config.reasoning_effort.timeout_ms(),
    };
    // An exact local clock procedure is already bound to a system app. A
    // caller-specified display still takes precedence, including background.
    let background = task.background.or_else(|| {
        (task.config.verify_alarm_list && task.config.clock_goal.is_some()).then_some(false)
    });
    let route = background.map(|background| Route {
        background,
        app: task.config.inspect_app.clone(),
    });
    let mut session = Session {
        agent: Agent::new(task.config),
        route,
        available: task.background_available,
        phase: if background.is_some() {
            Phase::Prepare
        } else {
            Phase::Select
        },
        paused: false,
    };
    let mut event = Event::Start;
    let mut sequence = 0;
    loop {
        sequence += 1;
        // Drop the observation, model text or private user input as soon as
        // the reducer consumes it. Scheduling only needs the type of event.
        let mut trigger = Trigger::from_event(&event, &session.agent);
        let mut effect = session.advance(event);
        let background = session.route.as_ref().map(|r| r.background);
        let mut timeout_ms = deadlines.budget(host.now_ms(), trigger, &effect);
        if timeout_ms == Some(0) {
            trigger = Trigger::from_event(&Event::Timeout, &session.agent);
            effect = session.advance(Event::Timeout);
            // A reviewer that never got a budget still falls back to a
            // bounded human prompt. All other timeout paths are terminal.
            timeout_ms = deadlines.budget(host.now_ms(), trigger, &effect);
        }
        let settling = background == Some(false) && matches!(trigger, Trigger::User);
        let turn = Turn {
            run_id: session.agent.run_id().to_owned(),
            sequence,
            steps: session.agent.steps,
            max_steps: session.agent.config.max_steps,
            background,
            status: status(&effect),
            prompt_id: if matches!(effect, Effect::Ask { .. }) {
                sequence
            } else {
                0
            },
            progress: progress(&effect, trigger, &session),
            settle_ms: if settling { 400 } else { 0 },
            timeout_ms,
            effect,
        };
        if matches!(turn.status, Status::End(_)) {
            return Ok(turn);
        }
        event = host.exchange(&turn)?;
    }
}
