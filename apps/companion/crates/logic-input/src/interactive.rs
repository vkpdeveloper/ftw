//! Whether the person is controlling the phone from the mirror right now: the pointer is on the
//! phone's screen and pressed, dragged, scrolled or typed lately. Only moving the pointer over the
//! picture does not count: nothing goes to the phone for it. While it is, the window tells a phone
//! that lists `interactiveVideo` to keep less video waiting (`screen.set` with `interactive`), so a
//! tap shows sooner, and newer phones keep their Wi-Fi awake with `screen.nudge`; once idle or
//! away, the usual targets come back.

use calm_types::requests::ScreenSet;

/// No input for this long and the person is only watching again.
pub const INTERACTIVE_IDLE_MS: f64 = 1500.0;

#[derive(Clone, Debug)]
pub struct InteractiveWatch {
    over: bool,
    last: f64,
    idle: f64,
}

impl Default for InteractiveWatch {
    fn default() -> Self {
        Self::new(INTERACTIVE_IDLE_MS)
    }
}

impl InteractiveWatch {
    pub fn new(idle: f64) -> Self {
        Self { over: false, last: f64::NEG_INFINITY, idle }
    }

    /// The pointer pressed, dragged or scrolled on the screen: it is over it, and active.
    pub fn pointer(&mut self, now: f64) {
        self.over = true;
        self.last = now;
    }

    /// The pointer only moved over the screen: it is over it, but that sends the phone nothing.
    pub fn hover(&mut self) {
        self.over = true;
    }

    /// A key went to the phone; counts only with the pointer on the screen.
    pub fn key(&mut self, now: f64) {
        if self.over {
            self.last = now;
        }
    }

    pub fn leave(&mut self) {
        self.over = false;
    }

    pub fn on(&self, now: f64) -> bool {
        self.over && now < self.last + self.idle
    }

    /// When [`Self::on`] turns false by itself. Still set right after, so a check at that time sees it.
    pub fn until(&self) -> Option<f64> {
        (self.over && self.last.is_finite()).then_some(self.last + self.idle)
    }
}

/// What the phone was last told, so only a change goes. It outlives control and a short reconnect:
/// a share taken back hears again what changed meanwhile.
#[derive(Clone, Debug, Default)]
pub struct InteractiveAsk {
    asked: bool,
}

impl InteractiveAsk {
    /// `ready`: the share runs, and the phone lists `interactiveVideo` and takes `screen.set`.
    pub fn next(&mut self, ready: bool, interacting: bool) -> Option<ScreenSet> {
        if !ready || interacting == self.asked {
            return None;
        }
        self.asked = interacting;
        Some(ScreenSet {
            max_size: None,
            bitrate: None,
            awake: None,
            low_latency: None,
            interactive: Some(interacting),
            stats: None,
            paused: None,
            frame_rate60: None,
            thread_boost: None,
            thermal: None,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn on_with_the_pointer_used_and_off_once_idle_or_away() {
        let mut w = InteractiveWatch::new(3000.0);
        assert!(!w.on(0.0));
        assert_eq!(w.until(), None);
        w.pointer(100.0);
        assert!(w.on(100.0));
        assert_eq!(w.until(), Some(3100.0));
        assert!(w.on(3099.0));
        assert!(!w.on(3100.0));
        w.pointer(5000.0);
        assert!(w.on(5000.0));
        w.leave();
        assert!(!w.on(5001.0));
        assert_eq!(w.until(), None);
    }

    #[test]
    fn typing_keeps_it_on_only_with_the_pointer_on_the_screen() {
        let mut w = InteractiveWatch::new(3000.0);
        w.key(0.0);
        assert!(!w.on(0.0));
        w.pointer(0.0);
        w.key(2500.0);
        assert!(w.on(5000.0));
        w.leave();
        w.key(6000.0);
        assert!(!w.on(6000.0));
    }

    #[test]
    fn moving_over_the_screen_is_over_it_but_not_active() {
        let mut w = InteractiveWatch::default();
        w.hover();
        assert!(!w.on(0.0));
        assert_eq!(w.until(), None);
        // A key typed with the pointer only resting on the screen still counts.
        w.key(10.0);
        assert!(w.on(10.0));
        w.hover();
        assert!(!w.on(10.0 + INTERACTIVE_IDLE_MS));
    }

    #[test]
    fn the_phone_hears_only_changes_and_a_missed_one_after_a_reconnect() {
        let mut ask = InteractiveAsk::default();
        assert_eq!(ask.next(true, false), None);
        assert_eq!(ask.next(true, true).and_then(|s| s.interactive), Some(true));
        assert_eq!(ask.next(true, true), None);
        // The connection dropped while it was on; it went off meanwhile.
        assert_eq!(ask.next(false, false), None);
        assert_eq!(ask.next(true, false).and_then(|s| s.interactive), Some(false));
    }
}
