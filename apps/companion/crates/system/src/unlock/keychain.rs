//! One fingerprint per lock of the Mac's login keychain. An old answer cannot unlock a later lock.

use std::sync::Mutex;
use std::time::Duration;

use calm_types::bridge::Refused;
use serde_json::json;
use zeroize::Zeroizing;

use super::password;
use super::signed::{keychain_payload, signature_in};
use crate::around::Session;
use crate::{from_b64, lock, random, to_b64};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Mode {
    Unlock,
    /// The same request while the keychain is already open. It never opens the password.
    Check,
}

#[derive(Debug, PartialEq)]
pub(super) enum Answer {
    /// Approved: the login password, for the helper.
    Password(Zeroizing<Vec<u8>>),
    /// How it went, for the diagnostics.
    Told(&'static str),
}

#[derive(Default)]
struct State {
    locked: Option<bool>,
    asked: bool,
    round: u64,
}

pub(super) struct Approval {
    /// The sealed password without the system keychain's own encryption around it.
    sealed: Zeroizing<String>,
    approve_key: String,
    computer: String,
    state: Mutex<State>,
}

impl Approval {
    pub fn new(sealed: Zeroizing<String>, approve_key: String, computer: String) -> Self {
        Self { sealed, approve_key, computer, state: Mutex::default() }
    }

    pub fn set_locked(&self, locked: bool) {
        let mut state = lock(&self.state);
        if state.locked != Some(locked) {
            *state = State { locked: Some(locked), asked: false, round: state.round + 1 };
        }
    }

    pub fn cancel(&self) {
        lock(&self.state).round += 1;
    }

    /// Asks the phone, at most once per lock. `phone` is asked for again after the answer, which counts only in the
    /// session it was asked in. `None` when there was nothing to ask.
    pub async fn ask(&self, mode: Mode, phone: impl Fn() -> Result<Session, &'static str>) -> Option<Answer> {
        let wanted = |state: &State| state.locked == Some(mode == Mode::Unlock) && !state.asked;
        if !wanted(&lock(&self.state)) {
            return None;
        }
        let session = match phone() {
            Ok(session) => session,
            Err(why) => return Some(Answer::Told(why)),
        };
        let round = {
            let mut state = lock(&self.state);
            if !wanted(&state) {
                return None;
            }
            state.asked = true;
            state.round
        };
        let nonce = to_b64(random::<32>());
        let reply = session.peer.request("unlock.keychain", json!({ "nonce": nonce }), Duration::from_secs(25)).await;
        let same_round = lock(&self.state).round == round;
        let same_session = || phone().is_ok_and(|now| now.id == session.id);
        Some(match reply {
            _ if !same_round => Answer::Told("Session changed during approval"),
            Err(refused) => Answer::Told(why_refused(&refused)),
            Ok(_) if !same_session() => Answer::Told("Session changed during approval"),
            Ok(reply) if signature_in(&reply["sig"], &self.approve_key, &keychain_payload(&nonce, &self.computer)).is_none() => {
                Answer::Told("Phone signature did not match")
            }
            Ok(reply) => match reply["k"].as_str().and_then(from_b64).filter(|k| k.len() == 32) {
                None => Answer::Told("Invalid phone key"),
                Some(_) if mode == Mode::Check => Answer::Told("Fingerprint verified. No password opened"),
                Some(k) => {
                    password::open(&k, &self.sealed).map_or(Answer::Told("Phone key did not match the saved password"), Answer::Password)
                }
            },
        })
    }
}

/// The phone's own words can hold anything: only known kinds are told.
fn why_refused(refused: &Refused) -> &'static str {
    let msg = refused.msg.to_lowercase();
    let known = [
        ("set up unlock", "Phone has no unlock key for this Mac"),
        ("fingerprints changed", "Phone fingerprints changed"),
        ("notifications", "Phone notifications unavailable"),
        ("not approved", "Declined or expired on phone"),
        ("fingerprint", "Phone fingerprint unavailable"),
        ("same wi-fi", "Phone rejected the network route"),
        ("did not answer", "Phone did not answer"),
    ];
    let found = known.into_iter().find(|(words, _)| msg.contains(words)).map(|(_, told)| told);
    found.unwrap_or(if refused.code == "denied" { "Phone denied access" } else { "Approval request failed" })
}

#[cfg(test)]
mod tests {
    use std::sync::Arc;
    use std::sync::atomic::{AtomicBool, Ordering};

    use serde_json::Value;

    use super::super::signed::unlock_payload;
    use super::*;
    use crate::fakes::{FakePeer, PhoneKey, refused};

    const COMPUTER: &str = "0123456789abcdef";

    struct Setup {
        key: PhoneKey,
        k: String,
        approval: Approval,
    }

    fn setup() -> Setup {
        let (key, (k, sealed)) = (PhoneKey::new(), password::seal("test ✓"));
        let approval = Approval::new(Zeroizing::new(sealed), key.spki(), COMPUTER.into());
        Setup { k: to_b64(*k), approval, key }
    }

    impl Setup {
        /// A phone that approves, after `change` had its say.
        fn phone(&self, change: impl Fn(&str, &mut Value) + Send + Sync + 'static) -> Arc<FakePeer> {
            let (key, k) = (self.key.clone(), self.k.clone());
            FakePeer::new(move |t, params| {
                assert_eq!(t, "unlock.keychain");
                let nonce = params["nonce"].as_str().unwrap();
                let mut reply = json!({ "sig": key.sign(&keychain_payload(nonce, COMPUTER)), "k": k });
                change(nonce, &mut reply);
                Ok(reply)
            })
        }
        async fn ask(&self, mode: Mode, peer: &Arc<FakePeer>) -> Option<Answer> {
            self.approval.ask(mode, || Ok(Session { id: 1, peer: peer.clone() })).await
        }
    }

    fn password() -> Option<Answer> {
        Some(Answer::Password(Zeroizing::new("test ✓".into())))
    }

    #[tokio::test]
    async fn it_waits_for_the_phone_and_asks_once_per_lock() {
        let s = setup();
        let peer = s.phone(|_, _| {});
        assert_eq!(s.ask(Mode::Unlock, &peer).await, None);
        s.approval.set_locked(true);
        assert_eq!(s.approval.ask(Mode::Unlock, || Err("Waiting for paired phone")).await, Some(Answer::Told("Waiting for paired phone")));
        assert_eq!(tokio::join!(s.ask(Mode::Unlock, &peer), s.ask(Mode::Unlock, &peer)), (password(), None));
        s.approval.set_locked(true);
        assert_eq!(s.ask(Mode::Unlock, &peer).await, None);
        s.approval.set_locked(false);
        assert_eq!(s.ask(Mode::Unlock, &peer).await, None);
        s.approval.set_locked(true);
        assert_eq!(s.ask(Mode::Unlock, &peer).await, password());
        let asked = lock(&peer.asked);
        assert_eq!(asked.len(), 2);
        assert_ne!(asked[0].1["nonce"], asked[1].1["nonce"]);
    }

    #[tokio::test]
    async fn the_check_waits_for_an_open_keychain_and_never_opens_the_password() {
        let s = setup();
        let peer = s.phone(|_, _| {});
        assert_eq!(s.ask(Mode::Check, &peer).await, None);
        s.approval.set_locked(false);
        assert_eq!(s.ask(Mode::Check, &peer).await, Some(Answer::Told("Fingerprint verified. No password opened")));
        assert_eq!(s.ask(Mode::Check, &peer).await, None);
        s.approval.set_locked(true);
        assert_eq!(s.ask(Mode::Check, &peer).await, None);
        assert_eq!(peer.asked().len(), 1);
    }

    #[tokio::test]
    async fn a_wrong_answer_leaves_the_password_sealed_without_a_retry() {
        let s = setup();
        let key = [(); 2].map(|()| s.key.clone());
        let [replay, screen] = key;
        let old = to_b64([5; 32]);
        for (peer, told) in [
            (
                s.phone(move |_, reply| reply["sig"] = json!(replay.sign(&keychain_payload(&old, COMPUTER)))),
                "Phone signature did not match",
            ),
            (
                s.phone(move |nonce, reply| reply["sig"] = json!(screen.sign(&unlock_payload(nonce, COMPUTER, 123)))),
                "Phone signature did not match",
            ),
            (s.phone(|_, reply| reply["k"] = json!(to_b64(random::<32>()))), "Phone key did not match the saved password"),
            (s.phone(|_, reply| reply["k"] = json!("AAAA")), "Invalid phone key"),
            (
                FakePeer::new(|_, _| Err(refused("Set up Unlock with phone on the computer again (private detail)"))),
                "Phone has no unlock key for this Mac",
            ),
            (FakePeer::new(|_, _| Err(refused("something private"))), "Approval request failed"),
        ] {
            s.approval.set_locked(false);
            s.approval.set_locked(true);
            assert_eq!(s.ask(Mode::Unlock, &peer).await, Some(Answer::Told(told)));
            assert_eq!(s.ask(Mode::Unlock, &peer).await, None);
        }
    }

    #[tokio::test(start_paused = true)]
    async fn an_answer_expires_when_the_keychain_relocks_the_session_ends_or_the_phone_leaves() {
        for change in ["relock", "cancel", "disconnect", "reconnect"] {
            let s = setup();
            let peer = s.phone(|_, _| {});
            *lock(&peer.takes) = Duration::from_secs(1);
            let (connected, again) = (AtomicBool::new(true), AtomicBool::new(false));
            s.approval.set_locked(true);
            let asked = s.approval.ask(Mode::Unlock, || {
                let id = 1 + u64::from(again.load(Ordering::Relaxed));
                connected.load(Ordering::Relaxed).then(|| Session { id, peer: peer.clone() }).ok_or("Waiting for paired phone")
            });
            let changes = async {
                tokio::time::sleep(Duration::from_millis(500)).await;
                match change {
                    "relock" => {
                        s.approval.set_locked(false);
                        s.approval.set_locked(true);
                    }
                    "cancel" => s.approval.cancel(),
                    "disconnect" => connected.store(false, Ordering::Relaxed),
                    _ => again.store(true, Ordering::Relaxed),
                }
            };
            assert_eq!(tokio::join!(asked, changes).0, Some(Answer::Told("Session changed during approval")), "{change}");
        }
    }
}
