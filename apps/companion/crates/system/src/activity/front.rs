//! Which app is in front, asked of each system its own way.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::bridge::OsName;
use serde_json::Value;

use super::FrontApp;
use crate::machine::{Cmd, Lines, Machine};
use crate::{Task, lock};

/// Where a Linux desktop says which window is in front.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Desktop {
    Hyprland,
    Sway,
    KdeWayland,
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
    /// The app behind each application serial number (ASN) seen in front. An ASN names one run of one app, so its
    /// name and pid never change: while the same app stays in front, one `lsappinfo front` is all a sample runs.
    mac_apps: Mutex<HashMap<String, FrontApp>>,
    /// Windows: one long-running PowerShell that prints the app in front every 2 s.
    windows: Mutex<Option<Task>>,
    windows_latest: Arc<Mutex<Option<FrontApp>>>,
}

impl Front {
    pub fn new(machine: Arc<dyn Machine>, os: OsName) -> Self {
        Self { machine, os, mac_apps: Mutex::default(), windows: Mutex::default(), windows_latest: Arc::default() }
    }

    pub async fn read(&self) -> Option<FrontApp> {
        match self.os {
            OsName::Darwin => self.mac().await,
            OsName::Linux => self.linux(this_desktop()).await,
            OsName::Win32 => self.windows(),
        }
    }

    pub fn stop(&self) {
        *lock(&self.windows) = None;
    }

    async fn ask(&self, argv: &[&str]) -> Option<String> {
        let done = self.machine.run(Cmd::new(argv.iter().copied(), Duration::from_secs(3))).await;
        done.ok().then_some(done.stdout)
    }

    async fn mac(&self) -> Option<FrontApp> {
        let front = self.ask(&["lsappinfo", "front"]).await?;
        let asn = front.trim();
        if asn.is_empty() {
            return None;
        }
        if let Some(app) = lock(&self.mac_apps).get(asn) {
            return Some(app.clone());
        }
        let app = parse_lsappinfo(&self.ask(&["lsappinfo", "info", "-only", "name", "-only", "pid", asn]).await?)?;
        let mut apps = lock(&self.mac_apps);
        if apps.len() >= 64 {
            apps.clear();
        }
        apps.insert(asn.to_owned(), app.clone());
        Some(app)
    }

    async fn linux(&self, desktop: Desktop) -> Option<FrontApp> {
        let json = |out: String| serde_json::from_str::<Value>(&out).ok();
        match desktop {
            Desktop::Hyprland => {
                let window = self.ask(&["hyprctl", "activewindow", "-j"]).await.and_then(json)?;
                front_app(window["class"].as_str()?, window["pid"].as_u64()?)
            }
            Desktop::Sway => focused(&self.ask(&["swaymsg", "-t", "get_tree"]).await.and_then(json)?),
            Desktop::KdeWayland => {
                let out = self.ask(&["kdotool", "getactivewindow", "getwindowclassname", "getwindowpid"]).await?;
                let mut lines = out.trim().lines();
                front_app(lines.next()?, lines.next()?.trim().parse().ok()?)
            }
            Desktop::X11 => {
                let root = self.ask(&["xprop", "-root", "_NET_ACTIVE_WINDOW"]).await?;
                let id = root.split_once("# ")?.1.split(|c: char| !c.is_ascii_alphanumeric()).next()?;
                if !id.starts_with("0x") || id == "0x0" {
                    return None;
                }
                parse_xprop(&self.ask(&["xprop", "-id", id, "WM_CLASS", "_NET_WM_PID"]).await?)
            }
            Desktop::Silent => None,
        }
    }

    fn windows(&self) -> Option<FrontApp> {
        let mut watcher = lock(&self.windows);
        if watcher.as_ref().is_none_or(|task| task.0.is_finished()) {
            let script = include_str!("../../scripts/front-windows.ps1");
            let argv = ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script];
            let (mut running, latest) = (self.machine.spawn(argv.map(String::from).into()), self.windows_latest.clone());
            *watcher = Some(Task::spawn(async move {
                let mut lines = Lines::default();
                while let Some(bytes) = running.output.recv().await {
                    if let Some(app) = lines.push(&bytes).iter().rev().find_map(|line| parse_windows(line)) {
                        *lock(&latest) = Some(app);
                    }
                }
            }));
        }
        lock(&self.windows_latest).clone()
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

/// `WM_CLASS(STRING) = "instance", "Class"` and `_NET_WM_PID(CARDINAL) = 123`
fn parse_xprop(props: &str) -> Option<FrontApp> {
    let class = props.lines().find_map(|line| line.strip_prefix("WM_CLASS(STRING) = "))?;
    front_app(class.split_once("\", \"")?.1.trim_end().strip_suffix('"')?, number_after(props, "_NET_WM_PID(CARDINAL) = ")?)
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
        machine.answers(&["xprop", "-root"], "_NET_ACTIVE_WINDOW(WINDOW): window id # 0x3a00007, 0x0\n");
        machine.answers(&["xprop", "-id", "0x3a00007"], "WM_CLASS(STRING) = \"navigator\", \"Firefox\"\n_NET_WM_PID(CARDINAL) = 512\n");
        let front = Front::new(machine.clone(), OsName::Linux);
        assert_eq!(front.linux(Desktop::Hyprland).await, app("zed", 41));
        assert_eq!(front.linux(Desktop::Sway).await, app("Steam", 7));
        assert_eq!(front.linux(Desktop::KdeWayland).await, app("org.kde.dolphin", 99));
        assert_eq!(front.linux(Desktop::X11).await, app("Firefox", 512));
        machine.answers(&["xprop", "-root"], "_NET_ACTIVE_WINDOW(WINDOW): window id # 0x0\n");
        assert_eq!(front.linux(Desktop::X11).await, None);
        assert_eq!(front.linux(Desktop::Silent).await, None);
    }

    #[tokio::test]
    async fn windows_keeps_one_watcher_and_starts_it_again_when_it_ends() {
        let machine = Arc::new(FakeMachine::default());
        let front = Front::new(machine.clone(), OsName::Win32);
        let settle = async || {
            for _ in 0..4 {
                tokio::task::yield_now().await;
            }
        };
        assert_eq!(front.read().await, None);
        lock(&machine.spawned)[0].say("12|Notepad\r\n34|Visual Studio Code\r");
        settle().await;
        assert_eq!(front.read().await, app("Visual Studio Code", 34));
        assert_eq!(lock(&machine.spawned).len(), 1);
        lock(&machine.spawned)[0].print = None;
        settle().await;
        assert_eq!(front.read().await, app("Visual Studio Code", 34));
        assert_eq!(lock(&machine.spawned).len(), 2);
    }

    #[test]
    fn the_desktop_is_told_by_its_environment() {
        let pick = |vars: &[(&str, &str)]| desktop(|name| vars.iter().find(|(n, _)| *n == name).map(|(_, v)| (*v).to_owned()));
        let wayland = ("XDG_SESSION_TYPE", "wayland");
        assert_eq!(pick(&[wayland, ("HYPRLAND_INSTANCE_SIGNATURE", "x"), ("DISPLAY", ":0")]), Desktop::Hyprland);
        assert_eq!(pick(&[wayland, ("SWAYSOCK", "/run/sway")]), Desktop::Sway);
        assert_eq!(pick(&[wayland, ("XDG_CURRENT_DESKTOP", "KDE"), ("DISPLAY", ":0")]), Desktop::KdeWayland);
        assert_eq!(pick(&[("XDG_CURRENT_DESKTOP", "KDE"), ("DISPLAY", ":0")]), Desktop::X11);
        assert_eq!(pick(&[wayland, ("XDG_CURRENT_DESKTOP", "GNOME")]), Desktop::Silent);
    }
}
