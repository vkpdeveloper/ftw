//! Replies and texts that wait for their phone to come back.

use std::sync::Arc;

use calm_core::peer::Peer;
use calm_logic::outbox::{NOT_CONNECTED, held_text, never_sent};
use calm_logic::phoneerrors::phone_error_words;
use calm_logic_host::notices::Notice;
use calm_types::bridge::{Held, HeldSend, Refused};
use calm_types::{PushEvent, WindowKind};

use crate::engine::{Here, lock, new_id, now};
use crate::phones::Paired;

/// The request a held send makes.
pub(crate) fn request_of(send: &HeldSend) -> (&'static str, serde_json::Value) {
    match send {
        HeldSend::NotifReply { key, text } => ("notif.reply", serde_json::json!({ "key": key, "text": text })),
        HeldSend::SmsSend { address, body } => ("sms.send", serde_json::json!({ "address": address, "body": body })),
    }
}

pub(crate) fn not_connected() -> Refused {
    Refused { code: "failed".into(), msg: NOT_CONNECTED.into() }
}

impl crate::engine::Engine {
    /// Holds `send` for a phone: it goes once the phone is back.
    pub fn hold(&self, phone_id: &str, send: HeldSend) {
        lock(&self.outbox).add(Held { send, id: new_id(), phone_id: phone_id.into(), at: now() });
        self.changed();
    }

    /// Sends now. `Err` when the phone said no or was away.
    pub async fn send_now(&self, phone: &Paired, send: &HeldSend) -> Result<(), Refused> {
        let peer = phone.peer().ok_or_else(not_connected)?;
        let (t, params) = request_of(send);
        self.ask_phone(&peer, t, params).await.map(drop)
    }

    /// A reply from a banner or a system notification: sent now, or held when the phone is away and nothing went
    /// out. False when the phone said no.
    pub async fn reply_or_hold(self: &Here, phone: &Arc<Paired>, key: &str, text: String) -> bool {
        let send = HeldSend::NotifReply { key: key.into(), text };
        match self.send_now(phone, &send).await {
            Ok(()) => true,
            Err(refused) if never_sent(&refused) => {
                self.hold(&phone.id, send);
                self.notice(Notice::new(format!("Reply waits for {}", phone.name()), "It goes when the phone is back."));
                true
            }
            Err(_) => false,
        }
    }

    /// The phone is back: what waited for it goes, once each, oldest first. Taken out first, so nothing goes twice.
    pub async fn send_held(self: Here, phone: Arc<Paired>, peer: Peer) {
        let mut due = lock(&self.outbox).take(&phone.id).into_iter();
        if due.len() == 0 {
            return;
        }
        self.changed();
        while let Some(held) = due.next() {
            let (t, params) = request_of(&held.send);
            let name = phone.name();
            match self.ask_phone(&peer, t, params).await {
                Ok(_) => {
                    let text = held_text(&held.send).to_owned();
                    self.push(WindowKind::Main, PushEvent::HeldSent { held, phone_name: name.clone() });
                    if !self.window(WindowKind::Main).visible {
                        self.news(Notice::new(format!("Sent when {name} came back"), text), None);
                    }
                }
                // Dropped again before it went: it and the rest wait for the next return.
                Err(refused) if never_sent(&refused) => {
                    lock(&self.outbox).put_back(std::iter::once(held).chain(due).collect());
                    break;
                }
                Err(refused) => {
                    let why = phone_error_words(&refused.code, &refused.msg, Some(t), &name).text;
                    self.notice(Notice::new(format!("Not sent when {name} came back"), format!("{}\n{why}", held_text(&held.send))));
                }
            }
        }
        self.changed();
    }
}
