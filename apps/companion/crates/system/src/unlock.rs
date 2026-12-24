//! Unlock with phone and sudo with phone on this computer, both off until the person sets them up in Settings >
//! Phone as a remote. See docs/companion-protocol-unlock.md.
//!
//! Unlock (macOS): the login password is checked and sealed with a fresh key that only the phone keeps; the sealed copy
//! stays here inside the system keychain's encryption. When someone is at the locked computer and the phone is close by
//! on USB or the same Wi-Fi, the phone is asked once for the key; its signed answer opens the password, which
//! calmos-keys types into the lock screen. One try per lock.
//!
//! Login keychain (macOS): the same sealed password with a separate fingerprint approval, once per keychain lock.
//!
//! sudo and admin prompts: pam_calmos and the CalmOSAuth plugin ask over a socket ([`server`]). Admin prompts need
//! Unlock with phone set up, since that is where the sealed password and its key live.

// Windows has neither sudo nor the socket: only what Settings asks for is used there.
#![cfg_attr(not(unix), allow(dead_code))]

use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::bridge::{OsName, Outcome, UnlockStatus};
use calm_types::protocol::Feature;
use calm_types::{Millis, Settings};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value, json};
use tokio::sync::watch;
use tokio::time::sleep;
use zeroize::Zeroizing;

use crate::around::{App, Peer, Phone, Power};
use crate::machine::{Cmd, Machine};
use crate::nearby::Nearby;
use crate::safe::Safe;
use crate::{Profile, Task, from_b64, lock, to_b64};

mod admin;
mod attempt;
mod keychain;
mod password;
mod place;
mod rules;
#[cfg(unix)]
mod server;
mod signed;

pub use admin::as_admin;
pub use place::{AuthFiles, Native, Place};

use admin::outcome;
use rules::{AuthPhone, CHECK_MS, COVERS_ALL, Went};
use signed::key_in;

const FILE: &str = "unlock.json";
const INSTALL: Duration = Duration::from_secs(120);
/// Wrapping every admin right takes about a second each: a minute or two.
const AUTH_INSTALL: Duration = Duration::from_secs(600);
/// Wrapped by every install, and asked by many prompts.
const ALWAYS_WRAPPED: &str = "system.privilege.admin";
const WRAPPED_MARK: &str = "com.vkpdeveloper.calmos.phone.";
/// How long Settings shows how the last admin prompt went.
const LAST_SHOWN_MS: Millis = 30 * 60_000;
const MINUTE_MS: Millis = 60_000;

const NO_SUDO: &str = "This build of CalmOS does not include sudo with phone";
const NO_AUTH: &str = "This build of CalmOS does not include admin prompts with phone";

#[serde_with::skip_serializing_none]
#[derive(Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
struct UnlockFile {
    /// The phone that holds the key to `sealed`.
    phone_id: Option<String>,
    /// The sealed password, sealed again by the system keychain, base64.
    sealed: Option<String>,
    /// The phone's keys: quiet unlocks, and fingerprint approvals.
    unlock_key: Option<String>,
    approve_key: Option<String>,
    /// sudo with phone: the phone whose key pam_calmos pins.
    sudo_phone_id: Option<String>,
    sudo_key: Option<String>,
    /// Admin prompts with phone: the unlock phone's approval key, as pinned in /etc/calmos/auth.conf.
    auth_phone_id: Option<String>,
    auth_key: Option<String>,
    /// The installer version a notification last asked to update to, so it asks once.
    auth_update_told: Option<u32>,
    /// What another version of the app keeps here.
    #[serde(flatten)]
    other: Map<String, Value>,
}

#[derive(Default)]
struct State {
    file: UnlockFile,
    /// Another person switched in, or the Mac is asleep.
    inactive: bool,
    sleeping: bool,
    tried_this_lock: bool,
    last_try_at: Option<Millis>,
    busy: bool,
    poll: Option<Task>,
    last_note: Option<String>,
    keychain: Option<Keychain>,
    /// Ask the phone once while the keychain is open, to see that it would work.
    check_keychain: bool,
    keychain_status: Option<&'static str>,
    #[cfg(unix)]
    server: Option<server::Server>,
    auth: AuthCheck,
}

struct Keychain {
    approval: Arc<keychain::Approval>,
    _watcher: Task,
}

/// Whether an admin right still asks CalmOSAuth, looked at each minute while shown.
#[derive(Default)]
struct AuthCheck {
    wrapped: Option<bool>,
    at: Option<Millis>,
    checking: bool,
    /// Bumped by an install, so a check that started before it can't store what it read then.
    round: u64,
    /// Settings hears of it when the last prompt's words change by themselves.
    timer: bool,
    told_at: Option<Millis>,
}

impl State {
    fn unlock_set_up(&self, os: OsName, settings: &Settings) -> bool {
        os == OsName::Darwin && settings.unlock_with_phone && self.file.sealed.is_some()
    }

    fn sudo_on(&self, os: OsName, settings: &Settings) -> bool {
        os != OsName::Win32 && settings.sudo_with_phone && self.file.sudo_key.is_some()
    }

    /// The plugin is installed for this Mac, whatever has changed since.
    fn auth_installed(&self, os: OsName, settings: &Settings) -> bool {
        os == OsName::Darwin && settings.admin_prompts_with_phone && self.file.auth_key.is_some()
    }

    /// Installed, and still for the phone and password Unlock with phone holds now: forgetting it, or setting it up with
    /// another phone, leaves the plugin pinned to a key that can no longer open the password, so prompts go straight to
    /// the password until it is turned off and on again.
    fn auth_on(&self, os: OsName, settings: &Settings) -> bool {
        let file = &self.file;
        self.auth_installed(os, settings)
            && file.sealed.is_some()
            && file.auth_phone_id == file.phone_id
            && file.auth_key == file.approve_key
    }
}

pub struct PhoneUnlock {
    app: Arc<dyn App>,
    machine: Arc<dyn Machine>,
    nearby: Arc<Nearby>,
    profile: Profile,
    safe: Option<Arc<dyn Safe>>,
    place: Place,
    locked: watch::Sender<bool>,
    state: Mutex<State>,
}

impl PhoneUnlock {
    /// `check_keychain` is the `--check-login-keychain` flag.
    pub fn new(
        app: Arc<dyn App>,
        machine: Arc<dyn Machine>,
        nearby: Arc<Nearby>,
        profile: Profile,
        safe: Option<Arc<dyn Safe>>,
        place: Place,
        check_keychain: bool,
    ) -> Arc<Self> {
        let state = Mutex::new(State { check_keychain, ..State::default() });
        Arc::new(Self { app, machine, nearby, profile, safe, place, locked: watch::Sender::default(), state })
    }

    fn mac(&self) -> bool {
        self.place.os == OsName::Darwin
    }

    pub fn start(self: &Arc<Self>) {
        let file = self.profile.read_json(FILE);
        lock(&self.state).file = file;
        if self.mac() {
            if self.machine.locked() == Some(true) {
                self.power(Power::ScreenLocked);
            }
            self.watch_keychain();
        }
        self.sync_server();
        self.tell_update();
    }

    pub fn stop(&self) {
        let mut state = lock(&self.state);
        state.keychain = None;
        state.poll = None;
        #[cfg(unix)]
        {
            state.server = None;
        }
    }

    pub fn power(self: &Arc<Self>, event: Power) {
        if !self.mac() {
            return;
        }
        {
            let mut state = lock(&self.state);
            match event {
                Power::ScreenLocked => state.tried_this_lock = false,
                Power::ScreenUnlocked => {}
                Power::SessionInactive => state.inactive = true,
                Power::SessionActive => state.inactive = false,
                Power::WillSleep => state.sleeping = true,
                Power::DidWake => state.sleeping = false,
            }
            if matches!(event, Power::ScreenLocked | Power::SessionInactive | Power::WillSleep) {
                state.keychain.iter().for_each(|keychain| keychain.approval.cancel());
            }
        }
        match event {
            Power::ScreenLocked | Power::ScreenUnlocked => {
                self.locked.send_replace(event == Power::ScreenLocked);
                self.sync_poll();
            }
            _ => {}
        }
        if matches!(event, Power::ScreenUnlocked | Power::SessionActive | Power::DidWake) {
            self.ask_keychain();
        }
    }

    pub fn status(self: &Arc<Self>) -> UnlockStatus {
        let (settings, os) = (self.app.settings(), self.place.os);
        let (file, auth_on, auth_installed, note) = {
            let state = lock(&self.state);
            (state.file.clone(), state.auth_on(os, &settings), state.auth_installed(os, &settings), state.last_note.clone())
        };
        let (auth_problem, auth_fix, auth_last) = self.diagnosis(auth_on, &file);
        let phone = self.phone(file.phone_id.as_deref()).or_else(|| self.phone(file.sudo_phone_id.as_deref()));
        UnlockStatus {
            unlock_supported: self.mac(),
            sudo_supported: os != OsName::Win32,
            unlock_on: settings.unlock_with_phone && file.sealed.is_some(),
            sudo_on: settings.sudo_with_phone && file.sudo_key.is_some(),
            auth_supported: self.mac(),
            auth_on,
            auth_stale: auth_installed && !auth_on,
            auth_problem,
            auth_fix,
            auth_last,
            phone_name: phone.map(|phone| phone.name),
            phone_offers_unlock: self.offering(Feature::Unlock).is_some(),
            phone_offers_sudo: self.offering(Feature::Sudo).is_some(),
            note,
        }
    }

    /// How the last login keychain approval went, for the diagnostics.
    pub fn keychain_status(&self) -> Option<&'static str> {
        lock(&self.state).keychain_status
    }

    // Setting up.

    /// Checks the password, seals it, and hands the key to the connected phone that offers unlock.
    pub async fn setup(self: &Arc<Self>, password: Zeroizing<String>) -> Outcome {
        if !self.mac() {
            return outcome(false, "Unlock with phone works on a Mac for now");
        }
        if password.is_empty() || password.encode_utf16().count() > 1024 {
            return outcome(false, "Type your login password");
        }
        let Some(safe) = &self.safe else { return outcome(false, "This Mac cannot keep it safe right now") };
        let Some((phone, peer)) = self.offering(Feature::Unlock) else {
            return outcome(false, "Turn on Unlock this computer for this Mac on your phone, in Settings > Computers");
        };
        if !self.machine.may_press_keys(true) {
            return outcome(false, "Allow CalmOS in System Settings > Privacy & Security > Accessibility, then try again");
        }
        if !self.is_login_password(&password).await {
            return outcome(false, "That isn't the login password for this Mac");
        }
        let (k, sealed) = password::seal(&password);
        // Before the phone keeps the new key: a Mac that cannot keep its half must not replace the one that works.
        let Some(sealed) = safe.seal(&sealed) else { return outcome(false, "This Mac cannot keep it safe right now") };
        let reply = match peer.request("unlock.setup", json!({ "k": to_b64(*k) }), Duration::from_secs(15)).await {
            Ok(reply) => reply,
            Err(refused) => return outcome(false, refused.msg),
        };
        let Some(unlock_key) = key_in(&reply["unlockKey"]) else { return outcome(false, "The phone did not answer with its key") };
        self.save(|file| {
            file.phone_id = Some(phone.id);
            file.sealed = Some(to_b64(sealed));
            file.unlock_key = Some(unlock_key);
            file.approve_key = key_in(&reply["approveKey"]);
        });
        lock(&self.state).last_note = None;
        self.app.edit_settings(Box::new(|settings| settings.unlock_with_phone = true));
        self.watch_keychain();
        self.sync_poll();
        outcome(true, format!("{} can unlock this Mac now", phone.name))
    }

    /// Without putting it on a command line.
    async fn is_login_password(&self, password: &str) -> bool {
        let argv = ["osascript", "-l", "JavaScript", "-e", include_str!("../scripts/password-mac.js"), &self.place.user];
        let done = self.machine.run(Cmd::new(argv, Duration::from_secs(10)).input(Zeroizing::new(password.into()))).await;
        done.ok() && done.stdout.trim() == "OK"
    }

    /// Turns unlocking off: the sealed password goes here, and its key goes on the phone.
    pub fn forget(self: &Arc<Self>) {
        let phone = lock(&self.state).file.phone_id.clone();
        if let Some(peer) = self.phone(phone.as_deref()).as_ref().and_then(Phone::peer) {
            let asked = peer.request("unlock.forget", json!({}), Duration::from_secs(5));
            tokio::spawn(async move { drop(asked.await) });
        }
        self.save(|file| {
            file.phone_id = None;
            file.sealed = None;
            file.unlock_key = None;
            file.approve_key = None;
        });
        {
            let mut state = lock(&self.state);
            state.keychain = None;
            state.keychain_status = None;
            state.last_note = None;
        }
        self.app.edit_settings(Box::new(|settings| settings.unlock_with_phone = false));
        self.sync_poll();
    }

    /// Puts pam_calmos in place, with the phone's approval key, after the system's administrator prompt.
    pub async fn sudo_install(self: &Arc<Self>) -> Outcome {
        if self.place.os == OsName::Win32 {
            return outcome(false, "sudo with phone works on a Mac or Linux for now");
        }
        let Some((phone, peer)) = self.offering(Feature::Sudo) else {
            return outcome(false, "Turn on Approve admin commands for this Mac on your phone, in Settings > Computers");
        };
        let (module, script) = if self.mac() { ("pam_calmos.so.2", "install-mac.sh") } else { ("pam_calmos.so", "install-linux.sh") };
        let (Some(module), Some(script)) = (self.place.native.find(module), self.place.native.find(script)) else {
            return outcome(false, NO_SUDO);
        };
        let key = match peer.request("sudo.key", json!({}), Duration::from_secs(15)).await {
            Ok(reply) => key_in(&reply["key"]),
            Err(refused) => return outcome(false, refused.msg),
        };
        let Some(key) = key else { return outcome(false, "The phone did not answer with its key") };
        let ran = as_admin(&*self.machine, self.place.os, &[&script, &module, &key], INSTALL).await;
        if !ran.ok {
            return ran;
        }
        self.save(|file| {
            file.sudo_phone_id = Some(phone.id);
            file.sudo_key = Some(key);
        });
        self.app.edit_settings(Box::new(|settings| settings.sudo_with_phone = true));
        self.sync_server();
        outcome(true, format!("sudo in Terminal asks {} first now", phone.name))
    }

    pub async fn sudo_uninstall(self: &Arc<Self>) -> Outcome {
        let script = if self.mac() { "uninstall-mac.sh" } else { "uninstall-linux.sh" };
        let Some(script) = self.place.native.find(script) else { return outcome(false, NO_SUDO) };
        let ran = as_admin(&*self.machine, self.place.os, &[&script], INSTALL).await;
        if !ran.ok {
            return ran;
        }
        self.save(|file| {
            file.sudo_phone_id = None;
            file.sudo_key = None;
        });
        self.app.edit_settings(Box::new(|settings| settings.sudo_with_phone = false));
        self.sync_server();
        outcome(true, "sudo asks for your password again")
    }

    /// Puts the CalmOSAuth plugin in place and wraps macOS's administrator rights so the phone is asked first, after
    /// macOS's administrator prompt. Uses the approval key and sealed password from Unlock with phone.
    pub async fn auth_install(self: &Arc<Self>) -> Outcome {
        if !self.mac() {
            return outcome(false, "Admin prompts with phone work on a Mac");
        }
        let file = lock(&self.state).file.clone();
        let (Some(_), Some(phone_id)) = (file.sealed, file.phone_id) else {
            return outcome(false, "Set up Unlock this Mac with my phone first");
        };
        let Some(key) = key_in(&json!(file.approve_key)) else {
            return outcome(false, "Set up Unlock with phone again, so the phone can approve with your fingerprint");
        };
        let native = &self.place.native;
        let parts = ["CalmOSAuth.bundle", "install-mac-auth.sh", "uninstall-mac-auth.sh", "calmos-auth-key"].map(|name| native.find(name));
        let [Some(bundle), Some(script), Some(_), Some(_)] = parts else { return outcome(false, NO_AUTH) };
        let ran = as_admin(&*self.machine, self.place.os, &[&script, &bundle, &key], AUTH_INSTALL).await;
        {
            // Forget what the last check saw, so a Fix that worked doesn't keep showing the warning for up to a minute.
            let auth = &mut lock(&self.state).auth;
            *auth = AuthCheck { round: auth.round + 1, timer: auth.timer, told_at: auth.told_at, ..AuthCheck::default() };
        }
        if !ran.ok {
            return ran;
        }
        let name = self.phone(Some(&phone_id)).map_or("your phone".into(), |phone| phone.name);
        self.save(|file| {
            file.auth_phone_id = Some(phone_id);
            file.auth_key = Some(key);
        });
        self.app.edit_settings(Box::new(|settings| settings.admin_prompts_with_phone = true));
        self.sync_server();
        if self.place.auth.stopped() {
            return outcome(
                true,
                format!("Most admin prompts on this Mac ask {name} first now, but macOS stopped taking changes before the rest"),
            );
        }
        outcome(true, format!("Admin prompts on this Mac ask {name} first now"))
    }

    pub async fn auth_uninstall(self: &Arc<Self>) -> Outcome {
        let Some(script) = self.place.native.find("uninstall-mac-auth.sh") else { return outcome(false, NO_AUTH) };
        let ran = as_admin(&*self.machine, self.place.os, &[&script], INSTALL).await;
        if !ran.ok {
            return ran;
        }
        self.save(|file| {
            file.auth_phone_id = None;
            file.auth_key = None;
        });
        self.app.edit_settings(Box::new(|settings| settings.admin_prompts_with_phone = false));
        self.sync_server();
        outcome(true, "Admin prompts ask for your password again")
    }

    // Admin prompts: is the plugin really there, and how did the last one go.

    /// What Settings shows under Admin prompts with my phone when it is on but can't reach the phone, whether installing
    /// again fixes it, and how the last prompt went.
    fn diagnosis(self: &Arc<Self>, on: bool, file: &UnlockFile) -> (Option<String>, Option<bool>, Option<String>) {
        if !on {
            return (None, None, None);
        }
        self.check_wrapped();
        let phone = self.phone(file.auth_phone_id.as_deref());
        let name = phone.as_ref().map(|phone| phone.name.as_str());
        let offers_unlock = phone.as_ref().is_some_and(|phone| phone.offers(Feature::Unlock));
        let connected = phone.as_ref().is_some_and(|phone| phone.session.is_some());
        let health = self.place.auth.health(lock(&self.state).auth.wrapped);
        let problem = rules::problem(health, AuthPhone { name, connected, offers_unlock });
        let now = self.machine.now();
        let last = self.place.auth.last().filter(|last| now - last.at < LAST_SHOWN_MS);
        if let Some(last) = last.as_ref().filter(|last| last.went == Went::Checking && now - last.at < CHECK_MS) {
            self.look_again_in(last.at + CHECK_MS - now + 500);
        }
        let words = last.map(|last| rules::last_words(&last, name, now, self.place.auth.recorded().contains(&last.right)));
        let fix = problem.as_ref().and_then(|(_, fix)| fix.then_some(true));
        (problem.map(|(words, _)| words), fix, words)
    }

    /// The last prompt's words change once the Mac had time to check the password: shown without waiting for something
    /// else to change.
    fn look_again_in(self: &Arc<Self>, wait: Millis) {
        if std::mem::replace(&mut lock(&self.state).auth.timer, true) {
            return;
        }
        let unlock = Arc::downgrade(self);
        tokio::spawn(async move {
            sleep(Duration::from_millis(wait.try_into().unwrap_or(0))).await;
            if let Some(unlock) = unlock.upgrade() {
                lock(&unlock.state).auth.timer = false;
                unlock.app.changed();
            }
        });
    }

    /// Reads one wrapped right as anyone can, at most once a minute.
    fn check_wrapped(self: &Arc<Self>) {
        let round = {
            let auth = &mut lock(&self.state).auth;
            if auth.checking || auth.at.is_some_and(|at| self.machine.now() - at < MINUTE_MS) {
                return;
            }
            auth.checking = true;
            auth.round
        };
        let unlock = self.clone();
        tokio::spawn(async move {
            let argv = ["/usr/bin/security", "authorizationdb", "read", ALWAYS_WRAPPED];
            let done = unlock.machine.run(Cmd::new(argv, Duration::from_secs(10))).await;
            let wrapped = done.ok().then(|| done.stdout.contains(WRAPPED_MARK));
            {
                let auth = &mut lock(&unlock.state).auth;
                // An install ran since this started: what it read is from before, and a fresh check follows.
                if auth.round != round {
                    return;
                }
                auth.checking = false;
                auth.at = Some(unlock.machine.now());
                if std::mem::replace(&mut auth.wrapped, wrapped) == wrapped {
                    return;
                }
            }
            unlock.app.changed();
        });
    }

    /// Once per installer version: an older install covers only some admin prompts until it is updated in Settings.
    fn tell_update(&self) {
        let settings = self.app.settings();
        {
            let state = lock(&self.state);
            let told = state.file.auth_update_told.is_some_and(|told| told >= COVERS_ALL);
            if !state.auth_on(self.place.os, &settings) || told || self.place.auth.version() >= COVERS_ALL {
                return;
            }
        }
        self.save(|file| file.auth_update_told = Some(COVERS_ALL));
        self.app.notify(
            "Admin prompts with your phone can cover more now",
            "Some admin prompts still ask for your password. Press Update in Settings > Phone as a remote.",
        );
    }

    /// A prompt is about to ask for the password for a reason the person can fix: say so, at most once a minute.
    #[cfg(unix)]
    fn tell_password(self: &Arc<Self>, asker: &str, why: Option<String>) {
        let now = self.machine.now();
        let file = {
            let mut state = lock(&self.state);
            if state.auth.told_at.is_some_and(|at| now - at < MINUTE_MS) {
                return;
            }
            state.auth.told_at = Some(now);
            state.auth.at = None;
            state.file.clone()
        };
        let why = why.or_else(|| self.diagnosis(true, &file).0);
        let why = why.unwrap_or_else(|| "Your phone could not be asked. See Settings > Phone as a remote.".into());
        self.app.notify(&format!("{asker} asks for your password"), &why);
        self.app.changed();
    }

    // Helpers.

    /// There is neither on Windows.
    #[cfg(not(unix))]
    fn sync_server(self: &Arc<Self>) {}

    /// The socket is there only while sudo or admin prompts with phone are on.
    #[cfg(unix)]
    fn sync_server(self: &Arc<Self>) {
        let settings = self.app.settings();
        let mut state = lock(&self.state);
        let on = state.sudo_on(self.place.os, &settings) || state.auth_on(self.place.os, &settings);
        if !on {
            state.server = None;
        } else if state.server.is_none() {
            // Without it, sudo and admin prompts ask for the password as they always did.
            state.server = server::open(self, &self.place.socket).ok();
        }
    }

    fn save(&self, edit: impl FnOnce(&mut UnlockFile)) {
        let mut state = lock(&self.state);
        edit(&mut state.file);
        if let Err(error) = self.profile.write_json(FILE, &state.file) {
            eprintln!("[unlock] could not save {FILE}: {error}");
        }
    }

    /// Takes the system keychain's own encryption off the sealed password.
    fn unwrap(&self, sealed: &str) -> Option<Zeroizing<String>> {
        self.safe.as_ref()?.open(&from_b64(sealed)?)
    }

    fn phone(&self, id: Option<&str>) -> Option<Phone> {
        let id = id?;
        self.app.phones().into_iter().find(|phone| phone.id == id)
    }

    /// The first connected phone that offers `feature`.
    fn offering(&self, feature: Feature) -> Option<(Phone, Arc<dyn Peer>)> {
        self.app.phones().into_iter().filter(|phone| phone.offers(feature)).find_map(|phone| {
            let peer = phone.peer()?.clone();
            Some((phone, peer))
        })
    }
}

#[cfg(all(test, unix))]
mod tests;
