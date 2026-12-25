//! The numbers behind the delay readout, for the panel that opens from it and for Copy stats
//! ([`crate::stats_text`]). The window feeds [`MirrorDiagnostics`] as video arrives, decodes and is
//! dropped, and as clicks are timed. It exists only while the readout shows.
//!
//! Some of them tell a slow link from a phone whose Wi-Fi dozes: a press's round trip right after
//! video arrived (its Wi-Fi was awake) apart from one after a pause, and what the phone says of
//! keeping its Wi-Fi awake.

use std::collections::VecDeque;

use calm_types::Millis;
use serde_json::Value;

use crate::util::{flag, number, text};

/// Clicks the panel takes the median and p95 of.
pub const CLICK_LOG: usize = 100;
/// No input for this long makes the next click a first tap after idle, which a phone and its Wi-Fi
/// that rested answer slower.
pub const IDLE_MS: Millis = 5000;
/// Rates are taken over this window, but never over less than [`MIN_COVERED_MS`].
const RATE_WINDOW_MS: Millis = 2000;
const MIN_COVERED_MS: Millis = 500;
/// The phone sends its numbers every 2 s while asked; older than this, it stopped.
pub const PHONE_STATS_STALE_MS: Millis = 6000;

fn sorted(values: impl IntoIterator<Item = f64>) -> Vec<f64> {
    let mut values: Vec<_> = values.into_iter().filter(|v| v.is_finite()).collect();
    values.sort_by(f64::total_cmp);
    values
}

/// The `p` percentile (0..=100) by nearest rank.
pub(crate) fn percentile(values: impl IntoIterator<Item = f64>, p: f64) -> Option<f64> {
    let sorted = sorted(values);
    let rank = (p / 100.0 * sorted.len() as f64).ceil() as usize;
    sorted.get(rank.saturating_sub(1)).copied()
}

fn median(values: impl IntoIterator<Item = f64>) -> Option<f64> {
    let sorted = sorted(values);
    let upper = *sorted.get(sorted.len() / 2)?;
    Some(if sorted.len() % 2 == 1 { upper } else { f64::midpoint(sorted[sorted.len() / 2 - 1], upper) })
}

/// Adds a time to a list kept to the newest `keep`.
pub(crate) fn keep_newest<T>(list: &mut VecDeque<T>, value: T, keep: usize) {
    list.push_back(value);
    if list.len() > keep {
        list.pop_front();
    }
}

/// Click to picture times, in ms.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct ClickStats {
    pub median: Option<f64>,
    pub p95: Option<f64>,
    pub count: usize,
    /// First taps after idle, which count in the whole too.
    pub idle_median: Option<f64>,
    pub idle_last: Option<f64>,
    pub idle_count: usize,
}

/// Press round trips, in ms.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct LinkStats {
    /// Presses sent right after video arrived.
    pub awake: Option<f64>,
    pub awake_count: usize,
    /// Presses sent after a pause in the video.
    pub pause: Option<f64>,
    pub pause_count: usize,
}

/// Amounts over the last [`RATE_WINDOW_MS`].
#[derive(Clone, Debug, Default)]
struct Window {
    items: VecDeque<(Millis, f64)>,
    first: Option<Millis>,
}

impl Window {
    fn add(&mut self, at: Millis, value: f64) {
        self.first.get_or_insert(at);
        self.items.push_back((at, value));
        while self.items.front().is_some_and(|(t, _)| *t <= at - RATE_WINDOW_MS) {
            self.items.pop_front();
        }
    }

    fn recent(&self, now: Millis) -> impl Iterator<Item = f64> {
        self.items.iter().filter(move |(at, _)| *at > now - RATE_WINDOW_MS).map(|(_, value)| *value)
    }

    /// The sum a second; `None` before anything came. Early on, over the time since the first.
    fn per_second(&self, now: Millis) -> Option<f64> {
        let covered = (now - self.first?).clamp(MIN_COVERED_MS, RATE_WINDOW_MS);
        Some(self.recent(now).sum::<f64>() * 1000.0 / covered as f64)
    }

    fn max(&self, now: Millis) -> Option<f64> {
        self.recent(now).reduce(f64::max)
    }
}

/// The network the phone is on.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PhoneNet {
    Wifi,
    Mobile,
    Other,
}

/// The strongest Wi-Fi lock the phone holds.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum WifiLock {
    None,
    HighPerf,
    LowLatency,
}

/// One `screen.stats`: every number may be missing, so read it with [`PhoneStats::parse`].
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct PhoneStats {
    /// Bits a second the encoder runs at now.
    pub bitrate: Option<f64>,
    /// Frames out of the encoder in the `ms` since the last.
    pub frames: Option<f64>,
    /// Frames held back for a slow link in that time.
    pub dropped: Option<f64>,
    pub ms: Option<f64>,
    /// Video bytes waiting for this computer's ack now.
    pub unacked: Option<f64>,
    /// The phone keeps its Wi-Fi awake now, sending `screen.nudge`.
    pub nudge: Option<bool>,
    pub wifi_lock: Option<WifiLock>,
    /// CalmOS is in front on the phone with its screen on, which the low-latency lock needs.
    pub in_front: Option<bool>,
    pub net: Option<PhoneNet>,
    /// Its Wi-Fi signal in dBm.
    pub rssi: Option<f64>,
    /// How long its encoder has given no frame.
    pub idle_ms: Option<f64>,
    /// It holds frames back now: behind, or waiting for a key frame.
    pub held: Option<bool>,
    /// Added on this computer: `screen.nudge` messages that arrived since the last `screen.stats`.
    pub nudges_seen: Option<f64>,
}

impl PhoneStats {
    /// Reads a `screen.stats`, leaving out what is not a number 0 or more. `None` for no message.
    pub fn parse(message: &Value) -> Option<Self> {
        message.as_object()?;
        let count = |key| number(message, key).filter(|v| *v >= 0.0);
        let lock = |locks: &Vec<Value>| {
            let held = |name: &str| locks.iter().any(|l| l == name);
            if held("lowLatency") {
                WifiLock::LowLatency
            } else if held("highPerf") {
                WifiLock::HighPerf
            } else {
                WifiLock::None
            }
        };
        Some(Self {
            bitrate: count("bitrate"),
            frames: count("frames"),
            dropped: count("dropped"),
            ms: count("ms"),
            unacked: count("unacked"),
            nudge: flag(message, "nudge"),
            wifi_lock: message.get("wifiLock").and_then(Value::as_array).map(lock),
            in_front: flag(message, "inFront"),
            net: text(message, "net").filter(|net| !net.is_empty()).map(|net| match net {
                "wifi" => PhoneNet::Wifi,
                "mobile" => PhoneNet::Mobile,
                _ => PhoneNet::Other,
            }),
            rssi: number(message, "rssi").filter(|v| (-127.0..0.0).contains(v)),
            idle_ms: count("idleMs"),
            held: flag(message, "held"),
            nudges_seen: count("nudgesSeen"),
        })
    }
}

/// Whether the phone sends `screen.stats`.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum StatsSupport {
    #[default]
    Unknown,
    /// An older phone.
    No,
    Yes,
}

/// What the phone says of keeping its Wi-Fi awake.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Radio {
    pub nudge: bool,
    pub lock: WifiLock,
    pub in_front: Option<bool>,
}

/// The phone's side of a snapshot; `None` for what it does not say, or stopped saying.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct PhoneNumbers {
    pub support: StatsSupport,
    pub bitrate: Option<f64>,
    pub fps: Option<f64>,
    /// Frames the phone held back since the panel asked.
    pub dropped: Option<f64>,
    pub unacked: Option<f64>,
    pub radio: Option<Radio>,
    /// `screen.nudge` messages that arrived since the panel asked.
    pub nudges: Option<f64>,
    pub net: Option<PhoneNet>,
    pub rssi: Option<f64>,
    pub idle_ms: Option<f64>,
    pub held: Option<bool>,
}

/// The numbers at one moment.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Snapshot {
    pub clicks: ClickStats,
    pub links: LinkStats,
    /// Video bits a second received here.
    pub received: Option<f64>,
    /// Frames a second decoded here.
    pub decoded: Option<f64>,
    /// The decoder's queue now, and its largest lately.
    pub queue: usize,
    pub queue_peak: Option<f64>,
    /// Frames skipped here to catch up or while waiting for a key frame.
    pub skipped: usize,
    /// Key frames asked of the phone.
    pub key_asks: usize,
    pub phone: PhoneNumbers,
}

/// Gathers the numbers; all times are ms on one clock.
#[derive(Clone, Debug, Default)]
pub struct MirrorDiagnostics {
    clicks: VecDeque<f64>,
    idle_clicks: VecDeque<f64>,
    links_awake: VecDeque<f64>,
    links_pause: VecDeque<f64>,
    bytes: Window,
    frames: Window,
    queues: Window,
    queue: usize,
    skipped: usize,
    key_asks: usize,
    support: StatsSupport,
    phone: Option<(Millis, PhoneStats)>,
    phone_dropped: Option<f64>,
    nudges: Option<f64>,
}

impl MirrorDiagnostics {
    /// A click showed after `total` ms; `idle` when none came for [`IDLE_MS`] before it.
    pub fn click(&mut self, total: f64, idle: bool) {
        if total.is_finite() && total >= 0.0 {
            keep_newest(&mut self.clicks, total, CLICK_LOG);
            if idle {
                keep_newest(&mut self.idle_clicks, total, CLICK_LOG);
            }
        }
    }

    /// A press's round trip; `awake` when it was sent right after video arrived.
    pub fn link(&mut self, ms: f64, awake: bool) {
        if ms.is_finite() && ms >= 0.0 {
            keep_newest(if awake { &mut self.links_awake } else { &mut self.links_pause }, ms, CLICK_LOG);
        }
    }

    /// Video bytes came in.
    pub fn received(&mut self, bytes: usize, now: Millis) {
        self.bytes.add(now, bytes as f64);
    }

    /// A picture came out of the decoder.
    pub fn decoded(&mut self, now: Millis) {
        self.frames.add(now, 1.0);
    }

    /// A frame went into the decoder, with `size` in its queue.
    pub fn queued(&mut self, size: usize, now: Millis) {
        self.queue = size;
        self.queues.add(now, size as f64);
    }

    /// A frame was skipped here: the decoder was behind or waited for a key frame.
    pub fn skip(&mut self) {
        self.skipped += 1;
    }

    /// A key frame was asked of the phone.
    pub fn asked_key(&mut self) {
        self.key_asks += 1;
    }

    /// What the phone answered to being asked for its numbers.
    pub fn phone_support(&mut self, yes: bool) {
        self.support = if yes { StatsSupport::Yes } else { StatsSupport::No };
    }

    /// The phone's numbers came.
    pub fn phone_stats(&mut self, stats: PhoneStats, now: Millis) {
        let add = |total: &mut Option<f64>, more: Option<f64>| {
            if let Some(more) = more {
                *total = Some(total.unwrap_or(0.0) + more);
            }
        };
        self.support = StatsSupport::Yes;
        self.phone = Some((now, stats));
        add(&mut self.phone_dropped, stats.dropped);
        add(&mut self.nudges, stats.nudges_seen);
    }

    pub fn snapshot(&self, now: Millis) -> Snapshot {
        let all = |list: &VecDeque<f64>| list.clone();
        Snapshot {
            clicks: ClickStats {
                median: median(all(&self.clicks)),
                p95: percentile(all(&self.clicks), 95.0),
                count: self.clicks.len(),
                idle_median: median(all(&self.idle_clicks)),
                idle_last: self.idle_clicks.back().copied(),
                idle_count: self.idle_clicks.len(),
            },
            links: LinkStats {
                awake: median(all(&self.links_awake)),
                awake_count: self.links_awake.len(),
                pause: median(all(&self.links_pause)),
                pause_count: self.links_pause.len(),
            },
            received: self.bytes.per_second(now).map(|bytes| bytes * 8.0),
            decoded: self.frames.per_second(now),
            queue: self.queue,
            queue_peak: self.queues.max(now),
            skipped: self.skipped,
            key_asks: self.key_asks,
            phone: self.phone_numbers(now),
        }
    }

    fn phone_numbers(&self, now: Millis) -> PhoneNumbers {
        let s = self.phone.filter(|(at, _)| now - at <= PHONE_STATS_STALE_MS).map_or_else(PhoneStats::default, |(_, stats)| stats);
        let says_radio = s.nudge.is_some() || s.wifi_lock.is_some();
        PhoneNumbers {
            support: self.support,
            bitrate: s.bitrate,
            fps: s.frames.zip(s.ms.filter(|ms| *ms > 0.0)).map(|(frames, ms)| frames * 1000.0 / ms),
            dropped: self.phone_dropped,
            unacked: s.unacked,
            radio: says_radio.then(|| Radio {
                nudge: s.nudge == Some(true),
                lock: s.wifi_lock.unwrap_or(WifiLock::None),
                in_front: s.in_front,
            }),
            nudges: self.nudges,
            net: s.net,
            rssi: s.rssi,
            idle_ms: s.idle_ms,
            held: s.held,
        }
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    #[test]
    fn percentiles_by_nearest_rank() {
        let hundred = || (1..=100).map(f64::from);
        for (values, p, expected) in [
            (vec![], 95.0, None),
            (vec![7.0], 95.0, Some(7.0)),
            (hundred().collect(), 95.0, Some(95.0)),
            (hundred().collect(), 50.0, Some(50.0)),
            (hundred().collect(), 100.0, Some(100.0)),
            (vec![30.0, 10.0, 20.0], 0.0, Some(10.0)),
            (vec![f64::NAN, 5.0, f64::INFINITY], 95.0, Some(5.0)),
            // One slow click in twenty is above the p95, two are it.
            ([vec![40.0; 19], vec![400.0]].concat(), 95.0, Some(40.0)),
            ([vec![40.0; 18], vec![400.0; 2]].concat(), 95.0, Some(400.0)),
        ] {
            assert_eq!(percentile(values, p), expected);
        }
    }

    #[test]
    fn clicks_keep_the_last_ones_with_first_taps_after_idle_apart() {
        let mut d = MirrorDiagnostics::default();
        for _ in 0..50 {
            d.click(900.0, false);
        }
        for i in 0..CLICK_LOG {
            d.click(if i < 95 { 40.0 } else { 200.0 }, false);
        }
        let all = ClickStats { median: Some(40.0), p95: Some(40.0), count: CLICK_LOG, ..ClickStats::default() };
        assert_eq!(d.snapshot(0).clicks, all);

        let mut d = MirrorDiagnostics::default();
        for (ms, idle) in [(40.0, false), (150.0, true), (42.0, false), (130.0, true), (120.0, true), (f64::NAN, true), (-1.0, false)] {
            d.click(ms, idle);
        }
        let expected =
            ClickStats { median: Some(120.0), p95: Some(150.0), count: 5, idle_median: Some(130.0), idle_last: Some(120.0), idle_count: 3 };
        assert_eq!(d.snapshot(0).clicks, expected);
    }

    #[test]
    fn rates_cover_the_window_and_early_on_the_time_since_the_first() {
        let mut steady = Window::default();
        for t in (0..=4000).step_by(100) {
            steady.add(t, 1000.0);
        }
        // 20 items in the last 2 s, the one at its edge left out.
        assert_eq!(steady.per_second(4000), Some(10_000.0));

        let mut early = Window::default();
        assert_eq!(early.per_second(0), None);
        early.add(0, 100.0);
        assert_eq!(early.per_second(10), Some(200.0));
        early.add(1000, 100.0);
        assert_eq!(early.per_second(1000), Some(200.0));

        let mut old = Window::default();
        old.add(0, 7.0);
        old.add(500, 3.0);
        assert_eq!((old.max(1000), old.max(2100), old.max(10_000)), (Some(7.0), Some(3.0), None));
        assert_eq!(old.per_second(10_000), Some(0.0));
    }

    #[test]
    fn the_phones_numbers_are_read_one_by_one() {
        let none = PhoneStats::default();
        for (message, expected) in [
            (
                json!({ "t": "screen.stats", "bitrate": 6_000_000, "frames": 118, "dropped": 2, "ms": 2000, "unacked": 40_000 }),
                PhoneStats {
                    bitrate: Some(6e6),
                    frames: Some(118.0),
                    dropped: Some(2.0),
                    ms: Some(2000.0),
                    unacked: Some(40_000.0),
                    ..none
                },
            ),
            (
                json!({ "bitrate": "fast", "frames": -1, "nudgesSeen": -1, "nudge": "yes", "wifiLock": "lowLatency", "net": 3, "rssi": 20 }),
                none,
            ),
            (
                json!({ "nudge": true, "wifiLock": ["highPerf", 3, "lowLatency"], "inFront": false, "net": "wifi", "rssi": -61 }),
                PhoneStats {
                    nudge: Some(true),
                    wifi_lock: Some(WifiLock::LowLatency),
                    in_front: Some(false),
                    net: Some(PhoneNet::Wifi),
                    rssi: Some(-61.0),
                    ..none
                },
            ),
        ] {
            assert_eq!(PhoneStats::parse(&message), Some(expected));
        }
        assert_eq!(PhoneStats::parse(&json!(null)), None);
        assert_eq!(PhoneStats::parse(&json!("x")), None);
    }

    #[test]
    fn what_this_computer_receives_decodes_and_drops() {
        let mut d = MirrorDiagnostics::default();
        for t in (0..=2000).step_by(20) {
            d.received(10_000, t);
            d.queued(if t == 1000 { 3 } else { 0 }, t);
            d.decoded(t);
        }
        d.skip();
        d.skip();
        d.asked_key();
        let s = d.snapshot(2000);
        assert_eq!((s.received, s.decoded, s.queue, s.queue_peak), (Some(4_000_000.0), Some(50.0), 0, Some(3.0)));
        assert_eq!((s.skipped, s.key_asks), (2, 1));
    }

    #[test]
    fn the_phones_drops_and_nudges_add_up_and_the_rest_goes_once_it_stops_sending() {
        let mut d = MirrorDiagnostics::default();
        let stats = |bitrate, frames, dropped, nudges| PhoneStats {
            bitrate: Some(bitrate),
            frames: Some(frames),
            dropped: Some(dropped),
            ms: Some(2000.0),
            nudges_seen: Some(nudges),
            ..PhoneStats::default()
        };
        d.phone_stats(stats(6e6, 120.0, 3.0, 60.0), 1000);
        d.phone_stats(stats(4.5e6, 100.0, 2.0, 0.0), 3000);
        let summed = PhoneNumbers { support: StatsSupport::Yes, dropped: Some(5.0), nudges: Some(60.0), ..PhoneNumbers::default() };
        assert_eq!(d.snapshot(3500).phone, PhoneNumbers { bitrate: Some(4.5e6), fps: Some(50.0), ..summed });
        assert_eq!(d.snapshot(3001 + PHONE_STATS_STALE_MS).phone, summed);
    }
}
