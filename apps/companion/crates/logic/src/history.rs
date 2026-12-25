//! Notification history: how long it is kept. Its shapes are in `calm_types::bridge`.

/// How long history is kept, in days; 0 keeps it forever.
pub const HISTORY_KEEP_DAYS: [u32; 4] = [0, 365, 90, 30];

/// What a new history keeps.
pub const HISTORY_DEFAULT_DAYS: u32 = 90;

/// The note shown once, on the first visit to History: how long it is kept, as Settings has it now.
pub fn history_kept_note(days: u32) -> String {
    let span = match days {
        0 => "until you clear it".into(),
        365 => "for 1 year".into(),
        _ => format!("for {days} days"),
    };
    format!("Kept on this computer {span}. Change in Settings.")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_first_visit_note_says_how_long() {
        assert_eq!(history_kept_note(30), "Kept on this computer for 30 days. Change in Settings.");
        assert_eq!(history_kept_note(365), "Kept on this computer for 1 year. Change in Settings.");
        assert_eq!(history_kept_note(0), "Kept on this computer until you clear it. Change in Settings.");
    }
}
