//! Recording a shortcut: the next key press becomes an accelerator. Settings uses it for every shortcut, and the
//! Search or ask bar for a row's own key.
//!
//! Draw [`layer`] while a recording runs. It hears the keys before anything else in the window does, and says how the
//! recording ended; a press that can't be a shortcut leaves it waiting for another.

use calm_logic_host::accelerator::{KeyPress, accelerator_from_press};
use calm_types::bridge::OsName;
use calm_ui::Ui;
use rune::{El, Key, KeyEvent, Tx, el};

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Recorded {
    /// The keys, in the form [`calm_types::Action::SetShortcut`] takes.
    Keys(String),
    /// Escape or Tab.
    Cancelled,
    /// Backspace or Delete by itself: it stops without a change.
    Cleared,
}

/// Hears every key while it is drawn. `key` names it in the window; draw one at a time.
pub fn layer(key: &str, ended: impl Fn(&mut Ui, &mut Tx, Recorded) + 'static) -> El {
    el().key(key).absolute(0.0, 0.0).size(0.0, 0.0).key_layer(move |ui: &mut Ui, event: &KeyEvent, tx| {
        let Some(recorded) = heard(event, tx, ui.snap.os) else { return true };
        // Tab also moves on, as it always does.
        let moves_on = event.key == Key::Tab && recorded == Recorded::Cancelled;
        ended(ui, tx, recorded);
        !moves_on
    })
}

fn heard(event: &KeyEvent, tx: &Tx, os: OsName) -> Option<Recorded> {
    if tx.key_repeat() || matches!(event.key, Key::Modifier { .. }) {
        return None;
    }
    let mods = event.mods;
    // Off the Mac `cmd` is Ctrl itself.
    let meta = if os == OsName::Darwin { mods.cmd } else { mods.logo };
    let bare = !mods.ctrl && !mods.alt && !meta;
    match event.key {
        Key::Escape => return Some(Recorded::Cancelled),
        Key::Tab if bare => return Some(Recorded::Cancelled),
        Key::Backspace | Key::Delete if bare && !mods.shift => return Some(Recorded::Cleared),
        _ => {}
    }
    // The physical key, so a layout or Option's own characters do not change what is saved.
    let code = tx.physical_key().map(|code| format!("{code:?}")).or_else(|| named(&event.key))?;
    let press = KeyPress { ctrl: mods.ctrl, alt: mods.alt, shift: mods.shift, meta, code: &code };
    accelerator_from_press(press, os).map(Recorded::Keys)
}

/// The key by its meaning, where the system does not say which physical one it was.
fn named(key: &Key) -> Option<String> {
    let letter = |letter: char| letter.is_ascii_alphanumeric().then(|| letter.to_ascii_uppercase().to_string());
    Some(match key {
        Key::Text(text) if text == " " => "Space".into(),
        Key::Text(text) => {
            let mut chars = text.chars();
            return chars.next().filter(|_| chars.next().is_none()).and_then(letter);
        }
        Key::Command(' ') => "Space".into(),
        Key::Command(char) => return letter(*char),
        Key::Function(n) => format!("F{n}"),
        Key::Enter => "Enter".into(),
        Key::Backspace => "Backspace".into(),
        Key::Delete => "Delete".into(),
        Key::Insert => "Insert".into(),
        Key::Home => "Home".into(),
        Key::End => "End".into(),
        Key::PageUp => "PageUp".into(),
        Key::PageDown => "PageDown".into(),
        Key::Left => "ArrowLeft".into(),
        Key::Right => "ArrowRight".into(),
        Key::Up => "ArrowUp".into(),
        Key::Down => "ArrowDown".into(),
        Key::Tab => "Tab".into(),
        _ => return None,
    })
}
