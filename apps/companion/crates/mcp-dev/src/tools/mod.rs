//! Dev Mode's tools (Settings > Labs > Dev Mode on the phone): install an app an agent builds without asking the person,
//! test it with the usual tools while a run records each step, and read its crashes and logs. Three ways to reach the
//! phone's shell, best first: the USB cable (this computer's adb), the phone's own debugging lane (the phone's adb
//! client, over Wi-Fi), or none, where installs and crash watching still work over any route the link uses.

mod defs;
mod logs;
mod start;
mod status;
mod switches;
#[cfg(test)]
mod tests;

use std::path::PathBuf;
use std::sync::Arc;
use std::time::Duration;

use calm_types::Millis;
use calm_types::protocol::Feature;
use serde::de::DeserializeOwned;
use serde_json::{Value, json};
use tokio::sync::OnceCell;

use crate::apk::{Apk, INSTALL_LIMIT, InstallOutcome, InstallSteps, RESULT_WAIT, install_on, last_line};
use crate::film::{Film, RecordMode};
use crate::policy::is_package;
use crate::port::{Boxed, CallContext, DevHost, Fields, SendWatch, ToolFail};
use crate::report::{DevEvent, EventKind, Logs, Verdict};
use crate::runs::{DevRun, DevRuns, Watched};
use crate::tool::{Content, ToolDef, ToolOutput};
use logs::NO_LOGCAT;
use start::Start;
use status::{DevStatus, Installed, Shell, UnderWay, install_line, is_true, others_lines, parse_events, parse_status, route_word, text};
use switches::{SwitchAsk, switches_line};

/// Larger than any app an agent is likely to build; the phone refuses more (AgentInstall.MAX_BYTES).
const MAX_APK: u64 = 1024 * 1024 * 1024;
const LOG_LINES: i64 = 400;

/// dev_status's line when the phone has hand recording.
const HAND_RECORDING: &str = "Screen recording: the person can record a test app's screen on the phone (Record while testing, on its sheet). Those videos stay on the phone; dev_start's record makes a step film of a run here.";

/// What a tool answers with, or why it can't.
type Answer = Result<String, ToolFail>;

/// The fields of a JSON object written in the code.
fn fields(value: Value) -> Fields {
    match value {
        Value::Object(fields) => fields,
        _ => Fields::new(),
    }
}

fn package_name(pkg: &str) -> Result<(), ToolFail> {
    if is_package(pkg) { Ok(()) } else { Err(ToolFail::new(r#"Give the package name, such as "com.example.app"."#)) }
}

fn say(answer: Answer) -> ToolOutput {
    let is_error = answer.is_err();
    let text = answer.unwrap_or_else(|fail| fail.message);
    ToolOutput { content: vec![Content::Text(text)], structured: None, is_error }
}

/// A tool's arguments, checked against its schema before they get here.
struct Args(Value);

impl Args {
    fn text(&self, key: &str) -> String {
        text(self.0.get(key))
    }

    fn trimmed(&self, key: &str) -> String {
        self.text(key).trim().to_owned()
    }

    fn is(&self, key: &str) -> bool {
        is_true(self.0.get(key))
    }

    /// One of a closed set of words.
    fn one_of<T: DeserializeOwned>(&self, key: &str) -> Option<T> {
        T::deserialize(self.0.get(key)?).ok()
    }
}

pub struct DevTools {
    host: Arc<dyn DevHost>,
    runs: DevRuns,
}

impl DevTools {
    pub fn new(host: Arc<dyn DevHost>) -> Self {
        Self { runs: DevRuns::new(host.clone()), host }
    }

    /// Listed only while a phone offers Dev Mode, which they all need ([`Feature::Dev`]).
    pub fn defs() -> Vec<ToolDef> {
        defs::defs()
    }

    /// The runs under way. A call of any tool goes into its agent's run: take [`DevRuns::take_dropped`] first (but for
    /// dev_start) and [`DevRuns::current`], then [`DevRun::step`] once it has answered, for every tool that
    /// [`Self::records_itself`] doesn't name.
    pub fn runs(&self) -> &DevRuns {
        &self.runs
    }

    /// Whether the tool puts itself in its run, so its caller doesn't.
    pub fn records_itself(tool: &str) -> bool {
        matches!(tool, "dev_start" | "dev_check" | "dev_finish")
    }

    /// Runs a dev tool; `None` for a name that isn't one.
    pub async fn call(&self, name: &str, args: Value, ctx: CallContext<'_>) -> Option<ToolOutput> {
        let session = Session::new(self, ctx);
        let args = Args(args);
        let pkg = || args.trimmed("package");
        let answer = match name {
            "dev_status" => session.describe().await,
            "dev_install" => session.install(&args.text("path"), args.is("grant_permissions")).await,
            "dev_start" => {
                session
                    .start(Start {
                        pkg: args.text("package"),
                        goal: args.text("goal"),
                        clear: args.is("clear_data"),
                        launch: args.0.get("launch") != Some(&Value::Bool(false)),
                        display: args.one_of("display").unwrap_or_default(),
                        record: args.one_of("record").unwrap_or_default(),
                    })
                    .await
            }
            "dev_check" => session.check(&args.text("what"), args.is("passed"), &args.text("details")).await,
            "dev_finish" => {
                let _turn = self.runs.turn_of(ctx.key).await;
                let verdict = args.one_of("verdict").unwrap_or(Verdict::Blocked);
                session.finish(verdict, &args.text("summary"), args.is("keep_switches")).await
            }
            "dev_logs" => {
                let lines = args.0.get("lines").and_then(Value::as_i64).unwrap_or(300);
                session.read_logs(&args.text("package"), args.is("crash_only"), lines).await
            }
            "dev_shell" => {
                let words = args.0.get("command").and_then(Value::as_array).into_iter().flatten();
                session.run_shell(&words.map(|word| text(Some(word))).collect::<Vec<_>>()).await
            }
            "dev_switch" => {
                let ask =
                    SwitchAsk { setting: args.text("setting"), value: args.trimmed("value"), pkg: pkg(), restore: args.is("restore") };
                session.switch(ask).await
            }
            "check_accessibility" => session.check_accessibility().await,
            "dev_reset" => session.reset(&args.text("package"), &args.text("what")).await,
            _ => return None,
        };
        Some(say(answer))
    }
}

/// One call of a dev tool.
struct Session<'a> {
    tools: &'a DevTools,
    ctx: CallContext<'a>,
    /// The status this call's adb commands are checked against: the first one asks the phone for it.
    adb_status: OnceCell<DevStatus>,
}

/// dev_install's side of an install: the phone's answers come through its turn.
struct AgentInstall<'a>(CallContext<'a>);

impl SendWatch for AgentInstall<'_> {}

impl InstallSteps for AgentInstall<'_> {
    fn result<'a>(&'a self, token: &'a str) -> Boxed<'a, Result<Fields, ToolFail>> {
        let params = fields(json!({ "token": token, "waitMs": RESULT_WAIT.as_millis() as u64 }));
        self.0.turn.request("dev.result", params, Some(RESULT_WAIT + Duration::from_secs(10)))
    }

    fn adopt(&self, since: Millis) -> Boxed<'_, Result<Fields, ToolFail>> {
        self.0.turn.agent("dev.adopt", fields(json!({ "since": since })))
    }
}

impl<'a> Session<'a> {
    fn new(tools: &'a DevTools, ctx: CallContext<'a>) -> Self {
        Self { tools, ctx, adb_status: OnceCell::new() }
    }
}

impl Session<'_> {
    fn host(&self) -> &dyn DevHost {
        &*self.tools.host
    }

    fn runs(&self) -> &DevRuns {
        &self.tools.runs
    }

    fn now(&self) -> Millis {
        self.host().now()
    }

    /// This agent's run under way.
    fn run(&self) -> Option<Arc<DevRun>> {
        self.runs().current(self.ctx.key)
    }

    async fn status(&self) -> Result<DevStatus, ToolFail> {
        Ok(parse_status(&self.ctx.turn.request("dev.status", Fields::new(), None).await?))
    }

    /// Every other agent's run under way now: the phone's test displays (every computer's) and this computer's runs on
    /// the phone's own screen. Runs quiet for a while hold nothing and are left out.
    fn under_way(&self, st: &DevStatus) -> Vec<UnderWay> {
        let version = |pkg: &str| st.versions.get(pkg).cloned().unwrap_or_default();
        let mine = self.run().and_then(|run| run.display());
        let mut out: Vec<_> = st
            .displays
            .iter()
            .flatten()
            .filter(|listed| !listed.idle && !listed.run.pkg.is_empty())
            .map(|listed| listed.run.clone())
            .filter(|run| !(run.mine && mine.is_some() && run.display == mine))
            .map(|run| if run.version.is_empty() { UnderWay { version: version(&run.pkg), ..run } } else { run })
            .collect();
        let here = self.ctx.phone.id();
        for (key, run) in self.runs().by_use(self.now()).0 {
            // Runs on another phone hold nothing here.
            if key == self.ctx.key || run.about.phone_id != here {
                continue;
            }
            // A phone that lists its runs said which displays are open: one it doesn't list has closed, and one it does
            // already counts. A display from a phone too old to list them is added here.
            let display = run.display();
            if display.is_some() && st.displays.is_some() {
                continue;
            }
            out.push(UnderWay {
                pkg: run.about.pkg.clone(),
                label: String::new(),
                version: version(&run.about.pkg),
                agent: run.about.agent.clone(),
                display,
                mine: true,
                since: run.started_at,
            });
        }
        out.sort_by_key(|run| run.since);
        out
    }

    /// dev_status. Installs never wait on the cable or the lane, so the answer leads with them and says what's missing
    /// as a note.
    async fn describe(&self) -> Answer {
        let st = self.status().await?;
        let phone = self.ctx.phone;
        let cable = phone.cable();
        let how = if cable.is_some() {
            "over the USB cable"
        } else if st.shell == Shell::Connected {
            "through the debugging lane, with no screen to tap"
        } else if st.silent {
            "updates to apps CalmOS installed go in silently; a first install has CalmOS press Android's Install button"
        } else {
            "CalmOS presses Android's Install button"
        };
        let mut lines = vec![
            format!("Dev Mode on {}, connected over {}.", phone.name(), route_word(phone.path())),
            format!(
                "Installs: ready over this connection ({how}). Install or update with dev_install, then test with dev_start; if Android \
                 still wants the person to allow installs from CalmOS, dev_install says so."
            ),
            st.logs_line(cable.as_ref().map(|cable| cable.serial.as_str())),
            st.display_line(cable.is_some()),
            st.apps_line(),
        ];
        if phone.has(Feature::DevSwitches) {
            lines.push(switches_line(&st.switches));
        }
        if phone.has(Feature::DevRecord) {
            lines.push(HAND_RECORDING.into());
        }
        lines.push(match self.run() {
            Some(run) => format!(
                "Your run under way: {}, since {} s ago. Every tool call is recorded until dev_finish.",
                run.about.pkg,
                (self.now() - run.started_at + 500).div_euclid(1000)
            ),
            None => "No run of yours under way. dev_start begins one.".into(),
        });
        lines.extend(others_lines(&self.under_way(&st), self.now()));
        Ok(lines.join("\n"))
    }

    /// dev_install: over the cable when there is one, else the APK goes to the phone, which installs it itself.
    async fn install(&self, raw: &str, grant: bool) -> Answer {
        let fail = |why: String| Err(ToolFail::new(why));
        let path = match raw.strip_prefix("~/") {
            Some(rest) => std::env::home_dir().unwrap_or_default().join(rest),
            None => PathBuf::from(raw),
        };
        if !path.is_absolute() {
            return fail("Give the absolute path to the .apk on this computer.".into());
        }
        if !path.extension().is_some_and(|ext| ext.eq_ignore_ascii_case("apk")) {
            return fail("Only .apk files can be installed. Build one first, for example with ./gradlew assembleDebug.".into());
        }
        let Some(file) = path.metadata().ok().filter(|file| file.is_file()) else {
            return fail(format!("There is no file at {}.", path.display()));
        };
        let size = file.len();
        if size == 0 || size > MAX_APK {
            return fail(format!("That APK is {size} bytes, which the phone won't take."));
        }
        let phone = self.ctx.phone.name();
        let name = path.file_name().unwrap_or_default().to_string_lossy();
        let apk = Apk { path: &path, size, agent: self.ctx.agent, grant, person: false };
        match install_on(self.host(), self.ctx.phone, apk, &AgentInstall(self.ctx)).await? {
            InstallOutcome::CableFailed(said) => {
                let why = Some(last_line(&said)).filter(|why| !why.is_empty()).unwrap_or("no reason given");
                fail(format!("adb couldn't install {name}: {why}."))
            }
            InstallOutcome::Cable(adopted) => {
                let pkg = text(adopted.get("pkg"));
                let reply = Fields::from_iter(adopted.into_iter().chain(fields(json!({ "state": "installed", "how": "cable" }))));
                let (Installed::Yes(line) | Installed::No(line)) = install_line(&reply, &phone);
                self.note_install(&pkg, &line);
                Ok(format!("{line} Next: dev_start with its package to test it."))
            }
            InstallOutcome::Unsent => fail(format!(
                "{phone} didn't take {name}. Check that Dev Mode is on in Settings > Labs on the phone and that it stayed connected, then \
                 try again."
            )),
            InstallOutcome::Phone(reply) => {
                let pkg = text(reply.get("pkg"));
                match install_line(&reply, &phone) {
                    Installed::No(line) => {
                        self.note_install(&pkg, &line);
                        fail(line)
                    }
                    Installed::Yes(line) => {
                        self.note_install(&pkg, &line);
                        // Some phones (OnePlus, Oppo, Xiaomi) open their own "Installed" screen after Android's installer,
                        // under the app.
                        let sheet = if text(reply.get("how")) == "confirmed" {
                            r#" If the phone's own "Installed" screen shows up later (some phones open one), close it and carry on."#
                        } else {
                            ""
                        };
                        Ok(format!("{line} Next: dev_start with package \"{pkg}\" to test it.{sheet}"))
                    }
                }
            }
            InstallOutcome::Timeout => fail(format!(
                "{phone} took {name} but hasn't said it's installed after {} minutes. Call dev_status, or look at the phone with \
                 screenshot.",
                INSTALL_LIMIT.as_secs() / 60
            )),
            // Only an APK dropped on the window can be stopped; dev_install always waits.
            InstallOutcome::Stopped => fail("The install was stopped.".into()),
        }
    }

    fn note_install(&self, pkg: &str, line: &str) {
        if let Some(run) = self.run() {
            run.event(DevEvent::new(self.now(), EventKind::Install, pkg, line));
        }
    }

    fn open_run(&self) -> Result<Arc<DevRun>, ToolFail> {
        self.run().ok_or_else(|| ToolFail::new("No run under way. Call dev_start first."))
    }

    /// dev_check: one thing the agent verified, for the report. On the phone's own screen, the pointer (when Show pointer
    /// is on and the phone takes stamps) stamps a tick or a cross for it; the check stands whether or not that shows, so
    /// the answer doesn't wait for the drawing.
    async fn check(&self, what: &str, passed: bool, details: &str) -> Answer {
        let run = self.open_run()?;
        let said = if details.is_empty() { what.to_owned() } else { format!("{what}: {details}") };
        run.event(DevEvent { passed: Some(passed), ..DevEvent::new(self.now(), EventKind::Check, &run.about.pkg, said) });
        if run.display().is_none() && self.ctx.turn.acts("draw2") {
            let mark = json!({ "marks": [{ "kind": if passed { "tick" } else { "cross" }, "id": "dev-check" }] });
            self.ctx.turn.tell("agent.draw", fields(mark));
        }
        let checks = run.checks();
        let result = if passed { "PASS" } else { "FAIL" };
        Ok(format!("Recorded {result}: {what}. {} passed, {} failed so far.", checks.passed, checks.failed))
    }

    /// dev_finish: the phone's events and the logs go into report.json and report.md. The run stays open until its report
    /// is saved, so a finish that fails can be tried again. The caller holds the agent's turn.
    async fn finish(&self, verdict: Verdict, summary: &str, keep_switches: bool) -> Answer {
        let run = self.open_run()?;
        let switched = self.put_back_switches(&run, keep_switches).await;
        let watched = match run.watched() {
            Some(watched) => watched,
            None => {
                // Turning the watch off hands its events over once, so they're kept on the run.
                let watched = match self.watch(&run, false).await {
                    Ok(reply) => Watched { events: parse_events(reply.get("events")), note: None },
                    Err(ToolFail { message, .. }) => {
                        Watched { events: Vec::new(), note: Some(format!("The phone's crash watch couldn't be read: {message}")) }
                    }
                };
                run.set_watched(watched.clone());
                watched
            }
        };
        let logs = match run.logs() {
            Some(logs) => logs,
            None => {
                let logs = self.report_logs(&run.about.pkg, watched.note).await;
                run.set_logs(logs.clone());
                logs
            }
        };
        if run.display().is_some() {
            self.close_test_display().await;
            run.set_display(None);
        }
        let mut report = run.report(verdict, summary, self.now(), &watched.events, logs);
        let film = run.film(&mut report).await;
        let (json, md) = run.save(&report).map_err(|error| ToolFail::new(format!("{error}.")))?;
        self.runs().end(self.ctx.key, &run);

        let left = report.events.iter().filter(|event| event.kind == EventKind::Left).count();
        let left = if left == 0 { String::new() } else { format!("; the app left the screen {left} times without a crash dialog") };
        let mut lines = vec![format!(
            "Run {}: {}. {} steps in {} s; checks {} passed, {} failed; {} crashes or freezes{left}.",
            run.id,
            verdict.upper(),
            report.steps.len(),
            report.seconds,
            report.checks.passed,
            report.checks.failed,
            report.crashes.len()
        )];
        lines.extend(report.crashes.iter().map(|crash| format!("- {}", crash.crash_line())));
        // Screens Android put on the phone's own display, where the person saw them and the test display couldn't reach them.
        let on_phone = report.events.iter().filter(|event| event.kind == EventKind::Phone);
        lines.extend(on_phone.map(|event| format!("- {}: {}", crate::report::PHONE_EVENT, event.text)));
        lines.extend(switched);
        lines.push(format!("Report: {}", md.display()));
        lines.push(format!("Data: {}", json.display()));
        lines.extend(film_lines(&film, &run));
        let crash = report.logs.crash.as_deref().map(str::trim).filter(|crash| !crash.is_empty());
        lines.push(match (crash, report.logs.note) {
            (Some(crash), _) => format!("Crash log (start):\n{}", crash.split('\n').take(40).collect::<Vec<_>>().join("\n")),
            (None, Some(note)) => note,
            (None, None) => "No crash in the crash log.".into(),
        });
        Ok(lines.join("\n"))
    }

    async fn report_logs(&self, pkg: &str, watch_note: Option<String>) -> Logs {
        let mut logs = Logs::default();
        let mut notes = Vec::new();
        if self.has_shell().await {
            logs.crash = self.logs(pkg, true, LOG_LINES).await.ok();
            logs.app = self.logs(pkg, false, LOG_LINES).await.ok();
        } else {
            notes.push(NO_LOGCAT.to_owned());
        }
        notes.extend(watch_note);
        logs.note = (!notes.is_empty()).then(|| notes.join(" "));
        logs
    }

    /// Turns the phone's crash watch for `run` off, or on. The phone keeps each run's watch apart, by the run's id.
    async fn watch(&self, run: &DevRun, on: bool) -> Result<Fields, ToolFail> {
        let params = fields(json!({ "pkg": run.about.pkg, "on": on, "run": run.id }));
        if on { self.ctx.turn.agent("dev.watch", params).await } else { self.ctx.turn.request("dev.watch", params, None).await }
    }
}

/// dev_finish's lines on the run's film.
fn film_lines(film: &Film, run: &DevRun) -> Vec<String> {
    let mut lines = Vec::new();
    if let Some(file) = film.file {
        let pictures = crate::report::count(film.frames, "picture", "pictures");
        lines.push(format!("Film: {} ({pictures}, one per step screenshot).", run.dir.join(file).display()));
        if run.about.record == RecordMode::Video {
            lines.push("record \"video\" isn't available yet, so this is the step film.".into());
        }
    }
    lines.extend(film.note.clone());
    lines
}
