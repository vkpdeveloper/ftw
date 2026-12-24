//! The status bar drawn over the picture where the phone's own is missing
//! ([`crate::picture::PictureReader::bar`]): where its parts go, its clock, icons and battery. What
//! the phone sends of its bar ([`crate::phone_bar`]) wins; without it, `device.status` and this
//! computer's clock. The shapes are in [`crate::glyphs`].
//!
//! Taps go through it to the phone, and it is not part of the picture, so screenshots and recordings
//! leave it out.

use calm_types::Millis;
use calm_types::bridge::PathKind;
use calm_types::protocol::{DeviceStatus, Notif, Ringer};

use crate::frame::{Rect, Size};
use crate::phone_bar::PhoneBar;
use crate::util::{LocalTime, round};

/// One side of the bar.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Span {
    pub x: f64,
    pub width: f64,
}

/// The drawn bar in a screen, in logical pixels.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct StatusBarLayout {
    pub height: f64,
    /// Where the content's middle sits, down from the top: level with the camera, as on a phone.
    pub mid: f64,
    /// The text size of the clock and the percent, both of medium weight with even digits.
    pub font: f64,
    /// A status icon's size. The consts below are shares of it.
    pub icon: f64,
    /// The clock and the app icons.
    pub left: Span,
    /// The system icons and the battery, flush right.
    pub right: Span,
}

/// Shares of [`StatusBarLayout::icon`]: a system icon, and an app's small icon from the phone.
pub const GLYPH: f64 = 0.92;
/// An app's full icon, for phones that send no small ones, with corners [`APP_RADIUS`] of its side.
pub const APP_ICON: f64 = 0.9;
pub const APP_RADIUS: f64 = 0.28;
/// The dot that says there are more apps.
pub const MORE_DOT: f64 = 0.22;
/// Between the parts on the left, and on the right.
pub const LEFT_GAP: f64 = 0.28;
pub const RIGHT_GAP: f64 = 0.22;
/// More room after the clock, and before the battery.
pub const CLOCK_GAP: f64 = 0.25;
pub const BATTERY_LEAD: f64 = 0.12;
/// Between the network's name and the signal, and the percent and the battery.
pub const CELL_GAP: f64 = 0.08;
pub const BATTERY_GAP: f64 = 0.18;
/// The battery's height; it is 25 wide to 12 high.
pub const BATTERY_HEIGHT: f64 = 0.62;
/// The network's name, semibold, as a share of [`StatusBarLayout::font`].
pub const NETWORK_FONT: f64 = 0.78;

/// The bar in a `screen`, clear of the camera `hole`, `share` of the short side high
/// ([`crate::bar_look::BarLook::share`]). A hole near the middle splits the bar round it; one off to
/// a side pushes that side's content away from it.
pub fn status_bar_layout(screen: Size, hole: Option<Rect>, share: f64) -> StatusBarLayout {
    let short = screen.short().max(1.0);
    let height = round(short * share).max(1.0);
    let pad = round(short * 0.062);
    let gap = round(short * 0.03);
    let icon = round(short * 0.04).max(8.0);
    let half = screen.width / 2.0;
    let mut mid = height / 2.0;
    let mut left = (pad, half - gap);
    let mut right = (half + gap, screen.width - pad);
    if let Some(hole) = hole.filter(|h| h.y < height) {
        mid = (height - icon / 2.0).min(hole.y + hole.height / 2.0);
        let cx = hole.x + hole.width / 2.0;
        if (cx - half).abs() <= screen.width * 0.2 {
            left.1 = hole.x - gap;
            right.0 = hole.right() + gap;
        } else if cx < half {
            left.0 = pad.max(hole.right() + gap);
        } else {
            right.1 = (screen.width - pad).min(hole.x - gap);
        }
    }
    let span = |(from, to): (f64, f64)| Span { x: round(from), width: round(to - from).max(0.0) };
    StatusBarLayout {
        height,
        mid: round(mid),
        font: (round(short * 0.034 * 2.0) / 2.0).max(8.0),
        icon,
        left: span(left),
        right: span(right),
    }
}

/// The bar's clock: the phone's time in the phone's format when it says them, else this computer's
/// (`local`, and whether it is on a 24-hour clock). No AM or PM, as on a phone.
///
/// The phone's zone is not looked up: every phone that sends one also sends its offset, and sends the
/// bar again when either changes.
pub fn bar_clock(now: Millis, local: LocalTime, phone: Option<&PhoneBar>, computer24: bool) -> String {
    let (h, m) = match phone.and_then(|p| p.offset) {
        Some(offset) => {
            let minutes = (now.div_euclid(60_000) + Millis::from(offset)).rem_euclid(24 * 60);
            (minutes / 60, minutes % 60)
        }
        None => (local.hour.into(), local.minute.into()),
    };
    if phone.and_then(|p| p.h24).unwrap_or(computer24) { format!("{h:02}:{m:02}") } else { format!("{}:{m:02}", (h + 11) % 12 + 1) }
}

/// Ms until the clock next turns a minute.
pub const fn until_next_minute(now: Millis) -> Millis {
    60_000 - now.rem_euclid(60_000)
}

/// A system icon on the right of the bar.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum BarIcon {
    Alarm,
    Bluetooth {
        connected: bool,
    },
    Vpn,
    Dnd,
    Vibrate,
    Silent,
    /// `level` 0..=4.
    Wifi {
        level: u8,
    },
    /// The mobile signal, `level` 0..=4, with the network's name before it while mobile data is used.
    Cell {
        level: u8,
        label: Option<String>,
    },
    NoSim,
    Airplane,
}

/// The system icons, left to right as Android puts them. Without the phone's own bar, what `device`
/// tells, and Wi-Fi when the link's `path` runs over this computer's; over any other the phone may be
/// on mobile data.
pub fn bar_icons(phone: Option<&PhoneBar>, device: Option<&DeviceStatus>, path: Option<PathKind>) -> Vec<BarIcon> {
    let on = |of: fn(&PhoneBar) -> Option<bool>| phone.and_then(of) == Some(true);
    let level = |level: i32| level.clamp(0, 4) as u8;
    let ringer = match phone.and_then(|p| p.ringer).or(device.map(|d| d.ringer)) {
        Some(Ringer::Vibrate) => Some(BarIcon::Vibrate),
        Some(Ringer::Silent) => Some(BarIcon::Silent),
        _ => None,
    };
    let wifi = match phone {
        Some(phone) => on(|p| p.wifi).then(|| phone.wifi_level.map_or(4, level)),
        None => (path == Some(PathKind::Lan)).then_some(4),
    };
    let mobile = || {
        let phone = phone?;
        if on(|p| p.airplane) {
            Some(BarIcon::Airplane)
        } else if on(|p| p.no_sim) {
            Some(BarIcon::NoSim)
        } else {
            let label = phone.cell_type.clone().filter(|_| on(|p| p.data));
            phone.cell.map(|cell| BarIcon::Cell { level: level(cell), label })
        }
    };
    [
        on(|p| p.alarm).then_some(BarIcon::Alarm),
        on(|p| p.bluetooth).then(|| BarIcon::Bluetooth { connected: on(|p| p.bt_connected) }),
        on(|p| p.vpn).then_some(BarIcon::Vpn),
        phone.and_then(|p| p.dnd).or(device.map(|d| d.dnd)).unwrap_or(false).then_some(BarIcon::Dnd),
        ringer,
        wifi.map(|level| BarIcon::Wifi { level }),
        mobile(),
    ]
    .into_iter()
    .flatten()
    .collect()
}

/// The battery as the bar shows it: "85%", then its shape ([`crate::glyphs::battery`]).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct BarBattery {
    /// 0..=100.
    pub level: u8,
    pub charging: bool,
}

impl BarBattery {
    /// At 15% and under, unless it charges.
    pub const fn low(self) -> bool {
        !self.charging && self.level <= 15
    }
}

/// The battery: the phone's own bar's, else `device.status`'s.
pub fn bar_battery(phone: Option<&PhoneBar>, device: Option<&DeviceStatus>) -> Option<BarBattery> {
    let level = phone.and_then(|p| p.battery);
    let charging = phone.and_then(|p| p.charging).filter(|_| level.is_some());
    Some(BarBattery {
        level: level.or(device.and_then(|d| d.battery))?.clamp(0, 100) as u8,
        charging: charging.or(device.map(|d| d.charging)).unwrap_or(false),
    })
}

/// The apps with notifications, beside the clock.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct BarApps<'a> {
    /// Package names, newest first.
    pub pkgs: Vec<&'a str>,
    /// More than fit: a dot after them.
    pub more: bool,
    /// Drawn with the small icons the phone sent ([`PhoneBar`]`::icons`), tinted in the bar's ink;
    /// else with the apps' full icons.
    pub small: bool,
}

/// The apps to show, at most four and as many as [`app_icon_room`] allows. The phone's own bar wins;
/// without it, one per app of `notifs`, leaving out silent ones, which a phone keeps out of its bar.
pub fn bar_apps<'a>(phone: Option<&'a PhoneBar>, notifs: impl IntoIterator<Item = &'a Notif>, room: usize) -> BarApps<'a> {
    let mut pkgs: Vec<&str> = Vec::new();
    match phone {
        Some(phone) => {
            let has_icon = |pkg: &&str| phone.icons.as_ref().is_some_and(|icons| icons.contains_key(*pkg));
            pkgs.extend(phone.apps.iter().flatten().map(String::as_str).filter(has_icon));
        }
        None => {
            for n in notifs {
                if !n.silent && !n.pkg.is_empty() && !pkgs.contains(&n.pkg.as_str()) {
                    pkgs.push(&n.pkg);
                }
            }
        }
    }
    let most = room.min(4);
    let more = pkgs.len() > most;
    pkgs.truncate(most);
    BarApps { pkgs, more, small: phone.is_some() }
}

/// How many app icons fit on the left beside the clock `time`, with a dot's room kept.
pub fn app_icon_room(layout: &StatusBarLayout, time: &str) -> usize {
    let clock = time.len() as f64 * layout.font * 0.62;
    let free = layout.left.width - clock - layout.icon;
    (free / (layout.icon * 1.2)).max(0.0) as usize
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use crate::bar_look::STATUS_BAR_SHARE;
    use crate::parts::punch_hole;
    use crate::phone_bar::parse_phone_bar;

    const SCREEN: Size = Size::new(400.0, 889.0);

    fn bar(message: serde_json::Value) -> PhoneBar {
        parse_phone_bar(&message).unwrap()
    }

    fn device(battery: i32, ringer: Ringer, dnd: bool) -> DeviceStatus {
        DeviceStatus { battery: Some(battery), charging: false, ringer, dnd, dnd_sync: None, dnd_show: None }
    }

    fn layout(screen: Size, hole: Option<Rect>) -> StatusBarLayout {
        status_bar_layout(screen, hole, STATUS_BAR_SHARE)
    }

    #[test]
    fn the_bar_keeps_clear_of_the_camera() {
        let hole = punch_hole(SCREEN, false);
        let l = layout(SCREEN, Some(hole));
        assert_eq!(l.height, 30.0);
        assert!(l.left.x > 0.0 && l.left.x + l.left.width < hole.x);
        assert!(l.right.x > hole.right() && l.right.x + l.right.width < SCREEN.width);
        // Level with the camera, and inside the bar.
        assert_eq!(l.mid, round(hole.y + hole.height / 2.0));
        assert!(l.mid + l.icon / 2.0 <= l.height);

        let left = layout(SCREEN, Some(Rect::new(20.0, 12.0, 14.0, 14.0)));
        assert!(left.left.x > 34.0);
        assert_eq!(left.right.x + left.right.width, 375.0);
        let right = layout(SCREEN, Some(Rect::new(360.0, 12.0, 14.0, 14.0)));
        assert!(right.right.x + right.right.width < 360.0);
        assert_eq!(right.left.x, 25.0);
    }

    #[test]
    fn with_no_hole_or_one_below_the_bar_the_sides_meet_in_the_middle() {
        let none = layout(SCREEN, None);
        assert_eq!(layout(SCREEN, Some(Rect::new(193.0, 200.0, 14.0, 14.0))), none);
        assert!(none.left.x + none.left.width < 200.0 && none.right.x > 200.0);
        assert_eq!(none.mid, 15.0);
        assert_eq!(status_bar_layout(SCREEN, None, 0.1).height, 40.0);
        let big = layout(Size::new(600.0, 1333.0), None);
        assert!(big.height > none.height && big.font > none.font && big.icon > none.icon);
    }

    #[test]
    fn the_clock_is_the_phones_when_it_says_it() {
        // 03:41:20 UTC is 09:11 in India; this computer says 21:05.
        let at = 1_797_046_880_000;
        let local = LocalTime { year: 2026, month: 12, day: 12, hour: 21, minute: 5, second: 20 };
        for (phone, computer24, clock) in [
            (Some(json!({ "h24": true, "zone": "Asia/Kolkata", "offset": 330 })), false, "09:11"),
            (Some(json!({ "h24": false, "offset": 330 })), true, "9:11"),
            (Some(json!({ "offset": -300 })), true, "22:41"),
            (Some(json!({ "offset": -221 })), false, "12:00"),
            (Some(json!({})), true, "21:05"),
            (None, false, "9:05"),
        ] {
            let phone = phone.map(bar);
            assert_eq!(bar_clock(at, local, phone.as_ref(), computer24), clock);
        }
        let noon = LocalTime { hour: 12, minute: 30, ..local };
        assert_eq!(bar_clock(at, noon, None, false), "12:30");
        assert_eq!(until_next_minute(at), 40_000);
        assert_eq!(until_next_minute(60_000), 60_000);
    }

    #[test]
    fn icons_in_androids_order() {
        use BarIcon::{Airplane, Alarm, Bluetooth, Cell, Dnd, NoSim, Silent, Vibrate, Vpn, Wifi};
        let all = json!({
            "alarm": true, "bluetooth": true, "btConnected": true, "vpn": true, "dnd": true, "ringer": "silent",
            "wifi": true, "wifiLevel": 2, "cell": 3, "cellType": "LTE", "data": false,
        });
        let quiet = device(80, Ringer::Vibrate, true);
        for (phone, device, path, icons) in [
            (
                Some(all),
                None,
                None,
                vec![Alarm, Bluetooth { connected: true }, Vpn, Dnd, Silent, Wifi { level: 2 }, Cell { level: 3, label: None }],
            ),
            // The network's name shows only while mobile data is in use.
            (Some(json!({ "cell": 4, "cellType": "5G", "data": true })), None, None, vec![Cell { level: 4, label: Some("5G".into()) }]),
            (Some(json!({ "airplane": true, "cell": 3, "wifi": true })), None, None, vec![Wifi { level: 4 }, Airplane]),
            (Some(json!({ "noSim": true })), None, None, vec![NoSim]),
            // The rest from device.status, but Wi-Fi only from the phone's bar.
            (Some(json!({})), Some(&quiet), Some(PathKind::Lan), vec![Dnd, Vibrate]),
            (Some(json!({ "dnd": false, "ringer": "normal" })), Some(&quiet), None, vec![]),
            (None, Some(&quiet), Some(PathKind::Lan), vec![Dnd, Vibrate, Wifi { level: 4 }]),
            (None, None, Some(PathKind::Tailscale), vec![]),
        ] {
            let phone = phone.map(bar);
            assert_eq!(bar_icons(phone.as_ref(), device, path), icons);
        }
    }

    #[test]
    fn the_battery_is_the_phone_bars_first() {
        let status = device(10, Ringer::Normal, false);
        let charging = bar(json!({ "battery": 42, "charging": true }));
        assert_eq!(bar_battery(Some(&charging), Some(&status)), Some(BarBattery { level: 42, charging: true }));
        let low = bar_battery(Some(&bar(json!({}))), Some(&status)).unwrap();
        assert!(low.level == 10 && low.low());
        assert_eq!(bar_battery(None, None), None);
        assert!(BarBattery { level: 15, charging: false }.low());
        assert!(!BarBattery { level: 16, charging: false }.low() && !BarBattery { level: 5, charging: true }.low());
    }

    fn notif(pkg: &str, silent: bool) -> Notif {
        let message = json!({ "key": pkg, "pkg": pkg, "appName": pkg, "title": "", "text": "", "time": 0, "silent": silent });
        serde_json::from_value(message).unwrap()
    }

    #[test]
    fn one_icon_per_app_newest_first_then_a_dot() {
        let notifs = |pkgs: &[&str]| pkgs.iter().map(|p| notif(p.trim_start_matches('~'), p.starts_with('~'))).collect::<Vec<_>>();
        for (posted, room, pkgs, more) in [
            (&["a", "b", "a", "~c", "d"][..], 9, &["a", "b", "d"][..], false),
            (&["a", "b", "c", "d", "e"], 9, &["a", "b", "c", "d"], true),
            (&["a", "b", "c"], 1, &["a"], true),
            (&["a"], 0, &[], true),
            (&[], 0, &[], false),
        ] {
            assert_eq!(bar_apps(None, &notifs(posted), room), BarApps { pkgs: pkgs.to_vec(), more, small: false });
        }
        // The phone's own bar: only apps whose icon came.
        let phone = bar(json!({ "apps": ["c", "b", "a"], "icons": { "a": "AAAA", "c": "CCCC" } }));
        let posted = notifs(&["z"]);
        assert_eq!(bar_apps(Some(&phone), &posted, 4), BarApps { pkgs: vec!["c", "a"], more: false, small: true });
        assert_eq!(bar_apps(Some(&phone), &posted, 1), BarApps { pkgs: vec!["c"], more: true, small: true });
    }

    #[test]
    fn room_beside_the_clock_grows_with_the_screen() {
        let at = |width: f64| {
            let screen = Size::new(width, round(width * 2.22));
            app_icon_room(&layout(screen, Some(punch_hole(screen, false))), "12:34")
        };
        assert!(at(400.0) >= 2 && at(400.0) <= at(800.0));
    }
}
