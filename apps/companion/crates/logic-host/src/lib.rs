//! The host’s rules with no I/O: settings, shortcuts, menus, placement, notices.
//!
//! Every function that needs the time, the system or a file's text is given it.

pub mod accelerator;
pub mod address;
pub mod agents;
pub mod agentsetup;
pub mod appmenu;
pub mod banners;
pub mod clipimage;
pub mod clock;
pub mod fanout;
pub mod hotkeys;
pub mod menu;
pub mod notices;
pub mod openwith;
pub mod placement;
pub mod plist;
pub mod qrpair;
pub mod registry;
pub mod savefolder;
pub mod sendto;
pub mod settings;
pub mod settingstree;
pub mod shortcuts;
pub mod skhd;
pub mod startup;
#[cfg(test)]
mod testing;
pub mod traymenu;
pub mod updates;
pub mod usage;
