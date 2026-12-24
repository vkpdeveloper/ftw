//! One notification: who and what, its buttons, and the reply field.

use calm_logic::listkeys::{Can, EnterAction, enter_action};
use calm_logic::richnotif::{counterpart_of, link_in, quick_replies};
use calm_logic::time::clock;
use calm_types::action::Sent;
use calm_types::bridge::{HeldSend, OpenWhere};
use calm_types::protocol::{Feature, Notif};
use calm_types::requests::{NotifActionRun, NotifReply, Request};
use calm_types::{Action, Millis, WindowKind};
use calm_ui::icons::CANCEL_01;
use calm_ui::notif::{Messages, NotifDo, lead_picture};
use calm_ui::{Look, MenuItem, Parts, Toast, Ui, motion};
use rune::{El, TextEdit, Tx, col, el, row};

use super::dismiss::dismiss;
use super::{Notifications, page, shown};
use crate::parts::{field_pill, quiet, quiet_button, selectable, send_button};

/// The reply being written to one notification.
#[derive(Default)]
pub struct Answer {
    edit: TextEdit,
    pub sending: bool,
    /// Its field shows. A quick reply goes out without one.
    open: bool,
}

/// Where a card stands among its app's.
#[derive(Clone, Copy, PartialEq)]
pub enum Stack {
    /// The first of this many.
    First(usize),
    Under,
}

pub fn card_key(key: &str) -> String {
    format!("notif-{key}")
}

fn reply_key(key: &str) -> String {
    format!("reply-{key}")
}

pub fn card(ui: &Ui, look: Look, notif: &Notif, stack: Stack, marked: bool, now: Millis) -> El {
    let away = !ui.connected();
    let state = ui.page::<Notifications>();
    let answer = state.answers.get(&notif.key);
    let replying = answer.is_some_and(|answer| answer.open);
    let outline = look.ink_at(if marked { 0.4 } else { 0.0 });
    let below = |child: El| el().w_full().mt(12.0).pl(40.0).child(child);
    let buttons = if away || replying { None } else { buttons(ui, look, notif, answer.is_some_and(|answer| answer.sending)) };
    let held = ui.held(|send| matches!(send, HeldSend::NotifReply { key, .. } if *key == notif.key));
    let (pkg, app) = (notif.pkg.clone(), notif.app_name.clone());
    let card = look
        .card(col().radius(22.0))
        .w_full()
        .px(18.0)
        .py(14.0)
        .hover_group_pointer()
        .outline(2.0, 0.0, outline)
        .dim(if away { 0.55 } else { 1.0 })
        .child(content(ui, look, notif, stack, away, now))
        .maybe(buttons.map(below))
        .maybe(answer.filter(|answer| answer.open).map(|answer| below(motion::rise(reply_field(ui, look, notif, answer), 6.0))))
        .children(held.map(|held| below(look.held_reply(ui, held))))
        .on_secondary_press(move |ui: &mut Ui, at, tx: &mut Tx| {
            let (pkg, app) = (pkg.clone(), app.clone());
            ui.open_menu(WindowKind::Main, tx, at, move |ui| vec![banner_item(ui, &pkg, &app)]);
        });
    // The rest of a stack tucks in under its first.
    if stack == Stack::Under { el().w_full().mt(-4.0).pl(20.0).child(card) } else { el().w_full().child(card) }
}

fn content(ui: &Ui, look: Look, notif: &Notif, stack: Stack, away: bool, now: Millis) -> El {
    let pictures = ui.snap.settings.notif_pictures;
    let phone = ui.phone().map(|phone| phone.id.as_str()).filter(|_| pictures);
    let place = match notif.sub_text.as_deref().filter(|words| !words.is_empty()) {
        Some(more) => format!("{} · {more}", notif.app_name),
        None => notif.app_name.clone(),
    };
    let clear = matches!(stack, Stack::First(count) if count > 1 && !away).then(|| {
        let pkg = notif.pkg.clone();
        quiet_button(look, 12.5, format!("Clear {}", notif.app_name))
            .key("clear-app")
            .group_opacity(0.0, 1.0)
            .on_press(move |ui: &mut Ui, tx: &mut Tx| clear_app(ui, tx, &pkg))
    });
    let head = row()
        .w_full()
        .items_baseline()
        .gap(8.0)
        .child(quiet(look, 12.5, place).min_w(0.0).shrink())
        .child(quiet(look, 12.5, clock(notif.time, now)))
        .child(el().grow(1.0))
        .maybe(clear);
    let (font, color) = (look.style(13.5), look.ink_at(0.7));
    let says = if notif.messages.as_ref().is_some_and(|messages| !messages.is_empty()) {
        Some(look.conversation(ui, phone, notif, Messages { count: 3, lines: 2, pictures, font, color }))
    } else {
        let words = || selectable(look, look.words(13.5, notif.text.as_str()).color(color).max_lines(3).wrap_anywhere());
        (!notif.text.is_empty()).then(words)
    };
    let lead = lead_picture(notif).filter(|_| pictures);
    let (key, app) = (notif.key.clone(), notif.app_name.clone());
    let close = (!away).then(|| {
        look.round_button(&CANCEL_01, "Dismiss", 30.0)
            .key("dismiss")
            .on_press(move |ui: &mut Ui, tx: &mut Tx| dismiss(ui, tx, vec![key.clone()], format!("Dismissed {app}")))
    });
    let icon = |size| look.app_icon(ui, &notif.pkg, &notif.app_name, size);
    row()
        .w_full()
        .gap(12.0)
        .items_start()
        .child(el().mt(2.0).child(look.notif_avatar(ui, phone, notif, 28.0, icon)))
        .child(
            col()
                .grow(1.0)
                .min_w(0.0)
                .child(head)
                .selection_group(true)
                .child(selectable(look, look.text(15.0, title(notif)).font(look.weight(15.0, 500.0))))
                .maybe(says.map(|says| el().w_full().mt(2.0).child(says)))
                .maybe(look.notif_progress(notif))
                .maybe(look.notif_picture(ui, phone, &notif.key, lead, 14.0, 256.0).map(|picture| el().w_full().mt(10.0).child(picture))),
        )
        .maybe(close)
}

/// A group chat goes by its name, anything else by the notification's title.
fn title(notif: &Notif) -> &str {
    let group = notif.conversation.as_ref().filter(|chat| chat.group);
    group.and_then(|chat| chat.title.as_deref()).filter(|title| !title.is_empty()).unwrap_or(&notif.title)
}

fn features(ui: &Ui) -> &[Feature] {
    ui.phone().map(|phone| phone.features.as_slice()).unwrap_or_default()
}

fn buttons(ui: &Ui, look: Look, notif: &Notif, sending: bool) -> Option<El> {
    let link = link_in(notif);
    let (reply, press) = (notif.key.clone(), notif.key.clone());
    look.notif_buttons(notif)
        .counterpart(counterpart_of(&notif.pkg, features(ui)).map(|app| app.name))
        .link(link.as_deref())
        .replies(quick_replies(notif))
        .disabled(sending)
        .on_reply(move |ui, tx| start_reply(ui, tx, &reply))
        .on_do(move |ui, _, what| match what {
            NotifDo::QuickReply(words) => send(ui, &press, words),
            NotifDo::Open(target) => open(ui, &press, *target),
            NotifDo::Action(action) => {
                let run = NotifActionRun { key: press.clone(), action_id: action.id.clone() };
                ui.request(run, |ui, tx, answer| {
                    if let Err(why) = answer {
                        ui.fail(tx, &why, None);
                    }
                });
            }
        })
        .el()
}

fn reply_field(ui: &Ui, look: Look, notif: &Notif, answer: &Answer) -> El {
    let key = notif.key.clone();
    let submit = {
        let key = key.clone();
        move |ui: &mut Ui, _: &mut Tx| {
            let words = page(ui).answers.get(&key).map(|answer| answer.edit.text.clone()).unwrap_or_default();
            send(ui, &key, &words);
        }
    };
    let edit = key.clone();
    let input = look
        .field_input(&answer.edit, look.style(14.5), reply_key(&key), &format!("Reply to {}", title(notif)), move |ui: &mut Ui| {
            &mut page(ui).answers.entry(edit.clone()).or_default().edit
        })
        .spellcheck(true)
        .h_full()
        .grow(1.0)
        .min_w(0.0)
        .disabled(answer.sending)
        .on_submit(submit.clone());
    let ready = !answer.edit.text.trim().is_empty();
    field_pill(look, "reply-field", answer.edit.focused)
        .child(input)
        .child(send_button(ui, look, ready).key("send-reply").press_if(!answer.sending, submit))
}

/// Opens the reply field, ready to type in.
pub fn start_reply(ui: &mut Ui, tx: &mut Tx, key: &str) {
    page(ui).answers.entry(key.to_owned()).or_default().open = true;
    tx.animated();
    tx.focus_when_shown(reply_key(key), false);
}

fn send(ui: &mut Ui, key: &str, words: &str) {
    let words = words.trim();
    if words.is_empty() {
        return;
    }
    let answer = page(ui).answers.entry(key.to_owned()).or_default();
    if std::mem::replace(&mut answer.sending, true) {
        return;
    }
    let key = key.to_owned();
    ui.send_or_hold(WindowKind::Main, HeldSend::NotifReply { key: key.clone(), text: words.to_owned() }, move |ui, tx, how| {
        tx.animated();
        match how {
            Ok(sent) => {
                page(ui).answers.remove(&key);
                if sent == Sent::Now {
                    ui.toast(tx, "Sent");
                }
            }
            Err(why) => {
                if let Some(answer) = page(ui).answers.get_mut(&key) {
                    answer.sending = false;
                }
                ui.fail(tx, &why, Some(NotifReply::T));
            }
        }
    });
}

fn open(ui: &mut Ui, key: &str, target: OpenWhere) {
    let Some(phone) = ui.phone() else { return };
    let (phone_id, name, key) = (phone.id.clone(), phone.name.clone(), key.to_owned());
    ui.ask(
        WindowKind::Main,
        |reply| Action::NotifOpen { phone_id, key, target, reply },
        move |ui, tx, opened| match (opened, target) {
            (false, OpenWhere::Phone) => ui.toast(tx, "The phone did not open it"),
            (false, _) => ui.toast(tx, "Nothing here opens it"),
            (true, OpenWhere::Phone) => ui.toast(tx, format!("Opened on {name}")),
            (true, _) => {}
        },
    );
}

/// What Return does on a picked notification. False when it can do nothing.
pub fn enter(ui: &mut Ui, tx: &mut Tx, key: &str) -> bool {
    let Some(notif) = shown(ui).into_iter().find(|notif| notif.key == key && ui.connected()) else { return false };
    let can = Can {
        app: counterpart_of(&notif.pkg, features(ui)).is_some(),
        phone: notif.can_open == Some(true),
        link: link_in(notif).is_some(),
        reply: notif.can_reply,
    };
    match enter_action(can) {
        Some(EnterAction::Reply) => start_reply(ui, tx, key),
        Some(EnterAction::Open(target)) => open(ui, key, target),
        None => return false,
    }
    true
}

fn clear_app(ui: &mut Ui, tx: &mut Tx, pkg: &str) {
    let group: Vec<_> = shown(ui).into_iter().filter(|notif| notif.pkg == pkg).collect();
    let Some(app) = group.first().map(|notif| notif.app_name.clone()) else { return };
    let words = format!("Cleared {} from {app}", group.len());
    let keys = group.iter().map(|notif| notif.key.clone()).collect();
    dismiss(ui, tx, keys, words);
}

fn banner_item(ui: &Ui, pkg: &str, app: &str) -> MenuItem {
    let muted = ui.snap.settings.banner_muted.contains_key(pkg);
    let label = if muted { format!("Show banners from {app} again") } else { format!("Stop banners from {app} on this computer") };
    let (pkg, app) = (pkg.to_owned(), app.to_owned());
    MenuItem::new(label).on_press(move |ui, tx| {
        mute(ui, &pkg, &app, !muted);
        let words = if muted { format!("Banners from {app} back on") } else { format!("Banners from {app} stopped") };
        let (pkg, app) = (pkg.clone(), app.clone());
        ui.show_toast(tx, Toast::new(words).action("Undo", move |ui, _| mute(ui, &pkg, &app, muted)));
    })
}

fn mute(ui: &Ui, pkg: &str, app: &str, on: bool) {
    ui.act(WindowKind::Main, Action::MuteBanners { pkg: pkg.to_owned(), app_name: app.to_owned(), on });
}
