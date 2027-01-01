//! What happens as a phone connects, changes and leaves.

use std::pin::Pin;
use std::sync::Arc;
use std::time::Duration;

use calm_core::peer::{Peer, RequestOptions};
use calm_core::wire::Wire;
use calm_logic::buildshares::{ProbeOutcome, next_unshared, outcome_of, probe_of, to_probe};
use calm_logic::home::follow_deep;
use calm_logic::notesync::{items_of, known_notes, merge_notes};
use calm_logic::time::local;
use calm_logic_host::notices::{BatteryMoment, BatteryWatch, ConnectContext, Notice, back_from, battery_notice, connect_notice};
use calm_logic_host::startup::LISTS_AFTER_MS;
use calm_logic_host::usage::{UsageEvent, phone_usage_of};
use calm_types::bridge::{PathKind, PhoneWifi, Unshared};
use calm_types::protocol::{Feature, Notif, SyncKind};
use calm_types::{PushEvent, WindowKind};
use serde_json::{Value, json};
use tokio::time::Instant;

use crate::adapters::DeviceLink;
use crate::engine::{Engine, Here, lock, now};
use crate::phones::{Connected, Paired};

type Step = Pin<Box<dyn Future<Output = ()> + Send>>;

/// The lists the windows ask the phone in view for as it connects (`follow_phone` in calm-ui), with the same params.
pub(crate) fn window_lists() -> [(Feature, &'static str, Value); 4] {
    [
        (Feature::Apps, "apps.list", json!({})),
        (Feature::Chats, "chats.list", json!({})),
        (Feature::Photos, "photos.recent", json!({ "limit": 60 })),
        (Feature::Sms, "sms.threads", crate::bar::list_params("sms.threads")),
    ]
}

impl Engine {
    /// A hello came: a connect the first time on a connection, a switch turned on the phone after that.
    pub fn connected(self: &Here, phone: &Arc<Paired>, peer: &Peer, hello: &Wire) {
        let parts = self.parts();
        self.clip_wake.notify_one();
        parts.unlock.ask_keychain();
        // Its hello may list Nearby: the beacon key is fetched now, not at the next slow tick.
        parts.nearby.poke();
        let live = phone.live();
        self.keep_features(phone, &live.features);
        let first = lock(&phone.watch).session.as_ref().is_none_or(|session| session.peer != *peer);
        // A session over Tailscale or the relay with a phone that says it is on this Wi-Fi moves there (held while a
        // share runs). One that started on the relay looks for a better route at once (the cable, the same Wi-Fi, Tailscale).
        let away = matches!(live.path, Some(PathKind::Tailscale | PathKind::Relay));
        let here = away && phone.link.route().phone_wifi == Some(PhoneWifi::Here);
        if here || (live.path == Some(PathKind::Relay) && first) {
            phone.link.reroute(false);
        }
        // Before anything is tracked: an off phone keeps this computer quiet too.
        lock(&self.usage).phone_said(&phone.id, phone_usage_of(&Value::Object(hello.fields.clone())));
        if first {
            // A phone on the cable whose app was off answers now: read its key there, so the session can move to the cable.
            if live.path != Some(PathKind::Usb)
                && let Some(discovery) = &parts.discovery
            {
                discovery.phone_connected();
            }
            self.track(UsageEvent::PhoneConnected(live.path.unwrap_or(PathKind::Lan)));
            let session = phone.link.session_start();
            let context = ConnectContext {
                just_paired: session.just_paired,
                away_since: session.away_since,
                quiet_before: *lock(&self.woke_at),
                now: now(),
            };
            if let Some(notice) = connect_notice(&phone.name(), live.path, context, &local()) {
                self.news(notice, None);
            }
            lock(&phone.watch).session =
                Some(Connected { peer: peer.clone(), since: now(), headset: false, back_from: back_from(context), deep_watched: false });
        } else {
            // What it shares may have changed: every list is asked for again.
            lock(&phone.watch).asked.clear();
        }
        self.spawn(self.clone().send_held(phone.clone(), peer.clone()));
        parts.send_to.phone_ready();

        // Play here goes to the phone as soon as it connects, when asked for in Settings; one phone at a time. Also
        // when the phone turns "Play the computer's sound" on for this computer while connected: its hello lists headset anew.
        let has_headset = live.features.contains(&Feature::Headset);
        let had_headset = {
            let mut watch = lock(&phone.watch);
            watch.session.as_mut().is_some_and(|session| std::mem::replace(&mut session.headset, has_headset))
        };
        // Settings shows whether this phone allows it: refreshed when it connects and when that changes.
        if first || had_headset != has_headset {
            self.push(WindowKind::Main, PushEvent::PhoneHeadset);
        }
        let link = DeviceLink::of(self, phone);
        if self.settings().headset_auto
            && has_headset
            && (first || !had_headset)
            && !parts.headset.active()
            && parts.headset.can_start(Some(&link))
        {
            self.auto_start_headset(phone, false);
        }

        // The first requests, small and shown at once; the lists wait for them.
        let has = |feature| live.features.contains(&feature);
        let mut burst: Vec<Step> = Vec::new();
        if has(Feature::Notifications) {
            let (engine, phone) = (self.clone(), phone.clone());
            let kept_there = has(Feature::NotifHistory);
            burst.push(self.load(&phone.clone(), peer, "notif.list", move |answer| {
                let Some(Value::Array(items)) = answer.fields.get("items") else { return };
                let items: Vec<Arc<Notif>> =
                    items.iter().filter_map(|item| serde_json::from_value(item.clone()).ok()).map(Arc::new).collect();
                phone.link.edit_live(|live| live.notifications.clone_from(&items));
                if !kept_there {
                    for notif in &items {
                        engine.keep_in_history(&phone, notif);
                    }
                }
            }));
        }
        if has(Feature::NotifHistory) {
            self.take_notif_log(phone);
        }
        if has(Feature::Device) {
            let (engine, phone) = (self.clone(), phone.clone());
            burst.push(self.load(&phone.clone(), peer, "device.status", move |answer| {
                phone.link.edit_live(|live| live.device = answer.parse().ok());
                engine.watch_battery(&phone);
                engine.edit_bar(|bar| bar.device_came(&phone.id, now()));
            }));
        }
        if has(Feature::Deep) {
            let (engine, phone) = (self.clone(), phone.clone());
            burst.push(self.load(&phone.clone(), peer, "deep.state", move |answer| {
                let deep = answer.parse().ok();
                phone.link.edit_live(|live| live.deep.clone_from(&deep));
                engine.parts().deep.update(deep);
                // Only the first read since connecting is a fresh start.
                engine.watch_deep(&phone);
            }));
        }
        if has(Feature::Sync) {
            for kind in [SyncKind::Tasks, SyncKind::Spends, SyncKind::Habits, SyncKind::Notes] {
                burst.push(Box::pin(self.clone().refresh_sync(phone.clone(), kind)));
            }
        }
        self.spawn(self.clone().check_build(phone.clone(), peer.clone()));
        self.spawn(self.clone().load_lists(phone.clone(), peer.clone(), burst));
    }

    /// One of the first requests; the phone may not offer it.
    fn load(self: &Here, phone: &Arc<Paired>, peer: &Peer, t: &'static str, apply: impl FnOnce(&Wire) + Send + 'static) -> Step {
        let answer = self.ask_phone(peer, t, json!({}));
        let (engine, phone, peer) = (self.clone(), phone.clone(), peer.clone());
        Box::pin(async move {
            if let Ok(answer) = answer.await
                && phone.is_on(&peer)
            {
                apply(&answer);
                engine.changed();
            }
        })
    }

    /// The lists the bar searches, once the burst has answered or had its time; asked with the same params as
    /// their pages, so one answer serves both. What a window asks for reaches the bar too, so those lists are
    /// asked for here only if no window did: another phone is in view, or this one just changed its route.
    async fn load_lists(self: Here, phone: Arc<Paired>, peer: Peer, burst: Vec<Step>) {
        let latest = Instant::now() + Duration::from_millis(LISTS_AFTER_MS);
        let mut going = tokio::task::JoinSet::new();
        for step in burst {
            going.spawn(step);
        }
        let all = async { while going.join_next().await.is_some() {} };
        let _ = tokio::time::timeout_at(latest, all).await;
        going.detach_all();
        if !phone.is_on(&peer) {
            return;
        }
        for (feature, t, params) in [
            (Feature::Screentime, "screentime.days", json!({ "days": 7 })),
            (Feature::Calllog, "calllog.list", crate::bar::list_params("calllog.list")),
        ] {
            if phone.has(feature) {
                self.spawn(self.clone().keep_list(phone.clone(), peer.clone(), t, params));
            }
        }
        if phone.has(Feature::Contacts) {
            self.refresh_contacts(&phone);
        }
        tokio::time::sleep_until(latest).await;
        if !phone.is_on(&peer) {
            return;
        }
        for (feature, t, params) in window_lists() {
            let asked = lock(&phone.watch).asked.get(t) == Some(&peer);
            if phone.has(feature) && !asked {
                self.spawn(self.clone().keep_list(phone.clone(), peer.clone(), t, params));
            }
        }
    }

    pub async fn refresh_sync(self: Here, phone: Arc<Paired>, kind: SyncKind) {
        let Some(peer) = phone.peer() else { return };
        let cached = lock(&self.sync).get(&phone.id).and_then(|kinds| kinds.get(&kind)).cloned();
        let cached = cached.as_ref().map_or(&[][..], |list| &list.items);
        // Notes ask only for what is new since the cached ones, and once more for all when that cannot be put together.
        let mut known = if kind == SyncKind::Notes { known_notes(cached) } else { None };
        let items = loop {
            let mut params = json!({ "kind": kind });
            if let Some(known) = &known {
                params["known"] = json!(known);
            }
            // Unsupported kinds stay empty.
            let Ok(answer) = self.ask_phone(&peer, "sync.list", params).await else { return };
            let Some(items) = items_of(&Value::Object(answer.fields)) else { return };
            if known.take().is_none() {
                break items;
            }
            if let Some(merged) = merge_notes(cached, items) {
                break merged;
            }
        };
        self.keep_synced(&phone.id, kind, items);
    }

    /// Learns what the phone's build of CalmOS can't share at all: what hello lists is shared; for what it leaves
    /// out, a small request answers `unsupported` only on a build without it (switched off answers `denied`). Kept
    /// with the phone, so the dock stays right while it is away.
    async fn check_build(self: Here, phone: Arc<Paired>, peer: Peer) {
        let (listed, missing) = to_probe(&phone.live().features);
        for kind in listed {
            self.learn_build(&phone, kind, ProbeOutcome::Shared);
        }
        for kind in missing {
            let (t, params) = probe_of(kind);
            let answer = peer.request(t, params, RequestOptions::timeout(Duration::from_secs(10))).await;
            let outcome = outcome_of(answer.as_ref().err().map(|refused| refused.code.as_str()));
            if !phone.is_on(&peer) {
                return;
            }
            self.learn_build(&phone, kind, outcome);
        }
    }

    fn learn_build(&self, phone: &Paired, kind: Unshared, outcome: ProbeOutcome) {
        let current = phone.link.phone().unshared.unwrap_or_default();
        if let Some(next) = next_unshared(&current, kind, outcome) {
            phone.link.edit_phone(|phone| phone.unshared = Some(next));
            self.save_phones();
            self.changed();
        }
    }

    /// A quiet banner when the phone's battery just went low or finished charging, each switchable in Settings.
    pub fn watch_battery(self: &Here, phone: &Paired) {
        let Some(device) = phone.live().device else { return };
        let Some(moment) = lock(&phone.watch).battery.next(&device) else { return };
        let settings = self.settings();
        let wanted = match moment {
            BatteryMoment::Low => settings.battery_low_banner,
            BatteryMoment::Full => settings.battery_full_banner,
        };
        if let Some(level) = device.battery.filter(|_| wanted) {
            self.news(battery_notice(moment, &phone.name(), level), None);
        }
    }

    /// Notices a deep mode session ending, on either device, for one line on Home. The first read on a connection
    /// is a fresh start, so a session that ended while the phone was away is not marked; later reads follow on from it.
    pub fn watch_deep(&self, phone: &Paired) {
        let deep = phone.live().deep;
        let done = {
            let mut watch = lock(&phone.watch);
            let watched = watch.session.as_mut().is_some_and(|session| std::mem::replace(&mut session.deep_watched, true));
            let before = watch.deep_seen.take().filter(|_| watched);
            let (seen, done) = follow_deep(before, deep.as_ref(), now(), watched);
            watch.deep_seen = seen;
            if done.is_some() {
                watch.deep_done.clone_from(&done);
            }
            done.is_some()
        };
        if done {
            self.changed();
        }
    }

    /// Starts the sound on a phone by itself; a failure is shown, not dropped.
    pub fn auto_start_headset(self: &Here, phone: &Arc<Paired>, interactive: bool) {
        let (engine, phone) = (self.clone(), phone.clone());
        self.spawn(async move {
            let link = DeviceLink::of(&engine, &phone);
            if let Err(error) = engine.parts().headset.start(Some(&link), interactive).await
                && !error.is_empty()
                && phone.peer().is_some()
            {
                engine.notice(Notice::new("Phone headset didn’t start", error));
            }
        });
    }

    /// A session ended.
    pub fn disconnected(self: &Here, phone: &Arc<Paired>, peer: &Peer) {
        self.mirror_session_over(phone, peer);
        self.clip_wake.notify_one();
        let parts = self.parts();
        let session = self.device_phone(peer);
        parts.mic.on_disconnected(&session);
        parts.headset.on_disconnected(&session);
        lock(&self.phones).over(peer);
        // Settings stops showing that phone's own switch for the sound.
        self.push(WindowKind::Main, PushEvent::PhoneHeadset);
        // A keyed phone that left is listened for: Nearby starts its scanner now.
        parts.nearby.poke();
        let ended = {
            let mut watch = lock(&phone.watch);
            // What happens to deep mode and the battery while the phone is away is not seen, so it is not told.
            watch.deep_seen = None;
            watch.battery = BatteryWatch::default();
            watch.asked.retain(|_, on| *on != *peer);
            watch.session.take_if(|session| session.peer == *peer)
        };
        if let Some(session) = ended {
            let minutes = (now() - session.since).max(0) as u64;
            self.track(UsageEvent::PhoneDisconnected { minutes: (minutes + 30_000) / 60_000 });
        }
    }
}
