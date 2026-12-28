//! One serial event loop, shared by foreground and isolated displays.
//! The host is an I/O port. It can return an observation, a tool choice or a
//! dispatch receipt, but cannot decide what to retry, confirm or mark complete.
pub mod alarm;
mod alarm_scene;
pub mod approval;
pub mod chat;
mod clock;
mod device;
pub mod entry;
mod frame;
mod guard;
mod intent;
mod navigation;
pub mod picker;
mod planner;
mod procedures;
mod reading;
mod recovery;
pub mod runtime;
mod tools;

use aries_core::TaskMessage;
use aries_core::clock::Time;
use aries_core::{Action, Config, Dispatch, Effect, Event, Observation, Prompt, Terminal};
use aries_model::Receipt;
use guard::{Access, Pending};
use intent::Intent;
use navigation::{Destination, Navigation};
use planner::Planner;
use recovery::Recovery;
use tools::Read;

/// Retain just enough to validate the next event. In particular a pending
/// HTTP request doesn't pin another copy of its complete transcript.
enum Await {
    Start,
    Frame(bool),
    Review(String),
    Model,
    Resolve(aries_core::apps::LaunchTarget),
    Dispatch(Action, bool),
    Answer(Prompt, TaskMessage),
    Wake,
    Paused(Box<Await>),
    End(Terminal, TaskMessage),
}

impl Await {
    fn after(effect: &Effect) -> Self {
        match effect {
            Effect::Observe { image } => Self::Frame(*image),
            Effect::Request { .. } => Self::Model,
            Effect::Review { review } => Self::Review(review.id.clone()),
            Effect::Resolve { app } => Self::Resolve(app.clone()),
            Effect::Dispatch { action, swipe, .. } => Self::Dispatch(
                action.clone(),
                action.list.is_some() || swipe.as_ref().and_then(|s| s.scroll).is_some(),
            ),
            Effect::Ask { kind, message } => Self::Answer(*kind, message.clone()),
            Effect::Wait { .. } => Self::Wake,
            Effect::Done { status, message } => Self::End(*status, message.clone()),
            Effect::Prepare { .. } | Effect::Paused => unreachable!("handled by the session"),
        }
    }
}

/// One action or one group of reads can own several asynchronous host operations.
/// Continuations are mutually exclusive and never inferred from model text.
#[derive(Default)]
enum Workflow {
    #[default]
    Idle,
    Read(Vec<Read>),
    RefreshTools,
    List(Navigation),
    Clock(clock::Edit),
    SingleSwipe {
        package: String,
        confirmed: bool,
    },
    VerifyAlarm {
        reads: u8,
        acknowledged: bool,
    },
}

#[derive(Default)]
struct Evidence {
    sent: Option<Sent>,
    /// A system chooser can interrupt a launch for several tool turns.
    /// Never accept a different destination as evidence for that launch.
    pending_package: Option<String>,
    blocked: Vec<(String, Action)>,
    reached: Option<Destination>,
    failed_list: Option<(String, Destination)>,
    adjusted: Option<(String, Time)>,
    unverified_scroll: bool,
    uncertain: bool,
}

enum Sent {
    Awaiting { action: Action, before: String },
    Unknown(Action),
}

pub struct Agent {
    config: Config,
    intent: Intent,
    pub steps: u32,
    awaiting: Await,
    flow: Workflow,
    observation: Observation,
    planner: Planner,
    access: Access,
    evidence: Evidence,
    recovery: Recovery,
    clock_entry: procedures::ClockEntry,
    had_target: bool,
}

fn done(status: Terminal, message: TaskMessage) -> Effect {
    Effect::Done { status, message }
}
fn blocked(cause: aries_core::Blocker) -> Effect {
    failed(TaskMessage::Blocked { cause })
}

fn failed(message: TaskMessage) -> Effect {
    done(Terminal::Failed, message)
}

impl Agent {
    pub fn new(config: Config) -> Self {
        Self {
            intent: if config.inspect_app.is_some() {
                Intent::General
            } else {
                Intent::parse(&config.goal)
            },
            config,
            steps: 0,
            awaiting: Await::Start,
            flow: Workflow::Idle,
            observation: Observation::default(),
            planner: Planner::default(),
            access: Access::default(),
            evidence: Evidence::default(),
            recovery: Recovery::default(),
            clock_entry: procedures::ClockEntry::default(),
            had_target: false,
        }
    }

    pub fn run_id(&self) -> &str {
        &self.config.run_id
    }

    pub fn advance(&mut self, event: Event) -> Effect {
        if let Await::End(status, message) = &self.awaiting {
            return done(*status, message.clone());
        }
        if matches!(event, Event::Pause) && !matches!(self.awaiting, Await::Paused(_)) {
            let state = std::mem::replace(&mut self.awaiting, Await::Start);
            self.awaiting = Await::Paused(Box::new(state));
            self.access.approved = None;
            self.access.review = None;
            return Effect::Paused;
        }
        if matches!(self.awaiting, Await::Paused(_))
            && !matches!(event, Event::Cancel | Event::Timeout | Event::Resume)
        {
            return Effect::Paused;
        }
        let state = std::mem::replace(&mut self.awaiting, Await::Start);
        let effect = self.transition(state, event);
        self.awaiting = Await::after(&effect);
        effect
    }

    fn transition(&mut self, state: Await, event: Event) -> Effect {
        match (state, event) {
            (_, Event::Cancel) => done(Terminal::Cancelled, TaskMessage::Cancelled),
            (Await::Dispatch(..), Event::Timeout) => {
                done(Terminal::Timeout, TaskMessage::DeviceTimeout)
            }
            (Await::Review(id), Event::Reviewed { message }) => {
                self.reviewed(&id, message.as_ref())
            }
            (Await::Review(id), Event::Timeout | Event::RequestFailed { .. }) => {
                self.reviewed(&id, None)
            }
            (Await::Model, Event::Timeout) => done(Terminal::Timeout, TaskMessage::ModelTimeout),
            (_, Event::Timeout) => done(Terminal::Timeout, TaskMessage::IdleTimeout),
            (Await::Paused(previous), Event::Resume) => match *previous {
                Await::Answer(kind, message) => Effect::Ask { kind, message },
                Await::Dispatch(action, _) => self.executed(action, Dispatch::OutcomeUnknown),
                _ => {
                    self.planner.invalidate();
                    self.planner.record(Receipt::error(
                        "interrupted",
                        "任务已恢复，重新读取当前界面",
                    ));
                    self.observe(false)
                }
            },
            (Await::Start, Event::Start) => {
                if self.config.goal.trim().is_empty() {
                    return failed(TaskMessage::EmptyGoal);
                }
                if let Some(app) = &self.config.inspect_app
                    && (!aries_core::apps::LaunchTarget::from(app.as_str())
                        .accepts(&self.config.launch)
                        || !aries_core::apps::inspection_target(&self.config.goal, app)
                        || self.config.reviewed_alarm.is_some()
                        || self.config.clock_goal.is_some()
                        || self.config.verify_alarm_list)
                {
                    return failed(TaskMessage::InspectionUnbound);
                }
                if self.config.launch.is_empty() {
                    self.observe(false)
                } else {
                    self.launch(self.config.launch.clone())
                }
            }
            (Await::Frame(image), Event::Observed { observation }) => {
                self.observed(*observation, image)
            }
            (_, Event::Blocked { cause }) => blocked(cause),
            (Await::Model, Event::Model { message }) => self.choose_tool(&message),
            (
                Await::Model,
                Event::RequestFailed {
                    retryable,
                    retry_after_ms,
                },
            ) => match self.retry_delay(retryable, retry_after_ms) {
                Some(delay) => self.request(delay),
                None => failed(TaskMessage::RequestFailed),
            },
            (Await::Resolve(target), Event::Resolved { package }) if !target.accepts(&package) => {
                self.reject("app_not_found", "未找到该应用，请核实应用名")
            }
            (Await::Resolve(_), Event::Resolved { package }) => self.launch(package),
            (
                Await::Dispatch(_, false),
                Event::Executed {
                    result: Dispatch::Scrolled,
                },
            ) => failed(TaskMessage::InvalidScrollReceipt),
            (Await::Dispatch(action, _), Event::Executed { result }) => {
                self.executed(action, result)
            }
            (Await::Answer(..), Event::Answer { accepted, text }) => self.answer(accepted, &text),
            (Await::Wake, Event::Wake) => self.observe(false),
            _ => failed(TaskMessage::EventOrder),
        }
    }

    fn launch(&mut self, package: String) -> Effect {
        let mut action = Action::new("launch");
        action.fields.insert("package".into(), package);
        self.authorize(action)
    }
    fn observe(&self, image: bool) -> Effect {
        Effect::Observe { image }
    }
    fn ask(&mut self, pending: Pending, kind: Prompt, message: TaskMessage) -> Effect {
        self.access.pending = Some(pending);
        Effect::Ask { kind, message }
    }
    fn manual(&mut self, message: TaskMessage) -> Effect {
        self.ask(Pending::TakeOver, Prompt::TakeOver, message)
    }
}
