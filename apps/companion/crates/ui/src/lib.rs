//! The look, the state every window draws from, and the parts pages are made of. README.md says how to write a page.

pub mod chat;
pub mod held;
pub mod icons;
mod images;
pub mod item_menu;
pub mod kit;
pub mod lens;
pub mod markdown;
pub mod motion;
pub mod notif;
mod prefs;
mod push;
pub mod query;
pub mod shell;
pub mod state;
#[cfg(feature = "testing")]
pub mod testing;
pub mod theme;
mod timers;
mod toast;

pub use images::{Picture, decode};
pub use kit::Parts;
pub use kit::menu::MenuItem;
pub use prefs::{Keep, Prefs};
pub use push::ContactSearch;
pub use query::{Load, Queries};
pub use state::{Change, Later, Page, Ui};
pub use theme::Look;
pub use timers::{TimerId, now};
pub use toast::{ACTION_TOAST, TOAST, Toast};
