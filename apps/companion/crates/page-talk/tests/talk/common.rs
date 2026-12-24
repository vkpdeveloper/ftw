use std::sync::{Arc, Mutex};

use calm_page_talk::{CHATS, MESSAGES, NOTIFICATIONS, install};
use calm_types::action::Sent;
use calm_types::bridge::{HistoryApp, HistoryItem, HistoryPage, HistoryStats, Refused};
use calm_types::protocol::SmsMessage;
use calm_types::requests::{Messages, SmsMessages};
use calm_types::{Action, Millis, WindowKind};
use calm_ui::shell::PageSpec;
use calm_ui::testing::{FakeHost, Live, Stage};
use rune::{ClipboardContent, Key, KeyEvent, Mods};
use serde_json::json;

fn stage(page: PageSpec) -> Stage {
    let rest = calm_page_talk::PAGES.into_iter().chain([calm_page_setup::PAGE]).filter(move |spec| spec.view != page.view);
    Stage::pages([page].into_iter().chain(rest)).with(install).with(calm_page_setup::install)
}

pub fn messages() -> Stage {
    stage(MESSAGES)
}

pub fn notifications() -> Stage {
    stage(NOTIFICATIONS)
}

pub fn chats() -> Stage {
    stage(CHATS)
}

pub fn text(id: &str, body: &str, time: Millis, out: bool) -> SmsMessage {
    let text = json!({ "id": id, "threadId": "t1", "address": "+919800000001", "body": body, "time": time, "out": out });
    serde_json::from_value(text).unwrap()
}

/// The phone holds `count` texts with Mom, `n0` the oldest, and gives them the way it does: the newest of the ones
/// before the moment asked for.
pub fn long_thread(stage: &Stage, count: i64) {
    let start = stage.now - count * 60_000;
    stage.host.answer::<SmsMessages>(move |ask| {
        let before = ask.before.unwrap_or(Millis::MAX);
        let all = (0..count).map(|i| text(&format!("n{i}"), &format!("Text number {i}"), start + i * 60_000, i % 3 == 0));
        let mut texts: Vec<_> = all.filter(|text| text.time < before).collect();
        let skip = texts.len().saturating_sub(ask.limit.unwrap_or(80) as usize);
        texts.drain(..skip);
        texts.reverse();
        Ok(Messages { messages: texts })
    });
}

pub fn kept(id: &str, app: (&str, &str), title: &str, text: &str, time: Millis) -> HistoryItem {
    let item = json!({
        "id": id, "phoneId": "fake-pixel", "phoneName": "Fake Pixel", "pkg": app.0, "appName": app.1, "title": title, "text": text,
        "time": time, "firstSeen": time,
    });
    serde_json::from_value(item).unwrap()
}

pub const WHATSAPP: (&str, &str) = ("com.whatsapp", "WhatsApp");
pub const GMAIL: (&str, &str) = ("com.google.android.gm", "Gmail");

pub type Kept = Arc<Mutex<Vec<HistoryItem>>>;

/// A history on this computer, newest first: search finds words as they are written, `dinr` finds dinner.
pub fn keep(host: &FakeHost, items: Vec<HistoryItem>) -> Kept {
    let kept: Kept = Arc::new(Mutex::new(items));
    let own = kept.clone();
    host.on(move |_, action| {
        let mut items = own.lock().unwrap();
        match action {
            Action::HistorySearch { query, reply } => {
                let words = query.text.trim().to_lowercase();
                let found = items.iter().filter(|item| query.pkg.as_ref().is_none_or(|pkg| *pkg == item.pkg)).filter_map(|item| {
                    let mut item = item.clone();
                    let at = |needle: &str| item.text.to_lowercase().find(needle);
                    let mark = if words.is_empty() {
                        None
                    } else if words == "dinr" {
                        item.close = Some(true);
                        Some((at("dinner")?, 3))
                    } else {
                        Some((at(&words)?, words.len()))
                    };
                    let marks = mark.map(|(start, long)| serde_json::from_value(json!({ "text": [[start, start + long]] })).unwrap());
                    item.marks = marks;
                    Some(item)
                });
                let found: Vec<_> = found.collect();
                let total = found.len();
                let page = found.into_iter().skip(query.offset.unwrap_or(0)).take(query.limit.unwrap_or(60)).collect();
                reply.send(HistoryPage { items: page, total, ms: 1.0 });
                None
            }
            Action::HistoryStats { reply } => {
                let mut apps: Vec<HistoryApp> = Vec::new();
                for item in items.iter() {
                    match apps.iter_mut().find(|app| app.pkg == item.pkg) {
                        Some(app) => app.count += 1,
                        None => apps.push(HistoryApp { pkg: item.pkg.clone(), app_name: item.app_name.clone(), count: 1 }),
                    }
                }
                reply.send(HistoryStats { count: items.len(), bytes: 0, apps, phones: Vec::new(), loading: false });
                None
            }
            Action::HistoryForget { pkg, reply } => {
                items.retain(|item| item.pkg != pkg);
                reply.send(());
                None
            }
            Action::HistoryEntry { id, reply, .. } => {
                let whole = items.iter().find(|item| item.id == id).cloned().map(|item| HistoryItem {
                    text: format!("{} and the rest of it", item.text),
                    cut: None,
                    ..item
                });
                reply.send(whole);
                None
            }
            other => Some(other),
        }
    });
    kept
}

/// Where the elements whose key starts with `prefix` are, from the top: their key and their y.
pub fn places(live: &Live, prefix: &str) -> Vec<(String, f32)> {
    let mut found: Vec<_> = live
        .rt
        .elements()
        .into_iter()
        .filter(|el| !el.exiting)
        .filter_map(|el| el.key.filter(|key| key.starts_with(prefix)).map(|key| (key, el.rect[1])))
        .collect();
    found.sort_by(|a, b| a.1.total_cmp(&b.1));
    found
}

pub fn has(live: &Live, key: &str) -> bool {
    live.rt.elements().iter().any(|el| !el.exiting && el.key.as_deref() == Some(key))
}

pub fn focused(live: &Live) -> Option<String> {
    live.rt.elements().into_iter().find(|el| el.focused).and_then(|el| el.key)
}

pub fn press_key(live: &mut Live, key: Key) {
    live.rt.key(KeyEvent::from(key));
    live.settle();
}

pub const MAIN: WindowKind = WindowKind::Main;

/// Nothing a screen reader would trip over.
#[track_caller]
pub fn audit(live: &mut Live) {
    let found = live.rt.a11y_audit();
    assert!(found.is_empty(), "{found:#?}");
}

/// Control and a letter.
pub fn command(live: &mut Live, letter: char) {
    live.rt.key(KeyEvent { key: Key::Command(letter), mods: Mods { ctrl: true, cmd: true, ..Mods::default() } });
    live.settle();
}

/// The window's own time.
pub fn time(live: &mut Live) -> Millis {
    let mut now = 0;
    live.rt.update(|_, tx| now = tx.unix_ms());
    now
}

pub fn paste(live: &mut Live, content: &ClipboardContent) {
    live.rt.key(KeyEvent { key: Key::Command('v'), mods: Mods { ctrl: true, cmd: true, ..Mods::default() } });
    live.rt.frame(1.0 / 60.0);
    for request in live.rt.take_clipboard_read_requests() {
        live.rt.complete_clipboard_read(request.id, content.clone());
    }
    for request in live.rt.take_paste_requests() {
        live.rt.complete_paste(request.id, Some(content.clone()));
    }
    live.settle();
}

/// What becomes of texts and replies from here on.
pub fn replies(host: &FakeHost, how: Result<Sent, &'static str>) {
    host.on(move |_, action| match action {
        Action::ReplySend { reply, .. } => {
            reply.send(how.map_err(|msg| Refused { code: "failed".into(), msg: msg.into() }));
            None
        }
        other => Some(other),
    });
}
