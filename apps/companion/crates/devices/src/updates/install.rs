//! Puts a downloaded version in place of the running one, per OS, and starts it.

use std::io;
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};

use calm_types::Millis;
use calm_types::bridge::OsName;

/// A version ready to install.
#[derive(Clone, Debug)]
pub struct Staged {
    pub version: String,
    /// The AppImage, the installer, or the unpacked Mac app.
    pub file: PathBuf,
}

/// Marks a quit that installs while nobody is at the computer, for the run after it.
pub fn put_quiet_mark(profile: &Path, now: Millis, version: &str) {
    let _ = std::fs::write(profile.join("quiet-restart"), format!("{now} {version}"));
}

/// Reads that mark and clears it.
pub fn take_quiet_mark(profile: &Path) -> Option<(Millis, String)> {
    let file = profile.join("quiet-restart");
    let mark = std::fs::read_to_string(&file).ok()?;
    let _ = std::fs::remove_file(&file);
    let (at, version) = mark.trim().split_once(' ').unwrap_or((mark.trim(), ""));
    Some((at.parse().ok()?, version.to_owned()))
}

/// Puts the new AppImage where the old one is, and says where that is. A name with a version in it
/// takes the new file's name; any other name is the person's own and stays.
pub fn replace_appimage(old: &Path, new: &Path) -> io::Result<PathBuf> {
    let name = |path: &Path| path.file_name().unwrap_or_default().to_string_lossy().into_owned();
    let to = if has_version(&name(old)) { old.with_file_name(name(new)) } else { old.to_owned() };
    // Copied beside it first: the cache can be on another disk, and a half-written app must never take its place.
    let part = to.with_file_name(format!(".{}.part", name(&to)));
    let copied = std::fs::copy(new, &part).and_then(|_| {
        #[cfg(unix)]
        std::fs::set_permissions(&part, std::os::unix::fs::PermissionsExt::from_mode(0o755))?;
        std::fs::rename(&part, &to)
    });
    if let Err(why) = copied {
        let _ = std::fs::remove_file(&part);
        return Err(why);
    }
    if to != old {
        let _ = std::fs::remove_file(old);
    }
    if let Some(pending) = new.parent() {
        let _ = std::fs::remove_dir_all(pending);
    }
    Ok(to)
}

/// Whether there is a `1.2.3` in `name`.
fn has_version(name: &str) -> bool {
    let mut parts = 0;
    let mut chars = name.chars().peekable();
    while let Some(c) = chars.next() {
        if !c.is_ascii_digit() {
            parts = 0;
            continue;
        }
        while chars.next_if(char::is_ascii_digit).is_some() {}
        parts += 1;
        if parts == 3 {
            return true;
        }
        if chars.next_if_eq(&'.').is_none() {
            parts = 0;
        }
    }
    false
}

/// Runs the NSIS installer silently. It waits for CalmOS to end, and starts it when `again`.
pub fn run_installer(installer: &Path, again: bool) -> io::Result<()> {
    let mut command = Command::new(installer);
    command.args(["--updated", "/S"]).args(again.then_some("--force-run"));
    command.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).spawn().map(drop)
}

/// Starts `program` once the process `old` is gone, because only one CalmOS runs at a time.
pub fn start_after(os: OsName, program: &Path, old: u32) {
    let start = if os == OsName::Darwin { r#"exec /usr/bin/open "$0""# } else { r#"exec "$0""# };
    // Half a minute at most, so a CalmOS that hangs while quitting is not waited on forever.
    let script = format!(r#"n=0; while kill -0 "$1" 2>/dev/null && [ $n -lt 300 ]; do n=$((n+1)); sleep 0.1; done; {start}"#);
    let mut command = Command::new("/bin/sh");
    command.arg("-c").arg(script).arg(program).arg(old.to_string());
    command.stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
    if let Some(dir) = program.parent() {
        command.current_dir(dir);
    }
    #[cfg(unix)]
    std::os::unix::process::CommandExt::process_group(&mut command, 0);
    let _ = command.spawn();
}

/// Runs one of the Mac's own tools under `root`.
fn mac(root: &Path, tool: &str, args: &[&std::ffi::OsStr]) -> Result<String, String> {
    let out = Command::new(root.join(tool)).args(args).stdin(Stdio::null()).output().map_err(|e| format!("{tool}: {e}"))?;
    if out.status.success() {
        return Ok(String::from_utf8_lossy(&out.stdout).trim().to_owned());
    }
    Err(format!("{tool}: {}", String::from_utf8_lossy(&out.stderr).trim()))
}

/// An Intel build on Apple Silicon, through Rosetta, can take the Apple Silicon build.
pub fn translated(root: &Path) -> bool {
    mac(root, "usr/sbin/sysctl", &["-n".as_ref(), "sysctl.proc_translated".as_ref()]).is_ok_and(|said| said == "1")
}

/// This computer's system version, as a release's `minimumSystemVersion` counts it: the kernel's.
pub fn system_version(os: OsName) -> Option<String> {
    let mut command = Command::new(if os == OsName::Win32 { "cmd" } else { "uname" });
    command.args(if os == OsName::Win32 { &["/c", "ver"][..] } else { &["-r"] });
    // CREATE_NO_WINDOW: no console flashes up.
    #[cfg(windows)]
    std::os::windows::process::CommandExt::creation_flags(&mut command, 0x0800_0000);
    let said = String::from_utf8_lossy(&command.stdin(Stdio::null()).output().ok()?.stdout).into_owned();
    // Windows says "Microsoft Windows [Version 10.0.22631.4460]".
    let from = said.find(|c: char| c.is_ascii_digit())?;
    Some(said[from..].chars().take_while(|c| c.is_ascii_digit() || *c == '.').collect())
}

/// Unpacks the release zip and says where its app is.
pub fn unpack_mac(root: &Path, zip: &Path, stage: &Path) -> Result<PathBuf, String> {
    let unpacked = stage.join("new");
    let _ = std::fs::remove_dir_all(&unpacked);
    std::fs::create_dir_all(&unpacked).map_err(|e| e.to_string())?;
    mac(root, "usr/bin/ditto", &["-x".as_ref(), "-k".as_ref(), zip.as_ref(), unpacked.as_ref()])?;
    let _ = std::fs::remove_file(zip);
    let app = unpacked.join("CalmOS.app");
    if !app.is_dir() {
        return Err("no CalmOS.app in the release".to_owned());
    }
    unquarantine(root, &app);
    Ok(app)
}

/// The zip came over the network, not from a browser, but a stray quarantine flag would stop it opening.
fn unquarantine(root: &Path, app: &Path) {
    let _ = mac(root, "usr/bin/xattr", &["-dr".as_ref(), "com.apple.quarantine".as_ref(), app.as_ref()]);
}

/// Moves the running bundle aside and the new one into its place, putting the old one back if that fails.
pub fn swap_bundle(bundle: &Path, staged: &Staged, stage: &Path) -> Result<(), String> {
    let old = stage.join("old.app");
    let _ = std::fs::write(stage.join("installing"), &staged.version);
    std::fs::rename(bundle, &old).map_err(|e| format!("moving the old app aside failed: {e}"))?;
    std::fs::rename(&staged.file, bundle).map_err(|e| {
        let back = std::fs::rename(&old, bundle).err().map(|e| format!(", and the old app is still in {}: {e}", old.display()));
        format!("{e}{}", back.unwrap_or_default())
    })
}

/// The version a Mac was due to install when it last quit.
pub fn due(stage: &Path) -> Option<String> {
    let version = std::fs::read_to_string(stage.join("installing")).ok()?;
    Some(version.trim().to_owned()).filter(|version| !version.is_empty())
}

/// False when the bundle can't be swapped, like a translocated or read-only copy.
pub fn can_replace(bundle: &Path) -> bool {
    let Some(dir) = bundle.parent().filter(|_| bundle.extension().is_some_and(|ext| ext == "app")) else { return false };
    // Permissions alone don't tell on a Mac, so it tries.
    let probe = dir.join(format!(".calmos-{}", crate::random_hex::<4>()));
    let made = std::fs::File::create_new(&probe).is_ok();
    let _ = std::fs::remove_file(probe);
    made
}

/// In the Applications folder, everyone's or the person's own.
pub fn in_applications(bundle: &Path) -> bool {
    bundle.parent().is_some_and(|dir| dir.file_name().is_some_and(|name| name == "Applications"))
}

/// Copies the bundle to Applications, over an older copy there, and says where it is now.
pub fn copy_to_applications(root: &Path, bundle: &Path) -> Result<PathBuf, String> {
    let to = root.join("Applications").join(bundle.file_name().ok_or("CalmOS does not run from an app")?);
    let part = to.with_extension("app.part");
    let _ = std::fs::remove_dir_all(&part);
    let place = || {
        mac(root, "usr/bin/ditto", &[bundle.as_ref(), part.as_ref()])?;
        unquarantine(root, &part);
        if to.exists() {
            std::fs::remove_dir_all(&to).map_err(|e| e.to_string())?;
        }
        std::fs::rename(&part, &to).map_err(|e| e.to_string())
    };
    place().inspect_err(|_: &String| {
        let _ = std::fs::remove_dir_all(&part);
    })?;
    Ok(to)
}
