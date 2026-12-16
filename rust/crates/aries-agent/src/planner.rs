//! Tool orchestration. The model only chooses a capability and arguments.
//! Reads, local procedures and policy prompts all return to the same call.
use super::guard::{Operation, validate};
use super::tools::{Query, Read};
use super::{Agent, Effect, Intent, Pending, Prompt, Terminal, Workflow, clock, done, failed};
use aries_core::gesture::{Scroll, Swipe};
use aries_core::{Action, Level};
use aries_model::{Conversation, Receipt, Scope};
use serde_json::Value;
use std::collections::HashSet;

#[derive(Default)]
pub(super) struct Planner {
    pub conversation: Conversation,
    pub retries: u32,
    requests: u32,
    result: Option<Receipt>,
    status: String,
    image: bool,
    frame: String,
    ids: HashSet<u32>,
    last_error: bool,
    failures: u8,
    calls_without_progress: u8,
}

impl Planner {
    pub fn rejected(&self) -> bool {
        self.last_error
    }
    pub fn record(&mut self, result: Receipt) {
        self.status.clone_from(&result.message);
        self.last_error = !result.ok;
        self.image = result.ok && result.code == "image";
        self.result = Some(result);
    }
    pub fn progress(&mut self) {
        self.failures = 0;
        self.calls_without_progress = 0;
    }
    pub fn invalidate(&mut self) {
        self.frame.clear();
        self.ids.clear();
        self.image = false;
    }
    pub fn seen(&mut self, key: &str, result: &Receipt) {
        if !result.ok {
            self.invalidate();
            return;
        }
        if self.frame != key {
            self.invalidate();
        }
        self.frame = key.into();
        for field in ["elements", "matches"] {
            if let Some(values) = result.data[field].as_array() {
                self.ids.extend(
                    values
                        .iter()
                        .filter_map(|item| item["id"].as_u64().map(|n| n as u32)),
                );
            }
        }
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
            return failed("已达到本次任务的模型调用上限");
        }
        p.requests += 1;
        if let Some(result) = p.result.take() {
            if !result.ok {
                p.failures = p.failures.saturating_add(1);
            }
            if p.failures >= 4 || p.calls_without_progress >= 16 {
                return done(
                    Terminal::Stop,
                    format!("{}。尚无新进展，已停止继续调用工具", result.message),
                );
            }
            p.conversation.complete(result, c.max_history_turns);
        }
        Effect::Request {
            messages: p.conversation.messages(c, &self.observation, &p.status),
            tools: Scope::for_screen(&self.observation).schemas(),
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
            return done(Terminal::Stop, reason);
        }
        self.flow = Workflow::Idle;
        self.respond(Receipt::error(code, reason))
    }

    pub(super) fn choose_tool(&mut self, message: &Value) -> Effect {
        self.planner.retries = 0;
        self.planner.calls_without_progress += 1;
        let call = match self.planner.conversation.begin(message) {
            Ok(call) => call,
            Err(reason) => return failed(reason),
        };
        let explicit_path = call.name == "swipe" && call.arguments.contains_key("start");
        let mut a = match Scope::for_screen(&self.observation).action(call) {
            Ok(a) => a,
            Err(reason) => return self.reject("invalid_arguments", reason),
        };
        if let Some(read) = Read::parse(&a, &self.observation) {
            let image = matches!(read, Read::Image(_));
            self.flow = Workflow::Read(read);
            return self.observe(image);
        }
        match a.name.as_str() {
            "get_current_package" => return self.query(Query::CurrentPackage),
            "get_page_info" => return self.query(Query::PageInfo),
            "note" => {
                self.planner.conversation.note(a.message());
                return self.respond(Receipt::ok("noted", "已保存到本次任务笔记"));
            }
            "interact" => return self.ask(Pending::Input, Prompt::Input, a.message()),
            "take_over" => return self.manual(a.message()),
            "wait" => {
                let Ok(millis) = a.field("duration").parse() else {
                    return failed("等待时间无效");
                };
                if self.steps >= self.config.max_steps {
                    return failed("达到最大步数限制");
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
            "finish" => return self.finish(&a),
            _ => {}
        }
        let o = &self.observation;
        let read = self.planner.frame == o.key && !o.key.is_empty();
        if let Some(id) = a.fields.get("id")
            && !(read
                && id
                    .parse::<u32>()
                    .is_ok_and(|id| self.planner.ids.contains(&id)))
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
                    return done(Terminal::Stop, "滚动方向或目标与单次滑动指令不符，未操作");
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
        if let Some(direction) = self.intent.single()
            && (a.name != "swipe"
                || Swipe::plan(&a, o.width, o.height)
                    .ok()
                    .and_then(|p| p.scroll)
                    != Some(direction))
        {
            return done(Terminal::Stop, "手势与单次滑动指令不符，未操作");
        }
        if let Err(reason) = validate(&a, o) {
            return self.reject("precondition", reason);
        }
        if a.name == "set_time" {
            return self.set_time(a);
        }
        self.authorize(a)
    }

    fn query(&mut self, query: Query) -> Effect {
        let o = &self.observation;
        if self.config.level == Level::Full {
            self.access.approved = Some(Operation::Query(query));
            return self.observe(o.has_image);
        }
        self.ask(
            Pending::Approve(Operation::Query(query)),
            Prompt::Confirm,
            query.confirmation(&o.package),
        )
    }

    fn finish(&mut self, a: &Action) -> Effect {
        let o = &self.observation;
        if (o.picker.as_ref().is_some_and(|p| p.adding)
            || o.alarm.as_ref().is_some_and(|a| a.editor))
            && (self.config.clock_goal.is_some() || clock::creates_alarm(&self.config.goal))
        {
            return self.reject("not_saved", "仍在添加闹钟页面，无法确认已保存");
        }
        if self.evidence.unverified_scroll || !matches!(self.intent, Intent::General) {
            return self.reject("not_verified", "滚动目标尚未核实，未标记完成");
        }
        if self.evidence.uncertain || self.planner.frame != o.key || o.key.is_empty() {
            return self.reject("not_verified", "尚未取得完成证据，请读取最新界面并核实结果");
        }
        done(Terminal::ModelReportedComplete, a.message())
    }
}
