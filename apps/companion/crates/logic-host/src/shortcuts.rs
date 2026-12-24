//! The global shortcuts CalmOS offers, how two accelerators compare, and who holds one.

use calm_types::Settings;
use calm_types::bridge::{OsName, ShortcutId};

use crate::accelerator::is_function_key;

pub const ASK_DEFAULT: &str = "CommandOrControl+Shift+Space";

/// Each action's row title in Settings.
pub fn shortcut_label(id: ShortcutId) -> &'static str {
    match id {
        ShortcutId::Ask => "Search or ask",
        ShortcutId::ShowScreen => "Show phone screen",
        ShortcutId::FindPhone => "Find my phone",
        ShortcutId::SendClipboard => "Send clipboard to phone",
        ShortcutId::Dnd => "Do not disturb on/off",
        ShortcutId::CopyCode => "Copy last code",
        ShortcutId::Open => "Open CalmOS",
        ShortcutId::Photo => "Take a photo with the phone",
        ShortcutId::Pause => "Pause notifications for 1 hour",
        ShortcutId::Deep => "Start deep mode for 25 min",
        ShortcutId::Reply => "Reply to the latest notification",
        ShortcutId::Record => "Record phone screen",
    }
}

/// Each action as named when it already holds a shortcut.
fn holder_name(id: ShortcutId) -> &'static str {
    match id {
        ShortcutId::Dnd => "Do not disturb",
        ShortcutId::Photo => "Take a photo",
        ShortcutId::Pause => "Pause notifications",
        ShortcutId::Deep => "Start deep mode",
        other => shortcut_label(other),
    }
}

/// Show phone screen and Copy last code are on out of the box, the rest off. A default counts only
/// while the person never chose one, and it is registered only when nothing else holds it.
///
/// Control, Option and Command with a letter on macOS: macOS gives that trio no letter shortcuts,
/// and skhd setups rarely use all three at once. Ctrl, Alt and Shift with the letter elsewhere.
pub fn default_shortcut(id: ShortcutId, os: OsName) -> &'static str {
    let mac = os == OsName::Darwin;
    match id {
        ShortcutId::Ask => ASK_DEFAULT,
        ShortcutId::ShowScreen if mac => "CommandOrControl+Control+Alt+P",
        ShortcutId::ShowScreen => "CommandOrControl+Alt+Shift+P",
        ShortcutId::CopyCode if mac => "CommandOrControl+Control+Alt+C",
        ShortcutId::CopyCode => "CommandOrControl+Alt+Shift+C",
        _ => "",
    }
}

/// What one shortcut is set to: "" when off. A missing extra means its default.
pub fn configured_shortcut(settings: &Settings, id: ShortcutId, os: OsName) -> &str {
    if id == ShortcutId::Ask {
        return &settings.shortcut;
    }
    settings.shortcuts.get(&id).map_or(default_shortcut(id, os), String::as_str)
}

/// Whether `id` still has its default because the person never chose one.
pub fn is_default_shortcut(settings: &Settings, id: ShortcutId) -> bool {
    id != ShortcutId::Ask && !settings.shortcuts.contains_key(&id)
}

/// Whether `id` is set to what it is out of the box, so Settings has nothing to reset.
pub fn at_default(settings: &Settings, id: ShortcutId, os: OsName) -> bool {
    let (now, out) = (configured_shortcut(settings, id, os), default_shortcut(id, os));
    now == out || same_shortcut(now, out, os)
}

// ---- comparing ----------------------------------------------------------

const MOD_ORDER: [&str; 5] = ["cmd", "ctrl", "alt", "shift", "super"];

fn mod_of(part: &str, os: OsName) -> Option<&'static str> {
    let mac = os == OsName::Darwin;
    Some(match part.to_ascii_lowercase().as_str() {
        "commandorcontrol" | "cmdorctrl" => {
            if mac {
                "cmd"
            } else {
                "ctrl"
            }
        }
        "command" | "cmd" | "super" | "meta" => {
            if mac {
                "cmd"
            } else {
                "super"
            }
        }
        "control" | "ctrl" => "ctrl",
        "alt" | "option" | "altgr" => "alt",
        "shift" => "shift",
        _ => return None,
    })
}

/// The parts of an accelerator: its modifiers and its key, or `None` when it has no key.
fn split(accelerator: &str) -> Option<(Vec<&str>, &str)> {
    let text = accelerator.trim();
    // "Ctrl++" spells the plus key with the separator.
    if let Some(mods) = text.strip_suffix("++") {
        return Some((mods.split('+').filter(|p| !p.is_empty()).collect(), "+"));
    }
    let mut parts: Vec<&str> = text.split('+').map(str::trim).collect();
    let key = parts.pop()?;
    (!key.is_empty() && parts.iter().all(|p| !p.is_empty())).then_some((parts, key))
}

/// One spelling for an accelerator, so two can be compared: modifiers in a fixed order,
/// CommandOrControl as Command on macOS and Control elsewhere, Option as Alt, and the key in lower
/// case. `None` when it can't be read.
pub fn normalize_accelerator(accelerator: &str, os: OsName) -> Option<String> {
    let (parts, key) = split(accelerator)?;
    let mods = parts.into_iter().map(|part| mod_of(part, os)).collect::<Option<Vec<_>>>()?;
    if mod_of(key, os).is_some() {
        return None;
    }
    let lower = key.to_lowercase();
    let key = match lower.as_str() {
        "return" => "enter",
        "esc" => "escape",
        "plus" => "+",
        "arrowup" => "up",
        "arrowdown" => "down",
        "arrowleft" => "left",
        "arrowright" => "right",
        "spacebar" => "space",
        key => key,
    };
    let held = MOD_ORDER.into_iter().filter(|m| mods.contains(m));
    Some(held.chain([key]).collect::<Vec<_>>().join("+"))
}

pub fn same_shortcut(a: &str, b: &str, os: OsName) -> bool {
    normalize_accelerator(a, os).is_some_and(|left| Some(left) == normalize_accelerator(b, os))
}

/// Not safe as a shortcut that works everywhere: no modifier, or only Shift, which would take over
/// plain typing. Function keys may stand alone, as the recorder allows.
pub fn unsafe_shortcut(accelerator: &str, os: OsName) -> bool {
    let Some(normal) = normalize_accelerator(accelerator, os) else { return true };
    let mut held = MOD_ORDER.into_iter().filter(|m| *m != "shift");
    if held.any(|m| normal.starts_with(&format!("{m}+"))) {
        return false;
    }
    !is_function_key(normal.strip_prefix("shift+").unwrap_or(&normal))
}

// ---- who holds it -------------------------------------------------------

/// What already has a shortcut, or what is wrong with it.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Holder {
    Unsafe,
    Unreadable,
    /// Another CalmOS action.
    Calmos(ShortcutId),
    /// A row given this key from the bar, by its title.
    Bar(String),
    /// A shortcut of the system that is switched on, named in sentence case.
    System(String),
    /// A binding in the person's skhd config; `mode` when it works only in that mode.
    Skhd {
        path: String,
        line: usize,
        mode: Option<String>,
    },
    /// The system refused to register it: another app holds it.
    Taken,
}

/// Why a shortcut can't be saved, as one plain sentence for Settings.
pub fn refusal(holder: &Holder, os: OsName) -> String {
    match holder {
        Holder::Unsafe => match os {
            OsName::Darwin => "Use Command, Control or Option with it",
            OsName::Win32 => "Use Ctrl, Alt or the Windows key with it",
            OsName::Linux => "Use Ctrl, Alt or Super with it",
        }
        .into(),
        Holder::Unreadable => "This shortcut does not work here".into(),
        Holder::Calmos(id) => format!("{} already uses this", holder_name(*id)),
        Holder::Bar(title) => format!("{title} from the bar already uses this"),
        Holder::System(name) => format!("{name} already uses this"),
        Holder::Skhd { path, line, mode } => {
            let mode = mode.as_ref().map(|m| format!(" in its {m} mode")).unwrap_or_default();
            format!("Your skhd config uses this{mode} ({path}, line {line})")
        }
        Holder::Taken => "Another app is already using this".into(),
    }
}
