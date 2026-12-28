//! Wire types shared by the portable state machine and its host.
//! Images stay in a platform-owned buffer. An observation identifies a single usable frame.
pub mod apps;
pub mod clock;
pub mod gesture;
pub mod list;
pub mod task;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::BTreeMap;
pub use task::TaskMessage;

#[derive(Debug, Default, Clone, Copy, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Level {
    Cautious,
    #[default]
    Balanced,
    Convenient,
    /// Task review plus local checks of the immediate effect of each input.
    Smart,
    /// Explicit user opt-in for unattended operations during this run.
    Full,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ReasoningEffort {
    #[default]
    Default,
    None,
    Minimal,
    Low,
    Medium,
    High,
    Xhigh,
    Max,
    Ultra,
}

impl ReasoningEffort {
    pub fn timeout_ms(self) -> u64 {
        match self {
            Self::Default | Self::None | Self::Minimal => 45_000,
            Self::Low => 60_000,
            Self::Medium => 90_000,
            Self::High => 150_000,
            Self::Xhigh => 180_000,
            Self::Max => 240_000,
            Self::Ultra => 300_000,
        }
    }
}

#[derive(Clone, Debug, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Config {
    pub run_id: String,
    pub goal: String,
    /// Only the original live user turn, never the planner's instruction or a restored proposal.
    pub user_request: Option<String>,
    /// Optional scoped main-agent lookup. Resolve the exact label once before observing.
    pub inspect_app: Option<String>,
    pub clock_goal: Option<clock::ClockGoal>,
    pub reviewed_alarm: Option<clock::ReviewedAlarm>,
    #[serde(skip)]
    pub launch: String,
    pub level: Level,
    /// Isolated surfaces may start empty and require their own image before
    /// acting. Android alone selects and owns the input transport.
    #[serde(skip)]
    pub isolated: bool,
    pub cloud: bool,
    pub verify_alarm_list: bool,
    pub reasoning_effort: ReasoningEffort,
    pub max_steps: u32,
    pub max_model_retries: u32,
    pub retry_delay_ms: u64,
    pub max_history_turns: usize,
    pub max_context_tokens: usize,
}
impl Default for Config {
    fn default() -> Self {
        Self {
            run_id: String::new(),
            goal: String::new(),
            user_request: None,
            inspect_app: None,
            clock_goal: None,
            reviewed_alarm: None,
            launch: String::new(),
            level: Level::Balanced,
            isolated: false,
            cloud: true,
            verify_alarm_list: false,
            reasoning_effort: ReasoningEffort::default(),
            max_steps: 100,
            max_model_retries: 3,
            retry_delay_ms: 700,
            max_history_turns: 6,
            max_context_tokens: 20_000,
        }
    }
}

/// Accessibility facts from Android. Model-visible fields are explicitly
/// projected by the read tools. Host-only fields never leave the device.
#[derive(Debug, Default, Clone, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase", deny_unknown_fields)]
pub struct Control {
    pub role: String,
    pub clickable: bool,
    pub long_clickable: bool,
    pub editable: bool,
    // Host-only facts. Never pass node geometry, hints or paths through
    // read_screen or accept them as arguments to a model tool.
    pub caption: Option<String>,
    /// Opaque Android identity of a fixed tap target outside scrolling rows.
    /// Never sent to either model or accepted from a tool call.
    pub tap_key: Option<String>,
    pub bounds: Option<[i32; 4]>,
    pub focused: bool,
    /// Local-only evidence for an icon or a generic label. The model cannot
    /// see or supply the widget's resource name or its additional description.
    pub action_hint: Option<String>,
    pub description: Option<String>,
    pub disabled: bool,
    pub selected: bool,
    pub checked: Option<bool>,
}

#[derive(Debug, Default, Deserialize, Clone)]
#[serde(default, rename_all = "camelCase")]
pub struct Observation {
    /// Stable signature of the surface and visible targets (independent of transient screen ids).
    pub key: String,
    /// Structural key independent of whether a screenshot was attached. Only used
    /// for progress checks. It never authorizes a dispatch.
    pub content_key: String,
    /// Host-only display/window/task identity. Never authorizes an input or an image.
    pub window_key: String,
    pub package: String,
    pub text: String,
    pub targets: BTreeMap<String, String>,
    pub controls: BTreeMap<String, Control>,
    pub lists: Vec<list::ListInfo>,
    pub picker: Option<clock::Picker>,
    pub alarm_cells: Option<Vec<clock::AlarmCell>>,
    #[serde(skip)]
    pub alarm: Option<clock::AlarmScene>,
    pub has_image: bool,
    pub poor_tree: bool,
    pub protected: bool,
    /// Set by the Android window selector, never accepted as a tool argument.
    pub system_window: bool,
    pub host: bool,
    pub focused: bool,
    pub width: u32,
    pub height: u32,
}

impl Observation {
    /// A caption must come from the same device-side subtree as the action.
    /// It never substitutes for a missing ID or overrides a named button.
    pub fn action_label(&self, id: &str) -> Option<&str> {
        let label = self.targets.get(id)?;
        if label.trim().is_empty()
            && !self.window_key.is_empty()
            && let Some(control) = self.controls.get(id)
            && (control.clickable || control.long_clickable)
            && !control.disabled
            && !control.editable
            && control.checked.is_none()
            && let Some(caption) = &control.caption
        {
            return Some(caption);
        }
        Some(label)
    }

    /// A missing window key needs an exact frame match in addition to this check.
    pub fn same_window(&self, other: &Self) -> bool {
        self.package == other.package
            && self.system_window == other.system_window
            && self.window_key == other.window_key
            && (self.width, self.height) == (other.width, other.height)
    }

    pub fn progress_key(&self) -> &str {
        if self.content_key.is_empty() {
            &self.key
        } else {
            &self.content_key
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct Action {
    pub name: String,
    pub fields: BTreeMap<String, String>,
    /// Only the reducer can bind this to a list in the current observation.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub list: Option<list::ListPlan>,
}
impl Action {
    pub fn new(name: &str) -> Self {
        Self {
            name: name.into(),
            fields: BTreeMap::new(),
            list: None,
        }
    }
    pub fn field(&self, name: &str) -> &str {
        self.fields.get(name).map(String::as_str).unwrap_or("")
    }
    pub fn message(&self) -> &str {
        ["message", "text", "content", "desc"]
            .into_iter()
            .map(|k| self.field(k))
            .find(|s| !s.trim().is_empty())
            .unwrap_or("")
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Deserialize, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Dispatch {
    Dispatched,
    Scrolled,
    Stale,
    TargetNotFound,
    InvalidArgument,
    FocusRequired,
    Unsupported,
    Denied,
    OutcomeUnknown,
}

/// Terminal refusals carry a fixed code only. Server bodies, package names,
/// screen labels and exception messages must never become execution logs.
#[derive(Clone, Copy, Debug, Deserialize, Serialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Blocker {
    ModelCredentials,
    ModelAccess,
    SystemPermission,
    AccessibilityLost,
    ShizukuLost,
    ProtectedSurface,
    ReviewChanged,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Event {
    Blocked {
        cause: Blocker,
    },
    Start,
    Prepared {
        ready: bool,
    },
    Observed {
        observation: Box<Observation>,
    },
    Model {
        message: Value,
    },
    Reviewed {
        message: Option<Value>,
    },
    RequestFailed {
        retryable: bool,
        #[serde(rename = "retryAfterMs")]
        retry_after_ms: Option<u64>,
    },
    Resolved {
        package: String,
    },
    Executed {
        result: Dispatch,
    },
    Answer {
        accepted: bool,
        text: String,
    },
    Wake,
    Pause,
    Resume,
    Cancel,
    Timeout,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Prompt {
    Confirm,
    Input,
    TakeOver,
    Verify,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum Terminal {
    Submitted,
    Succeeded,
    ModelReportedComplete,
    Observed,
    Failed,
    Cancelled,
    Stop,
    Timeout,
    Interrupted,
}

#[derive(Clone, Debug, Serialize, PartialEq, Eq)]
pub struct Message {
    pub role: String,
    pub content: String,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub tool_calls: Vec<Value>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tool_call_id: Option<String>,
}

impl Message {
    pub fn text(role: &str, content: impl Into<String>) -> Self {
        Self {
            role: role.into(),
            content: content.into(),
            tool_calls: vec![],
            tool_call_id: None,
        }
    }
}

/// An isolated, single-exchange reviewer. The id belongs to this exchange only.
#[derive(Debug, Clone, Serialize, PartialEq, Eq)]
pub struct Review {
    pub id: String,
    pub messages: Vec<Message>,
    pub tools: Vec<Value>,
}

#[derive(Debug, Clone, Serialize, PartialEq, Eq)]
#[serde(tag = "type", rename_all = "snake_case")]
pub enum Effect {
    Review {
        review: Review,
    },
    Prepare {
        background: bool,
    },
    Observe {
        image: bool,
    },
    Request {
        messages: Vec<Message>,
        tools: Vec<Value>,
        image: bool,
        #[serde(rename = "delayMs")]
        delay_ms: u64,
    },
    Resolve {
        #[serde(flatten)]
        app: apps::LaunchTarget,
    },
    Dispatch {
        action: Action,
        key: String,
        #[serde(rename = "tapKey", skip_serializing_if = "Option::is_none")]
        tap_key: Option<String>,
        #[serde(skip_serializing_if = "Option::is_none")]
        swipe: Option<gesture::Swipe>,
        #[serde(skip_serializing_if = "Option::is_none")]
        point: Option<gesture::Pixel>,
    },
    Wait {
        millis: u64,
    },
    Ask {
        kind: Prompt,
        message: TaskMessage,
    },
    Paused,
    Done {
        status: Terminal,
        message: TaskMessage,
    },
}
