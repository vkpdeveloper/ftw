//! The CalmOS companion: one process with the engine on its own thread and every window on this one.

#![cfg_attr(windows, windows_subsystem = "windows")]

mod bench;
mod frames;
mod joined;
mod keys;
mod link;
mod menu;
mod os;
mod popup;
mod screens;
mod shell;
#[cfg(feature = "shots")]
mod shots;
mod windows;
#[cfg(target_os = "linux")]
mod x11;

use std::path::{Path, PathBuf};
use std::sync::{Arc, OnceLock};
use std::time::Duration;

use calm_host::{HostOptions, Line, ShellEvent, Told, app_name, open_safe, profile_folder};
use calm_system::Power;
use calm_types::{Action, Host, HostEvent, Sink, Snapshot, WindowKind};
use calm_ui::{Prefs, Ui};
use rune::{App, AppHandle, AppSpec, PowerEvent, QuitReason, QuitResponse, Tx};

use crate::link::{Link, Newest};
use crate::screens::Screens;
use crate::shell::{APP_ID, NativeShell};
use crate::windows::Windows;

/// Set by the release build; a run from a checkout has none, and keeps to a profile of its own.
const VERSION: Option<&str> = option_env!("CALMOS_VERSION");
/// How long the engine gets to put everything on disk when the computer shuts down.
const LAST_WORDS: Duration = Duration::from_secs(3);

fn main() {
    bench::start();
    let args: Vec<String> = std::env::args().skip(1).collect();
    #[cfg(feature = "shots")]
    match args.first().map(String::as_str) {
        Some("--shot") => return shots::draw(&args[1..]),
        Some("--live") => return shots::live(&args[1..]),
        _ => {}
    }
    let packaged = VERSION.is_some();
    rune::set_app_id(APP_ID);
    // The one icon `build.rs` puts into the program: windows show Windows' own unless told.
    #[cfg(windows)]
    rune::set_app_icon_resource(1);
    // A profile of its own is an app of its own, so a test run stands beside the real one.
    let base = app_data();
    let profile = profile_folder(packaged, &base);
    if !rune::single_instance(&instance(packaged, &base, &profile)) {
        return;
    }
    bench::mark("instance");
    // Asking the system for its font takes a moment, so it is known by the first frame.
    std::thread::spawn(calm_ui::theme::system_font);

    let made: fn() -> Ui = || unreachable!("made by `new_with`");
    let (line, told) = calm_host::line();
    let link = Link::new(line.clone());
    let newest = Arc::new(Newest::default());
    let screens = Arc::new(Screens::new());
    let app = {
        let (link, screens) = (link.clone(), screens.clone());
        let handle: Arc<OnceLock<AppHandle<Ui>>> = Arc::default();
        let known = handle.clone();
        // The app's own window never opens: every window is one of `windows`.
        let spec = AppSpec::new("CalmOS", (1.0, 1.0), made, |_, _| rune::el());
        let app = App::new_with(spec, move || {
            let app = known.get().expect("set before the app runs").clone();
            let mut ui = Ui::new(Arc::new(before_the_engine()), Arc::new(link.clone()), {
                let app = app.clone();
                Arc::new(move |change: calm_ui::Change| windows::update(&app, change))
            });
            ui.install(Windows::new(app, link, screens));
            joined::install(&mut ui);
            ui
        });
        let _ = handle.set(app.handle());
        app.windowless().max_native_materials(windows::GLASS).args(Vec::new())
    };
    let handle = app.handle();
    let sink = sink(handle.clone(), newest);
    // Opening the keychain may wait for the person, and reading the profile for the disk.
    std::thread::spawn({
        let (link, screens) = (link.clone(), screens.clone());
        move || start_engine(handle, &link, (line, told), screens, sink, args, profile)
    });

    #[cfg(unix)]
    os::on_terminate({
        let (link, app) = (link.clone(), app.handle());
        move || {
            if !link.quit() {
                app.quit();
            }
        }
    });
    app.on_power(|_, event, _| {
        if let (Some(shell), Some(power)) = (SHELL.get(), power(event)) {
            shell.power(power);
        }
    })
    .on_displays(move |_, displays| screens.take(displays))
    .on_open_args(|ui, launch, _| {
        let args = launch.args.iter().map(|arg| arg.to_string_lossy().into_owned()).collect();
        let folder = launch.cwd.clone().unwrap_or_default();
        ui.page::<Windows>().link.tell(ShellEvent::Started { args, folder });
    })
    .on_reopen(|ui, _, _| {
        ui.page::<Windows>().link.tell(ShellEvent::Started { args: Vec::new(), folder: PathBuf::new() });
        true
    })
    .on_open_files(|ui, files, _| {
        // Linux tells the files of a command line here too, which `on_open_args` already has.
        if cfg!(target_os = "macos") {
            ui.page::<Windows>().link.tell(ShellEvent::Files(files.to_vec()));
        }
    })
    .on_quit_request_with_reason(|ui, why, _| {
        // The computer shuts down or logs out: that must not be held up, so `on_quit` does the rest.
        if why == QuitReason::SessionEnd || !ui.page::<Windows>().link.quit() { QuitResponse::Quit } else { QuitResponse::Defer }
    })
    .on_quit(|ui, _| {
        let Some(host) = ui.page::<Windows>().link.host() else { return };
        // The Mac's process ends with this. Windows may still call it off, and then CalmOS runs on.
        match rune::session_ending() {
            true if cfg!(windows) => host.save(LAST_WORDS),
            true => host.quit_within(LAST_WORDS),
            false => {}
        }
    })
    .run();
    // However the app ended, nothing is left unsaved.
    link.quit();
    if let Some(host) = link.host() {
        host.join();
    }
}

static SHELL: OnceLock<Arc<NativeShell>> = OnceLock::new();

fn start_engine(
    app: AppHandle<Ui>,
    link: &Link,
    (line, told): (Line, Told),
    screens: Arc<Screens>,
    sink: Sink,
    args: Vec<String>,
    profile: PathBuf,
) {
    let packaged = VERSION.is_some();
    let program = std::env::current_exe().unwrap_or_else(|_| "calmos".into());
    let files = resources(packaged, &program);
    // What the system is told to start: the AppImage itself, not where it is mounted. Read once, here: on Linux the
    // path of a program that an update replaced while it ran ends in " (deleted)".
    let program = std::env::var_os("APPIMAGE").map_or(program, PathBuf::from);
    let shell = Arc::new(NativeShell::new(app.clone(), link.clone(), screens, app_name(packaged), files.icon));
    let _ = SHELL.set(shell.clone());
    let home = home();
    let safe = open_safe(packaged, &profile);
    bench::mark("keychain");
    bench::walk(app.clone());
    if cfg!(target_os = "macos") {
        // The files that started CalmOS come as its event loop begins, and must be known before the first window.
        let (began, begins) = std::sync::mpsc::channel();
        app.update_if(move |_, _| {
            let _ = began.send(());
            false
        });
        let _ = begins.recv();
    }
    let host = calm_host::start(
        HostOptions {
            profile,
            packaged,
            version: VERSION.unwrap_or(env!("CARGO_PKG_VERSION")).to_owned(),
            native: files.native,
            extension: files.extension,
            downloads: Some(calm_host::downloads(&home)),
            home,
            args,
            folder: std::env::current_dir().unwrap_or_default(),
            program: vec![program.to_string_lossy().into_owned()],
            locale: rune::system_languages().into_iter().next().unwrap_or_else(|| "en".into()),
            shell,
            machine: Arc::new(calm_system::ThisMachine),
            safe,
            network: true,
        },
        sink,
        line,
        told,
    );
    link.join(host);
}

/// What the windows' state holds until the engine has read its settings. No window is open that early.
fn before_the_engine() -> Snapshot {
    let settings = calm_logic_host::settings::defaults_for(calm_system::THIS_OS, String::new());
    let none = serde_json::json!({
        "os": calm_system::THIS_OS, "desktopName": "", "keysAvailable": true, "phones": [], "candidates": [], "settings": settings,
        "nearby": { "state": "listening", "near": false },
        "unlock": {
            "unlockSupported": false, "sudoSupported": false, "unlockOn": false, "sudoOn": false, "authSupported": false,
            "authOn": false, "authStale": false, "phoneOffersUnlock": false, "phoneOffersSudo": false,
        },
        "transfers": [], "work": [], "shortcuts": {}, "barShortcuts": [], "notes": {}, "version": "", "fingerprint": "",
        "extensionConnected": false, "usagePhoneOff": false,
        "mirror": { "open": false, "live": false, "control": false, "sound": false, "soundChoice": false },
        "routes": [], "held": [], "update": { "kind": "idle", "checked": false },
        "saveTo": { "label": "", "path": "", "chosen": false, "missing": false },
        "agentServer": { "on": false, "url": "" }, "plainGlass": false, "relay": { "signingIn": false },
    });
    serde_json::from_value(none).expect("written as the contract has it")
}

/// The first state from the engine, before its first window. Nothing here waits for a phone or the network.
fn begin(ui: &mut Ui, state: Arc<Snapshot>) {
    bench::mark("state");
    let host = ui.page_mut::<Windows>().begin(&state);
    ui.snap = state;
    let kept = host.prefs().clone().into_iter().collect();
    ui.prefs = Prefs::new(
        kept,
        Arc::new(move |key, value| {
            host.act(WindowKind::Main, Action::KeepPref { key: key.into(), value: value.map(Into::into) });
        }),
    );
    ui.start(None);
    if bench::on() {
        // Answered after the same question `start` asked, whose answers are in place by then.
        ui.ask(WindowKind::Main, |reply| Action::CachedAnswers { reply }, |_, _, _| bench::content_came());
    }
}

/// Takes what the engine says to the UI thread, in its order.
fn sink(app: AppHandle<Ui>, newest: Arc<Newest>) -> Sink {
    Arc::new(move |event| match event {
        HostEvent::State(state) => {
            if newest.put(state) {
                let newest = newest.clone();
                windows::update(&app, move |ui: &mut Ui, tx: &mut Tx| {
                    let Some(state) = newest.take() else { return };
                    if ui.page::<Windows>().begun() { ui.take_state(state, tx) } else { begin(ui, state) }
                });
            }
        }
        HostEvent::Push(window, push) => windows::update(&app, move |ui, tx| ui.take_push(window, &push, tx)),
        HostEvent::Window(window, what) => app.update_if(move |ui, _| {
            windows::carry_out(ui, window, what);
            false
        }),
        HostEvent::Quit => app.quit(),
    })
}

fn power(event: PowerEvent) -> Option<Power> {
    Some(match event {
        PowerEvent::WillSleep => Power::WillSleep,
        PowerEvent::DidWake { .. } => Power::DidWake,
        PowerEvent::ScreenLocked => Power::ScreenLocked,
        PowerEvent::ScreenUnlocked => Power::ScreenUnlocked,
        PowerEvent::SessionActive => Power::SessionActive,
        PowerEvent::SessionInactive => Power::SessionInactive,
        _ => return None,
    })
}

/// The name this run is the only one of.
fn instance(packaged: bool, base: &Path, profile: &Path) -> String {
    let id = if packaged { APP_ID.to_owned() } else { format!("{APP_ID}.dev") };
    if profile == base.join(app_name(packaged)) {
        return id;
    }
    use std::hash::{DefaultHasher, Hash, Hasher};
    let mut hasher = DefaultHasher::new();
    profile.hash(&mut hasher);
    format!("{id}.p{:x}", hasher.finish())
}

fn folder(name: &str) -> Option<PathBuf> {
    std::env::var_os(name).filter(|folder| !folder.is_empty()).map(PathBuf::from)
}

fn home() -> PathBuf {
    folder(if cfg!(windows) { "USERPROFILE" } else { "HOME" }).unwrap_or_else(std::env::temp_dir)
}

/// Where the Electron app keeps its profile too.
fn app_data() -> PathBuf {
    if cfg!(windows) {
        folder("APPDATA").unwrap_or_else(|| home().join("AppData/Roaming"))
    } else if cfg!(target_os = "macos") {
        home().join("Library/Application Support")
    } else {
        folder("XDG_CONFIG_HOME").unwrap_or_else(|| home().join(".config"))
    }
}

struct Resources {
    native: PathBuf,
    extension: PathBuf,
    icon: PathBuf,
}

/// The files that come with the app: beside the program (in `Resources` on the Mac), or in the checkout.
fn resources(packaged: bool, program: &Path) -> Resources {
    if packaged {
        let folder = program.parent().unwrap_or(Path::new("."));
        let folder = if cfg!(target_os = "macos") { folder.join("../Resources") } else { folder.join("resources") };
        return Resources { native: folder.join("native"), extension: folder.join("extension"), icon: folder.join("icon.png") };
    }
    let here = Path::new(env!("CARGO_MANIFEST_DIR"));
    let desktop = here.join("../../../desktop");
    Resources { native: desktop.join("native"), extension: desktop.join("extension"), icon: here.join("resources/icon.png") }
}

#[cfg(test)]
mod tests {
    #[test]
    fn the_state_before_the_engine_is_whole() {
        let snap = super::before_the_engine();
        assert!(snap.phones.is_empty() && snap.phone.is_none());
    }
}
