//! What several of these pages need and the kit does not have.

use calm_ui::Look;
use rune::El;
use rune::el::IntoPressHandler;

/// Answers presses only while `live`, and looks the same either way.
pub fn press_when<M>(el: El, live: bool, handler: impl IntoPressHandler<M>) -> El {
    if live { el.on_press(handler) } else { el.disabled(true) }
}

/// Hairlines between rows that share one card.
pub fn ruled(look: Look, rows: impl IntoIterator<Item = El>) -> impl Iterator<Item = El> {
    let line = look.ink_at(0.07);
    rows.into_iter().enumerate().map(move |(i, row)| if i == 0 { row } else { row.border_sides([1.0, 0.0, 0.0, 0.0], line) })
}
