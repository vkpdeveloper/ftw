//! The one picture of everything the windows show, sent when something in it changed.

use std::sync::Arc;

use calm_logic::routes::{CableState, HintContext, RelayHere, RouteContext, route_statuses, things_to_check};
use calm_logic_host::fanout::{StateFanout, WakeKey};
use calm_types::bridge::{LivePhone, Notes, RelayStatus, SyncedList, TailnetVia};
use calm_types::protocol::MediaState;
use calm_types::{HostEvent, Snapshot, WindowKind};
use tokio::time::Instant;

use crate::engine::{Engine, Here, lock, now};
use crate::phones::Paired;

#[derive(Default)]
pub(crate) struct Shown {
    fanout: StateFanout,
    last: Option<Arc<Snapshot>>,
    /// The newest state while every window it would reach is hidden, for the next one that shows.
    pending: Option<Arc<Snapshot>>,
}

impl Shown {
    pub fn closed(&mut self, window: WindowKind) {
        self.fanout.closed(window);
    }
}

impl Engine {
    pub fn snapshot(&self) -> Snapshot {
        let parts = self.parts();
        let settings = self.settings();
        let paired = self.paired();
        let focused = self.focused();
        let away = focused.as_ref().filter(|phone| phone.peer().is_none());
        let tailscale_here = parts.discovery.as_ref().is_some_and(|discovery| discovery.tailscale_here());
        let usb = parts.discovery.as_ref().map(|discovery| discovery.usb_state());
        let (shortcuts, bar_shortcuts) = parts.shortcuts.states(&settings, &self.bar_shortcuts());
        let route = |phone: &Arc<Paired>| {
            let relay = match (self.relay_signed_in(), phone.link.is_relay_other_account()) {
                (false, _) => RelayHere::SignedOut,
                (true, true) => RelayHere::OtherAccount,
                (true, false) => RelayHere::SignedIn,
            };
            let cable = usb.as_ref().map_or(CableState::NoAdb, |usb| usb.cable());
            RouteContext { cable, tailscale_here, relay, dialing: phone.link.next_try().is_none() }
        };
        let hint = |phone: &Arc<Paired>| HintContext {
            tailscale_here,
            relay_other_account: phone.link.is_relay_other_account(),
            phone_on_tailnet: phone.link.phone().tailscale_name.is_some_and(|name| !name.is_empty()),
        };
        let signed_out = RelayStatus { email: None, signing_in: false, error: None, other_account: None };
        let relay = parts.relay_auth.as_ref().map_or(signed_out, |auth| auth.status());
        Snapshot {
            os: self.about.os,
            desktop_name: self.about.name.clone(),
            keys_available: self.key.is_some(),
            phones: paired.iter().map(|phone| phone.summary()).collect(),
            candidates: self.candidates(),
            pairing: lock(&self.pairing).shown.clone(),
            phone: focused.as_ref().map(|phone| self.shown_phone(phone)),
            nearby: parts.nearby.status(),
            unlock: parts.unlock.status(),
            transfers: parts.transfers.list(),
            work: parts.work.list(),
            drop: self.drop_progress(),
            shortcuts,
            bar_shortcuts,
            notes: Notes {
                usb: usb.as_ref().map(|usb| usb.note().to_owned()).filter(|note| !note.is_empty()),
                ..lock(&self.notes).clone()
            },
            version: self.about.version.clone(),
            fingerprint: self.fingerprint.clone(),
            extension_connected: parts.deep.extension_connected(),
            usage_phone_off: lock(&self.usage).phone_off(),
            mirror: lock(&self.mirror).summary.clone(),
            routes: away.map(|phone| route_statuses(phone.link.last_dial().as_ref(), &route(phone))).unwrap_or_default(),
            route_hint: away.and_then(|phone| things_to_check(phone.link.last_dial().as_ref(), &hint(phone))).map(str::to_owned),
            held: focused.as_ref().map(|phone| lock(&self.outbox).list(&phone.id).cloned().collect()).unwrap_or_default(),
            update: parts.updates.status(),
            save_to: parts.save_folder.seen(),
            agent_server: parts.agents.status(),
            plain_glass: parts.glass.plain(),
            relay: RelayStatus { other_account: paired.iter().any(|phone| phone.link.is_relay_other_account()).then_some(true), ..relay },
            settings: (*settings).clone(),
        }
    }

    fn shown_phone(&self, phone: &Arc<Paired>) -> LivePhone {
        let live = phone.live();
        let route = phone.link.route();
        let connected = phone.peer().is_some();
        let media = live.media.map(|media| MediaState { art: lock(&self.parts().media_art).url(media.art.as_deref()), ..media });
        let watch = lock(&phone.watch);
        LivePhone {
            media,
            relayed: Some(route.relayed),
            tailnet_on_lan: Some(route.tailnet_via == Some(TailnetVia::Lan)),
            tailnet_via: route.tailnet_via,
            phone_wifi: route.phone_wifi.filter(|_| connected),
            lan_refused: route.lan_refused.then_some(true),
            route_held: route.held.then_some(true),
            back_from: watch.session.as_ref().filter(|_| connected).and_then(|session| session.back_from),
            deep_done: watch.deep_done.clone(),
            sync: lock(&self.sync).get(&phone.id).cloned().unwrap_or_default(),
            recent_calls: lock(&self.calls).get(&phone.id).cloned().unwrap_or_default(),
            ..live
        }
    }

    /// Sends one state for everything that changed in a turn, until the engine stops.
    pub async fn broadcast(self: Here) {
        let mut last = Instant::now();
        loop {
            self.timers.state_due(last).await;
            // What else happens in this turn goes with it.
            tokio::task::yield_now().await;
            if self.quitting() {
                return;
            }
            self.send_state();
            last = Instant::now();
        }
    }

    pub(crate) fn send_state(self: &Here) {
        let snap = self.snapshot();
        self.edit_bar(|bar| bar.state_came(snap.phone.as_ref().map(|phone| phone.id.as_str()), now()));
        let windows = lock(&self.windows).open();
        let fresh = {
            let mut shown = lock(&self.shown);
            if shown.last.as_deref() == Some(&snap) {
                None
            } else {
                let snap = Arc::new(snap);
                let first = shown.last.is_none();
                let key = WakeKey::of(&snap);
                let to = shown.fanout.send(&key, windows.iter().copied());
                shown.last = Some(snap.clone());
                if first || !to.is_empty() {
                    // One state serves every window, so the hidden ones have it too.
                    for (window, _) in windows {
                        if shown.fanout.is_behind(window) {
                            shown.fanout.got(window, key.clone());
                        }
                    }
                    shown.pending = None;
                    Some(snap)
                } else {
                    shown.pending = Some(snap);
                    None
                }
            }
        };
        if let Some(snap) = fresh {
            self.send(HostEvent::State(snap));
        }
        self.refresh_menus();
    }

    /// The state the windows last got.
    pub fn newest(&self) -> Arc<Snapshot> {
        let last = lock(&self.shown).last.clone();
        last.unwrap_or_else(|| Arc::new(self.snapshot()))
    }

    /// The newest state, for a window that was hidden while it changed.
    pub fn catch_up(&self, window: WindowKind) {
        let pending = {
            let mut shown = lock(&self.shown);
            let pending = shown.pending.take();
            if let Some(snap) = &pending {
                let key = WakeKey::of(snap);
                shown.fanout.got(window, key);
            }
            pending
        };
        if let Some(snap) = pending {
            self.send(HostEvent::State(snap));
        }
    }

    /// What the phone's list of `kind` last held.
    pub fn synced(&self, phone_id: &str, kind: calm_types::protocol::SyncKind) -> Option<Arc<SyncedList>> {
        lock(&self.sync).get(phone_id)?.get(&kind).cloned()
    }
}
