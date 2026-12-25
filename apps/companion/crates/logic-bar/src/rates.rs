//! The European Central Bank's euro reference rates: free, no key, published once a working day.
//! Asked at most once a day, kept in `rates.json` with their date and used offline from then on.
//! Nothing typed into the bar is ever sent.
//!
//! The host looks [`FIRST_CHECK`] after launch and every [`CHECK`] from then on, so a fetch that
//! failed is tried again at the next look.

use std::collections::BTreeMap;
use std::sync::LazyLock;
use std::time::Duration;

use calm_types::Millis;
use calm_types::bar::Rates;
use regex::Regex;
use serde_json::Value;

pub const SOURCE: &str = "https://www.ecb.europa.eu/stats/eurofxref/eurofxref-daily.xml";
pub const FILE: &str = "rates.json";
pub const CHECK: Duration = Duration::from_secs(3 * 60 * 60);
/// Waits until the app has settled after launch.
pub const FIRST_CHECK: Duration = Duration::from_secs(20);
pub const TIMEOUT: Duration = Duration::from_secs(15);
/// Rates are fetched again once they are this old.
const STALE_MS: i64 = 20 * 60 * 60_000;

/// The kept rates, and whether they are being fetched.
#[derive(Debug, Default)]
pub struct RatesKeeper {
    rates: Option<Rates>,
    fetching: bool,
}

impl RatesKeeper {
    /// From what `rates.json` holds; `Value::Null` when there is none.
    pub fn new(saved: &Value) -> Self {
        Self { rates: clean_rates(saved), fetching: false }
    }

    pub fn rates(&self) -> Option<&Rates> {
        self.rates.as_ref()
    }

    /// Whether to fetch [`SOURCE`] now. A yes has to be followed by [`RatesKeeper::land`].
    pub fn start(&mut self, now: Millis) -> bool {
        let fresh = self.rates.as_ref().is_some_and(|r| now - r.fetched < STALE_MS);
        if self.fetching || fresh {
            return false;
        }
        self.fetching = true;
        true
    }

    /// The fetch ended, with the page or None. Returns new rates to save and to tell the bar about;
    /// after a failure the kept ones stay in use.
    pub fn land(&mut self, page: Option<&str>, now: Millis) -> Option<&Rates> {
        self.fetching = false;
        let fresh = parse_ecb_rates(page?, now)?;
        self.rates = Some(fresh);
        self.rates.as_ref()
    }
}

/// `<Cube time="2026-12-11">` around `<Cube currency="USD" rate="1.0812"/>`. None when the text isn't that.
pub fn parse_ecb_rates(xml: &str, fetched: Millis) -> Option<Rates> {
    static DAY: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r#"<Cube\s+time=['"]([0-9]{4}-[0-9]{2}-[0-9]{2})['"]"#).expect("a pattern written here"));
    static RATE: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r#"<Cube\s+currency=['"]([A-Z]{3})['"]\s+rate=['"]([0-9.]+)['"]\s*/>"#).expect("a pattern written here")
    });
    let date = DAY.captures(xml)?[1].to_owned();
    let rates: BTreeMap<String, f64> = RATE
        .captures_iter(xml)
        .filter_map(|m| Some((m[1].to_owned(), m[2].parse().ok()?)))
        .filter(|(_, rate): &(String, f64)| rate.is_finite() && *rate > 0.0)
        .collect();
    (rates.len() >= 5).then_some(Rates { date, fetched, rates })
}

/// Rates read back from disk, or None when they are not rates.
pub fn clean_rates(raw: &Value) -> Option<Rates> {
    let code = |code: &str| code.len() == 3 && code.bytes().all(|b| b.is_ascii_uppercase());
    Some(Rates {
        date: raw["date"].as_str()?.to_owned(),
        fetched: raw["fetched"].as_f64()? as Millis,
        rates: raw["rates"]
            .as_object()?
            .iter()
            .filter_map(|(name, rate)| Some((name.clone(), rate.as_f64()?)))
            .filter(|(name, rate)| code(name) && *rate > 0.0)
            .collect(),
    })
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use crate::testing::NOW;

    const PAGE: &str = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>
<gesmes:Envelope xmlns:gesmes=\"http://www.gesmes.org/xml/2002-08-01\" xmlns=\"http://www.ecb.int/vocabulary/2002-08-01/eurofxref\">
  <gesmes:subject>Reference rates</gesmes:subject>
  <Cube>
    <Cube time='2026-12-11'>
      <Cube currency='USD' rate='1.0512'/>
      <Cube currency='JPY' rate='160.12'/>
      <Cube currency='GBP' rate='0.8461'/>
      <Cube currency='INR' rate='89.120'/>
      <Cube currency='CHF' rate='0.9312'/>
    </Cube>
  </Cube>
</gesmes:Envelope>";

    #[test]
    fn reads_the_daily_file() {
        let rates = parse_ecb_rates(PAGE, 5).unwrap();
        assert_eq!((rates.date.as_str(), rates.fetched, rates.rates.len(), rates.rates["INR"]), ("2026-12-11", 5, 5, 89.12));
        assert_eq!(parse_ecb_rates("<html>Service unavailable</html>", 5), None);
    }

    #[test]
    fn rates_from_disk_are_checked() {
        let rates = clean_rates(&json!({ "date": "2026-12-11", "fetched": 1, "rates": { "USD": 1.05, "bad": 2, "GBP": -1 } })).unwrap();
        assert_eq!(rates.rates.into_iter().collect::<Vec<_>>(), [("USD".to_owned(), 1.05)]);
        assert_eq!(clean_rates(&json!("nope")), None);
    }

    #[test]
    fn fetched_once_a_day_and_a_failure_keeps_the_old_ones() {
        let mut keeper = RatesKeeper::new(&Value::Null);
        assert!(keeper.start(NOW));
        assert!(!keeper.start(NOW), "one fetch at a time");
        assert_eq!(keeper.land(None, NOW), None);
        assert!(keeper.start(NOW) && keeper.land(Some(PAGE), NOW).is_some());
        assert!(!keeper.start(NOW + STALE_MS - 1));
        assert!(keeper.start(NOW + STALE_MS));
        assert_eq!(keeper.land(Some("<html>"), NOW + STALE_MS), None);
        assert_eq!(keeper.rates().map(|r| r.fetched), Some(NOW));
    }
}
