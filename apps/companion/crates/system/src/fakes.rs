//! Stand-ins for the computer, its keychain, the app and a phone, so no test touches the real ones.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, Weak};
use std::time::Duration;

use base64::Engine;
use calm_types::bridge::{PathKind, Refused};
use calm_types::protocol::Feature;
use calm_types::{Millis, Settings};
use p256::ecdsa::signature::Signer;
use p256::ecdsa::{DerSignature, SigningKey};
use p256::pkcs8::EncodePublicKey;
use serde_json::{Value, json};
use tokio::sync::mpsc;
use tokio::time::Instant;
use zeroize::Zeroizing;

use crate::activity::FrontApp;
use crate::machine::{AppRun, Boxed, Cmd, Done, Machine, Running};
use crate::safe::Safe;
use crate::{App, B64, Peer, Phone, Session, lock, random};

pub fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn unhex(text: &str) -> Vec<u8> {
    text.as_bytes().chunks(2).map(|pair| u8::from_str_radix(std::str::from_utf8(pair).unwrap(), 16).unwrap()).collect()
}

/// A folder of its own, removed with it.
pub struct TempDir(PathBuf);

impl TempDir {
    pub fn new() -> Self {
        let dir = std::env::temp_dir().join(format!("calm-system-{}", hex(&random::<8>())));
        std::fs::create_dir_all(&dir).unwrap();
        Self(dir)
    }
    pub fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

pub struct FakeSafe;

impl Safe for FakeSafe {
    fn seal(&self, text: &str) -> Option<Vec<u8>> {
        Some([b"sealed:", text.as_bytes()].concat())
    }
    fn open(&self, sealed: &[u8]) -> Option<Zeroizing<String>> {
        sealed.strip_prefix(b"sealed:").map(|b| Zeroizing::new(String::from_utf8(b.to_vec()).unwrap()))
    }
}

/// A program [`FakeMachine`] was asked to keep running.
pub struct Spawned {
    pub argv: Vec<String>,
    pub print: Option<mpsc::Sender<Vec<u8>>>,
    pub typed: mpsc::UnboundedReceiver<Vec<u8>>,
    alive: Weak<()>,
}

impl Spawned {
    pub fn running(&self) -> bool {
        self.alive.strong_count() > 0
    }
    pub fn say(&self, line: &str) {
        self.print.as_ref().unwrap().try_send(format!("{line}\n").into_bytes()).unwrap();
    }
}

/// A command and what was typed into it.
type Ran = (Vec<String>, Option<Vec<u8>>);

/// Runs nothing: answers what it was told to, and remembers what it was asked. Its clock follows tokio's, so a
/// test with paused time moves both.
pub struct FakeMachine {
    clock: Mutex<(Millis, Instant)>,
    answers: Mutex<HashMap<Vec<String>, Done>>,
    ran: Mutex<Vec<Ran>>,
    pub spawned: Mutex<Vec<Spawned>>,
    /// How long each program takes, and the window in front.
    pub takes: Mutex<Duration>,
    pub may_press: AtomicBool,
    pub asked_to_press: AtomicU64,
    pub ended: Mutex<Vec<u32>>,
    pub locked: Mutex<Option<bool>>,
    pub front_run: Mutex<Option<AppRun>>,
    pub front_window: Mutex<Option<FrontApp>>,
}

impl Default for FakeMachine {
    fn default() -> Self {
        Self {
            clock: Mutex::new((1_765_700_000_000, Instant::now())),
            answers: Mutex::default(),
            ran: Mutex::default(),
            spawned: Mutex::default(),
            takes: Mutex::default(),
            may_press: AtomicBool::new(true),
            asked_to_press: AtomicU64::new(0),
            ended: Mutex::default(),
            locked: Mutex::new(None),
            front_run: Mutex::default(),
            front_window: Mutex::default(),
        }
    }
}

impl FakeMachine {
    pub fn at(&self, now: Millis) {
        *lock(&self.clock) = (now, Instant::now());
    }
    /// A program whose command starts with `argv` prints `stdout` and ends well.
    pub fn answers(&self, argv: &[&str], stdout: &str) {
        self.ends(argv, Done { code: Some(0), stdout: stdout.into(), stderr: String::new() });
    }
    pub fn ends(&self, argv: &[&str], done: Done) {
        lock(&self.answers).insert(argv.iter().map(|a| (*a).to_owned()).collect(), done);
    }
    pub fn ran(&self) -> Vec<Vec<String>> {
        lock(&self.ran).iter().map(|(argv, _)| argv.clone()).collect()
    }
    /// What was typed into the last run of `program`.
    #[cfg(unix)]
    pub fn input_of(&self, program: &str) -> Option<Vec<u8>> {
        lock(&self.ran).iter().rev().find(|(argv, _)| argv[0] == program).and_then(|(_, input)| input.clone())
    }
}

impl Machine for FakeMachine {
    fn run(&self, cmd: Cmd) -> Boxed<Done> {
        let answers = lock(&self.answers);
        let best = answers.iter().filter(|(argv, _)| cmd.argv.starts_with(argv)).max_by_key(|(argv, _)| argv.len());
        let done = best.map(|(_, done)| done.clone()).unwrap_or_default();
        lock(&self.ran).push((cmd.argv, cmd.input.map(|i| i.to_vec())));
        let takes = *lock(&self.takes);
        Box::pin(async move {
            if !takes.is_zero() {
                tokio::time::sleep(takes).await;
            }
            done
        })
    }

    fn spawn(&self, argv: Vec<String>) -> Running {
        let (print, output) = mpsc::channel(64);
        let (input, typed) = mpsc::unbounded_channel();
        let alive = Arc::new(());
        lock(&self.spawned).push(Spawned { argv, print: Some(print), typed, alive: Arc::downgrade(&alive) });
        Running { output, input, alive: Box::new(alive) }
    }

    fn end_app(&self, pid: u32) -> bool {
        lock(&self.ended).push(pid);
        true
    }

    fn may_press_keys(&self, ask: bool) -> bool {
        self.asked_to_press.fetch_add(ask.into(), Ordering::Relaxed);
        self.may_press.load(Ordering::Relaxed)
    }

    fn locked(&self) -> Option<bool> {
        *lock(&self.locked)
    }

    fn front_run(&self) -> Option<AppRun> {
        *lock(&self.front_run)
    }

    fn front_window(&self) -> Boxed<Option<FrontApp>> {
        let front = lock(&self.front_window).clone();
        let takes = *lock(&self.takes);
        Box::pin(async move {
            if !takes.is_zero() {
                tokio::time::sleep(takes).await;
            }
            front
        })
    }

    fn now(&self) -> Millis {
        let (at, since) = *lock(&self.clock);
        at + since.elapsed().as_millis() as Millis
    }
}

pub fn settings() -> Settings {
    serde_json::from_value(json!({
        "clipboardSync": true, "startAtLogin": false, "notifPictures": true, "shortcut": "", "shortcuts": {}, "blockedApps": [],
        "blockedSites": [], "extensionToken": "key", "phoneRemote": true, "nearbyLock": false, "nearbyGraceS": 30, "nearbyRange": "room",
        "hideDockInBackground": false, "shareUsage": true, "look": "paper", "sendToMenus": true, "notifHistory": true, "notifHistoryDays": 90,
        "bannerShow": true, "bannerKeepS": 6, "bannerCorner": "top", "bannerDisplay": "pointer", "bannerMuted": {}, "barContacts": true,
        "batteryLowBanner": true, "batteryFullBanner": true, "saveFolder": "", "agentsOn": false, "agents": [], "unlockWithPhone": false,
        "unlockAskFirst": false, "sudoWithPhone": false, "adminPromptsWithPhone": false, "headsetAuto": false,
    }))
    .unwrap()
}

/// What [`FakePeer`] says back to a request.
type Answer = Box<dyn Fn(&str, &Value) -> Result<Value, Refused> + Send + Sync>;

/// A phone on the other end: answers with a function, and keeps what it was sent.
pub struct FakePeer {
    answer: Answer,
    /// How long each answer takes.
    pub takes: Mutex<Duration>,
    pub asked: Mutex<Vec<(String, Value)>>,
    pub sent: Mutex<Vec<Value>>,
    pub replies: Mutex<Vec<(u64, Result<Value, String>)>>,
}

impl FakePeer {
    pub fn new(answer: impl Fn(&str, &Value) -> Result<Value, Refused> + Send + Sync + 'static) -> Arc<Self> {
        Arc::new(Self {
            answer: Box::new(answer),
            takes: Mutex::default(),
            asked: Mutex::default(),
            sent: Mutex::default(),
            replies: Mutex::default(),
        })
    }
    pub fn asked(&self) -> Vec<String> {
        lock(&self.asked).iter().map(|(t, _)| t.clone()).collect()
    }
}

pub fn refused(msg: &str) -> Refused {
    Refused { code: "failed".into(), msg: msg.into() }
}

impl Peer for FakePeer {
    fn request(&self, t: &str, params: Value, _timeout: Duration) -> Boxed<Result<Value, Refused>> {
        let answer = (self.answer)(t, &params);
        lock(&self.asked).push((t.into(), params));
        let takes = *lock(&self.takes);
        Box::pin(async move {
            if !takes.is_zero() {
                tokio::time::sleep(takes).await;
            }
            answer
        })
    }
    fn send(&self, message: Value) {
        lock(&self.sent).push(message);
    }
    fn reply(&self, id: u64, body: Value) {
        lock(&self.replies).push((id, Ok(body)));
    }
    fn reply_error(&self, id: u64, code: &str, _msg: &str) {
        lock(&self.replies).push((id, Err(code.into())));
    }
}

pub struct FakeApp {
    pub settings: Mutex<Arc<Settings>>,
    pub phones: Mutex<Vec<Phone>>,
    pub offers: Mutex<Vec<Feature>>,
    pub idle: Mutex<Duration>,
    pub changes: AtomicU64,
    pub hellos: Mutex<Vec<String>>,
    pub kicks: Mutex<Vec<String>>,
    pub notes: Mutex<Vec<(String, String)>>,
}

impl FakeApp {
    pub fn new(edit: impl FnOnce(&mut Settings)) -> Arc<Self> {
        let mut settings = settings();
        edit(&mut settings);
        Arc::new(Self {
            settings: Mutex::new(Arc::new(settings)),
            phones: Mutex::default(),
            offers: Mutex::default(),
            idle: Mutex::default(),
            changes: AtomicU64::new(0),
            hellos: Mutex::default(),
            kicks: Mutex::default(),
            notes: Mutex::default(),
        })
    }

    /// Connects "Nord 6" on `path`, or leaves it paired and away.
    pub fn phone(&self, features: &[Feature], session: Option<(u64, Arc<FakePeer>, PathKind)>) {
        let path = session.as_ref().map(|(_, _, path)| *path);
        let session = session.map(|(id, peer, _)| Session { id, peer });
        *lock(&self.phones) = vec![Phone { id: "nord".into(), name: "Nord 6".into(), session, features: features.to_vec(), path }];
    }
}

impl App for FakeApp {
    fn settings(&self) -> Arc<Settings> {
        lock(&self.settings).clone()
    }
    fn edit_settings(&self, edit: Box<dyn FnOnce(&mut Settings) + Send>) {
        edit(Arc::make_mut(&mut lock(&self.settings)));
    }
    fn offers(&self) -> Vec<Feature> {
        lock(&self.offers).clone()
    }
    fn changed(&self) {
        self.changes.fetch_add(1, Ordering::Relaxed);
    }
    fn phones(&self) -> Vec<Phone> {
        lock(&self.phones).clone()
    }
    fn say_hello(&self, phone: &str) {
        lock(&self.hellos).push(phone.into());
    }
    fn kick(&self, phone: &str) {
        lock(&self.kicks).push(phone.into());
    }
    fn notify(&self, title: &str, body: &str) {
        lock(&self.notes).push((title.into(), body.into()));
    }
    fn fingerprint(&self) -> String {
        "0123456789abcdef".into()
    }
    fn idle(&self) -> Option<Duration> {
        Some(*lock(&self.idle))
    }
}

/// The phone's signing key.
#[derive(Clone)]
pub struct PhoneKey(SigningKey);

impl PhoneKey {
    pub fn new() -> Self {
        loop {
            if let Ok(key) = SigningKey::from_slice(&random::<32>()) {
                return Self(key);
            }
        }
    }
    pub fn spki(&self) -> String {
        B64.encode(self.0.verifying_key().to_public_key_der().unwrap().as_bytes())
    }
    pub fn sign(&self, payload: &str) -> String {
        let signature: DerSignature = self.0.sign(payload.as_bytes());
        B64.encode(signature.as_bytes())
    }
}
