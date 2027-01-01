//! The phone screen window: the phone in its frame, live, and the computer's hands on it.
//!
//! For the app shell:
//!
//! - [`install`] once, before the first frame; [`view`] is the window's view.
//! - [`spec`] says how the window wants to be. It has no title bar and nothing behind it, apart from X11, where
//!   it is opaque and the view fills it with [`calm_logic_mirror::window::backdrop`].
//! - Set [`on_ime`] on the window (`SharedWindowSpec::on_ime`): what an input method writes goes to the phone.
//!   Every other key arrives through the view itself, which hears keys before the window's own `on_key`.
//! - Call [`window_seen`] from the window's `on_visibility`, so the picture pauses while other windows cover it.
//! - The window keeps the phone's shape. The view says which one with `Action::MirrorLayout` whenever the phone's
//!   picture or its turn changes; `calm_logic_mirror::window::Placement` turns that into bounds, a smallest size
//!   and an aspect ratio.
//! - To close it, push [`MirrorDo::Leave`](calm_types::bridge::MirrorDo), wait
//!   [`LEAVE_MS`](calm_logic_mirror::window::LEAVE_MS) while the phone fades, then close the window. A window
//!   that opens again starts a new share by itself.
//! - The options menu goes out as `Action::MirrorMenu`, as a menu of its own window has the room this one lacks.
//!
//! The picture never goes through a view commit: the decoder's thread hands it to a native surface. Pointer moves
//! go straight out as `Action::ControlTouch` and `Action::ControlPinch`, and the dot under them is a live value.

mod acts;
mod bar;
mod chrome;
mod cover;
mod files;
mod hands;
mod notes;
mod panels;
mod phone;
mod record;
mod screen;
mod session;
mod sound;
mod state;
mod watch;
mod window;

#[cfg(test)]
mod tests;

pub use hands::on_ime;
pub use session::window_seen;
pub use state::Mirror;

use calm_types::WindowKind;
use calm_ui::Ui;
use rune::{Cx, El};

/// How the window wants to be opened. Sizes are in points.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct WindowSpec {
    pub kind: WindowKind,
    pub title: &'static str,
    /// Before the first layout; `Placement::opening_size` knows better.
    pub size: (f32, f32),
    pub min_size: (f32, f32),
    /// No title bar.
    pub frameless: bool,
    /// Nothing behind the phone. False on X11.
    pub transparent: bool,
    /// The view draws the phone's shadow itself.
    pub system_shadow: bool,
    pub resizable: bool,
    /// Resizing keeps the phone's shape: the device's own ratio, plus the fixed room around it.
    pub keeps_shape: bool,
}

pub fn spec() -> WindowSpec {
    let min = calm_logic_mirror::window::MIN_WINDOW;
    WindowSpec {
        kind: WindowKind::Mirror,
        title: calm_logic_mirror::window::TITLE,
        size: (360.0, 720.0),
        min_size: (min.width as f32, min.height as f32),
        frameless: true,
        transparent: !opaque(),
        system_shadow: false,
        resizable: true,
        keeps_shape: true,
    }
}

/// X11 has no see-through windows without a compositor, and a black frame around the phone looks broken.
pub fn opaque() -> bool {
    cfg!(target_os = "linux") && !std::env::var("XDG_SESSION_TYPE").is_ok_and(|kind| kind == "wayland")
}

/// Adds the window's state. Once, before the first frame.
pub fn install(ui: &mut Ui) {
    ui.install(Mirror::default());
}

pub fn view(ui: &Ui, cx: &mut Cx<Ui>) -> El {
    window::view(ui, cx)
}
