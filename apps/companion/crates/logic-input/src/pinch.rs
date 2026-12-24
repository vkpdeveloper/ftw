//! Pinch on the phone from the computer: two fingers that move apart or together on the phone's
//! screen (`control.pinch`). A trackpad pinch comes as steps ([`WheelPinch`]); with a mouse, Alt
//! (Option) and drag places one finger at the pointer and the other mirrored across the screen's
//! centre ([`mirror_fingers`]), as phone emulators do.
//!
//! Fingers are worked out on the screen as shown, in its px, and only turned back onto the phone's
//! frame ([`to_frame`]) on their way out.

use calm_types::protocol::TouchPhase;
use calm_types::requests::ControlPinchDown;

use crate::geometry::{Screen, Size, Spot, round, screen_point, spot};
use crate::mark::Mark;
use crate::pace::{FRAME_MS, Pace};
use crate::soonest;
use crate::touch::{Part, TOUCH_KEEPALIVE_MS, well_formed};
use crate::wheel::{WHEEL_LINE, WheelUnit};

/// Two fingers, in the order they went down.
pub type Fingers = [Spot; 2];

/// Points one part of a pinch may carry: the phone keeps no more.
pub const MAX_PINCH_POINTS: usize = 400;
/// Room kept free at each side of the screen, as a share of that side, so a finger stays off the
/// phone's edge swipes.
pub const PINCH_MARGIN: f64 = 0.04;
/// The closest the fingers of a trackpad pinch come, as a share of the screen's diagonal. Android's
/// own pinch only scales while the fingers are some 27 mm apart, about a fifth of a phone's diagonal.
pub const PINCH_MIN_SPAN: f64 = 0.2;
/// The closest the mouse's fingers come, as a share of the diagonal.
pub const MIRROR_MIN_SPAN: f64 = 0.08;
/// How far apart a pinch starts, as a share of the diagonal: closer for zooming in, so there is room
/// to spread.
pub const PINCH_START_IN: f64 = 0.3;
/// ... and further apart for zooming out, so there is room to close.
pub const PINCH_START_OUT: f64 = 0.8;
/// The most one step scales, as wheel pixels: a mouse notch with ctrl held is one large step, a
/// trackpad sends many small ones.
pub const PINCH_MAX_STEP: f64 = 30.0;
/// A trackpad pinch ends this long after its last step, and the fingers lift.
pub const PINCH_IDLE_MS: f64 = 250.0;
/// Said once to someone pinching a phone that can't take a pinch yet.
pub const PINCH_OLD_PHONE: &str = "Pinching needs a newer version of the app on the phone.";

/// The `control.pinch` event for a move or release, or `None` for one that is not well formed. Its
/// path is flat `[ax, ay, bx, by, t, ...]`. The press is a request and goes the usual way.
pub fn pinch_event(phase: TouchPhase, path: Vec<f64>) -> Option<ControlPinchDown> {
    well_formed(phase, &path, 5, MAX_PINCH_POINTS).then_some(ControlPinchDown { phase, path })
}

/// How much one ctrl+wheel step scales the pinch: more than 1 spreads the fingers (zoom in). Line
/// and page wheels are counted in pixels first, and each step is capped.
pub fn pinch_scale(delta_y: f64, unit: WheelUnit) -> f64 {
    if !delta_y.is_finite() {
        return 1.0;
    }
    let px = match unit {
        WheelUnit::Pixel => delta_y,
        WheelUnit::Line => delta_y * WHEEL_LINE,
        WheelUnit::Page => delta_y * 800.0,
    };
    (-px.clamp(-PINCH_MAX_STEP, PINCH_MAX_STEP) / 100.0).exp()
}

/// The wheel pixels a trackpad's own magnification step counts as, where `delta` 0.1 is 10% larger
/// (Rune's `MagnifyEvent`): the inverse of [`pinch_scale`].
pub fn magnify_pixels(delta: f64) -> f64 {
    -100.0 * (1.0 + delta).max(f64::MIN_POSITIVE).ln()
}

/// The span (px) between the fingers kept to what fits: no closer than [`PINCH_MIN_SPAN`], no wider
/// than the screen within its margins.
pub fn pinch_span(span: f64, screen: Size) -> f64 {
    let most = screen.diagonal() * (1.0 - 2.0 * PINCH_MARGIN);
    let least = screen.diagonal() * PINCH_MIN_SPAN;
    if span.is_finite() { span.clamp(least, most) } else { least }
}

/// Two fingers `span` px apart, centred on `center`, along the screen's diagonal (the longest line
/// it has), both inside the screen's margins. Near an edge the pair slides inward as a whole, so the
/// span is kept.
pub fn pinch_fingers(center: Spot, span: f64, screen: Size) -> Fingers {
    let d = screen.diagonal();
    if d <= 0.0 {
        return [center; 2];
    }
    let half = pinch_span(span, screen) / 2.0;
    // How far each finger is from the centre along one side, and where that lets the centre be.
    let place = |at: f64, side: f64| {
        let reach = half * side / d;
        let (lo, hi) = (side * PINCH_MARGIN + reach, side * (1.0 - PINCH_MARGIN) - reach);
        let mid = if lo <= hi { at.clamp(lo, hi) } else { side / 2.0 };
        (mid - reach, mid + reach)
    };
    let (ax, bx) = place(center.x, screen.width);
    let (ay, by) = place(center.y, screen.height);
    [spot(ax, ay), spot(bx, by)]
}

/// The mouse's pinch: one finger at `pointer` and the other mirrored across the screen's centre, so
/// dragging out from the centre spreads them and dragging in closes them. Kept on the screen, and
/// never so close that the phone takes them for one finger.
pub fn mirror_fingers(pointer: Spot, screen: Size) -> Fingers {
    let (cx, cy) = (screen.width / 2.0, screen.height / 2.0);
    let mut x = pointer.x.clamp(0.0, screen.width) - cx;
    let mut y = pointer.y.clamp(0.0, screen.height) - cy;
    let least = screen.diagonal() * MIRROR_MIN_SPAN / 2.0;
    let len = x.hypot(y);
    if len < least {
        // Too near the centre: the fingers move apart along the pointer's way (or the diagonal, right at the centre).
        let (ux, uy) = if len > 0.0 { (x / len, y / len) } else { (screen.width / screen.diagonal(), screen.height / screen.diagonal()) };
        x = ux * least;
        y = uy * least;
    }
    [spot(cx + x, cy + y), spot(cx - x, cy - y)]
}

/// Fingers on the screen as shown, on the phone's frame (0..1 each way), with a manual turn undone.
pub fn to_frame(fingers: Fingers, screen: Screen) -> Fingers {
    fingers.map(|p| screen_point(p, screen))
}

/// One pinch on the phone sent as it happens (`control.pinch`, phones whose hello lists `pinch`):
/// both fingers down, each move of either, both up. Fingers are on the phone's frame, 0..1; each
/// part's path is flat `[ax, ay, bx, by, t]`, t ms since the press. A move to where the fingers
/// already are goes nowhere.
///
/// Each call adds to `out` the parts to send now. The first move goes at once; of more within the
/// same frame, only where the fingers are at its end goes, at [`Self::due`] or ahead of the release.
#[derive(Clone, Debug)]
pub struct PinchStream {
    pinch: Option<Pinch>,
    last_sent: f64,
    pace: Pace,
}

#[derive(Clone, Debug)]
struct Pinch {
    start: f64,
    /// Where the phone has the fingers.
    sent: [f64; 4],
    /// Where they are, and when they got there.
    at: [f64; 4],
    t: f64,
}

impl Default for PinchStream {
    fn default() -> Self {
        Self { pinch: None, last_sent: 0.0, pace: Pace::new(FRAME_MS) }
    }
}

fn flat([a, b]: Fingers) -> [f64; 4] {
    [a.x, a.y, b.x, b.y].map(round)
}

impl PinchStream {
    /// The display's frame, in ms: moves go no more often.
    pub fn set_frame(&mut self, ms: f64) {
        self.pace.every = ms;
    }

    /// Two fingers are down on the phone.
    pub fn active(&self) -> bool {
        self.pinch.is_some()
    }

    pub fn down(&mut self, fingers: Fingers, now: f64, out: &mut Vec<Part>) {
        self.cancel(now, out);
        let at = flat(fingers);
        self.pinch = Some(Pinch { start: now, sent: at, at, t: 0.0 });
        self.pace.reset();
        self.send(TouchPhase::Down, [&at[..], &[0.0]].concat(), now, out);
    }

    pub fn moved(&mut self, fingers: Fingers, now: f64, out: &mut Vec<Part>) {
        self.place(fingers, now);
        if self.pace.free(now) {
            self.flush(now, out);
        }
    }

    /// Both fingers lift, from where `fingers` says if given.
    pub fn up(&mut self, fingers: Option<Fingers>, now: f64, out: &mut Vec<Part>) {
        if let Some(fingers) = fingers {
            self.place(fingers, now);
        }
        let path = self.fresh();
        if self.pinch.take().is_some() {
            self.send(TouchPhase::Up, path, now, out);
        }
    }

    /// The window lost the pointer: both fingers lift where they are.
    pub fn cancel(&mut self, now: f64, out: &mut Vec<Part>) {
        if self.pinch.take().is_some() {
            self.send(TouchPhase::Cancel, Vec::new(), now, out);
        }
    }

    pub fn due(&self) -> Option<f64> {
        let pinch = self.pinch.as_ref()?;
        soonest([(pinch.at != pinch.sent).then(|| self.pace.next()), Some(self.last_sent + TOUCH_KEEPALIVE_MS)])
    }

    pub fn tick(&mut self, now: f64, out: &mut Vec<Part>) {
        if self.pace.free(now) {
            self.flush(now, out);
        }
        if self.active() && now >= self.last_sent + TOUCH_KEEPALIVE_MS {
            self.send(TouchPhase::Move, Vec::new(), now, out);
        }
    }

    fn place(&mut self, fingers: Fingers, now: f64) {
        if let Some(pinch) = &mut self.pinch {
            pinch.at = flat(fingers);
            pinch.t = (now - pinch.start).round().max(0.0);
        }
    }

    fn flush(&mut self, now: f64, out: &mut Vec<Part>) {
        let path = self.fresh();
        if !path.is_empty() {
            self.pace.went(now);
            self.send(TouchPhase::Move, path, now, out);
        }
    }

    fn fresh(&mut self) -> Vec<f64> {
        let Some(pinch) = self.pinch.as_mut().filter(|p| p.at != p.sent) else { return Vec::new() };
        pinch.sent = pinch.at;
        [&pinch.at[..], &[pinch.t]].concat()
    }

    fn send(&mut self, phase: TouchPhase, path: Vec<f64>, now: f64, out: &mut Vec<Part>) {
        self.last_sent = now;
        out.push(Part::new(phase, path));
    }
}

/// Where a pinch's fingers go, on the screen as shown.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Place {
    Down(Fingers),
    Move(Fingers),
    Up(Fingers),
}

/// A trackpad pinch: the first step puts two fingers down around the pointer, each one after moves
/// them apart or together, and the fingers lift once the steps stop for [`PINCH_IDLE_MS`].
#[derive(Clone, Debug, Default)]
pub struct WheelPinch(Option<Spread>);

#[derive(Clone, Debug)]
struct Spread {
    center: Spot,
    screen: Size,
    span: f64,
    fingers: Fingers,
    due: f64,
}

impl WheelPinch {
    pub fn active(&self) -> bool {
        self.0.is_some()
    }

    /// One step at `at` on the screen as shown, of `scale` ([`pinch_scale`]).
    pub fn add(&mut self, scale: f64, at: Spot, screen: Size, now: f64, out: &mut Vec<Place>) {
        if screen.is_empty() {
            return;
        }
        let spread = self.0.get_or_insert_with(|| {
            let center = spot(at.x.clamp(0.0, screen.width), at.y.clamp(0.0, screen.height));
            let start = if scale < 1.0 { PINCH_START_OUT } else { PINCH_START_IN };
            let span = pinch_span(screen.diagonal() * start, screen);
            let fingers = pinch_fingers(center, span, screen);
            out.push(Place::Down(fingers));
            Spread { center, screen, span, fingers, due: 0.0 }
        });
        spread.span = pinch_span(spread.span * scale, spread.screen);
        spread.fingers = pinch_fingers(spread.center, spread.span, spread.screen);
        spread.due = now + PINCH_IDLE_MS;
        out.push(Place::Move(spread.fingers));
    }

    pub fn due(&self) -> Option<f64> {
        self.0.as_ref().map(|s| s.due)
    }

    pub fn tick(&mut self, now: f64, out: &mut Vec<Place>) {
        if self.due().is_some_and(|due| now >= due) {
            self.end(out);
        }
    }

    /// Lifts the fingers now, if a pinch is going.
    pub fn end(&mut self, out: &mut Vec<Place>) {
        out.extend(self.0.take().map(|s| Place::Up(s.fingers)));
    }

    /// Forgets the pinch without lifting: the caller has let go already.
    pub fn clear(&mut self) {
        self.0 = None;
    }
}

/// Both ways to pinch, sent as they happen, with the two dots that show where the fingers are.
///
/// In: trackpad steps, and the pointer of an Alt-drag; `screen` is the phone's screen as the window
/// shows it now, `None` while it shows none. Out: parts of `control.pinch` added to `out`.
#[derive(Clone, Debug, Default)]
pub struct PinchControl {
    pub(crate) stream: PinchStream,
    wheel: WheelPinch,
    marks: [Mark; 2],
    /// The pointer of an Alt-drag pinch, while its button is down.
    dragging: Option<u64>,
}

impl PinchControl {
    /// A pinch is going: its fingers are down on the phone, or about to be.
    pub fn active(&self) -> bool {
        self.stream.active() || self.wheel.active() || self.dragging.is_some()
    }

    /// The dots, in the order the fingers went down.
    pub fn marks(&self) -> [Mark; 2] {
        self.marks
    }

    /// One step of a trackpad pinch, or of ctrl and the wheel, of `scale` ([`pinch_scale`]).
    pub fn wheel_at(&mut self, scale: f64, at: Spot, screen: Option<Screen>, now: f64, out: &mut Vec<Part>) {
        let Some(shown) = screen.filter(|_| self.dragging.is_none()) else { return };
        let mut places = Vec::new();
        self.wheel.add(scale, at, shown.size, now, &mut places);
        self.place(places, screen, now, out);
    }

    /// Alt and press: the mouse's pinch starts.
    pub fn drag_start(&mut self, pointer: u64, at: Spot, screen: Option<Screen>, now: f64, out: &mut Vec<Part>) {
        self.end(screen, now, out);
        let Some(shown) = screen.filter(|s| !s.size.is_empty()) else { return };
        self.dragging = Some(pointer);
        self.place([Place::Down(mirror_fingers(at, shown.size))], screen, now, out);
    }

    /// The pointer moved; false when it is not the mouse's pinch.
    pub fn drag_move(&mut self, pointer: u64, at: Spot, screen: Option<Screen>, now: f64, out: &mut Vec<Part>) -> bool {
        if self.dragging != Some(pointer) {
            return false;
        }
        if let Some(shown) = screen.filter(|s| !s.size.is_empty()) {
            self.place([Place::Move(mirror_fingers(at, shown.size))], screen, now, out);
        }
        true
    }

    /// The button came up; false when it is not the mouse's pinch.
    pub fn drag_end(&mut self, pointer: u64, at: Spot, screen: Option<Screen>, now: f64, out: &mut Vec<Part>) -> bool {
        if self.dragging != Some(pointer) {
            return false;
        }
        self.dragging = None;
        match screen.filter(|s| !s.size.is_empty()) {
            Some(shown) => self.place([Place::Up(mirror_fingers(at, shown.size))], screen, now, out),
            None => self.cancel(now, out),
        }
        true
    }

    /// Lifts the fingers of whatever pinch is going.
    pub fn end(&mut self, screen: Option<Screen>, now: f64, out: &mut Vec<Part>) {
        let mut places = Vec::new();
        self.wheel.end(&mut places);
        self.place(places, screen, now, out);
        self.dragging = None;
        self.stream.up(None, now, out);
        self.marks.iter_mut().for_each(Mark::lift);
    }

    /// The window lost the pointer, or control ended: the fingers lift where they are.
    pub fn cancel(&mut self, now: f64, out: &mut Vec<Part>) {
        self.wheel.clear();
        self.dragging = None;
        self.stream.cancel(now, out);
        self.marks.iter_mut().for_each(Mark::lift);
    }

    pub fn due(&self) -> Option<f64> {
        soonest([self.wheel.due(), self.stream.due()])
    }

    pub fn tick(&mut self, screen: Option<Screen>, now: f64, out: &mut Vec<Part>) {
        let mut places = Vec::new();
        self.wheel.tick(now, &mut places);
        self.place(places, screen, now, out);
        self.stream.tick(now, out);
    }

    fn place(&mut self, places: impl IntoIterator<Item = Place>, screen: Option<Screen>, now: f64, out: &mut Vec<Part>) {
        for place in places {
            let Some(screen) = screen else { return self.cancel(now, out) };
            match place {
                Place::Down(f) => {
                    self.stream.down(to_frame(f, screen), now, out);
                    self.marks.iter_mut().zip(f).for_each(|(mark, at)| mark.press(at));
                }
                Place::Move(f) => {
                    self.stream.moved(to_frame(f, screen), now, out);
                    self.marks.iter_mut().zip(f).for_each(|(mark, at)| mark.follow(at));
                }
                Place::Up(f) => {
                    self.stream.up(Some(to_frame(f, screen)), now, out);
                    self.marks.iter_mut().for_each(Mark::lift);
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use TouchPhase::*;

    const BOX: Size = Size { width: 300.0, height: 650.0 };
    const MID: Spot = spot(150.0, 325.0);

    fn span([a, b]: Fingers) -> f64 {
        (b.x - a.x).hypot(b.y - a.y)
    }
    fn mid([a, b]: Fingers) -> Spot {
        spot((a.x + b.x) / 2.0, (a.y + b.y) / 2.0)
    }
    fn near(a: f64, b: f64) {
        assert!((a - b).abs() < 1e-6, "{a} is not {b}");
    }
    fn inside(fingers: Fingers, b: Size, margin: f64) {
        for p in fingers {
            assert!(p.x >= b.width * margin - 1e-9 && p.x <= b.width * (1.0 - margin) + 1e-9, "{p:?}");
            assert!(p.y >= b.height * margin - 1e-9 && p.y <= b.height * (1.0 - margin) + 1e-9, "{p:?}");
        }
    }

    #[test]
    fn a_pinch_out_zooms_in_and_a_mouse_notch_is_one_capped_step() {
        use WheelUnit::*;
        for (delta, unit, want) in [
            (-10.0, Pixel, 0.1f64.exp()),
            (10.0, Pixel, (-0.1f64).exp()),
            (0.0, Pixel, 1.0),
            (100.0, Pixel, (-0.3f64).exp()),
            (-100.0, Pixel, 0.3f64.exp()),
            (-0.25, Line, 0.1f64.exp()),
            (f64::NAN, Pixel, 1.0),
        ] {
            near(pinch_scale(delta, unit), want);
        }
        near(pinch_scale(magnify_pixels(0.1), Pixel), 1.1);
        near(pinch_scale(magnify_pixels(-1.0), Pixel), (-0.3f64).exp());
    }

    #[test]
    fn two_fingers_sit_around_the_centre_along_the_diagonal_at_a_span_that_fits() {
        let f = pinch_fingers(MID, 300.0, BOX);
        near(span(f), 300.0);
        near(mid(f).x, 150.0);
        near(mid(f).y, 325.0);
        // The first finger up and to the left.
        assert!(f[0].x < f[1].x && f[0].y < f[1].y);
        let d = BOX.diagonal();
        near(pinch_span(1.0, BOX), d * PINCH_MIN_SPAN);
        near(pinch_span(1e6, BOX), d * (1.0 - 2.0 * PINCH_MARGIN));
        near(pinch_span(f64::NAN, BOX), d * PINCH_MIN_SPAN);
    }

    #[test]
    fn near_an_edge_the_pair_slides_inward_and_keeps_its_span() {
        for at in [spot(0.0, 0.0), spot(300.0, 650.0), spot(5.0, 600.0), spot(290.0, 20.0), spot(-50.0, 900.0)] {
            for s in [10.0, 200.0, 400.0, 2000.0] {
                for screen in [BOX, Size { width: 800.0, height: 360.0 }] {
                    let f = pinch_fingers(at, s, screen);
                    inside(f, screen, PINCH_MARGIN);
                    near(span(f), pinch_span(s, screen));
                }
            }
        }
    }

    #[test]
    fn the_mouse_has_one_finger_and_the_other_is_across_the_centre_never_on_it() {
        assert_eq!(mirror_fingers(spot(250.0, 500.0), BOX), [spot(250.0, 500.0), spot(50.0, 150.0)]);
        // Outside the screen (the button held past its edge), the pointer is kept on it.
        assert_eq!(mirror_fingers(spot(400.0, -20.0), BOX), [spot(300.0, 0.0), spot(0.0, 650.0)]);
        let close = mirror_fingers(spot(151.0, 325.0), BOX);
        near(span(close), BOX.diagonal() * MIRROR_MIN_SPAN);
        assert!(close[0].x > close[1].x);
        near(close[0].y, 325.0);
        near(span(mirror_fingers(MID, BOX)), BOX.diagonal() * MIRROR_MIN_SPAN);
    }

    fn part(phase: TouchPhase, path: &[f64]) -> Part {
        Part::new(phase, path.to_vec())
    }

    const A: Fingers = [spot(0.3, 0.4), spot(0.7, 0.6)];
    const B: Fingers = [spot(0.25, 0.35), spot(0.75, 0.65)];

    #[test]
    fn both_fingers_go_down_together_move_and_lift_with_ms_since_the_press() {
        let (mut s, mut out) = (PinchStream::default(), Vec::new());
        s.moved(B, 0.0, &mut out);
        s.up(None, 0.0, &mut out);
        assert!(out.is_empty());
        s.down(A, 100.0, &mut out);
        s.moved([spot(0.30001, 0.4), A[1]], 108.0, &mut out);
        s.moved(B, 116.0, &mut out);
        s.up(None, 132.0, &mut out);
        assert!(!s.active());
        assert_eq!(out, [part(Down, &[0.3, 0.4, 0.7, 0.6, 0.0]), part(Move, &[0.25, 0.35, 0.75, 0.65, 16.0]), part(Up, &[])]);
        out.clear();
        s.down(A, 200.0, &mut out);
        s.down(B, 205.0, &mut out);
        s.up(Some(A), 215.0, &mut out);
        assert_eq!(out[1..], [part(Cancel, &[]), part(Down, &[0.25, 0.35, 0.75, 0.65, 0.0]), part(Up, &[0.3, 0.4, 0.7, 0.6, 10.0])]);
    }

    #[test]
    fn within_a_frame_only_where_the_fingers_end_goes_and_still_fingers_are_kept_down() {
        let (mut s, mut out) = (PinchStream::default(), Vec::new());
        s.set_frame(16.0);
        s.down(A, 0.0, &mut out);
        for ms in 1..=10 {
            s.moved([spot(0.3 - f64::from(ms) / 100.0, 0.4), A[1]], f64::from(ms), &mut out);
        }
        assert_eq!(out[1..], [part(Move, &[0.29, 0.4, 0.7, 0.6, 1.0])]);
        assert_eq!(s.due(), Some(17.0));
        s.tick(17.0, &mut out);
        assert_eq!(out[2..], [part(Move, &[0.2, 0.4, 0.7, 0.6, 10.0])]);
        assert_eq!(s.due(), Some(17.0 + TOUCH_KEEPALIVE_MS));
        s.tick(17.0 + TOUCH_KEEPALIVE_MS, &mut out);
        assert_eq!(out[3..], [part(Move, &[])]);
        s.cancel(1100.0, &mut out);
        assert_eq!(s.due(), None);
    }

    fn at(place: &Place) -> Fingers {
        let (Place::Down(f) | Place::Move(f) | Place::Up(f)) = place;
        *f
    }

    #[test]
    fn a_pinch_out_starts_close_and_a_pinch_in_starts_wide() {
        let (mut p, mut out) = (WheelPinch::default(), Vec::new());
        p.add(0.1f64.exp(), MID, BOX, 0.0, &mut out);
        p.add(0.1f64.exp(), MID, BOX, 0.0, &mut out);
        assert!(matches!(out[..], [Place::Down(_), Place::Move(_), Place::Move(_)]));
        near(span(at(&out[0])), BOX.diagonal() * PINCH_START_IN);
        near(span(at(&out[2])), BOX.diagonal() * PINCH_START_IN * 0.2f64.exp());
        p.clear();
        out.clear();
        p.end(&mut out);
        assert!(out.is_empty());
        p.add(0.9, MID, BOX, 0.0, &mut out);
        near(span(at(&out[0])), BOX.diagonal() * PINCH_START_OUT);
        assert!(span(at(&out[1])) < span(at(&out[0])));
        p.clear();
        p.add(1.1, spot(0.0, 0.0), Size::default(), 0.0, &mut out);
        assert!(!p.active());
    }

    #[test]
    fn the_fingers_stop_at_what_fits_and_turn_back_at_once() {
        let (mut p, mut out) = (WheelPinch::default(), Vec::new());
        for _ in 0..100 {
            p.add(0.3f64.exp(), MID, BOX, 0.0, &mut out);
        }
        out.iter().for_each(|place| inside(at(place), BOX, PINCH_MARGIN));
        let widest = span(at(&out[100]));
        near(widest, pinch_span(1e9, BOX));
        p.add(0.9, MID, BOX, 0.0, &mut out);
        assert!(span(at(&out[101])) < widest);
    }

    #[test]
    fn the_fingers_lift_once_the_wheel_rests_and_the_next_pinch_starts_afresh() {
        let (mut p, mut out) = (WheelPinch::default(), Vec::new());
        p.add(1.05, spot(100.0, 100.0), BOX, 0.0, &mut out);
        p.add(1.05, spot(120.0, 120.0), BOX, 200.0, &mut out);
        p.tick(449.0, &mut out);
        assert!(p.active());
        p.tick(450.0, &mut out);
        assert!(!p.active());
        assert!(matches!(out[..], [Place::Down(_), Place::Move(_), Place::Move(_), Place::Up(_)]));
        // The centre stayed where the pinch began.
        near(mid(at(&out[2])).x, mid(at(&out[0])).x);
        p.add(1.05, spot(200.0, 400.0), BOX, 500.0, &mut out);
        assert!(matches!(out[4], Place::Down(_)));
        p.end(&mut out);
        p.end(&mut out);
        assert_eq!(out.len(), 7);
    }

    #[test]
    fn a_drag_pinch_goes_to_the_turned_phone_with_its_dots_on_the_screen_as_shown() {
        let screen = Some(Screen { size: Size { width: 400.0, height: 200.0 }, turn: 90 });
        let (mut p, mut out) = (PinchControl::default(), Vec::new());
        p.drag_start(1, spot(400.0, 0.0), screen, 0.0, &mut out);
        assert_eq!(out, [part(Down, &[0.0, 0.0, 1.0, 1.0, 0.0])]);
        assert_eq!(p.marks(), [Mark { x: 400.0, y: 0.0, down: true }, Mark { x: 0.0, y: 200.0, down: true }]);
        assert!(!p.drag_move(2, spot(300.0, 50.0), screen, 10.0, &mut out));
        // A wheel step does not join a drag.
        p.wheel_at(1.1, spot(10.0, 10.0), screen, 10.0, &mut out);
        assert!(p.drag_move(1, spot(300.0, 50.0), screen, 20.0, &mut out));
        assert!(p.drag_end(1, spot(300.0, 50.0), screen, 30.0, &mut out));
        assert_eq!(out[1..], [part(Move, &[0.25, 0.25, 0.75, 0.75, 20.0]), part(Up, &[])]);
        assert!(!p.active() && p.marks().iter().all(|m| !m.down));
    }

    #[test]
    fn only_well_formed_moves_and_releases_go_to_the_phone() {
        assert!(pinch_event(Move, vec![0.1, 0.2, 0.3, 0.4, 16.0]).is_some());
        assert!(pinch_event(Cancel, vec![]).is_some());
        assert!(pinch_event(Down, vec![0.1, 0.2, 0.3, 0.4, 0.0]).is_none());
        assert!(pinch_event(Move, vec![0.1, 0.2, 16.0]).is_none());
        assert!(pinch_event(Move, vec![0.0; (MAX_PINCH_POINTS + 1) * 5]).is_none());
    }
}
