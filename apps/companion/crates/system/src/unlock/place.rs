//! Where Unlock with phone finds its parts on this computer: the native helpers, the socket pam_calmos dials, and what
//! install-mac-auth.sh and the CalmOSAuth plugin leave for it to read.

use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};

use calm_types::bridge::OsName;

use super::password::plugin_point;
use super::rules::{Health, Last, parse_last};

/// The helpers and scripts of apps/desktop/native/pam_calmos.
#[derive(Clone, Debug)]
pub struct Native {
    scripts: PathBuf,
    built: PathBuf,
}

impl Native {
    /// The installed app: everything is in its `native` resources folder.
    pub fn packaged(native: impl Into<PathBuf>) -> Self {
        let native = native.into();
        Self { scripts: native.clone(), built: native }
    }

    /// A dev run: the source folder (`pam_calmos`) and what its `make` built.
    pub fn source(pam_calmos: impl Into<PathBuf>, os: OsName) -> Self {
        let scripts = pam_calmos.into();
        Self { built: scripts.join("build").join(if os == OsName::Darwin { "mac" } else { "linux" }), scripts }
    }

    /// The full path of one of them, if this build has it.
    pub(super) fn find(&self, name: &str) -> Option<String> {
        let path = if name.ends_with(".sh") { &self.scripts } else { &self.built }.join(name);
        path.exists().then(|| path.to_string_lossy().into_owned())
    }
}

/// What the installer and the plugin wrote. Each file counts only when root wrote it and nobody else can.
#[derive(Clone, Debug)]
pub struct AuthFiles {
    /// install-mac-auth.sh's own state: version, rights, and the plugin's last prompt.
    pub state: PathBuf,
    pub plugin: PathBuf,
    /// The folder of the plugin's public key, `auth.pub`. Its private half is readable by root only.
    pub key_dir: PathBuf,
    /// Root's user id; only tests have another.
    pub owner: u32,
}

impl Default for AuthFiles {
    fn default() -> Self {
        Self {
            state: "/Library/Application Support/CalmOS/auth".into(),
            plugin: "/Library/Security/SecurityAgentPlugins/CalmOSAuth.bundle".into(),
            key_dir: "/etc/calmos".into(),
            owner: 0,
        }
    }
}

impl AuthFiles {
    #[cfg(unix)]
    fn owned(&self, path: &Path) -> bool {
        use std::os::unix::fs::MetadataExt;
        fs::symlink_metadata(path).is_ok_and(|meta| meta.uid() == self.owner && meta.mode() & 0o022 == 0)
    }

    /// There is no plugin outside macOS.
    #[cfg(not(unix))]
    fn owned(&self, _: &Path) -> bool {
        false
    }

    fn read(&self, name: &str) -> Option<String> {
        let path = self.state.join(name);
        self.owned(&path).then(|| fs::read(path).ok())?.map(|bytes| String::from_utf8_lossy(&bytes[..bytes.len().min(65_536)]).into_owned())
    }

    /// The plugin's public key; `None` when it is missing or not that.
    pub(super) fn plugin_key(&self) -> Option<String> {
        let path = self.key_dir.join("auth.pub");
        let whole = self.owned(&self.key_dir) && self.owned(&path) && fs::symlink_metadata(&path).ok()?.is_file();
        let text = whole.then(|| fs::read_to_string(path).ok())??.trim().to_owned();
        plugin_point(&text).map(|_| text)
    }

    pub(super) fn version(&self) -> u32 {
        let text = self.read("version").unwrap_or_default();
        let text = text.trim_start();
        text[..text.bytes().take_while(u8::is_ascii_digit).count()].parse().unwrap_or(0)
    }

    pub(super) fn stopped(&self) -> bool {
        self.owned(&self.state.join("stopped"))
    }

    pub(super) fn health(&self, wrapped: Option<bool>) -> Health {
        Health {
            plugin: self.owned(&self.plugin),
            key: self.plugin_key().is_some(),
            version: self.version(),
            wrapped,
            stopped: self.stopped(),
        }
    }

    pub(super) fn last(&self) -> Option<Last> {
        parse_last(&self.read("last")?)
    }

    /// The rights whose phone rule ends in CalmOSAuth:done (installer 3 and later).
    pub(super) fn recorded(&self) -> HashSet<String> {
        self.read("recorded").unwrap_or_default().lines().filter(|line| !line.is_empty()).map(str::to_owned).collect()
    }
}

/// This computer, as Unlock with phone needs to know it.
#[derive(Clone, Debug)]
pub struct Place {
    pub os: OsName,
    /// Who is signed in.
    pub user: String,
    /// The socket pam_calmos and CalmOSAuth dial: fixed, so the module needs no setting (pam_calmos.c socket_path).
    pub socket: PathBuf,
    pub native: Native,
    pub auth: AuthFiles,
}

impl Place {
    pub fn this(native: Native) -> Self {
        let (user, uid) = who();
        let socket = if crate::THIS_OS == OsName::Darwin {
            std::env::home_dir().unwrap_or_default().join("Library/Application Support/CalmOS/calmos-pam.sock")
        } else {
            PathBuf::from(format!("/run/user/{uid}/calmos-pam.sock"))
        };
        Self { os: crate::THIS_OS, user, socket, native, auth: AuthFiles::default() }
    }
}

/// The name and id of the person this app runs as, as the system has them, not as the environment says.
#[cfg(unix)]
fn who() -> (String, u32) {
    let mut entry = std::mem::MaybeUninit::<libc::passwd>::uninit();
    let mut text = vec![0; 16 * 1024];
    let mut found = std::ptr::null_mut();
    // SAFETY: takes nothing and cannot fail.
    let uid = unsafe { libc::getuid() };
    // SAFETY: every pointer is to a live local, with the buffer's true size.
    let code = unsafe { libc::getpwuid_r(uid, entry.as_mut_ptr(), text.as_mut_ptr(), text.len(), &mut found) };
    if code != 0 || found.is_null() {
        return (String::new(), uid);
    }
    // SAFETY: `found` points to `entry`, which was filled in; its name is a C string inside `text`, still alive.
    let name = unsafe { std::ffi::CStr::from_ptr((*found).pw_name) };
    (name.to_string_lossy().into_owned(), uid)
}

#[cfg(not(unix))]
fn who() -> (String, u32) {
    (String::new(), 0)
}
