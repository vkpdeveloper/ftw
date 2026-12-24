//! Shortcuts as text: recording a key press into an Electron accelerator (the form saved files
//! keep), and showing one as key labels.

use calm_types::bridge::OsName;

/// A key press as the recorder saw it. `code` is the physical key's DOM name (`KeyK`, `Digit3`,
/// `Comma`, `ArrowUp`), or the letter, digit or named key itself.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct KeyPress<'a> {
    pub ctrl: bool,
    pub alt: bool,
    pub shift: bool,
    /// Command on macOS, the Windows key, Super on Linux.
    pub meta: bool,
    pub code: &'a str,
}

const SAME_NAME: [&str; 11] = ["Space", "Tab", "Enter", "Escape", "Backspace", "Delete", "Insert", "Home", "End", "PageUp", "PageDown"];

/// Keys Electron names differently: arrows, and punctuation by its character.
const RENAMED: [(&str, &str); 15] = [
    ("ArrowUp", "Up"),
    ("ArrowDown", "Down"),
    ("ArrowLeft", "Left"),
    ("ArrowRight", "Right"),
    ("Backquote", "`"),
    ("Backslash", "\\"),
    ("BracketLeft", "["),
    ("BracketRight", "]"),
    ("Comma", ","),
    ("Equal", "="),
    ("Minus", "-"),
    ("Period", "."),
    ("Quote", "'"),
    ("Semicolon", ";"),
    ("Slash", "/"),
];

/// F1 to F99, as Electron and the recorder read function keys.
pub(crate) fn is_function_key(key: &str) -> bool {
    key.strip_prefix(['F', 'f']).is_some_and(|n| matches!(n.len(), 1 | 2) && n.bytes().all(|b| b.is_ascii_digit()))
}

fn one_of(text: &str, class: fn(&u8) -> bool) -> bool {
    matches!(text.as_bytes(), [b] if class(b))
}

fn electron_key(code: &str) -> Option<String> {
    let plain = |b: &u8| b.is_ascii_uppercase() || b.is_ascii_digit();
    if one_of(code, plain) || is_function_key(code) && code.starts_with('F') || SAME_NAME.contains(&code) {
        return Some(code.to_owned());
    }
    if let Some(letter) = code.strip_prefix("Key").filter(|l| one_of(l, u8::is_ascii_uppercase)) {
        return Some(letter.to_owned());
    }
    if let Some(digit) = code.strip_prefix("Digit").filter(|d| one_of(d, u8::is_ascii_digit)) {
        return Some(digit.to_owned());
    }
    if let Some(digit) = code.strip_prefix("Numpad").filter(|d| one_of(d, u8::is_ascii_digit)) {
        return Some(format!("num{digit}"));
    }
    RENAMED.iter().find(|(from, _)| *from == code).map(|(_, to)| (*to).to_owned())
}

/// A recorded key press as an accelerator, or `None` when it can't work as a system-wide shortcut:
/// a key Electron can't name, or no modifier besides Shift (only function keys may stand alone).
pub fn accelerator_from_press(press: KeyPress<'_>, os: OsName) -> Option<String> {
    let mac = os == OsName::Darwin;
    let key = electron_key(press.code)?;
    let mut parts: Vec<&str> = Vec::new();
    if if mac { press.meta } else { press.ctrl } {
        parts.push("CommandOrControl");
    }
    if mac && press.ctrl {
        parts.push("Control");
    }
    if !mac && press.meta {
        parts.push("Super");
    }
    if press.alt {
        parts.push("Alt");
    }
    if parts.is_empty() && !is_function_key(&key) {
        return None;
    }
    if press.shift {
        parts.push("Shift");
    }
    parts.push(&key);
    Some(parts.join("+"))
}

/// One label per key, in the order each system writes them: ⇧ ⌘ Space on macOS, Ctrl Shift Space
/// elsewhere.
pub fn shortcut_keys(accelerator: &str, os: OsName) -> Vec<String> {
    let mac = os == OsName::Darwin;
    // "Ctrl++" spells the plus key with the separator.
    let (mods, key) = match accelerator.strip_suffix("++") {
        Some(mods) => (mods, "+"),
        None => accelerator.rsplit_once('+').unwrap_or(("", accelerator)),
    };
    let (mut ctrl, mut alt, mut shift, mut meta) = (false, false, false, false);
    for part in mods.split('+') {
        match part {
            "CommandOrControl" | "CmdOrCtrl" if mac => meta = true,
            "CommandOrControl" | "CmdOrCtrl" | "Control" | "Ctrl" => ctrl = true,
            "Command" | "Cmd" | "Super" | "Meta" => meta = true,
            "Alt" | "Option" => alt = true,
            "Shift" => shift = true,
            _ => {}
        }
    }
    let labels = match os {
        OsName::Darwin => ["⌃", "⌥", "⇧", "⌘"],
        OsName::Win32 => ["Ctrl", "Alt", "Shift", "Win"],
        OsName::Linux => ["Ctrl", "Alt", "Shift", "Super"],
    };
    let mut keys: Vec<String> =
        labels.into_iter().zip([ctrl, alt, shift, meta]).filter(|(_, held)| *held).map(|(label, _)| label.to_owned()).collect();
    let label = match key {
        "" => return keys,
        "Up" | "ArrowUp" => "↑".to_owned(),
        "Down" | "ArrowDown" => "↓".to_owned(),
        "Left" | "ArrowLeft" => "←".to_owned(),
        "Right" | "ArrowRight" => "→".to_owned(),
        "Enter" | "Return" => "↵".to_owned(),
        "Escape" | "Esc" => "Esc".to_owned(),
        "Backspace" => "⌫".to_owned(),
        "Delete" => "⌦".to_owned(),
        "Tab" => "⇥".to_owned(),
        "Plus" => "+".to_owned(),
        key if key.chars().count() == 1 => key.to_uppercase(),
        key => key.to_owned(),
    };
    keys.push(label);
    keys
}

/// A shortcut as one short piece of text for a tooltip or a button: ⌘3 on macOS, Ctrl+3 elsewhere.
pub fn shortcut_text(accelerator: &str, os: OsName) -> String {
    shortcut_keys(accelerator, os).join(if os == OsName::Darwin { "" } else { "+" })
}

#[cfg(test)]
mod tests {
    use super::*;
    use OsName::{Darwin, Linux, Win32};

    fn press(mods: &str, code: &'static str) -> KeyPress<'static> {
        KeyPress { ctrl: mods.contains('c'), alt: mods.contains('a'), shift: mods.contains('s'), meta: mods.contains('m'), code }
    }

    #[test]
    fn recorded_presses_save_as_the_accelerator_electron_reads() {
        for (os, mods, code, want) in [
            (Linux, "cs", "Space", Some("CommandOrControl+Shift+Space")),
            (Linux, "ca", "KeyK", Some("CommandOrControl+Alt+K")),
            (Linux, "m", "Comma", Some("Super+,")),
            (Linux, "c", "ArrowUp", Some("CommandOrControl+Up")),
            (Linux, "", "F5", Some("F5")),
            (Linux, "c", "Numpad4", Some("CommandOrControl+num4")),
            (Darwin, "ms", "Digit3", Some("CommandOrControl+Shift+3")),
            (Darwin, "cam", "KeyP", Some("CommandOrControl+Control+Alt+P")),
            // Can't be a system-wide shortcut.
            (Linux, "", "KeyK", None),
            (Linux, "s", "KeyK", None),
            (Linux, "c", "NumpadAdd", None),
        ] {
            assert_eq!(accelerator_from_press(press(mods, code), os).as_deref(), want, "{mods} {code}");
        }
    }

    #[test]
    fn labels_follow_each_system() {
        assert_eq!(shortcut_keys("CommandOrControl+Shift+Space", Linux), ["Ctrl", "Shift", "Space"]);
        assert_eq!(shortcut_keys("Super+Alt+K", Linux), ["Alt", "Super", "K"]);
        assert_eq!(shortcut_keys("Super+Alt+K", Win32), ["Alt", "Win", "K"]);
        assert_eq!(shortcut_keys("CommandOrControl+Shift+Space", Darwin), ["⇧", "⌘", "Space"]);
        for (accelerator, linux, mac) in [
            ("CmdOrCtrl+3", "Ctrl+3", "⌘3"),
            ("CmdOrCtrl+,", "Ctrl+,", "⌘,"),
            ("Control+Alt+Up", "Ctrl+Alt+↑", "⌃⌥↑"),
            ("Ctrl++", "Ctrl++", "⌃+"),
        ] {
            assert_eq!(shortcut_text(accelerator, Linux), linux);
            assert_eq!(shortcut_text(accelerator, Darwin), mac);
        }
    }
}
