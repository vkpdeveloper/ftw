//! Needs you: a call, a code, sends that stopped, and new notifications by app.

use std::time::Duration;

use calm_logic::format::since_label;
use calm_logic::home::{CODE_FRESH_MS, NotifGroup, TEXT_APPS, needs_rows, new_notifs_line, notif_groups, notif_preview};
use calm_logic::time::local;
use calm_types::action::Sent;
use calm_types::bridge::{Direction, HeldSend, ImageId, Transfer, TransferState};
use calm_types::protocol::{CallPhase, CallState, Feature, Otp};
use calm_types::requests::{CallAnswer, CallDecline, NotifReply, Request};
use calm_types::{Action, Millis, View, WindowKind};
use calm_ui::icons::*;
use calm_ui::kit::Parts;
use calm_ui::{Ui, motion};
use rune::{El, ScrollSpec, Span, TextEdit, Tx, col, el, rich, row};

use super::{Home, Room, here};
use crate::parts::ruled;

/// How long the code's Copy button says Copied.
const COPIED: Duration = Duration::from_millis(1500);
/// Shortest Needs you gets in a full column: its label, the notifications line, an app and a glimpse of the next. With
/// it, a window of the first size shows Now and Send and do whole above the dock.
const SHORTEST: f32 = 170.0;
/// Where the list fades at its edges; an opened reply stops clear of it.
const FADE: f32 = 28.0;

/// A reply being written to one app.
#[derive(Default)]
pub(super) struct Reply {
    /// The notification Reply was opened on, and what to call it: a newer one from the same app does not take the draft.
    to: Option<(String, String)>,
    text: TextEdit,
    sending: bool,
}

/// Everything Needs you shows, worked out once for the list and the phone card's count.
pub(super) struct Needs<'a> {
    call: Option<&'a CallState>,
    code: Option<&'a Otp>,
    failed: Vec<&'a Transfer>,
    groups: Vec<NotifGroup<'a>>,
    pub rows: usize,
    now: Millis,
}

impl<'a> Needs<'a> {
    pub fn of(ui: &'a Ui, now: Millis) -> Self {
        let phone = ui.phone();
        let call = phone.and_then(|phone| phone.call.as_ref()).filter(|call| call.state != CallPhase::Idle);
        let code = phone.and_then(|phone| phone.otp.as_ref()).filter(|otp| now - otp.time <= CODE_FRESH_MS);
        // Texts stay on the Messages page: most are carriers and banks, and a code from one shows as its own row.
        let notifs = phone.filter(|_| ui.has(Feature::Notifications)).into_iter().flat_map(|phone| &phone.notifications);
        let groups = notif_groups(notifs.map(|notif| &**notif), TEXT_APPS);
        // A send that stopped, among the latest few.
        let stopped = |transfer: &&Transfer| transfer.direction == Direction::Out && transfer.state == TransferState::Failed;
        let failed: Vec<_> = ui.snap.transfers.iter().take(5).filter(stopped).collect();
        let rows = needs_rows(call.is_some(), code.is_some(), failed.len(), groups.len());
        Self { call, code, failed, groups, rows, now }
    }
}

pub(super) fn section(ui: &Ui, room: Room, needs: &Needs) -> El {
    let look = room.look;
    if needs.rows == 0 {
        // Nothing to do: one quiet line, so Now and Send and do get the room.
        let deep = ui.phone().and_then(|phone| phone.deep.as_ref()).is_some_and(|deep| deep.active);
        let more = if deep { ", codes and calls still show up here" } else { ", new codes, calls and notifications show up here" };
        let first = "Nothing needs you";
        let words = rich(format!("{first}{more}"), vec![Span::new(first.len(), first.len() + more.len()).color(look.muted)]);
        let line = room
            .row()
            .gap(12.0)
            .child(look.icon(&CHECKMARK_CIRCLE_02, 18.0).color(look.ink_at(0.6)))
            .child(words.font(look.style(14.0)).color(look.ink).truncate().grow(1.0).min_w(0.0));
        return room.section("needs", "Needs you", room.card(line));
    }
    let call = needs.call.map(|call| call_row(ui, room, call).key("call"));
    let code = needs.code.map(|otp| code_row(ui, room, otp).key("code"));
    let failed = needs.failed.iter().map(|transfer| failed_row(room, transfer).key(format!("failed-{}", transfer.id)));
    let notifs = (!needs.groups.is_empty()).then(|| notifs_row(ui, room, needs).key("notifs"));
    let rows = call.into_iter().chain(code).chain(failed).chain(notifs).enumerate().map(|(i, row)| motion::row(row, i));
    let card = room
        .card(col().min_h(0.0).shrink().clip_rounded(22.0).scroll(ScrollSpec::default()).scroll_edge_fade(FADE).scroll_margin(FADE))
        .children(ruled(look, rows));
    room.section("needs", format!("Needs you · {}", needs.rows), card).min_h(SHORTEST).shrink()
}

fn need(room: Room, glyph: &'static rune::Icon, title: El, sub: String, actions: Vec<El>) -> El {
    let words = col().grow(1.0).min_w(0.0).gap(2.0).child(title).child(room.sub(sub));
    room.row().child(room.badge(glyph)).child(words).child(row().gap(8.0).center_y().children(actions))
}

fn call_row(ui: &Ui, room: Room, call: &CallState) -> El {
    let look = room.look;
    let who = [&call.name, &call.number].into_iter().flatten().find(|who| !who.is_empty()).map_or("Someone", String::as_str);
    let on = ui.phone().map_or("the phone", |phone| phone.name.as_str());
    let free = !ui.page::<Home>().here.answering;
    let end = |ui: &mut Ui| {
        here(ui).answering = true;
        ui.request(CallDecline {}, |ui, tx, answer| answered(ui, tx, answer.err()));
    };
    if call.state != CallPhase::Ringing {
        let title = look.text(15.0, format!("On a call with {who}"));
        return need(room, &CALL_02, title, format!("On {on}"), vec![look.pill("End call").key("end-call").press_if(free, end)]);
    }
    let answer = look.pill_on("Answer", true).key("answer").press_if(free, |ui: &mut Ui| {
        here(ui).answering = true;
        ui.request(CallAnswer {}, |ui, tx, answer| answered(ui, tx, answer.err()));
    });
    let title = look.text(15.0, format!("{who} is calling"));
    need(room, &CALL_02, title, format!("On {on}, ringing now"), vec![look.pill("Decline").key("decline").press_if(free, end), answer])
}

fn answered(ui: &mut Ui, tx: &mut Tx, why: Option<calm_types::bridge::Refused>) {
    here(ui).answering = false;
    if let Some(why) = why {
        ui.fail(tx, &why, None);
    }
}

/// The latest code and when it came. It was copied on arrival, but the clipboard clears it later, so the row only
/// offers to copy it again.
fn code_row(ui: &Ui, room: Room, otp: &Otp) -> El {
    let look = room.look;
    // Which phone's code was copied, so another phone or a new code never shows Copied for an old one.
    let mark = format!("{}\n{}\n{}", ui.phone().map_or("", |phone| &phone.id), otp.code, otp.time);
    let copied = ui.page::<Home>().here.copied.as_ref().is_some_and(|(key, _)| *key == mark);
    let size = room.pick(26.0, 21.0, 21.0);
    let code = look.text(size, otp.code.clone()).font(look.mono(size).tracking(size * 0.16)).selectable(true);
    let (glyph, label) = if copied { (&CHECKMARK_CIRCLE_02, "Copied") } else { (&COPY_01, "Copy") };
    let words = otp.code.clone();
    let copy = look.icon_pill(glyph, label).key("copy-code").on_press(move |ui: &mut Ui, tx: &mut Tx| {
        tx.copy(words.clone());
        let timer = ui.after(tx, COPIED, |ui, _| here(ui).copied = None);
        if let Some((_, old)) = here(ui).copied.replace((mark.clone(), timer)) {
            ui.cancel(old);
        }
    });
    need(room, &KEY_01, code, format!("Code from {}, {}", otp.app_name, local().hour_minute(otp.time)), vec![copy])
}

fn failed_row(room: Room, transfer: &Transfer) -> El {
    let look = room.look;
    let id = transfer.id.clone();
    let again = look
        .pill("Try again")
        .key(format!("retry-{id}"))
        .on_press(move |ui: &mut Ui| ui.act(WindowKind::Main, Action::RetryTransfer { id: id.clone() }));
    let why = transfer.reason.as_deref().filter(|why| !why.is_empty()).unwrap_or("the phone went away");
    need(room, &ALERT_02, look.text(15.0, format!("{} did not send", transfer.name)), format!("Stopped, {why}"), vec![again])
}

/// New notifications by app: its icon and name, how many, the newest one, and Reply where the app takes one.
fn notifs_row(ui: &Ui, room: Room, needs: &Needs) -> El {
    let look = room.look;
    // The app icons stand under the badge, and all the words start on one line.
    let indent = room.pick(54.0, 46.0, 46.0);
    let total = needs.groups.iter().map(|group| group.count).sum();
    // Enough to see who wrote, short enough to stay calm. Fewer on a tiny window.
    let shown = &needs.groups[..needs.groups.len().min(room.pick(3, 3, 2))];
    let more = needs.groups.len() - shown.len();
    let (x, y) = room.pick((18.0, 14.0), (16.0, 10.0), (16.0, 10.0));
    let head = row()
        .w_full()
        .gap(14.0)
        .center_y()
        .child(room.badge(&INBOX))
        .child(look.text(15.0, new_notifs_line(total)).grow(1.0).min_w(0.0))
        .child(look.pill("Open all").key("open-all").on_press(open_notifications));
    let groups = shown.iter().enumerate();
    let groups = groups.map(|(i, group)| motion::row(group_row(ui, room, group, needs.now).key(format!("app-{}", group.pkg)), i + 1));
    let groups = col().key("apps").w_full().mt(4.0).children(groups);
    col().w_full().px(x).py(y).child(head.key("head")).child(groups).maybe((more > 0).then(|| {
        let apps = if more == 1 { "app" } else { "apps" };
        let words = format!("and {more} more {apps} on the Notifications page");
        el().key("more").w_full().pl(indent).pt(4.0).child(look.text(12.5, words).color(look.muted))
    }))
}

fn open_notifications(ui: &mut Ui, tx: &mut Tx) {
    tx.animated();
    ui.go(View::Notifications, false);
}

fn group_row(ui: &Ui, room: Room, group: &NotifGroup, now: Millis) -> El {
    let look = room.look;
    let reply = ui.page::<Home>().here.replies.get(group.pkg);
    let writing = reply.and_then(|reply| Some((reply, reply.to.as_ref()?)));
    let count = (group.count > 1).then(|| {
        let words = look.text(11.5, group.count.to_string()).font(look.style(11.5).lh(18.0)).color(look.ink_at(0.7));
        el().px(6.0).radius(9.0).fill(look.surface).child(words)
    });
    let (title, text) = notif_preview(group.newest);
    let dot = if title.is_empty() || text.is_empty() { "" } else { " · " };
    let (one, two) = (title.len(), title.len() + dot.len());
    let spans = [
        (one > 0).then(|| Span::new(0, one).weight(500.0)),
        (two > one).then(|| Span::new(one, two).color(look.ink_at(0.6))),
        (!text.is_empty()).then(|| Span::new(two, two + text.len()).color(look.ink_at(0.7))),
    ];
    let preview = rich(format!("{title}{dot}{text}").replace('\n', " "), spans.into_iter().flatten().collect::<Vec<_>>());
    let about = col()
        .key(format!("open-{}", group.pkg))
        .grow(1.0)
        .min_w(0.0)
        .role("button")
        .radius(6.0)
        .help(format!("Open {} on the Notifications page", group.app_name))
        .on_press(open_notifications)
        .child(
            row()
                .w_full()
                .gap(8.0)
                .items_baseline()
                .child(look.text(13.0, group.app_name.to_owned()).color(look.ink_at(0.7)).min_w(0.0).shrink())
                .maybe(count)
                .child(look.text(12.5, since_label(group.time, now)).color(look.muted)),
        )
        .child(preview.font(look.style(14.5)).color(look.ink).truncate().w_full());
    let open = group.reply_to.filter(|_| writing.is_none()).map(|to| {
        let pkg = group.pkg.to_owned();
        let to = (to.key.clone(), if to.title.is_empty() { group.app_name } else { &to.title }.to_owned());
        look.pill("Reply").key(format!("reply-{pkg}")).on_press(move |ui: &mut Ui, tx: &mut Tx| {
            here(ui).replies.entry(pkg.clone()).or_default().to = Some(to.clone());
            tx.focus_when_shown(field_key(&pkg), false);
        })
    });
    let icon = look.phone_image(ui, &ImageId::AppIcon(group.pkg.to_owned()), 9.0).size(32.0, 32.0);
    let side = room.pick(40.0, 32.0, 32.0);
    let icon = el().w(side).center().child(icon);
    col()
        .w_full()
        .py(8.0)
        .child(row().w_full().gap(14.0).center_y().child(icon).child(about).maybe(open))
        .maybe(writing.map(|(reply, to)| motion::rise(reply_box(room, group.pkg, reply, &to.1).key(box_key(group.pkg)), -6.0)))
}

fn field_key(pkg: &str) -> String {
    format!("write-{pkg}")
}

fn box_key(pkg: &str) -> String {
    format!("reply-box-{pkg}")
}

fn reply_box(room: Room, pkg: &str, reply: &Reply, to: &str) -> El {
    let look = room.look;
    let label = format!("Reply to {to}");
    let ready = !reply.text.text.trim().is_empty();
    let (of, submit, send, cancel) = (pkg.to_owned(), pkg.to_owned(), pkg.to_owned(), pkg.to_owned());
    let input = look
        .field_input(&reply.text, look.style(14.5), field_key(pkg), &label, move |ui| {
            &mut here(ui).replies.entry(of.clone()).or_default().text
        })
        .single_line()
        .spellcheck(true)
        .h_full()
        .grow(1.0)
        .min_w(0.0)
        .disabled(reply.sending)
        .on_submit(move |ui: &mut Ui, tx| send_reply(ui, tx, &submit));
    let button = if ready { look.round_button_on(&ARROW_UP_02, "Send", 32.0) } else { look.round_button(&ARROW_UP_02, "Send", 32.0) };
    let button = button.key(format!("send-{pkg}")).press_if(!reply.sending, move |ui: &mut Ui, tx: &mut Tx| send_reply(ui, tx, &send));
    let field = row().h(40.0).radius(20.0).pl(16.0).pr(4.0).gap(10.0).center_y().grow(1.0).min_w(0.0);
    let field = look.field_box(field, reply.text.focused).child(input).child(button);
    let whole = box_key(pkg);
    let line = row().w_full().pl(room.pick(54.0, 46.0, 46.0)).pt(8.0).gap(8.0).center_y();
    // The focus only brings the words into a short card, not the button's lower half.
    line.on_mount(move |_: &mut Ui, tx| tx.scroll_into_view(whole.clone())).child(field).child(
        look.pill("Cancel").key(format!("cancel-{pkg}")).on_press(move |ui: &mut Ui| {
            if let Some(reply) = here(ui).replies.get_mut(&cancel) {
                reply.to = None;
            }
        }),
    )
}

fn send_reply(ui: &mut Ui, tx: &mut Tx, pkg: &str) {
    let Some(reply) = here(ui).replies.get_mut(pkg) else { return };
    let text = reply.text.text.trim().to_owned();
    let Some((key, _)) = reply.to.clone().filter(|_| !text.is_empty() && !reply.sending) else { return };
    reply.sending = true;
    tx.instant();
    let pkg = pkg.to_owned();
    ui.send_or_hold(WindowKind::Main, HeldSend::NotifReply { key, text }, move |ui, tx, sent| {
        let reply = here(ui).replies.entry(pkg).or_default();
        reply.sending = false;
        if sent.is_ok() {
            reply.text.clear();
            reply.to = None;
            tx.animated();
        }
        match sent {
            Ok(Sent::Now) => ui.toast(tx, "Sent"),
            // The held reply itself says that it waits.
            Ok(Sent::Held) => {}
            Err(why) => ui.fail(tx, &why, Some(NotifReply::T)),
        }
    });
}
