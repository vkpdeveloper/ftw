//! "100 usd in inr", "$100 to €", "100 dollars in rupees", through the kept euro reference rates.

use std::sync::LazyLock;

use calm_types::bar::Rates;
use jiff::civil::Date;
use regex::Regex;

use super::{CalcAnswer, amount};
use crate::here::{Here, plain_number};

/// Codes the bank publishes, so "100 nzd in inr" reads as currency before any rates are here.
const KNOWN: &str =
    "USD JPY BGN CZK DKK GBP HUF PLN RON SEK CHF ISK NOK TRY AUD BRL CAD CNY HKD IDR ILS INR KRW MXN MYR NZD PHP SGD THB ZAR EUR";

/// Names, symbols and words people type for a currency.
fn named(word: &str) -> Option<&'static str> {
    Some(match word {
        "$" | "us$" | "dollar" | "dollars" => "USD",
        "€" | "euro" | "euros" => "EUR",
        "£" | "pound" | "pounds" | "quid" => "GBP",
        "₹" | "rs" | "rs." | "rupee" | "rupees" => "INR",
        "¥" | "yen" => "JPY",
        "yuan" | "rmb" => "CNY",
        "₩" | "won" => "KRW",
        "franc" | "francs" => "CHF",
        "a$" => "AUD",
        "c$" => "CAD",
        "s$" => "SGD",
        "hk$" => "HKD",
        "r$" | "real" | "reais" => "BRL",
        "peso" | "pesos" => "MXN",
        "lira" | "₺" => "TRY",
        "zloty" => "PLN",
        "rand" => "ZAR",
        "krona" | "kronor" => "SEK",
        "krone" => "NOK",
        "baht" => "THB",
        "ringgit" => "MYR",
        "rupiah" => "IDR",
        "₱" => "PHP",
        "₪" | "shekel" | "shekels" => "ILS",
        "forint" => "HUF",
        _ => return None,
    })
}

/// The code for what was typed, if it names a currency the bank or the kept rates have.
fn currency_of(word: &str, rates: Option<&Rates>) -> Option<String> {
    let word = word.trim().to_lowercase();
    if let Some(code) = named(&word) {
        return Some(code.to_owned());
    }
    let code = word.to_uppercase();
    let is_code = code.len() == 3 && code.bytes().all(|b| b.is_ascii_uppercase());
    (is_code && (KNOWN.split(' ').any(|k| k == code) || rates.is_some_and(|r| r.rates.contains_key(&code)))).then_some(code)
}

#[derive(Debug, PartialEq)]
struct Money {
    amount: f64,
    from: String,
    to: String,
}

/// The parts of a conversion, before any rates are looked at; None when the text isn't one.
fn parse(text: &str, rates: Option<&Rates>) -> Option<Money> {
    static MONEY: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(concat!(
            r"(?i)^([^0-9\s.\-]{1,3})?\s*(-?[0-9.,]+(?:\s*[-+*/x]\s*[0-9.,]+)*)\s*([a-z$€£₹¥₩₱₺₪.]{1,8})?",
            r"\s+(?:in|to|as|into|=)\s+([a-z$€£₹¥₩₱₺₪.]{1,8})$"
        ))
        .expect("a pattern written here")
    });
    let parts = MONEY.captures(text.trim())?;
    let from = match (parts.get(1), parts.get(3)) {
        (Some(word), None) | (None, Some(word)) => currency_of(word.as_str(), rates)?,
        _ => return None,
    };
    let to = currency_of(&parts[4], rates)?;
    let amount = amount(&parts[2])?;
    (from != to).then_some(Money { amount, from, to })
}

/// "11 Dec": the rates' own day, short.
fn rates_day(date: &str, here: &Here) -> String {
    date.parse::<Date>().map_or_else(|_| date.to_owned(), |day| here.locale.day_month(day))
}

pub(super) fn convert(text: &str, rates: Option<&Rates>, here: &Here) -> Option<CalcAnswer> {
    let Money { amount, from, to } = parse(text, rates)?;
    let missing = |title: String, detail: String| Some(CalcAnswer { title, copy: String::new(), detail, missing: true });
    let Some(rates) = rates else {
        return missing("Currency rates are not here yet".to_owned(), "They download once a day while this computer is online".to_owned());
    };
    let day = rates_day(&rates.date, here);
    let per_euro = |code: &str| if code == "EUR" { Some(1.0) } else { rates.rates.get(code).copied().filter(|r| *r != 0.0) };
    let (a, b) = match (per_euro(&from), per_euro(&to)) {
        (Some(a), Some(b)) => (a, b),
        (None, _) => return missing(format!("No rate for {from}"), format!("Rates from {day}")),
        (_, None) => return missing(format!("No rate for {to}"), format!("Rates from {day}")),
    };
    let value = amount / a * b;
    Some(CalcAnswer {
        title: here.locale.money(value, &to),
        copy: plain_number((value * 100.0 + 0.5).floor() / 100.0),
        detail: format!("{} in {to}, rate from {day}", here.locale.money(amount, &from)),
        missing: false,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{rates, utc};

    #[test]
    fn converts_through_the_euro_with_the_rate_date_in_the_row() {
        let answer = convert("100 usd in inr", Some(&rates()), &utc()).unwrap();
        assert_eq!(
            (answer.title.as_str(), answer.copy.as_str(), answer.detail.as_str()),
            ("₹8,523.81", "8523.81", "$100.00 in INR, rate from Dec 11")
        );
        assert_eq!(convert("€50 to $", Some(&rates()), &utc()).unwrap().copy, "52.5");
    }

    #[test]
    fn words_and_symbols_for_currencies() {
        let money = |amount, from: &str, to: &str| Some(Money { amount, from: from.into(), to: to.into() });
        assert_eq!(parse("20 euros in dollars", None), money(20.0, "EUR", "USD"));
        assert_eq!(parse("£5 to yen", None), money(5.0, "GBP", "JPY"));
        assert_eq!(parse("2*50 usd in inr", None), money(100.0, "USD", "INR"));
        for text in ["100 usd in inr x", "100 usd in xyz", "$100 usd in inr", "5 usd in usd"] {
            assert_eq!(parse(text, Some(&rates())), None, "{text}");
        }
    }

    #[test]
    fn says_so_when_a_rate_is_missing() {
        let none = convert("100 usd in inr", None, &utc()).unwrap();
        assert_eq!((none.title.as_str(), none.missing), ("Currency rates are not here yet", true));
        let nzd = convert("100 nzd in inr", Some(&rates()), &utc()).unwrap();
        assert_eq!((nzd.title.as_str(), nzd.detail.as_str(), nzd.missing), ("No rate for NZD", "Rates from Dec 11", true));
    }
}
