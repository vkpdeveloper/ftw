//! Replies that wait for the phone: a reply to a notification or a text sent while the phone was
//! away. Each goes once, when the phone comes back, and is taken out before it goes, so it is never
//! sent twice. Only what surely never reached the phone waits here ([`never_sent`]); a send cut off
//! on its way might have gone, so it is not tried again. Kept in memory: it does not outlive the app.

use calm_types::bridge::{Held, HeldSend, Refused};

/// What the link says when there is no session to send on: nothing went out.
pub const NOT_CONNECTED: &str = "Phone is not connected";

/// Whether a failed request surely never reached the phone, so sending it later cannot send it twice.
pub fn never_sent(refused: &Refused) -> bool {
    refused.code == "failed" && refused.msg == NOT_CONNECTED
}

/// Whether a send from a window has words in it.
pub fn has_words(send: &HeldSend) -> bool {
    let (to, words) = match send {
        HeldSend::NotifReply { key, text } => (key, text),
        HeldSend::SmsSend { address, body } => (address, body),
    };
    !to.trim().is_empty() && !words.trim().is_empty()
}

/// The words of a held send.
pub fn held_text(send: &HeldSend) -> &str {
    match send {
        HeldSend::NotifReply { text, .. } => text,
        HeldSend::SmsSend { body, .. } => body,
    }
}

#[derive(Debug, Default)]
pub struct Outbox {
    items: Vec<Held>,
}

impl Outbox {
    pub fn add(&mut self, item: Held) {
        self.items.push(item);
    }

    /// Lets a held send go without sending it. False once it is on its way.
    pub fn cancel(&mut self, id: &str) -> bool {
        let before = self.items.len();
        self.items.retain(|item| item.id != id);
        self.items.len() < before
    }

    /// What waits for a phone, oldest first.
    pub fn list(&self, phone_id: &str) -> impl Iterator<Item = &Held> {
        self.items.iter().filter(move |item| item.phone_id == phone_id)
    }

    /// Takes what waits for a phone out, oldest first, to send it.
    pub fn take(&mut self, phone_id: &str) -> Vec<Held> {
        self.items.extract_if(.., |item| item.phone_id == phone_id).collect()
    }

    /// Puts sends back that surely did not go, ahead of newer ones.
    pub fn put_back(&mut self, items: Vec<Held>) {
        self.items.retain(|item| !items.iter().any(|back| back.id == item.id));
        self.items.splice(0..0, items);
    }

    /// Forgets everything held for a phone that was unpaired.
    pub fn forget(&mut self, phone_id: &str) {
        self.items.retain(|item| item.phone_id != phone_id);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn held(id: &str, phone_id: &str) -> Held {
        let send = HeldSend::NotifReply { key: "k".into(), text: format!("hi {id}") };
        Held { send, id: id.into(), phone_id: phone_id.into(), at: 0 }
    }
    fn ids<'a>(items: impl IntoIterator<Item = &'a Held>) -> Vec<&'a str> {
        items.into_iter().map(|item| item.id.as_str()).collect()
    }

    #[test]
    fn only_a_send_that_surely_never_went_waits() {
        let refused = |code: &str, msg: &str| Refused { code: code.into(), msg: msg.into() };
        assert!(never_sent(&refused("failed", NOT_CONNECTED)));
        assert!(!never_sent(&refused("failed", "Phone disconnected")));
        assert!(!never_sent(&refused("failed", "The phone did not answer")));
        assert!(!never_sent(&refused("denied", NOT_CONNECTED)));
    }

    #[test]
    fn taken_once_oldest_first() {
        let mut outbox = Outbox::default();
        for (id, phone) in [("1", "p"), ("2", "other"), ("3", "p")] {
            outbox.add(held(id, phone));
        }
        assert_eq!(ids(&outbox.take("p")), ["1", "3"]);
        assert_eq!(outbox.take("p"), []);
        assert_eq!(ids(outbox.list("other")), ["2"]);
    }

    #[test]
    fn put_back_ahead_of_newer_ones_when_the_phone_dropped_again() {
        let mut outbox = Outbox::default();
        outbox.add(held("1", "p"));
        outbox.add(held("2", "p"));
        let due = outbox.take("p");
        outbox.add(held("3", "p"));
        outbox.put_back(due[1..].to_vec());
        assert_eq!(ids(outbox.list("p")), ["2", "3"]);
    }

    #[test]
    fn let_go_before_it_went_and_forgotten_with_its_phone() {
        let mut outbox = Outbox::default();
        outbox.add(held("1", "p"));
        outbox.add(held("2", "p"));
        assert!(outbox.cancel("1"));
        assert!(!outbox.cancel("1"));
        outbox.forget("p");
        assert_eq!(outbox.list("p").count(), 0);
    }

    #[test]
    fn a_send_needs_words_and_somewhere_to_go() {
        let text = |address: &str, body: &str| HeldSend::SmsSend { address: address.into(), body: body.into() };
        assert!(has_words(&text("+1", "yo")));
        assert!(!has_words(&text("+1", "  ")));
        assert!(!has_words(&text("", "yo")));
        assert_eq!(held_text(&text("+1", "yo")), "yo");
    }
}
