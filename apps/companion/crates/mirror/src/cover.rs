//! What the screen shows instead of the picture: the phone's name while it connects, and the note that says why the
//! picture is hidden.

use calm_logic_mirror::frame::Size;
use calm_logic_mirror::screenstate::{ANY_PHONE, CONNECT_HINT, CONNECTING_TO, MirrorCover, UNLOCK_LABEL, UNLOCK_LINE, VeilIcon, VeilNote};
use calm_ui::theme::rgb;
use calm_ui::{Parts, Ui, icons, motion};
use rune::{
    Align, Color, Curve, Easing, El, Icon, Shape, ShapeGradient as Gradient, SurfaceFit, Transition, Tx, canvas_with, col, el, text,
};

use crate::screen::unturned;
use crate::session;
use crate::state::can_unlock;
use crate::window::{Scene, cover};

fn white(alpha: f32) -> Color {
    Color::WHITE.alpha(alpha)
}

/// A screen narrower than this, in the smallest windows, has room for a note's words alone.
const SMALL: f32 = 100.0;

// ---- connecting

/// A dark silk behind the phone's name, as calm as the phone's own lock screen. It fades into the first picture.
pub fn connecting(scene: &Scene, size: Size) -> Option<El> {
    let Some(MirrorCover::Connecting { asking }) = scene.page.cover() else { return None };
    let short = size.short() as f32;
    let look = scene.look;
    let name = Some(scene.ui.phone_name().trim()).filter(|name| !name.is_empty()).unwrap_or(ANY_PHONE);
    let (lead, big, small) = ((short * 0.05).clamp(11.0, 14.0), (short * 0.1).clamp(18.0, 34.0), (short * 0.045).clamp(11.0, 13.0));
    let shade = |el: El| el.text_shadow(0.0, 1.0, 14.0, rgb(0x040628, 0.4));
    let words = col()
        .w_full()
        .items_center()
        .px(size.width as f32 * 0.09)
        .child(shade(text(CONNECTING_TO).font(look.weight(lead, 500.0)).color(rgb(0xdee2ff, 0.72)).wrap().align(Align::Center)))
        .child(
            shade(
                text(name)
                    .font(look.weight(big, 600.0).lh(big * 1.15).tracking(big * -0.015))
                    .color(Color::WHITE)
                    .wrap()
                    .align(Align::Center),
            )
            .mt(3.0),
        );
    // Said once the phone was asked for a while: until then nothing needs doing there.
    let hints = scene.page.share.slow && asking;
    let hint = (hints && short >= SMALL).then(|| {
        let line = text(CONNECT_HINT).font(look.style(small).lh(small * 1.45)).color(rgb(0xdee2ff, 0.72)).wrap().align(Align::Center);
        motion::rise(el().absolute(0.0, (size.height / 2.0) as f32 + (short * 0.15).clamp(30.0, 50.0)), 4.0)
            .key("connect-hint")
            .w_full()
            .px(size.width as f32 * 0.12)
            .center()
            .child(line)
    });
    let leaves = Transition::asymmetric(Transition::none(), Transition::opacity());
    Some(
        cover(el())
            .key("connecting")
            .inert()
            .transition(leaves)
            .transition_opacity_motion(motion::fade_in(), Curve::tween(0.25, Easing::EASE_OUT))
            .role("status")
            .label(if hints { format!("{CONNECTING_TO} {name}. {CONNECT_HINT}") } else { format!("{CONNECTING_TO} {name}") })
            .child(silk())
            .child(cover(el()).center().child(words))
            .maybe(hint),
    )
}

/// Deep indigo silk with soft folds of light. It holds still: a window with nothing to say draws no frames.
pub fn silk() -> El {
    cover(canvas_with(|[w, h], _| folds(w, h))).a11y_hidden()
}

fn folds(w: f32, h: f32) -> Shape {
    let whole = [0.0, 0.0, w, h];
    let clear = |color| rgb(color, 0.0);
    let night =
        Gradient::linear_angle(165f32.to_radians(), [(0.0, rgb(0x131b5a, 1.0)), (0.44, rgb(0x0b1040, 1.0)), (1.0, rgb(0x070926, 1.0))]);
    let pool = |x: f32, y: f32, rx: f32, ry: f32, color: u32, alpha: f32| {
        Gradient::radial([w * x, h * y], [w * rx, h * ry], [(0.0, rgb(color, alpha)), (0.72, clear(color))])
    };
    let glow = Gradient::radial(
        [w * 0.4, h * 0.255],
        [w * 0.75, h * 0.375],
        [(0.0, rgb(0x5c74ff, 0.4)), (0.55, rgb(0x5c74ff, 0.12)), (1.0, clear(0x5c74ff))],
    );
    let fold = crease(
        [w * 0.5, h * 0.4],
        [w * 2.4, h * 0.64],
        (174.0, -24.0),
        &[
            (0.26, rgb(0x0a0e34, 0.0)),
            (0.36, rgb(0x0a0e34, 0.3)),
            (0.46, rgb(0x687cff, 0.3)),
            (0.5, rgb(0xc4ceff, 0.22)),
            (0.55, rgb(0x4652d2, 0.24)),
            (0.64, rgb(0x060824, 0.42)),
            (0.78, rgb(0x060824, 0.0)),
        ],
    );
    let violet = crease(
        [w * 0.5, h * 0.79],
        [w * 2.1, h * 0.66],
        (196.0, 16.0),
        &[
            (0.28, rgb(0x080a28, 0.0)),
            (0.4, rgb(0x080a28, 0.32)),
            (0.49, rgb(0x5640d6, 0.3)),
            (0.53, rgb(0xa89cff, 0.15)),
            (0.62, rgb(0x080a28, 0.3)),
            (0.74, rgb(0x080a28, 0.0)),
        ],
    );
    // Darker towards the edges, so the light sits in the middle with the words.
    let edges = Gradient::radial([w * 0.5, h * 0.46], [w * 1.25, h * 0.95], [(0.52, rgb(0x030412, 0.0)), (1.0, rgb(0x030412, 0.55))]);
    [night, pool(0.9, 1.0, 0.85, 0.55, 0x4e2eb2, 0.42), pool(0.18, 0.06, 0.95, 0.6, 0x4050c8, 0.5), glow, fold, violet, edges]
        .into_iter()
        .fold(Shape::new(), |shape, light| shape.rect_gradient(whole, light))
}

/// The gradient a box of `size` around `center` has at a CSS `angle`, with the box turned; both in degrees.
fn crease(center: [f32; 2], size: [f32; 2], (angle, turned): (f32, f32), stops: &[(f32, Color)]) -> Gradient {
    let (sin, cos) = angle.to_radians().sin_cos();
    let half = (size[0] * sin.abs() + size[1] * cos.abs()) / 2.0;
    let (sin, cos) = (angle + turned).to_radians().sin_cos();
    let (x, y) = (sin * half, -cos * half);
    Gradient::linear([center[0] - x, center[1] - y], [center[0] + x, center[1] + y], stops)
}

// ---- a note over the screen

const fn icon_of(icon: VeilIcon) -> &'static Icon {
    match icon {
        VeilIcon::Off => &icons::MOON_02,
        VeilIcon::Lock => &icons::SQUARE_LOCK_02,
        VeilIcon::Hidden => &icons::VIEW_OFF_SLASH,
        VeilIcon::Stopped => &icons::VIEW_OFF,
        VeilIcon::Reconnecting => &icons::WIFI_DISCONNECTED_02,
    }
}

/// The round mark over a note's words.
pub fn mark(scene: &Scene, icon: &'static Icon, size: f32) -> El {
    el().size(52.0, 52.0)
        .radius(26.0)
        .center()
        .fill(white(0.1))
        .border_gradient(1.0, white(0.3), white(0.06))
        .child(scene.look.icon(icon, size).color(white(0.94)).icon_stroke_scale(1.6 / 1.5))
        .a11y_hidden()
}

/// A note's title and line, sized for the screen.
pub fn note_words(scene: &Scene, size: Size, title: &str, line: Option<&str>) -> El {
    let short = size.short() as f32;
    let (big, small) = ((short * 0.07).clamp(13.0, 20.0), (short * 0.05).clamp(11.5, 14.0));
    col()
        .items_center()
        .child(text(title).font(scene.look.weight(big, 600.0).lh(big * 1.3)).color(white(0.94)).wrap().align(Align::Center))
        .maybe(
            line.map(|line| {
                text(line).font(scene.look.style(small).lh(small * 1.45)).color(white(0.72)).wrap().align(Align::Center).mt(6.0)
            }),
        )
}

pub fn veil(scene: &Scene, size: Size, veil: VeilNote) -> El {
    let page = scene.page;
    let unlocks = can_unlock(scene.ui);
    let line = if unlocks { Some(UNLOCK_LINE) } else { veil.line };
    let words = col()
        .items_center()
        .max_w(size.width as f32)
        .px(size.width as f32 * 0.11)
        .maybe((size.short() as f32 >= SMALL).then(|| mark(scene, icon_of(veil.icon), 24.0).mb(16.0)))
        .child(note_words(scene, size, veil.title, line))
        .maybe(page.share.stage.try_again().map(|label| button(scene, size, "try-again", label, session::try_again)))
        .maybe(unlocks.then(|| button(scene, size, "unlock", UNLOCK_LABEL, session::unlock)));
    // The last picture, blurred: enough to know it is the phone, not enough to read.
    let still = page.share.still.as_ref().map(|still| {
        cover(el())
            .scale(1.18)
            .child(unturned(size, page.share.turn).pixels_fit(still, SurfaceFit::Fill).blur(size.short() as f32 * 0.05).saturate(1.35))
    });
    let dim = if still.is_some() { 1.0 } else { 0.4 };
    cover(el())
        .key("veil")
        .transition(Transition::opacity())
        .transition_opacity_motion(Curve::tween(0.28, Easing::EASE_OUT), motion::fade_out())
        .child(
            cover(el())
                .a11y_hidden()
                .inert()
                .child(silk())
                .maybe(still)
                .child(cover(el()).gradient(Color::BLACK.alpha(0.34 * dim), Color::BLACK.alpha(0.5 * dim))),
        )
        .child(motion::rise(cover(el()).center(), 6.0).key(veil.title).role("status").child(words))
}

/// A button on a note: solid for the main thing to do, else only its words. Its presses stay on it and never reach the
/// phone.
pub fn note_button(scene: &Scene, label: &'static str, main: bool, height: f32) -> El {
    let ink = if main { rgb(0x111114, 1.0) } else { white(0.8) };
    let button = motion::pressable(el().h(height).px((height * 0.46).round()).radius(height / 2.0).center())
        .role("button")
        .label(label)
        .child(text(label).font(scene.look.weight((height * 0.4).clamp(12.0, 14.0), 600.0)).color(ink));
    if main { button.fill(white(0.94)).hover_fill(Color::WHITE) } else { button.hover_fill(white(0.14)) }
}

fn button(scene: &Scene, size: Size, key: &'static str, label: &'static str, run: fn(&mut Ui, &mut Tx)) -> El {
    let short = size.short() as f32;
    let button = note_button(scene, label, true, if short < 200.0 { 24.0 } else { 36.0 }).key(key).on_press(run);
    if short < SMALL { button.mt(8.0).px(5.0).scale(0.76) } else { button.mt(20.0) }
}
