//! Starting at login, and what to tell the person about their desktop.

use std::io;
use std::path::Path;
use std::time::Duration;

use crate::machine::{Cmd, Machine};

#[cfg(target_os = "macos")]
#[path = "system/mac.rs"]
mod os;
#[cfg(windows)]
#[path = "system/windows.rs"]
mod os;
#[cfg(not(any(target_os = "macos", windows)))]
#[path = "system/linux.rs"]
mod os;

/// Starts CalmOS, at `app`, without a window when the person signs in; or stops doing so.
pub async fn set_start_at_login(machine: &dyn Machine, on: bool, app: &Path) -> io::Result<()> {
    os::set_start_at_login(machine, on, app).await
}

fn desktop() -> String {
    std::env::var("XDG_CURRENT_DESKTOP").unwrap_or_default().to_lowercase()
}

pub fn is_wayland() -> bool {
    cfg!(target_os = "linux") && std::env::var("XDG_SESSION_TYPE").is_ok_and(|v| v == "wayland")
}

/// GNOME shows no tray icons without an extension. A note for Settings, or `None` when the tray is fine.
pub async fn tray_note(machine: &dyn Machine) -> Option<&'static str> {
    if !cfg!(target_os = "linux") || !desktop().contains("gnome") {
        return None;
    }
    let done = machine.run(Cmd::new(["gnome-extensions", "list", "--enabled"], Duration::from_secs(3))).await;
    let shown = done.ok() && done.stdout.to_lowercase().contains("appindicator");
    (!shown).then_some("GNOME hides tray icons. Turn on the AppIndicator extension to see CalmOS in the top bar.")
}

/// Wayland asks the person to confirm global shortcuts once; Settings says so.
pub fn shortcut_note() -> Option<&'static str> {
    is_wayland().then_some("Your desktop asks you to confirm each shortcut once. If nothing happened, check its keyboard settings.")
}
