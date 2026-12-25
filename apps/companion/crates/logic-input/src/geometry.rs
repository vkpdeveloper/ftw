//! Points on the screen as shown and on the phone's frame.

/// A point: in the screen's own px from its top left, or 0..1 of a frame, as each user says.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Spot {
    pub x: f64,
    pub y: f64,
}

pub const fn spot(x: f64, y: f64) -> Spot {
    Spot { x, y }
}

#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Size {
    pub width: f64,
    pub height: f64,
}

impl Size {
    pub fn diagonal(self) -> f64 {
        self.width.hypot(self.height)
    }
    pub fn is_empty(self) -> bool {
        !(self.width > 0.0 && self.height > 0.0)
    }
}

/// The phone's screen as the window shows it: its size, and the manual turn of the picture,
/// clockwise in degrees (0, 90, 180 or 270).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Screen {
    pub size: Size,
    pub turn: u16,
}

/// Where a point on the shown screen (0..1 each way) is on the phone's frame, undoing `turn`.
pub fn unturn(p: Spot, turn: u16) -> Spot {
    match turn {
        90 => spot(p.y, 1.0 - p.x),
        180 => spot(1.0 - p.x, 1.0 - p.y),
        270 => spot(1.0 - p.y, p.x),
        _ => p,
    }
}

/// Where a point in the screen's px is on it, 0..1 each way, kept on it.
pub fn frame_point(at: Spot, size: Size) -> Spot {
    if size.is_empty() {
        return spot(0.5, 0.5);
    }
    spot((at.x / size.width).clamp(0.0, 1.0), (at.y / size.height).clamp(0.0, 1.0))
}

/// Where a point in the screen's px is on the phone's frame, 0..1 each way.
pub fn screen_point(at: Spot, screen: Screen) -> Spot {
    unturn(frame_point(at, screen.size), screen.turn)
}

/// 0..1 with four decimals, so a message stays small.
pub(crate) fn round(v: f64) -> f64 {
    (v * 10_000.0).round() / 10_000.0
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_pointer_maps_to_the_frame_and_stays_on_it() {
        let size = Size { width: 200.0, height: 400.0 };
        assert_eq!(frame_point(spot(100.0, 200.0), size), spot(0.5, 0.5));
        assert_eq!(frame_point(spot(-10.0, 980.0), size), spot(0.0, 1.0));
        assert_eq!(frame_point(spot(1.0, 1.0), Size::default()), spot(0.5, 0.5));
    }

    #[test]
    fn with_the_picture_turned_a_pointer_still_lands_where_it_looks_on_the_phone() {
        let turned = Screen { size: Size { width: 400.0, height: 200.0 }, turn: 90 };
        // The top right corner as shown is the phone's top left, the bottom left its bottom right.
        assert_eq!(screen_point(spot(400.0, 0.0), turned), spot(0.0, 0.0));
        assert_eq!(screen_point(spot(0.0, 200.0), turned), spot(1.0, 1.0));
        assert_eq!(screen_point(spot(100.0, 50.0), Screen { turn: 0, ..turned }), spot(0.25, 0.25));
        assert_eq!(unturn(spot(0.2, 0.3), 180), spot(0.8, 0.7));
        assert_eq!(unturn(spot(0.25, 0.75), 270), spot(0.25, 0.25));
    }
}
