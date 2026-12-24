use calm_types::action::{Action, Reply};
use calm_types::bridge::Refused;
use calm_types::protocol::{InputKey, InputOp};
use calm_types::requests::{ControlGesture, ControlInput, ControlKeyPress, ControlNavPress, ControlText, ControlTouchDown};
use serde_json::json;

use super::*;
use crate::delay::DelayStats;
use crate::interactive::INTERACTIVE_IDLE_MS;
use crate::typing::Mods;
use crate::wheel::WHEEL_IDLE_MS;

const MID: Spot = spot(100.0, 200.0);

/// A window over a 200 x 400 screen, off a Mac, with control on.
struct Rig {
    c: Control,
    now: f64,
}

impl Rig {
    fn new(touch: bool, typing: bool, pinch: bool) -> Self {
        let mut c = Control::new(false);
        c.set_features(Features { typing, pinch });
        c.set_screen(Some(Screen { size: Size { width: 200.0, height: 400.0 }, turn: 0 }));
        c.set_frame(16.0);
        c.begin(touch);
        c.set_on(true, 0.0);
        assert_eq!(c.take_effects(), [Effect::SetField(String::new()), Effect::FocusField]);
        Self { c, now: 1000.0 }
    }
    fn press(&mut self, button: Button, alt: bool, at: Spot) {
        self.c.pointer_down(Press { id: 1, button, alt, at }, self.now);
    }
    fn down(&mut self, at: Spot) {
        self.press(Button::Left, false, at);
    }
    fn drag(&mut self, at: Spot, ms: f64) {
        self.now += ms;
        self.c.pointer_move(1, at, true, self.now);
    }
    fn up(&mut self, at: Spot, ms: f64) {
        self.now += ms;
        self.c.pointer_up(1, at, self.now);
    }
    fn key(&mut self, key: Key, mods: Mods, focus: Focus) -> KeyResult {
        self.c.key(&KeyPress { key, mods, repeat: false, focus }, self.now)
    }
    fn wheel(&mut self, dy: f64, ctrl: bool) {
        self.c.wheel(Wheel { dy, ctrl, at: MID, ..Wheel::default() }, self.now);
    }
    fn out(&mut self) -> Vec<Effect> {
        self.c.take_effects()
    }
    /// The requests sent since last time, with nothing else among them.
    fn asks(&mut self) -> Vec<(AskId, Ask)> {
        let asks = self.out().into_iter();
        asks.map(|e| if let Effect::Ask { id, ask } = e { (id, ask) } else { panic!("{e:?}") }).collect()
    }
    fn ask(&mut self) -> (AskId, Ask) {
        let mut asks = self.asks();
        assert_eq!(asks.len(), 1, "{asks:?}");
        asks.remove(0)
    }
    fn ok(&mut self, id: AskId) {
        self.c.answered(id, Ok(json!({})), self.now);
    }
    fn refuse(&mut self, id: AskId, code: &str) {
        self.c.answered(id, Err(Refused { code: code.into(), msg: "No.".into() }), self.now);
    }
}

fn input(ops: Vec<InputOp>) -> Ask {
    Ask::Input(ControlInput { ops })
}
fn text(text: &str) -> InputOp {
    InputOp::Text { text: text.into(), replace: None }
}
fn nav(action: ControlNav) -> Ask {
    Ask::Nav(ControlNavPress { action })
}
fn letter(c: &str) -> Key {
    Key::Text(c.into())
}
fn touch(phase: TouchPhase, path: &[f64]) -> Effect {
    Effect::Touch(Part { phase, path: path.to_vec() })
}
fn touch_down(path: &[f64], time: Option<bool>) -> Ask {
    Ask::Touch(ControlTouchDown { phase: TouchPhase::Down, path: path.to_vec(), time })
}
fn once(text: &str) -> Effect {
    Effect::Say { text: text.into(), once: true }
}

#[test]
fn a_tap_and_a_drag_go_as_they_happen_with_a_dot_at_once() {
    let mut r = Rig::new(true, true, true);
    r.down(MID);
    assert_eq!(r.ask().1, touch_down(&[0.5, 0.5, 0.0], None));
    assert_eq!(r.c.marks()[0], Mark { x: 100.0, y: 200.0, down: true });
    // The first move goes with the event itself, and the next waits for its frame.
    r.drag(spot(100.0, 240.0), 5.0);
    assert_eq!(r.out(), [touch(TouchPhase::Move, &[0.5, 0.6, 5.0])]);
    r.drag(spot(100.0, 260.0), 1.0);
    r.drag(spot(100.0, 280.0), 1.0);
    assert_eq!(r.out(), []);
    let due = r.c.due().unwrap();
    assert_eq!(due, 1021.0);
    r.c.tick(due);
    assert_eq!(r.out(), [touch(TouchPhase::Move, &[0.5, 0.65, 6.0, 0.5, 0.7, 7.0])]);
    // Released past the edge, it stays on the screen; another pointer's release is not this one's.
    r.c.pointer_up(2, MID, r.now);
    r.up(spot(100.0, 900.0), 20.0);
    assert_eq!(r.out(), [touch(TouchPhase::Up, &[0.5, 1.0, 27.0])]);
    assert!(!r.c.marks()[0].down);
}

#[test]
fn a_tap_never_overtakes_the_text_before_it() {
    let mut r = Rig::new(true, true, true);
    assert_eq!(r.key(letter("h"), Mods::default(), Focus::Other), KeyResult::Taken);
    let out = r.out();
    let [Effect::Ask { id, ask }, Effect::FocusField] = &out[..] else { panic!("{out:?}") };
    assert_eq!(*ask, input(vec![text("h")]));
    // Typed while the first is on its way, then a tap: the text goes first, in one message.
    r.c.typed("i", 0, 1001.0);
    r.c.typed("!", 0, 1002.0);
    r.down(MID);
    r.up(MID, 40.0);
    assert_eq!(r.out(), []);
    r.ok(*id);
    let (id, ask) = r.ask();
    assert_eq!(ask, input(vec![text("i!")]));
    r.ok(id);
    let out = r.out();
    assert!(matches!(&out[..], [Effect::Ask { ask: Ask::Touch(_), .. }, Effect::Touch(up)] if up.phase == TouchPhase::Up), "{out:?}");
    // A press does not wait for the answer to the one before it.
    r.down(MID);
    assert!(matches!(r.ask().1, Ask::Touch(_)));
}

#[test]
fn an_older_phone_gets_the_whole_touch_on_release() {
    let mut r = Rig::new(false, true, true);
    r.down(MID);
    r.drag(spot(100.0, 220.0), 4.0);
    r.drag(spot(100.0, 240.0), 10.0);
    r.drag(spot(100.0, 260.0), 2.0);
    assert_eq!(r.out(), []);
    r.up(spot(100.0, 280.0), 4.0);
    let path = vec![0.5, 0.5, 0.0, 0.5, 0.6, 14.0, 0.5, 0.7, 20.0];
    assert_eq!(r.ask().1, Ask::Gesture(ControlGesture { path, wait: None }));
}

#[test]
fn a_phone_that_turns_out_not_to_hold_a_finger_gets_whole_touches_again() {
    let mut r = Rig::new(true, true, true);
    r.down(MID);
    let (id, _) = r.ask();
    r.up(MID, 10.0);
    r.out();
    r.refuse(id, "unsupported");
    assert_eq!(r.out(), [once("No.")]);
    r.down(MID);
    assert_eq!(r.out(), []);
}

#[test]
fn a_phone_that_takes_control_back_lifts_everything() {
    let mut r = Rig::new(true, true, true);
    r.key(Key::Named(InputKey::Enter), Mods::default(), Focus::Field);
    let (id, _) = r.ask();
    r.c.typed("never", 0, 1001.0);
    r.down(MID);
    r.refuse(id, "denied");
    assert_eq!(r.out(), [Effect::Lost, Effect::Say { text: CONTROL_LOST.into(), once: false }]);
    assert!(!r.c.is_on() && !r.c.interacting());
    assert_eq!(r.c.due(), None);
    r.down(MID);
    r.wheel(100.0, false);
    assert_eq!(r.key(letter("a"), Mods::default(), Focus::Other), KeyResult::Ignored);
    assert_eq!(r.out(), []);
}

#[test]
fn the_wheel_drags_a_finger_and_a_press_takes_its_place() {
    let mut r = Rig::new(true, true, true);
    r.wheel(40.0, false);
    let out = r.out();
    assert!(matches!(&out[..], [Effect::Ask { ask: Ask::Touch(_), .. }, Effect::Touch(_)]), "{out:?}");
    assert_eq!(out[1], touch(TouchPhase::Move, &[0.5, 0.4, 16.0]));
    r.down(MID);
    let out = r.out();
    assert!(matches!(&out[..], [Effect::Touch(cancel), Effect::Ask { .. }] if cancel.phase == TouchPhase::Cancel), "{out:?}");
    // No scroll across a finger that is down.
    r.wheel(40.0, false);
    assert_eq!(r.out(), []);
    r.up(MID, 10.0);
    r.out();
    r.wheel(40.0, false);
    r.out();
    r.c.tick(r.now + WHEEL_IDLE_MS);
    assert_eq!(r.out(), [touch(TouchPhase::Up, &[])]);
}

#[test]
fn an_older_phone_gets_swipes_one_at_a_time_and_a_tap_does_not_wait_for_them() {
    let mut r = Rig::new(false, true, true);
    r.wheel(100.0, false);
    r.c.tick(r.c.due().unwrap());
    let (id, ask) = r.ask();
    assert!(matches!(ask, Ask::Gesture(ControlGesture { wait: Some(true), .. })));
    r.now += 60.0;
    r.wheel(100.0, false);
    r.c.tick(r.now + 100.0);
    assert_eq!(r.out(), []);
    // The phone lists touch from here on: its press cuts the swipe short.
    r.c.can_touch = true;
    r.down(MID);
    assert!(matches!(r.ask().1, Ask::Touch(_)));
    r.up(MID, 5.0);
    r.out();
    // The press let go of what had gathered.
    r.ok(id);
    assert_eq!(r.out(), []);
}

#[test]
fn a_trackpad_pinch_and_alt_drag_pinch_the_phones_that_can() {
    let mut r = Rig::new(true, true, true);
    r.wheel(40.0, false);
    r.out();
    r.c.magnify(0.05, MID, r.now);
    let out = r.out();
    // The wheel's finger lifts first.
    assert!(
        matches!(&out[..], [Effect::Touch(up), Effect::Ask { ask: Ask::Pinch(_), .. }, Effect::Pinch(_)] if up.phase == TouchPhase::Cancel),
        "{out:?}"
    );
    assert!(r.c.marks()[1].down && r.c.marks()[2].down);
    // A press ends it.
    r.press(Button::Left, true, spot(150.0, 300.0));
    let out = r.out();
    let [Effect::Pinch(up), Effect::Ask { id, ask: Ask::Pinch(down) }] = &out[..] else { panic!("{out:?}") };
    assert_eq!((up.phase, &down.path[..]), (TouchPhase::Up, &[0.75, 0.75, 0.25, 0.25, 0.0][..]));
    r.drag(spot(200.0, 400.0), 10.0);
    r.up(spot(200.0, 400.0), 10.0);
    let part = |phase, path: &[f64]| Effect::Pinch(Part { phase, path: path.to_vec() });
    assert_eq!(r.out(), [part(TouchPhase::Move, &[1.0, 1.0, 0.0, 0.0, 10.0]), part(TouchPhase::Up, &[])]);
    // Refused after all: said, and not tried again.
    r.refuse(*id, "unsupported");
    r.wheel(-10.0, true);
    assert_eq!(r.out(), [once("No."), once(PINCH_OLD_PHONE)]);

    let mut r = Rig::new(true, true, false);
    r.press(Button::Left, true, MID);
    r.drag(spot(150.0, 300.0), 10.0);
    r.up(MID, 10.0);
    assert_eq!(r.out(), [once(PINCH_OLD_PHONE)]);
}

#[test]
fn side_buttons_escape_and_held_keys_press_the_phones_own() {
    let mut r = Rig::new(true, true, true);
    r.press(Button::Right, false, MID);
    let (id, ask) = r.ask();
    assert_eq!(ask, nav(ControlNav::Back));
    // A held volume key waits for the phone instead of piling up.
    r.c.nav(ControlNav::VolumeUp, true, r.now);
    r.press(Button::Middle, false, MID);
    r.ok(id);
    let (id, ask) = r.ask();
    assert_eq!(ask, nav(ControlNav::Home));
    r.ok(id);
    r.c.nav(ControlNav::VolumeUp, true, r.now);
    let (id, _) = r.ask();
    r.ok(id);
    assert_eq!(r.key(Key::Escape, Mods::default(), Focus::Field), KeyResult::Taken);
    let (id, ask) = r.ask();
    assert_eq!(ask, nav(ControlNav::Back));
    r.ok(id);
    r.c.nav(ControlNav::Lock, false, r.now);
    let (id, _) = r.ask();
    r.ok(id);
    assert_eq!(r.out(), [Effect::Say { text: PHONE_LOCKED.into(), once: false }]);
}

#[test]
fn keys_go_to_the_field_the_frame_or_the_phone() {
    let ctrl = Mods { ctrl: true, ..Mods::default() };
    let none = Mods::default();
    let mut r = Rig::new(true, true, true);
    assert_eq!(r.key(letter("a"), none, Focus::Field), KeyResult::Field);
    assert_eq!(r.key(letter("a"), none, Focus::Buttons), KeyResult::Ignored);
    assert_eq!(r.key(letter("v"), ctrl, Focus::Field), KeyResult::Paste);
    assert_eq!(r.key(letter("s"), ctrl, Focus::Field), KeyResult::Ignored);
    assert_eq!(r.out(), []);
    assert_eq!(r.key(Key::Escape, none, Focus::Buttons), KeyResult::Taken);
    assert_eq!(r.key(Key::F6, none, Focus::Field), KeyResult::Taken);
    assert_eq!(r.out(), [Effect::Blur, Effect::FocusButtons]);
    // A shortcut done once is not repeated, a moving key is.
    for (key, mods, asks) in [(letter("c"), ctrl, 0), (Key::Named(InputKey::Left), none, 1)] {
        let press = KeyPress { key, mods, repeat: true, focus: Focus::Field };
        assert_eq!(r.c.key(&press, r.now), KeyResult::Taken);
        assert_eq!(r.asks().len(), asks);
    }
}

#[test]
fn the_field_sends_what_is_new_and_starts_again_when_the_phones_cursor_moves() {
    let mut r = Rig::new(true, true, true);
    r.c.field_input("e", r.now);
    let (id, _) = r.ask();
    r.ok(id);
    r.now += 20.0;
    r.c.field_input("é", r.now);
    let (id, ask) = r.ask();
    assert_eq!(ask, input(vec![InputOp::Text { text: "é".into(), replace: Some(1) }]));
    r.ok(id);
    r.now += 20.0;
    r.key(Key::Named(InputKey::Enter), Mods::default(), Focus::Field);
    let out = r.out();
    let [Effect::SetField(value), Effect::Ask { id, .. }] = &out[..] else { panic!("{out:?}") };
    assert_eq!(value, "");
    r.ok(*id);

    // Composed text goes once, when it is done; keys meanwhile are the input method's.
    r.now += 20.0;
    r.c.compose_start();
    r.c.compose_update("नम");
    r.c.field_input("नम", r.now);
    assert_eq!(r.c.composing(), Some("नम"));
    assert_eq!(r.key(Key::Named(InputKey::Enter), Mods::default(), Focus::Field), KeyResult::Field);
    assert_eq!(r.out(), []);
    r.c.compose_end("नमस्ते", r.now);
    assert_eq!(r.c.composing(), None);
    let (id, ask) = r.ask();
    assert_eq!(ask, input(vec![text("नमस्ते")]));
    r.ok(id);
    r.now += 20.0;
    r.c.paste("pasted", r.now);
    let out = r.out();
    assert!(matches!(&out[..], [Effect::SetField(_), Effect::Ask { ask, .. }] if *ask == input(vec![text("pasted")])), "{out:?}");
}

#[test]
fn a_phone_without_typing_gets_older_requests_one_by_one() {
    let mut r = Rig::new(true, false, true);
    r.c.typed("ab", 0, r.now);
    let (id, ask) = r.ask();
    assert_eq!(ask, Ask::Text(ControlText { text: "ab".into() }));
    r.now += 20.0;
    r.key(Key::Named(InputKey::Enter), Mods::default(), Focus::Field);
    r.key(Key::Named(InputKey::Enter), Mods::default(), Focus::Field);
    r.press(Button::Right, false, MID);
    r.ok(id);
    let (id, ask) = r.ask();
    assert_eq!(ask, Ask::Key(ControlKeyPress { key: InputKey::Enter }));
    // One refused: the rest of that message is dropped, and what comes after it still goes.
    r.refuse(id, "failed");
    let out = r.out();
    assert!(matches!(&out[..], [Effect::Say { .. }, Effect::Ask { ask, .. }] if *ask == nav(ControlNav::Back)), "{out:?}");
}

#[test]
fn a_press_is_timed_while_the_delay_shows() {
    let mut r = Rig::new(true, true, true);
    r.c.meter = Some(DelayMeter::default());
    r.down(MID);
    let (id, ask) = r.ask();
    assert_eq!(ask, touch_down(&[0.5, 0.5, 0.0], Some(true)));
    r.c.answered(id, Ok(json!({ "ptsUs": 5_000 })), 1012.0);
    let meter = r.c.meter.as_mut().unwrap();
    meter.arrived(6_000, 1030.0);
    meter.drawn(6_000, 1036.0);
    let stats = DelayStats { total: Some(36.0), link: Some(12.0), phone: Some(18.0), desktop: Some(6.0), clicks: 1, links: 1 };
    assert_eq!(meter.stats(), stats);
}

#[test]
fn working_the_phone_shows_until_it_rests_or_the_pointer_leaves() {
    let mut r = Rig::new(true, true, true);
    r.c.pointer_move(1, MID, false, 1000.0);
    assert!(!r.c.interacting());
    r.wheel(1.0, false);
    assert!(r.c.interacting());
    let mut now = 1000.0;
    while let Some(due) = r.c.due() {
        assert!(due > now, "a tick settles what was due");
        now = due;
        r.c.tick(now);
    }
    assert_eq!((now, r.c.interacting()), (1000.0 + INTERACTIVE_IDLE_MS, false));
    r.wheel(1.0, false);
    r.c.leave();
    assert!(!r.c.interacting());
}

#[test]
fn a_new_share_does_not_wait_for_answers_the_last_one_never_gave() {
    let mut r = Rig::new(true, true, true);
    r.c.typed("lost", 0, r.now);
    let (old, _) = r.ask();
    r.c.set_on(false, r.now);
    r.c.begin(true);
    r.c.set_on(true, r.now);
    r.out();
    r.now += 100.0;
    r.c.typed("new", 0, r.now);
    assert_eq!(r.ask().1, input(vec![text("new")]));
    r.ok(old);
    assert_eq!(r.out(), []);
}

#[test]
fn asks_carry_the_phones_own_names() {
    let action = nav(ControlNav::VolumeUp).into_action(Reply::none());
    let Action::Request { t, params, .. } = action else { panic!("{action:?}") };
    assert_eq!((t, params), ("control.nav", json!({ "action": "volume_up" })));
}
