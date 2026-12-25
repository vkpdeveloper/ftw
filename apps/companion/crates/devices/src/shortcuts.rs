//! CalmOS's global shortcuts against this computer: reads what macOS and skhd hold, keeps slow
//! registrations off the host's thread, and gives the keys back after a recording. The rules are
//! `calm_logic_host::registry`'s; the app implements its [`SystemKeys`] over Rune.
//!
//! On Wayland the desktop asks the person before it gives a key, which can take two minutes, so
//! every registration runs on a blocking thread and [`Shortcuts::states`] never waits for one.

use std::collections::BTreeMap;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, TryLockError};
use std::time::Duration;

use calm_logic_host::hotkeys::{BarShortcut, Elsewhere, ShortcutOwner, SkhdConfig, system_shortcuts};
use calm_logic_host::plist::parse_plist_xml;
use calm_logic_host::registry::{PAUSE_MAX_MS, ShortcutRegistry, own_shortcuts};
use calm_logic_host::skhd::parse_skhd;
use calm_types::Settings;
use calm_types::bridge::{BarShortcutState, OsName, ShortcutId, ShortcutState};
use tokio::task::{AbortHandle, spawn_blocking};

pub use calm_logic_host::registry::SystemKeys;

use crate::computer::Computer;
use crate::lock;

type Shown = (BTreeMap<ShortcutId, ShortcutState>, Vec<BarShortcutState>);

struct Inner<K> {
    computer: Computer,
    home: PathBuf,
    /// `$XDG_CONFIG_HOME`, when set.
    config: Option<PathBuf>,
    registry: Mutex<ShortcutRegistry<K>>,
    /// The last states, shown while a registration waits for the person.
    shown: Mutex<Shown>,
    /// Ends a recording left on.
    resume: Mutex<Option<AbortHandle>>,
    changed: Box<dyn Fn() + Send + Sync>,
}

pub struct Shortcuts<K>(Arc<Inner<K>>);

impl<K> Clone for Shortcuts<K> {
    fn clone(&self) -> Self {
        Self(self.0.clone())
    }
}

impl<K: SystemKeys + Send + 'static> Shortcuts<K> {
    /// `changed` runs when the states change without being asked to.
    pub fn new(computer: Computer, home: PathBuf, config: Option<PathBuf>, keys: K, changed: impl Fn() + Send + Sync + 'static) -> Self {
        let registry = Mutex::new(ShortcutRegistry::new(computer.os, keys));
        Self(Arc::new(Inner {
            computer,
            home,
            config,
            registry,
            shown: Mutex::default(),
            resume: Mutex::new(None),
            changed: Box::new(changed),
        }))
    }

    /// Runs `with` on the registry, on a blocking thread.
    async fn with<T: Send + 'static>(&self, with: impl FnOnce(&mut ShortcutRegistry<K>) -> T + Send + 'static) -> Option<T> {
        let inner = self.0.clone();
        spawn_blocking(move || with(&mut lock(&inner.registry))).await.ok()
    }

    /// Registers every shortcut from scratch, as at launch.
    pub async fn apply_all(&self, settings: &Settings, bar: &[BarShortcut]) {
        let elsewhere = self.elsewhere().await;
        let (settings, bar) = (settings.clone(), bar.to_vec());
        self.with(move |registry| registry.apply_all(&settings, &bar, &elsewhere)).await;
    }

    /// Sets `owner`'s key, or turns it off with "". Refused, with the reason, when something else
    /// holds it; the old one stays then. The caller saves it once this says yes.
    pub async fn set(&self, owner: ShortcutOwner, accelerator: &str, settings: &Settings, bar: &[BarShortcut]) -> Result<(), String> {
        let elsewhere = if accelerator.is_empty() { Elsewhere::default() } else { self.elsewhere().await };
        let (own, bar, accelerator) = (own_shortcuts(settings, self.0.computer.os), bar.to_vec(), accelerator.to_owned());
        let set = self.with(move |registry| registry.set(owner, &accelerator, &own, &bar, &elsewhere)).await;
        set.unwrap_or_else(|| Err("This shortcut does not work here".to_owned()))
    }

    /// Lets every key through to Settings while it records, for at most a minute.
    pub async fn pause(&self, on: bool) {
        if let Some(resume) = lock(&self.0.resume).take() {
            resume.abort();
        }
        if on {
            let shortcuts = self.clone();
            let resume = tokio::spawn(async move {
                tokio::time::sleep(Duration::from_millis(PAUSE_MAX_MS.unsigned_abs())).await;
                shortcuts.with(|registry| registry.pause(false)).await;
                (shortcuts.0.changed)();
            });
            *lock(&self.0.resume) = Some(resume.abort_handle());
        }
        self.with(move |registry| registry.pause(on)).await;
    }

    /// Each action's shortcut and the bar rows' keys, for Settings.
    pub fn states(&self, settings: &Settings, bar: &[BarShortcut]) -> (BTreeMap<ShortcutId, ShortcutState>, Vec<BarShortcutState>) {
        let registry = match self.0.registry.try_lock() {
            Ok(registry) => registry,
            Err(TryLockError::Poisoned(registry)) => registry.into_inner(),
            Err(TryLockError::WouldBlock) => return lock(&self.0.shown).clone(),
        };
        let states = (registry.states(settings), registry.bar_states(bar));
        lock(&self.0.shown).clone_from(&states);
        states
    }

    /// Whose key was pressed.
    pub async fn pressed(&self, accelerator: &str) -> Option<ShortcutOwner> {
        let accelerator = accelerator.to_owned();
        self.with(move |registry| registry.owner_of(&accelerator).cloned()).await.flatten()
    }

    /// What macOS and skhd hold now, read fresh each time.
    async fn elsewhere(&self) -> Elsewhere {
        if self.0.computer.os != OsName::Darwin {
            return Elsewhere::default();
        }
        let list = self.0.home.join("Library/Preferences/com.apple.symbolichotkeys.plist").display().to_string();
        let xml = match self.0.computer.run("defaults", &["export", "com.apple.symbolichotkeys", "-"]).await {
            Ok(xml) if !xml.is_empty() => Some(xml),
            _ => self.0.computer.run("plutil", &["-convert", "xml1", "-o", "-", &list]).await.ok(),
        };
        let plist = xml.and_then(|xml| parse_plist_xml(&xml).ok());
        Elsewhere { system: system_shortcuts(plist.as_ref()), skhd: self.skhd_configs() }
    }

    /// Every config skhd would read.
    fn skhd_configs(&self) -> Vec<SkhdConfig> {
        let home = &self.0.home;
        let mut paths = Vec::from_iter(self.0.config.as_ref().map(|config| config.join("skhd/skhdrc")));
        paths.extend([home.join(".config/skhd/skhdrc"), home.join(".skhdrc")]);
        paths.dedup();
        let read = |path: PathBuf| {
            let text = std::fs::read(&path).ok()?;
            let shown = path.strip_prefix(home).map_or_else(|_| path.display().to_string(), |rest| format!("~/{}", rest.display()));
            Some(SkhdConfig { path: shown, bindings: parse_skhd(&String::from_utf8_lossy(&text)) })
        };
        paths.into_iter().filter_map(read).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::Scratch;
    use calm_logic_host::settings::defaults_for;
    use std::sync::mpsc;

    /// Keys an app holds, and a gate each registration waits at.
    struct Fake {
        on: Arc<Mutex<Vec<String>>>,
        gate: Option<mpsc::Receiver<()>>,
    }

    impl SystemKeys for Fake {
        fn register(&mut self, accelerator: &str) -> bool {
            if let Some(gate) = &self.gate {
                let _ = gate.recv();
            }
            lock(&self.on).push(accelerator.to_owned());
            true
        }
        fn unregister(&mut self, accelerator: &str) {
            lock(&self.on).retain(|held| held != accelerator);
        }
    }

    fn bench(os: OsName, dir: &Scratch, gate: Option<mpsc::Receiver<()>>) -> (Shortcuts<Fake>, Arc<Mutex<Vec<String>>>) {
        let on: Arc<Mutex<Vec<String>>> = Arc::default();
        let keys = Fake { on: on.clone(), gate };
        (Shortcuts::new(Computer::fake(os, dir), dir.to_path_buf(), None, keys, || {}), on)
    }

    #[cfg(unix)]
    const FIND: ShortcutOwner = ShortcutOwner::Action(ShortcutId::FindPhone);

    // The tools are shell scripts here.
    #[cfg(unix)]
    #[tokio::test]
    async fn a_mac_says_what_its_system_and_skhd_hold() {
        let dir = Scratch::new();
        dir.tool("defaults", "exit 1");
        dir.tool("plutil", "echo '<plist><dict><key>AppleSymbolicHotKeys</key><dict/></dict></plist>'");
        dir.put(".config/skhd/skhdrc", "# apps\nalt + shift - g : open -a Notes\n");
        let settings = defaults_for(OsName::Darwin, String::new());
        let (shortcuts, on) = bench(OsName::Darwin, &dir, None);
        let spotlight = shortcuts.set(FIND, "Command+Space", &settings, &[]).await.unwrap_err();
        assert!(spotlight.contains("Spotlight"), "{spotlight}");
        let skhd = shortcuts.set(FIND, "Alt+Shift+G", &settings, &[]).await.unwrap_err();
        assert!(skhd.contains("~/.config/skhd/skhdrc") && skhd.contains('2'), "{skhd}");
        assert!(lock(&on).is_empty() && dir.log()[1].starts_with("plutil -convert xml1"));

        shortcuts.set(FIND, "Command+Alt+J", &settings, &[]).await.unwrap();
        assert_eq!(shortcuts.pressed("Command+Alt+J").await, Some(FIND));
    }

    #[tokio::test]
    async fn states_do_not_wait_while_the_person_is_asked() {
        let dir = Scratch::new();
        let (open, gate) = mpsc::channel();
        let (shortcuts, _) = bench(OsName::Linux, &dir, Some(gate));
        let settings = defaults_for(OsName::Linux, String::new());
        let on = |shortcuts: &Shortcuts<Fake>| shortcuts.states(&settings, &[]).0.values().filter(|s| s.key.on).count();
        assert_eq!(on(&shortcuts), 0);
        let (asked, waiting) = (shortcuts.clone(), settings.clone());
        let applying = tokio::spawn(async move { asked.apply_all(&waiting, &[]).await });
        tokio::time::sleep(Duration::from_millis(50)).await;
        assert_eq!(on(&shortcuts), 0);
        drop(open);
        applying.await.unwrap();
        assert!(on(&shortcuts) > 0);
    }

    #[tokio::test]
    async fn a_recording_left_on_gives_the_keys_back_after_a_minute() {
        let dir = Scratch::new();
        let (shortcuts, on) = bench(OsName::Linux, &dir, None);
        shortcuts.apply_all(&defaults_for(OsName::Linux, String::new()), &[]).await;
        let all = lock(&on).len();
        shortcuts.pause(true).await;
        assert!(all > 0 && lock(&on).is_empty());
        tokio::time::pause();
        tokio::time::sleep(Duration::from_secs(61)).await;
        tokio::time::resume();
        crate::testing::until("the keys", || lock(&on).len() == all).await;
    }
}
