//! The mirror's delay readout: how long a click on the window's screen takes to show on it, and
//! roughly where that time goes.
//!
//! A click is timed from the pointer going down until the first picture the phone captured after it
//! put the finger down is drawn in the window. Both ends are on this computer's clock, so no clocks
//! need to agree. The phone says which picture that is: the `control.touch` press asked with
//! `time: true` is answered with `ptsUs`, the time on the video stream's clock at which the finger
//! went down (newer phones, and only when the stream's clock is one it can read). The split is
//! partly measured, partly estimated:
//!
//! - link: the press's request to its answer, measured.
//! - this computer: the picture's arrival in the window to its drawing, measured.
//! - phone and video: what is left, an estimate. It holds the time the phone takes to capture and
//!   encode the picture and send it, and any wait for earlier input before the press went out.
//!
//! The picture timed is the first one captured after the touch, which an app may take a frame or two
//! more to answer. A still screen sends no new picture for up to a second (200 ms on older phones),
//! so a click that changes nothing on the screen says nothing about the delay; its picture is left
//! out.

use std::collections::VecDeque;

/// How many recent clicks the readout takes the median of.
pub const DELAY_SAMPLES: usize = 9;
/// A press whose picture has not come by then is given up on.
pub const DELAY_WAIT_MS: f64 = 2_000.0;
/// The first picture after the touch captured later than this after it: the screen did not change,
/// and the phone only repeated a still picture.
pub const DELAY_CAPTURE_GAP_US: i64 = 120_000;
/// No input for this long makes the next click a first tap after idle (diagnostics).
pub const DELAY_IDLE_MS: f64 = 5_000.0;
/// A press sent within this long of the last video arriving went out while the phone's Wi-Fi was
/// surely awake: it had just sent. Otherwise its Wi-Fi may have dozed, and the press waited at the
/// access point for it to wake.
pub const DELAY_AWAKE_MS: f64 = 60.0;
/// Pictures kept for a press whose answer comes after its picture was drawn.
const FRAMES_KEPT: usize = 32;

/// Medians of the last clicks, in ms; `None` where nothing was timed.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct DelayStats {
    /// Pointer down to the picture drawn.
    pub total: Option<f64>,
    /// The press's request to its answer.
    pub link: Option<f64>,
    /// What is left for the phone and the video; an estimate.
    pub phone: Option<f64>,
    /// The picture's arrival to its drawing.
    pub desktop: Option<f64>,
    /// Clicks timed in full, of the last [`DELAY_SAMPLES`].
    pub clicks: usize,
    /// Clicks with a link time, of the last [`DELAY_SAMPLES`].
    pub links: usize,
}

/// The middle value, or the mean of the two middle values; `None` for none.
pub fn median(values: impl IntoIterator<Item = f64>) -> Option<f64> {
    let mut sorted: Vec<f64> = values.into_iter().filter(|v| v.is_finite()).collect();
    sorted.sort_by(f64::total_cmp);
    let mid = sorted.len() / 2;
    let high = *sorted.get(mid)?;
    Some(if sorted.len() % 2 == 1 { high } else { (sorted[mid - 1] + high) / 2.0 })
}

/// One click: `link` always, the rest when its picture was found.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct DelaySample {
    pub link: f64,
    pub picture: Option<Pictured>,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Pictured {
    pub total: f64,
    pub desktop: f64,
}

/// The medians of `samples`, the newest last, over the last `keep`.
pub fn delay_stats(samples: &[DelaySample], keep: usize) -> DelayStats {
    let recent = &samples[samples.len().saturating_sub(keep)..];
    let full = || recent.iter().filter_map(|s| s.picture.map(|p| (s.link, p)));
    DelayStats {
        total: median(full().map(|(_, p)| p.total)),
        link: median(recent.iter().map(|s| s.link)),
        // Per click, so the parts of one click are taken from each other, never from another click's.
        phone: median(full().map(|(link, p)| (p.total - link - p.desktop).max(0.0))),
        desktop: median(full().map(|(_, p)| p.desktop)),
        clicks: full().count(),
        links: recent.len(),
    }
}

/// A press being timed, from [`DelayMeter::press`].
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct PressId(u64);

/// What the meter found, for the readout and the diagnostics.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum DelayNote {
    /// The medians as they are now.
    Changed(DelayStats),
    /// A click was timed to its picture, and whether it came after idle.
    Clicked { total: f64, idle: bool },
    /// A press was answered: its round trip, and whether video had just arrived when it went out.
    Linked { link: f64, awake: bool },
}

struct Frame {
    pts_us: i64,
    arrived: f64,
    drawn: Option<f64>,
}

struct Press {
    id: PressId,
    down: f64,
    sent: Option<f64>,
    link: Option<f64>,
    /// The stream time the finger went down at, once the phone said.
    target_us: Option<i64>,
    /// The first input after [`DELAY_IDLE_MS`] with none.
    idle: bool,
    /// Video arrived within [`DELAY_AWAKE_MS`] before the press went out.
    awake: bool,
}

/// Times clicks against the pictures. Exists only while the readout shows: put it in
/// [`crate::control::Control::meter`], which times the presses, and call [`Self::arrived`] and
/// [`Self::drawn`] for the pictures. What it finds waits in [`Self::take_notes`]. Times are ms on
/// one clock, the pointer events' own; picture times are the stream's µs.
#[derive(Default)]
pub struct DelayMeter {
    frames: VecDeque<Frame>,
    presses: Vec<Press>,
    samples: Vec<DelaySample>,
    notes: Vec<DelayNote>,
    last_input: Option<f64>,
    last_video: Option<f64>,
    next: u64,
}

impl DelayMeter {
    /// What was found since the last call.
    pub fn take_notes(&mut self) -> Vec<DelayNote> {
        std::mem::take(&mut self.notes)
    }

    pub fn stats(&self) -> DelayStats {
        delay_stats(&self.samples, DELAY_SAMPLES)
    }

    /// Other input in the window: a key, the wheel, a button. A press counts itself.
    pub fn input(&mut self, at: f64) {
        self.last_input = later(self.last_input, at);
    }

    /// A picture came in, before it is decoded.
    pub fn arrived(&mut self, pts_us: i64, at: f64) {
        self.last_video = later(self.last_video, at);
        self.frames.push_back(Frame { pts_us, arrived: at, drawn: None });
        if self.frames.len() > FRAMES_KEPT {
            self.frames.pop_front();
        }
    }

    /// A picture was drawn in the window.
    pub fn drawn(&mut self, pts_us: i64, at: f64) {
        let Some(frame) = self.frames.iter_mut().rev().find(|f| f.pts_us == pts_us) else { return };
        frame.drawn = Some(at);
        let arrived = frame.arrived;
        for id in self.ids() {
            self.try_match(id, pts_us, arrived, at);
        }
        self.sweep(at);
    }

    /// The pointer went down on the screen; the press goes out later.
    pub fn press(&mut self, at: f64) -> PressId {
        self.sweep(at);
        let idle = self.last_input.is_some_and(|last| at - last >= DELAY_IDLE_MS);
        self.input(at);
        self.next += 1;
        let id = PressId(self.next);
        self.presses.push(Press { id, down: at, sent: None, link: None, target_us: None, idle, awake: false });
        id
    }

    /// The press went out to the phone.
    pub fn sent(&mut self, id: PressId, at: f64) {
        let awake = self.last_video.is_some_and(|video| at - video <= DELAY_AWAKE_MS);
        if let Some(press) = self.find(id) {
            press.sent = Some(at);
            press.awake = awake;
        }
    }

    /// The phone answered the press. `pts_us`: the stream time it put the finger down at, from a
    /// phone that says; without it only the link is timed.
    pub fn answered(&mut self, id: PressId, at: f64, pts_us: Option<i64>) {
        let Some(press) = self.find(id) else { return };
        let Some(sent) = press.sent else { return };
        let link = (at - sent).max(0.0);
        press.link = Some(link);
        press.target_us = pts_us.filter(|&pts| pts >= 0);
        let (awake, timed) = (press.awake, press.target_us.is_some());
        self.notes.push(DelayNote::Linked { link, awake });
        if !timed {
            return self.finish(id, None);
        }
        // The picture may have been drawn before the answer came.
        let drawn: Vec<_> = self.frames.iter().filter_map(|f| f.drawn.map(|at| (f.pts_us, f.arrived, at))).collect();
        for (pts_us, arrived, drawn) in drawn {
            if self.try_match(id, pts_us, arrived, drawn) {
                return;
            }
        }
    }

    /// The press went nowhere (refused, or the phone went away).
    pub fn failed(&mut self, id: PressId) {
        self.presses.retain(|p| p.id != id);
    }

    fn ids(&self) -> Vec<PressId> {
        self.presses.iter().map(|p| p.id).collect()
    }

    fn find(&mut self, id: PressId) -> Option<&mut Press> {
        self.presses.iter_mut().find(|p| p.id == id)
    }

    /// True when the picture is the press's, and the click is timed.
    fn try_match(&mut self, id: PressId, pts_us: i64, arrived: f64, drawn: f64) -> bool {
        let Some(press) = self.find(id) else { return false };
        let Some(target) = press.target_us.filter(|&target| pts_us >= target) else { return false };
        // Pictures are drawn in order, so the first one at or after the touch is the one.
        let picture = Pictured { total: (drawn - press.down).max(0.0), desktop: (drawn - arrived).max(0.0) };
        self.finish(id, (pts_us - target <= DELAY_CAPTURE_GAP_US).then_some(picture));
        true
    }

    fn finish(&mut self, id: PressId, picture: Option<Pictured>) {
        let Some(at) = self.presses.iter().position(|p| p.id == id) else { return };
        let press = self.presses.remove(at);
        if let Some(p) = picture {
            self.notes.push(DelayNote::Clicked { total: p.total, idle: press.idle });
        }
        if let Some(link) = press.link {
            self.samples.push(DelaySample { link, picture });
            if self.samples.len() > DELAY_SAMPLES {
                self.samples.remove(0);
            }
            self.notes.push(DelayNote::Changed(self.stats()));
        }
    }

    /// Presses with no picture after [`DELAY_WAIT_MS`] are timed for the link alone.
    fn sweep(&mut self, now: f64) {
        let old: Vec<_> = self.presses.iter().filter(|p| now - p.down > DELAY_WAIT_MS).map(|p| p.id).collect();
        for id in old {
            self.finish(id, None);
        }
    }
}

fn later(last: Option<f64>, at: f64) -> Option<f64> {
    if at.is_finite() { Some(last.map_or(at, |last| last.max(at))) } else { last }
}

/// What the readout says: a short `text`, and `lines` that explain it.
#[derive(Clone, Debug, PartialEq)]
pub struct DelayReadout {
    pub text: String,
    pub lines: Vec<String>,
}

fn ms(v: f64) -> String {
    format!("{} ms", v.round())
}

fn last_clicks(n: usize) -> String {
    if n == 1 { "click".into() } else { format!("{n} clicks") }
}

/// The readout for `stats`; `control`: clicks on the screen reach the phone. `relayed`: the link
/// runs over Tailscale through a relay server, noted as it explains a longer delay.
pub fn delay_readout(stats: &DelayStats, control: bool, relayed: bool) -> DelayReadout {
    let mut readout = delay_only(stats, control);
    if relayed {
        readout.text.push_str(" · relayed");
        readout.lines.push(
            "Tailscale goes through a relay server to this phone, not directly, which adds delay. The share starts at a lower quality and sharpens as the link keeps up.".into(),
        );
    }
    readout
}

fn delay_only(stats: &DelayStats, control: bool) -> DelayReadout {
    if let Some(total) = stats.total {
        let mut lines = vec![format!("Click to picture: {}, the median of the last {}", ms(total), last_clicks(stats.clicks))];
        lines.extend(stats.link.map(|v| format!("Link round trip: {}, measured", ms(v))));
        lines.extend(stats.phone.map(|v| format!("Phone and video: about {}, estimated from the rest", ms(v))));
        lines.extend(stats.desktop.map(|v| format!("This computer: {} to decode and draw, measured", ms(v))));
        return DelayReadout { text: ms(total), lines };
    }
    if let Some(link) = stats.link {
        return DelayReadout {
            text: format!("link {}", ms(link)),
            lines: vec![
                format!("Link round trip: {}, the median of the last {}", ms(link), last_clicks(stats.links)),
                "The full click to picture time shows once a click changes the screen, on phones with the latest CalmOS.".into(),
            ],
        };
    }
    let line =
        if control { "Click the screen to time the delay." } else { "The delay is timed from clicks, which need control of the phone." };
    DelayReadout { text: "– ms".into(), lines: vec![line.into()] }
}

/// A box in the window.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Place {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
}

pub const DELAY_WIDTH: f64 = 64.0;
/// Wide enough for the readout with its relayed note.
pub const DELAY_WIDTH_RELAYED: f64 = 132.0;
pub const DELAY_HEIGHT: f64 = 20.0;

/// Where the readout sits: right of the phone buttons (`nav`) when there is room, otherwise just
/// above their right end. `width` is [`DELAY_WIDTH`] or [`DELAY_WIDTH_RELAYED`].
pub fn delay_place(window_width: f64, nav: Place, width: f64) -> Place {
    let gap = 8.0;
    let height = DELAY_HEIGHT;
    let beside = nav.x + nav.width + gap;
    if beside + width + gap <= window_width {
        return Place { x: beside, y: (nav.y + (nav.height - height) / 2.0).round(), width, height };
    }
    Place { x: (nav.x + nav.width - width).max(gap), y: nav.y - height - 4.0, width, height }
}

/// How a click to picture time feels: Fast under 80 ms, OK under 150 ms, Slow from there.
pub fn delay_speed(ms: f64) -> &'static str {
    match ms.round() {
        v if v < 80.0 => "Fast",
        v if v < 150.0 => "OK",
        _ => "Slow",
    }
}

/// The chip's word: how fast clicks show once one is timed in full, else just Delay; the numbers
/// are in its tooltip ([`delay_readout`]).
pub fn delay_chip_text(stats: &DelayStats, relayed: bool) -> String {
    let word = stats.total.map_or("Delay", delay_speed);
    if relayed { format!("{word} · relayed") } else { word.into() }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample(link: f64, total: f64, desktop: f64) -> DelaySample {
        DelaySample { link, picture: Some(Pictured { total, desktop }) }
    }

    fn link_only(link: f64) -> DelaySample {
        DelaySample { link, picture: None }
    }

    fn said(m: &mut DelayMeter) -> Vec<DelayStats> {
        m.take_notes().into_iter().filter_map(|n| if let DelayNote::Changed(s) = n { Some(s) } else { None }).collect()
    }

    #[test]
    fn medians() {
        for (values, middle) in [
            (vec![], None),
            (vec![7.0], Some(7.0)),
            (vec![40.0, 10.0, 30.0, 20.0], Some(25.0)),
            // One slow click does not move it.
            (vec![40.0, 42.0, 41.0, 400.0, 43.0], Some(42.0)),
            (vec![f64::NAN, 5.0, f64::INFINITY], Some(5.0)),
        ] {
            assert_eq!(median(values), middle);
        }
    }

    #[test]
    fn stats_take_the_last_clicks_and_split_each_on_its_own() {
        let mut samples = vec![sample(500.0, 900.0, 50.0); 20];
        samples.extend(vec![sample(10.0, 40.0, 5.0); DELAY_SAMPLES]);
        assert_eq!(
            delay_stats(&samples, DELAY_SAMPLES),
            DelayStats { total: Some(40.0), link: Some(10.0), phone: Some(25.0), desktop: Some(5.0), clicks: 9, links: 9 }
        );
        // Medians of the parts taken apart would say 100 - 10 - 5 = 85; per click it is 50.
        let stats = delay_stats(&[sample(10.0, 60.0, 0.0), sample(0.0, 100.0, 50.0), sample(80.0, 140.0, 5.0)], DELAY_SAMPLES);
        assert_eq!((stats.total, stats.phone), (Some(100.0), Some(50.0)));
        assert_eq!(delay_stats(&[sample(50.0, 40.0, 5.0)], DELAY_SAMPLES).phone, Some(0.0));
        let stats = delay_stats(&[link_only(12.0), link_only(14.0), sample(10.0, 50.0, 4.0)], DELAY_SAMPLES);
        assert_eq!((stats.link, stats.total, stats.clicks, stats.links), (Some(12.0), Some(50.0), 1, 3));
    }

    #[test]
    fn a_click_is_timed_to_the_first_picture_captured_after_the_touch() {
        let mut m = DelayMeter::default();
        m.arrived(1_000_000, 0.0);
        m.drawn(1_000_000, 3.0);
        let press = m.press(100.0);
        m.sent(press, 101.0);
        m.answered(press, 113.0, Some(1_050_000));
        // Captured before the finger went down: not the one.
        m.arrived(1_040_000, 120.0);
        m.drawn(1_040_000, 124.0);
        assert_eq!(said(&mut m), []);
        m.arrived(1_066_000, 140.0);
        m.drawn(1_066_000, 146.0);
        let stats = DelayStats { total: Some(46.0), link: Some(12.0), phone: Some(28.0), desktop: Some(6.0), clicks: 1, links: 1 };
        assert_eq!(said(&mut m), [stats]);
    }

    #[test]
    fn a_picture_drawn_before_the_answer_came_is_still_found() {
        let mut m = DelayMeter::default();
        let press = m.press(0.0);
        m.sent(press, 1.0);
        m.arrived(2_000_000, 20.0);
        m.drawn(2_000_000, 25.0);
        m.arrived(2_016_000, 36.0);
        m.drawn(2_016_000, 40.0);
        m.answered(press, 30.0, Some(2_010_000));
        assert_eq!((m.stats().total, m.stats().desktop), (Some(40.0), Some(4.0)));
    }

    #[test]
    fn with_no_picture_of_the_touch_only_the_link_is_timed() {
        let still = 5_000_000 + DELAY_CAPTURE_GAP_US + 1;
        // A still screen that only repeats its picture, and an older phone that gives no stream time.
        for pts in [Some(5_000_000), None] {
            let mut m = DelayMeter::default();
            let press = m.press(0.0);
            m.sent(press, 0.0);
            m.answered(press, 9.0, pts);
            m.arrived(still, 200.0);
            m.drawn(still, 205.0);
            assert_eq!(m.stats(), DelayStats { link: Some(9.0), links: 1, ..DelayStats::default() });
            assert!(!m.take_notes().iter().any(|n| matches!(n, DelayNote::Clicked { .. })));
        }
    }

    #[test]
    fn a_lost_press_counts_its_link_and_a_refused_one_nothing() {
        let mut m = DelayMeter::default();
        let lost = m.press(0.0);
        m.sent(lost, 0.0);
        m.answered(lost, 10.0, Some(9_000_000));
        // The next press, long after, gives up on the first: its link still counts.
        m.press(DELAY_WAIT_MS + 1.0);
        assert_eq!(said(&mut m).iter().map(|s| s.link).collect::<Vec<_>>(), [Some(10.0)]);
        let refused = m.press(DELAY_WAIT_MS + 2.0);
        m.sent(refused, DELAY_WAIT_MS + 3.0);
        m.failed(refused);
        m.answered(refused, DELAY_WAIT_MS + 9.0, Some(9_100_000));
        assert_eq!(m.take_notes(), []);
    }

    #[test]
    fn two_presses_before_a_picture_each_find_it() {
        let mut m = DelayMeter::default();
        for (at, pts) in [(0.0, 1_000), (5.0, 2_000)] {
            let press = m.press(at);
            m.sent(press, at);
            m.answered(press, at + 10.0, Some(pts));
        }
        m.arrived(3_000, 30.0);
        m.drawn(3_000, 33.0);
        let stats = said(&mut m);
        assert_eq!(stats.iter().map(|s| s.clicks).collect::<Vec<_>>(), [1, 2]);
        assert_eq!(stats[1].total, Some(30.5));
    }

    /// A click timed in full: pressed at `at`, its picture drawn 40 ms later.
    fn click(m: &mut DelayMeter, at: f64, pts: i64) -> bool {
        let press = m.press(at);
        m.sent(press, at + 1.0);
        m.answered(press, at + 11.0, Some(pts));
        m.arrived(pts + 16_000, at + 35.0);
        m.drawn(pts + 16_000, at + 40.0);
        m.take_notes()
            .iter()
            .find_map(|n| if let DelayNote::Clicked { total, idle } = n { Some((*total, *idle)) } else { None })
            .is_some_and(|(total, idle)| {
                assert_eq!(total, 40.0);
                idle
            })
    }

    #[test]
    fn a_first_click_after_a_rest_is_told_apart() {
        let mut m = DelayMeter::default();
        // Nothing before the first click is known: not after idle.
        assert!(!click(&mut m, 0.0, 1_000_000));
        assert!(!click(&mut m, 1_000.0, 2_000_000));
        assert!(click(&mut m, 1_000.0 + DELAY_IDLE_MS, 3_000_000));
        // A key or the wheel in between is input too.
        m.input(11_000.0);
        assert!(!click(&mut m, 11_100.0, 4_000_000));
    }

    #[test]
    fn round_trips_are_told_apart_by_whether_the_phone_had_just_sent_video() {
        let mut m = DelayMeter::default();
        let linked = |m: &mut DelayMeter, sent: f64, answered: f64| {
            let press = m.press(sent);
            m.sent(press, sent);
            m.answered(press, answered, None);
            m.take_notes()[0]
        };
        assert_eq!(linked(&mut m, 0.0, 49.0), DelayNote::Linked { link: 49.0, awake: false });
        m.arrived(1_000_000, 100.0);
        assert_eq!(linked(&mut m, 100.0 + DELAY_AWAKE_MS, 172.0), DelayNote::Linked { link: 12.0, awake: true });
        assert_eq!(linked(&mut m, 401.0, 481.0), DelayNote::Linked { link: 80.0, awake: false });
    }

    #[test]
    fn the_readout() {
        let stats = DelayStats { total: Some(46.4), link: Some(12.0), phone: Some(28.2), desktop: Some(6.0), clicks: 5, links: 5 };
        let readout = delay_readout(&stats, true, false);
        assert_eq!(readout.text, "46 ms");
        assert_eq!(
            readout.lines,
            [
                "Click to picture: 46 ms, the median of the last 5 clicks",
                "Link round trip: 12 ms, measured",
                "Phone and video: about 28 ms, estimated from the rest",
                "This computer: 6 ms to decode and draw, measured",
            ]
        );
        let relayed = delay_readout(&DelayStats { clicks: 1, ..stats }, true, true);
        assert_eq!(relayed.text, "46 ms · relayed");
        assert_eq!(relayed.lines.len(), 5);
        assert!(relayed.lines[0].ends_with("the last click"));

        let link = delay_readout(&DelayStats { link: Some(12.0), links: 3, ..DelayStats::default() }, true, false);
        assert_eq!((link.text.as_str(), link.lines[0].as_str()), ("link 12 ms", "Link round trip: 12 ms, the median of the last 3 clicks"));
        let none = |control| delay_readout(&DelayStats::default(), control, false);
        assert_eq!((none(true).text.as_str(), none(true).lines[0].as_str()), ("– ms", "Click the screen to time the delay."));
        assert!(none(false).lines[0].contains("need control"));
    }

    #[test]
    fn the_chip_says_how_it_feels() {
        for (ms, word) in [(12.0, "Fast"), (79.4, "Fast"), (79.6, "OK"), (149.0, "OK"), (150.0, "Slow"), (900.0, "Slow")] {
            assert_eq!(delay_speed(ms), word, "{ms}");
        }
        let timed = DelayStats { total: Some(210.0), ..DelayStats::default() };
        assert_eq!(delay_chip_text(&timed, true), "Slow · relayed");
        assert_eq!(delay_chip_text(&DelayStats { link: Some(12.0), ..DelayStats::default() }, false), "Delay");
    }

    #[test]
    fn the_readout_sits_beside_the_phone_buttons_or_above_their_end() {
        let nav = |x, width| Place { x, y: 600.0, width, height: 38.0 };
        assert_eq!(delay_place(400.0, nav(100.0, 200.0), 64.0), Place { x: 308.0, y: 609.0, width: 64.0, height: 20.0 });
        assert_eq!(delay_place(300.0, nav(20.0, 260.0), 64.0), Place { x: 216.0, y: 576.0, width: 64.0, height: 20.0 });
    }
}
