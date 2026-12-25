//! Short lines and cards over the screen: what was said, a saved recording, the screen share protection hint, files on
//! their way, and the drop zone. A press on a card never reaches the phone.

use calm_logic::shareprotection::{PROTECTION_LINE, PROTECTION_TITLE};
use calm_logic_mirror::drop::{DropVerdict, SENDING_ROOM, STOP_COPYING, STOP_INSTALLING, drop_share, sending_note, sent_line};
use calm_logic_mirror::frame::Size;
use calm_logic_mirror::recording::saved_note;
use calm_types::action::Action;
use calm_types::bridge::DropProgress;
use calm_ui::theme::{drop, rgb};
use calm_ui::{Ui, icons, motion};
use rune::{BackdropBlur, Color, Cx, El, LineCap, Shape, StrokeStyle, Tx, canvas_with, col, el, row, text};

use crate::cover::{mark, note_button, note_words};
use crate::state::{MIRROR, Mirror};
use crate::window::{Scene, cover};
use crate::{files, record};

fn white(alpha: f32) -> Color {
    Color::WHITE.alpha(alpha)
}

/// The dark glass under every note. It lies over the phone's picture, so it is dark whatever the theme.
fn plate(scene: &Scene, radius: f32, el: El) -> El {
    let look = scene.look.always_dark();
    let el = el.radius(radius).hit();
    match look.glass {
        Some(glass) if glass.blurs => look.rim(el.fill(rgb(0x1b1b1f, 0.8)).backdrop_blur(BackdropBlur::new(24.0).saturate(1.8))),
        Some(_) => look.rim(el.fill(rgb(0x1b1b1f, 1.0))),
        None => el.fill(Color::BLACK.alpha(0.82)),
    }
    .box_shadow(drop(6.0, 20.0, -6.0, Color::BLACK.alpha(0.45)))
}

/// Across the screen's middle at `top`; the note glides when the card above it comes or goes.
fn placed(key: String, top: f64, note: El) -> El {
    motion::toast(el().pin(Some(0.0), None, Some(0.0), None).key(key).h(0.0).items_start().justify_center().offset(0.0, top as f32))
        .offset_motion(motion::soft())
        .role("status")
        .child(note)
}

pub fn notes(scene: &Scene, cx: &Cx<Ui>, size: Size, top: f64) -> Vec<El> {
    let page = scene.page;
    let drop = scene.ui.snap.drop.as_ref();
    let under = if drop.is_some() { top + SENDING_ROOM } else { top };
    let mut notes = Vec::new();
    if let Some(note) = &page.note {
        let words = text(&note.words).font(scene.look.style(12.5).lh(17.0)).color(white(0.92)).wrap().min_w(0.0).shrink();
        let pill = plate(scene, 16.0, row()).max_w(size.width as f32 * 0.88).px(14.0).py(7.0).child(words);
        notes.push(placed(format!("note-{}", note.id), under, pill));
    } else if let Some(folder) = page.record.state.note(cx.unix_ms()) {
        notes.push(placed("saved".into(), under, saved(scene, size, folder)));
    }
    if page.share.hint_shows {
        notes.push(protection(scene, size));
    }
    notes.extend(drop.map(|drop| placed("sending".into(), top, sending(scene, size, drop))));
    notes
}

fn saved(scene: &Scene, size: Size, folder: &str) -> El {
    let show = note_button(scene, "Show", true, 26.0).key("show-recording").on_press(|ui: &mut Ui, tx: &mut Tx| {
        record::show(ui);
        tx.animated();
    });
    plate(scene, 17.0, row())
        .max_w(size.width as f32 * 0.88)
        .pl(14.0)
        .pr(4.0)
        .py(4.0)
        .gap(10.0)
        .items_center()
        .child(text(saved_note(folder)).font(scene.look.style(12.5)).color(white(0.92)).truncate().min_w(0.0).shrink())
        .child(show)
}

/// Points to the phone's own switch, at the foot of the screen.
fn protection(scene: &Scene, size: Size) -> El {
    let close = |ui: &mut Ui, tx: &mut Tx| {
        ui.page_mut::<Mirror>().share.hint_closed = true;
        crate::session::sync(ui, tx);
        tx.animated();
    };
    let never = move |ui: &mut Ui, tx: &mut Tx| {
        ui.act(MIRROR, Action::MirrorHideProtectionHint);
        close(ui, tx);
    };
    let card = plate(scene, 22.0, col())
        .w((size.width as f32 * 0.88).min(300.0))
        .pt(14.0)
        .px(16.0)
        .pb(10.0)
        .child(text(PROTECTION_TITLE).font(scene.look.weight(13.5, 600.0).lh(18.0)).color(white(0.94)).wrap())
        .child(text(PROTECTION_LINE).font(scene.look.style(12.0).lh(17.0)).color(white(0.72)).wrap().mt(4.0))
        .child(
            row()
                .justify_end()
                .gap(6.0)
                .mt(12.0)
                .mr(-6.0)
                .child(note_button(scene, "Don't show again", false, 28.0).key("hint-never").on_press(never))
                .child(note_button(scene, "Got it", true, 28.0).key("hint-close").on_press(close)),
        );
    let bottom = (size.short() as f32 * 0.05).clamp(10.0, 18.0);
    motion::toast(el().pin(Some(0.0), None, Some(0.0), Some(bottom)).justify_center()).key("protection").role("status").child(card)
}

/// The file going now, a bar of the whole drop, how much is there, and Stop.
fn sending(scene: &Scene, size: Size, drop: &DropProgress) -> El {
    let label = if drop.install == Some(true) { STOP_INSTALLING } else { STOP_COPYING };
    let stop = motion::pressable(el().size(20.0, 20.0).radius(10.0).center())
        .key("stop-sending")
        .role("button")
        .label(label)
        .fill(white(0.14))
        .hover_fill(white(0.24))
        .child(scene.look.icon(&icons::CANCEL_01, 13.0).color(Color::WHITE).icon_stroke_scale(2.0 / 1.5))
        .on_press(|ui: &mut Ui, tx: &mut Tx| {
            ui.act(MIRROR, Action::MirrorCancelDrop);
            tx.live_only();
        });
    let name =
        text(sending_note(drop)).font(scene.look.weight(12.5, 500.0).lh(18.0)).color(white(0.94)).truncate().grow(1.0).min_w(0.0).shrink();
    let bar = el()
        .w_full()
        .h(3.0)
        .radius(1.5)
        .fill(white(0.16))
        .clip_rounded(1.5)
        .a11y_hidden()
        .child(el().h(3.0).w_frac(drop_share(drop) as f32).radius(1.5).fill(white(0.86)).frame_motion(motion::soft()));
    plate(scene, 18.0, col())
        .w((size.width as f32 * 0.88).min(300.0))
        .pt(9.0)
        .pr(9.0)
        .pb(10.0)
        .pl(14.0)
        .gap(6.0)
        .child(row().w_full().items_center().gap(8.0).child(name).child(stop))
        .child(bar)
        .child(
            text(sent_line(drop))
                .font(rune::TextStyle { features: "'tnum' 1", ..scene.look.style(11.5).lh(15.0) })
                .color(white(0.7))
                .truncate(),
        )
}

/// Over the screen while files are dragged over the window.
pub fn drop_overlay(scene: &Scene, size: Size, radius: f64) -> El {
    let place = cover(el()).key("drop").inert();
    if !scene.page.files.drag.shows_overlay() {
        return place.a11y_hidden();
    }
    let verdict = files::verdict(scene.ui);
    let short = size.short() as f32;
    let inset = (short * 0.04).clamp(8.0, 16.0);
    let (ok, title, line) = match &verdict {
        DropVerdict::Send { title } => (true, title.as_str(), None),
        DropVerdict::Refuse { title, line } => (false, *title, Some(*line)),
    };
    let corner = (radius as f32 - inset).max(10.0);
    let color = white(if ok { 0.62 } else { 0.42 });
    let ring = canvas_with(move |[w, h], _| {
        let (r, right, bottom) = (corner, w - 0.75, h - 0.75);
        let path = format!(
            "M{x} .75H{far}A{r} {r} 0 0 1 {right} {x}V{low}A{r} {r} 0 0 1 {far} {bottom}H{x}A{r} {r} 0 0 1 .75 {low}V{x}A{r} {r} 0 0 1 {x} .75Z",
            x = r + 0.75,
            far = right - r,
            low = bottom - r,
        );
        Shape::new().stroke_svg_styled(&path, 1.5, &StrokeStyle::default().with_cap(LineCap::Butt).with_dash_array([4.5, 4.5]), color)
    })
    .pin(Some(inset), Some(inset), Some(inset), Some(inset));
    let ring = if ok { ring.radius(corner).fill(rgb(0xffffff, 0.04)) } else { ring };
    let words = col()
        .items_center()
        .px(size.width as f32 * 0.11)
        .child(mark(scene, if ok { &icons::UPLOAD_04 } else { &icons::ALERT_02 }, 24.0).mb(16.0))
        .child(note_words(scene, size, title, line));
    let zone = motion::fade(cover(el()))
        .key(if ok { "drop-ok" } else { "drop-no" })
        .fill(Color::BLACK.alpha(0.5))
        .backdrop_blur(BackdropBlur::new(short * 0.03).saturate(1.2))
        .role("status")
        .child(motion::pop(ring.key("ring")))
        .child(motion::rise(cover(el()).center(), 8.0).child(words));
    place.child(zone)
}
