//! Phone notifications this computer has already announced.
//!
//! Android reports a notification again every time its app re-posts or refreshes it (an order that
//! keeps nudging until it is dismissed), with the same key. A notification is announced once per
//! key and content: a re-post that reads the same stays quiet even after it was dismissed and
//! posted again, or after a restart, while changed text or a new chat message counts as new. Only
//! hashes are kept, so no notification text reaches disk.

use std::collections::VecDeque;

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use calm_types::protocol::Notif;
use sha2::{Digest, Sha256};

const LIMIT: usize = 2000;

#[derive(Debug, Default)]
pub struct SeenNotifications {
    /// Oldest first.
    seen: VecDeque<String>,
}

impl SeenNotifications {
    pub fn new(saved: Vec<String>) -> Self {
        let skip = saved.len().saturating_sub(LIMIT);
        Self { seen: saved.into_iter().skip(skip).collect() }
    }

    /// True the first time `notif` comes in from `phone_id` reading as it does now; keep [`SeenNotifications::ids`] then.
    pub fn first(&mut self, phone_id: &str, notif: &Notif) -> bool {
        let id = id_of(phone_id, notif);
        if self.seen.contains(&id) {
            return false;
        }
        self.seen.push_back(id);
        if self.seen.len() > LIMIT {
            self.seen.pop_front();
        }
        true
    }

    /// What to keep across a restart.
    pub fn ids(&self) -> Vec<String> {
        self.seen.iter().cloned().collect()
    }
}

/// The same id the Electron app made, so what it announced stays quiet after the move to this one.
fn id_of(phone_id: &str, notif: &Notif) -> String {
    let last = notif.messages.iter().flatten().last().map(|m| m.time);
    let read = serde_json::json!([phone_id, notif.key, notif.title, notif.text, last]).to_string();
    let mut id = URL_SAFE_NO_PAD.encode(Sha256::digest(read));
    id.truncate(22);
    id
}

#[cfg(test)]
mod tests {
    use calm_types::protocol::NotifMessage;

    use super::*;
    use crate::testing::notif;

    fn chat(text: &str, time: i64) -> Notif {
        let message = NotifMessage { sender: "Asha".into(), text: text.into(), time, me: None, avatar: None, picture: None };
        Notif { key: "wa".into(), text: text.into(), messages: Some(vec![message]), ..notif() }
    }

    #[test]
    fn a_repost_that_reads_the_same_is_announced_once() {
        let mut seen = SeenNotifications::default();
        assert!(seen.first("phone", &Notif { time: 1, ..notif() }));
        assert!(!seen.first("phone", &Notif { time: 2, ..notif() }));
        assert!(seen.first("other phone", &notif()));
        assert!(seen.first("phone", &Notif { text: "Rate your order".into(), ..notif() }));
    }

    #[test]
    fn a_new_chat_message_counts_as_new_even_with_the_same_words() {
        let mut seen = SeenNotifications::default();
        assert!(seen.first("phone", &chat("ok", 10)));
        assert!(seen.first("phone", &chat("ok", 20)));
        assert!(!seen.first("phone", &chat("ok", 20)));
    }

    #[test]
    fn what_was_announced_before_a_restart_stays_quiet_after_it() {
        let mut before = SeenNotifications::default();
        before.first("phone", &notif());
        let mut after = SeenNotifications::new(before.ids());
        assert!(!after.first("phone", &Notif { time: 99, ..notif() }));
    }

    #[test]
    fn ids_match_the_ones_the_electron_app_kept() {
        assert_eq!(id_of("phone", &Notif { text: "Café \"ok\"\n\u{1}😀".into(), ..notif() }), "QLgioTztuzpppjWlBO8yqj");
        assert_eq!(id_of("phone", &chat("ok", 1_700_000_000_000)), "Ta4EeTozxwkj_Hz2JrI7Q1");
    }

    #[test]
    fn only_the_newest_are_kept() {
        let mut seen = SeenNotifications::new((0..LIMIT + 5).map(|i| i.to_string()).collect());
        assert_eq!(seen.ids()[0], "5");
        seen.first("phone", &notif());
        assert_eq!((seen.ids().len(), seen.ids()[0].as_str()), (LIMIT, "6"));
    }
}
