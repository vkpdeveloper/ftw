//! "3pm ist in london", "15:00 pst to ist", "time in tokyo", "now in new york".

use std::collections::HashMap;
use std::sync::LazyLock;

use calm_types::Millis;
use jiff::tz::TimeZone;
use regex::Regex;

use super::CalcAnswer;
use crate::here::{Here, wall_in};

/// Abbreviations and places people type that the time zone list doesn't name by city.
fn named(word: &str) -> Option<&'static str> {
    Some(match word {
        "utc" | "gmt" => "UTC",
        "ist" | "india" | "delhi" | "new delhi" | "mumbai" | "bangalore" | "bengaluru" | "chennai" | "hyderabad" | "pune" => "Asia/Kolkata",
        "pst" | "pdt" | "pt" | "san francisco" | "sf" | "seattle" | "la" | "los angeles" => "America/Los_Angeles",
        "est" | "edt" | "et" | "new york" | "nyc" | "boston" => "America/New_York",
        "cst" | "cdt" | "ct" => "America/Chicago",
        "mst" | "mdt" => "America/Denver",
        "bst" | "uk" => "Europe/London",
        "cet" | "cest" => "Europe/Paris",
        "eet" => "Europe/Athens",
        "jst" | "japan" => "Asia/Tokyo",
        "kst" => "Asia/Seoul",
        "sgt" => "Asia/Singapore",
        "hkt" => "Asia/Hong_Kong",
        "aest" | "aedt" => "Australia/Sydney",
        "nzst" | "nzdt" => "Pacific/Auckland",
        "gst" => "Asia/Dubai",
        "china" | "beijing" => "Asia/Shanghai",
        "pkt" => "Asia/Karachi",
        "wat" => "Africa/Lagos",
        "sast" => "Africa/Johannesburg",
        "brt" => "America/Sao_Paulo",
        _ => return None,
    })
}

const REGIONS: [&str; 10] = ["Africa", "America", "Antarctica", "Arctic", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific"];
/// Old names for parts of Australia that are ordinary words.
const NOT_CITIES: [&str; 6] = ["act", "lhi", "north", "nsw", "south", "west"];

/// Every zone's city, "london" to Europe/London.
static CITIES: LazyLock<HashMap<String, String>> = LazyLock::new(|| {
    let mut names: Vec<String> = jiff::tz::db().available().map(|name| name.to_string()).collect();
    names.sort();
    let mut cities = HashMap::new();
    for zone in names {
        let Some((region, _)) = zone.split_once('/') else { continue };
        let city = city_of(&zone).to_lowercase();
        if REGIONS.contains(&region) && !NOT_CITIES.contains(&city.as_str()) {
            cities.entry(city).or_insert(zone);
        }
    }
    cities
});

fn city_of(zone: &str) -> String {
    zone.rsplit('/').next().unwrap_or(zone).replace('_', " ")
}

struct Place {
    zone: TimeZone,
    /// None for here.
    name: Option<String>,
}

impl Place {
    fn here(here: &Here) -> Self {
        Self { zone: here.zone.clone(), name: None }
    }

    /// The typed place or abbreviation, "here" and "local" included; None when unknown.
    fn read(word: &str, here: &Here) -> Option<Self> {
        let word = word.split_whitespace().collect::<Vec<_>>().join(" ").to_lowercase();
        if word == "here" || word == "local" {
            return Some(Self::here(here));
        }
        let name = named(&word).map(str::to_owned).or_else(|| CITIES.get(&word).cloned());
        let name = name.or_else(|| word.contains('/').then(|| TimeZone::get(&word).ok()?.iana_name().map(str::to_owned))?)?;
        Some(Self { zone: if name == "UTC" { TimeZone::UTC } else { TimeZone::get(&name).ok()? }, name: Some(city_of(&name)) })
    }

    fn in_words(&self) -> String {
        self.name.as_ref().map_or_else(|| "here".to_owned(), |name| format!("in {name}"))
    }
}

#[derive(Clone, Copy)]
enum Clock {
    Now,
    At(i8, i8),
}

/// "3pm", "15:30", "9:05 am", "noon", "now". A bare "3" is no time.
fn read_clock(text: &str) -> Option<Clock> {
    static TIME: LazyLock<Regex> =
        LazyLock::new(|| Regex::new(r"^([0-9]{1,2})(?::([0-9]{2}))?\s*(am|pm|a\.m\.|p\.m\.)?$").expect("a pattern written here"));
    let text = text.trim().to_lowercase();
    match text.as_str() {
        "now" => return Some(Clock::Now),
        "noon" => return Some(Clock::At(12, 0)),
        "midnight" => return Some(Clock::At(0, 0)),
        _ => {}
    }
    let parts = TIME.captures(&text)?;
    let hour: i8 = parts[1].parse().ok()?;
    let minute: i8 = parts.get(2).map_or(Some(0), |m| m.as_str().parse().ok())?;
    let half = parts.get(3).and_then(|h| h.as_str().chars().next());
    if minute > 59 || hour > 24 || (half.is_some() && !(1..=12).contains(&hour)) || (half.is_none() && parts.get(2).is_none()) {
        return None;
    }
    let hour = match half {
        Some('p') => hour % 12 + 12,
        Some(_) => hour % 12,
        None => hour % 24,
    };
    Some(Clock::At(hour, minute))
}

pub(super) fn convert(text: &str, here: &Here, now: Millis) -> Option<CalcAnswer> {
    static TIME_IN: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?i)^(?:what(?:'s| is) the )?(?:time|now|current time)\s+(?:in|at)\s+(.+)$").expect("a pattern written here")
    });
    static FROM_TO: LazyLock<Regex> = LazyLock::new(|| Regex::new(r"(?i)^(.+?)\s+(?:in|to)\s+(.+)$").expect("a pattern written here"));
    static AT: LazyLock<Regex> = LazyLock::new(|| {
        Regex::new(r"(?i)^(now|noon|midnight|[0-9]{1,2}(?::[0-9]{2})?(?:\s*[ap]\.?m\.?)?)(?:\s+(.*))?$").expect("a pattern written here")
    });
    let text = text.trim();
    let (clock, from, to) = if let Some(asked) = TIME_IN.captures(text) {
        (Clock::Now, Place::here(here), Place::read(&asked[1], here)?)
    } else {
        let parts = FROM_TO.captures(text)?;
        let to = Place::read(&parts[2], here)?;
        // "3pm ist", "3pm" (here), "now".
        let left = AT.captures(parts[1].trim())?;
        let from = left.get(2).map_or_else(|| Some(Place::here(here)), |place| Place::read(place.as_str(), here))?;
        (read_clock(&left[1])?, from, to)
    };
    if from.name.is_none() && to.name.is_none() {
        return None;
    }
    let at = match clock {
        Clock::Now => now,
        // That time today, where it was said.
        Clock::At(hour, minute) => from.zone.to_timestamp(wall_in(&from.zone, now).date().at(hour, minute, 0, 0)).ok()?.as_millisecond(),
    };
    let there = wall_in(&to.zone, at);
    Some(CalcAnswer {
        title: format!("{} in {}", here.locale.weekday_time(there), to.name.as_deref().unwrap_or("here")),
        copy: here.locale.time(there),
        detail: match clock {
            Clock::Now => "Now".to_owned(),
            Clock::At(..) => format!("{} {}", here.locale.weekday_time(wall_in(&from.zone, at)), from.in_words()),
        },
        missing: false,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testing::{NOW, utc};

    #[test]
    fn a_time_in_one_place_in_another() {
        // Noon UTC on a Sunday in December: London is on UTC, India 5:30 ahead, Tokyo 9.
        for (text, title, copy, detail) in [
            ("3pm ist in london", "Sun 9:30 AM in London", "9:30 AM", "Sun 3:00 PM in Kolkata"),
            ("15:30 pst in ist", "Mon 5:00 AM in Kolkata", "5:00 AM", "Sun 3:30 PM in Los Angeles"),
            ("time in tokyo", "Sun 9:00 PM in Tokyo", "9:00 PM", "Now"),
            ("what's the time in asia/tokyo", "Sun 9:00 PM in Tokyo", "9:00 PM", "Now"),
            ("noon in utc", "Sun 12:00 PM in UTC", "12:00 PM", "Sun 12:00 PM here"),
        ] {
            let answer = convert(text, &utc(), NOW).unwrap_or_else(|| panic!("{text}"));
            assert_eq!((answer.title.as_str(), answer.copy.as_str(), answer.detail.as_str()), (title, copy, detail), "{text}");
        }
    }

    #[test]
    fn unknown_places_and_bare_numbers_are_no_times() {
        for text in ["time in nowhere", "3 in london", "3pm in here", "25:00 in london", "13pm in london"] {
            assert_eq!(convert(text, &utc(), NOW), None, "{text}");
        }
    }
}
