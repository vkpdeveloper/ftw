//! The window: the phone in the middle, the controls around it, and what the whole window hears.

use std::path::PathBuf;

use calm_logic_mirror::frame::{FrameLayout, Rect, Size};
use calm_logic_mirror::parts::chrome_layout;
use calm_logic_mirror::window::backdrop;
use calm_ui::{Look, Parts, Ui, motion};
use rune::{Cx, Easing, El, PointerButton, PointerEvent, Transition, Tx, el};

use crate::chrome::Skin;
use crate::state::{MAC, MIRROR, Mirror, more_of, pill_of};
use crate::{acts, chrome, files, hands, opaque, panels, phone, session};

/// What every part of the view reads, worked out once.
pub struct Scene<'a> {
    pub ui: &'a Ui,
    pub page: &'a Mirror,
    pub look: Look,
    pub skin: Skin,
    pub win: Size,
    /// The window has the keyboard; the phone looks a touch quieter when it doesn't.
    pub focused: bool,
}

/// Puts an element where the shared layout says.
pub fn at(el: El, rect: Rect) -> El {
    el.absolute(rect.x as f32, rect.y as f32).size(rect.width as f32, rect.height as f32)
}

/// Fills the box it is in, over what is there already.
pub fn cover(el: El) -> El {
    el.pin(Some(0.0), Some(0.0), Some(0.0), Some(0.0))
}

pub fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    ui.frame(cx, MIRROR, |look, cx| {
        let page = ui.page::<Mirror>();
        let (width, height) = cx.window_size();
        let win = Size::new(width.into(), height.into());
        let scene = Scene { ui, page, look, skin: Skin::of(look), win, focused: cx.window_focused() };
        let scale = cx.env().scale;
        root(look.dark).child(stage(&scene, cx)).child(ruler(scale))
    })
}

fn root(dark: bool) -> El {
    let root = el()
        .w_full()
        .h_full()
        .on_mount(session::opened)
        .on_unmount(|ui: &mut Ui, tx: &mut Tx| {
            session::closed(ui);
            tx.live_only();
        })
        .on_layout_tx(|ui: &mut Ui, [_, _, width, height]: [f32; 4], tx: &mut Tx| {
            session::resized(ui, tx, Size::new(width.into(), height.into()));
        })
        .key_layer(hands::key)
        .on_window_focus(hands::window_focused)
        .on_pointer_move_local(|ui: &mut Ui, at: PointerEvent, tx: &mut Tx| {
            hands::moved(ui, tx);
            if !at.pressing {
                files::pointer_moved(ui, tx, at.window_x, at.window_y, false);
            }
        })
        .on_hover_change(|ui: &mut Ui, on, tx: &mut Tx| {
            if on {
                tx.live_only();
            } else {
                hands::left_window(ui, tx);
            }
        })
        .on_any_press(|ui: &mut Ui, _: PointerButton, _: PointerEvent, tx: &mut Tx| {
            hands::moved(ui, tx);
            panels::pressed_beside(ui, tx);
        })
        .on_secondary_press_local(|ui: &mut Ui, at: PointerEvent, tx: &mut Tx| {
            acts::open_menu(ui, tx.mods(), Some((at.window_x, at.window_y)));
        })
        .on_drop_files(|ui: &mut Ui, paths: &[PathBuf], tx: &mut Tx| files::dropped(ui, tx, paths))
        .on_drop_hover(|ui: &mut Ui, on, tx: &mut Tx| {
            files::over(ui, on);
            tx.animated();
        })
        .window_drag();
    let (r, g, b) = backdrop(dark);
    let back = rune::Color::srgb_u8(r, g, b);
    if opaque() { root.fill(back) } else { root }
}

/// Mounts again whenever the window comes to a display with another scale.
fn ruler(scale: f32) -> El {
    el().key(format!("scale-{scale}"))
        .absolute(0.0, 0.0)
        .size(0.0, 0.0)
        .transition(Transition::none())
        .on_mount(move |ui: &mut Ui, tx: &mut Tx| session::rescaled(ui, tx, scale.into()))
}

/// Everything in the window, which comes in and goes out as one.
fn stage(scene: &Scene, cx: &mut Cx<Ui>) -> El {
    let Scene { ui, page, win, .. } = *scene;
    let layout = page.layout(win);
    let more = more_of(ui);
    let pill = pill_of(ui, &more);
    let places = chrome_layout(
        win,
        &FrameLayout { device: chrome::reach(scene, layout.device), ..layout },
        page.chrome(),
        MAC,
        pill.len().max(1) as u32,
    );
    let shows = chrome::shows(page, &pill);
    let middle = (layout.device.x + layout.device.width / 2.0, layout.device.y + layout.device.height / 2.0);
    let (light, scale, y) = match (page.open, page.leaving) {
        (false, _) => (0.0, 0.94, 6.0),
        (true, true) => (0.0, 0.96, 0.0),
        (true, false) => (1.0, 1.0, 0.0),
    };
    let time = if page.leaving { 0.14 } else { 0.34 };
    let ease = rune::Curve::tween(time, Easing::EASE_OUT);
    let origin = (middle.0 / win.width.max(1.0), middle.1 / win.height.max(1.0));
    cover(el())
        .origin(origin.0 as f32, origin.1 as f32)
        .opacity(light)
        .opacity_motion(ease)
        .scale(scale)
        .scale_motion(if page.leaving { ease.into() } else { rune::Anim::from(motion::soft()) })
        .offset(0.0, y)
        .offset_motion(motion::soft())
        .children(chrome::top(scene, cx, &places, shows.controls))
        .child(phone::device(scene, cx, &layout))
        .maybe(chrome::nav(scene, &places, &pill, shows))
        .children(panels::panels(scene, cx, &places, &more, shows.more))
}
