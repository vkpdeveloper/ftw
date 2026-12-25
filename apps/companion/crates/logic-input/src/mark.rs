//! The soft dot under a press.

use crate::geometry::Spot;

/// A soft dot where the pointer presses the phone's screen, shown at once, so a click shows before
/// the phone's own picture of it can come back. It follows a drag and fades as the button comes up.
///
/// Drawn as a 26 px circle centred on the point, white at 0.3, that comes in from 0.6 of its size
/// at once and goes over 220 ms to 1.35 of it once `down` is false.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Mark {
    /// Whole px of the screen as shown, from its top left.
    pub x: f64,
    pub y: f64,
    pub down: bool,
}

impl Mark {
    pub(crate) fn press(&mut self, at: Spot) {
        *self = Self { x: at.x.round(), y: at.y.round(), down: true };
    }
    pub(crate) fn follow(&mut self, at: Spot) {
        if self.down {
            self.press(at);
        }
    }
    pub(crate) fn lift(&mut self) {
        self.down = false;
    }
}
