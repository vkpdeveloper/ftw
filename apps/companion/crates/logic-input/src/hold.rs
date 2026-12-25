//! A held side key (volume) in the phone's frame.

/// The first repeat after this many ms, like a phone's own key.
pub const HOLD_FIRST: f64 = 400.0;
/// Then one step every this many ms.
pub const HOLD_EVERY: f64 = 140.0;
/// At most this many repeats from one press, so a release the window never saw can't run on.
pub const HOLD_MAX: u32 = 40;

/// The wait before repeat number `repeats` (0 for the first), or `None` once it repeated enough.
pub fn hold_delay(repeats: u32) -> Option<f64> {
    match repeats {
        0 => Some(HOLD_FIRST),
        n if n < HOLD_MAX => Some(HOLD_EVERY),
        _ => None,
    }
}

/// One side key: [`Self::press`] as it goes down (send its first step then), [`Self::tick`] says
/// when a repeat goes, [`Self::release`] on release, lost capture or a window that lost focus.
/// Send repeats with `held: true` ([`crate::control::Control::nav`]). Lock goes once.
#[derive(Clone, Debug, Default)]
pub struct HoldKey {
    down: bool,
    repeats: u32,
    due: Option<f64>,
}

impl HoldKey {
    /// `repeats`: the key repeats while held (all but lock).
    pub fn press(&mut self, repeats: bool, now: f64) {
        *self = Self { down: true, repeats: 0, due: repeats.then_some(now + HOLD_FIRST) };
    }

    pub fn release(&mut self) {
        *self = Self::default();
    }

    /// Drawn sunk into the rail.
    pub fn is_down(&self) -> bool {
        self.down
    }

    pub fn due(&self) -> Option<f64> {
        self.due
    }

    /// True when a repeat goes now.
    pub fn tick(&mut self, now: f64) -> bool {
        if self.due.is_none_or(|due| now < due) {
            return false;
        }
        self.repeats += 1;
        self.due = hold_delay(self.repeats).map(|wait| now + wait);
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn waits_a_moment_then_repeats_steadily_and_stops_on_its_own() {
        let mut key = HoldKey::default();
        key.press(true, 1000.0);
        assert!(key.is_down());
        assert!(!key.tick(1399.0));
        let mut at = Vec::new();
        while let Some(due) = key.due() {
            assert!(key.tick(due));
            at.push(due - 1000.0);
        }
        assert_eq!(at[..3], [400.0, 540.0, 680.0]);
        assert_eq!(at.len(), HOLD_MAX as usize);
        assert!(at[at.len() - 1] < 10_000.0);
    }

    #[test]
    fn a_release_ends_it_and_lock_never_repeats() {
        let mut key = HoldKey::default();
        key.press(true, 0.0);
        key.release();
        assert!(!key.is_down());
        assert!(!key.tick(5000.0));
        key.press(false, 0.0);
        assert!(key.is_down());
        assert_eq!(key.due(), None);
    }
}
