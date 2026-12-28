//! Tool orchestration. The model only chooses a capability and arguments.
//! Reads, local procedures and policy prompts all return to the same call.
use super::guard::{Confirmation, Operation, validate};
use super::reading::Reading;
use super::tools::Read;
use super::{Agent, Effect, Intent, Pending, Prompt, Terminal, Workflow, clock, done, failed};
use aries_core::TaskMessage;
use aries_core::gesture::{Scroll, Swipe};
use aries_core::{Action, Level};
use aries_model::{Conversation, Receipt, Scope};
use serde_json::Value;

#[derive(Default)]
pub(super) struct Planner {
    pub conversation: Conversation,
    pub retries: u32,
    requests: u32,
    results: Vec<Receipt>,
    pub invalid_turns: u32,
    status: String,
    image: bool,
    read: Reading,
    last_error: Option<&'static str>,
    failures: u8,
    calls_without_progress: u8,
    refreshed: bool,
}

impl Planner {
    pub fn notice(&self) -> Option<&'static str> {
        // Only resource identifiers, never an arbitrary receipt or model text.
        if self.read.report.is_some() && self.last_error.is_none() {
            return Some("report");
        }
        self.last_error.map(tool_notice)
    }
}

pub(super) fn tool_failure(code: &str, repeated: bool) -> TaskMessage {
    TaskMessage::ToolFailure {
        notice: tool_notice(code),
        repeated,
    }
}

fn tool_notice(code: &str) -> &'static str {
    match code {
        "unknown_tool" => "tool_unknown",
        "display_locked" => "tool_display_locked",
        "no_surface" => "tool_no_surface",
        "read_required" | "not_found" => "tool_read_required",
        "image_required" => "tool_image_required",
        "image_unavailable" => "tool_no_image",
        "focus_required" => "tool_focus",
        "app_not_found" => "tool_no_app",
        "picker_scope" | "clock_unavailable" | "already_set" => "tool_clock",
        "list_blocked" | "list_not_found" | "already_visible" => "tool_list",
        "not_saved" | "not_verified" => "tool_verify",
        "unchanged" | "replay_blocked" => "tool_no_repeat",
        "stale" => "stale",
        "unsupported" => "tool_unsupported",
        "retry_tools" => "retry_tools",
        "approval_by_tool" => "smart_need_tool",
        "invalid_arguments" | "invalid_swipe" | "invalid_point" | "invalid_list_target" => {
            "tool_error"
        }
        _ => "tool_precondition",
    }
}

impl Planner {
    pub fn record(&mut self, result: Receipt) {
        self.record_turn(vec![result]);
    }
    fn record_turn(&mut self, results: Vec<Receipt>) {
        let failed = results.iter().find(|r| !r.ok);
        self.last_error = failed.map(|r| r.code);
        self.status
            .clone_from(&failed.unwrap_or(&results[0]).message);
        self.image = results.iter().any(|r| r.ok && r.code == "image");
        self.results = results;
    }
    pub fn progress(&mut self) {
        self.invalid_turns = 0;
        self.failures = 0;
        self.calls_without_progress = 0;
        self.read.progress();
        self.refreshed = false;
    }
    pub fn invalidate(&mut self) {
        self.read.invalidate();
        self.image = false;
    }

    fn scope(&self, o: &aries_core::Observation, inspect: bool) -> Scope {
        Scope::for_task(o, inspect, self.read.report.as_ref())
    }
}

impl Agent {
    pub(super) fn retry_delay(&mut self, retryable: bool, after: Option<u64>) -> Option<u64> {
        let n = self.planner.retries;
        if !retryable || n >= self.config.max_model_retries {
            return None;
        }
        self.planner.retries += 1;
        Some(after.unwrap_or_else(|| self.config.retry_delay_ms.saturating_mul(1 << n.min(6))))
    }

    pub(super) fn request(&mut self, delay_ms: u64) -> Effect {
        self.recovery.frame_ready();
        let p = &mut self.planner;
        let c = &self.config;
        if p.requests >= c.max_steps.saturating_mul(6).saturating_add(12) {
            return failed(TaskMessage::ModelLimit);
        }
        p.requests += 1;
        if !p.results.is_empty() {
            let results = std::mem::take(&mut p.results);
            // Count consecutive refusals. A successful read resolves a missing
            // prerequisite, but must not reset the independent no-progress cap.
            if results.iter().all(|r| !r.ok) {
                p.failures = p.failures.saturating_add(1);
            } else if results.iter().any(|r| {
                r.ok && matches!(r.code, "screen" | "image" | "matches" | "list" | "clock")
            }) {
                p.failures = 0;
            }
            if p.failures >= 4 {
                return done(
                    Terminal::Stop,
                    tool_failure(p.last_error.unwrap_or_default(), true),
                );
            }
            if p.calls_without_progress >= 16 && p.read.report.is_none() {
                let message = if c.inspect_app.is_some() && !p.read.content {
                    TaskMessage::EmptyRead
                } else {
                    TaskMessage::NoProgress
                };
                return done(Terminal::Stop, message);
            }
            p.conversation.complete_turn(results, c.max_history_turns);
        }
        Effect::Request {
            messages: p.conversation.turn_messages(
                c,
                &self.observation,
                &p.status,
                p.read.report.as_ref(),
            ),
            tools: p
                .scope(&self.observation, c.inspect_app.is_some())
                .schemas_for(c.level),
            image: p.image && self.observation.has_image,
            delay_ms,
        }
    }

    pub(super) fn respond(&mut self, receipt: Receipt) -> Effect {
        self.planner.record(receipt);
        self.request(0)
    }

    pub(super) fn reject(&mut self, code: &'static str, reason: &str) -> Effect {
        if self.planner.conversation.pending().is_none()
            || self.config.verify_alarm_list
            || !matches!(self.intent, Intent::General)
        {
            return done(Terminal::Stop, tool_failure(code, false));
        }
        self.flow = Workflow::Idle;
        self.respond(Receipt::error(code, reason))
    }

    /// A rejected proposal consumes a model turn but never an Android step.
    /// This budget is independent of network failures, including when their
    /// retry count is configured as zero.
    fn retry_tools(&mut self, reason: &str) -> Effect {
        self.retry_proposal("retry_tools", reason)
    }

    pub(super) fn retry_proposal(&mut self, code: &'static str, reason: &str) -> Effect {
        let p = &mut self.planner;
        p.invalid_turns += 1;
        p.last_error = Some(code);
        let guide = if p.read.report.is_some() {
            "本次已结束读取，仅选择 available_tools 中的一个工具做最后汇报"
        } else {
            "请从 available_tools 重新选择，只读可合并，操作一次一个，先读取再操作"
        };
        p.status = format!("{reason}。本轮未执行任何工具。{guide}。");
        p.conversation.retry_with(code, &p.status);
        if p.read.report.is_some() && p.invalid_turns > 1 {
            return done(Terminal::Stop, TaskMessage::NoReport);
        }
        if p.invalid_turns > self.config.max_model_retries.clamp(1, 3) {
            return self.manual(TaskMessage::InvalidTools);
        }
        self.request(0)
    }

    // Recheck the current display once. No input, read result, screenshot or
    // approval is fabricated for a model that thinks it still has start tools.
    pub(super) fn refreshed_tools(&mut self) -> Effect {
        let p = &mut self.planner;
        let reason = if self.observation.host || self.observation.package.is_empty() {
            "当前屏幕还未进入目标应用。请用 launch 打开指定应用，或用 wait 等待窗口就绪"
        } else {
            "已更新工具列表。请先调用 read_screen 核对当前界面，无障碍内容不足再调用 observe_image。无需用户代操作"
        };
        p.status = reason.into();
        p.last_error = Some("retry_tools");
        p.conversation.retry(reason);
        self.request(0)
    }

    pub(super) fn choose_tool(&mut self, message: &Value) -> Effect {
        self.planner.retries = 0;
        let scope = self
            .planner
            .scope(&self.observation, self.config.inspect_app.is_some());
        let calls = match self.planner.conversation.begin_turn(message) {
            Ok(calls) => calls,
            Err(reason) => return self.retry_tools(reason),
        };
        let mut reads = Vec::new();
        let mut action = None;
        // A standalone gesture or clock procedure cannot use the general
        // action-failure path. A schema error precedes any physical input,
        // so it is safe to ask for another proposal in those scopes too.
        let bounded = matches!(scope, Scope::Report | Scope::Inspect | Scope::Describe)
            || self.config.verify_alarm_list
            || !matches!(self.intent, Intent::General);
        // Validate the whole proposal before asking, observing, writing a
        // note, finishing or dispatching anything. Unknown tools fail closed.
        for call in calls {
            let a = match scope.action_for(call, self.config.level) {
                Ok(a) => a,
                Err(error) if calls.len() > 1 || bounded => return self.retry_tools(error.reason),
                Err(error) => return self.reject(error.code, error.reason),
            };
            if let Some(read) = Read::parse(&a, &self.observation) {
                reads.push(read);
            } else if calls.len() > 1 {
                return self.retry_tools("多个操作或读写混合不能一起执行");
            } else {
                action = Some((
                    a,
                    call.name == "swipe" && call.arguments.contains_key("start"),
                ));
            }
        }
        if self.config.level == Level::Smart
            && let Some((a, _)) = &action
            && matches!(a.name.as_str(), "interact" | "take_over")
            && aries_policy::credential_request(a.message())
        {
            return self.manual(TaskMessage::EnterSecret);
        }
        // Asking permission in prose is not a tool proposal. Do not expose
        // repeated variants as user prompts or erase the last real read. A
        // corrected call still crosses validation, review and re-observation.
        if !bounded
            && let Some((a, _)) = &action
            && matches!(a.name.as_str(), "interact" | "take_over" | "finish")
            && !missing_tools(a.message())
            && self.asks_for_tool_permission(a.message())
        {
            return self.retry_proposal("approval_by_tool",
                "智能审批需要实际调用。根据刚读取的 ID 直接调用 tap、long_press 等对应工具，由系统审批。没有目标就先 read_screen；不要向用户索取操作许可");
        }
        self.planner.invalid_turns = 0;
        self.planner.calls_without_progress += 1;
        let Some((mut a, explicit_path)) = action else {
            let image = !self.observation.system_window
                && reads.iter().any(|r| matches!(r, Read::Image(_)));
            // Capture an explicitly requested image before binding a metadata
            // approval to that frame. Nothing is sent until all checks pass.
            if Read::metadata(&reads).is_some() && (!image || self.observation.has_image) {
                return self.query(reads);
            }
            self.flow = Workflow::Read(reads);
            return self.observe(image);
        };
        if matches!(a.name.as_str(), "take_over" | "interact" | "finish")
            && !bounded
            && !self.planner.refreshed
            && missing_tools(a.message())
        {
            self.planner.refreshed = true;
            self.planner.invalidate();
            self.flow = Workflow::RefreshTools;
            return self.observe(false);
        }
        if self.observation.system_window
            && !matches!(
                a.name.as_str(),
                "tap" | "wait" | "interact" | "take_over" | "note" | "finish" | "report_visible"
            )
        {
            return self.reject(
                "precondition",
                "当前为应用跳转弹窗，请先读取并使用 tap 点击对应按钮 ID",
            );
        }
        if a.name != "wait" {
            self.planner.read.end_streak();
        }
        match a.name.as_str() {
            "note" => {
                self.planner.conversation.note(a.message());
                return self.respond(Receipt::ok("noted", "已保存到本次任务笔记"));
            }
            "interact" => {
                return self.ask(
                    Pending::Input,
                    Prompt::Input,
                    TaskMessage::Model {
                        text: a.message().to_owned(),
                    },
                );
            }
            "take_over" => {
                return self.manual(TaskMessage::Model {
                    text: a.message().to_owned(),
                });
            }
            "wait" => {
                let Ok(millis) = a.field("duration").parse() else {
                    return failed(TaskMessage::InvalidWait);
                };
                if self.steps >= self.config.max_steps {
                    return failed(TaskMessage::StepLimit);
                }
                self.steps += 1;
                self.planner
                    .record(Receipt::ok("waited", "等待结束，请核对界面"));
                return Effect::Wait { millis };
            }
            "launch" => {
                return Effect::Resolve {
                    app: a.field("app").trim().into(),
                };
            }
            "finish" | "report_visible" => return self.finish(&a),
            _ => {}
        }
        let o = &self.observation;
        let read = self.planner.read.frame == o.key && !o.key.is_empty();
        if let Some(id) = a.fields.get("id")
            && !(read
                && id
                    .parse::<u32>()
                    .is_ok_and(|id| self.planner.read.ids.contains(&id)))
        {
            return self.reject(
                "read_required",
                "请先用 read_screen 或 find_element 获取当前可见元素 ID",
            );
        }
        if (explicit_path || a.fields.contains_key("element"))
            && !(read && self.planner.image && o.has_image)
        {
            return self.reject(
                "image_required",
                "坐标操作前请用 observe_image 核对当前画面",
            );
        }
        if matches!(a.name.as_str(), "scroll" | "scroll_to") {
            if let Some(direction) = self.intent.single() {
                let expected = match direction {
                    Scroll::Up => "up",
                    Scroll::Down => "down",
                };
                if a.field("direction") != expected || a.name != "scroll" {
                    return done(Terminal::Stop, TaskMessage::ScrollMismatch);
                }
            }
            if !o.lists.is_empty() || a.name == "scroll_to" || a.fields.contains_key("list") {
                if !read && self.intent.single().is_none() {
                    return self.reject("read_required", "先读取当前页，核对列表编号和内容");
                }
                return self.start_list(&a, self.intent.single().is_some());
            }
            a = match aries_model::unbound_scroll(a) {
                Ok(a) => a,
                Err(reason) => return self.reject("list_not_found", reason),
            };
        }
        if !o.system_window
            && let Some(direction) = self.intent.single()
            && (a.name != "swipe"
                || Swipe::plan(&a, o.width, o.height)
                    .ok()
                    .and_then(|p| p.scroll)
                    != Some(direction))
        {
            return done(Terminal::Stop, TaskMessage::SwipeMismatch);
        }
        if let Err((code, reason)) = validate(&a, o) {
            return self.reject(code, reason);
        }
        if a.name == "set_time" {
            return self.set_time(a);
        }
        self.authorize(a)
    }

    pub(super) fn query(&mut self, reads: Vec<Read>) -> Effect {
        let o = &self.observation;
        // The package, dimensions and element count are already in this
        // turn's surface. Still bind the whole batch to a fresh observation.
        if matches!(self.config.level, Level::Full | Level::Smart) {
            self.access.approved = Some(Operation::Query(reads));
            return self.observe(o.has_image);
        }
        let question = Read::metadata(&reads)
            .expect("metadata query")
            .confirmation(&o.package, reads.len());
        self.ask(
            Pending::Approve(Operation::Query(reads), Confirmation::Policy),
            Prompt::Confirm,
            question,
        )
    }

    pub(super) fn return_reads(&mut self, reads: Vec<Read>) -> Effect {
        let results: Vec<_> = reads.iter().map(|r| r.result(&self.observation)).collect();
        if results.iter().all(|r| !r.ok) {
            self.planner.invalidate();
        }
        let p = &mut self.planner;
        if p.read.record(&self.observation, &results) {
            p.calls_without_progress = 0;
        }
        let guidance = if !self.observation.system_window
            && !self.evidence.uncertain
            && !self.evidence.unverified_scroll
            && matches!(self.intent, Intent::General)
            && !self.config.verify_alarm_list
        {
            p.read.focus(
                &self.observation,
                &results,
                self.config.inspect_app.is_some(),
                p.calls_without_progress >= 16,
            )
        } else {
            None
        };
        p.record_turn(results);
        if let Some(reason) = guidance {
            p.status = reason.into();
            if let Some(report) = &p.read.report {
                p.image = matches!(report, aries_model::Report::Image);
            }
        }
        self.request(0)
    }

    fn finish(&mut self, a: &Action) -> Effect {
        let o = &self.observation;
        if o.system_window || self.evidence.pending_package.is_some() {
            return self.reject(
                "not_verified",
                "仍在系统跳转窗口。请核对目标，点击对应按钮后重新读取应用",
            );
        }
        if (o.picker.as_ref().is_some_and(|p| p.adding)
            || o.alarm.as_ref().is_some_and(|a| a.editor))
            && (self.config.clock_goal.is_some() || clock::creates_alarm(&self.config.goal))
        {
            return self.reject("not_saved", "仍在添加闹钟页面，无法确认已保存");
        }
        if self.evidence.unverified_scroll || !matches!(self.intent, Intent::General) {
            return self.reject("not_verified", "滚动目标尚未核实，未标记完成");
        }
        if self.evidence.uncertain
            || !self.planner.read.content
            || self.planner.read.frame != o.key
            || o.key.is_empty()
        {
            return self.reject("not_verified", "尚未取得完成证据，请读取最新界面并核实结果");
        }
        if a.name == "report_visible" {
            return match self.planner.read.quote(o, a.field("ids")) {
                Some(excerpts) => done(Terminal::Observed, excerpts),
                None => self.reject(
                    "not_verified",
                    "请只引用本次已读取的可见文字 ID，不包含输入框、密钥或其他隐私",
                ),
            };
        }
        done(
            Terminal::ModelReportedComplete,
            TaskMessage::Model {
                text: a.message().to_owned(),
            },
        )
    }
}

/// This can only defer a handoff. It never grants a capability or changes
/// policy. An actual login, challenge or Android permission still needs help.
fn missing_tools(message: &str) -> bool {
    let text = message.to_ascii_lowercase();
    let mentions = |items: &[&str]| items.iter().any(|item| text.contains(item));
    !mentions(&[
        "验证码",
        "登录",
        "支付",
        "系统权限",
        "无障碍服务",
        "人机验证",
        "captcha",
        "sign in",
        "password",
    ]) && mentions(&[
        "工具",
        "tool",
        "read_screen",
        "observe_image",
        "long_press",
        "take_over",
    ]) && mentions(&[
        "缺少",
        "找不到",
        "未提供",
        "未开放",
        "没有",
        "未启用",
        "不可用",
        "无法调用",
        "仅提供",
        "只能调用",
        "无可用",
        "不支持",
        "无权限",
        "only have",
        "only available",
        "not available",
        "unavailable",
        "no tool",
        "missing",
        "not provided",
        "don't have",
        "do not have",
    ])
}
