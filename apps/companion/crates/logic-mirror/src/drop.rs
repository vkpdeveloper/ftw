//! Files dropped on the window go to the phone, and the handle beside Options drags the screen out as
//! a picture: what is said, and what a drag does. The screen itself never drags out. How a drop is
//! sent is in [`crate::drop_send`].

use calm_types::bridge::{DropApp, DropAppState, DropProgress, DropResult, LivePhone};
use calm_types::protocol::Feature;

use crate::util::{one_decimal, round};

/// The phone a drop would go to.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct DropPhone<'a> {
    pub name: &'a str,
    pub connected: bool,
    /// It takes files from this computer; off when its access switch is.
    pub files: bool,
}

impl<'a> DropPhone<'a> {
    pub fn of(phone: &'a LivePhone) -> Self {
        Self { name: &phone.name, connected: phone.connected, files: phone.features.contains(&Feature::Files) }
    }
}

/// What a drag of files over the window would do, shown over the screen.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum DropVerdict {
    Send { title: String },
    Refuse { title: &'static str, line: &'static str },
}

pub fn drop_verdict(phone: Option<DropPhone>) -> DropVerdict {
    match phone.filter(|p| p.connected) {
        None => DropVerdict::Refuse { title: "Phone is not connected", line: "Connect it to send files." },
        Some(DropPhone { files: false, .. }) => DropVerdict::Refuse {
            title: "Sending files is off",
            line: "Turn on Send files and links for this computer in Settings > Computers on the phone.",
        },
        Some(phone) => DropVerdict::Send { title: format!("Drop to send to {}", phone_name(phone.name)) },
    }
}

fn phone_name(name: &str) -> &str {
    match name.trim() {
        "" => "the phone",
        name => name,
    }
}

/// Room the sending card takes at the top of the screen, so other notes sit under it.
pub const SENDING_ROOM: f64 = 76.0;
pub const STOP_INSTALLING: &str = "Stop installing";
pub const STOP_COPYING: &str = "Stop copying";
pub const SEND_FAILED: &str = "The files could not be sent";
pub const HANDLE_LABEL: &str = "Drag out a screenshot";
pub const HANDLE_TIP: &str = "Drag out a screenshot, or click to save one";
pub const SHOT_FAILED: &str = "The screenshot could not be dragged out";

/// How far the pointer moves with the button down before a drag starts, in px.
const DRAG_SLOP: f64 = 4.0;

/// What to do with files let go over the window.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Dropped {
    /// The window's own screenshot came back: nothing.
    OwnShot,
    /// Say this line.
    Refused(&'static str),
    Send,
}

/// Drags over the window and out of it. While the window's own screenshot may be dragged out, a drag
/// over it is taken for that one, so it never goes to the phone by mistake.
#[derive(Clone, Copy, Debug, Default)]
pub struct ScreenDrag {
    press: Option<(f64, f64)>,
    out: bool,
    over: bool,
}

impl ScreenDrag {
    /// The main button went down on the handle on a live share: take the picture now, so a drag can
    /// start while it is still held.
    pub fn press(&mut self, x: f64, y: f64) {
        self.press = Some((x, y));
    }

    /// The pointer moved, anywhere over the window. True when the picture's drag out starts now.
    pub fn moved(&mut self, x: f64, y: f64, button_down: bool) -> bool {
        if !button_down {
            // The button may have come up where the window never heard of it.
            self.press = None;
            self.out = false;
            return false;
        }
        let far = self.press.is_some_and(|(px, py)| (x - px).hypot(y - py) >= DRAG_SLOP);
        if far {
            self.press = None;
            self.out = true;
        }
        far
    }

    /// The button came up. True when it was a click, which saves a screenshot.
    pub fn released(&mut self) -> bool {
        self.press.take().is_some() && !self.out
    }

    /// The drag out could not start; the window says [`SHOT_FAILED`].
    pub fn failed(&mut self) {
        self.out = false;
    }

    /// Files are over the window, or left it.
    pub fn files_over(&mut self, over: bool) {
        self.over = over && !self.out;
    }

    /// Whether the overlay with the verdict shows.
    pub fn shows_overlay(&self) -> bool {
        self.over
    }

    /// Files with these names were let go here.
    pub fn dropped<'a>(&mut self, names: impl IntoIterator<Item = &'a str>, verdict: &DropVerdict) -> Dropped {
        self.over = false;
        let mut names = names.into_iter();
        let own = std::mem::take(&mut self.out) && names.next().is_some_and(is_shot_name) && names.next().is_none();
        match verdict {
            _ if own => Dropped::OwnShot,
            DropVerdict::Refuse { line, .. } => Dropped::Refused(line),
            DropVerdict::Send { .. } => Dropped::Send,
        }
    }
}

fn is_shot_name(name: &str) -> bool {
    let name = name.to_ascii_lowercase();
    name.starts_with("phone screen ") && name.ends_with(".png")
}

/// Whether a file's name says it is an Android app.
pub fn apk_name(name: &str) -> bool {
    name.trim().to_ascii_lowercase().ends_with(".apk")
}

/// An APK's name without ".apk", as the app is called before the phone names it.
fn app_stem(name: &str) -> &str {
    let trimmed = name.trim();
    let stem = if apk_name(trimmed) { &trimmed[..trimmed.len() - 4] } else { trimmed };
    if stem.is_empty() { name } else { stem }
}

fn app_name(app: &DropApp) -> &str {
    app.label.as_deref().map(str::trim).filter(|label| !label.is_empty()).unwrap_or_else(|| app_stem(&app.name))
}

const NO_REASON: &str = "Android gave no reason";
const FINISH_THERE: &str = "finish the install there";

/// Why an install failed, in plain words: Android's code when it is a known one, else its own words
/// cut short. The codes come from adb, the phone and its installer.
pub fn install_why(message: &str) -> String {
    let text = message.split_whitespace().collect::<Vec<_>>().join(" ");
    let lower = text.to_ascii_lowercase();
    let known: [(&[&str], &str); 6] = [
        (
            &["update_incompatible", "signatures do not match", "signatures don't match"],
            "signed with a different key than the build on the phone",
        ),
        (&["older_sdk", "requires newer sdk"], "needs a newer Android"),
        (&["no_matching_abis"], "no build for this phone's processor"),
        (&["version_downgrade", "downgrade"], "older than the build on the phone"),
        (&["insufficient_storage", "not enough space", "no space"], "the phone is out of space"),
        (&["install_parse_failed", "invalid_apk", "isn't an app android can read"], "not an app Android can read"),
    ];
    if let Some((_, words)) = known.iter().find(|(codes, _)| codes.iter().any(|code| lower.contains(code))) {
        return (*words).to_owned();
    }
    let plain = lower.find("failure [").map_or(text.as_str(), |at| &text[at + "failure [".len()..]);
    let plain = plain.strip_suffix(']').unwrap_or(plain).trim();
    if plain.is_empty() {
        NO_REASON.to_owned()
    } else if plain.chars().count() > 160 {
        format!("{}...", plain.chars().take(157).collect::<String>())
    } else {
        plain.to_owned()
    }
}

/// Android does not let CalmOS install apps. The phone let the APK go, so allowing it is not enough:
/// it has to be dropped again.
pub fn needs_redrop(message: &str) -> bool {
    let message = message.to_ascii_lowercase();
    message.contains("install unknown apps") || message.contains("doesn't let calmos install")
}

/// What an install waits on the person for, from the phone's message.
pub fn person_why(message: &str) -> &'static str {
    if needs_redrop(message) {
        "allow installs from CalmOS"
    } else if message.to_ascii_lowercase().contains("install screen") {
        "answer Android's question on the Install screen"
    } else {
        FINISH_THERE
    }
}

fn why<'a>(app: &'a DropApp, or: &'a str) -> &'a str {
    app.why.as_deref().filter(|why| !why.is_empty()).unwrap_or(or)
}

fn with_version(app: &DropApp) -> String {
    match &app.version {
        Some(version) => format!("{} {version}", app_name(app)),
        None => app_name(app).to_owned(),
    }
}

/// The note for one app once it is over; with `many` in the drop, a wait names its app.
fn app_line(app: &DropApp, many: bool) -> String {
    let name = app_name(app);
    match app.state {
        DropAppState::Installed => match &app.why {
            Some(why) => format!("Installed {}, but {why}", with_version(app)),
            None => format!("Installed {}", with_version(app)),
        },
        DropAppState::Person if many => format!("Waiting for you on the phone to install {name}: {}", why(app, FINISH_THERE)),
        DropAppState::Person => format!("Waiting for you on the phone: {}", why(app, FINISH_THERE)),
        DropAppState::Stopped if many => format!("Stopped waiting for {name}. The phone may still finish installing it"),
        DropAppState::Stopped => "Stopped waiting. The phone may still finish installing".to_owned(),
        DropAppState::Failed => format!("Couldn't install {name}: {}", why(app, NO_REASON)),
    }
}

/// Lines joined as sentences, with no doubled stop.
fn sentences(lines: &[String]) -> String {
    let mut all = String::new();
    for line in lines {
        if !all.is_empty() {
            all.push_str(if all.ends_with(['.', '!', '?']) { " " } else { ". " });
        }
        all.push_str(line);
    }
    all
}

/// The line said in the window once a send is over.
pub fn drop_result_line(result: &DropResult, phone: &str) -> String {
    if let Some(reason) = &result.reason {
        return reason.clone();
    }
    let apps = result.apps.as_deref().unwrap_or_default();
    let mut lines: Vec<_> = apps.iter().map(|app| app_line(app, apps.len() > 1)).collect();
    if apps.is_empty() || result.sent + result.failed + result.skipped > 0 {
        lines.push(copied_line(result, phone_name(phone)));
    }
    sentences(&lines)
}

/// The line for the plain files of a drop.
fn copied_line(result: &DropResult, name: &str) -> String {
    let DropResult { sent, failed, skipped, .. } = *result;
    let total = sent + failed;
    let partly = |why: &str| match sent {
        0 => format!("{why}. Nothing was copied."),
        _ => format!("{why}. Copied {sent} of {total} files to {name}"),
    };
    if result.cancelled == Some(true) {
        return partly("Stopped");
    }
    if result.lost == Some(true) {
        return partly("The phone went away");
    }
    let line = match (sent, failed) {
        (0, 0) if skipped > 0 => return "Folders cannot be sent, only files.".to_owned(),
        (0, 0) => return "Nothing to send.".to_owned(),
        (1, 0) => format!("Sent 1 file to {name}"),
        (_, 0) => format!("Sent {sent} files to {name}"),
        (0, 1) => "The file could not be sent".to_owned(),
        (0, _) => SEND_FAILED.to_owned(),
        _ => format!("Sent {sent} of {total} files to {name}"),
    };
    match skipped {
        0 => line,
        1 => format!("{line}. A folder was left out."),
        n => format!("{line}. {n} folders were left out."),
    }
}

/// How far along the whole drop is, 0 to 1, for the card's bar.
pub fn drop_share(p: &DropProgress) -> f64 {
    if p.size > 0 { (p.done as f64 / p.size as f64).min(1.0) } else { 1.0 }
}

/// The card's first line: the file going now, and its place when there are more.
pub fn sending_note(p: &DropProgress) -> String {
    let what = if p.install == Some(true) { format!("Installing {}…", app_stem(&p.name)) } else { format!("Copying {}", p.name) };
    if p.count == 1 { what } else { format!("{what} ({} of {})", p.index, p.count) }
}

/// The line under the bar: "45%, 12.4 MB of 27.6 MB".
pub fn sent_line(p: &DropProgress) -> String {
    if p.installing == Some(true) {
        return "Installing on the phone".to_owned();
    }
    format!("{}%, {} of {}", round(drop_share(p) * 100.0), size_text(p.done.min(p.size)), size_text(p.size))
}

/// "820 KB", "12.4 MB", "1.2 GB".
fn size_text(bytes: u64) -> String {
    const KB: f64 = 1024.0;
    match bytes as f64 {
        b if b >= KB * KB * KB => format!("{} GB", one_decimal(b / (KB * KB * KB))),
        b if b >= KB * KB => format!("{} MB", one_decimal(b / (KB * KB))),
        b => format!("{} KB", round(b / KB)),
    }
}

/// The banner on this computer once a drop is over.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DoneNotice {
    pub title: String,
    pub body: String,
}

/// The banner for a drop, `None` when nothing went or it was stopped by hand.
pub fn done_notice(result: &DropResult, phone: &str) -> Option<DoneNotice> {
    if result.reason.is_some() || result.cancelled == Some(true) {
        return None;
    }
    let name = phone_name(phone);
    let DropResult { sent, failed, .. } = *result;
    let apps = result.apps.as_deref().unwrap_or_default();
    let what = match (sent, failed) {
        (1, 0) => "The file is".to_owned(),
        (_, 0) => format!("All {sent} files are"),
        _ => "They are".to_owned(),
    };
    let copied = (sent > 0).then(|| format!("{what} in Downloads/CalmOS on the phone."));
    let (title, mut body) = match apps {
        [] if sent == 0 => return None,
        [] if failed == 0 => (format!("Copied to {name}"), vec![]),
        [] => (format!("Copied {sent} of {} files to {name}", sent + failed), vec![]),
        [app] => {
            let (title, body) = app_notice(app, name);
            (title, vec![body])
        }
        apps => {
            let count = apps.len();
            let title = match apps.iter().filter(|a| a.state == DropAppState::Installed).count() {
                n if n == count => format!("Installed {count} apps on {name}"),
                n => format!("Installed {n} of {count} apps on {name}"),
            };
            (title, apps.iter().filter_map(what_is_left).collect())
        }
    };
    body.extend(copied);
    if apps.is_empty() {
        body.extend(result.hint.clone());
    }
    Some(DoneNotice { title, body: sentences(&body) })
}

fn app_notice(app: &DropApp, phone: &str) -> (String, String) {
    let name = app_name(app);
    match app.state {
        DropAppState::Installed => {
            let body = match &app.why {
                Some(why) => format!("It's on {phone}, but {why}."),
                None => format!("It's on {phone} as a test app."),
            };
            (format!("Installed {}", with_version(app)), body)
        }
        DropAppState::Person => {
            (format!("Waiting for you on {phone}"), format!("{} on the phone to install {name}.", upper(why(app, FINISH_THERE))))
        }
        DropAppState::Stopped => (format!("Stopped waiting for {name}"), "The phone may still finish installing it.".to_owned()),
        DropAppState::Failed => (format!("Couldn't install {name}"), format!("{}.", upper(why(app, NO_REASON)))),
    }
}

/// One app's line in the banner of several, `None` when it is in with nothing left to do.
fn what_is_left(app: &DropApp) -> Option<String> {
    let what = match app.state {
        DropAppState::Installed => format!("installed, but {}", app.why.as_ref()?),
        DropAppState::Person => format!("waiting for you to {}", why(app, FINISH_THERE)),
        DropAppState::Stopped => "stopped waiting; the phone may still finish installing it".to_owned(),
        DropAppState::Failed => why(app, NO_REASON).to_owned(),
    };
    Some(format!("{}: {what}.", app_name(app)))
}

fn upper(text: &str) -> String {
    let mut chars = text.chars();
    chars.next().map(|first| first.to_uppercase().chain(chars).collect()).unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::LocalTime;
    use crate::window::shot_name;

    const MB: f64 = 1024.0 * 1024.0;

    fn result(sent: usize, failed: usize, skipped: usize) -> DropResult {
        DropResult { sent, failed, skipped, reason: None, cancelled: None, lost: None, apps: None, hint: None }
    }

    fn app(name: &str, state: DropAppState, label: Option<&str>, why: Option<&str>) -> DropApp {
        DropApp { name: name.into(), state, label: label.map(Into::into), version: None, why: why.map(Into::into) }
    }

    #[test]
    fn a_drag_says_where_files_go_or_why_not() {
        let title = |name, connected, files| match drop_verdict(Some(DropPhone { name, connected, files })) {
            DropVerdict::Send { title } => title,
            DropVerdict::Refuse { title, .. } => title.to_owned(),
        };
        assert_eq!(title("Pixel", true, true), "Drop to send to Pixel");
        assert_eq!(title("  ", true, true), "Drop to send to the phone");
        assert_eq!(title("Pixel", true, false), "Sending files is off");
        assert_eq!(title("Pixel", false, true), "Phone is not connected");
        assert!(matches!(drop_verdict(None), DropVerdict::Refuse { title: "Phone is not connected", .. }));
    }

    #[test]
    fn a_small_move_on_the_handle_is_still_a_click() {
        let mut drag = ScreenDrag::default();
        drag.press(0.0, 0.0);
        assert!(!drag.moved(2.0, 2.0, true));
        assert!(drag.released());
        drag.press(0.0, 0.0);
        assert!(drag.moved(3.0, 3.0, true));
        // The system's drag has it from here.
        assert!(!drag.moved(9.0, 9.0, true) && !drag.released());
        // A press whose release went unheard starts nothing later.
        drag.press(0.0, 0.0);
        assert!(!drag.moved(1.0, 1.0, false) && !drag.moved(50.0, 50.0, true));
    }

    #[test]
    fn the_windows_own_screenshot_never_goes_to_the_phone() {
        let shot = shot_name(LocalTime { year: 2026, month: 12, day: 12, hour: 9, minute: 5, second: 7 });
        let send = DropVerdict::Send { title: String::new() };
        let refuse = drop_verdict(None);
        let dropped = |out: bool, names: &[&str], verdict: &DropVerdict| {
            let mut drag = ScreenDrag { out, ..ScreenDrag::default() };
            drag.files_over(true);
            assert_eq!(drag.shows_overlay(), !out);
            let step = drag.dropped(names.iter().copied(), verdict);
            assert!(!drag.shows_overlay() && !drag.out);
            step
        };
        assert_eq!(dropped(true, &[&shot], &send), Dropped::OwnShot);
        assert_eq!(dropped(false, &[&shot], &send), Dropped::Send);
        assert_eq!(dropped(true, &[&shot, "notes.txt"], &send), Dropped::Send);
        assert_eq!(dropped(true, &["holiday.png"], &send), Dropped::Send);
        assert_eq!(dropped(false, &["a.txt"], &refuse), Dropped::Refused("Connect it to send files."));
    }

    #[test]
    fn the_line_once_files_went() {
        let stopped = |sent, failed| DropResult { cancelled: Some(true), ..result(sent, failed, 0) };
        let lost = |sent, failed| DropResult { lost: Some(true), ..result(sent, failed, 0) };
        for (result, line) in [
            (result(1, 0, 0), "Sent 1 file to Pixel"),
            (result(3, 0, 0), "Sent 3 files to Pixel"),
            (result(2, 1, 0), "Sent 2 of 3 files to Pixel"),
            (result(0, 1, 0), "The file could not be sent"),
            (result(0, 2, 0), "The files could not be sent"),
            (result(0, 0, 2), "Folders cannot be sent, only files."),
            (result(0, 0, 0), "Nothing to send."),
            (result(1, 0, 1), "Sent 1 file to Pixel. A folder was left out."),
            (result(1, 0, 2), "Sent 1 file to Pixel. 2 folders were left out."),
            (stopped(0, 2), "Stopped. Nothing was copied."),
            (stopped(1, 2), "Stopped. Copied 1 of 3 files to Pixel"),
            (lost(0, 1), "The phone went away. Nothing was copied."),
            (lost(2, 1), "The phone went away. Copied 2 of 3 files to Pixel"),
            (DropResult { reason: Some("The phone is not connected.".into()), ..result(0, 0, 0) }, "The phone is not connected."),
        ] {
            assert_eq!(drop_result_line(&result, "Pixel"), line);
        }
    }

    #[test]
    fn the_card_follows_the_whole_drop() {
        let p = |name: &str, index, count, done: f64, size: f64| DropProgress {
            name: name.into(),
            index,
            count,
            done: done as u64,
            size: size as u64,
            install: None,
            installing: None,
        };
        assert_eq!(sending_note(&p("b.pdf", 2, 3, 250.0, 400.0)), "Copying b.pdf (2 of 3)");
        assert_eq!(sending_note(&p("a.jpg", 1, 1, 0.0, 100.0)), "Copying a.jpg");
        assert_eq!(
            [(250.0, 400.0), (0.0, 0.0), (500.0, 400.0)].map(|(done, size)| drop_share(&p("b", 1, 1, done, size))),
            [0.625, 1.0, 1.0]
        );
        assert_eq!(sent_line(&p("x", 1, 2, 12.4 * MB, 27.6 * MB)), "45%, 12.4 MB of 27.6 MB");
        assert_eq!(size_text(820 * 1024), "820 KB");
        assert_eq!(size_text((1.25 * 1024.0 * MB) as u64), "1.3 GB");

        let install = DropProgress { install: Some(true), ..p("todo-debug.apk", 2, 3, 1024.0, 2048.0) };
        assert_eq!(sending_note(&install), "Installing todo-debug… (2 of 3)");
        assert_eq!(sent_line(&install), "50%, 1 KB of 2 KB");
        assert_eq!(sent_line(&DropProgress { installing: Some(true), ..install }), "Installing on the phone");
    }

    #[test]
    fn an_apk_is_told_by_its_name() {
        assert!(apk_name("app-release.APK") && !apk_name("notes.apks"));
        assert_eq!((app_stem("Todo.apk"), app_stem(".apk")), ("Todo", ".apk"));
    }

    #[test]
    fn androids_failures_in_plain_words() {
        for (message, words) in [
            (
                "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE: Package x signatures do not match]",
                "signed with a different key than the build on the phone",
            ),
            ("INSTALL_FAILED_OLDER_SDK: Requires newer sdk version #35 (current version is #30)", "needs a newer Android"),
            ("Failure [INSTALL_FAILED_NO_MATCHING_ABIS: Failed to extract, res=-113]", "no build for this phone's processor"),
            ("Failure [INSTALL_FAILED_VERSION_DOWNGRADE]", "older than the build on the phone"),
            ("INSTALL_FAILED_INSUFFICIENT_STORAGE", "the phone is out of space"),
            ("adb: failed:\n Failure [INSTALL_FAILED_DUPLICATE_PERMISSION: x] ", "INSTALL_FAILED_DUPLICATE_PERMISSION: x"),
            ("", "Android gave no reason"),
        ] {
            assert_eq!(install_why(message), words);
        }
        assert_eq!(install_why(&"é".repeat(200)).chars().count(), 160);
    }

    #[test]
    fn what_a_wait_asks_of_the_person() {
        let unknown =
            "Android doesn't let CalmOS install apps yet. On the phone: Settings > Apps > Install unknown apps > CalmOS > Allow, once";
        assert_eq!(person_why(unknown), "allow installs from CalmOS");
        assert_eq!(
            person_why("Android's Install screen for Todo waits on the phone with a question"),
            "answer Android's question on the Install screen"
        );
        assert_eq!(person_why(""), "finish the install there");
    }

    #[test]
    fn one_app_is_said_in_the_window_and_in_the_banner() {
        use DropAppState::{Failed, Installed, Person, Stopped};
        let versioned = DropApp { version: Some("1.4.2 (142)".into()), ..app("todo.apk", Installed, Some("Todo"), None) };
        for (app, line, title, body) in [
            (versioned, "Installed Todo 1.4.2 (142)", "Installed Todo 1.4.2 (142)", "It's on Pixel as a test app."),
            (
                app("todo.apk", Installed, None, Some("it is odd")),
                "Installed todo, but it is odd",
                "Installed todo",
                "It's on Pixel, but it is odd.",
            ),
            (
                app("todo.apk", Person, Some("Todo"), Some("allow installs from CalmOS")),
                "Waiting for you on the phone: allow installs from CalmOS",
                "Waiting for you on Pixel",
                "Allow installs from CalmOS on the phone to install Todo.",
            ),
            (
                app("old.apk", Failed, None, Some("the phone is out of space")),
                "Couldn't install old: the phone is out of space",
                "Couldn't install old",
                "The phone is out of space.",
            ),
            (
                app("old.apk", Stopped, None, None),
                "Stopped waiting. The phone may still finish installing",
                "Stopped waiting for old",
                "The phone may still finish installing it.",
            ),
        ] {
            let result = DropResult { apps: Some(vec![app]), ..result(0, 0, 0) };
            assert_eq!(drop_result_line(&result, "Pixel"), line);
            assert_eq!(done_notice(&result, "Pixel"), Some(DoneNotice { title: title.into(), body: body.into() }));
        }
    }

    #[test]
    fn several_apps_and_files_share_one_banner() {
        use DropAppState::{Failed, Installed, Person};
        let apps = vec![
            app("a.apk", Installed, Some("A"), None),
            app("b.apk", Failed, Some("B"), Some("needs a newer Android")),
            app("c.apk", Person, Some("C"), Some("allow installs from CalmOS")),
        ];
        let notice = done_notice(&DropResult { apps: Some(apps.clone()), ..result(0, 0, 0) }, "Pixel").unwrap();
        assert_eq!(notice.title, "Installed 1 of 3 apps on Pixel");
        assert_eq!(notice.body, "B: needs a newer Android. C: waiting for you to allow installs from CalmOS.");
        assert_eq!(app_line(&apps[2], true), "Waiting for you on the phone to install C: allow installs from CalmOS");

        let mixed = DropResult { apps: Some(vec![apps[0].clone()]), ..result(2, 0, 0) };
        assert_eq!(drop_result_line(&mixed, "Pixel"), "Installed A. Sent 2 files to Pixel");
        assert_eq!(
            done_notice(&mixed, "Pixel").unwrap().body,
            "It's on Pixel as a test app. All 2 files are in Downloads/CalmOS on the phone."
        );
        assert_eq!(done_notice(&DropResult { cancelled: Some(true), ..mixed }, "Pixel"), None);
    }

    #[test]
    fn a_banner_once_files_are_on_the_phone() {
        let notice = |result| done_notice(&result, "Pixel").map(|n| (n.title, n.body));
        let hinted = DropResult { hint: Some("Do this.".into()), ..result(1, 0, 0) };
        for (result, title, body) in [
            (result(1, 0, 0), "Copied to Pixel", "The file is in Downloads/CalmOS on the phone."),
            (hinted, "Copied to Pixel", "The file is in Downloads/CalmOS on the phone. Do this."),
            (result(3, 0, 0), "Copied to Pixel", "All 3 files are in Downloads/CalmOS on the phone."),
            (
                DropResult { lost: Some(true), ..result(2, 1, 0) },
                "Copied 2 of 3 files to Pixel",
                "They are in Downloads/CalmOS on the phone.",
            ),
        ] {
            assert_eq!(notice(result), Some((title.into(), body.into())));
        }
        assert_eq!(notice(result(0, 1, 0)), None);
        assert_eq!(notice(DropResult { cancelled: Some(true), ..result(1, 1, 0) }), None);
        assert_eq!(notice(DropResult { reason: Some("x".into()), ..result(0, 0, 0) }), None);
    }
}
