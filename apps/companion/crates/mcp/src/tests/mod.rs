//! The tools against a phone that answers from memory, on a clock that moves only when a tool waits.

mod actions;
mod apps;
mod background;
mod browser;
mod direct;
mod drawing;
mod features;
mod notes;
mod phones;
mod requests;
mod screen;
mod screen_loop;
mod server;
mod steps;
mod steps_answers;
mod timer;
mod waits;
mod wheels;
mod wording;

use std::collections::{HashMap, HashSet};
use std::path::Path;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::Duration;

use calm_mcp_dev::port::{Boxed, Cable, DevPhone, SendWatch, ThisComputer};
use calm_mcp_dev::tool::{Content, ToolOutput};
use calm_types::Millis;
use calm_types::bridge::{AgentAppId, AgentToken, PathKind, Refused};
use calm_types::protocol::Feature;
use serde_json::{Value, json};
use tokio::sync::Notify;

use crate::Deps;
use crate::host::AgentHost;
use crate::phone::{Phone, Session};
use crate::state::AgentState;
use crate::text::{Fields, fields};
use crate::tools::{Agent, call_tool};
use crate::turn::Caller;

pub(super) type Reply = Result<Value, Refused>;
type Handler = Box<dyn FnMut(&Value, &mut FakePhone) -> Reply + Send>;

pub(super) fn refused(code: &str, msg: &str) -> Reply {
    Err(Refused { code: code.into(), msg: msg.into() })
}

pub(super) struct Asked {
    pub t: &'static str,
    pub params: Value,
    pub timeout: Duration,
}

/// A chat, as the phone sends a screen's elements.
pub(super) fn chat() -> Vec<Value> {
    vec![
        json!({"i": 0, "cls": "FrameLayout", "b": [0, 0, 1080, 2400]}),
        json!({"i": 1, "cls": "TextView", "text": "Mom", "b": [100, 100, 500, 200], "parent": 0}),
        json!({"i": 2, "cls": "RecyclerView", "b": [0, 200, 1080, 2100], "scroll": true, "parent": 0}),
        json!({"i": 3, "cls": "TextView", "text": "See you at 3", "b": [40, 300, 640, 380], "parent": 2}),
        json!({"i": 4, "cls": "EditText", "hint": "Message", "id": "entry", "b": [0, 2150, 900, 2300], "edit": true, "click": true, "focus": true, "parent": 0}),
        json!({"i": 5, "cls": "ImageButton", "desc": "Send", "id": "send", "b": [900, 2150, 1080, 2300], "click": true, "parent": 0}),
    ]
}

/// `node` with the fields of `change` set.
pub(super) fn changed(node: &Value, change: Value) -> Value {
    let mut node = node.clone();
    node.as_object_mut().unwrap().extend(fields(change));
    node
}

pub(super) struct FakePhone {
    pub id: String,
    pub name: String,
    pub path: Option<PathKind>,
    pub connected: bool,
    /// Another number is another connection.
    pub connection: u8,
    pub features: HashSet<Feature>,
    /// What `agent.start` says the phone takes in actions.
    pub acts: Vec<&'static str>,
    pub session_up: bool,
    pub pkg: String,
    pub app: String,
    pub nodes: Vec<Value>,
    pub snap: i64,
    pub allow: bool,
    pub accept_files: bool,
    pub asked: Vec<Asked>,
    pub sent: Vec<(&'static str, Value)>,
    pub files: Vec<(&'static str, Value, String)>,
    /// Holds this request's answer until told.
    pub hold: Option<(&'static str, Arc<Notify>)>,
    clock: Arc<AtomicI64>,
    handlers: HashMap<&'static str, Handler>,
}

impl FakePhone {
    fn new(clock: Arc<AtomicI64>) -> Self {
        use Feature::*;
        Self {
            id: "pixel".into(),
            name: "Pixel 9".into(),
            path: None,
            connected: true,
            connection: 1,
            features: HashSet::from([
                Agent,
                AgentDo,
                Notifications,
                Sms,
                Calls,
                Calllog,
                Apps,
                Phonefiles,
                FilesSearch,
                Photos,
                Media,
                Device,
                Launcher,
                Clipboard,
                Links,
            ]),
            acts: Vec::new(),
            session_up: false,
            pkg: "com.whatsapp".into(),
            app: "WhatsApp".into(),
            nodes: chat(),
            snap: 0,
            allow: true,
            accept_files: true,
            asked: Vec::new(),
            sent: Vec::new(),
            files: Vec::new(),
            hold: None,
            clock,
            handlers: HashMap::new(),
        }
    }

    /// Answers `t` with `handler` from now on.
    pub fn on(&mut self, t: &'static str, handler: impl FnMut(&Value, &mut Self) -> Reply + Send + 'static) {
        self.handlers.insert(t, Box::new(handler));
    }

    pub fn answer(&mut self, t: &'static str, reply: Value) {
        self.on(t, move |_, _| Ok(reply.clone()));
    }

    pub fn refuse(&mut self, t: &'static str, code: &'static str, msg: &'static str) {
        self.on(t, move |_, _| refused(code, msg));
    }

    /// Answers `t` as it did at first.
    pub fn reset(&mut self, t: &str) {
        self.handlers.remove(t);
    }

    /// Takes screen actions as intents that `app` answered.
    pub fn intents_go_to(&mut self, pkg: &'static str, app: &'static str) {
        self.on("agent.act", move |_, p| Ok(landed(pkg, app, p)));
    }

    pub fn installed(&mut self, apps: &[(&str, &str)]) {
        let apps: Vec<Value> = apps.iter().map(|(pkg, label)| json!({"pkg": pkg, "label": label})).collect();
        self.answer("apps.list", json!({"apps": apps}));
    }

    pub fn show(&mut self, pkg: &str, app: &str, nodes: Vec<Value>) {
        self.pkg = pkg.into();
        self.app = app.into();
        self.nodes = nodes;
    }

    pub fn screen(&mut self) -> Value {
        self.snap += 1;
        json!({"pkg": self.pkg, "app": self.app, "w": 1080, "h": 2400, "rotation": 0, "keyboard": true, "nodes": self.nodes, "snap": self.snap})
    }

    pub fn tick(&self, ms: Millis) {
        self.clock.fetch_add(ms, Ordering::Relaxed);
    }

    /// The requests made since the last [`Self::forget`], leaving out `agent.start`.
    pub fn types(&self) -> Vec<&'static str> {
        self.asked.iter().map(|asked| asked.t).filter(|t| *t != "agent.start").collect()
    }

    pub fn count(&self, t: &str) -> usize {
        self.asked.iter().filter(|asked| asked.t == t).count()
    }

    /// The last request `t`'s fields, null when there was none.
    pub fn last(&self, t: &str) -> Value {
        self.asked.iter().rfind(|asked| asked.t == t).map_or(Value::Null, |asked| asked.params.clone())
    }

    /// Each request `t`'s field `key`.
    pub fn each(&self, t: &str, key: &str) -> Vec<Value> {
        self.asked.iter().filter(|asked| asked.t == t).map(|asked| asked.params[key].clone()).collect()
    }

    pub fn forget(&mut self) {
        self.asked.clear();
    }

    fn reply(&mut self, t: &'static str, params: &Value) -> Reply {
        if let Some(mut handler) = self.handlers.remove(t) {
            let reply = handler(params, self);
            self.handlers.entry(t).or_insert(handler);
            return reply;
        }
        if t.starts_with("agent.") && t != "agent.start" && !self.session_up {
            return refused("failed", "No agent session");
        }
        Ok(match t {
            "agent.start" => {
                self.session_up = true;
                json!({"w": 1080, "h": 2400, "sdk": 34, "typing": true, "screenshot": true, "acts": self.acts})
            }
            "agent.end" => {
                self.session_up = false;
                json!({})
            }
            "agent.screen" => self.screen(),
            "agent.act" if params["settle"] == false => json!({"done": true, "how": "node"}),
            "agent.act" => json!({"done": true, "how": "node", "screen": self.screen()}),
            "agent.open" => json!({"done": true, "screen": self.screen()}),
            "agent.batch" => {
                let steps = params["steps"].as_array().map_or(0, Vec::len);
                let most = if self.features.contains(&Feature::AgentDo) { 20 } else { 10 };
                if steps > most {
                    return refused("failed", &format!("At most {most} steps go in one request"));
                }
                let ms = json!({"act": 40, "settle": 600, "read": 30, "nodes": self.nodes.len(), "steps": steps});
                json!({"steps": vec![json!({"done": true, "how": "node"}); steps], "screen": self.screen(), "ms": ms})
            }
            "agent.ask" => json!({"allowed": self.allow}),
            "agent.screenshot" => json!({"mime": "image/jpeg", "data": "SlBFRw==", "w": 576, "h": 1280}),
            "apps.list" => json!({"apps": [
                {"pkg": "com.whatsapp", "label": "WhatsApp"},
                {"pkg": "com.android.settings", "label": "Settings"},
                {"pkg": "com.google.android.gm", "label": "Gmail"},
                {"pkg": "com.example.mail", "label": "Mail"},
                {"pkg": "com.example.mailbox", "label": "Mailbox"},
            ]}),
            "notif.list" => json!({"items": notifications(self.clock.load(Ordering::Relaxed))}),
            "device.status" => json!({"battery": 81, "charging": true, "ringer": "normal", "dnd": false}),
            _ => json!({}),
        })
    }
}

pub(super) fn notifications(now: Millis) -> Vec<Value> {
    vec![
        json!({"key": "k1", "pkg": "com.whatsapp", "appName": "WhatsApp", "title": "Mom", "text": "Call me", "time": now - 120_000, "canReply": true, "actions": [{"id": "read", "title": "Mark as read"}], "silent": false}),
        json!({"key": "k2", "pkg": "com.example", "appName": "Example", "title": "Update", "text": "Ready", "time": now - 3_600_000, "canReply": false, "actions": [], "silent": true}),
    ]
}

/// An intent's answer once `app` took it, with the screen the phone shows.
pub(super) fn landed(pkg: &str, app: &str, p: &mut FakePhone) -> Value {
    json!({"done": true, "how": "intent", "to": {"pkg": pkg, "app": app}, "screen": p.screen()})
}

pub(super) struct Shared(Mutex<FakePhone>);

impl Shared {
    fn lock(&self) -> MutexGuard<'_, FakePhone> {
        self.0.lock().unwrap_or_else(PoisonError::into_inner)
    }
}

impl DevPhone for Shared {
    fn id(&self) -> String {
        self.lock().id.clone()
    }
    fn name(&self) -> String {
        self.lock().name.clone()
    }
    fn path(&self) -> Option<PathKind> {
        self.lock().path
    }
    fn has(&self, feature: Feature) -> bool {
        self.lock().features.contains(&feature)
    }
    fn cable(&self) -> Option<Cable> {
        None
    }
    fn send_file<'a>(&'a self, t: &'static str, fields: Fields, path: &'a Path, _watch: &'a dyn SendWatch) -> Boxed<'a, bool> {
        let mut phone = self.lock();
        phone.files.push((t, fields.into(), path.display().to_string()));
        Box::pin(std::future::ready(phone.accept_files))
    }
}

impl Phone for Shared {
    fn session(&self) -> Session {
        [self.lock().connection; 32]
    }
    fn connected(&self) -> bool {
        self.lock().connected
    }
    fn request(&self, t: &'static str, params: Fields, timeout: Duration) -> Boxed<'static, Result<Fields, Refused>> {
        let mut phone = self.lock();
        let params = Value::from(params);
        let reply = phone.reply(t, &params).map(fields);
        phone.asked.push(Asked { t, params, timeout });
        let hold = phone.hold.clone().filter(|(held, _)| *held == t);
        Box::pin(async move {
            if let Some((_, told)) = hold {
                told.notified().await;
            }
            reply
        })
    }
    fn send(&self, t: &'static str, fields: Fields) {
        self.lock().sent.push((t, fields.into()));
    }
}

pub(super) struct TestHost {
    pub phones: Vec<Arc<Shared>>,
    pub agents: Mutex<Vec<AgentToken>>,
    pub used: Mutex<Vec<String>>,
    clock: Arc<AtomicI64>,
}

impl TestHost {
    fn new(phones: usize) -> Arc<Self> {
        let clock = Arc::new(AtomicI64::new(1_790_000_000_000));
        let phones = (0..phones).map(|_| Arc::new(Shared(Mutex::new(FakePhone::new(clock.clone()))))).collect();
        Arc::new(Self { phones, agents: Mutex::default(), used: Mutex::default(), clock })
    }
}

impl AgentHost for TestHost {
    fn phones(&self) -> Vec<Arc<dyn Phone>> {
        self.phones.iter().map(|phone| phone.clone() as Arc<dyn Phone>).collect()
    }
    fn computer_name(&self) -> String {
        "Studio Mac".into()
    }
    fn agents(&self) -> Vec<AgentToken> {
        self.agents.lock().unwrap().clone()
    }
    fn used(&self, id: &str, _at: Millis) {
        self.used.lock().unwrap().push(id.into());
    }
    fn changed(&self) {}
    fn now(&self) -> Millis {
        self.clock.load(Ordering::Relaxed)
    }
    fn sleep(&self, time: Duration) -> Boxed<'static, ()> {
        self.clock.fetch_add(time.as_millis().try_into().unwrap(), Ordering::Relaxed);
        Box::pin(std::future::ready(()))
    }
}

/// What a tool said.
pub(super) struct Said {
    pub text: String,
    pub is_error: bool,
    pub content: Vec<Content>,
}

impl Said {
    fn new(output: ToolOutput) -> Self {
        let text = output.content.iter().map(|content| match content {
            Content::Text(text) => text.clone(),
            Content::Image { mime, .. } => format!("<image {mime}>"),
        });
        Self { text: text.collect::<Vec<_>>().join("\n"), is_error: output.is_error, content: output.content }
    }

    pub fn lines(&self) -> Vec<&str> {
        self.text.split('\n').collect()
    }

    #[track_caller]
    pub fn starts(&self, with: &str) {
        assert!(self.text.starts_with(with), "{:?} doesn't start with {with:?}", self.text);
    }

    #[track_caller]
    pub fn has(&self, part: &str) {
        assert!(self.text.contains(part), "{:?} doesn't hold {part:?}", self.text);
    }

    #[track_caller]
    pub fn lacks(&self, part: &str) {
        assert!(!self.text.contains(part), "{:?} holds {part:?}", self.text);
    }

    #[track_caller]
    pub fn first(&self, line: &str) {
        assert_eq!(self.lines()[0], line);
    }
}

/// One agent, Claude Code, on one phone.
pub(super) struct Setup {
    pub deps: Deps,
    pub agent: Agent,
    host: Arc<TestHost>,
}

pub(super) fn agent(id: &str, name: &str, app: Option<AgentAppId>) -> Agent {
    Agent { caller: Mutex::new(Caller { id: id.into(), name: name.into(), app }), state: Mutex::default() }
}

pub(super) fn setup() -> Setup {
    Setup::with(1)
}

/// A phone from before `agentDo`: no direct tools, and shorter batches.
pub(super) fn old_phone() -> Setup {
    let setup = setup();
    setup.phone().features.remove(&Feature::AgentDo);
    setup
}

impl Setup {
    fn with(phones: usize) -> Self {
        let host = TestHost::new(phones);
        Self { deps: Deps::new(host.clone(), Arc::new(ThisComputer)), agent: agent("agent-1", "Claude Code", None), host }
    }

    pub fn phone(&self) -> MutexGuard<'_, FakePhone> {
        self.nth(0)
    }

    pub fn nth(&self, k: usize) -> MutexGuard<'_, FakePhone> {
        self.host.phones[k].lock()
    }

    pub fn state(&self) -> MutexGuard<'_, AgentState> {
        self.agent.state.lock().unwrap()
    }

    pub async fn call(&self, tool: &str, args: Value) -> Said {
        self.call_as(&self.agent, tool, args).await
    }

    pub async fn call_as(&self, agent: &Agent, tool: &str, args: Value) -> Said {
        Said::new(call_tool(tool, &args, agent, &self.deps).await.unwrap_or_else(|| panic!("no tool {tool}")))
    }

    pub async fn read(&self) -> Said {
        self.call("read_screen", json!({})).await
    }

    /// The same phone, new to the agent.
    pub fn new_connection(&self) {
        self.phone().connection += 1;
    }
}

/// Asserts that `actual` holds every field of `part`.
#[track_caller]
pub(super) fn assert_has(actual: &Value, part: Value) {
    for (key, value) in part.as_object().unwrap() {
        assert_eq!(actual[key], *value, "{key} in {actual}");
    }
}

/// Asserts that `actual` is exactly `rest` with the agent's name on it.
#[track_caller]
pub(super) fn assert_asked(actual: &Value, rest: Value) {
    assert_eq!(*actual, changed(&json!({"agent": "Claude Code"}), rest));
}
