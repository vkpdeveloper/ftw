//! A session from its start to its end.

use std::sync::{Arc, Weak};
use std::time::Duration;

use calm_core::{Peer, PeerEvent, PeerEvents, Wire};
use calm_logic::routes::phone_lan_of;
use calm_types::bridge::PathKind;
use serde_json::Value;
use tokio::time::Instant;

use super::dialing::MIN_RETRY;
use super::{LinkEvent, SessionStart, Shared};
use crate::hosts::{MAX_ADDRESSES, path_of, tailnet_name_of, unique};
use crate::live::{empty_live, reduce_live};
use crate::now_ms;
use crate::timer::Task;

/// A session this old that drops is dialed again at once; a younger one waits [`MIN_RETRY`], so a
/// phone that keeps closing is not hammered.
const STEADY_SESSION: Duration = Duration::from_secs(10);
/// How long a new Wi-Fi or Tailscale session runs before it moves to a plugged-in cable.
const USB_SETTLE: Duration = Duration::from_secs(1);

impl Shared {
    /// Takes over a connected peer, from a dial or straight from pairing.
    pub(super) fn adopt(self: &Arc<Self>, peer: Peer, events: PeerEvents, host: &str, just_paired: bool) {
        let path = path_of(host);
        let tailnet = self.sightings.tailnet_phones();
        let phone = {
            let mut state = self.state();
            let state = &mut *state;
            state.peer = Some(peer.clone());
            state.last_dial = None;
            state.held = false;
            state.dropped = None;
            state.start = SessionStart { just_paired, away_since: state.lost_at };
            state.began = Instant::now();
            state.next_try = None;
            state.retry = MIN_RETRY;
            state.host = Some(host.to_owned());
            let phone = &mut state.phone;
            phone.last_seen = Some(now_ms());
            phone.last_path = Some(path);
            // A USB address is a forward that ends with the cable, and the relay is no address: neither is kept.
            if !matches!(path, PathKind::Usb | PathKind::Relay) {
                phone.addresses = unique([host.to_owned()].into_iter().chain(phone.addresses.drain(..)));
                phone.addresses.truncate(MAX_ADDRESSES);
            }
            // Reached over the tailnet: remember the phone's Tailscale name, so its next address is found too.
            if let Some(name) = tailnet_name_of(host, &tailnet) {
                phone.tailscale_name = Some(name.to_owned());
            }
            let mut live = empty_live(phone);
            live.sync = std::mem::take(&mut state.live.sync);
            live.connected = true;
            live.path = Some(path);
            state.live = live;
            state.settle = None;
            state.phone.clone()
        };
        self.emit(LinkEvent::PhoneUpdated(phone));
        peer.set_replies(self.replies.clone());
        self.say_hello();
        self.emit(LinkEvent::Changed);
        // Connected another way (or just paired) while plugged in: move to the cable once this session settled.
        if path != PathKind::Usb && !self.usb_hosts().is_empty() {
            let (link, peer) = (Arc::downgrade(self), peer.clone());
            let settle = Task::after(USB_SETTLE, move || {
                if let Some(link) = link.upgrade() {
                    link.move_to_cable_soon(peer);
                }
            });
            self.state().settle = Some(settle);
        }
        tokio::spawn(follow(Arc::downgrade(self), peer, events));
    }

    /// Ends the session of now, and dials again.
    pub(super) fn end(self: &Arc<Self>, reason: &str) {
        let peer = self.state().peer.clone();
        if let Some(peer) = peer {
            peer.close_with(reason);
            self.closed(&peer, Some(reason.to_owned()));
        }
    }

    /// The session on `peer` ended; nothing when it is not the one of now any more.
    pub(super) fn closed(self: &Arc<Self>, peer: &Peer, reason: Option<String>) {
        let (phone, again) = {
            let mut state = self.state();
            if state.peer.as_ref() != Some(peer) {
                return;
            }
            let now = now_ms();
            state.peer = None;
            state.held = false;
            state.settle = None;
            state.lost_at = Some(now);
            state.phone.last_seen = Some(now);
            state.live.connected = false;
            state.live.call = None;
            state.live.media = None;
            state.live.live_updates.clear();
            let path = state.path();
            if !state.stopped {
                state.dropped = path;
            }
            // A pulled cable, a phone screen share waiting to be taken back, or a session that ran a
            // while: dial now, not after the usual pause.
            let now = path == Some(PathKind::Usb) || peer.is_live() || state.began.elapsed() >= STEADY_SESSION;
            // A failover under way takes over: it adopts what answers, or dials again when it ends.
            let dials = !state.stopped && state.failover.is_none();
            (state.phone.clone(), dials.then_some(if now { Duration::ZERO } else { MIN_RETRY }))
        };
        self.emit(LinkEvent::Disconnected { peer: peer.clone(), reason });
        self.emit(LinkEvent::PhoneUpdated(phone));
        self.emit(LinkEvent::Changed);
        if let Some(wait) = again {
            self.schedule(wait);
        }
    }

    fn heard(&self, peer: &Peer, message: Wire) {
        if message.t == "unpair" {
            return self.emit(LinkEvent::Unpaired);
        }
        let hello = message.t == "hello";
        let lan = message.t == "lan";
        let changed = {
            let mut state = self.state();
            if hello {
                state.phone_relay = message.str("relay").map(str::to_owned);
            }
            if hello || lan {
                state.phone_lan = phone_lan_of(&Value::Object(message.fields.clone()));
            }
            // `lan` is not live state, but the delay panel says where the phone's Wi-Fi is.
            reduce_live(&mut state.live, &message) || lan
        };
        if changed {
            self.emit(LinkEvent::Changed);
        }
        if hello {
            self.emit(LinkEvent::Connected { peer: peer.clone(), hello: message.clone() });
        }
        self.emit(LinkEvent::Message { peer: peer.clone(), message });
    }
}

/// Passes on what comes over a session for as long as it is the link's.
async fn follow(link: Weak<Shared>, peer: Peer, mut events: PeerEvents) {
    while let Some(event) = events.recv().await {
        let Some(link) = link.upgrade().filter(|link| link.runs_on(&peer)) else { return };
        match event {
            PeerEvent::Message(message) => link.heard(&peer, message),
            PeerEvent::Quiet(true) => link.fail_over_soon(peer.clone()),
            PeerEvent::Quiet(false) => link.call_off_failover(),
            PeerEvent::Closed(reason) => link.closed(&peer, reason),
        }
    }
}
