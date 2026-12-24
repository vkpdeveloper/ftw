//! Where this computer is: its time zone, and how its region writes numbers, money, days and hours.
//!
//! The words are always English, as the rest of the app is; the region decides their order, the
//! separators and the 12 or 24 hour clock.

use calm_types::Millis;
use jiff::civil::{Date, DateTime, Weekday};
use jiff::tz::TimeZone;
use jiff::{Span, Timestamp};

/// Between a currency and its amount, so the two never part at a line's end.
const NBSP: &str = "\u{a0}";

#[derive(Clone, Debug)]
pub struct Here {
    pub zone: TimeZone,
    pub locale: Locale,
}

impl Here {
    /// This computer's zone, with the region from the system's locale tag ("en-IN", "en_GB.UTF-8").
    pub fn system(locale_tag: &str) -> Self {
        Self { zone: TimeZone::system(), locale: Locale::parse(locale_tag) }
    }

    /// The wall clock here at `at`.
    pub fn wall(&self, at: Millis) -> DateTime {
        wall_in(&self.zone, at)
    }

    /// The moment the wall clock here says `at`.
    pub fn moment(&self, at: DateTime) -> Millis {
        self.zone.to_timestamp(at).map_or(0, Timestamp::as_millisecond)
    }

    /// Midnight on `date`, here.
    pub fn midnight(&self, date: Date) -> Millis {
        self.moment(date.at(0, 0, 0, 0))
    }

    /// "9:00 PM" today, "Mon 9:00 PM" this past week, "Nov 10" before that.
    pub fn since(&self, at: Millis, now: Millis) -> String {
        let when = self.wall(at);
        let time = self.locale.time(when);
        if when.date() == self.wall(now).date() {
            return time;
        }
        if now - at < 6 * 86_400_000 {
            return format!("{} {time}", weekday_name(when.weekday()));
        }
        self.locale.day_month(when.date())
    }
}

pub(crate) fn wall_in(zone: &TimeZone, at: Millis) -> DateTime {
    let at = Timestamp::from_millisecond(at).unwrap_or(Timestamp::UNIX_EPOCH);
    zone.to_datetime(at)
}

/// Whole days from `from` to `to`, by the calendar.
pub(crate) fn days_between(from: Date, to: Date) -> i64 {
    to.duration_since(from).as_hours() / 24
}

pub(crate) fn add_days(date: Date, days: i64) -> Date {
    date.saturating_add(Span::new().days(days))
}

pub(crate) fn weekday_name(day: Weekday) -> &'static str {
    ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"][day.to_monday_zero_offset() as usize]
}

pub(crate) fn weekday_long(day: Weekday) -> &'static str {
    ["Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday"][day.to_monday_zero_offset() as usize]
}

pub(crate) fn month_name(date: Date) -> &'static str {
    ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"][date.month() as usize - 1]
}

/// How a region writes things.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Locale {
    region: [u8; 2],
    /// A 12-hour clock with AM and PM.
    pub hour12: bool,
    /// "13 Dec", else "Dec 13".
    day_first: bool,
}

/// Regions with a 12-hour clock.
const HOUR12: &str = "AE AG AL AU BB BD BH BM BN BO BS BT CA CL CO CR CU CY DJ DM DO DZ EC EG ER ET FJ FM GD GH GM GR GT GU GY HK HN HT IN IQ JM JO \
                      KH KI KN KP KR KW KY LB LC LR LY MH MO MP MR MV MW MX MY NI NZ OM PA PE PG PH PK PR PS PW PY QA SA SB SD SG SL SO SS SV SY SZ \
                      TC TD TN TO TT TW UM US UY VC VE VG VI VU WS YE ZM";
const MONTH_FIRST: &str = "BT CA CN GU HU JP KP KR LT MH MN MP NP PH PR PW TW UM US VI";
/// 1.234.567,89
const DOT_COMMA: &str = "AD AR AW AZ BA BE BO BR CL CO DE DK EC ES GL GR HR ID IS IT LU MA MD ME MK MZ NL PY RO RS SI SM TR UY VA VE VN";
/// 1 234 567,89
const SPACE_COMMA: &str = "AL AM AO AT BG BY CZ EE FI GE HU KG KZ LT LV NO PL PT RU SE SK UA UZ XK ZA";
/// The same with a narrow space.
const NARROW_COMMA: &str = "BF BJ BL CD CG CI CM FR GA GF GN GP MC MF MQ MU NC PF PM RE SC TG";
/// 5,26 €
const MONEY_AFTER: &str =
    "AD AL AM AZ BA BG BY CZ DE DK EE ES FI FR GE GR HR HU IL IS IT KZ LT LU LV MC MD ME MK NO PL PT RO RS RU SE SI SK SM UA UZ VA VN XK";

/// The region a language is mostly spoken in, for a tag that names none.
fn home_of(language: &str) -> &'static str {
    match language {
        "hi" | "ta" | "te" | "mr" | "gu" | "kn" | "ml" | "pa" => "IN",
        "ar" => "EG",
        "bn" => "BD",
        "cs" => "CZ",
        "da" => "DK",
        "de" => "DE",
        "el" => "GR",
        "es" => "ES",
        "fa" => "IR",
        "fi" => "FI",
        "fr" => "FR",
        "he" => "IL",
        "hu" => "HU",
        "id" => "ID",
        "it" => "IT",
        "ja" => "JP",
        "ko" => "KR",
        "ms" => "MY",
        "nb" | "nn" | "no" => "NO",
        "nl" => "NL",
        "pl" => "PL",
        "pt" => "BR",
        "ro" => "RO",
        "ru" => "RU",
        "sk" => "SK",
        "sv" => "SE",
        "th" => "TH",
        "tr" => "TR",
        "uk" => "UA",
        "ur" => "PK",
        "vi" => "VN",
        "zh" => "CN",
        _ => "US",
    }
}

impl Default for Locale {
    fn default() -> Self {
        Self::parse("en-US")
    }
}

impl Locale {
    /// Reads a system's tag, whichever way it writes them: "en-IN", "en-US@rg=inzzzz", "en_IN.UTF-8", "C".
    pub fn parse(tag: &str) -> Self {
        let base = tag.trim().split(['@', '.']).next().unwrap_or_default().replace('_', "-");
        let mut parts = base.split('-');
        let language = parts.next().unwrap_or_default().to_ascii_lowercase();
        let region = parts.find(|p| p.len() == 2 && p.bytes().all(|b| b.is_ascii_alphabetic())).map(str::to_ascii_uppercase);
        let region = region.as_deref().unwrap_or(home_of(&language));
        let bytes = region.as_bytes();
        Self { region: [bytes[0], bytes[1]], hour12: HOUR12.contains(region), day_first: !MONTH_FIRST.contains(region) }
    }

    fn region(&self) -> &str {
        std::str::from_utf8(&self.region).unwrap_or("US")
    }

    /// Whether 8/11 is 8 November. South Africa writes "8 Nov" but 11/8.
    pub fn numeric_day_first(&self) -> bool {
        self.day_first && self.region() != "ZA"
    }

    /// "5:05 PM", "5:05 pm", "17:05".
    pub fn time(&self, at: DateTime) -> String {
        let (hour, minute) = (at.hour(), at.minute());
        if !self.hour12 {
            return format!("{hour}:{minute:02}");
        }
        let half = match (self.region(), hour < 12) {
            ("US" | "PH" | "PR" | "GU" | "VI" | "MP" | "UM" | "KR" | "TW", true) => "AM",
            ("US" | "PH" | "PR" | "GU" | "VI" | "MP" | "UM" | "KR" | "TW", false) => "PM",
            ("CA", true) => "a.m.",
            ("CA", false) => "p.m.",
            (_, true) => "am",
            (_, false) => "pm",
        };
        format!("{}:{minute:02} {half}", clock_hour(hour))
    }

    /// "Sun 5:05 PM".
    pub fn weekday_time(&self, at: DateTime) -> String {
        let comma = if self.region() == "IN" { "," } else { "" };
        format!("{}{comma} {}", weekday_name(at.weekday()), self.time(at))
    }

    /// "Dec 13" or "13 Dec".
    pub fn day_month(&self, date: Date) -> String {
        if self.day_first { format!("{} {}", date.day(), month_name(date)) } else { format!("{} {}", month_name(date), date.day()) }
    }

    pub fn day_month_year(&self, date: Date) -> String {
        let comma = if self.day_first { "" } else { "," };
        format!("{}{comma} {}", self.day_month(date), date.year())
    }

    /// "Dec 13, 5:05 PM".
    pub fn day_time(&self, at: DateTime) -> String {
        format!("{}, {}", self.day_month(at.date()), self.time(at))
    }

    /// Between groups of digits, and before the decimals.
    fn separators(&self) -> (&'static str, &'static str) {
        let region = self.region();
        if DOT_COMMA.contains(region) {
            (".", ",")
        } else if SPACE_COMMA.contains(region) {
            (NBSP, ",")
        } else if NARROW_COMMA.contains(region) {
            ("\u{202f}", ",")
        } else if matches!(region, "CH" | "LI") {
            ("'", ".")
        } else {
            (",", ".")
        }
    }

    /// Whole digits and decimals, grouped. India groups by two past the first three.
    fn grouped(&self, whole: &str, decimals: &str) -> String {
        let (group, point) = self.separators();
        let lakh = self.region() == "IN";
        let mut out = String::with_capacity(whole.len() * 2 + decimals.len());
        for (i, digit) in whole.chars().enumerate() {
            let left = whole.len() - i;
            if i > 0 && (left == 3 || (left > 3 && if lakh { left % 2 == 1 } else { left.is_multiple_of(3) })) {
                out.push_str(group);
            }
            out.push(digit);
        }
        if !decimals.is_empty() {
            out.push_str(point);
            out.push_str(decimals);
        }
        out
    }

    pub fn integer(&self, value: i64) -> String {
        let sign = if value < 0 { "-" } else { "" };
        format!("{sign}{}", self.grouped(&value.unsigned_abs().to_string(), ""))
    }

    /// A number as people read it: grouped, at most `digits` significant digits, no trailing zeros.
    pub fn number(&self, value: f64, digits: usize) -> String {
        if let Some(text) = extreme(value) {
            return text;
        }
        let mut decimal = Decimal::exact(value);
        decimal.keep_significant(digits);
        decimal.keep_decimals(10);
        let (whole, decimals) = decimal.parts(0);
        format!("{}{}", decimal.sign(), self.grouped(&whole, &decimals))
    }

    /// "$8,523.81"; under one, four decimals, so small amounts still say something.
    pub fn money(&self, value: f64, code: &str) -> String {
        let mut decimal = Decimal::shortest(value);
        decimal.keep_decimals(if value != 0.0 && value.abs() < 1.0 { 4 } else { 2 });
        let (whole, decimals) = decimal.parts(if matches!(code, "JPY" | "KRW" | "ISK") { 0 } else { 2 });
        let amount = self.grouped(&whole, &decimals);
        let sign = decimal.sign();
        let symbol = self.symbol(code);
        if MONEY_AFTER.contains(self.region()) {
            return format!("{sign}{amount}{NBSP}{symbol}");
        }
        let gap = if symbol == code { NBSP } else { "" };
        format!("{sign}{symbol}{gap}{amount}")
    }

    fn symbol<'a>(&self, code: &'a str) -> &'a str {
        match (code, self.region()) {
            ("USD", "US" | "IN" | "PH" | "JP" | "PR") => "$",
            ("AUD", "AU") | ("CAD", "CA") | ("NZD", "NZ") | ("SGD", "SG") | ("HKD", "HK") | ("MXN", "MX") => "$",
            ("JPY", "US" | "JP") | ("CNY", "CN") => "¥",
            ("USD", _) => "US$",
            ("AUD", _) => "A$",
            ("CAD", _) => "CA$",
            ("NZD", _) => "NZ$",
            ("HKD", _) => "HK$",
            ("MXN", _) => "MX$",
            ("BRL", _) => "R$",
            ("JPY", _) => "JP¥",
            ("CNY", _) => "CN¥",
            ("EUR", _) => "€",
            ("GBP", _) => "£",
            ("INR", _) => "₹",
            ("KRW", _) => "₩",
            ("ILS", _) => "₪",
            ("PHP", _) => "₱",
            _ => code,
        }
    }
}

/// 0 to 23 as a 12-hour clock shows it.
pub(crate) fn clock_hour(hour: i8) -> i8 {
    if hour % 12 == 0 { 12 } else { hour % 12 }
}

/// A number for the clipboard: no grouping, a dot for decimals.
pub fn plain_number(value: f64) -> String {
    if let Some(text) = extreme(value) {
        return text;
    }
    let mut decimal = Decimal::exact(value);
    decimal.keep_significant(10);
    let (whole, decimals) = decimal.parts(0);
    let point = if decimals.is_empty() { "" } else { "." };
    format!("{}{whole}{point}{decimals}", decimal.sign())
}

/// Numbers too big or too small to write out: "1.5e+15".
fn extreme(value: f64) -> Option<String> {
    if !value.is_finite() {
        return Some(value.to_string());
    }
    let size = value.abs();
    if size == 0.0 || (1e-6..1e15).contains(&size) {
        return None;
    }
    let mut decimal = Decimal::exact(value);
    decimal.keep_significant(7);
    let digits = String::from_utf8_lossy(&decimal.digits);
    let (first, rest) = digits.split_at(1);
    let point = if rest.is_empty() { "" } else { "." };
    Some(format!("{}{first}{point}{rest}e{:+}", decimal.sign(), decimal.point - 1))
}

/// A number's decimal digits, rounded half up: `0.digits * 10^point`, with no trailing zeros.
struct Decimal {
    negative: bool,
    digits: Vec<u8>,
    point: i32,
}

impl Decimal {
    /// The number as the computer holds it, for significant digits.
    fn exact(value: f64) -> Self {
        Self::read(&format!("{value:.40e}"))
    }

    /// The number as it is written, so 5.255 rounds up to 5.26 as people expect.
    fn shortest(value: f64) -> Self {
        Self::read(&format!("{value:e}"))
    }

    fn read(text: &str) -> Self {
        let (mantissa, exponent) = text.split_once('e').unwrap_or((text, "0"));
        let mut decimal = Self {
            negative: mantissa.starts_with('-'),
            digits: mantissa.bytes().filter(u8::is_ascii_digit).collect(),
            point: exponent.parse::<i32>().unwrap_or(0) + 1,
        };
        decimal.trim();
        decimal
    }

    fn trim(&mut self) {
        while self.digits.last() == Some(&b'0') {
            self.digits.pop();
        }
    }

    fn keep_significant(&mut self, count: usize) {
        if self.digits.len() <= count {
            return;
        }
        let up = self.digits[count] >= b'5';
        self.digits.truncate(count);
        if up {
            match self.digits.iter().rposition(|d| *d != b'9') {
                Some(at) => {
                    self.digits.truncate(at + 1);
                    self.digits[at] += 1;
                }
                None => {
                    self.digits = vec![b'1'];
                    self.point += 1;
                }
            }
        }
        self.trim();
    }

    fn keep_decimals(&mut self, count: i32) {
        let keep = self.point + count;
        if keep < 0 {
            self.digits.clear();
        } else {
            self.keep_significant(keep as usize);
        }
    }

    fn sign(&self) -> &'static str {
        if self.negative && !self.digits.is_empty() { "-" } else { "" }
    }

    /// The whole digits and the decimals, with at least `min` of those.
    fn parts(&self, min: usize) -> (String, String) {
        let digit = |i: i32| usize::try_from(i).ok().and_then(|i| self.digits.get(i)).map_or('0', |d| *d as char);
        let whole = if self.point > 0 && !self.digits.is_empty() { (0..self.point).map(digit).collect() } else { "0".to_owned() };
        let count = (self.digits.len() as i32 - self.point).max(0) * i32::from(!self.digits.is_empty());
        (whole, (0..count.max(min as i32)).map(|i| digit(self.point + i)).collect())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn regions_write_numbers_money_and_days_their_own_way() {
        // Each line as Intl writes it for that region.
        for (tag, number, money, day, time) in [
            ("en-US", "1,234,567.891", "-$1,234.50", "Dec 13, 2026", "Sun 5:05 PM"),
            ("en_IN.UTF-8", "12,34,567.891", "-$1,234.50", "13 Dec 2026", "Sun, 5:05 pm"),
            ("en-GB", "1,234,567.891", "-US$1,234.50", "13 Dec 2026", "Sun 17:05"),
            ("de-DE", "1.234.567,891", "-1.234,50\u{a0}US$", "13 Dec 2026", "Sun 17:05"),
            ("fr", "1\u{202f}234\u{202f}567,891", "-1\u{202f}234,50\u{a0}US$", "13 Dec 2026", "Sun 17:05"),
        ] {
            let locale = Locale::parse(tag);
            let at = jiff::civil::date(2026, 12, 13).at(17, 5, 0, 0);
            assert_eq!(locale.number(1_234_567.891, 10), number, "{tag}");
            assert_eq!(locale.money(-1234.5, "USD"), money, "{tag}");
            assert_eq!(locale.day_month_year(at.date()), day, "{tag}");
            assert_eq!(locale.weekday_time(at), time, "{tag}");
        }
        for unknown in ["", "C", "POSIX"] {
            assert_eq!(Locale::parse(unknown), Locale::default());
        }
    }

    #[test]
    fn numbers_round_as_people_expect() {
        let us = Locale::default();
        for (value, shown) in [(0.0, "$0.00"), (5.255, "$5.26"), (0.01234, "$0.0123"), (0.5, "$0.50"), (999.999, "$1,000.00")] {
            assert_eq!(us.money(value, "USD"), shown);
        }
        assert_eq!(us.money(800.0, "JPY"), "¥800");
        for (value, plain) in
            [(0.1 + 0.2, "0.3"), (-273.15, "-273.15"), (1.5e15, "1.5e+15"), (1e-7, "1e-7"), (0.0, "0"), (99_999_999_999.0, "100000000000")]
        {
            assert_eq!(plain_number(value), plain);
        }
    }

    #[test]
    fn a_past_time_says_as_much_as_it_needs() {
        let here = Here { zone: TimeZone::UTC, locale: Locale::default() };
        let now = here.moment(jiff::civil::date(2026, 12, 13).at(20, 0, 0, 0));
        let hours = |n: i64| here.since(now - n * 3_600_000, now);
        assert_eq!((hours(1).as_str(), hours(30).as_str(), hours(24 * 20).as_str()), ("7:00 PM", "Sat 2:00 PM", "Nov 23"));
    }
}
