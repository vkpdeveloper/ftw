//! The state everything here works on, and the few things every part of it needs.

use std::collections::{BTreeMap, HashMap};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, PoisonError};
use std::time::Duration;

use calm_core::noise::KeyPair;
use calm_devices::analytics::UsageOut;
use calm_link::Store;
use calm_logic::outbox::Outbox;
use calm_logic::progress::PROGRESS_MS;
use calm_logic_host::settings::SavedSettings;
use calm_logic_host::usage::{Usage, UsageEvent, UsageSource};
use calm_types::action::MediaSinks;
use calm_types::bridge::{Notes, RecentCall, SyncedList};
use calm_types::bridge::{OsName, Settings, UsageFeature};
use calm_types::protocol::SyncKind;
use calm_types::{HostEvent, Millis, PushEvent, Sink, WindowKind};
use tokio::sync::Notify;
use tokio::time::{Instant, sleep_until};

use crate::HostOptions;
use crate::adapters::Parts;
use crate::bar::BarState;
use crate::clipboard::ClipState;
use crate::items::ItemState;
use crate::mirror::MirrorState;
use crate::mirrorwindow::MirrorWindow;
use crate::notices::NoticeState;
use crate::pairing::PairState;
use crate::phones::Phones;
use crate::shell::Shell;
use crate::snapshot::Shown;
use crate::tray::Menus;
use crate::windows::Windows;

/// A panic elsewhere never leaves these states half-written, so a poisoned lock is still good.
pub(crate) fn lock<T: ?Sized>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

pub(crate) use calm_logic::time::now;

/// What the phone's lists last held, by phone, as `sync-cache.json` keeps them.
pub(crate) type SyncCache = BTreeMap<String, BTreeMap<SyncKind, Arc<SyncedList>>>;

/// What this run is, fixed at the start.
pub(crate) struct About {
    pub os: OsName,
    pub packaged: bool,
    pub version: String,
    pub native: PathBuf,
    pub extension: PathBuf,
    pub home: PathBuf,
    pub downloads: Option<PathBuf>,
    pub args: Vec<String>,
    pub folder: PathBuf,
    pub program: Vec<String>,
    pub locale: String,
    pub network: bool,
    /// The computer's name, as phones show it.
    pub name: String,
}

pub(crate) struct Engine {
    pub about: About,
    pub store: Store,
    pub shell: Arc<dyn Shell>,
    pub machine: Arc<dyn calm_system::Machine>,
    pub safe: Option<Arc<dyn calm_system::safe::Safe>>,
    sink: Sink,
    /// This computer's key; without it no phone can be paired or dialed, and `notes.keys` says why.
    pub key: Option<Arc<KeyPair>>,
    pub fingerprint: String,
    settings: Mutex<(SavedSettings, Arc<Settings>)>,
    pub prefs: Mutex<BTreeMap<String, String>>,
    pub notes: Mutex<Notes>,
    pub usage: Mutex<Usage<UsageOut>>,
    pub windows: Mutex<Windows>,
    pub shown: Mutex<Shown>,
    pub phones: Mutex<Phones>,
    pub pairing: Mutex<PairState>,
    pub sync: Arc<Mutex<SyncCache>>,
    pub calls: Mutex<BTreeMap<String, Vec<RecentCall>>>,
    pub outbox: Mutex<Outbox>,
    pub notices: Mutex<NoticeState>,
    pub clip: Mutex<ClipState>,
    pub bar: Mutex<BarState>,
    pub mirror: Mutex<MirrorState>,
    pub mirror_window: Mutex<MirrorWindow>,
    pub items: ItemState,
    /// When the computer last woke; a phone that dropped while it slept is not news.
    pub woke_at: Mutex<Millis>,
    pub paused_until: Mutex<Millis>,
    pub dnd_here: AtomicBool,
    /// When Do not disturb was last switched from here.
    pub dnd_asked_at: AtomicI64,
    /// Held while CalmOS puts something on the clipboard, so the watch does not see half of it.
    pub clip_turn: tokio::sync::Mutex<()>,
    /// Wakes the clipboard watch: something was copied, or whether the clipboard is shared may have changed.
    pub clip_wake: Arc<Notify>,
    /// Where the encoded picture and sound go, by the window that plays them.
    pub sinks: Mutex<HashMap<WindowKind, MediaSinks>>,
    /// An update is ready and was told.
    pub update_ready: Mutex<bool>,
    pub menus: Mutex<Menus>,
    /// Ends the run, for a quit from the tray or an update.
    pub quit_now: Notify,
    pub quitting: AtomicBool,
    pub timers: Timers,
    parts: OnceLock<Parts>,
}

/// One for each thing that waits for a moment of its own; see [`Engine::keep`].
#[derive(Default)]
pub(crate) struct Timers {
    pub broadcast: Notify,
    pub progress: Notify,
    pub bar: Notify,
    pub tray: Notify,
    pub mirror: Notify,
    pub place: Notify,
}

impl Timers {
    /// Waits until the windows are due a new state, the last of which was made at `last`. Files that only moved on
    /// share one each [`PROGRESS_MS`]; anything else has its own at once, and takes them along.
    pub async fn state_due(&self, last: Instant) {
        tokio::select! {
            () = self.broadcast.notified() => {}
            () = async {
                self.progress.notified().await;
                sleep_until(last + Duration::from_millis(PROGRESS_MS.unsigned_abs())).await;
            } => {}
        }
    }
}

pub(crate) type Here = Arc<Engine>;

impl Engine {
    /// Everything read from the profile and set up, with nothing running yet.
    pub fn new(options: HostOptions, sink: Sink, prefs: BTreeMap<String, String>) -> Here {
        let HostOptions {
            profile,
            packaged,
            version,
            native,
            extension,
            home,
            downloads,
            args,
            folder,
            program,
            locale,
            shell,
            machine,
            safe,
            network,
        } = options;
        let os = calm_system::THIS_OS;
        let store = Store::new(&profile);
        let settings = store.load_settings();
        let mut notes = Notes { tray: None, shortcut: None, activity: None, keys: None, usb: None };
        let key = match calm_system::identity::load(&calm_system::Profile::new(&profile), safe.as_deref()) {
            Ok(secret) => Some(Arc::new(KeyPair::from_private(*secret))),
            Err(why) => {
                notes.keys = Some(why.into());
                None
            }
        };
        let about = About {
            os,
            packaged,
            native,
            extension,
            home,
            downloads,
            args,
            folder,
            program,
            locale,
            network,
            name: computer_name(),
            version,
        };
        let engine = Arc::new(Self {
            fingerprint: key.as_ref().map(|key| calm_core::noise::fingerprint(&key.public)).unwrap_or_default(),
            usage: Mutex::new(crate::startup::usage(&about, &store, settings.settings.share_usage)),
            bar: Mutex::new(BarState::new(&about, &store, settings.settings.bar_contacts)),
            mirror_window: Mutex::new(MirrorWindow::new(&store, os)),
            windows: Mutex::new(Windows::new(&store)),
            items: ItemState::new(),
            clip: Mutex::default(),
            shown: Mutex::default(),
            phones: Mutex::default(),
            pairing: Mutex::default(),
            sync: Arc::new(Mutex::new(store.read("sync-cache.json").unwrap_or_default())),
            calls: Mutex::new(store.read("calls.json").unwrap_or_default()),
            outbox: Mutex::default(),
            notices: Mutex::new(NoticeState::new(&store)),
            mirror: Mutex::default(),
            woke_at: Mutex::new(0),
            paused_until: Mutex::new(crate::tray::read_pause(&store)),
            dnd_here: AtomicBool::new(false),
            dnd_asked_at: AtomicI64::new(0),
            clip_turn: tokio::sync::Mutex::default(),
            clip_wake: Arc::default(),
            sinks: Mutex::default(),
            update_ready: Mutex::default(),
            menus: Mutex::default(),
            quit_now: Notify::new(),
            quitting: AtomicBool::new(false),
            timers: Timers::default(),
            parts: OnceLock::new(),
            settings: Mutex::new((settings.clone(), Arc::new(settings.settings))),
            prefs: Mutex::new(prefs),
            notes: Mutex::new(notes),
            about,
            store,
            shell,
            machine,
            safe,
            sink,
            key,
        });
        let parts = Parts::new(&engine, &profile);
        assert!(engine.parts.set(parts).is_ok(), "made once");
        engine
    }

    pub fn parts(&self) -> &Parts {
        self.parts.get().expect("the parts are there before anything runs")
    }

    // ---- settings

    pub fn settings(&self) -> Arc<Settings> {
        lock(&self.settings).1.clone()
    }

    /// Changes the settings and saves them.
    pub fn edit_settings(&self, edit: impl FnOnce(&mut Settings)) {
        let saved = {
            let mut held = lock(&self.settings);
            edit(&mut held.0.settings);
            held.1 = Arc::new(held.0.settings.clone());
            held.0.clone()
        };
        if let Err(error) = self.store.save_settings(&saved) {
            eprintln!("settings: {error}");
        }
    }

    /// Writes one of the small files of the profile; a full disk is told on the console and costs nothing else.
    pub fn write(&self, name: &str, value: &impl serde::Serialize) {
        if let Err(error) = self.store.write(name, value) {
            eprintln!("{name}: {error}");
        }
    }

    // ---- telling the windows

    /// Something the windows show changed. Many of these in one turn make one new state.
    pub fn changed(&self) {
        self.timers.broadcast.notify_one();
    }

    /// The same, when all that changed is how far a file on its way is. See [`Timers::state_due`].
    pub fn progressed(&self) {
        self.timers.progress.notify_one();
    }

    pub fn send(&self, event: HostEvent) {
        (self.sink)(event);
    }

    /// To one window, when it is open.
    pub fn push(&self, window: WindowKind, event: PushEvent) {
        if lock(&self.windows).is_open(window) {
            self.send(HostEvent::Push(window, event));
        }
    }

    // ---- counting

    pub fn used(&self, feature: UsageFeature, source: UsageSource) {
        self.track(UsageEvent::FeatureUsed(feature, source));
    }

    pub fn track(&self, event: UsageEvent) {
        lock(&self.usage).track(event, now());
    }

    // ---- running things

    pub fn spawn(&self, work: impl Future<Output = ()> + Send + 'static) {
        tokio::spawn(work);
    }

    /// Runs `then` once, after `wait`.
    pub fn after(self: &Arc<Self>, wait: Duration, then: impl FnOnce(&Arc<Self>) + Send + 'static) {
        let engine = self.clone();
        tokio::spawn(async move {
            tokio::time::sleep(wait).await;
            if !engine.quitting() {
                then(&engine);
            }
        });
    }

    /// Runs `look` now, whenever `poked` is, and at the moment it last asked for.
    pub fn keep(self: &Arc<Self>, poked: fn(&Timers) -> &Notify, look: impl Fn(&Arc<Self>) -> Option<Millis> + Send + 'static) {
        let engine = self.clone();
        tokio::spawn(async move {
            loop {
                let at = look(&engine).map(|at| Instant::now() + Duration::from_millis((at - now()).max(0) as u64));
                tokio::select! {
                    () = poked(&engine.timers).notified() => {}
                    () = async { sleep_until(at.unwrap_or_else(Instant::now)).await }, if at.is_some() => {}
                }
            }
        });
    }

    pub fn quitting(&self) -> bool {
        self.quitting.load(Ordering::Relaxed)
    }
}

/// The computer's own name: macOS' ComputerName, else the host name without `.local`.
fn computer_name() -> String {
    #[cfg(target_os = "macos")]
    if let Ok(out) = std::process::Command::new("/usr/sbin/scutil").args(["--get", "ComputerName"]).output()
        && out.status.success()
        && let Ok(name) = String::from_utf8(out.stdout)
        && !name.trim().is_empty()
    {
        return name.trim().to_owned();
    }
    #[cfg(target_os = "macos")]
    let name = std::process::Command::new("/bin/hostname").output().ok().and_then(|out| String::from_utf8(out.stdout).ok());
    #[cfg(target_os = "linux")]
    let name = std::fs::read_to_string("/proc/sys/kernel/hostname").ok();
    #[cfg(windows)]
    let name = std::env::var("COMPUTERNAME").ok();
    let name = name.unwrap_or_default();
    let name = name.trim();
    if name.is_empty() { "Computer".into() } else { name.strip_suffix(".local").unwrap_or(name).to_owned() }
}

/// An id as unlikely to come twice as a UUID.
pub(crate) fn new_id() -> String {
    calm_logic_host::settings::random_hex(16)
}

pub(crate) type Map<V> = HashMap<String, V>;

#[cfg(test)]
mod tests {
    use tokio::time::sleep;

    use super::*;

    /// What `due` took, give or take the timer's own millisecond.
    async fn took(due: impl Future<Output = ()>, ms: u128) {
        let began = Instant::now();
        due.await;
        let took = began.elapsed().as_millis();
        assert!((ms..=ms + 1).contains(&took), "{took} ms, not {ms}");
    }

    #[tokio::test(start_paused = true)]
    async fn files_that_move_share_ten_states_a_second_and_an_end_has_its_own_at_once() {
        let timers = Timers::default();
        for _ in 0..10 {
            // Four files and the pill.
            (0..5).for_each(|_| timers.progress.notify_one());
            took(timers.state_due(Instant::now()), 100).await;
        }
        // The first move after a quiet while waits for nothing.
        let last = Instant::now();
        sleep(Duration::from_secs(1)).await;
        timers.progress.notify_one();
        took(timers.state_due(last), 0).await;

        // One that ends while another waits.
        timers.progress.notify_one();
        let ends = async {
            sleep(Duration::from_millis(30)).await;
            timers.broadcast.notify_one();
        };
        let both = async {
            tokio::join!(timers.state_due(Instant::now()), ends);
        };
        took(both, 30).await;
        // What moved as that state was made is told too.
        timers.progress.notify_one();
        took(timers.state_due(Instant::now()), 100).await;
    }
}
