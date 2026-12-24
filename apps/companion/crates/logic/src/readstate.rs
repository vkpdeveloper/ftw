//! Which text threads were read on the computer.
//!
//! The phone's own count of unread texts is the truth, but only the default texting app can change
//! it. So the computer keeps its own mark when a thread is read here: a thread stays read while no
//! text has come in since. A newer text, or the phone saying the thread is read, ends the mark.

use std::collections::BTreeMap;

use calm_types::Millis;
use calm_types::protocol::{SmsMessage, SmsThread};
use serde::{Deserialize, Serialize};
use serde_json::Value;

/// `time` is the thread's newest text when it was read (a newer text ends the mark), `at` is when
/// it was read here (old marks are dropped by it).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct ReadMark {
    pub time: Millis,
    pub at: Millis,
}

/// Thread id to its mark.
pub type ReadMarks = BTreeMap<String, ReadMark>;

/// Marks older than this are dropped, so the store stays small.
pub const READ_MARK_DAYS: i64 = 30;

fn read_where(threads: &[SmsThread], read: impl Fn(&SmsThread) -> bool) -> Option<Vec<SmsThread>> {
    if !threads.iter().any(|t| t.unread && read(t)) {
        return None;
    }
    Some(threads.iter().map(|t| SmsThread { unread: t.unread && !read(t), ..t.clone() }).collect())
}

/// `threads` with the ones read here shown read, unless a text came in after. `None` when nothing changes.
pub fn apply_reads(threads: &[SmsThread], marks: &ReadMarks) -> Option<Vec<SmsThread>> {
    read_where(threads, |t| marks.get(&t.thread_id).is_some_and(|mark| t.time <= mark.time))
}

/// `threads` with `ids` read: the phone said they were read there. `None` when nothing changes.
pub fn with_threads_read(threads: &[SmsThread], ids: &[String]) -> Option<Vec<SmsThread>> {
    read_where(threads, |t| ids.contains(&t.thread_id))
}

/// Marks `thread` read as of its newest text. False when it already was.
pub fn mark_read(marks: &mut ReadMarks, thread: &SmsThread, now: Millis) -> bool {
    if marks.get(&thread.thread_id).is_some_and(|mark| mark.time >= thread.time) {
        return false;
    }
    marks.insert(thread.thread_id.clone(), ReadMark { time: thread.time, at: now });
    true
}

/// Drops the marks that no longer matter: the phone shows the thread read, a newer text came in, or
/// the mark was made long ago. Threads not listed keep theirs until it is old. True when any went.
pub fn prune_reads(marks: &mut ReadMarks, threads: &[SmsThread], now: Millis) -> bool {
    let before = marks.len();
    let oldest = now - READ_MARK_DAYS * 86_400_000;
    marks.retain(|id, mark| {
        let ended = threads.iter().find(|t| t.thread_id == *id).is_some_and(|t| !t.unread || t.time > mark.time);
        mark.at >= oldest && !ended
    });
    marks.len() != before
}

/// Marks as stored; anything else in storage (an older shape, a bad value) is left out.
pub fn read_marks_from(stored: &str) -> ReadMarks {
    let Ok(Value::Object(stored)) = serde_json::from_str(stored) else { return ReadMarks::new() };
    stored.into_iter().filter_map(|(id, mark)| Some((id, serde_json::from_value(mark).ok()?))).collect()
}

/// Whether texts on screen (those of `shown_thread`, the newest at `newest`) show `thread` as the
/// list has it now, so it can count as read. Texts from an earlier answer, kept on screen while a
/// newer one loads, miss a text that just came in, so they don't count yet.
pub fn shows_newest(thread: &SmsThread, shown_thread: &str, newest: Option<Millis>) -> bool {
    shown_thread == thread.thread_id && newest.is_some_and(|newest| newest >= thread.time)
}

pub fn newest_time(messages: &[SmsMessage]) -> Option<Millis> {
    messages.iter().map(|m| m.time).max()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::thread;

    const DAY: Millis = 86_400_000;
    const NOW: Millis = 1_000 * DAY;

    fn marks(list: &[(&str, Millis, Millis)]) -> ReadMarks {
        list.iter().map(|&(id, time, at)| (id.to_owned(), ReadMark { time, at })).collect()
    }

    #[test]
    fn a_thread_read_here_shows_read_until_a_newer_text_comes_in() {
        let mut kept = ReadMarks::new();
        assert!(mark_read(&mut kept, &thread("1", 100, true), 5_000));
        assert!(!apply_reads(&[thread("1", 100, true)], &kept).unwrap()[0].unread);
        assert_eq!(apply_reads(&[thread("1", 101, true)], &kept), None);
        assert_eq!(apply_reads(&[thread("1", 100, false), thread("2", 100, true)], &kept), None);
    }

    #[test]
    fn marking_again_keeps_the_newest_time() {
        let mut kept = marks(&[("1", 200, 1_000)]);
        assert!(!mark_read(&mut kept, &thread("1", 100, true), 2_000));
        assert!(mark_read(&mut kept, &thread("1", 300, true), 3_000));
        assert_eq!(kept, marks(&[("1", 300, 3_000)]));
    }

    #[test]
    fn only_marks_in_the_stored_shape_are_read_back() {
        assert_eq!(read_marks_from(r#"{"1":{"time":100,"at":200},"2":300,"3":{"time":"x","at":1}}"#), marks(&[("1", 100, 200)]));
        assert_eq!(read_marks_from("null"), ReadMarks::new());
        assert_eq!(read_marks_from("{oops"), ReadMarks::new());
    }

    #[test]
    fn a_mark_goes_once_the_phone_agrees_or_a_newer_text_came() {
        let t = NOW - 60_000;
        let mut kept = marks(&[("1", t, t), ("2", t, t), ("3", t, t)]);
        assert!(prune_reads(&mut kept, &[thread("1", t, false), thread("2", t + 50, true), thread("3", t, true)], NOW));
        assert_eq!(kept, marks(&[("3", t, t)]));
        assert!(!prune_reads(&mut kept, &[], NOW));
    }

    #[test]
    fn a_marks_age_counts_from_the_reading_not_the_text() {
        let text = NOW - 40 * DAY;
        let mut kept = marks(&[("4", text, NOW)]);
        assert!(!prune_reads(&mut kept, &[thread("4", text, true)], NOW + DAY));
        assert!(prune_reads(&mut kept, &[thread("4", text, true)], NOW + (READ_MARK_DAYS + 1) * DAY));
    }

    #[test]
    fn threads_read_on_the_phone_show_read_at_once() {
        let threads = [thread("1", 100, true), thread("2", 100, true), thread("3", 100, false)];
        let next = with_threads_read(&threads, &["1".into(), "3".into()]).unwrap();
        assert_eq!(next.iter().map(|t| t.unread).collect::<Vec<_>>(), [false, true, false]);
        assert_eq!(with_threads_read(&threads, &["3".into(), "7".into()]), None);
    }

    #[test]
    fn a_conversation_counts_as_read_only_once_its_newest_text_shows() {
        let t = thread("1", 100, true);
        assert!(shows_newest(&t, "1", Some(100)));
        // The thread list is behind the texts: what shows still covers it.
        assert!(shows_newest(&t, "1", Some(120)));
        assert!(!shows_newest(&t, "1", Some(99)));
        assert!(!shows_newest(&t, "2", Some(200)));
        assert!(!shows_newest(&t, "1", None));
    }
}
