//! One finger on the phone sent as it happens (`control.touch`), and touches in order behind the
//! requests before them.

use std::collections::VecDeque;

use calm_types::protocol::TouchPhase;
use calm_types::requests::ControlTouchDown;

use crate::geometry::{Spot, round, spot, unturn};
use crate::pace::{FRAME_MS, Pace};
use crate::soonest;

/// Points one part of a touch may carry: the phone keeps no more.
pub const MAX_TOUCH_POINTS: usize = 400;
/// While the button is held still, the phone hears this often that the finger is still down; it
/// lifts a finger it has not heard of for 3 s.
pub const TOUCH_KEEPALIVE_MS: f64 = 1000.0;

/// A point 0..1 of the frame, and ms since the press began.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct TouchPoint {
    pub x: f64,
    pub y: f64,
    pub t: f64,
}

impl TouchPoint {
    pub fn new(at: Spot, t: f64) -> Self {
        Self { x: at.x, y: at.y, t }
    }
    pub fn at(self) -> Spot {
        spot(self.x, self.y)
    }
    /// The point on the phone's frame, for one on the screen as shown.
    pub fn unturn(self, turn: u16) -> Self {
        Self::new(unturn(self.at(), turn), self.t)
    }
}

/// The flat x, y, t list a gesture or touch carries, rounded so the message stays small.
pub fn flat_path(points: impl IntoIterator<Item = TouchPoint>) -> Vec<f64> {
    points.into_iter().flat_map(|p| [round(p.x), round(p.y), p.t.round().max(0.0)]).collect()
}

/// The `control.touch` event for a move or release from the phone screen window, or `None` for one
/// that is not well formed. The press is a request and goes the usual way; this is what follows it,
/// sent with no answer.
pub fn touch_event(phase: TouchPhase, path: Vec<f64>) -> Option<ControlTouchDown> {
    well_formed(phase, &path, 3, MAX_TOUCH_POINTS).then_some(ControlTouchDown { phase, path, time: None })
}

pub(crate) fn well_formed(phase: TouchPhase, path: &[f64], each: usize, most: usize) -> bool {
    phase != TouchPhase::Down && path.len().is_multiple_of(each) && path.len() <= most * each && path.iter().all(|v| v.is_finite())
}

/// A part of a touch or pinch on its way out.
#[derive(Clone, Debug, PartialEq)]
pub struct Part {
    pub phase: TouchPhase,
    pub path: Vec<f64>,
}

impl Part {
    pub(crate) fn new(phase: TouchPhase, path: Vec<f64>) -> Self {
        Self { phase, path }
    }
}

/// One touch on the phone sent as it happens (phones whose `screen.start` reply has `touch: true`):
/// the press as the button goes down, each move as the pointer moves, the release as it comes up.
/// Points are on the phone's frame with ms since the press; a point where the finger already is
/// goes nowhere.
///
/// Each call adds to `out` the parts to send now, in order. The first move goes at once; more within
/// the same frame gather and go together at [`Self::due`], or ahead of the release.
#[derive(Clone, Debug)]
pub struct TouchStream {
    last: Option<Spot>,
    held: Vec<f64>,
    last_sent: f64,
    pace: Pace,
}

impl Default for TouchStream {
    fn default() -> Self {
        Self { last: None, held: Vec::new(), last_sent: 0.0, pace: Pace::new(FRAME_MS) }
    }
}

impl TouchStream {
    /// The display's frame, in ms: moves go no more often.
    pub fn set_frame(&mut self, ms: f64) {
        self.pace.every = ms;
    }

    /// A finger is down on the phone.
    pub fn active(&self) -> bool {
        self.last.is_some()
    }

    pub fn down(&mut self, at: Spot, now: f64, out: &mut Vec<Part>) {
        self.cancel(now, out);
        let path = flat_path([TouchPoint::new(at, 0.0)]);
        self.last = Some(spot(path[0], path[1]));
        self.pace.reset();
        self.send(TouchPhase::Down, path, now, out);
    }

    pub fn moved(&mut self, points: impl IntoIterator<Item = TouchPoint>, now: f64, out: &mut Vec<Part>) {
        if !self.active() {
            return;
        }
        let fresh = self.fresh(points);
        self.held.extend(fresh);
        if self.pace.free(now) {
            self.flush(now, out);
        }
    }

    /// The button came up, at `at` when the window saw where.
    pub fn up(&mut self, at: Option<TouchPoint>, now: f64, out: &mut Vec<Part>) {
        if !self.active() {
            return;
        }
        self.flush(now, out);
        let path = self.fresh(at);
        self.last = None;
        self.send(TouchPhase::Up, path, now, out);
    }

    /// The window lost the pointer: the finger lifts where it is.
    pub fn cancel(&mut self, now: f64, out: &mut Vec<Part>) {
        self.held.clear();
        if self.last.take().is_some() {
            self.send(TouchPhase::Cancel, Vec::new(), now, out);
        }
    }

    pub fn due(&self) -> Option<f64> {
        self.last?;
        soonest([(!self.held.is_empty()).then(|| self.pace.next()), Some(self.last_sent + TOUCH_KEEPALIVE_MS)])
    }

    pub fn tick(&mut self, now: f64, out: &mut Vec<Part>) {
        if !self.active() {
            return;
        }
        if self.pace.free(now) {
            self.flush(now, out);
        }
        if now >= self.last_sent + TOUCH_KEEPALIVE_MS {
            self.send(TouchPhase::Move, Vec::new(), now, out);
        }
    }

    fn flush(&mut self, now: f64, out: &mut Vec<Part>) {
        if !self.held.is_empty() {
            let path = std::mem::take(&mut self.held);
            self.pace.went(now);
            self.send(TouchPhase::Move, path, now, out);
        }
    }

    fn fresh(&mut self, points: impl IntoIterator<Item = TouchPoint>) -> Vec<f64> {
        let mut out = Vec::new();
        for &[x, y, t] in flat_path(points).as_chunks().0 {
            let at = Some(spot(x, y));
            if self.last != at {
                self.last = at;
                out.extend([x, y, t]);
            }
        }
        out
    }

    fn send(&mut self, phase: TouchPhase, path: Vec<f64>, now: f64, out: &mut Vec<Part>) {
        self.last_sent = now;
        out.push(Part::new(phase, path));
    }
}

/// A press waiting its turn, and the parts after it.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TurnId(u64);

/// What to do with a part given to [`TouchOrder::push`].
#[derive(Debug, PartialEq)]
pub enum Pushed<P> {
    /// It goes now, with no answer awaited.
    Go(P),
    /// It waits. The caller puts this turn in line behind the earlier requests and calls
    /// [`TouchOrder::release`] when it comes.
    Wait(TurnId),
    /// It waits with its press, or went nowhere with it.
    Held,
}

/// Parts of touches in order behind the requests before them: a press waits while earlier input is
/// still being answered (so a tap never overtakes the text typed before it), and the parts after it
/// wait with it. Each press waiting so takes its own place in line, so a second press waits for text
/// typed after the first. A press cancelled before it went out goes nowhere: the phone never sees
/// it. Otherwise each part goes at once.
#[derive(Debug)]
pub struct TouchOrder<P> {
    turns: VecDeque<(TurnId, Vec<P>)>,
    /// The latest press still waiting takes the parts that come.
    open: bool,
    next: u64,
}

impl<P> Default for TouchOrder<P> {
    fn default() -> Self {
        Self { turns: VecDeque::new(), open: false, next: 0 }
    }
}

impl<P> TouchOrder<P> {
    /// `busy`: earlier input is not answered yet.
    pub fn push(&mut self, phase: TouchPhase, part: P, busy: bool) -> Pushed<P> {
        let held = if self.open { self.turns.back_mut() } else { None };
        match (phase, held) {
            (TouchPhase::Cancel, Some((_, parts))) => {
                // Its press has not gone out: drop the whole touch rather than tap it down and up.
                parts.clear();
                self.open = false;
                Pushed::Held
            }
            (TouchPhase::Move | TouchPhase::Up, Some((_, parts))) => {
                parts.push(part);
                Pushed::Held
            }
            // A press goes at once only with nothing before it still waiting, a press of its own included.
            (TouchPhase::Down, held) if held.is_some() || busy => {
                self.next += 1;
                let id = TurnId(self.next);
                self.turns.push_back((id, vec![part]));
                self.open = true;
                Pushed::Wait(id)
            }
            _ => Pushed::Go(part),
        }
    }

    /// The turn came: its parts, to send now in order.
    pub fn release(&mut self, id: TurnId) -> Vec<P> {
        let Some(at) = self.turns.iter().position(|(turn, _)| *turn == id) else { return Vec::new() };
        if at + 1 == self.turns.len() {
            self.open = false;
        }
        self.turns.remove(at).map(|(_, parts)| parts).unwrap_or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use TouchPhase::*;

    fn p(x: f64, y: f64, t: f64) -> TouchPoint {
        TouchPoint { x, y, t }
    }

    fn part(phase: TouchPhase, path: &[f64]) -> Part {
        Part::new(phase, path.to_vec())
    }

    #[test]
    fn a_path_goes_flat_and_turns_back_with_its_timing() {
        assert_eq!(flat_path([p(0.123456, 0.5, 0.0), p(1.0, 0.25, 33.6)]), [0.1235, 0.5, 0.0, 1.0, 0.25, 34.0]);
        // Up the turned picture is right to left on the phone.
        let back = [p(0.5, 0.9, 0.0), p(0.5, 0.1, 120.0)].map(|p| p.unturn(90));
        assert_eq!(back, [p(0.9, 0.5, 0.0), p(0.1, 0.5, 120.0)]);
    }

    #[test]
    fn press_moves_and_release_go_as_they_happen_only_where_the_pointer_went() {
        let (mut finger, mut out) = (TouchStream::default(), Vec::new());
        finger.down(spot(0.5, 0.5), 0.0, &mut out);
        assert!(finger.active());
        finger.moved([p(0.5, 0.5, 8.0), p(0.5, 0.6, 16.0), p(0.5, 0.7, 24.4)], 25.0, &mut out);
        // Still: nothing to send.
        finger.moved([p(0.5, 0.7, 40.0)], 60.0, &mut out);
        finger.up(Some(p(0.5, 0.7, 90.0)), 90.0, &mut out);
        assert!(!finger.active());
        // Nothing goes once the finger is up.
        finger.moved([p(0.1, 0.1, 100.0)], 100.0, &mut out);
        finger.up(None, 100.0, &mut out);
        assert_eq!(out, [part(Down, &[0.5, 0.5, 0.0]), part(Move, &[0.5, 0.6, 16.0, 0.5, 0.7, 24.0]), part(Up, &[])]);
    }

    #[test]
    fn the_first_move_goes_at_once_and_the_rest_once_a_frame_with_nothing_lost() {
        let (mut finger, mut out) = (TouchStream::default(), Vec::new());
        finger.set_frame(16.0);
        finger.down(spot(0.0, 0.0), 0.0, &mut out);
        out.clear();
        // A 1000 Hz mouse.
        for ms in 1..=20 {
            let t = f64::from(ms);
            if finger.due().is_some_and(|due| due <= t) {
                finger.tick(t, &mut out);
            }
            finger.moved([p(t / 100.0, 0.0, t)], t, &mut out);
        }
        assert_eq!(out.len(), 2);
        assert_eq!(out[0], part(Move, &[0.01, 0.0, 1.0]));
        assert_eq!(out[1].path.len(), 15 * 3);
        // The release takes what still waits ahead of it, with no frame in between.
        finger.up(Some(p(0.21, 0.0, 21.0)), 21.0, &mut out);
        assert_eq!(out[2], part(Move, &[0.17, 0.0, 17.0, 0.18, 0.0, 18.0, 0.19, 0.0, 19.0, 0.2, 0.0, 20.0]));
        assert_eq!(out[3], part(Up, &[0.21, 0.0, 21.0]));
        assert_eq!(finger.due(), None);
    }

    #[test]
    fn a_new_press_lets_go_of_the_old_one_first() {
        let (mut finger, mut out) = (TouchStream::default(), Vec::new());
        finger.down(spot(0.1, 0.1), 0.0, &mut out);
        finger.down(spot(0.9, 0.9), 5.0, &mut out);
        finger.cancel(9.0, &mut out);
        assert_eq!(out.iter().map(|p| p.phase).collect::<Vec<_>>(), [Down, Cancel, Down, Cancel]);
    }

    #[test]
    fn a_finger_held_still_tells_the_phone_it_is_still_down_until_it_lifts() {
        let (mut finger, mut out) = (TouchStream::default(), Vec::new());
        finger.down(spot(0.3, 0.3), 0.0, &mut out);
        for _ in 0..2 {
            let due = finger.due().unwrap();
            finger.tick(due, &mut out);
        }
        assert_eq!(out[1..], [part(Move, &[]), part(Move, &[])]);
        assert_eq!(finger.due(), Some(3.0 * TOUCH_KEEPALIVE_MS));
        finger.up(None, 2100.0, &mut out);
        assert_eq!(finger.due(), None);
    }

    /// Requests one at a time, as the window sends them, with touches ordered among them.
    #[derive(Default)]
    struct Line {
        order: TouchOrder<&'static str>,
        chain: VecDeque<Result<&'static str, TurnId>>,
        went: Vec<&'static str>,
    }

    impl Line {
        fn push(&mut self, phase: TouchPhase, name: &'static str) {
            match self.order.push(phase, name, !self.chain.is_empty()) {
                Pushed::Go(name) => self.went.push(name),
                Pushed::Wait(turn) => self.chain.push_back(Err(turn)),
                Pushed::Held => {}
            }
        }
        fn run(&mut self) {
            while let Some(step) = self.chain.pop_front() {
                match step {
                    Ok(name) => self.went.push(name),
                    Err(turn) => self.went.extend(self.order.release(turn)),
                }
            }
        }
    }

    #[test]
    fn a_press_waits_for_text_before_it_and_its_parts_stay_behind_it() {
        let mut line = Line::default();
        line.chain.push_back(Ok("text 1"));
        line.push(Down, "down 1");
        line.push(Up, "up 1");
        line.chain.push_back(Ok("text 2"));
        line.push(Down, "down 2");
        line.push(Move, "move 2");
        assert!(line.went.is_empty());
        line.run();
        assert_eq!(line.went, ["text 1", "down 1", "up 1", "text 2", "down 2", "move 2"]);
        // Nothing waits now: the rest goes at once.
        line.push(Up, "up 2");
        line.push(Down, "down 3");
        line.push(Cancel, "cancel 3");
        assert_eq!(line.went[6..], ["up 2", "down 3", "cancel 3"]);
    }

    #[test]
    fn a_press_cancelled_before_it_went_out_never_reaches_the_phone() {
        let mut line = Line::default();
        line.chain.push_back(Ok("text"));
        line.push(Down, "down 1");
        line.push(Move, "move 1");
        line.push(Cancel, "cancel 1");
        line.push(Down, "down 2");
        line.push(Up, "up 2");
        line.run();
        assert_eq!(line.went, ["text", "down 2", "up 2"]);
    }

    #[test]
    fn only_well_formed_moves_and_releases_go_to_the_phone() {
        assert_eq!(touch_event(Move, vec![0.1, 0.2, 16.0]).map(|e| e.path), Some(vec![0.1, 0.2, 16.0]));
        assert!(touch_event(Up, vec![]).is_some());
        assert!(touch_event(Down, vec![0.1, 0.2, 0.0]).is_none());
        assert!(touch_event(Move, vec![0.1, 0.2]).is_none());
        assert!(touch_event(Move, vec![0.1, f64::NAN, 3.0]).is_none());
        assert!(touch_event(Move, vec![0.0; (MAX_TOUCH_POINTS + 1) * 3]).is_none());
    }
}
