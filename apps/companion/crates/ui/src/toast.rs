//! One dark pill above the dock. A new toast takes the last one's place.

use std::rc::Rc;
use std::time::Duration;

use calm_types::bridge::Refused;
use rune::Tx;

use crate::Ui;
use crate::state::Run;
use crate::timers::TimerId;

/// How long a toast stays; one with a button or details stays a little longer.
pub const TOAST: Duration = Duration::from_millis(2600);
pub const ACTION_TOAST: Duration = Duration::from_millis(4000);

/// `Toast::new("Deleted").action("Undo", |ui, tx| ..)`
#[derive(Clone)]
pub struct Toast {
    pub(crate) text: String,
    pub(crate) detail: Option<String>,
    pub(crate) action: Option<(String, Run)>,
    stays: Option<Duration>,
}

impl Toast {
    pub fn new(text: impl Into<String>) -> Self {
        Self { text: text.into(), detail: None, action: None, stays: None }
    }

    /// The raw words behind a plain message, shown from Details.
    #[must_use]
    pub fn detail(mut self, detail: Option<String>) -> Self {
        self.detail = detail;
        self
    }

    /// One button, such as Undo. It closes the toast.
    #[must_use]
    pub fn action(mut self, label: impl Into<String>, run: impl Fn(&mut Ui, &mut Tx) + 'static) -> Self {
        self.action = Some((label.into(), Rc::new(run)));
        self
    }

    /// Keeps the toast up for longer than usual.
    #[must_use]
    pub fn stays(mut self, for_: Duration) -> Self {
        self.stays = Some(for_);
        self
    }

    fn life(&self) -> Duration {
        self.stays.unwrap_or(if self.action.is_some() || self.detail.is_some() { ACTION_TOAST } else { TOAST })
    }
}

#[derive(Default)]
pub(crate) struct Toasts {
    pub(crate) now: Option<(u64, Toast)>,
    made: u64,
    timer: Option<TimerId>,
}

impl Ui {
    /// Says something short above the dock.
    pub fn toast(&mut self, tx: &mut Tx, text: impl Into<String>) {
        self.show_toast(tx, Toast::new(text));
    }

    pub fn show_toast(&mut self, tx: &mut Tx, toast: Toast) {
        tx.announce(toast.text.clone(), rune::LiveRegion::Polite);
        self.toasts.made += 1;
        let life = toast.life();
        self.toasts.now = Some((self.toasts.made, toast));
        tx.animated();
        self.time_toast(tx, life);
    }

    pub fn close_toast(&mut self, tx: &mut Tx) {
        self.toasts.now = None;
        if let Some(timer) = self.toasts.timer.take() {
            self.cancel(timer);
        }
        tx.animated();
    }

    /// Reading the details holds the toast.
    pub(crate) fn hold_toast(&mut self, tx: &mut Tx, held: bool) {
        let Some((_, toast)) = &self.toasts.now else { return };
        let life = toast.life();
        if held {
            if let Some(timer) = self.toasts.timer.take() {
                self.cancel(timer);
            }
        } else {
            self.time_toast(tx, life);
        }
    }

    fn time_toast(&mut self, tx: &mut Tx, life: Duration) {
        if let Some(timer) = self.toasts.timer.take() {
            self.cancel(timer);
        }
        self.toasts.timer = Some(self.after(tx, life, |ui, tx| {
            ui.toasts.timer = None;
            ui.close_toast(tx);
        }));
    }

    /// Says in plain words why the phone refused, with its own words under Details. `request` is the
    /// request's name (`SmsSend::T`) when the words may depend on it.
    pub fn fail(&mut self, tx: &mut Tx, why: &Refused, request: Option<&str>) {
        let words = calm_logic::fail::fail_words(Some(why), request, self.phone_name());
        self.show_toast(tx, Toast::new(words.text).detail(words.detail));
    }
}
