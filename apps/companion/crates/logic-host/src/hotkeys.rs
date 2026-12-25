//! What else on this computer already holds a key combination: macOS system shortcuts
//! (com.apple.symbolichotkeys), the person's skhd config and a few reserved ones per system.

use std::collections::BTreeMap;

use calm_types::bridge::{OsName, ShortcutId};
use serde_json::Value;

use crate::shortcuts::{Holder, normalize_accelerator, unsafe_shortcut};
use crate::skhd::SkhdBinding;

/// A macOS virtual key code (kVK_*, US layout) as Electron names the key.
pub fn mac_key(code: i64) -> Option<&'static str> {
    #[rustfmt::skip]
    const KEYS: &[(u8, &str)] = &[
        (0, "A"), (1, "S"), (2, "D"), (3, "F"), (4, "H"), (5, "G"), (6, "Z"), (7, "X"), (8, "C"), (9, "V"),
        (11, "B"), (12, "Q"), (13, "W"), (14, "E"), (15, "R"), (16, "Y"), (17, "T"),
        (18, "1"), (19, "2"), (20, "3"), (21, "4"), (22, "6"), (23, "5"), (24, "="), (25, "9"), (26, "7"), (27, "-"), (28, "8"), (29, "0"),
        (30, "]"), (31, "O"), (32, "U"), (33, "["), (34, "I"), (35, "P"), (36, "Return"), (37, "L"), (38, "J"), (39, "'"), (40, "K"),
        (41, ";"), (42, "\\"), (43, ","), (44, "/"), (45, "N"), (46, "M"), (47, "."), (48, "Tab"), (49, "Space"), (50, "`"),
        (51, "Backspace"), (53, "Escape"),
        (64, "F17"), (65, "numdec"), (67, "nummult"), (69, "numadd"), (72, "VolumeUp"), (73, "VolumeDown"), (74, "VolumeMute"),
        (75, "numdiv"), (76, "Enter"), (78, "numsub"), (79, "F18"), (80, "F19"),
        (82, "num0"), (83, "num1"), (84, "num2"), (85, "num3"), (86, "num4"), (87, "num5"), (88, "num6"), (89, "num7"), (90, "F20"), (91, "num8"), (92, "num9"),
        (96, "F5"), (97, "F6"), (98, "F7"), (99, "F3"), (100, "F8"), (101, "F9"), (103, "F11"), (105, "F13"), (106, "F16"), (107, "F14"),
        (109, "F10"), (111, "F12"), (113, "F15"), (114, "Insert"), (115, "Home"), (116, "PageUp"), (117, "Delete"), (118, "F4"),
        (119, "End"), (120, "F2"), (121, "PageDown"), (122, "F1"), (123, "Left"), (124, "Right"), (125, "Down"), (126, "Up"),
    ];
    KEYS.iter().find(|(at, _)| i64::from(*at) == code).map(|(_, name)| *name)
}

const SHIFT: i64 = 0x2_0000;
const CONTROL: i64 = 0x4_0000;
const OPTION: i64 = 0x8_0000;
const COMMAND: i64 = 0x10_0000;
/// Set on function and arrow keys; it says nothing about what is held.
const FN: i64 = 0x80_0000;

/// A symbolic hotkey's (character, key code, modifier mask) as an accelerator. `None` when the key
/// can't be named.
pub fn mac_accelerator(ascii: i64, keycode: i64, mask: i64) -> Option<String> {
    let typed = || u8::try_from(ascii).ok().filter(|c| (33..127).contains(c)).map(|c| char::from(c).to_ascii_uppercase().to_string());
    let key = mac_key(keycode).map(str::to_owned).or_else(typed)?;
    let mods = [(COMMAND, "Command"), (CONTROL, "Control"), (OPTION, "Alt"), (SHIFT, "Shift")];
    let held = mods.into_iter().filter(|(bit, _)| mask & bit != 0).map(|(_, name)| name);
    Some(held.chain([key.as_str()]).collect::<Vec<_>>().join("+"))
}

/// What macOS calls a symbolic hotkey, as far as known.
fn system_name(id: i64) -> String {
    let name = match id {
        7 => "Move focus to the menu bar",
        8 => "Move focus to the Dock",
        9 => "Move focus to the active or next window",
        10 => "Move focus to the window toolbar",
        11 => "Move focus to the floating window",
        12 => "Turn keyboard access on or off",
        13 => "Change the way Tab moves focus",
        15 => "Turn zoom on or off",
        17 => "Zoom in",
        19 => "Zoom out",
        21 => "Invert colors",
        23 => "Turn image smoothing on or off",
        25 => "Increase contrast",
        26 => "Decrease contrast",
        27 => "Move focus to the next window",
        28 => "Save picture of screen as a file",
        29 => "Copy picture of screen to the clipboard",
        30 => "Save picture of selected area as a file",
        31 => "Copy picture of selected area to the clipboard",
        32 | 34 => "Mission Control",
        33 | 35 => "Application windows",
        36 | 37 => "Show Desktop",
        52 => "Turn Dock hiding on or off",
        57 => "Move focus to status menus",
        59 => "Turn VoiceOver on or off",
        60 => "Select the previous input source",
        61 => "Select next source in Input menu",
        64 => "Spotlight search",
        65 => "Finder search window",
        79 | 80 => "Move left a space",
        81 | 82 => "Move right a space",
        98 => "Show Help menu",
        118..=133 => return format!("Switch to Desktop {}", id - 117),
        160 => "Show Launchpad",
        162 => "Show Accessibility controls",
        163 => "Show Notification Center",
        175 => "Turn Do Not Disturb on or off",
        184 => "Screenshot and recording options",
        222 => "Turn Stage Manager on or off",
        _ => "A macOS system shortcut",
    };
    name.to_owned()
}

/// Shortcuts macOS has switched on out of the box, as id, character, key code and mask. They count
/// while the person's list doesn't mention them; once it does, its entry decides.
const SYSTEM_DEFAULTS: [(i64, [i64; 3]); 27] = [
    (7, [65535, 120, FN | CONTROL]),
    (8, [65535, 99, FN | CONTROL]),
    (9, [65535, 118, FN | CONTROL]),
    (10, [65535, 96, FN | CONTROL]),
    (11, [65535, 97, FN | CONTROL]),
    (12, [65535, 122, FN | CONTROL]),
    (13, [65535, 98, FN | CONTROL]),
    (27, [96, 50, COMMAND]),
    (28, [51, 20, COMMAND | SHIFT]),
    (29, [51, 20, COMMAND | SHIFT | CONTROL]),
    (30, [52, 21, COMMAND | SHIFT]),
    (31, [52, 21, COMMAND | SHIFT | CONTROL]),
    (32, [65535, 126, FN | CONTROL]),
    (33, [65535, 125, FN | CONTROL]),
    (36, [65535, 103, FN]),
    (52, [100, 2, COMMAND | OPTION]),
    (57, [65535, 100, FN | CONTROL]),
    (59, [65535, 96, FN | COMMAND]),
    (60, [32, 49, CONTROL]),
    (61, [32, 49, CONTROL | OPTION]),
    (64, [32, 49, COMMAND]),
    (65, [32, 49, COMMAND | OPTION]),
    (79, [65535, 123, FN | CONTROL]),
    (81, [65535, 124, FN | CONTROL]),
    (98, [47, 44, COMMAND | SHIFT]),
    (162, [65535, 96, FN | COMMAND | OPTION]),
    (184, [53, 23, COMMAND | SHIFT]),
];

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SystemShortcut {
    pub accelerator: String,
    pub name: String,
}

fn default_params(id: i64) -> Option<[i64; 3]> {
    SYSTEM_DEFAULTS.iter().find(|(at, _)| *at == id).map(|(_, params)| *params)
}

/// The keys an entry of the person's list is on with; the default ones when it names none.
fn entry_params(id: i64, entry: &Value) -> Option<[i64; 3]> {
    let on = entry.get("enabled").is_some_and(|v| v.as_bool() == Some(true) || v.as_f64() == Some(1.0));
    let value = entry.get("value");
    let standard = value.and_then(|v| v.get("type")).is_none_or(|kind| kind == "standard");
    if !on || !standard {
        return None;
    }
    let Some(params) = value.and_then(|v| v.get("parameters")) else { return default_params(id) };
    let params = params.as_array()?.iter().map(|p| p.as_f64().map(|n| n as i64)).collect::<Option<Vec<_>>>()?;
    params.get(..3)?.try_into().ok()
}

/// The system shortcuts switched on, from the parsed com.apple.symbolichotkeys list (`None` when it
/// couldn't be read: the defaults then).
pub fn system_shortcuts(plist: Option<&Value>) -> Vec<SystemShortcut> {
    let entries: BTreeMap<i64, &Value> = plist
        .and_then(|p| p.get("AppleSymbolicHotKeys")?.as_object())
        .map(|keys| keys.iter().filter_map(|(id, entry)| Some((id.parse().ok()?, entry))).collect())
        .unwrap_or_default();
    let listed = entries.iter().map(|(id, entry)| (*id, entry_params(*id, entry)));
    let unlisted = SYSTEM_DEFAULTS.iter().filter(|(id, _)| !entries.contains_key(id)).map(|(id, params)| (*id, Some(*params)));
    listed
        .chain(unlisted)
        .filter_map(|(id, params)| {
            let [ascii, keycode, mask] = params?;
            Some(SystemShortcut { accelerator: mac_accelerator(ascii, keycode, mask)?, name: system_name(id) })
        })
        .collect()
}

/// Shortcuts each system keeps for itself that no list on disk names. Small on purpose.
pub fn reserved(os: OsName) -> &'static [(&'static str, &'static str)] {
    match os {
        OsName::Darwin => &[
            ("Command+Tab", "The app switcher"),
            ("Command+Shift+Tab", "The app switcher"),
            ("Command+Q", "Quit in every app"),
            ("Command+H", "Hide in every app"),
            ("Command+M", "Minimize in every app"),
            ("Command+W", "Close window in every app"),
            ("Command+Alt+Escape", "Force quit"),
            ("Command+Control+Q", "Lock screen"),
            ("Command+Shift+Q", "Log out"),
            ("Command+Control+Space", "Emoji and symbols"),
        ],
        OsName::Win32 => &[
            ("Super+L", "Lock screen"),
            ("Super+D", "Show desktop"),
            ("Super+E", "File Explorer"),
            ("Super+R", "The Run box"),
            ("Super+Tab", "Task view"),
            ("Alt+Tab", "The app switcher"),
            ("Control+Alt+Delete", "The security screen"),
            ("Super+Shift+S", "Screen snip"),
            ("Alt+F4", "Close window in every app"),
            ("Control+Shift+Escape", "Task Manager"),
            ("Super+V", "Clipboard history"),
            ("Super+.", "The emoji panel"),
        ],
        OsName::Linux => &[
            ("Alt+Tab", "The app switcher"),
            ("Control+Alt+T", "Open a terminal"),
            ("Control+Alt+Delete", "Log out"),
            ("Alt+F2", "Run a command"),
            ("Alt+F4", "Close window in every app"),
            ("Super+L", "Lock screen"),
        ],
    }
}

// ---- who holds it ---------------------------------------------------------

/// Who a shortcut is for: one of CalmOS's actions, or a row given a key from the bar, by its id.
#[derive(Clone, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum ShortcutOwner {
    Action(ShortcutId),
    Bar(String),
}

/// A key given to a bar row. `title` is the row's when the key was set.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct BarShortcut {
    pub id: String,
    pub title: String,
    pub accelerator: String,
}

/// One skhd config, with the path to show.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct SkhdConfig {
    pub path: String,
    pub bindings: Vec<SkhdBinding>,
}

/// What was read from this computer just now; empty off macOS.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Elsewhere {
    pub system: Vec<SystemShortcut>,
    pub skhd: Vec<SkhdConfig>,
}

/// Every CalmOS action's shortcut as set now; "" or missing for off.
pub type OwnShortcuts = BTreeMap<ShortcutId, String>;

/// Who already holds `accelerator`, so `owner` can't take it: an unsafe combo, another CalmOS
/// action, a row's key from the bar, a system shortcut, a reserved one or the skhd config. `None`
/// when none does; the register test comes after.
pub fn find_holder(
    owner: &ShortcutOwner,
    accelerator: &str,
    os: OsName,
    own: &OwnShortcuts,
    bar: &[BarShortcut],
    elsewhere: &Elsewhere,
) -> Option<Holder> {
    let Some(wanted) = normalize_accelerator(accelerator, os) else { return Some(Holder::Unreadable) };
    if unsafe_shortcut(accelerator, os) {
        return Some(Holder::Unsafe);
    }
    let same = |other: &str| normalize_accelerator(other, os).is_some_and(|other| other == wanted);
    if let Some((id, _)) = own.iter().find(|(id, value)| *owner != ShortcutOwner::Action(**id) && same(value)) {
        return Some(Holder::Calmos(*id));
    }
    let is_owner = |row: &BarShortcut| matches!(owner, ShortcutOwner::Bar(id) if *id == row.id);
    if let Some(row) = bar.iter().find(|row| !is_owner(row) && same(&row.accelerator)) {
        return Some(Holder::Bar(row.title.clone()));
    }
    if os == OsName::Darwin
        && let Some(found) = elsewhere.system.iter().find(|s| same(&s.accelerator))
    {
        return Some(Holder::System(found.name.clone()));
    }
    if let Some((_, name)) = reserved(os).iter().find(|(accelerator, _)| same(accelerator)) {
        return Some(Holder::System((*name).to_owned()));
    }
    elsewhere.skhd.iter().find_map(|file| {
        let binding = file.bindings.iter().find(|b| same(&b.accelerator))?;
        Some(Holder::Skhd { path: file.path.clone(), line: binding.line, mode: binding.mode.clone() })
    })
}
