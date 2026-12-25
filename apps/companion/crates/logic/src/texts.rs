//! Text conversations: who is in them and what can be attached.

use calm_types::protocol::{SmsMessage, SmsThread};

/// Phones format the same number many ways (+91 98000 00011, 9800000011), so the last 10 digits stand for it.
pub fn number_key(number: &str) -> String {
    let digits: String = number.chars().filter(char::is_ascii_digit).collect();
    digits[digits.len().saturating_sub(10)..].to_owned()
}

pub fn same_number(a: &str, b: &str) -> bool {
    number_key(a) == number_key(b)
}

fn or<'a>(name: Option<&'a String>, address: &'a str) -> &'a str {
    name.filter(|name| !name.is_empty()).map_or(address, String::as_str)
}

/// Everyone in a thread, as names where the phone knows them.
pub fn thread_people(thread: &SmsThread) -> Vec<&str> {
    match thread.addresses.as_deref() {
        None | Some([]) => vec![or(thread.name.as_ref(), &thread.address)],
        Some([one]) => vec![or(thread.name.as_ref(), one)],
        Some(all) => all.iter().enumerate().map(|(i, address)| or(thread.names.as_ref().and_then(|names| names.get(i)), address)).collect(),
    }
}

/// "Asha, Ben and 3 others" for a group, the name or number otherwise.
pub fn thread_title(thread: &SmsThread) -> String {
    let people = thread_people(thread);
    if people.len() <= 3 { people.join(", ") } else { format!("{} and {} others", people[..2].join(", "), people.len() - 2) }
}

/// Numbers typed into the To field, split on commas and semicolons.
pub fn split_addresses(text: &str) -> Vec<String> {
    text.split([',', ';']).map(str::trim).filter(|part| !part.is_empty()).map(str::to_owned).collect()
}

/// A message's sender in a group conversation, where each incoming text needs a name.
pub fn sender_of(message: &SmsMessage) -> &str {
    or(message.name.as_ref(), &message.address)
}

/// Picture texts the phone can send: the ones it can shrink to fit, plus small files it sends as they are.
pub const PICTURE_TYPES: [&str; 7] = [".jpg", ".jpeg", ".png", ".gif", ".webp", ".heic", ".heif"];

pub fn is_picture(path: &str) -> bool {
    let path = path.to_lowercase();
    PICTURE_TYPES.iter().any(|ending| path.ends_with(ending))
}

/// At most this many attachments in one picture text, as the phone allows.
pub const MAX_ATTACHMENTS: usize = 10;

#[cfg(test)]
mod tests {
    use super::*;

    fn thread(name: Option<&str>, addresses: &[&str], names: &[&str]) -> SmsThread {
        let own = |list: &[&str]| Some(list.iter().map(|s| (*s).to_owned()).collect());
        SmsThread {
            thread_id: "1".into(),
            address: "555 0100".into(),
            name: name.map(str::to_owned),
            snippet: String::new(),
            time: 0,
            unread: false,
            addresses: own(addresses),
            names: own(names),
            group: None,
        }
    }

    #[test]
    fn a_thread_shows_names_where_known_and_numbers_otherwise() {
        assert_eq!(thread_title(&thread(Some("Ben"), &[], &[])), "Ben");
        assert_eq!(thread_title(&thread(None, &[], &[])), "555 0100");
        assert_eq!(thread_title(&thread(None, &["1", "2", "3"], &["Asha", "", "Ben"])), "Asha, 2, Ben");
        assert_eq!(thread_title(&thread(None, &["1", "2", "3", "4", "5"], &["Asha", "Ben"])), "Asha, Ben and 3 others");
    }

    #[test]
    fn the_to_field_takes_several_numbers() {
        assert_eq!(split_addresses(" 555 0100, 9800000011;; +1 202 "), ["555 0100", "9800000011", "+1 202"]);
        assert!(split_addresses("").is_empty());
    }

    #[test]
    fn numbers_match_however_they_are_written() {
        assert!(same_number("+91 98000 00011", "9800000011"));
        assert!(!same_number("555 0100", "555 0101"));
    }

    #[test]
    fn pictures_are_told_by_their_ending_in_any_case() {
        assert!(is_picture("/tmp/IMG_1.JPG"));
        assert!(!is_picture("/tmp/notes.pdf"));
    }
}
