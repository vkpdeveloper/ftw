//! Settings, Pairing, Agents and Unlock with phone.
//!
//! ```ignore
//! calm_page_setup::install(&mut ui);
//! let mut shell = Shell::new([calm_page_setup::PAGE, ..]);
//! for overlay in calm_page_setup::OVERLAYS {
//!     shell = shell.overlay(overlay);
//! }
//! let app = app.on_visibility(calm_page_setup::window_shown);
//! ```

mod agents;
mod logos;
mod pairing;
mod parts;
pub mod recorder;
mod settings;

use calm_types::View;
use calm_ui::Ui;
use calm_ui::kit::focus_find;
use calm_ui::shell::PageSpec;
use rune::{Cx, El};

pub use pairing::{pair_asked, pairing, window_shown, youre_set};
pub use settings::open_at;

pub const PAGE: PageSpec = PageSpec::new(View::Settings, settings::view).find(focus_find);

pub type Overlay = fn(&Ui, &mut Cx<Ui>) -> Option<El>;

/// What comes up over any page: "You're set" after pairing, and a phone that asks to pair.
pub const OVERLAYS: [Overlay; 2] = [youre_set, pair_asked];

/// Adds the state of these pages. Once, before the first frame.
pub fn install(ui: &mut Ui) {
    ui.install(settings::Setup::default());
    ui.install(pairing::Pair::default());
    pairing::offer_defaults(ui);
}
