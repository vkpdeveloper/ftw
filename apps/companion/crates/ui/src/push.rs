//! Keeping what is on screen true while the phone changes: new texts and calls go into their lists in place,
//! lists most pages open with are fetched ahead, and what shows is fresh again when the window comes back
//! (`renderer/lib/calm.ts`, `reads.ts`).

use std::rc::Rc;
use std::time::Duration;

use calm_logic::reads::{THREADS, storage_key};
use calm_logic::readstate::{ReadMarks, apply_reads, with_threads_read};
use calm_logic::{notifseen, patch};
use calm_types::bridge::Refused;
use calm_types::protocol::{Contact, Feature, SmsMessage, SmsThread};
use calm_types::requests::*;
use calm_types::{PushEvent, Snapshot, WindowKind};
use rune::Tx;

use crate::timers::TimerId;
use crate::{Load, Ui};

/// After the host's own burst of requests on connect.
const WARM_DELAY: Duration = Duration::from_millis(1500);
const SEARCH_DELAY: Duration = Duration::from_millis(220);

/// Call log changes are looked at one at a time: `again` when one more came while the phone was asked.
#[derive(Default)]
pub(crate) struct CalllogRun {
    asking: bool,
    again: bool,
}

/// The text threads with the ones read here shown read, and what they were made from, to know when to make them again.
pub(crate) struct ReadHere {
    answer: Rc<Threads>,
    marks: ReadMarks,
    shown: Rc<Threads>,
}

impl Ui {
    /// The phone in view changed, or came back.
    pub(crate) fn follow_phone(&mut self, before: &Snapshot, tx: &mut Tx) {
        let Some(phone) = self.phone() else { return };
        let id = phone.id.clone();
        let was = before.phone.as_ref().filter(|was| was.id == id);
        if was.is_none() {
            self.reads.load(&id, self.prefs.get(&storage_key(&id)));
        }
        if !self.connected() || was.is_some_and(|was| was.connected) {
            return;
        }
        self.images.retry_missing();
        // Not left for the next frame: a hidden bar, whose icons these may be, has none.
        self.settle_images();
        self.refresh_shown(None, false);
        self.after(tx, WARM_DELAY, move |ui, _| {
            if !ui.phone().is_some_and(|phone| phone.id == id && phone.connected) {
                return;
            }
            // The same params as the pages, so they find these answers.
            if ui.has(Feature::Apps) {
                ui.warm_and_keep(&AppsList {});
            }
            if ui.has(Feature::Chats) {
                ui.warm_and_keep(&ChatsList {});
            }
            if ui.has(Feature::Sms) {
                ui.warm_and_keep(&THREADS);
            }
            if ui.has(Feature::Photos) {
                ui.warm_and_keep(&PhotosRecent { limit: Some(60), before: None });
            }
            if ui.has(Feature::Phonefiles) {
                ui.warm_and_keep(&FilesRoots {});
            }
        });
    }

    pub(crate) fn follow_push(&mut self, window: WindowKind, event: &PushEvent) {
        // The host sends these to every window; the state is one.
        if window != WindowKind::Main {
            return;
        }
        match event {
            PushEvent::Sms { phone_id, message } => self.on_text(phone_id.as_deref(), message.as_ref()),
            PushEvent::Calllog => self.on_calllog(),
            PushEvent::SmsRead { phone_id, thread_ids } => self.on_read_there(phone_id, thread_ids),
            _ => {}
        }
    }

    /// A new text goes into the thread list and its open conversation in place; what it cannot place is asked for again.
    fn on_text(&mut self, phone_id: Option<&str>, message: Option<&SmsMessage>) {
        let Some(phone) = self.phone().filter(|phone| phone.connected) else { return };
        let ours = phone_id == Some(phone.id.as_str());
        if !message.is_some_and(|message| ours && self.place_text(message)) {
            self.refresh_shown(Some(&[SmsThreads::T, SmsMessages::T]), true);
        }
    }

    fn place_text(&mut self, message: &SmsMessage) -> bool {
        let lists = self.answers::<SmsThreads>().into_iter().filter_map(|(params, data, _)| Some((params, data?)));
        let threads: Option<Vec<_>> = lists.map(|(params, data)| Some((params, patch::threads_with(&data.threads, message)?))).collect();
        let open = self
            .answers::<SmsMessages>()
            .into_iter()
            .filter(|(params, ..)| params.before.is_none() && params.thread_id == message.thread_id)
            .filter_map(|(params, data, _)| Some((params, data?)));
        let messages: Option<Vec<_>> = open
            .map(|(params, data)| {
                let limit = params.limit.unwrap_or(50) as usize;
                Some((params, patch::messages_with(&data.messages, message, limit)?))
            })
            .collect();
        let (Some(threads), Some(messages)) = (threads.filter(|lists| !lists.is_empty()), messages) else { return false };
        for (params, threads) in threads {
            self.write_query(&params, |_| Threads { threads });
        }
        for (params, messages) in messages {
            self.write_query(&params, |_| Messages { messages });
        }
        true
    }

    /// The call log changed: asks the phone only for its newest calls and merges them into the list on
    /// screen. Falls back to the whole list when that can't say what changed, or nothing shows one.
    fn on_calllog(&mut self) {
        if !self.connected() {
            return;
        }
        if self.calllog.asking {
            self.calllog.again = true;
            return;
        }
        let shown = self.answers::<CalllogList>().into_iter().find_map(|(params, data, shown)| {
            let data = data.filter(|_| shown && params.before.is_none() && params.after.is_none())?;
            Some((params, patch::call_window_start(&data.calls)?))
        });
        let Some((params, after)) = shown else { return self.refresh_shown(Some(&[CalllogList::T]), true) };
        let limit = params.limit.unwrap_or(100);
        let phone = self.phone().map(|phone| phone.id.clone());
        self.calllog.asking = true;
        self.request(CalllogList { before: None, after: Some(after), limit: Some(limit) }, move |ui, _, fresh| {
            ui.calllog.asking = false;
            if ui.phone().map(|phone| &phone.id) == phone.as_ref() {
                let kept = ui.answers::<CalllogList>().into_iter().find(|(kept, ..)| *kept == params).and_then(|(_, data, _)| data);
                let merged =
                    fresh.ok().zip(kept).and_then(|(fresh, kept)| patch::merge_calls(&kept.calls, &fresh.calls, after, limit as usize));
                match merged {
                    Some(calls) => ui.write_query(&params, |_| Calls { calls }),
                    None => ui.refresh_shown(Some(&[CalllogList::T]), true),
                }
            }
            if std::mem::take(&mut ui.calllog.again) {
                ui.on_calllog();
            }
        });
    }

    /// The phone read these threads itself: shown read here at once, then the list is asked for again.
    fn on_read_there(&mut self, phone_id: &str, thread_ids: &[String]) {
        self.reads.read_on_phone(phone_id, thread_ids);
        if self.phone().is_none_or(|phone| phone.id != phone_id) {
            return;
        }
        for (params, data, _) in self.answers::<SmsThreads>() {
            if let Some(threads) = data.and_then(|data| with_threads_read(&data.threads, thread_ids)) {
                self.write_query(&params, |_| Threads { threads });
            }
        }
        self.refresh_shown(Some(&[SmsThreads::T]), true);
    }

    /// The phone's text threads, with the ones read here shown read. The dock and Messages share this answer, and ask
    /// for it at every draw.
    pub fn threads(&self) -> Load<Threads> {
        let load = self.query(&THREADS);
        let Some(marks) = self.phone().and_then(|phone| self.reads.marks(&phone.id)) else { return load };
        let Some(answer) = load.ready().cloned() else { return load };
        let mut kept = self.read_here.borrow_mut();
        if let Some(was) = kept.as_ref().filter(|was| Rc::ptr_eq(&was.answer, &answer) && was.marks == *marks) {
            return Load::Ready(was.shown.clone());
        }
        let shown = match apply_reads(&answer.threads, marks) {
            Some(threads) => Rc::new(Threads { threads }),
            None => answer.clone(),
        };
        *kept = Some(ReadHere { answer, marks: marks.clone(), shown: shown.clone() });
        Load::Ready(shown)
    }

    /// An open conversation was seen: shown read everywhere here, and asked of the phone when it can.
    /// Call it when its newest text shows and the window has focus; calling it again costs nothing.
    pub fn mark_thread_read(&mut self, tx: &mut Tx, thread: &SmsThread) {
        let Some(id) = self.phone().map(|phone| phone.id.clone()) else { return };
        let marked = self.reads.mark_thread_read(&id, thread, self.has(Feature::ReadSync), tx.unix_ms());
        if marked.changed {
            self.keep_reads(&id);
        }
        if let Some(ask) = marked.ask {
            self.request(ask.request(), move |ui, _, how| {
                ui.reads.answered(&ask, how.err().map(|why| why.code).as_deref());
            });
        }
    }

    /// Marks the phone now agrees with, or that a newer text ended, are dropped.
    pub(crate) fn prune_reads(&mut self, phone_id: &str) {
        let Some(data) = self.answers::<SmsThreads>().into_iter().find_map(|(params, data, _)| data.filter(|_| params == THREADS)) else {
            return;
        };
        if self.phone().is_some_and(|phone| phone.id == phone_id) && self.reads.prune(phone_id, &data.threads, calm_logic::time::now()) {
            self.keep_reads(phone_id);
        }
    }

    fn keep_reads(&mut self, phone_id: &str) {
        self.prefs.set(&storage_key(phone_id), self.reads.stored(phone_id));
    }

    /// The Notifications page is open now, so what is there no longer brings the dock's dot.
    pub fn mark_notifs_seen(&mut self, tx: &Tx) {
        let seen_at = self.notifs_seen_at();
        let mark = notifseen::seen_mark(
            self.phone().into_iter().flat_map(|phone| &phone.notifications).map(|notif| &**notif),
            seen_at,
            tx.unix_ms(),
        );
        if mark > seen_at {
            self.prefs.set(notifseen::SEEN_KEY, Some(mark.to_string()));
        }
    }

    pub fn notifs_seen_at(&self) -> calm_types::Millis {
        notifseen::read_seen_mark(self.prefs.get(notifseen::SEEN_KEY))
    }

    /// The window has focus again: what shows is asked for again unless it is fresh.
    pub(crate) fn window_focused(&mut self) {
        self.refresh_shown(None, false);
    }
}

/// Phone contacts matching a name or number as the person types. Keep one in the page's state and call
/// [`ContactSearch::look`] when the words change.
#[derive(Default)]
pub struct ContactSearch {
    /// `None` until there is something to search.
    pub contacts: Option<Vec<Contact>>,
    /// The phone has not let CalmOS read contacts.
    pub denied: bool,
    timer: Option<TimerId>,
    asked: u32,
}

impl ContactSearch {
    /// `of` finds this search in the state again when the answer comes.
    pub fn look(ui: &mut Ui, tx: &mut Tx, words: &str, of: fn(&mut Ui) -> &mut ContactSearch) {
        let search = of(ui);
        search.asked += 1;
        let asked = search.asked;
        let old = search.timer.take();
        let q = words.trim().to_owned();
        if q.is_empty() {
            search.contacts = None;
        }
        if let Some(old) = old {
            ui.cancel(old);
        }
        if q.is_empty() {
            return;
        }
        let timer = ui.after(tx, SEARCH_DELAY, move |ui, _| {
            ui.request(ContactsSearch { q }, move |ui, _, found: Result<Contacts, Refused>| {
                let search = of(ui);
                if search.asked != asked {
                    return;
                }
                search.denied = found.as_ref().is_err_and(|why| why.code == "denied");
                search.contacts = Some(found.map(|found| found.contacts).unwrap_or_default());
            });
        });
        of(ui).timer = Some(timer);
    }
}
