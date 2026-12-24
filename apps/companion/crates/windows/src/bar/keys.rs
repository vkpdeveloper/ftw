//! The bar's keys. They come here before the field, which keeps the ones that write.

use calm_logic_bar::Press;
use calm_logic_host::accelerator::{KeyPress, accelerator_from_press};
use calm_types::bridge::OsName;
use calm_ui::Ui;
use rune::{Key, KeyEvent, Tx};

use super::{BarWindow, FIELD, acts, changed, hide};

pub(super) fn on_key(ui: &mut Ui, event: &KeyEvent, tx: &mut Tx) -> bool {
    let page = ui.page::<BarWindow>();
    if page.recording() {
        record(ui, event, tx);
        return true;
    }
    if tx.focused() != Some(FIELD) {
        // From a source link or Copy, Esc hides the bar and the rest is theirs.
        let esc = event.key == Key::Escape;
        if esc {
            hide(ui);
        }
        return esc;
    }
    if page.edit.preedit().is_some() {
        return false;
    }
    let mods = event.mods;
    let command = mods.cmd;
    let letter = letter_of(&event.key);
    // Ctrl+N and Ctrl+P move, as in a terminal. On a Mac, Cmd+N stays the menu's.
    let control = mods.ctrl && !(ui.snap.os == OsName::Darwin && command);
    match event.key {
        Key::Down => ui.page_mut::<BarWindow>().move_by(1),
        Key::Up => ui.page_mut::<BarWindow>().move_by(-1),
        _ if control && letter == Some('n') => ui.page_mut::<BarWindow>().move_by(1),
        _ if control && letter == Some('p') => ui.page_mut::<BarWindow>().move_by(-1),
        Key::Enter => {
            // With an answer showing and nothing typed, Cmd or Ctrl+Enter goes on in the Assistant too.
            if command && page.edit.text.trim().is_empty() && page.asked.is_some() && page.at_top() {
                acts::continue_chat(ui, tx);
            } else {
                let press = match (mods.alt, command) {
                    (true, _) => Press::Alt,
                    (false, true) => Press::Command,
                    (false, false) => Press::Enter,
                };
                acts::run(ui, tx, page.picked().cloned(), press);
            }
        }
        Key::Tab if mods.shift => {
            acts::back(ui, tx);
        }
        Key::Tab => acts::open_sub(ui, tx),
        Key::Backspace if page.edit.text.is_empty() && !page.at_top() => {
            acts::back(ui, tx);
        }
        Key::Escape => escape(ui, tx),
        _ if command && letter == Some('k') => acts::open_actions(ui, tx),
        _ if command && letter.is_some_and(|c| ('1'..='9').contains(&c)) => {
            let slot = letter.and_then(|c| c.to_digit(10)).unwrap_or(1) as usize - 1;
            acts::run(ui, tx, page.rows.get(page.first() + slot).cloned(), Press::Enter);
        }
        _ => return false,
    }
    true
}

/// One step back each time: the level, the text, the answer, then the bar.
fn escape(ui: &mut Ui, tx: &mut Tx) {
    if acts::back(ui, tx) {
        return;
    }
    let page = ui.page_mut::<BarWindow>();
    if !page.edit.text.is_empty() {
        acts::put(ui, tx, "");
    } else if page.asked.take().is_some() {
        page.answer = None;
        page.asked_at = None;
        page.stream.reset();
        page.selected = Some(0);
        changed(ui, tx);
    } else {
        hide(ui);
    }
}

fn letter_of(key: &Key) -> Option<char> {
    match key {
        Key::Command(c) => Some(c.to_ascii_lowercase()),
        Key::Text(text) => {
            let mut chars = text.chars();
            chars.next().filter(|_| chars.next().is_none()).map(|c| c.to_ascii_lowercase())
        }
        _ => None,
    }
}

/// Set shortcut: every key is a try, and Esc alone gives up.
fn record(ui: &mut Ui, event: &KeyEvent, tx: &mut Tx) {
    let mods = event.mods;
    if event.key == Key::Escape && !(mods.cmd || mods.ctrl || mods.alt || mods.shift || mods.logo) {
        return acts::cancel_record(ui, tx);
    }
    let Some(code) = code_of(&event.key, tx) else { return };
    let mac = ui.snap.os == OsName::Darwin;
    let press = KeyPress { ctrl: mods.ctrl, alt: mods.alt, shift: mods.shift, meta: if mac { mods.cmd } else { mods.logo }, code: &code };
    if let Some(accelerator) = accelerator_from_press(press, ui.snap.os) {
        acts::save_key(ui, accelerator);
    }
}

/// The DOM name of the key pressed. Rune names physical keys the same way; a key sent without one goes by what it types.
fn code_of(key: &Key, tx: &Tx) -> Option<String> {
    if let Some(code) = tx.physical_key() {
        return Some(format!("{code:?}"));
    }
    Some(match key {
        Key::Function(n) => format!("F{n}"),
        Key::Up | Key::Down | Key::Left | Key::Right => format!("Arrow{key:?}"),
        Key::Text(text) if text == " " => "Space".to_owned(),
        Key::Text(_) | Key::Command(_) => letter_of(key)?.to_ascii_uppercase().to_string(),
        _ => format!("{key:?}"),
    })
}
