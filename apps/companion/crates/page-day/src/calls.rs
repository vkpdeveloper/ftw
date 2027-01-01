//! Calls: the call that is on, dialling by name or number, and the phone's call history.

use std::cell::RefCell;
use std::rc::Rc;

use calm_logic::call_log::{CallDay, CallRow, call_history_note, call_line, call_title, group_calls, is_missed};
use calm_logic::format::short_date;
use calm_logic::phoneerrors::phone_error_words;
use calm_logic::time::local;
use calm_types::bridge::{Refused, Unshared};
use calm_types::protocol::{CallPhase, CallState, Contact, Feature};
use calm_types::requests::{CallAnswer, CallDecline, CalllogList, Request};
use calm_types::{Action, Millis, Snapshot, View, WindowKind};
use calm_ui::icons::*;
use calm_ui::kit::{Choice, Parts, Skeleton, focus_find};
use calm_ui::shell::PageSpec;
use calm_ui::{ContactSearch, Load, Look, Page, Ui, motion, now};
use jiff::civil::Date;
use jiff::tz::TimeZone;
use rune::{Cx, El, TextEdit, Tx, col, el, memo, row};

pub const PAGE: PageSpec = PageSpec::new(View::Calls, view).find(focus_find);

const HISTORY: CalllogList = CalllogList { before: None, after: None, limit: Some(200) };

type Log = <CalllogList as Request>::Answer;

#[derive(Default)]
pub struct Calls {
    query: TextEdit,
    search: ContactSearch,
    missed: bool,
    /// Try again was pressed and the phone has not answered.
    waiting: bool,
    /// What Try again got, when it failed too.
    refused: Option<Refused>,
    grouped: RefCell<Option<Grouped>>,
}

/// The history under its days, and what it was made from, to know when to make it again.
struct Grouped {
    log: Rc<Log>,
    missed: bool,
    today: Date,
    zone: TimeZone,
    days: Rc<Vec<CallDay>>,
}

impl Calls {
    fn days(&self, log: &Rc<Log>, now: Millis) -> Rc<Vec<CallDay>> {
        let (at, missed) = (local(), self.missed);
        let today = at.date(now);
        let mut grouped = self.grouped.borrow_mut();
        let kept = grouped
            .as_ref()
            .filter(|was| Rc::ptr_eq(&was.log, log) && was.missed == missed && was.today == today && was.zone == *at.zone());
        if let Some(kept) = kept {
            return kept.days.clone();
        }
        let days = Rc::new(group_calls(log.calls.iter().filter(|call| !missed || is_missed(call.kind)), now));
        *grouped = Some(Grouped { log: log.clone(), missed, today, zone: at.zone().clone(), days: days.clone() });
        days
    }
}

impl Page for Calls {
    fn on_state(ui: &mut Ui, before: &Snapshot, _: &mut Tx) {
        let had = before.phone.as_ref().is_some_and(|phone| phone.connected && phone.features.contains(&Feature::Calllog));
        if ui.view == View::Calls && !had && ui.has(Feature::Calllog) {
            // Call history was just turned on: the refusal on show is out of date.
            ui.reload(&HISTORY);
        }
    }
}

fn page(ui: &mut Ui) -> &mut Calls {
    ui.page_mut::<Calls>()
}

fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    let look = ui.look(cx);
    look.page("Calls", None, body(ui, cx, look)).on_unmount(|ui: &mut Ui, tx| {
        *page(ui) = Calls::default();
        tx.live_only();
    })
}

fn body(ui: &Ui, cx: &mut Cx<Ui>, look: Look) -> Vec<El> {
    let Some(phone) = ui.phone().filter(|phone| phone.connected) else {
        return look.away_note(ui, cx).into_iter().collect();
    };
    let has = ui.has(Feature::Calls);
    let has_log = ui.has(Feature::Calllog);
    // Asked even while Call history is off: a phone app without it answers unsupported, so the page doesn't point at
    // a switch that isn't there.
    let log = ui.query(&HISTORY);
    let shared = !ui.unshared().contains(&Unshared::Calllog) && log.failed().is_none_or(|why| why.code != "unsupported");
    let now = now(cx, None);
    if !has && has_log {
        return history(ui, look, &log, now, false);
    }
    if !has {
        let turn_on = if shared { "Turn on Calls or Call history" } else { "Turn on Calls" };
        let how = format!("On your phone, open Settings > Computers. {turn_on}, then tap this computer and allow Calls and contacts.");
        return vec![look.empty("Calls are off on the phone", &how, None)];
    }

    let state = ui.page::<Calls>();
    let number = is_number(state.query.text.trim());
    let call_it = number.then(|| look.round_button_on(&CALL_02, "Call", 38.0).key("dial").on_press(dial_typed));
    let field = look
        .pill_field("calls-find", "Search contacts or type a number", &state.query, |ui| &mut page(ui).query)
        .icon(&SEARCH_01)
        .find()
        .on_change(|ui, tx| {
            let words = page(ui).query.text.clone();
            ContactSearch::look(ui, tx, &words, |ui| &mut page(ui).search);
        })
        .on_submit(dial_typed);
    let field = if let Some(button) = call_it { field.trailing(button) } else { field };
    let mut body: Vec<El> =
        phone.call.as_ref().filter(|call| call.state != CallPhase::Idle).map(|call| on_call(look, call)).into_iter().collect();
    body.push(el().w_full().pt(16.0).child(field.el()));

    match &state.search.contacts {
        None => {
            if has_log {
                body.extend(history(ui, look, &log, now, true));
            } else if !phone.recent_calls.is_empty() {
                let rows = phone.recent_calls.iter().enumerate().map(|(i, recent)| {
                    let (number, name) = (recent.number.clone(), recent.name.clone());
                    let title = name.clone().filter(|name| !name.is_empty()).unwrap_or_else(|| number.clone());
                    let row = look
                        .row(title)
                        .detail(short_date(recent.time, now))
                        .trailing(look.text(13.5, "Call").color(look.ink_at(0.5)))
                        .on_press(move |ui: &mut Ui| dial(ui, number.clone(), name.clone()));
                    motion::row(row.el().key(format!("recent-{}", recent.number)), i)
                });
                body.push(look.group("Recent", rows));
            }
            let mut words = "The call rings on your phone. Answer it there, or use a headset paired with the phone.".to_owned();
            if let Some(note) = call_history_note(has_log, shared) {
                words = format!("{words} {note}");
            }
            body.push(el().w_full().px(8.0).pt(24.0).child(look.words(13.5, words).color(look.muted)));
        }
        Some(_) if state.search.denied => {
            body.push(look.empty("Contacts are not shared", "Allow contacts for CalmOS on the phone to search them here.", None));
        }
        Some(contacts) if contacts.is_empty() => body.push(look.empty("No matches", "", None)),
        Some(contacts) => body.push(look.group("", contacts.iter().enumerate().flat_map(|(i, contact)| contact_rows(look, i, contact)))),
    }
    body
}

fn contact_rows(look: Look, i: usize, contact: &Contact) -> impl Iterator<Item = El> {
    contact.numbers.iter().enumerate().map(move |(j, number)| {
        let (to, name) = (number.clone(), contact.name.clone());
        let row = look
            .row(contact.name.clone())
            .detail(number.clone())
            .trailing(look.icon(&CALL_02, 18.0).color(look.ink_at(0.5)))
            .on_press(move |ui: &mut Ui| dial(ui, to.clone(), Some(name.clone())));
        motion::row(row.el().key(format!("contact-{i}-{number}")), i + j)
    })
}

/// `+` or a digit, then at least two more digits, spaces, brackets or dashes.
fn is_number(words: &str) -> bool {
    let mut letters = words.chars();
    letters.next().is_some_and(|first| first == '+' || first.is_ascii_digit())
        && letters.clone().count() >= 2
        && letters.all(|c| c.is_ascii_digit() || c.is_whitespace() || "()-".contains(c))
}

fn dial_typed(ui: &mut Ui, _: &mut Tx) {
    let number = page(ui).query.text.trim().to_owned();
    if is_number(&number) {
        dial(ui, number, None);
    }
}

fn dial(ui: &mut Ui, number: String, name: Option<String>) {
    let who = name.clone().filter(|name| !name.is_empty()).unwrap_or_else(|| number.clone());
    ui.ask(
        WindowKind::Main,
        |reply| Action::Dial { number, name, reply },
        move |ui, tx, outcome| match outcome {
            Ok(()) => ui.toast(tx, format!("Calling {who} on the phone")),
            Err(why) => fail(ui, tx, &why),
        },
    );
}

fn fail(ui: &mut Ui, tx: &mut Tx, why: &Refused) {
    let denied = why.code == "denied";
    ui.toast(tx, if denied { "Allow calls for CalmOS on the phone first" } else { "The phone could not do that" });
}

fn ask<R: Request>(ui: &mut Ui, what: R) {
    ui.request(what, |ui, tx, answer| {
        if let Err(why) = answer {
            fail(ui, tx, &why);
        }
    });
}

fn on_call(look: Look, call: &CallState) -> El {
    let ringing = call.state == CallPhase::Ringing;
    let name = call.name.as_ref().filter(|name| !name.is_empty());
    let number = call.number.as_ref().filter(|number| !number.is_empty());
    let who = name.or(number).map_or("Unknown number", String::as_str).to_owned();
    let words = col()
        .grow(1.0)
        .min_w(0.0)
        .child(look.text(12.5, if ringing { "Incoming call" } else { "On a call" }).color(look.muted))
        .child(look.text(20.0, who).w_full())
        .maybe(name.and(number).map(|number| look.text(13.0, number.clone()).color(look.ink_at(0.5)).w_full()));
    let card = look
        .card(row().key("call-card").w_full().mt(8.0).gap(16.0).center_y().radius(20.0).px(20.0).py(16.0))
        .child(words)
        .maybe(ringing.then(|| look.solid_button("Answer").key("answer").on_press(|ui: &mut Ui| ask(ui, CallAnswer {}))))
        .child(
            look.round_button(&CALL_END_01, if ringing { "Decline" } else { "Hang up" }, 44.0)
                .key("hang-up")
                .on_press(|ui: &mut Ui| ask(ui, CallDecline {})),
        );
    motion::row(card, 0)
}

/// The phone's call history. It is asked again by itself when the phone says that the log changed. Without `dials`
/// (Calls is off) the rows only show, since calling needs Calls.
fn history(ui: &Ui, look: Look, log: &Load<Log>, now: Millis, dials: bool) -> Vec<El> {
    let state = ui.page::<Calls>();
    let answer = match log {
        Load::Loading => return vec![el().w_full().pt(16.0).child(look.skeleton(Skeleton::Rows, 6))],
        Load::Failed(why) => {
            let why = state.refused.as_ref().unwrap_or(why);
            let body = if why.code == "denied" {
                "Turn on Call history in Settings > Computers on the phone.".to_owned()
            } else {
                phone_error_words(&why.code, &why.msg, Some(CalllogList::T), ui.phone_name()).text
            };
            let label = if state.waiting { "Trying again…" } else { "Try again" };
            let again = look.pill(label).key("history-retry").press_if(!state.waiting, retry);
            return vec![look.empty("Could not load call history", &body, Some(again))];
        }
        Load::Ready(answer) => answer,
    };
    let missed = state.missed;
    let filter =
        look.segmented("calls-filter", "Show", missed, [Choice::new(false, "All"), Choice::new(true, "Missed")], |ui, _, missed| {
            page(ui).missed = missed;
        });
    let days = state.days(answer, now);
    let mut body = vec![el().w(228.0).px(4.0).pt(16.0).child(filter.w_full())];
    if days.is_empty() {
        body.push(look.empty(if missed { "No missed calls" } else { "No calls yet" }, "", None));
    }
    let tint = format!("{look:?}");
    body.extend(days.iter().map(|day| {
        memo(format!("day-{}", day.day), (&day.rows, dials, &tint), || {
            let rows = day.rows.iter().enumerate();
            let rows = rows.map(|(i, row)| motion::row(history_row(look, row, dials).key(format!("call-{}", row.key)), i));
            look.group(&day.day, rows)
        })
    }));
    body
}

fn retry(ui: &mut Ui, _: &mut Tx) {
    if std::mem::replace(&mut page(ui).waiting, true) {
        return;
    }
    ui.request(HISTORY, |ui, _, answer| {
        page(ui).waiting = false;
        page(ui).refused = match answer {
            Ok(answer) => {
                ui.write_query(&HISTORY, |_| answer);
                None
            }
            Err(why) => Some(why),
        };
    });
}

fn history_row(look: Look, call: &CallRow, dials: bool) -> El {
    let who = call_title(call.name.as_deref(), &call.number, call.hidden).to_owned();
    let title = if call.count > 1 { format!("{who} ({})", call.count) } else { who.clone() };
    let sub = format!("{} · {}", call_line(call.kind, call.video, call.duration), call.at);
    if call.hidden || !dials {
        return look.row(title).detail(sub).el();
    }
    let ink = if is_missed(call.kind) { look.ink_at(0.7) } else { look.muted };
    let title = look.text(15.0, title).w_full();
    let title = if call.fresh { title.font(look.weight(15.0, 600.0)) } else { title };
    let (to, text_to) = ((call.number.clone(), call.name.clone()), (call.number.clone(), call.name.clone()));
    let main = col()
        .key(format!("dial-{}", call.key))
        .grow(1.0)
        .min_w(0.0)
        .gap(2.0)
        .px(18.0)
        .py(10.0)
        .role("button")
        .help(format!("Call {who}"))
        .hover_fill(look.ink_at(0.04))
        .press_fill(look.ink_at(0.07))
        .on_press(move |ui: &mut Ui| dial(ui, to.0.clone(), to.1.clone()))
        .child(title)
        .child(look.text(12.5, sub).color(ink).w_full());
    let text = el()
        .key(format!("text-{}", call.key))
        .px(10.0)
        .py(4.0)
        .radius(14.0)
        .role("button")
        .hover_group()
        .on_press(move |ui: &mut Ui| {
            let (address, name) = text_to.clone();
            ui.act(WindowKind::Main, Action::TextBack { address, name });
        })
        .child(look.text(13.0, "Text").color(look.ink_at(0.5)).group_color(look.ink));
    row()
        .w_full()
        .min_h(54.0)
        .gap(4.0)
        .pr(12.0)
        .center_y()
        .child(main)
        .child(text)
        .child(look.icon(&CALL_02, 18.0).color(look.ink_at(0.5)).a11y_hidden())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_can_be_dialled() {
        for words in ["+33 6 12 34 56 78", "112", "(0)", "040-123"] {
            assert_eq!(is_number(words), words != "(0)", "{words}");
        }
        for words in ["", "12", "+", "12a", "Maya", "12.5"] {
            assert!(!is_number(words), "{words}");
        }
    }
}
