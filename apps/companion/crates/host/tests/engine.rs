//! The whole engine, from a window's actions to a phone on loopback and back.

mod desk;

use std::net::SocketAddr;
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicU8, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::testing::{Call, FakePhone};
use calm_host::ShellEvent;
use calm_host::shell::WindowChange;
use calm_logic_host::address::PHONE_PORT;
use calm_types::action::{Action, ByteSink, MediaSinks, Sent, WindowDo};
use calm_types::bridge::{BannerDo, HeldSend, HistoryQuery, PairStage};
use calm_types::protocol::SyncKind;
use calm_types::{PushEvent, Snapshot, WindowKind};
use serde_json::{Value, json};
use tempfile::TempDir;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader, DuplexStream};
use tokio::net::TcpListener;
use tokio::sync::mpsc;

use desk::{Copies, Desk, until};

const MAIN: WindowKind = WindowKind::Main;
const MIRROR: WindowKind = WindowKind::Mirror;

/// A phone with Pair a computer open, that lists `features`.
fn pixel(features: &[&str]) -> FakePhone {
    let phone = FakePhone::new("Pixel");
    phone.set_payload(json!({ "name": "Pixel", "platform": "android", "pairing": true, "pairingLeftMs": 60_000 }));
    phone.set_hello(json!({ "v": 1, "app": "1.0", "features": features }));
    phone
}

/// The way to a phone, which can be shut: it then answers nobody, as when it is away. A paired phone is always
/// dialed at the one port phones listen on, so each has a loopback address of its own.
struct Door {
    address: SocketAddr,
    open: Arc<AtomicBool>,
}

impl Door {
    async fn to(phone: &Arc<FakePhone>) -> Self {
        static MADE: AtomicU8 = AtomicU8::new(1);
        let [.., high, low] = std::process::id().to_be_bytes();
        let listener =
            TcpListener::bind(SocketAddr::from(([127, high, low, MADE.fetch_add(1, Ordering::Relaxed)], PHONE_PORT))).await.unwrap();
        let (address, open) = (listener.local_addr().unwrap(), Arc::new(AtomicBool::new(true)));
        let (phone, is_open) = (phone.clone(), open.clone());
        tokio::spawn(async move {
            while let Ok((socket, _)) = listener.accept().await {
                if is_open.load(Ordering::Relaxed) {
                    let phone = phone.clone();
                    tokio::spawn(async move { drop(phone.accept(socket).await) });
                }
            }
        });
        Self { address, open }
    }
}

async fn is_connected(desk: &Desk, connected: bool) {
    let what = if connected { "the connected phone" } else { "the phone going away" };
    desk.state(what, |snap| (snap.phones.first()?.connected == connected).then_some(())).await;
}

/// Pairs over a typed address, with the person saying yes on the phone.
async fn pair(desk: &Desk, phone: &FakePhone) {
    let address = phone.listen().await;
    pair_at(desk, phone, address).await;
}

async fn pair_at(desk: &Desk, phone: &FakePhone, address: SocketAddr) {
    let asked = desk.ask(MAIN, |reply| Action::Pair { candidate: format!("addr:{address}"), reply });
    let yes = async {
        assert_eq!(phone.next_connection().await["mode"], "pair");
        let code = desk.state("the code", |snap| {
            if let PairStage::Code { code, .. } = &snap.pairing.as_ref()?.stage { Some(code.clone()) } else { None }
        });
        assert_eq!(code.await, phone.peer().unwrap().pairing_code());
        phone.send("pair.ok", json!({ "phoneName": "Pixel" }));
    };
    assert!(tokio::join!(asked, yes).0, "paired");
    is_connected(desk, true).await;
}

fn telegram(text: &str) -> Value {
    json!({
        "key": "0|org.telegram.messenger|1", "pkg": "org.telegram.messenger", "appName": "Telegram", "title": "Riya",
        "text": text, "time": 1_760_000_000_000_i64, "canReply": true, "actions": [{ "id": "read", "title": "Mark as read" }],
    })
}

fn sms(body: &str) -> HeldSend {
    HeldSend::SmsSend { address: "+15550100".into(), body: body.into() }
}

#[tokio::test]
#[cfg_attr(target_os = "macos", ignore = "macOS has a single loopback address")]
async fn a_paired_phone_is_back_after_a_restart_with_what_was_kept() {
    let dir = TempDir::new().unwrap();
    let phone = Arc::new(pixel(&["sync"]));
    phone.on("sync.list", |asked| {
        let tasks = asked.str("kind") == Some("tasks");
        Ok(json!({ "items": if tasks { json!([{ "id": "t1", "title": "Water the plants", "date": "2026-01-02" }]) } else { json!([]) } }))
    });
    let desk = Desk::start(dir.path());
    desk.window(MAIN, WindowDo::Show).await;
    let door = Door::to(&phone).await;
    pair_at(&desk, &phone, door.address).await;
    let tasks = |snap: &Snapshot| Some(snap.phone.as_ref()?.sync.get(&SyncKind::Tasks)?.items.len()).filter(|count| *count == 1);
    desk.state("the phone's tasks", tasks).await;
    desk.act(MAIN, Action::KeepPref { key: "page".into(), value: Some("tasks".into()) });
    desk.quit().await;

    // The phone is out of reach at first: what it last said is there all the same.
    door.open.store(false, Ordering::Relaxed);
    phone.set_payload(json!({ "name": "Pixel", "platform": "android", "pairing": false }));
    let desk = Desk::start(dir.path());
    assert_eq!(desk.host.prefs().get("page").map(String::as_str), Some("tasks"));
    desk.state("the kept tasks", tasks).await;
    is_connected(&desk, false).await;
    door.open.store(true, Ordering::Relaxed);
    desk.act(MAIN, Action::TryNow);
    assert_eq!(phone.next_connection().await["mode"], "connect");
    desk.state("the phone, back", |snap| snap.phones.first()?.connected.then_some(())).await;
    until("the tray", || desk.shell.tooltip().filter(|tooltip| tooltip.contains("Pixel"))).await;

    let id = phone.id();
    desk.act(MAIN, Action::Unpair { phone_id: id.clone() });
    phone.next("unpair").await;
    desk.state("no phone", |snap| snap.phones.is_empty().then_some(())).await;
    desk.quit().await;
    for file in ["phones.json", "sync-cache.json", "bar.json"] {
        let text = std::fs::read_to_string(dir.path().join("profile").join(file)).unwrap_or_default();
        assert!(!text.contains(&id), "{file} still knows the phone");
    }
}

#[tokio::test]
async fn a_list_a_window_asks_for_as_a_phone_connects_is_asked_for_once() {
    let dir = TempDir::new().unwrap();
    let phone = pixel(&["apps", "chats", "sms"]);
    phone.on("chats.list", |_| Ok(json!({ "chats": [{ "id": "c1", "title": "Trip", "updated": 1 }] })));
    let desk = Desk::start(dir.path());
    pair(&desk, &phone).await;
    let ask = |t: &'static str| desk.ask(MAIN, move |reply| Action::Request { t, params: json!({}), tag: None, reply });
    assert!(ask("chats.list").await.is_ok());
    let bar = desk.ask(WindowKind::Bar, |reply| Action::BarData { reply }).await;
    assert_eq!(bar.chats.len(), 1, "the bar gets the window's answer");
    // The phone refuses this one, which leaves the bar without it.
    assert!(ask("apps.list").await.is_err());
    phone.next("chats.list").await;
    phone.next("apps.list").await;

    // The engine asks for what is left: the apps again, and the texts no window asked for, after where the chats would be.
    phone.next("apps.list").await;
    phone.next("sms.threads").await;
    assert_eq!(phone.waiting("chats.list"), 0, "asked for twice");
    desk.quit().await;
}

#[tokio::test]
async fn an_answer_that_comes_after_unpairing_is_not_kept() {
    let dir = TempDir::new().unwrap();
    let phone = pixel(&["sync", "sms"]);
    let asked: Arc<Mutex<Vec<Call>>> = Arc::default();
    for t in ["sync.list", "sms.threads"] {
        let asked = asked.clone();
        phone.on_call(t, move |call| asked.lock().unwrap().push(call));
    }
    let desk = Desk::start(dir.path());
    pair(&desk, &phone).await;
    // The engine asks for the lists by itself, and a window for the texts.
    let texts = desk.ask(MAIN, |reply| Action::Request { t: "sms.threads", params: json!({ "limit": 60 }), tag: None, reply });
    let unpaired = async {
        let both = || {
            let asked = asked.lock().unwrap();
            ["sync.list", "sms.threads"].iter().all(|t| asked.iter().any(|call| call.request.t == *t)).then_some(())
        };
        until("both to be asked for", both).await;
        desk.act(MAIN, Action::Unpair { phone_id: phone.id() });
        phone.next("unpair").await;
        for call in asked.lock().unwrap().drain(..) {
            let items = json!([{ "id": "t1", "title": "Water the plants", "date": "2026-01-02" }]);
            let threads = json!([{ "id": "1", "address": "+15550100", "snippet": "Water the plants", "date": 1, "unread": 0 }]);
            call.ok(json!({ "items": items, "threads": threads }));
        }
    };
    assert!(tokio::join!(texts, unpaired).0.is_ok(), "the window still gets its answer");
    // The lists' answers arrive too. Quitting writes whatever is kept by then.
    tokio::time::sleep(Duration::from_millis(100)).await;
    desk.quit().await;
    let mut folders = vec![dir.path().to_path_buf()];
    while let Some(folder) = folders.pop() {
        for entry in std::fs::read_dir(folder).unwrap().flatten() {
            if entry.path().is_dir() {
                folders.push(entry.path());
            } else {
                let text = String::from_utf8_lossy(&std::fs::read(entry.path()).unwrap()).into_owned();
                assert!(!text.contains("Water the plants"), "{:?} still has what the phone said", entry.path());
            }
        }
    }
}

#[tokio::test]
async fn a_window_with_the_phones_list_hears_it_is_the_same_while_it_is_kept() {
    let dir = TempDir::new().unwrap();
    let phone = pixel(&["sms", "same"]);
    phone.on("sms.threads", |_| Ok(json!({ "threads": [] })));
    let desk = Desk::start(dir.path());
    pair(&desk, &phone).await;
    let ask = async |params: Value| {
        let answer = desk.ask(MAIN, |reply| Action::Request { t: "sms.threads", params, tag: None, reply }).await.unwrap();
        // Keeping it waits a turn; this waits for that.
        desk.ask(MAIN, |reply| Action::CachedAnswers { reply }).await;
        answer
    };
    let whole = ask(json!({ "limit": 5 })).await;
    let again = json!({ "limit": 5, "have": whole["hash"] });
    assert_eq!(ask(again.clone()).await, json!({ "same": true }));
    desk.ask(MAIN, |reply| Action::CacheClear { reply }).await;
    assert_eq!(ask(again.clone()).await, whole, "whole, to be kept again");
    assert_eq!(ask(again).await, json!({ "same": true }));
}

#[tokio::test]
async fn a_session_that_ends_has_everything_on_disk_and_may_go_on() {
    let dir = TempDir::new().unwrap();
    let phone = pixel(&["sync"]);
    phone.on("sync.list", |asked| {
        let tasks = asked.str("kind") == Some("tasks");
        Ok(json!({ "items": if tasks { json!([{ "id": "t1", "title": "Water the plants" }]) } else { json!([]) } }))
    });
    let desk = Desk::start(dir.path());
    pair(&desk, &phone).await;
    let tasks = |snap: &Snapshot| (snap.phone.as_ref()?.sync.get(&SyncKind::Tasks)?.items.len() == 1).then_some(());
    desk.state("the phone's tasks", tasks).await;
    let host = desk.host.clone();
    tokio::task::spawn_blocking(move || host.save(Duration::from_secs(3))).await.unwrap();
    let kept = std::fs::read_to_string(dir.path().join("profile/sync-cache.json")).unwrap_or_default();
    assert!(kept.contains("Water the plants"), "{kept}");
    // Called off: CalmOS runs on.
    is_connected(&desk, true).await;
    desk.quit().await;
}

#[tokio::test]
async fn what_is_told_before_the_engine_is_there_waits_for_it() {
    let dir = TempDir::new().unwrap();
    let old = dir.path().join("profile/secrets.json");
    std::fs::create_dir_all(old.parent().unwrap()).unwrap();
    std::fs::write(&old, "{}").unwrap();
    let desk = Desk::told_early(dir.path(), vec![ShellEvent::Files(vec![dir.path().join("gone.txt")])]);
    until("the word on the file", || desk.shell.noted("A file was not found")).await;
    assert!(!desk.told_window(MAIN, WindowDo::Show), "started only to send");
    // The tray and what follows the first window come without one too. Windows never had the old file.
    assert!(desk.shell.tooltip().is_some() && (cfg!(windows) || !old.exists()));
    desk.host.tell(ShellEvent::Started { args: Vec::new(), folder: dir.path().into() });
    desk.window(MAIN, WindowDo::Show).await;
    desk.quit().await;

    // A quit that came early ends the start.
    let desk = Desk::told_early(dir.path(), vec![ShellEvent::Quit]);
    let host = desk.host.clone();
    tokio::task::spawn_blocking(move || host.join()).await.unwrap();
    assert!(!desk.told_window(MAIN, WindowDo::Show));
}

#[tokio::test]
async fn a_phone_with_pairing_closed_is_waited_for_until_someone_cancels() {
    let dir = TempDir::new().unwrap();
    let phone = pixel(&[]);
    phone.set_payload(json!({ "name": "Pixel", "platform": "android", "pairing": false }));
    let address = phone.listen().await;
    let desk = Desk::start(dir.path());
    desk.ask(MAIN, |reply| Action::Pair { candidate: format!("addr:{address}"), reply }).await;
    let waiting = |snap: &Snapshot| match &snap.pairing.as_ref()?.stage {
        PairStage::Failed { waiting: Some(true), .. } => Some(()),
        _ => None,
    };
    desk.state("the wait", waiting).await;
    // Dialed again by itself, and the page is open now.
    phone.set_payload(json!({ "name": "Pixel", "platform": "android", "pairing": true, "pairingLeftMs": 60_000 }));
    desk.state("the code", |snap| matches!(snap.pairing.as_ref()?.stage, PairStage::Code { .. }).then_some(())).await;
    desk.act(MAIN, Action::PairCancel);
    desk.state("no pairing", |snap| snap.pairing.is_none().then_some(())).await;
    until("the hang up", || phone.peer().is_none().then_some(())).await;
    desk.quit().await;
}

#[tokio::test]
async fn a_notification_shows_once_and_its_reply_goes_to_the_phone() {
    let dir = TempDir::new().unwrap();
    let phone = pixel(&["notifications"]);
    phone.on("notif.list", |_| Ok(json!({ "items": [] })));
    phone.on("notif.reply", |_| Ok(json!({})));
    let desk = Desk::start(dir.path());
    pair(&desk, &phone).await;
    phone.next("notif.list").await;

    let banner =
        |push: &PushEvent| if let PushEvent::Banner(banner) = push { Some(banner.clone()).filter(|it| it.phone.is_some()) } else { None };
    phone.send("notif.posted", telegram("Are you there?"));
    let shown = desk.pushed(WindowKind::Banner, "the banner", banner).await;
    assert_eq!((shown.title.as_str(), shown.body.as_str()), ("Riya", "Are you there?"));
    // Posted again as it was, it is not news.
    phone.send("notif.posted", telegram("Are you there?"));
    phone.send("notif.posted", telegram("Hello?"));
    let next = desk.pushed(WindowKind::Banner, "the next banner", banner).await;
    assert_eq!(next.body, "Hello?");

    let what = BannerDo::Reply("On my way".into());
    assert!(desk.ask(WindowKind::Banner, |reply| Action::Banner { id: next.id.clone(), what, reply }).await);
    let reply = phone.next("notif.reply").await;
    assert_eq!((reply.str("key"), reply.str("text")), (Some("0|org.telegram.messenger|1"), Some("On my way")));

    phone.send("notif.removed", json!({ "key": "0|org.telegram.messenger|1" }));
    desk.pushed(WindowKind::Banner, "the banner's end", |push| matches!(push, PushEvent::BannerGone(id) if *id == next.id).then_some(()))
        .await;
    desk.state("an empty list", |snap| snap.phone.as_ref()?.notifications.is_empty().then_some(())).await;
    desk.quit().await;
    // Both are remembered, so neither shows again after a restart.
    let kept: Value = serde_json::from_slice(&std::fs::read(dir.path().join("profile/seen-notifications.json")).unwrap()).unwrap();
    assert_eq!(kept["ids"].as_array().map(Vec::len), Some(2), "{kept}");
}

#[tokio::test]
async fn where_no_window_can_place_itself_the_system_shows_notifications() {
    let dir = TempDir::new().unwrap();
    let phone = pixel(&["notifications", "otp"]);
    let desk = Desk::with(dir.path(), false);
    pair(&desk, &phone).await;
    phone.send("notif.posted", telegram("Are you there?"));
    let key = "0|org.telegram.messenger|1";
    let note = until("the notification", || desk.shell.note(key)).await;
    assert_eq!((note.note.title.as_str(), note.note.reply.is_some()), ("Riya", cfg!(target_os = "macos")));
    phone.send("notif.removed", json!({ "key": key }));
    until("its end", || desk.shell.took_back(key).then_some(())).await;
    // A one-time code is ready to paste.
    phone.send("otp", json!({ "code": "482913", "appName": "Bank", "time": 0 }));
    until("the code", || (desk.shell.clipboard() == "482913").then_some(())).await;
    desk.quit().await;
}

#[tokio::test]
#[cfg_attr(target_os = "macos", ignore = "macOS has a single loopback address")]
async fn a_text_goes_now_or_once_when_the_phone_is_back() {
    let dir = TempDir::new().unwrap();
    let phone = Arc::new(pixel(&["sms"]));
    phone.on("sms.send", |_| Ok(json!({})));
    let door = Door::to(&phone).await;
    let desk = Desk::start(dir.path());
    pair_at(&desk, &phone, door.address).await;
    let sent = desk.ask(MAIN, |reply| Action::ReplySend { send: sms("Now"), reply }).await;
    assert_eq!(sent.unwrap(), Sent::Now);
    let text = phone.next("sms.send").await;
    assert_eq!((text.str("address"), text.str("body")), (Some("+15550100"), Some("Now")));

    door.open.store(false, Ordering::Relaxed);
    phone.hang_up();
    is_connected(&desk, false).await;
    let sent = desk.ask(MAIN, |reply| Action::ReplySend { send: sms("Later"), reply }).await;
    assert_eq!(sent.unwrap(), Sent::Held);
    desk.state("the text that waits", |snap| (snap.held.len() == 1).then_some(())).await;

    door.open.store(true, Ordering::Relaxed);
    desk.act(MAIN, Action::TryNow);
    assert_eq!(phone.next("sms.send").await.str("body"), Some("Later"));
    let told = |push: &PushEvent| {
        if let PushEvent::HeldSent { held, phone_name } = push { Some((held.send.clone(), phone_name.clone())) } else { None }
    };
    assert_eq!(desk.pushed(MAIN, "word that it went", told).await, (sms("Later"), "Pixel".to_owned()));
    desk.state("nothing waiting", |snap| snap.held.is_empty().then_some(())).await;
    assert_eq!(phone.waiting("sms.send"), 0);
    desk.quit().await;
}

/// What the phone's encoder writes into a share it just began or took back.
fn share(call: &Call) -> DuplexStream {
    let stream = call.peer.alloc_stream();
    call.ok(json!({ "stream": stream, "width": 1080, "height": 2400, "codec": "h264", "control": true }));
    let (encoder, picture) = tokio::io::duplex(1 << 16);
    tokio::spawn(call.peer.send_stream(stream, picture, |_| {}));
    encoder
}

#[tokio::test]
#[cfg_attr(target_os = "macos", ignore = "macOS has a single loopback address")]
async fn the_phone_screen_plays_and_is_taken_back_after_a_drop() {
    let dir = TempDir::new().unwrap();
    let phone = Arc::new(pixel(&["screen", "screenResume", "control"]));
    let (began, mut encoders) = mpsc::unbounded_channel();
    for t in ["screen.start", "screen.resume"] {
        let began = began.clone();
        phone.on_call(t, move |call| drop(began.send(share(&call))));
    }
    phone.on("control.tap", |_| Ok(json!({})));
    let door = Door::to(&phone).await;
    let desk = Desk::start(dir.path());
    pair_at(&desk, &phone, door.address).await;

    desk.act(MAIN, Action::OpenMirror);
    desk.window(MIRROR, WindowDo::Show).await;
    let seen = Arc::new(Mutex::new(Vec::new()));
    let plays = |bytes: &'static [u8]| until("the picture", || seen.lock().unwrap().ends_with(bytes).then_some(()));
    let into = seen.clone();
    let video: ByteSink = Arc::new(move |bytes: &[u8]| into.lock().unwrap().extend_from_slice(bytes));
    desk.act(MIRROR, Action::MediaSinks(MediaSinks { video: Some(video), audio: None }));
    let ask = |t, params| desk.ask(MIRROR, move |reply| Action::Request { t, params, tag: None, reply });
    let started = ask("screen.start", json!({ "maxSize": 1280 })).await.unwrap();
    let mut encoder = encoders.recv().await.unwrap();
    encoder.write_all(b"first frame").await.unwrap();
    plays(b"first frame").await;
    desk.state("a live share", |snap| (snap.mirror.live && snap.mirror.control).then_some(())).await;

    // Only the window that shows the screen touches it.
    let tap = json!({ "x": 0.5, "y": 0.5 });
    assert!(ask("control.tap", tap.clone()).await.is_ok());
    let main = desk.ask(MAIN, |reply| Action::Request { t: "control.tap", params: tap, tag: None, reply }).await;
    assert_eq!(main.unwrap_err().code, "denied");

    phone.hang_up();
    desk.pushed(MIRROR, "the reconnecting", |push| matches!(push, PushEvent::MirrorReconnecting).then_some(())).await;
    assert_eq!(phone.next("screen.resume").await.fields["stream"], started["stream"]);
    let mut encoder = encoders.recv().await.unwrap();
    desk.pushed(MIRROR, "the share, back", |push| matches!(push, PushEvent::MirrorResumed(_)).then_some(())).await;
    encoder.write_all(b"next frame").await.unwrap();
    plays(b"next frame").await;
    assert!(desk.take(MIRROR, |push| matches!(push, PushEvent::VideoStop).then_some(())).is_none(), "it never ended");

    desk.host.tell(ShellEvent::Window(MIRROR, WindowChange::CloseAsked));
    phone.next("screen.stop").await;
    desk.window(MIRROR, WindowDo::Close).await;
    desk.state("no share", |snap| (!snap.mirror.open && !snap.mirror.live).then_some(())).await;
    desk.quit().await;
}

#[tokio::test]
async fn the_clipboard_goes_both_ways_and_never_back() {
    tokio::join!(goes_both_ways(Copies::Told), goes_both_ways(Copies::Counted), goes_both_ways(Copies::Unsaid));
}

fn share_clipboard(desk: &Desk, on: bool) {
    desk.act(MAIN, Action::SetSettings { patch: [("clipboardSync".to_owned(), json!(on))].into() });
}

async fn goes_both_ways(copies: Copies) {
    let dir = TempDir::new().unwrap();
    let phone = pixel(&["clipboard"]);
    let desk = Desk::copying(dir.path(), copies);
    pair(&desk, &phone).await;
    share_clipboard(&desk, true);
    phone.send("clip.set", json!({ "text": "from the phone" }));
    until("the phone's copy", || (desk.shell.clipboard() == "from the phone").then_some(())).await;
    // The watch looks once a second at most, and takes what it first finds as the starting point.
    tokio::time::sleep(Duration::from_millis(2500)).await;
    assert_eq!(phone.waiting("clip.set"), 0);
    desk.shell.copy("from here");
    assert_eq!(phone.next("clip.set").await.str("text"), Some("from here"));
    desk.quit().await;
}

#[tokio::test]
async fn the_clipboard_is_read_only_while_shared_and_after_a_copy() {
    tokio::join!(reads_only_copies(Copies::Told), reads_only_copies(Copies::Counted));
}

async fn reads_only_copies(copies: Copies) {
    let dir = TempDir::new().unwrap();
    let phone = pixel(&["clipboard"]);
    let desk = Desk::copying(dir.path(), copies);
    share_clipboard(&desk, true);
    let read = |times: usize| {
        let shell = desk.shell.clone();
        async move { until("a read", || (shell.reads() == times).then_some(())).await }
    };
    // Longer than the second between two looks.
    let a_while = || tokio::time::sleep(Duration::from_millis(1500));

    desk.shell.copy("before the phone");
    a_while().await;
    assert_eq!(desk.shell.reads(), 0, "no phone to send it to");

    pair(&desk, &phone).await;
    read(1).await;
    a_while().await;
    assert_eq!(desk.shell.reads(), 1, "nothing was copied since");

    share_clipboard(&desk, false);
    desk.state("sharing off", |snap| (!snap.settings.clipboard_sync).then_some(())).await;
    until("the end of the watch", || (!desk.shell.listened_to()).then_some(())).await;
    desk.shell.copy("while it was off");
    a_while().await;
    assert_eq!(desk.shell.reads(), 1, "sharing is off");

    share_clipboard(&desk, true);
    read(2).await;
    a_while().await;
    assert_eq!((desk.shell.reads(), phone.waiting("clip.set")), (2, 0), "only the starting point");

    desk.shell.copy("after");
    assert_eq!(phone.next("clip.set").await.str("text"), Some("after"));
    assert_eq!(desk.shell.reads(), 3);
    desk.shell.copy_late("a moment later");
    assert_eq!(phone.next("clip.set").await.str("text"), Some("a moment later"));
    desk.quit().await;
}

#[tokio::test]
async fn a_call_rings_in_its_window_and_a_file_lands_in_the_save_folder() {
    let dir = TempDir::new().unwrap();
    std::fs::create_dir(dir.path().join("downloads")).unwrap();
    let phone = pixel(&["calls", "files"]);
    phone.on("call.decline", |_| Ok(json!({})));
    let desk = Desk::start(dir.path());
    pair(&desk, &phone).await;
    phone.send("call.state", json!({ "state": "ringing", "number": "+15550100", "name": "Riya" }));
    desk.window(WindowKind::Call, WindowDo::ShowInactive).await;
    let caller = desk.state("the call among the last ones", |snap| snap.phone.as_ref()?.recent_calls.first()?.name.clone()).await;
    assert_eq!(caller, "Riya");
    let params = json!({});
    assert!(desk.ask(WindowKind::Call, |reply| Action::Request { t: "call.decline", params, tag: None, reply }).await.is_ok());
    phone.send("call.state", json!({ "state": "idle" }));
    desk.window(WindowKind::Call, WindowDo::Hide).await;

    phone.send_file("file.offer", json!({ "name": "trip.txt", "size": 5, "mime": "text/plain" }), b"hello".to_vec());
    let saved = |push: &PushEvent| {
        if let PushEvent::Banner(banner) = push { Some(banner.title.clone()).filter(|title| title == "Saved trip.txt") } else { None }
    };
    desk.pushed(WindowKind::Banner, "word of the file", saved).await;
    let folder = desk.state("the save folder", |snap| Some(snap.save_to.path.clone())).await;
    assert!(std::path::Path::new(&folder).starts_with(dir.path().join("downloads")));
    assert_eq!(std::fs::read(std::path::Path::new(&folder).join("trip.txt")).unwrap(), b"hello");
    desk.quit().await;
}

#[tokio::test]
async fn what_came_in_is_found_in_the_history_and_the_bar_but_not_in_diagnostics() {
    let dir = TempDir::new().unwrap();
    let phone = pixel(&["notifications", "contacts"]);
    let riya = json!({ "id": "1", "name": "Riya", "numbers": ["+15550100"], "starred": false });
    phone.on("contacts.list", move |_| Ok(json!({ "contacts": [riya], "rev": "1" })));
    let desk = Desk::start(dir.path());
    pair(&desk, &phone).await;
    phone.send("notif.posted", telegram("The train leaves at nine"));
    let banner = |push: &PushEvent| matches!(push, PushEvent::Banner(banner) if banner.title == "Riya").then_some(());
    desk.pushed(WindowKind::Banner, "the banner", banner).await;

    let query = HistoryQuery { text: "train".into(), pkg: None, phone_id: None, offset: None, limit: None };
    let page = desk.ask(MAIN, |reply| Action::HistorySearch { query, reply }).await;
    assert_eq!((page.total, page.items[0].text.as_str()), (1, "The train leaves at nine"));

    desk.act(MAIN, Action::OpenBar);
    desk.window(WindowKind::Bar, WindowDo::Show).await;
    let contacts =
        |push: &PushEvent| if let PushEvent::BarData(bar) = push { Some(bar.contacts.len()).filter(|count| *count == 1) } else { None };
    let bar = desk.ask(WindowKind::Bar, |reply| Action::BarData { reply }).await;
    if bar.contacts.is_empty() {
        desk.pushed(WindowKind::Bar, "the contacts", contacts).await;
    }
    assert_eq!((bar.notifications, bar.replies.len(), bar.phone.as_ref().unwrap().connected), (1, 1, true));

    desk.act(MAIN, Action::CopyDiagnostics);
    let text = until("the diagnostics", || Some(desk.shell.clipboard()).filter(|text| text.contains("9.9.9"))).await;
    for private in ["train", "Riya", "15550100"] {
        assert!(!text.contains(private), "{private} in {text}");
    }
    desk.quit().await;
}

#[tokio::test]
async fn a_hidden_bar_gets_news_as_it_opens_and_forgets_a_phone_at_once() {
    let dir = TempDir::new().unwrap();
    let phone = pixel(&["device"]);
    let desk = Desk::start(dir.path());
    pair(&desk, &phone).await;
    desk.act(MAIN, Action::OpenBar);
    desk.window(WindowKind::Bar, WindowDo::Show).await;
    desk.act(MAIN, Action::HideBar);
    desk.window(WindowKind::Bar, WindowDo::Hide).await;

    phone.send("device.status", json!({ "battery": 41, "charging": false, "ringer": "normal", "dnd": false }));
    desk.state("the battery", |snap| (snap.phone.as_ref()?.device.as_ref()?.battery == Some(41)).then_some(())).await;
    // Longer than an open bar waits for a burst of changes to end.
    tokio::time::sleep(Duration::from_millis(400)).await;
    let battery = |push: &PushEvent| {
        if let PushEvent::BarData(bar) = push { bar.device.as_ref()?.battery.filter(|battery| *battery == 41) } else { None }
    };
    assert!(desk.take(WindowKind::Bar, battery).is_none(), "the hidden bar was told");
    desk.act(MAIN, Action::OpenBar);
    desk.window(WindowKind::Bar, WindowDo::Show).await;
    assert!(desk.take(WindowKind::Bar, battery).is_some(), "the bar shows before it is told");

    desk.act(MAIN, Action::HideBar);
    desk.window(WindowKind::Bar, WindowDo::Hide).await;
    desk.act(MAIN, Action::Unpair { phone_id: phone.id() });
    let no_phone = |push: &PushEvent| matches!(push, PushEvent::BarData(bar) if bar.phone.is_none()).then_some(());
    desk.pushed(WindowKind::Bar, "the bar without the phone", no_phone).await;
    desk.quit().await;
}

#[tokio::test]
async fn an_electron_profile_opens_as_it_is() {
    let dir = TempDir::new().unwrap();
    let profile = dir.path().join("profile");
    std::fs::create_dir(&profile).unwrap();
    let phones = r#"{
 "phones": [
  {
   "id": "aa11",
   "publicKey": "00ff",
   "name": "Nord 6",
   "platform": "android",
   "pairedAt": 1760000000000,
   "lastSeen": 1760000000001,
   "lastPath": "tailscale",
   "addresses": [
    "127.0.0.1"
   ],
   "tailscaleName": "nord-6.example.ts.net"
  }
 ]
}"#;
    let sync = r#"{"aa11":{"notes":{"items":[{"id":"n1","text":"Milk"}],"at":1760000000000}}}"#;
    let calls = r#"{"aa11":[{"number":"+15550100","name":"Riya","time":1760000000000}]}"#;
    let settings = r#"{"clipboardSync":false,"bannerMuted":{"a.b":"Loud"},"fromALaterVersion":0.5}"#;
    for (name, text) in [("phones.json", phones), ("sync-cache.json", sync), ("calls.json", calls), ("settings.json", settings)] {
        std::fs::write(profile.join(name), text).unwrap();
    }
    let desk = Desk::start(dir.path());
    let phone = desk.state("the phone", |snap| snap.phone.clone()).await;
    assert_eq!((phone.name.as_str(), phone.connected), ("Nord 6", false));
    assert_eq!((phone.sync[&SyncKind::Notes].items.len(), phone.recent_calls[0].name.as_deref()), (1, Some("Riya")));
    let (synced, muted) = desk.state("the settings", |snap| Some((snap.settings.clipboard_sync, snap.settings.banner_muted.clone()))).await;
    assert_eq!((synced, muted["a.b"].as_str()), (false, "Loud"));
    desk.quit().await;
    let kept = |name| std::fs::read_to_string(profile.join(name)).unwrap();
    assert_eq!((kept("phones.json").as_str(), kept("calls.json").as_str()), (phones, calls));
    assert!(kept("settings.json").contains("fromALaterVersion"));
}

/// Needs bun on the PATH and `bun install` done in apps/desktop. From apps/companion:
/// `cargo test -p calm-host --test engine -- --ignored --nocapture`
#[tokio::test]
#[ignore = "starts the TypeScript fake phone with bun"]
async fn works_with_the_typescript_fake_phone() {
    let dir = TempDir::new().unwrap();
    let port = std::net::TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
    let script = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../../desktop/scripts/fake-phone.ts");
    let mut bun = tokio::process::Command::new("bun")
        .arg(script.canonicalize().unwrap())
        // Only on loopback, and not advertised on the network.
        .args(["--port", &port.to_string(), "--name", "Fake Pixel", "--host", "127.0.0.1"])
        .arg("--dir")
        .arg(dir.path().join("phone"))
        .arg("--storage")
        .arg(dir.path().join("storage"))
        .env("TMPDIR", dir.path())
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .kill_on_drop(true)
        .spawn()
        .unwrap();
    let mut lines = BufReader::new(bun.stdout.take().unwrap()).lines();
    tokio::spawn(async move {
        while let Ok(Some(line)) = lines.next_line().await {
            println!("  phone: {line}");
        }
    });
    for _ in 0..300 {
        if tokio::net::TcpStream::connect(("127.0.0.1", port)).await.is_ok() {
            break;
        }
        tokio::time::sleep(Duration::from_millis(100)).await;
    }

    let desk = Desk::start(dir.path());
    desk.ask(MAIN, |reply| Action::Pair { candidate: format!("addr:127.0.0.1:{port}"), reply }).await;
    is_connected(&desk, true).await;
    let (notes, tasks) = desk
        .state("its lists", |snap| {
            let phone = snap.phone.as_ref()?;
            let count = |kind| phone.sync.get(&kind).map(|list| list.items.len()).filter(|count| *count > 0);
            phone.device.as_ref()?;
            phone.notifications.first()?;
            Some((count(SyncKind::Notes)?, count(SyncKind::Tasks)?))
        })
        .await;
    println!("{notes} notes, {tasks} tasks");

    let sent = desk.ask(MAIN, |reply| Action::ReplySend { send: sms("Hello from the engine"), reply }).await;
    assert_eq!(sent.unwrap(), Sent::Now);
    bun.stdin.as_mut().unwrap().write_all(b"whatsapp Leaving now\n").await.unwrap();
    let banner = |push: &PushEvent| {
        if let PushEvent::Banner(banner) = push { Some(banner.clone()).filter(|it| it.body == "Leaving now") } else { None }
    };
    let banner = desk.pushed(WindowKind::Banner, "the banner", banner).await;
    let what = BannerDo::Reply("See you".into());
    assert!(desk.ask(WindowKind::Banner, |reply| Action::Banner { id: banner.id.clone(), what, reply }).await);

    desk.act(MAIN, Action::OpenMirror);
    let seen = Arc::new(Mutex::new(0));
    let into = seen.clone();
    let video: ByteSink = Arc::new(move |bytes: &[u8]| *into.lock().unwrap() += bytes.len());
    desk.act(MIRROR, Action::MediaSinks(MediaSinks { video: Some(video), audio: None }));
    let params = json!({ "maxSize": 1280 });
    let screen = desk.ask(MIRROR, |reply| Action::Request { t: "screen.start", params, tag: None, reply }).await.unwrap();
    until("the picture", || (*seen.lock().unwrap() > 10_000).then_some(())).await;
    println!("{}x{} {}, {} bytes", screen["width"], screen["height"], screen["codec"], seen.lock().unwrap());
    desk.quit().await;
    bun.kill().await.unwrap();
}
