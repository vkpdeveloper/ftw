//! Where the phone screen window goes and when it is laid out again. The app owns the window and
//! passes in its bounds, its display and the time.

use calm_types::Millis;
use calm_types::bridge::{MirrorPrefs, OsName};

use crate::frame::{
    Chrome, MIN_SHARE, NAMED_SIZES, Rect, Size, Turn, centered_bounds, fit_screen, nearest_size, screen_for_share, share_for_screen,
};
use crate::prefs::PrefChange;
use crate::util::{LocalTime, round};

pub const TITLE: &str = "Phone screen";

/// The window's least size until [`Placement::lay_out`] gives it the phone's own.
pub const MIN_WINDOW: Size = Size::new(160.0, 240.0);

/// What an X11 window without a compositor is painted with, as it can't be see-through.
pub const fn backdrop(dark: bool) -> (u8, u8, u8) {
    if dark { (0x16, 0x16, 0x18) } else { (0xec, 0xec, 0xee) }
}

/// How long the phone has to fade out ([`calm_types::bridge::MirrorDo::Leave`]) before the window
/// closes. A window out of sight, or an app that is quitting, closes at once.
pub const LEAVE_MS: Millis = 150;

/// Until the phone says, a common phone shape.
const UNKNOWN_FRAME: Size = Size::new(1080.0, 2400.0);
/// A resize or a move by hand is acted on once it has been still for this long.
const SETTLE_MS: Millis = 350;

/// The display the window is on.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Display {
    pub id: u64,
    /// The part windows may take, in logical pixels.
    pub area: Rect,
    /// Device pixels per logical pixel.
    pub scale: f64,
}

/// How the window is to be set.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct WindowLayout {
    pub bounds: Rect,
    pub min: Size,
    /// The phone's width to its height, kept as the window is resized once `extra` is taken off.
    pub aspect: f64,
    /// The strips round the phone, which keep no aspect ratio.
    pub extra: Size,
}

/// What a wait that ran out asks for.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Settled {
    /// Resized by hand: take [`Placement::after_resize`]'s change, then lay out again without animation.
    Resized,
    /// Moved: lay out again without animation if [`Placement::on_new_display`].
    Moved,
}

/// The window's shape and place over time.
#[derive(Clone, Debug)]
pub struct Placement {
    frame: Size,
    turn: Turn,
    display: Option<u64>,
    /// Resizes and moves before this are our own, not the person's.
    ours_until: Millis,
    resized_at: Option<Millis>,
    moved_at: Option<Millis>,
}

impl Default for Placement {
    fn default() -> Self {
        Self { frame: UNKNOWN_FRAME, turn: Turn::None, display: None, ours_until: 0, resized_at: None, moved_at: None }
    }
}

impl Placement {
    /// The phone's frame as shown, after the person's turn.
    pub fn shown(&self) -> Size {
        self.turn.shown(self.frame)
    }

    /// The size the window opens at on `display`.
    pub fn opening_size(&self, prefs: &MirrorPrefs, display: &Display) -> Size {
        let chrome = Chrome::of(prefs.framed);
        chrome.window_for(screen_for_share(prefs.share, self.shown(), display.area.size(), chrome, display.scale))
    }

    /// Takes the frame size from the stream and the person's turn. `Some(animate)` when the window
    /// must be laid out again; a sharper or softer stream of the same screen leaves it as it is.
    pub fn set_frame(&mut self, frame: Option<Size>, turn: Turn) -> Option<bool> {
        let before = self.shown();
        if let Some(frame) = frame.filter(|f| f.width > 0.0 && f.height > 0.0) {
            self.frame = Size::new(round(frame.width), round(frame.height));
        }
        self.turn = turn;
        let after = self.shown();
        let same = (before.width / before.height - after.width / after.height).abs() < 0.005;
        (!same).then_some(before.landscape() != after.landscape())
    }

    /// The window for the choices, the phone's shape and its display, round its middle. Call it as
    /// the layout is applied: the resizes that follow within `animate`'s time are taken as ours.
    pub fn lay_out(&mut self, prefs: &MirrorPrefs, bounds: Rect, display: &Display, animate: bool, now: Millis) -> WindowLayout {
        let chrome = Chrome::of(prefs.framed);
        let shown = self.shown();
        let area = display.area.size();
        let at = |share| chrome.window_for(screen_for_share(share, shown, area, chrome, display.scale));
        let next = centered_bounds(bounds, at(prefs.share), display.area);
        let least = at(MIN_SHARE);
        let shape = chrome.device_shape(shown);
        self.display = Some(display.id);
        self.ours_until = now + if animate { 600 } else { 250 };
        WindowLayout {
            bounds: next,
            min: Size::new(least.width.min(next.width), least.height.min(next.height)),
            aspect: shape.width / shape.height,
            extra: chrome.extra(),
        }
    }

    /// The window's size changed.
    pub fn resized(&mut self, now: Millis) {
        if now >= self.ours_until {
            self.resized_at = Some(now);
        }
    }

    /// The window moved.
    pub fn moved(&mut self, now: Millis) {
        if now >= self.ours_until {
            self.moved_at = Some(now);
        }
    }

    /// When to call [`Self::settled`] next.
    pub fn due(&self) -> Option<Millis> {
        [self.resized_at, self.moved_at].into_iter().flatten().min().map(|at| at + SETTLE_MS)
    }

    /// What has settled by `now`, one at a time.
    pub fn settled(&mut self, now: Millis) -> Option<Settled> {
        let over = |at: Option<Millis>| at.is_some_and(|at| now >= at + SETTLE_MS);
        if over(self.resized_at) {
            self.resized_at = None;
            Some(Settled::Resized)
        } else if over(self.moved_at) {
            self.moved_at = None;
            Some(Settled::Moved)
        } else {
            None
        }
    }

    /// The window is on another display than the one it was laid out for, so its sizes are too.
    pub fn on_new_display(&self, display: &Display) -> bool {
        self.display != Some(display.id)
    }

    /// The choice a window resized by hand to `content` stands for: a named size when close to one,
    /// else a custom one.
    pub fn after_resize(&self, content: Size, prefs: &MirrorPrefs, display: &Display) -> PrefChange {
        let chrome = Chrome::of(prefs.framed);
        let (shown, area) = (self.shown(), display.area.size());
        let now = fit_screen(content, shown, chrome);
        let sizes = NAMED_SIZES.map(|(size, share)| (size, screen_for_share(share, shown, area, chrome, display.scale)));
        nearest_size(now, sizes).map_or_else(|| PrefChange::Custom(share_for_screen(now, area, chrome)), PrefChange::Size)
    }
}

/// Whether a change of choices lays the window out again, with animation.
pub fn needs_layout(before: &MirrorPrefs, after: &MirrorPrefs) -> bool {
    before.share != after.share || before.framed != after.framed
}

/// How the window sits among others, by system.
///
/// macOS: yabai decides whether to tile a window once, when it first sees it, and leaves alone one
/// that is on every Space or not at the normal level. Being put on every Space can land too late,
/// so the window also opens at the floating level and settles back after 1.5 s unless Always on top
/// is on. Windows and Linux need neither.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct WindowFloat {
    /// The system can put it on every desktop, so the menu offers it.
    pub all_desktops: bool,
    /// Opens above other windows whatever Always on top says, and settles this long after it is
    /// first shown.
    pub opens_above_for: Option<Millis>,
}

impl WindowFloat {
    pub fn on(os: OsName) -> Self {
        let mac = os == OsName::Darwin;
        Self { all_desktops: mac, opens_above_for: mac.then_some(1500) }
    }

    pub fn opens_above(self, on_top: bool) -> bool {
        on_top || self.opens_above_for.is_some()
    }

    /// Once settled: whether it drops to the normal level. `on_top` is the choice as it is then.
    pub fn drops_after_settle(self, on_top: bool) -> bool {
        self.opens_above_for.is_some() && !on_top
    }

    pub fn on_all_desktops(self, chosen: bool) -> bool {
        self.all_desktops && chosen
    }
}

/// "Phone screen 2026-12-12 at 14.03.22.png".
pub fn shot_name(at: LocalTime) -> String {
    format!("Phone screen {}.png", at.file_stamp())
}

/// Whether `png` can be saved or copied as a screenshot: a PNG of at most 64 MiB.
pub fn is_shot(png: &[u8]) -> bool {
    png.len() <= 64 * 1024 * 1024 && png.starts_with(b"\x89PNG\r\n\x1a\n")
}

#[cfg(test)]
mod tests {
    use calm_types::bridge::MirrorSize;

    use super::*;
    use crate::prefs::{DEFAULT_PREFS, changed};

    const DESK: Display = Display { id: 1, area: Rect::new(0.0, 25.0, 1470.0, 920.0), scale: 2.0 };

    #[test]
    fn the_window_is_laid_out_again_only_when_the_phone_changes_shape() {
        let mut p = Placement::default();
        // A softer stream of the same shape, and one that says nothing.
        assert_eq!(p.set_frame(Some(Size::new(864.0, 1920.0)), Turn::None), None);
        assert_eq!(p.set_frame(None, Turn::Half), None);
        // Another phone's shape is set at once, a turn is animated.
        assert_eq!(p.set_frame(Some(Size::new(1080.0, 1920.0)), Turn::None), Some(false));
        assert_eq!(p.set_frame(None, Turn::Quarter), Some(true));
        assert_eq!(p.shown(), Size::new(1920.0, 1080.0));
    }

    #[test]
    fn a_layout_keeps_the_middle_and_the_phones_shape_and_takes_no_resize_of_its_own() {
        let mut p = Placement::default();
        let size = p.opening_size(&DEFAULT_PREFS, &DESK);
        let bounds = Rect::new(400.0, 150.0, size.width, size.height);
        let next = p.lay_out(&DEFAULT_PREFS, bounds, &DESK, false, 1_000);
        assert_eq!(next.bounds, bounds);
        assert!(next.min.width < size.width && next.min.height < size.height);
        let phone = Size::new(size.width - next.extra.width, size.height - next.extra.height);
        assert!((phone.width / phone.height - next.aspect).abs() < 0.01);

        p.resized(1_249);
        p.moved(1_249);
        assert_eq!(p.due(), None);
        p.resized(1_250);
        p.resized(1_300);
        assert_eq!(p.due(), Some(1_650));
        assert_eq!(p.settled(1_649), None);
        assert_eq!(p.settled(1_650), Some(Settled::Resized));
        assert_eq!(p.settled(1_650), None);
        p.moved(2_000);
        assert_eq!(p.settled(2_350), Some(Settled::Moved));
        assert!(!p.on_new_display(&DESK));
        assert!(p.on_new_display(&Display { id: 2, ..DESK }));
    }

    #[test]
    fn a_resize_by_hand_becomes_a_named_size_when_close_or_a_custom_one() {
        let p = Placement::default();
        let large = changed(&DEFAULT_PREFS, PrefChange::Size(MirrorSize::Large));
        let window = p.opening_size(&large, &DESK);
        assert_eq!(p.after_resize(window, &DEFAULT_PREFS, &DESK), PrefChange::Size(MirrorSize::Large));
        let between = p.opening_size(&changed(&DEFAULT_PREFS, PrefChange::Custom(0.78)), &DESK);
        let PrefChange::Custom(share) = p.after_resize(between, &DEFAULT_PREFS, &DESK) else { panic!("snapped") };
        assert!((share - 0.78).abs() < 0.01);
    }

    #[test]
    fn floating_is_for_macos() {
        let mac = WindowFloat::on(OsName::Darwin);
        assert!(mac.opens_above(false) && mac.drops_after_settle(false) && !mac.drops_after_settle(true));
        assert!(mac.on_all_desktops(true) && !mac.on_all_desktops(false));
        for os in [OsName::Linux, OsName::Win32] {
            let float = WindowFloat::on(os);
            assert!(!float.opens_above(false) && float.opens_above(true));
            assert!(!float.drops_after_settle(false) && !float.on_all_desktops(true));
        }
    }

    #[test]
    fn screenshots() {
        let at = LocalTime { year: 2026, month: 12, day: 2, hour: 9, minute: 5, second: 7 };
        assert_eq!(shot_name(at), "Phone screen 2026-12-02 at 09.05.07.png");
        assert!(is_shot(b"\x89PNG\r\n\x1a\nrest"));
        assert!(!is_shot(b"\x89PNG") && !is_shot(b"GIF89a.........."));
    }
}
