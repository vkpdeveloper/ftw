//! The one small read of the mirrored picture, at most twice a second, that answers two questions:
//! whether it has gone fully black (some phones black out the capture, and the last good picture then stands in), and whether its top is a blank strip
//! that needs a drawn status bar ([`crate::statusbar`]).
//!
//! Every [`READ_EVERY`] the window calls [`PictureReader::plan`], makes the small copy it asks for,
//! and gives its pixels to [`PictureReader::finish`]. Nothing runs on the draw path.

use calm_types::Millis;

use crate::bar_look::{BarLook, BlankStrip, DARK_LOOK, StripReading, next_look, read_strip, read_top, top_sample};
pub use crate::blackframe::PictureState;
use crate::blackframe::{FrameHold, HoldStep, black_sample, is_black};
use crate::frame::{Rect, Size};

/// How often the picture is read while it shows.
pub const READ_EVERY: Millis = 500;

/// The small copy to make. Shrink with smoothing, so thin text on a dark screen and the strokes of a
/// clock still show.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ReadPlan {
    /// The size of the copy. The top of the picture goes above the whole of it.
    pub size: Size,
    /// Where the whole picture goes in the copy.
    pub whole: Rect,
    /// The part of the picture that also goes in the copy's top, when that is read.
    pub top: Option<TopPart>,
    fresh: bool,
}

/// The top of the picture: its full width and first `from` rows, drawn into `to`.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct TopPart {
    pub from: f64,
    pub to: Rect,
    strip_rows: usize,
}

impl ReadPlan {
    fn new(frame: Size, with_top: bool, fresh: bool) -> Self {
        let whole = black_sample(frame);
        if !with_top {
            return Self { size: whole, whole: Rect::new(0.0, 0.0, whole.width, whole.height), top: None, fresh };
        }
        let top = top_sample(frame);
        Self {
            size: Size::new(whole.width.max(top.sample.width), top.sample.height + whole.height),
            whole: Rect::new(0.0, top.sample.height, whole.width, whole.height),
            top: Some(TopPart {
                from: top.height,
                to: Rect::new(0.0, 0.0, top.sample.width, top.sample.height),
                strip_rows: top.strip_rows,
            }),
            fresh,
        }
    }

    /// The RGBA pixels of `part` out of the copy's, packed row after row.
    fn crop(&self, pixels: &[u8], part: Rect) -> Vec<u8> {
        let stride = self.size.width as usize * 4;
        let (x, width) = (part.x as usize * 4, part.width as usize * 4);
        let rows = pixels.chunks_exact(stride).skip(part.y as usize).take(part.height as usize);
        rows.flat_map(|row| &row[x..x + width]).copied().collect()
    }
}

/// What the picture shows, from readings over time.
#[derive(Clone, Debug)]
pub struct PictureReader {
    hold: FrameHold,
    strip: BlankStrip,
    /// The frame counts of the last read, and of the last that took the top.
    seen: Option<u64>,
    top_seen: Option<u64>,
    want_top: bool,
    /// The last reading of the strip that no kept picture covered.
    last: Option<StripReading>,
    state: PictureState,
    look: BarLook,
}

impl Default for PictureReader {
    fn default() -> Self {
        Self {
            hold: FrameHold::default(),
            strip: BlankStrip::default(),
            seen: None,
            top_seen: None,
            want_top: false,
            last: None,
            state: PictureState::default(),
            look: DARK_LOOK,
        }
    }
}

impl PictureReader {
    /// The copy to make of the picture now, or `None` when what is known still holds. `frames`
    /// counts the frames drawn so far. `want_top`: a bar may be drawn over the top now (upright,
    /// live, nothing over it). While a kept picture covers a black one, the top is not read.
    pub fn plan(&mut self, frame: Size, frames: u64, want_top: bool) -> Option<ReadPlan> {
        if self.want_top && !want_top {
            self.strip = BlankStrip::default();
            self.last = None;
        }
        self.want_top = want_top;
        if frame.short() < 2.0 {
            return None;
        }
        let fresh = self.seen != Some(frames);
        let top = want_top && !self.state.held && (self.top_seen != Some(frames) || self.last.is_none());
        if !fresh && !top {
            return None;
        }
        self.seen = Some(frames);
        if top {
            self.top_seen = Some(frames);
        }
        Some(ReadPlan::new(frame, top, fresh))
    }

    /// Takes the plan's copy as RGBA, or `None` when there was no plan; call it either way. True
    /// when the picture is to be copied, full size, as the kept one ([`Self::copy_failed`] if not).
    pub fn finish(&mut self, frame: Size, read: Option<(&ReadPlan, &[u8])>, now: Millis) -> bool {
        if frame.short() < 2.0 {
            return false;
        }
        let mut top = None;
        if let Some((plan, pixels)) = read {
            self.state.black = is_black(&plan.crop(pixels, plan.whole));
            top = plan.top.map(|part| {
                let pixels = plan.crop(pixels, part.to);
                let width = part.to.width as usize;
                let strip = read_strip(&pixels[..width * part.strip_rows * 4]);
                // The colour matters only while a bar is drawn, or about to be.
                let look = strip.dark.then(|| next_look(self.look, &read_top(&pixels, width, part.strip_rows))).flatten();
                (strip, look)
            });
        }
        let step = self.hold.push(self.state.black, frame, now, read.is_some_and(|(plan, _)| plan.fresh));
        let was_held = std::mem::replace(&mut self.state.held, step == HoldStep::Hold);
        // A black frame that starts a hold leaves the strip and the bar as they were over the kept
        // picture; once the hold ends the top is read afresh.
        if !self.state.held {
            if was_held {
                self.last = None;
            } else if let Some((strip, look)) = top {
                self.last = Some(strip);
                self.look = look.unwrap_or(self.look);
            }
            if let Some(reading) = self.last.filter(|_| self.want_top) {
                self.strip.push(reading);
            }
        }
        step == HoldStep::Keep
    }

    /// The copy [`Self::finish`] asked for could not be made.
    pub fn copy_failed(&mut self) {
        self.hold.drop_kept();
    }

    /// The share stopped showing. The bar's look stays, so new readings compare with it as it is.
    pub fn stop(&mut self) {
        *self = Self { look: self.look, ..Self::default() };
    }

    /// Whether the picture is black, and whether the kept one shows over it.
    pub fn state(&self) -> PictureState {
        self.state
    }

    /// The bar to draw over the picture's blank top, or `None` when it needs none.
    pub fn bar(&self) -> Option<BarLook> {
        self.strip.blank().then_some(self.look)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::bar_look::Ink;

    const PHONE: Size = Size::new(1080.0, 2400.0);
    type Rgb = [u8; 3];
    const BLACK: Rgb = [0; 3];
    const WHITE: Rgb = [255; 3];

    /// The copy of a picture whose strip is `strip`, with `app` under it.
    fn copy(plan: &ReadPlan, strip: Rgb, app: Rgb) -> Vec<u8> {
        let (top_rows, strip_rows) = plan.top.map_or((0, 0), |t| (t.to.height as usize, t.strip_rows));
        let color = |y: usize| if y < strip_rows || y == top_rows { strip } else { app };
        let row = |y| {
            let [r, g, b] = color(y);
            [r, g, b, 255].repeat(plan.size.width as usize)
        };
        (0..plan.size.height as usize).flat_map(row).collect()
    }

    /// One tick of the window's timer. True when it is to copy the picture.
    fn tick(reader: &mut PictureReader, frames: u64, want_top: bool, (strip, app): (Rgb, Rgb), now: Millis) -> bool {
        let plan = reader.plan(PHONE, frames, want_top);
        let pixels = plan.map(|p| copy(&p, strip, app));
        reader.finish(PHONE, plan.as_ref().zip(pixels.as_deref()), now)
    }

    #[test]
    fn the_copy_holds_the_top_above_the_whole_picture_and_stays_small() {
        for frame in [PHONE, Size::new(3200.0, 1440.0), Size::new(100.0, 200.0), Size::new(2.0, 2.0)] {
            let plan = ReadPlan::new(frame, true, true);
            let top = plan.top.unwrap();
            assert!(plan.whole.y >= top.to.bottom() && plan.whole.bottom() <= plan.size.height);
            assert!(top.to.right() <= plan.size.width && plan.whole.right() <= plan.size.width);
            assert!(plan.size.width * plan.size.height < 80_000.0);
        }
        let plan = ReadPlan::new(PHONE, false, true);
        assert_eq!((plan.top, plan.whole.size()), (None, plan.size));
    }

    #[test]
    fn a_part_is_cut_out_row_after_row() {
        let plan = ReadPlan { size: Size::new(10.0, 6.0), ..ReadPlan::new(PHONE, false, true) };
        let pixels: Vec<u8> = (0..60u8).flat_map(|i| [i % 10, i / 10, 7, 255]).collect();
        let out = plan.crop(&pixels, Rect::new(2.0, 3.0, 3.0, 2.0));
        assert_eq!(out.len(), 3 * 2 * 4);
        assert_eq!((&out[..4], &out[8..12], &out[12..16]), (&[2, 3, 7, 255][..], &[4, 3, 7, 255][..], &[2, 4, 7, 255][..]));
    }

    #[test]
    fn a_blank_top_gets_a_bar_in_the_apps_colour_after_two_reads_and_loses_it_when_not_wanted() {
        let mut r = PictureReader::default();
        assert!(tick(&mut r, 1, true, (BLACK, WHITE), 0));
        assert_eq!(r.bar(), None);
        // An unchanged picture is not read again, and counts as the same reading.
        assert_eq!(r.plan(PHONE, 1, true), None);
        assert!(!r.finish(PHONE, None, 500));
        let bar = r.bar().unwrap();
        assert_eq!((bar.background, bar.ink), (WHITE, Ink::Dark));
        tick(&mut r, 2, false, (BLACK, WHITE), 1000);
        assert_eq!(r.bar(), None);
        // Wanted again: the top is read even though no frame came in.
        assert!(r.plan(PHONE, 2, true).is_some_and(|p| p.top.is_some() && !p.fresh));
    }

    #[test]
    fn a_black_spell_holds_the_picture_and_leaves_the_bar_as_it_was() {
        let mut r = PictureReader::default();
        tick(&mut r, 1, true, (BLACK, WHITE), 0);
        tick(&mut r, 2, true, (BLACK, WHITE), 500);
        let bar = r.bar();
        tick(&mut r, 3, true, (BLACK, BLACK), 1000);
        assert_eq!(r.state(), PictureState { black: true, held: true });
        assert_eq!(r.bar(), bar);
        // While held only the whole picture is read.
        assert_eq!(r.plan(PHONE, 4, true).unwrap().top, None);
        // A real, light bar came back: the tick that ends the hold knows nothing of the top yet.
        tick(&mut r, 5, true, (WHITE, WHITE), 1500);
        assert_eq!((r.state(), r.bar()), (PictureState::default(), bar));
        tick(&mut r, 5, true, (WHITE, WHITE), 2000);
        assert_eq!(r.bar(), None);
    }

    #[test]
    fn a_restart_forgets_the_picture_but_not_the_bars_look() {
        let mut r = PictureReader::default();
        tick(&mut r, 1, true, (BLACK, WHITE), 0);
        r.stop();
        assert_eq!((r.state(), r.bar()), (PictureState::default(), None));
        for (frames, now) in [(1, 1000), (2, 1500)] {
            tick(&mut r, frames, true, (BLACK, BLACK), now);
        }
        // Black with nothing kept: the look set before the restart gives way to the dark one.
        assert_eq!(r.state(), PictureState { black: true, held: false });
        assert_eq!(r.bar(), Some(DARK_LOOK));
    }
}
