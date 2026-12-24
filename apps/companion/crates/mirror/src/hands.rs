//! The computer's hands on the phone: pointer, wheel, pinch, keys and what an input method writes.
//!
//! Nothing here asks for a view commit unless something the view shows changed, so a drag costs a message to the
//! phone and one live value.

use std::time::Duration;

use calm_logic_input::control::{Ask, AskId, Button, Control, Effect, Features, Focus, KeyPress, KeyResult, Press, Wheel};
use calm_logic_input::geometry::{Screen, Size, spot};
use calm_logic_input::hold::HoldKey;
use calm_logic_input::typing;
use calm_logic_input::wheel::WheelUnit;
use calm_logic_mirror::shortcuts::Shortcut;
use calm_types::Millis;
use calm_types::action::{Action, Answer, Reply};
use calm_types::bridge::MirrorDo;
use calm_types::protocol::{ControlNav, Feature, InputKey};
use calm_ui::{TimerId, Ui};
use rune::{Drag, Ime, Key, KeyEvent, Live, MagnifyEvent, Phase, PointerButton, PointerEvent, Tx, WheelEvent};
use serde_json::Value;

use crate::state::{MAC, MIRROR, Mirror, now};
use crate::{acts, files, session};

/// The phone's screen. It has the keyboard while this computer controls the phone.
pub const SCREEN: &str = "mirror-screen";
/// F6 goes here.
pub const FIRST_BUTTON: &str = "mirror-close";

/// A tick this close rides the window's frames; a later one waits in a timer.
const SOON: f64 = 50.0;
/// The frame's buttons stay this long after the pointer moved.
const NEAR: Millis = 2500;
/// The pointer that only moves over the screen, no button down.
const HOVER: u64 = 0;

pub struct Hands {
    pub control: Control,
    pub marks: [Dot; 3],
    tick: Option<Tick>,
    /// Volume repeats while its key is held, like the phone's own.
    hold: HoldKey,
    pub holding: Option<ControlNav>,
    /// When the pointer last let go of a button that follows it down and up.
    let_go: f64,
    /// The pointer is over the window and moved lately, or rests on one of the frame's buttons.
    pub near: bool,
    over_buttons: bool,
    moved_at: Millis,
    near_waits: Option<TimerId>,
    /// The keyboard is on one of the frame's buttons.
    pub on_buttons: bool,
    composing: bool,
    /// The press the phone is to answer.
    pressing: Option<AskId>,
}

/// The next tick is on its way.
enum Tick {
    Frames,
    Timer(f64, TimerId),
}

/// The soft dot under a press, moved without a commit.
#[derive(Clone)]
pub struct Dot {
    pub at: Live<[f32; 2]>,
    pub size: Live<f32>,
    pub light: Live<f32>,
    down: bool,
}

impl Default for Dot {
    fn default() -> Self {
        Self { at: Live::new([0.0, 0.0]), size: Live::new(DOT_FROM), light: Live::new(0.0), down: false }
    }
}

const DOT_FROM: f32 = 0.6;
/// Where the dot grows to as it fades.
const DOT_TO: f32 = 1.35;
/// Faded by then, it goes back to where the next press starts.
const DOT_GONE: Duration = Duration::from_millis(240);

impl Default for Hands {
    fn default() -> Self {
        Self {
            control: Control::new(MAC),
            marks: Default::default(),
            tick: None,
            hold: HoldKey::default(),
            holding: None,
            let_go: 0.0,
            near: false,
            over_buttons: false,
            moved_at: 0,
            near_waits: None,
            on_buttons: false,
            composing: false,
            pressing: None,
        }
    }
}

// ---- what goes out

/// Tells the control what the window knows now.
pub fn sync(ui: &mut Ui, tx: &mut Tx) {
    let features = Features { typing: ui.has(Feature::Typing), pinch: ui.has(Feature::Pinch) };
    let page = ui.page_mut::<Mirror>();
    let screen = page.layout(page.win).screen;
    let (on, turn) = (page.controls(), page.share.turn.degrees());
    let control = &mut page.hands.control;
    control.set_features(features);
    control.set_screen(page.share.frame.map(|_| Screen { size: Size { width: screen.width, height: screen.height }, turn }));
    if control.is_on() != on {
        control.set_on(on, now());
        if !on {
            release_key(page);
        }
    }
    send(ui, tx);
}

/// Runs what the control wants done. True when the view has something new to show.
fn send(ui: &mut Ui, tx: &mut Tx) -> bool {
    let mut shows = false;
    let mut lost = false;
    let visit = ui.page::<Mirror>().visit;
    loop {
        let effects = ui.page_mut::<Mirror>().hands.control.take_effects();
        if effects.is_empty() {
            break;
        }
        for effect in effects {
            match effect {
                Effect::Touch(part) => ui.act(MIRROR, Action::ControlTouch { phase: part.phase, path: part.path }),
                Effect::Pinch(part) => ui.act(MIRROR, Action::ControlPinch { phase: part.phase, path: part.path }),
                Effect::Ask { id, ask } => {
                    if matches!(ask, Ask::Touch(_)) {
                        ui.page_mut::<Mirror>().hands.pressing = Some(id);
                    }
                    let later = ui.later();
                    let reply = Reply::new(move |answer| later(Box::new(move |ui, tx| answered(ui, tx, visit, id, answer))));
                    ui.act(MIRROR, ask.into_action(reply));
                }
                Effect::Say { text, once } => {
                    if once {
                        acts::say_once(ui, tx, &text);
                    } else {
                        acts::say(ui, tx, &text);
                    }
                    shows = true;
                }
                Effect::Lost => {
                    ui.page_mut::<Mirror>().share.control = false;
                    lost = true;
                }
                Effect::FocusField => {
                    if tx.focused() != Some(SCREEN) {
                        tx.focus(SCREEN, false);
                        shows = true;
                    }
                }
                // What is typed comes as keys and from the input method, never as a field's text.
                Effect::SetField(_) => {}
                Effect::FocusButtons => {
                    ui.page_mut::<Mirror>().hands.on_buttons = true;
                    tx.focus_when_shown(FIRST_BUTTON, true);
                    shows = true;
                }
                Effect::Blur => {
                    let hands = &mut ui.page_mut::<Mirror>().hands;
                    hands.on_buttons = false;
                    hands.control.focus_free();
                    shows = true;
                }
            }
        }
    }
    let hands = &mut ui.page_mut::<Mirror>().hands;
    for (dot, mark) in hands.marks.iter_mut().zip(hands.control.marks()) {
        let at = [mark.x as f32, mark.y as f32];
        if mark.down && !dot.down {
            dot.size.set(1.0);
            dot.light.set(1.0);
        } else if dot.down && !mark.down {
            dot.size.pulse(DOT_TO, DOT_FROM, DOT_GONE);
            dot.light.set(0.0);
        }
        if mark.down && dot.at.get() != at {
            dot.at.snap(at);
        }
        dot.down = mark.down;
    }
    let composing = hands.control.composing().is_some();
    shows |= composing || hands.composing;
    hands.composing = composing;
    session::ask_interactive(ui);
    wait(ui, tx);
    if lost {
        session::sync(ui, tx);
    }
    if shows {
        tx.animated();
    }
    shows || lost
}

/// Something came in: what it does goes out at once, and the view commits only if it has to.
fn feed<T>(ui: &mut Ui, tx: &mut Tx, input: impl FnOnce(&mut Control, f64) -> T) -> T {
    let out = input(&mut ui.page_mut::<Mirror>().hands.control, now());
    if !send(ui, tx) {
        tx.live_only();
    }
    out
}

fn answered(ui: &mut Ui, tx: &mut Tx, visit: u64, id: AskId, answer: Answer<Value>) {
    if ui.page::<Mirror>().visit == visit {
        feed(ui, tx, |control, now| control.answered(id, answer, now));
        // The answer says which picture shows the press: the next ones are looked at for it.
        let page = ui.page_mut::<Mirror>();
        let pressed = page.hands.pressing == Some(id) && page.timing();
        if pressed && let Some(watch) = &page.watch {
            page.hands.pressing = None;
            watch.await_press();
        }
    }
}

/// Moves and typing gather for a frame, the wheel's finger lifts after a while: the control is ticked when due.
/// A tick about to come rides the frames, which costs no commit.
fn wait(ui: &mut Ui, tx: &mut Tx) {
    let hands = &mut ui.page_mut::<Mirror>().hands;
    let due = match (hands.control.due(), hands.hold.due()) {
        (Some(a), Some(b)) => Some(a.min(b)),
        (a, b) => a.or(b),
    };
    let left = due.map(|due| (due, due - now()));
    match (&hands.tick, left) {
        (Some(Tick::Frames), _) | (None, None) => return,
        (Some(Tick::Timer(at, _)), Some((due, left))) if left > SOON && (at - due).abs() < 1.0 => return,
        _ => {}
    }
    if let Some(Tick::Timer(_, timer)) = hands.tick.take() {
        ui.cancel(timer);
    }
    let Some((due, left)) = left else { return };
    let tick = if left <= SOON {
        tx.read_layout(SCREEN, |ui: &mut Ui, _, tx| ticked(ui, tx, now()));
        Tick::Frames
    } else {
        let timer = ui.after(tx, Duration::from_secs_f64(left / 1000.0), move |ui, tx| ticked(ui, tx, now().max(due)));
        Tick::Timer(due, timer)
    };
    ui.page_mut::<Mirror>().hands.tick = Some(tick);
}

fn ticked(ui: &mut Ui, tx: &mut Tx, now: f64) {
    let hands = &mut ui.page_mut::<Mirror>().hands;
    hands.tick = None;
    hands.control.tick(now);
    if hands.hold.tick(now)
        && let Some(key) = hands.holding
    {
        hands.control.nav(key, true, now);
    }
    if !send(ui, tx) {
        tx.live_only();
    }
}

// ---- the pointer over the screen

pub fn dragged(ui: &mut Ui, drag: &mut Drag, tx: &mut Tx) {
    let (id, button) = match tx.button() {
        PointerButton::Primary => (1, Button::Left),
        PointerButton::Middle => (2, Button::Middle),
        PointerButton::Secondary => (3, Button::Right),
        _ => return tx.live_only(),
    };
    let at = spot(drag.x.into(), drag.y.into());
    let (phase, alt, cancelled) = (drag.phase, drag.press_mods.alt, drag.cancelled());
    if phase == Phase::Down {
        moved(ui, tx);
    }
    feed(ui, tx, |control, now| match phase {
        Phase::Down => control.pointer_down(Press { id, button, alt, at }, now),
        Phase::Move => control.pointer_move(id, at, true, now),
        Phase::Up if cancelled => control.pointer_cancel(now),
        Phase::Up => control.pointer_up(id, at, now),
    });
}

pub fn hovered(ui: &mut Ui, at: PointerEvent, tx: &mut Tx) {
    if at.pressing {
        return tx.live_only();
    }
    feed(ui, tx, |control, now| control.pointer_move(HOVER, spot(at.x.into(), at.y.into()), false, now));
}

pub fn left(ui: &mut Ui, on: bool, tx: &mut Tx) {
    if on {
        return tx.live_only();
    }
    feed(ui, tx, |control, _| control.leave());
}

pub fn wheeled(ui: &mut Ui, wheel: WheelEvent, tx: &mut Tx) -> bool {
    if !ui.page::<Mirror>().controls() {
        return false;
    }
    let at = spot(wheel.x.into(), wheel.y.into());
    let ctrl = wheel.mods.ctrl;
    // Shift has turned the wheel sideways already.
    let wheel = Wheel { dx: -f64::from(wheel.dx), dy: -f64::from(wheel.dy), unit: WheelUnit::Pixel, ctrl, shift: false, at };
    feed(ui, tx, |control, now| control.wheel(wheel, now));
    true
}

pub fn pinched(ui: &mut Ui, pinch: MagnifyEvent, tx: &mut Tx) -> bool {
    if !ui.page::<Mirror>().controls() {
        return false;
    }
    let at = spot(pinch.x.into(), pinch.y.into());
    feed(ui, tx, |control, now| control.magnify(pinch.delta.into(), at, now));
    true
}

// ---- the frame's buttons

pub fn nav(ui: &mut Ui, tx: &mut Tx, key: ControlNav, held: bool) {
    feed(ui, tx, |control, now| control.nav(key, held, now));
}

/// A side key goes in: it presses at once, and volume repeats while it is held.
pub fn key_down(ui: &mut Ui, tx: &mut Tx, key: ControlNav) {
    let hands = &mut ui.page_mut::<Mirror>().hands;
    if hands.holding == Some(key) {
        return;
    }
    hands.holding = Some(key);
    hands.hold.press(key != ControlNav::Lock, now());
    hands.control.nav(key, false, now());
    send(ui, tx);
    tx.animated();
}

pub fn key_up(ui: &mut Ui, tx: &mut Tx) {
    let_go(ui);
    let page = ui.page_mut::<Mirror>();
    if page.hands.holding.is_some() {
        release_key(page);
        send(ui, tx);
        tx.animated();
    }
}

pub fn let_go(ui: &mut Ui) {
    ui.page_mut::<Mirror>().hands.let_go = now();
}

/// A press with no pointer behind it, on a button that follows the pointer itself: from assistive tech.
pub fn pressed_from_afar(ui: &Ui) -> bool {
    now() - ui.page::<Mirror>().hands.let_go > 100.0
}

fn release_key(page: &mut Mirror) {
    page.hands.holding = None;
    page.hands.hold.release();
}

/// The pointer moved or went down anywhere over the window: the frame's buttons show for a while.
pub fn moved(ui: &mut Ui, tx: &mut Tx) {
    let hands = &mut ui.page_mut::<Mirror>().hands;
    hands.moved_at = tx.unix_ms();
    let shows = !std::mem::replace(&mut hands.near, true);
    if hands.near_waits.is_none() {
        rest(ui, tx, NEAR);
    }
    if shows {
        tx.animated();
    } else {
        tx.live_only();
    }
}

fn rest(ui: &mut Ui, tx: &mut Tx, wait: Millis) {
    let timer = ui.after(tx, Duration::from_millis(wait.max(1) as u64), |ui, tx| {
        let hands = &mut ui.page_mut::<Mirror>().hands;
        hands.near_waits = None;
        let left = hands.moved_at + NEAR - tx.unix_ms();
        if left > 0 {
            rest(ui, tx, left);
        } else if !hands.over_buttons {
            hands.near = false;
            tx.animated();
        }
    });
    ui.page_mut::<Mirror>().hands.near_waits = Some(timer);
}

/// The pointer rests on a button of the frame, or left it. They never sit over what is watched for long.
pub fn over_buttons(ui: &mut Ui, on: bool, tx: &mut Tx) {
    ui.page_mut::<Mirror>().hands.over_buttons = on;
    moved(ui, tx);
}

pub fn left_window(ui: &mut Ui, tx: &mut Tx) {
    let hands = &mut ui.page_mut::<Mirror>().hands;
    hands.over_buttons = false;
    hands.near = false;
    let waits = hands.near_waits.take();
    if let Some(timer) = waits {
        ui.cancel(timer);
    }
    tx.animated();
}

/// The keyboard came to a button of the frame, or left it. A click's focus doesn't keep the buttons up.
pub fn button_focused(ui: &mut Ui, on: bool, tx: &mut Tx) {
    let hands = &mut ui.page_mut::<Mirror>().hands;
    let now = on && tx.focus_visible();
    if hands.on_buttons == now {
        return tx.live_only();
    }
    hands.on_buttons = now;
    tx.animated();
}

pub fn window_focused(ui: &mut Ui, on: bool, tx: &mut Tx) {
    tx.animated();
    if on {
        ui.page_mut::<Mirror>().hands.control.focus_free();
    } else {
        // A release the window never sees ends a hold, and a drag of files that ends elsewhere leaves no word.
        release_key(ui.page_mut::<Mirror>());
        files::over(ui, false);
        ui.page_mut::<Mirror>().hands.control.leave();
    }
    send(ui, tx);
}

// ---- the keyboard

/// Every key of the window, before the button that has the focus.
pub fn key(ui: &mut Ui, event: &KeyEvent, tx: &mut Tx) -> bool {
    let repeat = tx.key_repeat();
    if closes_card(ui, event) {
        tx.animated();
        return true;
    }
    let letter = match &event.key {
        Key::Command(letter) => Some(letter.to_string()),
        Key::Text(text) => Some(text.clone()),
        _ => None,
    };
    if let Some(shortcut) = letter.as_deref().and_then(|letter| Shortcut::pressed(letter, acts::held(event.mods), MAC)) {
        if !repeat {
            run(ui, tx, shortcut);
        }
        return true;
    }
    let on_buttons = tx.focused().is_some_and(|key| key != SCREEN);
    let press = KeyPress {
        key: typing_key(&event.key),
        mods: typing_mods(event),
        repeat,
        focus: if on_buttons { Focus::Buttons } else { Focus::Other },
    };
    let out = input_key(ui, tx, &press);
    match out {
        KeyResult::Ignored => false,
        KeyResult::Taken | KeyResult::Field => true,
        KeyResult::Paste => {
            tx.read_clipboard(|ui: &mut Ui, content, tx| {
                let text = content.text().to_owned();
                feed(ui, tx, |control, now| control.paste(&text, now));
            });
            true
        }
    }
}

fn input_key(ui: &mut Ui, tx: &mut Tx, press: &KeyPress) -> KeyResult {
    let out = ui.page_mut::<Mirror>().hands.control.key(press, now());
    let shows = send(ui, tx);
    if out != KeyResult::Ignored && !shows {
        tx.live_only();
    }
    out
}

fn closes_card(ui: &mut Ui, event: &KeyEvent) -> bool {
    let panels = &mut ui.page_mut::<Mirror>().panels;
    if event.key != Key::Escape || !(panels.keys || panels.more) {
        return false;
    }
    if panels.keys {
        panels.keys = false;
    } else {
        panels.more = false;
    }
    true
}

fn run(ui: &mut Ui, tx: &mut Tx, shortcut: Shortcut) {
    match shortcut {
        Shortcut::Save => files::shoot(ui, tx, false),
        Shortcut::Copy => files::shoot(ui, tx, true),
        Shortcut::Record => acts::run(ui, tx, &MirrorDo::Record),
        Shortcut::OnTop => ui.act(MIRROR, Action::MirrorOnTop),
        Shortcut::Rotate if ui.page::<Mirror>().live() => {
            acts::run(ui, tx, &MirrorDo::Rotate);
            session::sync(ui, tx);
            tx.animated();
        }
        Shortcut::Rotate => {}
    }
}

fn typing_key(key: &Key) -> typing::Key {
    use typing::Key as K;
    match key {
        Key::Text(text) => K::Text(text.clone()),
        Key::Command(letter) => K::Text(letter.to_string()),
        Key::Enter => K::Named(InputKey::Enter),
        Key::Backspace => K::Named(InputKey::Backspace),
        Key::Delete => K::Named(InputKey::Delete),
        Key::Tab => K::Named(InputKey::Tab),
        Key::Left => K::Named(InputKey::Left),
        Key::Right => K::Named(InputKey::Right),
        Key::Up => K::Named(InputKey::Up),
        Key::Down => K::Named(InputKey::Down),
        Key::Home => K::Named(InputKey::Home),
        Key::End => K::Named(InputKey::End),
        Key::PageUp => K::Named(InputKey::PageUp),
        Key::PageDown => K::Named(InputKey::PageDown),
        Key::Escape => K::Escape,
        Key::Function(6) => K::F6,
        _ => K::Other,
    }
}

fn typing_mods(event: &KeyEvent) -> typing::Mods {
    let mods = event.mods;
    typing::Mods { ctrl: mods.ctrl, meta: mods.logo, alt: mods.alt, shift: mods.shift }
}

/// What an input method writes. The window's `on_ime`: true when it went to the phone.
pub fn on_ime(ui: &mut Ui, ime: &Ime, tx: &mut Tx) -> bool {
    if !ui.page::<Mirror>().controls() || tx.focused() != Some(SCREEN) {
        return false;
    }
    match ime {
        Ime::Preedit(text, ..) => feed(ui, tx, |control, now| {
            if text.is_empty() {
                control.compose_end("", now);
            } else {
                control.compose_start();
                control.compose_update(text);
            }
        }),
        Ime::Commit(text) => feed(ui, tx, |control, now| {
            control.compose_end("", now);
            control.typed(text, 0, now);
        }),
        Ime::Select(_) | Ime::Enabled | Ime::Disabled => tx.live_only(),
    }
    true
}
