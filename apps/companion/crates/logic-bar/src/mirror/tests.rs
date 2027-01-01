use serde_json::json;

use super::*;
use crate::testing::{DAY, NOW, bar_data, utc};

const FEATURES: [Feature; 3] = [Feature::Device, Feature::Apps, Feature::Sync];

fn phone(features: &[Feature]) -> BarPhone {
    bar_data(features).phone.unwrap()
}

fn away() -> BarPhone {
    BarPhone { connected: false, ..phone(&[]) }
}

fn live(phone: &BarPhone) -> Live<'_> {
    Live {
        phone,
        device: None,
        deep: None,
        media: None,
        profile: None,
        otp: None,
        call: None,
        notifications: &[],
        tasks: &[],
        notes: &[],
        habits: &[],
    }
}

fn mirror(saved: Value) -> BarMirror {
    BarMirror::new(OsName::Darwin, utc(), &saved, true, NOW)
}

/// The phone answered `t` just now.
fn hear(mirror: &mut BarMirror, t: &str, params: Value, answer: Value) {
    mirror.answer("p1", t, &params, &answer, NOW, NOW);
}

fn contacts() -> Value {
    json!({ "rev": "r1", "contacts": [
        { "id": "1", "name": "Anna", "numbers": ["111", "  "], "starred": true, "timesContacted": 3 },
        { "id": "2", "name": "Mom", "numbers": ["222"], "starred": false, "lastContacted": NOW - 1000 },
        { "id": 3, "name": "Bad", "numbers": ["333"] },
        { "id": "4", "name": "No number", "numbers": [] },
    ] })
}

#[test]
fn one_message_for_a_burst_of_changes_and_none_when_nothing_changed() {
    let phone = phone(&FEATURES);
    let live = Some(live(&phone));
    let mut m = mirror(Value::Null);
    m.changed(NOW);
    m.changed(NOW + 100);
    assert_eq!(m.wake_at(true), Some(NOW + 250));
    assert!(m.due(live, None, NOW + 249).is_none());
    assert!(m.due(live, None, NOW + 250).is_some());
    assert_eq!(m.wake_at(true), None);
    m.changed(NOW + 300);
    assert!(m.due(live, None, NOW + 550).is_none());
    // The bar window just loaded: it gets what it needs whether or not it changed.
    assert_eq!(m.send_now(live, None, NOW + 600).phone.as_ref(), Some(&phone));
    hear(&mut m, "contacts.list", json!({}), contacts());
    assert_eq!(m.due(live, None, NOW + 900).map(|d| d.contacts.len()), Some(2));
}

#[test]
fn a_hidden_bar_gets_what_changed_once_as_it_opens() {
    let phone = phone(&FEATURES);
    let live = Some(live(&phone));
    let mut m = mirror(Value::Null);
    m.send_now(live, None, NOW);
    assert!(m.catch_up(live, None, NOW).is_none(), "nothing changed");
    hear(&mut m, "contacts.list", json!({}), contacts());
    m.state_came(Some("p1"), NOW);
    m.set_ringing(true, NOW);
    assert_eq!(m.wake_at(false), None);
    assert_eq!(m.catch_up(live, None, NOW + 1).map(|d| (d.contacts.len(), d.ringing)), Some((2, true)));
    assert!(m.catch_up(live, None, NOW + 1).is_none());
}

#[test]
fn a_hidden_bar_lets_go_at_once_of_what_is_gone() {
    let phone = phone(&FEATURES);
    let changes: [fn(&mut BarMirror); 5] = [
        |m| m.forget("p1", NOW),
        |m| m.state_came(Some("p2"), NOW),
        |m| m.state_came(None, NOW),
        |m| m.set_contacts_on(false, NOW),
        |m| m.clear_answers(NOW),
    ];
    for (at, change) in changes.into_iter().enumerate() {
        let mut m = mirror(Value::Null);
        hear(&mut m, "contacts.list", json!({}), contacts());
        m.send_now(Some(live(&phone)), None, NOW);
        change(&mut m);
        assert_eq!(m.wake_at(false), Some(NOW), "change {at}");
        assert!(m.due(None, None, NOW).unwrap().contacts.is_empty());
        m.state_came(None, NOW);
        assert_eq!(m.wake_at(false), None, "change {at}: once");
    }
}

#[test]
fn kept_answers_feed_the_rows() {
    let phone = phone(&FEATURES);
    let mut m = mirror(Value::Null);
    let photo = |id: &str, kind: &str, time: i64| json!({ "id": id, "kind": kind, "name": id, "time": time });
    hear(&mut m, "apps.list", json!({}), json!({ "apps": [{ "pkg": "com.x", "label": "X" }, { "pkg": 3 }] }));
    let chat = |id: &str, updated: i64| json!({ "id": id, "title": id, "updated": updated });
    hear(&mut m, "chats.list", json!({}), json!({ "chats": [chat("old", 1), chat("new", 2)] }));
    hear(&mut m, "photos.recent", json!({ "limit": 60 }), json!({ "photos": [photo("v", "video", 3), photo("p", "image", 2)] }));
    // A page further back says nothing about the newest photo.
    hear(&mut m, "photos.recent", json!({ "before": 5 }), json!({ "photos": [photo("q", "image", 1)] }));
    let minutes = |label: &str, minutes: f64| json!({ "pkg": label, "label": label, "minutes": minutes });
    let apps = [minutes("a", 5.0), minutes("b", 20.0), minutes("none", 0.0), minutes("c", 7.5), minutes("d", 1.0)];
    hear(&mut m, "screentime.days", json!({ "days": 1 }), json!({ "days": [{ "date": "2026-12-13", "apps": apps }] }));
    let task: SyncItem = serde_json::from_value(json!({ "id": "t1", "text": "Milk", "done": false, "more": 1 })).unwrap();

    let data = m.data(Some(Live { tasks: &[task], ..live(&phone) }), None, NOW);
    assert_eq!(data.apps, [PhoneApp { pkg: "com.x".into(), label: "X".into() }]);
    assert_eq!(data.chats.iter().map(|c| c.id.as_str()).collect::<Vec<_>>(), ["new", "old"]);
    assert_eq!(data.last_photo, Some(BarPhoto { id: "p".into(), name: "p".into(), time: 2 }));
    assert_eq!(data.tasks, [BarTask { id: "t1".into(), text: "Milk".into(), done: false, date: None }]);
    let time = data.screen_time.unwrap();
    assert_eq!((time.minutes, time.top.iter().map(|a| a.label.as_str()).collect::<Vec<_>>()), (33.5, vec!["b", "c", "a"]));
}

#[test]
fn what_the_phone_listed_is_remembered_for_when_it_is_away() {
    let mut m = mirror(Value::Null);
    m.features_came("p1", &FEATURES);
    assert!(m.take_save() && !m.take_save());
    m.features_came("p1", &FEATURES);
    assert!(!m.take_save(), "the same list again");
    // After a restart, away: the features come from the file, less any this version doesn't know.
    let mut saved = serde_json::to_value(m.file()).unwrap();
    saved["features"]["p1"].as_array_mut().unwrap().push(json!("teleport"));
    let data = mirror(saved).data(Some(live(&away())), None, NOW);
    assert_eq!(data.phone.unwrap().features, FEATURES);
}

#[test]
fn a_code_and_the_ringing_row_show_only_for_a_while() {
    let here = phone(&FEATURES);
    let otp = Otp { code: "123456".into(), app_name: "Bank".into(), time: NOW - 60_000 };
    let mut m = mirror(Value::Null);
    let with_code = Some(Live { otp: Some(&otp), ..live(&here) });
    assert!(m.data(with_code, None, NOW).otp.is_some());
    assert!(m.data(with_code, None, NOW + 11 * 60_000).otp.is_none());

    m.set_ringing(true, NOW);
    assert!(!m.data(Some(live(&away())), None, NOW).ringing);
    assert!(m.due(Some(live(&here)), None, NOW + 250).unwrap().ringing);
    // The row goes back by itself.
    assert_eq!(m.wake_at(true), Some(NOW + RING_SHOWN_MS));
    assert!(!m.due(Some(live(&here)), None, NOW + RING_SHOWN_MS).unwrap().ringing);
    assert_eq!(m.wake_at(true), None);
}

#[test]
fn picks_and_keys_are_saved_and_an_unpaired_phone_leaves_nothing() {
    let mut m = mirror(Value::Null);
    m.remember(&MemoryChange::Pick { id: "app:com.x".into(), prefix: "x".into(), at: NOW }, NOW);
    assert!(m.take_save());
    assert_eq!(m.file().memory.recent.iter().map(|r| r.id.as_str()).collect::<Vec<_>>(), ["app:com.x"]);
    m.remember(&MemoryChange::Pick { id: "q:calc".into(), prefix: "2+2".into(), at: NOW }, NOW);
    assert!(!m.take_save(), "nothing changed");

    let ring = json!({ "id": "cmd:ring", "title": "Ring my phone", "accelerator": "F6", "action": { "do": "ring", "on": true } });
    let mut keyed = mirror(json!({ "keys": [ring, { "nope": 1 }] }));
    assert_eq!(keyed.data(None, None, NOW).keys, BTreeMap::from([("cmd:ring".to_owned(), "F6".to_owned())]));
    keyed.set_keys(vec![], NOW);
    assert!(keyed.take_save() && keyed.keys().is_empty());

    hear(&mut m, "apps.list", json!({}), json!({ "apps": [{ "pkg": "com.x", "label": "X" }] }));
    hear(&mut m, "contacts.list", json!({}), contacts());
    m.features_came("p1", &FEATURES);
    m.forget("p1", NOW);
    assert!(m.file().features.is_empty());
    let data = m.data(Some(live(&away())), None, NOW);
    assert!(data.apps.is_empty() && data.contacts.is_empty());
}

#[test]
fn contacts_are_kept_with_their_revision_until_a_new_one() {
    let phone = phone(&[Feature::Contacts, Feature::Calls]);
    let mut m = mirror(Value::Null);
    let names = |m: &mut BarMirror| m.data(Some(live(&phone)), None, NOW).contacts.into_iter().map(|c| c.name).collect::<Vec<_>>();
    assert_eq!(m.contacts_rev("p1"), None);
    hear(&mut m, "contacts.list", json!({}), contacts());
    let kept = m.data(Some(live(&phone)), None, NOW).contacts;
    assert_eq!(
        (&kept[0].numbers, kept[0].starred, kept[0].times, kept[1].last),
        (&vec!["111".to_owned()], true, Some(3), Some(NOW - 1000))
    );
    hear(&mut m, "contacts.list", json!({ "rev": "r1" }), json!({ "rev": "r1", "unchanged": true }));
    assert_eq!(names(&mut m), ["Anna", "Mom"]);
    assert!(!m.contacts_stale("p1", Some("r1")) && m.contacts_stale("p1", Some("r2")) && m.contacts_stale("p1", None));
    let zed = json!({ "rev": "r2", "contacts": [{ "id": "9", "name": "Zed", "numbers": ["999"], "starred": false }] });
    hear(&mut m, "contacts.list", json!({ "rev": "r1" }), zed);
    assert_eq!(names(&mut m), ["Zed"]);
    assert_eq!(m.contacts_rev("p1"), Some("r2"));

    // The switch off drops them and keeps none that come later.
    m.set_contacts_on(false, NOW);
    hear(&mut m, "contacts.list", json!({}), contacts());
    assert!(names(&mut m).is_empty() && m.contacts_rev("p1").is_none() && !m.contacts_stale("p1", Some("r9")));
    m.set_contacts_on(true, NOW);
    assert!(names(&mut m).is_empty());

    hear(&mut m, "contacts.list", json!({}), contacts());
    m.clear_answers(NOW);
    assert_eq!(m.contacts_rev("p1"), None);
}

#[test]
fn past_the_cap_starred_and_often_called_contacts_stay_in_the_phones_order() {
    let person = |i: usize| PhoneContact {
        id: i.to_string(),
        name: format!("P{i}"),
        numbers: vec![i.to_string()],
        starred: i == 5002,
        times_contacted: Some(if i == 5001 { 9 } else { 0 }),
        last_contacted: None,
    };
    let kept = clean_contacts((0..5003).map(person).collect());
    assert_eq!(kept.len(), 5000);
    assert_eq!(kept[4997..].iter().map(|c| c.id.as_str()).collect::<Vec<_>>(), ["4997", "5001", "5002"]);
}

#[test]
fn the_glance_is_asked_again_after_a_minute_and_never_saved() {
    let mut m = mirror(Value::Null);
    assert!(m.glance_due("p1", NOW));
    hear(&mut m, "device.glance", json!({}), json!({ "nextAlarm": NOW + 1000, "battery": 50 }));
    let phone = phone(&[Feature::Glance]);
    let glance = m.data(Some(live(&phone)), None, NOW).glance;
    assert_eq!(glance, Some(BarGlance { next_alarm: Some(NOW + 1000), steps: None, at: NOW }));
    assert!(!m.glance_due("p1", NOW) && m.glance_due("p1", NOW + GLANCE_FRESH_MS + 1));
    assert!(!serde_json::to_string(m.file()).unwrap().contains("nextAlarm"));
}

#[test]
fn the_torch_is_as_system_run_last_said_only_while_connected() {
    let phone = phone(&[Feature::System]);
    let mut m = mirror(Value::Null);
    let torch = |m: &mut BarMirror, phone: &BarPhone, now| m.data(Some(live(phone)), None, now).torch;
    assert_eq!(torch(&mut m, &phone, NOW), None);
    hear(&mut m, "system.run", json!({}), json!({ "command": "torch_toggle", "message": "Torch on", "torch": true }));
    hear(&mut m, "system.run", json!({}), json!({ "command": "lock", "message": "Locked" }));
    assert_eq!(torch(&mut m, &phone, NOW), Some(true));
    assert_eq!(torch(&mut m, &away(), NOW), None);
    assert_eq!(torch(&mut m, &phone, NOW + TORCH_KNOWN_MS), None);
}

#[test]
fn as_of_starts_over_each_time_the_phone_says_how_it_is() {
    let mut m = mirror(Value::Null);
    m.device_came("p1", NOW);
    m.device_came("p1", NOW + 5000);
    assert_eq!(m.data(Some(live(&away())), None, NOW + 9000).device_at, NOW + 5000);
}

#[test]
fn calls_keep_the_newest_per_number_without_private_ones() {
    let mut m = mirror(Value::Null);
    let calls = json!({ "calls": [
        { "callId": "2", "number": "09845055555", "type": "in", "time": NOW - 5000, "duration": 60 },
        { "callId": "1", "number": "+91 98450 55555", "name": "Ankit", "type": "missed", "time": NOW - 1000, "duration": 0 },
        { "callId": "3", "number": "", "type": "in", "time": NOW - 100, "duration": 1, "hidden": true },
        { "callId": "4", "number": "+1 555 0100", "type": "out", "time": NOW - DAY, "duration": 9 },
    ] });
    let phone = phone(&[Feature::Calllog]);
    // Only a list from the newest call on.
    hear(&mut m, "calllog.list", json!({ "before": NOW }), calls.clone());
    assert!(m.data(Some(live(&phone)), None, NOW).calls.is_empty());
    hear(&mut m, "calllog.list", json!({ "limit": 200 }), calls);
    let kept = m.data(Some(live(&phone)), None, NOW).calls;
    let shown: Vec<_> = kept.iter().map(|c| (c.number.as_str(), c.name.as_deref(), c.kind)).collect();
    assert_eq!(shown, [("+91 98450 55555", Some("Ankit"), CallLogType::Missed), ("+1 555 0100", None, CallLogType::Out)]);
}

#[test]
fn threads_come_newest_first_with_a_groups_names() {
    let mut m = mirror(Value::Null);
    let threads = json!({ "threads": [
        { "threadId": "7", "address": "+91 98450 22222", "name": "Anna Rao", "snippet": "dinner at 8?", "time": NOW - 1000, "unread": true },
        { "threadId": 8, "address": "+1 555 0100", "snippet": "ok", "time": NOW, "unread": false, "group": true, "names": ["Sam Lee", "Mom"] },
    ] });
    hear(&mut m, "sms.threads", json!({ "limit": 60 }), threads);
    let kept = m.data(Some(live(&phone(&[Feature::Sms]))), None, NOW).threads;
    let shown: Vec<_> = kept.iter().map(|t| (t.thread_id.as_str(), t.name.as_deref())).collect();
    assert_eq!(shown, [("8", Some("Sam Lee, Mom")), ("7", Some("Anna Rao"))]);
}

#[test]
fn notifications_that_take_a_reply_come_newest_first_with_who_wrote() {
    let notif = |key: &str, time: i64, can_reply: bool, senders: &[&str]| -> Arc<Notif> {
        let messages: Vec<_> = senders.iter().map(|s| json!({ "sender": s, "text": "", "time": 1 })).collect();
        let raw = json!({ "key": key, "pkg": "a", "appName": "A", "title": key, "text": "", "time": time, "canReply": can_reply, "messages": messages });
        Arc::new(serde_json::from_value(raw).unwrap())
    };
    let shade = [notif("old", 1, true, &["Dad", "", "Aabha", "Dad"]), notif("news", 3, false, &[]), notif("new", 2, true, &[])];
    let phone = phone(&[]);
    let data = mirror(Value::Null).data(Some(Live { notifications: &shade, ..live(&phone) }), None, NOW);
    let shown: Vec<_> = data.replies.iter().map(|r| (r.key.as_str(), r.senders.join(" "))).collect();
    assert_eq!((data.notifications, shown), (3, vec![("new", String::new()), ("old", "Dad Aabha".to_owned())]));
}
