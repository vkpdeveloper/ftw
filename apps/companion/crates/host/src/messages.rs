//! Everything a connected phone says by itself.

use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::Duration;

use calm_core::peer::Peer;
use calm_core::wire::Wire;
use calm_files::receive::offer_in;
use calm_logic::recent_calls::add_recent;
use calm_logic_host::notices::{Notice, deep_ended_notice};
use calm_logic_host::usage::UsageSource;
use calm_types::bridge::{Refused, UsageFeature, View};
use calm_types::protocol::{CallPhase, CallState, Feature, Notif, SyncKind};
use calm_types::{PushEvent, WindowKind};
use serde_json::Value;

use crate::adapters::DeviceLink;
use crate::engine::{Engine, Here, lock, now};
use crate::notices::Click;
use crate::phones::Paired;

/// After a toggle from here, the phone's own word on Do not disturb is not taken for this long: its answer to the
/// toggle comes first.
const DND_SETTLE_MS: i64 = 5000;

impl Engine {
    /// A message the link has applied to the phone's live state already.
    pub fn phone_said(self: &Here, phone: &Arc<Paired>, peer: &Peer, message: Wire) {
        let parts = self.parts();
        let value = || {
            let mut fields = message.fields.clone();
            fields.insert("t".into(), message.t.clone().into());
            Value::Object(fields)
        };
        match message.t.as_str() {
            "hello" => self.resume_mirror(phone),
            // The phone's Wi-Fi changed (the link noted where): a session over Tailscale or the relay moves there now.
            "lan" => phone.link.reroute(true),
            "device.status" => {
                // Do not disturb turned off on the phone ends it here too.
                let settled = now() - self.dnd_asked_at.load(Ordering::Relaxed) > DND_SETTLE_MS;
                let shown = self.focused().is_some_and(|shown| shown.id == phone.id);
                if message.bool("dnd") == Some(false) && settled && shown && self.dnd_here.swap(false, Ordering::Relaxed) {
                    self.changed();
                }
                self.watch_battery(phone);
                self.edit_bar(|bar| bar.device_came(&phone.id, now()));
            }
            "media.state" => self.edit_bar(|bar| bar.media_came(&phone.id, now())),
            "appearance" | "profile.state" | "live.state" => {}
            "notif.posted" => {
                let Ok(notif) = message.parse::<Notif>().map(Arc::new) else { return };
                // A phone that keeps its own log hands it all over from there, whole (notif.logged).
                if !phone.has(Feature::NotifHistory) {
                    self.keep_in_history(phone, &notif);
                }
                self.spawn(self.clone().mirror_notification(phone.clone(), notif));
            }
            "notif.logged" => self.take_notif_log(phone),
            "notif.removed" => {
                if let Some(key) = message.str("key") {
                    self.close_shown(key);
                }
            }
            "otp" => {
                if let Some(code) = message.str("code") {
                    parts.history.code_seen(code);
                    self.code_came(code, message.str("appName").unwrap_or_default());
                }
            }
            "call.state" => {
                if let Ok(CallState { state: CallPhase::Ringing, number: Some(number), name }) = message.parse()
                    && !number.is_empty()
                {
                    self.remember_call(&phone.id, &number, name.as_deref());
                }
                self.show_call();
            }
            "deep.state" => self.deep_changed(phone),
            "remote.state" | "remote.control" => {
                let (engine, peer) = (self.clone(), self.system_session(peer).peer);
                let message = value();
                self.spawn(async move {
                    let enabled = engine.settings().phone_remote;
                    engine.parts().remote.handle(&*peer, &message, enabled).await;
                });
            }
            "proximity.changed" => {
                parts.nearby.key_changed(&phone.id);
                parts.nearby.poke();
            }
            "clip.set" => {
                if let Some(text) = message.str("text") {
                    self.write_clipboard(text);
                }
                self.used(UsageFeature::ClipboardSync, UsageSource::Phone);
            }
            "link.open" => {
                if let Some(url) = message.str("url").filter(|url| calm_logic_host::sendto::is_web_link(url)) {
                    self.shell.open_url(url);
                }
                self.used(UsageFeature::ReceiveLink, UsageSource::Phone);
            }
            "file.offer" => self.file_offered(peer, &message),
            "sync.changed" => {
                if let Some(kind) = message.str("kind").and_then(SyncKind::parse) {
                    self.spawn(self.clone().refresh_sync(phone.clone(), kind));
                }
            }
            "sms.new" => {
                self.push(WindowKind::Main, PushEvent::Sms { phone_id: Some(phone.id.clone()), message: message.get("message") });
                self.refresh_bar_list(phone, "sms.threads");
            }
            "sms.read" => {
                let ids = message.fields.get("threadIds").and_then(Value::as_array);
                let thread_ids: Vec<String> = ids.into_iter().flatten().filter_map(Value::as_str).map(str::to_owned).collect();
                if !thread_ids.is_empty() {
                    self.push(WindowKind::Main, PushEvent::SmsRead { phone_id: phone.id.clone(), thread_ids });
                }
                self.refresh_bar_list(phone, "sms.threads");
            }
            "calllog.changed" => {
                self.push(WindowKind::Main, PushEvent::Calllog);
                self.refresh_bar_list(phone, "calllog.list");
            }
            "apps.changed" => self.refresh_apps(phone),
            "contacts.changed" => {
                if lock(&self.bar).mirror.contacts_stale(&phone.id, message.str("rev")) {
                    self.refresh_contacts(phone);
                }
            }
            "screen.stop" | "control.state" | "screen.state" | "screen.audio" | "screen.audio.mute" | "screen.nudge" | "screen.stats"
            | "screen.statusBar" => self.mirror_said(peer, &message),
            "camera.state" | "camera.stop" => parts.camera.on_message(&self.device_phone(peer), &value()),
            "mic.start" => parts.mic.start(&DeviceLink::of(self, phone), &self.device_phone(peer), &value()),
            "mic.stop" | "mic.state" => parts.mic.on_message(&self.device_phone(peer), &value()),
            "headset.stop" | "headset.call" => parts.headset.on_message(&self.device_phone(peer), &value()),
            "headset.ask" => {
                let (engine, link, session, message) = (self.clone(), DeviceLink::of(self, phone), self.device_phone(peer), value());
                self.spawn(async move { engine.parts().headset.ask(&link, &session, &message).await });
            }
            _ => match message.id() {
                Some(id) => peer.reply_error(id, &Refused { code: "unsupported".into(), msg: "Not on this computer".into() }),
                None => peer.log_unknown(&message.t),
            },
        }
    }

    fn deep_changed(self: &Here, phone: &Arc<Paired>) {
        let deep = &self.parts().deep;
        let was_active = deep.active();
        let state = phone.live().deep;
        let phone_active = state.as_ref().is_some_and(|state| state.active);
        deep.update(state);
        self.watch_deep(phone);
        // What the phone's blocked apps said meanwhile was held back until now.
        if !phone_active && phone.has(Feature::NotifHistory) {
            self.take_notif_log(phone);
        }
        let active = deep.active();
        self.parts().activity.sample_every(if active { calm_system::activity::DEEP_SAMPLE } else { calm_system::activity::SAMPLE });
        if was_active
            && !active
            && let Some(notice) = deep_ended_notice(self.take_held_back())
        {
            self.news(notice, Some(Click::Main(View::Notifications)));
        }
    }

    pub fn remember_call(&self, phone_id: &str, number: &str, name: Option<&str>) {
        let calls = {
            let mut calls = lock(&self.calls);
            add_recent(calls.entry(phone_id.into()).or_default(), number, name, now());
            calls.clone()
        };
        self.write("calls.json", &calls);
        self.changed();
    }

    fn file_offered(self: &Here, peer: &Peer, message: &Wire) {
        let Some(offer) = offer_in(peer, message) else { return };
        if offer.clip == Some(true) {
            self.clip_image_came(peer, &offer);
            self.used(UsageFeature::ClipboardSync, UsageSource::Phone);
            return;
        }
        self.used(UsageFeature::ReceiveFile, UsageSource::Phone);
        let (engine, peer) = (self.clone(), peer.clone());
        self.spawn(async move {
            let parts = engine.parts();
            if let Some(path) = parts.transfers.receive(&peer, &offer, None).await {
                engine.saved_notice(&format!("Saved {}", offer.name), &format!("In {}", parts.save_folder.now().label), path);
            }
        });
    }

    // ---- one-time codes

    fn code_came(self: &Here, code: &str, app_name: &str) {
        self.used(UsageFeature::OtpCopy, UsageSource::Phone);
        self.write_clipboard(code);
        self.push(WindowKind::Main, PushEvent::Otp { code: code.into(), app_name: app_name.into() });
        // Always said, even while paused: the clipboard here just changed.
        self.notice(Notice::new(format!("{code} copied"), format!("Code from {app_name}")));
        self.clear_code_later(code);
        self.shell.tray_title(&format!(" {code}"));
        let count = {
            let mut clip = lock(&self.clip);
            clip.codes_shown += 1;
            clip.codes_shown
        };
        self.after(CODE_TITLE, move |engine| {
            if lock(&engine.clip).codes_shown == count {
                engine.shell.tray_title("");
            }
        });
    }

    /// A code leaves the clipboard after a minute, unless something else was copied since.
    pub fn clear_code_later(self: &Here, code: &str) {
        let (engine, code) = (self.clone(), code.to_owned());
        self.spawn(async move {
            tokio::time::sleep(CODE_STAYS).await;
            if engine.shell.clip_text().await == code {
                engine.write_clipboard("");
            }
        });
    }
}

/// How long a new code shows beside the menu bar icon on a Mac.
const CODE_TITLE: Duration = Duration::from_secs(30);
const CODE_STAYS: Duration = Duration::from_secs(60);
