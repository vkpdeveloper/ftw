//! The four small windows: Search or ask, banners, the call card and the phone's camera.
//!
//! Each module has a `view` for the window, `install` for its state, and a `spec` that says how it wants its window.
//! What the view needs from the window later goes through `Action`: `ResizeBar`, `HideBar`, `BannerHeight`,
//! `BannerFocus`, `BannerMouse`, `CloseWindow`.

pub mod banners;
pub mod bar;
pub mod call;
pub mod camera;

use calm_types::WindowKind;
use calm_ui::Ui;
use rune::{El, col};

/// Room above, below and beside the card of a small window, for its shadow. None where the window is the card (a Mac).
pub(crate) const ABOVE: f32 = 12.0;
pub(crate) const BELOW: f32 = 36.0;
pub(crate) const SIDE: f32 = 24.0;

pub(crate) fn room(card: El) -> El {
    col().w_full().px(SIDE).pt(ABOVE).pb(BELOW).child(card)
}

/// How a window wants to be opened. Sizes are in points.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct WindowSpec {
    pub kind: WindowKind,
    pub title: &'static str,
    pub size: (f32, f32),
    /// Only a window the person can resize has one.
    pub min_size: Option<(f32, f32)>,
    /// The corner radius of the native glass behind the window. `None` without glass: the view rounds its own card.
    pub glass_radius: Option<f32>,
    /// The system draws the window's shadow; otherwise the view draws it inside its own padding.
    pub system_shadow: bool,
    /// No title bar, nothing behind the view.
    pub bare: bool,
    pub layer: Layer,
    pub focus: Focus,
    pub place: Place,
    /// Out of the taskbar and the window switcher, on every desktop and over full screen apps.
    pub overlay: bool,
    /// The pointer goes through the window until the view sends `Action::BannerMouse { on: true }`.
    pub click_through: bool,
    /// Made hidden soon after start and only hidden when closed, so it opens at once.
    pub kept: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Layer {
    Normal,
    /// Over other apps' windows.
    OnTop,
    /// Over those too, with the system's menus.
    AboveAll,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Focus {
    /// Takes the keyboard as it opens.
    Takes,
    /// Opens without the keyboard; a click gives it.
    OnClick,
    /// Never, apart from while `Action::BannerFocus { on: true }` holds.
    WhenAsked,
}

/// Where the window goes on the display with the pointer (the banner's display follows its own setting).
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Place {
    /// Centred across, its top this share of the way down the work area.
    TopCentre(f32),
    /// In the corner it was last dragged to, this far from both edges.
    Corner(f32),
    /// Flush in the banner corner from Settings.
    Edge,
    /// Where it was left, else centred.
    Remembered,
}

/// Adds the state of all four windows. Once, before the first frame.
pub fn install(ui: &mut Ui) {
    bar::install(ui);
    banners::install(ui);
    call::install(ui);
    camera::install(ui);
}
