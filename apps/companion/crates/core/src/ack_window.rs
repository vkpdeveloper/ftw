//! How much of a file may wait unacknowledged, learned from its acks. To a side whose hello lists
//! `fineAck` (it acks every 64 KB), a file keeps about two round trips of the link's rate in
//! flight instead of a flat 4 MB, so a tap, a reply or an ack queues behind little more than the
//! link itself holds.

use std::collections::VecDeque;

/// Files are acked this often when the sender lists `fineAck`.
pub const FINE_ACK_EVERY: u64 = 64 * 1024;
pub const MIN_WINDOW: u64 = 256 * 1024;
/// As much as a side that does not list `fineAck` gets.
pub const MAX_WINDOW: u64 = 4 * 1024 * 1024;
/// The window at the start. A link full at less than this shows its own rate straight away; on a
/// link that drops packets now and then a smaller start would only ever see what the smaller
/// window lets through, and stay small.
pub const START_WINDOW: u64 = 768 * 1024;
/// The start lasts this many round trips after the first ack.
const START_ROUND_TRIPS: f64 = 3.0;
/// A delivery rate is measured over this many round trips, so acks held up by a loss and then let
/// go together are not taken for speed.
const RATE_ROUND_TRIPS: f64 = 2.0;
const MIN_RATE_SPAN_MS: f64 = 20.0;

/// The send window of one stream: 2 x (fastest delivery rate) x (shortest round trip), within
/// [`MIN_WINDOW`] and [`MAX_WINDOW`], or 1 x while something live waits behind the file. A round
/// trip is the time from sending a chunk to the first ack that covers it; a delivery rate is the
/// bytes acked over the last two round trips. Both are the best seen on this stream: a window that
/// holds a link back sees only what it lets through, so a rate measured then must not pull the
/// window down further. Times are ms on any clock that only goes forward.
#[derive(Debug, Default)]
pub struct AckWindow {
    /// Shortest and smoothed round trip, once known.
    rtt: Option<Rtt>,
    /// Fastest delivery rate, bytes per ms; 0 until known.
    rate: f64,
    /// Past the first few round trips, which get [`START_WINDOW`] or more.
    settled: bool,
    acked: u64,
    first_ack_at: Option<f64>,
    /// Chunks not yet acked: where each ends in the stream and when it went.
    sent: VecDeque<(u64, f64)>,
    /// Acks of about the last two round trips, oldest first, after the start as acking 0.
    acks: VecDeque<(f64, u64)>,
}

#[derive(Clone, Copy, Debug)]
struct Rtt {
    min: f64,
    smooth: f64,
}

impl AckWindow {
    /// A chunk went out; `end` is where it ends in the stream.
    pub fn on_sent(&mut self, end: u64, now: f64) {
        if self.acks.is_empty() {
            self.acks.push_back((now, 0));
        }
        self.sent.push_back((end, now));
    }

    /// An ack came for `bytes` in total.
    pub fn on_ack(&mut self, bytes: u64, now: f64) {
        if bytes <= self.acked || self.acks.is_empty() {
            return;
        }
        let first_ack_at = *self.first_ack_at.get_or_insert(now);
        let mut covered = None;
        while let Some((_, at)) = self.sent.pop_front_if(|(end, _)| *end <= bytes) {
            covered = Some(at);
        }
        if let Some(at) = covered {
            let sample = (now - at).max(0.1);
            self.rtt = Some(self.rtt.map_or(Rtt { min: sample, smooth: sample }, |rtt| Rtt {
                min: rtt.min.min(sample),
                smooth: rtt.smooth + (sample - rtt.smooth) / 8.0,
            }));
        }
        self.acked = bytes;
        self.acks.push_back((now, bytes));
        let Some(rtt) = self.rtt else { return };
        // From the newest ack at least a span ago.
        let span = (RATE_ROUND_TRIPS * rtt.smooth).max(MIN_RATE_SPAN_MS);
        let Some(from) = self.acks.iter().rposition(|(at, _)| *at <= now - span) else { return };
        let (at, base) = self.acks[from];
        if from > 64 {
            self.acks.drain(..from);
        }
        self.rate = self.rate.max((bytes - base) as f64 / (now - at));
        self.settled |= now - first_ack_at >= START_ROUND_TRIPS * rtt.smooth;
    }

    /// Bytes that may wait unacknowledged now; `live`: something live waits behind them.
    pub fn limit(&self, live: bool) -> u64 {
        let in_flight = self.rtt.map_or(0.0, |rtt| self.rate * rtt.min);
        let (least, trips) = match self.settled && in_flight > 0.0 {
            false => (START_WINDOW, 2.0),
            true => (MIN_WINDOW, if live { 1.0 } else { 2.0 }),
        };
        ((trips * in_flight).round() as u64).clamp(least, MAX_WINDOW)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const CHUNK: u64 = 60_000;

    /// A file over a simulated link, as `Peer::send_stream` sends it: chunks while no more than
    /// the window waits, acked every 64 KB once they arrive.
    #[derive(Default)]
    struct Link {
        t: f64,
        window: AckWindow,
        received: u64,
        sent: u64,
        acked: u64,
        acked_at: u64,
        free_at: f64,
        arrivals: VecDeque<(f64, u64)>,
        acks: VecDeque<(f64, u64)>,
    }

    impl Link {
        /// `ms` of a link of `rate` bytes per ms and `rtt` ms; returns the bytes per ms that arrived.
        fn run(&mut self, rate: f64, rtt: f64, ms: f64, live: bool) -> f64 {
            let (from, end) = (self.received, self.t + ms);
            while self.t < end {
                let now = self.t;
                while let Some((_, bytes)) = self.acks.pop_front_if(|(at, _)| *at <= now) {
                    self.acked = bytes;
                    self.window.on_ack(bytes, now);
                }
                while self.sent - self.acked <= self.window.limit(live) {
                    self.free_at = self.free_at.max(now) + CHUNK as f64 / rate;
                    self.sent += CHUNK;
                    self.arrivals.push_back((self.free_at + rtt / 2.0, self.sent));
                    self.window.on_sent(self.sent, now);
                }
                while let Some((_, end)) = self.arrivals.pop_front_if(|(at, _)| *at <= now) {
                    self.received = end;
                    if self.received - self.acked_at >= FINE_ACK_EVERY {
                        self.acked_at = self.received;
                        self.acks.push_back((now + rtt / 2.0, self.received));
                    }
                }
                self.t += 0.25;
            }
            (self.received - from) as f64 / ms
        }
    }

    #[test]
    fn starts_at_the_start_window() {
        let mut window = AckWindow::default();
        assert_eq!(window.limit(false), START_WINDOW);
        window.on_sent(CHUNK, 0.0);
        assert_eq!(window.limit(false), START_WINDOW);
    }

    #[test]
    fn learns_about_two_round_trips_of_each_link_and_keeps_it_full() {
        const KB: u64 = 1024;
        for (name, rate, rtt, ms, least, most) in [
            ("100 MB/s, 10 ms", 100_000.0, 10.0, 3_000.0, 2 * KB * KB, MAX_WINDOW),
            ("1 GB/s, 20 ms", 1_000_000.0, 20.0, 2_000.0, MAX_WINDOW, MAX_WINDOW),
            // A 60 KB chunk alone takes 240 ms, so the window ends near the floor, not at 4 MB.
            ("2 Mbit/s, 100 ms", 250.0, 100.0, 20_000.0, MIN_WINDOW, 400 * KB),
            ("20 Mbit/s, 90 ms", 2_500.0, 90.0, 10_000.0, 500 * KB, 900 * KB),
        ] {
            let mut link = Link::default();
            let got = link.run(rate, rtt, ms, false);
            let limit = link.window.limit(false);
            assert!((least..=most).contains(&limit), "{name}: {limit}");
            // The fastest fills more than 4 MB a round trip, so no window keeps it full.
            assert!(got > 0.9 * rate || limit == MAX_WINDOW, "{name}: {got}");
        }
    }

    #[test]
    fn keeps_half_as_much_in_flight_while_something_live_waits() {
        let mut link = Link::default();
        link.run(2_500.0, 90.0, 10_000.0, false);
        let live = link.window.limit(true);
        assert!(live >= MIN_WINDOW && (live as f64) < link.window.limit(false) as f64 * 0.6);
        // And the link still carries the file meanwhile.
        assert!(link.run(2_500.0, 90.0, 5_000.0, true) > 0.6 * 2_500.0);
    }

    #[test]
    fn a_slower_stretch_does_not_pull_the_window_down() {
        let mut link = Link::default();
        link.run(2_500.0, 90.0, 10_000.0, false);
        let before = link.window.limit(false);
        assert!(link.run(500.0, 90.0, 5_000.0, false) > 0.9 * 500.0);
        assert_eq!(link.window.limit(false), before);
    }

    #[test]
    fn ignores_acks_that_repeat_or_go_back() {
        let mut window = AckWindow::default();
        window.on_sent(CHUNK, 0.0);
        window.on_sent(2 * CHUNK, 0.0);
        window.on_ack(2 * CHUNK, 50.0);
        let before = format!("{window:?}");
        window.on_ack(2 * CHUNK, 60.0);
        window.on_ack(CHUNK, 60.0);
        assert_eq!(format!("{window:?}"), before);
    }
}
