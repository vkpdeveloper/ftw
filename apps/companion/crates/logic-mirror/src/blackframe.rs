//! A picture gone fully black, and the last good one shown in its place.
//!
//! Some phones black out the whole screen capture while a notification drops down from the top, or
//! while a window that keeps out of captures shows. The window then shows the last good picture over
//! the black one for a while, and lets go the moment the picture comes back.

use calm_types::Millis;

use crate::frame::Size;
use crate::util::round;

/// A pixel at most this bright on every channel counts as black, as compression leaves faint noise.
const BLACK_LEVEL: u8 = 10;
/// The picture is read at most this long on its long side: enough that thin text still shows.
const SAMPLE_LONG: f64 = 256.0;
/// A good picture is kept at most this often, and only when a new frame came in since the last copy.
const KEEP_EVERY: Millis = 1000;
/// The kept picture stands in for a black one for at most this long; after that the black shows.
const HOLD_MAX_MS: Millis = 15_000;

/// The size a frame is read at: the whole frame, smaller, in its own shape.
pub(crate) fn black_sample(frame: Size) -> Size {
    let k = (SAMPLE_LONG / frame.long().max(1.0)).min(1.0);
    Size::new(round(frame.width * k).max(1.0), round(frame.height * k).max(1.0))
}

/// Whether every RGBA pixel is black. Nothing to read is not black.
pub(crate) fn is_black(pixels: &[u8]) -> bool {
    let (pixels, _) = pixels.as_chunks::<4>();
    !pixels.is_empty() && pixels.iter().all(|[r, g, b, _]| *r.max(g).max(b) <= BLACK_LEVEL)
}

/// What the window shows of the picture.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct PictureState {
    /// It is black now.
    pub black: bool,
    /// The kept picture shows over it.
    pub held: bool,
}

/// What to do after a reading.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum HoldStep {
    /// The live picture shows.
    Show,
    /// It shows, and is to be copied as the kept one.
    Keep,
    /// The kept picture shows over the live one.
    Hold,
}

/// When to keep a copy of the picture and when to show it, from readings over time. Nothing is held
/// before the first good picture, and a kept one of another size (the phone turned, or the stream
/// changed size) is dropped.
#[derive(Clone, Debug, Default)]
pub(crate) struct FrameHold {
    kept: Option<(Size, Millis)>,
    black_since: Option<Millis>,
    /// A good frame came in that the kept picture is older than.
    newer: bool,
}

impl FrameHold {
    /// `fresh`: a new frame came in since the last reading. Without one a still screen is not copied
    /// over and over.
    pub(crate) fn push(&mut self, black: bool, size: Size, now: Millis, fresh: bool) -> HoldStep {
        self.kept.take_if(|(kept, _)| *kept != size);
        if black {
            let since = *self.black_since.get_or_insert(now);
            return if self.kept.is_some() && now - since < HOLD_MAX_MS { HoldStep::Hold } else { HoldStep::Show };
        }
        self.black_since = None;
        self.newer |= fresh;
        if self.kept.is_some_and(|(_, at)| !self.newer || now - at < KEEP_EVERY) {
            return HoldStep::Show;
        }
        self.kept = Some((size, now));
        self.newer = false;
        HoldStep::Keep
    }

    /// Forgets the kept picture, as when it could not be copied.
    pub(crate) fn drop_kept(&mut self) {
        self.kept = None;
    }
}

#[cfg(test)]
mod tests {
    use super::HoldStep::{Hold, Keep, Show};
    use super::*;

    const PHONE: Size = Size::new(1080.0, 2400.0);
    const SMALLER: Size = Size::new(720.0, 1600.0);

    #[test]
    fn a_frame_is_read_small_in_its_own_shape() {
        assert_eq!(black_sample(PHONE), Size::new(115.0, 256.0));
        assert_eq!(black_sample(Size::new(2400.0, 1080.0)), Size::new(256.0, 115.0));
        assert_eq!(black_sample(Size::new(100.0, 200.0)), Size::new(100.0, 200.0));
        assert_eq!(black_sample(Size::new(0.0, 0.0)), Size::new(1.0, 1.0));
        assert_eq!(black_sample(Size::new(1.0, 5000.0)).width, 1.0);
    }

    #[test]
    fn black_is_every_pixel_black() {
        let picture = |rgb: [u8; 3], spot: [u8; 3]| {
            let mut data = [rgb[0], rgb[1], rgb[2], 255].repeat(800);
            data[3196..3199].copy_from_slice(&spot);
            data
        };
        assert!(is_black(&picture([0; 3], [0; 3])));
        // The faint noise of a compressed black.
        assert!(is_black(&picture([2, 3, 1], [10; 3])));
        assert!(!is_black(&picture([0; 3], [11, 0, 0])));
        assert!(!is_black(&picture([0; 3], [0, 0, 40])));
        assert!(!is_black(&picture([18; 3], [18; 3])));
        assert!(is_black(&[0; 16]));
        assert!(!is_black(&[]));
    }

    /// Runs `(black, size, at, fresh) -> step` readings on one hold.
    fn check(readings: &[(bool, Size, Millis, bool, HoldStep)]) {
        let mut hold = FrameHold::default();
        for &(black, size, at, fresh, step) in readings {
            assert_eq!(hold.push(black, size, at, fresh), step, "at {at}");
        }
    }

    #[test]
    fn a_good_picture_is_kept_about_once_a_second() {
        check(&[
            (false, PHONE, 0, true, Keep),
            (false, PHONE, 250, true, Show),
            (false, PHONE, 999, true, Show),
            (false, PHONE, 1000, true, Keep),
        ]);
    }

    #[test]
    fn the_kept_picture_shows_over_black_until_the_first_good_one_or_the_cap() {
        check(&[
            (false, PHONE, 0, true, Keep),
            (true, PHONE, 250, true, Hold),
            (false, PHONE, 500, true, Show),
            (true, PHONE, 750, true, Hold),
            (true, PHONE, 750 + HOLD_MAX_MS - 1, false, Hold),
            (true, PHONE, 750 + HOLD_MAX_MS, false, Show),
            // A new black spell gets a fresh cap.
            (false, PHONE, 20_000, true, Keep),
            (true, PHONE, 20_250, true, Hold),
            (true, PHONE, 20_250 + HOLD_MAX_MS - 1, true, Hold),
        ]);
    }

    #[test]
    fn nothing_is_held_before_a_good_picture_or_from_another_size() {
        check(&[
            (true, PHONE, 0, true, Show),
            (false, PHONE, 2000, true, Keep),
            (true, PHONE, 2250, true, Hold),
            (true, SMALLER, 2500, true, Show),
            // Back at the old size, the old copy is gone too.
            (true, PHONE, 2750, true, Show),
            (false, PHONE, 3000, false, Keep),
            (false, SMALLER, 3250, false, Keep),
        ]);
    }

    #[test]
    fn a_still_screen_is_copied_once_and_a_new_frame_once_the_copy_is_old() {
        check(&[
            (false, PHONE, 0, true, Keep),
            (false, PHONE, 5000, false, Show),
            (false, PHONE, 5500, true, Keep),
            (false, PHONE, 6000, true, Show),
            // No newer frame since, but the one at 6000 was never copied.
            (false, PHONE, 6500, false, Keep),
            (false, PHONE, 7500, false, Show),
        ]);
    }

    #[test]
    fn a_copy_that_could_not_be_made_is_not_shown() {
        let mut hold = FrameHold::default();
        hold.push(false, PHONE, 0, true);
        hold.drop_kept();
        assert_eq!(hold.push(true, PHONE, 250, true), Show);
    }
}
