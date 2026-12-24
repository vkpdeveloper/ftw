//! What these pages need and the kit does not have.

use std::collections::BTreeMap;

use calm_types::{Action, WindowKind};
use calm_ui::icons::ARROW_RIGHT_01;
use calm_ui::kit::{Parts, Row};
use calm_ui::{Look, Ui, motion};
use rune::{El, IntoTextStr, col, el, row};
use serde_json::Value;

/// Asks the host to change one setting, by its name in the saved file.
pub fn set(ui: &Ui, setting: &str, value: impl Into<Value>) {
    ui.act(WindowKind::Main, Action::SetSettings { patch: BTreeMap::from([(setting.to_owned(), value.into())]) });
}

/// A switch that turns one setting over.
pub fn setting_switch(look: Look, label: &str, setting: &'static str, on: bool) -> El {
    look.switch(on, label).key(format!("set-{setting}")).on_press(move |ui: &mut Ui| set(ui, setting, !on))
}

/// The row of one setting that is on or off.
pub fn toggle(look: Look, label: &str, setting: &'static str, on: bool) -> Row {
    look.row(label).trailing(setting_switch(look, label, setting, on))
}

/// Says there is more behind the row.
pub fn chevron(look: Look) -> El {
    look.icon(&ARROW_RIGHT_01, 16.0).color(look.ink_at(0.35))
}

/// The kit's row with words of its own making: they wrap, or carry a link or a tooltip.
pub fn row_of(leading: Option<El>, words: impl IntoIterator<Item = El>, trailing: Option<El>) -> El {
    row()
        .w_full()
        .min_h(54.0)
        .px(18.0)
        .py(10.0)
        .gap(12.0)
        .center_y()
        .maybe(leading)
        .child(col().grow(1.0).min_w(0.0).gap(2.0).children(words))
        .maybe(trailing)
}

/// A row's second line, whole on as many lines as it takes.
pub fn detail(look: Look, words: impl IntoTextStr) -> El {
    look.words(12.5, words).color(look.muted)
}

/// Quiet words under a row that say what to do, so they wrap.
pub fn note(look: Look, left: f32, words: impl IntoTextStr) -> El {
    col().w_full().mt(-6.0).pb(12.0).pl(left).pr(18.0).child(detail(look, words))
}

/// Running text, with the taller lines of `leading-relaxed`.
pub fn prose(look: Look, size: f32, words: impl IntoTextStr) -> El {
    look.words(size, words).font(look.style(size).lh(size * 1.625))
}

/// Running text, with the closer lines of `leading-snug`.
pub fn snug(look: Look, size: f32, words: impl IntoTextStr) -> El {
    look.words(size, words).font(look.style(size).lh(size * 1.375))
}

/// The second line whole, for a row that explains something. The kit's row cuts it at one line.
pub fn told(look: Look, title: impl IntoTextStr, words: impl IntoTextStr, trailing: Option<El>) -> El {
    row_of(None, [look.text(15.0, title), detail(look, words)], trailing)
}

/// [`told`] for something that waits for a step elsewhere: its words say which, so they stay readable.
pub fn told_waiting(look: Look, waits: bool, title: impl IntoTextStr, words: impl IntoTextStr, trailing: Option<El>) -> El {
    if !waits {
        return told(look, title, words, trailing);
    }
    let title = look.text(15.0, title).color(look.ink_at(0.6));
    row_of(None, [title, detail(look, words)], trailing.map(|trailing| trailing.dim(0.5)))
}

/// The buttons of a row that asks before it acts: the question's take the place of the first one with a small pop.
pub fn swaps(buttons: El, of: &str, asking: bool) -> El {
    motion::pop(row().key(format!("{of}-{}", if asking { "asks" } else { "rests" })).child(buttons))
}

/// The kit's group for inside a sheet, which is a card already: rows with hairlines between them and no surface.
pub fn flat_group(look: Look, label: &str, rows: impl IntoIterator<Item = impl Into<El>>) -> El {
    let rows = rows.into_iter().enumerate().flat_map(|(i, row)| {
        let line = (i > 0).then(|| el().h(1.0).mx(18.0).fill(look.ink_at(0.09)));
        line.into_iter().chain([row.into().radius(14.0)])
    });
    let heading = (!label.is_empty()).then(|| el().w_full().px(18.0).child(look.group_label(label).px(0.0)));
    // A row keeps its words 18 from its ends; this puts them under the sheet's title.
    col().mx(-14.0).maybe(heading).children(rows)
}
