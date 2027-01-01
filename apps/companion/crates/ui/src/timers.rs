//! Something to do in a moment: `ui.after(tx, Duration::from_millis(220), |ui, tx| ..)`.
//! No timer thread: the window sleeps until the time comes, then [`Ui::poll`] runs it.

use std::time::Duration;

use calm_types::Millis;
use rune::{Cx, Tx};

use crate::Ui;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TimerId(u64);

type Run = Box<dyn FnOnce(&mut Ui, &mut Tx)>;

struct Timer {
    id: TimerId,
    due: Millis,
    run: Run,
}

#[derive(Default)]
pub(crate) struct Timers {
    waiting: Vec<Timer>,
    made: u64,
}

impl Ui {
    /// Runs `run` once after `delay`, and draws again unless it calls [`Tx::live_only`].
    pub fn after(&mut self, tx: &mut Tx, delay: Duration, run: impl FnOnce(&mut Ui, &mut Tx) + 'static) -> TimerId {
        self.timers.made += 1;
        let id = TimerId(self.timers.made);
        let due = tx.unix_ms() + delay.as_millis() as Millis;
        self.timers.waiting.push(Timer { id, due, run: Box::new(run) });
        tx.wake_at_unix(due);
        id
    }

    /// Forgets a timer that has not run yet.
    pub fn cancel(&mut self, id: TimerId) {
        self.timers.waiting.retain(|timer| timer.id != id);
    }

    pub(crate) fn run_timers(&mut self, tx: &mut Tx) -> bool {
        let now = tx.unix_ms();
        let (mut due, waiting): (Vec<_>, Vec<_>) = std::mem::take(&mut self.timers.waiting).into_iter().partition(|timer| timer.due <= now);
        self.timers.waiting = waiting;
        // One wake covers all that is left; another window's frame may have taken the one that was set.
        if let Some(next) = self.timers.waiting.iter().map(|timer| timer.due).min() {
            tx.wake_at_unix(next);
        }
        due.sort_by_key(|timer| (timer.due, timer.id.0));
        let mut shows = false;
        for timer in due {
            // Each on its own, so a quiet one does not hide what another changed.
            shows |= tx.chain_step(|tx| {
                (timer.run)(self, tx);
                !tx.live_only
            });
        }
        shows
    }
}

/// The time now, for a view that shows how long ago or how long left: it draws again every `every`.
/// `None` shows the time once and lets the window sleep.
pub fn now(cx: &Cx<Ui>, every: Option<Duration>) -> Millis {
    let now = cx.unix_ms();
    if let Some(every) = every {
        cx.wake_at_unix(now + every.as_millis() as Millis);
    }
    now
}
