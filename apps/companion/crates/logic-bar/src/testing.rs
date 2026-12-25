//! What the tests share: a fixed time, a fixed place and a phone.

use std::collections::BTreeMap;

use calm_types::Millis;
use calm_types::bar::{BarContact, BarData, BarPhone, Rates};
use calm_types::bridge::OsName;
use calm_types::protocol::Feature;
use jiff::tz::TimeZone;

use crate::bar::empty_bar_data;
use crate::here::{Here, Locale};

/// 2026-12-13 12:00 UTC, a Sunday.
pub const NOW: Millis = 1_797_163_200_000;
pub const DAY: i64 = 86_400_000;

pub fn utc() -> Here {
    Here { zone: TimeZone::UTC, locale: Locale::parse("en-US") }
}

pub fn rates() -> Rates {
    let rates = [("USD", 1.05), ("INR", 89.5), ("GBP", 0.85), ("JPY", 160.0), ("CHF", 0.93)];
    Rates { date: "2026-12-11".into(), fetched: NOW - 3_600_000, rates: BTreeMap::from(rates.map(|(code, rate)| (code.to_owned(), rate))) }
}

/// Nothing but a phone called Nord that lists `features`.
pub fn bar_data(features: &[Feature]) -> BarData {
    BarData {
        phone: Some(BarPhone {
            id: "p1".into(),
            name: "Nord".into(),
            connected: true,
            path: None,
            relayed: false,
            features: features.to_vec(),
            last_seen: Some(NOW - 60_000),
            next_try: None,
        }),
        ..empty_bar_data(OsName::Darwin)
    }
}

pub fn away(mut data: BarData) -> BarData {
    if let Some(phone) = &mut data.phone {
        phone.connected = false;
    }
    data
}

pub fn contact(id: &str, name: &str, numbers: &[&str]) -> BarContact {
    BarContact {
        id: id.into(),
        name: name.into(),
        numbers: numbers.iter().map(|n| (*n).to_owned()).collect(),
        starred: false,
        times: None,
        last: None,
    }
}
