//! Lengths, sizes and dates as rows and headings show them.

use calm_types::Millis;
use calm_types::bridge::PathKind;

use crate::home::retry_wait;
use crate::time::{local, round_div};

pub fn minutes_label(minutes: i64) -> String {
    match (minutes / 60, minutes % 60) {
        (0, m) => format!("{m} min"),
        (h, 0) => format!("{h} h"),
        (h, m) => format!("{h} h {m} min"),
    }
}

/// `toFixed`: like `{:.1}`, but an exact half goes up, not to even.
pub fn to_fixed(x: f64, digits: i32) -> String {
    let halves = x * f64::from(2_u32.pow(digits as u32 + 1));
    let half = halves.fract() == 0.0 && halves % 2.0 == 1.0;
    let nudge = if half { 10_f64.powi(-digits) / 10.0 } else { 0.0 };
    format!("{:.*}", digits as usize, x + nudge)
}

/// Short value over a bar: "45 min", "2.1 h", nothing for an empty day.
pub fn bar_label(minutes: f64) -> String {
    if minutes < 1.0 {
        String::new()
    } else if minutes < 60.0 {
        format!("{} min", minutes.round())
    } else {
        format!("{} h", to_fixed(minutes / 60.0, 1))
    }
}

pub fn bytes_label(bytes: u64) -> String {
    const KB: u64 = 1024;
    const MB: u64 = KB * 1024;
    const GB: u64 = MB * 1024;
    match bytes {
        0..KB => format!("{bytes} B"),
        KB..MB => format!("{} KB", (bytes + KB / 2) / KB),
        MB..GB => format!("{} MB", to_fixed(bytes as f64 / MB as f64, 1)),
        _ => format!("{} GB", to_fixed(bytes as f64 / GB as f64, 2)),
    }
}

/// A video's length the way players show it: "0:07", "12:30", "1:02:05".
pub fn duration_label(ms: i64) -> String {
    let total = round_div(ms, 1000).max(0);
    let (h, m, s) = (total / 3600, total % 3600 / 60, total % 60);
    if h > 0 { format!("{h}:{m:02}:{s:02}") } else { format!("{m}:{s:02}") }
}

pub fn path_label(path: Option<PathKind>) -> &'static str {
    match path {
        Some(PathKind::Usb) => "USB cable",
        Some(PathKind::Tailscale) => "Tailscale",
        Some(PathKind::Lan) => "Same Wi-Fi",
        Some(PathKind::Relay) => "Relay",
        None => "Not connected",
    }
}

/// A phone found on more than one route: "Same Wi-Fi + Tailscale + Relay", fastest first; one route reads as [`path_label`].
pub fn routes_label(path: PathKind, routes: &[PathKind]) -> String {
    let found: Vec<_> = [PathKind::Usb, PathKind::Lan, PathKind::Tailscale, PathKind::Relay]
        .into_iter()
        .filter(|route| routes.contains(route))
        .map(|route| path_label(Some(route)))
        .collect();
    if found.len() > 1 { found.join(" + ") } else { path_label(Some(path)).into() }
}

const DAY_MS: Millis = 24 * 60 * 60_000;

/// "9:00 PM" today, "Mon 9:00 PM" this past week, "Nov 10" before that.
pub fn since_label(time: Millis, now: Millis) -> String {
    let at = local();
    if at.date(time) == at.date(now) {
        at.hour_minute(time)
    } else if now - time < 6 * DAY_MS {
        format!("{} {}", at.weekday_short(time), at.hour_minute(time))
    } else {
        at.day_month(time)
    }
}

/// The one line every page shows while the phone is away.
pub fn away_line(name: &str, last_seen: Option<Millis>, next_try: Option<Millis>, now: Millis) -> String {
    let since = last_seen.filter(|&at| at != 0).map(|at| format!(" since {}", since_label(at, now))).unwrap_or_default();
    let trying = match next_try.filter(|&at| at > now) {
        Some(at) => format!("Trying again in {}.", retry_wait(at - now)),
        None => "Trying now.".into(),
    };
    format!("{name} is away{since}. {trying}")
}

/// "Today", "Yesterday", a weekday this past week, else "Nov 10" (with the year when not this one).
pub fn day_label(time: Millis, now: Millis) -> String {
    let at = local();
    match at.days_ago(time, now) {
        0 => "Today".into(),
        1 => "Yesterday".into(),
        2..7 => at.weekday(time).into(),
        _ if at.date(time).year() == at.date(now).year() => at.day_month(time),
        _ => at.day_month_year(time),
    }
}

/// For a row: "Today, 12:31 PM", "Yesterday", "Mon" this past week, else as [`day_label`].
pub fn short_date(time: Millis, now: Millis) -> String {
    let at = local();
    match at.days_ago(time, now) {
        0 => format!("Today, {}", at.hour_minute(time)),
        2..7 => at.weekday_short(time).into(),
        _ => day_label(time, now),
    }
}

/// A new run starts on a change of side, a new day or a quiet gap this long.
const RUN_GAP_MS: Millis = 15 * 60_000;

/// What a conversation shows around one message.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct ThreadMark {
    /// A day label before it.
    pub day: Option<String>,
    /// The time under it: the last bubble of each run.
    pub time: Option<String>,
}

/// Marks for messages in order, each as its time and whether it went out.
pub fn thread_marks(messages: &[(Millis, bool)], now: Millis) -> Vec<ThreadMark> {
    let at = local();
    let dates: Vec<_> = messages.iter().map(|&(time, _)| at.date(time)).collect();
    messages
        .iter()
        .enumerate()
        .map(|(i, &(time, out))| {
            let new_day = i == 0 || dates[i - 1] != dates[i];
            let run_ends =
                messages.get(i + 1).is_none_or(|&(next, side)| side != out || dates[i + 1] != dates[i] || next - time >= RUN_GAP_MS);
            ThreadMark { day: new_day.then(|| day_label(time, now)), time: run_ends.then(|| at.hour_minute(time)) }
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::time::{Fixed, fix};

    fn us() -> (Fixed, impl Fn(i8, i8, i8, i8) -> Millis) {
        let fixed = fix("en-US", "Asia/Kolkata");
        let at = local();
        (fixed, move |month, day, hour, minute| at.moment(2026, month, day, hour, minute))
    }

    #[test]
    fn away_since_the_time_today_the_weekday_this_week_else_the_date() {
        let (_fixed, at) = us();
        let now = at(11, 11, 21, 41);
        assert_eq!(since_label(at(11, 11, 21, 0), now), "9:00 PM");
        assert_eq!(since_label(at(11, 9, 8, 5), now), "Mon 8:05 AM");
        assert_eq!(since_label(at(10, 30, 8, 5), now), "Oct 30");
        let seen = Some(at(11, 11, 21, 0));
        assert_eq!(away_line("Pixel 9", seen, Some(now + 39_200), now), "Pixel 9 is away since 9:00 PM. Trying again in 40 s.");
        assert_eq!(away_line("Pixel 9", seen, None, now), "Pixel 9 is away since 9:00 PM. Trying now.");
        assert_eq!(away_line("Pixel 9", None, Some(now - 1), now), "Pixel 9 is away. Trying now.");
    }

    #[test]
    fn days_read_as_a_person_would_say_them() {
        let (_fixed, at) = us();
        let now = at(11, 11, 21, 41);
        let last_year = local().moment(2025, 12, 30, 12, 0);
        let cases = [
            (at(11, 11, 12, 31), "Today", "Today, 12:31 PM"),
            (at(11, 10, 23, 59), "Yesterday", "Yesterday"),
            (at(11, 7, 12, 0), "Saturday", "Sat"),
            (at(11, 2, 12, 0), "Nov 2", "Nov 2"),
            (last_year, "Dec 30, 2025", "Dec 30, 2025"),
            (at(11, 13, 9, 0), "Nov 13", "Nov 13"),
        ];
        for (time, day, short) in cases {
            assert_eq!((day_label(time, now).as_str(), short_date(time, now).as_str()), (day, short));
        }
    }

    #[test]
    fn a_conversation_gets_a_day_per_day_and_a_time_per_run() {
        let (_fixed, at) = us();
        let messages = [
            (at(11, 10, 20, 0), false),
            (at(11, 11, 20, 1), false),
            (at(11, 11, 20, 2), false),
            (at(11, 11, 20, 6), true),
            (at(11, 11, 20, 49), true),
        ];
        let marks = thread_marks(&messages, at(11, 11, 21, 41));
        let days: Vec<_> = marks.iter().map(|mark| mark.day.as_deref()).collect();
        let times: Vec<_> = marks.iter().map(|mark| mark.time.as_deref()).collect();
        assert_eq!(days, [Some("Yesterday"), Some("Today"), None, None, None]);
        assert_eq!(times, [Some("8:00 PM"), None, Some("8:02 PM"), Some("8:06 PM"), Some("8:49 PM")]);
    }

    #[test]
    fn lengths_and_sizes_stay_short() {
        for (minutes, want) in [(0.0, ""), (45.0, "45 min"), (126.0, "2.1 h"), (135.0, "2.3 h")] {
            assert_eq!(bar_label(minutes), want);
        }
        for (minutes, want) in [(0, "0 min"), (59, "59 min"), (60, "1 h"), (95, "1 h 35 min")] {
            assert_eq!(minutes_label(minutes), want);
        }
        for (bytes, want) in [(1023, "1023 B"), (1536, "2 KB"), (1_310_720, "1.3 MB"), (1_207_959_552, "1.13 GB")] {
            assert_eq!(bytes_label(bytes), want);
        }
        for (ms, want) in [(7_400, "0:07"), (65_000, "1:05"), (3_725_000, "1:02:05"), (-5, "0:00")] {
            assert_eq!(duration_label(ms), want);
        }
    }

    #[test]
    fn a_found_phone_names_every_route_the_relay_last() {
        use PathKind::*;
        assert_eq!(routes_label(Lan, &[Lan, Relay, Tailscale]), "Same Wi-Fi + Tailscale + Relay");
        assert_eq!(routes_label(Relay, &[Relay]), "Relay");
        assert_eq!(routes_label(Lan, &[]), "Same Wi-Fi");
    }
}
