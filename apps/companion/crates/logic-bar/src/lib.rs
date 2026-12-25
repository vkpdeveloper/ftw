//! What Search or ask finds, ranks and works out. Nothing here touches the disk, the network or a
//! window: the time, the zone and the phone's data are passed in, and what has to happen comes back.
//!
//! The bar window keeps one [`Bar`], hands it each new `BarData`, and draws the [`PaletteRow`]s it
//! answers with; `row.press` says what a key on a row does. The host keeps one [`mirror::BarMirror`]
//! and runs a row's `BarAction` with [`run::run_bar_action`].

pub mod bar;
pub mod calc;
pub mod clock;
pub mod here;
pub mod keys;
pub mod memory;
pub mod mirror;
pub mod palette;
mod people;
pub mod rates;
pub mod row;
mod rows;
pub mod run;
pub mod search;
pub mod task_line;
pub mod textmatch;
pub mod timing;
mod typed;
pub mod words;

pub use bar::Bar;
pub use here::{Here, Locale};
pub use palette::{Palette, RankContext, Ranked};
pub use row::{Glyph, PaletteRow, Press, Pressed, RowAction, RowEdit, RowIcon, RowKind, Tab, TabPress};

#[cfg(test)]
mod testing;
