use calm_types::bar::{BarCall, BarThread};

use super::*;
use crate::Bar;
use crate::row::{Press, Pressed};
use crate::testing::{DAY, NOW, bar_data, contact, utc};

const FULL: [Feature; 6] = [Feature::Device, Feature::Calls, Feature::Contacts, Feature::Sms, Feature::Calllog, Feature::Notifications];
/// What the Play build lists: no texts, no call history.
const PLAY: [Feature; 4] = [Feature::Device, Feature::Calls, Feature::Contacts, Feature::Notifications];

fn data(features: &[Feature]) -> BarData {
    let reply = |key: &str, title: &str, senders: &[&str], ago| BarReplyable {
        key: key.into(),
        pkg: "com.chat".into(),
        app_name: "Chat".into(),
        title: title.into(),
        senders: senders.iter().map(|s| (*s).to_owned()).collect(),
        time: NOW - ago,
    };
    BarData {
        contacts: vec![
            contact("0", "Andrew Shah", &["+91 98450 11111"]),
            BarContact { starred: true, ..contact("1", "Anna Rao", &["+91 98450 22222", "098450 22222", "080 2222 3333"]) },
            BarContact { times: Some(40), last: Some(NOW - DAY), ..contact("2", "Mom", &["+91 98450 33333"]) },
            contact("3", "Momin Khan", &["+91 98450 44444"]),
            BarContact { times: Some(25), last: Some(NOW - 2 * DAY), ..contact("4", "Ankit", &["+91 98450 55555"]) },
            contact("5", "Sam Lee", &["+1 555 0100"]),
            contact("6", "Sam Howard", &["+1 555 0101"]),
        ],
        replies: vec![reply("k1", "Aabha", &[], 1000), reply("k2", "Family", &["Aabha", "Dad"], 2000), reply("k0", "Aabha", &[], 9000)],
        ..bar_data(features)
    }
}

fn find(data: &BarData, text: &str) -> Vec<Arc<PaletteRow>> {
    Bar::new(Arc::new(data.clone()), utc(), NOW).rows(text, NOW)
}

fn text(data: &BarData, rest: &str) -> Vec<PaletteRow> {
    text_rows(data, &contact_names(data), rest, NOW)
}

fn titles(rows: &[PaletteRow]) -> Vec<&str> {
    rows.iter().map(|r| r.title.as_str()).collect()
}

fn run(row: &PaletteRow) -> Option<&BarAction> {
    row.run().map(|r| &r.action)
}

fn sms(address: &str, body: &str, name: &str) -> BarAction {
    BarAction::Sms { address: address.into(), body: body.into(), name: Some(name.into()) }
}

#[test]
fn starred_and_often_called_contacts_come_first_among_equal_matches() {
    let data = data(&FULL);
    let an: Vec<_> = find(&data, "an").into_iter().filter(|r| r.kind == RowKind::Contact).map(|r| r.title.clone()).collect();
    let at = |name: &str| an.iter().position(|n| n == name).unwrap();
    assert!(at("Anna Rao") < at("Andrew Shah") && at("Ankit") < at("Andrew Shah"), "{an:?}");
    // A better match still wins.
    assert_eq!(find(&data, "momin")[0].id, "contact:3");
    assert!(data.contacts.iter().all(|c| contact_boost(c, NOW) <= 1.3));
}

#[test]
fn enter_calls_a_contact_alt_copies_and_tab_lists_every_number() {
    let contacts = |features: &[Feature]| {
        let data = data(features);
        let anna = contact_rows(&data, NOW).into_iter().find(|r| r.id == "contact:1");
        (anna, contact_sub_rows(&data.contacts[1], &data))
    };
    let copy = BarAction::Copy { text: "+91 98450 22222".into() };
    let (anna, below) = contacts(&FULL);
    let anna = anna.unwrap();
    assert_eq!(anna.press(Press::Enter), Pressed::Run(&dial("+91 98450 22222", Some("Anna Rao"))));
    assert_eq!(anna.press(Press::Alt), Pressed::Run(&copy));
    assert_eq!(anna.detail.as_deref(), Some("+91 98450 22222 and 2 more"));
    assert_eq!(
        titles(&below),
        [
            "Call +91 98450 22222",
            "Text Anna Rao",
            "Copy +91 98450 22222",
            "Call 098450 22222",
            "Copy 098450 22222",
            "Call 080 2222 3333",
            "Copy 080 2222 3333"
        ]
    );
    assert_eq!(below[1].press(Press::Enter), Pressed::Type("text Anna Rao "));

    // The Play build sends no texts.
    assert!(!titles(&contacts(&PLAY).1).contains(&"Text Anna Rao"));
    // A phone that takes no calls: contacts copy, and nothing offers a call.
    let (anna, below) = contacts(&[Feature::Contacts]);
    assert_eq!(run(&anna.unwrap()), Some(&copy));
    assert!(below.iter().all(|r| r.title.starts_with("Copy ")));
    assert!(!find(&data(&[Feature::Contacts]), "call mom").iter().any(|r| r.id.starts_with("q:call")));
    assert!(contacts(&[Feature::Calls]).0.is_none());
}

#[test]
fn call_dials_the_best_match() {
    let data = data(&FULL);
    let mom = find(&data, "call mom");
    assert_eq!((mom[0].title.as_str(), run(&mom[0])), ("Call Mom", Some(&dial("+91 98450 33333", Some("Mom")))));
    // Momin fits too: a second row, below.
    assert_eq!(mom[1].title, "Call Momin Khan");
    // A typo in a longer name still finds it.
    assert_eq!(find(&data, "call andrw")[0].title, "Call Andrew Shah");
    assert_eq!(run(&find(&data, "call +91 98450 12345")[0]), Some(&dial("+91 98450 12345", None)));
    assert!(!find(&data, "call zebra").iter().any(|r| r.id.starts_with("q:call")));
}

#[test]
fn one_person_who_fits_gets_the_text_with_one_enter() {
    let data = data(&FULL);
    let rows = find(&data, "text ankit on my way");
    assert_eq!((rows[0].title.as_str(), rows[0].detail.as_deref()), ("Text Ankit: on my way", Some("+91 98450 55555")));
    assert_eq!(run(&rows[0]), Some(&sms("+91 98450 55555", "on my way", "Ankit")));
    assert_eq!(rows.iter().filter(|r| r.id.starts_with("q:text")).count(), 1);
    // The words keep their own spacing and case; a typo in the name is fine.
    assert_eq!(run(&text(&data, "Ankit  Running LATE,  sorry!")[0]), Some(&sms("+91 98450 55555", "Running LATE,  sorry!", "Ankit")));
    assert_eq!(titles(&text(&data, "ankti hi")), ["Text Ankit: hi"]);
    // No words yet: Enter types the name, for the words to follow.
    assert_eq!(text(&data, "ankit")[0].press(Press::Enter), Pressed::Type("text Ankit "));
    // A number works without contacts.
    let nobody = BarData { contacts: vec![], ..data };
    assert_eq!(run(&text(&nobody, "+919845012345 hi there")[0]), Some(&sms("+919845012345", "hi there", "+919845012345")));
}

#[test]
fn a_text_that_could_go_to_two_people_never_picks_one() {
    const PICK: &str = "More than one person fits";
    let data = data(&FULL);
    let mom = find(&data, "text mom running late");
    assert_eq!(mom[0].press(Press::Enter), Pressed::Say("Pick one with the arrow keys, or type more of the name"));
    assert_eq!([&mom[1].title, &mom[2].title], ["Text Mom: running late", "Text Momin Khan: running late"]);
    // Words that could be part of a name keep both readings.
    assert_eq!(
        titles(&text(&data, "sam how are you")),
        [PICK, "Text Sam Howard: are you", "Text Sam Lee: how are you", "Text Sam Howard: how are you"]
    );
    // A whole name of two words settles it; the same number written twice is one row.
    let anna = text(&data, "anna rao see you at 6");
    assert_eq!(anna.iter().map(|r| r.detail.as_deref().unwrap()).collect::<Vec<_>>(), [PICK, "+91 98450 22222", "080 2222 3333"][1..]);
    assert_eq!(anna[0].title, "Text Anna Rao: see you at 6");
}

#[test]
fn a_text_to_nobody_says_so() {
    let rows = text(&data(&FULL), "zed hello");
    assert_eq!((titles(&rows), &rows[0].enter), (vec!["No contact called zed"], &Enter::Say));
    assert!(!find(&data(&PLAY), "text ankit hi").iter().any(|r| r.id.starts_with("q:text")));
}

#[test]
fn a_reply_goes_to_the_newest_notification_from_that_person() {
    let data = data(&FULL);
    let reply = |key: &str, text: &str, to: &str| BarAction::Reply { key: key.into(), text: text.into(), to: to.into() };
    for typed in ["reply dad on my way", "reply to dad on my way"] {
        let row = &find(&data, typed)[0];
        assert_eq!((row.title.as_str(), run(row)), ("Reply to Family: on my way", Some(&reply("k2", "on my way", "Family"))));
    }
    // A name in two conversations: a quiet row first, then the newest of each.
    let rows = reply_rows(&data, "aabha ok", &utc(), NOW);
    assert_eq!(rows[0].enter, Enter::Say);
    assert_eq!(rows[1..].iter().map(run).collect::<Vec<_>>(), [Some(&reply("k1", "ok", "Aabha")), Some(&reply("k2", "ok", "Family"))]);
    assert_eq!(titles(&reply_rows(&data, "zed hi", &utc(), NOW)), ["Nothing from zed to reply to"]);
    let none = BarData { replies: vec![], ..data };
    assert_eq!(titles(&reply_rows(&none, "aabha hi", &utc(), NOW)), ["No notifications to reply to right now"]);
}

#[test]
fn calls_lists_the_recent_ones() {
    let call = |number: &str, name: Option<&str>, kind, ago| BarCall {
        number: number.into(),
        name: name.map(str::to_owned),
        kind,
        time: NOW - ago,
    };
    let calls = vec![call("+91 98450 55555", Some("Ankit"), CallLogType::Missed, 1000), call("+1 555 0100", None, CallLogType::Out, 2000)];
    let rows: Vec<_> =
        find(&BarData { calls: calls.clone(), ..data(&FULL) }, "calls").into_iter().filter(|r| r.kind == RowKind::Call).collect();
    assert_eq!(rows.iter().map(|r| r.title.as_str()).collect::<Vec<_>>(), ["Ankit", "+1 555 0100"]);
    assert!(rows[0].detail.as_ref().unwrap().starts_with("Missed, "));
    assert_eq!(run(&rows[0]), Some(&dial("+91 98450 55555", Some("Ankit"))));
    assert!(call_rows(&BarData { calls, ..data(&PLAY) }, &utc(), NOW).is_empty());
}

#[test]
fn a_thread_is_found_by_its_last_words_and_opens_in_messages() {
    let thread = BarThread {
        thread_id: "7".into(),
        address: "+91 98450 22222".into(),
        name: Some("Anna Rao".into()),
        snippet: "dinner at 8?".into(),
        time: NOW - 1000,
        unread: true,
        group: None,
    };
    let threads = vec![thread];
    let rows = find(&BarData { threads: threads.clone(), ..data(&FULL) }, "dinner");
    let dinner = rows.iter().find(|r| r.kind == RowKind::Text).unwrap();
    let open = BarAction::Thread { thread_id: "7".into(), address: "+91 98450 22222".into(), name: Some("Anna Rao".into()) };
    assert_eq!((dinner.title.as_str(), run(dinner), dinner.typed()), ("Anna Rao", Some(&open), "text Anna Rao "));
    assert!(thread_rows(&BarData { threads, ..data(&PLAY) }, &utc(), NOW).is_empty());
}
