//! Keys work while nothing else (a field, the viewer, a sheet, a menu) has them.

use calm_logic::filenav::{Place, parent_of, root_of};
use calm_logic::listkeys::{KeyPress, is_find_key};
use calm_types::bridge::OsName;
use calm_ui::Ui;
use calm_ui::kit::FIND;
use calm_ui::kit::focus_find;
use rune::{Key, KeyEvent, Mods, PointerButton, Tx};

use super::list::listed;
use super::{
    CELL, Files, back, cell_key, clear_query, clear_selection, entries_of, forward, go, open, panel, pick_when_listed, picked, place,
    roots, select_only, work,
};

/// The back and forward buttons of a mouse.
pub fn on_button(ui: &mut Ui, button: PointerButton, tx: &mut Tx) -> bool {
    match button {
        PointerButton::Back => back(ui, tx),
        PointerButton::Forward => forward(ui, tx),
        _ => return false,
    }
    true
}

pub fn on_key(ui: &mut Ui, event: &KeyEvent, tx: &mut Tx) -> bool {
    let Mods { cmd, ctrl, alt, shift, .. } = event.mods;
    let held = cmd || ctrl;
    if is_find(ui, event) {
        focus_find(ui, tx);
        return true;
    }
    if tx.text_focused() {
        return event.key == Key::Escape && escape_field(ui, tx);
    }
    if ui.page::<Files>().renaming.is_some() {
        return false;
    }
    let trash = place(ui) == Place::Trash;
    match &event.key {
        Key::Command('[') if held => back(ui, tx),
        Key::Command(']') if held => forward(ui, tx),
        Key::Left if alt => back(ui, tx),
        Key::Right if alt => forward(ui, tx),
        Key::BrowserBack => back(ui, tx),
        Key::BrowserForward => forward(ui, tx),
        Key::Up if held => up(ui, tx),
        Key::Command('a' | 'A') if held => {
            let rows = listed(ui).rows;
            ui.page_mut::<Files>().selected = rows.rows.iter().map(|row| row.key.clone()).collect();
        }
        Key::Command('z' | 'Z') if held && !shift => return work::undo(ui, tx),
        Key::Command('v' | 'V') if held && !shift && !alt => work::paste(ui, tx),
        Key::Command('c' | 'C') if held && !shift && !alt => {
            let picked = picked(ui);
            if picked.is_empty() || !ui.can_copy_files() || trash {
                return false;
            }
            work::copy(ui, tx, &entries_of(&picked));
        }
        Key::Escape => clear_selection(ui),
        Key::Enter | Key::Down | Key::Text(_) if held && event.key == Key::Down || is_open_key(&event.key) => {
            // A focused button keeps its own Enter and Space.
            if event.key != Key::Down && tx.focused().is_some_and(|key| !key.starts_with(CELL)) {
                return false;
            }
            let picked = picked(ui);
            let [one] = picked.as_slice() else { return false };
            open(ui, tx, &one.key);
        }
        Key::Delete | Key::Backspace if event.key == Key::Delete || held => {
            let picked = picked(ui);
            if picked.is_empty() {
                return false;
            }
            if trash { work::ask_erase(ui, tx, &picked) } else { work::remove(ui, tx, entries_of(&picked)) }
        }
        Key::Up if !held => return step(ui, tx, false, -1),
        Key::Down if !held => return step(ui, tx, false, 1),
        Key::Left if !held => return step(ui, tx, true, -1),
        Key::Right if !held => return step(ui, tx, true, 1),
        _ => return false,
    }
    true
}

fn is_open_key(key: &Key) -> bool {
    matches!(key, Key::Enter) || matches!(key, Key::Text(text) if text == " ")
}

/// The shell's own Find key does not hear while this page has the keys.
fn is_find(ui: &Ui, event: &KeyEvent) -> bool {
    let Key::Command(key) = event.key else { return false };
    let (mods, mac) = (event.mods, ui.snap.os == OsName::Darwin);
    let mut letter = [0; 4];
    let meta = if mac { mods.cmd } else { mods.logo };
    is_find_key(KeyPress { key: key.encode_utf8(&mut letter), meta, ctrl: mods.ctrl, alt: mods.alt, shift: mods.shift }, mac)
}

fn escape_field(ui: &mut Ui, tx: &mut Tx) -> bool {
    if tx.focused() == Some(FIND) {
        clear_query(ui);
    } else if ui.page_mut::<Files>().renaming.take().is_none() {
        // The old name stays: with nothing being renamed, losing the focus keeps nothing either.
        return false;
    }
    tx.blur();
    true
}

/// To the folder this one is in, with this one picked there.
fn up(ui: &mut Ui, tx: &mut Tx) {
    let to = |path: &str| (root_of(&roots(ui), path).is_none_or(|root| root.path != path)).then(|| parent_of(path).to_owned());
    let (from, to) = match place(ui) {
        Place::Folder(path) => (path.clone(), to(&path).map(Place::Folder)),
        Place::Usage(path) => (path.clone(), to(&path).map(Place::Usage)),
        Place::Recent | Place::Trash => return,
    };
    if let Some(to) = to {
        pick_when_listed(ui, vec![from]);
        go(ui, tx, to);
    }
}

/// Moves on by a row, a tile or a line of tiles.
fn step(ui: &mut Ui, tx: &mut Tx, across: bool, by: isize) -> bool {
    let grid = panel::is_grid(ui);
    if across && !grid {
        return false;
    }
    let rows = listed(ui).rows;
    let page = ui.page::<Files>();
    let line = if across || !grid { 1 } else { page.across.get().max(1) as isize };
    let next = match page.anchor.as_ref().and_then(|anchor| rows.index(anchor)) {
        Some(at) => at.saturating_add_signed(by * line).min(rows.rows.len().saturating_sub(1)),
        None => 0,
    };
    if let Some(row) = rows.rows.get(next) {
        // From here on Enter is for the row, not for the button pressed before.
        tx.blur();
        select_only(ui, &row.key);
        tx.scroll_into_view(cell_key(&row.key));
    }
    true
}
