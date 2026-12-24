//! The requests in order: what waits for what, and what each answer changes.

use calm_types::action::Answer;
use calm_types::bridge::Refused;
use calm_types::protocol::{ControlNav, TouchPhase};
use calm_types::requests::{
    ControlGesture, ControlInput, ControlKeyPress, ControlNavPress, ControlPinchDown, ControlText, ControlTouchDown,
};
use serde_json::Value;

use super::{Ask, AskId, CONTROL_LOST, Control, Effect, PHONE_LOCKED};
use crate::delay::PressId;
use crate::touch::{Part, Pushed, TurnId};
use crate::typing::{LegacyStep, legacy_steps};

/// A request waiting for the ones before it to be answered.
#[derive(Debug)]
pub(super) enum Step {
    /// A press, and what followed it.
    Touches(TurnId),
    /// What was typed: it is taken as its turn comes, so what is typed meanwhile goes along.
    Typed,
    Legacy(LegacyStep),
    /// The touch of an older phone, whole.
    Gesture(Vec<f64>),
    Swipe(Vec<f64>),
    Nav(ControlNav),
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub(super) enum Sort {
    Plain,
    Legacy,
    Swipe,
    Nav(ControlNav),
}

/// A press sent ahead of the line, whose answer nothing waits for.
#[derive(Clone, Copy, Debug)]
pub(super) enum Down {
    Touch(Option<PressId>),
    Pinch,
}

#[derive(Debug)]
pub(super) enum Sent {
    Touch(Part, Option<PressId>),
    Pinch(Part),
}

impl Control {
    /// The answer to an [`Effect::Ask`], which also lets the next request go.
    pub fn answered(&mut self, id: AskId, answer: Answer<Value>, now: f64) {
        if let Some(at) = self.downs.iter().position(|(down, _)| *down == id) {
            let (_, down) = self.downs.remove(at);
            return self.down_answered(down, answer, now);
        }
        let Some((_, sort)) = self.flight.take_if(|(flight, _)| *flight == id) else { return };
        match &answer {
            Ok(_) if sort == Sort::Nav(ControlNav::Lock) => self.say(PHONE_LOCKED, false),
            Ok(_) => {}
            Err(_) if sort == Sort::Legacy => {
                // The rest of that message goes nowhere either.
                while self.steps.pop_front_if(|s| matches!(s, Step::Legacy(_))).is_some() {}
            }
            Err(_) => {}
        }
        if let Err(refused) = answer {
            self.refused(refused, now);
        }
        if sort == Sort::Swipe {
            let next = self.swipes.done(now, self.size());
            self.swipe(next, now);
        }
        self.pump(now);
    }

    fn down_answered(&mut self, down: Down, answer: Answer<Value>, now: f64) {
        if let (Down::Touch(Some(press)), Some(meter)) = (down, self.meter.as_mut()) {
            match &answer {
                Ok(reply) => meter.answered(press, now, reply.get("ptsUs").and_then(Value::as_i64)),
                Err(_) => meter.failed(press),
            }
        }
        let Err(refused) = answer else { return };
        if refused.code == "unsupported" {
            match down {
                // A phone that turns out not to hold a finger gets whole touches again.
                Down::Touch(_) => self.can_touch = false,
                Down::Pinch => self.pinch_refused = true,
            }
        }
        self.refused(refused, now);
    }

    fn refused(&mut self, refused: Refused, now: f64) {
        if refused.code != "denied" {
            return self.say(refused.msg, true);
        }
        if self.on {
            self.set_on(false, now);
            self.effects.push(Effect::Lost);
            self.say(CONTROL_LOST, false);
        }
    }

    pub(super) fn part(&mut self, phase: TouchPhase, part: Sent, now: f64) {
        // Input a press must not overtake: all but a wheel swipe, which it may cut short.
        let busy = self.flight.is_some_and(|(_, sort)| sort != Sort::Swipe) || self.steps.iter().any(|s| !matches!(s, Step::Swipe(_)));
        match self.order.push(phase, part, busy) {
            Pushed::Go(part) => self.send_part(part, now),
            Pushed::Wait(turn) => self.queue(Step::Touches(turn), now),
            Pushed::Held => {}
        }
    }

    fn send_part(&mut self, part: Sent, now: f64) {
        match part {
            Sent::Touch(Part { phase: phase @ TouchPhase::Down, path }, press) => {
                let press = press.zip(self.meter.as_mut()).map(|(press, meter)| {
                    meter.sent(press, now);
                    press
                });
                let id = self.ask(Ask::Touch(ControlTouchDown { phase, path, time: press.map(|_| true) }));
                self.downs.push((id, Down::Touch(press)));
            }
            Sent::Pinch(Part { phase: phase @ TouchPhase::Down, path }) => {
                let id = self.ask(Ask::Pinch(ControlPinchDown { phase, path }));
                self.downs.push((id, Down::Pinch));
            }
            Sent::Touch(part, _) => self.effects.push(Effect::Touch(part)),
            Sent::Pinch(part) => self.effects.push(Effect::Pinch(part)),
        }
    }

    fn ask(&mut self, ask: Ask) -> AskId {
        self.asked += 1;
        let id = AskId(self.asked);
        self.effects.push(Effect::Ask { id, ask });
        id
    }

    pub(super) fn queue(&mut self, step: Step, now: f64) {
        self.steps.push_back(step);
        self.pump(now);
    }

    /// Sends the next request once the one before it is answered.
    fn pump(&mut self, now: f64) {
        while self.flight.is_none() {
            let Some(step) = self.steps.pop_front() else { return };
            let (ask, sort) = match step {
                Step::Touches(turn) => {
                    for part in self.order.release(turn) {
                        self.send_part(part, now);
                    }
                    continue;
                }
                Step::Typed => {
                    let ops = self.batch.take(now);
                    if !self.features.typing {
                        for step in legacy_steps(&ops).into_iter().rev() {
                            self.steps.push_front(Step::Legacy(step));
                        }
                        continue;
                    }
                    if ops.is_empty() {
                        continue;
                    }
                    (Ask::Input(ControlInput { ops }), Sort::Plain)
                }
                Step::Legacy(LegacyStep::Text(text)) => (Ask::Text(ControlText { text }), Sort::Legacy),
                Step::Legacy(LegacyStep::Key(key)) => (Ask::Key(ControlKeyPress { key }), Sort::Legacy),
                Step::Gesture(path) => (Ask::Gesture(ControlGesture { path, wait: None }), Sort::Plain),
                Step::Swipe(path) => (Ask::Gesture(ControlGesture { path, wait: Some(true) }), Sort::Swipe),
                Step::Nav(action) => (Ask::Nav(ControlNavPress { action }), Sort::Nav(action)),
            };
            let id = self.ask(ask);
            self.flight = Some((id, sort));
        }
    }
}
