//! Pictures of every window, to look at next to the reference ones:
//! `CALMOS_SHOTS=/tmp/calmos-shots/windows cargo test -p calm-windows --test gallery -- --ignored`

mod common;

use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;

use calm_types::bridge::{OsName, Refused};
use calm_types::protocol::{AssistantAnswer, CallPhase, CallState, Choice};
use calm_types::requests::{AssistantAsk, CallDecline};
use calm_types::{Action, PushEvent, WindowKind};
use calm_ui::Ui;
use calm_ui::testing::Stage;
use common::*;
use rune::{Cx, El, Tx, el};
use serde_json::{Value, json};

/// A picture is drawn without the app's poll, which runs the timer that fans the stack out: every new view runs it here.
fn polled_banners(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    static VIEWS: AtomicUsize = AtomicUsize::new(0);
    let poll = el().key(format!("poll-{}", VIEWS.fetch_add(1, Ordering::Relaxed))).absolute(0.0, 0.0).size(0.0, 0.0);
    banners_view(ui, cx).child(poll.on_mount(|ui: &mut Ui, tx: &mut Tx| {
        std::thread::sleep(Duration::from_millis(20));
        ui.poll(0.0, tx);
    }))
}

fn both(name: &str, stage: impl Fn() -> Stage, steps: &[Value]) {
    ready(stage()).png_after(&format!("{name}-dark"), steps);
    ready(stage()).light().png_after(&format!("{name}-light"), steps);
}

fn click(key: &str) -> Value {
    json!({ "type": "click", "key": key })
}
fn write(text: &str) -> Value {
    json!({ "type": "type", "text": text, "every": 0.01 })
}
fn press(key: &str) -> Value {
    json!({ "type": "key", "name": key, "cmd": key == "k" })
}

fn answering(answer: AssistantAnswer) -> impl Fn() -> Stage {
    move || {
        let stage = bar_stage(|_| {});
        let answer = answer.clone();
        stage.host.answer::<AssistantAsk>(move |_| Ok(answer.clone()));
        stage
    }
}

#[test]
#[ignore = "writes pictures to look at"]
fn bar() {
    let empty = || bar_stage(|_| {});
    both("bar-empty", empty, &[]);
    both("bar-typed", empty, &[write("an")]);
    both("bar-away", || bar_stage(|data| data.phone.as_mut().unwrap().connected = false), &[]);
    both("bar-actions", empty, &[write("slack"), press("k")]);
    both("bar-record", empty, &[write("slack"), press("k"), write("shortcut"), press("Enter")]);
    ready(empty()).liquid().size(636.0, 404.0).png("bar-empty-liquid");
    ready(empty()).light().liquid().size(636.0, 404.0).png("bar-empty-light-liquid");
    let said = AssistantAnswer {
        text: Some("Your standup is at **9:30** tomorrow.\n\n- Rahul moved it from 9:00\n- The link is in the invite".into()),
        chat_id: Some("c".into()),
        failed: None,
        choices: None,
        sources: Some(vec!["https://calendar.example.com/a".into(), "https://www.example.org/b".into()]),
    };
    let ask = [write("when is standup"), press("ArrowUp"), press("Enter")];
    both("bar-answer", answering(said.clone()), &ask);
    let choice = |id: &str, label: &str, detail: &str| Choice { id: id.into(), label: label.into(), detail: Some(detail.into()) };
    let choices = Some(vec![choice("u", "Uber", "4 min away"), choice("o", "Ola", "7 min away")]);
    both(
        "bar-choices",
        answering(AssistantAnswer { text: Some("Which app should book it?".into()), sources: None, choices, ..said }),
        &ask,
    );
}

#[test]
#[ignore = "writes pictures to look at"]
fn banners() {
    let now = stage(banners_view, Vec::new()).now;
    let of = |before: Vec<(WindowKind, PushEvent)>, height: f32| stage(banners_view, before).size(400.0, height);
    let hover = json!({ "type": "move", "key": "t1" });
    ready(of(messages(now).split_off(3), 218.0)).png("banner-one");
    ready(of(messages(now), 234.0)).png("banner-stack");
    ready(of(messages(now), 234.0)).liquid().png("banner-stack-liquid");
    ready(of(messages(now).split_off(3), 312.0)).png_after("banner-hover", std::slice::from_ref(&hover));
    let fanned = stage(polled_banners, messages(now)).size(400.0, 685.0);
    ready(fanned).png_after("banner-expanded", &[hover.clone(), json!({ "type": "move", "key": "close" }), hover]);
    let mut reply = messages(now).split_off(3);
    reply.push((WindowKind::Banner, PushEvent::BannerReply("t1".into())));
    ready(of(reply, 312.0)).png_after("banner-reply", &[write("On my way")]);
    ready(of(vec![shown(plain(banner(notif("a", "Slack", "Meera", "Hi", now))))], 218.0)).png("banner-plain");
    ready(of(vec![shown(notice("Update ready", "click to restart now", Some("Restart"), now))], 160.0)).png("banner-notice");
}

#[test]
#[ignore = "writes pictures to look at"]
fn call() {
    let ring = |name: Option<&'static str>| {
        move || {
            stage(call_view, Vec::new()).size(412.0, 176.0).snap(move |snap| {
                let call = CallState { state: CallPhase::Ringing, number: Some("+91 98450 12345".into()), name: name.map(Into::into) };
                snap.phone.as_mut().unwrap().call = Some(call);
            })
        }
    };
    both("call-popup", ring(Some("Ananya Rao")), &[]);
    both("call-unknown", ring(None), &[]);
    ready(ring(Some("Ananya Rao"))()).liquid().size(364.0, 128.0).png("call-popup-liquid");
    let refused = || {
        let stage = ring(Some("Ananya Rao with a very long name indeed"))();
        stage.host.refuse::<CallDecline>("denied", "");
        stage.snap(|snap| snap.os = OsName::Darwin)
    };
    both("call-refused", refused, &[click("Decline")]);
}

#[test]
#[ignore = "writes pictures to look at"]
fn camera() {
    for (size, name) in [((800.0, 520.0), "camera"), ((360.0, 260.0), "camera-small")] {
        let live = move || stage(camera_view, Vec::new()).size(size.0, size.1);
        both(name, live, &[]);
        both(&format!("{name}-meeting"), live, &[click("camera-meeting")]);
        let starting = move || {
            let stage = live();
            stage.host.on(|_, action| if matches!(action, Action::CameraLive { .. }) { None } else { Some(action) });
            stage
        };
        both(&format!("{name}-starting"), starting, &[]);
        let ended = move || {
            let stage = live();
            stage.host.on(|_, action| match action {
                Action::CameraLive { reply, .. } => {
                    reply.send(Err(Refused { code: "failed".into(), msg: String::new() }));
                    None
                }
                other => Some(other),
            });
            stage
        };
        both(&format!("{name}-ended"), ended, &[]);
    }
}
