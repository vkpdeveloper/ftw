//! The phone around the screen, drawn so it never touches the picture: the side keys standing a little out of the
//! rail, the rail and the black glass, hairline antenna bands and the earpiece. Seen from the front and lit from
//! above, so the light stays put when the phone turns.

use std::f32::consts::{FRAC_PI_2, PI};

use calm_logic_mirror::frame::{FrameLayout, Rect};
use calm_logic_mirror::parts::{KeySide, SideKey, antenna_bands, earpiece, side_keys};
use calm_types::protocol::ControlNav;
use calm_ui::theme::{drop, rgb};
use calm_ui::{Ui, motion};
use rune::{Anim, Color, Curve, Cx, Drag, Easing, El, Key, KeyEvent, Phase, Shadow, Side, Tx, el};

use crate::chrome::frame_ui;
use crate::window::{Scene, at, cover};
use crate::{hands, screen};

/// A line of light or shade along the inside of an edge.
fn edge(y: f32, spread: f32, color: Color) -> Shadow {
    Shadow { x: 0.0, y, blur: 0.0, spread, color, inset: true }
}

/// A hairline around the outside.
pub fn line(width: f32, color: Color) -> Shadow {
    Shadow { x: 0.0, y: 0.0, blur: 0.0, spread: width, color, inset: false }
}

/// A corner that eases into its sides, as the phone's own glass does.
pub fn smooth(el: El, radius: f64) -> El {
    el.radius(radius as f32).continuous_corners()
}

pub fn device(scene: &Scene, cx: &mut Cx<Ui>, layout: &FrameLayout) -> El {
    let page = scene.page;
    let radius = layout.radius + layout.bezel;
    let framed = page.prefs.framed;
    let keys = if framed { side_keys(layout.device.size(), layout.bezel, layout.landscape) } else { Vec::new() };
    let works = page.controls();
    let device = at(el(), layout.device).key("device");
    let turns =
        |device: El| device.live_scale(page.spin.scale.smooth(motion::sheet())).live_rotation(page.spin.angle.smooth(motion::sheet()));
    let device = if cx.system_reduced_motion() { device } else { turns(device) };
    let device = device.child(shadow(scene, radius)).children(keys.iter().map(|key| {
        if works { working_key(scene, key) } else { key_shape(scene, key, key.rect, false).key(format!("{} shape", key.label)) }
    }));
    let device = if framed { device.children(body(scene, layout, radius, &keys)) } else { device };
    device.child(screen::screen(scene, cx, layout))
}

/// Contact, body and air: three soft shadows and two hairlines, quieter while another window has the keyboard.
fn shadow(scene: &Scene, radius: f64) -> El {
    let dark = scene.look.dark;
    let [line_at, contact, near, body, air] = if dark { [0.2, 0.4, 0.36, 0.46, 0.55] } else { [0.04, 0.16, 0.16, 0.24, 0.3] };
    let black = |alpha| Color::BLACK.alpha(alpha);
    smooth(cover(el()), radius)
        .box_shadow(drop(22.0, 40.0, -20.0, black(air)))
        .box_shadow(drop(14.0, 26.0, -10.0, black(body)))
        .box_shadow(drop(4.0, 10.0, -3.0, black(near)))
        .box_shadow(drop(1.0, 1.5, 0.0, black(contact)))
        .box_shadow(line(0.5, black(line_at)))
        .opacity(if scene.focused { 1.0 } else { 0.62 })
        .opacity_motion(motion::fade_in())
        .a11y_hidden()
}

fn body(scene: &Scene, layout: &FrameLayout, radius: f64, keys: &[SideKey]) -> Vec<El> {
    let dark = scene.look.dark;
    let (rail, device) = (layout.rail, layout.device.size());
    let metal = if dark {
        [(0.0, 0x5d5f65), (0.14, 0x414348), (0.5, 0x313337), (0.86, 0x37393e), (1.0, 0x47494e)]
    } else {
        [(0.0, 0xeceef1), (0.14, 0xd3d5da), (0.5, 0xc3c6cc), (0.86, 0xcbced3), (1.0, 0xdcdee2)]
    };
    let (outline, top, bottom, chamfer) = if dark {
        (Color::BLACK.alpha(0.82), 0.3, Color::BLACK.alpha(0.3), 0.16)
    } else {
        (rgb(0x1c1e24, 0.42), 0.95, rgb(0x14161c, 0.16), 0.55)
    };
    let glass = Rect::new(rail, rail, device.width - rail * 2.0, device.height - rail * 2.0);
    let sheen = if dark { (0.05, 0.01) } else { (0.07, 0.015) };
    let band = if dark { Color::BLACK.alpha(0.5) } else { rgb(0x484c56, 0.34) };
    let mut parts = vec![
        smooth(cover(el()), radius)
            .linear_gradient(PI, metal.map(|(at, color)| (at, rgb(color, 1.0))))
            .box_shadow(line(0.5, outline))
            .box_shadow(edge(0.75, 0.0, Color::WHITE.alpha(top)))
            .box_shadow(edge(-0.75, 0.0, bottom))
            .a11y_hidden(),
        smooth(at(el(), glass), radius - rail)
            .fill(rgb(if dark { 0x030304 } else { 0x060607 }, 1.0))
            .box_shadow(line(1.1, Color::WHITE.alpha(chamfer)))
            .box_shadow(line(0.5, Color::BLACK.alpha(0.75)))
            .box_shadow(edge(0.5, 0.0, Color::WHITE.alpha(0.07)))
            .a11y_hidden()
            .child(smooth(cover(el()), radius - rail).linear_gradient(
                165f32.to_radians(),
                [(0.0, Color::WHITE.alpha(sheen.0)), (0.26, Color::WHITE.alpha(sheen.1)), (0.44, Color::WHITE.alpha(0.0))],
            )),
    ];
    parts.extend(antenna_bands(device, rail, layout.landscape).into_iter().map(|rect| at(el(), rect).fill(band).a11y_hidden()));
    parts.extend(keys.iter().map(|key| at(el(), key.cut).radius(1.0).fill(Color::BLACK.alpha(0.28)).a11y_hidden()));
    parts.extend(earpiece(device, layout.bezel, rail, layout.landscape).map(|slit| {
        at(el(), slit)
            .radius(slit.size().short() as f32 / 2.0)
            .fill(Color::BLACK)
            .box_shadow(drop(0.5, 0.0, 0.0, Color::WHITE.alpha(0.1)))
            .box_shadow(edge(0.5, 0.0, Color::BLACK))
            .a11y_hidden()
    }));
    parts
}

/// One side key as it looks. It goes on under the rail, which covers its inner, rounded end.
fn key_shape(scene: &Scene, key: &SideKey, rect: Rect, down: bool) -> El {
    let dark = scene.look.dark;
    let metal = if dark {
        [(0.0, 0x26272b), (0.4, 0x4b4d53), (0.6, 0x56585e), (1.0, 0x37393d)]
    } else {
        [(0.0, 0xa6a9b0), (0.4, 0xdfe1e4), (0.6, 0xeceef0), (1.0, 0xc4c7cc)]
    };
    let (angle, inward) = match key.side {
        KeySide::Right => (FRAC_PI_2, (-1.0, 0.0)),
        KeySide::Top => (0.0, (0.0, 1.0)),
    };
    let (more, deep) = (key.out, if key.side == KeySide::Right { rect.width } else { rect.height });
    let rect = match key.side {
        KeySide::Right => Rect { x: rect.x - more, width: deep + more, ..rect },
        KeySide::Top => Rect { height: deep + more, ..rect },
    };
    let shade = |(at, color): (f64, u32)| (((more + at * deep) / (more + deep)) as f32, rgb(color, 1.0));
    let sink = if down { key.out as f32 * 0.6 } else { 0.0 };
    let travel: Anim = if down { Curve::tween(0.07, Easing::EASE_OUT).into() } else { motion::quick().into() };
    let (outline, light) = if dark { (Color::BLACK.alpha(0.75), 0.22) } else { (rgb(0x1c1e24, 0.38), 0.8) };
    at(el(), rect)
        .radius(key.out as f32)
        .linear_gradient(angle, metal.map(shade))
        .box_shadow(Shadow { x: 0.5, y: 0.75, blur: 1.0, spread: 0.0, color: Color::BLACK.alpha(0.16), inset: false })
        .box_shadow(line(0.5, outline))
        .box_shadow(edge(0.5, 0.0, Color::WHITE.alpha(light)))
        .offset(inward.0 * sink, inward.1 * sink)
        .offset_motion(travel)
        .brightness(if down { 0.92 } else { 1.0 })
        .a11y_hidden()
}

/// A side key that works: it sinks into the rail while held and springs back on release. The button is the key and
/// some room beyond the edge, so a key a few points proud is still easy to hit. Volume repeats while it is held,
/// lock goes once. The keyboard stays with the phone's screen after a click.
fn working_key(scene: &Scene, key: &SideKey) -> El {
    let nav: ControlNav = key.action;
    let down = scene.page.hands.holding == Some(nav);
    let inside = Rect::new(key.rect.x - key.hit.x, key.rect.y - key.hit.y, key.rect.width, key.rect.height);
    let presses = |event: &KeyEvent| event.key == Key::Enter || event.key == Key::Text(" ".to_owned());
    frame_ui(at(el(), key.hit))
        .key(key.label)
        .role("button")
        .label(key.label)
        .help(key.label)
        .help_side(if key.side == KeySide::Right { Side::Left } else { Side::Bottom })
        .help_delay(0.4)
        .hover_brightness(1.08)
        .on_drag(move |ui: &mut Ui, drag: &mut Drag, tx: &mut Tx| match drag.phase {
            Phase::Down => hands::key_down(ui, tx, nav),
            Phase::Move => tx.live_only(),
            Phase::Up => hands::key_up(ui, tx),
        })
        .on_key(move |ui: &mut Ui, event: &KeyEvent, tx: &mut Tx| {
            let mine = presses(event);
            if mine && !tx.key_repeat() {
                hands::key_down(ui, tx, nav);
            }
            mine
        })
        .on_key_up(move |ui: &mut Ui, event: &KeyEvent, tx: &mut Tx| {
            let mine = presses(event);
            if mine {
                hands::key_up(ui, tx);
            }
            mine
        })
        .on_press(move |ui: &mut Ui, tx: &mut Tx| {
            if hands::pressed_from_afar(ui) {
                hands::nav(ui, tx, nav, false);
            }
        })
        // Keeps the keyboard with the phone's screen after a click.
        .preserve_focus_on_press(true)
        .on_focus_change(hands::button_focused)
        .child(key_shape(scene, key, inside, down))
}
