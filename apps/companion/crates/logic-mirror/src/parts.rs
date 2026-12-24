//! What is drawn round and on the phone: the window's own controls, the side keys, the antenna
//! bands, the camera and the earpiece.
//!
//! Upright, the side keys are on the right edge and the camera at the top. In landscape the phone
//! is turned a quarter to the left, so the keys go to the top edge and the camera to the left.

use calm_types::protocol::ControlNav;

use crate::frame::{Chrome, FrameLayout, Rect, Size};
use crate::util::round;

/// The window's round buttons: close and options.
pub const CHIP: f64 = 28.0;
/// Room round the phone buttons in their bar, and between them.
pub const NAV_PAD: f64 = 3.0;
pub const NAV_GAP: f64 = 2.0;

/// Where the window's own controls sit, in the window. They show while the pointer is over it.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ChromeLayout {
    /// Top left on macOS, top right elsewhere.
    pub close: Rect,
    /// At the other end.
    pub options: Rect,
    /// Between them: the phone's name, or while controlling, the control pill.
    pub title: Rect,
    /// The phone's buttons, a bar centred under the phone.
    pub nav: Rect,
    /// The side of each button in the bar.
    pub nav_button: f64,
}

/// The window's controls for the phone of `layout`, with `nav_count` phone buttons.
pub fn chrome_layout(window: Size, layout: &FrameLayout, chrome: Chrome, mac: bool, nav_count: u32) -> ChromeLayout {
    let device = layout.device;
    let count = f64::from(nav_count.max(1));
    let top = round((chrome.top - CHIP) / 2.0);
    let start = Rect::new(device.x, top, CHIP, CHIP);
    let end = Rect::new(device.right() - CHIP, top, CHIP, CHIP);
    let nav_button = (((window.width - 24.0) / count).floor() - 4.0).clamp(24.0, 32.0);
    let nav_width = count * nav_button + (count - 1.0) * NAV_GAP + 2.0 * NAV_PAD;
    let nav_height = nav_button + 2.0 * NAV_PAD;
    ChromeLayout {
        close: if mac { start } else { end },
        options: if mac { end } else { start },
        title: Rect::new(device.x + CHIP + 8.0, top, (device.width - 2.0 * CHIP - 16.0).max(0.0), CHIP),
        nav: Rect::new(
            round((window.width - nav_width) / 2.0),
            round(device.bottom() + (chrome.bottom - nav_height) / 2.0),
            nav_width,
            nav_height,
        ),
        nav_button,
    }
}

/// The edge a side key stands out from.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum KeySide {
    Right,
    Top,
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct SideKey {
    /// Volume up, volume down or lock. No power menu: that stays with the person on the phone.
    pub action: ControlNav,
    pub label: &'static str,
    pub side: KeySide,
    /// The key, in the phone; it stands `out` proud of the edge.
    pub rect: Rect,
    pub out: f64,
    /// The cut in the rail the key sits in, a little longer than the key.
    pub cut: Rect,
    /// Where a click presses it: a key is only a few pixels proud, so this reaches further out.
    pub hit: Rect,
}

/// How far past a key's top a click still presses it.
const KEY_REACH: f64 = 7.0;

/// Where the keys sit along the edge, as shares of it from the phone's top: a volume rocker in two
/// halves, then power.
const KEY_SPANS: [(ControlNav, &str, f64, f64); 3] = [
    (ControlNav::VolumeUp, "Volume up", 0.2, 0.265),
    (ControlNav::VolumeDown, "Volume down", 0.265, 0.33),
    (ControlNav::Lock, "Lock screen", 0.385, 0.445),
];

/// The side keys of a phone of `device` with a border of `bezel`; none without a border.
pub fn side_keys(device: Size, bezel: f64, landscape: bool) -> Vec<SideKey> {
    if bezel <= 0.0 {
        return Vec::new();
    }
    let along = if landscape { device.width } else { device.height };
    let out = round(bezel * 0.26).clamp(2.0, 4.0);
    // This much of each key is under the edge, in the rail.
    let under = round(out * 0.5).max(1.0);
    KEY_SPANS
        .iter()
        .map(|&(action, label, from, to)| {
            // The rocker's halves meet at a hairline seam.
            let seam = if action == ControlNav::VolumeDown { 1.0 } else { 0.0 };
            let start = round(along * from) + seam;
            let length = (round(along * to) - start).max(4.0);
            let (side, rect, cut, hit) = if landscape {
                let rect = Rect::new(start, -out, length, out + under);
                (
                    KeySide::Top,
                    rect,
                    Rect::new(start - 1.0, 0.0, length + 2.0, 1.0),
                    Rect { y: rect.y - KEY_REACH, height: rect.height + KEY_REACH, ..rect },
                )
            } else {
                let rect = Rect::new(device.width - under, start, out + under, length);
                (
                    KeySide::Right,
                    rect,
                    Rect::new(device.width - 1.0, start - 1.0, 1.0, length + 2.0),
                    Rect { width: rect.width + KEY_REACH, ..rect },
                )
            };
            SideKey { action, label, side, rect, out, cut, hit }
        })
        .collect()
}

/// The antenna bands: hairline breaks across the rail near each end of the long sides. In the phone.
pub fn antenna_bands(device: Size, rail: f64, landscape: bool) -> Vec<Rect> {
    if rail <= 0.0 {
        return Vec::new();
    }
    let thick = (round(rail * 0.3 * 2.0) / 2.0).max(1.0);
    [0.09, 0.91]
        .into_iter()
        .flat_map(|share| {
            if landscape {
                let x = round(device.width * share);
                [Rect::new(x, 0.0, thick, rail), Rect::new(x, device.height - rail, thick, rail)]
            } else {
                let y = round(device.height * share);
                [Rect::new(0.0, y, rail, thick), Rect::new(device.width - rail, y, rail, thick)]
            }
        })
        .collect()
}

/// The punch-hole camera, in the screen: centred at the top, or at the left middle turned.
pub fn punch_hole(screen: Size, landscape: bool) -> Rect {
    let size = round(screen.short() * 0.034).max(6.0);
    let at = round(screen.short() * 0.035);
    if landscape {
        Rect::new(at, round((screen.height - size) / 2.0), size, size)
    } else {
        Rect::new(round((screen.width - size) / 2.0), at, size, size)
    }
}

/// The earpiece: a slit in the glass border's outer edge, over the camera. In the phone.
pub fn earpiece(device: Size, bezel: f64, rail: f64, landscape: bool) -> Option<Rect> {
    if bezel <= 0.0 {
        return None;
    }
    let long = round(device.short() * 0.16);
    let thin = (round(bezel * 0.14 * 2.0) / 2.0).max(1.0);
    let at = rail + (round((bezel - rail) * 0.25 * 2.0) / 2.0).max(0.5);
    Some(if landscape {
        Rect::new(at, round((device.height - long) / 2.0), thin, long)
    } else {
        Rect::new(round((device.width - long) / 2.0), at, long, thin)
    })
}

/// A chip beside `chip`, on the title's side of it, and the title narrowed on both sides so it stays
/// centred and clear of it. For the screenshot handle beside Options, then for the sound chip beside
/// the handle.
pub fn beside(chip: Rect, title: Rect, mac: bool) -> (Rect, Rect) {
    let step = chip.width + 6.0;
    let x = if mac { chip.x - step } else { chip.x + step };
    (Rect { x, ..chip }, Rect { x: title.x + step, width: (title.width - 2.0 * step).max(0.0), ..title })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::frame::{FRAMED, NAMED_SIZES, frame_layout, screen_for_share};

    const PHONE: Size = Size::new(576.0, 1280.0);
    const WINDOW: Size = Size::new(320.0, 640.0);

    fn turned(size: Size) -> Size {
        Size::new(size.height, size.width)
    }

    #[test]
    fn upright_the_keys_stand_out_of_the_right_edge() {
        let l = frame_layout(WINDOW, PHONE, FRAMED);
        let keys = side_keys(l.device.size(), l.bezel, false);
        assert_eq!(keys.iter().map(|k| k.action).collect::<Vec<_>>(), [ControlNav::VolumeUp, ControlNav::VolumeDown, ControlNav::Lock]);
        for k in &keys {
            assert_eq!(k.side, KeySide::Right);
            assert_eq!(k.rect.right(), l.device.width + k.out);
            // Only the rail holds the key; it never covers the glass.
            assert!(l.device.width - k.rect.x <= l.rail);
            assert!(k.out <= 4.0);
            // Room for clicking it in the strip beside the phone.
            assert_eq!(k.hit, Rect { width: k.rect.width + KEY_REACH, ..k.rect });
            assert!(k.hit.right() - l.device.width <= FRAMED.side);
        }
        // The rocker's halves meet; power stands apart.
        let seam = keys[1].rect.y - keys[0].rect.bottom();
        assert!((0.0..=1.0).contains(&seam));
        assert!(keys[2].rect.y - keys[1].rect.bottom() > 10.0);
        assert!(side_keys(l.device.size(), 0.0, false).is_empty());
    }

    #[test]
    fn turned_the_keys_go_to_the_top_edge_at_the_same_spot_along_the_phone() {
        let l = frame_layout(Size::new(640.0, 400.0), turned(PHONE), FRAMED);
        assert!(l.landscape);
        let keys = side_keys(l.device.size(), l.bezel, true);
        for k in &keys {
            assert_eq!(k.side, KeySide::Top);
            assert_eq!(k.rect.y, -k.out);
            assert!(k.rect.bottom() <= l.rail);
            assert_eq!((k.hit.y, k.hit.bottom()), (k.rect.y - KEY_REACH, k.rect.bottom()));
        }
        assert!(keys.windows(2).all(|pair| pair[1].rect.x > pair[0].rect.x));
        let upright = frame_layout(Size::new(400.0, 640.0), PHONE, FRAMED);
        let same = side_keys(upright.device.size(), upright.bezel, false)[2].rect.y / upright.device.height;
        assert!((keys[2].rect.x / l.device.width - same).abs() < 0.005);
    }

    #[test]
    fn keys_grow_with_the_phone_on_whole_pixels() {
        let mut last = 0.0;
        for (_, share) in NAMED_SIZES {
            let screen = screen_for_share(share, PHONE, Size::new(2560.0, 1400.0), FRAMED, 1.0);
            let keys = side_keys(FRAMED.device_for(screen), FRAMED.bezel_for(screen), false);
            assert!(keys[0].rect.height > last);
            last = keys[0].rect.height;
            assert!(keys.iter().all(|k| [k.rect.x, k.rect.y, k.rect.width, k.rect.height].iter().all(|v| v.fract() == 0.0)));
        }
    }

    #[test]
    fn antenna_bands_cross_the_rail_near_the_ends_of_the_long_sides() {
        let l = frame_layout(WINDOW, PHONE, FRAMED);
        let device = l.device.size();
        let bands = antenna_bands(device, l.rail, false);
        assert_eq!(bands.len(), 4);
        assert!(bands.iter().all(|b| b.width == l.rail && b.height <= 1.5 && (b.x == 0.0 || b.right() == device.width)));
        let bands = antenna_bands(turned(device), l.rail, true);
        assert!(bands.iter().all(|b| b.y == 0.0 || b.bottom() == device.width));
    }

    #[test]
    fn the_camera_and_the_earpiece_sit_at_the_phones_top() {
        let l = frame_layout(WINDOW, PHONE, FRAMED);
        let screen = l.screen.size();
        let hole = punch_hole(screen, false);
        assert!((hole.x + hole.width / 2.0 - screen.width / 2.0).abs() <= 1.0 && hole.y < screen.height * 0.05);
        let hole = punch_hole(turned(screen), true);
        assert!((hole.y + hole.height / 2.0 - screen.width / 2.0).abs() <= 1.0 && hole.x < screen.height * 0.05);

        let slit = earpiece(l.device.size(), l.bezel, l.rail, false).unwrap();
        assert!(slit.y >= l.rail && slit.bottom() <= l.bezel);
        assert!((slit.x + slit.width / 2.0 - l.device.width / 2.0).abs() <= 1.0);
        assert!(earpiece(turned(l.device.size()), l.bezel, l.rail, true).unwrap().x >= l.rail);
        assert_eq!(earpiece(l.device.size(), 0.0, 0.0, false), None);
    }

    #[test]
    fn the_windows_controls_sit_over_and_under_the_phone() {
        let window = Size::new(320.0, 680.0);
        let l = frame_layout(window, PHONE, FRAMED);
        let mac = chrome_layout(window, &l, FRAMED, true, 5);
        let other = chrome_layout(window, &l, FRAMED, false, 5);
        assert_eq!((mac.close.x, mac.options.right()), (l.device.x, l.device.right()));
        assert_eq!((other.close, other.options), (mac.options, mac.close));
        assert!([mac.close, mac.options, mac.title].iter().all(|r| r.y >= 0.0 && r.bottom() <= l.device.y));
        assert!(mac.title.x > mac.close.right() && mac.title.right() < mac.options.x);
        assert!((mac.title.x + mac.title.width / 2.0 - (l.device.x + l.device.width / 2.0)).abs() <= 1.0);
        assert!(mac.nav.y > l.device.bottom() && mac.nav.bottom() <= window.height);
        assert!((mac.nav.x + mac.nav.width / 2.0 - window.width / 2.0).abs() <= 1.0);
        // A narrow window still fits the bar.
        let narrow = Size::new(170.0, 420.0);
        let small = chrome_layout(narrow, &frame_layout(narrow, PHONE, FRAMED), FRAMED, false, 5);
        assert!(small.nav.x >= 0.0 && small.nav.right() <= narrow.width);
    }

    #[test]
    fn chips_beside_options_leave_the_title_centred() {
        let options = Rect::new(300.0, 8.0, 26.0, 26.0);
        let title = Rect::new(44.0, 8.0, 222.0, 26.0);
        let (handle, narrowed) = beside(options, title, true);
        assert_eq!(handle, Rect::new(268.0, 8.0, 26.0, 26.0));
        assert_eq!(narrowed.width, 158.0);
        assert_eq!(narrowed.x + narrowed.width / 2.0, title.x + title.width / 2.0);
        // The sound chip goes the same way, beside the handle.
        assert_eq!(beside(handle, narrowed, true).0.x, 236.0);
        assert_eq!(beside(Rect { x: 20.0, ..options }, title, false).0.x, 52.0);
        assert_eq!(beside(options, Rect { width: 20.0, ..title }, true).1.width, 0.0);
    }
}
