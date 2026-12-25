use std::cell::RefCell;
use std::future::{Future, ready};
use std::path::{Path, PathBuf};
use std::pin::pin;
use std::task::{Context, Poll, Waker};

use serde_json::{Value, json};

use super::*;

/// A host that writes down what was asked of it and answers at once.
struct Fake {
    phone: Option<RunPhone>,
    notifications: Vec<Notif>,
    /// Answers every request with this refusal.
    refuse: Option<Refused>,
    /// What `system.run` answers.
    system: Value,
    clipboard: &'static str,
    finder: Vec<PathBuf>,
    arrives: bool,
    calls: RefCell<Vec<String>>,
}

impl Default for Fake {
    fn default() -> Self {
        Self {
            phone: Some(RunPhone { id: "p1".into(), name: "Nord".into(), connected: true, screen: true }),
            notifications: vec![],
            refuse: None,
            system: json!({ "command": "lock", "message": "Done" }),
            clipboard: " https://example.org/a ",
            finder: vec!["/Users/me/a.pdf".into()],
            arrives: true,
            calls: RefCell::default(),
        }
    }
}

impl Fake {
    fn away() -> Self {
        let mut fake = Self::default();
        fake.phone.as_mut().unwrap().connected = false;
        fake
    }

    fn refusing(code: &str, msg: &str) -> Self {
        Self { refuse: Some(Refused { code: code.into(), msg: msg.into() }), ..Self::default() }
    }

    fn note(&self, call: impl Into<String>) {
        self.calls.borrow_mut().push(call.into());
    }

    fn answer<R: Request>(&self, how: &str, request: &R) -> Answer<R::Answer> {
        if let Some(why) = &self.refuse {
            return Err(why.clone());
        }
        self.note(format!("{how} {} {}", R::T, serde_json::to_string(request).unwrap()));
        let photo = |id: &str, kind| json!({ "id": id, "kind": kind, "name": id, "time": 1, "width": 1, "height": 1, "size": 1 });
        let data = match R::T {
            "photos.recent" => json!({ "photos": [photo("v", "video"), photo("ph", "image")] }),
            "system.run" => self.system.clone(),
            "device.volume" => json!({ "level": 1, "min": 0, "max": 2 }),
            "clock.set" => json!({ "handedOff": true, "kind": "timer", "message": "" }),
            "sync.upsert" => json!({ "item": { "id": "1" } }),
            _ => json!({}),
        };
        Ok(serde_json::from_value(data).unwrap())
    }

    /// The outcome of `action`, and what it asked of the host.
    fn run(&self, action: BarAction) -> (BarOutcome, Vec<String>) {
        let mut running = pin!(run_bar_action(action, self));
        let Poll::Ready(outcome) = running.as_mut().poll(&mut Context::from_waker(Waker::noop())) else { panic!("nothing here waits") };
        (outcome, self.calls.take())
    }
}

impl BarHost for Fake {
    fn phone(&self) -> Option<RunPhone> {
        self.phone.clone()
    }
    fn notifications(&self) -> Vec<Notif> {
        self.notifications.clone()
    }
    fn request<R: Request>(&self, request: R) -> impl Future<Output = Answer<R::Answer>> {
        ready(self.answer("request", &request))
    }
    fn direct<R: Request>(&self, request: R) -> impl Future<Output = Answer<R::Answer>> {
        ready(self.answer("direct", &request))
    }
    fn ringing(&self, on: bool) {
        self.note(format!("ringing {on}"));
    }
    fn dnd_on(&self) -> bool {
        false
    }
    fn toggle_dnd(&self) -> impl Future<Output = ()> {
        self.note("toggle_dnd");
        ready(())
    }
    fn set_ringer(&self, mode: Ringer) -> impl Future<Output = ()> {
        self.note(format!("ringer {mode}"));
        ready(())
    }
    fn camera_shot(&self, mode: ShotMode) -> impl Future<Output = Result<(), String>> {
        self.note(format!("camera {mode}"));
        ready(Ok(()))
    }
    fn show_mirror(&self) {
        self.note("mirror");
    }
    fn show_main(&self, view: View, then: Option<PushEvent>) {
        self.note(format!("main {view} {then:?}"));
    }
    fn send_clipboard(&self) -> impl Future<Output = ()> {
        self.note("send_clipboard");
        ready(())
    }
    fn finder_selection(&self) -> impl Future<Output = Vec<PathBuf>> {
        ready(self.finder.clone())
    }
    fn send_paths(&self, paths: Vec<PathBuf>) {
        self.note(format!("send {paths:?}"));
    }
    fn copy_code(&self) {
        self.note("copy_code");
    }
    fn save_photo(&self, photo: Photo) -> impl Future<Output = bool> {
        self.note(format!("save_photo {}", photo.id));
        ready(self.arrives)
    }
    fn read_clipboard(&self) -> impl Future<Output = String> {
        ready(self.clipboard.to_owned())
    }
    fn send_link(&self, url: &str) {
        self.note(format!("link {url}"));
    }
    fn copy(&self, text: &str) {
        self.note(format!("copy {text}"));
    }
    fn open_notif(&self, phone_id: &str, key: &str) -> impl Future<Output = bool> {
        self.note(format!("open_notif {phone_id} {key}"));
        ready(true)
    }
    fn used(&self, what: UsageFeature) {
        self.note(format!("used {what}"));
    }
    fn dialed(&self, number: &str, name: Option<&str>) {
        self.note(format!("dialed {number} {name:?}"));
    }
    fn download_phone_file(&self, entry: &PhoneEntry) -> impl Future<Output = Option<PathBuf>> {
        self.note(format!("download {}", entry.path));
        ready(self.arrives.then(|| Path::new("/Users/me/Downloads").join(&entry.name)))
    }
    fn open_file(&self, path: &Path, reveal: bool) -> impl Future<Output = ()> {
        self.note(format!("open {} {reveal}", path.display()));
        ready(())
    }
}

fn action(raw: Value) -> BarAction {
    clean_bar_action(&raw).unwrap_or_else(|| panic!("{raw}"))
}

#[test]
fn good_actions_pass_cleaned() {
    let entry = json!({ "name": "a.pdf", "path": "/storage/emulated/0/a.pdf", "dir": false, "size": 10, "modified": 5 });
    for (raw, clean) in [
        (
            json!({ "do": "deepStart", "minutes": 25, "goal": "  write  ", "extra": 1 }),
            json!({ "do": "deepStart", "minutes": 25, "goal": "write" }),
        ),
        (json!({ "do": "app", "pkg": "com.x", "mirror": true }), json!({ "do": "app", "pkg": "com.x", "mirror": true })),
        (json!({ "do": "launcher", "screen": "apps" }), json!({ "do": "launcher", "screen": "apps" })),
        (
            json!({ "do": "task", "text": " milk", "date": "2026-12-13", "time": "09:00" }),
            json!({ "do": "task", "text": "milk", "date": "2026-12-13", "time": "09:00" }),
        ),
        (json!({ "do": "system", "command": "lock", "mirror": false }), json!({ "do": "system", "command": "lock" })),
        (
            json!({ "do": "system", "command": "wifi_panel", "mirror": true }),
            json!({ "do": "system", "command": "wifi_panel", "mirror": true }),
        ),
        (
            json!({ "do": "clock", "set": { "kind": "alarm", "hour": 7, "minute": 5, "label": " gym " } }),
            json!({ "do": "clock", "set": { "kind": "alarm", "hour": 7, "minute": 5, "label": "gym" } }),
        ),
        (
            json!({ "do": "clock", "set": { "kind": "alarm", "inMinutes": 45 } }),
            json!({ "do": "clock", "set": { "kind": "alarm", "inMinutes": 45 } }),
        ),
        (
            json!({ "do": "dial", "number": " +91 98450 12345 ", "name": "Mom" }),
            json!({ "do": "dial", "number": "+91 98450 12345", "name": "Mom" }),
        ),
        (json!({ "do": "phoneFile", "entry": entry, "reveal": true }), json!({ "do": "phoneFile", "entry": entry, "reveal": true })),
        (json!({ "do": "thread", "threadId": "7", "address": "1" }), json!({ "do": "thread", "threadId": "7", "address": "1" })),
    ] {
        assert_eq!(serde_json::to_value(clean_bar_action(&raw)).unwrap(), clean);
    }
}

#[test]
fn anything_else_does_not() {
    let entry = |path: &str, size: i64| json!({ "do": "phoneFile", "reveal": false, "entry": { "name": "a.pdf", "path": path, "dir": false, "size": size, "modified": 5 } });
    for raw in [
        json!(null),
        json!("ring"),
        json!({ "do": "nope" }),
        json!({ "do": "deepStart", "minutes": 30 }),
        json!({ "do": "ringer", "mode": "loud" }),
        json!({ "do": "view", "view": "evil" }),
        json!({ "do": "spend", "amount": -5 }),
        json!({ "do": "task", "text": "x", "date": "tomorrow" }),
        json!({ "do": "app", "pkg": "", "mirror": false }),
        json!({ "do": "system", "command": "reboot" }),
        json!({ "do": "clock", "set": { "kind": "alarm", "hour": 24, "minute": 0 } }),
        json!({ "do": "clock", "set": { "kind": "alarm", "hour": 7.5, "minute": 0 } }),
        json!({ "do": "clock", "set": { "kind": "alarm", "inMinutes": 2000 } }),
        json!({ "do": "clock", "set": { "kind": "timer", "seconds": 0 } }),
        json!({ "do": "clock", "set": { "kind": "stopwatch" } }),
        json!({ "do": "dial", "number": "mom" }),
        entry("relative/a.pdf", 10),
        entry("/a.pdf", -1),
        json!({ "do": "sms", "address": "nobody", "body": "hi" }),
        json!({ "do": "sms", "address": "123", "body": "   " }),
        json!({ "do": "reply", "key": "", "text": "ok", "to": "Aabha" }),
    ] {
        assert_eq!(clean_bar_action(&raw), None, "{raw}");
    }
}

/// What each action asks of the host, in order.
#[test]
fn actions_that_work_hide_the_bar() {
    let app = |shortcut: Option<&str>, mirror| BarAction::App { pkg: "com.x".into(), shortcut_id: shortcut.map(str::to_owned), mirror };
    for (action, calls) in [
        (app(None, true), vec![r#"request app.open {"pkg":"com.x"}"#, "mirror"]),
        (app(Some("s1"), false), vec![r#"request app.open {"pkg":"com.x","shortcutId":"s1"}"#]),
        // Straight to the phone, not through the window rules.
        (action(json!({ "do": "launcher", "screen": "apps" })), vec![r#"direct launcher.open {"screen":"apps"}"#, "mirror"]),
        (BarAction::Ring { on: true }, vec![r#"request find.ring {"on":true}"#, "ringing true"]),
        (BarAction::LastPhoto, vec![r#"request photos.recent {"limit":5}"#, "save_photo ph"]),
        (BarAction::ClipLink, vec!["link https://example.org/a"]),
        (BarAction::SendFinder, vec![r#"send ["/Users/me/a.pdf"]"#]),
        (
            BarAction::Task { text: "milk".into(), date: "2026-12-13".into(), time: None },
            vec![r#"request sync.upsert {"kind":"tasks","item":{"text":"milk","date":"2026-12-13"}}"#],
        ),
        (
            BarAction::Spend { amount: 250.0, note: Some("lunch".into()) },
            vec![r#"request sync.upsert {"kind":"spends","item":{"amount":250,"note":"lunch"}}"#],
        ),
        (BarAction::Habit { id: "h1".into() }, vec![r#"request sync.upsert {"kind":"habits","item":{"id":"h1","doneToday":true}}"#]),
        (BarAction::List { kind: SyncKind::Notes }, vec!["main lists Some(ListShow(Notes))"]),
        (BarAction::Chat { chat_id: None }, vec!["main chats Some(ChatOpen(None))"]),
        (
            BarAction::Thread { thread_id: "7".into(), address: "+1 555".into(), name: Some("Sam".into()) },
            vec![r#"main messages Some(Compose { address: "+1 555", name: Some("Sam"), thread_id: Some("7") })"#],
        ),
        (
            BarAction::Clock { set: ClockSet::Timer { seconds: 600, label: Some("pasta".into()) } },
            vec![r#"request clock.set {"kind":"timer","seconds":600,"label":"pasta"}"#],
        ),
        (
            BarAction::Dial { number: "222".into(), name: Some("Mom".into()) },
            vec![r#"request call.dial {"number":"222"}"#, r#"dialed 222 Some("Mom")"#],
        ),
        (
            action(json!({ "do": "system", "command": "wifi_panel", "mirror": true })),
            vec![r#"request system.run {"command":"wifi_panel"}"#, "mirror"],
        ),
        (action(json!({ "do": "system", "command": "lock", "mirror": true })), vec![r#"request system.run {"command":"lock"}"#]),
        (
            action(
                json!({ "do": "phoneFile", "reveal": false, "entry": { "name": "a.pdf", "path": "/s/a.pdf", "dir": false, "size": 1, "modified": 5 } }),
            ),
            vec![
                "download /s/a.pdf",
                if cfg!(windows) { r"open /Users/me/Downloads\a.pdf false" } else { "open /Users/me/Downloads/a.pdf false" },
            ],
        ),
    ] {
        let (outcome, asked) = Fake::default().run(action.clone());
        assert_eq!((outcome, asked), (DONE, calls.into_iter().map(str::to_owned).collect()), "{action:?}");
    }
}

#[test]
fn computer_rows_work_while_the_phone_is_away() {
    for (action, call) in [
        (BarAction::View { view: View::Settings }, "main settings None"),
        (BarAction::Copy { text: "441".into() }, "copy 441"),
        (BarAction::CopyCode, "copy_code"),
        (BarAction::Dnd { on: true }, "toggle_dnd"),
    ] {
        assert_eq!(Fake::away().run(action), (DONE, vec![call.to_owned()]));
    }
}

#[test]
fn what_went_wrong_keeps_the_bar_open() {
    let entry = json!({ "do": "phoneFile", "reveal": true, "entry": { "name": "a.pdf", "path": "/s/a.pdf", "dir": false, "size": 1, "modified": 5 } });
    let accessibility = "Turn on CalmOS in Settings > Accessibility to lock the phone from here.";
    let sms = || BarAction::Sms { address: "1".into(), body: "x".into(), name: Some("Ankit".into()) };
    for (fake, action, words) in [
        (Fake::away(), BarAction::Camera { mode: ShotMode::Photo }, "Nord is away. Try again once it is back."),
        (Fake { phone: None, ..Fake::default() }, BarAction::Mirror, "Pair a phone first"),
        (Fake::refusing("failed", "No camera"), BarAction::Volume { step: 1 }, "No camera"),
        (Fake::refusing("failed", ""), BarAction::Volume { step: 1 }, "The volume did not change"),
        (Fake::refusing("denied", "Calls are off"), BarAction::Dial { number: "222".into(), name: None }, "Calls are off"),
        (Fake::refusing("denied", accessibility), action(json!({ "do": "system", "command": "lock" })), accessibility),
        (Fake { clipboard: "hello there", ..Fake::default() }, BarAction::ClipLink, "The clipboard has no link"),
        (Fake { finder: vec![], ..Fake::default() }, BarAction::SendFinder, "Nothing is selected in Finder"),
        (Fake { arrives: false, ..Fake::default() }, action(entry), "a.pdf did not arrive"),
        (Fake { arrives: false, ..Fake::default() }, BarAction::LastPhoto, "The photo did not arrive"),
        (
            Fake::refusing("denied", "Turned off for this computer in Settings > Computers on the phone"),
            sms(),
            "Turn on Text messages for this computer in CalmOS on the phone",
        ),
    ] {
        assert_eq!(fake.run(action).0, fail(words));
    }
}

#[test]
fn texts_replies_and_screenshots_stay_to_say_how_they_went() {
    let text = BarAction::Sms { address: "+91 98450 55555".into(), body: "on my way".into(), name: Some("Ankit".into()) };
    let sent = r#"request sms.send {"address":"+91 98450 55555","body":"on my way"}"#;
    assert_eq!(Fake::default().run(text), (told("Sent to Ankit"), vec![sent.to_owned()]));
    let reply = BarAction::Reply { key: "k1".into(), text: "ok".into(), to: "Aabha".into() };
    assert_eq!(Fake::default().run(reply), (told("Replied to Aabha"), vec![r#"request notif.reply {"key":"k1","text":"ok"}"#.to_owned()]));
    for (to_clipboard, words) in
        [(true, "Screenshot taken. It comes to the clipboard in a moment."), (false, "Saved on the phone. Photo access is off.")]
    {
        let system = json!({ "command": "screenshot", "message": "Saved on the phone. Photo access is off.", "toClipboard": to_clipboard });
        let shot = BarAction::System { command: SystemCommand::Screenshot, mirror: None };
        assert_eq!(Fake { system, ..Fake::default() }.run(shot).0, told(words));
    }
}

#[test]
fn a_notification_opens_on_the_phone_while_it_shows_it_else_in_history() {
    let notif = |key: &str, time: i64| -> Notif {
        serde_json::from_value(json!({ "key": key, "pkg": "com.chat", "appName": "Chat", "title": "Sam", "text": "hi", "time": time }))
            .unwrap()
    };
    let open = || BarAction::Notif {
        phone_id: "p1".into(),
        pkg: "com.chat".into(),
        title: "Sam".into(),
        time: 1000,
        search: "sam".into(),
        here: None,
    };
    let shown = Fake { notifications: vec![notif("old", 50_000), notif("k", 1500)], ..Fake::default() };
    assert_eq!(shown.run(open()), (DONE, vec!["open_notif p1 k".to_owned()]));
    let history = vec![r#"main notifications Some(HistoryShow("sam"))"#.to_owned()];
    assert_eq!(Fake::away().run(open()), (DONE, history.clone()));
    assert_eq!(Fake::default().run(open()), (DONE, history));
}
