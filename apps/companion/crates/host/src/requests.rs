//! Requests the windows make of a phone by name.

use std::sync::Arc;

use calm_core::peer::{Peer, RequestOptions};
use calm_core::wire::Wire;
use calm_logic_host::usage::{ErrorKind, UsageEvent, UsageSource};
use calm_logic_mirror::stream::start_bitrate;
use calm_logic_mirror::summary::MirrorChange;
use calm_types::action::Answer;
use calm_types::bridge::{Refused, SyncedList, UsageFeature};
use calm_types::protocol::SyncKind;
use calm_types::{PushEvent, WindowKind};
use serde_json::Value;

use crate::adapters::body;
use crate::connect::window_lists;
use crate::engine::{Engine, Here, lock, now};
use crate::phones::{Paired, time_for};

/// What each request counts as in the usage numbers.
fn feature_of(t: &str) -> Option<UsageFeature> {
    Some(match t {
        "assistant.ask" => UsageFeature::AssistantAsk,
        "chats.send" => UsageFeature::ChatSend,
        "screen.start" => UsageFeature::ScreenMirror,
        "notif.reply" => UsageFeature::NotifReply,
        "notif.action" => UsageFeature::NotifAction,
        "sms.send" | "mms.send" => UsageFeature::SmsSend,
        "call.dial" => UsageFeature::CallDial,
        "call.answer" => UsageFeature::CallAnswer,
        "call.decline" => UsageFeature::CallDecline,
        "photos.get" => UsageFeature::PhotoGet,
        "files.get" => UsageFeature::FileGet,
        "app.open" => UsageFeature::AppOpen,
        "find.ring" => UsageFeature::FindPhone,
        _ => return None,
    })
}

pub(crate) const fn source_of(window: WindowKind) -> UsageSource {
    match window {
        WindowKind::Main => UsageSource::Main,
        WindowKind::Bar => UsageSource::Bar,
        WindowKind::Call => UsageSource::Call,
        WindowKind::Mirror => UsageSource::Mirror,
        WindowKind::Camera => UsageSource::Camera,
        WindowKind::Banner => UsageSource::Banner,
    }
}

/// Input for the phone, the home screen pages it opens, and changes to its share.
fn is_control(t: &str) -> bool {
    t.starts_with("control.") || t.starts_with("launcher.") || matches!(t, "screen.set" | "screen.key" | "screen.audio.set")
}

impl Engine {
    /// One request to the focused phone; what it says while it works goes back to that window under `tag`.
    pub async fn request_for(self: &Here, from: WindowKind, t: &'static str, mut params: Value, tag: Option<String>) -> Answer<Value> {
        if is_control(t) {
            return self.control_request(from, t, params).await;
        }
        let Some((phone, mut peer)) = self.focused_peer() else { return Err(away()) };
        if let Some(feature) = feature_of(t) {
            self.used(feature, source_of(from));
        }
        if t != "screen.start" {
            return self.asked(from, &phone, &peer, t, params, tag).await;
        }
        // A share holds its session where it is: one over Tailscale with the phone on this Wi-Fi moves there first, briefly.
        phone.link.prefer_lan().await;
        peer = phone.peer().ok_or_else(away)?;
        // Over a relayed path it starts at a lower bit rate under the same ceiling (newer phones; older ones ignore it).
        let start = start_bitrate(params.get("bitrate").and_then(Value::as_u64), phone.link.route().relayed);
        if let (Some(start), Value::Object(fields)) = (start, &mut params) {
            fields.insert("startBitrate".into(), start.into());
        }
        // Until the phone answers, the person may be looking at Android's share prompt: no route change ends it.
        let number = self.session_number(&peer);
        {
            let mut mirror = lock(&self.mirror);
            mirror.asking.push(peer.clone());
            mirror.early.wait(number);
            mirror.live.forget(&number);
        }
        let answer = self.asked(from, &phone, &peer, t, params, tag).await;
        // After the stream is set, so the session never looks free between the two.
        {
            let mut mirror = lock(&self.mirror);
            if let Some(at) = mirror.asking.iter().position(|asked| *asked == peer) {
                mirror.asking.swap_remove(at);
            }
            mirror.early.done(&number);
        }
        answer
    }

    async fn asked(
        self: &Here,
        from: WindowKind,
        phone: &Arc<Paired>,
        peer: &Peer,
        t: &'static str,
        mut params: Value,
        tag: Option<String>,
    ) -> Answer<Value> {
        let mut options = RequestOptions::timeout(time_for(t));
        // The window has the answer with this hash. It still gets it whole when the disk lost it, to keep it again, and
        // for screen time, which the bar shows as of when the phone was last asked.
        if let Some(Value::String(have)) = params.as_object_mut().and_then(|fields| fields.remove("have"))
            && t != "screentime.days"
            && !self.parts().disk.lacks(&phone.id, t, &params)
        {
            options.have = Some(have);
        }
        if let Some(tag) = tag {
            let engine = self.clone();
            options = options.on_progress(move |message| {
                if let Some(event) = progress(message, &tag) {
                    engine.push(from, event);
                }
            });
        }
        if window_lists().iter().any(|(_, list, with)| *list == t && *with == params) {
            lock(&phone.watch).asked.insert(t, peer.clone());
        }
        let data = match peer.request(t, params.clone(), options).await {
            Ok(answer) => body(answer),
            Err(refused) => {
                // The bar got nothing from it, so a connect still asks for the list itself.
                lock(&phone.watch).asked.remove(t);
                return Err(self.request_failed(t, refused));
            }
        };
        if data["same"] == true {
            self.parts().disk.confirm(&phone.id, t, &params);
            return Ok(data);
        }
        self.keep_answer(&phone.id, t, &params, &data);
        let kind = || params.get("kind").and_then(Value::as_str).and_then(SyncKind::parse);
        match t {
            "screen.start" => {
                if let Some(stream) = data.get("stream").and_then(Value::as_u64) {
                    let control = data.get("control") == Some(&Value::Bool(true));
                    self.mirror_changed(MirrorChange::Live { phone_id: phone.id.clone(), control });
                    self.take_mirror_stream(phone, peer, stream as u32, from);
                }
            }
            "sync.upsert" | "sync.delete" => {
                if let Some(kind) = kind() {
                    self.spawn(self.clone().refresh_sync(phone.clone(), kind));
                }
            }
            "sync.list" => {
                let items = data.get("items").and_then(|items| serde_json::from_value(items.clone()).ok());
                if let (Some(items), Some(kind)) = (items, kind()) {
                    self.keep_synced(&phone.id, kind, items);
                }
            }
            _ => {}
        }
        Ok(data)
    }

    pub fn keep_synced(&self, phone_id: &str, kind: SyncKind, items: Vec<calm_types::protocol::SyncItem>) {
        let list = Arc::new(SyncedList { items, at: now(), known: None });
        {
            let mut sync = lock(&self.sync);
            // Unpaired while it was asked. Looked at under the lock: `remove_phone` takes the phone off first, its lists next.
            if self.phone(phone_id).is_none() {
                return;
            }
            sync.entry(phone_id.into()).or_default().insert(kind, list);
        }
        self.parts().sync_file.later();
        self.changed();
    }

    fn request_failed(&self, t: &str, refused: Refused) -> Refused {
        self.track(UsageEvent::Error { kind: ErrorKind::RequestFailed, code: Some(refused.code.clone()), request: Some(t.into()) });
        refused
    }

    /// Only from the phone screen window, and only to the phone whose screen it shows, never to whichever phone
    /// was seen last.
    async fn control_request(self: &Here, from: WindowKind, t: &'static str, params: Value) -> Answer<Value> {
        let peer = self.mirror_peer().filter(|_| from == WindowKind::Mirror);
        let Some(peer) = peer else {
            return Err(Refused { code: "denied".into(), msg: "Show the phone's screen here first".into() });
        };
        if t == "control.stop" {
            self.mirror_changed(MirrorChange::Control(false));
        }
        if let Some(feature) = feature_of(t) {
            self.used(feature, source_of(from));
        }
        let data = match self.ask_phone(&peer, t, params).await {
            Ok(answer) => body(answer),
            Err(refused) => return Err(self.request_failed(t, refused)),
        };
        if self.mirror_peer().is_some_and(|now| now == peer) {
            match t {
                "control.resume" => self.mirror_changed(MirrorChange::Control(data.get("control") == Some(&Value::Bool(true)))),
                "screen.set" => {
                    lock(&self.mirror).live.echoed(data.get("paused").and_then(Value::as_bool));
                    self.watch_mirror_live();
                }
                _ => {}
            }
        }
        Ok(data)
    }
}

fn away() -> Refused {
    Refused { code: "failed".into(), msg: "Phone is not connected".into() }
}

/// What the phone says of a request while it works on it.
fn progress(message: Wire, tag: &str) -> Option<PushEvent> {
    match message.t.as_str() {
        "assistant.delta" => {
            let text = message.str("text")?.to_owned();
            Some(PushEvent::Delta { tag: tag.into(), text, bubble: message.bool("bubble") == Some(true) })
        }
        "chats.step" => {
            let step_id = message.str("stepId")?.to_owned();
            Some(PushEvent::Step { tag: tag.into(), step_id, step: message.parse().ok()? })
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    #[test]
    fn a_requests_deltas_and_steps_go_back_under_its_tag() {
        let of = |t: &str, fields: Value| match progress(Wire::new(t, fields), "ask-1")? {
            PushEvent::Delta { tag, text, bubble } => Some((tag, text, bubble)),
            other => panic!("{other:?}"),
        };
        let delta = |bubble| Some(("ask-1".to_owned(), "Hi".to_owned(), bubble));
        assert_eq!(of("assistant.delta", json!({ "text": "Hi" })), delta(false));
        assert_eq!(of("assistant.delta", json!({ "text": "Hi", "bubble": true })), delta(true));
        assert_eq!(of("assistant.delta", json!({})), None);
        assert_eq!(of("screen.stats", json!({ "text": "Hi" })), None);
    }

    #[test]
    fn only_input_and_the_shares_own_changes_belong_to_the_phone_screen() {
        for t in ["control.touch", "launcher.open", "screen.set", "screen.key", "screen.audio.set"] {
            assert!(is_control(t), "{t}");
        }
        for t in ["screen.start", "app.open", "notif.reply"] {
            assert!(!is_control(t), "{t}");
        }
    }
}
