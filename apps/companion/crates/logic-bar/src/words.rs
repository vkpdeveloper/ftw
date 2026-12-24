//! Small pieces of row wording: lengths, ages, days, sizes and folders.

use calm_types::Millis;

use crate::clock::clock_text;
use crate::here::{Here, days_between, weekday_name};
use crate::textmatch::clip;

const MINUTE: f64 = 60_000.0;

/// The parts that say something, with commas between.
pub(crate) fn join<const N: usize>(parts: [Option<String>; N]) -> String {
    parts.into_iter().flatten().filter(|p| !p.is_empty()).collect::<Vec<_>>().join(", ")
}

/// Text for a second line, or none for an empty one.
pub(crate) fn some_text(text: String) -> Option<String> {
    (!text.is_empty()).then_some(text)
}

/// "as of 12 min ago", for a value read while the phone was here.
pub fn as_of(at: Millis, now: Millis) -> String {
    if at == 0 {
        return String::new();
    }
    let minutes = ((now - at) as f64 / MINUTE).round();
    let hours = (minutes / 60.0).round();
    if minutes < 1.0 {
        "as of just now".to_owned()
    } else if minutes < 60.0 {
        format!("as of {minutes} min ago")
    } else if hours < 24.0 {
        format!("as of {hours} h ago")
    } else {
        "as of a while ago".to_owned()
    }
}

/// "45 min", "2 h", "2 h 5 min".
pub fn minutes_text(minutes: f64) -> String {
    let all = minutes.round() as i64;
    match (all / 60, all % 60) {
        _ if all < 60 => format!("{all} min"),
        (h, 0) => format!("{h} h"),
        (h, m) => format!("{h} h {m} min"),
    }
}

/// A letter for rows with no picture yet.
pub fn letter_of(label: &str) -> String {
    label.trim().chars().next().unwrap_or('?').to_uppercase().collect()
}

/// When an alarm rings: "6:45 AM", "tomorrow 6:45 AM", "Mon 6:45 AM", "12 Jan 6:45 AM".
pub fn alarm_when(at: Millis, now: Millis, here: &Here) -> String {
    let when = here.wall(at);
    let time = clock_text(when.hour(), when.minute(), here.locale.hour12);
    match days_between(here.wall(now).date(), when.date()) {
        ..=0 => time,
        1 => format!("tomorrow {time}"),
        2..=6 => format!("{} {time}", weekday_name(when.weekday())),
        _ => format!("{} {time}", here.locale.day_month(when.date())),
    }
}

/// When something happened: "9:40 AM", "yesterday 9:40 AM", "Mon 9:40 AM", "12 Jan".
pub fn past_when(at: Millis, now: Millis, here: &Here) -> String {
    let when = here.wall(at);
    let time = clock_text(when.hour(), when.minute(), here.locale.hour12);
    match days_between(when.date(), here.wall(now).date()) {
        ..=0 => time,
        1 => format!("yesterday {time}"),
        2..=6 => format!("{} {time}", weekday_name(when.weekday())),
        _ => here.locale.day_month(when.date()),
    }
}

pub(crate) fn size_text(bytes: u64) -> String {
    if bytes < 1024 {
        return format!("{bytes} B");
    }
    let mut value = bytes as f64 / 1024.0;
    let mut unit = "KB";
    for next in ["MB", "GB", "TB"] {
        if value < 1024.0 {
            break;
        }
        value /= 1024.0;
        unit = next;
    }
    if value < 10.0 { format!("{value:.1} {unit}") } else { format!("{} {unit}", value.round()) }
}

/// "Download" for /storage/emulated/0/Download/a.pdf; the card's name and folder for others.
pub fn phone_folder_text(path: &str) -> String {
    let parent = path.rsplit_once('/').map_or("", |(parent, _)| parent);
    let Some(inside) = parent.strip_prefix("/storage/") else { return if parent.is_empty() { "/" } else { parent }.to_owned() };
    let own = inside.strip_prefix("emulated/").map(|rest| rest.split_once('/').unwrap_or((rest, "")));
    match own {
        Some((user, folder)) if !user.is_empty() && user.bytes().all(|b| b.is_ascii_digit()) => {
            if folder.is_empty() { "Phone storage" } else { folder }.to_owned()
        }
        _ => inside.to_owned(),
    }
}

/// The first line with something on it, for a title.
pub(crate) fn first_line(text: &str) -> &str {
    clip(text.split('\n').map(str::trim).find(|l| !l.is_empty()).unwrap_or_default(), 120)
}

/// Phones write one number many ways (+91 98450 12345, 09845012345): the last 10 digits say which.
pub fn number_key(number: &str) -> String {
    let digits: String = number.chars().filter(char::is_ascii_digit).collect();
    digits[digits.len().saturating_sub(10)..].to_owned()
}
