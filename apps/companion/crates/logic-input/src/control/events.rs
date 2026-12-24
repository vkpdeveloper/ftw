//! What the window tells [`super::Control`], and what it is told to do.

use calm_types::action::{Action, Answer, Reply};
use calm_types::requests::{
    ControlGesture, ControlInput, ControlKeyPress, ControlNavPress, ControlPinchDown, ControlText, ControlTouchDown, Request,
};
use serde_json::Value;

use crate::geometry::Spot;
use crate::touch::Part;
use crate::typing::{Key, Mods};
use crate::wheel::WheelUnit;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Button {
    Left,
    Middle,
    Right,
}

/// The pointer went down on the phone's screen; the window captures it until it comes up.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Press {
    /// Tells this pointer's moves and release apart from another's.
    pub id: u64,
    pub button: Button,
    pub alt: bool,
    /// Px of the screen as shown, from its top left. May lie outside it once captured.
    pub at: Spot,
}

/// The wheel moved over the phone's screen. Positive `dx` and `dy` scroll right and down, which is
/// the opposite of Rune's `WheelEvent`.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Wheel {
    pub dx: f64,
    pub dy: f64,
    pub unit: WheelUnit,
    pub ctrl: bool,
    pub shift: bool,
    pub at: Spot,
}

/// What has the keyboard's focus in the window.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Focus {
    /// The hidden field the input method types into.
    Field,
    /// A button of the phone's frame.
    Buttons,
    Other,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct KeyPress {
    pub key: Key,
    pub mods: Mods,
    /// The computer repeats a held key.
    pub repeat: bool,
    pub focus: Focus,
}

// ---- out --------------------------------------------------------------------------

/// What the window does with a key it asked about.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum KeyResult {
    /// Not the phone's: the window's own shortcuts and focus keys may have it.
    Ignored,
    /// Dealt with; nothing else gets it.
    Taken,
    /// Read the computer's clipboard and call [`super::Control::paste`].
    Paste,
    /// The hidden field or the input method takes it; what it makes comes back through
    /// [`super::Control::field_input`], [`super::Control::typed`] or the composition calls.
    Field,
}

/// Names one [`Effect::Ask`] in its answer.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct AskId(pub(super) u64);

/// A request to the phone.
#[derive(Clone, Debug, PartialEq)]
pub enum Ask {
    Touch(ControlTouchDown),
    Pinch(ControlPinchDown),
    Gesture(ControlGesture),
    Input(ControlInput),
    Text(ControlText),
    Key(ControlKeyPress),
    Nav(ControlNavPress),
}

impl Ask {
    /// The request as the host takes it. `reply` hands its answer to [`super::Control::answered`].
    pub fn into_action(self, reply: Reply<Answer<Value>>) -> Action {
        fn request<R: Request>(params: R, reply: Reply<Answer<Value>>) -> Action {
            // These are plain numbers, words and lists, which always have a JSON form.
            Action::Request { t: R::T, params: serde_json::to_value(params).unwrap_or_default(), tag: None, reply }
        }
        match self {
            Ask::Touch(r) => request(r, reply),
            Ask::Pinch(r) => request(r, reply),
            Ask::Gesture(r) => request(r, reply),
            Ask::Input(r) => request(r, reply),
            Ask::Text(r) => request(r, reply),
            Ask::Key(r) => request(r, reply),
            Ask::Nav(r) => request(r, reply),
        }
    }
}

/// Something the window does, in the order given.
#[derive(Clone, Debug, PartialEq)]
pub enum Effect {
    /// Send it, and hand the answer to [`super::Control::answered`].
    Ask { id: AskId, ask: Ask },
    /// `Action::ControlTouch`: no answer comes.
    Touch(Part),
    /// `Action::ControlPinch`: no answer comes.
    Pinch(Part),
    /// Show a short note; one with `once` only the first time it comes up in this window.
    Say { text: String, once: bool },
    /// The phone took control back: control is off now.
    Lost,
    /// Give the hidden field the keyboard.
    FocusField,
    /// Set the hidden field's text, with the cursor at its end.
    SetField(String),
    /// Give the first button of the phone's frame the keyboard.
    FocusButtons,
    /// Take the keyboard from the frame's button; then call [`super::Control::focus_free`].
    Blur,
}
