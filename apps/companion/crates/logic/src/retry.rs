//! Try again for a request that failed.

/// While the phone is still answering, the button shows that and takes no more presses: a second
/// press would ask again, and a late failure could then replace a good answer. `L` marks one state
/// of the request, such as the version of its answer; the wait ends once that changes, whatever the
/// phone said.
#[derive(Clone, Copy, Debug, Default)]
pub struct Retry<L> {
    pressed_on: Option<L>,
}

impl<L: PartialEq> Retry<L> {
    pub fn waiting(&self, load: &L) -> bool {
        self.pressed_on.as_ref() == Some(load)
    }

    /// Whether to ask again: false while the last press still waits.
    pub fn press(&mut self, load: L) -> bool {
        if self.waiting(&load) {
            return false;
        }
        self.pressed_on = Some(load);
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_second_press_waits_for_the_answer_of_the_first() {
        let mut retry = Retry::default();
        assert!(!retry.waiting(&1));
        assert!(retry.press(1));
        assert!(retry.waiting(&1) && !retry.press(1));
        // It failed again: a new state, so it can be pressed again.
        assert!(!retry.waiting(&2) && retry.press(2));
    }
}
