//! The words of the numbers panel and of Copy stats, from a [`Snapshot`].

use calm_types::bridge::{LivePhone, PathKind, PhoneWifi, TailnetVia};

use crate::diagnostics::{LinkStats, PhoneNet, PhoneNumbers, Radio, Snapshot, StatsSupport, WifiLock};
use crate::util::{one_decimal, round};

/// Shown where a number is not known: a long dash, as the panel has always had.
pub const UNKNOWN: &str = "-";

/// One line of the panel.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct StatsRow {
    pub label: &'static str,
    pub value: String,
}

/// The readout's own medians of the last few clicks, in ms.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct DelayParts {
    pub link: Option<f64>,
    pub phone: Option<f64>,
    pub desktop: Option<f64>,
}

fn known(value: Option<f64>, words: impl Fn(f64) -> String) -> String {
    value.map_or_else(|| UNKNOWN.to_owned(), words)
}

pub(crate) fn ms(value: Option<f64>) -> String {
    known(value, |v| format!("{} ms", round(v)))
}

fn fps(value: Option<f64>) -> String {
    known(value, |v| format!("{} fps", round(v)))
}

fn plural(n: impl std::fmt::Display + Into<f64> + Copy, one: &str) -> String {
    let s = if n.into() == 1.0 { "" } else { "s" };
    format!("{n} {one}{s}")
}

fn count(n: usize, one: &str) -> String {
    plural(n as f64, one)
}

/// Bits a second.
fn bitrate(bits: Option<f64>) -> String {
    known(bits, |b| if b >= 1e6 { format!("{} Mbit/s", one_decimal(b / 1e6)) } else { format!("{} kbit/s", round(b / 1000.0)) })
}

fn bytes(bytes: Option<f64>) -> String {
    const MB: f64 = 1024.0 * 1024.0;
    known(bytes, |b| if b >= MB { format!("{} MB", one_decimal(b / MB)) } else { format!("{} KB", round(b / 1024.0)) })
}

/// The phone encoder's bit rate and frames a second, and for a phone that sends no frames, why: its
/// screen is still, or it holds the picture back.
fn encoder(p: &PhoneNumbers) -> String {
    if p.bitrate.is_none() && p.fps.is_none() {
        return UNKNOWN.to_owned();
    }
    let line = format!("{}, {}", bitrate(p.bitrate), fps(p.fps));
    match (p.held, p.idle_ms) {
        (Some(true), _) => format!("{line}, holding frames back for a key frame"),
        (Some(false), Some(idle)) if idle >= 1000.0 && p.fps.is_some_and(|fps| fps < 1.0) => {
            format!("{line}, screen still for {} s", round(idle / 1000.0))
        }
        _ => line,
    }
}

fn network(net: Option<PhoneNet>, rssi: Option<f64>) -> String {
    match (net, rssi) {
        (None, _) => UNKNOWN.to_owned(),
        (Some(PhoneNet::Wifi), None) => "Wi-Fi".to_owned(),
        (Some(PhoneNet::Wifi), Some(rssi)) => format!("Wi-Fi, {} dBm", round(rssi)),
        (Some(PhoneNet::Mobile), _) => "mobile data, not Wi-Fi".to_owned(),
        (Some(PhoneNet::Other), _) => "no Wi-Fi".to_owned(),
    }
}

/// A press's round trip right after video and after a pause, with how many of each.
fn link_split(l: &LinkStats) -> String {
    if l.awake_count + l.pause_count == 0 {
        return UNKNOWN.to_owned();
    }
    let part = |value, n, what| if n > 0 { format!("{} {what} ({n})", ms(value)) } else { format!("{UNKNOWN} {what}") };
    format!("{}, {}", part(l.awake, l.awake_count, "right after video"), part(l.pause, l.pause_count, "after a pause"))
}

/// Whether the phone keeps its Wi-Fi awake, and its lock. The panel is read with the pointer off the
/// phone screen, when the phone has stopped, so the nudges that arrived say whether it did at all.
fn radio(radio: Option<Radio>, nudges: Option<f64>) -> String {
    let Some(radio) = radio else { return UNKNOWN.to_owned() };
    let awake = match nudges {
        _ if radio.nudge => "kept awake".to_owned(),
        None => "not kept awake".to_owned(),
        Some(n) if n > 0.0 => format!("kept awake while controlled ({n} nudges), not now"),
        Some(_) => "not kept awake (no nudges arrived)".to_owned(),
    };
    let lock = match radio.lock {
        WifiLock::LowLatency if radio.in_front == Some(false) => "low-latency lock held, unused while CalmOS is not in front",
        WifiLock::LowLatency => "low-latency lock held",
        WifiLock::HighPerf => "high-performance lock held",
        WifiLock::None => "no Wi-Fi lock",
    };
    format!("{awake}, {lock}")
}

/// What is known of the route to the phone.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct RouteFacts {
    pub relayed: bool,
    /// From an older phone: Tailscale reaches it directly on this computer's network.
    pub tailnet_on_lan: bool,
    pub tailnet_via: Option<TailnetVia>,
    pub phone_wifi: Option<PhoneWifi>,
    pub lan_refused: bool,
    pub route_held: bool,
}

impl RouteFacts {
    pub fn of(phone: &LivePhone) -> Self {
        Self {
            relayed: phone.relayed == Some(true),
            tailnet_on_lan: phone.tailnet_on_lan == Some(true),
            tailnet_via: phone.tailnet_via,
            phone_wifi: phone.phone_wifi,
            lan_refused: phone.lan_refused == Some(true),
            route_held: phone.route_held == Some(true),
        }
    }
}

/// How the session runs: "Same Wi-Fi, direct", and over Tailscale how it reaches the phone and where
/// the phone's own Wi-Fi is, which tells a phone that is near from one that is not.
pub fn route_line(path: PathKind, facts: RouteFacts) -> String {
    match path {
        PathKind::Usb => return "USB cable".to_owned(),
        PathKind::Lan => return "Same Wi-Fi, direct".to_owned(),
        PathKind::Relay => return "Relay".to_owned(),
        PathKind::Tailscale => {}
    }
    let via = if facts.relayed { Some(TailnetVia::Relay) } else { facts.tailnet_via.or(facts.tailnet_on_lan.then_some(TailnetVia::Lan)) };
    let how = match via {
        Some(TailnetVia::Relay) => "Tailscale, relayed",
        Some(TailnetVia::Lan) => "Tailscale, direct on this network",
        Some(TailnetVia::Private) => "Tailscale, direct over another local network",
        Some(TailnetVia::Internet) => "Tailscale, direct over the internet",
        Some(TailnetVia::Unknown) => "Tailscale (Tailscale did not say how)",
        None => "Tailscale, direct",
    };
    let place = match facts.phone_wifi {
        Some(PhoneWifi::Here) if facts.lan_refused => "the phone is on this Wi-Fi but did not answer there",
        Some(PhoneWifi::Here) if facts.route_held => "the phone is on this Wi-Fi; moving there once the share ends",
        Some(PhoneWifi::Here) => "the phone is on this Wi-Fi",
        Some(PhoneWifi::Elsewhere) => "the phone is on another Wi-Fi",
        Some(PhoneWifi::None) => "the phone is not on Wi-Fi",
        None => return how.to_owned(),
    };
    format!("{how}; {place}")
}

/// The panel's lines. `route` is [`route_line`]'s, while connected.
pub fn stats_rows(s: &Snapshot, delay: DelayParts, route: Option<&str>) -> Vec<StatsRow> {
    let c = &s.clicks;
    let p = &s.phone;
    let clicks = match c.count {
        0 => UNKNOWN.to_owned(),
        n => format!("{} median, {} p95 ({})", ms(c.median), ms(c.p95), count(n, "click")),
    };
    let idle = match c.idle_count {
        0 => UNKNOWN.to_owned(),
        n => format!("{} median, last {} ({})", ms(c.idle_median), ms(c.idle_last), count(n, "tap")),
    };
    let decoded = known(s.decoded, |_| {
        let peak = s.queue_peak.map(|peak| format!(", peak {peak}")).unwrap_or_default();
        format!("{}, queue {}{peak}", fps(s.decoded), s.queue)
    });
    [
        ("Route", route.unwrap_or(UNKNOWN).to_owned()),
        ("Click to picture", clicks),
        ("First tap after idle", idle),
        ("Link round trip", ms(delay.link)),
        ("Round trip, split", link_split(&s.links)),
        ("Phone and video (estimate)", ms(delay.phone)),
        ("This computer (decode and draw)", ms(delay.desktop)),
        ("Video received", bitrate(s.received)),
        ("Decoded", decoded),
        ("Dropped here", format!("{}, {} asked", count(s.skipped, "frame"), count(s.key_asks, "key frame"))),
        ("Phone encoder", encoder(p)),
        ("Dropped on the phone", known(p.dropped, |n| plural(n, "frame"))),
        ("Waiting for ack", bytes(p.unacked)),
        ("Phone network", network(p.net, p.rssi)),
        ("Phone Wi-Fi", radio(p.radio, p.nudges)),
    ]
    .into_iter()
    .map(|(label, value)| StatsRow { label, value })
    .collect()
}

/// The rows as plain text to copy, with a line on a phone that sends no numbers of its own.
pub fn stats_text(rows: &[StatsRow], support: StatsSupport) -> String {
    let mut lines = vec!["Phone screen stats".to_owned()];
    lines.extend(rows.iter().map(|r| format!("{}: {}", r.label, r.value)));
    if support == StatsSupport::No {
        lines.push("The phone does not send its own numbers (an older CalmOS).".to_owned());
    }
    lines.join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::diagnostics::{MirrorDiagnostics, PhoneStats};

    fn value(s: &Snapshot, label: &str) -> String {
        stats_rows(s, DelayParts::default(), None).into_iter().find(|r| r.label == label).unwrap().value
    }

    #[test]
    fn nothing_yet_shows_unknowns_not_zeros() {
        for row in stats_rows(&Snapshot::default(), DelayParts::default(), None) {
            let expected = if row.label == "Dropped here" { "0 frames, 0 key frames asked" } else { UNKNOWN };
            assert_eq!(row.value, expected, "{}", row.label);
        }
    }

    #[test]
    fn this_computers_lines() {
        let mut d = MirrorDiagnostics::default();
        for (ms, idle) in [(40.0, false), (60.0, false), (150.0, true)] {
            d.click(ms, idle);
        }
        d.link(8.0, true);
        let s = Snapshot { received: Some(4e6), decoded: Some(50.0), queue_peak: Some(3.0), skipped: 2, key_asks: 1, ..d.snapshot(0) };
        for (label, expected) in [
            ("Click to picture", "60 ms median, 150 ms p95 (3 clicks)"),
            ("First tap after idle", "150 ms median, last 150 ms (1 tap)"),
            ("Round trip, split", "8 ms right after video (1), - after a pause"),
            ("Video received", "4.0 Mbit/s"),
            ("Decoded", "50 fps, queue 0, peak 3"),
            ("Dropped here", "2 frames, 1 key frame asked"),
        ] {
            assert_eq!(value(&s, label), expected);
        }
        d.link(12.0, true);
        d.link(90.0, false);
        d.link(-1.0, false);
        d.link(f64::NAN, true);
        assert_eq!(value(&d.snapshot(0), "Round trip, split"), "10 ms right after video (2), 90 ms after a pause (1)");
        let rows = stats_rows(&s, DelayParts { link: Some(12.4), ..DelayParts::default() }, Some("USB cable"));
        assert_eq!((rows[0].value.as_str(), rows[3].value.as_str()), ("USB cable", "12 ms"));
    }

    #[test]
    fn the_phones_encoder_says_why_no_frames_come() {
        let encoder = |bitrate, frames, idle_ms, held| {
            let mut d = MirrorDiagnostics::default();
            d.phone_stats(PhoneStats { bitrate, frames: Some(frames), ms: Some(2000.0), idle_ms, held, ..PhoneStats::default() }, 0);
            value(&d.snapshot(0), "Phone encoder")
        };
        let slow = Some(500_000.0);
        assert_eq!(encoder(slow, 0.0, Some(12_400.0), Some(false)), "500 kbit/s, 0 fps, screen still for 12 s");
        assert_eq!(encoder(slow, 0.0, Some(900.0), Some(true)), "500 kbit/s, 0 fps, holding frames back for a key frame");
        assert_eq!(encoder(slow, 60.0, Some(10.0), Some(false)), "500 kbit/s, 30 fps");
        assert_eq!(encoder(slow, 0.0, None, None), "500 kbit/s, 0 fps");
        assert_eq!(encoder(None, 60.0, None, None), "-, 30 fps");
    }

    #[test]
    fn whether_the_phone_keeps_its_wifi_awake() {
        for (nudge, lock, in_front, nudges, line) in [
            (true, WifiLock::LowLatency, Some(false), None, "kept awake, low-latency lock held, unused while CalmOS is not in front"),
            (false, WifiLock::LowLatency, Some(true), None, "not kept awake, low-latency lock held"),
            (false, WifiLock::HighPerf, None, None, "not kept awake, high-performance lock held"),
            (false, WifiLock::None, None, Some(412.0), "kept awake while controlled (412 nudges), not now, no Wi-Fi lock"),
            (false, WifiLock::None, None, Some(0.0), "not kept awake (no nudges arrived), no Wi-Fi lock"),
            (true, WifiLock::None, None, Some(412.0), "kept awake, no Wi-Fi lock"),
        ] {
            assert_eq!(radio(Some(Radio { nudge, lock, in_front }), nudges), line);
        }
    }

    #[test]
    fn networks_rates_and_sizes() {
        assert_eq!(network(Some(PhoneNet::Wifi), Some(-61.0)), "Wi-Fi, -61 dBm");
        assert_eq!(network(Some(PhoneNet::Wifi), None), "Wi-Fi");
        assert_eq!(network(Some(PhoneNet::Mobile), None), "mobile data, not Wi-Fi");
        assert_eq!(network(Some(PhoneNet::Other), None), "no Wi-Fi");
        assert_eq!(bitrate(Some(800_000.0)), "800 kbit/s");
        assert_eq!(bitrate(Some(12_345_678.0)), "12.3 Mbit/s");
        assert_eq!(bytes(Some(512.0)), "1 KB");
        assert_eq!(bytes(Some(3.0 * 1024.0 * 1024.0)), "3.0 MB");
    }

    #[test]
    fn how_the_session_reaches_the_phone() {
        let none = RouteFacts::default();
        let via = |via| RouteFacts { tailnet_via: Some(via), ..none };
        assert_eq!(route_line(PathKind::Usb, none), "USB cable");
        // The same Wi-Fi says nothing more.
        assert_eq!(route_line(PathKind::Lan, RouteFacts { phone_wifi: Some(PhoneWifi::Here), ..none }), "Same Wi-Fi, direct");
        let here = RouteFacts { phone_wifi: Some(PhoneWifi::Here), ..via(TailnetVia::Lan) };
        for (facts, line) in [
            (none, "Tailscale, direct"),
            (RouteFacts { relayed: true, tailnet_on_lan: true, ..none }, "Tailscale, relayed"),
            (RouteFacts { tailnet_on_lan: true, ..none }, "Tailscale, direct on this network"),
            (via(TailnetVia::Private), "Tailscale, direct over another local network"),
            (via(TailnetVia::Unknown), "Tailscale (Tailscale did not say how)"),
            (
                RouteFacts { phone_wifi: Some(PhoneWifi::Elsewhere), ..via(TailnetVia::Internet) },
                "Tailscale, direct over the internet; the phone is on another Wi-Fi",
            ),
            (
                RouteFacts { phone_wifi: Some(PhoneWifi::None), ..via(TailnetVia::Internet) },
                "Tailscale, direct over the internet; the phone is not on Wi-Fi",
            ),
            (here, "Tailscale, direct on this network; the phone is on this Wi-Fi"),
            (
                RouteFacts { lan_refused: true, ..here },
                "Tailscale, direct on this network; the phone is on this Wi-Fi but did not answer there",
            ),
            (
                RouteFacts { route_held: true, ..here },
                "Tailscale, direct on this network; the phone is on this Wi-Fi; moving there once the share ends",
            ),
        ] {
            assert_eq!(route_line(PathKind::Tailscale, facts), line);
        }
    }

    #[test]
    fn copied_as_plain_lines() {
        let rows = [StatsRow { label: "Route", value: "Relay".into() }];
        assert_eq!(stats_text(&rows, StatsSupport::Yes), "Phone screen stats\nRoute: Relay");
        assert!(stats_text(&[], StatsSupport::No).ends_with("The phone does not send its own numbers (an older CalmOS)."));
    }
}
