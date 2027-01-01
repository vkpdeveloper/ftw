//! Which app is in front, asked of each system its own way.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::bridge::OsName;
use serde_json::Value;

use super::FrontApp;
use crate::lock;
use crate::machine::{AppRun, Cmd, Machine};

/// How long a program or the X server may take to answer. PowerShell alone can need seconds to start.
const ASK: Duration = Duration::from_secs(3);
const ASK_POWERSHELL: Duration = Duration::from_secs(15);

/// Where a Linux desktop says which window is in front.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Desktop {
    Hyprland,
    Sway,
    KdeWayland,
    /// GNOME on Wayland too: XWayland names the app of its own windows, and none while another window is in front.
    X11,
    /// A Wayland desktop that does not tell.
    Silent,
}

fn desktop(env: impl Fn(&str) -> Option<String>) -> Desktop {
    let set = |name| env(name).is_some_and(|v| !v.is_empty());
    let kde = env("XDG_CURRENT_DESKTOP").is_some_and(|v| v.to_lowercase().contains("kde"));
    let wayland = env("XDG_SESSION_TYPE").is_some_and(|v| v == "wayland");
    if set("HYPRLAND_INSTANCE_SIGNATURE") {
        Desktop::Hyprland
    } else if set("SWAYSOCK") {
        Desktop::Sway
    } else if wayland && kde {
        Desktop::KdeWayland
    } else if set("DISPLAY") {
        Desktop::X11
    } else {
        Desktop::Silent
    }
}

fn this_desktop() -> Desktop {
    desktop(|name| std::env::var(name).ok())
}

/// Why tracking or blocking may not work here, in plain words, or `None`.
pub fn note(os: OsName) -> Option<&'static str> {
    if os != OsName::Linux || !crate::system::is_wayland() {
        return None;
    }
    match this_desktop() {
        Desktop::KdeWayland => Some("On KDE Wayland, computer time and app blocking need kdotool installed."),
        // Through XWayland only some windows show.
        Desktop::X11 | Desktop::Silent => {
            Some("This desktop does not tell apps which window is in front, so computer time and app blocking are off here.")
        }
        Desktop::Hyprland | Desktop::Sway => None,
    }
}

pub(super) struct Front {
    machine: Arc<dyn Machine>,
    os: OsName,
    /// macOS and Windows: what each run of an app seen in front is called, which never changes. The system says which
    /// one is in front without a program; its name is asked of the same program as ever, once, because days are kept
    /// under that name and one made another way could split an app's time in two.
    named: Mutex<HashMap<AppRun, FrontApp>>,
    windows_latest: Mutex<Option<FrontApp>>,
}

impl Front {
    pub fn new(machine: Arc<dyn Machine>, os: OsName) -> Self {
        Self { machine, os, named: Mutex::default(), windows_latest: Mutex::default() }
    }

    pub async fn read(&self) -> Option<FrontApp> {
        match self.os {
            OsName::Darwin => self.name(self.machine.front_run()?).await,
            OsName::Linux => self.linux(this_desktop()).await,
            OsName::Win32 => self.windows().await,
        }
    }

    async fn ask(&self, argv: &[&str], timeout: Duration) -> Option<String> {
        let done = self.machine.run(Cmd::new(argv.iter().copied(), timeout)).await;
        done.ok().then_some(done.stdout)
    }

    async fn name(&self, run: AppRun) -> Option<FrontApp> {
        if let Some(app) = lock(&self.named).get(&run) {
            return Some(app.clone());
        }
        let app = if self.os == OsName::Darwin { self.ask_mac().await? } else { self.ask_windows(run.pid).await? };
        // On a Mac another app may have come to the front meanwhile, and is the one named.
        if app.pid == run.pid {
            let mut named = lock(&self.named);
            if named.len() >= 64 {
                named.clear();
            }
            named.insert(run, app.clone());
        }
        Some(app)
    }

    async fn ask_mac(&self) -> Option<FrontApp> {
        let front = self.ask(&["lsappinfo", "front"], ASK).await?;
        let asn = front.trim();
        if asn.is_empty() {
            return None;
        }
        parse_lsappinfo(&self.ask(&["lsappinfo", "info", "-only", "name", "-only", "pid", asn], ASK).await?)
    }

    async fn ask_windows(&self, pid: u32) -> Option<FrontApp> {
        let script = format!("$p = {pid}\n{}", include_str!("../../scripts/front-windows.ps1"));
        let argv = ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", &script];
        self.ask(&argv, ASK_POWERSHELL).await?.lines().find_map(parse_windows)
    }

    async fn windows(&self) -> Option<FrontApp> {
        if let Some(run) = self.machine.front_run()
            && let Some(app) = self.name(run).await
        {
            *lock(&self.windows_latest) = Some(app);
        }
        // Between two windows none is in front: the time goes to the app that was.
        lock(&self.windows_latest).clone()
    }

    async fn linux(&self, desktop: Desktop) -> Option<FrontApp> {
        let json = |out: String| serde_json::from_str::<Value>(&out).ok();
        match desktop {
            Desktop::Hyprland => {
                let window = self.ask(&["hyprctl", "activewindow", "-j"], ASK).await.and_then(json)?;
                front_app(window["class"].as_str()?, window["pid"].as_u64()?)
            }
            Desktop::Sway => focused(&self.ask(&["swaymsg", "-t", "get_tree"], ASK).await.and_then(json)?),
            Desktop::KdeWayland => {
                let out = self.ask(&["kdotool", "getactivewindow", "getwindowclassname", "getwindowpid"], ASK).await?;
                let mut lines = out.trim().lines();
                front_app(lines.next()?, lines.next()?.trim().parse().ok()?)
            }
            Desktop::X11 => tokio::time::timeout(ASK, self.machine.front_window()).await.ok()?,
            Desktop::Silent => None,
        }
    }
}

fn front_app(name: &str, pid: u64) -> Option<FrontApp> {
    let pid = u32::try_from(pid).ok().filter(|pid| *pid > 0)?;
    (!name.is_empty()).then(|| FrontApp { name: name.to_owned(), pid })
}

fn between<'a>(text: &'a str, start: &str, end: &str) -> Option<&'a str> {
    text.split_once(start)?.1.split_once(end).map(|(found, _)| found).filter(|found| !found.is_empty())
}

fn number_after(text: &str, label: &str) -> Option<u64> {
    let digits = text.split_once(label)?.1;
    digits[..digits.find(|c: char| !c.is_ascii_digit()).unwrap_or(digits.len())].parse().ok()
}

/// The name and pid in `lsappinfo info -only name -only pid` output, in either of the forms it prints.
fn parse_lsappinfo(info: &str) -> Option<FrontApp> {
    let named = |line: &str| line.strip_prefix('"').and_then(|rest| rest.split_once("\" ASN")).map(|(name, _)| name.to_owned());
    let name = info.lines().find_map(named).or_else(|| between(info, "\"LSDisplayName\"=\"", "\"").map(str::to_owned))?;
    front_app(&name, number_after(info, "pid = ").or_else(|| number_after(info, "\"pid\"="))?)
}

/// The focused window in sway's tree.
fn focused(node: &Value) -> Option<FrontApp> {
    if let (true, Some(pid @ 1..)) = (node["focused"] == true, node["pid"].as_u64()) {
        let name = node["app_id"].as_str().or_else(|| node["window_properties"]["class"].as_str());
        return front_app(name.unwrap_or("Unknown"), pid);
    }
    let inside = |key: &str| node[key].as_array().into_iter().flatten();
    inside("nodes").chain(inside("floating_nodes")).find_map(focused)
}

/// `123|Name`
fn parse_windows(line: &str) -> Option<FrontApp> {
    let (pid, name) = line.trim().split_once('|')?;
    front_app(name.trim(), pid.parse().ok()?)
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use crate::fakes::FakeMachine;

    fn app(name: &str, pid: u32) -> Option<FrontApp> {
        Some(FrontApp { name: name.into(), pid })
    }

    #[test]
    fn the_app_in_front_is_read_from_lsappinfo() {
        let info = "\"Safari\" ASN:0x0-0x1d01d:\n    pid = 6131 type=\"Foreground\" flavor=3 Version=\"18.4\"\n";
        assert_eq!(parse_lsappinfo(info), app("Safari", 6131));
        // The -only form some versions print.
        assert_eq!(parse_lsappinfo("\"LSDisplayName\"=\"Terminal\"\n\"pid\"=414\n"), app("Terminal", 414));
        assert_eq!(parse_lsappinfo(""), None);
    }

    #[tokio::test]
    async fn each_linux_desktop_is_asked_its_own_way() {
        let machine = Arc::new(FakeMachine::default());
        machine.answers(&["hyprctl"], r#"{"class":"zed","pid":41}"#);
        let tree = json!({ "focused": false, "nodes": [{ "nodes": [], "floating_nodes": [
            { "focused": true, "app_id": null, "pid": 7, "window_properties": { "class": "Steam" } },
        ] }] });
        machine.answers(&["swaymsg"], &tree.to_string());
        machine.answers(&["kdotool"], "org.kde.dolphin\n99\n");
        *lock(&machine.front_window) = app("Firefox", 512);
        let front = Front::new(machine.clone(), OsName::Linux);
        assert_eq!(front.linux(Desktop::Hyprland).await, app("zed", 41));
        assert_eq!(front.linux(Desktop::Sway).await, app("Steam", 7));
        assert_eq!(front.linux(Desktop::KdeWayland).await, app("org.kde.dolphin", 99));
        assert_eq!(front.linux(Desktop::X11).await, app("Firefox", 512));
        assert_eq!(front.linux(Desktop::Silent).await, None);
        assert_eq!(machine.ran().len(), 3);
    }

    #[tokio::test(start_paused = true)]
    async fn an_x_server_that_hangs_counts_as_no_app_in_front() {
        let machine = Arc::new(FakeMachine::default());
        let front = Front::new(machine.clone(), OsName::Linux);
        *lock(&machine.front_window) = app("Firefox", 512);
        *lock(&machine.takes) = ASK * 2;
        assert_eq!(front.linux(Desktop::X11).await, None);
        *lock(&machine.takes) = Duration::ZERO;
        assert_eq!(front.linux(Desktop::X11).await, app("Firefox", 512));
    }

    #[tokio::test]
    async fn a_mac_app_is_asked_its_name_once_a_run() {
        let machine = Arc::new(FakeMachine::default());
        let front = Front::new(machine.clone(), OsName::Darwin);
        let in_front = |pid, started| *lock(&machine.front_run) = Some(AppRun { pid, started });
        let named = |name: &str, pid: u32| {
            machine.answers(&["lsappinfo", "front"], "ASN:0x0-0x1d01d:\n");
            machine.answers(&["lsappinfo", "info"], &format!("\"{name}\" ASN:0x0-0x1d01d:\n    pid = {pid} type=\"Foreground\"\n"));
        };
        assert_eq!(front.read().await, None);
        assert!(machine.ran().is_empty());

        in_front(41, 1);
        named("Safari", 41);
        assert_eq!(front.read().await, app("Safari", 41));
        assert_eq!(front.read().await, app("Safari", 41));
        assert_eq!(machine.ran().len(), 2);

        // Mail came to the front while its name was asked: that name is not kept for the app before it.
        in_front(52, 1);
        named("Mail", 63);
        assert_eq!(front.read().await, app("Mail", 63));
        named("Notes", 52);
        assert_eq!(front.read().await, app("Notes", 52));

        // Safari quit, and its pid went to another app.
        in_front(41, 2);
        named("Maps", 41);
        assert_eq!(front.read().await, app("Maps", 41));
    }

    #[tokio::test]
    async fn a_windows_app_is_asked_its_name_once_a_run_and_keeps_the_time_between_windows() {
        let machine = Arc::new(FakeMachine::default());
        let front = Front::new(machine.clone(), OsName::Win32);
        assert_eq!(front.read().await, None);
        *lock(&machine.front_run) = Some(AppRun { pid: 34, started: 1 });
        machine.answers(&["powershell.exe"], "34|Visual Studio Code\r\n");
        assert_eq!(front.read().await, app("Visual Studio Code", 34));
        assert_eq!(front.read().await, app("Visual Studio Code", 34));
        *lock(&machine.front_run) = None;
        assert_eq!(front.read().await, app("Visual Studio Code", 34));
        assert_eq!(machine.ran().len(), 1);
    }

    #[cfg(target_os = "macos")]
    #[tokio::test]
    async fn this_mac_says_the_same_app_is_in_front_as_lsappinfo() {
        let front = Front::new(Arc::new(crate::ThisMachine), OsName::Darwin);
        // Without anyone signed in there is none.
        if let (Some(run), Some(app)) = (crate::ThisMachine.front_run(), front.ask_mac().await) {
            assert_eq!(run.pid, app.pid);
        }
    }

    /// This test has no description of its own, so it goes by the name of its process.
    #[cfg(windows)]
    #[tokio::test]
    async fn this_windows_names_a_process() {
        let front = Front::new(Arc::new(crate::ThisMachine), OsName::Win32);
        let program = std::env::current_exe().unwrap();
        let pid = std::process::id();
        assert_eq!(front.ask_windows(pid).await, app(program.file_stem().unwrap().to_str().unwrap(), pid));
    }

    #[test]
    fn the_desktop_is_told_by_its_environment() {
        let pick = |vars: &[(&str, &str)]| desktop(|name| vars.iter().find(|(n, _)| *n == name).map(|(_, v)| (*v).to_owned()));
        let wayland = ("XDG_SESSION_TYPE", "wayland");
        assert_eq!(pick(&[wayland, ("HYPRLAND_INSTANCE_SIGNATURE", "x"), ("DISPLAY", ":0")]), Desktop::Hyprland);
        assert_eq!(pick(&[wayland, ("SWAYSOCK", "/run/sway")]), Desktop::Sway);
        assert_eq!(pick(&[wayland, ("XDG_CURRENT_DESKTOP", "KDE"), ("DISPLAY", ":0")]), Desktop::KdeWayland);
        assert_eq!(pick(&[("XDG_CURRENT_DESKTOP", "KDE"), ("DISPLAY", ":0")]), Desktop::X11);
        assert_eq!(pick(&[wayland, ("XDG_CURRENT_DESKTOP", "ubuntu:GNOME"), ("DISPLAY", ":0")]), Desktop::X11);
        assert_eq!(pick(&[wayland, ("XDG_CURRENT_DESKTOP", "GNOME")]), Desktop::Silent);
    }
}
