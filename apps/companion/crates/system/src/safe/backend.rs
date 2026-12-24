//! Which keyring Chromium picks on a Linux desktop, so the same one is asked.

/// Chromium's own choice of a place for its password.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Backend {
    SecretService,
    /// The D-Bus service of this KDE's wallet, and its object.
    KWallet(&'static str, &'static str),
    /// None: Chromium would use a password everyone knows, so CalmOS keeps no key there.
    Plain,
}

const KWALLET4: Backend = Backend::KWallet("org.kde.kwalletd", "/modules/kwalletd");
const KWALLET5: Backend = Backend::KWallet("org.kde.kwalletd5", "/modules/kwalletd5");
const KWALLET6: Backend = Backend::KWallet("org.kde.kwalletd6", "/modules/kwalletd6");

/// `flag` is `--password-store`'s value, which wins; `env` reads the environment. SelectBackend and
/// GetDesktopEnvironment in Chromium.
pub fn choose(flag: Option<&str>, env: impl Fn(&str) -> Option<String>) -> Backend {
    match flag {
        Some("kwallet") => return KWALLET4,
        Some("kwallet5") => return KWALLET5,
        Some("kwallet6") => return KWALLET6,
        Some("gnome-libsecret") => return Backend::SecretService,
        Some("basic") => return Backend::Plain,
        _ => {}
    }
    let kde = || match env("KDE_SESSION_VERSION").as_deref() {
        Some("5") => KWALLET5,
        Some("6") => KWALLET6,
        _ => KWALLET4,
    };
    for name in env("XDG_CURRENT_DESKTOP").unwrap_or_default().split(':').map(str::trim) {
        match name {
            "Unity" | "Deepin" | "deepin" | "DDE" | "GNOME" | "X-Cinnamon" | "Pantheon" | "XFCE" | "UKUI" | "COSMIC" => {
                return Backend::SecretService;
            }
            "KDE" => return kde(),
            "LXQt" => return Backend::Plain,
            _ => {}
        }
    }
    // KDE 3 had no wallet on D-Bus, and says no version.
    let old_kde = || if env("KDE_SESSION_VERSION").is_some() { KWALLET4 } else { Backend::Plain };
    match env("DESKTOP_SESSION").as_deref() {
        Some("deepin" | "gnome" | "mate" | "ukui") => return Backend::SecretService,
        Some("kde4" | "kde-plasma") => return KWALLET4,
        Some("kde") => return old_kde(),
        Some(session) if session.contains("xfce") || session == "xubuntu" => return Backend::SecretService,
        _ => {}
    }
    if env("GNOME_DESKTOP_SESSION_ID").is_some() {
        Backend::SecretService
    } else if env("KDE_FULL_SESSION").is_some() {
        old_kde()
    } else {
        Backend::Plain
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_keyring_is_the_one_chromium_picks() {
        let pick = |flag, vars: &[(&str, &str)]| choose(flag, |name| vars.iter().find(|(n, _)| *n == name).map(|(_, v)| (*v).to_owned()));
        for (vars, want) in [
            (&[("XDG_CURRENT_DESKTOP", "ubuntu:GNOME")][..], Backend::SecretService),
            (&[("XDG_CURRENT_DESKTOP", "KDE"), ("KDE_SESSION_VERSION", "6")], KWALLET6),
            (&[("XDG_CURRENT_DESKTOP", "KDE"), ("KDE_SESSION_VERSION", "5")], KWALLET5),
            (&[("XDG_CURRENT_DESKTOP", "Hyprland")], Backend::Plain),
            (&[("XDG_CURRENT_DESKTOP", "sway"), ("DESKTOP_SESSION", "xubuntu")], Backend::SecretService),
            (&[("DESKTOP_SESSION", "kde")], Backend::Plain),
            (&[("GNOME_DESKTOP_SESSION_ID", "this-is-deprecated")], Backend::SecretService),
            (&[], Backend::Plain),
        ] {
            assert_eq!(pick(None, vars), want, "{vars:?}");
        }
        assert_eq!(pick(Some("gnome-libsecret"), &[("XDG_CURRENT_DESKTOP", "Hyprland")]), Backend::SecretService);
        assert_eq!(pick(Some("basic"), &[("XDG_CURRENT_DESKTOP", "GNOME")]), Backend::Plain);
    }
}
