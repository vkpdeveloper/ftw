//! Alarms and timers typed into the bar ("alarm 7am", "wake me at 6:45", "alarm in 45 min",
//! "timer 1h30 for pasta"), read on the computer so the row says exactly what the phone's Clock app
//! will get before Enter.

use std::sync::LazyLock;

use calm_types::Millis;
use calm_types::protocol::ClockSet;
use regex::Regex;

use crate::here::{Here, clock_hour};
use crate::textmatch::clip;

/// What clock.set takes (docs/companion-protocol.md).
pub const MAX_IN_MINUTES: u32 = 1440;
pub const MAX_SECONDS: u32 = 86_400;
pub const MAX_LABEL: usize = 120;

const PHONE_CLOCK: &str = "In the phone's Clock app";

#[derive(Clone, Debug, PartialEq)]
pub struct ClockParse {
    pub set: ClockSet,
    /// "Alarm at 7:00 AM: gym", "Timer 10 min".
    pub title: String,
    pub detail: String,
}

macro_rules! patterns {
    ($($name:ident = $pattern:literal;)*) => {
        $(static $name: LazyLock<Regex> = LazyLock::new(|| Regex::new($pattern).expect("a pattern written here"));)*
    };
}

patterns! {
    ALARM = r"^(?:set\s+(?:an?\s+)?)?alarm(?:\s+(?:at|for))?\s+(.+)$";
    WAKE = r"^wake\s+me(?:\s+up)?(?:\s+at)?\s+(.+)$";
    TIMER = r"^(?:(?:set|start)\s+(?:an?\s+)?)?timer(?:\s+(?:for|of))?\s+(.+)$";
    // "10 min timer", "10 min timer for tea".
    TIMER_AFTER = r"^(.+?)\s+timer(\s.*)?$";
    TIME_WORD = r"^(noon|midday|midnight)(?-u:\b)(.*)$";
    TIME = r"^([0-9]{1,4})(?:[:.]([0-9]{2}))?(?:\s*(a\.?m\.?|p\.?m\.?|a|p))?(\s.*)?$";
    LENGTH_WORD = r"^(half an hour|an hour|a minute)(?-u:\b)(.*)$";
    LENGTH_NUMBER = r"^\s*(?:and\s+)?([0-9]+(?:\.[0-9]+)?)";
}

/// What may follow the time or the length: nothing, "for" being typed, or "for <label>". None for anything else.
fn label_of(rest: &str) -> Option<Option<String>> {
    match rest.trim() {
        "" | "f" | "fo" | "for" => Some(None),
        tail => {
            let label = tail.strip_prefix("for").filter(|l| l.starts_with(char::is_whitespace))?;
            Some(Some(clip(label.trim(), MAX_LABEL).to_owned()))
        }
    }
}

/// A time of day at the start of `text`: "7am", "6:45", "7.30 pm", "0730", "noon"; hour, minute and what is left.
fn read_time(text: &str) -> Option<(u32, u32, &str)> {
    if let Some(word) = TIME_WORD.captures(text) {
        return Some((if &word[1] == "midnight" { 0 } else { 12 }, 0, word.get(2)?.as_str()));
    }
    let parts = TIME.captures(text)?;
    let digits = parts.get(1)?.as_str();
    let (hour, minute) = match (parts.get(2), digits.len()) {
        // "730", "0730": hours and minutes without the colon.
        (None, 3..) => digits.split_at(digits.len() - 2),
        (Some(_), 3..) => return None,
        (minute, _) => (digits, minute.map_or("0", |m| m.as_str())),
    };
    let (hour, minute): (u32, u32) = (hour.parse().ok()?, minute.parse().ok()?);
    if minute > 59 {
        return None;
    }
    let hour = match parts.get(3).map(|half| half.as_str().starts_with('p')) {
        None if hour <= 23 => hour,
        Some(pm) if (1..=12).contains(&hour) => hour % 12 + if pm { 12 } else { 0 },
        _ => return None,
    };
    Some((hour, minute, parts.get(4).map_or("", |rest| rest.as_str())))
}

fn unit_of(word: &str) -> Option<u32> {
    match word {
        "h" | "hr" | "hrs" | "hour" | "hours" => Some(3600),
        "m" | "min" | "mins" | "minute" | "minutes" => Some(60),
        "s" | "sec" | "secs" | "second" | "seconds" => Some(1),
        _ => None,
    }
}

/// A length of time at the start of `text`, in seconds: "10 min", "1h30", "1 hour 30 minutes",
/// "90s", "1.5 h", "an hour", "half an hour"; a bare number is minutes. With what is left.
fn read_duration(text: &str) -> Option<(f64, &str)> {
    if let Some(phrase) = LENGTH_WORD.captures(text) {
        let seconds = match &phrase[1] {
            "half an hour" => 1800.0,
            "an hour" => 3600.0,
            _ => 60.0,
        };
        return Some((seconds, phrase.get(2)?.as_str()));
    }
    let mut rest = text;
    let mut total = 0.0;
    let mut last: Option<u32> = None;
    while let Some(number) = LENGTH_NUMBER.captures(rest) {
        let after = &rest[number[0].len()..];
        let from_word = after.trim_start();
        let end = from_word.find(|c: char| !c.is_ascii_lowercase()).unwrap_or(from_word.len());
        let (word, tail) = from_word.split_at(end);
        let word_ends = tail.starts_with(|c: char| c.is_whitespace() || c.is_ascii_digit()) || tail.is_empty();
        let (unit, left) = match unit_of(word).filter(|_| word_ends) {
            Some(unit) => (unit, tail),
            // A number with no unit ends where a word or the text does ("10 for tea").
            None if !after.is_empty() && !after.starts_with(char::is_whitespace) => break,
            // "1h30": a number after hours is minutes, after minutes seconds; alone it is minutes.
            None => match last {
                None | Some(3600) => (60, after),
                Some(60) => (1, after),
                Some(_) => break,
            },
        };
        if last.is_some_and(|last| unit >= last) {
            break;
        }
        total += number[1].parse::<f64>().ok()? * f64::from(unit);
        rest = left;
        last = Some(unit);
    }
    last.map(|_| ((total + 0.5).floor(), rest))
}

/// "7:00 AM" or "07:00".
pub fn clock_text(hour: i8, minute: i8, hour12: bool) -> String {
    if !hour12 {
        return format!("{hour:02}:{minute:02}");
    }
    format!("{}:{minute:02} {}", clock_hour(hour), if hour < 12 { "AM" } else { "PM" })
}

/// "1 h 30 min", "45 s", "2 min 5 s".
pub fn length_text(seconds: u32) -> String {
    let parts = [(seconds / 3600, "h"), (seconds % 3600 / 60, "min"), (seconds % 60, "s")];
    let text = parts.iter().filter(|(n, _)| *n > 0).map(|(n, unit)| format!("{n} {unit}")).collect::<Vec<_>>().join(" ");
    if text.is_empty() { "0 s".to_owned() } else { text }
}

fn with_label(title: String, label: Option<&String>) -> String {
    label.map_or_else(|| title.clone(), |label| format!("{title}: {label}"))
}

fn alarm(rest: &str, here: &Here, now: Millis) -> Option<ClockParse> {
    if let Some(length) = rest.strip_prefix("in").filter(|l| l.starts_with(char::is_whitespace)) {
        let (seconds, rest) = read_duration(length.trim_start())?;
        let label = label_of(rest)?;
        let minutes = (seconds / 60.0 + 0.5).floor().max(1.0);
        if seconds <= 0.0 || minutes > f64::from(MAX_IN_MINUTES) {
            return None;
        }
        let minutes = minutes as u32;
        let rings = here.wall(now + i64::from(minutes) * 60_000);
        return Some(ClockParse {
            title: with_label(format!("Alarm in {}", length_text(minutes * 60)), label.as_ref()),
            detail: format!("Rings at {}", clock_text(rings.hour(), rings.minute(), here.locale.hour12)),
            set: ClockSet::Alarm { hour: None, minute: None, in_minutes: Some(minutes), label },
        });
    }
    let (hour, minute, rest) = read_time(rest)?;
    let label = label_of(rest)?;
    Some(ClockParse {
        title: with_label(format!("Alarm at {}", clock_text(hour as i8, minute as i8, here.locale.hour12)), label.as_ref()),
        detail: PHONE_CLOCK.to_owned(),
        set: ClockSet::Alarm { hour: Some(hour), minute: Some(minute), in_minutes: None, label },
    })
}

fn timer(seconds: f64, label: Option<String>) -> Option<ClockParse> {
    if !(1.0..=f64::from(MAX_SECONDS)).contains(&seconds) {
        return None;
    }
    let seconds = seconds as u32;
    Some(ClockParse {
        title: with_label(format!("Timer {}", length_text(seconds)), label.as_ref()),
        detail: PHONE_CLOCK.to_owned(),
        set: ClockSet::Timer { seconds, label },
    })
}

/// The alarm or timer `text` asks for, or None when it isn't one the phone can take.
pub fn parse_clock(text: &str, here: &Here, now: Millis) -> Option<ClockParse> {
    let said = text.split_whitespace().collect::<Vec<_>>().join(" ").to_lowercase();
    if said.chars().count() > 200 {
        return None;
    }
    if let Some(asked) = ALARM.captures(&said).or_else(|| WAKE.captures(&said)) {
        return alarm(&asked[1], here, now);
    }
    if let Some(asked) = TIMER.captures(&said) {
        let (seconds, rest) = read_duration(&asked[1])?;
        return timer(seconds, label_of(rest)?);
    }
    let asked = TIMER_AFTER.captures(&said)?;
    let (seconds, rest) = read_duration(&asked[1])?;
    let label = label_of(asked.get(2).map_or("", |m| m.as_str()))?;
    if rest.trim().is_empty() { timer(seconds, label) } else { None }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::here::Locale;
    use crate::testing::{NOW, utc};

    /// 8:00 PM, so "alarm in" rows have a fixed ring time.
    const EVENING: Millis = NOW + 8 * 3_600_000;

    fn parse(text: &str) -> Option<ClockParse> {
        parse_clock(text, &utc(), EVENING)
    }

    #[test]
    fn alarms_at_a_time() {
        for (text, hour, minute, label) in [
            ("alarm 7am", 7, 0, None),
            ("alarm 7 am", 7, 0, None),
            ("Alarm 6:45", 6, 45, None),
            ("alarm 7.30pm", 19, 30, None),
            ("alarm at 18:15", 18, 15, None),
            ("set an alarm for 6am", 6, 0, None),
            ("wake me at 7", 7, 0, None),
            ("wake me up at 5:30 a.m.", 5, 30, None),
            ("alarm 0730", 7, 30, None),
            ("alarm noon", 12, 0, None),
            ("alarm 12am", 0, 0, None),
            ("alarm 12pm", 12, 0, None),
            ("alarm 7am for gym", 7, 0, Some("gym")),
            ("alarm 7 for gym", 7, 0, Some("gym")),
            // While "for" is still being typed the row stays as it was.
            ("alarm 7am fo", 7, 0, None),
        ] {
            let set = ClockSet::Alarm { hour: Some(hour), minute: Some(minute), in_minutes: None, label: label.map(str::to_owned) };
            assert_eq!(parse(text).map(|p| p.set), Some(set), "{text}");
        }
        for text in ["alarm", "alarm 25", "alarm 7:75", "alarm 13pm", "alarm 7am gym", "alarm sometime", "alarms", "alarm 0am"] {
            assert_eq!(parse(text), None, "{text}");
        }
    }

    #[test]
    fn the_row_says_the_time_on_this_computers_clock() {
        let day = Here { locale: Locale::parse("en-GB"), ..utc() };
        let title = |text, here: &Here| parse_clock(text, here, EVENING).unwrap().title;
        assert_eq!(title("alarm 7am for gym", &utc()), "Alarm at 7:00 AM: gym");
        assert_eq!(title("alarm 6:45", &day), "Alarm at 06:45");
        assert_eq!(title("alarm 7pm", &day), "Alarm at 19:00");
    }

    #[test]
    fn alarms_in_some_minutes() {
        for (text, minutes, label) in [
            ("alarm in 45 min", 45, None),
            ("wake me in 1h30", 90, None),
            ("alarm in an hour for tea", 60, Some("tea")),
            ("alarm in 90 s", 2, None),
        ] {
            let set = ClockSet::Alarm { hour: None, minute: None, in_minutes: Some(minutes), label: label.map(str::to_owned) };
            assert_eq!(parse(text).map(|p| p.set), Some(set), "{text}");
        }
        let row = parse("alarm in 45 min").unwrap();
        assert_eq!((row.title.as_str(), row.detail.as_str()), ("Alarm in 45 min", "Rings at 8:45 PM"));
        assert_eq!(parse("alarm in 25 h"), None);
    }

    #[test]
    fn timers() {
        for (text, seconds, label) in [
            ("timer 10 min", 600, None),
            ("timer 10", 600, None),
            ("timer 1h30", 5400, None),
            ("timer 1h 30m", 5400, None),
            ("timer 1 hour and 30 minutes", 5400, None),
            ("timer for 90s", 90, None),
            ("timer 2m30", 150, None),
            ("timer 1.5 h", 5400, None),
            ("start a timer for half an hour", 1800, None),
            ("10 min timer", 600, None),
            ("timer 10 min for pasta", 600, Some("pasta")),
            ("timer for 10 min for pasta", 600, Some("pasta")),
            ("timer 10 for eggs", 600, Some("eggs")),
            ("10 min timer for tea", 600, Some("tea")),
        ] {
            assert_eq!(parse(text).map(|p| p.set), Some(ClockSet::Timer { seconds, label: label.map(str::to_owned) }), "{text}");
        }
        assert_eq!(parse("timer 1h30 for pasta").unwrap().title, "Timer 1 h 30 min: pasta");
        for text in ["timer", "timer 0", "timer 25 h", "timer 10x", "timer 30 min 1 h", "kitchen timer", "timer soon"] {
            assert_eq!(parse(text), None, "{text}");
        }
    }

    #[test]
    fn words() {
        assert_eq!((clock_text(0, 5, true), clock_text(13, 0, false)), ("12:05 AM".to_owned(), "13:00".to_owned()));
        assert_eq!(length_text(3725), "1 h 2 min 5 s");
    }
}
