//! Replay the complete instruction from the failed task, including the
//! 08:48 picker, the clock tab, the one-off save and the return to the list.
use aries_agent::runtime::{self, Host, Status, Task, Turn};
use aries_core::{Dispatch, Effect, Event, Terminal};
use serde_json::json;

const GOAL: &str = "打开手机的时钟应用，进入闹钟页面，新建一个闹钟，时间设置为明天上午10点，重复方式设为仅一次（不重复），保存后返回闹钟列表并确认该闹钟已创建";
const CLOCK: &str = "com.android.deskclock";
#[derive(Default, PartialEq, Eq, Debug)]
enum Page {
    #[default]
    Launcher,
    Clock,
    List,
    Editor,
    Saved,
}

struct Phone {
    page: Page,
    hour: u8,
    minute: u8,
    saves: u8,
    reads: u8,
    carry: bool,
    ack: Dispatch,
    enabled: bool,
    original: bool,
    wrong_app: bool,
    isolated: bool,
    now: u64,
    reviews: Vec<String>,
}

impl Default for Phone {
    fn default() -> Self {
        Self {
            page: Page::Launcher,
            hour: 8,
            minute: 48,
            saves: 0,
            reads: 0,
            carry: true,
            ack: Dispatch::Dispatched,
            enabled: true,
            original: false,
            wrong_app: false,
            isolated: false,
            now: 0,
            reviews: vec![],
        }
    }
}
fn list_cells(time_visible: bool, enabled: bool) -> serde_json::Value {
    let mut cells = vec![
        json!({"id":2,"text":"闹钟","selected":true,"path":[0]}),
        json!({"id":3,"text":"添加闹钟","clickable":true,"anchor":true,"path":[1]}),
    ];
    if time_visible {
        cells.extend([
            json!({"id":4,"text":"上午 10:00","path":[2,0,0]}),
            json!({"id":5,"text":"只响一次","path":[2,0,1]}),
            json!({"id":6,"text":"闹钟开关","checkable":true,"checked":enabled,"path":[2,0,2]}),
        ]);
    }
    json!(cells)
}

impl Phone {
    fn run(&mut self) -> Turn {
        let task: Task = serde_json::from_value(json!({
            "runId":"alarm","goal":GOAL,"level":"FULL","verifyAlarmList":true,
            "clockGoal":{"package":CLOCK,"time":{"hour":10,"minute":0}},
            "background":self.isolated.then_some(true),"backgroundAvailable":self.isolated,
        }))
        .unwrap();
        runtime::run(task, self).unwrap()
    }
    fn observation(&mut self, image: bool) -> Event {
        let mut o = json!({"key":format!("{:?}:{:02}:{:02}",self.page,self.hour,self.minute),
            "package":CLOCK,"width":1080,"height":2400,"hasImage":image});
        match self.page {
            Page::Launcher => {
                o["host"] = json!(true);
                o["package"] = json!("app.host");
            }
            Page::Clock => {
                o["alarmCells"] = json!([{"id":2,"text":"闹钟","anchor":true,"clickable":true}]);
                o["targets"] = json!({"2":"闹钟"});
            }
            Page::List => {
                o["alarmCells"] = list_cells(self.original, self.original);
                o["targets"] = json!({"3":"添加闹钟"});
            }
            Page::Editor => {
                let wheel = |n| json!({"value":n,"forward":true,"backward":true});
                o["alarmCells"] = json!([{"text":"添加闹钟"}]);
                o["picker"] = json!({"key":"picker","adding":true,"canSaveOnce":true,
                    "hour":wheel(self.hour),"minute":wheel(self.minute),"period":wheel(0)});
                o["text"] = json!("添加闹钟 23小时58分钟后响铃 上午 08 48 只响一次");
                o["lists"] = json!([{"key":"minute","down":false}]);
            }
            Page::Saved => {
                self.reads += 1;
                // A precomputed verdict sent by a legacy or buggy host must be ignored.
                o["alarm"] = json!({"list":true,"verified":true,"targetVisible":true});
                if self.wrong_app {
                    o["package"] = json!("another.clock");
                }
                if self.reads < 3 {
                    o["alarmCells"] = json!([{"text":"添加闹钟"}]);
                } else {
                    o["alarmCells"] = list_cells(true, self.enabled);
                }
            }
        }
        serde_json::from_value(json!({"type":"observed","observation":o})).unwrap()
    }
}

impl Host for Phone {
    type Error = ();
    fn now_ms(&self) -> u64 {
        self.now
    }
    fn exchange(&mut self, t: &Turn) -> Result<Event, ()> {
        assert!(t.sequence < 130);
        assert_eq!(t.background, Some(self.isolated));
        self.now += 80;
        Ok(match &t.effect {
            Effect::Prepare { background } => {
                assert_eq!(*background, self.isolated);
                Event::Prepared { ready: true }
            }
            Effect::Wait { millis } => {
                self.now += *millis;
                Event::Wake
            }
            Effect::Observe { image } => self.observation(*image),
            Effect::Dispatch { action, swipe, .. } => {
                assert!(swipe.is_none(), "never slide an arbitrary list");
                let mut result = Dispatch::Dispatched;
                match (&self.page, action.name.as_str()) {
                    (Page::Launcher, "launch") => {
                        assert_eq!(action.field("package"), CLOCK);
                        self.page = Page::Clock;
                    }
                    (Page::Clock, "tap") => {
                        assert_eq!(action.field("id"), "2");
                        self.page = Page::List;
                    }
                    (Page::List, "tap") => {
                        assert_eq!(action.field("id"), "3");
                        self.page = Page::Editor;
                    }
                    (Page::Editor, "adjust_time") => {
                        assert_eq!(action.field("direction"), "forward");
                        match action.field("part") {
                            "minute" => {
                                self.minute = (self.minute + 1) % 60;
                                if self.carry && self.minute == 0 {
                                    self.hour += 1;
                                }
                            }
                            "hour" => self.hour += 1,
                            other => panic!("unexpected column {other}"),
                        }
                    }
                    (Page::Editor, "save_alarm") => {
                        assert_eq!((self.hour, self.minute), (10, 0));
                        self.page = Page::Saved;
                        self.saves += 1;
                        result = self.ack;
                    }
                    _ => panic!(
                        "unexpected or repeated input on {:?}: {action:?}",
                        self.page
                    ),
                }
                Event::Executed { result }
            }
            Effect::Review { review } => {
                assert_eq!(t.progress, "smart_review");
                assert_eq!(t.timeout_ms, Some(30_000));
                assert_eq!(t.prompt_id, 0);
                assert_eq!(review.tools.len(), 1);
                assert_eq!(review.messages.len(), 2);
                let input: serde_json::Value =
                    serde_json::from_str(&review.messages[1].content).unwrap();
                assert_eq!(input["user_request"], GOAL);
                assert_eq!(input["proposal"]["package"], CLOCK);
                let op = input["proposal"]["operation"].as_str().unwrap();
                if op == "tap" {
                    assert_eq!(input["proposal"]["target"]["label"], "添加闹钟");
                } else {
                    assert_eq!(
                        input["proposal"]["target"],
                        json!({"time":"10:00","once":true})
                    );
                }
                self.reviews.push(op.to_string());
                Event::Reviewed {
                    message: Some(json!({"role":"assistant",
                    "content":json!({"name":"review_action","arguments":{
                        "request_id":review.id,"decision":"approve"
                    }}).to_string()})),
                }
            }
            Effect::Request { .. } => panic!("exact local workflow leaked to the model"),
            other => panic!("{other:?}"),
        })
    }
}

#[test]
fn exact_goal_selects_clock_then_saves_once_and_requires_list_evidence() {
    for carry in [true, false] {
        for isolated in [true, false] {
            let mut phone = Phone {
                carry,
                isolated,
                ..Default::default()
            };
            let end = phone.run();
            assert_eq!(end.status, Status::End(Terminal::Succeeded));
            assert_eq!((phone.saves, phone.reads), (1, 3));
            assert_eq!(end.steps, if carry { 17 } else { 18 });
            assert!(matches!(end.effect,Effect::Done {message,..} if message.contains("10:00")));
        }
    }
}
#[test]
fn an_unknown_save_may_only_be_followed_by_verification() {
    for (ack, enabled, wrong_app, expected) in [
        (Dispatch::OutcomeUnknown, true, false, Terminal::Succeeded),
        (Dispatch::OutcomeUnknown, false, false, Terminal::Stop),
        (Dispatch::Dispatched, false, false, Terminal::Submitted),
        (Dispatch::Dispatched, true, true, Terminal::Submitted),
        (Dispatch::Denied, true, false, Terminal::Stop),
    ] {
        let mut phone = Phone {
            ack,
            enabled,
            wrong_app,
            ..Default::default()
        };
        let end = phone.run();
        assert_eq!(end.status, Status::End(expected));
        assert_eq!(phone.saves, 1);
        assert!(phone.reads <= 7);
    }
}
#[test]
fn a_preexisting_target_is_never_reported_as_a_new_alarm() {
    let mut phone = Phone {
        original: true,
        ..Default::default()
    };
    assert_eq!(phone.run().status, Status::End(Terminal::Stop));
    assert_eq!(phone.page, Page::List);
    assert_eq!(phone.saves, 0);
}

#[test]
fn smart_verification_reviews_each_decision_not_each_wheel_tick_and_never_plans() {
    for isolated in [false, true] {
        let mut phone = Phone {
            isolated,
            ..Default::default()
        };
        let task: Task = serde_json::from_value(json!({
            "runId":"alarm","goal":GOAL,"userRequest":GOAL,"level":"SMART","verifyAlarmList":true,
            "clockGoal":{"package":CLOCK,"time":{"hour":10,"minute":0}},
            "background":isolated,"backgroundAvailable":isolated,
        }))
        .unwrap();
        let end = runtime::run(task, &mut phone).unwrap();
        assert_eq!(end.status, Status::End(Terminal::Succeeded));
        assert_eq!((phone.saves, phone.reads), (1, 3));
        assert_eq!(phone.reviews, ["tap", "set_time", "save_alarm"]);
    }
}
