//! Looks for a new release after launch, every 30 minutes and after the computer wakes, downloads
//! it in the background, and installs it the next time nobody is using the computer (idle for a few
//! minutes, or the screen locked) and nothing is running, coming back quietly. Quitting CalmOS or
//! Restart to update installs it straight away.
//!
//! Windows runs the NSIS installer, Linux replaces the AppImage, and a Mac swaps the app bundle.
//! What it does and what fails goes to update.log in the profile, so a stuck update can be explained.

mod feed;
mod install;
#[cfg(test)]
mod tests;

use std::collections::BTreeSet;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_logic_host::updates::{
    CHECK_EVERY_MS, UpdateDo, UpdateItem, UpdateRun, can_install_now, is_quiet_restart, newer_than, notes_url, ready_notice, restart_place,
    update_item, update_status,
};
use calm_types::bridge::{OsName, UpdateStatus};
use jiff::Timestamp;

use crate::phone::Boxed;
use crate::{lock, now_ms};
use feed::{Feed, Release};
use install::Staged;
pub use install::system_version;

/// Release files, served by the site. electron-builder.yml names the same address, so builds write
/// latest*.yml for it.
const FEED: &str = "https://ftw.ordinity.com/desktop/update";
const LOG_MAX_BYTES: u64 = 256 * 1024;
const FIRST_CHECK: Duration = Duration::from_secs(10);
const CHECK_AFTER_WAKE: Duration = Duration::from_secs(30);
/// How often a ready update looks for a quiet moment to install.
const LOOK_FOR_QUIET: Duration = Duration::from_secs(60);

/// What updating needs from the rest of the app.
pub trait UpdateHost: Send + Sync {
    /// A new version is downloaded and installs on the next restart; `by_itself`: also when nobody is
    /// at the computer. Comes again for a newer one.
    fn ready(&self, version: &str, by_itself: bool);
    /// Something the person would notice is running, so CalmOS must not restart now.
    fn busy(&self) -> bool;
    /// The state shown in the menu and Settings changed.
    fn changed(&self);
    /// Tells the outcome of a check the person asked for. With `restarts`, a click calls [`Updates::restart`].
    fn notice(&self, title: &str, body: &str, restarts: bool);
    /// How long the computer sat untouched.
    fn idle_seconds(&self) -> u64;
    /// The screen is locked, where the system can say.
    fn locked(&self) -> bool;
    /// Asks whether to move CalmOS to Applications: a dialog with `message`, `detail` and the buttons
    /// Move to Applications and Not now.
    fn offer_move(&self, message: &str, detail: &str) -> Boxed<bool>;
    /// Quits CalmOS as a person would, ending with [`Updates::on_quit`].
    fn quit(&self);
}

/// This copy of CalmOS and where it keeps things.
#[derive(Clone, Debug)]
pub struct UpdateConfig {
    pub os: OsName,
    /// `x64` or `arm64`, as release files name them.
    pub arch: String,
    pub version: String,
    /// False for a development copy, which never updates itself.
    pub packaged: bool,
    pub feed: String,
    pub profile: PathBuf,
    /// Downloads wait here on Windows and Linux.
    pub cache: PathBuf,
    /// The running program: the AppImage on Linux (`None` when CalmOS came from a package), else the executable.
    pub program: Option<PathBuf>,
    /// Where a Mac's own tools are, `/`.
    root: PathBuf,
}

impl UpdateConfig {
    /// `cache`: the person's cache folder (`~/.cache`, `%LOCALAPPDATA%`).
    pub fn new(os: OsName, version: &str, packaged: bool, profile: &Path, cache: &Path) -> Self {
        let program = if os == OsName::Linux { std::env::var_os("APPIMAGE").map(PathBuf::from) } else { std::env::current_exe().ok() };
        let arch = match std::env::consts::ARCH {
            "x86_64" => "x64",
            "aarch64" => "arm64",
            other => other,
        };
        Self {
            os,
            arch: arch.to_owned(),
            version: version.to_owned(),
            packaged,
            feed: std::env::var("CALMOS_UPDATE_FEED").unwrap_or_else(|_| FEED.to_owned()),
            profile: profile.to_owned(),
            // The folder the updater before this one used, so a download waiting there still counts.
            cache: cache.join("calmos-desktop-updater"),
            program: program.filter(|program| program.is_absolute()),
            root: "/".into(),
        }
    }

    /// Why this copy does not update itself, or `None` when it does.
    fn off(&self) -> Option<&'static str> {
        if !self.packaged {
            Some("This is a development copy of CalmOS, so it does not update itself.")
        } else if self.os == OsName::Linux && self.program.is_none() {
            Some("This copy came from a package, so updates come from your package manager.")
        } else {
            None
        }
    }

    /// The Mac's app bundle: the program is Contents/MacOS/CalmOS in it.
    fn bundle(&self) -> PathBuf {
        self.program.as_deref().and_then(|program| program.ancestors().nth(3)).unwrap_or(Path::new("")).to_owned()
    }

    /// Where a Mac unpacks the new app.
    fn stage(&self) -> PathBuf {
        self.profile.join("update")
    }

    /// The page with what changed in `version`, for the "Updated to" notice.
    pub fn release_notes_url(&self, version: &str) -> String {
        notes_url(&self.feed, version)
    }
}

/// update.log, whose failures don't matter.
#[derive(Clone)]
struct Log(PathBuf);

impl Log {
    fn line(&self, line: &str) {
        if let Some(dir) = self.0.parent() {
            let _ = std::fs::create_dir_all(dir);
        }
        if std::fs::metadata(&self.0).is_ok_and(|meta| meta.len() > LOG_MAX_BYTES) {
            let _ = std::fs::rename(&self.0, self.0.with_extension("log.old"));
        }
        if let Ok(mut file) = std::fs::OpenOptions::new().create(true).append(true).open(&self.0) {
            let _ = writeln!(file, "{} {line}", Timestamp::now().strftime("%Y-%m-%dT%H:%M:%S%.3fZ"));
        }
    }
}

#[derive(Default)]
struct State {
    run: UpdateRun,
    staged: Option<Staged>,
    downloading: bool,
    /// How the last check went: reached the server or not. `None` before the first.
    checked: Option<bool>,
    /// A check from the menu waits for its download, so its outcome is told.
    asked: bool,
    /// Versions that already failed to install by themselves are left for the person, so CalmOS never
    /// restarts over and over while they are away.
    failed: BTreeSet<String>,
    offered_move: bool,
    /// Quitting to install; CalmOS starts again after.
    installing: bool,
    /// Quitting to start again from Applications.
    moved: Option<PathBuf>,
    screen_locked: bool,
}

impl State {
    fn ready(&self) -> Option<&str> {
        self.staged.as_ref().map(|staged| staged.version.as_str())
    }

    /// Back to what it was before a check or a download.
    fn settle(&mut self) {
        self.asked = false;
        self.run = self.ready().map_or(UpdateRun::Idle, |version| UpdateRun::Ready(version.to_owned()));
    }
}

struct Inner {
    config: UpdateConfig,
    host: Arc<dyn UpdateHost>,
    log: Log,
    feed: Feed,
    quiet: bool,
    state: Mutex<State>,
}

#[derive(Clone)]
pub struct Updates(Arc<Inner>);

impl Updates {
    /// Reads how the last run ended. Make it before showing a window: see [`Self::back_quietly`].
    pub fn new(config: UpdateConfig, host: Arc<dyn UpdateHost>) -> Self {
        let log = Log(config.profile.join("update.log"));
        let mark = install::take_quiet_mark(&config.profile);
        let quiet = is_quiet_restart(mark.as_ref().map(|(at, _)| *at), now_ms());
        let mut state = State::default();
        if config.off().is_none() {
            let at = if config.os == OsName::Darwin { format!(" at {}", config.bundle().display()) } else { String::new() };
            log.line(&format!("CalmOS {} on {} {}{at}", config.version, config.os, config.arch));
            let still = |version: &str| newer_than(version, &config.version);
            if let Some((_, version)) = mark.filter(|(_, version)| still(version)) {
                log.line(&format!("error {version} was installed while idle but {} is still running", config.version));
                state.failed.insert(version);
            }
            if config.os == OsName::Darwin {
                if let Some(version) = install::due(&config.stage()).filter(|version| still(version)) {
                    log.line(&format!("error {version} was due to install but {} is still running", config.version));
                    state.failed.insert(version);
                }
                let _ = std::fs::remove_dir_all(config.stage());
            }
        }
        let feed = Feed::new(&config);
        Self(Arc::new(Inner { config, host, log, feed, quiet, state: Mutex::new(state) }))
    }

    /// True when the last run quit to install an update while nobody was at the computer, so CalmOS
    /// comes back in the background as if started at login.
    pub fn back_quietly(&self) -> bool {
        self.0.quiet
    }

    /// Checks and installs on time, for as long as CalmOS runs.
    pub async fn run(&self) {
        if self.off().is_some() {
            return;
        }
        let checks = async {
            tokio::time::sleep(FIRST_CHECK).await;
            loop {
                self.check().await;
                tokio::time::sleep(Duration::from_millis(CHECK_EVERY_MS.unsigned_abs())).await;
            }
        };
        let quiet = async {
            loop {
                tokio::time::sleep(LOOK_FOR_QUIET).await;
                self.install_if_quiet();
            }
        };
        tokio::join!(checks, quiet);
    }

    /// The computer woke. One that slept through the 30 minutes looks again.
    pub fn woke(&self) {
        let updates = self.clone();
        tokio::spawn(async move {
            tokio::time::sleep(CHECK_AFTER_WAKE).await;
            updates.check().await;
        });
    }

    pub fn screen_locked(&self, locked: bool) {
        lock(&self.0.state).screen_locked = locked;
        if locked {
            self.install_if_quiet();
        }
    }

    /// Why this copy does not update itself, or `None` when it does.
    pub fn off(&self) -> Option<&'static str> {
        self.0.config.off()
    }

    /// For Settings > About.
    pub fn status(&self) -> UpdateStatus {
        let state = lock(&self.0.state);
        update_status(&state.run, state.ready(), self.off(), state.checked)
    }

    /// The tray's and the app menu's update item.
    pub fn item(&self) -> UpdateItem {
        let state = lock(&self.0.state);
        update_item(&state.run, state.ready())
    }

    /// The person picked that item.
    pub async fn picked(&self) {
        if self.item().does == Some(UpdateDo::Restart) { self.restart() } else { self.check_now().await }
    }

    /// Installs the ready version and starts CalmOS again.
    pub fn restart(&self) {
        self.restart_for(false);
    }

    fn log(&self, line: &str) {
        self.0.log.line(line);
    }

    fn restart_for(&self, quiet: bool) {
        let version = {
            let mut state = lock(&self.0.state);
            let Some(version) = state.ready().map(str::to_owned) else { return };
            if std::mem::replace(&mut state.installing, true) {
                return;
            }
            version
        };
        self.log(&format!("installing {version}{}", if quiet { " while the computer is idle" } else { "" }));
        if quiet {
            install::put_quiet_mark(&self.0.config.profile, now_ms(), &version);
        }
        self.0.host.quit();
    }

    fn install_if_quiet(&self) {
        let locked = {
            let state = lock(&self.0.state);
            if state.installing || state.ready().is_none_or(|version| state.failed.contains(version)) {
                return;
            }
            state.screen_locked
        };
        let host = &self.0.host;
        if can_install_now(host.idle_seconds(), locked || host.locked(), host.busy()) {
            self.restart_for(true);
        }
    }

    /// The last thing before CalmOS ends: installs what is ready, and starts it when asked to restart.
    pub fn on_quit(&self) {
        let (staged, again, moved) = {
            let mut state = lock(&self.0.state);
            (state.staged.take(), state.installing, state.moved.take())
        };
        let config = &self.0.config;
        if let Some(moved) = moved {
            return install::start_after(config.os, &moved, std::process::id());
        }
        let Some(staged) = staged else { return };
        let version = &staged.version;
        let failed = |why: String| self.log(&format!("error {version} did not install: {why}"));
        let program = match config.os {
            OsName::Win32 => {
                return match install::run_installer(&staged.file, again) {
                    Ok(()) => self.log(&format!("started the installer of {version}")),
                    Err(why) => failed(why.to_string()),
                };
            }
            OsName::Darwin => {
                let bundle = config.bundle();
                install::swap_bundle(&bundle, &staged, &config.stage()).map(|()| bundle.clone()).map_err(|why| (why, bundle))
            }
            OsName::Linux => {
                let old = config.program.clone().unwrap_or_default();
                install::replace_appimage(&old, &staged.file).map_err(|why| (why.to_string(), old))
            }
        };
        let program = match program {
            Ok(program) => {
                self.log(&format!("installed {version}"));
                program
            }
            // The old one comes back then.
            Err((why, old)) => {
                failed(why);
                old
            }
        };
        if again {
            install::start_after(config.os, &program, std::process::id());
        }
    }

    fn set_checked(&self, ok: bool) {
        if lock(&self.0.state).checked.replace(ok) != Some(ok) {
            self.0.host.changed();
        }
    }

    /// Asks the feed for its newest release.
    async fn look(&self) -> Result<Release, String> {
        let feed = self.0.feed.clone();
        let looked = tokio::task::spawn_blocking(move || feed.newest()).await.unwrap_or_else(|e| Err(e.to_string()));
        match &looked {
            Ok(release) => {
                if newer_than(&release.version, &self.0.config.version) && release.needs.is_none() {
                    self.found(release);
                }
            }
            Err(why) => self.log(&format!("error check failed: {why}")),
        }
        self.set_checked(looked.is_ok());
        looked
    }

    async fn check(&self) {
        self.log("checking for updates");
        let _ = self.look().await;
    }

    /// A check the person asked for; the outcome is told as a notice.
    pub async fn check_now(&self) {
        let host = &self.0.host;
        if let Some(reason) = self.off() {
            return host.notice("Check for updates", reason, false);
        }
        {
            let mut state = lock(&self.0.state);
            match &state.run {
                UpdateRun::Checking | UpdateRun::Downloading(_) => return,
                UpdateRun::Ready(version) => {
                    let (title, body) = ready_notice(version, !state.failed.contains(version));
                    drop(state);
                    return host.notice(&title, body, true);
                }
                UpdateRun::Idle => {}
            }
            state.run = UpdateRun::Checking;
            // Before the check: the download can fail before the check returns.
            state.asked = true;
        }
        self.log("checking for updates, asked from the menu");
        host.changed();
        let looked = self.look().await;
        let settle = || {
            let mut state = lock(&self.0.state);
            state.asked = false;
            if state.run == UpdateRun::Checking {
                state.settle();
                drop(state);
                host.changed();
            }
        };
        let current = &self.0.config.version;
        match looked {
            Err(_) => {
                settle();
                let body = "CalmOS could not reach the update server. Check your internet connection and try again.";
                host.notice("Could not check for updates", body, false);
            }
            Ok(release) if !newer_than(&release.version, current) => {
                settle();
                host.notice("CalmOS is up to date", &format!("You have the newest version, {current}."), false);
            }
            // A newer release can exist but not be offered here.
            Ok(Release { needs: Some(_), .. }) => {
                settle();
                let body = format!("You have version {current}, the newest this computer can get right now.");
                host.notice("No update available", &body, false);
            }
            Ok(Release { version, .. }) if !self.can_replace() => {
                settle();
                host.notice(&format!("CalmOS {version} is out"), "Move CalmOS to the Applications folder so it can update itself.", false);
            }
            Ok(Release { version, .. }) => {
                let told = {
                    let state = lock(&self.0.state);
                    !state.asked || state.ready() == Some(&version)
                };
                // Already told: the download failed during the check, or this version is ready.
                if told {
                    return settle();
                }
                let place = restart_place(self.0.config.os);
                let body =
                    format!("It installs when you're away from the computer, or choose Restart to update in {place} once it's ready.");
                host.notice(&format!("Downloading CalmOS {version}"), &body, false);
            }
        }
    }

    /// False for a Mac app that can't be swapped, like a translocated or read-only copy.
    fn can_replace(&self) -> bool {
        self.0.config.os != OsName::Darwin || install::can_replace(&self.0.config.bundle())
    }

    /// A newer version is on the feed.
    fn found(&self, release: &Release) {
        let version = &release.version;
        if !self.can_replace() {
            if !std::mem::replace(&mut lock(&self.0.state).offered_move, true) {
                self.log(&format!("{version} is available"));
                self.offer_move(version);
            }
            return;
        }
        {
            let mut state = lock(&self.0.state);
            // One download at a time; a version newer still is found by the next check.
            if state.downloading || state.staged.as_ref().is_some_and(|staged| staged.version == *version && staged.file.exists()) {
                return;
            }
            state.downloading = true;
            state.run = UpdateRun::Downloading(version.clone());
        }
        self.log(&format!("{version} is available"));
        self.0.host.changed();
        let (updates, release) = (self.clone(), release.clone());
        tokio::spawn(async move {
            let (feed, wanted) = (updates.0.feed.clone(), release.clone());
            let staged = tokio::task::spawn_blocking(move || feed.stage(&wanted)).await.unwrap_or_else(|e| Err(e.to_string()));
            updates.downloaded(&release.version, staged);
        });
    }

    fn downloaded(&self, version: &str, staged: Result<PathBuf, String>) {
        let host = &self.0.host;
        let mut state = lock(&self.0.state);
        state.downloading = false;
        let asked = state.asked;
        match staged {
            Ok(file) => {
                state.staged = Some(Staged { version: version.to_owned(), file });
                state.settle();
                let by_itself = !state.failed.contains(version);
                drop(state);
                self.log(&format!("{version} is ready to install"));
                host.changed();
                host.ready(version, by_itself);
            }
            Err(why) => {
                state.settle();
                drop(state);
                self.log(&format!("error {version} did not download: {why}"));
                host.changed();
                if asked {
                    host.notice(&format!("CalmOS {version} did not download"), &why, false);
                }
            }
        }
    }

    /// macOS runs a copy opened straight from Downloads from a read-only place, so it can never
    /// replace itself. Offered once a run.
    fn offer_move(&self, version: &str) {
        let bundle = self.0.config.bundle();
        if install::in_applications(&bundle) {
            return self.log(&format!("error {version} cannot install: the Applications folder is not writable for this user"));
        }
        self.log(&format!("{version} cannot install from outside Applications; offering to move"));
        let detail = "CalmOS can only update itself from the Applications folder. Move it there now? It reopens by itself.";
        let answer = self.0.host.offer_move(&format!("CalmOS {version} is out"), detail);
        let updates = self.clone();
        tokio::spawn(async move {
            if !answer.await {
                return;
            }
            let root = updates.0.config.root.clone();
            let moved = tokio::task::spawn_blocking(move || install::copy_to_applications(&root, &bundle)).await;
            match moved.unwrap_or_else(|e| Err(e.to_string())) {
                Ok(moved) => {
                    lock(&updates.0.state).moved = Some(moved);
                    updates.0.host.quit();
                }
                Err(why) => updates.log(&format!("error move to Applications failed: {why}")),
            }
        });
    }
}
