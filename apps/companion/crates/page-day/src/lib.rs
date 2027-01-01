//! Home, Time, Apps, Calls and Lists.
//!
//! [`install`] gives the pages their state, [`PAGES`] goes to the shell.

mod apps;
mod calls;
mod home;
mod lists;
mod parts;
mod phone_control;
mod time;

use calm_ui::Ui;
use calm_ui::shell::PageSpec;
pub use home::Pairing;
pub use phone_control::phone_control;
pub use time::window_shown;

pub const PAGES: [PageSpec; 5] = [home::PAGE, time::PAGE, apps::PAGE, calls::PAGE, lists::PAGE];

/// `pairing` is what Home shows while no phone is paired: the first run, full page.
pub fn install(ui: &mut Ui, pairing: Pairing) {
    ui.install(home::Home::new(pairing));
    ui.install(time::Time::default());
    ui.install(apps::Apps::default());
    ui.install(calls::Calls::default());
    ui.install(lists::Lists::default());
}
