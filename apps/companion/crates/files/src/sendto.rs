//! "Send to phone" from the computer's own menus: Send to on Windows, file manager menus on Linux,
//! Open With and the Dock icon on macOS, files dropped on the menu bar icon, and the browser
//! extension's right-click menu. Everything waits a little for a phone, then says when none came.
//!
//! A second CalmOS started by a menu hands its arguments to the running one through Rune's
//! `single_instance`, so there is no socket here. The words of the menus and the waiting are
//! [`calm_logic_host::sendto`]'s.

use std::ffi::OsString;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use std::{fs, io};

use calm_core::Peer;
use calm_logic::textmatch::utf16_prefix;
pub use calm_logic_host::sendto::Outgoing;
use calm_logic_host::sendto::{SEND_FLAG, SendQueue, is_web_link, kde_service_menu, nautilus_script, nemo_action, send_args};
use calm_types::Millis;
use calm_types::bridge::UsageFeature;
use serde_json::json;
use tokio::task::{AbortHandle, spawn_blocking};
use tokio::time::{Instant, sleep};

use crate::lock;
use crate::names::name_of;
use crate::transfers::Transfers;

/// What sending needs of the host.
pub trait SendToHost: Send + Sync {
    /// A connected phone and its name, one that takes files when `files` is set.
    fn phone(&self, files: bool) -> Option<(String, Peer)>;
    fn notice(&self, title: &str, body: &str);
    fn used(&self, feature: UsageFeature);
}

/// Shared: a clone is the same queue.
#[derive(Clone)]
pub struct SendTo(Arc<Inner>);

struct Inner {
    transfers: Transfers,
    host: Arc<dyn SendToHost>,
    queue: Mutex<SendQueue>,
    /// When the queue is looked at again.
    timer: Mutex<Option<AbortHandle>>,
    /// One batch of files at a time.
    sending: tokio::sync::Mutex<()>,
    began: Instant,
}

/// Whether CalmOS was started only to send something, so it opens no window.
pub fn launched_to_send(args: &[String]) -> bool {
    send_args(args).is_some()
}

impl SendTo {
    pub fn new(transfers: Transfers, host: Arc<dyn SendToHost>) -> Self {
        let (queue, timer, sending) = Default::default();
        Self(Arc::new(Inner { transfers, host, queue, timer, sending, began: Instant::now() }))
    }

    /// Handles a command line from a menu, given in folder `cwd`. True when it was one (so the caller
    /// leaves the window alone), false for an ordinary launch.
    pub fn queue_args(&self, args: &[String], cwd: &Path) -> bool {
        let Some(paths) = send_args(args) else { return false };
        self.queue_paths(paths.into_iter().map(Into::into).collect(), cwd);
        true
    }

    /// Files from a menu, Finder or the menu bar icon: files go in the queue, folders and missing paths
    /// get a notice.
    pub fn queue_paths(&self, paths: Vec<OsString>, cwd: &Path) {
        let (to, cwd) = (self.clone(), cwd.to_owned());
        tokio::spawn(async move {
            // A drive that does not answer must not hold up anything else.
            let Ok(found) = spawn_blocking(move || Found::of(&paths, &cwd)).await else { return };
            let host = &to.0.host;
            if found.folders > 0 {
                let rest = if found.files.is_empty() { "Choose the files inside instead." } else { "The files were sent without them." };
                host.notice("Folders can't be sent yet", rest);
            }
            if found.missing > 0 {
                let title = match found.missing {
                    1 => "A file was not found".into(),
                    count => format!("{count} files were not found"),
                };
                host.notice(&title, "It may have moved or be on a drive CalmOS cannot read.");
            }
            to.queue(found.files.into_iter().map(Outgoing::File));
        });
    }

    /// From the browser extension: a link that is none goes as text.
    pub fn queue_sent(&self, item: Outgoing) {
        self.queue([match item {
            Outgoing::Link(link) if is_web_link(&link) => Outgoing::Link(link.trim().into()),
            Outgoing::Link(text) => Outgoing::Text(text.trim().into()),
            item => item,
        }]);
    }

    fn queue(&self, items: impl IntoIterator<Item = Outgoing>) {
        lock(&self.0.queue).add(items, self.now());
        self.wake();
    }

    /// A phone connected or changed what it offers.
    pub fn phone_ready(&self) {
        self.turn();
    }

    fn now(&self) -> Millis {
        self.0.began.elapsed().as_millis() as Millis
    }

    /// Sees to it that the queue is looked at when it is due.
    fn wake(&self) {
        let due = lock(&self.0.queue).due();
        let next = due.map(|due| {
            let to = self.clone();
            let wait = Duration::from_millis(u64::try_from(due - self.now()).unwrap_or(0));
            let look = async move {
                sleep(wait).await;
                // Not to be ended by the look it starts.
                lock(&to.0.timer).take();
                to.turn();
            };
            tokio::spawn(look).abort_handle()
        });
        if let Some(old) = std::mem::replace(&mut *lock(&self.0.timer), next) {
            old.abort();
        }
    }

    /// Sends what can go now, and gives up on what waited too long.
    fn turn(&self) {
        let items = lock(&self.0.queue).ready(self.now());
        let left = if items.is_empty() { items } else { self.send_now(items) };
        let given_up = {
            let mut queue = lock(&self.0.queue);
            queue.put_back(left);
            queue.give_up(self.now())
        };
        if !given_up.is_empty() {
            let host = &self.0.host;
            let files = given_up.iter().any(|item| matches!(item, Outgoing::File(_)));
            if files && host.phone(false).is_some() {
                host.notice("Your phone cannot take files", "Update CalmOS on your phone, then try again.");
            } else {
                host.notice("Phone is not connected", "Nothing was sent. Open CalmOS on your phone and try again.");
            }
        }
        self.wake();
    }

    /// Starts sending; what has no phone to go to comes back.
    fn send_now(&self, items: Vec<Outgoing>) -> Vec<Outgoing> {
        let host = &self.0.host;
        let (mut left, mut files) = (Vec::new(), Vec::new());
        for item in items {
            let (t, field, value) = match &item {
                Outgoing::File(path) => {
                    files.push(path.clone());
                    continue;
                }
                Outgoing::Link(url) => ("link.open", "url", url),
                Outgoing::Text(text) => ("clip.set", "text", text),
            };
            let Some((name, peer)) = host.phone(false) else {
                left.push(item);
                continue;
            };
            host.used(UsageFeature::SendText);
            peer.send(t, json!({ field: value }));
            match &item {
                Outgoing::Link(url) => host.notice(&format!("Link sent to {name}"), &shortened(url)),
                _ => host.notice(&format!("Copied on {name}"), "Paste it on your phone."),
            }
        }
        if files.is_empty() {
            return left;
        }
        match host.phone(true) {
            Some((name, peer)) => {
                host.used(UsageFeature::SendFiles);
                let to = self.clone();
                tokio::spawn(async move { to.send_files(&name, &peer, &files).await });
            }
            None => left.splice(..0, files.into_iter().map(Outgoing::File)).for_each(drop),
        }
        left
    }

    async fn send_files(&self, phone: &str, peer: &Peer, paths: &[PathBuf]) {
        let _turn = self.0.sending.lock().await;
        let mut sent = 0;
        for path in paths {
            if self.0.transfers.send(peer, path, None, |_, _| {}).await.unwrap_or(false) {
                sent += 1;
            }
        }
        let one = match paths {
            [path] => Some(name_of(path)),
            _ => None,
        };
        let count = paths.len();
        let (title, body) = if sent == count {
            (format!("Sent {}", one.unwrap_or_else(|| format!("{count} files"))), format!("To {phone}"))
        } else if sent == 0 {
            let title = one.map_or_else(|| "Files were not sent".into(), |one| format!("{one} was not sent"));
            (title, "You can try again from CalmOS.".into())
        } else {
            (format!("Sent {sent} of {count} files"), format!("To {phone}. You can try the rest again from CalmOS."))
        };
        self.0.host.notice(&title, &body);
    }
}

fn shortened(link: &str) -> String {
    if utf16_prefix(link, 80) == link { link.into() } else { format!("{}…", utf16_prefix(link, 79)) }
}

#[derive(Default)]
struct Found {
    files: Vec<PathBuf>,
    folders: usize,
    missing: usize,
}

impl Found {
    fn of(paths: &[OsString], cwd: &Path) -> Self {
        let mut found = Self::default();
        for raw in paths {
            let path = match raw.to_str().and_then(|raw| raw.strip_prefix("file://")) {
                Some(address) => file_of(address),
                None => Some(cwd.join(raw)),
            };
            match path.and_then(|path| Some((path.metadata().ok()?, path))) {
                Some((kind, _)) if kind.is_dir() => found.folders += 1,
                Some((kind, path)) if kind.is_file() => found.files.push(path),
                _ => found.missing += 1,
            }
        }
        found
    }
}

/// The path in a `file://` address, given without that start. `None` for one on another computer.
fn file_of(address: &str) -> Option<PathBuf> {
    let path = address.strip_prefix("localhost").unwrap_or(address);
    let mut bytes = Vec::with_capacity(path.len());
    let mut rest = path.bytes();
    while let Some(byte) = rest.next() {
        if byte == b'%' {
            let digit = |byte: Option<u8>| char::from(byte?).to_digit(16);
            bytes.push((digit(rest.next())? * 16 + digit(rest.next())?) as u8);
        } else {
            bytes.push(byte);
        }
    }
    let path = String::from_utf8(bytes).ok().filter(|path| path.starts_with('/'))?;
    // file:///C:/Users is C:/Users.
    Some(PathBuf::from(if cfg!(windows) { &path[1..] } else { &path }))
}

/// Adds or removes "Send to phone" in this person's file manager menus. Safe to run on every start.
/// `program` is the command that starts CalmOS. Only an installed copy touches them, so a dev run
/// never points the installed app's menus at itself; `CALMOS_SEND_MENUS=1` allows it.
pub async fn set_send_menus(on: bool, program: &[String], packaged: bool) {
    if !packaged && std::env::var_os("CALMOS_SEND_MENUS").is_none_or(|allowed| allowed != "1") {
        return;
    }
    if cfg!(target_os = "linux") {
        let Some(data) = dirs::data_dir() else { return };
        let program = program.to_vec();
        let _ = spawn_blocking(move || linux_menus(on, &data, &program)).await;
    } else if cfg!(windows)
        && let Some(data) = dirs::config_dir()
    {
        let shortcut = data.join("Microsoft/Windows/SendTo/Phone (CalmOS).lnk");
        if let Err(error) = windows_shortcut(on, &shortcut, program).await {
            eprintln!("[sendto] Send to shortcut: {error}");
        }
    }
}

fn linux_menus(on: bool, data: &Path, program: &[String]) {
    let command: Vec<_> = program.iter().map(String::as_str).collect();
    // KDE only lists service menus that are executable.
    let menus = [
        ("nautilus/scripts/Send to phone", nautilus_script(&command), 0o755),
        ("kio/servicemenus/calmos-send-to-phone.desktop", kde_service_menu(&command), 0o755),
        ("nemo/actions/calmos-send-to-phone.nemo_action", nemo_action(&command), 0o644),
    ];
    for (path, text, mode) in menus {
        let path = data.join(path);
        let done = if on { write_menu(&path, &text, mode) } else { fs::remove_file(&path) };
        if let Err(error) = done
            && error.kind() != io::ErrorKind::NotFound
        {
            eprintln!("[sendto] {}: {error}", path.display());
        }
    }
}

fn write_menu(path: &Path, text: &str, mode: u32) -> io::Result<()> {
    if let Some(folder) = path.parent() {
        fs::create_dir_all(folder)?;
    }
    fs::write(path, text)?;
    #[cfg(unix)]
    fs::set_permissions(path, std::os::unix::fs::PermissionsExt::from_mode(mode))?;
    #[cfg(not(unix))]
    let _ = mode;
    Ok(())
}

/// The names go in as variables, so nothing in them is read as a command.
const SHORTCUT_SCRIPT: &str = "$s = (New-Object -ComObject WScript.Shell).CreateShortcut($env:CALMOS_LNK); \
     $s.TargetPath = $env:CALMOS_EXE; $s.Arguments = $env:CALMOS_ARGS; \
     $s.Description = 'Send to your phone with CalmOS'; $s.IconLocation = $env:CALMOS_EXE + ',0'; $s.Save()";

async fn windows_shortcut(on: bool, path: &Path, program: &[String]) -> io::Result<()> {
    if !on {
        return match tokio::fs::remove_file(path).await {
            Err(error) if error.kind() != io::ErrorKind::NotFound => Err(error),
            _ => Ok(()),
        };
    }
    let Some((exe, rest)) = program.split_first() else { return Ok(()) };
    if let Some(folder) = path.parent() {
        tokio::fs::create_dir_all(folder).await?;
    }
    let args: Vec<_> = rest.iter().map(|arg| format!("\"{arg}\"")).chain([SEND_FLAG.to_owned()]).collect();
    let mut shell = tokio::process::Command::new("powershell.exe");
    shell.args(["-NoProfile", "-NonInteractive", "-Command", SHORTCUT_SCRIPT]);
    shell.env("CALMOS_LNK", path).env("CALMOS_EXE", exe).env("CALMOS_ARGS", args.join(" "));
    // CREATE_NO_WINDOW: no console flashes up.
    #[cfg(windows)]
    shell.creation_flags(0x0800_0000);
    let out = shell.output().await?;
    if out.status.success() { Ok(()) } else { Err(io::Error::other(String::from_utf8_lossy(&out.stderr).trim().to_owned())) }
}

#[cfg(test)]
mod tests;
