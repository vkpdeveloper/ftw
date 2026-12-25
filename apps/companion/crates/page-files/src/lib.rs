//! Files, Photos and the viewer.
//!
//! [`install`] gives them their state. [`PAGES`] goes to the shell, with [`viewer::layer`] as an overlay and
//! [`toast_lift`] for `View::Files`.

mod files;
mod photos;
mod ready;
pub mod viewer;

use calm_ui::Ui;
use calm_ui::shell::PageSpec;

pub use files::toast_lift;

pub const PHOTOS: PageSpec = photos::PAGE;
pub const FILES: PageSpec = files::PAGE;
pub const PAGES: [PageSpec; 2] = [PHOTOS, FILES];

pub fn install(ui: &mut Ui) {
    ui.install(ready::Ready::default());
    ui.install(viewer::Viewer::default());
    ui.install(photos::Photos::default());
    ui.install(files::Files::default());
}
