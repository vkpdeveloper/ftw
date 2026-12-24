//! Touch, pinch and typing on the phone screen, and how late it runs. No I/O, no clock, no timers:
//! times are ms on one steady clock, passed in.
//!
//! [`control::Control`] is the machine a window holds. The rest are its parts, usable alone:
//!
//! | module | what it decides |
//! |---|---|
//! | [`control`] | what each pointer, wheel, key, text and composition event sends the phone, in order |
//! | [`touch`] | one finger as it happens, and touches in order behind earlier input |
//! | [`wheel`] | the wheel as a dragging finger, or as swipes on older phones |
//! | [`pinch`] | two fingers from a trackpad pinch or Alt and drag |
//! | [`typing`] | keys and text gathered into `control.input`, and the hidden field for input methods |
//! | [`mark`] | the dot under a press |
//! | [`hold`] | a held volume key's repeats |
//! | [`interactive`] | whether the person works the phone right now (`screen.set` `interactive`) |
//! | [`delay`] | how long a click takes to show, and the readout's words |
//! | [`lowdelay`] | H.264 parameter sets that let the decoder show each picture at once |
//! | [`sound`] | when each block of the phone's sound plays, and when the output sleeps |
//!
//! Every machine with something to do later has `due()`, the time it next needs `tick(now)`, or
//! `None`. Nothing waits for a frame: what can go now is in the answer to the event itself.

pub mod control;
pub mod delay;
pub mod geometry;
pub mod hold;
pub mod interactive;
pub mod lowdelay;
pub mod mark;
mod pace;
pub mod pinch;
pub mod sound;
pub mod touch;
pub mod typing;
pub mod wheel;

pub use pace::FRAME_MS;

/// The earliest of the times given.
fn soonest(times: impl IntoIterator<Item = Option<f64>>) -> Option<f64> {
    times.into_iter().flatten().min_by(f64::total_cmp)
}
