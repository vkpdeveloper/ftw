//! Sums, percentages, unit and currency conversions and times in other places, worked out on this
//! computer as the bar's first row. Asked on every keystroke, so it never waits on anything.

mod arithmetic;
mod money;
mod units;
mod zones;

use calm_types::Millis;
use calm_types::bar::Rates;

use crate::here::{Here, plain_number};

pub use arithmetic::arithmetic;

/// One worked-out answer.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct CalcAnswer {
    pub title: String,
    /// What Enter copies.
    pub copy: String,
    /// The line under it.
    pub detail: String,
    /// No rates kept yet, or the currency is not in them: the row says so instead of an answer.
    pub missing: bool,
}

/// The answer for `text`: a currency conversion, a unit conversion, a time somewhere else or a sum,
/// in that order; None when it is none of them.
pub fn calculate(text: &str, rates: Option<&Rates>, here: &Here, now: Millis) -> Option<CalcAnswer> {
    let text = text.trim();
    if text.len() < 2 || text.chars().count() > 200 {
        return None;
    }
    let lower = text.to_ascii_lowercase();
    if !text.contains(|c: char| c.is_ascii_digit()) && !["time", "now", "noon", "midnight"].iter().any(|w| lower.contains(w)) {
        return None;
    }
    money::convert(text, rates, here)
        .or_else(|| units::convert(text, here))
        .or_else(|| zones::convert(text, here, now))
        .or_else(|| sum(text, here))
}

fn sum(text: &str, here: &Here) -> Option<CalcAnswer> {
    let value = arithmetic(text)?;
    let typed = text.strip_suffix('=').unwrap_or(text).trim_end();
    Some(CalcAnswer { title: here.locale.number(value, 10), copy: plain_number(value), detail: format!("{typed} ="), missing: false })
}

/// The number an amount says, plain ("1,200.5") or as a sum ("2*50").
fn amount(text: &str) -> Option<f64> {
    arithmetic::number_of(text).or_else(|| arithmetic(text))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{NOW, rates, utc};

    #[test]
    fn the_row_shows_the_grouped_number_and_copies_the_plain_one() {
        let answer = calculate("2^10 =", None, &utc(), NOW).unwrap();
        assert_eq!((answer.title.as_str(), answer.copy.as_str(), answer.detail.as_str()), ("1,024", "1024", "2^10 ="));
        assert_eq!(calculate("0.1+0.2", None, &utc(), NOW).unwrap().copy, "0.3");
    }

    #[test]
    fn a_plain_word_or_number_is_not_an_answer() {
        for text in ["hello", "5", "whatsapp", "deep 25", "spent 20 on lunch"] {
            assert_eq!(calculate(text, Some(&rates()), &utc(), NOW), None, "{text}");
        }
    }
}
