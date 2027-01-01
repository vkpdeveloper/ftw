//! The phone's camera, live, turned upright and mirrored for the front one like a selfie view. Meeting apps get it
//! through the loopback camera where the computer allows that.

use calm_media::{PictureSink, Turn, VideoDecoder, VideoEvent};
use calm_types::action::MediaSinks;
use calm_types::bridge::{Refused, Toggled, VirtualCameraStatus};
use calm_types::protocol::{CameraState, Facing};
use calm_types::requests::{CameraKey, CameraSet};
use calm_types::{Action, PushEvent, WindowKind};
use calm_ui::icons::{CAMERA_ROTATED_01, FLASHLIGHT};
use calm_ui::theme::over;
use calm_ui::{Look, Page, Parts, Ui, motion};
use rune::{Color, Cx, El, ScrollSpec, SurfaceFit, Tx, col, el, row, text};

use crate::{Focus, Layer, Place, WindowSpec};

pub fn spec(_liquid: bool) -> WindowSpec {
    WindowSpec {
        kind: WindowKind::Camera,
        title: "Phone camera",
        size: (800.0, 520.0),
        min_size: Some((360.0, 260.0)),
        glass_radius: None,
        system_shadow: true,
        bare: false,
        layer: Layer::Normal,
        focus: Focus::Takes,
        place: Place::Remembered,
        overlay: false,
        click_through: false,
        kept: false,
    }
}

pub fn install(ui: &mut Ui) {
    ui.install(CameraWindow::default());
}

#[derive(Default)]
enum Stage {
    #[default]
    Asking,
    Live,
    Ended {
        message: String,
        again: bool,
    },
}

#[derive(Default)]
pub(crate) struct CameraWindow {
    stage: Stage,
    camera: Option<CameraState>,
    /// Made when the window opens and dropped as it closes, with its thread.
    decoder: Option<VideoDecoder>,
    /// Newer phones send a key frame when asked; older ones are waited for.
    key_frames: bool,
    /// Nothing of the window can be seen, as the system says.
    unseen: bool,
    /// Counts the tries, so an answer to one that was left does nothing.
    attempt: u64,
    meeting: Meeting,
}

/// Meeting apps: the switch that offers them the live camera, and why it can't where it can't.
#[derive(Default)]
struct Meeting {
    open: bool,
    on: bool,
    status: Option<VirtualCameraStatus>,
    error: Option<String>,
}

impl Page for CameraWindow {
    fn on_push(ui: &mut Ui, window: WindowKind, event: &PushEvent, _: &mut Tx) {
        if window != WindowKind::Camera {
            return;
        }
        match event {
            PushEvent::CameraState(state) => take(ui, state.clone()),
            PushEvent::VideoStop => {
                let page = ui.page_mut::<CameraWindow>();
                if matches!(page.stage, Stage::Live) {
                    page.stage = Stage::Ended { message: "The camera stopped on the phone.".to_owned(), again: true };
                }
            }
            PushEvent::VirtualCamera { on, error } => {
                let meeting = &mut ui.page_mut::<CameraWindow>().meeting;
                meeting.on = *on;
                meeting.error.clone_from(error);
            }
            _ => {}
        }
    }
}

impl CameraWindow {
    /// Out of sight the decoder rests, unless the phone can't be asked for the key frame to go on from.
    fn rest(&self) {
        if let Some(decoder) = &self.decoder {
            decoder.set_seen(!(self.unseen && self.key_frames));
        }
    }
}

/// What the system says of the window. One it never speaks of counts as seen.
pub fn window_seen(ui: &mut Ui, seen: bool) {
    let page = ui.page_mut::<CameraWindow>();
    page.unseen = !seen;
    page.rest();
}

/// Meeting apps get the window's pictures, seen or not, for as long as `to` is held.
pub fn watch(ui: &Ui, to: &PictureSink) {
    if let Some(decoder) = &ui.page::<CameraWindow>().decoder {
        decoder.watch(to);
    }
}

/// The camera as the phone has it now: which one, how it is held, and its light.
fn take(ui: &mut Ui, state: CameraState) {
    let page = ui.page_mut::<CameraWindow>();
    if let Some(decoder) = &page.decoder {
        decoder.set_turn(Turn::from_degrees(i32::from(state.rotation)));
        decoder.set_mirrored(state.facing == Facing::Front);
    }
    page.camera = Some(state);
}

/// The window opened: a new decoder, and the phone is asked for its camera.
fn opened(ui: &mut Ui, tx: &mut Tx) {
    let later = ui.later();
    let decoder = VideoDecoder::new(move |event| {
        if event == VideoEvent::NeedKeyFrame {
            later(Box::new(|ui, _| {
                if ui.page::<CameraWindow>().key_frames {
                    ui.request_from(WindowKind::Camera, CameraKey {}, None, |_, _, _| {});
                }
            }));
        }
    });
    let attempt = ui.page::<CameraWindow>().attempt;
    *ui.page_mut::<CameraWindow>() = CameraWindow { decoder: Some(decoder), attempt, ..CameraWindow::default() };
    start(ui, tx);
    check(ui);
}

fn closed(ui: &mut Ui, _: &mut Tx) {
    ui.act(WindowKind::Camera, Action::MediaSinks(MediaSinks::default()));
    let page = ui.page_mut::<CameraWindow>();
    page.decoder = None;
    page.attempt += 1;
}

fn start(ui: &mut Ui, _: &mut Tx) {
    let page = ui.page_mut::<CameraWindow>();
    page.stage = Stage::Asking;
    page.attempt += 1;
    let attempt = page.attempt;
    let sink = page.decoder.as_ref().map(|decoder| {
        decoder.restart();
        decoder.sink()
    });
    // The pictures can come right behind the answer, so the decoder listens before the phone is asked.
    ui.act(WindowKind::Camera, Action::MediaSinks(MediaSinks { video: sink, audio: None }));
    let ask = |reply| Action::CameraLive { facing: Some(Facing::Back), max_size: Some(1280), reply };
    ui.ask(WindowKind::Camera, ask, move |ui, tx, answer| {
        tx.animated();
        let page = ui.page_mut::<CameraWindow>();
        if page.attempt != attempt {
            return;
        }
        match answer {
            Ok(started) => {
                page.key_frames = started.key_frames == Some(true);
                page.rest();
                page.stage = Stage::Live;
                take(ui, started.state);
            }
            Err(why) => page.stage = Stage::Ended { again: why.code != "unsupported", message: ended_message(why) },
        }
    });
}

fn ended_message(why: Refused) -> String {
    match why.code.as_str() {
        // The phone's own sentences say what happened there.
        "denied" | "busy" | "unsupported" => why.msg,
        _ if why.msg == "Phone is not connected" => "The phone is not connected.".to_owned(),
        _ => "The phone could not start its camera.".to_owned(),
    }
}

fn change(ui: &Ui, facing: Option<Facing>, torch: Option<bool>) {
    ui.request_from(WindowKind::Camera, CameraSet { facing, torch }, None, |ui, _, answer| {
        if let Ok(state) = answer {
            take(ui, state);
        }
    });
}

fn check(ui: &Ui) {
    ui.ask(
        WindowKind::Camera,
        |reply| Action::VirtualCameraStatus { reply },
        |ui, _, status| ui.page_mut::<CameraWindow>().meeting.status = Some(status),
    );
}

fn offer(ui: &mut Ui, _: &mut Tx) {
    let meeting = &mut ui.page_mut::<CameraWindow>().meeting;
    meeting.error = None;
    let on = !meeting.on;
    ui.ask(
        WindowKind::Camera,
        |reply| Action::VirtualCamera { on, reply },
        |ui, _, Toggled { on, error, .. }| {
            let meeting = &mut ui.page_mut::<CameraWindow>().meeting;
            meeting.on = on;
            if error.is_some() {
                meeting.error = error;
            }
        },
    );
}

pub fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    ui.frame(cx, WindowKind::Camera, |theme, cx| {
        // The window is black whatever the theme, so what lies on it is light; the panel follows the theme.
        let look = theme.always_dark();
        cx.focus_ring(2.0, 2.0, look.ink_at(0.55));
        let page = ui.page::<CameraWindow>();
        let live = matches!(page.stage, Stage::Live);
        let picture = page.decoder.as_ref().filter(|_| live).map(|decoder| {
            decoder
                .view(SurfaceFit::Fit)
                .key("camera-picture")
                .pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
                .role("img")
                .label("Phone camera")
        });
        let over_it = match &page.stage {
            Stage::Live => page.camera.as_ref().map(|camera| controls(look, theme, page, camera)),
            Stage::Asking => Some(words(look, "Tap Start on the phone to use its camera here", false)),
            Stage::Ended { message, again } => Some(words(look, message, *again)),
        };
        el().key("camera-window").w_full().h_full().fill(Color::BLACK).on_mount(opened).on_unmount(closed).maybe(picture).maybe(over_it)
    })
}

fn words(look: Look, words: &str, again: bool) -> El {
    let line = text(words.to_owned())
        .font(look.style(14.5).lh(14.5 * 1.625))
        .color(Color::WHITE.alpha(0.7))
        .wrap()
        .align(rune::Align::Center)
        .role("status")
        .live_region(rune::LiveRegion::Polite);
    motion::fade(col().key("camera-words").w_full().h_full().center().px(32.0).gap(16.0))
        .child(line)
        .maybe(again.then(|| look.pill("Try again").key("again").on_press(start)))
}

fn controls(look: Look, theme: Look, page: &CameraWindow, camera: &CameraState) -> El {
    let switch = camera.can_switch.then(|| {
        let (label, other) = match camera.facing {
            Facing::Front => ("Use the back camera", Facing::Back),
            _ => ("Use the front camera", Facing::Front),
        };
        look.round_button(&CAMERA_ROTATED_01, label, 40.0)
            .key("camera-switch")
            .on_press(move |ui: &mut Ui, _: &mut Tx| change(ui, Some(other), None))
    });
    let light = camera.has_torch.then(|| {
        let on = camera.torch;
        let button = if on {
            look.round_button_on(&FLASHLIGHT, "Turn the light off", 40.0)
        } else {
            look.round_button(&FLASHLIGHT, "Turn the light on", 40.0)
        };
        button.key("camera-light").on_press(move |ui: &mut Ui, _: &mut Tx| change(ui, None, Some(!on)))
    });
    let meeting = &page.meeting;
    let pill = look.pill_on(if meeting.on { "In meeting apps" } else { "Meeting apps" }, meeting.on);
    let pill = pill.h(40.0).radius(20.0).key("camera-meeting").expanded(meeting.open).on_press(|ui: &mut Ui, _: &mut Tx| {
        let meeting = &mut ui.page_mut::<CameraWindow>().meeting;
        meeting.open = !meeting.open;
        check(ui);
    });
    let strip = look.dock_surface(row().center().padding(6.0).gap(6.0).radius(26.0));
    // Dark enough to read over any picture.
    let strip = match look.glass {
        Some(glass) => strip.fill(glass.dock.alpha(0.86)),
        None => strip,
    };
    let panel = meeting.status.as_ref().filter(|_| meeting.open).map(|status| panel(theme, meeting, status));
    motion::rise(
        col().key("camera-controls").pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).justify_end().items_center().padding(16.0).gap(12.0),
        14.0,
    )
    .maybe(panel)
    .child(strip.maybe(switch).maybe(light).child(pill))
}

fn panel(look: Look, meeting: &Meeting, status: &VirtualCameraStatus) -> El {
    let relaxed = 13.5 * 1.625;
    let line = |words: String| text(words).font(look.style(13.5).lh(relaxed)).color(look.ink_at(0.7)).wrap();
    let panel = look.panel(
        col()
            .key("camera-panel")
            .w_full()
            .max_w(320.0)
            .shrink()
            .min_h(0.0)
            .scroll(ScrollSpec::default())
            .padding(16.0)
            .gap(12.0)
            .radius(20.0),
    );
    // The window behind it is black, which would grey a light glass.
    let panel = match look.glass {
        Some(glass) => panel.fill(over(glass.panel.alpha(1.0), look.bg)),
        None => panel,
    };
    let panel = motion::popover(panel, 0.5, 1.0).role("group").label("Meeting apps");
    if !status.supported {
        return panel.child(line(status.reason.clone().unwrap_or_default()));
    }
    let title = match status.device.as_deref().filter(|device| !device.is_empty()) {
        Some(device) => format!("Show as \"{device}\" in meeting apps"),
        None => "Show in meeting apps".to_owned(),
    };
    let checks = (!status.ready && !status.checks.is_empty()).then(|| {
        col().w_full().gap(4.0).role("list").children(status.checks.iter().map(|check| {
            let mark = if check.ok { '✓' } else { '✗' };
            let detail = check.detail.as_deref().filter(|detail| !detail.is_empty()).map(|detail| format!(": {detail}"));
            line(format!("{mark} {}{}", check.label, detail.unwrap_or_default())).role("listitem")
        }))
    });
    let setup = status.setup.as_deref().filter(|setup| !setup.is_empty()).map(|setup| {
        el().w_full()
            .padding(8.0)
            .radius(12.0)
            .fill(look.surface)
            .child(text(setup.to_owned()).font(look.mono(12.0)).color(look.ink).w_full().wrap_anywhere().selectable(true))
    });
    panel
        .child(
            row()
                .w_full()
                .gap(12.0)
                .center_y()
                .child(line(title).color(look.ink).grow(1.0).min_w(0.0))
                .child(look.switch(meeting.on, "Use in meeting apps").key("camera-offer").on_press(offer)),
        )
        .maybe(checks)
        .maybe(setup)
        .maybe(meeting.error.clone().map(|error| line(error).role("alert")))
}
