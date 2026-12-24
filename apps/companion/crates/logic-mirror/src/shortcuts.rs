//! The phone screen window's own keys, and what its Keyboard and mouse card lists.

/// The modifiers held with a key press.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Held {
    /// Command on a Mac, the Windows key elsewhere.
    pub meta: bool,
    pub ctrl: bool,
    pub shift: bool,
    pub alt: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Shortcut {
    Save,
    Copy,
    /// Starts or stops the recording. A key held down must not repeat it.
    Record,
    Rotate,
    OnTop,
}

impl Shortcut {
    const ALL: [Self; 5] = [Self::Save, Self::Copy, Self::Record, Self::Rotate, Self::OnTop];

    /// Its letter, and whether Shift goes with it. Command on a Mac or Ctrl elsewhere always does.
    const fn keys(self) -> (&'static str, bool) {
        match self {
            Self::Save => ("S", false),
            Self::Copy => ("C", true),
            Self::Record => ("R", true),
            Self::Rotate => ("R", false),
            Self::OnTop => ("T", true),
        }
    }

    /// The shortcut a key press is. None of these go to the phone while it is controlled: it takes
    /// Command or Ctrl only with A, C, X, V, Z and Y, and C and Y only without Shift.
    pub fn pressed(key: &str, held: Held, mac: bool) -> Option<Self> {
        let command = if mac { held.meta && !held.ctrl } else { held.ctrl && !held.meta };
        if !command || held.alt {
            return None;
        }
        Self::ALL.into_iter().find(|s| {
            let (letter, shift) = s.keys();
            shift == held.shift && key.eq_ignore_ascii_case(letter)
        })
    }

    /// As the system writes it: ⌘⇧C on a Mac, Ctrl+Shift+C elsewhere.
    pub fn label(self, mac: bool) -> String {
        let (letter, shift) = self.keys();
        key_label(letter, shift, mac)
    }
}

fn key_label(letter: &str, shift: bool, mac: bool) -> String {
    match (mac, shift) {
        (true, true) => format!("⌘⇧{letter}"),
        (true, false) => format!("⌘{letter}"),
        (false, true) => format!("Ctrl+Shift+{letter}"),
        (false, false) => format!("Ctrl+{letter}"),
    }
}

/// Option on a Mac, Shift elsewhere, held while the options menu opens: it shows Advanced.
pub const fn advanced_held(held: Held, mac: bool) -> bool {
    if mac { held.alt } else { held.shift }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct KeyHelp {
    pub keys: String,
    pub does: &'static str,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct KeyHelpSection {
    pub title: &'static str,
    pub rows: Vec<KeyHelp>,
}

/// What the Keyboard and mouse card lists: the window's shortcuts, then what the keyboard and mouse
/// do on the phone while it is controlled. `pinch`: the phone takes a pinch.
pub fn keyboard_help(mac: bool, pinch: bool) -> Vec<KeyHelpSection> {
    let row = |keys: String, does| KeyHelp { keys, does };
    let own = |shortcut: Shortcut, does| row(shortcut.label(mac), does);
    let plain = |keys: &str, does| row(keys.to_owned(), does);
    let k = |letter| key_label(letter, false, mac);
    let option = if mac { "Option" } else { "Alt" };

    let mut control = vec![plain("Click", "Tap"), plain("Drag", "Swipe"), plain("Scroll", "Scroll")];
    if pinch {
        control.push(row(format!("Pinch, or {option} and drag"), "Zoom"));
    }
    control.extend([
        plain("Right click", "Back"),
        plain("Middle click", "Home"),
        plain("Escape", "Back"),
        plain("Type", "Types on the phone"),
        row(format!("{}, {}, {}", k("A"), k("C"), k("X")), "Select all, copy, cut on the phone"),
        row(k("V"), "Paste this computer's text"),
        row(format!("{}, {}", k("Z"), key_label("Z", true, mac)), "Undo, redo"),
        plain("F6", "The window's buttons; Escape goes back"),
    ]);
    vec![
        KeyHelpSection {
            title: "This window",
            rows: vec![
                own(Shortcut::Save, "Save screenshot"),
                own(Shortcut::Copy, "Copy screenshot"),
                own(Shortcut::Record, "Record video, again to stop"),
                own(Shortcut::Rotate, "Rotate"),
                own(Shortcut::OnTop, "Always on top"),
                plain("Right click around the phone", "Options"),
                row(format!("{} while opening Options", if mac { "Option" } else { "Shift" }), "Advanced options"),
            ],
        },
        KeyHelpSection { title: "While you control the phone", rows: control },
    ]
}

#[cfg(test)]
mod tests {
    use super::*;

    const NONE: Held = Held { meta: false, ctrl: false, shift: false, alt: false };

    #[test]
    fn command_on_a_mac_and_ctrl_elsewhere() {
        for mac in [true, false] {
            let command = Held { meta: mac, ctrl: !mac, ..NONE };
            let shift = Held { shift: true, ..command };
            for (key, held, shortcut) in [
                ("s", command, Some(Shortcut::Save)),
                ("C", shift, Some(Shortcut::Copy)),
                ("r", command, Some(Shortcut::Rotate)),
                ("R", shift, Some(Shortcut::Record)),
                ("T", shift, Some(Shortcut::OnTop)),
                // The phone's own, and plain keys.
                ("c", command, None),
                ("t", command, None),
                ("S", shift, None),
                ("s", NONE, None),
                ("s", Held { alt: true, ..command }, None),
                ("s", Held { meta: !mac, ctrl: mac, ..NONE }, None),
                ("s", Held { meta: true, ctrl: true, ..NONE }, None),
            ] {
                assert_eq!(Shortcut::pressed(key, held, mac), shortcut, "{key} {held:?} mac {mac}");
            }
        }
    }

    #[test]
    fn option_on_a_mac_and_shift_elsewhere_reveal_advanced() {
        let (alt, shift) = (Held { alt: true, ..NONE }, Held { shift: true, ..NONE });
        assert!(advanced_held(alt, true) && !advanced_held(shift, true));
        assert!(advanced_held(shift, false) && !advanced_held(alt, false));
    }

    #[test]
    fn the_card_writes_shortcuts_the_way_each_system_does() {
        let help = keyboard_help(true, false);
        assert_eq!(help[0].rows[1], KeyHelp { keys: "⌘⇧C".into(), does: "Copy screenshot" });
        assert!(help[1].rows.iter().all(|r| r.does != "Zoom"));
        let help = keyboard_help(false, true);
        assert_eq!(help[0].rows[1].keys, "Ctrl+Shift+C");
        assert!(help[1].rows.contains(&KeyHelp { keys: "Pinch, or Alt and drag".into(), does: "Zoom" }));
        assert!(help[1].rows.contains(&KeyHelp { keys: "Ctrl+Z, Ctrl+Shift+Z".into(), does: "Undo, redo" }));
    }
}
