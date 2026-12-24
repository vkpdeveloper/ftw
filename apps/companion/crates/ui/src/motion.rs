//! The app's motion, in one place: calm and quick, from the same few springs everywhere.
//!
//! - [`quick`]: something under the pointer answers (switch knobs, a gliding selection, a pressed icon).
//! - [`soft`]: content finds its place (a row, a card that grows).
//! - [`sheet`]: a big surface travels (a page, a sheet).
//! - [`fade_in`], [`fade_out`]: colour and opacity, when nothing moves.
//!
//! Springs can be interrupted and keep their speed; leaving is always shorter than arriving. Nothing loops:
//! a window with nothing to say draws no frames. Rune turns travel into short fades under Reduce Motion.
//!
//! Rune plays an entrance only when input in the window caused the commit. A push or an answer that should be
//! seen to arrive (a toast, a new row) calls `tx.animated()`.

use rune::{Anim, Curve, Easing, El, Spring, SpringPair, Transition, Vec2};

/// Stiffness 560, damping 33, mass 0.8: about 0.2 s, and it lands with a small overshoot.
pub fn quick() -> Spring {
    Spring::from_stiffness_damping(560.0, 33.0, 0.8)
}

/// Stiffness 320, damping 30: about 0.3 s, with a breath of overshoot.
pub fn soft() -> Spring {
    Spring::from_stiffness_damping(320.0, 30.0, 1.0)
}

/// Stiffness 400, damping 34: sheets and other big surfaces.
pub fn sheet() -> Spring {
    Spring::from_stiffness_damping(400.0, 34.0, 1.0)
}

pub fn fade_in() -> Anim {
    Curve::tween(0.18, Easing::EASE_OUT).into()
}

pub fn fade_out() -> Anim {
    Curve::tween(0.12, Easing::EASE_IN).into()
}

/// How much a pressed control gives: buttons and pills, and the icons in the dock, which are small.
pub const PRESS: f32 = 0.96;
pub const PRESS_ICON: f32 = 0.84;
/// How much an icon grows under the pointer.
pub const LIFT_ICON: f32 = 1.12;

/// A plain fade, for what replaces something in place.
pub fn fade(el: El) -> El {
    el.transition(Transition::opacity()).transition_motion(fade_in(), fade_out())
}

/// A row or card in a list: it rises in, and its room closes when it leaves. Give rows a `.key(..)` of their own,
/// so a new order glides. `index` staggers the first rows of a list that opens; use 0 for one that joins later.
pub fn row(el: El, index: usize) -> El {
    el.transition(Transition::offset(0.0, 14.0).combined(Transition::opacity()).springs(SpringPair::new(soft(), soft())))
        .transition_opacity_motion(fade_in(), fade_out())
        .enter_delay(index.min(10) as f32 * 0.015)
        .motion(soft())
}

/// A section of a page, in its place from the top: the page's sections come up one after the other as it opens.
pub fn section(el: El, index: usize) -> El {
    let comes = Transition::offset(0.0, 18.0).combined(Transition::scale(0.985)).combined(Transition::opacity());
    el.transition(comes.springs(SpringPair::new(soft(), soft())))
        .transition_opacity_motion(fade_in(), fade_out())
        .enter_delay(index.min(6) as f32 * 0.028)
}

/// Something that appears in place and settles, as an empty state or a title does.
pub fn rise(el: El, by: f32) -> El {
    el.transition(Transition::offset(0.0, by).combined(Transition::opacity()).springs(SpringPair::new(soft(), soft())))
        .transition_opacity_motion(fade_in(), fade_out())
}

/// What the person just sent: it comes up out of the field below.
pub fn sent(el: El) -> El {
    let spring = Spring::from_stiffness_damping(320.0, 31.0, 1.0);
    el.transition(Transition::offset(0.0, 56.0).combined(Transition::opacity()).springs(SpringPair::new(spring, soft())))
        .transition_opacity_motion(fade_in(), fade_out())
}

/// A small mark that says something ended: a check, a warning.
pub fn pop(el: El) -> El {
    el.transition(Transition::scale(0.9).combined(Transition::opacity()).springs(SpringPair::new(quick(), quick())))
        .transition_opacity_motion(fade_in(), fade_out())
}

/// A menu, a popover or a panel: it grows out of the corner nearest what opened it (`0..=1` across and down).
pub fn popover(el: El, x: f32, y: f32) -> El {
    el.transition(Transition::scale_anchor(0.96, Vec2 { x, y }).combined(Transition::opacity()).springs(SpringPair::new(quick(), quick())))
        .transition_opacity_motion(Curve::tween(0.10, Easing::EASE_OUT), Curve::tween(0.08, Easing::EASE_IN))
}

/// A toast or a strip above the dock.
pub fn toast(el: El) -> El {
    el.transition(Transition::asymmetric(
        Transition::offset(0.0, 14.0).combined(Transition::scale(0.97)).combined(Transition::opacity()),
        Transition::offset(0.0, 8.0).combined(Transition::opacity()),
    ))
    .transition_motion(quick(), Curve::tween(0.16, Easing::EASE_IN))
    .transition_opacity_motion(fade_in(), fade_out())
    .motion(quick())
}

/// A page of the main window. The one before it is nearly gone when it comes. `turn` is 1 when the new page sits
/// further along the dock, -1 when it is nearer, 0 for neither.
pub(crate) fn page(el: El, turn: f32) -> El {
    let (x, y) = if turn == 0.0 { (0.0, 10.0) } else { (30.0 * turn, 0.0) };
    el.transition(Transition::offset(x, y).combined(Transition::opacity()))
        .transition_motion(sheet(), Curve::tween(0.08, Easing::EASE_IN))
        .transition_opacity_motion(Curve::tween(0.16, Easing::EASE_OUT), Curve::tween(0.07, Easing::EASE_IN))
        .enter_delay(0.03)
}

/// How the page before it goes, whichever way it came itself.
pub(crate) fn page_leaves(turn: f32) -> Transition {
    Transition::offset(-16.0 * turn, 0.0).combined(Transition::opacity())
}

/// A button gives a little under the pointer, and comes back on a spring.
pub fn pressable(el: El) -> El {
    el.press_scale(PRESS).press_motion(Curve::tween(0.08, Easing::EASE_OUT), quick())
}
