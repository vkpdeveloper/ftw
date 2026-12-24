//! The wheel on the phone's screen: one dragging finger that follows it on phones that hold a
//! finger, swipes one at a time on older ones.

use crate::geometry::{Size, Spot, spot};
use crate::soonest;
use crate::touch::TouchPoint;

/// The unit a wheel movement comes in.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum WheelUnit {
    #[default]
    Pixel,
    Line,
    Page,
}

/// Pixels one line of a line-mode wheel counts as (some mice on Linux).
pub const WHEEL_LINE: f64 = 40.0;

/// How far a wheel event scrolls, in px of the screen as shown, whatever unit it came in. `dx` and
/// `dy` are positive for scrolling right and down (the opposite of Rune's `WheelEvent`). Shift with
/// a vertical wheel scrolls sideways off the Mac; a sideways movement is left as it is, so a window
/// that already turned it is fine too.
pub fn wheel_pixels(dx: f64, dy: f64, unit: WheelUnit, shift: bool, screen: Size, mac: bool) -> (f64, f64) {
    let (x, y) = match unit {
        WheelUnit::Pixel => (dx, dy),
        WheelUnit::Line => (dx * WHEEL_LINE, dy * WHEEL_LINE),
        WheelUnit::Page => (dx * screen.width, dy * screen.height),
    };
    if !mac && shift && x == 0.0 { (y, 0.0) } else { (x, y) }
}

// ---- swipes, for older phones ----------------------------------------------------

/// How far a finger moves for each pixel of the wheel, on phones that take swipes.
const SWIPE_SHARE: f64 = 0.8;

/// Wheel movement gathered for one swipe on the phone, in px, and where it began, 0..1 of the
/// screen as shown.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct WheelBatch {
    pub dx: f64,
    pub dy: f64,
    pub at: Spot,
}

/// A scroll of the wheel as a swipe on the phone. Content follows the wheel the way it does on the
/// computer: wheel down moves the page up, so the finger moves up. Long scrolls are capped to most
/// of the frame so one notch never flings past everything.
pub fn wheel_swipe(batch: WheelBatch, screen: Size) -> impl Iterator<Item = TouchPoint> {
    const CAP: f64 = 0.45;
    const STEPS: i32 = 6;
    const MS: f64 = 220.0;
    let dx = (batch.dx * SWIPE_SHARE / screen.width).clamp(-CAP, CAP);
    let dy = (batch.dy * SWIPE_SHARE / screen.height).clamp(-CAP, CAP);
    // Start far enough from the edge that the swipe fits.
    let start = |at: f64, d: f64| at.max(d.max(0.0)).min(1.0 - (-d).max(0.0));
    let (x, y) = (start(batch.at.x, dx), start(batch.at.y, dy));
    (0..=STEPS).map(move |i| {
        let done = f64::from(i) / f64::from(STEPS);
        TouchPoint { x: x - dx * done, y: y - dy * done, t: MS * done }
    })
}

/// The least a wheel swipe moves, as a share of the frame along its way. A shorter one would be a
/// tap on the phone (it moves less than a finger may while tapping), so a gentle scroll gathers
/// until it is this long instead.
pub const WHEEL_MIN: f64 = 0.035;

/// Whether a gathered wheel movement is long enough to go as a swipe; see [`WHEEL_MIN`].
pub fn wheel_moves(batch: &WheelBatch, screen: Size) -> bool {
    !screen.is_empty() && (batch.dx * SWIPE_SHARE / screen.width).abs().max((batch.dy * SWIPE_SHARE / screen.height).abs()) >= WHEEL_MIN
}

/// Steps gather this long before they go as one swipe.
pub const WHEEL_GATHER_MS: f64 = 50.0;

/// The wheel as swipes on the phone, one at a time: steps gather for [`WHEEL_GATHER_MS`], then go as
/// one swipe, and steps that come while a swipe plays on the phone join the next one instead of
/// cutting it off. A gathering too short to be a swipe waits for more, and is let go after
/// [`WHEEL_STALE_MS`] without any.
///
/// In: [`Self::add`] for each wheel step, [`Self::tick`] at [`Self::due`], [`Self::done`] once the
/// phone has played the swipe (or refused it). Out: the batch to swipe now.
#[derive(Clone, Debug, Default)]
pub struct WheelGather {
    batch: Option<WheelBatch>,
    go: Option<f64>,
    stale: Option<f64>,
    busy: bool,
}

impl WheelGather {
    pub fn add(&mut self, dx: f64, dy: f64, at: Spot, now: f64) {
        self.stale = None;
        let batch = self.batch.get_or_insert(WheelBatch { dx: 0.0, dy: 0.0, at });
        batch.dx += dx;
        batch.dy += dy;
        if self.go.is_none() && !self.busy {
            self.go = Some(now + WHEEL_GATHER_MS);
        }
    }

    /// Drops what was gathered and not sent.
    pub fn clear(&mut self) {
        *self = Self { busy: self.busy, ..Self::default() };
    }

    pub fn due(&self) -> Option<f64> {
        soonest([self.go, self.stale])
    }

    pub fn tick(&mut self, now: f64, screen: Size) -> Option<WheelBatch> {
        if self.stale.is_some_and(|at| now >= at) {
            self.stale = None;
            self.batch = None;
        }
        if self.go.is_none_or(|at| now < at) {
            return None;
        }
        self.flush(now, screen)
    }

    /// The phone has played the swipe: what gathered meanwhile goes.
    pub fn done(&mut self, now: f64, screen: Size) -> Option<WheelBatch> {
        self.busy = false;
        if self.go.is_some() { None } else { self.flush(now, screen) }
    }

    fn flush(&mut self, now: f64, screen: Size) -> Option<WheelBatch> {
        self.go = None;
        if self.busy {
            return None;
        }
        let batch = self.batch?;
        let still = batch.dx == 0.0 && batch.dy == 0.0;
        if !still && !wheel_moves(&batch, screen) {
            self.stale = Some(now + WHEEL_STALE_MS);
            return None;
        }
        self.batch = None;
        self.busy = !still;
        (!still).then_some(batch)
    }
}

// ---- one dragging finger ----------------------------------------------------------

/// A wheel finger stays this far in from each edge of the screen, clear of the phone's edge
/// gestures (back from the sides, home from the bottom).
pub const WHEEL_EDGE: f64 = 0.08;
/// A wheel finger goes down with at least this much of the screen ahead of it, moving off the
/// pointer as far as it must.
pub const WHEEL_ROOM: f64 = 0.4;
/// The wheel has stopped once nothing came for this long, and the finger lifts.
pub const WHEEL_IDLE_MS: f64 = 70.0;
/// The finger lifts with the speed the wheel had over its last this many ms.
pub const WHEEL_VELOCITY_MS: f64 = 50.0;
/// A lift with speed moves on at that speed for this long first, so the phone measures it (it
/// samples a stroke about every 16 ms).
pub const WHEEL_RELEASE_MS: f64 = 40.0;
/// Slower than this (share of the screen a ms) at the end and the finger lifts still, with no fling
/// on the phone.
pub const WHEEL_FLING_MIN: f64 = 0.25 / 1000.0;
/// Wheel movement too short to put a finger down is let go after this long with no more.
pub const WHEEL_STALE_MS: f64 = 400.0;

/// What one finger does, for [`crate::touch::TouchStream`]; points on the screen as shown.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Finger {
    Down(TouchPoint),
    Move(TouchPoint),
    Up(Option<TouchPoint>),
    Cancel,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Axis {
    X,
    Y,
}

#[derive(Clone, Copy, Debug)]
struct Gathered {
    dx: f64,
    dy: f64,
    since: f64,
}

#[derive(Clone, Debug)]
struct Drag {
    /// When the finger went down; points go with ms since.
    start: f64,
    /// Where the finger is, and when it got there.
    at: Spot,
    t: f64,
    axis: Option<Axis>,
    /// How far the finger has moved in all, with the time, for its speed (anchors left out).
    travel: Spot,
    trail: Vec<TouchPoint>,
}

/// The wheel as one finger dragging on the phone, for phones that hold a finger (`touch: true`):
/// the finger goes down once the wheel has moved far enough not to be a tap ([`WHEEL_MIN`]), follows
/// each wheel event as it comes, and lifts once the wheel stops ([`WHEEL_IDLE_MS`]). Content follows
/// the wheel the way it does on the computer: wheel down moves the page up, so the finger moves up,
/// one pixel of the screen as shown for each pixel the wheel scrolls. A scroll mostly along one axis
/// stays on it, so a vertical scroll never catches a sideways list on the way.
///
/// The finger lifts with the speed the wheel had as it stopped. A touchpad's momentum (macOS sends
/// it as more wheel events, slowing down) is followed by the finger like the rest; by its end the
/// wheel is slow and the finger lifts still. A wheel that stops while still fast (a mouse wheel
/// spun, a touchpad with no momentum) lifts the finger moving at that speed, and the phone's own
/// fling carries on.
///
/// The finger stays [`WHEEL_EDGE`] in from the edges. Where the next step would leave that, it lifts
/// at the edge, still moving (the phone flings for a moment), and goes down again with room ahead,
/// which catches the fling and drags on with no pause.
///
/// In: [`Self::add`] for each wheel event, [`Self::tick`] at [`Self::due`], [`Self::cancel`] for a
/// press or the end of control. Out: what the finger does now, added to `out` in order.
#[derive(Clone, Debug, Default)]
pub struct WheelDrag {
    gathered: Option<Gathered>,
    drag: Option<Drag>,
    due: Option<f64>,
}

impl WheelDrag {
    /// A wheel finger is down on the phone.
    pub fn active(&self) -> bool {
        self.drag.is_some()
    }

    /// The wheel moved by `by`, a share of the screen as shown, positive for scrolling right or
    /// down, with the pointer at `pointer` (0..1).
    pub fn add(&mut self, by: Spot, pointer: Spot, now: f64, out: &mut Vec<Finger>) {
        if !(by.x.is_finite() && by.y.is_finite()) {
            return;
        }
        if let Some(axis) = self.drag.as_ref().map(|d| d.axis) {
            self.follow(on_axis(axis, spot(-by.x, -by.y)), pointer, now, out);
        } else {
            let g = self.gathered.get_or_insert(Gathered { dx: 0.0, dy: 0.0, since: now });
            g.dx += by.x;
            g.dy += by.y;
            let g = *g;
            if g.dx.abs().max(g.dy.abs()) < WHEEL_MIN {
                // Too short to be anything but a tap: it waits for more, or goes.
                self.due = Some(now + WHEEL_STALE_MS);
                return;
            }
            self.gathered = None;
            let axis = match (g.dx.abs(), g.dy.abs()) {
                (x, y) if y >= 2.0 * x => Some(Axis::Y),
                (x, y) if x >= 2.0 * y => Some(Axis::X),
                _ => None,
            };
            let by = on_axis(axis, spot(-g.dx, -g.dy));
            // The gathered movement plays as one step, over about the time it took; its speed counts only from when it began.
            let start = now - (now - g.since).clamp(16.0, 48.0);
            let trail = vec![TouchPoint { x: 0.0, y: 0.0, t: g.since }];
            self.drag = Some(press(pointer, by, start, axis, spot(0.0, 0.0), trail, out));
            self.follow(by, pointer, now, out);
        }
        self.due = Some(now + WHEEL_IDLE_MS);
    }

    pub fn due(&self) -> Option<f64> {
        self.due
    }

    pub fn tick(&mut self, now: f64, out: &mut Vec<Finger>) {
        if self.due.is_some_and(|due| now >= due) {
            self.release(out);
        }
    }

    /// The wheel has stopped: the finger lifts, with the speed it had if fast enough to fling.
    pub fn release(&mut self, out: &mut Vec<Finger>) {
        let Some(drag) = std::mem::take(self).drag else { return };
        let v = trail_speed(&drag.trail);
        if v.x.hypot(v.y) < WHEEL_FLING_MIN {
            return out.push(Finger::Up(None));
        }
        let ahead = spot(v.x * WHEEL_RELEASE_MS, v.y * WHEEL_RELEASE_MS);
        let s = reach(drag.at, ahead);
        out.push(Finger::Up(Some(TouchPoint {
            x: drag.at.x + ahead.x * s,
            y: drag.at.y + ahead.y * s,
            t: drag.t - drag.start + WHEEL_RELEASE_MS * s,
        })));
    }

    /// A press or the end of control: the finger lifts where it is, and what was gathered goes.
    pub fn cancel(&mut self, out: &mut Vec<Finger>) {
        if std::mem::take(self).drag.is_some() {
            out.push(Finger::Cancel);
        }
    }

    /// The finger moves by `by`, getting there at `time`; it lets go at an edge and goes down again
    /// as often as it takes.
    fn follow(&mut self, by: Spot, pointer: Spot, time: f64, out: &mut Vec<Finger>) {
        let mut rest = spot(by.x.clamp(-1.0, 1.0), by.y.clamp(-1.0, 1.0));
        let Some(drag) = self.drag.as_mut().filter(|_| rest.x != 0.0 || rest.y != 0.0) else { return };
        drag.travel = spot(drag.travel.x + rest.x, drag.travel.y + rest.y);
        // Kept a little while, one point for each time: where the finger was after everything up to then.
        drag.trail.retain(|p| p.t >= time - 2.0 * WHEEL_VELOCITY_MS && p.t != time);
        drag.trail.push(TouchPoint::new(drag.travel, time));
        for _ in 0..8 {
            let s = reach(drag.at, rest);
            let t = drag.t + (time - drag.t).max(0.0) * s;
            let to = spot(drag.at.x + rest.x * s, drag.at.y + rest.y * s);
            let point = TouchPoint::new(to, t - drag.start);
            if s >= 1.0 {
                out.push(Finger::Move(point));
                drag.at = to;
                drag.t = t;
                return;
            }
            // The next step leaves the screen: let go at the edge, still moving, and go down again with room ahead.
            out.push(Finger::Up(Some(point)));
            rest = spot(rest.x * (1.0 - s), rest.y * (1.0 - s));
            *drag = press(pointer, rest, t, drag.axis, drag.travel, std::mem::take(&mut drag.trail), out);
        }
    }
}

/// The finger goes down at `time` near `pointer`, with room for a move of `by` ahead.
fn press(pointer: Spot, by: Spot, time: f64, axis: Option<Axis>, travel: Spot, trail: Vec<TouchPoint>, out: &mut Vec<Finger>) -> Drag {
    let at = spot(anchor(pointer.x, by.x), anchor(pointer.y, by.y));
    out.push(Finger::Down(TouchPoint::new(at, 0.0)));
    Drag { start: time, at, t: time, axis, travel, trail }
}

fn on_axis(axis: Option<Axis>, by: Spot) -> Spot {
    match axis {
        Some(Axis::X) => spot(by.x, 0.0),
        Some(Axis::Y) => spot(0.0, by.y),
        None => by,
    }
}

/// Where along one axis a wheel finger goes down: at the pointer, moved just enough to have
/// [`WHEEL_ROOM`] ahead of a move of `d`.
fn anchor(p: f64, d: f64) -> f64 {
    let at = if d < 0.0 {
        p.max(WHEEL_EDGE + WHEEL_ROOM)
    } else if d > 0.0 {
        p.min(1.0 - WHEEL_EDGE - WHEEL_ROOM)
    } else {
        p
    };
    at.clamp(WHEEL_EDGE, 1.0 - WHEEL_EDGE)
}

/// How much of a move by `d` from `at` (0..1) stays [`WHEEL_EDGE`] in from the edges.
fn reach(at: Spot, d: Spot) -> f64 {
    let along = |p: f64, v: f64| {
        if v > 0.0 {
            (1.0 - WHEEL_EDGE - p) / v
        } else if v < 0.0 {
            (p - WHEEL_EDGE) / -v
        } else {
            1.0
        }
    };
    along(at.x, d.x).min(along(at.y, d.y)).clamp(0.0, 1.0)
}

/// The speed (share of the screen a ms) the finger had over the last [`WHEEL_VELOCITY_MS`] of
/// `trail`; still when there is too little to tell.
pub fn trail_speed(trail: &[TouchPoint]) -> Spot {
    let Some(last) = trail.last() else { return Spot::default() };
    let Some(first) = trail.iter().find(|p| p.t >= last.t - WHEEL_VELOCITY_MS && p.t < last.t) else { return Spot::default() };
    let ms = last.t - first.t;
    spot((last.x - first.x) / ms, (last.y - first.y) / ms)
}

#[cfg(test)]
mod tests {
    use super::*;

    const FRAME: Size = Size { width: 300.0, height: 600.0 };
    const MID: Spot = spot(0.5, 0.5);

    fn near(a: f64, b: f64) {
        assert!((a - b).abs() < 1e-9, "{a} is not {b}");
    }

    fn batch(dx: f64, dy: f64, at: Spot) -> WheelBatch {
        WheelBatch { dx, dy, at }
    }

    #[test]
    fn units_come_out_in_pixels_and_shift_scrolls_sideways_off_the_mac() {
        use WheelUnit::*;
        for (dx, dy, unit, shift, mac, want) in [
            (3.0, 50.0, Pixel, false, false, (3.0, 50.0)),
            (0.0, 3.0, Line, false, false, (0.0, 120.0)),
            (1.0, -1.0, Page, false, false, (300.0, -600.0)),
            (0.0, 50.0, Pixel, true, false, (50.0, 0.0)),
            (0.0, 50.0, Pixel, true, true, (0.0, 50.0)),
            // Already sideways: a trackpad, or a window that turned it itself.
            (50.0, 0.0, Pixel, true, false, (50.0, 0.0)),
        ] {
            assert_eq!(wheel_pixels(dx, dy, unit, shift, FRAME, mac), want);
        }
    }

    #[test]
    fn a_swipe_goes_against_the_wheel_stays_on_the_frame_and_is_capped() {
        let path: Vec<_> = wheel_swipe(batch(0.0, 100.0, spot(0.5, 0.05)), FRAME).collect();
        assert!(path[0].y > path[6].y);
        assert!(path.iter().all(|p| (0.0..=1.0).contains(&p.y)));
        assert_eq!(path[6].t, 220.0);
        let path: Vec<_> = wheel_swipe(batch(0.0, 100_000.0, MID), FRAME).collect();
        near(path[0].y - path[6].y, 0.45);
    }

    #[test]
    fn a_scroll_too_short_to_be_a_swipe_is_told_apart() {
        let moves = |dx, dy, size| wheel_moves(&batch(dx, dy, MID), size);
        assert!(!moves(0.0, 4.0, FRAME));
        assert!(!moves(0.0, -4.0, FRAME));
        assert!(moves(0.0, 27.0, FRAME));
        assert!(moves(-14.0, 0.0, FRAME));
        assert!(!moves(0.0, 100.0, Size::default()));
    }

    #[test]
    fn steps_gather_into_one_swipe_and_steps_during_it_go_as_the_next() {
        let mut g = WheelGather::default();
        g.add(0.0, 40.0, MID, 0.0);
        g.add(0.0, 60.0, spot(0.6, 0.6), 10.0);
        assert_eq!((g.due(), g.tick(49.0, FRAME)), (Some(50.0), None));
        assert_eq!(g.tick(50.0, FRAME), Some(batch(0.0, 100.0, MID)));
        g.add(10.0, 30.0, spot(0.2, 0.2), 60.0);
        g.add(0.0, 30.0, spot(0.3, 0.3), 70.0);
        assert_eq!(g.due(), None);
        assert_eq!(g.done(300.0, FRAME), Some(batch(10.0, 60.0, spot(0.2, 0.2))));
        assert_eq!(g.done(600.0, FRAME), None);
        // Steps that cancel out send nothing, and leave the wheel free.
        g.add(0.0, 40.0, MID, 700.0);
        g.add(0.0, -40.0, MID, 710.0);
        assert_eq!(g.tick(750.0, FRAME), None);
        g.add(0.0, 40.0, MID, 800.0);
        assert!(g.tick(850.0, FRAME).is_some());
    }

    #[test]
    fn what_was_gathered_is_dropped_by_a_clear() {
        let mut g = WheelGather::default();
        g.add(0.0, 50.0, MID, 0.0);
        g.clear();
        assert_eq!((g.due(), g.tick(100.0, FRAME)), (None, None));
    }

    #[test]
    fn short_steps_gather_until_they_make_a_swipe_and_go_stale_when_the_wheel_stops() {
        let mut g = WheelGather::default();
        g.add(0.0, 10.0, MID, 0.0);
        assert_eq!(g.tick(50.0, FRAME), None);
        g.add(0.0, 20.0, spot(0.6, 0.6), 100.0);
        assert_eq!(g.tick(150.0, FRAME), Some(batch(0.0, 30.0, MID)));
        g.done(160.0, FRAME);
        g.add(0.0, 10.0, MID, 200.0);
        g.tick(250.0, FRAME);
        assert_eq!(g.due(), Some(250.0 + WHEEL_STALE_MS));
        g.tick(650.0, FRAME);
        g.add(0.0, 20.0, MID, 700.0);
        assert_eq!(g.tick(750.0, FRAME), None);
    }

    /// The wheel's finger, with what it was told.
    #[derive(Default)]
    struct Rig {
        drag: WheelDrag,
        out: Vec<Finger>,
    }

    impl Rig {
        fn add(&mut self, dx: f64, dy: f64, at: Spot, time: f64) {
            self.drag.add(spot(dx, dy), at, time, &mut self.out);
        }
        fn rest(&mut self) {
            let due = self.drag.due().unwrap();
            self.drag.tick(due, &mut self.out);
        }
        fn points(&self) -> Vec<TouchPoint> {
            self.out.iter().filter_map(point).collect()
        }
        fn moved(&self, i: usize) -> TouchPoint {
            let Finger::Move(p) = self.out[i] else { panic!("{:?}", self.out[i]) };
            p
        }
    }

    fn point(f: &Finger) -> Option<TouchPoint> {
        match f {
            Finger::Down(p) | Finger::Move(p) => Some(*p),
            Finger::Up(p) => *p,
            Finger::Cancel => None,
        }
    }

    #[test]
    fn a_scroll_too_small_to_be_more_than_a_tap_puts_no_finger_down_and_is_let_go() {
        let mut r = Rig::default();
        r.add(0.0, WHEEL_MIN / 3.0, MID, 0.0);
        assert_eq!(r.drag.due(), Some(WHEEL_STALE_MS));
        r.rest();
        r.add(0.0, WHEEL_MIN / 3.0, MID, 1000.0);
        r.add(0.0, WHEEL_MIN / 3.0, MID, 1016.0);
        assert!(r.out.is_empty() && !r.drag.active());
    }

    #[test]
    fn the_finger_drags_against_the_wheel_from_the_pointer_following_each_event() {
        let mut r = Rig::default();
        r.add(0.0, 0.05, spot(0.5, 0.6), 1000.0);
        assert!(r.drag.active());
        assert_eq!(r.out[0], Finger::Down(TouchPoint { x: 0.5, y: 0.6, t: 0.0 }));
        // The first step plays over a short time, not at once.
        near(r.moved(1).y, 0.55);
        assert_eq!(r.moved(1).t, 16.0);
        r.add(0.0, 0.02, spot(0.5, 0.6), 1016.0);
        near(r.moved(2).y, 0.53);
        assert_eq!((r.moved(2).x, r.moved(2).t), (0.5, 32.0));

        let mut r = Rig::default();
        r.add(0.1, 0.0, MID, 0.0);
        near(r.moved(1).x, 0.4);
        assert_eq!(r.moved(1).y, 0.5);
        r.drag.cancel(&mut r.out);
        r.add(0.0, -0.1, spot(0.5, 0.3), 100.0);
        assert_eq!(r.out[3], Finger::Down(TouchPoint { x: 0.5, y: 0.3, t: 0.0 }));
        near(r.moved(4).y, 0.4);
    }

    #[test]
    fn a_mostly_vertical_scroll_stays_vertical() {
        let mut r = Rig::default();
        r.add(0.01, 0.06, MID, 0.0);
        r.add(0.02, 0.02, MID, 16.0);
        assert!(r.points().iter().all(|p| p.x == 0.5));
    }

    #[test]
    fn a_finger_near_the_edge_goes_down_with_room_ahead() {
        let mut r = Rig::default();
        // Pointer at the very top, scrolling down: the finger moves up, so it starts lower.
        r.add(0.0, 0.05, spot(0.0, 0.02), 0.0);
        let at = r.points()[0];
        assert_eq!(at.x, WHEEL_EDGE);
        near(at.y, WHEEL_EDGE + WHEEL_ROOM);
    }

    #[test]
    fn a_long_scroll_lets_go_at_the_edge_and_goes_down_again_with_nothing_lost() {
        let mut r = Rig::default();
        for i in 0..11 {
            r.add(0.0, 0.05, MID, f64::from(i) * 16.0);
        }
        let lift = r.out.iter().position(|f| matches!(f, Finger::Up(_))).unwrap();
        let points = r.points();
        near(points[lift].y, WHEEL_EDGE);
        assert!(points[lift - 1].y > points[lift].y);
        assert_eq!(r.out[lift + 1], Finger::Down(TouchPoint { x: 0.5, y: points[lift + 1].y, t: 0.0 }));
        near(points[lift + 1].y, 0.5);
        near(0.5 - points.last().unwrap().y + (0.5 - WHEEL_EDGE), 0.55);
        assert!(points.iter().all(|p| p.y >= WHEEL_EDGE - 1e-9));
    }

    #[test]
    fn a_wheel_that_stops_while_fast_lifts_the_finger_at_that_speed() {
        let mut r = Rig::default();
        r.add(0.0, 0.04, spot(0.5, 0.7), 0.0);
        for i in 1..=5 {
            r.add(0.0, 0.02, spot(0.5, 0.7), f64::from(i) * 10.0);
        }
        assert_eq!(r.drag.due(), Some(50.0 + WHEEL_IDLE_MS));
        let last = *r.points().last().unwrap();
        r.rest();
        assert!(!r.drag.active());
        let Some(Finger::Up(Some(up))) = r.out.last() else { panic!("no lift with speed") };
        // 0.02 every 10 ms: the release moves on at that speed.
        near(up.t - last.t, WHEEL_RELEASE_MS);
        near((last.y - up.y) / (up.t - last.t), 0.002);
    }

    #[test]
    fn a_wheel_that_slowed_to_a_stop_or_notches_far_apart_lift_the_finger_still() {
        let mut r = Rig::default();
        r.add(0.0, 0.06, spot(0.5, 0.7), 0.0);
        // Momentum: smaller and smaller steps a frame apart, down to a pixel or so.
        for (i, step) in [0.02, 0.01, 0.005, 0.002, 0.001, 0.0005, 0.0005, 0.0005, 0.0005].into_iter().enumerate() {
            r.add(0.0, step, spot(0.5, 0.7), 16.0 * (i + 1) as f64);
        }
        r.rest();
        assert_eq!(r.out.last(), Some(&Finger::Up(None)));
        let mut r = Rig::default();
        r.add(0.0, 0.1, MID, 0.0);
        r.rest();
        assert!(matches!(r.out[..], [Finger::Down(_), Finger::Move(_), Finger::Up(None)]));
    }

    #[test]
    fn the_speed_at_the_end_is_measured_over_the_last_moments_only() {
        let p = |x, y, t| TouchPoint { x, y, t };
        assert_eq!(trail_speed(&[]), Spot::default());
        assert_eq!(trail_speed(&[p(0.0, 0.0, 0.0)]), Spot::default());
        // Long ago it moved; lately not at all.
        assert_eq!(trail_speed(&[p(0.0, 0.0, 0.0), p(0.0, 0.5, 100.0), p(0.0, 0.5, 120.0)]), Spot::default());
        let v = trail_speed(&[p(0.0, 0.0, 0.0), p(0.1, -0.2, 20.0), p(0.2, -0.4, 40.0)]);
        near(v.x, 0.005);
        near(v.y, -0.01);
    }

    #[test]
    fn a_release_near_the_edge_stays_on_the_screen() {
        let mut r = Rig::default();
        for (step, time) in [(0.3, 0.0), (0.2, 10.0), (0.25, 20.0)] {
            r.add(0.0, step, spot(0.5, 0.9), time);
        }
        r.rest();
        assert!(r.points().iter().all(|p| p.y >= WHEEL_EDGE - 1e-9));
        assert!(matches!(r.out.last(), Some(Finger::Up(_))));
    }

    #[test]
    fn a_press_cancels_the_wheel_finger_and_what_was_gathered() {
        let mut r = Rig::default();
        r.add(0.0, 0.1, MID, 0.0);
        r.drag.cancel(&mut r.out);
        assert!(!r.drag.active());
        assert_eq!((r.out.last(), r.drag.due()), (Some(&Finger::Cancel), None));
        r.add(0.0, WHEEL_MIN / 2.0, MID, 100.0);
        r.drag.cancel(&mut r.out);
        r.add(0.0, WHEEL_MIN / 2.0, MID, 120.0);
        r.drag.cancel(&mut r.out);
        assert_eq!(r.out.len(), 3);
    }
}
