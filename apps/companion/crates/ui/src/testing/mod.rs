//! For the page crates' tests: windows without a screen, over a fake host, and pictures of them.
//!
//! ```ignore
//! let mut live = Stage::page(PageSpec::new(View::Home, home::view)).with(|ui| ui.install(Home::default())).open();
//! live.click("ring");
//! assert_eq!(live.host.asked::<FindRing>().len(), 1);
//!
//! Stage::page(..).light().narrow().png("home-light");   // to $CALMOS_SHOTS, else the system's temporary folder
//! ```

pub mod fixture;
mod host;

use std::ops::{Deref, DerefMut};
use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use calm_types::bridge::{Look as AppLook, OsName};
use calm_types::protocol::{Appearance, Theme};
use calm_types::{Millis, PushEvent, Snapshot, WindowKind};
use rune::{App, AppHandle, AppSpec, Cx, El, Env, Key, KeyEvent, Mods, Runtime};
use serde_json::Value;

pub use host::{FakeHost, Seen};

use crate::shell::{PageSpec, Shell, main_view};
use crate::state::Later;
use crate::{Change, Ui};

/// The window's usual size, and the smallest one a person can make it.
pub const USUAL: (f32, f32) = (1080.0, 740.0);
pub const SMALLEST: (f32, f32) = (720.0, 520.0);

/// What a shortcut holds on the computer the tests run on: Cmd on a Mac, Ctrl elsewhere. Text fields and
/// the phone's window go by it; the pages go by the fake host, which is on Linux unless a test says otherwise.
pub const PRIMARY: Mods = Mods { cmd: true, ctrl: !cfg!(target_os = "macos"), logo: cfg!(target_os = "macos"), ..Mods::NONE };

type SetUp = Box<dyn FnOnce(&mut Ui)>;

/// A window about to open, on a connected phone in the dark theme at 1080x740 until told otherwise.
pub struct Stage {
    pub host: Arc<FakeHost>,
    /// The moment the sample data was made for.
    pub now: Millis,
    snap: Snapshot,
    view: fn(&Ui, &mut Cx<Ui>) -> El,
    size: (f32, f32),
    dark: bool,
    set_up: Vec<SetUp>,
}

impl Stage {
    /// A page inside the main window, with the title row and the dock.
    pub fn page(page: PageSpec) -> Self {
        Self::pages([page])
    }

    /// The main window with these pages, open on the first.
    pub fn pages(pages: impl IntoIterator<Item = PageSpec>) -> Self {
        let pages: Vec<PageSpec> = pages.into_iter().collect();
        let first = pages[0].view;
        Self::window(main_view).with(move |ui| {
            ui.install(Shell::new(pages));
            ui.view = first;
        })
    }

    /// Any other window's view.
    pub fn window(view: fn(&Ui, &mut Cx<Ui>) -> El) -> Self {
        let now = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |since| since.as_millis() as Millis);
        Self { host: Arc::new(FakeHost::at(now)), now, snap: fixture::connected(now), view, size: USUAL, dark: true, set_up: Vec::new() }
    }

    /// Before the first frame: install the page's state, put it in the state to look at.
    #[must_use]
    pub fn with(mut self, set_up: impl FnOnce(&mut Ui) + 'static) -> Self {
        self.set_up.push(Box::new(set_up));
        self
    }

    #[must_use]
    pub fn snap(mut self, change: impl FnOnce(&mut Snapshot)) -> Self {
        change(&mut self.snap);
        self
    }

    #[must_use]
    pub fn no_phone(mut self) -> Self {
        self.snap = fixture::no_phone(self.now);
        self
    }

    #[must_use]
    pub fn away(mut self) -> Self {
        self.snap = fixture::away(self.now);
        self
    }

    #[must_use]
    pub fn size(mut self, width: f32, height: f32) -> Self {
        self.size = (width, height);
        self
    }

    /// The smallest window, 720x520.
    #[must_use]
    pub fn narrow(self) -> Self {
        self.size(SMALLEST.0, SMALLEST.1)
    }

    #[must_use]
    pub fn light(mut self) -> Self {
        self.dark = false;
        self
    }

    /// Liquid glass, as on a Mac.
    #[must_use]
    pub fn liquid(self) -> Self {
        self.snap(|snap| {
            snap.os = OsName::Darwin;
            snap.settings.look = AppLook::Liquid;
        })
    }

    /// Its state alone, for real windows over the sample data.
    pub fn state(mut self, later: Later) -> Ui {
        if let Some(phone) = &mut self.snap.phone {
            let (theme, ink) = if self.dark { (Theme::Dark, "#d5dde2") } else { (Theme::Light, "#1d1f21") };
            let font = phone.appearance.take().map_or_else(|| "system".into(), |appearance| appearance.font);
            phone.appearance = Some(Appearance { theme, ink: ink.into(), font });
        }
        let mut ui = Ui::new(Arc::new(self.snap), self.host, later);
        for set_up in self.set_up {
            set_up(&mut ui);
        }
        ui
    }

    fn app(self) -> (App<Ui>, Arc<AtomicUsize>) {
        let handle: Arc<OnceLock<AppHandle<Ui>>> = Arc::default();
        let coming: Arc<AtomicUsize> = Arc::default();
        let later: Later = {
            let (handle, coming) = (handle.clone(), coming.clone());
            Arc::new(move |change: Change| {
                let Some(handle) = handle.get() else { return };
                coming.fetch_add(1, Ordering::SeqCst);
                let coming = coming.clone();
                handle.update(move |ui, tx| {
                    coming.fetch_sub(1, Ordering::SeqCst);
                    change(ui, tx);
                });
            })
        };
        let blank: fn() -> Ui = || unreachable!("made by `new_with`");
        let mut spec = AppSpec::new("CalmOS", self.size, blank, self.view);
        spec.poll = Some(Ui::poll);
        let app = App::new_with(spec, move || self.state(later)).compositor(crate::lens::Lens::default());
        let _ = handle.set(app.handle());
        (app, coming)
    }

    /// Opens it without a screen, with everything it asks for in place.
    pub fn open(self) -> Live {
        let (size, dark, now, host) = (self.size, self.dark, self.now, self.host.clone());
        let (app, coming) = self.app();
        let mut rt = app.headless_runtime(size, Env::new(dark, 2.0));
        rt.set_wall_time(UNIX_EPOCH + Duration::from_millis(now as u64));
        rt.window_focus(true);
        let mut live = Live { rt, host, coming };
        live.settle();
        live
    }

    /// Writes `<name>.png` and gives its path.
    pub fn png(self, name: &str) -> PathBuf {
        self.png_after(name, &[])
    }

    /// A picture after some input, one step every half second, as Rune's scripts write it:
    /// `json!({ "type": "click", "key": "page-files" })`, `"secondary-click"`, `"type"` with `"text"`, `"move"`.
    pub fn png_after(self, name: &str, steps: &[Value]) -> PathBuf {
        let folder = std::env::var_os("CALMOS_SHOTS").map_or_else(std::env::temp_dir, PathBuf::from);
        std::fs::create_dir_all(&folder).expect("a folder for the pictures");
        let path = folder.join(format!("{name}.png"));
        let steps: Vec<Value> = steps
            .iter()
            .enumerate()
            .map(|(i, step)| {
                let mut step = step.clone();
                step["t"] = (0.5 * (i + 1) as f64).into();
                step
            })
            .collect();
        let script = folder.join(format!("{name}.script.json"));
        std::fs::write(&script, Value::from(steps.clone()).to_string()).expect("the script is written");
        let args = rune::tooling::Args {
            snap: Some(path.clone()),
            script: Some(script.clone()),
            size: Some(self.size),
            scale: Some(2.0),
            at: Some(0.5 * steps.len() as f64 + 1.0),
            theme: Some(if self.dark { "dark" } else { "light" }.into()),
            settle: true,
            ..Default::default()
        };
        let (app, _) = self.app();
        rune::tooling::headless(app.settle_ready(Duration::from_secs(10), |ui| ui.images.idle()), args);
        let _ = std::fs::remove_file(script);
        path
    }
}

/// An open window without a screen. It is a [`Runtime`], so `click`, `find_by_role`, `key` and `elements` work on it.
pub struct Live {
    pub rt: Runtime<Ui>,
    pub host: Arc<FakeHost>,
    /// Changes sent to the window that it has not run yet.
    coming: Arc<AtomicUsize>,
}

impl Live {
    /// Draws until nothing is on its way: answers, pictures, motion. Timers still ahead are left for [`Self::wait`].
    pub fn settle(&mut self) {
        for _ in 0..600 {
            let moving = self.rt.frame(1.0 / 60.0);
            let coming = self.coming.load(Ordering::SeqCst) > 0;
            let wakes = self.rt.next_wake().is_some_and(|wake| wake <= Duration::from_millis(17));
            if !self.rt.state.images.idle() {
                // Pictures are decoded on threads of their own.
                std::thread::sleep(Duration::from_millis(1));
            } else if !moving && !coming && !wakes {
                return;
            }
        }
        panic!("the window never came to rest");
    }

    /// Lets `time` go by, then settles.
    pub fn wait(&mut self, time: Duration) {
        self.rt.state.queries.ahead += time;
        let frames = (time.as_secs_f64() * 60.0).ceil() as usize;
        for _ in 0..frames {
            self.rt.frame(1.0 / 60.0);
        }
        self.settle();
    }

    /// A new snapshot from the host.
    pub fn state(&mut self, change: impl FnOnce(&mut Snapshot)) {
        let mut snap = (*self.rt.state.snap).clone();
        change(&mut snap);
        self.rt.update(|ui, tx| ui.take_state(Arc::new(snap), tx));
        self.settle();
    }

    pub fn push(&mut self, window: WindowKind, event: &PushEvent) {
        self.rt.update(|ui, tx| ui.take_push(window, event, tx));
        self.settle();
    }

    /// Clicks and settles.
    #[track_caller]
    pub fn press(&mut self, key: &str) {
        self.rt.click(key);
        self.settle();
    }

    /// Writes into the field that has the focus, and settles.
    pub fn write(&mut self, words: &str) {
        self.rt.key(KeyEvent::from(Key::Text(words.into())));
        self.settle();
    }

    /// Selects everything in the field with the keyboard.
    pub fn select_all(&mut self) {
        self.rt.key(KeyEvent { key: Key::Command('a'), mods: PRIMARY });
        self.settle();
    }

    /// Everything written in the window, in reading order.
    pub fn words(&self) -> Vec<String> {
        self.rt.elements().into_iter().filter(|el| !el.exiting).filter_map(|el| el.text).collect()
    }

    pub fn shows(&self, words: &str) -> bool {
        self.words().iter().any(|text| text.contains(words))
    }
}

impl Deref for Live {
    type Target = Runtime<Ui>;
    fn deref(&self) -> &Runtime<Ui> {
        &self.rt
    }
}

impl DerefMut for Live {
    fn deref_mut(&mut self) -> &mut Runtime<Ui> {
        &mut self.rt
    }
}
