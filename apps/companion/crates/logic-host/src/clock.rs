//! End times as the menus and notices write them.

use calm_logic::time::Local;
use calm_types::Millis;

/// Morning comes at this hour for "Until tomorrow".
const TOMORROW_HOUR: i8 = 8;

/// `4:15 PM`, or `8:00 AM tomorrow` when the time falls on the next day.
pub fn until(local: &Local, end: Millis, now: Millis) -> String {
    let time = local.hour_minute(end);
    if local.date(now).tomorrow().ok() == Some(local.date(end)) { format!("{time} tomorrow") } else { time }
}

/// Tomorrow at 8:00 in this computer's time.
pub fn tomorrow_morning(local: &Local, now: Millis) -> Millis {
    let day = local.date(now).tomorrow().unwrap_or(local.date(now));
    local.moment(day.year(), day.month(), day.day(), TOMORROW_HOUR, 0)
}

#[cfg(test)]
mod tests {
    use super::*;
    use calm_logic::time::{fix, local};

    #[test]
    fn an_end_time_says_when_it_is_tomorrow() {
        let _fixed = fix("en-US", "Asia/Kolkata");
        let here = local();
        let at = |day, hour, minute| here.moment(2026, 12, day, hour, minute);
        let now = at(13, 15, 15);
        for (end, said) in [
            (at(13, 16, 15), "4:15 PM"),
            (at(14, 0, 5), "12:05 AM tomorrow"),
            (at(14, 8, 0), "8:00 AM tomorrow"),
            (at(15, 8, 0), "8:00 AM"),
        ] {
            assert_eq!(until(&here, end, now), said);
        }
    }

    #[test]
    fn tomorrow_is_the_next_day_even_just_after_midnight_and_across_a_clock_change() {
        let _fixed = fix("en-US", "Europe/Berlin");
        let here = local();
        for (hour, minute) in [(0, 30), (23, 59)] {
            assert_eq!(tomorrow_morning(&here, here.moment(2026, 10, 24, hour, minute)), here.moment(2026, 10, 25, 8, 0));
        }
    }
}
