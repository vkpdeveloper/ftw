//! The computer's pointer, wheel and keyboard on the phone's screen, sent to the phone in order.
//!
//! On newer phones a touch goes as it happens: the finger goes down with the button, follows the
//! pointer and lifts with it. Older phones get the touch when the button comes up, with its timing,
//! so a long press or a press-and-drag replays as one. A dot shows the press at once. Right click is
//! back, middle click home. A trackpad pinch, or Alt (Option) and drag, pinches on phones that take
//! it. While a frame button has the keyboard, keys stay with it; F6 moves there, Escape back.

mod events;
mod requests;
#[cfg(test)]
mod tests;

use std::collections::VecDeque;

use calm_types::protocol::{ControlNav, TouchPhase};

pub use events::{Ask, AskId, Button, Effect, Focus, KeyPress, KeyResult, Press, Wheel};
use requests::{Down, Sent, Sort, Step};

use crate::delay::{DelayMeter, PressId};
use crate::geometry::{Screen, Size, Spot, frame_point, screen_point, spot};
use crate::interactive::InteractiveWatch;
use crate::mark::Mark;
use crate::pinch::{PINCH_OLD_PHONE, PinchControl, magnify_pixels, pinch_scale};
use crate::soonest;
use crate::touch::{Part, TouchOrder, TouchPoint, TouchStream, flat_path};
use crate::typing::{FieldText, InputBatch, Key, TypingAction, repeats, typing_key};
use crate::wheel::{Finger, WheelBatch, WheelDrag, WheelGather, WheelUnit, wheel_pixels, wheel_swipe};

/// Said when the phone takes control back.
pub const CONTROL_LOST: &str = "The phone stopped control. The screen is view only now.";
/// Said once the phone took the lock button.
pub const PHONE_LOCKED: &str = "Phone locked. Unlock it on the phone to control it again.";
/// Points of a touch kept for older phones are at least this far apart, in ms.
const POINT_GAP_MS: f64 = 8.0;

#[derive(Debug)]
struct Touching {
    id: u64,
    start: f64,
    /// It goes as it happens; otherwise its points are kept for the release.
    live: bool,
    points: Vec<TouchPoint>,
}

/// What the phone's hello lists.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct Features {
    /// `typing`: it takes `control.input`.
    pub typing: bool,
    /// `pinch`: it takes `control.pinch`.
    pub pinch: bool,
}

/// Everything the computer's hands do on the phone's screen while it controls the phone.
///
/// In: call [`Self::begin`] when a share starts, [`Self::set_on`] with "the share is live and control
/// is on", [`Self::set_screen`] whenever the shown screen's size or turn changes, then the pointer,
/// wheel, key, field and composition calls as events come, [`Self::answered`] for each answer, and
/// [`Self::tick`] at [`Self::due`]. All times are `now`, ms on one steady clock.
///
/// Out: after each call, run what [`Self::take_effects`] gives, in order. What can go now is there
/// right after the event: the first move of a drag and the first key are never held for a frame.
/// Redraw from [`Self::marks`] (the dots), [`Self::composing`] (the input method's hint) and
/// [`Self::interacting`] (for [`crate::interactive::InteractiveAsk`]).
///
/// Requests go one after another, so a tap never overtakes the text before it. The parts of a touch
/// or pinch on a phone that takes them live go straight after their press, with no answer awaited; a
/// press waits only while something before it (other than a wheel swipe, which it may cut short) is
/// not answered.
pub struct Control {
    mac: bool,
    on: bool,
    /// The phone holds a finger (`touch: true` in its `screen.start` reply).
    can_touch: bool,
    pinch_refused: bool,
    features: Features,
    screen: Option<Screen>,
    /// Times presses while the delay readout shows.
    pub meter: Option<DelayMeter>,

    touch: Option<Touching>,
    mark: Mark,
    finger: TouchStream,
    wheel_finger: WheelDrag,
    swipes: WheelGather,
    pinch: PinchControl,
    batch: InputBatch,
    field: FieldText,
    composing: Option<String>,
    watch: InteractiveWatch,
    interacting: bool,

    order: TouchOrder<Sent>,
    steps: VecDeque<Step>,
    flight: Option<(AskId, Sort)>,
    downs: Vec<(AskId, Down)>,
    asked: u64,
    effects: Vec<Effect>,
}

impl Control {
    /// `mac`: Command is the shortcut key, and Shift does not turn the wheel sideways.
    pub fn new(mac: bool) -> Self {
        Self {
            mac,
            on: false,
            can_touch: false,
            pinch_refused: false,
            features: Features::default(),
            screen: None,
            meter: None,
            touch: None,
            mark: Mark::default(),
            finger: TouchStream::default(),
            wheel_finger: WheelDrag::default(),
            swipes: WheelGather::default(),
            pinch: PinchControl::default(),
            batch: InputBatch::default(),
            field: FieldText::default(),
            composing: None,
            watch: InteractiveWatch::default(),
            interacting: false,
            order: TouchOrder::default(),
            steps: VecDeque::new(),
            flight: None,
            downs: Vec::new(),
            asked: 0,
            effects: Vec::new(),
        }
    }

    // ---- what the window knows ----

    /// A share started; `touch` is from its reply. Requests of the share before it are forgotten, as
    /// their answers may never come.
    pub fn begin(&mut self, touch: bool) {
        self.can_touch = touch;
        self.pinch_refused = false;
        self.steps.clear();
        self.order = TouchOrder::default();
        self.swipes = WheelGather::default();
        self.flight = None;
        self.downs.clear();
    }

    pub fn set_features(&mut self, features: Features) {
        self.features = features;
    }

    /// The phone's screen as shown now; `None` while the window shows none.
    pub fn set_screen(&mut self, screen: Option<Screen>) {
        self.screen = screen.filter(|s| !s.size.is_empty());
    }

    /// One frame of the display the window is on, in ms ([`crate::FRAME_MS`] until told): moves and
    /// typing go no more often.
    pub fn set_frame(&mut self, ms: f64) {
        self.finger.set_frame(ms);
        self.pinch.stream.set_frame(ms);
        self.batch.set_frame(ms);
    }

    /// The share is live and control is on. Turning off lifts what is down and drops what waits.
    pub fn set_on(&mut self, on: bool, now: f64) {
        if self.on == on {
            return;
        }
        self.on = on;
        self.field = FieldText::default();
        self.composing = None;
        if on {
            self.effects.extend([Effect::SetField(String::new()), Effect::FocusField]);
            return;
        }
        self.lift(now);
        self.mark = Mark::default();
        self.batch.clear();
        self.steps.clear();
        self.order = TouchOrder::default();
        if matches!(self.flight, Some((_, Sort::Swipe))) {
            self.swipes.clear();
        } else {
            self.swipes = WheelGather::default();
        }
        self.watch.leave();
        self.interacting = false;
    }

    // ---- what the window shows ----

    pub fn is_on(&self) -> bool {
        self.on
    }

    pub fn take_effects(&mut self) -> Vec<Effect> {
        std::mem::take(&mut self.effects)
    }

    /// The dots: the press, then a pinch's two fingers.
    pub fn marks(&self) -> [Mark; 3] {
        let [a, b] = self.pinch.marks();
        [self.mark, a, b]
    }

    /// The input method's text still being composed, for the hint near the bottom of the screen.
    pub fn composing(&self) -> Option<&str> {
        self.composing.as_deref()
    }

    /// The person works the phone right now.
    pub fn interacting(&self) -> bool {
        self.interacting
    }

    // ---- the pointer ----

    pub fn pointer_down(&mut self, press: Press, now: f64) {
        if !self.on {
            return;
        }
        self.active(now);
        let timed = self.press_down(press, now);
        if let Some(meter) = self.meter.as_mut().filter(|_| !timed) {
            meter.input(now);
        }
    }

    /// True when the delay meter timed the press.
    fn press_down(&mut self, press: Press, now: f64) -> bool {
        let Some(screen) = self.screen else { return false };
        match press.button {
            Button::Right => self.nav(ControlNav::Back, false, now),
            Button::Middle => self.nav(ControlNav::Home, false, now),
            Button::Left => {}
        }
        if press.button != Button::Left {
            return false;
        }
        self.flush_text(now);
        self.reset_field();
        self.swipes.clear();
        self.cancel_wheel(now);
        // Alt (Option) and drag: the mouse's pinch, around the screen's centre.
        if press.alt {
            if self.can_pinch() {
                self.pinched(now, |pinch, screen, out| pinch.drag_start(press.id, press.at, screen, now, out));
            } else {
                self.say(PINCH_OLD_PHONE, true);
            }
            return false;
        }
        self.pinched(now, |pinch, screen, out| pinch.end(screen, now, out));
        self.mark.press(press.at);
        let at = screen_point(press.at, screen);
        self.touch = Some(Touching { id: press.id, start: now, live: self.can_touch, points: vec![TouchPoint::new(at, 0.0)] });
        if !self.can_touch {
            return false;
        }
        let timed = self.meter.as_mut().map(|m| m.press(now));
        let mut parts = Vec::new();
        self.finger.down(at, now, &mut parts);
        self.touched(parts, timed, now);
        timed.is_some()
    }

    /// The pointer moved: over the screen, or anywhere while captured. `pressed`: a button is held.
    pub fn pointer_move(&mut self, id: u64, at: Spot, pressed: bool, now: f64) {
        if !self.on {
            return;
        }
        if pressed {
            self.active(now);
        } else {
            self.watch.hover();
        }
        if self.pinched(now, |pinch, screen, out| pinch.drag_move(id, at, screen, now, out)) {
            return;
        }
        let Some((touch, screen)) = self.touch.as_mut().filter(|t| t.id == id).zip(self.screen) else { return };
        self.mark.follow(at);
        let point = TouchPoint::new(screen_point(at, screen), now - touch.start);
        if touch.live {
            let mut parts = Vec::new();
            self.finger.moved([point], now, &mut parts);
            self.touched(parts, None, now);
        } else if touch.points.last().is_none_or(|last| point.t - last.t >= POINT_GAP_MS) {
            touch.points.push(point);
        }
    }

    pub fn pointer_up(&mut self, id: u64, at: Spot, now: f64) {
        if !self.on {
            return;
        }
        self.active(now);
        if self.pinched(now, |pinch, screen, out| pinch.drag_end(id, at, screen, now, out)) {
            return;
        }
        let Some(mut touch) = self.touch.take_if(|t| t.id == id) else { return };
        self.mark.lift();
        let point = self.screen.map(|screen| TouchPoint::new(screen_point(at, screen), now - touch.start));
        if touch.live {
            let mut parts = Vec::new();
            self.finger.up(point, now, &mut parts);
            self.touched(parts, None, now);
        } else {
            touch.points.extend(point);
            self.queue(Step::Gesture(flat_path(touch.points)), now);
        }
    }

    /// The window lost the pointer's capture.
    pub fn pointer_cancel(&mut self, now: f64) {
        self.lift(now);
    }

    /// The pointer left the screen, or the window lost the focus.
    pub fn leave(&mut self) {
        self.watch.leave();
        self.interacting = false;
    }

    // ---- the wheel ----

    pub fn wheel(&mut self, wheel: Wheel, now: f64) {
        if !self.scrolled(now) {
            return;
        }
        if wheel.ctrl {
            return self.pinch_step(pinch_scale(wheel.dy, wheel.unit), wheel.at, now);
        }
        // A finger already down takes no swipe across it.
        let Some(screen) = self.screen.filter(|_| self.touch.is_none() && !self.pinch.active()) else { return };
        let at = frame_point(wheel.at, screen.size);
        let (dx, dy) = wheel_pixels(wheel.dx, wheel.dy, wheel.unit, wheel.shift, screen.size, self.mac);
        if self.can_touch {
            // A phone that holds a finger gets one drag that follows the wheel.
            let mut fingers = Vec::new();
            self.wheel_finger.add(spot(dx / screen.size.width, dy / screen.size.height), at, now, &mut fingers);
            return self.wheeled(fingers, now);
        }
        self.cancel_wheel(now);
        self.swipes.add(dx, dy, at, now);
    }

    /// One step of a trackpad pinch: `delta` 0.1 is 10% larger, as in Rune's `MagnifyEvent`. Pass a
    /// pinch that came from ctrl and the wheel to [`Self::wheel`] instead, not both.
    pub fn magnify(&mut self, delta: f64, at: Spot, now: f64) {
        if self.scrolled(now) {
            self.pinch_step(pinch_scale(magnify_pixels(delta), WheelUnit::Pixel), at, now);
        }
    }

    fn scrolled(&mut self, now: f64) -> bool {
        if self.on {
            self.active(now);
            self.meter_input(now);
        }
        self.on
    }

    fn pinch_step(&mut self, scale: f64, at: Spot, now: f64) {
        if self.touch.is_some() || self.screen.is_none() {
            return;
        }
        if !self.can_pinch() {
            return self.say(PINCH_OLD_PHONE, true);
        }
        // The wheel's held finger lifts: the pinch takes its place on the phone.
        self.cancel_wheel(now);
        self.pinched(now, |pinch, screen, out| pinch.wheel_at(scale, at, screen, now, out));
    }

    // ---- the keyboard ----

    pub fn key(&mut self, press: &KeyPress, now: f64) -> KeyResult {
        if !self.on {
            return KeyResult::Ignored;
        }
        self.meter_input(now);
        self.watch.key(now);
        self.interacting = self.watch.on(now);
        // A key the input method takes: what it makes comes through the field once composed.
        if self.field.composing {
            return KeyResult::Field;
        }
        if press.focus == Focus::Buttons {
            if press.key != Key::Escape {
                return KeyResult::Ignored;
            }
            self.effects.push(Effect::Blur);
            return KeyResult::Taken;
        }
        if press.key == Key::F6 {
            self.effects.push(Effect::FocusButtons);
            return KeyResult::Taken;
        }
        let in_field = press.focus == Focus::Field;
        let Some(action) = typing_key(&press.key, press.mods, self.mac) else {
            // The computer's own shortcut may move the field's cursor; the field starts again so it stays in step with the phone.
            if in_field && (press.mods.ctrl || press.mods.meta) && press.key != Key::Modifier {
                self.reset_field();
            }
            return KeyResult::Ignored;
        };
        // A held key repeats on the phone at the computer's own rate; a shortcut done once doesn't.
        if press.repeat && !repeats(&action) {
            return KeyResult::Taken;
        }
        match action {
            TypingAction::Paste => return KeyResult::Paste,
            // The field takes it, so an input method can still change it.
            TypingAction::Text(_) if in_field => return KeyResult::Field,
            TypingAction::Text(text) => {
                self.type_text(&text, 0, now);
                self.effects.push(Effect::FocusField);
            }
            TypingAction::Key(op) => {
                self.reset_field();
                if self.batch.key(op, now) {
                    self.queue(Step::Typed, now);
                }
            }
            TypingAction::Nav(action) => self.nav(action, false, now),
        }
        KeyResult::Taken
    }

    /// Text the keyboard or an input method made, for a window that hands it over as it is committed
    /// rather than as a field's value. `replace`: UTF-16 units before the cursor it takes the place of.
    pub fn typed(&mut self, text: &str, replace: u32, now: f64) {
        if self.on {
            self.type_text(text, replace, now);
        }
    }

    /// The computer's clipboard, as text.
    pub fn paste(&mut self, text: &str, now: f64) {
        if self.on && !text.is_empty() {
            self.reset_field();
            self.type_text(text, 0, now);
        }
    }

    /// The hidden field's text changed, and is `value` now.
    pub fn field_input(&mut self, value: &str, now: f64) {
        if !self.on {
            return;
        }
        if let Some((text, replace)) = self.field.change(value) {
            self.type_text(&text, replace, now);
        }
        self.effects.extend(self.field.keep(value).map(Effect::SetField));
    }

    pub fn compose_start(&mut self) {
        self.field.composing = self.on;
    }

    pub fn compose_update(&mut self, text: &str) {
        self.composing = Some(text.to_owned()).filter(|t| self.on && !t.is_empty());
    }

    /// The composition is done or given up. `value`: the hidden field's text now. A window that gets
    /// the made text itself passes `""` and calls [`Self::typed`] with it.
    pub fn compose_end(&mut self, value: &str, now: f64) {
        self.field.composing = false;
        self.composing = None;
        self.field_input(value, now);
    }

    /// The window has the focus and nothing in it has the keyboard: the field takes it back.
    pub fn focus_free(&mut self) {
        if self.on {
            self.effects.push(Effect::FocusField);
        }
    }

    // ---- the phone's buttons ----

    /// A button of the frame. `held`: a repeat of a held key ([`crate::hold::HoldKey`]), which waits
    /// for the phone instead of piling up steps.
    pub fn nav(&mut self, action: ControlNav, held: bool, now: f64) {
        if !self.on || held && self.nav_busy() {
            return;
        }
        self.flush_text(now);
        self.reset_field();
        self.queue(Step::Nav(action), now);
    }

    fn nav_busy(&self) -> bool {
        matches!(self.flight, Some((_, Sort::Nav(_)))) || self.steps.iter().any(|s| matches!(s, Step::Nav(_)))
    }

    // ---- time ----

    /// When [`Self::tick`] is needed next.
    pub fn due(&self) -> Option<f64> {
        soonest([
            self.finger.due(),
            self.wheel_finger.due(),
            self.swipes.due(),
            self.pinch.due(),
            self.batch.due(),
            self.watch.until().filter(|_| self.interacting),
        ])
    }

    pub fn tick(&mut self, now: f64) {
        self.interacting &= self.watch.on(now);
        if self.batch.tick(now) {
            self.queue(Step::Typed, now);
        }
        let mut fingers = Vec::new();
        self.wheel_finger.tick(now, &mut fingers);
        self.wheeled(fingers, now);
        let mut parts = Vec::new();
        self.finger.tick(now, &mut parts);
        self.touched(parts, None, now);
        self.pinched(now, |pinch, screen, out| pinch.tick(screen, now, out));
        let swipe = self.swipes.tick(now, self.size());
        self.swipe(swipe, now);
    }

    // ---- inside ----

    fn say(&mut self, text: impl Into<String>, once: bool) {
        self.effects.push(Effect::Say { text: text.into(), once });
    }

    fn size(&self) -> Size {
        self.screen.map(|s| s.size).unwrap_or_default()
    }

    fn can_pinch(&self) -> bool {
        self.features.pinch && !self.pinch_refused
    }

    fn active(&mut self, now: f64) {
        self.watch.pointer(now);
        self.interacting = true;
    }

    fn meter_input(&mut self, now: f64) {
        if let Some(meter) = &mut self.meter {
            meter.input(now);
        }
    }

    /// Lifts every finger where it is.
    fn lift(&mut self, now: f64) {
        self.touch = None;
        self.mark.lift();
        self.cancel_wheel(now);
        let mut parts = Vec::new();
        self.finger.cancel(now, &mut parts);
        self.touched(parts, None, now);
        self.pinched(now, |pinch, _, out| pinch.cancel(now, out));
    }

    fn cancel_wheel(&mut self, now: f64) {
        let mut fingers = Vec::new();
        self.wheel_finger.cancel(&mut fingers);
        self.wheeled(fingers, now);
    }

    /// The phone's cursor moved: the field starts again empty. An open composition stays the input
    /// method's until it ends.
    fn reset_field(&mut self) {
        if !self.field.composing && self.field.reset() {
            self.effects.push(Effect::SetField(String::new()));
        }
    }

    fn type_text(&mut self, text: &str, replace: u32, now: f64) {
        if self.batch.text(text, replace, now) {
            self.queue(Step::Typed, now);
        }
    }

    /// What was typed goes ahead of what comes next (a tap, a phone button).
    fn flush_text(&mut self, now: f64) {
        if self.batch.flush() {
            self.queue(Step::Typed, now);
        }
    }

    /// The wheel's finger, on the screen as shown, turned back onto the phone's frame.
    fn wheeled(&mut self, fingers: Vec<Finger>, now: f64) {
        let turn = self.screen.map_or(0, |s| s.turn);
        let mut parts = Vec::new();
        for finger in fingers {
            match finger {
                Finger::Down(p) => self.finger.down(p.unturn(turn).at(), now, &mut parts),
                Finger::Move(p) => self.finger.moved([p.unturn(turn)], now, &mut parts),
                Finger::Up(p) => self.finger.up(p.map(|p| p.unturn(turn)), now, &mut parts),
                Finger::Cancel => self.finger.cancel(now, &mut parts),
            }
        }
        self.touched(parts, None, now);
    }

    fn swipe(&mut self, batch: Option<WheelBatch>, now: f64) {
        if let Some((batch, screen)) = batch.zip(self.screen) {
            // The wheel moves the picture as shown; the swipe is turned back onto the phone's frame after.
            let path = flat_path(wheel_swipe(batch, screen.size).map(|p| p.unturn(screen.turn)));
            self.queue(Step::Swipe(path), now);
        }
    }

    fn pinched<T>(&mut self, now: f64, run: impl FnOnce(&mut PinchControl, Option<Screen>, &mut Vec<Part>) -> T) -> T {
        let mut parts = Vec::new();
        let result = run(&mut self.pinch, self.screen, &mut parts);
        for part in parts {
            self.part(part.phase, Sent::Pinch(part), now);
        }
        result
    }

    fn touched(&mut self, parts: Vec<Part>, timed: Option<PressId>, now: f64) {
        for part in parts {
            let press = timed.filter(|_| part.phase == TouchPhase::Down);
            self.part(part.phase, Sent::Touch(part, press), now);
        }
    }
}
