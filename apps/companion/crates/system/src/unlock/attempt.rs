//! The two things the sealed password is used for on this Mac itself: typing it into the lock screen, and unlocking the
//! login keychain. Both only with the phone's key and signature.

use std::sync::Arc;
use std::time::Duration;

use calm_types::bridge::PathKind;
use calm_types::protocol::Feature;
use serde_json::json;
use tokio::time::{Instant, sleep, timeout};
use zeroize::Zeroizing;

use super::keychain::{Answer, Approval, Mode};
use super::rules::{TryState, poll_wanted, someone_there, why_not};
use super::signed::{key_in, signature_in, unlock_payload};
use super::{Keychain, PhoneUnlock, password};
use crate::around::{Peer, Phone, Session};
use crate::machine::Cmd;
use crate::{Task, from_b64, lock, random, to_b64};

const POLL: Duration = Duration::from_millis(300);
/// A round trip slower than this is not a phone beside the computer.
const RTT_MAX: Duration = Duration::from_millis(50);
/// After typing, how long the screen has to unlock before it counts as failed.
const CONFIRM: Duration = Duration::from_secs(3);
/// calmos-keys takes about 70 ms for each of up to 1024 characters.
const TYPING: Duration = Duration::from_secs(90);

impl PhoneUnlock {
    /// The lock-screen check runs only while locked with Unlock with phone set up, until this lock's one try is used;
    /// nobody else pays for it. Nearby listens all the time while locked too, even with its own lock off.
    pub(super) fn sync_poll(self: &Arc<Self>) {
        let settings = self.app.settings();
        let want = {
            let mut state = lock(&self.state);
            let want = poll_wanted(*self.locked.borrow(), state.unlock_set_up(self.place.os, &settings));
            if !want {
                state.poll = None;
            } else if state.poll.is_none() {
                let unlock = Arc::downgrade(self);
                state.poll = Some(Task::spawn(async move {
                    loop {
                        sleep(POLL).await;
                        let Some(unlock) = unlock.upgrade() else { return };
                        if !unlock.tick() {
                            return;
                        }
                    }
                }));
            }
            want
        };
        self.nearby.watch_for_unlock(want);
    }

    /// One look at the lock screen; false once this lock's one try is used, and the check is over.
    fn tick(self: &Arc<Self>) -> bool {
        let phone = {
            let mut state = lock(&self.state);
            if state.tried_this_lock {
                // In one go with the look: a screen that locks again right now must find no check that is about to end.
                state.poll = None;
                return false;
            }
            state.file.phone_id.clone()
        };
        // Before the phones, which take more work to list: most of the time nobody is there.
        let idle = self.app.idle();
        if !someone_there(idle) {
            return true;
        }
        let Some(phone) = self.phone(phone.as_deref()) else { return true };
        let (settings, now) = (self.app.settings(), self.machine.now());
        let close_at = self.nearby.close_at(&phone.id);
        let Some(peer) = phone.peer().cloned() else { return true };
        {
            let mut state = lock(&self.state);
            let why = why_not(TryState {
                now,
                locked: *self.locked.borrow(),
                idle,
                tried_this_lock: state.tried_this_lock,
                last_try_at: state.last_try_at,
                close_at,
                path: phone.path,
                phone_offers: phone.offers(Feature::Unlock),
                set_up: state.unlock_set_up(self.place.os, &settings),
            });
            if state.busy || why.is_some() {
                return true;
            }
            state.busy = true;
            state.tried_this_lock = true;
            state.last_try_at = Some(now);
        }
        let unlock = self.clone();
        tokio::spawn(async move {
            let tried = unlock.attempt(&*peer, settings.unlock_ask_first).await;
            let result = match &tried {
                Ok(true) => Some(json!({ "t": "unlock.result", "ok": true })),
                // Unlocked some other way meanwhile: nothing to say.
                Ok(false) => None,
                Err(reason) => Some(json!({ "t": "unlock.result", "ok": false, "reason": reason })),
            };
            {
                let mut state = lock(&unlock.state);
                state.busy = false;
                match &tried {
                    Ok(true) => state.last_note = None,
                    Ok(false) => {}
                    Err(reason) => state.last_note = Some(reason.clone()),
                }
            }
            if tried.is_err() {
                unlock.app.changed();
            }
            if let Some(result) = result {
                peer.send(result);
            }
        });
        true
    }

    /// Whether it unlocked the screen, or why not.
    async fn attempt(&self, peer: &dyn Peer, ask_first: bool) -> Result<bool, String> {
        let sent_at = Instant::now();
        peer.request("unlock.ping", json!({}), Duration::from_secs(2)).await.map_err(|refused| refused.msg)?;
        if sent_at.elapsed() > RTT_MAX {
            return Err("The phone answered too slowly to be beside the Mac.".into());
        }
        let (nonce, t) = (to_b64(random::<32>()), self.machine.now());
        let wait = Duration::from_secs(if ask_first { 25 } else { 5 });
        let params = json!({ "nonce": nonce, "t": t, "askFirst": ask_first });
        let reply = peer.request("unlock.ask", params, wait).await.map_err(|refused| refused.msg)?;

        let file = lock(&self.state).file.clone();
        // Ask on phone first takes only a fingerprint approval; quiet mode takes either.
        let key = if reply["key"] == "approve" { file.approve_key } else { file.unlock_key.filter(|_| !ask_first) };
        let payload = unlock_payload(&nonce, &self.app.fingerprint(), t);
        if key.is_none_or(|key| signature_in(&reply["sig"], &key, &payload).is_none()) {
            return Err("The phone’s answer did not check out. Set up Unlock with phone again.".into());
        }
        if !*self.locked.borrow() {
            return Ok(false);
        }
        let k = reply["k"].as_str().and_then(from_b64);
        let password = k.zip(file.sealed).and_then(|(k, sealed)| password::open(&k, &self.unwrap(&sealed)?));
        let Some(password) = password else { return Err("Set up Unlock with phone again on the Mac.".into()) };

        // Wakes the display. It holds it awake for two seconds; typing starts sooner.
        tokio::spawn(self.machine.run(Cmd::new(["caffeinate", "-u", "-t", "2"], Duration::from_secs(5))));
        sleep(Duration::from_millis(400)).await;
        // Unlocked by hand meanwhile: the password must not land in whatever is in front now.
        if !*self.locked.borrow() {
            return Ok(false);
        }
        let typed = match self.place.native.find("calmos-keys") {
            Some(keys) => self.machine.run(Cmd::new([keys], TYPING).input(password)).await.ok(),
            None => false,
        };
        if !typed {
            return Err("The Mac would not take typing. Check Accessibility for CalmOS.".into());
        }
        let mut locked = self.locked.subscribe();
        let unlocked = matches!(timeout(CONFIRM, locked.wait_for(|locked| !locked)).await, Ok(Ok(_)));
        if !unlocked {
            return Err("The Mac did not unlock. If the password changed, set up Unlock with phone again.".into());
        }
        Ok(true)
    }

    // The login keychain.

    pub(super) fn watch_keychain(self: &Arc<Self>) {
        let (settings, computer) = (self.app.settings(), self.app.fingerprint());
        let file = {
            let mut state = lock(&self.state);
            state.keychain = None;
            state.keychain_status = None;
            if !state.unlock_set_up(self.place.os, &settings) || computer.is_empty() {
                return;
            }
            state.file.clone()
        };
        let (Some(key), Some(helper)) = (key_in(&json!(file.approve_key)), self.place.native.find("calmos-keychain")) else { return };
        // The system's own encryption itself needs the login keychain. Only that outer layer is taken off now, while
        // CalmOS has access. The inner copy still needs the phone.
        let Some(inner) = file.sealed.and_then(|sealed| self.unwrap(&sealed)) else { return };
        let approval = Arc::new(Approval::new(inner, key, computer));
        let mut watcher = self.machine.spawn(vec![helper, "watch".into()]);
        let (unlock, current) = (Arc::downgrade(self), approval.clone());
        let task = Task::spawn(async move {
            while let Some(states) = watcher.output.recv().await {
                let Some(unlock) = unlock.upgrade() else { return };
                for state in states {
                    let locked = state == b'L';
                    if locked {
                        lock(&unlock.state).check_keychain = false;
                    }
                    current.set_locked(locked);
                }
                unlock.ask_keychain();
            }
            // The helper ended by itself.
            if let Some(unlock) = unlock.upgrade()
                && unlock.keychain_is(&current)
            {
                let mut state = lock(&unlock.state);
                state.keychain = None;
                state.keychain_status = None;
            }
        });
        lock(&self.state).keychain = Some(Keychain { approval, _watcher: task });
    }

    fn keychain_is(&self, approval: &Arc<Approval>) -> bool {
        lock(&self.state).keychain.as_ref().is_some_and(|keychain| Arc::ptr_eq(&keychain.approval, approval))
    }

    fn keychain_phone(&self) -> Result<Session, &'static str> {
        let settings = self.app.settings();
        let phone = {
            let state = lock(&self.state);
            if !state.unlock_set_up(self.place.os, &settings) {
                return Err("Unlock not set up");
            }
            if *self.locked.borrow() || state.inactive || state.sleeping {
                return Err("Waiting for active Mac session");
            }
            state.file.phone_id.clone()
        };
        let Some(Phone { session: Some(session), features, path, .. }) = self.phone(phone.as_deref()) else {
            return Err("Waiting for paired phone");
        };
        if !features.contains(&Feature::Unlock) {
            return Err("Phone does not offer unlock");
        }
        if !features.contains(&Feature::LoginKeychain) {
            return Err("Phone does not offer keychain approval");
        }
        if !matches!(path, Some(PathKind::Lan | PathKind::Usb)) {
            return Err("Waiting for USB or Wi-Fi");
        }
        if self.machine.locked() != Some(false) {
            return Err("Mac screen locked or unavailable");
        }
        Ok(session)
    }

    /// A lock may have happened while the Mac was asleep or the phone was away: also told when a phone connects.
    pub fn ask_keychain(self: &Arc<Self>) {
        let (approval, mode) = {
            let state = lock(&self.state);
            let Some(keychain) = &state.keychain else { return };
            (keychain.approval.clone(), if state.check_keychain { Mode::Check } else { Mode::Unlock })
        };
        let unlock = self.clone();
        tokio::spawn(async move {
            let told = match approval.ask(mode, || unlock.keychain_phone()).await {
                None => return,
                Some(Answer::Told(why)) => why,
                Some(Answer::Password(password)) => {
                    unlock.unlock_keychain(&approval, password).await;
                    "Password sent to login keychain"
                }
            };
            if unlock.keychain_is(&approval) && lock(&unlock.state).keychain_status.replace(told) != Some(told) {
                println!("Login keychain: {told}");
            }
        });
    }

    async fn unlock_keychain(&self, approval: &Arc<Approval>, password: Zeroizing<Vec<u8>>) {
        let Some(helper) = self.place.native.find("calmos-keychain") else { return };
        let done = self.machine.run(Cmd::new([helper.as_str(), "unlock"], Duration::from_secs(5)).input(password)).await;
        if !done.ok() && self.keychain_is(approval) {
            self.app.notify(
                "Could not unlock the login keychain",
                "Enter your keychain password on the Mac. It may be different from your login password.",
            );
        }
    }
}
