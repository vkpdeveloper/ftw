//! How often a transfer's progress goes out: every half megabyte, at most ten times a second; the
//! end always goes at once.

use calm_types::Millis;

pub const PROGRESS_BYTES: u64 = 512 * 1024;
pub const PROGRESS_MS: Millis = 100;

/// When a progress report is due: `None` for not yet, 0 for now, else the ms to wait. `shown` is
/// what the windows last got, at `shown_at`.
pub fn progress_wait(done: u64, size: u64, shown: u64, shown_at: Millis, now: Millis) -> Option<Millis> {
    if done >= size {
        return Some(0);
    }
    (done.saturating_sub(shown) >= PROGRESS_BYTES).then(|| (shown_at + PROGRESS_MS - now).max(0))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn waits_for_half_a_megabyte_then_for_the_tenth_of_a_second_but_the_end_goes_at_once() {
        const MB: u64 = 1024 * 1024;
        assert_eq!(progress_wait(100, 10 * MB, 0, 0, 5_000), None);
        assert_eq!(progress_wait(PROGRESS_BYTES, 10 * MB, 0, 0, 5_000), Some(0));
        assert_eq!(progress_wait(2 * MB, 10 * MB, MB, 5_000, 5_030), Some(70));
        assert_eq!(progress_wait(2 * MB, 10 * MB, MB, 5_000, 5_100), Some(0));
        assert_eq!(progress_wait(10 * MB, 10 * MB, 10 * MB - 1, 5_000, 5_001), Some(0));
    }
}
