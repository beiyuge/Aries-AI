//! Task UI protocol. Only model output is free text. The Android host resolves
//! these tags using its resources; model receipts never serve as UI templates.
use crate::Blocker;
use serde::Serialize;

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(tag = "code", rename_all = "snake_case")]
pub enum TaskMessage {
    Model {
        text: String,
    },
    Observed {
        package: String,
        labels: Vec<String>,
    },
    Blocked {
        cause: Blocker,
    },
    ToolFailure {
        notice: &'static str,
        repeated: bool,
    },
    AlarmVerified {
        time: String,
    },
    ListRow {
        list: u32,
        row: u32,
        column: Option<u32>,
    },
    ListText {
        list: u32,
    },
    ListScrolled {
        list: u32,
    },
    ConfirmQuery {
        package: String,
        count: usize,
        page: bool,
    },
    ConfirmRead {
        package: String,
        cloud: bool,
    },
    ConfirmLaunch {
        package: String,
    },
    ConfirmSave {
        package: String,
        time: String,
    },
    ConfirmTime {
        package: String,
        time: String,
    },
    ConfirmAction {
        package: String,
        input: Input,
        target: Target,
        warning: Option<Warning>,
    },

    AlarmOtherDisplay,
    BackgroundRequiresShizuku,
    Cancelled,
    IdleTimeout,
    InvalidTask,
    MissingInspectionTarget,
    DisplayRequestFailed,
    DisplayMissing,
    BackgroundUnavailable,
    ForegroundUnavailable,
    InspectionUnverified,
    AppMismatch,
    StartupOrder,

    DeviceTimeout,
    ModelTimeout,
    EmptyGoal,
    InspectionUnbound,
    RequestFailed,
    InvalidScrollReceipt,
    EventOrder,
    ApprovalExpired,
    ModelLimit,
    EmptyRead,
    NoProgress,
    NoReport,
    InvalidTools,
    EnterSecret,
    InvalidWait,
    StepLimit,
    ScrollMismatch,
    SwipeMismatch,

    InspectionOnly,
    PickerMissing,
    TargetUnstable,
    PickerUnconfirmed,
    ListDenied,
    DispatchDenied,
    Rejected,
    EmptyAnswer,
    InteractionExpired,
    InspectionWrongApp,
    AlarmEditorMissing,
    AlarmEditorLost,
    VerifyAction,
    AlarmEditorChanged,
    AppNotOpen,
    WindowUnreadable,
    ScrollWindowChanged,
    BackgroundUnreadable,
    SwipeVerified,
    SwipeUnverified,

    ClockUnverified,
    ClockNotOpen,
    ClockUnreadable,
    ClockNoPicker,
    ClockAlreadyRequested,
    AlarmExists,
    ClockMissingEntry,
    ClockEntryChanged,
    ClockTargetMismatch,
    ClockSaveUnavailable,
    ClockSubmitted,
    ClockUnknown,
    ClockListUnknown,
    ClockSaveUnknown,
    PickerChanged,
    PickerUnknown,
    PickerUnmoved,
    PickerUnexpected,
    PickerTimeChanged,
    PickerLimit,
    PickerDirection,

    SystemManual,
    ProtectedManual,
    SystemDenied,
    SensitiveManual,
    SensitiveAction,
    AlarmSaveUnverified,
    AlarmInvalidTime,
    HandoffManual,
    CredentialManual,

    ListPosition,
    ListDispatchFailed,
    ListWindowChanged,
    ListLost,
    ListAmbiguous,
    ListUnmoved,
    ListUnverified,
    ListUnknown,
    ListLimit,
    ListCellMissing,
    ListNoRows,
    ListOvershot,
    ListBoundary,
    ListRepeated,

    DisplayInvalid,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(tag = "kind", content = "value", rename_all = "snake_case")]
pub enum Target {
    Label(String),
    Position(String),
    None,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum Input {
    Type { text: String },
    Swipe { start: String, end: String },
    Tap,
    LongPress,
    DoubleTap,
    Other,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum Warning {
    Send,
    Pay,
    Grant,
    Destructive,
}
