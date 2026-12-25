//! When and how CalmOS updates itself, and how menus, notices and Settings say it.

use calm_types::Millis;
use calm_types::bridge::{OsName, UpdateStatus};

/// How often CalmOS looks for a new version while it runs.
pub const CHECK_EVERY_MS: Millis = 30 * 60_000;
/// How long the computer sits untouched before a ready update installs by itself.
pub const IDLE_BEFORE_INSTALL_S: u64 = 5 * 60;
/// A quiet restart that started longer ago than this is stale and opens CalmOS as usual.
pub const QUIET_RESTART_MAX_AGE_MS: Millis = 15 * 60_000;

/// A ready update installs by itself only while nobody is using the computer and nothing would be
/// cut off. `busy`: something the person would notice is running (a transfer, the phone screen, a
/// call or the camera).
pub fn can_install_now(idle_seconds: u64, locked: bool, busy: bool) -> bool {
    !busy && (locked || idle_seconds >= IDLE_BEFORE_INSTALL_S)
}

/// True when CalmOS was restarted by its own update a moment ago, so it comes back hidden.
pub fn is_quiet_restart(marked_at: Option<Millis>, now: Millis) -> bool {
    marked_at.is_some_and(|at| (0..=QUIET_RESTART_MAX_AGE_MS).contains(&(now - at)))
}

/// The macOS zip to install on this Mac. Releases only carry an Apple Silicon build today, so an
/// Intel copy of CalmOS gets nothing rather than an app it cannot open. An Intel build running under
/// Rosetta (`translated`) on Apple Silicon takes the Apple Silicon zip.
pub fn pick_mac_zip<'a>(urls: &[&'a str], arch: &str, translated: bool) -> Option<&'a str> {
    let zips: Vec<&str> = urls.iter().copied().filter(|url| url.ends_with(".zip")).collect();
    let has = |url: &str, word: &str| url.to_ascii_lowercase().contains(word);
    let intel = zips.iter().find(|url| !has(url, "arm64"));
    if matches!(arch, "arm64" | "aarch64") || translated {
        return zips.iter().find(|url| has(url, "arm64")).or_else(|| zips.iter().find(|url| has(url, "universal"))).or(intel).copied();
    }
    intel.copied()
}

/// True when the version on the feed is newer than this one, so a staged update was not installed.
pub fn newer_than(next: &str, current: &str) -> bool {
    let part = |text: &str| {
        let digits = text.find(|c: char| !c.is_ascii_digit()).unwrap_or(text.len());
        text[..digits].parse::<u64>().unwrap_or(0)
    };
    let parse = |version: &str| {
        let mut parts: Vec<u64> = version.split('-').next().unwrap_or_default().split('.').map(part).collect();
        while parts.last() == Some(&0) {
            parts.pop();
        }
        parts
    };
    parse(next) > parse(current)
}

/// The one notice for a downloaded update, as title and body. `by_itself`: it installs the next time
/// nobody is using the computer; false for a version that already failed to, which waits for a restart.
pub fn ready_notice(version: &str, by_itself: bool) -> (String, &'static str) {
    let body = if by_itself {
        "It installs when you're away from the computer, or click to restart now."
    } else {
        "Click to restart now and install it."
    };
    (format!("CalmOS {version} is ready"), body)
}

/// Whether to show "Updated to" once. `seen` is the version that last ran here: none on a first
/// install, which has nothing to compare with.
pub fn was_updated(seen: Option<&str>, current: &str) -> bool {
    seen.is_some_and(|seen| !seen.is_empty() && newer_than(current, seen))
}

/// The page with what changed in a desktop `version`, on the site that serves the update feed.
pub fn notes_url(feed: &str, version: &str) -> String {
    let host = feed.find("://").map_or(0, |at| at + 3);
    let origin = feed[host..].find('/').map_or(feed, |at| &feed[..host + at]);
    let mut out = format!("{origin}/desktop/notes/");
    for byte in version.bytes() {
        if byte.is_ascii_alphanumeric() || b"-_.!~*'()".contains(&byte) {
            out.push(char::from(byte));
        } else {
            out.push_str(&format!("%{byte:02X}"));
        }
    }
    out
}

/// What the updater is doing now.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub enum UpdateRun {
    #[default]
    Idle,
    Checking,
    Downloading(String),
    Ready(String),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum UpdateDo {
    Check,
    Restart,
}

/// The tray's update item: what it says and what picking it does; `None` while it can't be picked.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct UpdateItem {
    pub label: String,
    pub does: Option<UpdateDo>,
}

/// A newer version downloading takes the item over from one already `ready`.
pub fn update_item(run: &UpdateRun, ready: Option<&str>) -> UpdateItem {
    match (run, ready) {
        (UpdateRun::Checking, _) => UpdateItem { label: "Checking for updates…".into(), does: None },
        (UpdateRun::Downloading(version), _) => UpdateItem { label: format!("Downloading CalmOS {version}…"), does: None },
        (_, Some(version)) => UpdateItem { label: format!("Restart to update to {version}"), does: Some(UpdateDo::Restart) },
        _ => UpdateItem { label: "Check for updates".into(), does: Some(UpdateDo::Check) },
    }
}

/// Where Restart to update is, in a person's words.
pub fn restart_place(os: OsName) -> &'static str {
    if os == OsName::Darwin { "the CalmOS menu bar icon" } else { "the CalmOS tray icon" }
}

/// Settings > About's update state. `off` is why this copy does not update itself. A ready version
/// wins over an idle state, as the tray's item does. `checked`: how the last check went.
pub fn update_status(run: &UpdateRun, ready: Option<&str>, off: Option<&str>, checked: Option<bool>) -> UpdateStatus {
    if let Some(reason) = off {
        return UpdateStatus::Off { reason: reason.to_owned() };
    }
    match (run, ready) {
        (UpdateRun::Checking, _) => UpdateStatus::Checking,
        (UpdateRun::Downloading(version), _) => UpdateStatus::Downloading { version: version.clone() },
        (_, Some(version)) => UpdateStatus::Ready { version: version.to_owned() },
        (UpdateRun::Ready(version), None) => UpdateStatus::Ready { version: version.clone() },
        (UpdateRun::Idle, None) => UpdateStatus::Idle { checked },
    }
}

/// The Version row in Settings > About.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AboutVersion {
    pub title: String,
    pub sub: Option<String>,
    pub button: Option<AboutButton>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct AboutButton {
    pub label: &'static str,
    pub enabled: bool,
}

pub fn about_version(version: &str, status: &UpdateStatus) -> AboutVersion {
    let check = |enabled| Some(AboutButton { label: "Check", enabled });
    let (more, sub, button) = match status {
        UpdateStatus::Off { reason } => (String::new(), Some(reason.as_str()), None),
        UpdateStatus::Checking => (" · Checking…".into(), None, check(false)),
        UpdateStatus::Downloading { version } => {
            (format!(" · Downloading {version}…"), Some("It installs when you're away from the computer."), check(false))
        }
        UpdateStatus::Ready { version } => (
            format!(" · {version} is ready"),
            Some("It installs when you're away from the computer, or restart now."),
            Some(AboutButton { label: "Restart to update", enabled: true }),
        ),
        UpdateStatus::Idle { checked: Some(true) } => (" · Up to date".into(), None, check(true)),
        UpdateStatus::Idle { checked: Some(false) } => {
            (" · Could not check".into(), Some("Check your internet connection and try again."), check(true))
        }
        UpdateStatus::Idle { checked: None } => (String::new(), None, check(true)),
    };
    AboutVersion { title: format!("Version {version}{more}"), sub: sub.map(str::to_owned), button }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_ready_update_installs_only_while_nobody_is_using_the_computer() {
        for (idle, locked, busy, want) in
            [(30, false, false, false), (IDLE_BEFORE_INSTALL_S, false, false, true), (0, true, false, true), (3600, true, true, false)]
        {
            assert_eq!(can_install_now(idle, locked, busy), want);
        }
    }

    #[test]
    fn only_a_fresh_mark_brings_it_back_in_the_background() {
        let now = 1_800_000_000_000;
        assert!(is_quiet_restart(Some(now - 20_000), now));
        for mark in [None, Some(now - QUIET_RESTART_MAX_AGE_MS - 1), Some(now + 60_000)] {
            assert!(!is_quiet_restart(mark, now));
        }
    }

    #[test]
    fn a_mac_gets_only_a_zip_it_can_open() {
        let (arm, intel, map) = ("CalmOS-0.1.18-arm64.zip", "CalmOS-0.1.18-x64.zip", "CalmOS-0.1.18-arm64.zip.blockmap");
        assert_eq!(pick_mac_zip(&[map, intel, arm], "arm64", false), Some(arm));
        assert_eq!(pick_mac_zip(&[arm], "x64", true), Some(arm));
        assert_eq!(pick_mac_zip(&[arm], "x64", false), None);
        assert_eq!(pick_mac_zip(&[arm, intel], "x64", false), Some(intel));
    }

    #[test]
    fn versions_compare_part_by_part_as_numbers() {
        for (next, current, want) in [
            ("0.1.18", "0.1.9", true),
            ("0.1.9", "0.1.18", false),
            ("0.2.0", "0.2.0", false),
            ("0.2", "0.2.0", false),
            ("1.0.0", "0.99.99", true),
            ("0.2.0-beta.1", "0.2.0", false),
        ] {
            assert_eq!(newer_than(next, current), want, "{next} over {current}");
        }
        assert!(was_updated(Some("0.1.57"), "0.1.58"));
        assert!(!was_updated(None, "0.1.58") && !was_updated(Some("0.1.59"), "0.1.58"));
    }

    #[test]
    fn the_tray_item_follows_the_updater() {
        let item = |run: UpdateRun, ready| {
            let item = update_item(&run, ready);
            (item.label, item.does)
        };
        assert_eq!(item(UpdateRun::Idle, None), ("Check for updates".into(), Some(UpdateDo::Check)));
        assert_eq!(item(UpdateRun::Checking, None), ("Checking for updates…".into(), None));
        let newer = UpdateRun::Downloading("0.1.31".into());
        assert_eq!(item(newer, Some("0.1.30")), ("Downloading CalmOS 0.1.31…".into(), None));
        let ready = UpdateRun::Ready("0.1.30".into());
        assert_eq!(item(ready, Some("0.1.30")), ("Restart to update to 0.1.30".into(), Some(UpdateDo::Restart)));
    }

    #[test]
    fn about_says_where_the_update_is() {
        let about = |run: UpdateRun, ready, off, checked| about_version("0.1.57", &update_status(&run, ready, off, checked));
        let button = |label, enabled| Some(AboutButton { label, enabled });
        let off = about(UpdateRun::Idle, None, Some("It does not update itself."), None);
        assert_eq!((off.title.as_str(), off.sub.as_deref(), off.button), ("Version 0.1.57", Some("It does not update itself."), None));
        for (run, ready, checked, title, want) in [
            (UpdateRun::Idle, None, None, "Version 0.1.57", button("Check", true)),
            (UpdateRun::Idle, None, Some(true), "Version 0.1.57 · Up to date", button("Check", true)),
            (UpdateRun::Idle, None, Some(false), "Version 0.1.57 · Could not check", button("Check", true)),
            (UpdateRun::Checking, None, Some(true), "Version 0.1.57 · Checking…", button("Check", false)),
            (UpdateRun::Idle, Some("0.1.58"), Some(true), "Version 0.1.57 · 0.1.58 is ready", button("Restart to update", true)),
            (
                UpdateRun::Downloading("0.1.59".into()),
                Some("0.1.58"),
                Some(true),
                "Version 0.1.57 · Downloading 0.1.59…",
                button("Check", false),
            ),
        ] {
            let shown = about(run, ready, None, checked);
            assert_eq!((shown.title.as_str(), shown.button), (title, want));
        }
    }

    #[test]
    fn the_notes_page_sits_beside_the_update_feed() {
        let page = notes_url("https://ftw.ordinity.com/desktop/update", "0.1.58");
        assert_eq!(page, "https://ftw.ordinity.com/desktop/notes/0.1.58");
    }
}
