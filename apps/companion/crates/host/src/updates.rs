//! What an update leaves to say, and the diagnostics someone can send.

use std::time::Duration;

use calm_logic_host::appmenu::{Machine, diagnostics_text};
use calm_logic_host::notices::Notice;
use calm_logic_host::updates::was_updated;
use serde_json::{Value, json};

use crate::engine::{Engine, Here};
use crate::notices::Click;

const VERSION_FILE: &str = "version.json";
/// After an update CalmOS waits for someone to be there before it says so.
const WELCOME_FIRST: Duration = Duration::from_secs(5);
const WELCOME_AGAIN: Duration = Duration::from_secs(30);
const SOMEONE_HERE_S: u64 = 60;

/// The system's version, as people know it.
fn os_version() -> String {
    #[cfg(target_os = "linux")]
    let version = std::fs::read_to_string("/proc/sys/kernel/osrelease").ok();
    #[cfg(target_os = "macos")]
    let version = std::process::Command::new("/usr/bin/sw_vers")
        .arg("-productVersion")
        .output()
        .ok()
        .and_then(|out| String::from_utf8(out.stdout).ok());
    #[cfg(windows)]
    let version = calm_devices::updates::system_version(calm_types::bridge::OsName::Win32);
    version.map(|version| version.trim().to_owned()).unwrap_or_default()
}

/// The processor, as the Electron app named it.
pub(crate) fn arch() -> &'static str {
    match std::env::consts::ARCH {
        "x86_64" => "x64",
        "aarch64" => "arm64",
        other => other,
    }
}

impl Engine {
    fn notes_url(&self) -> String {
        self.parts().update_config.release_notes_url(&self.about.version)
    }

    pub fn whats_new(&self) {
        self.shell.open_url(&self.notes_url());
    }

    pub fn copy_diagnostics(self: &Here) {
        let engine = self.clone();
        self.spawn(async move {
            // It may run a tool of the system.
            let os_version = tokio::task::spawn_blocking(os_version).await.unwrap_or_default();
            let parts = engine.parts();
            let update = parts.updates.off().map_or_else(|| parts.updates.item().label, str::to_owned);
            let keychain = parts.unlock.keychain_status();
            let machine = Machine { os_version: &os_version, arch: arch(), keychain, update: &update };
            let text = diagnostics_text(&engine.newest(), machine);
            engine.write_clipboard(&text);
            engine.say("Diagnostics copied", "Paste them into your message to us.");
        });
    }

    /// One notice with the release notes after an update, once someone is there to read it.
    pub async fn welcome_update(self: Here) {
        let current = &self.about.version;
        let seen = self.store.read::<Value>(VERSION_FILE).and_then(|file| Some(file.get("version")?.as_str()?.to_owned()));
        if seen.as_deref() == Some(current) {
            return;
        }
        if was_updated(seen.as_deref(), current) {
            tokio::time::sleep(WELCOME_FIRST).await;
            while self.shell.idle_seconds() > SOMEONE_HERE_S || self.shell.screen_locked() || self.quiet_here() {
                tokio::time::sleep(WELCOME_AGAIN).await;
            }
            self.write(VERSION_FILE, &json!({ "version": current }));
            return self.news(Notice::new(format!("Updated to {current}"), "See what's new"), Some(Click::Url(self.notes_url())));
        }
        self.write(VERSION_FILE, &json!({ "version": current }));
    }
}
