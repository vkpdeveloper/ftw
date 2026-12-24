//! Settings > Phone as a remote: the phone remote and Nearby (docs/companion-protocol-remote.md).

use std::collections::BTreeMap;

use calm_types::bridge::{NearbyKind, NearbyRange, NearbyStatus, OsName};
use calm_types::{Action, WindowKind};
use calm_ui::kit::Choice;
use calm_ui::{Look, Ui};
use rune::{El, el};
use serde_json::Value;

const GRACE: [(u32, &str); 4] = [(15, "15 s"), (30, "30 s"), (60, "1 min"), (120, "2 min")];
const RANGE: [(NearbyRange, &str); 3] =
    [(NearbyRange::Close, "Close by"), (NearbyRange::Room, "Same room"), (NearbyRange::Any, "In range")];

fn nearby_words(nearby: &NearbyStatus) -> String {
    let because = |other: &str| nearby.reason.clone().unwrap_or_else(|| other.to_owned());
    match nearby.state {
        NearbyKind::Unsupported => because("Nearby is not available on this computer"),
        NearbyKind::PhoneOff => "Turn on Nearby on your phone first, in Settings > Computers".into(),
        NearbyKind::Blocked => because("Bluetooth is off on this computer"),
        NearbyKind::Listening => {
            let name = nearby.phone_name.as_deref().unwrap_or("Your phone");
            format!("{name} is {}near", if nearby.near { "" } else { "not " })
        }
    }
}

fn set(ui: &Ui, key: &str, value: impl Into<Value>) {
    ui.act(WindowKind::Main, Action::SetSettings { patch: BTreeMap::from([(key.to_owned(), value.into())]) });
}

/// The group for the Settings page. The page puts unlocking with the phone right after it.
pub fn phone_control(ui: &Ui, look: Look) -> El {
    let settings = &ui.snap.settings;
    let nearby = &ui.snap.nearby;
    let usable = nearby.state != NearbyKind::Unsupported;
    let (remote, lock) = (settings.phone_remote, settings.nearby_lock);
    let does = if ui.snap.os == OsName::Darwin {
        "Music, volume, slides and lock. Keys need Accessibility."
    } else {
        "Music, volume, slides and lock"
    };
    let switch = |on: bool, label: &str, key: &'static str| {
        look.switch(on, label).key(format!("set-{key}")).on_press(move |ui: &mut Ui| set(ui, key, !on))
    };
    let title = "Let phone control this computer";
    let mut rows = vec![look.row(title).detail(does).trailing(switch(remote, title, "phoneRemote"))];
    let title = "Lock when my phone walks away";
    let walks = look.row(title).detail(nearby_words(nearby)).dim(!usable);
    rows.push(if usable { walks.trailing(switch(lock, title, "nearbyLock")) } else { walks });
    if usable && lock {
        let grace = look.segmented(
            "nearby-grace",
            "After",
            settings.nearby_grace_s,
            GRACE.map(|(value, label)| Choice::new(value, label)),
            |ui, _, seconds| set(ui, "nearbyGraceS", seconds),
        );
        let range = look.segmented(
            "nearby-range",
            "Distance",
            settings.nearby_range,
            RANGE.map(|(value, label)| Choice::new(value, label)),
            |ui, _, range| set(ui, "nearbyRange", range.as_str()),
        );
        rows.push(look.row("After").trailing(el().w(260.0).child(grace.w_full())));
        rows.push(look.row("Distance").trailing(el().w(260.0).child(range.w_full())));
        rows.push(look.row("Waits while you type").detail("It never locks while the keyboard or mouse is in use").dim(true));
    }
    look.group("Phone as a remote", rows)
}
