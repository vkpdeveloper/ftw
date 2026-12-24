//! The key bindings in an skhd config.

use crate::hotkeys::mac_key;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SkhdBinding {
    pub accelerator: String,
    /// From 1.
    pub line: usize,
    /// Set when it works only in a mode other than the default one.
    pub mode: Option<String>,
}

fn modifiers(token: &str) -> Option<&'static [&'static str]> {
    Some(match token {
        "cmd" | "lcmd" | "rcmd" => &["Command"],
        "alt" | "lalt" | "ralt" => &["Alt"],
        "ctrl" | "lctrl" | "rctrl" => &["Control"],
        "shift" | "lshift" | "rshift" => &["Shift"],
        "hyper" => &["Command", "Alt", "Control", "Shift"],
        "meh" => &["Alt", "Control", "Shift"],
        "fn" => &[],
        _ => return None,
    })
}

fn key_name(token: &str) -> Option<String> {
    let lower = token.to_ascii_lowercase();
    if let Some(hex) = lower.strip_prefix("0x") {
        return mac_key(i64::from_str_radix(hex, 16).ok()?).map(str::to_owned);
    }
    if lower.len() == 1 && lower.as_bytes()[0].is_ascii_alphanumeric() {
        return Some(lower.to_ascii_uppercase());
    }
    if let Some(n) = lower.strip_prefix('f').filter(|n| !n.starts_with('0')).and_then(|n| n.parse::<u8>().ok()) {
        return (1..=20).contains(&n).then(|| format!("F{n}"));
    }
    let name = match lower.as_str() {
        "return" => "Return",
        "tab" => "Tab",
        "space" => "Space",
        "backspace" => "Backspace",
        "escape" => "Escape",
        "delete" => "Delete",
        "home" => "Home",
        "end" => "End",
        "pageup" => "PageUp",
        "pagedown" => "PageDown",
        "insert" => "Insert",
        "left" => "Left",
        "right" => "Right",
        "up" => "Up",
        "down" => "Down",
        "sound_up" => "VolumeUp",
        "sound_down" => "VolumeDown",
        "mute" => "VolumeMute",
        _ => return None,
    };
    Some(name.to_owned())
}

struct Binding<'a> {
    modes: Vec<&'a str>,
    mods: Vec<&'a str>,
    key: &'a str,
    /// An app list opens after it, and whether that list also ends on this line.
    list: Option<bool>,
}

fn is_word(text: &str) -> bool {
    text.starts_with(|c: char| c.is_ascii_alphabetic() || c == '_') && text.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
}

/// A key and what follows it: `:`, `[`, `;`, `~`, `->` or the end.
fn key_and_end(text: &str) -> Option<(&str, Option<bool>)> {
    let text = text.trim_start();
    let end = text.find(|c: char| !c.is_ascii_alphanumeric() && c != '_').unwrap_or(text.len());
    let (key, rest) = text.split_at(end);
    let rest = rest.trim_start();
    let rest = rest.strip_prefix("->").unwrap_or(rest).trim_start();
    let list = rest.strip_prefix('[').map(|inside| inside.contains(']'));
    (!key.is_empty() && (rest.is_empty() || rest.starts_with([':', '[', ';', '~']))).then_some((key, list))
}

/// `[mode, ... <] [mods -] key` and what follows it.
fn binding(line: &str) -> Option<Binding<'_>> {
    let split = line.split_once('<').and_then(|(modes, rest)| {
        let modes: Vec<&str> = modes.split(',').map(str::trim).collect();
        modes.iter().all(|m| is_word(m)).then_some((modes, rest))
    });
    let (modes, rest) = split.unwrap_or((Vec::new(), line));
    let with_mods = rest.split_once('-').and_then(|(mods, after)| {
        let mods: Vec<&str> = mods.split('+').map(str::trim).collect();
        let named = mods.iter().all(|m| !m.is_empty() && m.bytes().all(|b| b.is_ascii_alphabetic()));
        named.then(|| key_and_end(after)).flatten().map(|found| (mods, found))
    });
    let (mods, (key, list)) = match with_mods {
        Some(found) => found,
        None => (Vec::new(), key_and_end(rest)?),
    };
    Some(Binding { modes, mods, key, list })
}

/// Every binding, best effort: comments, `.load`, `.blacklist` and `::mode` lines, a command's
/// continued lines and the inside of an app list are skipped.
pub fn parse_skhd(text: &str) -> Vec<SkhdBinding> {
    let mut found = Vec::new();
    let (mut continued, mut in_list) = (false, false);
    for (index, line) in text.lines().map(str::trim).enumerate() {
        if continued {
            continued = line.ends_with('\\');
            continue;
        }
        if in_list {
            in_list = !(line.starts_with(']') || line.ends_with(']'));
            continue;
        }
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        continued = line.ends_with('\\');
        if line.starts_with('.') || line.starts_with("::") {
            in_list = line.starts_with(".blacklist") && line.contains('[') && !line.contains(']');
            continue;
        }
        let Some(Binding { modes, mods, key, list }) = binding(line) else { continue };
        in_list = list == Some(false);
        let Some(name) = key_name(key) else { continue };
        let Some(held) = mods.iter().map(|m| modifiers(&m.to_ascii_lowercase())).collect::<Option<Vec<_>>>() else { continue };
        let mut parts: Vec<&str> = Vec::new();
        for part in held.concat() {
            if !parts.contains(&part) {
                parts.push(part);
            }
        }
        parts.push(&name);
        let only_in_mode = !modes.is_empty() && !modes.contains(&"default");
        found.push(SkhdBinding { accelerator: parts.join("+"), line: index + 1, mode: only_in_mode.then(|| modes.join(", ")) });
    }
    found
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::shortcuts::same_shortcut;
    use calm_types::bridge::OsName;

    const SKHDRC: &str = r#"# focus window
alt - h : yabai -m window --focus west
alt - 0x2B : yabai -m window --focus recent

shift + alt - l : yabai -m window --swap east
ctrl + alt + cmd - r : launchctl kickstart -k \
    "gui/${UID}/homebrew.mxcl.yabai"
hyper - t : open -a Terminal
meh - x : echo meh
lcmd + rshift - return : echo enter
fn - f5 : echo fn
cmd - space -> : echo passthrough
.load "other"
.blacklist [
    "kitty"
    "terminal"
]
:: resize @ : yabai -m config active_window_border_color 0xff24ccaa
resize < escape ; default
default, resize < cmd - 9 : echo nine
ctrl - m [
    "kitty" : echo a
    *       : echo b
]
super - k : echo unknown modifier
cmd - brightness_up : echo unknown key
  # indented comment
shift - x ~
"#;

    #[test]
    fn a_config_gives_its_bindings_with_their_lines() {
        let bindings = parse_skhd(SKHDRC);
        let at = |accelerator: &str| bindings.iter().find(|b| same_shortcut(&b.accelerator, accelerator, OsName::Darwin));
        for (accelerator, line) in [
            ("Alt+H", 2),
            ("Alt+,", 3),
            ("Shift+Alt+L", 5),
            ("Control+Alt+Command+R", 6),
            ("Command+Alt+Control+Shift+T", 8),
            ("Alt+Control+Shift+X", 9),
            ("Command+Shift+Return", 10),
            ("F5", 11),
            ("Command+Space", 12),
            ("Control+M", 21),
            ("Shift+X", 28),
        ] {
            assert_eq!(at(accelerator).map(|b| b.line), Some(line), "{accelerator}");
        }
        assert_eq!(at("Escape").unwrap().mode.as_deref(), Some("resize"));
        // The default mode among them counts plainly.
        assert_eq!(at("Command+9"), Some(&SkhdBinding { accelerator: "Command+9".into(), line: 20, mode: None }));
        // Continued commands, directives, app lists, unknown modifiers and unknown keys are no bindings.
        assert_eq!(bindings.len(), 13);
    }
}
