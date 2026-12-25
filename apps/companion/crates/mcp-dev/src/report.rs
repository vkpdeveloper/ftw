//! What a test run came to: report.json for programs, report.md for people.

use std::fmt::Write;

use calm_logic::textmatch::utf16_prefix;
use calm_logic::time::local;
use calm_types::Millis;
use serde::{Deserialize, Serialize, Serializer};
use serde_json::{Map, Value};

use crate::film::{RecordMode, clock};

/// How a phone event reads in a report.
pub const PHONE_EVENT: &str = "On the phone's own screen";

#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct DevStep {
    pub at: Millis,
    pub tool: String,
    pub args: Map<String, Value>,
    pub ok: bool,
    /// The start of the tool's answer.
    pub text: String,
    /// Screenshot files the answer carried, relative to the run folder.
    pub shots: Vec<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum EventKind {
    Crash,
    Anr,
    Left,
    /// A screen the app under test opened on the phone's own display instead of its test display.
    Phone,
    Install,
    Check,
    Note,
    Switch,
}

impl EventKind {
    pub fn is_crash(self) -> bool {
        matches!(self, Self::Crash | Self::Anr)
    }
}

#[serde_with::skip_serializing_none]
#[derive(Clone, Debug, PartialEq, Serialize)]
pub struct DevEvent {
    pub at: Millis,
    pub kind: EventKind,
    pub pkg: Option<String>,
    pub text: String,
    /// For a check: whether it held.
    pub passed: Option<bool>,
}

impl DevEvent {
    pub fn new(at: Millis, kind: EventKind, pkg: &str, text: impl Into<String>) -> Self {
        Self { at, kind, pkg: (!pkg.is_empty()).then(|| pkg.to_owned()), text: text.into(), passed: None }
    }

    /// The line on a crash or a freeze.
    pub fn crash_line(&self) -> String {
        format!("{}: {}", if self.kind == EventKind::Anr { "Not responding" } else { "Crash" }, self.text)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Verdict {
    Pass,
    Fail,
    Blocked,
}

impl Verdict {
    pub fn upper(self) -> &'static str {
        match self {
            Self::Pass => "PASS",
            Self::Fail => "FAIL",
            Self::Blocked => "BLOCKED",
        }
    }
}

/// One problem the phone's accessibility check found.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct A11yIssue {
    /// The element's read_screen number, when it has one.
    pub element: Option<i64>,
    pub rule: String,
    pub text: String,
}

/// One check_accessibility call in a run: the screen it looked at and what it found there.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct A11yCheck {
    /// The app and its screen, such as "Todo (com.example.todo), MainActivity".
    pub screen: String,
    pub issues: Vec<A11yIssue>,
}

/// A rule's name as a person reads it.
pub fn rule_title(rule: &str) -> &str {
    match rule {
        "no_label" => "No label",
        "small_target" => "Small tap target",
        "image_no_description" => "Image without description",
        "field_no_label" => "Field without label",
        "duplicate_label" => "Duplicate labels",
        "offscreen_focus" => "Off-screen focus",
        other => other,
    }
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct FoundIssue {
    pub rule: String,
    pub text: String,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct ScreenIssues {
    pub screen: String,
    pub issues: Vec<FoundIssue>,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
pub struct Accessibility {
    pub checks: usize,
    pub screens: Vec<ScreenIssues>,
}

/// Each screen's issues, without repeats: the same problem on the same screen, checked again, counts once.
pub fn unique_issues(checks: &[A11yCheck]) -> Accessibility {
    let mut screens: Vec<ScreenIssues> = Vec::new();
    for check in checks {
        let at = screens.iter().position(|seen| seen.screen == check.screen).unwrap_or_else(|| {
            screens.push(ScreenIssues { screen: check.screen.clone(), issues: Vec::new() });
            screens.len() - 1
        });
        for issue in &check.issues {
            let found = FoundIssue { rule: issue.rule.clone(), text: issue.text.clone() };
            if !screens[at].issues.contains(&found) {
                screens[at].issues.push(found);
            }
        }
    }
    Accessibility { checks: checks.len(), screens }
}

#[serde_with::skip_serializing_none]
#[derive(Clone, Debug, Default, PartialEq, Serialize)]
pub struct Logs {
    pub crash: Option<String>,
    pub app: Option<String>,
    pub note: Option<String>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize)]
pub struct Checks {
    pub passed: usize,
    pub failed: usize,
}

#[serde_with::skip_serializing_none]
#[derive(Clone, Debug, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DevReport {
    pub run: String,
    pub package: String,
    pub goal: String,
    pub agent: String,
    pub phone: String,
    pub route: String,
    #[serde(serialize_with = "as_iso")]
    pub started_at: Millis,
    #[serde(serialize_with = "as_iso")]
    pub ended_at: Millis,
    pub seconds: i64,
    pub verdict: Verdict,
    pub summary: String,
    pub checks: Checks,
    pub crashes: Vec<DevEvent>,
    pub events: Vec<DevEvent>,
    pub steps: Vec<DevStep>,
    pub steps_left_out: usize,
    pub logs: Logs,
    /// What check_accessibility found, when it was called in the run.
    pub accessibility: Option<Accessibility>,
    /// What dev_start's record asked for; left out when it was off.
    pub record: Option<RecordMode>,
    /// The step film, relative to the run folder, when there is one.
    pub film: Option<String>,
}

/// UTC with milliseconds, as JavaScript writes it: 2026-12-16T21:30:00.000Z.
fn iso(at: Millis) -> String {
    format!("{:.3}", local().at(at).timestamp())
}

fn as_iso<S: Serializer>(at: &Millis, serializer: S) -> Result<S::Ok, S::Error> {
    serializer.serialize_str(&iso(*at))
}

pub fn count(n: usize, one: &str, many: &str) -> String {
    if n == 1 { format!("1 {one}") } else { format!("{n} {many}") }
}

/// report.md: what a person reads first.
pub fn render_report(r: &DevReport) -> String {
    let mut out = String::new();
    let mut line = |text: &str| {
        out.push_str(text);
        out.push('\n');
    };
    let time = |at| clock(r.started_at, at);
    line(&format!("# {}: {}\n\n{}\n", r.package, r.verdict.upper(), r.summary));
    line(&format!("- Goal: {}", if r.goal.is_empty() { "(none given)" } else { &r.goal }));
    line(&format!("- Agent: {}, on {} over {}", r.agent, r.phone, r.route));
    line(&format!("- When: {} for {} s", iso(r.started_at), r.seconds));
    line(&format!("- Checks: {} passed, {} failed", r.checks.passed, r.checks.failed));
    line(&format!("- Crashes and freezes: {}", r.crashes.len()));
    if let Some(film) = &r.film {
        line(&format!("- Film: [{film}]({film}), one picture per step screenshot"));
    }
    if !r.crashes.is_empty() {
        line("\n## Crashes and freezes\n");
        for crash in &r.crashes {
            line(&format!("- {} {}", time(crash.at), crash.crash_line()));
        }
    }
    let mut others = r.events.iter().filter(|event| !event.kind.is_crash()).peekable();
    if others.peek().is_some() {
        line("\n## Events\n");
        for event in others {
            let what = match event.kind {
                EventKind::Check if event.passed == Some(true) => "PASS",
                EventKind::Check => "FAIL",
                EventKind::Phone => PHONE_EVENT,
                EventKind::Install => "install",
                EventKind::Left => "left",
                EventKind::Note => "note",
                EventKind::Switch => "switch",
                EventKind::Crash | EventKind::Anr => continue,
            };
            line(&format!("- {} {what}: {}", time(event.at), event.text));
        }
    }
    if let Some(Accessibility { checks, screens }) = &r.accessibility {
        let times = if *checks == 1 { "once".to_owned() } else { format!("{checks} times") };
        let found = match screens.iter().map(|screen| screen.issues.len()).sum() {
            0 => "no issues found.".to_owned(),
            n => format!("{}.", count(n, "issue", "issues")),
        };
        let screens_seen = count(screens.len(), "screen", "screens");
        line(&format!("\n## Accessibility\n\ncheck_accessibility looked {times} at {screens_seen}: {found}"));
        for ScreenIssues { screen, issues } in screens {
            line(&format!("\n### {screen}\n"));
            if issues.is_empty() {
                line("No issues found on this screen.");
            }
            for issue in issues {
                line(&format!("- {}: {}", rule_title(&issue.rule), issue.text));
            }
        }
    }
    line("\n## Steps\n");
    for (i, step) in r.steps.iter().enumerate() {
        let mut text = format!("{}. {} {}", i + 1, time(step.at), step.tool);
        if !step.args.is_empty() {
            let _ = write!(text, " {}", Value::from(step.args.clone()));
        }
        if !step.ok {
            text.push_str(" (failed)");
        }
        let _ = write!(text, ": {}", utf16_prefix(step.text.split('\n').next().unwrap_or_default(), 160));
        for shot in &step.shots {
            let _ = write!(text, " ![]({shot})");
        }
        line(&text);
    }
    if r.steps_left_out > 0 {
        line(&format!("\n{} more steps were left out.", r.steps_left_out));
    }
    if let Some(crash) = r.logs.crash.as_deref().filter(|crash| !crash.is_empty()) {
        line(&format!("\n## Crash log\n\n```\n{}\n```", utf16_prefix(crash.trim(), 20_000)));
    }
    if let Some(note) = r.logs.note.as_deref().filter(|note| !note.is_empty()) {
        line(&format!("\nLogs: {note}"));
    }
    out
}
