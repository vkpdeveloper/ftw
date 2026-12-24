//! The sections of Settings, in order, with the words each one holds, so the section list can jump
//! to one and the search field can narrow the page to the sections that hold what was typed.

use unicode_normalization::UnicodeNormalization;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum SettingsSection {
    Phones,
    Notifications,
    History,
    PhoneScreen,
    Shortcuts,
    Deep,
    Remote,
    Mic,
    Headset,
    Agents,
    Computer,
    Calls,
    Privacy,
    About,
}

impl SettingsSection {
    /// In the order Settings shows them.
    pub const ALL: [Self; 14] = [
        Self::Phones,
        Self::Notifications,
        Self::History,
        Self::PhoneScreen,
        Self::Shortcuts,
        Self::Deep,
        Self::Remote,
        Self::Mic,
        Self::Headset,
        Self::Agents,
        Self::Computer,
        Self::Calls,
        Self::Privacy,
        Self::About,
    ];

    pub fn label(self) -> &'static str {
        match self {
            Self::Phones => "Phones",
            Self::Notifications => "Notifications",
            Self::History => "Notification history",
            Self::PhoneScreen => "Phone screen",
            Self::Shortcuts => "Keyboard shortcuts",
            Self::Deep => "Deep mode on this computer",
            Self::Remote => "Phone as a remote",
            Self::Mic => "Phone as a mic",
            Self::Headset => "Phone as a headset",
            Self::Agents => "AI agents",
            Self::Computer => "This computer",
            Self::Calls => "Calls",
            Self::Privacy => "Privacy and storage",
            Self::About => "About",
        }
    }

    /// Row titles and the other words people may look for it by.
    fn terms(self) -> &'static [&'static str] {
        match self {
            Self::Phones => {
                &["Add a phone", "Pair", "Unpair", "USB cable", "Wi-Fi", "Tailscale", "Relay", "Sign in with Google", "Connected", "Away"]
            }
            Self::Notifications => &[
                "Show banners",
                "Keep on screen",
                "Show in",
                "Corner",
                "Show banners on",
                "Display with the pointer",
                "Main display",
                "Screen",
                "Monitor",
                "Pictures from notifications",
                "Low battery",
                "Fully charged",
                "Muted apps",
                "Unmute",
                "Send a test notification",
                "Alerts",
            ],
            Self::History => {
                &["Save notification history", "Keep for", "30 days", "90 days", "1 year", "Forever", "Clear history", "Delete"]
            }
            Self::PhoneScreen => &[
                "Default size",
                "Small",
                "Medium",
                "Large",
                "Always on top",
                "Show on all desktops",
                "Show frame",
                "Keep phone awake while controlling",
                "Play phone audio here",
                "Mute phone",
                "Sound",
                "Mirror",
            ],
            Self::Shortcuts => {
                &["Everywhere", "In CalmOS", "Keys", "Hotkeys", "Reset", "Search or ask", "From the bar", "Shortcut permission"]
            }
            Self::Deep => &["Apps to close", "Sites to block", "Site blocker", "Extension", "Chrome", "Focus", "Copy key"],
            Self::Remote => &[
                "Let phone control this computer",
                "Lock when my phone walks away",
                "After",
                "Distance",
                "Nearby",
                "Bluetooth",
                "Music",
                "Volume",
                "Slides",
            ],
            Self::Mic => {
                &["Microphone", "Input device", "CalmOS Phone Mic", "Driver", "Install", "Hold to talk", "Meetings", "Zoom", "Voice"]
            }
            Self::Headset => &[
                "Play sound on the phone",
                "Earbuds",
                "Speakers",
                "Output",
                "CalmOS Phone",
                "Music",
                "Pause for calls",
                "Start when the phone connects",
            ],
            Self::Agents => &[
                "Let AI agents use your phone",
                "Connect an agent",
                "Install",
                "Remove",
                "Agent",
                "MCP",
                "Token",
                "Key",
                "Prompt",
                "Claude Code",
                "Codex",
                "OpenCode",
                "Antigravity",
                "Grok Build",
                "Cursor",
                "GitHub Copilot",
                "Devin Desktop",
                "Windsurf",
                "Zed",
                "Cline",
                "Goose",
                "Amp",
                "Kiro",
                "Factory Droid",
                "Pi",
                "Crush",
                "Automation",
            ],
            Self::Computer => &[
                "Open at login",
                "Start",
                "Share clipboard",
                "Copy",
                "Paste",
                "Send to phone",
                "Finder",
                "Right-click",
                "Save to",
                "Folder",
                "Downloads",
                "Screenshots",
                "Recordings",
                "Photos",
                "Scans",
                "Received files",
                "Look",
                "Glass",
                "Solid",
                "Dock",
                "Menu bar icon",
                "Screen time",
            ],
            Self::Calls => &["Call audio", "Hands-free", "Bluetooth", "Headset", "PipeWire"],
            Self::Privacy => &[
                "Share anonymous usage",
                "Analytics",
                "Cache",
                "Clear",
                "Disk",
                "Storage",
                "Search or ask history",
                "Search contacts from the bar",
                "Contacts",
            ],
            Self::About => &[
                "Version",
                "Check for updates",
                "Up to date",
                "Restart to update",
                "What's new",
                "Computer ID",
                "This computer",
                "Advanced",
                "Copy diagnostics",
            ],
        }
    }
}

/// Lower case, without accents, hyphens and apostrophes, so "Whats" finds "What's" and "wifi" finds
/// "Wi-Fi".
pub fn fold_words(text: &str) -> String {
    let dropped = |c: &char| matches!(c, '\u{300}'..='\u{36f}' | '\'' | '\u{2018}' | '\u{2019}' | '-' | '\u{2010}' | '\u{2011}');
    text.nfkd().filter(|c| !dropped(c)).collect::<String>().to_lowercase()
}

/// The sections to show for `query`, in order: all of them for an empty query, else those whose name
/// or words hold every word typed. `hidden` leaves out sections that can't work here, such as Calls
/// off Linux.
pub fn match_sections(query: &str, hidden: &[SettingsSection]) -> Vec<SettingsSection> {
    let folded = fold_words(query);
    let words: Vec<&str> = folded.split_whitespace().collect();
    let holds = |section: &SettingsSection| {
        let names: Vec<&str> = std::iter::once(section.label()).chain(section.terms().iter().copied()).collect();
        // A word never matches across two rows.
        let haystack = fold_words(&names.join("\0"));
        words.iter().all(|word| haystack.contains(word))
    };
    SettingsSection::ALL.into_iter().filter(|section| !hidden.contains(section) && holds(section)).collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use SettingsSection::*;

    #[test]
    fn a_search_finds_sections_by_their_name_or_the_rows_in_them() {
        for (query, want) in [
            ("microphone", vec![Mic]),
            ("earbuds", vec![Headset]),
            ("banners", vec![Notifications]),
            ("keep for", vec![History]),
            ("UPDATES", vec![About]),
            ("folder", vec![Computer]),
            ("always on top", vec![PhoneScreen]),
            ("from the bar", vec![Shortcuts, Privacy]),
            ("search or ask", vec![Shortcuts, Privacy]),
            ("codex", vec![Agents]),
            // Every word has to be there, in any order.
            ("top always", vec![PhoneScreen]),
            ("banners folder", vec![]),
            // Hyphens, apostrophes and accents are forgiven.
            ("wifi", vec![Phones]),
            ("whats new", vec![About]),
            ("What\u{2019}s new", vec![About]),
        ] {
            assert_eq!(match_sections(query, &[]), want, "{query}");
        }
        assert_eq!(fold_words("\u{c9}cran Wi\u{2011}Fi"), "ecran wifi");
    }

    #[test]
    fn an_empty_search_shows_everything_but_the_hidden_ones() {
        assert_eq!(match_sections("  ", &[]), SettingsSection::ALL);
        assert_eq!(match_sections("", &[Calls]).len(), 13);
        assert_eq!(match_sections("hands-free", &[]), [Calls]);
        assert_eq!(match_sections("hands-free", &[Calls]), []);
    }
}
