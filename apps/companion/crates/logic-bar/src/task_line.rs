//! Task days and typed task lines, as the phone's TaskDay, TaskWhen and TaskLineParser read them, so
//! a line typed here lands on the same day it would there.

use std::cmp::Reverse;
use std::ops::Range;
use std::sync::LazyLock;

use calm_types::Millis;
use jiff::civil::Date;
use regex::{Captures, Regex};

use crate::here::{Here, add_days, clock_hour, days_between, month_name, weekday_long, weekday_name};

/// Task days turn at 04:00, like the phone's, so a late night still counts as today.
const ROLLOVER_MS: i64 = 4 * 3_600_000;

/// The task day a moment falls on.
pub fn task_day(here: &Here, at: Millis) -> Date {
    here.wall(at - ROLLOVER_MS).date()
}

/// Today's task day, "YYYY-MM-DD".
pub fn today(here: &Here, now: Millis) -> String {
    task_day(here, now).to_string()
}

/// "Today", "Tomorrow" or "Sun 8 Nov", as the phone words it; the date itself when it isn't one.
pub fn day_words(date: &str, here: &Here, now: Millis) -> String {
    let Ok(day) = date.parse::<Date>() else { return date.to_owned() };
    let today = task_day(here, now);
    match days_between(today, day) {
        0 => "Today".to_owned(),
        1 => "Tomorrow".to_owned(),
        _ => {
            let year = if day.year() == today.year() { String::new() } else { format!(" {}", day.year()) };
            format!("{} {} {}{year}", weekday_name(day.weekday()), day.day(), month_name(day))
        }
    }
}

/// "9 pm", "10:30 am", or "21:00" on a 24-hour clock.
pub fn time_words(time: &str, here: &Here) -> String {
    let parts = time.split_once(':').and_then(|(h, m)| Some((h.parse::<i8>().ok()?, m)));
    let Some((hour, minute)) = parts.filter(|_| here.locale.hour12) else { return time.to_owned() };
    let half = if hour < 12 { "am" } else { "pm" };
    let hour = clock_hour(hour);
    if minute == "00" { format!("{hour} {half}") } else { format!("{hour}:{minute} {half}") }
}

/// "tomorrow, 9 pm" or "Sun 8 Nov", for toasts.
pub fn where_words(date: &str, time: Option<&str>, here: &Here, now: Millis) -> String {
    let day = day_words(date, here, now);
    let near = date.parse::<Date>().is_ok_and(|d| days_between(task_day(here, now), d) <= 1);
    let day = if near { day.to_lowercase() } else { day };
    time.map_or_else(|| day.clone(), |time| format!("{day}, {}", time_words(time, here)))
}

/// "Wednesday, 5 Nov", the line over today's tasks.
pub fn heading(date: &str) -> String {
    date.parse::<Date>().map_or_else(|_| date.to_owned(), |d| format!("{}, {} {}", weekday_long(d.weekday()), d.day(), month_name(d)))
}

/// A typed task with any day or time phrase taken out.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct TaskLine {
    pub text: String,
    /// The task day, "YYYY-MM-DD".
    pub date: Option<String>,
    /// "HH:mm".
    pub time: Option<String>,
}

type Span = Range<usize>;

#[derive(Clone, Copy, Debug)]
struct Clock {
    hour: i8,
    minute: i8,
}

/// Reads "tomorrow 9pm", "in 3 days", "next friday", "8th november" and the like out of a typed
/// task, with fixed rules and no AI. The first day phrase and the first time phrase win; anything
/// else stays in the text.
pub fn parse_task_line(raw: &str, here: &Here, now: Millis) -> TaskLine {
    let plain = TaskLine { text: raw.trim().to_owned(), ..TaskLine::default() };
    // Every phrase is plain ASCII, and lowering only that keeps each index pointing into `raw`.
    let lower = raw.to_ascii_lowercase();
    let today = task_day(here, now);
    let day = find_day(&lower, today, here.locale.numeric_day_first());
    let time = find_time(&lower, day.as_ref().map(|d| &d.span));
    let part = day.as_ref().filter(|_| time.is_none()).and_then(|d| part_after(&lower, d.span.end));

    let mut clock = time.as_ref().map(|t| t.clock).or(part.as_ref().map(|p| p.1));
    let date = match (&day, &time) {
        (Some(day), time) => {
            // A bare hour on a named day: 1 to 6 is afternoon, 7 to 11 morning.
            if time.as_ref().is_some_and(|t| t.ambiguous)
                && let Some(clock) = &mut clock
                && (1..=6).contains(&clock.hour)
            {
                clock.hour += 12;
            }
            day.date
        }
        (None, Some(time)) => {
            let (date, next) = next_occurrence(time, here, now);
            clock = Some(next);
            date
        }
        (None, None) => return plain,
    };
    let mut spans: Vec<Span> = day.map(|d| d.span).into_iter().chain(time.map(|t| t.span)).chain(part.map(|p| p.0)).collect();
    spans.sort_by_key(|s| s.start);
    let text = strip(raw, &spans);
    // "tomorrow" on its own is a task about tomorrow, not an empty task.
    if text.is_empty() {
        return plain;
    }
    TaskLine { text, date: Some(date.to_string()), time: clock.map(|c| format!("{:02}:{:02}", c.hour, c.minute)) }
}

macro_rules! patterns {
    ($($name:ident = $($part:expr),+;)*) => {
        $(static $name: LazyLock<Regex> = LazyLock::new(|| Regex::new(&[$($part),+].concat()).expect("a pattern written here"));)*
    };
}

/// A word's edge as the phone counts words: by ASCII letters.
const B: &str = r"(?-u:\b)";
const ON: &str = "(?:(?:on|by) )?";
const AT: &str = "(?:(?:at|by|@) ?)?";
const WEEKDAY_WORD: &str = "(monday|tuesday|wednesday|thursday|friday|saturday|sunday|tues|thurs|thur|mon|tue|wed|thu|fri|sat|sun)";
const MONTH_WORD: &str = "(january|february|march|april|june|july|august|september|october|november|december|\
                          jan|feb|mar|apr|may|jun|jul|aug|sept|sep|oct|nov|dec)";

patterns! {
    DAY_AFTER = B, ON, "(?:the )?day after (?:tomorrow|tmrw|tmr)", B;
    TODAY = B, "(?:today|tonight)", B;
    TOMORROW = B, ON, "(?:tomorrow|tmrw|tmr|tmw)", B;
    IN_N = B, "in ([0-9]{1,3}|an?|one|two|three|four|five|six|seven|eight|nine|ten) (days?|weeks?)", B;
    NEXT_WEEK = B, "next week", B;
    WEEKEND = B, "(?:this |on the |at the )?weekend", B;
    NEXT_WEEKDAY = B, ON, "next ", WEEKDAY_WORD, B;
    WEEKDAY = B, "((?:on|this|by) )?", WEEKDAY_WORD, B;
    DAY_MONTH = B, ON, "(?:the )?([0-9]{1,2})(?:st|nd|rd|th)? (?:of )?", MONTH_WORD, B;
    MONTH_DAY = B, ON, MONTH_WORD, " ([0-9]{1,2})(?:st|nd|rd|th)?", B;
    NUMERIC = B, ON, "([0-9]{1,2})/([0-9]{1,2})(?:/([0-9]{4}|[0-9]{2}))?", B;
    YEAR = "^,? ([0-9]{4}|[0-9]{2})";
    // An hour after a date is no year: "8 nov 10:30", "8 nov 10 pm".
    NOT_YEAR = r"^(?:[:.0-9]| ?[ap]\.?m", B, ")";
    MERIDIEM = AT, r"([0-9]{1,2})(?:[:.]([0-9]{2}))? ?([ap])\.?m", B, r"\.?";
    COLON = AT, "([0-9]{1,2}):([0-9]{2})", B;
    THEN_HALF = r"^ ?[ap]\.?m", B;
    AT_HOUR = "(?:", B, "at|@) ?([0-9]{1,2})", B;
    // "at 5.30", "at 5 days": not an hour on its own.
    NOT_HOUR = r"^(?:[:/.][0-9]| ?(?:[ap]\.?m", B, "|days?|weeks?|%))";
    NOON = B, "(?:at )?(?:noon|midday)", B;
    PART = B, "(?:in the|this) (morning|afternoon|evening)", B;
    PART_AFTER_DAY = r"^\s+((?:in the )?(morning|afternoon|evening))", B;
    // Commas or a lone "on", "at" or "by" left just before a removed phrase.
    BEFORE_SPAN = r"(?i)(?:\s+(?:on|at|by))?[\s,;:\-]*$";
}

fn whole(found: &Captures<'_>) -> Span {
    found.get_match().range()
}

fn group<'t>(found: &Captures<'t>, at: usize) -> &'t str {
    found.get(at).map_or("", |m| m.as_str())
}

/// Every match that `keep` takes, looking again from the next letter after one it doesn't.
fn matches<'t>(pattern: &Regex, text: &'t str, keep: impl Fn(&Span) -> bool) -> Vec<Captures<'t>> {
    let mut out = Vec::new();
    let mut from = 0;
    while let Some(found) = pattern.captures_at(text, from) {
        let span = whole(&found);
        if keep(&span) {
            from = span.end;
            out.push(found);
        } else {
            from = span.start + text[span.start..].chars().next().map_or(1, char::len_utf8);
        }
    }
    out
}

// ---- Days

struct DayMatch {
    span: Span,
    date: Date,
}

fn find_day(lower: &str, today: Date, day_first: bool) -> Option<DayMatch> {
    let mut found = Vec::new();
    let mut add = |span: Span, date: Option<Date>| found.extend(date.map(|date| DayMatch { span, date }));
    let ahead = |days: i64| Some(add_days(today, days));
    let weekday = i64::from(today.weekday().to_monday_one_offset());
    // "today's" is a word of its own.
    let no_quote = |span: &Span| !lower[span.end..].starts_with(['\'', '’']);

    for m in DAY_AFTER.find_iter(lower) {
        add(m.range(), ahead(2));
    }
    for m in matches(&TODAY, lower, no_quote) {
        add(whole(&m), ahead(0));
    }
    for m in matches(&TOMORROW, lower, no_quote) {
        add(whole(&m), ahead(1));
    }
    for m in IN_N.captures_iter(lower) {
        let each = if group(&m, 2).starts_with("week") { 7 } else { 1 };
        add(whole(&m), ahead(count(group(&m, 1)) * each));
    }
    for m in NEXT_WEEK.find_iter(lower) {
        add(m.range(), ahead(8 - weekday));
    }
    for m in WEEKEND.find_iter(lower) {
        add(m.range(), ahead((6 - weekday).max(0)));
    }
    for m in NEXT_WEEKDAY.captures_iter(lower) {
        add(whole(&m), weekday_index(group(&m, 1)).and_then(|target| ahead(8 - weekday + target - 1)));
    }
    for m in WEEKDAY.captures_iter(lower) {
        let (span, word) = (whole(&m), group(&m, 2));
        // Short forms ("sat", "sun", "wed") are ordinary words too, so they only count after
        // "on", "this" or "by", or at the end of the line.
        if word.ends_with("day") || m.get(1).is_some() || lower[span.end..].trim().is_empty() {
            let days = weekday_index(word).map(|target| (target - weekday).rem_euclid(7));
            add(span, days.and_then(|days| ahead(if days == 0 { 7 } else { days })));
        }
    }
    for (pattern, day, month) in [(&DAY_MONTH, 1, 2), (&MONTH_DAY, 2, 1)] {
        for m in pattern.captures_iter(lower) {
            let mut span = whole(&m);
            let year = year_after(lower, &mut span);
            add(span, calendar_date(group(&m, day), month_index(group(&m, month)), year, today));
        }
    }
    for m in NUMERIC.captures_iter(lower) {
        let (day, month) = if day_first { (1, 2) } else { (2, 1) };
        add(whole(&m), calendar_date(group(&m, day), group(&m, month).parse().ok(), group(&m, 3), today));
    }
    // Earliest phrase wins; at the same spot the longer reading does ("day after tomorrow" over
    // "tomorrow", "next friday" over "friday").
    found.into_iter().min_by_key(|m| (m.span.start, Reverse(m.span.end)))
}

/// The year right after a date, which then belongs to the phrase; "" for none.
fn year_after<'t>(lower: &'t str, span: &mut Span) -> &'t str {
    let rest = &lower[span.end..];
    match YEAR.captures(rest) {
        Some(m) if !NOT_YEAR.is_match(&rest[whole(&m).end..]) => {
            span.end += whole(&m).end;
            group(&m, 1)
        }
        _ => "",
    }
}

/// Without a year, a date already past means next year; with one, a past date isn't a day at all.
fn calendar_date(day: &str, month: Option<i8>, year: &str, today: Date) -> Option<Date> {
    let (day, month) = (day.parse().ok()?, month?);
    let typed: Option<i16> = year.parse().ok().map(|y| if year.len() == 2 { 2000 + y } else { y });
    let date = Date::new(typed.unwrap_or(today.year()), month, day).ok()?;
    if date >= today {
        return Some(date);
    }
    if typed.is_some() { None } else { Date::new(today.year() + 1, month, day).ok() }
}

// ---- Times

struct TimeMatch {
    span: Span,
    clock: Clock,
    /// It doesn't say which half of the day.
    ambiguous: bool,
}

fn find_time(lower: &str, day: Option<&Span>) -> Option<TimeMatch> {
    let mut found = Vec::new();
    let mut add = |span: Span, hour: i8, minute: i8, ambiguous: bool| {
        let apart = day.is_none_or(|day| span.end <= day.start || day.end <= span.start);
        if apart && (0..24).contains(&hour) && (0..60).contains(&minute) {
            found.push(TimeMatch { span, clock: Clock { hour, minute }, ambiguous });
        }
    };
    let number = |text: &str| text.parse::<i8>().unwrap_or(0);
    // Not in the middle of a word, a date or a longer time.
    let starts_clean = |span: &Span| !lower[..span.start].ends_with(|c: char| c.is_ascii_alphanumeric() || matches!(c, '_' | ':' | '/'));
    for m in matches(&MERIDIEM, lower, starts_clean) {
        let hour = number(group(&m, 1));
        if (1..=12).contains(&hour) {
            add(whole(&m), hour % 12 + if group(&m, 3) == "p" { 12 } else { 0 }, number(group(&m, 2)), false);
        }
    }
    for m in matches(&COLON, lower, |span| starts_clean(span) && !THEN_HALF.is_match(&lower[span.end..])) {
        let text = group(&m, 1);
        let hour = number(text);
        // "21:00" and "09:00" say which half of the day; "9:30" doesn't.
        add(whole(&m), hour, number(group(&m, 2)), (1..=12).contains(&hour) && !text.starts_with('0'));
    }
    for m in matches(&AT_HOUR, lower, |span| !NOT_HOUR.is_match(&lower[span.end..])) {
        add(whole(&m), number(group(&m, 1)), 0, true);
    }
    for m in NOON.find_iter(lower) {
        add(m.range(), 12, 0, false);
    }
    for m in PART.captures_iter(lower) {
        add(whole(&m), part_hour(group(&m, 1)), 0, false);
    }
    found.into_iter().min_by_key(|m| (m.span.start, Reverse(m.span.end)))
}

/// "tomorrow morning": a part of the day right after the day phrase.
fn part_after(lower: &str, from: usize) -> Option<(Span, Clock)> {
    let m = PART_AFTER_DAY.captures(&lower[from..])?;
    let words = m.get(1)?.range();
    Some((from + words.start..from + words.end, Clock { hour: part_hour(group(&m, 2)), minute: 0 }))
}

/// The task day for a time typed with no day: today if it's still ahead, otherwise tomorrow. An hour
/// with no am or pm is whichever of its two readings comes next ("at 9" after 9 am is 9 pm).
fn next_occurrence(time: &TimeMatch, here: &Here, now: Millis) -> (Date, Clock) {
    let Clock { hour, minute } = time.clock;
    let later = (time.ambiguous && hour < 12).then_some(hour + 12);
    let day = here.wall(now).date();
    for date in [day, add_days(day, 1)] {
        for hour in std::iter::once(hour).chain(later) {
            let at = here.moment(date.at(hour, minute, 0, 0));
            if at > now {
                return (task_day(here, at), Clock { hour, minute });
            }
        }
    }
    (add_days(task_day(here, now), 1), time.clock)
}

// ---- Text

/// The line without the matched phrases or the little words left dangling.
fn strip(raw: &str, spans: &[Span]) -> String {
    let dangling = |c: char| c.is_whitespace() || matches!(c, ',' | ';' | ':' | '-');
    let mut chunks = Vec::new();
    let mut at = 0;
    for span in spans {
        if span.start > at {
            let chunk = BEFORE_SPAN.replace(&raw[at..span.start], "").into_owned();
            chunks.push(if at > 0 { chunk.trim_start_matches(dangling).to_owned() } else { chunk });
        }
        at = at.max(span.end);
    }
    chunks.push(raw[at..].trim_start_matches(dangling).to_owned());
    chunks.join(" ").split_whitespace().collect::<Vec<_>>().join(" ")
}

// ---- Words

fn count(word: &str) -> i64 {
    let words = ["a", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten"];
    word.parse().unwrap_or_else(|_| words.iter().position(|w| *w == word).unwrap_or(1).max(1) as i64)
}

/// Monday is 1.
fn weekday_index(word: &str) -> Option<i64> {
    ["mon", "tue", "wed", "thu", "fri", "sat", "sun"].iter().position(|p| word.starts_with(p)).map(|i| i as i64 + 1)
}

fn month_index(word: &str) -> Option<i8> {
    let months = ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"];
    months.iter().position(|p| word.starts_with(p)).map(|i| i as i8 + 1)
}

fn part_hour(word: &str) -> i8 {
    match word {
        "morning" => 9,
        "afternoon" => 14,
        _ => 18,
    }
}

#[cfg(test)]
mod tests {
    use jiff::civil::date;

    use super::*;
    use crate::here::Locale;
    use crate::testing::utc;

    fn day_first() -> Here {
        Here { locale: Locale::parse("en-GB"), ..utc() }
    }

    /// Today is Thu 5 Nov 2026.
    fn at(hour: i8) -> Millis {
        utc().moment(date(2026, 11, 5).at(hour, 0, 0, 0))
    }

    /// The phone's TaskLineParserTest table, so a line typed here lands where it would on the phone.
    #[test]
    fn lines_land_where_they_would_on_the_phone() {
        let two = 14;
        for (line, hour, text, date, time) in [
            ("Call mom tomorrow 9pm", two, "Call mom", "2026-11-06", "21:00"),
            ("Call mom tmrw", two, "Call mom", "2026-11-06", ""),
            ("Pay rent today", two, "Pay rent", "2026-11-05", ""),
            ("Pack day after tomorrow", two, "Pack", "2026-11-07", ""),
            ("Renew passport in 3 days", two, "Renew passport", "2026-11-08", ""),
            ("Book flights in 2 weeks", two, "Book flights", "2026-11-19", ""),
            ("Clean garage this weekend", two, "Clean garage", "2026-11-07", ""),
            ("Plan sprint next week", two, "Plan sprint", "2026-11-09", ""),
            // Weekdays are the coming one, never today.
            ("Send report friday", two, "Send report", "2026-11-06", ""),
            ("Send report on fri", two, "Send report", "2026-11-06", ""),
            ("Standup thursday", two, "Standup", "2026-11-12", ""),
            ("Dinner next friday", two, "Dinner", "2026-11-13", ""),
            ("Laundry sat", two, "Laundry", "2026-11-07", ""),
            ("Laundry on sun", two, "Laundry", "2026-11-08", ""),
            ("Dentist 8 nov", two, "Dentist", "2026-11-08", ""),
            ("Dentist nov 8", two, "Dentist", "2026-11-08", ""),
            ("Dentist 8th november", two, "Dentist", "2026-11-08", ""),
            ("Dentist 8 november 26", two, "Dentist", "2026-11-08", ""),
            ("Dentist 8/11", two, "Dentist", "2026-11-08", ""),
            ("Dentist 8th november 10:30", two, "Dentist", "2026-11-08", "10:30"),
            ("Dentist 8 nov 10 pm", two, "Dentist", "2026-11-08", "22:00"),
            ("Dentist on 8 nov at 4pm", two, "Dentist", "2026-11-08", "16:00"),
            ("Taxes 1 mar", two, "Taxes", "2027-03-01", ""),
            // A time alone is today when ahead, otherwise tomorrow.
            ("Gym 7pm", two, "Gym", "2026-11-05", "19:00"),
            ("Gym 9am", two, "Gym", "2026-11-06", "09:00"),
            ("Lunch at noon", two, "Lunch", "2026-11-06", "12:00"),
            ("Report 21:00", two, "Report", "2026-11-05", "21:00"),
            ("Gym at 7", two, "Gym", "2026-11-05", "19:00"),
            ("Gym at 7", 21, "Gym", "2026-11-06", "07:00"),
            ("Call at 9:30", two, "Call", "2026-11-05", "21:30"),
            ("Call tomorrow at 3", two, "Call", "2026-11-06", "15:00"),
            ("Run tomorrow morning", two, "Run", "2026-11-06", "09:00"),
            ("Call dad this evening", two, "Call dad", "2026-11-05", "18:00"),
            ("Çay İç tomorrow", two, "Çay İç", "2026-11-06", ""),
        ] {
            let want = TaskLine { text: text.into(), date: Some(date.into()), time: Some(time.to_owned()).filter(|t| !t.is_empty()) };
            assert_eq!(parse_task_line(line, &day_first(), at(hour)), want, "{line}");
        }
        assert_eq!(parse_task_line("Dentist 12/8", &utc(), at(two)).date.as_deref(), Some("2026-12-08"));
    }

    #[test]
    fn words_that_only_look_like_days_stay_put() {
        for line in [
            "Finish today's notes",
            "Log in to the bank",
            "Buy 2 apples",
            "Morning pages",
            "Meet at 5th avenue",
            "tomorrow",
            "Sat down with Aman",
            "Taxes 1 mar 2025",
            "",
        ] {
            assert_eq!(parse_task_line(line, &day_first(), at(14)), TaskLine { text: line.into(), ..TaskLine::default() }, "{line}");
        }
    }

    #[test]
    fn relative_days_count_from_the_task_day_after_midnight() {
        // 01:00 Fri is still Thursday's task day, so tomorrow is Friday.
        let late = at(1) + 86_400_000;
        assert_eq!(parse_task_line("Call mom tomorrow", &utc(), late).date.as_deref(), Some("2026-11-06"));
        assert_eq!(today(&utc(), late), "2026-11-05");
    }

    #[test]
    fn days_and_times_read_like_the_phone() {
        let now = at(14);
        assert_eq!(day_words("2026-11-06", &utc(), now), "Tomorrow");
        assert_eq!(day_words("2027-11-07", &utc(), now), "Sun 7 Nov 2027");
        assert_eq!((time_words("21:00", &utc()), time_words("10:30", &utc())), ("9 pm".into(), "10:30 am".into()));
        assert_eq!(time_words("21:00", &day_first()), "21:00");
        assert_eq!(where_words("2026-11-06", Some("21:00"), &utc(), now), "tomorrow, 9 pm");
        assert_eq!(where_words("2026-11-08", None, &utc(), now), "Sun 8 Nov");
        assert_eq!(heading("2026-11-05"), "Thursday, 5 Nov");
    }
}
