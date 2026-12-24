use std::time::Duration;

use calm_types::action::{Action, SentAs};
use calm_types::bridge::Refused;
use calm_types::protocol::{CallPhase, CallState, DeepState, MediaAction, Otp, ShotMode};
use calm_types::requests::{CallAnswer, CallDecline, DeepEnd, DeepStart, DndSet, FindRing, MediaControl};
use calm_types::{Snapshot, View};
use calm_ui::testing::{Live, Stage};
use calm_ui::{Look, Ui};
use rune::{Cx, El, el};

use crate::{enter, has, reads_well, stage};

fn open() -> Live {
    let live = stage(View::Home).size(1080.0, 1100.0).open();
    live.host.forget();
    live
}

fn call(snap: &mut Snapshot, state: CallPhase) {
    if let Some(phone) = &mut snap.phone {
        phone.call = Some(CallState { state, number: Some("555 0100".into()), name: Some("Mom".into()) });
    }
}

#[test]
fn replying_to_a_notification() {
    let mut live = open();
    live.press("reply-com.whatsapp");
    live.write("On my way");
    live.press("cancel-com.whatsapp");
    assert!(!has(&live, "send-com.whatsapp"));
    live.press("reply-com.whatsapp");
    assert!(live.shows("On my way"), "a draft waits");

    // The phone refuses it, then takes it.
    live.host.on({
        let mut refused = false;
        move |_, action| match action {
            Action::ReplySend { reply, .. } if !std::mem::replace(&mut refused, true) => {
                reply.send(Err(Refused { code: "gone".into(), msg: "That notification is gone".into() }));
                None
            }
            other => Some(other),
        }
    });
    enter(&mut live);
    assert!(live.shows("On my way") && !live.shows("Sent"));
    live.press("send-com.whatsapp");
    let sent = live.host.did("ReplySend");
    assert!(sent.len() == 2 && sent[1].contains("n1") && sent[1].contains("On my way"), "{sent:?}");
    assert!(live.shows("Sent") && !has(&live, "send-com.whatsapp"));
}

#[test]
fn the_notifications_open_on_their_page() {
    for key in ["open-all", "open-com.whatsapp"] {
        let mut live = open();
        live.press(key);
        assert_eq!(live.state.view, View::Notifications, "{key}");
    }
}

#[test]
fn a_code_is_copied_again() {
    let mut live = stage(View::Home)
        .snap(|snap| {
            let time = snap.phones[0].last_seen.unwrap_or_default();
            if let Some(phone) = &mut snap.phone {
                phone.otp = Some(Otp { code: "482913".into(), app_name: "HDFC Bank".into(), time });
            }
        })
        .open();
    live.press("copy-code");
    assert!(live.shows("Copied"));
    live.wait(Duration::from_secs(5));
    assert!(!live.shows("Copied") && live.shows("482913"));
}

#[test]
fn a_call_is_answered_then_ended() {
    let mut live = open();
    live.state(|snap| call(snap, CallPhase::Ringing));
    assert!(live.shows("Mom is calling"));
    live.host.hold::<CallAnswer>();
    live.press("answer");
    live.press("answer");
    assert_eq!(live.host.asked::<CallAnswer>().len(), 1, "one press is enough");
    live.host.release::<CallAnswer>();
    live.settle();
    live.state(|snap| call(snap, CallPhase::Active));
    assert!(live.shows("On a call with Mom"));
    live.press("end-call");
    assert_eq!(live.host.asked::<CallDecline>().len(), 1);
}

#[test]
fn find_phone_rings_until_it_is_stopped() {
    let mut live = open();
    live.press("ring");
    assert!(live.shows("Stop ringing"));
    live.press("ring");
    let on: Vec<bool> = live.host.asked::<FindRing>().iter().map(|asked| asked.on).collect();
    assert_eq!(on, [true, false]);
    live.host.refuse::<FindRing>("failed", "Not now");
    live.press("ring");
    assert!(live.shows("Find phone") && !live.shows("Stop ringing"));
}

#[test]
fn music_and_quiet() {
    let mut live = open();
    live.press("media-play");
    live.press("dnd");
    assert_eq!(live.host.asked::<MediaControl>(), [MediaControl { action: MediaAction::Pause }]);
    assert_eq!(live.host.asked::<DndSet>(), [DndSet { on: true }]);
}

#[test]
fn deep_mode_starts_and_ends() {
    let mut live = open();
    live.press("deep-goal");
    live.write(" Write the report ");
    live.press("deep-length/50 min");
    live.press("deep-start");
    assert_eq!(live.host.asked::<DeepStart>(), [DeepStart { goal: Some("Write the report".into()), minutes: 50 }]);
    live.state(|snap| {
        let ends_at = snap.phones[0].last_seen.map(|now| now + 50 * 60_000);
        if let Some(phone) = &mut snap.phone {
            phone.deep = Some(DeepState { active: true, goal: Some("Write the report".into()), ends_at, started_at: None });
        }
    });
    assert!(live.shows("Write the report"));
    live.press("deep-end");
    assert_eq!(live.host.asked::<DeepEnd>().len(), 1);
}

#[test]
fn text_goes_to_the_phone() {
    let mut live = open();
    live.press("send-field");
    live.write("https://calmos.app");
    live.host.on(|_, action| match action {
        Action::SendText { text, reply } => {
            assert_eq!(text, "https://calmos.app");
            reply.send(SentAs::Link);
            None
        }
        other => Some(other),
    });
    enter(&mut live);
    assert!(live.shows("Opened on the phone") && !live.shows("https://calmos.app"));
}

#[test]
fn one_picture_at_a_time() {
    let mut live = open();
    let mut waiting = Vec::new();
    live.host.on(move |_, action| match action {
        Action::CameraShot { mode, reply } => {
            assert_eq!(mode, ShotMode::Photo);
            waiting.push(reply);
            None
        }
        other => Some(other),
    });
    live.press("take-photo");
    assert!(live.shows("Take the photo on your phone") && live.shows("Waiting for the phone"));
    live.press("scan");
    assert!(live.shows("The phone is still waiting for the last one"));
}

#[test]
fn away_only_trying_again_works() {
    let mut live = stage(View::Home).away().open();
    live.host.forget();
    for key in ["dnd", "send-text", "take-photo", "webcam"] {
        if has(&live, key) {
            live.press(key);
        }
    }
    let asked = |live: &Live| {
        live.host.seen().into_iter().map(|seen| seen.action).filter(|action| !action.starts_with("Image")).collect::<Vec<_>>()
    };
    assert_eq!(asked(&live), Vec::<String>::new());
    live.press("try-now");
    assert_eq!(asked(&live), ["TryNow"]);
}

#[test]
fn without_a_phone_home_is_for_pairing() {
    let live = stage(View::Home).no_phone().open();
    assert!(live.shows("Pair a phone") && !has(&live, "phone-card"));
}

#[test]
fn the_phone_as_a_remote_in_settings() {
    fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
        let look: Look = ui.look(cx);
        el().w(600.0).child(calm_page_day::phone_control(ui, look))
    }
    let mut live = Stage::window(view)
        .snap(|snap| {
            snap.nearby.state = calm_types::bridge::NearbyKind::Listening;
            snap.settings.nearby_lock = false;
        })
        .open();
    assert!(!has(&live, "nearby-grace"));
    live.press("set-nearbyLock");
    live.state(|snap| snap.settings.nearby_lock = true);
    live.press("nearby-grace/1 min");
    live.press("nearby-range/Same room");
    let sent = live.host.did("SetSettings");
    for (sent, (key, value)) in sent.iter().zip([("nearbyLock", "true"), ("nearbyGraceS", "60"), ("nearbyRange", "room")]) {
        assert!(sent.contains(key) && sent.contains(value), "{sent}");
    }
    assert_eq!(sent.len(), 3);
}

#[test]
fn a_screen_reader_can_use_home() {
    reads_well(View::Home);
}

#[test]
fn an_opened_reply_is_whole_in_view() {
    let mut live = stage(View::Home).open();
    live.press("reply-com.whatsapp");
    let send = live.elements().into_iter().find(|info| info.key.as_deref() == Some("send-com.whatsapp")).expect("the reply box");
    assert_eq!(send.visible, send.rect);
}
