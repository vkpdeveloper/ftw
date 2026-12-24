//! Pairing by QR code, on the computer's side.

use std::collections::HashMap;
use std::sync::{Arc, Mutex, Weak};
use std::time::Duration;

use calm_core::noise::random;
use calm_core::pair_uri::PairUri;
use calm_logic_host::qrpair::{AttemptId, PROBE_EVERY_MS, QR_LIFETIME_MS, QrRounds, Through};
use calm_types::bridge::Candidate;
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};
use tokio::time::{Instant, interval, timeout_at};

use crate::link::Computer;
use crate::pairing::{PairAsk, Paired, PairingAttempt, PairingEvent, PairingEvents, PairingTarget};
use crate::timer::Task;
use crate::{lock, now_ms};

#[derive(Debug)]
pub enum QrEvent {
    /// The phone that scanned the code is through: ask the person to confirm, showing the code as the
    /// phone does.
    Ask(PairAsk),
    /// The person confirmed and the phone answered with pair.ok.
    Paired(Box<Paired>),
    /// The pairing that waited for the person ended without them cancelling it here (the phone said no,
    /// timeout, lost).
    Failed(String),
}

pub type QrEvents = UnboundedReceiver<QrEvent>;

#[derive(Default)]
struct State {
    rounds: QrRounds,
    attempts: HashMap<AttemptId, PairingAttempt>,
    /// Dials the found phones again and again while the code is good.
    probing: Option<Task>,
}

impl State {
    /// Dropping an attempt cancels it.
    fn drop_attempts(&mut self, ids: Vec<AttemptId>) {
        for id in ids {
            self.attempts.remove(&id);
        }
    }

    fn stop(&mut self) {
        self.probing = None;
        let dropped = self.rounds.stop();
        self.drop_attempts(dropped);
    }
}

struct Shared {
    computer: Arc<Computer>,
    candidates: Box<dyn Fn() -> Vec<Candidate> + Send + Sync>,
    events: UnboundedSender<QrEvent>,
    state: Mutex<State>,
}

/// While the Add phone sheet is open it shows a code holding this computer's key and a fresh secret,
/// and keeps dialing every found phone in QR mode. Only the phone that scanned the code can prove it in
/// msg 2; every other phone fails quietly and is tried again later. The first phone through spends the
/// code: dialing stops, and nothing is stored until the person clicks Pair on the computer
/// ([`Self::confirm`]).
pub struct QrPairing(Arc<Shared>);

impl QrPairing {
    /// `candidates` gives the phones found on the network, paired ones flagged.
    pub fn new(computer: Arc<Computer>, candidates: impl Fn() -> Vec<Candidate> + Send + Sync + 'static) -> (Self, QrEvents) {
        let (events, receiver) = unbounded_channel();
        (Self(Arc::new(Shared { computer, candidates: Box::new(candidates), events, state: Mutex::default() })), receiver)
    }

    /// Starts over with a new secret. The link to show as a QR code, or `None` while a phone waits for
    /// the person.
    pub fn start(&self) -> Option<String> {
        let secret = random();
        let mut state = lock(&self.0.state);
        state.stop();
        let (shows, dropped) = state.rounds.start(now_ms());
        state.drop_attempts(dropped);
        if !shows {
            return None;
        }
        state.probing = Some(Task::spawn(probe(Arc::downgrade(&self.0), secret)));
        let Computer { key, name, platform, .. } = &*self.0.computer;
        let platform = platform.as_str().to_owned();
        Some(PairUri { key: key.public, secret: secret.to_vec(), name: name.clone(), platform }.build())
    }

    /// Drops the code: it no longer pairs. A phone already waiting for the person stays until
    /// [`Self::confirm`] or [`Self::cancel`].
    pub fn stop(&self) {
        lock(&self.0.state).stop();
    }

    /// The person clicked Pair: the waiting phone may pair.
    pub fn confirm(&self) -> bool {
        let state = lock(&self.0.state);
        let Some(attempt) = state.rounds.waiting().and_then(|id| state.attempts.get(&id)) else { return false };
        attempt.approve();
        true
    }

    /// Cancel, or the sheet closed: the waiting phone is told pair.no, and the code is dropped too.
    pub fn cancel(&self) {
        let mut state = lock(&self.0.state);
        state.probing = None;
        let dropped = state.rounds.cancel();
        state.drop_attempts(dropped);
    }
}

async fn probe(shared: Weak<Shared>, secret: [u8; 16]) {
    let ends = Instant::now() + Duration::from_millis(QR_LIFETIME_MS as u64);
    let mut turns = interval(Duration::from_millis(PROBE_EVERY_MS));
    while timeout_at(ends, turns.tick()).await.is_ok() {
        let Some(shared) = shared.upgrade() else { return };
        let candidates = (shared.candidates)();
        let mut state = lock(&shared.state);
        for (id, candidate) in state.rounds.probe(&candidates, now_ms()) {
            let target = PairingTarget {
                name: candidate.name.clone(),
                host: candidate.host.clone(),
                port: candidate.port,
                tailscale_name: candidate.tailscale_name.clone(),
                fallback_host: candidate.tailscale_host.clone(),
                relay_key: None,
            };
            let (attempt, events) = PairingAttempt::start(shared.computer.clone(), target, Some(secret));
            state.attempts.insert(id, attempt);
            tokio::spawn(follow(Arc::downgrade(&shared), id, events));
        }
    }
    if let Some(shared) = shared.upgrade() {
        // This task's own handle goes with it, which only matters at its next await: there is none.
        lock(&shared.state).stop();
    }
}

async fn follow(shared: Weak<Shared>, id: AttemptId, mut events: PairingEvents) {
    while let Some(event) = events.recv().await {
        let Some(shared) = shared.upgrade() else { return };
        let mut state = lock(&shared.state);
        let state = &mut *state;
        let said = match event {
            PairingEvent::Ask(ask) => {
                // Single use: the first phone through spends the code, and the rest are dropped.
                let (through, dropped) = state.rounds.through(id);
                state.drop_attempts(dropped);
                if through == Through::Refuse {
                    state.attempts.remove(&id);
                    return;
                }
                state.probing = None;
                QrEvent::Ask(ask)
            }
            PairingEvent::Paired(paired) => {
                state.attempts.remove(&id);
                if !state.rounds.ended(id) {
                    // Never shown to the person: it may not pair.
                    paired.peer.send("pair.no", ());
                    paired.peer.close();
                    return;
                }
                QrEvent::Paired(paired)
            }
            PairingEvent::Failed(reason) => {
                state.attempts.remove(&id);
                // Phones that did not scan this code, or have no pairing window open, say no quietly.
                if !state.rounds.ended(id) {
                    return;
                }
                QrEvent::Failed(reason)
            }
        };
        let _ = shared.events.send(said);
    }
}

#[cfg(test)]
mod tests;
