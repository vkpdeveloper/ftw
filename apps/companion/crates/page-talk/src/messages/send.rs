//! Sending a text, and catching up with the phone after it.

use std::path::PathBuf;
use std::time::Duration;

use calm_logic::outbox::held_text;
use calm_logic::reads::THREADS;
use calm_logic::texts::{MAX_ATTACHMENTS, split_addresses};
use calm_types::action::Sent;
use calm_types::bridge::{Held, HeldSend, Refused};
use calm_types::protocol::Feature;
use calm_types::requests::{MmsSend, Request, SmsSend};
use calm_types::{Action, Millis, WindowKind};
use calm_ui::Ui;
use rune::Tx;

use super::{TEXT_FIELD, first_page, opened, page, talk, talk_made};
use crate::parts::phone_name;

/// The phone takes a text at once but stores it a moment later, and says nothing when it does. So it is asked again
/// a few times after a send.
const FOLLOW_UPS: [Duration; 4] = [Duration::ZERO, Duration::from_millis(1500), Duration::from_millis(4000), Duration::from_millis(10_000)];

/// Sent, and maybe not stored by the phone yet.
#[derive(Clone, Debug, PartialEq)]
pub struct Outgoing {
    pub id: String,
    pub body: String,
    pub time: Millis,
    pub pictures: usize,
}

fn follow_up(ui: &mut Ui, tx: &mut Tx, thread_id: Option<String>, threads: bool) {
    for wait in FOLLOW_UPS {
        let id = thread_id.clone();
        ui.after(tx, wait, move |ui, _| {
            if let Some(id) = &id {
                ui.reload(&first_page(id));
            }
            if threads {
                ui.reload(&THREADS);
            }
        });
    }
}

/// Adds files for the next text, each once and at most as many as one text carries.
pub fn attach(ui: &mut Ui, tx: &mut Tx, paths: Vec<PathBuf>) {
    let attached = &mut talk(ui).attached;
    for path in paths {
        if !attached.contains(&path) {
            attached.push(path);
        }
    }
    if attached.len() > MAX_ATTACHMENTS {
        attached.truncate(MAX_ATTACHMENTS);
        ui.toast(tx, format!("A picture text can carry {MAX_ATTACHMENTS} files at most"));
    }
    tx.animated();
}

pub fn send(ui: &mut Ui, tx: &mut Tx) {
    let Some(open) = opened(ui).cloned() else { return };
    let (connected, has_mms, phone) = (ui.connected(), ui.has(Feature::Mms), phone_name(ui).to_owned());
    let talk = talk(ui);
    let body = talk.text.text.trim().to_owned();
    let paths = talk.attached.clone();
    let to = match open.group() {
        Some(people) => people.to_vec(),
        None if open.choosing() => split_addresses(&talk.address.text),
        None => Some(open.thread.address.trim().to_owned()).filter(|to| !to.is_empty()).into_iter().collect(),
    };
    if talk.sending || (body.is_empty() && paths.is_empty()) || to.is_empty() {
        return;
    }
    // One person and only words go as a plain SMS; a group or a picture goes as MMS.
    let mms = to.len() > 1 || !paths.is_empty();
    if mms && !connected {
        return ui.toast(tx, format!("Group and picture texts send only while {phone} is connected"));
    }
    if mms && !has_mms {
        return ui.toast(tx, "Group and picture texts need a newer CalmOS on the phone");
    }
    talk.sending = true;
    let text = Text { made: talk.made, to, body, pictures: paths.len(), mms };
    if mms {
        let (addresses, body) = (text.to.clone(), text.body.clone());
        ui.ask(
            WindowKind::Main,
            |reply| Action::MmsSend { addresses, body, paths, reply },
            move |ui, tx, how: Result<(), Refused>| text.answered(ui, tx, how.map(|()| Sent::Now)),
        );
    } else {
        // Away, a plain text waits for the phone and goes once it is back.
        let send = HeldSend::SmsSend { address: text.to[0].clone(), body: text.body.clone() };
        ui.send_or_hold(WindowKind::Main, send, move |ui, tx, how| text.answered(ui, tx, how));
    }
}

/// A text on its way out.
struct Text {
    /// The conversation it was written in.
    made: u32,
    to: Vec<String>,
    body: String,
    pictures: usize,
    mms: bool,
}

impl Text {
    fn answered(self, ui: &mut Ui, tx: &mut Tx, how: Result<Sent, Refused>) {
        let showing = talk(ui).made == self.made;
        if let Some(talk) = talk_made(ui, self.made) {
            talk.sending = false;
            if how.is_ok() {
                talk.text.replace_text("");
                talk.attached.clear();
            }
        }
        if showing {
            tx.focus(TEXT_FIELD, false);
        }
        match how {
            Ok(Sent::Now) => self.went(ui, tx),
            // It shows with the texts that wait for the phone.
            Ok(Sent::Held) => tx.animated(),
            Err(why) => ui.fail(tx, &why, Some(if self.mms { MmsSend::T } else { SmsSend::T })),
        }
    }

    fn went(self, ui: &mut Ui, tx: &mut Tx) {
        let time = tx.unix_ms();
        let Some(talk) = talk_made(ui, self.made) else { return follow_up(ui, tx, None, true) };
        let id = format!("{time}-{}", talk.outbox.len());
        talk.outbox.push(Outgoing { id, body: self.body, time, pictures: self.pictures });
        let thread_id = talk.thread_id.clone();
        if thread_id.is_none() {
            page(ui).sent_to = Some((self.made, self.to));
        }
        follow_up(ui, tx, thread_id, true);
        to_newest(ui, tx, self.made);
    }
}

/// Shows the text that was just sent, wherever the conversation was scrolled to.
fn to_newest(ui: &mut Ui, tx: &mut Tx, made: u32) {
    tx.animated();
    if talk(ui).made == made {
        tx.scroll_to_bottom("texts");
    }
}

/// A text that waited for the phone went. If it is from the open conversation it stays there as one just sent.
pub fn held_went(ui: &mut Ui, tx: &mut Tx, held: &Held) {
    if !opened(ui).is_some_and(|open| open.takes(&held.send)) {
        return;
    }
    let time = tx.unix_ms();
    let talk = talk(ui);
    talk.outbox.push(Outgoing { id: held.id.clone(), body: held_text(&held.send).to_owned(), time, pictures: 0 });
    let thread_id = talk.thread_id.clone();
    follow_up(ui, tx, thread_id, false);
    tx.animated();
}
