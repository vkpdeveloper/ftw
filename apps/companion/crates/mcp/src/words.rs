//! Times, lengths and sizes as the tools word them, and a clock app's countdown read back.

use std::collections::HashSet;
use std::sync::LazyLock;

use calm_types::Millis;
use regex::Regex;

use crate::text::{number_text, round, trim, units};

/// A regex compiled on first use. Case is ignored in all of them.
pub(crate) fn regex(pattern: &'static str) -> Regex {
    Regex::new(&format!("(?i){pattern}")).expect("the patterns are fixed")
}

macro_rules! patterns {
    ($($(#[$m:meta])* $name:ident = $pattern:literal;)*) => {
        $($(#[$m])* pub(crate) static $name: std::sync::LazyLock<regex::Regex> = std::sync::LazyLock::new(|| $crate::words::regex($pattern));)*
    };
}
pub(crate) use patterns;

pub(crate) fn plural(count: usize) -> &'static str {
    if count == 1 { "" } else { "s" }
}

#[expect(clippy::cast_precision_loss, reason = "times in milliseconds are far below 2^53")]
pub(crate) fn ago(time: f64, now: Millis) -> String {
    let minutes = round((now as f64 - time) / 60_000.0);
    let hours = round(minutes as f64 / 60.0);
    let days = round(hours as f64 / 24.0);
    match (minutes, hours, days) {
        (..1, ..) => "just now".into(),
        (..60, ..) => format!("{minutes} min ago"),
        (_, ..24, _) => format!("{hours} h ago"),
        (_, _, 1) => "yesterday".into(),
        _ => format!("{days} days ago"),
    }
}

/// A time as this computer's clock shows it: 2026-12-13 14:05.
pub(crate) fn when(time: f64) -> String {
    calm_logic::time::local().at(round(time)).strftime("%Y-%m-%d %H:%M").to_string()
}

/// 42 s, 3 min 5 s.
#[expect(clippy::cast_precision_loss, reason = "a wait's length")]
pub(crate) fn seconds(ms: Millis) -> String {
    let total = round(ms as f64 / 1000.0).max(0);
    match (total / 60, total % 60) {
        (0, rest) => format!("{rest} s"),
        (minutes, 0) => format!("{minutes} min"),
        (minutes, rest) => format!("{minutes} min {rest} s"),
    }
}

/// 5 min, 1 h 30 min, 1 min 30 s; nothing for 0.
pub(crate) fn duration(total: i64) -> String {
    [(total / 3600, "h"), (total % 3600 / 60, "min"), (total % 60, "s")]
        .into_iter()
        .filter(|(n, _)| *n != 0)
        .map(|(n, unit)| format!("{n} {unit}"))
        .collect::<Vec<_>>()
        .join(" ")
}

/// Time left, with "0 s" once there is none.
pub(crate) fn time_left(seconds: i64) -> String {
    if seconds == 0 { "0 s".into() } else { duration(seconds) }
}

pub(crate) fn bytes(size: f64) -> String {
    if size < 1024.0 {
        return format!("{} B", number_text(size));
    }
    let names = ["KB", "MB", "GB", "TB"];
    let mut value = size / 1024.0;
    let mut unit = 0;
    while value >= 1024.0 && unit < names.len() - 1 {
        value /= 1024.0;
        unit += 1;
    }
    if value >= 10.0 { format!("{} {}", round(value), names[unit]) } else { format!("{value:.1} {}", names[unit]) }
}

fn unit_seconds(unit: &str) -> Option<i64> {
    Some(match unit {
        "h" | "hr" | "hrs" | "hour" | "hours" => 3600,
        "m" | "min" | "mins" | "minute" | "minutes" => 60,
        "s" | "sec" | "secs" | "second" | "seconds" => 1,
        _ => return None,
    })
}

/// A countdown's time left as a clock app words it on screen: "14 min 58 s", "29 s", "1 hr 5 min", "00h 05m 00s",
/// "00:14:58" or "14:58" (minutes and seconds). `None` for any other words, such as "Rings at 16:10".
pub(crate) fn countdown_seconds(words: &str) -> Option<i64> {
    static CLOCK: LazyLock<Regex> = LazyLock::new(|| regex(r"^(?:([0-9]{1,2}):)?([0-9]{1,2}):([0-9]{2})$"));
    static PART: LazyLock<Regex> = LazyLock::new(|| regex(r"([0-9]{1,5})\s*([a-z]+)"));
    static JOINS: LazyLock<Regex> = LazyLock::new(|| regex(r"^[\s,]*(and[\s,]*)*$"));
    let words = trim(words).to_lowercase();
    if words.is_empty() || units(&words) > 40 {
        return None;
    }
    if let Some(clock) = CLOCK.captures(&words) {
        let part = |k| clock.get(k).and_then(|part| part.as_str().parse::<i64>().ok()).unwrap_or(0);
        return Some(part(1) * 3600 + part(2) * 60 + part(3));
    }
    let mut total = 0;
    let mut any = false;
    for part in PART.captures_iter(&words) {
        total += part[1].parse::<i64>().ok()? * unit_seconds(&part[2])?;
        any = true;
    }
    (any && JOINS.is_match(&PART.replace_all(&words, ""))).then_some(total)
}

/// A countdown is the timer just set when its time left is at most this many seconds under the length asked (the
/// check's own wait included), a quarter of a short one and never under `TIMER_MATCH_MIN_S`...
const TIMER_MATCH_S: i64 = 30;
const TIMER_MATCH_MIN_S: i64 = 10;
/// ...or this many over (clocks rounding up).
const TIMER_SLACK_S: i64 = 5;

/// Whether a countdown with `left` seconds left is a timer of `total` just started.
pub(crate) fn timer_fits(left: i64, total: i64) -> bool {
    let under = ((total + 3) / 4).clamp(TIMER_MATCH_MIN_S, TIMER_MATCH_S);
    left <= total + TIMER_SLACK_S && left >= total - under
}

/// The note's own title and lines, lowercased, so its words are never taken for the app's "Loading".
pub(crate) fn note_lines(title: &str, text: &str) -> HashSet<String> {
    std::iter::once(title).chain(text.split('\n')).map(|line| trim(line).to_lowercase()).filter(|line| !line.is_empty()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ages_lengths_and_sizes_read_well() {
        const MIN: f64 = 60_000.0;
        let now = 1_700_000_000_000;
        for (age, words) in
            [(0.4, "just now"), (3.0, "3 min ago"), (90.0, "2 h ago"), (60.0 * 25.0, "yesterday"), (60.0 * 24.0 * 3.0, "3 days ago")]
        {
            assert_eq!(ago(now as f64 - age * MIN, now), words);
        }
        assert_eq!([42_000, 60_000, 185_000].map(seconds), ["42 s", "1 min", "3 min 5 s"]);
        assert_eq!([300, 5400, 90].map(duration), ["5 min", "1 h 30 min", "1 min 30 s"]);
        assert_eq!([512.0, 1536.0, 20_971_520.0, 1.5 * 1024f64.powi(3)].map(bytes), ["512 B", "1.5 KB", "20 MB", "1.5 GB"]);
    }
}
