//! Pairing and picking a phone.

use calm_types::Millis;
use calm_types::bridge::{OsName, PhoneSummary};

/// How long "Looking for phones" may find nothing before the checklist shows.
pub const PAIR_HELP_AFTER_MS: Millis = 20_000;

/// How often the pairing page asks for a fresh look (discovery sweeps and reads the tailnet no faster).
pub const PAIRING_REFRESH_MS: Millis = 15_000;

/// Whether the "Not finding your phone?" checklist is due: nothing found since `since` for long enough.
pub fn pair_help_due(since: Millis, now: Millis, found: usize) -> bool {
    found == 0 && now - since >= PAIR_HELP_AFTER_MS
}

/// One line of the checklist.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PairCheck {
    pub title: &'static str,
    pub sub: Option<String>,
    /// Offers the button that opens the system's Local Network page.
    pub local_network: bool,
}

/// What to check when no phone shows up. The Local Network line is for macOS only.
pub fn pair_checklist(os: OsName, usb_note: Option<&str>) -> Vec<PairCheck> {
    let check = |title, sub: Option<&str>| PairCheck { title, sub: sub.map(str::to_owned), local_network: false };
    let mut checks = vec![
        check("Both on the same Wi-Fi, or both on Tailscale", None),
        check("Pair a computer is open in CalmOS on the phone", Some("It stays open for two minutes")),
    ];
    if os == OsName::Darwin {
        checks.push(PairCheck {
            local_network: true,
            ..check("CalmOS is allowed to find devices on your network", Some("System Settings > Privacy & Security > Local Network"))
        });
    }
    checks.push(check("Or plug the phone in with a USB cable", usb_note));
    checks
}

/// The phone everything acts on: the one the person chose while it is still paired, else the
/// connected one seen last, else the one seen last.
pub fn focused_phone<'a>(phones: &'a [PhoneSummary], chosen: Option<&str>) -> Option<&'a PhoneSummary> {
    if let Some(phone) = phones.iter().find(|phone| Some(phone.id.as_str()) == chosen) {
        return Some(phone);
    }
    // The first of equals, so the order phones were paired in decides.
    phones.iter().rev().max_by_key(|phone| (phone.connected, phone.last_seen.unwrap_or(0)))
}

/// One phone in a "Phone" menu.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PhoneChoice {
    pub id: String,
    pub label: String,
    pub checked: bool,
}

/// The "Phone" menu's rows, only when there is more than one phone to choose from.
pub fn phone_choices(phones: &[PhoneSummary], focused: Option<&str>) -> Vec<PhoneChoice> {
    if phones.len() < 2 {
        return Vec::new();
    }
    let label = |phone: &PhoneSummary| if phone.connected { phone.name.clone() } else { format!("{}, away", phone.name) };
    phones
        .iter()
        .map(|phone| PhoneChoice { id: phone.id.clone(), label: label(phone), checked: Some(phone.id.as_str()) == focused })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn phone(id: &str, connected: bool, last_seen: Millis) -> PhoneSummary {
        let last_seen = Some(last_seen);
        PhoneSummary { id: id.into(), name: format!("Phone {id}"), path: None, last_seen, connected, next_try: None, unshared: None }
    }

    #[test]
    fn the_checklist_waits_20_seconds_of_finding_nothing() {
        assert!(!pair_help_due(0, PAIR_HELP_AFTER_MS - 1, 0));
        assert!(pair_help_due(0, PAIR_HELP_AFTER_MS, 0));
        assert!(!pair_help_due(0, PAIR_HELP_AFTER_MS * 3, 1));
    }

    #[test]
    fn only_the_mac_checklist_offers_local_network_settings() {
        let mac = pair_checklist(OsName::Darwin, Some("Plug it in"));
        assert_eq!(mac.iter().filter(|check| check.local_network).count(), 1);
        assert_eq!(mac.last().unwrap().sub.as_deref(), Some("Plug it in"));
        for os in [OsName::Linux, OsName::Win32] {
            assert!(!pair_checklist(os, None).iter().any(|check| check.local_network));
        }
    }

    #[test]
    fn the_phone_in_use() {
        let phones = [phone("a", false, 300), phone("b", true, 100), phone("c", true, 200)];
        let away = [phone("a", false, 300), phone("b", false, 100), phone("c", false, 300)];
        let id = |phones, chosen| focused_phone(phones, chosen).map(|phone: &PhoneSummary| phone.id.as_str());
        // With no choice, or one since unpaired, the connected phone seen last is used.
        assert_eq!(id(&phones, None), Some("c"));
        assert_eq!(id(&phones, Some("")), Some("c"));
        assert_eq!(id(&phones, Some("gone")), Some("c"));
        assert_eq!(id(&away, None), Some("a"));
        assert_eq!(id(&[], None), None);
        // The chosen phone wins, even while away.
        assert_eq!(id(&phones, Some("a")), Some("a"));
    }

    #[test]
    fn the_phone_menu_shows_only_with_several_phones() {
        let phones = [phone("a", true, 1), phone("b", false, 1)];
        assert_eq!(phone_choices(&phones[..1], Some("a")), []);
        let choice = |id: &str, label: &str, checked| PhoneChoice { id: id.into(), label: label.into(), checked };
        assert_eq!(phone_choices(&phones, Some("b")), [choice("a", "Phone a", false), choice("b", "Phone b, away", true)]);
    }
}
