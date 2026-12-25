//! The window round the mirrored screen: its strips, its sizes and how the phone sits in it.
//! Everything is in logical pixels.

use calm_types::bridge::MirrorSize;

use crate::stream::STREAM_MAX;
use crate::util::round;

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Size {
    pub width: f64,
    pub height: f64,
}

impl Size {
    pub const fn new(width: f64, height: f64) -> Self {
        Self { width, height }
    }

    pub fn short(self) -> f64 {
        self.width.min(self.height)
    }

    pub fn long(self) -> f64 {
        self.width.max(self.height)
    }

    pub fn landscape(self) -> bool {
        self.width > self.height
    }
}

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Rect {
    pub x: f64,
    pub y: f64,
    pub width: f64,
    pub height: f64,
}

impl Rect {
    pub const fn new(x: f64, y: f64, width: f64, height: f64) -> Self {
        Self { x, y, width, height }
    }

    pub const fn size(self) -> Size {
        Size::new(self.width, self.height)
    }

    pub fn right(self) -> f64 {
        self.x + self.width
    }

    pub fn bottom(self) -> f64 {
        self.y + self.height
    }
}

/// How far the person turned the picture, clockwise.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Turn {
    #[default]
    None,
    Quarter,
    Half,
    ThreeQuarters,
}

impl Turn {
    pub const fn degrees(self) -> u16 {
        match self {
            Self::None => 0,
            Self::Quarter => 90,
            Self::Half => 180,
            Self::ThreeQuarters => 270,
        }
    }

    pub const fn from_degrees(degrees: u16) -> Option<Self> {
        match degrees {
            0 => Some(Self::None),
            90 => Some(Self::Quarter),
            180 => Some(Self::Half),
            270 => Some(Self::ThreeQuarters),
            _ => None,
        }
    }

    /// A quarter further clockwise.
    #[must_use]
    pub const fn next(self) -> Self {
        match self {
            Self::None => Self::Quarter,
            Self::Quarter => Self::Half,
            Self::Half => Self::ThreeQuarters,
            Self::ThreeQuarters => Self::None,
        }
    }

    /// `frame` as shown after this turn: a quarter turn swaps its sides.
    pub const fn shown(self, frame: Size) -> Size {
        match self {
            Self::None | Self::Half => frame,
            Self::Quarter | Self::ThreeQuarters => Size::new(frame.height, frame.width),
        }
    }

    /// Where a point on the shown screen (0..1 each way, as the person sees it) is on the phone's
    /// frame (0..1).
    pub const fn undo(self, u: f64, v: f64) -> (f64, f64) {
        match self {
            Self::None => (u, v),
            Self::Quarter => (v, 1.0 - u),
            Self::Half => (1.0 - u, 1.0 - v),
            Self::ThreeQuarters => (1.0 - v, u),
        }
    }
}

/// The named sizes, and how much of the work area's height the window takes at each, held upright.
pub const NAMED_SIZES: [(MirrorSize, f64); 3] = [(MirrorSize::Small, 0.46), (MirrorSize::Medium, 0.68), (MirrorSize::Large, 0.88)];

/// The share of a named size; none for a custom one.
pub fn size_share(size: MirrorSize) -> Option<f64> {
    NAMED_SIZES.iter().find(|(named, _)| *named == size).map(|(_, share)| *share)
}

/// The smallest and largest share a window resized by hand is kept to.
pub const MIN_SHARE: f64 = 0.3;
pub const MAX_SHARE: f64 = 0.96;

/// Room round the phone. `side` leaves the shadow and the side keys room, `top` holds close, the
/// control pill and the menu, `bottom` the phone buttons and the shadow. `bezel` is the phone's
/// border as a share of the screen's short side, so the phone keeps its looks at every size.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Chrome {
    pub side: f64,
    pub top: f64,
    pub bottom: f64,
    pub bezel: f64,
}

pub const FRAMED: Chrome = Chrome { side: 22.0, top: 46.0, bottom: 54.0, bezel: 0.034 };
/// The screen alone, with the same strips.
pub const SCREEN_ONLY: Chrome = Chrome { bezel: 0.0, ..FRAMED };

/// Never smaller than this on its short side, so the phone stays usable.
pub const MIN_SCREEN_SHORT: f64 = 140.0;

/// Kept between the window and the edges of the work area.
const AREA_MARGIN: f64 = 12.0;

impl Chrome {
    pub const fn of(framed: bool) -> Self {
        if framed { FRAMED } else { SCREEN_ONLY }
    }

    /// The strips round the phone, width and height together. They keep no aspect ratio.
    pub fn extra(self) -> Size {
        Size::new(2.0 * self.side, self.top + self.bottom)
    }

    /// The border round `screen`, in whole pixels, so the screen sits on whole pixels.
    pub fn bezel_for(self, screen: Size) -> f64 {
        round(self.bezel * screen.short().max(0.0))
    }

    /// The phone round `screen`: the screen and its border.
    pub fn device_for(self, screen: Size) -> Size {
        let bezel = self.bezel_for(screen);
        Size::new(screen.width + 2.0 * bezel, screen.height + 2.0 * bezel)
    }

    /// The phone's shape for a screen of `shown`'s shape: the window's aspect ratio once
    /// [`Self::extra`] is taken off.
    pub fn device_shape(self, shown: Size) -> Size {
        let border = 2.0 * self.bezel * shown.short();
        Size::new(shown.width + border, shown.height + border)
    }

    /// The window that holds a phone with a screen of `screen`.
    pub fn window_for(self, screen: Size) -> Size {
        let (device, extra) = (self.device_for(screen), self.extra());
        Size::new(round(device.width + extra.width), round(device.height + extra.height))
    }
}

/// Corner radius of a screen of this size, close to a current phone's display. This is the radius
/// of a round corner; [`continuous_radius`] gives the one for a [`SQUIRCLE`].
pub fn screen_radius(screen: Size) -> f64 {
    round(screen.short() * 0.09)
}

/// The corners are continuous, as on a phone's body: a superellipse, |x|^4 + |y|^4 = 1, that eases
/// out of the straight edge. This is its CSS `superellipse()` parameter: the exponent is 2^this.
pub const SQUIRCLE: f64 = 2.0;

/// The radius a continuous corner of `shape` needs to cut as deep into the corner, along the
/// diagonal, as a round one of `radius`.
pub fn continuous_radius(radius: f64, shape: f64) -> f64 {
    let exponent = shape.exp2();
    radius * (1.0 - std::f64::consts::FRAC_1_SQRT_2) / (1.0 - 0.5_f64.powf(1.0 / exponent))
}

/// The screen size for `share` of the work area.
///
/// The share sizes the window as if the phone were held upright, so turning it keeps the phone the
/// same size, like turning one in the hand; it then shrinks to fit the work area. On a display of
/// `scale` device pixels per logical pixel it never outgrows what the sharpest stream fills.
pub fn screen_for_share(share: f64, shown: Size, area: Size, chrome: Chrome, scale: f64) -> Size {
    let extra = chrome.extra();
    let ratio = shown.short().max(1.0) / shown.long().max(1.0);
    let sharpest = f64::from(STREAM_MAX) / if scale.is_finite() { scale.max(0.5) } else { 1.0 };
    // Upright, the window is the screen's long side, its border top and bottom, and the strips.
    let long = ((share * area.height - extra.height) / (1.0 + 2.0 * chrome.bezel * ratio)).max(1.0).min(sharpest);
    let (width, height) = if shown.landscape() { (long, long * ratio) } else { (long * ratio, long) };
    let room = Size::new(area.width - 2.0 * AREA_MARGIN - extra.width, area.height - 2.0 * AREA_MARGIN - extra.height);
    let border = 2.0 * chrome.bezel * width.min(height);
    let fit = (room.width / (width + border)).min(room.height / (height + border)).min(1.0);
    let short = width.min(height) * fit;
    // Too small, or no room at all: as small as a phone stays usable.
    let k = if short < MIN_SCREEN_SHORT { MIN_SCREEN_SHORT / width.min(height) } else { fit };
    Size::new(round(width * k), round(height * k))
}

/// The share of the work area a window resized by hand to `screen` stands for, as upright.
pub fn share_for_screen(screen: Size, area: Size, chrome: Chrome) -> f64 {
    let tall = screen.long() + 2.0 * chrome.bezel_for(screen) + chrome.extra().height;
    (tall / area.height.max(1.0)).clamp(MIN_SHARE, MAX_SHARE)
}

/// The largest screen of `shown`'s shape whose phone fits `window` once the strips are taken off.
pub fn fit_screen(window: Size, shown: Size, chrome: Chrome) -> Size {
    let extra = chrome.extra();
    let room = Size::new((window.width - extra.width).max(1.0), (window.height - extra.height).max(1.0));
    let (w, h) = (shown.width.max(1.0), shown.height.max(1.0));
    let border = 2.0 * chrome.bezel * w.min(h);
    let mut scale = (room.width / (w + border)).min(room.height / (h + border));
    let mut screen = Size::new(1.0, 1.0);
    // The border is rounded to whole pixels, which can take a pixel more than its share: step down
    // until it fits.
    for _ in 0..4 {
        screen = Size::new((w * scale).floor().max(1.0), (h * scale).floor().max(1.0));
        let device = chrome.device_for(screen);
        if device.width <= room.width && device.height <= room.height {
            break;
        }
        scale *= 1.0 - 1.0 / (w * scale).max(h * scale).max(2.0);
    }
    screen
}

/// The named size a window resized by hand is close to: within 6% of its screen's long side.
pub fn nearest_size(screen: Size, sizes: impl IntoIterator<Item = (MirrorSize, Size)>) -> Option<MirrorSize> {
    let mut best = None;
    let mut best_off = 0.06;
    for (size, target) in sizes {
        let off = (screen.long() - target.long()).abs() / target.long().max(1.0);
        if off <= best_off {
            best = Some(size);
            best_off = off;
        }
    }
    best
}

/// Window bounds of `size` round the middle of `old`, kept inside `area`, so turning or resizing
/// leaves the window where it is.
pub fn centered_bounds(old: Rect, size: Size, area: Rect) -> Rect {
    let width = size.width.min(area.width);
    let height = size.height.min(area.height);
    let x = round(old.x + old.width / 2.0 - width / 2.0).max(area.x).min(area.right() - width);
    let y = round(old.y + old.height / 2.0 - height / 2.0).max(area.y).min(area.bottom() - height);
    Rect::new(x, y, round(width), round(height))
}

/// The phone in the window. Clicks on the screen map through [`Self::screen`].
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct FrameLayout {
    /// The phone, in the window.
    pub device: Rect,
    /// The screen, in the phone.
    pub screen: Rect,
    /// The phone's border round the screen: the metal rail and the black glass.
    pub bezel: f64,
    /// The metal rail, the outer part of `bezel`.
    pub rail: f64,
    /// The screen's corner radius; the phone's is this plus `bezel`.
    pub radius: f64,
    pub landscape: bool,
}

/// The phone laid out in `window` for a screen of `shown`'s shape: centred across, and down in the
/// room between the strips.
pub fn frame_layout(window: Size, shown: Size, chrome: Chrome) -> FrameLayout {
    let screen = fit_screen(window, shown, chrome);
    let bezel = chrome.bezel_for(screen);
    let device = chrome.device_for(screen);
    let free = (window.height - chrome.top - chrome.bottom - device.height).max(0.0);
    FrameLayout {
        device: Rect::new(round((window.width - device.width) / 2.0), round(chrome.top + free / 2.0), device.width, device.height),
        screen: Rect::new(bezel, bezel, screen.width, screen.height),
        bezel,
        rail: if bezel > 0.0 { (round(bezel * 0.38 * 2.0) / 2.0).clamp(2.0, 5.0) } else { 0.0 },
        radius: screen_radius(screen),
        landscape: shown.landscape(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const PHONE: Size = Size::new(576.0, 1280.0);
    const TURNED: Size = Size::new(1280.0, 576.0);
    const LAPTOP: Size = Size::new(1470.0, 920.0);
    const DESK: Size = Size::new(2560.0, 1400.0);

    fn at(share: f64, area: Size) -> Size {
        screen_for_share(share, PHONE, area, FRAMED, 1.0)
    }

    fn ratio(size: Size) -> f64 {
        size.width / size.height
    }

    fn named(area: Size) -> [(MirrorSize, Size); 3] {
        NAMED_SIZES.map(|(size, share)| (size, at(share, area)))
    }

    #[test]
    fn each_size_takes_its_share_of_the_work_area_and_keeps_the_phones_shape() {
        for (_, share) in NAMED_SIZES {
            let screen = at(share, DESK);
            assert!((FRAMED.window_for(screen).height - share * DESK.height).abs() <= 2.0);
            assert!((ratio(screen) - ratio(PHONE)).abs() < 0.005);
            assert!((ratio(FRAMED.device_for(screen)) - ratio(FRAMED.device_shape(PHONE))).abs() < 0.005);
        }
        let [(_, small), (_, medium), (_, large)] = named(LAPTOP);
        assert!(small.height < medium.height && medium.height < large.height);
        let window = FRAMED.window_for(large);
        assert!(window.height <= LAPTOP.height && window.width <= LAPTOP.width);
        assert!(at(0.68, DESK).height > medium.height);
    }

    #[test]
    fn a_turned_phone_keeps_its_size_unless_it_would_not_fit() {
        let upright = at(0.68, DESK);
        let turned = screen_for_share(0.68, TURNED, DESK, FRAMED, 1.0);
        assert_eq!((turned.width, turned.height), (upright.height, upright.width));

        let narrow = Size::new(900.0, 1400.0);
        let screen = screen_for_share(0.88, TURNED, narrow, FRAMED, 1.0);
        assert!(FRAMED.window_for(screen).width <= narrow.width);
        assert!((ratio(screen) - ratio(TURNED)).abs() < 0.05);
    }

    #[test]
    fn a_size_stays_usable_and_never_outgrows_the_sharpest_stream() {
        assert!(at(0.46, Size::new(800.0, 300.0)).short() >= MIN_SCREEN_SHORT);
        assert!(at(0.46, Size::new(60.0, 60.0)).short() >= MIN_SCREEN_SHORT);
        let tall = Size::new(2560.0, 2000.0);
        let dense = screen_for_share(0.88, PHONE, tall, FRAMED, 2.0);
        assert!(dense.height <= f64::from(STREAM_MAX) / 2.0);
        assert!(at(0.88, tall).height > dense.height);
    }

    #[test]
    fn the_border_grows_with_the_phone_and_is_the_same_turned() {
        let small = FRAMED.bezel_for(Size::new(140.0, 311.0));
        let large = FRAMED.bezel_for(Size::new(500.0, 1111.0));
        assert!(small >= 5.0 && large > small * 3.0);
        assert_eq!(FRAMED.bezel_for(Size::new(1111.0, 500.0)), large);
        assert_eq!(SCREEN_ONLY.device_for(PHONE), PHONE);
    }

    #[test]
    fn any_window_gives_a_phone_that_fills_it_on_one_side_and_fits_on_both() {
        for shown in [PHONE, TURNED] {
            for w in (200..=1400).step_by(97) {
                for h in (260..=1400).step_by(113) {
                    let window = Size::new(f64::from(w), f64::from(h));
                    let used = FRAMED.window_for(fit_screen(window, shown, FRAMED));
                    let (free_w, free_h) = (window.width - used.width, window.height - used.height);
                    assert!(free_w >= 0.0 && free_h >= 0.0 && free_w.min(free_h) <= 3.0, "{window:?} {used:?}");
                }
            }
        }
    }

    #[test]
    fn a_resize_by_hand_snaps_when_close_and_else_keeps_its_share() {
        let all = named(LAPTOP);
        let [_, (_, medium), (_, large)] = all;
        let near = Size::new(round(medium.width * 1.03), round(medium.height * 1.03));
        assert_eq!(nearest_size(near, all), Some(MirrorSize::Medium));

        let between = Size::new(round((medium.width + large.width) / 2.0), round((medium.height + large.height) / 2.0));
        assert_eq!(nearest_size(between, all), None);
        let share = share_for_screen(between, LAPTOP, FRAMED);
        assert!(share > 0.68 && share < 0.88);
        assert!((at(share, LAPTOP).height - between.height).abs() <= 2.0);

        assert_eq!(share_for_screen(Size::new(10.0, 20.0), LAPTOP, FRAMED), MIN_SHARE);
        assert_eq!(share_for_screen(Size::new(5000.0, 9000.0), LAPTOP, FRAMED), MAX_SHARE);
    }

    #[test]
    fn a_window_grows_from_its_middle_and_stays_inside_the_work_area() {
        let area = Rect::new(0.0, 25.0, 1470.0, 920.0);
        let grown = centered_bounds(Rect::new(500.0, 200.0, 300.0, 600.0), Size::new(400.0, 700.0), area);
        assert_eq!(grown, Rect::new(450.0, 150.0, 400.0, 700.0));
        let edge = centered_bounds(Rect::new(1300.0, 30.0, 300.0, 600.0), Size::new(700.0, 400.0), area);
        assert!(edge.right() <= area.right() && edge.y >= area.y);
    }

    #[test]
    fn the_phone_sits_between_the_strips_on_whole_pixels() {
        let window = Size::new(320.0, 640.0);
        let l = frame_layout(window, PHONE, FRAMED);
        assert!(l.device.x >= FRAMED.side - 1.0 && l.device.right() <= window.width - FRAMED.side + 1.0);
        assert!(l.device.y >= FRAMED.top && l.device.bottom() <= window.height - FRAMED.bottom);
        assert_eq!((l.screen.x, l.screen.y), (l.bezel, l.bezel));
        assert_eq!(l.screen.width + 2.0 * l.bezel, l.device.width);
        assert_eq!(l.screen.height + 2.0 * l.bezel, l.device.height);
        assert!([l.device.x, l.device.y, l.screen.width, l.screen.height].iter().all(|v| v.fract() == 0.0));
        assert!(l.rail >= 2.0 && l.rail < l.bezel && !l.landscape);

        let bare = frame_layout(window, PHONE, SCREEN_ONLY);
        assert_eq!((bare.bezel, bare.rail), (0.0, 0.0));
        assert_eq!(bare.screen, Rect::new(0.0, 0.0, bare.device.width, bare.device.height));
    }

    #[test]
    fn the_border_is_thin_and_the_rail_the_thinner_part_of_it() {
        for (_, share) in NAMED_SIZES {
            let l = frame_layout(FRAMED.window_for(at(share, DESK)), PHONE, FRAMED);
            assert!(l.bezel / l.screen.width < 0.045);
            assert!(l.rail < l.bezel / 2.0 && l.rail >= 2.0);
        }
    }

    #[test]
    fn a_continuous_corner_cuts_as_deep_as_the_round_one_it_stands_for() {
        let r = continuous_radius(20.0, SQUIRCLE);
        let round_depth = 20.0 * (1.0 - std::f64::consts::FRAC_1_SQRT_2);
        assert!((r * (1.0 - 0.5_f64.powf(0.25)) - round_depth).abs() < 1e-9);
        assert!((r / 20.0 - 1.84).abs() < 0.005);
        assert!((continuous_radius(12.0, 1.0) - 12.0).abs() < 1e-9);
    }

    #[test]
    fn turning() {
        assert_eq!(Turn::Quarter.shown(PHONE), TURNED);
        assert_eq!(Turn::Half.shown(PHONE), PHONE);
        assert_eq!(Turn::ThreeQuarters.next(), Turn::None);
        // The phone's top left corner, as each turn shows it.
        for (turn, u, v) in [(Turn::None, 0.0, 0.0), (Turn::Quarter, 1.0, 0.0), (Turn::Half, 1.0, 1.0), (Turn::ThreeQuarters, 0.0, 1.0)] {
            assert_eq!(turn.undo(u, v), (0.0, 0.0));
            assert_eq!(Turn::from_degrees(turn.degrees()), Some(turn));
            // There and back maps every point to itself.
            let back = Turn::from_degrees((360 - turn.degrees()) % 360).unwrap();
            let (x, y) = turn.undo(0.2, 0.7);
            let (x, y) = back.undo(x, y);
            assert!((x - 0.2).abs() < 1e-9 && (y - 0.7).abs() < 1e-9);
        }
        assert_eq!(Turn::Quarter.undo(0.75, 0.0), (0.0, 0.25));
    }
}
