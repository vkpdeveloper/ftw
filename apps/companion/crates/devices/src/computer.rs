//! This computer as the phone's microphone and headset use it: its sound tools, the helpers built
//! from `native/calmos_mic`, and what the rest of the app does for them.

use std::ffi::OsStr;
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::time::Duration;

use calm_types::bridge::{OsName, Outcome};
use tokio::io::{AsyncRead, AsyncReadExt};
use tokio::process::Command;
use tokio::sync::watch;
use tokio::time::timeout;

use crate::phone::Boxed;

/// Where macOS keeps audio drivers.
pub const MAC_HAL_DIR: &str = "/Library/Audio/Plug-Ins/HAL";

const TOOL_TIMEOUT: Duration = Duration::from_secs(5);

/// The `native` folder: packaged beside the app, or the source one with its `make mac` output.
#[derive(Clone, Debug)]
pub enum Native {
    Packaged(PathBuf),
    Source(PathBuf),
}

/// The Mac's privacy setting for recording. macOS counts reading the CalmOS Phone driver's hidden
/// tap as recording, like any input, and hands an app without Microphone access silence instead of
/// an error.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MacRecordAccess {
    NotDetermined,
    Granted,
    Denied,
    Restricted,
    Unknown,
}

/// What the microphone and the headset need of the rest of the app.
pub trait SoundHost: Send + Sync {
    /// Something the windows and the tray show changed.
    fn changed(&self);
    fn notice(&self, title: &str, body: &str);
    /// Mac: runs a script behind the administrator prompt.
    fn as_admin(&self, args: Vec<String>) -> Boxed<Outcome>;
    /// Mac: the Microphone setting for CalmOS.
    fn record_access(&self) -> MacRecordAccess;
    /// Mac: asks for it the first time. `true` when allowed.
    fn ask_record_access(&self) -> Boxed<bool>;
    fn open_url(&self, url: &str);
}

/// Which system this is and where its parts are, so the Mac's rules can be tested anywhere.
#[derive(Clone, Debug)]
pub struct Computer {
    pub os: OsName,
    native: Native,
    hal: PathBuf,
    /// Shell scripts that stand in for the system's tools.
    #[cfg(test)]
    pub(crate) fakes: Option<PathBuf>,
}

impl Computer {
    pub fn new(os: OsName, native: Native) -> Self {
        Self {
            os,
            native,
            hal: PathBuf::from(MAC_HAL_DIR),
            #[cfg(test)]
            fakes: None,
        }
    }

    #[cfg(test)]
    pub(crate) fn fake(os: OsName, root: &Path) -> Self {
        Self { os, native: Native::Packaged(root.join("native")), hal: root.join("hal"), fakes: Some(root.join("tools")) }
    }

    /// A part of `native/calmos_mic`.
    pub(crate) fn mic_part(&self, name: &str) -> PathBuf {
        match &self.native {
            Native::Packaged(dir) => dir.join("calmos_mic").join(name),
            Native::Source(dir) if name.ends_with(".sh") => dir.join("calmos_mic").join(name),
            Native::Source(dir) => dir.join("calmos_mic/build/mac").join(name),
        }
    }

    pub(crate) fn driver_installed(&self, driver: &str) -> bool {
        self.hal.join(driver).exists()
    }

    /// `program` ready to run, killed when it is dropped.
    pub(crate) fn command(&self, program: impl AsRef<OsStr>) -> Command {
        #[cfg(test)]
        if let Some(fakes) = &self.fakes {
            let mut command = Command::new("/bin/sh");
            command.arg(fakes.join(Path::new(program.as_ref()).file_name().unwrap_or_default())).kill_on_drop(true);
            return command;
        }
        let mut command = Command::new(program);
        command.kill_on_drop(true);
        command
    }

    /// Runs a tool to its end: what it printed, or why it failed.
    pub(crate) async fn run(&self, tool: &str, args: &[&str]) -> Result<String, String> {
        let failed = || format!("Command failed: {tool} {}", args.join(" "));
        let output = self.command(tool).args(args).stdin(Stdio::null()).output();
        let output = timeout(TOOL_TIMEOUT, output).await.map_err(|_| failed())?.map_err(|e| format!("{tool}: {e}"))?;
        if output.status.success() {
            return Ok(String::from_utf8_lossy(&output.stdout).trim().to_owned());
        }
        let said = String::from_utf8_lossy(&output.stderr).trim().to_owned();
        Err(if said.is_empty() { failed() } else { said })
    }

    /// Mac: installs one of the audio drivers behind the administrator prompt.
    pub(crate) async fn install_driver(&self, host: &dyn SoundHost, driver: &str, none: &str) -> Outcome {
        let refused = |message: &str| Outcome { ok: false, message: message.to_owned() };
        if self.os != OsName::Darwin {
            return refused("Only a Mac needs this");
        }
        let (script, driver) = (self.mic_part("install-mac.sh"), self.mic_part(driver));
        if !script.exists() || !driver.exists() {
            return refused(none);
        }
        let outcome = host.as_admin(vec![script.display().to_string(), driver.display().to_string()]).await;
        host.changed();
        outcome
    }

    /// Mac: removes `driver`, or the one the script removes by itself.
    pub(crate) async fn uninstall_driver(&self, host: &dyn SoundHost, driver: Option<&str>) -> Outcome {
        if self.os != OsName::Darwin {
            return Outcome { ok: false, message: "Only a Mac needs this".to_owned() };
        }
        let script = self.mic_part("uninstall-mac.sh").display().to_string();
        let outcome = host.as_admin([script].into_iter().chain(driver.map(str::to_owned)).collect()).await;
        host.changed();
        outcome
    }

    /// Linux: unloads the sound modules `pick` finds in the list of the loaded ones.
    pub(crate) async fn unload_modules(&self, pick: impl Fn(&str) -> Vec<u32>) {
        let list = self.run("pactl", &["list", "short", "modules"]).await.unwrap_or_default();
        for index in pick(&list) {
            let _ = self.run("pactl", &["unload-module", &index.to_string()]).await;
        }
    }

    pub(crate) fn has(&self, tool: &str) -> bool {
        #[cfg(test)]
        if let Some(fakes) = &self.fakes {
            return fakes.join(tool).exists();
        }
        std::env::var_os("PATH").is_some_and(|path| std::env::split_paths(&path).any(|dir| runs(&dir.join(tool))))
    }
}

#[cfg(unix)]
fn runs(path: &Path) -> bool {
    use std::os::unix::fs::PermissionsExt;
    path.metadata().is_ok_and(|meta| meta.is_file() && meta.permissions().mode() & 0o111 != 0)
}

#[cfg(not(unix))]
fn runs(path: &Path) -> bool {
    path.is_file() || path.with_extension("exe").is_file()
}

/// The last `keep` bytes or so of what a helper prints, as it prints. Closed once it stops.
pub(crate) fn printed(mut from: impl AsyncRead + Unpin + Send + 'static, keep: usize) -> watch::Receiver<String> {
    let (tx, rx) = watch::channel(String::new());
    tokio::spawn(async move {
        let mut buf = [0; 1024];
        while let Ok(n @ 1..) = from.read(&mut buf).await {
            tx.send_modify(|text| {
                text.push_str(&String::from_utf8_lossy(&buf[..n]));
                let cut = text.ceil_char_boundary(text.len().saturating_sub(keep));
                text.drain(..cut);
            });
        }
    });
    rx
}

/// Waits a moment for a helper that has ended to be read to the end, then its last line.
pub(crate) async fn last_line(printed: &mut watch::Receiver<String>) -> Option<String> {
    let _ = timeout(Duration::from_millis(200), printed.wait_for(|_| false)).await;
    let text = printed.borrow().replace("ready", "");
    text.trim().lines().next_back().filter(|line| !line.is_empty()).map(str::to_owned)
}

/// The numbers `pactl list short` puts first on the lines `keep` picks by their columns.
pub(crate) fn short_indexes(list: &str, keep: impl Fn(&[&str]) -> bool) -> Vec<u32> {
    let row = |line: &str| {
        let cols: Vec<&str> = line.split('\t').collect();
        cols[0].trim().parse().ok().filter(|_| keep(&cols))
    };
    list.lines().filter_map(row).collect()
}
