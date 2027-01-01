//! Nearby on this computer: keeps each phone's beacon key, runs the system's Bluetooth scanner while it is needed,
//! dials a phone the moment it shows up, and locks the computer when the phone walks away (when that is turned on).
//! The rules are in [`crate::proximity`]; see docs/companion-protocol-remote.md.

use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::sync::{Arc, Mutex, Weak};
use std::time::Duration;

use calm_types::bridge::{NearbyKind, NearbyStatus, OsName};
use calm_types::protocol::Feature;
use calm_types::{Millis, Settings};
use serde::{Deserialize, Serialize};
use serde_json::json;
use tokio::sync::Notify;
use tokio::time::sleep;

use crate::around::{App, Phone, Power, Session};
use crate::machine::Machine;
use crate::proximity::{
    BEACON_SERVICE, BeaconKey, CLOSE_DBM, LockContext, NearOptions, NearTracker, SCANNER_SILENT_MS, ScanLine, ScanMode, ScanNeeds,
    ScanPlan, clock_offset, near_options, scan_plan,
};
use crate::remote::{Remote, Tools};
use crate::safe::Safe;
use crate::{Profile, Task, from_b64, lock, to_b64};

mod scanner;

/// While the scanner listens all the time: the walk-away lock and what Settings shows follow the beacon this closely.
const TICK: Duration = Duration::from_secs(2);
/// With no scanner, or one only listening for a phone to come back, only keys and the hello's features are kept up;
/// [`Nearby::poke`] brings a tick sooner. Without a key, or a phone to ask for one, only a poke brings a tick.
const IDLE_TICK: Duration = Duration::from_secs(15);
const KICK_EVERY_MS: Millis = 10_000;
const FILE: &str = "nearby.json";

#[derive(Default, Serialize, Deserialize)]
#[serde(default)]
struct KeysFile {
    /// Phone id to its beacon key, sealed, base64.
    keys: BTreeMap<String, String>,
    /// Phone id to how far its clock is ahead of ours.
    offsets: BTreeMap<String, Millis>,
    /// Phones whose beacon lists [`BEACON_SERVICE`], as their last `proximity.key` reply said.
    tagged: BTreeSet<String>,
}

fn off_words(reason: &str) -> &'static str {
    match reason {
        "unauthorized" => "Allow CalmOS to use Bluetooth in System Settings > Privacy & Security > Bluetooth",
        "unsupported" => "This computer cannot listen for Bluetooth beacons",
        _ => "Bluetooth is off on this computer",
    }
}

#[derive(Default)]
struct State {
    keys: BTreeMap<String, BeaconKey>,
    /// While every keyed phone is in here, the scan asks for the beacon's service alone.
    tagged: BTreeSet<String>,
    trackers: HashMap<String, NearTracker>,
    last_kick: HashMap<String, Millis>,
    /// When each phone's beacon was last heard Close by, whatever distance the lock uses.
    close_heard: HashMap<String, Millis>,
    /// The session each phone's key was asked for in.
    asked: HashMap<String, u64>,
    /// The running scanner, or the one about to restart, and what it was started for.
    scanner: Option<(ScanPlan, Task)>,
    scanning: bool,
    last_heard: Millis,
    listening_since: Option<Millis>,
    off_reason: Option<String>,
    /// Unlock with phone needs every reading now.
    unlock_waiting: bool,
    locking: bool,
    last_features: Vec<Feature>,
    last_status: Option<NearbyStatus>,
    ticker: Option<Task>,
}

impl State {
    fn forget(&mut self, id: &str) {
        self.keys.remove(id);
        self.tagged.remove(id);
        self.close_heard.remove(id);
        self.trackers.remove(id);
        self.last_kick.remove(id);
    }

    fn disarm_all(&mut self) {
        self.trackers.values_mut().for_each(NearTracker::disarm);
    }

    fn stop_scanner(&mut self) {
        self.scanner = None;
        self.scanning = false;
        self.listening_since = None;
        self.off_reason = None;
    }

    /// Takes in one line from the scanner, and says which phones are worth dialling now.
    fn hear(&mut self, line: ScanLine, now: Millis, options: NearOptions, phones: &[Phone]) -> Vec<String> {
        match &line {
            ScanLine::Off(reason) => {
                self.scanning = false;
                self.off_reason = Some(reason.clone());
                self.listening_since = None;
            }
            ScanLine::Ready => {
                self.scanning = true;
                self.off_reason = None;
            }
            ScanLine::Tick | ScanLine::Advert(_) => {}
        }
        let mut arrived = Vec::new();
        if !self.scanning {
            return arrived;
        }
        self.last_heard = now;
        self.listening_since.get_or_insert(now);
        let ScanLine::Advert(advert) = line else { return arrived };
        for (id, key) in &mut self.keys {
            if !key.accept(&advert.payload, now) {
                continue;
            }
            if advert.rssi >= CLOSE_DBM {
                self.close_heard.insert(id.clone(), now);
            }
            let just_arrived = self.trackers.entry(id.clone()).or_default().reading(now, advert.rssi, options);
            let away = phones.iter().any(|p| p.id == *id && p.session.is_none());
            let rested = self.last_kick.get(id).is_none_or(|at| now - at > KICK_EVERY_MS);
            if just_arrived && away && rested {
                self.last_kick.insert(id.clone(), now);
                arrived.push(id.clone());
            }
        }
        arrived
    }

    fn is_near(&self, phone: &Phone, now: Millis, options: NearOptions) -> bool {
        self.trackers.get(&phone.id).is_some_and(|t| t.is_near(now, options))
    }

    /// Whether every phone went, one of them just now. Then nothing locks again until one comes back.
    fn walked_away(&mut self, settings: &Settings, phones: &[Phone], idle: Duration, now: Millis) -> bool {
        if !settings.nearby_lock || self.locking {
            return false;
        }
        let options = near_options(settings.nearby_grace_s, settings.nearby_range);
        let keyed: Vec<_> = phones.iter().filter(|p| self.keys.contains_key(&p.id)).collect();
        if keyed.iter().any(|p| self.is_near(p, now, options)) {
            return false;
        }
        let due = keyed.iter().any(|p| {
            let phone_off = p.session.is_some() && !p.features.is_empty() && !p.offers(Feature::Proximity);
            let context = LockContext { enabled: true, listening_since: self.listening_since, idle: idle.as_millis() as Millis, phone_off };
            self.trackers.get(&p.id).is_some_and(|t| t.should_lock(now, options, context))
        });
        if due {
            self.disarm_all();
            self.locking = true;
        }
        due
    }
}

pub struct Nearby {
    app: Arc<dyn App>,
    machine: Arc<dyn Machine>,
    remote: Arc<Remote>,
    profile: Profile,
    /// Without one, keys last only for this run.
    safe: Option<Arc<dyn Safe>>,
    os: OsName,
    /// Whether this computer can listen for beacons at all.
    supported: bool,
    wake: Arc<Notify>,
    state: Mutex<State>,
}

impl Nearby {
    pub fn new(
        app: Arc<dyn App>,
        machine: Arc<dyn Machine>,
        remote: Arc<Remote>,
        profile: Profile,
        safe: Option<Arc<dyn Safe>>,
        os: OsName,
        tools: &Tools,
    ) -> Arc<Self> {
        let supported = os != OsName::Linux || (tools.has("bluetoothctl") && tools.has("busctl"));
        Arc::new(Self { app, machine, remote, profile, safe, os, supported, wake: Arc::default(), state: Mutex::default() })
    }

    /// When this phone's beacon was last heard Close by; `None` when not since it was keyed.
    pub fn close_at(&self, phone: &str) -> Option<Millis> {
        lock(&self.state).close_heard.get(phone).copied()
    }

    #[cfg(all(test, unix))]
    pub(crate) fn heard_close(&self, phone: &str) {
        lock(&self.state).close_heard.insert(phone.into(), self.machine.now());
    }

    /// This computer's hello: `remote` only while its switch is on, `proximity` only where it can listen.
    pub fn features(&self) -> Vec<Feature> {
        let remote = self.app.settings().phone_remote;
        let mut offers = self.app.offers();
        offers.retain(|f| (*f != Feature::Remote || remote) && (*f != Feature::Proximity || self.supported));
        offers
    }

    pub fn start(self: &Arc<Self>) {
        let features = self.features();
        let (nearby, wake) = (Arc::downgrade(self), self.wake.clone());
        let ticker = Task::spawn(async move {
            let mut wait = Some(TICK);
            loop {
                match wait {
                    Some(wait) => tokio::select! { () = wake.notified() => {}, () = sleep(wait) => {} },
                    None => wake.notified().await,
                }
                let Some(nearby) = nearby.upgrade() else { return };
                wait = nearby.tick();
            }
        });
        let mut state = lock(&self.state);
        self.load_keys(&mut state);
        state.last_features = features;
        state.ticker = Some(ticker);
    }

    pub fn stop(&self) {
        let mut state = lock(&self.state);
        state.ticker = None;
        state.stop_scanner();
    }

    /// Something Nearby follows changed (a phone connected or left, a setting): look now rather than at the next slow
    /// tick.
    pub fn poke(&self) {
        self.wake.notify_one();
    }

    /// Unlock with phone is set up and the computer is locked, the one time an unlock can happen: every reading
    /// counts then, even with the walk-away lock off.
    pub fn watch_for_unlock(&self, on: bool) {
        lock(&self.state).unlock_waiting = on;
        self.poke();
    }

    /// The phone made a new key (`proximity.changed`): ask for it again.
    pub fn key_changed(&self, phone: &str) {
        lock(&self.state).asked.remove(phone);
        self.poke();
    }

    pub fn power(&self, event: Power) {
        let mut state = lock(&self.state);
        if matches!(event, Power::ScreenLocked | Power::WillSleep) {
            state.disarm_all();
        }
        if matches!(event, Power::WillSleep | Power::DidWake) {
            state.listening_since = None;
        }
    }

    pub fn status(&self) -> NearbyStatus {
        let (settings, phones) = (self.app.settings(), self.app.phones());
        self.status_of(&lock(&self.state), &settings, &phones)
    }

    fn status_of(&self, state: &State, settings: &Settings, phones: &[Phone]) -> NearbyStatus {
        let is = |state, reason: Option<&str>| NearbyStatus { state, reason: reason.map(Into::into), near: false, phone_name: None };
        if !self.supported {
            return is(NearbyKind::Unsupported, Some("Nearby is not available on this computer"));
        }
        let keyed: Vec<_> = phones.iter().filter(|p| state.keys.contains_key(&p.id)).collect();
        let Some(first) = keyed.first() else { return is(NearbyKind::PhoneOff, None) };
        if let Some(reason) = &state.off_reason {
            return is(NearbyKind::Blocked, Some(off_words(reason)));
        }
        let (now, options) = (self.machine.now(), near_options(settings.nearby_grace_s, settings.nearby_range));
        let near = keyed.iter().find(|p| state.is_near(p, now, options));
        NearbyStatus { near: near.is_some(), phone_name: Some(near.unwrap_or(first).name.clone()), ..is(NearbyKind::Listening, None) }
    }

    /// One look at keys, features, the scanner and the lock. Returns how long until the next one, soon while the
    /// scanner is wanted all the time; `None` when only a poke can bring something new.
    fn tick(self: &Arc<Self>) -> Option<Duration> {
        let (settings, phones, features) = (self.app.settings(), self.app.phones(), self.features());
        let (idle, now) = (self.app.idle().unwrap_or_default(), self.machine.now());

        let mut state = lock(&self.state);
        let offers_changed = features != state.last_features;
        state.last_features = features;
        let ask = self.sync_keys(&mut state, &phones);
        if now - state.last_heard > SCANNER_SILENT_MS {
            state.listening_since = None;
        }
        let continuous = self.sync_scanner(&mut state, &settings, &phones);
        let walked_away = continuous && state.walked_away(&settings, &phones, idle, now);
        let status = self.status_of(&state, &settings, &phones);
        let status_changed = state.last_status.as_ref() != Some(&status);
        state.last_status = Some(status);
        // Asking a phone for its key can fail, and is tried again at the next look.
        let idle_looks = !state.keys.is_empty() || phones.iter().any(|p| p.session.is_some() && p.offers(Feature::Proximity));
        drop(state);

        if offers_changed {
            phones.iter().for_each(|p| self.app.say_hello(&p.id));
        }
        for (phone, session) in ask {
            tokio::spawn(self.clone().fetch_key(phone, session));
        }
        if walked_away {
            let nearby = self.clone();
            tokio::spawn(async move {
                nearby.remote.lock_screen().await;
                lock(&nearby.state).locking = false;
            });
        }
        if status_changed {
            self.app.changed();
        }
        if continuous { Some(TICK) } else { idle_looks.then_some(IDLE_TICK) }
    }

    /// Forgets the keys of phones that went or stopped offering proximity, and says which sessions to ask for one.
    fn sync_keys(&self, state: &mut State, phones: &[Phone]) -> Vec<(String, Session)> {
        let mut gone: Vec<String> = state.keys.keys().filter(|id| !phones.iter().any(|p| p.id == **id)).cloned().collect();
        let mut ask = Vec::new();
        for phone in phones.iter().filter(|p| !p.features.is_empty()) {
            let Some(session) = &phone.session else { continue };
            if !phone.offers(Feature::Proximity) {
                state.asked.remove(&phone.id);
                gone.extend(state.keys.contains_key(&phone.id).then(|| phone.id.clone()));
            } else if state.asked.insert(phone.id.clone(), session.id) != Some(session.id) {
                ask.push((phone.id.clone(), session.clone()));
            }
        }
        if !gone.is_empty() {
            gone.iter().for_each(|id| state.forget(id));
            self.save_keys(state);
        }
        ask
    }

    async fn fetch_key(self: Arc<Self>, phone: String, session: Session) {
        let sent_at = self.machine.now();
        let Ok(reply) = session.peer.request("proximity.key", json!({}), Duration::from_secs(10)).await else {
            let mut state = lock(&self.state);
            if state.asked.get(&phone) == Some(&session.id) {
                state.asked.remove(&phone);
            }
            return;
        };
        let key = reply["key"].as_str().and_then(from_b64).and_then(|key| key.as_slice().try_into().ok());
        let Some(key) = key else { return };
        {
            let mut state = lock(&self.state);
            state.keys.insert(phone.clone(), BeaconKey::new(key, clock_offset(&reply["now"], sent_at, self.machine.now())));
            // Older phones send no service: they are listened for among every device.
            if reply["service"] == BEACON_SERVICE {
                state.tagged.insert(phone);
            } else {
                state.tagged.remove(&phone);
            }
            self.save_keys(&state);
        }
        self.poke();
        self.app.changed();
    }

    /// Starts, changes or stops the scanner; true while it listens all the time.
    fn sync_scanner(self: &Arc<Self>, state: &mut State, settings: &Settings, phones: &[Phone]) -> bool {
        let keyed: Vec<&str> = state.keys.keys().map(String::as_str).collect();
        let plan = scan_plan(&ScanNeeds {
            keyed: &keyed,
            tagged: &state.tagged,
            lock: settings.nearby_lock,
            unlock: state.unlock_waiting,
            away: phones.iter().any(|p| p.session.is_none() && state.keys.contains_key(&p.id)),
        })
        .filter(|_| self.supported);
        // Only the macOS helper listens for one service, and the Windows one does not listen in bursts either.
        let fits = |running: &ScanPlan| {
            plan.is_some_and(|plan| match self.os {
                OsName::Darwin => plan == *running,
                OsName::Linux => plan.mode == running.mode,
                OsName::Win32 => true,
            })
        };
        if state.scanner.as_ref().is_some_and(|(running, _)| !fits(running)) {
            state.stop_scanner();
        }
        if let (Some(plan), None) = (plan, &state.scanner) {
            let scan = scanner::keep_scanning(self.machine.clone(), self.os, plan, Listener(Arc::downgrade(self)));
            state.scanner = Some((plan, Task::spawn(scan)));
        }
        plan.is_some_and(|plan| plan.mode == ScanMode::Continuous)
    }

    fn on_line(&self, line: ScanLine) {
        let (settings, phones) = (self.app.settings(), self.app.phones());
        let options = near_options(settings.nearby_grace_s, settings.nearby_range);
        let arrived = lock(&self.state).hear(line, self.machine.now(), options, &phones);
        arrived.iter().for_each(|id| self.app.kick(id));
    }

    fn load_keys(&self, state: &mut State) {
        let Some(safe) = &self.safe else { return };
        let file: KeysFile = self.profile.read_json(FILE);
        for (id, sealed) in file.keys {
            // A key from another keychain: the phone gives it again on its next hello.
            let key = from_b64(&sealed).and_then(|sealed| safe.open(&sealed)).and_then(|text| from_b64(&text)?.as_slice().try_into().ok());
            let Some(key) = key else { continue };
            if file.tagged.contains(&id) {
                state.tagged.insert(id.clone());
            }
            let offset = file.offsets.get(&id).copied().unwrap_or_default();
            state.keys.insert(id, BeaconKey::new(key, offset));
        }
    }

    fn save_keys(&self, state: &State) {
        let Some(safe) = &self.safe else { return };
        let mut file = KeysFile { tagged: state.tagged.clone(), ..KeysFile::default() };
        for (id, beacon) in &state.keys {
            let Some(sealed) = safe.seal(&zeroize::Zeroizing::new(to_b64(&beacon.key[..]))) else { return };
            file.keys.insert(id.clone(), to_b64(sealed));
            file.offsets.insert(id.clone(), beacon.offset);
        }
        // Not saved: the phone gives its key again after the next start.
        let _ = self.profile.write_json(FILE, &file);
    }
}

/// What the scanner's task holds of Nearby, so it ends with it.
struct Listener(Weak<Nearby>);

impl Listener {
    fn heard(&self, line: ScanLine) {
        if let Some(nearby) = self.0.upgrade() {
            nearby.on_line(line);
        }
    }

    /// The program ended by itself. Why it was off, if it said, stays until it is ready again.
    fn ended(&self) {
        if let Some(nearby) = self.0.upgrade() {
            let mut state = lock(&nearby.state);
            state.scanning = false;
            state.listening_since = None;
        }
    }
}

#[cfg(test)]
mod tests;
