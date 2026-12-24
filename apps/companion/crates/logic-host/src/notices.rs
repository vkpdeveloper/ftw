//! CalmOS's own notices: when the phone's comings and goings and its battery are worth one, and what
//! they say.

use calm_logic::time::Local;
use calm_types::Millis;
use calm_types::bridge::{OsName, PathKind};
use calm_types::protocol::DeviceStatus;

use crate::clock::until;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Notice {
    pub title: String,
    /// Empty for a notice of one line.
    pub body: String,
}

impl Notice {
    pub fn new(title: impl Into<String>, body: impl Into<String>) -> Self {
        Self { title: title.into(), body: body.into() }
    }
}

/// Away at least this long before a reconnect is worth a notice.
pub const BACK_AFTER_MS: Millis = 60 * 60_000;

#[derive(Clone, Copy, Debug)]
pub struct ConnectContext {
    /// This session came straight from pairing.
    pub just_paired: bool,
    /// When the last session in this run ended; `None` when there was none.
    pub away_since: Option<Millis>,
    /// Away periods that began before this (the computer slept) stay quiet.
    pub quiet_before: Millis,
    pub now: Millis,
}

/// What to say when a phone connects. Phones drop and rejoin Wi-Fi all day and the header dot already
/// shows it, so only the first connect after pairing and a return after an hour or more get a notice.
pub fn connect_notice(name: &str, path: Option<PathKind>, context: ConnectContext, local: &Local) -> Option<Notice> {
    if context.just_paired {
        let over = match path {
            Some(PathKind::Usb) => "Over the USB cable",
            Some(PathKind::Tailscale) => "Over Tailscale",
            Some(PathKind::Relay) => "Over the relay",
            Some(PathKind::Lan) | None => "On the same Wi-Fi",
        };
        return Some(Notice::new(format!("{name} connected"), over));
    }
    let away = back_from(context)?;
    let time = local.hour_minute(away);
    let since = if local.date(away) == local.date(context.now) { time } else { format!("{} {time}", local.weekday_short(away)) };
    Some(Notice::new(format!("{name} is back"), format!("Away since {since}")))
}

/// When a long away that just ended began: an hour or more, while this computer was awake.
pub fn back_from(context: ConnectContext) -> Option<Millis> {
    context.away_since.filter(|away| !context.just_paired && *away >= context.quiet_before && context.now - away >= BACK_AFTER_MS)
}

/// The phone's battery is low at or under this, as a percent.
const BATTERY_LOW_AT: i32 = 15;
/// A low battery is told again only after the phone climbs back to this.
const LOW_AGAIN_AT: i32 = 20;
/// A full charge is told again only after the phone drops to this.
const FULL_AGAIN_AT: i32 = 95;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum BatteryMoment {
    Low,
    Full,
}

/// Follows one phone's battery and says when it just crossed into low (unplugged, at or under 15%) or
/// full (plugged in at 100%). Each is told once, then waits until the level has moved well away, so a
/// battery that wavers around the line stays quiet. The first status only sets the starting point: a
/// phone that connects already low is not a crossing.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct BatteryWatch(Option<Armed>);

/// Which moments can still be told.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Armed {
    low: bool,
    full: bool,
}

impl BatteryWatch {
    pub fn next(&mut self, device: &DeviceStatus) -> Option<BatteryMoment> {
        let level = device.battery?.clamp(0, 100);
        let Some(armed) = &mut self.0 else {
            self.0 = Some(Armed { low: level > BATTERY_LOW_AT, full: level < 100 });
            return None;
        };
        let mut moment = None;
        if armed.low && !device.charging && level <= BATTERY_LOW_AT {
            armed.low = false;
            moment = Some(BatteryMoment::Low);
        } else if level >= LOW_AGAIN_AT {
            armed.low = true;
        }
        if armed.full && device.charging && level >= 100 {
            armed.full = false;
            moment = Some(BatteryMoment::Full);
        } else if level <= FULL_AGAIN_AT {
            armed.full = true;
        }
        moment
    }
}

/// What a battery moment says, with the phone's own name.
pub fn battery_notice(moment: BatteryMoment, name: &str, level: i32) -> Notice {
    let title = match moment {
        BatteryMoment::Low => format!("{name} is at {level}%"),
        BatteryMoment::Full => format!("{name} is charged"),
    };
    Notice::new(title, "")
}

/// Said once, the first time the main window is closed: CalmOS keeps running where its icon is, and is
/// quit from there.
pub fn still_running_notice(os: OsName) -> Notice {
    let place = if os == OsName::Darwin { "the menu bar" } else { "the system tray" };
    Notice::new(format!("CalmOS is still running in {place}"), "Quit it from there.")
}

/// The pause shortcut started a pause that ends at `end`, or ended one (`None`).
pub fn pause_notice(end: Option<Millis>, now: Millis, local: &Local) -> Notice {
    match end {
        Some(end) => Notice::new(format!("Notifications paused until {}", until(local, end, now)), "Press the shortcut again to resume."),
        None => Notice::new("Notifications back on", "Banners from your phone show here again."),
    }
}

/// The deep mode shortcut started it for `minutes`.
pub fn deep_started_notice(minutes: u32, now: Millis, local: &Local) -> Notice {
    let end = now + Millis::from(minutes) * 60_000;
    Notice::new(format!("Deep mode on for {minutes} min"), format!("Until {}.", until(local, end, now)))
}

/// The deep mode shortcut found it on already.
pub fn deep_already_notice(ends_at: Option<Millis>, phone: &str, now: Millis, local: &Local) -> Notice {
    let body = ends_at.map_or_else(|| format!("On {phone}."), |end| format!("Until {}.", until(local, end, now)));
    Notice::new("Deep mode is already on", body)
}

/// Deep mode ended with `held_back` notifications that showed no banner meanwhile.
pub fn deep_ended_notice(held_back: usize) -> Option<Notice> {
    let notifications = if held_back == 1 { "notification" } else { "notifications" };
    (held_back > 0).then(|| Notice::new("Deep mode ended", format!("{held_back} {notifications} came in.")))
}

#[cfg(test)]
mod tests {
    use super::*;
    use calm_logic::time::{fix, local};
    use calm_types::protocol::Ringer;

    #[test]
    fn only_a_new_phone_and_a_return_after_an_hour_awake_are_news() {
        let _fixed = fix("en-US", "Asia/Kolkata");
        let here = local();
        let now = here.moment(2026, 11, 11, 21, 41);
        let said = |just_paired, away_since: Option<Millis>, quiet_before, path| {
            connect_notice("Pixel 9", Some(path), ConnectContext { just_paired, away_since, quiet_before, now }, &here)
                .map(|n| (n.title, n.body))
        };
        let at = |day, hour, minute| Some(here.moment(2026, 11, day, hour, minute));
        let back = |since: &str| Some(("Pixel 9 is back".to_owned(), format!("Away since {since}")));
        for (just_paired, away, quiet_before, want) in [
            (false, None, 0, None),
            (false, Some(now - 5 * 60_000), 0, None),
            (false, Some(now - BACK_AFTER_MS + 1000), 0, None),
            (false, at(11, 18, 12), 0, back("6:12 PM")),
            (false, at(10, 18, 12), 0, back("Tue 6:12 PM")),
            // Dropped while the computer slept.
            (false, at(11, 18, 12), at(11, 18, 13).unwrap(), None),
            (true, at(11, 18, 12), 0, Some(("Pixel 9 connected".to_owned(), "Over Tailscale".to_owned()))),
        ] {
            assert_eq!(said(just_paired, away, quiet_before, PathKind::Tailscale), want);
        }
    }

    #[test]
    fn a_battery_moment_is_told_once_until_the_level_moves_well_away() {
        use BatteryMoment::{Full, Low};
        for (steps, told) in [
            // The first status only sets where it starts.
            (&[(10, false), (9, false)][..], &[None, None][..]),
            (&[(100, true)], &[None]),
            (&[(17, false), (15, false), (16, false), (15, false), (14, false)], &[None, Some(Low), None, None, None]),
            (&[(16, false), (15, false), (20, true), (16, false), (15, false)], &[None, Some(Low), None, None, Some(Low)]),
            // Not while charging; told once it is unplugged.
            (&[(16, true), (14, true), (14, false)], &[None, None, Some(Low)]),
            (
                &[(98, true), (100, true), (99, true), (100, true), (95, false), (100, true)],
                &[None, Some(Full), None, None, None, Some(Full)],
            ),
        ] {
            let mut watch = BatteryWatch::default();
            let status = |(battery, charging)| DeviceStatus {
                battery: Some(battery),
                charging,
                ringer: Ringer::Normal,
                dnd: false,
                dnd_sync: None,
                dnd_show: None,
            };
            let moments: Vec<_> = steps.iter().map(|step| watch.next(&status(*step))).collect();
            assert_eq!(moments, told, "{steps:?}");
        }
    }

    #[test]
    fn deep_modes_end_counts_what_came_in() {
        let body = |count| deep_ended_notice(count).map(|n| n.body);
        assert_eq!([body(0), body(1), body(2)], [None, Some("1 notification came in.".into()), Some("2 notifications came in.".into())]);
    }
}
