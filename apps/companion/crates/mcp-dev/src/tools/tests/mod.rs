//! The dev tools against a made-up phone, with the calls recorded into runs the way the agents' server does it.

mod displays;
mod installs;
mod reports;
mod switches;

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use std::{fs, io};

use calm_types::Millis;
use calm_types::bridge::{PathKind, Refused};
use calm_types::protocol::Feature;
use serde_json::{Value, json};
use tempfile::TempDir;

use super::{DevTools, fields, text};
use crate::film::FilmFrame;
use crate::port::{Boxed, Cable, CallContext, DevHost, DevPhone, DevTurn, Fields, Ran, SendWatch, ToolFail};
use crate::runs::DevRun;
use crate::tool::{Content, ToolOutput};

const APP: &str = "com.example.todo";
const NOTES: &str = "com.example.notes";
/// 2026-12-16T21:30:00Z.
const START: Millis = 1_797_456_600_000;
/// The agent most tests use, and another; both go by their key.
const CLAUDE: &str = "Claude Code";
const CODEX: &str = "Codex";

type Reply = Result<Value, ToolFail>;
type Handler = Arc<dyn Fn(&Fields) -> Reply + Send + Sync>;
type Adb = dyn Fn(&[String]) -> Ran + Send + Sync;

/// This computer, with a temporary folder for runs and a clock the test moves.
struct Host {
    dir: TempDir,
    now: AtomicI64,
    full: AtomicBool,
    adb: Mutex<Option<Box<Adb>>>,
}

impl DevHost for Host {
    fn now(&self) -> Millis {
        self.now.load(Ordering::Relaxed)
    }

    fn runs_dir(&self) -> PathBuf {
        self.dir.path().to_owned()
    }

    fn write(&self, path: &Path, data: &[u8]) -> io::Result<()> {
        if self.full.load(Ordering::Relaxed) {
            return Err(io::Error::other("disk full"));
        }
        fs::create_dir_all(path.parent().expect("a folder"))?;
        fs::write(path, data)
    }

    fn adb(&self, _: String, args: Vec<String>, _: Duration) -> Boxed<'static, Ran> {
        let ran = self.adb.lock().unwrap().as_ref().expect("no adb in this test")(&args);
        Box::pin(async { ran })
    }

    fn make_film(&self, _: Vec<FilmFrame>, _: PathBuf) -> Boxed<'static, bool> {
        Box::pin(async { false })
    }
}

/// Answers each message with its handler, or with nothing in it, and keeps what was asked.
struct Phone {
    id: String,
    features: Vec<Feature>,
    /// What its agent side can draw.
    acts: Vec<&'static str>,
    cable: Option<Cable>,
    takes_files: bool,
    handlers: Mutex<HashMap<&'static str, Handler>>,
    calls: Mutex<Vec<(&'static str, Fields)>>,
}

impl Phone {
    fn on(&self, t: &'static str, handler: impl Fn(&Fields) -> Reply + Send + Sync + 'static) {
        self.handlers.lock().unwrap().insert(t, Arc::new(handler));
    }

    fn answers(&self, t: &'static str, reply: Value) {
        self.on(t, move |_| Ok(reply.clone()));
    }

    fn refuses(&self, t: &'static str, code: &'static str, message: &'static str) {
        self.on(t, move |_| Err(refusal(code, message)));
    }

    fn ask(&self, t: &'static str, params: Fields) -> Result<Fields, ToolFail> {
        self.calls.lock().unwrap().push((t, params.clone()));
        let handler = self.handlers.lock().unwrap().get(t).cloned();
        handler.map_or_else(|| Ok(Fields::new()), |handler| handler(&params).map(fields))
    }

    /// The params of every `t`, in order.
    fn all(&self, t: &str) -> Vec<Value> {
        self.calls.lock().unwrap().iter().filter(|(asked, _)| *asked == t).map(|(_, params)| params.clone().into()).collect()
    }

    fn last(&self, t: &str) -> Value {
        self.all(t).pop().unwrap_or_default()
    }
}

fn refusal(code: &str, message: &str) -> ToolFail {
    ToolFail { message: message.into(), failure: Some(Refused { code: code.into(), msg: message.into() }) }
}

impl DevPhone for Phone {
    fn id(&self) -> String {
        self.id.clone()
    }
    fn name(&self) -> String {
        "Pixel 9".into()
    }
    fn path(&self) -> Option<PathKind> {
        Some(PathKind::Lan)
    }
    fn has(&self, feature: Feature) -> bool {
        self.features.contains(&feature)
    }
    fn cable(&self) -> Option<Cable> {
        self.cable.clone()
    }
    fn send_file<'a>(&'a self, t: &'static str, fields: Fields, _: &'a Path, _: &'a dyn SendWatch) -> Boxed<'a, bool> {
        self.calls.lock().unwrap().push((t, fields));
        Box::pin(async { self.takes_files })
    }
}

struct Turn<'a> {
    phone: &'a Phone,
    agent: &'a str,
}

impl DevTurn for Turn<'_> {
    fn request(&self, t: &'static str, params: Fields, _: Option<Duration>) -> Boxed<'_, Result<Fields, ToolFail>> {
        Box::pin(async move {
            // A real phone takes a moment, and other calls run meanwhile.
            tokio::task::yield_now().await;
            self.phone.ask(t, params)
        })
    }
    fn agent(&self, t: &'static str, mut params: Fields) -> Boxed<'_, Result<Fields, ToolFail>> {
        params.insert("agent".into(), self.agent.into());
        self.request(t, params, None)
    }
    fn tell(&self, t: &'static str, mut params: Fields) {
        params.insert("agent".into(), self.agent.into());
        let _ = self.phone.ask(t, params);
    }
    fn acts(&self, act: &str) -> bool {
        self.phone.acts.contains(&act)
    }
    fn open_package<'a>(&'a self, pkg: &'a str) -> Boxed<'a, Result<String, ToolFail>> {
        Box::pin(async move { self.agent("agent.open", fields(json!({ "pkg": pkg }))).await.map(|_| format!("Opened {pkg}.")) })
    }
}

struct Bench {
    phone: Phone,
    host: Arc<Host>,
    tools: DevTools,
}

impl Bench {
    fn new() -> Self {
        let host = Arc::new(Host {
            dir: tempfile::tempdir().expect("a temporary folder"),
            now: START.into(),
            full: false.into(),
            adb: Mutex::default(),
        });
        let phone = Phone {
            id: "phone".into(),
            features: vec![Feature::Dev],
            acts: vec![],
            cable: None,
            takes_files: true,
            handlers: Mutex::default(),
            calls: Mutex::default(),
        };
        phone.answers("dev.status", json!({ "apps": [APP], "shell": { "state": "off" }, "silent": true }));
        phone.on("dev.watch", |params| {
            let crash = json!({ "at": START, "kind": "crash", "pkg": APP, "text": "Todo keeps stopping" });
            Ok(if params["on"] == true { json!({}) } else { json!({ "events": [crash] }) })
        });
        Self { phone, tools: DevTools::new(host.clone()), host }
    }

    fn tick(&self, ms: Millis) {
        self.host.now.fetch_add(ms, Ordering::Relaxed);
    }

    /// Puts the phone on the cable, with `adb` answering; what adb is asked is in the list this gives back.
    fn plug_in(&mut self, adb: impl Fn(&[String]) -> Ran + Send + Sync + 'static) -> Arc<Mutex<Vec<Vec<String>>>> {
        self.phone.cable = Some(Cable { bin: "adb".into(), serial: "S1".into() });
        let asked: Arc<Mutex<Vec<Vec<String>>>> = Arc::default();
        let calls = asked.clone();
        *self.host.adb.lock().unwrap() = Some(Box::new(move |args| {
            calls.lock().unwrap().push(args.to_vec());
            adb(args)
        }));
        asked
    }

    fn run(&self, agent: &str) -> Option<Arc<DevRun>> {
        self.tools.runs().current(agent)
    }

    /// One call as the agents' server makes it: a dropped run is told first, and the call goes into its agent's run.
    async fn call_as(&self, agent: &str, tool: &str, args: Value) -> Result<String, String> {
        let runs = self.tools.runs();
        if tool != "dev_start"
            && let Some(why) = runs.take_dropped(agent)
        {
            return Err(why);
        }
        let run = runs.current(agent);
        let turn = Turn { phone: &self.phone, agent };
        let ctx = CallContext { phone: &self.phone, turn: &turn, agent, key: agent };
        let output = if tool == "screenshot" {
            ToolOutput { content: vec![Content::Image { bytes: b"jpeg".to_vec(), mime: "image/jpeg".into() }], ..ToolOutput::default() }
        } else {
            self.tools.call(tool, args.clone(), ctx).await.expect("a dev tool")
        };
        if let Some(run) = run.filter(|_| !DevTools::records_itself(tool)) {
            run.step(tool, &fields(args), &output, self.host.now());
        }
        let said = match output.content.first() {
            Some(Content::Text(said)) => said.clone(),
            _ => String::new(),
        };
        if output.is_error { Err(said) } else { Ok(said) }
    }

    async fn call(&self, tool: &str, args: Value) -> Result<String, String> {
        self.call_as(CLAUDE, tool, args).await
    }

    /// The call's words, whether it worked or not.
    async fn say(&self, tool: &str, args: Value) -> String {
        self.call(tool, args).await.unwrap_or_else(|error| error)
    }

    async fn start(&self) {
        self.call("dev_start", json!({ "package": APP, "goal": "Add a task", "launch": false })).await.expect("a run");
    }

    /// Finishes the run: what was said, report.json and report.md.
    async fn finish(&self, args: Value) -> (String, Value, String) {
        let mut all = json!({ "verdict": "pass", "summary": "Fine." });
        all.as_object_mut().expect("fields").extend(fields(args));
        let said = self.call("dev_finish", all).await.expect("a finished run");
        let read = |name: &str| {
            let path = said.lines().find_map(|line| line.strip_prefix(name)).expect("a path");
            fs::read_to_string(path).expect("a report")
        };
        let data = serde_json::from_str(&read("Data: ")).expect("JSON");
        let page = read("Report: ");
        (said, data, page)
    }
}

/// Fails with the text when `part` isn't in it.
#[track_caller]
fn has(text: &str, part: &str) {
    assert!(text.contains(part), "no {part:?} in:\n{text}");
}

fn ok(stdout: &str) -> Ran {
    Ran { ok: true, stdout: stdout.into(), stderr: String::new() }
}

#[test]
fn the_list_has_every_tool_and_stays_light() {
    let defs = DevTools::defs();
    let names: Vec<_> = defs.iter().map(|tool| tool.name).collect();
    assert_eq!(
        names,
        [
            "dev_status",
            "dev_install",
            "dev_start",
            "dev_check",
            "dev_finish",
            "dev_logs",
            "dev_shell",
            "dev_switch",
            "check_accessibility",
            "dev_reset"
        ]
    );
    // Every agent carries the list while Dev Mode is on, so its weight matters.
    let weight = |tool: &crate::tool::ToolDef| {
        let shown = json!({
            "name": tool.name, "title": tool.title, "description": tool.description,
            "inputSchema": tool.input_schema, "annotations": tool.annotations,
        });
        shown.to_string().encode_utf16().count() + 1
    };
    let weight: usize = defs.iter().map(weight).sum();
    assert!(weight < 8_000, "{weight}");
}

#[tokio::test]
async fn other_names_are_not_dev_tools() {
    let bench = Bench::new();
    let turn = Turn { phone: &bench.phone, agent: CLAUDE };
    let ctx = CallContext { phone: &bench.phone, turn: &turn, agent: CLAUDE, key: CLAUDE };
    assert_eq!(bench.tools.call("open_app", json!({}), ctx).await, None);
}
