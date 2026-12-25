//! Shortcuts as the settings keep them (`CommandOrControl+Shift+Space`) and as Rune takes them.

use calm_types::bridge::OsName;
use rune::{Key, KeyEvent, Mods, Shortcut};

pub const MAC: bool = cfg!(target_os = "macos");

/// `None` for a key Rune can't name.
pub fn global(accelerator: &str) -> Option<Shortcut> {
    let (mods, key) = split(accelerator);
    let mods = mods.into_iter().map(|part| match part.to_ascii_lowercase().as_str() {
        "commandorcontrol" | "cmdorctrl" => "mod".to_owned(),
        "command" | "cmd" | "meta" | "super" => "super".to_owned(),
        "control" | "ctrl" => "ctrl".to_owned(),
        "alt" | "option" | "altgr" => "alt".to_owned(),
        other => other.to_owned(),
    });
    let key = match key.to_ascii_lowercase().as_str() {
        "esc" => "escape".to_owned(),
        "return" => "enter".to_owned(),
        "+" | "plus" => "plus".to_owned(),
        key => key.strip_prefix("num").filter(|digit| digit.len() == 1).map_or(key.to_owned(), |digit| format!("numpad{digit}")),
    };
    mods.chain([key]).collect::<Vec<_>>().join("+").parse().ok()
}

/// A shortcut's name to the Wayland desktop, which keeps the person's answer under it: a name of its own for every key.
pub fn portal_id(accelerator: &str) -> String {
    let (mods, key) = split(accelerator);
    let key = match key.chars().next() {
        Some(sign) if key.chars().count() == 1 && !sign.is_ascii_alphanumeric() => format!("u{:x}", u32::from(sign)),
        _ => key.to_owned(),
    };
    ["calmos"].into_iter().chain(mods).chain([key.as_str()]).collect::<Vec<_>>().join("-").to_lowercase()
}

/// "Ctrl++" ends in the plus key itself.
fn split(accelerator: &str) -> (Vec<&str>, &str) {
    match accelerator.strip_suffix("++") {
        Some(mods) => (mods.split('+').collect(), "+"),
        None => {
            let mut parts: Vec<&str> = accelerator.split('+').collect();
            let key = parts.pop().unwrap_or_default();
            (parts, key)
        }
    }
}

/// Whether a key press in a window is this shortcut of the app menu.
pub fn pressed(accelerator: &str, event: &KeyEvent, os: OsName) -> bool {
    let (names, key) = split(accelerator);
    let mut want = Mods::default();
    for name in names {
        match name.to_ascii_lowercase().as_str() {
            "commandorcontrol" | "cmdorctrl" => want.cmd = true,
            "control" | "ctrl" if os == OsName::Darwin => want.ctrl = true,
            "control" | "ctrl" => want.cmd = true,
            "command" | "cmd" => want.cmd = true,
            "shift" => want.shift = true,
            "alt" => want.alt = true,
            _ => return false,
        }
    }
    let have = event.mods;
    if (want.cmd, want.shift, want.alt) != (have.cmd, have.shift, have.alt) {
        return false;
    }
    // Off the Mac `cmd` is Control, and the Windows key belongs to the system.
    if os == OsName::Darwin && want.ctrl != have.ctrl || os != OsName::Darwin && have.logo {
        return false;
    }
    let mut letters = key.chars();
    match (&event.key, letters.next(), letters.next()) {
        (Key::Command(typed), Some(letter), None) => typed.eq_ignore_ascii_case(&letter),
        _ => false,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn saved_shortcuts_reach_rune_with_their_keys() {
        let same = |saved: &str, rune: &str| assert_eq!(global(saved), rune.parse().ok(), "{saved}");
        same("CommandOrControl+Shift+Space", "mod+shift+space");
        same("Super+Alt+K", "super+alt+k");
        same("CommandOrControl++", "mod+plus");
        same("Alt+,", "alt+comma");
        same("CommandOrControl+Alt+Up", "mod+alt+up");
        same("F9", "f9");
        assert!(global("CommandOrControl+Shift+Space").is_some());
        assert_eq!(global("CommandOrControl+Nothing"), None);
    }

    #[test]
    fn a_menu_key_needs_exactly_its_modifiers() {
        let press = |key: char, mods: Mods| KeyEvent { key: Key::Command(key), mods };
        let ctrl = Mods { cmd: true, ctrl: true, ..Mods::default() };
        assert!(pressed("CmdOrCtrl+1", &press('1', ctrl), OsName::Linux));
        assert!(pressed("CmdOrCtrl+,", &press(',', ctrl), OsName::Linux));
        assert!(!pressed("CmdOrCtrl+1", &press('1', Mods { shift: true, ..ctrl }), OsName::Linux));
        assert!(!pressed("CmdOrCtrl+1", &press('2', ctrl), OsName::Linux));
        assert!(!pressed("CmdOrCtrl+1", &press('1', Mods { logo: true, ..ctrl }), OsName::Linux));
        assert!(pressed("Command+Q", &press('q', Mods { cmd: true, logo: true, ..Mods::default() }), OsName::Darwin));
        assert!(!pressed("Command+Q", &press('q', Mods { cmd: true, logo: true, ctrl: true, ..Mods::default() }), OsName::Darwin));
    }
}
