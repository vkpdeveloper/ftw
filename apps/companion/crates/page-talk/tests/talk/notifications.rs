use std::sync::Arc;
use std::time::Duration;

use calm_types::action::Sent;
use calm_types::protocol::Notif;
use calm_types::{PushEvent, View};
use calm_ui::testing::Live;
use rune::Key;

use crate::common::*;

fn cards(live: &Live) -> Vec<String> {
    places(live, "notif-n").into_iter().map(|(key, _)| key["notif-".len()..].to_owned()).collect()
}

fn undo(live: &mut Live) {
    live.try_click_by_role("button", "Undo").expect("the toast's Undo");
    live.settle();
}

/// Three from one app, the way a chat app floods.
fn flooded() -> Live {
    let more = |snap: &mut calm_types::Snapshot| {
        let notifs = &mut snap.phone.as_mut().unwrap().notifications;
        let one = Notif { time: notifs[0].time - 1, key: "n5".into(), ..(*notifs[0]).clone() };
        let two = Notif { time: one.time - 1, key: "n6".into(), ..one.clone() };
        notifs.extend([Arc::new(one), Arc::new(two)]);
    };
    notifications().snap(more).open()
}

#[test]
fn a_dismissed_one_goes_at_once_and_reaches_the_phone_after_the_undo() {
    let mut live = notifications().open();
    assert_eq!(cards(&live), ["n1", "n2", "n3", "n4"]);
    live.press("notif-n2/dismiss");
    assert_eq!(cards(&live), ["n1", "n3", "n4"]);
    assert!(live.shows("Dismissed Gmail"));
    undo(&mut live);
    assert_eq!(cards(&live), ["n1", "n2", "n3", "n4"]);
    live.wait(Duration::from_secs(10));
    assert!(live.host.did("NotifDismiss").is_empty());

    // Leaving the page does not lose it.
    live.press("notif-n2/dismiss");
    live.press("page-messages");
    live.wait(Duration::from_secs(10));
    assert_eq!(live.host.did("NotifDismiss"), [r#"NotifDismiss { key: "n2" }"#]);
}

#[test]
fn an_apps_stack_and_all_of_them_clear_together() {
    let mut live = flooded();
    assert_eq!(cards(&live), ["n1", "n5", "n6", "n2", "n3", "n4"], "one app's stand together");
    live.press("clear-app");
    assert!(live.shows("Cleared 3 from WhatsApp"));
    assert_eq!(cards(&live), ["n2", "n3", "n4"]);
    live.press("clear-all");
    assert!(live.shows("Cleared 3 notifications on the phone") && live.shows("Nothing on your phone right now"));
    live.wait(Duration::from_secs(10));
    assert_eq!(live.host.did("NotifDismiss").len(), 6);
}

#[test]
fn the_keyboard_picks_opens_and_dismisses() {
    let stage = notifications();
    keep(&stage.host, vec![kept("h1", GMAIL, "Hello", "Words", stage.now)]);
    let mut live = stage.open();
    press_key(&mut live, Key::Down);
    press_key(&mut live, Key::Down);
    press_key(&mut live, Key::Delete);
    assert_eq!(cards(&live), ["n1", "n3", "n4"]);
    // The next one is picked now, and Return answers a chat.
    press_key(&mut live, Key::Down);
    press_key(&mut live, Key::Backspace);
    assert_eq!(cards(&live), ["n1", "n3"]);
    press_key(&mut live, Key::Escape);
    press_key(&mut live, Key::Delete);
    assert_eq!(cards(&live), ["n1", "n3"], "nothing is picked");
    press_key(&mut live, Key::Down);
    press_key(&mut live, Key::Enter);
    let did = live.host.did("NotifOpen").len() + usize::from(focused(&live).as_deref() == Some("reply-n1"));
    assert_eq!(did, 1, "{:?}", live.host.seen());
    command(&mut live, 'f');
    assert_eq!(focused(&live).as_deref(), Some("find"), "the Find key goes to the history");
}

#[test]
fn a_reply_goes_waits_or_stays() {
    let mut live = notifications().open();
    let answer = |live: &mut Live| {
        live.press("notif-n1/reply");
        assert_eq!(focused(live).as_deref(), Some("reply-n1"));
        live.write("Yes!");
        press_key(live, Key::Enter);
    };
    answer(&mut live);
    let went = live.host.did("ReplySend");
    assert!(went.len() == 1 && went[0].contains(r#"key: "n1", text: "Yes!""#), "{went:?}");
    assert!(live.shows("Sent") && !has(&live, "reply-n1"));

    replies(&live.host, Err("It is gone"));
    answer(&mut live);
    assert!(live.shows("It is gone") && live.shows("Yes!"), "the words are still there");
    assert!(has(&live, "reply-n1"));

    let mut live = notifications().open();
    replies(&live.host, Ok(Sent::Held));
    answer(&mut live);
    assert!(!live.shows("Sent") && !has(&live, "reply-n1"));
}

#[test]
fn picked_in_a_banner_one_is_marked_for_a_moment() {
    let mut live = messages().open();
    live.push(MAIN, &PushEvent::NotifFocus { key: "n4".into(), reply: true });
    assert_eq!(live.state.view, View::Notifications);
    assert_eq!(focused(&live).as_deref(), Some("reply-n4"));
    let card = live.rt.elements().into_iter().find(|el| el.key.as_deref() == Some("notif-n4")).unwrap().rect;
    assert!(card[1] > 0.0 && card[1] + card[3] < 740.0, "it is in view: {card:?}");
    // From History it goes back to the phone's list.
    live.rt.wheel(540.0, 300.0, 4000.0);
    live.settle();
    live.press("History");
    live.push(MAIN, &PushEvent::NotifFocus { key: "n2".into(), reply: true });
    assert!(has(&live, "notif-n2") && !has(&live, "reply-n2"), "that one takes no reply");
}

#[test]
fn an_apps_banners_stop_and_come_back() {
    let mut live = notifications().open();
    let (x, y) = live.find("notif-n3").unwrap();
    live.rt.secondary_down(x, y);
    live.rt.secondary_up(x, y);
    live.settle();
    live.try_click_by_role("menuitem", "Stop banners from Calendar on this computer").unwrap();
    live.settle();
    assert!(live.shows("Banners from Calendar stopped"));
    undo(&mut live);
    let did = live.host.did("MuteBanners");
    assert!(did.len() == 2 && did[0].contains("on: true") && did[1].contains("on: false"), "{did:?}");
}

#[test]
fn away_it_is_only_read() {
    let mut live = notifications().away().open();
    assert!(live.shows("is away") && !has(&live, "dismiss") && !has(&live, "clear-all") && !has(&live, "reply"));
    press_key(&mut live, Key::Down);
    press_key(&mut live, Key::Delete);
    assert_eq!(cards(&live).len(), 4);
}

#[test]
fn reads_well_to_a_screen_reader() {
    let mut live = flooded();
    audit(&mut live);
    live.press("notif-n1/reply");
    audit(&mut live);
}
