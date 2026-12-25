//! What the phone says about Dev Mode, and dev_status's lines on it.

use std::collections::HashMap;

use calm_types::Millis;
use calm_types::bridge::PathKind;
use serde_json::Value;

use super::switches::{SwitchChange, parse_changed};
use crate::port::Fields;
use crate::report::{DevEvent, EventKind};

/// Text, or a number as text.
pub(super) fn text(value: Option<&Value>) -> String {
    match value {
        Some(Value::String(text)) => text.clone(),
        Some(Value::Number(number)) => number.to_string(),
        _ => String::new(),
    }
}

pub(super) fn whole(value: Option<&Value>) -> i64 {
    value.and_then(|value| value.as_i64().or_else(|| value.as_f64().map(|n| n as i64))).unwrap_or_default()
}

pub(super) fn is_true(value: Option<&Value>) -> bool {
    value == Some(&Value::Bool(true))
}

/// The cable or the phone's debugging lane, as the phone tells it.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(super) enum Shell {
    #[default]
    Off,
    Connected,
    /// Connects when a command needs it.
    Paired,
    Unpaired,
    Unsupported,
}

/// Dev Mode's test display.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(super) enum Display {
    #[default]
    Off,
    Unsupported,
    /// The phone's lane opens apps on it.
    Ready,
    /// The cable can.
    NeedsShell,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub(super) struct DevStatus {
    pub apps: Vec<String>,
    pub shell: Shell,
    pub shell_why: String,
    /// Updates to apps CalmOS installed go in without asking.
    pub silent: bool,
    pub display: Display,
    pub display_why: String,
    /// How many test displays may be open at once: 5 with the phone's Multi test display on, else 1.
    pub display_max: i64,
    /// Every run's test display now, of every computer. `None` from an older phone, which doesn't list them; empty
    /// from a current one means none are open.
    pub displays: Option<Vec<PhoneRun>>,
    /// Each installed test app's version, such as "1.4 (14)", by package.
    pub versions: HashMap<String, String>,
    /// Test switches the phone changed and hasn't put back. An older phone lists none.
    pub switches: Vec<(String, SwitchChange)>,
}

/// A run on a test display, as the phone lists it.
#[derive(Clone, Debug, PartialEq)]
pub(super) struct PhoneRun {
    pub run: UnderWay,
    /// No call for a while: the phone closes it soon, and it holds nothing.
    pub idle: bool,
}

/// A test run under way, on a test display or the phone's own screen, as dev_start and dev_status list it.
#[derive(Clone, Debug, Default, PartialEq)]
pub(super) struct UnderWay {
    pub pkg: String,
    pub label: String,
    pub version: String,
    pub agent: String,
    /// The test display's id, or `None` on the phone's own screen.
    pub display: Option<i64>,
    /// This computer's.
    pub mine: bool,
    pub since: Millis,
}

pub(super) fn parse_status(data: &Fields) -> DevStatus {
    let of = |section: &str, field: &str| data.get(section).and_then(|section| section.get(field));
    let apps = data.get("apps").and_then(Value::as_array).into_iter().flatten();
    let versions = data.get("versions").and_then(Value::as_object).into_iter().flatten();
    let displays = of("display", "runs").and_then(Value::as_array);
    DevStatus {
        apps: apps.filter_map(|app| app.as_str().map(str::to_owned)).collect(),
        shell: match text(of("shell", "state")).as_str() {
            "connected" => Shell::Connected,
            "paired" => Shell::Paired,
            "unpaired" => Shell::Unpaired,
            "unsupported" => Shell::Unsupported,
            _ => Shell::Off,
        },
        shell_why: text(of("shell", "why")),
        silent: is_true(data.get("silent")),
        // An older phone has no test display at all, and one from before several lists no runs.
        display: match text(of("display", "state")).as_str() {
            "ready" => Display::Ready,
            "needs_shell" => Display::NeedsShell,
            "unsupported" => Display::Unsupported,
            _ => Display::Off,
        },
        display_why: text(of("display", "why")),
        display_max: whole(of("display", "max")).max(1),
        displays: displays.map(|runs| runs.iter().filter_map(Value::as_object).map(parse_run).collect()),
        versions: versions
            .map(|(pkg, version)| (pkg.clone(), version_text(version.get("versionName"), version.get("versionCode"))))
            .filter(|(_, version)| !version.is_empty())
            .collect(),
        switches: parse_changed(data.get("switches")),
    }
}

fn parse_run(run: &Fields) -> PhoneRun {
    PhoneRun {
        run: UnderWay {
            pkg: text(run.get("pkg")),
            label: text(run.get("label")),
            version: version_text(run.get("versionName"), run.get("versionCode")),
            agent: text(run.get("agent")),
            display: Some(whole(run.get("id"))),
            mine: is_true(run.get("mine")),
            since: whole(run.get("since")),
        },
        idle: is_true(run.get("idle")),
    }
}

/// A version as runs show it: "1.4 (14)", the code alone, or nothing.
pub(super) fn version_text(name: Option<&Value>, code: Option<&Value>) -> String {
    let name = text(name);
    let code = code.filter(|code| code.is_number()).map(|code| format!("({code})"));
    [Some(name.trim().to_owned()).filter(|name| !name.is_empty()), code].into_iter().flatten().collect::<Vec<_>>().join(" ")
}

pub(super) fn parse_events(raw: Option<&Value>) -> Vec<DevEvent> {
    let events = raw.and_then(Value::as_array).into_iter().flatten();
    events
        .filter_map(|event| {
            let kind: EventKind = serde_json::from_value(event.get("kind")?.clone()).ok()?;
            // Checks and switches are this computer's own.
            if matches!(kind, EventKind::Check | EventKind::Switch) {
                return None;
            }
            let said = text(event.get("text"));
            let said = calm_logic::textmatch::utf16_prefix(&said, 2000);
            Some(DevEvent::new(whole(event.get("at")), kind, &text(event.get("pkg")), said))
        })
        .collect()
}

impl UnderWay {
    /// "Todo (com.example.todo) 1.4 (14)": the run's app with its package and version.
    pub fn app(&self) -> String {
        let app = if self.label.is_empty() || self.label == self.pkg { self.pkg.clone() } else { format!("{} ({})", self.label, self.pkg) };
        if self.version.is_empty() { app } else { format!("{app} {}", self.version) }
    }

    fn place(&self) -> String {
        self.display.map_or_else(|| "the phone's own screen".into(), |id| format!("test display {id}"))
    }

    fn who(&self) -> String {
        let agent = if self.agent.is_empty() { "an agent" } else { &self.agent };
        format!("{agent}{}", if self.mine { "" } else { " on another computer" })
    }
}

/// The runs under way, a line each: app, package, version, agent, where and since when.
pub(super) fn under_way_lines(runs: &[UnderWay], now: Millis) -> Vec<String> {
    let line = |run: &UnderWay| {
        let started = match (now - run.since).max(0) / 60_000 {
            0 => "started under a minute ago".to_owned(),
            minutes => format!("started {minutes} min ago"),
        };
        format!("- {}: {}, {}, {started}", run.app(), run.who(), run.place())
    };
    runs.iter().map(line).collect()
}

/// Why a run has to wait, with every run under way.
pub(super) fn wait_text(why: String, all: &[UnderWay], now: Millis) -> String {
    let mut lines = vec![why, "Under way now:".into()];
    lines.extend(under_way_lines(all, now));
    lines.join("\n")
}

/// Why dev_start has to wait on `same`, a run that tests the same package.
pub(super) fn same_app_text(same: &UnderWay, all: &[UnderWay], now: Millis) -> String {
    let why = format!(
        "{} is already being tested by {} on {}. One package is tested in one run at a time (a build with another package name can run \
         beside it): wait until that run finishes, then call dev_start again.",
        same.app(),
        same.who(),
        same.place()
    );
    wait_text(why, all, now)
}

/// dev_status's lines on other agents' runs under way.
pub(super) fn others_lines(runs: &[UnderWay], now: Millis) -> Vec<String> {
    if runs.is_empty() {
        return vec!["No other agent is testing now.".into()];
    }
    let mut lines = vec!["Other runs under way (each package is tested in one run at a time; dev_start for one of these waits):".into()];
    lines.extend(under_way_lines(runs, now));
    lines
}

impl DevStatus {
    /// Whether a run can use the test display now: the phone opens apps on it through its lane, or this computer's cable can.
    pub fn test_display_usable(&self, cable: bool) -> bool {
        self.display == Display::Ready || (self.display == Display::NeedsShell && cable)
    }

    /// dev_status's line on the test display.
    pub fn display_line(&self, cable: bool) -> String {
        if self.test_display_usable(cable) {
            let how = if self.display == Display::Ready { "the phone's debugging lane" } else { "the USB cable" };
            let many = if self.display_max > 1 {
                format!("Up to {} runs at once each get their own, one package per run.", self.display_max)
            } else {
                "One run at a time uses it.".into()
            };
            return format!(
                "Test display: yes, through {how}. dev_start opens the app on a hidden screen of its own, so the person can keep using the \
                 phone (display \"phone\" runs on their screen instead). {many}"
            );
        }
        match self.display {
            Display::Unsupported => "Test display: no, it needs Android 11 or later.",
            Display::Off => {
                "Test display: off. Runs use the phone's screen; the person can turn it on under Settings > Labs > Dev Mode > Test display."
            }
            Display::Ready | Display::NeedsShell => {
                "Test display: on, but opening apps on it needs the USB cable or the phone's debugging lane, so runs use the phone's screen."
            }
        }
        .into()
    }

    /// dev_status's line on logs and the shell: how they go, or what is left out without them.
    pub fn logs_line(&self, serial: Option<&str>) -> String {
        const WORK: &str = "so dev_logs, dev_shell, dev_reset, clear_data and grant_permissions work.";
        if let Some(serial) = serial {
            return format!("Logs and shell: over the USB cable (adb {serial}), {WORK}");
        }
        let lane = match self.shell {
            Shell::Connected => return format!("Logs and shell: through the debugging lane, {WORK}"),
            Shell::Paired => {
                let why = self.shell_why.trim_end_matches(|c: char| c == '.' || c.is_whitespace());
                let why = if self.shell_why.is_empty() { String::new() } else { format!(" ({why})") };
                return format!("Logs and shell: the debugging lane is paired and connects when one of them is called{why}.");
            }
            Shell::Unpaired => "not paired",
            Shell::Unsupported => "needs Android 12 or newer",
            Shell::Off => "off",
        };
        format!(
            "Logs and shell: none in this session (no USB cable; debugging lane {lane}). That leaves out dev_logs, dev_shell, dev_reset, \
             clear_data and grant_permissions, and the report has no logcat; crash and freeze watching still works. Test without them and \
             say what wasn't covered in dev_finish's summary."
        )
    }

    /// dev_status's line on test apps.
    pub fn apps_line(&self) -> String {
        if self.apps.is_empty() {
            return "Test apps: none yet; dev_install adds each app it installs.".into();
        }
        let app = |pkg: &String| self.versions.get(pkg).map_or_else(|| pkg.clone(), |version| format!("{pkg} {version}"));
        format!("Test apps: {}.", self.apps.iter().map(app).collect::<Vec<_>>().join(", "))
    }
}

pub(super) fn route_word(path: Option<PathKind>) -> &'static str {
    match path {
        Some(PathKind::Lan) => "Wi-Fi",
        Some(PathKind::Tailscale) => "Tailscale",
        Some(PathKind::Usb) => "USB",
        Some(PathKind::Relay) => "the relay",
        None => "an unknown route",
    }
}

/// What the phone's answer on an install came to.
#[derive(Debug, PartialEq)]
pub(super) enum Installed {
    Yes(String),
    /// It didn't go in, or needs the person.
    No(String),
}

/// The phone's install answer, worded for the agent.
pub(super) fn install_line(reply: &Fields, phone: &str) -> Installed {
    let field = |key: &str| text(reply.get(key));
    let or = |said: String, other: &str| if said.is_empty() { other.to_owned() } else { said };
    let version = [field("versionName"), reply.get("versionCode").map_or_else(String::new, |code| format!("({})", text(Some(code))))];
    let app = [or(field("pkg"), "the app")].into_iter().chain(version).filter(|part| !part.is_empty()).collect::<Vec<_>>().join(" ");
    match field("state").as_str() {
        "failed" => Installed::No(format!("{phone} couldn't install {app}: {}.", or(field("message"), "Android gave no reason"))),
        "person" => Installed::No(format!(
            "{phone} needs the person for this install: {}. Ask them, then call dev_install again or wait_for until \"person\".",
            or(field("message"), "Android asked them something CalmOS leaves to them")
        )),
        _ => {
            let how = match field("how").as_str() {
                "shell" => " through the debugging lane, with no screen to tap",
                "silent" => " as an update CalmOS may make without asking",
                "confirmed" => " with CalmOS pressing Android's Install button",
                "cable" => " over the USB cable",
                "person" => " by the person",
                _ => "",
            };
            Installed::Yes(format!("Installed {app} on {phone}{how}."))
        }
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn status(raw: Value) -> DevStatus {
        parse_status(raw.as_object().unwrap())
    }

    #[test]
    fn events_from_the_phone_are_read_and_the_rest_left_out() {
        let raw = json!([
            { "at": 5, "kind": "anr", "pkg": "a.b", "text": "Todo isn't responding" },
            { "kind": "bogus" },
            { "at": 6, "kind": "phone", "pkg": "a.b", "text": "Chrome opened on the phone" },
            { "at": 7, "kind": "check", "text": "x" },
            "x",
        ]);
        assert_eq!(
            parse_events(Some(&raw)),
            [
                DevEvent::new(5, EventKind::Anr, "a.b", "Todo isn't responding"),
                DevEvent::new(6, EventKind::Phone, "a.b", "Chrome opened on the phone"),
            ]
        );
    }

    #[test]
    fn install_answers_name_the_app_and_how_it_went_in() {
        let line = |raw: Value| install_line(raw.as_object().unwrap(), "P");
        assert_eq!(
            line(json!({ "state": "installed", "how": "shell", "pkg": "a.b" })),
            Installed::Yes("Installed a.b on P through the debugging lane, with no screen to tap.".into())
        );
        assert_eq!(
            line(json!({ "state": "failed", "versionCode": 3 })),
            Installed::No("P couldn't install the app (3): Android gave no reason.".into())
        );
    }

    #[test]
    fn versions_and_apps_read_as_a_person_writes_them() {
        for (name, code, shown) in [
            (json!("1.4"), json!(14), "1.4 (14)"),
            (json!(""), json!(14), "(14)"),
            (json!("1.4"), Value::Null, "1.4"),
            (Value::Null, Value::Null, ""),
        ] {
            assert_eq!(version_text(Some(&name), Some(&code)), shown);
        }
        let run = |label: &str, version: &str| UnderWay {
            pkg: "a.b".into(),
            label: label.into(),
            version: version.into(),
            ..UnderWay::default()
        };
        assert_eq!(run("Todo", "1.4 (14)").app(), "Todo (a.b) 1.4 (14)");
        assert_eq!(run("a.b", "").app(), "a.b");
    }

    #[test]
    fn logs_go_over_the_cable_or_the_lane() {
        let lane = |state: &str, why: &str| status(json!({ "shell": { "state": state, "why": why } })).logs_line(None);
        assert!(lane("connected", "").contains("through the debugging lane, so dev_logs, dev_shell"));
        assert!(lane("paired", "Wi-Fi is off. ").ends_with("when one of them is called (Wi-Fi is off)."));
        assert!(DevStatus::default().logs_line(Some("S1")).contains("over the USB cable (adb S1)"));
    }

    #[test]
    fn the_test_display_needs_the_lane_or_the_cable() {
        let display = |state: &str| status(json!({ "display": { "state": state, "max": 5 } }));
        for (state, cable, usable, line) in [
            ("ready", false, true, "yes, through the phone's debugging lane"),
            ("needs_shell", true, true, "yes, through the USB cable"),
            ("needs_shell", false, false, "on, but opening apps on it needs the USB cable"),
            ("unsupported", true, false, "no, it needs Android 11"),
            ("off", true, false, "off. Runs use the phone's screen"),
        ] {
            let st = display(state);
            assert_eq!(st.test_display_usable(cable), usable, "{state}");
            assert!(st.display_line(cable).contains(line), "{state}");
        }
        assert!(display("ready").display_line(false).contains("Up to 5 runs at once"));
        assert_eq!(status(json!({})).displays, None);
        assert_eq!(status(json!({ "display": { "state": "ready", "runs": [] } })).displays, Some(vec![]));
    }
}
