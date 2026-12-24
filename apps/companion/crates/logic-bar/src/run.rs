//! What each [`BarAction`] does in the host, and how it says it went.

use std::future::Future;
use std::path::{Path, PathBuf};

use calm_logic::phoneerrors::phone_error_words;
use calm_types::action::Answer;
use calm_types::bar::{BarAction, BarOutcome};
use calm_types::bridge::{PushEvent, Refused, UsageFeature, View};
use calm_types::protocol::*;
use calm_types::requests::*;
use serde_json::{Map, Value, json};

use crate::clock::{MAX_IN_MINUTES, MAX_LABEL, MAX_SECONDS};

/// The phone the bar acts on.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct RunPhone {
    pub id: String,
    pub name: String,
    pub connected: bool,
    /// It lists `screen`, so its screen can come up here.
    pub screen: bool,
}

/// What the bar's actions run on. Most are the same helpers the tray and the global shortcuts call,
/// so all three share one code path.
pub trait BarHost {
    fn phone(&self) -> Option<RunPhone>;
    /// The notifications that phone shows now.
    fn notifications(&self) -> Vec<Notif>;
    /// One request to that phone, as a window's request goes (usage stats, kept answers).
    fn request<R: Request>(&self, request: R) -> impl Future<Output = Answer<R::Answer>>;
    /// A request the windows may not send themselves (launcher.*), straight to the phone.
    fn direct<R: Request>(&self, request: R) -> impl Future<Output = Answer<R::Answer>>;
    /// Find my phone started or stopped: [`BarMirror::set_ringing`](crate::mirror::BarMirror::set_ringing).
    fn ringing(&self, on: bool);
    fn dnd_on(&self) -> bool;
    fn toggle_dnd(&self) -> impl Future<Output = ()>;
    fn set_ringer(&self, mode: Ringer) -> impl Future<Output = ()>;
    /// A photo or scan taken on the phone and saved here; why not, in words, otherwise.
    fn camera_shot(&self, mode: ShotMode) -> impl Future<Output = Result<(), String>>;
    fn show_mirror(&self);
    /// Opens the main window on `view` and hands it `then`.
    fn show_main(&self, view: View, then: Option<PushEvent>);
    fn send_clipboard(&self) -> impl Future<Output = ()>;
    /// macOS: the files selected in Finder, in order; empty when none or not allowed.
    fn finder_selection(&self) -> impl Future<Output = Vec<PathBuf>>;
    fn send_paths(&self, paths: Vec<PathBuf>);
    fn copy_code(&self);
    /// Saves the photo to the save folder and puts it on the clipboard; false when it didn't arrive.
    fn save_photo(&self, photo: Photo) -> impl Future<Output = bool>;
    fn read_clipboard(&self) -> impl Future<Output = String>;
    fn send_link(&self, url: &str);
    fn copy(&self, text: &str);
    /// Opens a notification the phone shows now on the phone; false when it can't.
    fn open_notif(&self, phone_id: &str, key: &str) -> impl Future<Output = bool>;
    fn used(&self, what: UsageFeature);
    /// A call placed from the bar, for Calls' recent list.
    fn dialed(&self, number: &str, name: Option<&str>);
    /// A phone file into the save folder (as the Files page saves it); its path here, or None when it didn't arrive.
    fn download_phone_file(&self, entry: &PhoneEntry) -> impl Future<Output = Option<PathBuf>>;
    /// Opens a file that came from the phone, or shows it in its folder: `reveal`, or a kind that could run code.
    fn open_file(&self, path: &Path, reveal: bool) -> impl Future<Output = ()>;
}

/// An action read from disk, with only the values it may have; None for anything else.
pub fn clean_bar_action(raw: &Value) -> Option<BarAction> {
    serde_json::from_value(raw.clone()).ok().and_then(allowed)
}

/// The action with its texts trimmed and what doesn't fit its limits left out; None when it can't run.
pub fn allowed(action: BarAction) -> Option<BarAction> {
    use BarAction::*;
    let fits = |text: &str, max: usize| text.chars().count() <= max;
    let within = |text: Option<String>, max: usize| text.filter(|t| !t.is_empty() && fits(t, max));
    let words = |text: Option<String>, max: usize| within(text, max).map(|t| t.trim().to_owned()).filter(|t| !t.is_empty());
    let a_number = |text: &str| fits(text, 60) && text.contains(|c: char| c.is_ascii_digit());
    // "0000-00-00" and "00:00".
    let shaped = |text: &str, like: &str| {
        text.len() == like.len() && text.bytes().zip(like.bytes()).all(|(b, l)| if l == b'0' { b.is_ascii_digit() } else { b == l })
    };
    let good = match &action {
        DeepStart { minutes, .. } => matches!(minutes, 25 | 50 | 90),
        Volume { step } => step.abs() == 1,
        App { pkg, .. } => !pkg.is_empty() && fits(pkg, 300),
        Profile { id } => fits(id, 200),
        Habit { id } => fits(id, 300),
        Notif { phone_id, pkg, title, search, .. } => fits(phone_id, 300) && fits(pkg, 300) && fits(title, 2000) && fits(search, 200),
        Task { text, date, .. } => fits(text, 500) && !text.trim().is_empty() && shaped(date, "0000-00-00"),
        Spend { amount, .. } => *amount > 0.0 && *amount < 1e12,
        Copy { text } => fits(text, 100_000),
        Clock { set: ClockSet::Timer { seconds, .. } } => (1..=MAX_SECONDS).contains(seconds),
        Clock { set: ClockSet::Alarm { in_minutes: Some(minutes), .. } } => (1..=MAX_IN_MINUTES).contains(minutes),
        Clock { set: ClockSet::Alarm { hour, minute, .. } } => hour.is_some_and(|h| h < 24) && minute.is_some_and(|m| m < 60),
        Dial { number, .. } => a_number(number),
        PhoneFile { entry, .. } => {
            entry.path.starts_with('/') && fits(&entry.path, 4096) && !entry.name.is_empty() && fits(&entry.name, 1000)
        }
        Sms { address, body, .. } => a_number(address) && fits(body, 5000) && !body.trim().is_empty(),
        Reply { key, text, to } => !key.is_empty() && fits(key, 1000) && fits(text, 5000) && !text.trim().is_empty() && fits(to, 300),
        Thread { thread_id, address, .. } => !thread_id.is_empty() && fits(thread_id, 100) && fits(address, 300),
        _ => true,
    };
    if !good {
        return None;
    }
    Some(match action {
        DeepStart { minutes, goal } => DeepStart { minutes, goal: words(goal, 200) },
        App { pkg, shortcut_id, mirror } => App { pkg, shortcut_id: within(shortcut_id, 300), mirror },
        Chat { chat_id } => Chat { chat_id: within(chat_id, 300) },
        Notif { phone_id, pkg, title, time, search, .. } => Notif { phone_id, pkg, title, time, search, here: None },
        Task { text, date, time } => Task { text: text.trim().to_owned(), date, time: time.filter(|t| shaped(t, "00:00")) },
        Spend { amount, note } => Spend { amount, note: words(note, 200) },
        Clock { set: ClockSet::Timer { seconds, label } } => Clock { set: ClockSet::Timer { seconds, label: words(label, MAX_LABEL) } },
        Clock { set: ClockSet::Alarm { hour, minute, in_minutes, label } } => {
            let (hour, minute) = if in_minutes.is_some() { (None, None) } else { (hour, minute) };
            Clock { set: ClockSet::Alarm { hour, minute, in_minutes, label: words(label, MAX_LABEL) } }
        }
        Dial { number, name } => Dial { number: number.trim().to_owned(), name: within(name, 200) },
        Sms { address, body, name } => Sms { address: address.trim().to_owned(), body, name: within(name, 200) },
        Thread { thread_id, address, name } => Thread { thread_id, address, name: within(name, 300) },
        System { command, mirror } => System { command, mirror: mirror.filter(|m| *m) },
        other => other,
    })
}

/// It worked, and the bar hides.
const DONE: BarOutcome = BarOutcome { ok: true, msg: None, stay: None };

/// It worked, and the bar stays to say so.
fn told(msg: impl Into<String>) -> BarOutcome {
    BarOutcome { ok: true, msg: Some(msg.into()), stay: Some(true) }
}

fn fail(msg: impl Into<String>) -> BarOutcome {
    BarOutcome { ok: false, msg: Some(msg.into()), stay: Some(true) }
}

/// The phone's own line, or `words` when it gave none.
fn refused(why: Refused, words: &str) -> BarOutcome {
    fail(if why.msg.is_empty() { words.to_owned() } else { why.msg })
}

fn said<T>(answer: Answer<T>, words: &str) -> BarOutcome {
    answer.map_or_else(|why| refused(why, words), |_| DONE)
}

/// Runs one row's action. The bar hides once it succeeded; a failure says why and keeps it open.
pub async fn run_bar_action(action: BarAction, host: &impl BarHost) -> BarOutcome {
    use BarAction::*;
    // Things this computer does on its own, phone or not.
    match &action {
        View { view } => host.show_main(*view, None),
        Copy { text } => host.copy(text),
        CopyCode => host.copy_code(),
        List { kind } => host.show_main(calm_types::View::Lists, Some(PushEvent::ListShow(*kind))),
        Chat { chat_id } => host.show_main(calm_types::View::Chats, Some(PushEvent::ChatOpen(chat_id.clone()))),
        Notif { phone_id, pkg, title, time, search, .. } => {
            if !open_live_notif(phone_id, pkg, title, *time, host).await {
                host.show_main(calm_types::View::Notifications, Some(PushEvent::HistoryShow(search.clone())));
            }
        }
        Thread { thread_id, address, name } => {
            let compose = PushEvent::Compose { address: address.clone(), name: name.clone(), thread_id: Some(thread_id.clone()) };
            host.show_main(calm_types::View::Messages, Some(compose));
        }
        // With the phone away, this computer still keeps its own Do not disturb, as the tray does.
        Dnd { on } => {
            if host.dnd_on() != *on {
                host.toggle_dnd().await;
            }
        }
        _ => return run_on_phone(action, host).await,
    }
    DONE
}

async fn run_on_phone(action: BarAction, host: &impl BarHost) -> BarOutcome {
    use BarAction::*;
    let Some(phone) = host.phone() else { return fail("Pair a phone first") };
    if !phone.connected {
        return fail(format!("{} is away. Try again once it is back.", phone.name));
    }
    match action {
        Ring { on } => {
            let answer = host.request(FindRing { on }).await;
            if answer.is_ok() {
                host.ringing(on);
            }
            said(answer, "Your phone did not ring")
        }
        Ringer { mode } => {
            host.set_ringer(mode).await;
            DONE
        }
        DeepStart { minutes, goal } => {
            host.used(UsageFeature::DeepStart);
            said(host.request(calm_types::requests::DeepStart { goal, minutes }).await, "Deep mode did not start")
        }
        DeepEnd => said(host.request(calm_types::requests::DeepEnd {}).await, "Deep mode did not end"),
        Camera { mode } => host.camera_shot(mode).await.map_or_else(fail, |()| DONE),
        Volume { step } => said(host.request(DeviceVolume { step: Some(step), level: None }).await, "The volume did not change"),
        Media { action } => said(host.request(MediaControl { action }).await, "The phone did not respond"),
        Profile { id } => said(host.request(ProfileSet { profile_id: id }).await, "The profile did not change"),
        App { pkg, shortcut_id, mirror } => {
            let outcome = said(host.request(AppOpen { pkg, shortcut_id }).await, "The app did not open");
            show_screen(outcome, mirror && phone.screen, host)
        }
        Launcher { screen } => {
            let screen = match screen {
                LauncherScreen::Notifications => LauncherTarget::Notifications,
                LauncherScreen::Apps => LauncherTarget::Apps,
                LauncherScreen::Search => LauncherTarget::Search,
                LauncherScreen::Tasks => LauncherTarget::Tasks,
                LauncherScreen::Settings => LauncherTarget::Settings,
            };
            let outcome = said(host.direct(LauncherOpen { screen }).await, "The page did not open");
            show_screen(outcome, phone.screen, host)
        }
        Mirror => show_screen(DONE, true, host),
        SendClipboard => {
            host.send_clipboard().await;
            DONE
        }
        SendFinder => {
            let paths = host.finder_selection().await;
            if paths.is_empty() {
                return fail("Nothing is selected in Finder");
            }
            host.send_paths(paths);
            DONE
        }
        LastPhoto => match host.request(PhotosRecent { limit: Some(5), before: None }).await {
            Err(why) => refused(why, "The phone did not respond"),
            Ok(recent) => match recent.photos.into_iter().find(|p| p.kind.as_deref() != Some("video")) {
                None => fail("No photos on the phone"),
                Some(photo) => {
                    if host.save_photo(photo).await {
                        DONE
                    } else {
                        fail("The photo did not arrive")
                    }
                }
            },
        },
        ClipLink => {
            let text = host.read_clipboard().await;
            let url = text.trim();
            if !is_link(url) {
                return fail("The clipboard has no link");
            }
            host.send_link(url);
            DONE
        }
        Task { text, date, time } => {
            let item = [("text", Some(text)), ("date", Some(date)), ("time", time)];
            let item = item.into_iter().filter_map(|(key, value)| Some((key.to_owned(), Value::String(value?)))).collect();
            said(host.request(SyncUpsert { kind: SyncKind::Tasks, item }).await, "The task was not added")
        }
        Spend { amount, note } => {
            // Whole amounts go without a decimal point, as the phone gets them from the Electron app.
            let amount = if amount.fract() == 0.0 { json!(amount as i64) } else { json!(amount) };
            let mut item = Map::from_iter([("amount".to_owned(), amount)]);
            item.extend(note.map(|note| ("note".to_owned(), Value::String(note))));
            said(host.request(SyncUpsert { kind: SyncKind::Spends, item }).await, "The spend was not saved")
        }
        Habit { id } => {
            let item = Map::from_iter([("id".to_owned(), Value::String(id)), ("doneToday".to_owned(), Value::Bool(true))]);
            said(host.request(SyncUpsert { kind: SyncKind::Habits, item }).await, "The habit was not marked")
        }
        AnswerCall => said(host.request(CallAnswer {}).await, "The call was not answered"),
        DeclineCall => said(host.request(CallDecline {}).await, "The call was not declined"),
        System { command, mirror } => run_system(command, mirror == Some(true) && phone.screen, host).await,
        Clock { set } => said(host.request(set).await, "The phone's Clock app did not take it"),
        Dial { number, name } => {
            let answer = host.request(CallDial { number: number.clone() }).await;
            if answer.is_ok() {
                host.dialed(&number, name.as_deref());
            }
            said(answer, "The call did not start")
        }
        // One Enter sends it; the bar stays to say so, or why not, in the phone's words made plain.
        Sms { address, body, name } => match host.request(SmsSend { address: address.clone(), body }).await {
            Ok(_) => told(format!("Sent to {}", name.filter(|n| !n.is_empty()).unwrap_or(address))),
            Err(why) => fail(phone_error_words(&why.code, &why.msg, Some(SmsSend::T), &phone.name).text),
        },
        Reply { key, text, to } => match host.request(NotifReply { key, text }).await {
            Ok(_) => told(format!("Replied to {to}")),
            Err(why) => fail(phone_error_words(&why.code, &why.msg, Some(NotifReply::T), &phone.name).text),
        },
        PhoneFile { entry, reveal } => {
            let Some(path) = host.download_phone_file(&entry).await else { return fail(format!("{} did not arrive", entry.name)) };
            host.open_file(&path, reveal).await;
            DONE
        }
        // Done above, phone or not.
        View { .. } | Copy { .. } | CopyCode | List { .. } | Chat { .. } | Notif { .. } | Thread { .. } | Dnd { .. } => {
            fail("That does not work here")
        }
    }
}

fn show_screen(outcome: BarOutcome, show: bool, host: &impl BarHost) -> BarOutcome {
    if outcome.ok && show {
        host.show_mirror();
    }
    outcome
}

fn is_link(text: &str) -> bool {
    let scheme = |scheme: &str| text.get(..scheme.len()).is_some_and(|s| s.eq_ignore_ascii_case(scheme)) && text.len() > scheme.len();
    (scheme("http://") || scheme("https://")) && !text.contains(char::is_whitespace)
}

/// One of the phone's own commands. A screenshot keeps the bar open to say it is on its way to the
/// clipboard (or why not); a panel brings up the phone screen beside it, as an app does. A refusal
/// (no Accessibility, the phone locked) comes back as the phone's own line.
async fn run_system(command: SystemCommand, mirror: bool, host: &impl BarHost) -> BarOutcome {
    use SystemCommand::*;
    let done = match host.request(SystemRun { command }).await {
        Ok(done) => done,
        Err(why) => return refused(why, "The phone did not do it"),
    };
    if command == Screenshot {
        return told(match (done.to_clipboard, done.message.as_str()) {
            (Some(true), _) => "Screenshot taken. It comes to the clipboard in a moment.",
            (_, "") => "Screenshot taken. It stays on the phone.",
            (_, message) => message,
        });
    }
    // The ones that show something on the phone's screen.
    let shown = matches!(command, Notifications | QuickSettings | Recents | WifiPanel | BluetoothPanel | InternetPanel | VolumePanel);
    show_screen(DONE, mirror && shown, host)
}

/// Opens the notification on the phone while the phone still shows it. The same app and title: a
/// conversation's newest message, not the one that was found, may be the notification now.
async fn open_live_notif(phone_id: &str, pkg: &str, title: &str, time: i64, host: &impl BarHost) -> bool {
    if !host.phone().is_some_and(|phone| phone.connected && phone.id == phone_id) {
        return false;
    }
    let mut same: Vec<_> = host.notifications().into_iter().filter(|n| n.pkg == pkg && n.title == title).collect();
    let at = same.iter().position(|n| (n.time - time).abs() < 1000).unwrap_or(0);
    if same.is_empty() { false } else { host.open_notif(phone_id, &same.swap_remove(at).key).await }
}

#[cfg(test)]
mod tests;
