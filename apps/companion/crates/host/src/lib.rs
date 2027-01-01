//! The engine: phones, state, actions and everything the windows ask for.
//!
//! [`start`] makes one thread with a single-threaded tokio runtime. Every [`Action`] and [`ShellEvent`]
//! goes to it over a channel and runs there, in order, so nothing here ever runs on the UI thread.
//! What the windows show comes back as one [`HostEvent::State`] for everything that changed in a turn.
//!
//! [`engine::Engine`] holds the state, split by subject; each module here adds the methods of one.
//! Two rules keep it from deadlocking: a lock is never held across an `.await`, and never while calling
//! into another crate that may call back.

mod actions;
mod adapters;
mod agents;
mod bar;
mod barhost;
mod camera;
mod clipboard;
mod connect;
mod drops;
mod engine;
mod history;
mod items;
mod links;
mod messages;
mod mirror;
mod mirrorwindow;
mod notices;
mod outbox;
mod pairing;
mod phonefiles;
mod phones;
mod pictures;
mod quick;
mod requests;
mod settings;
pub mod shell;
mod shortcuts;
mod snapshot;
mod startup;
mod tray;
mod updates;
mod windows;

use std::collections::{BTreeMap, VecDeque};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, mpsc};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use calm_system::Machine;
use calm_system::safe::Safe;
use calm_types::{Action, Host, Sink, WindowKind};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};

pub use calm_files::savefolder::downloads;
pub use shell::{Shell, ShellEvent};

use crate::engine::{Engine, lock};

/// What the app tells the engine once, at the start.
pub struct HostOptions {
    /// The data folder: [`profile_folder`], or a temporary one in tests.
    pub profile: PathBuf,
    /// An installed copy. A development run updates nothing, counts nothing and keeps to its own profile.
    pub packaged: bool,
    /// The app's version, as phones and Settings show it.
    pub version: String,
    /// The helpers: the installed app's `native` folder, or `apps/desktop/native` in a checkout.
    pub native: PathBuf,
    /// The browser extension's folder.
    pub extension: PathBuf,
    /// Files shared from this computer's file manager and this run's own work go here.
    pub home: PathBuf,
    /// Where downloads go, when the system says.
    pub downloads: Option<PathBuf>,
    /// The command line without the program, and the folder it was given in.
    pub args: Vec<String>,
    pub folder: PathBuf,
    /// The command that starts CalmOS, for opening at login and the file managers' Send to phone.
    pub program: Vec<String>,
    /// The system's locale tag, such as `en-IN`.
    pub locale: String,
    pub shell: Arc<dyn Shell>,
    /// This computer: [`calm_system::ThisMachine`], or a fake in tests.
    pub machine: Arc<dyn Machine>,
    /// The system's keychain: [`open_safe`], or a fake in tests. `None` when it keeps no secrets.
    pub safe: Option<Arc<dyn Safe>>,
    /// Looks for phones on the network and over USB, listens for agents and the browser extension, and clears
    /// what an earlier run left in this computer's sound and temp folder. Off in tests, which use loopback only.
    pub network: bool,
}

/// `CalmOS`, or `CalmOS Dev` for a run from a checkout, so it never reads the installed app's profile or keychain item.
pub const fn app_name(packaged: bool) -> &'static str {
    if packaged { "CalmOS" } else { "CalmOS Dev" }
}

/// The Electron app's own data folder, or `CALMOS_USER_DATA` for a test run.
pub fn profile_folder(packaged: bool, app_data: &std::path::Path) -> PathBuf {
    let chosen = std::env::var_os("CALMOS_USER_DATA").filter(|folder| !folder.is_empty());
    chosen.map_or_else(|| app_data.join(app_name(packaged)), PathBuf::from)
}

/// The system's keychain under CalmOS's own name. It may wait for the person to unlock theirs.
pub fn open_safe(packaged: bool, profile: &std::path::Path) -> Option<Arc<dyn Safe>> {
    calm_system::safe::open(app_name(packaged), profile).map(Arc::from)
}

pub(crate) enum Message {
    Act(WindowKind, Action),
    Tell(ShellEvent),
    /// See [`HostHandle::save`].
    Save(mpsc::Sender<()>),
}

/// The way to the engine. It is there before the engine is: what is sent early waits, and is read in its order.
#[derive(Clone)]
pub struct Line(UnboundedSender<Message>);

/// The engine's end of a [`Line`].
pub struct Told(UnboundedReceiver<Message>);

pub fn line() -> (Line, Told) {
    let (to, messages) = unbounded_channel();
    (Line(to), Told(messages))
}

impl Line {
    /// Something that happened outside a page. From any thread.
    pub fn tell(&self, event: ShellEvent) {
        let _ = self.0.send(Message::Tell(event));
    }
}

impl Host for Line {
    fn act(&self, from: WindowKind, action: Action) {
        let _ = self.0.send(Message::Act(from, action));
    }
}

/// The running engine. [`ShellEvent::Quit`] ends it.
pub struct HostHandle {
    line: Line,
    prefs: BTreeMap<String, String>,
    thread: Mutex<Option<JoinHandle<()>>>,
}

impl HostHandle {
    /// See [`Line::tell`].
    pub fn tell(&self, event: ShellEvent) {
        self.line.tell(event);
    }

    /// Puts on disk what is not there yet and waits for that, at most `limit`. The engine runs on: for a session
    /// that ends, which may still be called off.
    pub fn save(&self, limit: Duration) {
        let (done, saved) = mpsc::channel();
        let _ = self.line.0.send(Message::Save(done));
        let _ = saved.recv_timeout(limit);
    }

    /// Quits and waits for the end, at most `limit`.
    pub fn quit_within(&self, limit: Duration) {
        let end = Instant::now() + limit;
        self.tell(ShellEvent::Quit);
        while Instant::now() < end && lock(&self.thread).as_ref().is_some_and(|thread| !thread.is_finished()) {
            std::thread::sleep(Duration::from_millis(10));
        }
    }

    /// What earlier runs kept with [`Action::KeepPref`], as this one began.
    pub fn prefs(&self) -> &BTreeMap<String, String> {
        &self.prefs
    }

    /// Waits until the engine has stopped and everything is on disk, after `HostEvent::Quit`.
    pub fn join(&self) {
        if let Some(thread) = lock(&self.thread).take() {
            let _ = thread.join();
        }
    }
}

impl Host for HostHandle {
    fn act(&self, from: WindowKind, action: Action) {
        self.line.act(from, action);
    }
}

/// Starts the engine at the end of a [`line`]. Its first state follows as soon as the settings are read.
pub fn start(options: HostOptions, sink: Sink, line: Line, told: Told) -> Arc<HostHandle> {
    let prefs = settings::read_prefs(&options.profile);
    let kept = prefs.clone();
    let thread = std::thread::Builder::new()
        .name("calm-host".into())
        .spawn(move || run(options, sink, kept, told))
        .expect("the system starts threads");
    Arc::new(HostHandle { line, prefs, thread: Mutex::new(Some(thread)) })
}

fn run(options: HostOptions, sink: Sink, prefs: BTreeMap<String, String>, Told(mut messages): Told) {
    let runtime = tokio::runtime::Builder::new_current_thread().enable_all().build().expect("the system gives an event loop");
    let local = tokio::task::LocalSet::new();
    local.block_on(&runtime, async move {
        let engine = Engine::new(options, sink, prefs);
        engine.start_up();
        let mut early = VecDeque::new();
        while let Ok(message) = messages.try_recv() {
            early.push_back(message);
        }
        // Files that started CalmOS open no window, nor does a start that is already over.
        if !early.iter().any(|message| matches!(message, Message::Tell(ShellEvent::Files(_) | ShellEvent::Quit))) {
            engine.first_window();
        }
        engine.start_rest();
        loop {
            let message = match early.pop_front() {
                Some(message) => Some(message),
                None => tokio::select! {
                    message = messages.recv() => message,
                    () = engine.quit_now.notified() => break,
                },
            };
            match message {
                Some(Message::Act(from, action)) => engine.act(from, action),
                None | Some(Message::Tell(ShellEvent::Quit)) => break,
                Some(Message::Tell(event)) => engine.told(event),
                Some(Message::Save(done)) => {
                    engine.save();
                    let _ = done.send(());
                }
            }
        }
        engine.quit().await;
    });
    // Work still going on another thread must not hold the quit up.
    runtime.shutdown_background();
}
