//! The texts of a conversation loaded so far: the newest page, which the phone keeps true, and older ones above it.

use std::collections::HashSet;
use std::rc::Rc;

use calm_types::protocol::SmsMessage;
use calm_types::requests::Messages as Texts;

/// How many texts are asked for at a time.
pub const PAGE: u32 = 80;

#[derive(Default)]
pub struct Loaded {
    /// Oldest first.
    pub texts: Vec<SmsMessage>,
    /// The answer that `texts` ends with.
    newest: Option<Rc<Texts>>,
    /// Goes up with every change.
    pub version: u32,
    pub asking: bool,
    /// The conversation's first text is among them.
    pub from_start: bool,
}

fn in_order(texts: &[SmsMessage]) -> Vec<SmsMessage> {
    let mut texts = texts.to_vec();
    texts.sort_by_key(|text| text.time);
    texts
}

impl Loaded {
    /// The newest page as the phone has it now. Older texts loaded before stay above it while the two still meet.
    pub fn take_newest(&mut self, answer: &Rc<Texts>) {
        if self.newest.as_ref().is_some_and(|newest| Rc::ptr_eq(newest, answer)) {
            return;
        }
        let fresh = in_order(&answer.messages);
        let ids: HashSet<&str> = fresh.iter().map(|text| text.id.as_str()).collect();
        let full = fresh.len() >= PAGE as usize;
        let meet = full && self.texts.iter().any(|text| ids.contains(text.id.as_str()));
        let first = fresh.first().map_or(0, |text| text.time);
        let mut texts = std::mem::take(&mut self.texts);
        texts.retain(|text| meet && text.time <= first && !ids.contains(text.id.as_str()));
        self.from_start = !full || (meet && self.from_start);
        texts.extend(fresh);
        self.texts = texts;
        self.newest = Some(answer.clone());
        self.version += 1;
    }

    /// What to ask older texts than. Those of the same moment come again, so none is missed.
    pub fn older_than(&self) -> Option<i64> {
        let first = self.texts.first().filter(|_| !self.asking && !self.from_start)?;
        Some(first.time + 1)
    }

    /// An older page. True when there is more above it.
    pub fn take_older(&mut self, answer: &[SmsMessage]) -> bool {
        self.asking = false;
        let ids: HashSet<&str> = self.texts.iter().map(|text| text.id.as_str()).collect();
        let mut older = in_order(answer);
        older.retain(|text| !ids.contains(text.id.as_str()));
        self.from_start = older.is_empty() || answer.len() < PAGE as usize;
        if !older.is_empty() {
            older.append(&mut self.texts);
            self.texts = older;
            self.version += 1;
        }
        !self.from_start
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn texts(range: std::ops::Range<i64>) -> Vec<SmsMessage> {
        let text = |i: i64| SmsMessage {
            id: format!("m{i}"),
            thread_id: "t".into(),
            address: "1".into(),
            body: format!("text {i}"),
            time: i * 10,
            out: false,
            mms: None,
            parts: None,
            recipients: None,
            name: None,
            waiting: None,
        };
        range.rev().map(text).collect()
    }

    fn newest(range: std::ops::Range<i64>) -> Rc<Texts> {
        Rc::new(Texts { messages: texts(range) })
    }

    fn span(loaded: &Loaded) -> (usize, &str, &str) {
        (loaded.texts.len(), &loaded.texts[0].id, &loaded.texts[loaded.texts.len() - 1].id)
    }

    #[test]
    fn older_pages_stay_above_a_newest_page_that_moves_on() {
        let mut loaded = Loaded::default();
        loaded.take_newest(&newest(100..180));
        assert_eq!((span(&loaded), loaded.older_than()), ((80, "m100", "m179"), Some(1001)));
        assert!(loaded.take_older(&texts(21..101)));
        assert_eq!(span(&loaded), (159, "m21", "m179"));
        // A text came in, so the page the phone keeps starts one later.
        loaded.take_newest(&newest(101..181));
        assert_eq!(span(&loaded), (160, "m21", "m180"));
        assert!(!loaded.take_older(&texts(0..22)), "a short page is the first one");
        assert_eq!((span(&loaded), loaded.older_than()), ((181, "m0", "m180"), None));
        loaded.take_newest(&newest(102..182));
        assert_eq!((span(&loaded), loaded.older_than()), ((182, "m0", "m181"), None));
    }

    #[test]
    fn a_page_far_newer_drops_what_would_leave_a_gap() {
        let mut loaded = Loaded::default();
        loaded.take_newest(&newest(0..80));
        assert!(!loaded.take_older(&texts(0..1)), "nothing older");
        loaded.take_newest(&newest(200..280));
        assert_eq!((span(&loaded), loaded.from_start), ((80, "m200", "m279"), false));
    }

    #[test]
    fn a_text_deleted_on_the_phone_goes() {
        let mut loaded = Loaded::default();
        loaded.take_newest(&newest(0..5));
        let version = loaded.version;
        let same = newest(1..5);
        loaded.take_newest(&same);
        assert_eq!((span(&loaded), loaded.from_start, loaded.version), ((4, "m1", "m4"), true, version + 1));
        loaded.take_newest(&same);
        assert_eq!(loaded.version, version + 1, "the same answer changes nothing");
    }
}
