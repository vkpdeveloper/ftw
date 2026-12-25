//! The rules of sending a drop, one file after another: what goes, whether an APK is installed (a
//! phone with Dev Mode) or copied, how far it is, and how it ended. The sending itself is the host's.

use std::collections::HashSet;
use std::path::PathBuf;

use calm_types::Millis;
use calm_types::bridge::{DropApp, DropAppState, DropProgress, DropResult};
use calm_types::protocol::Feature;
use serde_json::Value;

use crate::drop::{apk_name, install_why, needs_redrop, person_why};

/// Who the phone notes as having installed an app the person dropped.
pub const DROP_AGENT: &str = "CalmOS";
/// The most files one drop sends.
const MAX_DROP: usize = 100;
/// The biggest APK the phone takes.
pub const MAX_APK: u64 = 1024 * 1024 * 1024;
/// The windows hear how far an app is at most this often.
const PROGRESS_MS: Millis = 100;

const DEV_MODE_HINT: &str = "Turn on Dev Mode in Labs on the phone to install apps by dropping them.";
const DEV_AGENTS_HINT: &str =
    "Turn on Dev Mode in Labs on the phone, and AI agents for this computer in Settings > Computers, to install apps by dropping them.";
const DEV_UPDATE_HINT: &str = "Update CalmOS on the phone to install apps by dropping them.";
const NOT_ADOPTED: &str = "it isn't a test app yet; add it under Labs > Dev Mode > Test apps on the phone";
const REDROP_WHY: &str = "allow installs from CalmOS on the phone (Install unknown apps), then drop it again";

/// The files of a drop to look at: full paths, each once, at most a hundred. Folders among them count
/// as skipped.
pub fn drop_paths(paths: impl IntoIterator<Item = PathBuf>) -> Vec<PathBuf> {
    let mut seen = HashSet::new();
    paths.into_iter().filter(|p| p.is_absolute() && seen.insert(p.clone())).take(MAX_DROP).collect()
}

/// Why nothing can go at all, `None` when it can. `features` of the phone, while connected.
pub fn refusal(features: Option<&[Feature]>) -> Option<DropResult> {
    let reason = match features {
        None => "The phone is not connected.",
        Some(features) if !features.contains(&Feature::Files) => "Sending files is off for this computer on the phone.",
        Some(_) => return None,
    };
    Some(DropResult { sent: 0, failed: 0, skipped: 0, reason: Some(reason.into()), cancelled: None, lost: None, apps: None, hint: None })
}

/// Whether a file is an Android app: named .apk, and a zip by its first bytes.
pub fn is_apk(name: &str, head: &[u8]) -> bool {
    apk_name(name) && head.starts_with(b"PK\x03\x04")
}

/// What happens to an APK dropped now.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ApkMode {
    Install,
    /// Copied like any file; `hint` goes in the result once it went ([`DropResult`]`::hint`).
    Copy {
        hint: &'static str,
    },
}

/// Looked at again before each APK, as Dev Mode may go off partway through a drop: over the cable,
/// nothing on the phone would stop the install.
pub fn apk_mode(features: &[Feature]) -> ApkMode {
    let has = |feature| features.contains(&feature);
    let hint = match (has(Feature::Dev), has(Feature::DevDrop)) {
        (true, true) => return ApkMode::Install,
        (true, false) => DEV_UPDATE_HINT,
        (false, _) if has(Feature::Agent) => DEV_MODE_HINT,
        (false, _) => DEV_AGENTS_HINT,
    };
    ApkMode::Copy { hint }
}

#[derive(Clone, Debug)]
enum Going {
    /// A plain file, by its row in the transfers list once it has one.
    File {
        job: Option<String>,
    },
    App {
        size: u64,
        sent: u64,
        installing: bool,
    },
}

/// One drop on its way. It knows the whole drop up front, so the window shows true totals.
#[derive(Clone, Debug)]
pub struct DropRun {
    count: usize,
    size: u64,
    index: usize,
    name: String,
    going: Going,
    /// Bytes of the files already over, sent or not.
    before: u64,
    stream: Option<u32>,
    stopped: bool,
    shown_at: Option<Millis>,
}

impl DropRun {
    /// A drop of plain files of these sizes.
    pub fn new(sizes: &[u64]) -> Self {
        Self {
            count: sizes.len(),
            size: sizes.iter().sum(),
            index: 0,
            name: String::new(),
            going: Going::File { job: None },
            before: 0,
            stream: None,
            stopped: false,
            shown_at: None,
        }
    }

    /// The next file starts, to be copied.
    pub fn next_file(&mut self, name: &str) {
        self.next(name, Going::File { job: None });
    }

    /// The next file starts, an app of `size` bytes to install.
    pub fn next_app(&mut self, name: &str, size: u64) {
        self.next(name, Going::App { size, sent: 0, installing: false });
    }

    fn next(&mut self, name: &str, going: Going) {
        self.index += 1;
        name.clone_into(&mut self.name);
        self.going = going;
        self.shown_at = None;
    }

    /// The file going now has a stream, and a copy its row in the transfers list.
    pub fn streaming(&mut self, stream: u32, row: Option<String>) {
        self.stream = Some(stream);
        if let Going::File { job } = &mut self.going {
            *job = row;
        }
    }

    /// Bytes of the app on the wire. True when the windows should hear of it now.
    pub fn sent(&mut self, bytes: u64, now: Millis) -> bool {
        let Going::App { size, sent, .. } = &mut self.going else { return false };
        *sent = bytes;
        let show = bytes >= *size || self.shown_at.is_none_or(|at| now - at >= PROGRESS_MS);
        if show {
            self.shown_at = Some(now);
        }
        show
    }

    /// The app is all on the phone, or adb is at it.
    pub fn installing(&mut self) {
        if let Going::App { installing, .. } = &mut self.going {
            *installing = true;
        }
    }

    /// The stream ended; Stop has nothing to cancel any more.
    pub fn ended(&mut self, stream: u32) {
        self.stream = self.stream.filter(|s| *s != stream);
    }

    /// The file going now is over, sent or not.
    pub fn over(&mut self, size: u64) {
        self.before += size;
    }

    /// The person pressed Stop: no more goes. The stream to cancel on the wire, so the phone deletes
    /// its half file.
    pub fn stop(&mut self) -> Option<u32> {
        self.stopped = true;
        self.stream.take()
    }

    pub fn stopped(&self) -> bool {
        self.stopped
    }

    /// The row in the transfers list of the file going now.
    pub fn row(&self) -> Option<&str> {
        match &self.going {
            Going::File { job } => job.as_deref(),
            Going::App { .. } => None,
        }
    }

    /// Where the drop is, `None` before the first file. `row_done`: the bytes [`DropRun::row`] has.
    pub fn progress(&self, row_done: Option<u64>) -> Option<DropProgress> {
        let (now, install, installing) = match self.going {
            Going::File { .. } => (row_done.unwrap_or(0), None, None),
            Going::App { size, installing: true, .. } => (size, Some(true), Some(true)),
            Going::App { size, sent, .. } => (sent.min(size), Some(true), None),
        };
        (self.index > 0).then(|| DropProgress {
            name: self.name.clone(),
            index: self.index,
            count: self.count,
            done: self.before + now,
            size: self.size,
            install,
            installing,
        })
    }
}

/// How the install of a dropped APK ended.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum InstallEnd<'a> {
    /// Over [`MAX_APK`]: never sent.
    TooBig,
    /// adb put it in over the cable, and the phone took it as a test app with this `dev.adopt` answer.
    Cable(&'a Value),
    /// adb put it in, but the phone did not take it as a test app.
    CableNotAdopted,
    /// What adb printed when it failed.
    CableFailed(&'a str),
    /// This computer's CalmOS is too old to send apps.
    CantSend,
    /// It never all got to the phone.
    Unsent,
    /// The phone did not say how it went in time.
    Timeout,
    /// The person pressed Stop while the phone (or adb) installed it.
    Stopped,
    /// The phone's `dev.result` answer.
    Phone(&'a Value),
    /// Asking the phone failed with this message.
    Broke(&'a str),
}

/// The app's part of the result. `None` when it never got to the phone because of Stop or the phone
/// going away (`stopped`, `gone`), which counts as a file that failed.
pub fn installed_app(name: &str, end: InstallEnd, stopped: bool, gone: bool) -> Option<DropApp> {
    let app = |state, why: Option<&str>| DropApp { name: name.into(), state, label: None, version: None, why: why.map(Into::into) };
    let failed = |why: &str| app(DropAppState::Failed, Some(why));
    Some(match end {
        InstallEnd::TooBig => failed("it's bigger than the phone takes"),
        InstallEnd::Cable(answer) => DropApp { label: label(answer), version: version(answer), ..app(DropAppState::Installed, None) },
        InstallEnd::CableNotAdopted => app(DropAppState::Installed, Some(NOT_ADOPTED)),
        InstallEnd::CableFailed(printed) => failed(&install_why(last_line(printed))),
        InstallEnd::CantSend => failed("this computer's CalmOS can't send apps; update it"),
        InstallEnd::Unsent if stopped || gone => return None,
        InstallEnd::Unsent => failed("the phone didn't take it; check that Dev Mode is on in Labs"),
        InstallEnd::Timeout => failed("the phone didn't say it was installed; look at the phone"),
        InstallEnd::Stopped => app(DropAppState::Stopped, None),
        InstallEnd::Phone(answer) => DropApp { label: label(answer), ..phone_said(answer, app) },
        InstallEnd::Broke(_) if gone => return None,
        InstallEnd::Broke("") => failed("the phone stopped answering"),
        InstallEnd::Broke(message) => failed(&install_why(message)),
    })
}

fn phone_said(answer: &Value, app: impl Fn(DropAppState, Option<&str>) -> DropApp) -> DropApp {
    let message = words(answer, "message");
    match words(answer, "state").as_str() {
        "installed" => DropApp { version: version(answer), ..app(DropAppState::Installed, None) },
        "person" if needs_redrop(&message) => app(DropAppState::Failed, Some(REDROP_WHY)),
        // Cancelled on Android's Install screen: nothing is left to wait for.
        "person" if message.to_ascii_lowercase().contains("cancel") => app(DropAppState::Failed, Some("it was cancelled on the phone")),
        "person" => app(DropAppState::Person, Some(person_why(&message))),
        _ => app(DropAppState::Failed, Some(&install_why(&message))),
    }
}

fn words(answer: &Value, key: &str) -> String {
    match answer.get(key) {
        Some(Value::String(text)) => text.trim().to_owned(),
        Some(Value::Number(number)) => number.to_string(),
        _ => String::new(),
    }
}

fn label(answer: &Value) -> Option<String> {
    ["label", "pkg"].map(|key| words(answer, key)).into_iter().find(|name| !name.is_empty())
}

/// "1.4.2 (142)".
fn version(answer: &Value) -> Option<String> {
    match (words(answer, "versionName").as_str(), words(answer, "versionCode").as_str()) {
        ("", "") => None,
        ("", code) => Some(format!("({code})")),
        (name, "") => Some(name.to_owned()),
        (name, code) => Some(format!("{name} ({code})")),
    }
}

/// The last line adb printed: the one that says why.
fn last_line(printed: &str) -> &str {
    printed.trim().lines().next_back().unwrap_or_default().trim()
}

/// Marks a drop that did not all go: stopped by the person, or the phone went away (`gone`).
pub fn finish(mut result: DropResult, stopped: bool, gone: bool) -> DropResult {
    let failed = result.failed > 0;
    let waiting = result.apps.iter().flatten().any(|app| app.state == DropAppState::Stopped);
    if stopped && (failed || waiting) {
        result.cancelled = Some(true);
    } else if gone && failed {
        result.lost = Some(true);
    }
    result
}

#[cfg(test)]
mod tests {
    use std::path::Path;

    use serde_json::json;

    use super::*;

    #[test]
    fn each_file_goes_once() {
        let root = Path::new(if cfg!(windows) { "C:/" } else { "/" });
        let paths = [root.join("a"), "b".into(), root.join("c"), root.join("a")];
        assert_eq!(drop_paths(paths), [root.join("a"), root.join("c")]);
        assert_eq!(drop_paths((0..150).map(|i| root.join(i.to_string()))).len(), 100);
    }

    #[test]
    fn nothing_goes_to_a_phone_that_is_away_or_takes_no_files() {
        let reason = |features| refusal(features).and_then(|r| r.reason);
        assert_eq!(reason(None).as_deref(), Some("The phone is not connected."));
        assert_eq!(reason(Some(&[Feature::Dev])).as_deref(), Some("Sending files is off for this computer on the phone."));
        assert_eq!(reason(Some(&[Feature::Files])), None);
    }

    #[test]
    fn an_apk_is_installed_only_with_dev_mode_and_the_hint_fits_the_phone() {
        use Feature::{Agent, Dev, DevDrop, Files};
        for (features, mode) in [
            (&[Files, Agent, Dev, DevDrop][..], ApkMode::Install),
            (&[Files, Agent, Dev], ApkMode::Copy { hint: DEV_UPDATE_HINT }),
            (&[Files, Agent], ApkMode::Copy { hint: DEV_MODE_HINT }),
            (&[Files], ApkMode::Copy { hint: DEV_AGENTS_HINT }),
        ] {
            assert_eq!(apk_mode(features), mode);
        }
        assert!(is_apk("todo.apk", b"PK\x03\x04rest"));
        assert!(!is_apk("notes.apk", b"text") && !is_apk("a.zip", b"PK\x03\x04") && !is_apk("a.apk", b"PK"));
    }

    #[test]
    fn the_drop_knows_its_totals_and_follows_the_file_going_now() {
        let mut run = DropRun::new(&[1024, 4096]);
        assert_eq!(run.progress(None), None);
        run.next_file("g.txt");
        run.streaming(1, Some("row".into()));
        assert_eq!(run.row(), Some("row"));
        let progress = |name: &str, index, done| DropProgress {
            name: name.into(),
            index,
            count: 2,
            done,
            size: 5120,
            install: None,
            installing: None,
        };
        assert_eq!(run.progress(Some(512)), Some(progress("g.txt", 1, 512)));
        run.ended(1);
        run.over(1024);
        run.next_app("big.apk", 4096);
        assert_eq!(run.row(), None);
        run.streaming(2, None);
        // The windows hear at most ten times a second, and always of the end.
        assert_eq!([(100, 0), (200, 50), (300, 100), (4096, 101)].map(|(bytes, now)| run.sent(bytes, now)), [true, false, true, true]);
        run.sent(2048, 300);
        let app = DropProgress { install: Some(true), ..progress("big.apk", 2, 3072) };
        assert_eq!(run.progress(None), Some(app.clone()));
        run.installing();
        assert_eq!(run.progress(None), Some(DropProgress { done: 5120, installing: Some(true), ..app }));
    }

    #[test]
    fn stop_cancels_only_the_stream_going_now() {
        let mut run = DropRun::new(&[1, 1]);
        run.next_file("a");
        run.streaming(1, None);
        run.ended(1);
        run.next_file("b");
        run.streaming(2, None);
        run.ended(1);
        assert_eq!((run.stop(), run.stopped(), run.stop()), (Some(2), true, None));
        // Once it is all on the phone the install is left alone.
        let mut run = DropRun::new(&[1]);
        run.next_app("a.apk", 1);
        run.streaming(3, None);
        run.ended(3);
        assert_eq!(run.stop(), None);
    }

    #[test]
    fn how_an_install_ended() {
        use DropAppState::{Failed, Installed, Person, Stopped};
        let todo = json!({ "state": "installed", "pkg": "com.example.todo", "label": "Todo", "versionName": "1.4.2", "versionCode": 142 });
        let said = |state: &str, message: &str| json!({ "state": state, "pkg": "com.example.todo", "message": message });
        let waits = said("person", "Android's Install screen for Todo waits on the phone");
        let unknown = said("person", "Android doesn't let CalmOS install apps yet. Settings > Install unknown apps");
        let cancelled = said("person", "Cancelled on the Install screen");
        let old = said("failed", "INSTALL_FAILED_OLDER_SDK: Requires newer sdk version #35");
        let adb = "Performing Streamed Install\nadb: failed to install x.apk: Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: x]\n";
        let pkg = Some("com.example.todo");
        for (end, state, label, version, why) in [
            (InstallEnd::Phone(&todo), Installed, Some("Todo"), Some("1.4.2 (142)"), None),
            (InstallEnd::Cable(&todo), Installed, Some("Todo"), Some("1.4.2 (142)"), None),
            (InstallEnd::CableNotAdopted, Installed, None, None, Some(NOT_ADOPTED)),
            (InstallEnd::CableFailed(adb), Failed, None, None, Some("signed with a different key than the build on the phone")),
            (InstallEnd::Phone(&waits), Person, pkg, None, Some("answer Android's question on the Install screen")),
            (InstallEnd::Phone(&unknown), Failed, pkg, None, Some(REDROP_WHY)),
            (InstallEnd::Phone(&cancelled), Failed, pkg, None, Some("it was cancelled on the phone")),
            (InstallEnd::Phone(&old), Failed, pkg, None, Some("needs a newer Android")),
            (InstallEnd::Stopped, Stopped, None, None, None),
            (InstallEnd::Broke(""), Failed, None, None, Some("the phone stopped answering")),
        ] {
            let app = installed_app("todo.apk", end, false, false).unwrap();
            let got = (app.state, app.label.as_deref(), app.version.as_deref(), app.why.as_deref());
            assert_eq!(got, (state, label, version, why), "{end:?}");
        }
        assert_eq!(installed_app("a.apk", InstallEnd::Unsent, true, false), None);
        assert_eq!(installed_app("a.apk", InstallEnd::Broke("x"), false, true), None);
        assert!(installed_app("a.apk", InstallEnd::Unsent, false, false).is_some());
    }

    #[test]
    fn a_stop_is_told_apart_from_a_phone_that_went_away() {
        let result = |failed, apps| DropResult { sent: 1, failed, skipped: 0, reason: None, cancelled: None, lost: None, apps, hint: None };
        let marks = |r: DropResult| (r.cancelled, r.lost);
        let waiting = installed_app("a.apk", InstallEnd::Stopped, true, false).into_iter().collect();
        assert_eq!(marks(finish(result(2, None), true, false)), (Some(true), None));
        assert_eq!(marks(finish(result(0, Some(waiting)), true, false)), (Some(true), None));
        assert_eq!(marks(finish(result(2, None), false, true)), (None, Some(true)));
        // Everything went before the stop.
        assert_eq!(marks(finish(result(0, None), true, true)), (None, None));
    }
}
