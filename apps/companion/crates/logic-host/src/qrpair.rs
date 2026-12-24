//! The computer side of QR pairing, as rules; the connections themselves are the caller's.
//!
//! While the Add phone sheet is open it shows a code holding this computer's key and a fresh secret,
//! and keeps dialing every found phone. Only the phone that scanned the code can prove it; every other
//! phone fails quietly and is tried again later. The first phone through spends the code: dialing
//! stops, and nothing is stored until the person clicks Pair on the computer.

use calm_types::Millis;
use calm_types::bridge::Candidate;

/// How often the found phones are dialed again.
pub const PROBE_EVERY_MS: u64 = 2500;
/// As long as the phone's pairing window.
pub const QR_LIFETIME_MS: Millis = 2 * 60_000;
const MAX_IN_FLIGHT: usize = 4;

/// One attempt to pair, one for each host and port at a time.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct AttemptId(u64);

#[derive(Clone, Debug, PartialEq, Eq)]
struct Attempt {
    id: AttemptId,
    host: String,
    port: u16,
}

/// The state of QR pairing. Methods return the attempts to cancel, which tells their phones no.
#[derive(Clone, Debug, Default)]
pub struct QrRounds {
    /// When the code being shown stops pairing.
    ends: Option<Millis>,
    in_flight: Vec<Attempt>,
    /// The phone that proved it scanned the code, waiting for the person.
    waiting: Option<AttemptId>,
    made: u64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Through {
    /// Ask the person to confirm.
    Ask,
    /// Another phone was first, or the code is gone: say no.
    Refuse,
}

impl QrRounds {
    /// Drops the last code for a new one. False while a phone waits for the person: then no new code is
    /// shown.
    #[must_use]
    pub fn start(&mut self, now: Millis) -> (bool, Vec<AttemptId>) {
        let dropped = self.stop();
        let shows = self.waiting.is_none();
        self.ends = shows.then_some(now + QR_LIFETIME_MS);
        (shows, dropped)
    }

    /// Whether the code is still good; once it is not, call [`Self::stop`].
    pub fn live(&self, now: Millis) -> bool {
        self.ends.is_some_and(|ends| now < ends)
    }

    /// The found phones to dial now: not paired, not being dialed, and only a few at once.
    pub fn probe<'a>(&mut self, candidates: &'a [Candidate], now: Millis) -> Vec<(AttemptId, &'a Candidate)> {
        let mut dial = Vec::new();
        if !self.live(now) {
            return dial;
        }
        for candidate in candidates {
            if self.in_flight.len() >= MAX_IN_FLIGHT {
                break;
            }
            let dialing = self.in_flight.iter().any(|a| a.host == candidate.host && a.port == candidate.port);
            if candidate.paired || dialing {
                continue;
            }
            self.made += 1;
            let id = AttemptId(self.made);
            self.in_flight.push(Attempt { id, host: candidate.host.clone(), port: candidate.port });
            dial.push((id, candidate));
        }
        dial
    }

    /// This attempt's phone proved it scanned the code. The code works once: with [`Through::Ask`] the
    /// other attempts come back to cancel.
    #[must_use]
    pub fn through(&mut self, id: AttemptId) -> (Through, Vec<AttemptId>) {
        if self.waiting.is_some() || !self.in_flight.iter().any(|a| a.id == id) {
            return (Through::Refuse, Vec::new());
        }
        self.in_flight.retain(|a| a.id != id);
        self.waiting = Some(id);
        (Through::Ask, self.stop())
    }

    /// The attempt is over, paired or failed. True when it was the one the person was asked about, so
    /// they hear how it went. A phone that says yes without having been shown to the person may not
    /// pair: answer it `pair.no`.
    pub fn ended(&mut self, id: AttemptId) -> bool {
        self.in_flight.retain(|a| a.id != id);
        self.waiting.take_if(|waiting| *waiting == id).is_some()
    }

    /// The attempt the person confirms with Pair.
    pub fn waiting(&self) -> Option<AttemptId> {
        self.waiting
    }

    /// Drops the code: it no longer pairs. A phone already waiting for the person stays.
    #[must_use]
    pub fn stop(&mut self) -> Vec<AttemptId> {
        self.ends = None;
        self.in_flight.drain(..).map(|a| a.id).collect()
    }

    /// Cancel, or the sheet closed: the waiting phone is told no too.
    #[must_use]
    pub fn cancel(&mut self) -> Vec<AttemptId> {
        let waiting = self.waiting.take();
        self.stop().into_iter().chain(waiting).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use calm_types::bridge::PathKind;

    fn found(host: &str, paired: bool) -> Candidate {
        Candidate {
            key: format!("lan:{host}"),
            name: "Pixel".into(),
            host: host.into(),
            port: 47811,
            path: PathKind::Lan,
            routes: None,
            fingerprint: None,
            tailscale_name: None,
            tailscale_host: None,
            usb_host: None,
            relay_key: None,
            paired,
        }
    }

    fn dialing(rounds: &mut QrRounds, candidates: &[Candidate], now: Millis) -> Vec<AttemptId> {
        rounds.probe(candidates, now).into_iter().map(|(id, _)| id).collect()
    }

    #[test]
    fn unpaired_phones_are_dialed_one_attempt_each_and_a_few_at_once() {
        let mut rounds = QrRounds::default();
        let phones: Vec<_> = ["a", "b", "c", "d", "e"].map(|host| found(host, false)).into();
        assert!(dialing(&mut rounds, &phones, 0).is_empty(), "no code is shown yet");
        assert_eq!(rounds.start(0), (true, vec![]));
        assert_eq!(dialing(&mut rounds, &[found("p", true), found("a", false)], 0).len(), 1);
        let more = dialing(&mut rounds, &phones, 1);
        assert_eq!(more.len(), MAX_IN_FLIGHT - 1);
        assert!(dialing(&mut rounds, &phones, 2).is_empty());
        // One that said no quietly is tried again.
        assert!(!rounds.ended(more[0]));
        assert_eq!(dialing(&mut rounds, &phones, 3).len(), 1);
        assert!(dialing(&mut rounds, &phones, QR_LIFETIME_MS).is_empty(), "the code ran out");
    }

    #[test]
    fn the_first_phone_through_spends_the_code() {
        let mut rounds = QrRounds::default();
        let _ = rounds.start(0);
        let ids = dialing(&mut rounds, &[found("a", false), found("b", false)], 0);
        assert_eq!(rounds.through(ids[0]), (Through::Ask, vec![ids[1]]));
        assert_eq!(rounds.through(ids[1]).0, Through::Refuse);
        assert!(!rounds.live(1));
        // No new code while the person is asked.
        assert_eq!(rounds.start(2), (false, vec![]));
        assert_eq!(rounds.waiting(), Some(ids[0]));
        // Only the end of the phone they were asked about is theirs to hear.
        assert!(!rounds.ended(ids[1]) && rounds.ended(ids[0]));
        assert!(rounds.start(3).0);
    }

    #[test]
    fn cancel_says_no_to_the_waiting_phone_and_closing_the_code_does_not() {
        let mut rounds = QrRounds::default();
        let _ = rounds.start(0);
        let ids = dialing(&mut rounds, &[found("a", false)], 0);
        let _ = rounds.through(ids[0]);
        assert!(rounds.stop().is_empty());
        assert_eq!(rounds.waiting(), Some(ids[0]));
        assert_eq!(rounds.cancel(), ids);
        assert!(!rounds.ended(ids[0]), "cancelled here, so there is nothing to tell");
    }
}
