//! Messages, Notifications, History and Chats.
//!
//! [`install`] gives the pages their state, [`PAGES`] goes to the shell. History is the second tab of Notifications.

mod chats;
mod history;
mod messages;
mod notifications;
mod parts;

use calm_ui::Ui;
use calm_ui::shell::PageSpec;

pub use chats::PAGE as CHATS;
pub use messages::PAGE as MESSAGES;
pub use notifications::PAGE as NOTIFICATIONS;

pub const PAGES: [PageSpec; 3] = [MESSAGES, NOTIFICATIONS, CHATS];

pub fn install(ui: &mut Ui) {
    ui.install(messages::Messages::default());
    ui.install(notifications::Notifications::default());
    ui.install(history::History::default());
    ui.install(chats::Chats::default());
}
