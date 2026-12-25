use super::*;
use crate::testing::{Scratch, Server, until};
use base64::Engine;
use base64::prelude::BASE64_STANDARD;
use sha2::{Digest, Sha512};
use std::sync::atomic::{AtomicBool, Ordering::SeqCst};

#[derive(Default)]
struct Fake {
    said: Mutex<Vec<String>>,
    busy: AtomicBool,
    away: AtomicBool,
    moves: AtomicBool,
}

impl Fake {
    fn say(&self, line: String) {
        lock(&self.said).push(line);
    }
    fn said(&self) -> Vec<String> {
        std::mem::take(&mut *lock(&self.said))
    }
    fn heard(&self, line: &str) -> bool {
        lock(&self.said).iter().any(|said| said.starts_with(line))
    }
}

impl UpdateHost for Fake {
    fn ready(&self, version: &str, by_itself: bool) {
        self.say(format!("ready {version} {by_itself}"));
    }
    fn busy(&self) -> bool {
        self.busy.load(SeqCst)
    }
    fn changed(&self) {}
    fn notice(&self, title: &str, body: &str, restarts: bool) {
        self.say(format!("{title}: {body}{}", if restarts { " (restarts)" } else { "" }));
    }
    fn idle_seconds(&self) -> u64 {
        if self.away.load(SeqCst) { 3600 } else { 0 }
    }
    fn locked(&self) -> bool {
        false
    }
    fn offer_move(&self, message: &str, _: &str) -> Boxed<bool> {
        self.say(format!("move? {message}"));
        let moves = self.moves.load(SeqCst);
        Box::pin(async move { moves })
    }
    fn quit(&self) {
        self.say("quit".to_owned());
    }
}

const NEW: &[u8] = b"#!/bin/sh\necho new";

fn yaml(version: &str, file: &str, content: &[u8]) -> String {
    let sha512 = BASE64_STANDARD.encode(Sha512::digest(content));
    let size = content.len();
    format!(
        "version: {version}\nfiles:\n  - url: {file}\n    sha512: {sha512}\n    size: {size}\npath: {file}\nsha512: {sha512}\nreleaseDate: '2026-12-20T10:00:00.000Z'\n"
    )
}

/// A feed with one release whose file is `served`.
fn serve(yaml: String, served: &[u8]) -> Server {
    let served = served.to_vec();
    Server::start(move |got| if got.path.contains(".yml?noCache=") { (200, yaml.clone().into_bytes()) } else { (200, served.clone()) })
}

fn config(dir: &Scratch, os: OsName, feed: &str) -> UpdateConfig {
    let program = match os {
        OsName::Darwin => {
            dir.put("Applications/CalmOS.app/Contents/MacOS/CalmOS", "old");
            dir.join("Applications/CalmOS.app/Contents/MacOS/CalmOS")
        }
        _ => {
            dir.put("apps/CalmOS-0.1.57-x64.AppImage", "old");
            dir.join("apps/CalmOS-0.1.57-x64.AppImage")
        }
    };
    UpdateConfig {
        os,
        arch: "x64".into(),
        version: "0.1.57".into(),
        packaged: true,
        feed: feed.into(),
        profile: dir.join("profile"),
        cache: dir.join("cache"),
        program: Some(program),
        root: dir.to_path_buf(),
    }
}

fn updates(config: UpdateConfig) -> (Updates, Arc<Fake>) {
    std::fs::create_dir_all(&config.profile).unwrap();
    let host = Arc::new(Fake::default());
    (Updates::new(config, host.clone()), host)
}

fn log(dir: &Scratch) -> String {
    std::fs::read_to_string(dir.join("profile/update.log")).unwrap_or_default()
}

const APPIMAGE: &str = "CalmOS-0.1.58-x64.AppImage";

#[tokio::test]
async fn a_new_appimage_is_downloaded_told_once_and_put_in_place_on_quit() {
    let dir = Scratch::new();
    let server = serve(yaml("0.1.58", APPIMAGE, NEW), NEW);
    let config = config(&dir, OsName::Linux, &server.url);
    let (updates, host) = updates(config.clone());
    updates.check_now().await;
    until("the download", || host.heard("ready")).await;
    let said = host.said();
    let told = "Downloading CalmOS 0.1.58: It installs when you're away from the computer, or choose Restart to update in the CalmOS tray icon once it's ready.";
    assert!(said.contains(&told.to_owned()) && said.contains(&"ready 0.1.58 true".to_owned()), "{said:?}");
    assert_eq!(updates.status(), UpdateStatus::Ready { version: "0.1.58".into() });
    assert!(server.requests()[0].path.starts_with("/latest-linux.yml?noCache="));

    // The next check downloads nothing, and asking again offers the restart.
    updates.check().await;
    updates.check_now().await;
    assert_eq!(
        host.said(),
        ["CalmOS 0.1.58 is ready: It installs when you're away from the computer, or click to restart now. (restarts)"]
    );
    assert_eq!(server.requests().len(), 3);

    // Another run finds the finished download.
    let (again, second) = self::updates(config);
    again.check().await;
    until("the kept download", || second.heard("ready")).await;
    assert_eq!(server.requests().len(), 4);

    again.on_quit();
    let new = dir.join("apps").join(APPIMAGE);
    assert_eq!(std::fs::read(&new).unwrap(), NEW);
    assert!(!dir.join("apps/CalmOS-0.1.57-x64.AppImage").exists() && !dir.join("cache/pending").exists());
    #[cfg(unix)]
    assert_eq!(std::os::unix::fs::PermissionsExt::mode(&std::fs::metadata(new).unwrap().permissions()) & 0o777, 0o755);
    assert!(log(&dir).contains(" installed 0.1.58\n"));
}

#[tokio::test]
async fn a_wrong_checksum_is_never_kept() {
    let dir = Scratch::new();
    let server = serve(yaml("0.1.58", APPIMAGE, NEW), b"something else");
    let (updates, host) = updates(config(&dir, OsName::Linux, &server.url));
    updates.check_now().await;
    until("the failure", || host.heard("CalmOS 0.1.58 did not download: checksum mismatch")).await;
    assert_eq!(updates.status(), UpdateStatus::Idle { checked: Some(true) });
    assert_eq!(std::fs::read_dir(dir.join("cache/pending")).unwrap().count(), 0);
    updates.restart();
    updates.on_quit();
    assert!(dir.join("apps/CalmOS-0.1.57-x64.AppImage").exists() && !host.heard("quit"));

    // A check nobody asked for fails quietly.
    host.said();
    updates.check().await;
    until("the second failure", || log(&dir).matches("checksum mismatch").count() == 2).await;
    assert!(host.said().is_empty());
}

#[tokio::test]
async fn a_check_says_how_it_went() {
    let dir = Scratch::new();
    let server = serve(yaml("0.1.57", APPIMAGE, NEW), NEW);
    let (updates, host) = updates(config(&dir, OsName::Linux, &server.url));
    updates.check_now().await;
    assert_eq!(host.said(), ["CalmOS is up to date: You have the newest version, 0.1.57."]);
    assert_eq!(updates.status(), UpdateStatus::Idle { checked: Some(true) });

    // A newer one that needs a newer system.
    let newer = serve(yaml("0.1.58", APPIMAGE, NEW) + "minimumSystemVersion: 999.0.0\n", NEW);
    let (updates, host) = self::updates(config(&dir, OsName::Linux, &newer.url));
    updates.check_now().await;
    assert_eq!(host.said(), ["No update available: You have version 0.1.57, the newest this computer can get right now."]);

    let down = Server::start(|_| (503, Vec::new()));
    let (updates, host) = self::updates(config(&dir, OsName::Linux, &down.url));
    updates.check_now().await;
    let told = "Could not check for updates: CalmOS could not reach the update server. Check your internet connection and try again.";
    assert_eq!(host.said(), [told]);
    assert_eq!(updates.status(), UpdateStatus::Idle { checked: Some(false) });

    for (packaged, reason) in [
        (false, "This is a development copy of CalmOS, so it does not update itself."),
        (true, "This copy came from a package, so updates come from your package manager."),
    ] {
        let copy = UpdateConfig { packaged, program: None, ..config(&dir, OsName::Linux, &server.url) };
        let (updates, host) = self::updates(copy);
        updates.picked().await;
        assert_eq!(host.said(), [format!("Check for updates: {reason}")]);
        assert_eq!(updates.status(), UpdateStatus::Off { reason: reason.into() });
    }
}

#[tokio::test]
async fn it_installs_by_itself_only_while_nobody_is_there_and_only_tries_once() {
    let dir = Scratch::new();
    let server = serve(yaml("0.1.58", APPIMAGE, NEW), NEW);
    let config = config(&dir, OsName::Linux, &server.url);
    let (updates, host) = updates(config.clone());
    updates.screen_locked(true);
    assert!(host.said().is_empty(), "nothing is ready yet");
    updates.screen_locked(false);
    updates.check().await;
    until("the download", || host.heard("ready")).await;
    host.said();
    updates.install_if_quiet();
    host.busy.store(true, SeqCst);
    updates.screen_locked(true);
    assert!(host.said().is_empty());
    host.busy.store(false, SeqCst);
    host.away.store(true, SeqCst);
    updates.install_if_quiet();
    updates.install_if_quiet();
    assert_eq!(host.said(), ["quit"]);

    // The old version came back, so that one waits for the person now.
    let (updates, host) = self::updates(config.clone());
    assert!(updates.back_quietly());
    updates.check().await;
    until("the download", || host.heard("ready 0.1.58 false")).await;
    host.said();
    updates.screen_locked(true);
    assert!(host.said().is_empty());
    updates.restart();
    assert_eq!(host.said(), ["quit"]);
    assert!(!self::updates(config).0.back_quietly());
}

/// Stand-ins for the Mac's tools: a "zip" is the new program itself.
#[cfg(unix)]
fn mac_tools(dir: &Scratch) {
    let tool = |path: &str, script: &str| {
        dir.put(path, format!("#!/bin/sh\n{script}\n"));
        std::fs::set_permissions(dir.join(path), std::os::unix::fs::PermissionsExt::from_mode(0o755)).unwrap();
    };
    let unzip = r#"mkdir -p "$4/CalmOS.app/Contents/MacOS" && cp "$3" "$4/CalmOS.app/Contents/MacOS/CalmOS""#;
    tool("usr/bin/ditto", &format!(r#"if [ "$1" = -x ]; then {unzip}; else cp -R "$1" "$2"; fi"#));
    tool("usr/bin/xattr", "exit 0");
    tool("usr/sbin/sysctl", "echo 1");
}

#[cfg(unix)]
#[tokio::test]
async fn a_mac_swaps_its_bundle_on_quit() {
    let dir = Scratch::new();
    mac_tools(&dir);
    // An Intel copy under Rosetta takes the Apple Silicon zip.
    let server = serve(yaml("0.1.58", "CalmOS-0.1.58-arm64.zip", NEW), NEW);
    let config = config(&dir, OsName::Darwin, &server.url);
    let (updates, host) = updates(config.clone());
    updates.check().await;
    until("the download", || host.heard("ready 0.1.58 true")).await;
    updates.on_quit();
    assert_eq!(std::fs::read(config.program.as_ref().unwrap()).unwrap(), NEW);

    // Still the old version after that quit: it does not try by itself again.
    let (updates, host) = self::updates(config);
    assert!(!dir.join("profile/update").exists() && log(&dir).contains("error 0.1.58 was due to install but 0.1.57 is still running"));
    updates.check().await;
    until("the download", || host.heard("ready 0.1.58 false")).await;
}

#[cfg(unix)]
#[tokio::test]
async fn a_mac_app_outside_applications_offers_to_move_there_once() {
    let dir = Scratch::new();
    mac_tools(&dir);
    let server = serve(yaml("0.1.58", "CalmOS-0.1.58-arm64.zip", NEW), NEW);
    // A read-only place, as macOS runs a fresh download from.
    dir.put("translocated/CalmOS.app/Contents/MacOS/CalmOS", "old");
    let read_only = |on: bool| {
        let mode = std::os::unix::fs::PermissionsExt::from_mode(if on { 0o555 } else { 0o755 });
        std::fs::set_permissions(dir.join("translocated"), mode).unwrap();
    };
    read_only(true);
    let program = Some(dir.join("translocated/CalmOS.app/Contents/MacOS/CalmOS"));
    let (updates, host) = updates(UpdateConfig { program, ..config(&dir, OsName::Darwin, &server.url) });
    updates.check_now().await;
    updates.check().await;
    let out = "CalmOS 0.1.58 is out: Move CalmOS to the Applications folder so it can update itself.";
    assert_eq!(host.said(), ["move? CalmOS 0.1.58 is out", out]);

    dir.put("Applications/CalmOS.app/Contents/older", "x");
    let moved = install::copy_to_applications(&dir, &dir.join("translocated/CalmOS.app")).unwrap();
    assert!(moved.join("Contents/MacOS/CalmOS").exists() && !moved.join("Contents/older").exists());
    read_only(false);
}

#[cfg(unix)]
#[tokio::test]
async fn the_new_version_starts_once_the_old_one_is_gone() {
    let dir = Scratch::new();
    dir.put("new", "#!/bin/sh\ntouch started\n");
    std::fs::set_permissions(dir.join("new"), std::os::unix::fs::PermissionsExt::from_mode(0o755)).unwrap();
    let mut old = std::process::Command::new("/bin/sleep").arg("60").spawn().unwrap();
    install::start_after(OsName::Linux, &dir.join("new"), old.id());
    tokio::time::sleep(Duration::from_millis(250)).await;
    assert!(!dir.join("started").exists());
    old.kill().unwrap();
    old.wait().unwrap();
    until("the new version", || dir.join("started").exists()).await;
}

#[test]
fn a_failed_swap_puts_the_old_app_back() {
    let dir = Scratch::new();
    dir.put("CalmOS.app/old", "");
    dir.put("update/x", "");
    let staged = Staged { version: "0.1.58".into(), file: dir.join("update/new/CalmOS.app") };
    assert!(install::swap_bundle(&dir.join("CalmOS.app"), &staged, &dir.join("update")).is_err());
    assert!(dir.join("CalmOS.app/old").exists());
    assert_eq!(install::due(&dir.join("update")).as_deref(), Some("0.1.58"));
}

#[test]
fn an_appimage_with_a_name_of_its_own_keeps_it() {
    let dir = Scratch::new();
    for (old, now) in [("calmos", "calmos"), ("CalmOS-1.2.AppImage", "CalmOS-1.2.AppImage"), ("CalmOS-0.1.9.AppImage", APPIMAGE)] {
        dir.put(&format!("apps/{old}"), "old");
        dir.put(&format!("pending/{APPIMAGE}"), "new");
        let to = install::replace_appimage(&dir.join("apps").join(old), &dir.join("pending").join(APPIMAGE)).unwrap();
        assert_eq!(to, dir.join("apps").join(now));
        assert_eq!(std::fs::read_to_string(to).unwrap(), "new");
    }
    assert!(install::replace_appimage(&dir.join("apps/calmos"), &dir.join("nothing")).is_err());
    assert_eq!(std::fs::read_to_string(dir.join("apps/calmos")).unwrap(), "new");
}

#[test]
fn each_computer_gets_its_own_file() {
    let files = ["CalmOS-0.1.58-arm64.AppImage", APPIMAGE, "CalmOS-0.1.58-x64.deb", "CalmOS-0.1.58-x64.exe"];
    let files = files.map(|url| feed::ReleaseFile { url: url.into(), sha512: String::new() }).to_vec();
    let release = Release { version: "0.1.58".into(), files, needs: None };
    let pick = |os, arch| release.pick(os, arch, false).map(|file| file.url.as_str());
    assert_eq!(pick(OsName::Linux, "x64"), Some(APPIMAGE));
    assert_eq!(pick(OsName::Win32, "x64"), Some("CalmOS-0.1.58-x64.exe"));
    assert_eq!(pick(OsName::Darwin, "arm64"), None);
}
