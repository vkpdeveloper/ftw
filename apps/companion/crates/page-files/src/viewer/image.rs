//! A photo: the small one until the full one is here, zoom on click, wheel or pinch, pan while zoomed. At its normal
//! size it drags out to other apps.

use std::path::Path;
use std::sync::Arc;

use calm_types::{Action, WindowKind};
use calm_ui::kit::media::shown;
use calm_ui::kit::{Parts, settles};
use calm_ui::{Look, Ui, decode, motion};
use rune::{Cursor, DragItem, El, Phase, Pixels, SurfaceFit, Transition, Tx, el};

use super::zoom::{CLICK, Zoom, fit};
use super::{Body, ROUND, Stage, ViewerEntry, inside, landed, loading, put, stage_mut, taken};

/// Longest side kept of a photo: sharp at any zoom on a big screen, and 64 MB at most.
const MAX_SIDE: u32 = 4096;
const FAILED: &str = "Could not load the full photo";

pub fn load(ui: &Ui, made: u32, entry: &ViewerEntry) {
    let later = ui.later();
    ui.ask(
        WindowKind::Main,
        |reply| Action::ItemsLocal { items: vec![entry.item.clone()], reply },
        move |ui, tx, paths| {
            let Some(path) = paths.and_then(|paths| paths.into_iter().next()) else { return fail(ui, tx, made) };
            // Stepped past it: no need to read it.
            if stage_mut(ui, made).is_none() {
                return;
            }
            let reading = rune::task::spawn("viewer-photo", move || {
                let picture = read(&path);
                later(Box::new(move |ui, tx| match picture {
                    Some(pixels) => put(ui, made, Body::Picture { pixels, path }),
                    None => fail(ui, tx, made),
                }));
            });
            if reading.is_err() {
                fail(ui, tx, made);
            }
        },
    );
}

fn read(path: &Path) -> Option<Pixels> {
    let bytes: Arc<[u8]> = std::fs::read(path).ok()?.into();
    let (w, h, rgba) = decode(bytes, MAX_SIDE)?;
    Some(Pixels::from_rgba(w, h, rgba))
}

fn fail(ui: &mut Ui, tx: &mut Tx, made: u32) {
    if stage_mut(ui, made).is_some() {
        put(ui, made, Body::Failed(FAILED));
        ui.toast(tx, FAILED);
    }
}

fn float((w, h): (u32, u32)) -> (f32, f32) {
    (w as f32, h as f32)
}

/// The small picture's place: where the full one will be when its size is known, else as big as its shape allows.
pub fn standing(size: Option<(u32, u32)>, thumb: (u32, u32), area: (f32, f32)) -> (f32, f32) {
    match size.filter(|(w, h)| *w > 0 && *h > 0) {
        // A photo taken upright can come with its sides as the camera's chip has them.
        Some((w, h)) if (w > h) != (thumb.0 > thumb.1) && thumb.0 != thumb.1 => fit(float((h, w)), area, false),
        Some(size) => fit(float(size), area, false),
        None => fit(float(thumb), area, true),
    }
}

fn zoom_to(ui: &mut Ui, tx: &mut Tx, made: u32, change: impl FnOnce(Zoom) -> Zoom, at_once: bool) {
    landed(ui);
    let Some(stage) = stage_mut(ui, made) else { return };
    let was = stage.zoom.is_in();
    stage.zoom = change(stage.zoom);
    let Zoom { scale, x, y } = stage.zoom;
    if at_once {
        stage.scale.snap(scale);
        stage.pan.snap([x, y]);
    } else {
        stage.scale.set(scale);
        stage.pan.set([x, y]);
    }
    if was == stage.zoom.is_in() {
        tx.live_only();
    }
}

pub fn view(ui: &Ui, look: Look, entry: &ViewerEntry, stage: &Stage, area: (f32, f32), join: bool, flying: bool) -> El {
    let (w, h) = area;
    let area = inside(area);
    let thumb = entry.thumb.as_ref().and_then(|id| ui.image(id));
    let full = if let Body::Picture { pixels, path } = &stage.body { Some((pixels, path)) } else { None };
    let size = match (&full, &thumb) {
        (Some((pixels, _)), _) => Some(fit(float(pixels.size()), area, false)),
        (None, Some(thumb)) => Some(standing(entry.size, thumb.pixels.size(), area)),
        (None, None) => None,
    };
    let picture = size.map(|(w, h)| {
        let spring = motion::sheet();
        let fill = || el().pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0)).transition(Transition::none());
        let picture = el()
            .key("zoomed")
            .transition(Transition::none())
            .size(w, h)
            .radius(ROUND)
            .clip_rounded(ROUND)
            .live_offset(stage.pan.smooth(spring))
            .live_scale(stage.scale.smooth(spring))
            .maybe(thumb.as_ref().filter(|_| full.is_none()).map(|thumb| fill().key("thumb").child(shown(thumb, SurfaceFit::Fill))))
            .maybe(full.map(|(pixels, _)| fill().key("full").a11y_hidden().pixels_fit(pixels, SurfaceFit::Fill)));
        let place = el().key("picture").size(w, h).radius(ROUND).role("img").label(entry.name());
        let place = if flying { place.clip_rounded(ROUND) } else { place };
        (if join { taken(&entry.key, place) } else { place }).child(picture)
    });
    let zoomed = stage.zoom.is_in();
    let made = stage.made;
    let middle = move |x: f32, y: f32| (x - w / 2.0, y - h / 2.0);
    let stage_box = el().key("viewer-photo").transition(Transition::none()).size(w, h).clip_soft(0.0).center().maybe(picture);
    let Some((_, path)) = full else {
        let waits = stage_box.child(loading(look, "Loading full size"));
        return if thumb.is_none() { settles(waits) } else { waits };
    };
    let path = path.clone();
    stage_box
        .cursor(if stage.panned_from.is_some() {
            Cursor::Grabbing
        } else if zoomed {
            Cursor::Grab
        } else {
            Cursor::ZoomIn
        })
        .on_wheel(move |ui: &mut Ui, e, tx| {
            zoom_to(ui, tx, made, |zoom| zoom.to(zoom.scale * (e.dy * 0.0025).exp(), middle(e.x, e.y)), false);
            true
        })
        .on_magnify(move |ui: &mut Ui, e, tx| {
            zoom_to(ui, tx, made, |zoom| zoom.to(zoom.scale * (1.0 + e.delta), middle(e.x, e.y)), true);
            true
        })
        .on_press(move |ui: &mut Ui, tx: &mut Tx| {
            let at = tx.press_point().map_or((0.0, 0.0), |at| middle(at.x, at.y));
            zoom_to(ui, tx, made, |zoom| if zoom.is_in() { Zoom::FIT } else { zoom.to(CLICK, at) }, false);
        })
        // The mouse's way to zoom, not a button to a screen reader.
        .role("group")
        .focusable(false)
        .when(zoomed, |stage_box| {
            stage_box.click_slop(3.0).on_drag(move |ui: &mut Ui, drag, tx| {
                let Some(stage) = stage_mut(ui, made) else { return };
                match (drag.phase, stage.panned_from) {
                    (Phase::Down, _) => stage.panned_from = Some((stage.zoom.x, stage.zoom.y)),
                    (Phase::Up, _) => stage.panned_from = None,
                    (Phase::Move, None) => {}
                    (Phase::Move, Some((x, y))) => {
                        zoom_to(ui, tx, made, |zoom| Zoom { x: x + drag.dx, y: y + drag.dy, ..zoom }, true);
                    }
                }
            })
        })
        .when(!zoomed, |stage_box| stage_box.drag_out(move |_: &Ui| Some(DragItem::new().file(&path))))
}
