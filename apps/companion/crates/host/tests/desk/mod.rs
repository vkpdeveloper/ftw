//! A whole engine on a temporary profile, with the app, the computer and the keychain faked.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Duration, Instant};

use calm_devices::computer::MacRecordAccess;
use calm_devices::vcam::feed::{FrameSink, FrameSource};
use calm_host::shell::{Boxed, Choose, Clip, Display, Displays, Float, Notification, Place, Popup, Question, Shell, Tray};
use calm_host::{HostHandle, HostOptions, ShellEvent};
use calm_logic_host::appmenu::AppItem;
use calm_logic_host::placement::Rect;
use calm_system::Machine;
use calm_system::machine::{Cmd, Done, Running};
use calm_system::safe::Safe;
use calm_types::action::{Reply, WindowDo};
use calm_types::{Action, Host, HostEvent, PushEvent, Snapshot, WindowKind};
use tokio::sync::{mpsc, oneshot};
use zeroize::Zeroizing;

const PATIENCE: Duration = Duration::from_secs(20);

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap()
}

/// Asks again until there is an answer.
pub async fn until<T>(what: &str, mut look: impl FnMut() -> Option<T>) -> T {
    let end = Instant::now() + PATIENCE;
    loop {
        if let Some(found) = look() {
            return found;
        }
        assert!(Instant::now() < end, "{what} never came");
        tokio::time::sleep(Duration::from_millis(5)).await;
    }
}

fn ready<T: Send + 'static>(value: T) -> Boxed<T> {
    Box::pin(async move { value })
}

/// The app: it draws nothing and remembers what it was asked.
pub struct FakeShell {
    banners: bool,
    clipboard: Mutex<String>,
    notes: Mutex<Vec<Notification>>,
    taken_back: Mutex<Vec<String>>,
    tray: Mutex<Option<Tray>>,
}

impl FakeShell {
    pub fn clipboard(&self) -> String {
        lock(&self.clipboard).clone()
    }

    /// Something copied in another app.
    pub fn copy(&self, text: &str) {
        text.clone_into(&mut lock(&self.clipboard));
    }

    pub fn note(&self, id: &str) -> Option<Notification> {
        lock(&self.notes).iter().find(|note| note.id == id).cloned()
    }

    pub fn noted(&self, title: &str) -> Option<()> {
        lock(&self.notes).iter().any(|note| note.note.title == title).then_some(())
    }

    pub fn took_back(&self, id: &str) -> bool {
        lock(&self.taken_back).iter().any(|gone| gone == id)
    }

    pub fn tooltip(&self) -> Option<String> {
        lock(&self.tray).as_ref().map(|tray| tray.tooltip.clone())
    }
}

impl Shell for FakeShell {
    fn displays(&self) -> Displays {
        let bounds = Rect::new(0.0, 0.0, 1920.0, 1080.0);
        Displays { all: vec![Display { id: 1, bounds, area: bounds, scale: 1.0 }], pointer: (10.0, 10.0) }
    }
    fn place(&self, _: WindowKind, _: Place) {}
    fn float_mirror(&self, _: Float) {}
    fn banner_keyboard(&self, _: bool) {}
    fn banner_mouse(&self, _: bool) {}
    fn come_forward(&self) {}
    fn dock(&self, _: bool) {}
    fn tray(&self, tray: Tray) {
        *lock(&self.tray) = Some(tray);
    }
    fn tray_title(&self, _: &str) {}
    fn app_menu(&self, _: Vec<AppItem>) {}
    fn popup(&self, _: Popup) {}
    fn draws_banners(&self) -> bool {
        self.banners
    }
    fn notify(&self, note: Notification) {
        lock(&self.notes).push(note);
    }
    fn unnotify(&self, id: &str) {
        lock(&self.taken_back).push(id.into());
    }
    fn clip_text(&self) -> Boxed<String> {
        ready(self.clipboard())
    }
    fn clip_types(&self) -> Boxed<Vec<String>> {
        ready(Vec::new())
    }
    fn clip_bytes(&self, _: &str) -> Boxed<Option<Vec<u8>>> {
        ready(None)
    }
    fn clip_files(&self) -> Boxed<Vec<PathBuf>> {
        ready(Vec::new())
    }
    fn set_clip(&self, clip: Clip) -> Boxed<bool> {
        if let Clip::Text(text) = clip {
            self.copy(&text);
        }
        ready(true)
    }
    fn open_url(&self, _: &str) {}
    fn open_path(&self, _: PathBuf) -> Boxed<bool> {
        ready(false)
    }
    fn reveal(&self, _: PathBuf) {}
    fn trash(&self, _: PathBuf) -> Boxed<bool> {
        ready(false)
    }
    fn opens_scheme(&self, _: &str) -> bool {
        false
    }
    fn choose(&self, _: WindowKind, _: Choose) -> Boxed<Option<PathBuf>> {
        ready(None)
    }
    fn confirm(&self, _: Question) -> Boxed<bool> {
        ready(false)
    }
    fn drag_out(&self, _: WindowKind, _: PathBuf, _: Vec<u8>) -> Boxed<bool> {
        ready(false)
    }
    fn camera_frames(&self) -> Arc<dyn FrameSource> {
        Arc::new(NoFrames)
    }
    fn app_icon(&self, _: PathBuf) -> Boxed<Option<Vec<u8>>> {
        ready(None)
    }
    fn register_key(&self, _: &str) -> bool {
        true
    }
    fn unregister_key(&self, _: &str) {}
    fn idle_seconds(&self) -> u64 {
        0
    }
    fn screen_locked(&self) -> bool {
        false
    }
    fn record_access(&self) -> MacRecordAccess {
        MacRecordAccess::Granted
    }
    fn ask_record_access(&self) -> Boxed<bool> {
        ready(true)
    }
}

struct NoFrames;

impl FrameSource for NoFrames {
    fn watch(&self, _: FrameSink) -> Box<dyn Send> {
        Box::new(())
    }
}

/// A computer where no program starts.
struct NoPrograms;

impl Machine for NoPrograms {
    fn run(&self, _: Cmd) -> Boxed<Done> {
        ready(Done::default())
    }
    fn spawn(&self, _: Vec<String>) -> Running {
        Running { output: mpsc::channel(1).1, input: mpsc::unbounded_channel().0, alive: Box::new(()) }
    }
    fn end_app(&self, _: u32) -> bool {
        false
    }
    fn may_press_keys(&self, _: bool) -> bool {
        false
    }
    fn locked(&self) -> Option<bool> {
        Some(false)
    }
}

/// Seals by turning the text round, so what is on disk is not the text itself.
struct PaperSafe;

impl Safe for PaperSafe {
    fn seal(&self, text: &str) -> Option<Vec<u8>> {
        Some(text.bytes().rev().collect())
    }
    fn open(&self, sealed: &[u8]) -> Option<Zeroizing<String>> {
        String::from_utf8(sealed.iter().rev().copied().collect()).ok().map(Zeroizing::new)
    }
}

pub struct Desk {
    pub host: Arc<HostHandle>,
    pub shell: Arc<FakeShell>,
    events: Arc<Mutex<Vec<HostEvent>>>,
}

impl Desk {
    pub fn start(profile: &Path) -> Self {
        Self::with(profile, true)
    }

    /// With what was told before the engine was there. The system shows its notifications.
    pub fn told_early(profile: &Path, early: Vec<ShellEvent>) -> Self {
        Self::made(profile, false, early)
    }

    /// `banners`: whether the app can draw them, or the system shows notifications.
    pub fn with(profile: &Path, banners: bool) -> Self {
        Self::made(profile, banners, Vec::new())
    }

    fn made(profile: &Path, banners: bool, early: Vec<ShellEvent>) -> Self {
        let shell = Arc::new(FakeShell {
            banners,
            clipboard: Mutex::default(),
            notes: Mutex::default(),
            taken_back: Mutex::default(),
            tray: Mutex::default(),
        });
        let events = Arc::new(Mutex::new(Vec::new()));
        let heard = events.clone();
        let options = HostOptions {
            profile: profile.join("profile"),
            packaged: false,
            version: "9.9.9".into(),
            native: profile.join("native"),
            extension: profile.join("extension"),
            home: profile.join("home"),
            downloads: Some(profile.join("downloads")),
            args: Vec::new(),
            folder: profile.into(),
            program: vec!["calmos-test".into()],
            locale: "en-US".into(),
            shell: shell.clone(),
            machine: Arc::new(NoPrograms),
            safe: Some(Arc::new(PaperSafe)),
            network: false,
        };
        let (line, told) = calm_host::line();
        for event in early {
            line.tell(event);
        }
        let host = calm_host::start(options, Arc::new(move |event| lock(&heard).push(event)), line, told);
        Self { host, shell, events }
    }

    pub fn act(&self, from: WindowKind, action: Action) {
        self.host.act(from, action);
    }

    /// An action and its answer.
    pub async fn ask<T: Send + 'static>(&self, from: WindowKind, action: impl FnOnce(Reply<T>) -> Action) -> T {
        let (done, answer) = oneshot::channel();
        self.act(from, action(Reply::new(move |value| drop(done.send(value)))));
        tokio::time::timeout(PATIENCE, answer).await.expect("an answer in time").expect("an answer")
    }

    /// What the newest state says, once it says it.
    pub async fn state<T>(&self, what: &str, look: impl Fn(&Snapshot) -> Option<T>) -> T {
        until(what, || {
            let events = lock(&self.events);
            let newest = events.iter().rev().find_map(|event| if let HostEvent::State(snap) = event { Some(snap.clone()) } else { None });
            drop(events);
            look(newest?.as_ref())
        })
        .await
    }

    /// The oldest push to `window` that fits, taken out.
    pub async fn pushed<T>(&self, window: WindowKind, what: &str, fits: impl Fn(&PushEvent) -> Option<T>) -> T {
        until(what, || self.take(window, &fits)).await
    }

    pub fn take<T>(&self, window: WindowKind, fits: impl Fn(&PushEvent) -> Option<T>) -> Option<T> {
        self.take_event(|event| match event {
            HostEvent::Push(to, push) if *to == window => fits(push),
            _ => None,
        })
    }

    /// Whether a window was told to do this.
    pub fn told_window(&self, window: WindowKind, does: WindowDo) -> bool {
        lock(&self.events).iter().any(|event| matches!(event, HostEvent::Window(to, it) if *to == window && *it == does))
    }

    /// Waits until a window is told to do this.
    pub async fn window(&self, window: WindowKind, does: WindowDo) {
        let what = format!("{window:?} {does:?}");
        until(&what, || self.take_event(|event| matches!(event, HostEvent::Window(to, it) if *to == window && *it == does).then_some(())))
            .await;
    }

    fn take_event<T>(&self, fits: impl Fn(&HostEvent) -> Option<T>) -> Option<T> {
        let mut events = lock(&self.events);
        let (at, found) = events.iter().enumerate().find_map(|(at, event)| Some((at, fits(event)?)))?;
        events.remove(at);
        Some(found)
    }

    /// Quits as the app does, and waits until everything is on disk.
    pub async fn quit(self) {
        self.host.tell(ShellEvent::Quit);
        until("the quit", || self.take_event(|event| matches!(event, HostEvent::Quit).then_some(()))).await;
        let host = self.host.clone();
        tokio::task::spawn_blocking(move || host.join()).await.unwrap();
    }
}
