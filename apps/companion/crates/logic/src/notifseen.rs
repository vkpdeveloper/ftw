//! The Notifications dot in the dock: only for notifications that would have made a sound (not
//! silent, not held by the phone's Do not disturb) and that came after the last visit to the page.

use calm_types::Millis;
use calm_types::protocol::Notif;

/// Where the mark of the last visit is kept across restarts.
pub const SEEN_KEY: &str = "calmos.notifSeenAt";

pub fn has_new_notifs<'a>(items: impl IntoIterator<Item = &'a Notif>, seen_at: Millis) -> bool {
    items.into_iter().any(|item| !item.silent && item.dnd_silenced != Some(true) && item.time > seen_at)
}

/// The mark a visit leaves: now, or the newest notification's time if the phone's clock runs ahead,
/// so what was on the page then never brings the dot back. It never goes back from `seen_at`.
pub fn seen_mark<'a>(items: impl IntoIterator<Item = &'a Notif>, seen_at: Millis, now: Millis) -> Millis {
    items.into_iter().map(|item| item.time).fold(seen_at.max(now), Millis::max)
}

/// A stored mark, read back; 0 (everything counts as new) when missing or broken.
pub fn read_seen_mark(raw: Option<&str>) -> Millis {
    raw.and_then(|raw| raw.trim().parse().ok()).filter(|&mark| mark > 0).unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::notif;

    fn at(time: Millis) -> Notif {
        Notif { time, ..notif() }
    }

    #[test]
    fn only_ones_that_would_sound_and_came_after_the_last_visit_count() {
        assert!(!has_new_notifs(&[at(100), at(200)], 200));
        assert!(has_new_notifs(&[at(100), at(201)], 200));
        let quiet = [Notif { silent: true, ..at(500) }, Notif { dnd_silenced: Some(true), ..at(600) }];
        assert!(!has_new_notifs(&quiet, 0));
        assert!(!has_new_notifs(&[], 0));
    }

    #[test]
    fn a_visit_marks_now_or_the_newest_when_the_phone_clock_runs_ahead() {
        assert_eq!(seen_mark(&[at(10), at(20)], 0, 100), 100);
        assert_eq!(seen_mark(&[at(10), at(250)], 0, 100), 250);
        assert_eq!(seen_mark(&[at(10)], 300, 100), 300);
    }

    #[test]
    fn a_stored_mark_reads_back_or_is_nothing() {
        assert_eq!(read_seen_mark(Some("1700000000000")), 1_700_000_000_000);
        for bad in [None, Some("nope"), Some("-5")] {
            assert_eq!(read_seen_mark(bad), 0);
        }
    }
}
