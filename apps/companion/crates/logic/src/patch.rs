//! Putting what the phone pushes into lists already on screen, so a new text or call does not mean
//! asking the phone for the whole list again. Each gives `None` when it cannot be sure, and the
//! caller then asks the phone.

use std::cmp::Reverse;
use std::collections::{HashMap, HashSet};

use calm_types::Millis;
use calm_types::protocol::{CallLogEntry, SmsMessage, SmsThread};

use crate::textmatch::utf16_prefix;

/// A stored message: one the phone has an id and a thread for. A text it could not find in its
/// store yet has neither.
fn stored(message: &SmsMessage) -> bool {
    !message.id.is_empty() && !message.thread_id.is_empty() && message.thread_id != "0"
}

/// What the phone's thread list shows for a message: its words, else what it carries.
pub fn snippet_of(message: &SmsMessage) -> &str {
    if message.mms != Some(true) || !message.body.trim().is_empty() {
        return utf16_prefix(&message.body, 200);
    }
    let mime = message.parts.iter().flatten().next().map_or("", |part| &part.mime);
    match mime {
        _ if message.waiting == Some(true) => "Picture message",
        "" => "Picture message",
        _ if mime.starts_with("image/") => "Photo",
        _ if mime.starts_with("video/") => "Video",
        _ if mime.starts_with("audio/") => "Audio",
        _ if mime.contains("vcard") => "Contact",
        _ => "Attachment",
    }
}

/// The thread list with `message` as its thread's newest, moved up to its place.
pub fn threads_with(threads: &[SmsThread], message: &SmsMessage) -> Option<Vec<SmsThread>> {
    if !stored(message) {
        return None;
    }
    let index = threads.iter().position(|t| t.thread_id == message.thread_id)?;
    // Not newer than what the list has: already in it, or an MMS downloaded late.
    if message.time <= threads[index].time {
        return None;
    }
    let mut next = threads.to_vec();
    let mut thread = next.remove(index);
    thread.snippet = snippet_of(message).to_owned();
    thread.time = message.time;
    thread.unread |= !message.out;
    let at = next.iter().position(|t| t.time <= message.time).unwrap_or(next.len());
    next.insert(at, thread);
    Some(next)
}

/// One thread's newest messages with `message` in, newest first, at most `limit`.
pub fn messages_with(messages: &[SmsMessage], message: &SmsMessage, limit: usize) -> Option<Vec<SmsMessage>> {
    if !stored(message) {
        return None;
    }
    let mut next = messages.to_vec();
    if !messages.iter().any(|m| m.id == message.id) {
        next.push(message.clone());
        next.sort_by_key(|m| Reverse(m.time));
        next.truncate(limit);
    }
    Some(next)
}

/// How many of the newest calls an update asks for again, to catch ones seen or deleted since.
pub const CALL_WINDOW: usize = 20;

/// The time an update asks `calllog.list` from: that of the [`CALL_WINDOW`]th newest call. `None` with none to go by.
pub fn call_window_start(calls: &[CallLogEntry]) -> Option<Millis> {
    calls.iter().take(CALL_WINDOW).map(|c| c.time).min().filter(|&start| start > 0)
}

/// Newest first, each call once, at most `limit`.
fn in_order<'a>(calls: impl Iterator<Item = &'a CallLogEntry>, limit: usize) -> Vec<CallLogEntry> {
    let mut calls: Vec<_> = calls.collect();
    calls.sort_by_key(|c| Reverse(c.time));
    let mut seen = HashSet::new();
    calls.into_iter().filter(|c| seen.insert(&c.call_id)).take(limit).cloned().collect()
}

/// The kept call list with the phone's answer to `calllog.list` from `after` in place of its calls
/// from then on. A phone that does not know `after` sends its whole list, which then stands as is.
/// `None` when the answer cannot say what changed (nothing in the window changed, so it was an
/// older call; or the window is empty or full), and the whole list should be asked for.
pub fn merge_calls(kept: &[CallLogEntry], fresh: &[CallLogEntry], after: Millis, limit: usize) -> Option<Vec<CallLogEntry>> {
    if fresh.iter().any(|c| c.time < after) {
        return Some(in_order(fresh.iter(), limit));
    }
    if fresh.is_empty() || fresh.len() >= limit {
        return None;
    }
    let by_id =
        |calls: &mut dyn Iterator<Item = &'_ CallLogEntry>| calls.map(|c| (c.call_id.clone(), c.clone())).collect::<HashMap<_, _>>();
    let answer = by_id(&mut fresh.iter());
    if by_id(&mut kept.iter().filter(|c| c.time >= after)) == answer {
        return None;
    }
    let older = kept.iter().filter(|c| c.time < after && !answer.contains_key(&c.call_id));
    Some(in_order(fresh.iter().chain(older), limit))
}

#[cfg(test)]
mod tests {
    use calm_types::protocol::{CallLogType, MmsPart};

    use super::*;
    use crate::testing::thread;

    fn text(id: &str, thread_id: &str, time: Millis) -> SmsMessage {
        SmsMessage {
            id: id.into(),
            thread_id: thread_id.into(),
            address: "+1 555 0102".into(),
            body: "hello".into(),
            time,
            out: false,
            mms: None,
            parts: None,
            recipients: None,
            name: None,
            waiting: None,
        }
    }

    fn list() -> [SmsThread; 3] {
        [thread("1", 400, false), thread("2", 300, false), thread("3", 200, false)]
    }

    fn ids(threads: &[SmsThread]) -> Vec<&str> {
        threads.iter().map(|t| t.thread_id.as_str()).collect()
    }

    #[test]
    fn a_new_text_moves_its_thread_to_its_place_with_the_new_words() {
        let next = threads_with(&list(), &text("900", "2", 500)).unwrap();
        assert_eq!(ids(&next), ["2", "1", "3"]);
        assert_eq!(next[0], SmsThread { snippet: "hello".into(), unread: true, ..thread("2", 500, false) });
        assert_eq!(ids(&threads_with(&list(), &text("900", "3", 350)).unwrap()), ["1", "3", "2"]);
        let sent = SmsMessage { out: true, ..text("900", "2", 500) };
        assert!(!threads_with(&list(), &sent).unwrap()[0].unread);
    }

    #[test]
    fn a_text_the_list_can_not_place_needs_the_phone() {
        let cases = [
            ("a new conversation", text("900", "9", 500)),
            ("not stored on the phone yet", text("", "0", 500)),
            ("without an id", text("", "2", 500)),
            ("already in the list", text("900", "2", 300)),
        ];
        for (why, message) in cases {
            assert_eq!(threads_with(&list(), &message), None, "{why}");
        }
    }

    #[test]
    fn an_open_conversation_takes_a_new_text_once_within_the_page_size() {
        let messages = [text("3", "2", 300), text("2", "2", 200), text("1", "2", 100)];
        let next = messages_with(&messages, &text("4", "2", 400), 3).unwrap();
        assert_eq!(next.iter().map(|m| m.id.as_str()).collect::<Vec<_>>(), ["4", "3", "2"]);
        assert_eq!(messages_with(&messages, &text("3", "2", 300), 50).unwrap(), messages);
        assert_eq!(messages_with(&messages, &text("", "2", 400), 50), None);
    }

    #[test]
    fn a_picture_text_shows_what_it_carries_when_it_has_no_words() {
        let long = SmsMessage { body: "x".repeat(300), ..text("1", "2", 1) };
        assert_eq!(snippet_of(&long).len(), 200);
        let mms = |body: &str, mime: Option<&str>| SmsMessage {
            mms: Some(true),
            body: body.into(),
            parts: mime.map(|mime| vec![MmsPart { part_id: "1".into(), mime: mime.into(), name: None }]),
            ..text("1", "2", 1)
        };
        let cases = [
            ("", Some("image/jpeg"), "Photo"),
            (" ", Some("video/mp4"), "Video"),
            ("", Some("audio/amr"), "Audio"),
            ("", Some("text/x-vcard"), "Contact"),
            ("", Some("application/pdf"), "Attachment"),
            ("", None, "Picture message"),
            ("Look", Some("image/jpeg"), "Look"),
        ];
        for (body, mime, shown) in cases {
            assert_eq!(snippet_of(&mms(body, mime)), shown);
        }
        assert_eq!(snippet_of(&SmsMessage { waiting: Some(true), ..mms("", Some("image/png")) }), "Picture message");
    }

    fn call(id: i64, time: Millis) -> CallLogEntry {
        CallLogEntry {
            call_id: id.to_string(),
            number: "555".into(),
            name: None,
            kind: CallLogType::In,
            time,
            duration: 0,
            new: None,
            hidden: None,
            video: None,
        }
    }

    /// Newest first, like the phone sends them: ids 30 to 1 at times 3000 to 100.
    fn kept() -> Vec<CallLogEntry> {
        (1..=30).rev().map(|id| call(id, id * 100)).collect()
    }

    const AFTER: Millis = 1100;

    fn window() -> Vec<CallLogEntry> {
        kept().into_iter().filter(|c| c.time >= AFTER).collect()
    }

    fn call_ids(calls: &[CallLogEntry]) -> Vec<&str> {
        calls.iter().map(|c| c.call_id.as_str()).collect()
    }

    #[test]
    fn an_update_asks_for_the_newest_few_calls_again() {
        assert_eq!(call_window_start(&kept()), Some(AFTER));
        assert_eq!(call_window_start(&kept()[..3]), Some(2800));
        assert_eq!(call_window_start(&[]), None);
    }

    #[test]
    fn a_new_call_joins_the_top_and_the_list_keeps_its_size() {
        let fresh = [vec![call(32, 3200), call(31, 3100)], window()].concat();
        let merged = merge_calls(&kept(), &fresh, AFTER, 200).unwrap();
        assert_eq!((merged.len(), call_ids(&merged)[0], call_ids(&merged)[31]), (32, "32", "1"));
        assert_eq!(call_ids(&merge_calls(&kept(), &fresh, AFTER, 30).unwrap())[28..], ["4", "3"]);
    }

    #[test]
    fn a_call_seen_or_deleted_in_the_window_changes_in_place() {
        let mut fresh = window();
        fresh.remove(1);
        fresh[0].new = Some(true);
        let merged = merge_calls(&kept(), &fresh, AFTER, 200).unwrap();
        assert_eq!((merged.len(), call_ids(&merged)[1], merged[0].new), (29, "28", Some(true)));
    }

    #[test]
    fn an_answer_that_does_not_say_what_changed_asks_for_everything() {
        assert_eq!(merge_calls(&kept(), &window(), AFTER, 200), None);
        assert_eq!(merge_calls(&kept(), &[], AFTER, 200), None);
        let full: Vec<_> = (40..45).map(|id| call(id, 5000 + id)).collect();
        assert_eq!(merge_calls(&kept(), &full, AFTER, 5), None);
    }

    #[test]
    fn a_phone_that_ignores_after_sends_its_whole_list_which_stands_once_per_call() {
        let rest = kept().into_iter().filter(|c| c.call_id != "5").collect();
        let whole = [vec![call(31, 3100)], rest, vec![call(31, 3100)]].concat();
        let merged = merge_calls(&kept(), &whole, AFTER, 200).unwrap();
        assert_eq!((merged.len(), call_ids(&merged)[0], call_ids(&merged)[1]), (30, "31", "30"));
        assert!(!call_ids(&merged).contains(&"5"));
    }
}
