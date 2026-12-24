//! Pairing a phone: from the list, a typed address, the QR code, or asked for by the phone over the relay.

use std::time::Duration;

use calm_core::relay::{RELAY_HOST, RelayRole};
use calm_link::hosts::{keep_known_routes, tailnet_name_of};
use calm_link::pairing::{PAIRING_NOT_OPEN, Paired as NewPairing, PairingEvent};
use calm_link::{PairedPhone, PairingAttempt, PairingTarget};
use calm_logic_host::address::{ADDRESS_KEY, PHONE_PORT, address_target};
use calm_logic_host::notices::Notice;
use calm_logic_host::usage::{PairFailReason, UsageEvent};
use calm_types::bridge::{Candidate, PairStage, Pairing, View};
use calm_types::{Millis, WindowKind};

use crate::engine::{Engine, Here, lock, now};
use crate::notices::Click;

/// How often a phone whose Pair a computer page is closed is dialed again, and for how long.
const NOT_OPEN_RETRY: Duration = Duration::from_secs(3);
const NOT_OPEN_GIVE_UP_MS: Millis = 5 * 60_000;
const DONE_SHOWS: Duration = Duration::from_millis(2500);

#[derive(Default)]
pub(crate) struct PairState {
    pub shown: Option<Pairing>,
    attempt: Option<Attempt>,
    made: u64,
    /// Counts what is shown, so an old wait does not act on a newer one.
    turn: u64,
}

/// The attempt under way. Dropping it cancels it.
struct Attempt {
    /// Tells it from a later one.
    number: u64,
    attempt: PairingAttempt,
    /// Dialed again by itself, after a try that was counted.
    quiet: bool,
}

impl PairState {
    fn show(&mut self, pairing: Option<Pairing>) -> u64 {
        self.shown = pairing;
        self.turn += 1;
        self.turn
    }

    fn is_waiting(&self) -> bool {
        matches!(&self.shown, Some(Pairing { stage: PairStage::Failed { waiting: Some(true), .. }, .. }))
    }

    /// A pairing is under way: one dialing, a code showing, or a closed Pair a computer page waited for.
    fn busy(&self) -> bool {
        self.attempt.is_some()
            || match &self.shown {
                None | Some(Pairing { stage: PairStage::Done { .. }, .. }) => false,
                Some(Pairing { stage: PairStage::Failed { .. }, .. }) => self.is_waiting(),
                Some(_) => true,
            }
    }

    /// Takes the place of the attempt before, which stops.
    fn begin(&mut self, attempt: PairingAttempt, quiet: bool) -> u64 {
        self.made += 1;
        self.attempt = Some(Attempt { number: self.made, attempt, quiet });
        self.made
    }

    /// True when `id` was still the attempt under way.
    fn over(&mut self, id: u64) -> bool {
        self.attempt.take_if(|attempt| attempt.number == id).is_some()
    }

    fn is_on(&self, id: u64) -> bool {
        self.attempt.as_ref().is_some_and(|attempt| attempt.number == id)
    }
}

fn stage(stage: PairStage) -> Option<Pairing> {
    Some(Pairing { asked: None, stage })
}

/// Which of a few reasons a pairing failed for, for the counts.
fn fail_reason(message: &str) -> PairFailReason {
    if message == "Cancelled" {
        PairFailReason::Cancelled
    } else if message == PAIRING_NOT_OPEN {
        PairFailReason::NotOpen
    } else if message.contains("cancelled on the phone") {
        PairFailReason::Declined
    } else if message.contains("timed out") {
        PairFailReason::Timeout
    } else if message.contains("closed the connection") {
        PairFailReason::Closed
    } else if ["reach", "ECONN", "EHOST", "ENET", "ETIMEDOUT"].iter().any(|word| message.contains(word)) {
        PairFailReason::Unreachable
    } else {
        PairFailReason::Other
    }
}

impl Engine {
    /// Phones found on the Wi-Fi, Tailscale and the cable, and the ones on the relay account, paired ones flagged.
    pub fn candidates(&self) -> Vec<Candidate> {
        let phones: Vec<PairedPhone> = self.paired().iter().map(|phone| phone.link.phone()).collect();
        let parts = self.parts();
        let found = parts.discovery.as_ref().map(|discovery| discovery.candidates(&phones)).unwrap_or_default();
        match parts.relay_account() {
            Some(account) if self.relay_signed_in() => calm_link::candidates::with_account_phones(found, &account.devices(), &phones),
            _ => found,
        }
    }

    pub fn relay_signed_in(&self) -> bool {
        self.parts().relay_auth.as_ref().is_some_and(|auth| auth.access().is_some())
    }

    fn pairing_failed(&self, message: &str) {
        self.track(UsageEvent::PairingFailed(fail_reason(message)));
    }

    /// Pairs a found phone, or a typed address as `addr:host[:port]`. When the phone's Pair a computer page is
    /// closed, the failure says so and the same phone is dialed again quietly (`since` the first try) until the
    /// page opens and the code shows, someone cancels, or a few minutes pass.
    pub async fn pair_with(self: Here, key: String, since: Option<Millis>) -> bool {
        let quiet = since.is_some();
        let Some(computer) = self.parts().computer.clone() else { return false };
        let typed = key.strip_prefix(ADDRESS_KEY).and_then(address_target);
        let found = typed.is_none().then(|| self.candidates().into_iter().find(|candidate| candidate.key == key)).flatten();
        let mut target = match (typed, &found) {
            (Some(typed), _) => PairingTarget { name: typed.host.clone(), host: typed.host, port: typed.port, ..PairingTarget::default() },
            (None, Some(found)) => PairingTarget {
                name: found.name.clone(),
                host: found.host.clone(),
                port: found.port,
                tailscale_name: found.tailscale_name.clone(),
                fallback_host: found.tailscale_host.clone(),
                // A phone on the relay account pairs over the relay, wherever it is: it asks there, with no page to open
                // first. A quiet try waits for that page after the relay failed and the phone was dialed directly, so it
                // dials directly again.
                relay_key: found.relay_key.clone().filter(|_| !quiet && self.relay_signed_in()),
            },
            (None, None) => {
                if quiet {
                    let mut state = lock(&self.pairing);
                    if let Some(Pairing { stage: PairStage::Failed { waiting, .. }, .. }) = &mut state.shown {
                        *waiting = None;
                        drop(state);
                        self.changed();
                    }
                }
                return false;
            }
        };
        if target.tailscale_name.is_none() {
            // A typed Tailscale address counts too: its name is looked up on the tailnet.
            target.tailscale_name = tailnet_name_of(&target.host, &self.parts().sightings.tailnet_phones()).map(str::to_owned);
        }
        let name = target.name.clone();
        let (attempt, mut events) = PairingAttempt::start(computer, target, None);
        let id = {
            let mut state = lock(&self.pairing);
            let id = state.begin(attempt, quiet);
            if !quiet {
                state.show(stage(PairStage::Connecting { name: name.clone() }));
            }
            id
        };
        if !quiet {
            self.changed();
            self.track(UsageEvent::PairingStarted);
        }
        while let Some(event) = events.recv().await {
            match event {
                PairingEvent::Ask(ask) => {
                    // Asked here over the relay: the phone asked to pair at the same moment, so the person confirms
                    // on this computer.
                    let asked = ask.here.then_some(true);
                    self.show_ask(id, Pairing { asked, stage: ask.stage() });
                }
                PairingEvent::Paired(paired) => {
                    if lock(&self.pairing).over(id) {
                        self.finish_pairing(*paired);
                    }
                }
                PairingEvent::Failed(message) => self.pair_try_failed(id, key.clone(), name.clone(), &message, since),
            }
        }
        true
    }

    /// The code, unless the attempt was cancelled or replaced meanwhile.
    fn show_ask(&self, id: u64, pairing: Pairing) -> bool {
        let mut state = lock(&self.pairing);
        let on = state.is_on(id);
        if on {
            state.show(Some(pairing));
            drop(state);
            self.changed();
        }
        on
    }

    fn pair_try_failed(self: &Here, id: u64, key: String, name: String, message: &str, since: Option<Millis>) {
        let started = since.unwrap_or_else(now);
        let waiting = message == PAIRING_NOT_OPEN && now() - started < NOT_OPEN_GIVE_UP_MS;
        let turn = {
            let mut state = lock(&self.pairing);
            if !state.over(id) {
                return;
            }
            // Still closed on a quiet try: the failure already says so.
            if since.is_some() && waiting && state.is_waiting() {
                state.turn
            } else {
                let failed =
                    PairStage::Failed { name, message: message.into(), retry: Some(key.clone()), waiting: waiting.then_some(true) };
                let turn = state.show(stage(failed));
                drop(state);
                self.changed();
                if since.is_none() {
                    self.pairing_failed(message);
                }
                turn
            }
        };
        if waiting {
            self.after(NOT_OPEN_RETRY, move |engine| {
                let still = {
                    let state = lock(&engine.pairing);
                    state.turn == turn && state.is_waiting()
                };
                if still {
                    let again = engine.clone().pair_with(key, Some(started));
                    engine.spawn(async move {
                        again.await;
                    });
                }
            });
        }
    }

    /// Cancel, or the sheet closed.
    pub fn pair_cancel(&self) {
        let cancelled = lock(&self.pairing).attempt.take();
        // A cancelled attempt says nothing more by itself.
        if let Some(Attempt { attempt, quiet, .. }) = cancelled {
            attempt.cancel();
            if !quiet {
                self.pairing_failed("Cancelled");
            }
        }
        self.parts().cancel_qr();
        lock(&self.pairing).show(None);
        self.changed();
    }

    /// The person clicked Pair here, for a phone that asked to.
    pub fn pair_confirm(&self) {
        let approved = {
            let state = lock(&self.pairing);
            if !matches!(&state.shown, Some(Pairing { stage: PairStage::Confirm { .. }, .. })) {
                return;
            }
            state.attempt.as_ref().is_some_and(|attempt| attempt.attempt.approve())
        };
        if !approved && !self.parts().confirm_qr() {
            return;
        }
        let mut state = lock(&self.pairing);
        if let Some(Pairing { asked, stage: PairStage::Confirm { name, .. } }) = state.shown.clone() {
            state.show(Some(Pairing { asked, stage: PairStage::Connecting { name } }));
        }
        drop(state);
        self.changed();
    }

    /// Keeps a phone that confirmed pairing (by code or QR) and hands its connection to a link.
    pub fn finish_pairing(self: &Here, result: NewPairing) {
        let before = self.phone(&result.phone.id);
        let phone = keep_known_routes(result.phone.clone(), before.as_ref().map(|phone| phone.link.phone()).as_ref());
        if let Some(before) = &before {
            before.stop();
        }
        let name = phone.name.clone();
        let Some(paired) = self.add_link(phone, true) else { return };
        self.save_phones();
        paired.link.adopt(NewPairing { phone: paired.link.phone(), ..result });
        let turn = lock(&self.pairing).show(stage(PairStage::Done { name }));
        self.changed();
        self.track(UsageEvent::PairingFinished);
        self.after(DONE_SHOWS, move |engine| {
            let mut state = lock(&engine.pairing);
            if state.turn == turn {
                state.show(None);
                drop(state);
                engine.changed();
            }
        });
    }

    // ---- the QR code

    /// A phone scanned the code and waits for the person here. A code attempt still open is moot.
    pub fn qr_asked(&self, code: String, name: String, until: Millis) {
        let mut state = lock(&self.pairing);
        state.attempt = None;
        state.show(stage(PairStage::Confirm { name, code, until }));
        drop(state);
        self.changed();
    }

    pub fn qr_failed(&self, message: String) {
        let mut state = lock(&self.pairing);
        let name = match state.shown.take().map(|pairing| pairing.stage) {
            Some(
                PairStage::Connecting { name }
                | PairStage::Code { name, .. }
                | PairStage::Confirm { name, .. }
                | PairStage::Done { name }
                | PairStage::Failed { name, .. },
            ) => name,
            None => "Phone".into(),
        };
        self.pairing_failed(&message);
        state.show(stage(PairStage::Failed { name, message, retry: None, waiting: None }));
        drop(state);
        self.changed();
    }

    // ---- asked for by the phone

    /// A phone on the relay account asks to pair: someone tapped this computer on its Computers page. Unless a
    /// pairing is under way here, the pair's room opens and the phone is called there; once both show the code,
    /// CalmOS comes forward and asks. A failure before the code says nothing here: the phone says it.
    pub fn phone_asks_to_pair(self: &Here, from: &str) {
        let parts = self.parts();
        let device = parts.relay_account().and_then(|account| account.device(from));
        let (Some(computer), Some(device)) = (parts.computer.clone(), device) else { return };
        if device.role != RelayRole::Phone || lock(&self.pairing).busy() {
            return;
        }
        let name = if device.name.is_empty() { "Phone".to_owned() } else { device.name };
        let target =
            PairingTarget { name, host: RELAY_HOST.into(), port: PHONE_PORT, relay_key: Some(from.into()), ..PairingTarget::default() };
        let (attempt, mut events) = PairingAttempt::start(computer, target, None);
        let id = lock(&self.pairing).begin(attempt, false);
        self.track(UsageEvent::PairingStarted);
        let engine = self.clone();
        self.spawn(async move {
            // This attempt's own prompt: an earlier phone's failed one still on screen does not count.
            let mut shown = None;
            while let Some(event) = events.recv().await {
                match event {
                    PairingEvent::Ask(ask) => {
                        let name = ask.phone_name.clone();
                        if engine.show_ask(id, Pairing { asked: Some(true), stage: ask.stage() }) {
                            engine.ask_for_pairing(&name);
                            shown = Some(name);
                        }
                    }
                    PairingEvent::Paired(paired) => {
                        if lock(&engine.pairing).over(id) {
                            engine.finish_pairing(*paired);
                        }
                    }
                    PairingEvent::Failed(message) => {
                        if !lock(&engine.pairing).over(id) {
                            continue;
                        }
                        if let Some(name) = shown.take() {
                            engine.pairing_failed(&message);
                            let failed = PairStage::Failed { name, message, retry: None, waiting: None };
                            lock(&engine.pairing).show(Some(Pairing { asked: Some(true), stage: failed }));
                            engine.changed();
                        }
                    }
                }
            }
        });
    }

    /// Brings CalmOS forward to ask about a pairing the phone started, with a notification in case it cannot take the focus.
    fn ask_for_pairing(self: &Here, phone_name: &str) {
        let window = self.window(WindowKind::Main);
        if window.on_screen() && window.focused {
            return;
        }
        self.show_main(None, None);
        self.notice_with(
            Notice::new(format!("{phone_name} wants to pair"), "Check the code in CalmOS, then pair."),
            Click::Main(View::Home),
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_failed_pairing_is_counted_by_its_reason() {
        for (message, reason) in [
            ("Cancelled", "cancelled"),
            (PAIRING_NOT_OPEN, "not_open"),
            ("Pairing was cancelled on the phone", "declined"),
            ("The phone timed out", "timeout"),
            ("The phone closed the connection", "closed"),
            ("Could not reach the phone", "unreachable"),
            ("connect ECONNREFUSED", "unreachable"),
            ("Something else", "other"),
        ] {
            assert_eq!(fail_reason(message).as_str(), reason, "{message}");
        }
    }

    #[test]
    fn a_pairing_is_busy_until_it_is_done_or_over() {
        let failed = |waiting| PairStage::Failed { name: "Nord".into(), message: String::new(), retry: None, waiting };
        for (shown, busy) in [
            (None, false),
            (stage(PairStage::Connecting { name: "Nord".into() }), true),
            (stage(PairStage::Done { name: "Nord".into() }), false),
            (stage(failed(None)), false),
            (stage(failed(Some(true))), true),
        ] {
            assert_eq!(PairState { shown, ..PairState::default() }.busy(), busy);
        }
    }
}
