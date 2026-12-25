//! Pairing with a phone.

use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::hex;
use calm_core::noise::fingerprint;
use calm_core::pair_uri::qr_proof_matches;
use calm_core::relay::RELAY_HOST;
use calm_core::{HandshakeError, Peer, PeerEvent, PeerEvents, Side, initiate};
use calm_types::Millis;
use calm_types::bridge::{PairStage, PathKind};
use serde_json::{Map, Value};
use tokio::sync::Notify;
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use tokio::time::{Instant, sleep, timeout_at};

use crate::dial::{ByteStream, DIAL_TIMEOUT, Rings, call_into_room, dial, dial_first};
use crate::hosts::path_of;
use crate::link::Computer;
use crate::store::PairedPhone;
use crate::{lock, now_ms};

pub const QR_MISMATCH: &str = "Not the phone that scanned the code";
/// The phone answered, but its Pair a computer page is not open. Named as the phone names it.
pub const PAIRING_NOT_OPEN: &str = "Open Pair a computer in CalmOS on your phone, then try again.";
/// Over the relay the phone came to the room without opening pairing for this computer.
pub const RELAY_PAIRING_CLOSED: &str = "Pairing did not open on the phone. Try again.";
const DIFFERENT_PHONE: &str = "A different phone answered.";
const UNREACHABLE: &str = "Could not reach the phone.";

const PAIR_WINDOW: Duration = Duration::from_secs(2 * 60);
/// Pairing over the relay: the phone may be asleep, and opens its pairing window before it comes.
const RELAY_PEER: Duration = Duration::from_secs(20);
/// How long the phone gets to hear `pair.no` before the connection closes.
const GOODBYE: Duration = Duration::from_millis(100);

#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct PairingTarget {
    pub name: String,
    pub host: String,
    pub port: u16,
    pub tailscale_name: Option<String>,
    /// Tried when `host` does not answer, such as the phone's Tailscale address after it left the
    /// Wi-Fi.
    pub fallback_host: Option<String>,
    /// Pairs over the relay first, with the phone that has this static public key (hex) on the
    /// account's device list: the pair's room, a `call` with `pair`, and a handshake that must prove
    /// this key. When the relay fails, `host` is dialed, unless it is the relay.
    pub relay_key: Option<String>,
}

/// How a pairing waits for the person, once both sides can show the code.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PairAsk {
    pub code: String,
    pub phone_name: String,
    /// When the phone closes its pairing window, as far as the computer knows.
    pub until: Millis,
    /// The person confirms on the computer ([`PairingAttempt::approve`]); otherwise on the phone.
    pub here: bool,
}

impl PairAsk {
    /// What the pairing page shows.
    pub fn stage(self) -> PairStage {
        let Self { code, phone_name: name, until, here } = self;
        if here { PairStage::Confirm { name, code, until } } else { PairStage::Code { name, code, until } }
    }
}

/// A new phone, and the session it paired over: give it to [`crate::PhoneLink::adopt`].
#[derive(Debug)]
pub struct Paired {
    pub phone: PairedPhone,
    pub peer: Peer,
    /// Holds what the phone sent right behind its pair.ok.
    pub events: PeerEvents,
    pub host: String,
}

/// An attempt gives at most one [`Self::Ask`], then one of the others, unless it is cancelled.
#[derive(Debug)]
pub enum PairingEvent {
    Ask(PairAsk),
    Paired(Box<Paired>),
    /// In words for the person. [`PAIRING_NOT_OPEN`] is worth trying again by itself.
    Failed(String),
}

pub type PairingEvents = UnboundedReceiver<PairingEvent>;

#[derive(Default)]
struct State {
    peer: Option<Peer>,
    /// The person confirms here, not on the phone.
    here: bool,
    /// The person clicked Pair on the computer.
    approved: bool,
    cancelled: bool,
}

#[derive(Default)]
struct Shared {
    state: Mutex<State>,
    cancelled: Notify,
}

/// Dials a phone in pair mode. The phone confirms, as in code pairing, unless the computer is to: with
/// a QR secret (it pairs only the phone that scanned this computer's QR code, which proves it in msg
/// 2), or over the relay when the phone's msg 2 says `confirm: "computer"` (the phone asked to pair).
/// Then [`Self::approve`] sends the computer's pair.ok once the person clicks Pair, and only the
/// phone's pair.ok in answer settles it.
///
/// Dropping it cancels it; once it paired, the session is the owner's.
pub struct PairingAttempt(Arc<Shared>);

impl PairingAttempt {
    pub fn start(computer: Arc<Computer>, target: PairingTarget, qr_secret: Option<[u8; 16]>) -> (Self, PairingEvents) {
        let (events, receiver) = unbounded_channel();
        let shared = Arc::new(Shared::default());
        tokio::spawn(run(shared.clone(), computer, target, qr_secret, events));
        (Self(shared), receiver)
    }

    /// The person clicked Pair on the computer. The phone stores this computer and answers with its own
    /// pair.ok.
    pub fn approve(&self) -> bool {
        let mut state = lock(&self.0.state);
        if !state.here || state.approved || state.cancelled {
            return false;
        }
        let Some(peer) = state.peer.clone().filter(|peer| !peer.is_closed()) else { return false };
        state.approved = true;
        peer.send("pair.ok", ());
        true
    }

    /// Ends it quietly: the phone is told no, and no event follows.
    pub fn cancel(&self) {
        lock(&self.0.state).cancelled = true;
        self.0.cancelled.notify_one();
    }
}

impl Drop for PairingAttempt {
    fn drop(&mut self) {
        self.cancel();
    }
}

async fn run(
    shared: Arc<Shared>,
    computer: Arc<Computer>,
    target: PairingTarget,
    qr_secret: Option<[u8; 16]>,
    events: UnboundedSender<PairingEvent>,
) {
    let result = tokio::select! {
        biased;
        () = shared.cancelled.notified() => None,
        result = pair(&shared, &computer, &target, qr_secret, &events) => Some(result),
    };
    // Paired: the session is not this attempt's any more.
    let peer = lock(&shared.state).peer.take();
    match result {
        Some(Ok(paired)) => {
            let _ = events.send(PairingEvent::Paired(Box::new(paired)));
            return;
        }
        Some(Err(reason)) => {
            let _ = events.send(PairingEvent::Failed(reason));
        }
        None => {}
    }
    if let Some(peer) = peer.filter(|peer| !peer.is_closed()) {
        peer.send("pair.no", ());
        sleep(GOODBYE).await;
        peer.close();
    }
}

/// The relay for a phone on the account; when that fails, the addresses the phone was found on, if any.
async fn connect(computer: &Computer, target: &PairingTarget) -> Result<(ByteStream, String), String> {
    if let Some(key) = &target.relay_key {
        match call_into_room(computer, key, RELAY_PEER, true, &Rings::default()).await {
            Ok(room) => return Ok((Box::new(room), RELAY_HOST.to_owned())),
            Err(_) if target.host == RELAY_HOST => return Err(UNREACHABLE.into()),
            Err(_) => {}
        }
    }
    let dial = |host: String| async move { dial(&host, target.port, DIAL_TIMEOUT).await };
    let (stream, host) = dial_first(&target.host, target.fallback_host.as_deref(), dial).await?;
    Ok((Box::new(stream), host))
}

async fn pair(
    shared: &Shared,
    computer: &Computer,
    target: &PairingTarget,
    qr_secret: Option<[u8; 16]>,
    events: &UnboundedSender<PairingEvent>,
) -> Result<Paired, String> {
    let (stream, host) = connect(computer, target).await?;
    let via_relay = host == RELAY_HOST;
    let mut said = Map::new();
    let mut here = false;
    let session = initiate(stream, &computer.key, |payload, remote| {
        said = serde_json::from_slice(payload).unwrap_or_default();
        if let Some(secret) = &qr_secret {
            let proof = said.get("qr").and_then(Value::as_str).unwrap_or_default();
            if !qr_proof_matches(secret, remote, proof) {
                return Err(QR_MISMATCH);
            }
            here = true;
            return Ok(computer.handshake_payload("pair", true));
        }
        // The key came from the account's device list: only that phone may answer, in the room or at its address.
        if target.relay_key.as_ref().is_some_and(|key| hex::encode(remote) != *key) {
            return Err(DIFFERENT_PHONE);
        }
        // Dialed directly, the phone opens pairing on its Pair a computer page, as in code pairing.
        if said.get("pairing") != Some(&Value::Bool(true)) {
            return Err(if via_relay { RELAY_PAIRING_CLOSED } else { PAIRING_NOT_OPEN });
        }
        here = via_relay && said.get("confirm").and_then(Value::as_str) == Some("computer");
        Ok(computer.handshake_payload("pair", false))
    });
    let session = session.await.map_err(|error| match error {
        HandshakeError::Rejected(reason) => reason,
        _ => UNREACHABLE,
    })?;
    let (peer, mut messages) = Peer::start(session, Side::Desktop);
    {
        let mut state = lock(&shared.state);
        state.peer = Some(peer.clone());
        state.here = here;
    }
    let text = |field: &str| said.get(field).and_then(Value::as_str).map(str::to_owned);
    let phone_name = text("name").unwrap_or_else(|| target.name.clone());
    let window = PAIR_WINDOW.as_millis() as f64;
    let left = said.get("pairingLeftMs").and_then(Value::as_f64).filter(|left| *left > 0.0).map_or(window, |left| left.min(window));
    let until = now_ms() + left as Millis;
    let _ = events.send(PairingEvent::Ask(PairAsk { code: peer.pairing_code(), phone_name: phone_name.clone(), until, here }));

    let deadline = Instant::now() + PAIR_WINDOW;
    let name = loop {
        let message = match timeout_at(deadline, messages.recv()).await {
            Err(_) => return Err("Pairing timed out. Try again.".into()),
            Ok(None | Some(PeerEvent::Closed(_))) => return Err("The phone closed the connection.".into()),
            Ok(Some(PeerEvent::Quiet(_))) => continue,
            Ok(Some(PeerEvent::Message(message))) => message,
        };
        match message.t.as_str() {
            // When the computer confirms it says pair.ok first; a phone that answers before the person
            // clicked Pair is turned away.
            "pair.ok" if here && !lock(&shared.state).approved => return Err("Pairing failed. Try again.".into()),
            "pair.ok" => break message.str("phoneName").map_or(phone_name, str::to_owned),
            "pair.no" => {
                peer.close();
                return Err("Pairing was cancelled on the phone.".into());
            }
            _ => {}
        }
    };
    let path = path_of(&host);
    let remote = peer.remote_static();
    let phone = PairedPhone {
        id: fingerprint(remote),
        public_key: hex::encode(remote),
        name,
        platform: text("platform").unwrap_or_else(|| "android".into()),
        paired_at: now_ms(),
        last_seen: Some(now_ms()),
        last_path: Some(path),
        // A USB address is a forward that ends with the cable, and the relay is no address: neither is kept.
        addresses: if matches!(path, PathKind::Usb | PathKind::Relay) { Vec::new() } else { vec![host.clone()] },
        tailscale_name: target.tailscale_name.clone(),
        unshared: None,
    };
    Ok(Paired { phone, peer, events: messages, host })
}

#[cfg(test)]
mod tests;
