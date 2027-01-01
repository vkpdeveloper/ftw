use calm_types::action::Action;
use calm_types::bridge::Refused;
use calm_types::protocol::{CallPhase, CallState, Feature};
use calm_types::requests::{CallAnswer, CalllogList, ContactsSearch};
use calm_types::{PushEvent, View, WindowKind};
use calm_ui::testing::Live;
use rune::{Key, KeyEvent, Mods};
use serde_json::json;

use crate::{enter, has, reads_well, stage};

fn open() -> Live {
    let live = stage(View::Calls).open();
    live.host.forget();
    live
}

fn without(live: &mut Live, features: &[Feature]) {
    live.state(|snap| {
        if let Some(phone) = &mut snap.phone {
            phone.features.retain(|feature| !features.contains(feature));
        }
    });
}

#[test]
fn a_typed_number_is_dialled() {
    let mut live = open();
    live.key(KeyEvent { key: Key::Command('f'), mods: Mods { ctrl: true, cmd: true, ..Mods::default() } });
    live.settle();
    live.write("12");
    enter(&mut live);
    assert!(live.host.did("Dial").is_empty() && !has(&live, "dial"), "too short to be a number");
    live.write("3 45");
    enter(&mut live);
    let dialled = live.host.did("Dial");
    assert!(dialled.len() == 1 && dialled[0].contains("123 45"), "{dialled:?}");
    assert!(live.shows("Calling 123 45 on the phone"));
    live.host.on(|_, action| match action {
        Action::Dial { reply, .. } => {
            reply.send(Err(Refused { code: "denied".into(), msg: "no".into() }));
            None
        }
        other => Some(other),
    });
    live.press("dial");
    assert!(live.shows("Allow calls for CalmOS on the phone first"));
}

#[test]
fn a_contact_is_found_and_called() {
    let mut live = open();
    live.press("find");
    live.write("rahul");
    live.wait(std::time::Duration::from_millis(500));
    assert_eq!(live.host.asked::<ContactsSearch>().last().map(|asked| asked.q.clone()).as_deref(), Some("rahul"));
    live.press("contact-0-+91 22 4000 0002");
    let dialled = live.host.did("Dial");
    assert!(dialled.len() == 1 && dialled[0].contains("Rahul Mehta") && dialled[0].contains("+91 22 4000 0002"), "{dialled:?}");
}

#[test]
fn the_history_calls_and_texts_back() {
    let mut live = open();
    assert!(live.shows("Mom (2)"), "calls in a row are one");
    let key = |live: &Live, start: &str| {
        let keys = live.elements().into_iter().filter_map(|info| info.key);
        keys.into_iter().find(|key| key.starts_with(start)).expect("a row")
    };
    let (dial, text) = (key(&live, "dial-"), key(&live, "text-"));
    live.press(&dial);
    live.press(&text);
    assert!(live.host.did("Dial")[0].contains("+91 98000 00011"));
    assert!(live.host.did("TextBack")[0].contains("Mom"));
    live.press("calls-filter/Missed");
    assert!(live.shows("Mom (2)") && !live.shows("555 0100"));
}

#[test]
fn the_history_follows_the_phone_and_the_filter() {
    let mut live = open();
    live.press("calls-filter/Missed");
    let time = calm_logic::time::now();
    live.host.answer_json("calllog.list", move |_| {
        let missed = json!({ "callId": "c6", "number": "555 0199", "name": "Nora", "type": "missed", "time": time, "duration": 0 });
        let taken = json!({ "callId": "c7", "number": "555 0200", "type": "in", "time": time, "duration": 0 });
        Ok(json!({ "calls": [missed, taken] }))
    });
    live.push(WindowKind::Main, &PushEvent::Calllog);
    assert!(live.shows("Nora") && !live.shows("Mom") && !live.shows("555 0200"));
    live.press("calls-filter/All");
    assert!(live.shows("Nora") && live.shows("555 0200"));
}

#[test]
fn a_history_that_would_not_load_is_asked_for_again() {
    let stage = stage(View::Calls);
    stage.host.refuse::<CalllogList>("denied", "no");
    let mut live = stage.open();
    assert!(live.shows("Could not load call history") && live.shows("Turn on Call history in Settings > Computers on the phone."));
    live.host.hold::<CalllogList>();
    live.press("history-retry");
    assert!(live.shows("Trying again…"));
    live.host.answer_json("calllog.list", |_| Ok(json!({ "calls": [] })));
    live.host.release::<CalllogList>();
    live.settle();
    assert!(live.shows("No calls yet"));
}

#[test]
fn a_call_on_the_phone_shows_on_top() {
    let mut live = open();
    live.state(|snap| {
        if let Some(phone) = &mut snap.phone {
            phone.call = Some(CallState { state: CallPhase::Ringing, number: Some("555 0100".into()), name: None });
        }
    });
    live.host.refuse::<CallAnswer>("failed", "no");
    live.press("answer");
    assert!(live.shows("Incoming call") && live.shows("The phone could not do that"));
}

#[test]
fn what_shows_when_the_phone_shares_less() {
    let mut live = open();
    without(&mut live, &[Feature::Calls]);
    assert!(live.shows("Mom (2)") && !has(&live, "find"), "the history still shows");
    without(&mut live, &[Feature::Calllog]);
    assert!(live.shows("Calls are off on the phone"));
}

#[test]
fn a_screen_reader_can_use_calls() {
    reads_well(View::Calls);
}
