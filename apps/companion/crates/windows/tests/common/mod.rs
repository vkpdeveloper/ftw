//! What the windows' tests share: a host that answers for them, and pushes that are there from the first frame.
#![allow(dead_code)]

use std::sync::Arc;
use std::sync::Mutex;

use calm_types::bar::{BarContact, BarData, BarOutcome, BarPhone};
use calm_types::bridge::{Banner, BannerPhone, Check, OsName, PathKind, RichBanner, Toggled, VirtualCameraStatus};
use calm_types::protocol::{CameraStarted, CameraState, DeviceStatus, Facing, Feature, Notif, NotifAction, PhoneApp, Ringer};
use calm_types::{Action, Millis, PushEvent, WindowKind};
use calm_ui::testing::{FakeHost, Live, Stage, fixture};
use calm_ui::theme::rgb;
use calm_ui::{Page, Ui};
use rune::{Cx, El, Key, KeyEvent, Mods, el};
use serde_json::json;

/// Events taken as the window shows, for states that only the host can bring.
pub struct Before(pub Vec<(WindowKind, PushEvent)>);
impl Page for Before {}

/// The window's own root stays the root: only that one hears of the window's focus.
fn after_pushes(root: El) -> El {
    // The windows are see-through: in pictures a desktop lies behind, so shadows and corners show.
    let root = if std::env::var_os("CALMOS_SHOTS").is_some() { root.fill(rgb(0x6e788c, 1.0)) } else { root };
    root.child(el().absolute(0.0, 0.0).size(0.0, 0.0).on_mount(|ui: &mut Ui, tx| {
        for (window, event) in std::mem::take(&mut ui.page_mut::<Before>().0) {
            ui.take_push(window, &event, tx);
        }
    }))
}

pub fn bar_view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    after_pushes(calm_windows::bar::view(ui, cx))
}
pub fn banners_view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    after_pushes(calm_windows::banners::view(ui, cx))
}
pub fn call_view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    after_pushes(calm_windows::call::view(ui, cx))
}
pub fn camera_view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    after_pushes(calm_windows::camera::view(ui, cx))
}

pub fn stage(view: fn(&Ui, &mut Cx<Ui>) -> El, before: Vec<(WindowKind, PushEvent)>) -> Stage {
    Stage::window(view).with(|ui| {
        calm_windows::install(ui);
        ui.install(Before(before));
    })
}

/// Answers what the fake host of the kit leaves open. The first to answer wins, so a test's own answers come before.
pub fn ready(stage: Stage) -> Stage {
    stage.host.on(|_, action| {
        match action {
            Action::BarRun { reply, .. } => reply.send(BarOutcome { ok: true, msg: None, stay: None }),
            Action::Banner { reply, .. } => reply.send(true),
            Action::CameraLive { reply, .. } => reply.send(Ok(CameraStarted {
                state: camera_state(),
                stream: 1,
                width: 1280,
                height: 720,
                codec: "avc1".into(),
                key_frames: Some(true),
            })),
            Action::VirtualCameraStatus { reply } => reply.send(virtual_camera()),
            Action::VirtualCamera { on, reply } => reply.send(Toggled { on, pending: None, error: None }),
            other => return Some(other),
        }
        None
    });
    stage
}

pub fn camera_state() -> CameraState {
    CameraState { rotation: 90, facing: Facing::Back, torch: false, has_torch: true, can_switch: true }
}

pub fn virtual_camera() -> VirtualCameraStatus {
    let check = |label: &str, ok, detail: Option<&str>| Check { label: label.into(), ok, detail: detail.map(Into::into) };
    VirtualCameraStatus {
        supported: true,
        ready: false,
        reason: None,
        device: Some("CalmOS camera".into()),
        setup: Some("sudo modprobe v4l2loopback devices=1 card_label=\"CalmOS camera\"".into()),
        checks: vec![check("ffmpeg", true, None), check("Loopback camera", false, Some("not loaded"))],
    }
}

/// The phone of the reference pictures: three apps, two people.
pub fn bar_data(now: Millis) -> BarData {
    let person = |id: &str, name: &str, numbers: &[&str]| BarContact {
        id: id.into(),
        name: name.into(),
        numbers: numbers.iter().map(|n| (*n).into()).collect(),
        starred: false,
        times: None,
        last: None,
    };
    BarData {
        phone: Some(BarPhone {
            id: fixture::PHONE_ID.into(),
            name: "Pixel E".into(),
            connected: true,
            path: Some(PathKind::Lan),
            relayed: false,
            features: Feature::ALL.to_vec(),
            last_seen: Some(now - 60_000),
            next_try: None,
        }),
        device: Some(DeviceStatus {
            battery: Some(76),
            charging: false,
            ringer: Ringer::Normal,
            dnd: false,
            dnd_sync: None,
            dnd_show: None,
        }),
        device_at: now,
        apps: [("com.whatsapp", "WhatsApp"), ("com.slack", "Slack"), ("com.google.android.gm", "Gmail")]
            .map(|(pkg, label)| PhoneApp { pkg: pkg.into(), label: label.into() })
            .to_vec(),
        contacts: vec![
            person("c1", "Ananya Rao", &["+91 98450 12345", "+91 80 4000 1234"]),
            person("c2", "Anil Mehta", &["+91 99000 11111"]),
        ],
        ..calm_logic_bar::bar::empty_bar_data(OsName::Linux)
    }
}

pub fn bar_stage(change: impl Fn(&mut BarData) + Send + 'static) -> Stage {
    let stage = stage(bar_view, Vec::new()).size(684.0, 704.0);
    let mut data = bar_data(stage.now);
    change(&mut data);
    let data = Arc::new(data);
    stage.host.on(move |_, action| match action {
        Action::BarData { reply } => {
            reply.send(data.clone());
            None
        }
        other => Some(other),
    });
    stage
}

/// Answers every `BarRun` with this.
pub fn runs(host: &FakeHost, outcome: BarOutcome) {
    host.on(move |_, action| match action {
        Action::BarRun { reply, .. } => {
            reply.send(outcome.clone());
            None
        }
        other => Some(other),
    });
}

pub fn notif(key: &str, app: &str, title: &str, text: &str, now: Millis) -> Notif {
    serde_json::from_value(json!({
        "key": key, "pkg": format!("com.{}", app.to_lowercase()), "appName": app, "title": title, "text": text, "time": now - 5_000,
        "canReply": true, "actions": [{ "id": "read", "title": "Mark as read", "semantic": "mark_read" }], "silent": false,
    }))
    .expect("a notification of the contract")
}

/// A message from the phone, as the host sends it with everything a new phone says.
pub fn banner(notif: Notif) -> Banner {
    Banner {
        id: notif.key.clone(),
        title: notif.title.clone(),
        body: notif.text.clone(),
        time: notif.time,
        icon: Some(APP_ICON.into()),
        phone: Some(BannerPhone {
            name: "Pixel E".into(),
            app_name: notif.app_name.clone(),
            can_reply: notif.can_reply,
            actions: notif.actions.clone(),
        }),
        rich: Some(RichBanner { phone_id: fixture::PHONE_ID.into(), notif, counterpart: None, link: None, pictures: true }),
        life: Some(6000.0),
        notice: None,
        open_label: None,
        bottom: false,
    }
}

/// The same from an older phone.
pub fn plain(mut banner: Banner) -> Banner {
    banner.rich = None;
    if let Some(phone) = &mut banner.phone {
        phone.actions = vec![NotifAction { id: "read".into(), title: "Mark as read".into(), semantic: None }];
    }
    banner
}

pub fn notice(title: &str, body: &str, open_label: Option<&str>, now: Millis) -> Banner {
    Banner {
        id: "notice".into(),
        title: title.into(),
        body: body.into(),
        time: now,
        icon: None,
        phone: None,
        rich: None,
        life: Some(3000.0),
        notice: Some(true),
        open_label: open_label.map(Into::into),
        bottom: false,
    }
}

pub fn shown(banner: Banner) -> (WindowKind, PushEvent) {
    (WindowKind::Banner, PushEvent::Banner(Box::new(banner)))
}

/// Four messages, the last one newest.
pub fn messages(now: Millis) -> Vec<(WindowKind, PushEvent)> {
    [
        ("w1", "WhatsApp", "Rahul", "Did you see the build?"),
        ("g1", "Gmail", "Priya Shah", "Notes from today, and the plan for Friday"),
        ("s1", "Slack", "#launch", "Meera: release notes are up"),
        ("t1", "Telegram", "Riya", "Sent you a photo"),
    ]
    .map(|(key, app, title, text)| shown(banner(notif(key, app, title, text, now))))
    .to_vec()
}

/// A white dot on violet, 16x16.
const APP_ICON: &str = "iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAIAAACQkWg2AAAAQ0lEQVR42mNcbbaAgRTAxEAioL0GFkwhx20+cPZ+ry0EbEBWjclF14ApjSk4CEMJRQNmmGAKMuGXxjSChaCRgz8tAQDpiBJi38tdYwAAAABJRU5ErkJggg==";

pub fn with_mods(live: &mut Live, key: Key, mods: Mods) {
    live.rt.key(KeyEvent { key, mods });
    live.settle();
}

pub fn key(live: &mut Live, key: Key) {
    with_mods(live, key, Mods::default());
}

/// Ctrl, as this computer (Linux) sends it.
pub fn ctrl(live: &mut Live, letter: char) {
    with_mods(live, Key::Command(letter), CTRL);
}
pub const CTRL: Mods = Mods { cmd: true, ctrl: true, ..Mods::NONE };

/// The heights a window was asked to have, in order.
pub fn heights(host: &FakeHost, name: &str) -> Vec<f32> {
    let height = |action: &String| action.split("height: ").nth(1)?.trim_end_matches([' ', '}']).parse().ok();
    host.did(name).iter().filter_map(height).collect()
}

/// Keeps what a closure saw across threads.
pub type Kept<T> = Arc<Mutex<Vec<T>>>;
