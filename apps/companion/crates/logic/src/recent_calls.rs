//! The few calls the phone's live state keeps at hand.

use calm_types::Millis;
use calm_types::bridge::RecentCall;

use crate::texts::same_number;

const KEEP: usize = 8;

/// Puts a call on top. A number shows once, at its latest time, and keeps the name it was last seen
/// with when this call has none.
pub fn add_recent(list: &mut Vec<RecentCall>, number: &str, name: Option<&str>, time: Millis) {
    let before = list.iter().position(|c| same_number(&c.number, number)).map(|at| list.remove(at));
    let name = name.filter(|name| !name.is_empty()).map(str::to_owned).or_else(|| before.and_then(|c| c.name));
    list.insert(0, RecentCall { number: number.to_owned(), name, time });
    list.truncate(KEEP);
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_number_that_calls_again_moves_to_the_top_once_keeping_its_name() {
        let mut list = vec![];
        add_recent(&mut list, "+91 98000 00011", Some("Mom"), 1);
        add_recent(&mut list, "555 0100", None, 2);
        add_recent(&mut list, "9800000011", None, 3);
        let shown: Vec<_> = list.iter().map(|c| (c.number.as_str(), c.name.as_deref(), c.time)).collect();
        assert_eq!(shown, [("9800000011", Some("Mom"), 3), ("555 0100", None, 2)]);
    }

    #[test]
    fn only_the_latest_eight_stay() {
        let mut list = vec![];
        for i in 0..12 {
            add_recent(&mut list, &(1000 + i).to_string(), None, i);
        }
        assert_eq!((list.len(), list[0].number.as_str()), (8, "1011"));
    }
}
