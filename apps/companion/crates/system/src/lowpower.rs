//! When Liquid glass draws plainly: solid fills and no blur behind its panels. A blur is redrawn whenever anything
//! under it moves, which costs a Mac's GPU; nobody needs it in a window they are not looking at, while the Mac
//! saves power (Low Power Mode) or when they asked macOS to reduce transparency.

use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::Millis;

use crate::lock;
use crate::machine::{Cmd, Machine};

/// How often, at most, a window coming to the front asks whether Low Power Mode changed.
const LOOK_EVERY: Millis = 60_000;

/// Whether `pmset -g` says Low Power Mode is on: `lowpowermode 1`, or on Macs that also have High Power Mode,
/// `powermode 1`.
pub fn low_power(pmset: &str) -> bool {
    pmset.lines().any(|line| matches!(line.split_whitespace().collect::<Vec<_>>()[..], ["lowpowermode" | "powermode", "1"]))
}

/// Whether this window draws its glass plainly now: always while `plain`, and while it is in the background or out
/// of sight.
pub fn plain_now(plain: bool, focused: bool, visible: bool) -> bool {
    plain || !focused || !visible
}

#[derive(Default)]
struct State {
    low_power: bool,
    reduced: bool,
    looked_at: Millis,
    /// Each ask is numbered, and an answer older than one already taken is dropped.
    asked: u64,
    answered: u64,
}

/// Follows both on a Mac. The system says nothing of Low Power Mode here, so `pmset -g` is asked at start, when the
/// Mac wakes or moves between battery and power ([`Self::look`]), and at most once a minute when a window comes to
/// the front ([`Self::focused`]): the person may have switched it from Control Center meanwhile. Never on a timer.
pub struct PlainGlass {
    machine: Arc<dyn Machine>,
    on_change: Box<dyn Fn() + Send + Sync>,
    state: Mutex<State>,
}

impl PlainGlass {
    pub fn new(machine: Arc<dyn Machine>, on_change: impl Fn() + Send + Sync + 'static) -> Self {
        Self { machine, on_change: Box::new(on_change), state: Mutex::default() }
    }

    /// Whether every window draws its glass plainly, whatever its focus.
    pub fn plain(&self) -> bool {
        let state = lock(&self.state);
        state.low_power || state.reduced
    }

    pub async fn look(&self) {
        let ask = {
            let mut state = lock(&self.state);
            state.looked_at = self.machine.now();
            state.asked += 1;
            state.asked
        };
        let done = self.machine.run(Cmd::new(["/usr/bin/pmset", "-g"], Duration::from_secs(3))).await;
        if done.ok() {
            self.set(|state| {
                if ask >= state.answered {
                    state.answered = ask;
                    state.low_power = low_power(&done.stdout);
                }
            });
        }
    }

    pub async fn focused(&self) {
        if self.machine.now() - lock(&self.state).looked_at >= LOOK_EVERY {
            self.look().await;
        }
    }

    /// Reduce transparency, as it is and as it changes.
    pub fn reduced_transparency(&self, reduced: bool) {
        self.set(|state| state.reduced = reduced);
    }

    fn set(&self, change: impl FnOnce(&mut State)) {
        let was = self.plain();
        change(&mut lock(&self.state));
        if self.plain() != was {
            (self.on_change)();
        }
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicUsize, Ordering};

    use super::*;
    use crate::fakes::FakeMachine;

    #[test]
    fn low_power_mode_is_read_from_pmset() {
        for (out, on) in [
            ("System-wide power settings:\nCurrently in use:\n lowpowermode         1\n sleep 1\n", true),
            (" lowpowermode         0\n", false),
            // Macs with High Power Mode: 1 is low, 2 is high.
            (" powermode            1\n", true),
            (" powermode            2\n", false),
            (" lowpowermode 1 (imposed)\n", false),
            ("", false),
        ] {
            assert_eq!(low_power(out), on, "{out:?}");
        }
    }

    #[tokio::test]
    async fn a_window_in_front_asks_at_most_once_a_minute_and_only_a_change_is_told() {
        let machine = Arc::new(FakeMachine::default());
        machine.at(1_000_000);
        machine.answers(&["/usr/bin/pmset", "-g"], " lowpowermode 1\n");
        let told = Arc::new(AtomicUsize::new(0));
        let count = told.clone();
        let glass = PlainGlass::new(machine.clone(), move || {
            count.fetch_add(1, Ordering::Relaxed);
        });
        assert!(!glass.plain());
        glass.look().await;
        assert!(glass.plain());
        glass.focused().await;
        assert_eq!(machine.ran().len(), 1);
        machine.at(1_000_000 + LOOK_EVERY);
        glass.focused().await;
        assert_eq!(machine.ran().len(), 2);
        glass.reduced_transparency(true);
        assert_eq!(told.load(Ordering::Relaxed), 1);
        assert!(!plain_now(false, true, true) && plain_now(false, false, true) && plain_now(true, true, true));
    }
}
