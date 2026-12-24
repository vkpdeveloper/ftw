//! What floats around the phone: close, options, sound and the screenshot handle, the name and who controls it, the
//! phone's buttons, and the delay readout. They show while the pointer is near and slide away after.

use calm_logic_input::delay::{DELAY_WIDTH, DELAY_WIDTH_RELAYED, Place, delay_chip_text, delay_place, delay_readout};
use calm_logic_mirror::drop::{HANDLE_LABEL, HANDLE_TIP};
use calm_logic_mirror::frame::{Rect, Size};
use calm_logic_mirror::launcher::{FrameShows, PillButton, frame_shows};
use calm_logic_mirror::parts::{ChromeLayout, NAV_GAP, NAV_PAD, beside};
use calm_logic_mirror::recording::badge_label;
use calm_logic_mirror::screenstate::MirrorStage;
use calm_logic_mirror::summary::elapsed_words;
use calm_types::action::Action;
use calm_types::protocol::{ControlNav, Feature, LauncherScreen};
use calm_ui::theme::{drop, rgb};
use calm_ui::{Look, Parts, Ui, icons, motion, now};
use rune::{Color, Curve, Cx, Drag, Easing, El, HasPopup, Icon, Phase, Side, SystemMaterial, TextStyle, Tx, col, el, row, text};
use std::time::Duration;

use crate::phone::line;
use crate::state::{MAC, MIRROR, Mirror, can_take};
use crate::window::{Scene, at, cover};
use crate::{acts, files, hands, record};

/// The colours of what floats over the desktop: readable over anything.
#[derive(Clone, Copy)]
pub struct Skin {
    look: Look,
    pub chip: Color,
    pub chip_hover: Color,
    pub ink: Color,
    pub quiet: Color,
}

const RED: u32 = 0xd4342e;

impl Skin {
    pub fn of(look: Look) -> Self {
        if look.dark {
            let ink = rgb(0xf3f3f5, 1.0);
            Self { look, chip: rgb(0x26262a, 0.94), chip_hover: rgb(0x37373c, 0.98), ink, quiet: ink.alpha(0.62) }
        } else {
            let ink = rgb(0x1d1d20, 1.0);
            Self { look, chip: rgb(0xfafafc, 0.94), chip_hover: Color::WHITE, ink, quiet: ink.alpha(0.66) }
        }
    }

    pub fn ink_at(self, alpha: f32) -> Color {
        self.ink.alpha(alpha)
    }

    /// The lit edge and the soft shadow every chip and panel has.
    pub fn ring(self, el: El) -> El {
        let (dark, lit) = (self.look.dark, self.look.glass.is_some());
        let air = if dark { 0.7 } else { 0.4 };
        let edge = match (dark, lit) {
            (true, true) => Color::BLACK.alpha(0.4),
            (true, false) => Color::WHITE.alpha(0.12),
            (false, _) => Color::BLACK.alpha(0.14),
        };
        self.look.rim(el).box_shadow(drop(6.0, 16.0, -8.0, Color::BLACK.alpha(air))).box_shadow(line(0.5, edge))
    }

    /// A capsule beside the phone. On a Mac it is Apple's own glass, which takes the place of its fill; a tint over that
    /// keeps the ink readable on any desktop. One the system draws no glass for keeps the fill.
    fn floats(self, el: El, height: f32, presses: bool) -> El {
        let radius = height / 2.0;
        let el = self.ring(el).radius(radius).fill(self.chip);
        if !self.look.glass.is_some_and(|glass| glass.native && glass.blurs) {
            return if presses { el.hover_fill(self.chip_hover) } else { el };
        }
        let base = if self.look.dark { rgb(0x1c1c20, 1.0) } else { rgb(0xfafafc, 1.0) };
        let tint = cover(rune::el()).radius(radius).fill(base.alpha(0.7)).a11y_hidden();
        let el = el.system_material(SystemMaterial::Glass);
        if presses { el.hover_group().child(tint.group_fill(base.alpha(0.86))) } else { el.child(tint) }
    }
}

/// Which controls show: while connecting they wait for the pointer, once the share is over they stay.
pub fn shows(page: &Mirror, pill: &[PillButton]) -> FrameShows {
    let ended = matches!(page.share.stage, MirrorStage::Ended(_));
    let more = page.live() && pill.contains(&PillButton::More);
    let shows = frame_shows(page.hands.near, ended, page.panels.more, more);
    FrameShows { controls: shows.controls || page.hands.on_buttons, ..shows }
}

/// Fades a control in place, sliding the last points toward the phone. `from` is where it comes from.
fn fades(scene: &Scene, el: El, shows: bool, from: f32) -> El {
    let strength = if scene.focused { 1.0 } else { 0.72 };
    el.opacity(if shows { strength } else { 0.0 })
        .opacity_motion(Curve::tween(0.18, Easing::EASE_OUT))
        .offset(0.0, if shows { 0.0 } else { from })
        .offset_motion(motion::soft())
}

const TOP: f32 = -4.0;
const BOTTOM: f32 = 4.0;

/// What makes something one of the frame's buttons: resting on it, or reaching it by keyboard, keeps them all up.
pub fn frame_ui(el: El) -> El {
    el.no_window_drag().on_hover_change(hands::over_buttons)
}

fn tip(el: El, words: impl Into<String>, side: Side) -> El {
    el.help(words).help_side(side).help_delay(0.4)
}

/// A round button that floats beside the phone.
fn chip(scene: &Scene, rect: Rect, icon: &'static Icon, label: &str, words: &str, shows: bool) -> El {
    let (size, skin) = (rect.width as f32, scene.skin);
    let button = motion::pressable(skin.floats(cover(el()).center(), size, true))
        .role("button")
        .label(label)
        .on_focus_change(hands::button_focused)
        .child(scene.look.icon(icon, (size * 0.52).round()).color(skin.ink).icon_stroke_scale(1.2));
    fades(scene, frame_ui(at(el(), rect)), shows, TOP).child(tip(button, words, Side::Bottom))
}

/// What the middle needs for the way to stop control, or to take it back, and for a recording's time.
const STOP_ROOM: f64 = 76.0;
const TAKE_ROOM: f64 = 104.0;
const RECORD_ROOM: f64 = 78.0;
/// Taking control back with the start of the phone's name before it.
const NAMED_TAKE_ROOM: f64 = 160.0;
/// Close, options, sound and the screenshot handle, side by side, with the gaps round the middle.
const CHIPS_ROOM: f64 = 136.0;

/// What the middle can't do without.
fn needs(scene: &Scene) -> f64 {
    let page = scene.page;
    let recording = page.record.state.elapsed(0).is_some();
    let control = match page.controls() {
        true => STOP_ROOM,
        false if !recording && can_take(scene.ui) => TAKE_ROOM,
        false => 0.0,
    };
    control + if recording { RECORD_ROOM } else { 0.0 }
}

/// How wide the row above the phone is: as the phone, or as much more of a small window as its buttons need.
pub fn reach(scene: &Scene, device: Rect) -> Rect {
    let width = (CHIPS_ROOM + needs(scene).max(90.0)).min(scene.win.width - 12.0).max(device.width);
    Rect { x: device.x - (width - device.width) / 2.0, width, ..device }
}

/// The room between the buttons on the left and those on the right.
fn between(win: Size, buttons: &[Rect]) -> Rect {
    let middle = win.width / 2.0;
    let on_left = |rect: &&Rect| rect.x + rect.width / 2.0 < middle;
    let left = buttons.iter().filter(on_left).map(|rect| rect.right()).fold(0.0, f64::max) + 6.0;
    let right = buttons.iter().filter(|rect| !on_left(rect)).map(|rect| rect.x).fold(win.width, f64::min) - 6.0;
    Rect { x: left, width: (right - left).max(0.0), ..buttons[0] }
}

/// Everything above the phone.
pub fn top(scene: &Scene, cx: &Cx<Ui>, places: &ChromeLayout, shows: bool) -> Vec<El> {
    let page = scene.page;
    let live = page.live();
    let close = chip(scene, places.close, &icons::CANCEL_01, "Stop showing phone screen", "Stop showing phone screen", shows);
    let below = (places.options.x as f32, places.options.bottom() as f32 + 6.0);
    let options = chip(scene, places.options, &icons::MORE_HORIZONTAL, "Options", "Options", shows);
    let mut parts = vec![
        with_button(close, |button| {
            button.key(hands::FIRST_BUTTON).on_press(|ui: &mut Ui, tx: &mut Tx| {
                ui.act(MIRROR, Action::CloseWindow);
                tx.live_only();
            })
        }),
        with_button(options, move |button| {
            button
                .key("mirror-options")
                .has_popup(HasPopup::Menu)
                .on_press(move |ui: &mut Ui, tx: &mut Tx| acts::open_menu(ui, tx.mods(), Some(below)))
        }),
    ];
    let needs = needs(scene);
    let mut title = places.title;
    let mut buttons = vec![places.close, places.options];
    if live {
        let (shot, rest) = beside(places.options, title, MAC);
        // The speaker goes past the handle, toward the middle.
        let (speaker, past) = beside(shot, rest, MAC);
        let sound = scene.ui.has(Feature::MirrorAudio);
        // Stop, taking control back and a recording's time always show. A window too small for these two as well has
        // them in the options menu.
        let fits = |with: &[Rect]| between(scene.win, &[&buttons, with].concat()).width >= needs;
        if fits(&[shot]) {
            let both = sound && fits(&[shot, speaker]);
            buttons.push(shot);
            title = rest;
            parts.push(
                with_button(chip(scene, shot, &icons::IMAGE_DOWNLOAD_02, HANDLE_LABEL, HANDLE_TIP, shows), handle).key("handle-place"),
            );
            if both {
                buttons.push(speaker);
                title = past;
                parts.push(speaker_chip(scene, speaker, shows).key("sound-place"));
            }
        }
    }
    if title.width < needs || (can_take(scene.ui) && title.width < NAMED_TAKE_ROOM) {
        title = between(scene.win, &buttons);
    }
    parts.push(middle(scene, cx, title, shows));
    parts
}

fn speaker_chip(scene: &Scene, place: Rect, shows: bool) -> El {
    let on = scene.page.prefs.sound;
    let (icon, label) =
        if on { (&icons::VOLUME_HIGH, "Stop playing phone audio here") } else { (&icons::VOLUME_MUTE_02, "Play phone audio here") };
    with_button(chip(scene, place, icon, label, label, shows), move |button| {
        button.key("mirror-sound").on_press(move |ui: &mut Ui, tx: &mut Tx| {
            ui.act(MIRROR, Action::MirrorSound { on: !on });
            tx.live_only();
        })
    })
}

/// [`chip`] gives the place that fades; this reaches the button in it.
fn with_button(mut place: El, with: impl FnOnce(El) -> El) -> El {
    let button = place.children.pop().expect("a chip holds its button");
    place.child(with(button))
}

/// Drag it out to drop the screen as a picture; a click saves one. The picture is taken as the button goes down, so
/// the drag starts while it is still held.
fn handle(button: El) -> El {
    button
        .key("mirror-handle")
        .on_drag(|ui: &mut Ui, drag: &mut Drag, tx: &mut Tx| {
            let [x, y] = drag.window;
            tx.live_only();
            match drag.phase {
                Phase::Down => files::handle_pressed(ui, x, y),
                Phase::Move => files::pointer_moved(ui, tx, x, y, true),
                Phase::Up => files::handle_released(ui, tx, drag.cancelled()),
            }
        })
        .on_key(|ui: &mut Ui, event: &rune::KeyEvent, tx: &mut Tx| {
            let clicks = event.key == rune::Key::Enter || event.key == rune::Key::Text(" ".into());
            if clicks && !tx.key_repeat() {
                files::shoot(ui, tx, false);
            }
            clicks
        })
        .on_press(|ui: &mut Ui, tx: &mut Tx| {
            if hands::pressed_from_afar(ui) {
                files::shoot(ui, tx, false);
            }
        })
}

/// The name, who controls the phone, and the time of a recording.
fn middle(scene: &Scene, cx: &Cx<Ui>, place: Rect, shows: bool) -> El {
    let page = scene.page;
    let recording = page.record.state.elapsed(now(cx, page.record.state.elapsed(0).map(|_| Duration::from_millis(500))));
    let title = at(row(), place).center().gap(6.0).maybe(recording.map(|elapsed| badge(scene, elapsed)));
    if page.controls() {
        title.child(control(scene, recording.is_some() || place.width < 150.0, shows))
    } else if recording.is_some() {
        title
    } else {
        title.child(name(scene, place.width < NAMED_TAKE_ROOM, shows))
    }
}

fn capsule() -> El {
    row().h(28.0).radius(14.0).items_center()
}

fn name(scene: &Scene, narrow: bool, shows: bool) -> El {
    let (look, skin) = (scene.look, scene.skin);
    let name = Some(scene.ui.phone_name().trim()).filter(|name| !name.is_empty()).unwrap_or("Phone screen");
    let pill = skin.floats(capsule().px(12.0).gap(6.0).min_w(0.0).shrink(), 28.0, false);
    let takes = can_take(scene.ui);
    // With no room for both, the way back to control goes before the name.
    let pill = if takes && narrow {
        pill.pl(3.0)
    } else {
        pill.child(text(name).font(look.weight(12.5, 600.0)).color(skin.ink).truncate().min_w(0.0).shrink())
    };
    let pill = if takes {
        let take = small(scene, "Take control", 22.0).mr(-9.0).key("take-control").on_press(acts::take_control);
        frame_ui(pill).child(tip(take, "Tap and type on the phone from here again", Side::Bottom))
    } else if scene.page.live() {
        pill.child(text("View only").font(look.style(12.0)).color(skin.quiet))
    } else {
        pill
    };
    fades(scene, pill.key("title"), shows, TOP)
}

/// A quiet button on a chip or a panel.
pub fn small(scene: &Scene, label: &'static str, height: f32) -> El {
    let skin = scene.skin;
    motion::pressable(el().h(height).px(10.0).radius(height / 2.0).center())
        .role("button")
        .label(label)
        .fill(skin.ink_at(0.1))
        .hover_fill(skin.ink_at(0.16))
        .on_focus_change(hands::button_focused)
        .child(text(label).font(scene.look.weight(12.0, 550.0)).color(skin.ink))
}

/// Outside the screen at all times: a red dot while the window's controls are hidden, the full pill with the way to
/// stop while they show or have the keyboard.
fn control(scene: &Scene, narrow: bool, shows: bool) -> El {
    let (look, white) = (scene.look, |alpha| Color::WHITE.alpha(alpha));
    let stop = motion::pressable(el().h(22.0).px(10.0).radius(11.0).center())
        .key("stop-control")
        .role("button")
        .label("Stop")
        .fill(white(0.22))
        .hover_fill(white(0.34))
        .on_focus_change(hands::button_focused)
        .child(text("Stop").font(look.weight(12.0, 550.0)).color(Color::WHITE))
        .on_press(acts::stop_control);
    let pill = frame_ui(scene.skin.ring(capsule()))
        .pl(if narrow { 9.0 } else { 11.0 })
        .pr(3.0)
        .gap(8.0)
        .fill(rgb(RED, 1.0))
        .child(el().size(7.0, 7.0).radius(3.5).fill(Color::WHITE))
        .maybe((!narrow).then(|| text("Controlling").font(look.weight(12.5, 550.0)).color(Color::WHITE)))
        .child(tip(stop, "Stop controlling the phone", Side::Bottom));
    let small = Curve::tween(0.2, Easing::EASE_OUT);
    let dot = el()
        .size(9.0, 9.0)
        .radius(4.5)
        .fill(rgb(RED, 1.0))
        .box_shadow(drop(2.0, 8.0, 0.0, rgb(RED, 0.55)))
        .box_shadow(line(2.5, Color::BLACK.alpha(0.12)))
        .box_shadow(line(2.0, Color::WHITE.alpha(0.9)))
        .opacity(if shows { 0.0 } else { 1.0 })
        .opacity_motion(small)
        .scale(if shows { 0.5 } else { 1.0 })
        .scale_motion(motion::quick());
    let control = el().key("control").center().role("status").label("Controlling");
    let control = if shows { control } else { tip(control, "Controlling", Side::Bottom) };
    control.child(cover(el()).center().inert().a11y_hidden().child(dot)).child(fades(scene, pill, shows, TOP))
}

/// Recording, outside the screen at all times: a red dot and the time; a click stops it.
fn badge(scene: &Scene, elapsed: i64) -> El {
    let skin = scene.skin;
    let badge = motion::pressable(skin.floats(capsule().pl(10.0).pr(11.0).gap(7.0), 28.0, true))
        .key("record-badge")
        .role("button")
        .label(badge_label(elapsed))
        .child(el().size(8.0, 8.0).radius(4.0).fill(rgb(RED, 1.0)))
        .child(text(elapsed_words(elapsed)).font(tabular(scene.look.weight(12.5, 550.0))).color(skin.ink))
        .on_focus_change(hands::button_focused)
        .on_press(record::toggle);
    motion::pop(tip(frame_ui(badge), "Stop recording", Side::Bottom))
}

pub fn tabular(style: TextStyle) -> TextStyle {
    TextStyle { features: "'tnum' 1", ..style }
}

// ---- below the phone

const fn pill_icon(button: PillButton) -> &'static Icon {
    match button {
        PillButton::Nav(ControlNav::Back) => &icons::ARROW_LEFT_01,
        PillButton::Nav(ControlNav::Home) => &icons::HOME_01,
        PillButton::Nav(ControlNav::Recents) => &icons::SQUARE,
        PillButton::Nav(ControlNav::Notifications) | PillButton::Open(LauncherScreen::Notifications) => &icons::NOTIFICATION_03,
        PillButton::Nav(_) | PillButton::Open(_) => &icons::DASHBOARD_SQUARE_01,
        PillButton::More => &icons::SLIDERS_HORIZONTAL,
    }
}

/// The phone's own buttons.
pub fn nav(scene: &Scene, places: &ChromeLayout, pill: &[PillButton], shows: FrameShows) -> Option<El> {
    if pill.is_empty() {
        return None;
    }
    let (skin, size) = (scene.skin, places.nav_button as f32);
    let bar = skin.floats(at(row(), places.nav).padding(NAV_PAD as f32).gap(NAV_GAP as f32), places.nav.height as f32, false);
    let buttons = pill.iter().map(|&button| {
        let more = button == PillButton::More;
        let open = more && shows.more;
        let el = motion::pressable(el().size(size, size).radius(size / 2.0).center())
            .key(button.label())
            .role("button")
            .label(button.label())
            .fill(skin.ink_at(if open { 0.14 } else { 0.0 }))
            .hover_fill(skin.ink_at(if open { 0.14 } else { 0.1 }))
            .on_focus_change(hands::button_focused)
            .child(scene.look.icon(pill_icon(button), (size * 0.55).round()).color(skin.ink).icon_stroke_scale(1.2))
            .on_press(move |ui: &mut Ui, tx: &mut Tx| acts::press_pill(ui, tx, button));
        let el = tip(el, button.tip(), Side::Top);
        if more {
            el.has_popup(HasPopup::Dialog).expanded(open).on_hover_change(|ui: &mut Ui, on, tx: &mut Tx| {
                ui.page_mut::<Mirror>().panels.on_toggle = on;
                tx.live_only();
            })
        } else {
            el
        }
    });
    let bar = frame_ui(bar).key("phone-buttons").role("toolbar").label("Phone buttons").children(buttons);
    Some(fades(scene, bar, shows.controls, BOTTOM))
}

/// Whether the phone is reached through a relay, which the readout says.
fn relayed(scene: &Scene) -> bool {
    scene.ui.phone().is_some_and(|phone| phone.relayed == Some(true))
}

pub fn delay_rect(scene: &Scene, places: &ChromeLayout) -> Rect {
    let nav = Place { x: places.nav.x, y: places.nav.y, width: places.nav.width, height: places.nav.height };
    let place = delay_place(scene.win.width, nav, if relayed(scene) { DELAY_WIDTH_RELAYED } else { DELAY_WIDTH });
    Rect::new(place.x, place.y, place.width, place.height)
}

/// The delay readout: Fast, OK or Slow. What it is made of shows on hover, all of it in the panel a click opens.
pub fn delay(scene: &Scene, place: Rect, shows: bool) -> El {
    let (page, skin) = (scene.page, scene.skin);
    let (open, relayed) = (page.panels.delay, relayed(scene));
    let words = delay_chip_text(&page.delay, relayed);
    let lines = delay_readout(&page.delay, page.share.control, relayed).lines;
    let label = format!("{words}. {}", lines.join(". "));
    let help = format!("{}\n{}", lines.join("\n"), if open { "Click to close the details." } else { "Click for the details." });
    let chip = motion::pressable(skin.floats(cover(el()).center(), place.height as f32, true))
        .key("delay")
        .role("button")
        .label(label)
        .expanded(open)
        .on_focus_change(hands::button_focused)
        .child(text(words).font(tabular(scene.look.style(11.0))).color(if open { skin.ink } else { skin.quiet }))
        .on_press(|ui: &mut Ui, _: &mut Tx| {
            let open = &mut ui.page_mut::<Mirror>().panels.delay;
            *open = !*open;
        });
    fades(scene, frame_ui(at(el(), place)), shows, BOTTOM).child(tip(chip, help, Side::Top))
}

/// The plate of a card that opens over the window: More, the delay's numbers, the keys.
pub fn card(scene: &Scene, radius: f32) -> El {
    let skin = scene.skin;
    skin.ring(frame_ui(col()))
        .box_shadow(drop(18.0, 40.0, -18.0, Color::BLACK.alpha(0.55)))
        .radius(radius)
        .fill(skin.chip)
        .backdrop_blur(rune::BackdropBlur::new(28.0).saturate(1.8))
        .hit()
}
