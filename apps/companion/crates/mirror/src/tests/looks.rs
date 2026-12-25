//! Pictures of the window's main states, written when `CALMOS_SHOTS` names a folder.

use calm_types::PushEvent;
use calm_types::bridge::{DropProgress, MirrorDo, MirrorPrefs};
use calm_types::requests::ScreenStart;
use serde_json::json;

use super::phone::{Phone, Unit, quiet_prefs, stage, started, stream};
use crate::state::{Note, Shown};

type Act = fn(&mut Phone, &[Unit]);

fn shown(phone: &mut Phone, units: &[Unit]) {
    phone.show(units);
    phone.near();
}

fn hidden(phone: &mut Phone, reason: &str) {
    // The window keeps a small picture now and then, for the veil to blur.
    phone.until("a still is kept", |phone| phone.page().watch.as_ref().unwrap().still().is_some());
    let reason = Some(reason.to_owned());
    phone.set(|page| page.share.screen = Some(Shown { shown: false, reason, paused: false }));
}

const STATES: [(&str, Act); 15] = [
    ("connecting", |_, _| {}),
    ("live", shown),
    ("live-quiet", |phone, units| phone.show(units)),
    ("keys", |phone, units| {
        shown(phone, units);
        phone.push(PushEvent::MirrorDo(MirrorDo::Keys));
    }),
    ("more", |phone, units| {
        shown(phone, units);
        phone.live.press("More");
    }),
    ("stopped-here", |phone, units| {
        shown(phone, units);
        phone.push(PushEvent::MirrorDo(MirrorDo::Stop));
    }),
    ("off", |phone, units| {
        shown(phone, units);
        hidden(phone, "off");
    }),
    ("app-lock", |phone, units| {
        shown(phone, units);
        hidden(phone, "app_lock");
    }),
    ("reconnecting", |phone, units| {
        shown(phone, units);
        phone.push(PushEvent::MirrorReconnecting);
    }),
    ("ended", |phone, units| {
        shown(phone, units);
        phone.push(PushEvent::VideoStop);
    }),
    ("note-and-hint", |phone, units| {
        shown(phone, units);
        phone.set(|page| {
            page.note = Some(Note { id: 1, words: "Allow Do not disturb on the phone, then try again.".into() });
            page.share.held_once = true;
            page.share.protection = Some(calm_logic::shareprotection::PhoneProtection::On);
        });
    }),
    ("sending", |phone, units| {
        shown(phone, units);
        phone.live.state(|snap| {
            snap.drop = Some(DropProgress {
                name: "Holiday in the mountains.mp4".into(),
                index: 1,
                count: 3,
                done: 34_000_000,
                size: 120_000_000,
                install: None,
                installing: None,
            });
        });
    }),
    ("drop", |phone, units| {
        shown(phone, units);
        phone.set(|page| page.files.drag.files_over(true));
    }),
    ("delay", |phone, units| {
        shown(phone, units);
        phone.push(PushEvent::MirrorPrefs(MirrorPrefs { delay: true, ..quiet_prefs() }));
        phone.near();
        phone.live.press("delay");
    }),
    ("recording", |phone, units| {
        shown(phone, units);
        phone.push(PushEvent::MirrorDo(MirrorDo::Record));
    }),
];

#[test]
fn main_states() {
    if std::env::var_os("CALMOS_SHOTS").is_none() {
        return;
    }
    let only = std::env::var("CALMOS_LOOK").ok();
    let Some(units) = stream("mandelbrot=size=320x704:rate=60", 6) else { return };
    for (name, act) in STATES {
        for dark in [true, false] {
            let name = format!("{name}-{}", if dark { "dark" } else { "light" });
            if only.as_ref().is_some_and(|only| !name.contains(only.as_str())) {
                continue;
            }
            let mut phone = Phone::staged(|stage| {
                stage.host.answer_json("screen.audio.set", |_| Ok(json!({ "on": false })));
                if dark { stage } else { stage.light() }
            });
            act(&mut phone, &units);
            phone.shot(&name);
        }
    }
}

/// Windows of other sizes and shapes: name, width, height, the picture's size, and with the frame or without.
type Shape = (&'static str, f32, f32, (u32, u32), bool);

const SHAPES: [Shape; 6] = [
    ("small", 160.0, 240.0, (320, 704), true),
    ("short", 230.0, 420.0, (320, 704), true),
    ("large", 520.0, 1080.0, (320, 704), true),
    ("bare", 330.0, 700.0, (320, 704), false),
    ("landscape", 900.0, 480.0, (704, 320), true),
    ("tablet", 700.0, 560.0, (640, 400), true),
];

#[test]
fn other_shapes() {
    if std::env::var_os("CALMOS_SHOTS").is_none() {
        return;
    }
    for (name, width, height, (w, h), framed) in SHAPES {
        let Some(units) = stream(&format!("mandelbrot=size={w}x{h}:rate=60"), 4) else { return };
        let (stage, video) = stage(MirrorPrefs { framed, ..quiet_prefs() }, started(w, h));
        let mut phone = Phone::on(stage.size(width, height), video);
        shown(&mut phone, &units);
        phone.shot(&format!("shape-{name}"));
        phone.live.press("More");
        phone.shot(&format!("shape-{name}-more"));
        phone.push(PushEvent::MirrorDo(MirrorDo::Keys));
        phone.shot(&format!("shape-{name}-keys"));
        phone.push(PushEvent::VideoStop);
        phone.live.press("close-keys");
        phone.shot(&format!("shape-{name}-ended"));
    }
}

#[test]
fn a_drawn_status_bar() {
    let Some(units) = stream("mandelbrot=size=320x704:rate=60,drawbox=h=30:color=black:t=fill", 6) else { return };
    let mut phone = Phone::open();
    phone.show(&units);
    phone.push(PushEvent::StatusBar(
        serde_json::from_value(json!({
            "h24": true, "battery": 64, "charging": true, "wifi": true, "wifiLevel": 3, "cell": 2, "cellType": "5G", "data": true,
            "bluetooth": true, "alarm": true, "dnd": true, "vpn": true
        }))
        .unwrap(),
    ));
    phone.until("the blank top is seen", |phone| phone.page().share.top.is_some());
    phone.shot("status-bar");
}

#[test]
fn asking_for_a_while() {
    for (name, width, height) in [("connecting-slow", 360.0, 760.0), ("connecting-slow-small", 160.0, 240.0)] {
        let (stage, video) = stage(quiet_prefs(), started(320, 704));
        stage.host.hold::<ScreenStart>();
        let mut phone = Phone::on(stage.size(width, height), video);
        assert!(!phone.live.shows("Say OK"));
        phone.live.wait(std::time::Duration::from_secs(30));
        assert!(phone.page().share.slow);
        phone.shot(name);
        phone.live.host.release::<ScreenStart>();
        phone.live.settle();
        assert!(!phone.page().share.slow);
    }
}
