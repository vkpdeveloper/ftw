//! Settings > Phone as a remote: the phone remote, Nearby, and Unlock with phone.

use calm_types::bridge::{NearbyKind, NearbyRange, NearbyStatus, OsName};
use calm_ui::kit::Choice;
use calm_ui::{Look, Ui, motion};
use rune::El;

use super::unlock;
use crate::parts::{set, setting_switch, toggle, told_waiting};

fn nearby_words(status: &NearbyStatus) -> String {
    let phone = status.phone_name.as_deref().unwrap_or("Your phone");
    match status.state {
        NearbyKind::Unsupported => status.reason.clone().unwrap_or_else(|| "Nearby is not available on this computer".into()),
        NearbyKind::PhoneOff => "Turn on Nearby on your phone first, in Settings > Computers".into(),
        NearbyKind::Blocked => status.reason.clone().unwrap_or_else(|| "Bluetooth is off on this computer".into()),
        NearbyKind::Listening if status.near => format!("{phone} is near"),
        NearbyKind::Listening => format!("{phone} is not near"),
    }
}

pub fn section(ui: &Ui, look: Look) -> Vec<El> {
    let snap = &ui.snap;
    let settings = &snap.settings;
    let usable = snap.nearby.state != NearbyKind::Unsupported;
    let control = if snap.os == OsName::Darwin {
        "Music, volume, slides and lock. Keys need Accessibility."
    } else {
        "Music, volume, slides and lock"
    };
    let walks = "Lock when my phone walks away";
    let switch = usable.then(|| setting_switch(look, walks, "nearbyLock", settings.nearby_lock));
    let lock = told_waiting(look, !usable, walks, nearby_words(&snap.nearby), switch);
    let mut rows = vec![toggle(look, "Let phone control this computer", "phoneRemote", settings.phone_remote).detail(control).el(), lock];
    if usable && settings.nearby_lock {
        let grace = [Choice::new(15, "15 s"), Choice::new(30, "30 s"), Choice::new(60, "1 min"), Choice::new(120, "2 min")];
        let range = [
            Choice::new(NearbyRange::Close, "Close by"),
            Choice::new(NearbyRange::Room, "Same room"),
            Choice::new(NearbyRange::Any, "In range"),
        ];
        let more = [
            look.row("After").trailing(look.segmented("nearby-grace", "After", settings.nearby_grace_s, grace, |ui, _, seconds| {
                set(ui, "nearbyGraceS", seconds);
            })),
            look.row("Distance").trailing(look.segmented("nearby-range", "Distance", settings.nearby_range, range, |ui, _, range| {
                set(ui, "nearbyRange", range.as_str());
            })),
            look.row("Waits while you type").detail("It never locks while the keyboard or mouse is in use"),
        ];
        rows.extend(more.into_iter().enumerate().map(|(i, row)| motion::row(row.el().key(format!("nearby-{i}")), i)));
    }
    let mut groups = vec![look.group("Phone as a remote", rows)];
    groups.extend(unlock::section(ui, look));
    groups
}
