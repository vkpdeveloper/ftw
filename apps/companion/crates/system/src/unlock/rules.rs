//! When to try an unlock, and what Settings says about admin prompts. Plain functions, with the time passed in.

use std::time::Duration;

use calm_types::Millis;
use calm_types::bridge::PathKind;

/// The phone's beacon must have been heard Close by this lately.
const CLOSE_WITHIN_MS: Millis = 10_000;
/// Between two tries, whatever happened to the first.
const TRY_GAP_MS: Millis = 30_000;

#[derive(Clone, Copy)]
pub(super) struct TryState {
    pub now: Millis,
    /// The computer's screen is locked.
    pub locked: bool,
    /// Since the last keyboard or mouse input; `None` when the system does not say.
    pub idle: Option<Duration>,
    /// This lock already had its one try.
    pub tried_this_lock: bool,
    pub last_try_at: Option<Millis>,
    /// When the phone's beacon was last heard Close by.
    pub close_at: Option<Millis>,
    /// How the phone is connected now.
    pub path: Option<PathKind>,
    /// The phone's hello lists `unlock`.
    pub phone_offers: bool,
    /// Unlock with phone is set up for this phone here.
    pub set_up: bool,
}

/// Whether to watch the lock screen at all: only while locked, and only once Unlock with phone is set up.
pub(super) fn poll_wanted(locked: bool, set_up: bool) -> bool {
    locked && set_up
}

/// Input within the last whole second means someone is there.
pub(super) fn someone_there(idle: Option<Duration>) -> bool {
    idle.is_some_and(|idle| idle.as_secs() <= 1)
}

/// Why not to try now, or `None` to try. One try per lock, someone at the keys, the phone close by and on a near link.
pub(super) fn why_not(s: TryState) -> Option<&'static str> {
    Some(match s {
        TryState { set_up: false, .. } => "not set up",
        TryState { locked: false, .. } => "not locked",
        TryState { tried_this_lock: true, .. } => "tried this lock",
        TryState { last_try_at: Some(at), now, .. } if now - at < TRY_GAP_MS => "tried lately",
        _ if !someone_there(s.idle) => "nobody at the keys",
        TryState { path: None, .. } => "phone not connected",
        // Unlock answers only over the cable or the same Wi-Fi: Tailscale and the relay reach a phone anywhere.
        TryState { path: Some(PathKind::Tailscale | PathKind::Relay), .. } => "phone not near",
        TryState { phone_offers: false, .. } => "phone does not offer it",
        TryState { close_at, now, .. } if close_at.is_none_or(|at| now - at > CLOSE_WITHIN_MS) => "phone not close by",
        _ => return None,
    })
}

/// Below this version of install-mac-auth.sh an install covers only some admin prompts, and Settings offers Update.
/// Version 3 also records when the phone approved but the Mac turned the saved password down, 2 wraps every admin
/// right macOS lets a plugin answer, 1 only 13.
pub(super) const COVERS_ALL: u32 = 2;

/// How one admin prompt went.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Went {
    /// Approved on the phone, and the Mac took the password.
    Approved,
    /// The phone approved and the Mac was still checking the saved password. It stays so when the Mac turned it down.
    Checking,
    Password,
}

/// The last admin prompt CalmOSAuth saw.
#[derive(Clone, Debug, PartialEq, Eq)]
pub(super) struct Last {
    pub at: Millis,
    pub right: String,
    pub client: String,
    pub went: Went,
    pub why: String,
}

/// $STATE/last: "<unix s>\t<right>\t<client>\t<outcome>\t<why>".
pub(super) fn parse_last(text: &str) -> Option<Last> {
    let parts: Vec<&str> = text.trim_end_matches('\n').split('\t').collect();
    let [at, right, client, went, why] = parts[..] else { return None };
    let went = match went {
        "approved" => Went::Approved,
        "checking" => Went::Checking,
        "password" => Went::Password,
        _ => return None,
    };
    if at.is_empty() || at.len() > 12 || !at.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    Some(Last { at: at.parse::<Millis>().ok()? * 1000, right: right.into(), client: client.into(), went, why: why.into() })
}

/// The Mac checks the saved password in well under this; a prompt still "checking" after it was turned down.
pub(super) const CHECK_MS: Millis = 30_000;

/// The line Settings shows about the last admin prompt. `recorded` says the prompt's right is in $STATE/recorded, so
/// its phone rule ends in CalmOSAuth:done: only there does a stale "checking" mean the Mac turned the saved password
/// down. Anywhere else it may just have no done to record it.
pub(super) fn last_words(last: &Last, phone: Option<&str>, now: Millis, recorded: bool) -> String {
    let (asker, phone) = (asker(&last.client), phone.unwrap_or("your phone"));
    match last.went {
        Went::Password => format!("The last admin prompt, from {asker}, asked for your password because {}", why_words(&last.why, phone)),
        Went::Checking if recorded && now - last.at >= CHECK_MS => format!(
            "The last admin prompt, from {asker}, was approved on {phone}, but the Mac didn't take the password CalmOS keeps, so it asked for yours. \
             If you changed your Mac password, set up Unlock this Mac with my phone again."
        ),
        _ => format!("The last admin prompt, from {asker}, was approved on {phone}"),
    }
}

/// Plain words for why one admin prompt went to the password (CalmOSAuth's or the app's reason).
fn why_words(why: &str, phone: &str) -> String {
    let lower = why.to_lowercase();
    let has = |words: &[&str]| words.iter().any(|w| why.contains(w));
    if ["not approved", "timed out", "cancel"].iter().any(|w| lower.contains(w)) {
        format!("it wasn't approved on {phone} in time")
    } else if has(&["phone not connected"]) {
        format!("{phone} wasn't connected")
    } else if has(&["no CalmOS app"]) {
        "CalmOS wasn't running".into()
    } else if has(&["another user"]) {
        "it asked for another user".into()
    } else if has(&["set up unlock again", "bad signature"]) {
        "Unlock with phone needs setting up again".into()
    } else if has(&["off and on again", "no usable"]) {
        "this needs turning off and on again".into()
    } else if has(&["admin prompts with phone are off"]) {
        "admin prompts with phone were off".into()
    } else {
        "something went wrong".into()
    }
}

/// What to call the app behind an administrator prompt, from its path.
pub(super) fn asker(client: &str) -> &str {
    let mut parts = client.split('/').filter(|part| !part.is_empty());
    let app = parts.clone().find_map(|part| part.strip_suffix(".app").filter(|name| !name.is_empty()));
    app.or_else(|| parts.next_back().filter(|last| *last != "?")).unwrap_or("An app")
}

/// What the app can see of the installed plugin, read without root.
#[derive(Clone, Copy)]
pub(super) struct Health {
    pub plugin: bool,
    /// The plugin's public key is there, root-owned.
    pub key: bool,
    /// 0 when missing.
    pub version: u32,
    /// A right the installer always wraps still asks CalmOSAuth; `None` when not checked yet.
    pub wrapped: Option<bool>,
    /// macOS stopped taking new rules before every right was wrapped.
    pub stopped: bool,
}

/// The phone side, as the app sees it now.
#[derive(Clone, Copy)]
pub(super) struct AuthPhone<'a> {
    pub name: Option<&'a str>,
    pub connected: bool,
    /// The phone offers `unlock` for this Mac: Unlock this computer is on, and its screen lock is secure.
    pub offers_unlock: bool,
}

/// Why admin prompts can't reach the phone right now, in words for Settings, or `None` when nothing is wrong. True
/// with it means turning it on again (the installer) fixes it.
pub(super) fn problem(health: Health, phone: AuthPhone) -> Option<(String, bool)> {
    let name = phone.name.unwrap_or("your phone");
    let update = |words: &str| Some((words.to_owned(), true));
    if !health.plugin || !health.key || health.wrapped == Some(false) {
        return update("macOS took out the part that asks your phone, which can happen with a macOS update. Press Fix to put it back.");
    }
    if health.version < COVERS_ALL {
        return update("This covers only some admin prompts, so others still ask for your password. Press Update to cover all of them.");
    }
    if health.stopped {
        return update(
            "macOS stopped taking changes before every admin prompt was covered, so some still ask for your password. Press Update to try again.",
        );
    }
    if !phone.connected {
        return Some((format!("{name} isn't connected, so admin prompts ask for your password"), false));
    }
    if !phone.offers_unlock {
        return Some((
            format!(
                "Turn on Unlock this computer for this Mac on {name}, in Settings > Computers. Until then admin prompts ask for your password."
            ),
            false,
        ));
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOW: Millis = 1_000_000;
    const READY: TryState = TryState {
        now: NOW,
        locked: true,
        idle: Some(Duration::ZERO),
        tried_this_lock: false,
        last_try_at: None,
        close_at: Some(NOW - 2000),
        path: Some(PathKind::Usb),
        phone_offers: true,
        set_up: true,
    };

    #[test]
    fn it_tries_once_with_someone_there_and_the_phone_beside_the_computer() {
        for (state, why) in [
            (READY, None),
            (TryState { path: Some(PathKind::Lan), ..READY }, None),
            (TryState { idle: Some(Duration::from_millis(1900)), ..READY }, None),
            (TryState { last_try_at: Some(NOW - TRY_GAP_MS), ..READY }, None),
            (TryState { close_at: Some(NOW - CLOSE_WITHIN_MS), ..READY }, None),
            (TryState { path: Some(PathKind::Tailscale), ..READY }, Some("phone not near")),
            (TryState { path: Some(PathKind::Relay), ..READY }, Some("phone not near")),
            (TryState { path: None, ..READY }, Some("phone not connected")),
            (TryState { tried_this_lock: true, ..READY }, Some("tried this lock")),
            (TryState { last_try_at: Some(NOW - TRY_GAP_MS + 1), ..READY }, Some("tried lately")),
            (TryState { idle: Some(Duration::from_secs(30)), ..READY }, Some("nobody at the keys")),
            (TryState { idle: None, ..READY }, Some("nobody at the keys")),
            (TryState { locked: false, ..READY }, Some("not locked")),
            (TryState { set_up: false, ..READY }, Some("not set up")),
            (TryState { phone_offers: false, ..READY }, Some("phone does not offer it")),
            (TryState { close_at: None, ..READY }, Some("phone not close by")),
            (TryState { close_at: Some(NOW - CLOSE_WITHIN_MS - 1), ..READY }, Some("phone not close by")),
        ] {
            assert_eq!(why_not(state), why);
        }
    }

    const HEALTHY: Health = Health { plugin: true, key: true, version: 3, wrapped: Some(true), stopped: false };
    const PHONE: AuthPhone = AuthPhone { name: Some("Nord 6"), connected: true, offers_unlock: true };

    #[test]
    fn what_keeps_admin_prompts_from_the_phone_is_told_with_what_fixes_it() {
        for (health, phone, words) in [
            (HEALTHY, PHONE, None),
            (Health { wrapped: None, ..HEALTHY }, PHONE, None),
            // 2 already covers every prompt: no nagging to update for the better record of 3.
            (Health { version: 2, ..HEALTHY }, PHONE, None),
            (Health { plugin: false, ..HEALTHY }, PHONE, Some(("Press Fix", true))),
            (Health { key: false, ..HEALTHY }, PHONE, Some(("Press Fix", true))),
            (Health { wrapped: Some(false), ..HEALTHY }, PHONE, Some(("Press Fix", true))),
            (Health { version: 0, ..HEALTHY }, PHONE, Some(("Press Update to cover all", true))),
            (Health { version: 1, ..HEALTHY }, PHONE, Some(("Press Update to cover all", true))),
            (Health { stopped: true, ..HEALTHY }, PHONE, Some(("some still ask for your password. Press Update", true))),
            (
                HEALTHY,
                AuthPhone { connected: false, ..PHONE },
                Some(("Nord 6 isn't connected, so admin prompts ask for your password", false)),
            ),
            (HEALTHY, AuthPhone { offers_unlock: false, ..PHONE }, Some(("Turn on Unlock this computer for this Mac on Nord 6", false))),
        ] {
            let told = problem(health, phone);
            match words {
                None => assert_eq!(told, None),
                Some((words, fix)) => assert!(told.as_ref().is_some_and(|(all, update)| all.contains(words) && *update == fix), "{told:?}"),
            }
        }
    }

    #[test]
    fn the_last_prompt_is_read_as_the_plugin_writes_it() {
        let last =
            parse_last("1765764000\tsystem.preferences\t/System/Applications/System Settings.app\tapproved\tapproved on the phone\n")
                .unwrap();
        assert_eq!((last.at, last.went, last.right.as_str()), (1_765_764_000_000, Went::Approved, "system.preferences"));
        assert_eq!((asker(&last.client), last.why.as_str()), ("System Settings", "approved on the phone"));
        assert_eq!(parse_last("1\ta\t?\tchecking\tapproved on the phone").map(|l| l.went), Some(Went::Checking));
        assert_eq!(parse_last("1\ta\t/F.app\tpassword\tno CalmOS app to ask").map(|l| l.went), Some(Went::Password));
        for bad in ["", "x\ty\tz", "12\ta\tb\tmaybe\tc", "soon\ta\tb\tapproved\tc", "1\ta\tb\tapproved\tc\td", "\ta\tb\tapproved\tc"] {
            assert_eq!(parse_last(bad), None, "{bad}");
        }
    }

    #[test]
    fn approved_on_the_phone_is_not_said_when_the_mac_turned_the_password_down() {
        let at = 1_765_764_000_000;
        let last = |went, why: &str| Last {
            at,
            right: "system.preferences".into(),
            client: "/A/System Settings.app".into(),
            went,
            why: why.into(),
        };
        let words = |went, now, recorded| last_words(&last(went, "approved on the phone"), Some("Nord 6"), now, recorded);
        let approved = "The last admin prompt, from System Settings, was approved on Nord 6";
        assert_eq!(words(Went::Approved, at + 60_000, true), approved);
        // Still being checked a moment ago: not a failure yet.
        assert_eq!(words(Went::Checking, at + 1000, true), approved);
        // A right whose phone rule has no CalmOSAuth:done never tells whether it was taken.
        assert_eq!(words(Went::Checking, at + CHECK_MS, false), approved);
        assert_eq!(
            words(Went::Checking, at + CHECK_MS, true),
            "The last admin prompt, from System Settings, was approved on Nord 6, but the Mac didn't take the password CalmOS keeps, so it asked for yours. If you changed your Mac password, set up Unlock this Mac with my phone again."
        );
        for (why, phone, words) in [
            ("not approved", Some("Nord 6"), "it wasn't approved on Nord 6 in time"),
            ("Timed out", None, "it wasn't approved on your phone in time"),
            ("no CalmOS app to ask", None, "CalmOS wasn't running"),
            ("phone not connected", Some("Nord 6"), "Nord 6 wasn't connected"),
            ("no usable /etc/calmos/auth.conf", None, "this needs turning off and on again"),
            ("something new", None, "something went wrong"),
        ] {
            let all = format!("The last admin prompt, from System Settings, asked for your password because {words}");
            assert_eq!(last_words(&last(Went::Password, why), phone, at, true), all);
        }
    }

    #[test]
    fn the_app_asking_is_named_by_its_path() {
        for (client, name) in [
            ("/System/Applications/System Settings.app", "System Settings"),
            ("/System/Library/CoreServices/Installer.app/Contents/MacOS/Installer", "Installer"),
            ("/usr/libexec/some-tool", "some-tool"),
            ("?", "An app"),
            ("", "An app"),
        ] {
            assert_eq!(asker(client), name);
        }
    }
}
