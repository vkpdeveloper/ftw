//! Read state for texts, shared by Messages and the dock so they agree. Reading a conversation here
//! marks it read on the computer at once (kept per phone, so it lasts across restarts) and, when
//! the phone lists readSync, asks the phone to mark it read there too.

use std::collections::{HashMap, HashSet};

use calm_types::Millis;
use calm_types::protocol::SmsThread;
use calm_types::requests::{SmsRead, SmsThreads};

use crate::readstate::{ReadMarks, mark_read, prune_reads, read_marks_from};

/// The thread list the dock and Messages ask for, so they share one answer.
pub const THREADS: SmsThreads = SmsThreads { limit: Some(60) };

/// Where a phone's marks are kept.
pub fn storage_key(phone_id: &str) -> String {
    format!("calmos.reads.{phone_id}")
}

/// An `sms.read` on its way to the phone; hand it back to [`Reads::answered`].
#[derive(Clone, Debug, PartialEq, Eq, Hash)]
pub struct ReadAsk {
    phone_id: String,
    thread_id: String,
    time: Millis,
}

impl ReadAsk {
    pub fn request(&self) -> SmsRead {
        SmsRead { thread_id: self.thread_id.clone() }
    }
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Marked {
    /// The marks changed: keep [`Reads::stored`] and draw again.
    pub changed: bool,
    pub ask: Option<ReadAsk>,
}

#[derive(Debug, Default)]
pub struct Reads {
    marks: HashMap<String, ReadMarks>,
    /// Already asked of the phone, by thread and newest text, so a reopened conversation doesn't ask again.
    asked: HashSet<ReadAsk>,
    /// Read here but not yet taken as read by the phone (the ask failed, or is on its way), to the
    /// newest text read. Kept apart from the marks, which show them read here already, so a
    /// reopened conversation, or the phone coming back, asks again.
    unsynced: HashMap<(String, String), Millis>,
}

impl Reads {
    /// Takes up what was kept for a phone, once.
    pub fn load(&mut self, phone_id: &str, stored: Option<&str>) {
        if !self.marks.contains_key(phone_id) {
            self.marks.insert(phone_id.to_owned(), stored.map(read_marks_from).unwrap_or_default());
        }
    }

    pub fn marks(&self, phone_id: &str) -> Option<&ReadMarks> {
        self.marks.get(phone_id)
    }

    /// What to keep for a phone; `None` when there is nothing, and the entry goes.
    pub fn stored(&self, phone_id: &str) -> Option<String> {
        let marks = self.marks.get(phone_id).filter(|marks| !marks.is_empty())?;
        serde_json::to_string(marks).ok()
    }

    /// An open conversation was seen: shown read everywhere here, and asked of the phone when it
    /// can. Does nothing for a thread already read on both sides.
    pub fn mark_thread_read(&mut self, phone_id: &str, thread: &SmsThread, can_sync: bool, now: Millis) -> Marked {
        let id = (phone_id.to_owned(), thread.thread_id.clone());
        let pending = self.unsynced.get(&id).copied();
        if !thread.unread && pending.is_none() {
            return Marked::default();
        }
        let changed = thread.unread && mark_read(self.marks.entry(phone_id.to_owned()).or_default(), thread, now);
        if !can_sync {
            return Marked { changed, ask: None };
        }
        let time = pending.map_or(thread.time, |pending| pending.max(thread.time));
        let ask = ReadAsk { phone_id: id.0.clone(), thread_id: id.1.clone(), time };
        if !self.asked.insert(ask.clone()) {
            return Marked { changed, ask: None };
        }
        self.unsynced.insert(id, time);
        Marked { changed, ask: Some(ask) }
    }

    /// How an ask went; `refused` is the phone's code. Best effort: an old phone, or one that can't
    /// reach its texting app, leaves the thread unread there.
    pub fn answered(&mut self, ask: &ReadAsk, refused: Option<&str>) {
        let id = (ask.phone_id.clone(), ask.thread_id.clone());
        let done = match refused {
            None => self.unsynced.get(&id) == Some(&ask.time),
            Some(code) => {
                self.asked.remove(ask);
                // A phone that can't do this at all, or a thread that's gone, is not asked again.
                matches!(code, "unsupported" | "not_found")
            }
        };
        if done {
            self.unsynced.remove(&id);
        }
    }

    /// Whether the phone refused to mark a thread read that it is still to be asked about.
    pub fn refused(&self, phone_id: &str) -> bool {
        self.unsynced.iter().any(|((phone, thread), &time)| {
            phone == phone_id && !self.asked.contains(&ReadAsk { phone_id: phone.clone(), thread_id: thread.clone(), time })
        })
    }

    /// The phone read these threads itself. The caller shows them read and asks for the list again.
    pub fn read_on_phone(&mut self, phone_id: &str, thread_ids: &[String]) {
        self.unsynced.retain(|(phone, thread), _| phone != phone_id || !thread_ids.contains(thread));
    }

    /// A fresh thread list came: marks the phone agrees with, or a newer text ended, are dropped.
    pub fn prune(&mut self, phone_id: &str, threads: &[SmsThread], now: Millis) -> bool {
        self.marks.get_mut(phone_id).is_some_and(|marks| prune_reads(marks, threads, now))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::thread;

    #[test]
    fn a_thread_is_asked_of_the_phone_once_per_newest_text() {
        let mut reads = Reads::default();
        reads.load("p", None);
        let first = reads.mark_thread_read("p", &thread("1", 100, true), true, 1);
        assert!(first.changed);
        assert_eq!(first.ask.as_ref().unwrap().request().thread_id, "1");
        assert_eq!(reads.mark_thread_read("p", &thread("1", 100, true), true, 2), Marked::default());
        assert!(reads.mark_thread_read("p", &thread("1", 150, true), true, 3).ask.is_some());
        assert!(!reads.mark_thread_read("p", &thread("2", 100, false), true, 4).changed);
    }

    #[test]
    fn a_failed_ask_goes_again_though_the_thread_shows_read_here() {
        let mut reads = Reads::default();
        let ask = reads.mark_thread_read("p", &thread("1", 100, true), true, 1).ask.unwrap();
        assert!(!reads.refused("p"), "on its way");
        reads.answered(&ask, Some("offline"));
        assert!(reads.refused("p") && !reads.refused("another"));
        let again = reads.mark_thread_read("p", &thread("1", 100, false), true, 2);
        assert_eq!(again, Marked { changed: false, ask: Some(ask.clone()) });
        reads.answered(&ask, None);
        assert!(!reads.refused("p"));
        assert_eq!(reads.mark_thread_read("p", &thread("1", 100, false), true, 3).ask, None);
    }

    #[test]
    fn nothing_is_asked_again_of_a_phone_that_can_not_or_that_read_it_itself() {
        let mut reads = Reads::default();
        for (id, code) in [("1", "unsupported"), ("2", "not_found")] {
            let ask = reads.mark_thread_read("p", &thread(id, 100, true), true, 1).ask.unwrap();
            reads.answered(&ask, Some(code));
            assert_eq!(reads.mark_thread_read("p", &thread(id, 100, false), true, 2).ask, None);
        }
        let ask = reads.mark_thread_read("p", &thread("3", 100, true), true, 1).ask.unwrap();
        reads.answered(&ask, Some("offline"));
        reads.read_on_phone("p", &["3".into()]);
        assert_eq!(reads.mark_thread_read("p", &thread("3", 100, false), true, 2).ask, None);
    }

    #[test]
    fn marks_outlast_a_restart_and_leave_nothing_behind_when_done() {
        let mut reads = Reads::default();
        assert_eq!(reads.mark_thread_read("p", &thread("1", 100, true), false, 7), Marked { changed: true, ask: None });
        let kept = reads.stored("p").unwrap();
        assert_eq!(kept, r#"{"1":{"time":100,"at":7}}"#);
        let mut next = Reads::default();
        next.load("p", Some(&kept));
        assert_eq!(next.marks("p"), reads.marks("p"));
        assert!(next.prune("p", &[thread("1", 100, false)], 8));
        assert_eq!(next.stored("p"), None);
    }
}
