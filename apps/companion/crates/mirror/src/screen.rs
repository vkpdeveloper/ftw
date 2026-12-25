//! The phone's screen: the live picture, the layer the pointer and the keyboard work on, and what lies over them.
//!
//! The picture is a native surface under everything else, so a new frame redraws it and nothing else.

use calm_logic_mirror::frame::{FrameLayout, Rect, Size, Turn};
use calm_logic_mirror::parts::punch_hole;
use calm_ui::theme::rgb;
use calm_ui::{Parts, Ui, motion};
use rune::{
    Color, Cursor, Curve, Cx, Easing, El, PointerButton, PointerEvent, Shadow, SurfaceFit, TextDecoration, Transition, Tx, el, text,
};

use crate::hands::{Dot, SCREEN};
use crate::phone::{line, smooth};
use crate::window::{Scene, at, cover};
use crate::{bar, cover as covers, hands, notes};

/// The dot under a press.
const DOT: f32 = 26.0;

pub fn screen(scene: &Scene, cx: &mut Cx<Ui>, layout: &FrameLayout) -> El {
    let page = scene.page;
    let size = layout.screen.size();
    let framed = page.prefs.framed;
    let (controls, veil) = (page.controls(), page.veil());
    let hole = punch_hole(size, layout.landscape);
    let note_top = if layout.landscape { 10.0 } else { hole.bottom() + 10.0 };
    let outline = if framed {
        el()
    } else {
        // Without a frame, a hairline keeps a dark picture apart from a dark desktop.
        el().box_shadow(line(0.5, Color::BLACK.alpha(0.3)))
    };
    let glass = smooth(cover(el()), layout.radius)
        .clip_rounded(layout.radius as f32)
        .fill(Color::BLACK)
        .maybe((page.live() && veil.is_none()).then(|| picture(scene, size)))
        .child(touch(controls))
        .maybe(page.share.top.as_ref().filter(|_| page.top_on()).map(|look| bar::bar(scene, cx, size, framed.then_some(hole), look)))
        .maybe(covers::connecting(scene, size))
        .maybe(veil.map(|veil| covers::veil(scene, size, veil)));
    let glass = if controls { glass.children(page.hands.marks.iter().map(dot)).maybe(composing(scene, size)) } else { glass };
    let glass = if framed { glass.child(punch(hole)).child(glare()).child(rim(layout.radius)) } else { glass };
    let glass = glass.children(notes::notes(scene, cx, size, note_top)).child(notes::drop_overlay(scene, size, layout.radius));
    smooth(at(outline, layout.screen), layout.radius).no_window_drag().child(glass)
}

/// A box for a picture that lies as the phone sent it, before a turn by hand: its middle is the screen's.
pub fn unturned(size: Size, turn: Turn) -> El {
    let own = turn.shown(size);
    at(el(), Rect::new((size.width - own.width) / 2.0, (size.height - own.height) / 2.0, own.width, own.height))
        .rotate(f32::from(turn.degrees()).to_radians())
}

fn picture(scene: &Scene, size: Size) -> El {
    let page = scene.page;
    let Some(watch) = &page.watch else { return cover(el()) };
    // The decoder turns its pictures itself.
    let live = cover(watch.decoder.view(SurfaceFit::Fill));
    // A phone that sends black for what it only stopped drawing: the last good picture stays.
    let held = watch.kept().filter(|_| page.share.picture.held);
    cover(el().a11y_hidden())
        .key("picture")
        .transition(Transition::none())
        .child(live)
        .maybe(held.map(|kept| unturned(size, page.share.turn).key("held").pixels_fit(&kept, SurfaceFit::Fill)))
}

/// What hears the pointer and the keyboard. It lies over the picture and under everything that has buttons.
fn touch(controls: bool) -> El {
    let layer = cover(el()).key(SCREEN);
    if !controls {
        return layer.a11y_hidden();
    }
    layer
        .hit()
        .cursor(Cursor::Pointer)
        .role("application")
        .label("Type on the phone")
        .focusable(true)
        .no_focus_ring()
        // Here as well as on the window: Space, Tab and the arrows would press and move the focus before it.
        .on_key(hands::key)
        .pointer_buttons([PointerButton::Middle, PointerButton::Secondary])
        .on_drag(hands::dragged)
        .on_pointer_move_local(hands::hovered)
        .on_hover_change(hands::left)
        .on_wheel(hands::wheeled)
        .on_magnify(hands::pinched)
        // Right click is back on the phone here, not the window's menu.
        .on_secondary_press_local(|_: &mut Ui, _: PointerEvent, tx: &mut Tx| tx.live_only())
        // The input method's own window opens where the words being composed show.
        .child(el().pin(Some(0.0), None, Some(0.0), Some(0.0)).h_frac(0.14).center().child(el().size(1.0, 1.0).ime_cursor()))
}

/// Where the finger is, before the phone's own picture says so.
fn dot(dot: &Dot) -> El {
    let press = Curve::tween(0.05, Easing::EASE_OUT);
    let grow = Curve::tween(0.12, Easing::EASE_OUT);
    let lift = Curve::tween(0.22, Easing::EASE_OUT);
    el().absolute(-DOT / 2.0, -DOT / 2.0).size(DOT, DOT).live_offset(&dot.at).inert().a11y_hidden().child(
        cover(el())
            .radius(DOT / 2.0)
            .fill(Color::WHITE.alpha(0.3))
            .box_shadow(line(1.0, Color::BLACK.alpha(0.16)))
            .box_shadow(Shadow { x: 0.0, y: 1.0, blur: 6.0, spread: 0.0, color: Color::BLACK.alpha(0.18), inset: false })
            .live_scale(dot.size.smooth_with(grow).rest_with(lift))
            .live_opacity(dot.light.smooth_with(press).rest_with(lift)),
    )
}

/// The words an input method is still composing, as the phone gets them only once they are done.
fn composing(scene: &Scene, size: Size) -> Option<El> {
    let words = scene.page.hands.control.composing().filter(|words| !words.is_empty())?;
    let style = scene.look.style(15.0).lh(15.0 * 1.35);
    let ink = Color::WHITE.alpha(0.95);
    let underline = TextDecoration::underline(0..words.len()).dotted().color(Color::WHITE.alpha(0.5));
    let pill = el()
        .max_w(size.width as f32 * 0.88)
        .radius(999.0)
        .px(14.0)
        .py(6.0)
        .fill(Color::BLACK.alpha(0.78))
        .child(text(words).font(style).color(ink).truncate().text_decoration(underline));
    // The words' middle is on the line where the input method opens.
    let row = 15.0 * 1.35 + 12.0;
    let place = el().pin(Some(0.0), None, Some(0.0), Some(size.height as f32 * 0.14 - row / 2.0)).center().child(pill);
    Some(motion::fade(place).key("composing").a11y_hidden())
}

/// The camera, drawn as glass: a dark lens with a violet and a white glint.
fn punch(hole: Rect) -> El {
    let glint = |x: f32, y: f32, reach: f32, clear: f32, color: Color| {
        let size = hole.width as f32;
        let stops = [(0.0, color), (reach / clear, color), (1.0, color.alpha(0.0))];
        rune::Shape::new().rect_gradient([0.0, 0.0, size, size], rune::ShapeGradient::radial([x * size, y * size], clear * size, stops))
    };
    let lens = rune::Shape::new().rect_gradient(
        [0.0, 0.0, hole.width as f32, hole.height as f32],
        rune::ShapeGradient::radial(
            [hole.width as f32 / 2.0, hole.height as f32 / 2.0],
            // To the corner, as CSS measures it.
            hole.width as f32 * std::f32::consts::FRAC_1_SQRT_2,
            [
                (0.0, 0x171c36),
                (0.18, 0x171c36),
                (0.3, 0x090b17),
                (0.4, 0x0f1118),
                (0.49, 0x050507),
                (0.55, 0x2a2d33),
                (0.6, 0x0e0f11),
                (0.68, 0x000000),
            ]
            .map(|(at, color)| (at, rgb(color, 1.0))),
        ),
    );
    let radius = hole.width as f32 / 2.0;
    at(el(), hole)
        .radius(radius)
        .box_shadow(line(1.5, Color::WHITE.alpha(0.04)))
        .box_shadow(line(1.0, Color::BLACK.alpha(0.95)))
        .inert()
        .a11y_hidden()
        .child(
            cover(el())
                .radius(radius)
                .clip_rounded(radius)
                .child(cover(rune::canvas(lens)))
                .child(cover(rune::canvas(glint(0.62, 0.66, 0.07, 0.14, rgb(0x788cff, 0.22)))))
                .child(cover(rune::canvas(glint(0.36, 0.32, 0.06, 0.11, Color::WHITE.alpha(0.7))))),
        )
}

/// Light from the top left across the glass, over everything the screen shows.
fn glare() -> El {
    let white = |alpha| Color::WHITE.alpha(alpha);
    cover(el()).linear_gradient(160f32.to_radians(), [(0.0, white(0.05)), (0.24, white(0.015)), (0.42, white(0.0))]).inert().a11y_hidden()
}

/// The dark seam where the screen meets the glass around it.
fn rim(radius: f64) -> El {
    let seam = Shadow { x: 0.0, y: 0.0, blur: 0.0, spread: 1.0, color: Color::BLACK.alpha(0.55), inset: true };
    smooth(cover(el()), radius).box_shadow(seam).inert().a11y_hidden()
}
