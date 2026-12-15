//! A deterministic, run-scoped state machine. The host performs one effect at a time.
//! No Android objects, threads, file handles or image buffers enter the reducer.
mod tools;
use aries_core::{Action, Config, Dispatch, Effect, Event, Mode, Observation, Prompt, Terminal};
use aries_model::{History, parse, valid_point, wait_ms};
use aries_policy::Decision;
use std::collections::HashSet;
use tools::Query;

#[derive(Clone)]
enum Operation {
    Device(Action),
    Query(Query),
}

#[derive(Clone)]
enum Pending {
    Read(String),
    Approve(Operation, String),
    Input,
    TakeOver,
    Verify,
}

pub struct Agent {
    config: Config,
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
    approved: Option<(Operation, String)>,
    consent: HashSet<String>,
    visited: HashSet<String>,
    last_action: Option<Action>,
    uncertain: bool,
    verify_after_dispatch: Option<String>,
    stale: u32,
    repairs: u32,
    parse_repairs: u32,
    requests: u32,
    retries: u32,
    image_attempts: u32,
    image_reminder: bool,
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
            last_action: None,
            uncertain: false,
            verify_after_dispatch: None,
            stale: 0,
            repairs: 0,
            parse_repairs: 0,
            requests: 0,
            retries: 0,
            image_attempts: 0,
            image_reminder: false,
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
                        self.last_action = Some(action);
                        self.uncertain = true;
                        self.no_progress += 1;
                        self.steps += 1;
                        self.observe(false)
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
                if !retryable || self.retries >= self.config.max_model_retries {
                    return failed("模型请求失败，已停止");
                }
                let delay = retry_after_ms.unwrap_or_else(|| {
                    self.config
                        .retry_delay_ms
                        .saturating_mul(1 << self.retries.min(6))
                });
                self.retries += 1;
                self.request(delay)
            }
            Event::Resolved { package } if matches!(self.last, Some(Effect::Resolve { .. })) => {
                if package.is_empty() {
                    return self.repair("未找到该应用，请检查名称");
                }
                let mut action = Action::new("launch");
                action.fields.insert("package".into(), package);
                self.authorize(action)
            }
            Event::Executed { result } if matches!(self.last, Some(Effect::Dispatch { .. })) => {
                if matches!(result, Dispatch::Dispatched | Dispatch::OutcomeUnknown)
                    && let Some(Effect::Dispatch { action, .. }) = &self.last
                {
                    // Failed preflight checks must not erase the previous actual input.
                    self.last_action = Some(action.clone());
                }
                self.executed(result)
            }
            Event::Answer { accepted, text } if matches!(self.last, Some(Effect::Ask { .. })) => {
                self.answer(accepted, &text)
            }
            Event::Wake if matches!(self.last, Some(Effect::Wait { .. })) => {
                self.feedback = "等待结束，检查页面是否已就绪".into();
                self.observe(false)
            }
            _ => failed("任务事件顺序不正确，已停止"),
        }
    }

    fn observe(&self, image: bool) -> Effect {
        Effect::Observe { image }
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
        // Every explicit re-observation is a fresh decision. The initial text-only
        // pass is not a failed screenshot (notably after a virtual input prompt).
        let requested_image = matches!(self.last, Some(Effect::Observe { image: true }));
        if !requested_image {
            self.image_attempts = 0;
            self.image_reminder = false;
        }
        self.observation = obs;
        let o = &self.observation;
        if self.uncertain {
            self.uncertain = false;
            return self.ask(
                Pending::Verify,
                Prompt::Verify,
                "上次操作可能已执行。请先在目标设备核实结果，确认后继续观察，原动作不会自动重试。",
            );
        }
        if o.key.is_empty() || (o.package.is_empty() && self.config.mode != Mode::Virtual) {
            self.approved = None;
            return self.stale("采集时界面发生变化");
        }
        if let Some((a, key)) = self.approved.take() {
            if o.key != key
                || o.host
                || !matches!(
                    aries_policy::read(
                        o,
                        self.config.level,
                        self.config.cloud,
                        self.consent.contains(&o.package)
                    ),
                    Decision::Allow
                )
            {
                return self.stale("确认后目标已变，原授权失效");
            }
            return match a {
                Operation::Device(action) => self.dispatch(action),
                Operation::Query(query) => {
                    self.feedback = query.result(o);
                    self.request(0)
                }
            };
        }
        if let Some(before) = self.verify_after_dispatch.take()
            && let Some(a) = &self.last_action
        {
            if a.name == "launch" && o.package != a.field("package") {
                return self.manual("未能确认已进入指定应用，请手动打开目标应用后继续");
            }
            if before == o.progress_key() && a.name != "launch" {
                self.feedback = "已发出操作，画面未变化。请核实效果，禁止直接重复提交".into();
                self.no_progress += 1;
                if self.no_progress >= 3 {
                    return self.manual("连续操作未观察到进展，请手动检查页面");
                }
            } else {
                self.no_progress = 0;
            }
        }
        match aries_policy::read(
            o,
            self.config.level,
            self.config.cloud,
            self.consent.contains(&o.package),
        ) {
            Decision::Deny(m) => return failed(m),
            Decision::Manual(m) => return self.manual(m),
            Decision::Confirm(m) => {
                return self.ask(Pending::Read(o.package.clone()), Prompt::Confirm, m);
            }
            Decision::Allow => {}
        }
        if o.host {
            self.feedback =
                "当前是任务控制页，不可操作。请直接 Launch 目标应用，或请用户切换页面".into();
            return self.request(0);
        }
        self.visited.insert(o.package.clone());
        if (o.poor_tree || self.config.mode == Mode::Virtual)
            && !o.has_image
            && !o.package.is_empty()
            && !requested_image
        {
            self.image_attempts += 1;
            return self.observe(true);
        }
        if requested_image && !o.has_image {
            self.feedback = "截图不可用，请使用界面文字定位，不要再次请求同一截图".into();
            if self.config.mode == Mode::Virtual || o.text.trim().is_empty() {
                return self.manual("没有可用画面，请检查目标屏幕后继续");
            }
        }
        if o.package.is_empty() {
            self.feedback = "虚拟屏尚无目标，先使用 Launch 启动所需应用".into();
        }
        self.request(0)
    }

    fn request(&mut self, delay_ms: u64) -> Effect {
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
        let a = match parse(text, self.config.require_description) {
            Ok(a) => a,
            Err(e) => {
                if self.parse_repairs >= self.config.max_parse_repairs {
                    return failed("动作格式修正次数已用完");
                }
                self.parse_repairs += 1;
                self.feedback = format!("{e}，请按规定格式只返回一条有效动作");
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
        if a.name == "finish" {
            return done(
                Terminal::ModelReportedComplete,
                if a.message().is_empty() {
                    "模型报告已完成"
                } else {
                    a.message()
                },
            );
        }
        match a.name.as_str() {
            "observe_image" => {
                if self.observation.host || self.observation.package.is_empty() {
                    return self.repair("当前没有可截图的目标，请先打开目标应用");
                }
                if self.observation.has_image && !self.image_reminder {
                    self.image_reminder = true;
                    self.feedback = "已经提供当前画面，请使用该图片做出下一步决策".into();
                    return self.request(0);
                }
                if self.image_attempts == 0 && !self.observation.has_image {
                    self.image_attempts += 1;
                    self.feedback = "请求补充当前截图".into();
                    return self.observe(true);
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
            "tap" | "longpress" | "doubletap" | "type" | "swipe" | "back" | "home" => {}
            "call_api" => {
                let query = match Query::parse(&a) {
                    Ok(query) => query,
                    Err(reason) => return self.repair(reason),
                };
                let o = &self.observation;
                if o.package.is_empty() || o.host || o.protected {
                    return self.repair("没有可供工具查询的目标页面");
                }
                return self.ask(
                    Pending::Approve(Operation::Query(query), o.key.clone()),
                    Prompt::Confirm,
                    query.confirmation(&o.package),
                );
            }
            _ => return self.repair("当前能力未注册，请使用系统提示列出的设备动作"),
        }
        if self.observation.host || self.observation.package.is_empty() {
            return self.repair("未确定目标，请先启动应用");
        }
        if let Err(reason) = validate(&a, &self.observation) {
            return self.repair(reason);
        }
        if self.no_progress > 0
            && self
                .last_action
                .as_ref()
                .is_some_and(|last| same_input(last, &a))
        {
            return self.manual("检测到相同操作，无法核实上次结果，请检查后继续");
        }
        self.authorize(a)
    }

    fn authorize(&mut self, a: Action) -> Effect {
        if self.no_progress > 0
            && a.name == "launch"
            && self
                .last_action
                .as_ref()
                .is_some_and(|last| same_input(last, &a))
        {
            return self.manual("未能确认上次启动的结果，请手动进入目标应用");
        }
        let visited = self.visited.contains(a.field("package"));
        match aries_policy::action(&a, &self.observation, self.config.level, visited) {
            Decision::Allow => self.dispatch(a),
            Decision::Manual(m) => self.manual(m),
            Decision::Deny(m) => failed(m),
            Decision::Confirm(m) => self.ask(
                Pending::Approve(Operation::Device(a), self.observation.key.clone()),
                Prompt::Confirm,
                m,
            ),
        }
    }

    fn dispatch(&mut self, a: Action) -> Effect {
        if self.steps >= self.config.max_steps {
            return failed("达到最大步数限制");
        }
        Effect::Dispatch {
            action: a,
            key: self.observation.key.clone(),
        }
    }
    fn stale(&mut self, msg: &str) -> Effect {
        self.stale += 1;
        if self.stale > 2 {
            return self.manual("界面持续变化，请等待页面稳定后继续");
        }
        self.feedback = msg.into();
        self.observe(false)
    }
    fn repair(&mut self, msg: &str) -> Effect {
        if self.repairs >= self.config.max_action_repairs {
            return self.manual(&format!("{msg}。自动修正次数已用完，请手动处理"));
        }
        self.repairs += 1;
        self.feedback = format!("操作未派发。{msg}，请根据新界面重新规划");
        self.observe(false)
    }

    fn executed(&mut self, r: Dispatch) -> Effect {
        match r {
            Dispatch::Stale => self.stale("目标已过期，请根据最新画面重新定位"),
            Dispatch::TargetNotFound => self.repair("目标不存在或已变化"),
            Dispatch::FocusRequired => self.repair("输入框未正确聚焦，请先点击目标输入框"),
            Dispatch::InvalidArgument => self.repair("参数不正确"),
            Dispatch::Unsupported => self.repair("当前通道不支持这项能力"),
            Dispatch::Denied => failed("权限或策略拒绝了操作"),
            Dispatch::OutcomeUnknown => {
                self.steps += 1;
                self.uncertain = true;
                self.no_progress += 1;
                self.observe(false)
            }
            Dispatch::Dispatched => {
                self.steps += 1;
                self.repairs = 0;
                self.stale = 0;
                self.image_attempts = 0;
                self.image_reminder = false;
                self.verify_after_dispatch = Some(self.observation.progress_key().to_owned());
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
            Some(Pending::Approve(operation, key)) => {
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
                self.approved = Some((operation, key));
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
                self.stale = 0;
                self.image_attempts = 0;
                self.image_reminder = false;
                if self.no_progress == 0 {
                    self.last_action = None;
                }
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
    let point = |s: &str| {
        let (x, y) = s.split_once(',')?;
        Some((x.trim().parse::<f32>().ok()?, y.trim().parse::<f32>().ok()?))
    };
    // Compare the input itself, independent of labels, target hints and spelling.
    match left.name.as_str() {
        "launch" => left.field("package") == right.field("package"),
        "type" => left.field("text") == right.field("text"),
        "swipe" => ["start", "end"]
            .iter()
            .all(|k| point(left.field(k)) == point(right.field(k))),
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
        return Err("参数冲突或不受支持，请只使用提示中的参数");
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
        "swipe" => {
            if let Some(duration) = a.fields.get("duration") {
                let d = duration.trim();
                let ms = if let Some(s) = d.strip_suffix("ms") {
                    s.trim().parse::<u64>().ok()
                } else if let Some(s) = d.strip_suffix('s') {
                    s.trim()
                        .parse::<u64>()
                        .ok()
                        .and_then(|n| n.checked_mul(1000))
                } else {
                    d.parse::<u64>().ok()
                };
                if !matches!(ms, Some(1..=5000)) {
                    return Err("滑动时长无效");
                }
            }
            if !valid_point(a.field("start")) || !valid_point(a.field("end")) {
                return Err("滑动起点或终点无效");
            }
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
