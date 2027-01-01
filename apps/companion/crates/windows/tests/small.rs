//! The call card and the camera.

mod common;

use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_media::{Picture, PictureSink};
use calm_types::action::ByteSink;
use calm_types::bridge::{OsName, Refused, Toggled, Unshared};
use calm_types::protocol::{CallPhase, CallState, CameraState, Facing};
use calm_types::requests::{CallAnswer, CallDecline, CameraKey, CameraSet};
use calm_types::{Action, PushEvent, Snapshot, WindowKind};
use calm_ui::testing::{Live, Stage};
use common::*;

fn ring(name: Option<&str>, number: Option<&str>) -> impl FnOnce(&mut Snapshot) {
    let call = CallState { state: CallPhase::Ringing, number: number.map(Into::into), name: name.map(Into::into) };
    move |snap| snap.phone.as_mut().unwrap().call = Some(call)
}

fn call() -> Stage {
    stage(call_view, Vec::new()).size(412.0, 176.0).snap(ring(Some("Sam Okafor"), Some("+1 555 0100")))
}

#[test]
fn a_ring_says_who_and_answers_or_declines() {
    let mut live = ready(call()).open();
    live.find_by_role("alertdialog", "Incoming call from Sam Okafor").unwrap();
    assert!(live.shows("+1 555 0100") && !live.shows("Answers on the phone"));
    live.press("text-back");
    assert!(live.host.did("TextBack")[0].contains("+1 555 0100"));
    live.press("Answer");
    assert_eq!(live.host.asked::<CallAnswer>().len(), 1);
    live.host.refuse::<CallDecline>("denied", "");
    live.press("Decline");
    assert!(live.shows("Couldn't decline. Allow calls for CalmOS on the phone."));
    live.state(ring(None, None));
    assert!(live.shows("Unknown number") && !live.shows("Couldn't decline"), "a new ring starts clean");
    assert!(!live.shows("Text back"));
}

#[test]
fn the_card_fits_what_the_phone_and_this_computer_can_do() {
    let mac = call().snap(|snap| snap.os = OsName::Darwin);
    let mac = ready(mac).open();
    assert!(mac.shows("Answers on the phone"));
    let mut live = ready(call()).open();
    live.host.hold::<CallAnswer>();
    live.press("Answer");
    live.rt.click("Decline");
    live.settle();
    assert!(live.host.asked::<CallDecline>().is_empty(), "one at a time");
    let id = live.state.snap.phone.as_ref().unwrap().id.clone();
    live.state(|snap| {
        for phone in snap.phones.iter_mut().filter(|phone| phone.id == id) {
            phone.unshared = Some(vec![Unshared::Texts]);
        }
    });
    assert!(!live.shows("Text back"));
    assert!(live.a11y_audit().is_empty(), "{:#?}", live.a11y_audit());
}

fn camera() -> Stage {
    stage(camera_view, Vec::new()).size(800.0, 520.0)
}

fn refused(code: &str, msg: &str) -> Live {
    let stage = camera();
    let why = Refused { code: code.into(), msg: msg.into() };
    stage.host.on(move |_, action| match action {
        Action::CameraLive { reply, .. } => {
            reply.send(Err(why.clone()));
            None
        }
        other => Some(other),
    });
    stage.open()
}

#[test]
fn the_camera_says_why_it_is_not_there() {
    for (code, msg, says, again) in [
        ("denied", "The phone said no.", "The phone said no.", true),
        ("unsupported", "This phone has no camera.", "This phone has no camera.", false),
        ("away", "Phone is not connected", "The phone is not connected.", true),
        ("failed", "boom", "The phone could not start its camera.", true),
    ] {
        let mut live = refused(code, msg);
        assert!(live.shows(says), "{:?}", live.words());
        assert_eq!(live.shows("Try again"), again);
        assert!(live.a11y_audit().is_empty(), "{:#?}", live.a11y_audit());
        if again {
            live.press("again");
            assert_eq!(live.host.did("CameraLive").len(), 2);
        }
    }
}

#[test]
fn the_controls_follow_the_phones_camera() {
    let mut live = ready(camera()).open();
    let sinks = live.host.did("MediaSinks");
    assert!(sinks.len() == 1 && sinks[0].contains("video: true"), "{sinks:?}");
    live.host.answer::<CameraSet>(|ask| {
        Ok(CameraState {
            facing: ask.facing.unwrap_or(Facing::Back),
            torch: ask.torch.unwrap_or(false),
            has_torch: ask.facing.is_none(),
            ..camera_state()
        })
    });
    live.press("camera-light");
    live.find_by_role("button", "Turn the light off").unwrap();
    live.press("camera-switch");
    live.find_by_role("button", "Use the back camera").unwrap();
    assert!(live.rt.find("camera-light").is_none(), "the front camera has no light");
    live.push(WindowKind::Camera, &PushEvent::CameraState(camera_state()));
    live.find_by_role("button", "Turn the light on").unwrap();
    live.push(WindowKind::Mirror, &PushEvent::VideoStop);
    assert!(live.rt.find("camera-light").is_some(), "that was the phone's screen");
    live.push(WindowKind::Camera, &PushEvent::VideoStop);
    assert!(live.shows("The camera stopped on the phone.") && live.shows("Try again"));
}

/// Covered for long enough to rest, with what sends it a picture that lacks its key frame. Decoding, it asks for one.
fn covered() -> (Live, impl Fn()) {
    let stage = camera();
    let video: Arc<Mutex<Option<ByteSink>>> = Arc::default();
    let given = video.clone();
    stage.host.on(move |_, action| {
        if let Action::MediaSinks(sinks) = &action {
            *given.lock().unwrap() = sinks.video.clone();
        }
        Some(action)
    });
    let mut live = ready(stage).open();
    let video = video.lock().unwrap().clone().unwrap();
    let send = move |flags: u8, unit: &[u8]| video(&[&[flags, 0, 0, 0, 0, 0, 0, 0][..], unit].concat());
    send(2, &[0, 0, 0, 1, 0x67, 0x42, 0, 0x0a, 0xf8, 0x41, 0xa2, 0, 0, 0, 1, 0x68, 0xce, 0x38, 0x80]);
    live.rt.update(|ui, _| calm_windows::camera::window_seen(ui, false));
    std::thread::sleep(Duration::from_millis(650));
    (live, move || send(0, &[0, 0, 0, 1, 0x41, 0x9a]))
}

#[test]
fn a_covered_camera_rests_and_asks_for_a_key_frame_once_it_is_seen() {
    let (mut live, picture) = covered();
    picture();
    live.settle();
    assert!(live.host.asked::<CameraKey>().is_empty());
    live.rt.update(|ui, _| calm_windows::camera::window_seen(ui, true));
    live.settle();
    assert_eq!(live.host.asked::<CameraKey>().len(), 1);
}

#[test]
fn a_covered_camera_goes_on_for_meeting_apps() {
    let (mut live, picture) = covered();
    let to: PictureSink = Arc::new(|_: &Picture| {});
    live.rt.update(|ui, _| calm_windows::camera::watch(ui, &to));
    picture();
    live.settle();
    assert_eq!(live.host.asked::<CameraKey>().len(), 1);
}

#[test]
fn meeting_apps_get_the_camera_or_learn_why_not() {
    let stage = camera();
    let mut asked = 0;
    stage.host.on(move |_, action| match action {
        Action::VirtualCamera { reply, .. } if asked > 0 => {
            reply.send(Toggled { on: false, pending: None, error: Some("Load the loopback camera first".into()) });
            None
        }
        Action::VirtualCamera { .. } => {
            asked += 1;
            Some(action)
        }
        other => Some(other),
    });
    let mut live = ready(stage).open();
    live.press("camera-meeting");
    assert!(live.shows("Show as \"CalmOS camera\" in meeting apps") && live.shows("✗ Loopback camera: not loaded"));
    live.find_by_role("switch", "Use in meeting apps").unwrap();
    assert!(live.a11y_audit().is_empty(), "{:#?}", live.a11y_audit());
    live.press("camera-offer");
    assert!(live.shows("In meeting apps"));
    live.push(WindowKind::Camera, &PushEvent::VirtualCamera { on: false, error: Some("ffmpeg stopped".into()) });
    assert!(live.shows("ffmpeg stopped") && !live.shows("In meeting apps"));
    live.press("camera-offer");
    assert!(live.shows("Load the loopback camera first"));
}
