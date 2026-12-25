//! The phone screen window's rules, with no I/O: its shape and place, what covers the picture, its
//! menus, status bar, sound, recording, dropped files and numbers. The time is passed in, and what to
//! do comes back as data. Delay, touch and typing are in `calm-logic-input`.

pub mod audio;
pub mod bar_look;
mod blackframe;
pub mod diagnostics;
pub mod drop;
pub mod drop_send;
pub mod frame;
pub mod glyphs;
pub mod launcher;
pub mod linktiming;
pub mod menu;
pub mod parts;
pub mod pause;
pub mod phone_bar;
pub mod picture;
pub mod prefs;
pub mod recording;
pub mod resume;
pub mod screenstate;
pub mod shortcuts;
pub mod stats_text;
pub mod statusbar;
pub mod stream;
pub mod summary;
pub mod switches;
mod util;
pub mod video;
pub mod window;

pub use util::LocalTime;
