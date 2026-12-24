//! Dates, times and numbers as this computer writes them.
//!
//! [`local`] is the system's own zone and locale: `time::local().hour_minute(ms)`. Tests hold a
//! [`fix`] guard, so every rule in any crate reads the same zone and locale on every machine.
//!
//! The words are English, as all of CalmOS is; the region decides the clock, the order and the
//! grouping, matching what Chromium's Intl gave the Electron app for every `en-*` locale.

use std::cell::RefCell;
use std::marker::PhantomData;
use std::sync::OnceLock;
use std::time::{SystemTime, UNIX_EPOCH};

use calm_types::Millis;
use jiff::civil::Date;
use jiff::tz::TimeZone;
use jiff::{Timestamp, ZonedDateTime};

use crate::locale::{safe_locale, system_locale};

const DAY_MS: Millis = 24 * 60 * 60_000;
const MONTHS: [&str; 12] =
    ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];
const WEEKDAYS: [&str; 7] = ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"];

#[derive(Clone, Copy, Debug, PartialEq)]
enum Hours {
    H24,
    /// With the words for before and after noon.
    H12(&'static str, &'static str),
}

const UPPER: Hours = Hours::H12("AM", "PM");
const LOWER: Hours = Hours::H12("am", "pm");

#[derive(Clone, Copy, Debug, PartialEq)]
enum Months {
    /// "Sep"
    Three,
    /// "Sept"
    Sept,
    /// "Sept", "June", "July"
    Australian,
}

#[derive(Clone, Copy, Debug, PartialEq)]
enum DayPad {
    None,
    /// "02 Sept", but "Wed, 2 Sept".
    WithoutWeekday,
    Always,
}

/// How one region writes dates, times and numbers in English.
#[derive(Clone, Copy, Debug, PartialEq)]
struct Style {
    hours: Hours,
    /// Between hours and minutes.
    colon: char,
    month_first: bool,
    /// All in numbers, "9/2" or "2/9". Only South Africa differs from `month_first`.
    numbers_month_first: bool,
    months: Months,
    pad: DayPad,
    /// "Wed, 2 Sept" or "Wed 2 Sept".
    short_weekday_comma: bool,
    long_weekday_comma: bool,
    /// "02 Sept, 2026"
    year_comma: bool,
    group: char,
    /// 12,34,567
    lakh: bool,
}

const US: Style = Style {
    hours: UPPER,
    colon: ':',
    month_first: true,
    numbers_month_first: true,
    months: Months::Three,
    pad: DayPad::None,
    short_weekday_comma: true,
    long_weekday_comma: true,
    year_comma: true,
    group: ',',
    lakh: false,
};

/// "2 Sept", 24 hours: most of the world's English.
const WORLD: Style =
    Style { hours: Hours::H24, month_first: false, numbers_month_first: false, months: Months::Sept, year_comma: false, ..US };

fn english(region: &str) -> Style {
    const NBSP: char = '\u{a0}';
    let day_first_12 = Style { hours: LOWER, ..WORLD };
    match region {
        "AE" => Style { hours: UPPER, months: Months::Three, ..WORLD },
        "AU" => Style { months: Months::Australian, long_weekday_comma: false, ..day_first_12 },
        "BI" | "JP" => Style { hours: Hours::H24, ..US },
        "BW" | "BZ" => Style { pad: DayPad::Always, ..WORLD },
        "CA" => Style { hours: Hours::H12("a.m.", "p.m."), ..US },
        "CH" => Style { group: '\'', ..WORLD },
        "DK" | "ID" => Style { colon: '.', group: '.', ..WORLD },
        "FI" => Style { colon: '.', group: NBSP, ..WORLD },
        "FR" | "FX" | "GE" => Style { group: '\u{202f}', ..WORLD },
        "GB" => Style { short_weekday_comma: false, long_weekday_comma: false, ..WORLD },
        "IN" => Style { lakh: true, ..day_first_12 },
        "MT" => Style { pad: DayPad::WithoutWeekday, ..WORLD },
        "ZA" => Style { pad: DayPad::Always, numbers_month_first: true, group: NBSP, ..WORLD },
        "ZW" => Style { pad: DayPad::Always, year_comma: true, ..WORLD },
        "AT" | "BE" | "DE" | "ES" | "IT" | "NL" | "PL" | "RO" | "SI" => Style { group: '.', ..WORLD },
        "CZ" | "EE" | "HU" | "LT" | "LV" | "NO" | "PT" | "SE" | "SK" | "UA" => Style { group: NBSP, ..WORLD },
        "001" | "AG" | "BB" | "BM" | "BS" | "CY" | "DM" | "ER" | "FJ" | "FM" | "GD" | "GH" | "GM" | "GY" | "HK" | "JM" | "KI" | "KN"
        | "KY" | "LC" | "LR" | "LS" | "MO" | "MW" | "MY" | "NA" | "NZ" | "PG" | "PK" | "PW" | "SB" | "SD" | "SG" | "SL" | "SS" | "SZ"
        | "TC" | "TO" | "TT" | "VC" | "VG" | "VU" | "WS" | "ZM" => day_first_12,
        "150" | "AI" | "CC" | "CK" | "CM" | "CX" | "DG" | "FK" | "GG" | "GI" | "GS" | "IE" | "IL" | "IM" | "IO" | "JE" | "KE" | "MG"
        | "MS" | "MU" | "MV" | "NF" | "NG" | "NR" | "NU" | "PN" | "RW" | "SC" | "SH" | "SX" | "TK" | "TV" | "TZ" | "UG" => WORLD,
        _ => US,
    }
}

/// Regions whose own languages use a 12-hour clock (CLDR).
const TWELVE_HOUR_REGIONS: &[&str] = &[
    "AE", "AR", "BD", "BH", "BN", "BO", "CL", "CO", "CR", "CU", "CY", "DJ", "DO", "DZ", "EC", "EG", "EH", "ER", "ET", "GR", "GT", "HK",
    "HN", "IN", "IQ", "JO", "KP", "KR", "KW", "LB", "LY", "MO", "MR", "MX", "MY", "NA", "NI", "OM", "PA", "PE", "PH", "PK", "PR", "PS",
    "PY", "QA", "SA", "SD", "SG", "SO", "SS", "SV", "SY", "TD", "TN", "TW", "US", "UY", "VE", "VU", "YE",
];
/// The same for a language given without a region.
const TWELVE_HOUR_LANGUAGES: &[&str] =
    &["am", "ar", "bn", "el", "fil", "gu", "hi", "kn", "ko", "ml", "mr", "ms", "pa", "ps", "ta", "te", "ur"];

fn style_of(tag: &str) -> Style {
    let mut parts = tag.split('-');
    let language = parts.next().unwrap_or_default();
    let region = parts.take_while(|part| part.len() > 1).find(|part| matches!(part.len(), 2 | 3)).unwrap_or_default();
    if language == "en" {
        return english(region);
    }
    let twelve = if region.is_empty() { TWELVE_HOUR_LANGUAGES.contains(&language) } else { TWELVE_HOUR_REGIONS.contains(&region) };
    let own = english(region);
    let own = if own == US { WORLD } else { own };
    Style { hours: if twelve { LOWER } else { Hours::H24 }, ..own }
}

/// A zone and a region's way of writing. Cheap to clone; ask [`local`] for a fresh one each time, so a change of zone is followed.
#[derive(Clone, Debug)]
pub struct Local {
    zone: TimeZone,
    style: Style,
}

thread_local! {
    static FIXED: RefCell<Option<Local>> = const { RefCell::new(None) };
}

/// Puts back the zone and locale it replaced when dropped.
#[must_use]
pub struct Fixed(Option<Local>, PhantomData<*const ()>);

impl Drop for Fixed {
    fn drop(&mut self) {
        FIXED.set(self.0.take());
    }
}

/// For tests: this thread's [`local`] is `locale` in `zone` ("en-IN", "Asia/Kolkata") while the guard lives.
pub fn fix(locale: &str, zone: &str) -> Fixed {
    let zone = TimeZone::get(zone).unwrap_or(TimeZone::UTC);
    Fixed(FIXED.replace(Some(Local::new(locale, zone))), PhantomData)
}

/// This computer's zone and locale.
pub fn local() -> Local {
    static STYLE: OnceLock<Style> = OnceLock::new();
    FIXED.with_borrow(Option::clone).unwrap_or_else(|| Local {
        zone: TimeZone::system(),
        style: *STYLE.get_or_init(|| system_locale().map_or(US, |tag| style_of(&tag))),
    })
}

/// Unix time now.
pub fn now() -> Millis {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |since| since.as_millis() as Millis)
}

impl Local {
    /// Falls back to US English for a tag that is not one.
    pub fn new(locale: &str, zone: TimeZone) -> Self {
        Self { zone, style: safe_locale(locale).map_or(US, |tag| style_of(&tag)) }
    }

    /// Always on a 24-hour clock, for the choice macOS keeps apart from the locale.
    pub fn on_24_hours(mut self) -> Self {
        self.style.hours = Hours::H24;
        self
    }

    pub fn uses_24_hours(&self) -> bool {
        self.style.hours == Hours::H24
    }

    /// Whether 2/9 is the second of September.
    pub fn day_first(&self) -> bool {
        !self.style.numbers_month_first
    }

    pub fn zone(&self) -> &TimeZone {
        &self.zone
    }

    pub fn at(&self, ms: Millis) -> ZonedDateTime {
        Timestamp::from_millisecond(ms).unwrap_or(Timestamp::UNIX_EPOCH).to_zoned_datetime(self.zone.clone())
    }

    pub fn date(&self, ms: Millis) -> Date {
        self.at(ms).date()
    }

    /// The first moment of a day here.
    pub fn start_of(&self, date: Date) -> Millis {
        date.to_zoned_datetime(self.zone.clone()).map_or(0, |start| start.timestamp().as_millisecond())
    }

    /// Unix time of a local date and time.
    pub fn moment(&self, year: i16, month: i8, day: i8, hour: i8, minute: i8) -> Millis {
        jiff::civil::date(year, month, day)
            .at(hour, minute, 0, 0)
            .to_zoned_datetime(self.zone.clone())
            .map_or(0, |at| at.timestamp().as_millisecond())
    }

    /// How many midnights lie between `time` and `now`: 0 today, 1 yesterday, below 0 for days to come.
    pub fn days_ago(&self, time: Millis, now: Millis) -> i64 {
        // Rounded, as a day with a clock change is an hour short or long.
        let between = self.start_of(self.date(now)) - self.start_of(self.date(time));
        round_div(between, DAY_MS)
    }

    /// "9:05 PM", "21:05"
    pub fn hour_minute(&self, ms: Millis) -> String {
        let at = self.at(ms);
        let (hour, minute, colon) = (at.hour(), at.minute(), self.style.colon);
        match self.style.hours {
            Hours::H24 => format!("{hour}{colon}{minute:02}"),
            Hours::H12(am, pm) => {
                let half = if hour < 12 { am } else { pm };
                format!("{}{colon}{minute:02} {half}", if hour % 12 == 0 { 12 } else { hour % 12 })
            }
        }
    }

    /// "Mon"
    pub fn weekday_short(&self, ms: Millis) -> &'static str {
        &self.weekday(ms)[..3]
    }

    /// "Monday"
    pub fn weekday(&self, ms: Millis) -> &'static str {
        WEEKDAYS[self.date(ms).weekday().to_monday_zero_offset() as usize]
    }

    fn day_and(&self, date: Date, month: &str, pad: bool) -> String {
        let day = if pad { format!("{:02}", date.day()) } else { date.day().to_string() };
        if self.style.month_first { format!("{month} {day}") } else { format!("{day} {month}") }
    }

    fn month_short(&self, date: Date) -> &'static str {
        let month = MONTHS[date.month() as usize - 1];
        match (self.style.months, date.month()) {
            (Months::Sept | Months::Australian, 9) => &month[..4],
            (Months::Australian, 6 | 7) => month,
            _ => &month[..3],
        }
    }

    /// "Nov 11", "11 Nov"
    pub fn day_month(&self, ms: Millis) -> String {
        let date = self.date(ms);
        self.day_and(date, self.month_short(date), self.style.pad != DayPad::None)
    }

    /// "Nov 11, 2026", "11 Nov 2026"
    pub fn day_month_year(&self, ms: Millis) -> String {
        let comma = if self.style.year_comma { "," } else { "" };
        format!("{}{comma} {}", self.day_month(ms), self.date(ms).year())
    }

    /// "Nov 11, 9:05 PM", "11 Nov, 21:05"
    pub fn day_month_time(&self, ms: Millis) -> String {
        format!("{}, {}", self.day_month(ms), self.hour_minute(ms))
    }

    /// "Wed, Nov 11", "Wed 11 Nov"
    pub fn weekday_day_month(&self, ms: Millis) -> String {
        let date = self.date(ms);
        let comma = if self.style.short_weekday_comma { "," } else { "" };
        format!("{}{comma} {}", self.weekday_short(ms), self.day_and(date, self.month_short(date), self.style.pad == DayPad::Always))
    }

    /// "Wednesday, November 11", "Wednesday 11 November"
    pub fn weekday_day_month_long(&self, ms: Millis) -> String {
        let date = self.date(ms);
        let comma = if self.style.long_weekday_comma { "," } else { "" };
        let month = MONTHS[date.month() as usize - 1];
        format!("{}{comma} {}", self.weekday(ms), self.day_and(date, month, self.style.pad == DayPad::Always))
    }

    /// "November 11, 2026", "11 November 2026"
    pub fn long_date(&self, ms: Millis) -> String {
        let date = self.date(ms);
        let comma = if self.style.month_first { "," } else { "" };
        format!("{}{comma} {}", self.day_and(date, MONTHS[date.month() as usize - 1], false), date.year())
    }

    /// "November 2026"
    pub fn month_year(&self, ms: Millis) -> String {
        let date = self.date(ms);
        format!("{} {}", MONTHS[date.month() as usize - 1], date.year())
    }

    /// "1,234,567", "12,34,567"
    pub fn number(&self, n: i64) -> String {
        let digits = n.unsigned_abs().to_string();
        let mut out = String::from(if n < 0 { "-" } else { "" });
        for (i, digit) in digits.chars().enumerate() {
            let left = digits.len() - i;
            let breaks = if self.style.lakh && left > 3 { (left - 3).is_multiple_of(2) } else { left.is_multiple_of(3) };
            if i > 0 && breaks {
                out.push(self.style.group);
            }
            out.push(digit);
        }
        out
    }

    /// The time today, else the day.
    pub fn clock(&self, ms: Millis, now: Millis) -> String {
        if self.date(ms) == self.date(now) { self.hour_minute(ms) } else { self.day_month(ms) }
    }
}

/// The time today, else the day: "9:05 PM", "Nov 10".
pub fn clock(ms: Millis, now: Millis) -> String {
    local().clock(ms, now)
}

/// Division to the nearest whole, halves up, as `Math.round` does.
pub fn round_div(a: i64, by: i64) -> i64 {
    (a + by / 2).div_euclid(by)
}

/// "Just now", "5 min ago", "3 h ago", "Yesterday", "4 days ago"; "Never" for no time.
pub fn time_ago(time: Option<Millis>, now: Millis) -> String {
    let Some(time) = time.filter(|&time| time != 0) else { return "Never".into() };
    let minutes = round_div(now - time, 60_000);
    if minutes < 1 {
        return "Just now".into();
    }
    if minutes < 60 {
        return format!("{minutes} min ago");
    }
    let hours = round_div(minutes, 60);
    if hours < 24 {
        return format!("{hours} h ago");
    }
    match round_div(hours, 24) {
        1 => "Yesterday".into(),
        days => format!("{days} days ago"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// What Electron's Intl gives for 2 September 2026, 21:05, and 1234567.
    #[test]
    fn each_region_writes_as_intl_does() {
        let cases = [
            ("en-US", "9:05 PM", "Sep 2", "Sep 2, 2026", "Wed, Sep 2", "Wednesday, September 2", "Sep 2, 9:05 PM", "1,234,567"),
            ("en-CA", "9:05 p.m.", "Sep 2", "Sep 2, 2026", "Wed, Sep 2", "Wednesday, September 2", "Sep 2, 9:05 p.m.", "1,234,567"),
            ("en-GB", "21:05", "2 Sept", "2 Sept 2026", "Wed 2 Sept", "Wednesday 2 September", "2 Sept, 21:05", "1,234,567"),
            ("en-IN", "9:05 pm", "2 Sept", "2 Sept 2026", "Wed, 2 Sept", "Wednesday, 2 September", "2 Sept, 9:05 pm", "12,34,567"),
            ("en-AU", "9:05 pm", "2 Sept", "2 Sept 2026", "Wed, 2 Sept", "Wednesday 2 September", "2 Sept, 9:05 pm", "1,234,567"),
            ("en-DK", "21.05", "2 Sept", "2 Sept 2026", "Wed, 2 Sept", "Wednesday, 2 September", "2 Sept, 21.05", "1.234.567"),
            ("en-ZW", "21:05", "02 Sept", "02 Sept, 2026", "Wed, 02 Sept", "Wednesday, 02 September", "02 Sept, 21:05", "1,234,567"),
        ];
        for (tag, time, day, year, weekday, long, both, number) in cases {
            let at = Local::new(tag, TimeZone::UTC);
            let ms = at.moment(2026, 9, 2, 21, 5);
            assert_eq!(
                [
                    at.hour_minute(ms),
                    at.day_month(ms),
                    at.day_month_year(ms),
                    at.weekday_day_month(ms),
                    at.weekday_day_month_long(ms),
                    at.day_month_time(ms),
                    at.number(1_234_567)
                ],
                [time, day, year, weekday, long, both, number],
                "{tag}"
            );
        }
    }

    #[test]
    fn a_system_locale_that_is_not_a_tag_still_gives_a_time() {
        let at = |tag| Local::new(tag, TimeZone::UTC);
        let ms = at("en").moment(2026, 12, 13, 16, 15);
        assert_eq!(at("en-US@rg=inzzzz").hour_minute(ms), "4:15 PM");
        assert_eq!(at("en-US@rg=inzzzz").on_24_hours().hour_minute(ms), "16:15");
        assert_eq!(at("!!not a locale!!").on_24_hours().hour_minute(ms), "16:15");
        assert_eq!(at("de_DE.UTF-8").hour_minute(ms), "16:15");
        assert_eq!(at("hi-IN").hour_minute(ms), "4:15 pm");
    }

    #[test]
    fn a_date_in_full_never_pads_its_day() {
        for (tag, want) in [("en-US", "September 2, 2026"), ("en-GB", "2 September 2026"), ("en-ZW", "2 September 2026")] {
            let at = Local::new(tag, TimeZone::UTC);
            assert_eq!(at.long_date(at.moment(2026, 9, 2, 21, 5)), want);
        }
    }

    #[test]
    fn midnight_and_noon() {
        let us = Local::new("en-US", TimeZone::UTC);
        let gb = Local::new("en-GB", TimeZone::UTC);
        let at = |hour| us.moment(2026, 9, 2, hour, 5);
        assert_eq!([us.hour_minute(at(0)), us.hour_minute(at(12))], ["12:05 AM", "12:05 PM"]);
        assert_eq!([gb.hour_minute(at(0)), gb.hour_minute(at(9))], ["0:05", "9:05"]);
    }

    #[test]
    fn the_clock_shows_the_time_today_and_the_day_before_that() {
        let _fixed = fix("en-IN", "Asia/Kolkata");
        let at = local();
        let now = at.moment(2026, 11, 11, 0, 30);
        assert_eq!(clock(at.moment(2026, 11, 11, 0, 5), now), "12:05 am");
        assert_eq!(clock(at.moment(2026, 11, 10, 23, 59), now), "10 Nov");
    }

    #[test]
    fn days_are_counted_by_midnights_across_a_clock_change() {
        let at = Local::new("en-US", TimeZone::get("America/New_York").unwrap());
        let now = at.moment(2026, 11, 2, 0, 10);
        assert_eq!(at.days_ago(at.moment(2026, 11, 1, 23, 50), now), 1);
        assert_eq!(at.days_ago(at.moment(2026, 10, 31, 23, 50), now), 2);
        assert_eq!(at.days_ago(at.moment(2026, 11, 3, 1, 0), now), -1);
    }

    #[test]
    fn how_long_ago() {
        const MIN: Millis = 60_000;
        let now = 1_000 * DAY_MS;
        let cases = [
            (None, "Never"),
            (Some(0), "Never"),
            (Some(now - 29_000), "Just now"),
            (Some(now - 30_000), "1 min ago"),
            (Some(now - 59 * MIN), "59 min ago"),
            (Some(now - 90 * MIN), "2 h ago"),
            (Some(now - 24 * 60 * MIN), "Yesterday"),
            (Some(now - 60 * 60 * MIN), "3 days ago"),
            (Some(now + 5 * MIN), "Just now"),
        ];
        for (time, want) in cases {
            assert_eq!(time_ago(time, now), want);
        }
    }
}
