//! Call history as rows under days.

use calm_types::Millis;
use calm_types::protocol::{CallLogEntry, CallLogType};

use crate::format::{day_label, duration_label};
use crate::texts::same_number;
use crate::time::local;

/// One row in call history: calls in a row with the same number and outcome show once, with a count.
#[derive(Clone, Debug, PartialEq, Hash)]
pub struct CallRow {
    pub key: String,
    pub number: String,
    pub name: Option<String>,
    pub hidden: bool,
    pub kind: CallLogType,
    pub video: bool,
    /// When the newest call in the row was: "9:05 PM".
    pub at: String,
    pub duration: i64,
    pub count: usize,
    /// A missed call in the row that nobody has looked at yet.
    pub fresh: bool,
}

#[derive(Clone, Debug, PartialEq)]
pub struct CallDay {
    pub day: String,
    pub rows: Vec<CallRow>,
}

/// "Missed", "Outgoing video, 4:12". A call that was never picked up has no length to show.
pub fn call_line(kind: CallLogType, video: bool, duration: i64) -> String {
    let label = match kind {
        CallLogType::In => "Incoming",
        CallLogType::Out => "Outgoing",
        CallLogType::Missed => "Missed",
        CallLogType::Rejected => "Declined",
        CallLogType::Blocked => "Blocked",
        CallLogType::Voicemail => "Voicemail",
    };
    let video = if video { " video" } else { "" };
    if matches!(kind, CallLogType::In | CallLogType::Out) && duration > 0 {
        format!("{label}{video}, {}", duration_label(duration))
    } else {
        format!("{label}{video}")
    }
}

pub fn call_title<'a>(name: Option<&'a str>, number: &'a str, hidden: bool) -> &'a str {
    match name {
        Some(name) if !name.is_empty() => name,
        _ if hidden || number.is_empty() => "Private number",
        _ => number,
    }
}

/// Missed and declined calls are the ones a person may want to return.
pub fn is_missed(kind: CallLogType) -> bool {
    matches!(kind, CallLogType::Missed | CallLogType::Rejected)
}

/// Newest first, grouped by day, with back-to-back calls from one number and outcome joined.
pub fn group_calls<'a>(calls: impl IntoIterator<Item = &'a CallLogEntry>, now: Millis) -> Vec<CallDay> {
    let mut sorted: Vec<_> = calls.into_iter().collect();
    sorted.sort_by_key(|call| std::cmp::Reverse(call.time));
    let mut days: Vec<CallDay> = Vec::new();
    for call in sorted {
        let day = day_label(call.time, now);
        if days.last().is_none_or(|last| last.day != day) {
            days.push(CallDay { day, rows: Vec::new() });
        }
        let rows = &mut days.last_mut().expect("a day was just added").rows;
        let hidden = call.hidden == Some(true) || call.number.is_empty();
        let video = call.video == Some(true);
        let fresh = call.new == Some(true);
        let name = call.name.clone().filter(|name| !name.is_empty());
        let same = rows.last_mut().filter(|row| {
            row.kind == call.kind && row.video == video && row.hidden == hidden && (hidden || same_number(&row.number, &call.number))
        });
        if let Some(row) = same {
            row.count += 1;
            row.fresh |= fresh;
            row.name = row.name.take().or(name);
            continue;
        }
        rows.push(CallRow {
            key: call.call_id.clone(),
            number: call.number.clone(),
            name,
            hidden,
            kind: call.kind,
            video,
            at: local().hour_minute(call.time),
            duration: call.duration,
            count: 1,
            fresh,
        });
    }
    days
}

/// The line under the dial field about call history: none while it shows, how to turn it on when it
/// is only off, and why it can't show when the phone's build can't read the call log (Play).
pub fn call_history_note(has_log: bool, log_shared: bool) -> Option<&'static str> {
    match (has_log, log_shared) {
        (true, _) => None,
        (_, true) => Some("To see all your calls here, turn on Settings > Computers > Call history on the phone."),
        _ => Some("This phone's version of CalmOS can't read the call log, so call history isn't shown here."),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::time::fix;
    use CallLogType::*;

    #[test]
    fn a_line_says_what_happened_and_how_long_when_picked_up() {
        assert_eq!(call_line(Missed, false, 0), "Missed");
        assert_eq!(call_line(Missed, false, 9000), "Missed");
        assert_eq!(call_line(Out, false, 252_000), "Outgoing, 4:12");
        assert_eq!(call_line(In, true, 45_000), "Incoming video, 0:45");
        assert_eq!(call_line(Rejected, false, 0), "Declined");
    }

    #[test]
    fn a_private_number_has_a_title_even_with_nothing_to_show() {
        assert_eq!(call_title(Some("Mom"), "9800000011", false), "Mom");
        assert_eq!(call_title(None, "", true), "Private number");
        assert_eq!(call_title(Some(""), "555 0100", false), "555 0100");
    }

    #[test]
    fn calls_group_by_day_and_back_to_back_ones_from_one_number_join() {
        let _fixed = fix("en-US", "Asia/Kolkata");
        let at = |day, hour| local().moment(2026, 11, day, hour, 0);
        let call = |id: &str, number: &str, kind, time| CallLogEntry {
            call_id: id.into(),
            number: number.into(),
            name: None,
            kind,
            time,
            duration: 0,
            new: None,
            hidden: None,
            video: None,
        };
        let calls = [
            call("5", "", Missed, at(10, 8)),
            CallLogEntry { hidden: Some(true), ..call("6", "", Missed, at(10, 7)) },
            call("1", "+91 98000 00011", Missed, at(11, 20)),
            CallLogEntry { new: Some(true), name: Some("Mom".into()), ..call("2", "9800000011", Missed, at(11, 19)) },
            call("3", "9800000011", In, at(11, 18)),
            call("4", "555 0100", Out, at(10, 9)),
        ];
        let days = group_calls(&calls, at(11, 21));
        let rows: Vec<Vec<_>> =
            days.iter().map(|day| day.rows.iter().map(|r| (r.key.as_str(), r.count, r.fresh, r.hidden)).collect()).collect();
        assert_eq!(days.iter().map(|day| day.day.as_str()).collect::<Vec<_>>(), ["Today", "Yesterday"]);
        assert_eq!(rows, [[("1", 2, true, false), ("3", 1, false, false)], [("4", 1, false, false), ("5", 2, false, true)]]);
        assert_eq!(days[0].rows[0].name.as_deref(), Some("Mom"));
        assert_eq!(days[0].rows[0].at, "8:00 PM", "the newest of them");
    }
}
