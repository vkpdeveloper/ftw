//! Notifications: what the phone shows right now, and the history of everything it showed.

mod dismiss;
mod item;

use std::collections::HashMap;
use std::time::Duration;

use calm_logic::listkeys::{KeyPress, is_find_key, key_after, step_key};
use calm_logic::richnotif::group_by_app;
use calm_types::bridge::OsName;
use calm_types::protocol::Notif;
use calm_types::{PushEvent, View, WindowKind};
use calm_ui::kit::{Choice, FIND};
use calm_ui::shell::PageSpec;
use calm_ui::{Look, Page, Parts, TimerId, Ui, motion, now};
use rune::{Cx, El, Key, KeyEvent, Tx, col, el, row};

use self::dismiss::dismiss;
use self::item::Answer;
use crate::history;

pub const PAGE: PageSpec = PageSpec::new(View::Notifications, view).find(find);

/// How long a notification picked elsewhere stays marked.
const MARKED: Duration = Duration::from_secs(3);

#[derive(Default)]
pub struct Notifications {
    /// Which list shows, kept while the page is left and opened again.
    history: bool,
    /// Picked in the tray or a banner: marked for a moment.
    focus: Option<(String, TimerId)>,
    /// Picked with the arrow keys.
    picked: Option<String>,
    /// Replies being written, by notification.
    answers: HashMap<String, Answer>,
    /// Dismissals wait out the Undo toast before they reach the phone, which can't bring a cleared notification
    /// back. Leaving the page does not lose or cancel them.
    going: HashMap<String, TimerId>,
}

impl Page for Notifications {
    fn on_push(ui: &mut Ui, window: WindowKind, event: &PushEvent, tx: &mut Tx) {
        if window != WindowKind::Main {
            return;
        }
        match event {
            PushEvent::NotifFocus { key, reply } => mark(ui, tx, key, *reply),
            PushEvent::HistoryShow(text) => {
                history::search_for(ui, text);
                page(ui).history = true;
            }
            _ => {}
        }
        history::on_push(ui, event, tx);
    }

    fn on_state(ui: &mut Ui, before: &calm_types::Snapshot, tx: &mut Tx) {
        let keys = |snap: &calm_types::Snapshot| {
            let notifs = snap.phone.iter().flat_map(|phone| &phone.notifications);
            notifs.map(|notif| notif.key.clone()).collect::<Vec<_>>()
        };
        // One that came or went is seen to.
        if ui.view == View::Notifications && keys(before) != keys(&ui.snap) {
            tx.animated();
        }
    }
}

fn page(ui: &mut Ui) -> &mut Notifications {
    ui.page_mut::<Notifications>()
}

/// Marks a notification for a moment on the phone's list; with `reply`, opens its reply field too.
fn mark(ui: &mut Ui, tx: &mut Tx, key: &str, reply: bool) {
    let timer = ui.after(tx, MARKED, |ui, _| page(ui).focus = None);
    let can_reply = shown(ui).iter().any(|notif| notif.key == key && notif.can_reply);
    let page = page(ui);
    page.history = false;
    if let Some((_, was)) = page.focus.replace((key.to_owned(), timer)) {
        ui.cancel(was);
    }
    tx.scroll_center(item::card_key(key));
    if reply && can_reply {
        item::start_reply(ui, tx, key);
    }
}

/// The History tab is the one that shows.
pub fn showing_history(ui: &Ui) -> bool {
    ui.page::<Notifications>().history
}

/// The Find key searches the history.
fn find(ui: &mut Ui, tx: &mut Tx) {
    page(ui).history = true;
    tx.focus_when_shown(FIND, false);
}

/// The phone's notifications, without the ones on their way out.
fn shown(ui: &Ui) -> Vec<&Notif> {
    let going = &ui.page::<Notifications>().going;
    let all = ui.phone().map(|phone| phone.notifications.as_slice()).unwrap_or_default();
    all.iter().map(|notif| &**notif).filter(|notif| !going.contains_key(&notif.key)).collect()
}

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    let on_history = ui.page::<Notifications>().history;
    let tabs = look
        .segmented(
            "notif-tabs",
            "Notifications",
            on_history,
            [Choice::new(false, "On phone"), Choice::new(true, "History")],
            |ui, _, on| {
                page(ui).history = on;
                page(ui).picked = None;
            },
        )
        .w(190.0);
    let body = if on_history { history::view(ui, cx, look, tabs) } else { live(ui, cx, look, tabs) };
    body.on_unmount(|ui: &mut Ui, tx| {
        let page = page(ui);
        page.picked = None;
        page.answers.retain(|_, answer| answer.sending);
        tx.live_only();
    })
}

/// What the phone shows right now.
fn live(ui: &Ui, cx: &mut Cx<Ui>, look: Look, tabs: El) -> El {
    let state = ui.page::<Notifications>();
    let connected = ui.connected();
    let items = shown(ui);
    let now = now(cx, Some(Duration::from_secs(30)));
    let clear = (connected && !items.is_empty())
        .then(|| look.pill("Clear all on phone").key("clear-all").help("Clears them on your phone too").on_press(clear_all));
    let trailing = row().gap(8.0).center_y().maybe(clear.map(motion::fade)).child(tabs);
    let list = if items.is_empty() {
        look.empty("Nothing on your phone right now", "", None)
    } else {
        // An app with several notifications reads as one stack: the first carries the name, the rest tuck under it.
        let rows = group_by_app(items).into_iter().flat_map(|group| {
            let count = group.items.len();
            group.items.into_iter().enumerate().map(move |(i, notif)| (i, count, notif))
        });
        let rows = rows.enumerate().map(|(at, (i, count, notif))| {
            let marked = state.focus.as_ref().is_some_and(|(key, _)| *key == notif.key) || state.picked.as_ref() == Some(&notif.key);
            let stack = if i > 0 { item::Stack::Under } else { item::Stack::First(count) };
            motion::row(item::card(ui, look, notif, stack, marked, now).key(item::card_key(&notif.key)), at)
        });
        col().key("on-phone").w_full().gap(10.0).pt(8.0).children(rows)
    };
    let body = [look.away_note(ui, cx), Some(list)];
    let keys = el().key("notif-keys").absolute(0.0, 0.0).size(0.0, 0.0).key_layer(on_key);
    look.page("Notifications", Some(trailing), body.into_iter().flatten()).key("live").child(keys)
}

fn clear_all(ui: &mut Ui, tx: &mut Tx) {
    let items = shown(ui);
    let words = match items.as_slice() {
        [one] => format!("Dismissed {} on the phone", one.app_name),
        many => format!("Cleared {} notifications on the phone", many.len()),
    };
    let keys = items.iter().map(|notif| notif.key.clone()).collect();
    dismiss(ui, tx, keys, words);
}

/// Arrows pick a notification, Return opens it, Delete dismisses it, Escape lets go.
fn on_key(ui: &mut Ui, event: &KeyEvent, tx: &mut Tx) -> bool {
    let mods = event.mods;
    if let Key::Command(letter) = event.key {
        // This layer hears keys before the window's own, so the Find key is answered here too.
        let mac = ui.snap.os == OsName::Darwin;
        let mut buffer = [0; 4];
        let press = KeyPress {
            key: letter.encode_utf8(&mut buffer),
            meta: if mac { mods.cmd } else { mods.logo },
            ctrl: mods.ctrl,
            alt: mods.alt,
            shift: mods.shift,
        };
        let finds = is_find_key(press, mac);
        if finds {
            find(ui, tx);
        }
        return finds;
    }
    if mods.cmd || mods.ctrl || mods.alt || mods.logo || tx.text_focused() || ui.menu_open() {
        return false;
    }
    let order: Vec<String> = group_by_app(shown(ui)).iter().flat_map(|group| &group.items).map(|notif| notif.key.clone()).collect();
    let picked = ui.page::<Notifications>().picked.clone();
    match event.key {
        Key::Up | Key::Down => {
            // A button keeps the focus after a press; let go of it so Return reaches the list.
            tx.blur();
            let next = step_key(&order, picked.as_ref(), event.key == Key::Down).cloned();
            if let Some(key) = &next {
                tx.scroll_into_view(item::card_key(key));
            }
            page(ui).picked = next;
            return true;
        }
        Key::Escape => {
            page(ui).picked = None;
            return picked.is_some();
        }
        _ => {}
    }
    let Some(picked) = picked.filter(|picked| order.contains(picked)) else { return false };
    match event.key {
        Key::Enter if tx.focused().is_none() => item::enter(ui, tx, &picked),
        Key::Delete | Key::Backspace if ui.connected() => {
            let app = shown(ui).iter().find(|notif| notif.key == picked).map_or("notification".to_owned(), |notif| notif.app_name.clone());
            page(ui).picked = key_after(&order, &picked).cloned();
            dismiss(ui, tx, vec![picked], format!("Dismissed {app}"));
            true
        }
        _ => false,
    }
}
