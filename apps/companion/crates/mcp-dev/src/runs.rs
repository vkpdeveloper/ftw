//! Dev Mode's test runs: every tool call an agent makes between dev_start and dev_finish, with its screenshots, the
//! crashes the phone saw and the logs, saved in a folder per run.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

use calm_logic::textmatch::utf16_prefix;
use calm_logic::time::local;
use calm_types::Millis;
use serde_json::{Map, Value};

use crate::film::{Film, RecordMode, write_film};
use crate::port::DevHost;
use crate::report::{A11yCheck, Checks, DevEvent, DevReport, DevStep, EventKind, Logs, Verdict, render_report, unique_issues};
use crate::tool::{Content, ToolOutput};

/// Most steps kept in one run; past this the run notes how many were left out.
const MAX_STEPS_KEPT: usize = 2_000;
/// A run with no call for this long was dropped: it no longer holds its app or the phone's screen (the phone closes
/// its test display then too).
pub const RUN_IDLE_MS: Millis = 15 * 60_000;
/// How much of a tool's answer each step keeps.
const ANSWER_CHARS: usize = 1_500;
const ARG_CHARS: usize = 300;

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The first `max` characters of `text`, with an ellipsis when there is more.
fn cut(text: &str, max: usize) -> String {
    let kept = utf16_prefix(text, max);
    if kept.len() < text.len() { format!("{kept}…") } else { text.to_owned() }
}

/// What dev_start opened a run with.
#[derive(Clone, Debug, Default)]
pub struct NewRun {
    pub pkg: String,
    pub goal: String,
    /// The agent's name, for the report.
    pub agent: String,
    pub phone: String,
    /// The phone's id, so runs on two phones never hold each other up.
    pub phone_id: String,
    pub route: String,
    pub record: RecordMode,
}

pub struct DevRun {
    pub id: String,
    pub about: NewRun,
    pub started_at: Millis,
    pub dir: PathBuf,
    host: Arc<dyn DevHost>,
    state: Mutex<RunState>,
}

#[derive(Default)]
struct RunState {
    steps: Vec<DevStep>,
    left_out: usize,
    shots: usize,
    events: Vec<DevEvent>,
    a11y: Vec<A11yCheck>,
    ended: bool,
    last_at: Millis,
    display: Option<i64>,
    /// In the order they were set.
    switches: Vec<String>,
    watched: Option<Watched>,
    logs: Option<Logs>,
}

/// What the phone's crash watch sent back when it was turned off.
#[derive(Clone, Default)]
pub(crate) struct Watched {
    pub events: Vec<DevEvent>,
    pub note: Option<String>,
}

impl DevRun {
    fn state(&self) -> MutexGuard<'_, RunState> {
        lock(&self.state)
    }

    /// The run's state while it is open, marked as used at `at`.
    fn open(&self, at: Millis) -> Option<MutexGuard<'_, RunState>> {
        let mut state = self.state();
        state.last_at = state.last_at.max(at);
        (!state.ended).then_some(state)
    }

    /// One tool call, with the screenshots its answer carried saved beside the report.
    pub fn step(&self, tool: &str, args: &Map<String, Value>, result: &ToolOutput, at: Millis) {
        let Some(mut state) = self.open(at) else { return };
        if state.steps.len() >= MAX_STEPS_KEPT {
            state.left_out += 1;
            return;
        }
        let mut shots = Vec::new();
        let mut texts = Vec::new();
        for part in &result.content {
            match part {
                Content::Text(text) => texts.push(text.as_str()),
                Content::Image { bytes, mime } => {
                    state.shots += 1;
                    let ext = if mime.contains("png") { "png" } else { "jpg" };
                    let name = format!("shots/{:04}-{tool}.{ext}", state.shots);
                    if self.host.write(&self.dir.join(&name), bytes).is_ok() {
                        shots.push(name);
                    }
                }
            }
        }
        // Long text is cut, so a typed essay doesn't fill the report.
        let keep = |value: &Value| value.as_str().map_or_else(|| value.clone(), |text| cut(text, ARG_CHARS).into());
        let args = args.iter().map(|(key, value)| (key.clone(), keep(value))).collect();
        state.steps.push(DevStep { at, tool: tool.into(), args, ok: !result.is_error, text: cut(&texts.join("\n"), ANSWER_CHARS), shots });
    }

    pub(crate) fn event(&self, event: DevEvent) {
        if let Some(mut state) = self.open(event.at) {
            state.events.push(event);
        }
    }

    /// Keeps an event about this run's own app.
    pub(crate) fn note(&self, at: Millis, kind: EventKind, text: impl Into<String>) {
        self.event(DevEvent::new(at, kind, &self.about.pkg, text));
    }

    /// Checks so far, passed and failed.
    pub(crate) fn checks(&self) -> Checks {
        count_checks(&self.state().events)
    }

    pub(crate) fn accessibility(&self, at: Millis, check: A11yCheck) {
        if let Some(mut state) = self.open(at) {
            state.a11y.push(check);
        }
    }

    /// The phone's test display this run opened, closed at dev_finish. The run's own calls name it.
    pub fn display(&self) -> Option<i64> {
        self.state().display
    }

    pub(crate) fn set_display(&self, display: Option<i64>) {
        self.state().display = display;
    }

    /// The test switches this run set on the phone, by the phone's key, put back at dev_finish.
    pub(crate) fn switches(&self) -> Vec<String> {
        self.state().switches.clone()
    }

    pub(crate) fn add_switches<'a>(&self, keys: impl IntoIterator<Item = &'a str>) {
        let switches = &mut self.state().switches;
        for key in keys {
            if !switches.iter().any(|had| had == key) {
                switches.push(key.to_owned());
            }
        }
    }

    pub(crate) fn keep_switches(&self, keep: impl Fn(&str) -> bool) {
        self.state().switches.retain(|key| keep(key));
    }

    /// What turning the crash watch off gave, kept so a finish that failed can be tried again.
    pub(crate) fn watched(&self) -> Option<Watched> {
        self.state().watched.clone()
    }

    pub(crate) fn set_watched(&self, watched: Watched) {
        self.state().watched = Some(watched);
    }

    /// The logs read for the report, kept for the same reason.
    pub(crate) fn logs(&self) -> Option<Logs> {
        self.state().logs.clone()
    }

    pub(crate) fn set_logs(&self, logs: Logs) {
        self.state().logs = Some(logs);
    }

    pub(crate) fn report(&self, verdict: Verdict, summary: &str, ended_at: Millis, from_phone: &[DevEvent], logs: Logs) -> DevReport {
        let state = self.state();
        let about = self.about.clone();
        let mut events = [&state.events, from_phone].concat();
        events.sort_by_key(|event| event.at);
        DevReport {
            run: self.id.clone(),
            package: about.pkg,
            goal: about.goal,
            agent: about.agent,
            phone: about.phone,
            route: about.route,
            started_at: self.started_at,
            ended_at,
            seconds: (ended_at - self.started_at + 500).div_euclid(1000),
            verdict,
            summary: summary.to_owned(),
            checks: count_checks(&events),
            crashes: events.iter().filter(|event| event.kind.is_crash()).cloned().collect(),
            events,
            steps: state.steps.clone(),
            steps_left_out: state.left_out,
            logs,
            accessibility: (!state.a11y.is_empty()).then(|| unique_issues(&state.a11y)),
            record: Some(about.record).filter(|record| *record != RecordMode::Off),
            film: None,
        }
    }

    /// The step film, when the run gets one; the report then names it.
    pub(crate) async fn film(&self, report: &mut DevReport) -> Film {
        let film = write_film(&*self.host, report, &self.dir, self.about.record).await;
        report.film = film.file.map(str::to_owned);
        film
    }

    /// Writes report.json and report.md, and answers with their paths.
    pub(crate) fn save(&self, report: &DevReport) -> std::io::Result<(PathBuf, PathBuf)> {
        let (json, md) = (self.dir.join("report.json"), self.dir.join("report.md"));
        self.host.write(&json, &serde_json::to_vec_pretty(report)?)?;
        self.host.write(&md, render_report(report).as_bytes())?;
        for (name, log) in [("crash.log", &report.logs.crash), ("app.log", &report.logs.app)] {
            if let Some(log) = log.as_deref().filter(|log| !log.is_empty()) {
                self.host.write(&self.dir.join(name), log.as_bytes())?;
            }
        }
        Ok((json, md))
    }
}

fn count_checks(events: &[DevEvent]) -> Checks {
    let of = |passed| events.iter().filter(|event| event.kind == EventKind::Check && event.passed == Some(passed)).count();
    Checks { passed: of(true), failed: of(false) }
}

/// An agent's key and its run.
type AgentRun = (String, Arc<DevRun>);

/// Each agent's run under way, by the agent's key.
pub struct DevRuns {
    host: Arc<dyn DevHost>,
    state: Mutex<RunsState>,
}

#[derive(Default)]
struct RunsState {
    /// In the order they started.
    runs: Vec<AgentRun>,
    /// Why an agent's run was ended by another's start, told on that agent's next call.
    dropped: HashMap<String, String>,
    queues: HashMap<String, Arc<tokio::sync::Mutex<()>>>,
    count: usize,
}

impl DevRuns {
    pub(crate) fn new(host: Arc<dyn DevHost>) -> Self {
        Self { host, state: Mutex::default() }
    }

    fn state(&self) -> MutexGuard<'_, RunsState> {
        lock(&self.state)
    }

    pub(crate) fn start(&self, key: &str, about: NewRun, at: Millis) -> Arc<DevRun> {
        let mut state = self.state();
        state.count += 1;
        let id = format!("{}-{}", local().at(at).strftime("%Y-%m-%d_%H-%M-%S"), state.count);
        let run = Arc::new(DevRun {
            dir: self.host.runs_dir().join(&about.pkg).join(&id),
            id,
            about,
            started_at: at,
            host: self.host.clone(),
            state: Mutex::new(RunState { last_at: at, ..RunState::default() }),
        });
        state.runs.retain(|(agent, _)| agent != key);
        state.runs.push((key.to_owned(), run.clone()));
        state.dropped.remove(key);
        run
    }

    /// The agent's run under way. A tool call takes it before it starts, so the call is recorded where it began.
    pub fn current(&self, key: &str) -> Option<Arc<DevRun>> {
        self.state().runs.iter().find(|(agent, _)| agent == key).map(|(_, run)| run.clone())
    }

    /// Every agent's run under way, with its agent's key: those used in the last [`RUN_IDLE_MS`], and those that weren't.
    pub(crate) fn by_use(&self, now: Millis) -> (Vec<AgentRun>, Vec<AgentRun>) {
        let runs = self.state().runs.clone();
        runs.into_iter().partition(|(_, run)| now - run.state().last_at < RUN_IDLE_MS)
    }

    /// Ends the agent's quiet run because another run took what it held; its next call is told `why`.
    pub(crate) fn drop_run(&self, key: &str, run: &Arc<DevRun>, why: String) -> bool {
        let ended = self.end(key, run);
        if ended {
            self.state().dropped.insert(key.to_owned(), why);
        }
        ended
    }

    /// Why the agent's run was dropped, once; its later calls go on as calls outside a run. Any tool but dev_start
    /// answers with this instead of running.
    pub fn take_dropped(&self, key: &str) -> Option<String> {
        self.state().dropped.remove(key)
    }

    /// Ends `run`, if it is still the agent's.
    pub(crate) fn end(&self, key: &str, run: &Arc<DevRun>) -> bool {
        let mut state = self.state();
        let before = state.runs.len();
        state.runs.retain(|(agent, its)| !(agent == key && Arc::ptr_eq(its, run)));
        run.state().ended = true;
        state.runs.len() < before
    }

    /// Held by one start or finish of `key` at a time, in the order they came.
    pub(crate) async fn turn_of(&self, key: &str) -> tokio::sync::OwnedMutexGuard<()> {
        let queue = self.state().queues.entry(key.to_owned()).or_default().clone();
        queue.lock_owned().await
    }
}
