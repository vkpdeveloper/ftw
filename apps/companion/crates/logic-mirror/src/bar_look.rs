//! Reading the top of the mirrored picture: whether the phone's status bar is missing there, and how
//! the bar drawn in its place should look.
//!
//! Some phones leave the strip black in a screen capture, and a home screen may hide it. A strip
//! with anything in it is left alone, so the window never draws a second bar over a real one.

use crate::frame::Size;
use crate::util::round;

/// The status bar's height, as a share of the picture's short side. A phone's bar is 24 to 36 dp on a
/// screen about 360 to 412 dp across; with a punch-hole camera it is about as tall as the cutout.
pub const STATUS_BAR_SHARE: f64 = 0.075;

/// The top is read at most this wide: enough for the strokes of a clock to show.
const SAMPLE_WIDTH: f64 = 240.0;
/// How deep it is read, as a share of the short side: the strip, where it ends and the app under it.
const TOP_SHARE: f64 = 0.16;

/// A strip whose usual colour is at most this bright is dark: black, or a dark grey app bar.
const DARK_LEVEL: f64 = 64.0;
/// A pixel this far, on any channel, from the strip's usual colour is ink: a clock, an icon or text.
const INK_DELTA: u8 = 48;
/// The share of ink a blank strip may have: a clock alone covers several times this.
const INK_START: f64 = 0.003;
/// Once blank, the strip stays so up to this share, so a little noise does not blink the bar.
const INK_KEEP: f64 = 0.008;
/// Ink past this ends the drawn bar at the next reading: a real bar came back.
const INK_CLEAR: f64 = 0.02;
/// Readings in a row that start or end the drawn bar, so it does not flash in as screens change.
const TURN_AFTER: u32 = 2;

/// Where a blank strip may end, as a share of the short side.
const MIN_BAR_SHARE: f64 = 0.05;
const MAX_BAR_SHARE: f64 = 0.115;
/// A row this far from the strip's colour is where the strip ends.
const EDGE_DELTA: u8 = 12;
/// A pixel of the band under the strip this close to the band's usual colour counts as that colour.
const BAND_DELTA: u8 = 28;
/// The share of the band that must be its usual colour for the bar to take it; less is a picture.
const BAND_UNIFORM: f64 = 0.85;

pub type Rgb = [u8; 3];

fn delta(a: Rgb, b: Rgb) -> u8 {
    a.into_iter().zip(b).map(|(a, b)| a.abs_diff(b)).max().unwrap_or(0)
}

fn rgb(pixel: &[u8; 4]) -> Rgb {
    [pixel[0], pixel[1], pixel[2]]
}

/// The per-channel median of RGBA pixels; black for none.
fn median_color(pixels: &[[u8; 4]]) -> Rgb {
    let mut counts = [[0u32; 256]; 3];
    for pixel in pixels {
        for (channel, &value) in counts.iter_mut().zip(pixel) {
            channel[usize::from(value)] += 1;
        }
    }
    counts.map(|channel| {
        let mut seen = 0;
        let middle = |&count: &u32| {
            seen += count as usize;
            seen * 2 >= pixels.len()
        };
        channel.iter().position(middle).unwrap_or(255) as u8
    })
}

/// How the top of a frame is read.
pub(crate) struct TopSample {
    /// How much of the frame is read, and the size it is read at.
    pub height: f64,
    pub sample: Size,
    /// The first rows of the sample are the strip.
    pub strip_rows: usize,
}

pub(crate) fn top_sample(frame: Size) -> TopSample {
    let short = frame.short().max(1.0);
    let height = round(short * TOP_SHARE).min(frame.height).max(1.0);
    let strip = round(short * STATUS_BAR_SHARE).max(1.0);
    let width = frame.width.clamp(1.0, SAMPLE_WIDTH);
    let k = width / frame.width.max(1.0);
    let rows = round(height * k).max(4.0);
    let strip_rows = round(strip * k).max(2.0).min(rows - 2.0);
    TopSample { height, sample: Size::new(width, rows), strip_rows: strip_rows as usize }
}

/// What a read of the strip found.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) struct StripReading {
    /// Its usual colour is dark.
    pub dark: bool,
    /// The share of its pixels that stand out from that colour.
    ink: f64,
}

/// Reads the RGBA pixels of the strip. An empty read is not blank.
pub(crate) fn read_strip(pixels: &[u8]) -> StripReading {
    let (pixels, _) = pixels.as_chunks::<4>();
    if pixels.is_empty() {
        return StripReading { dark: false, ink: 1.0 };
    }
    let color = median_color(pixels);
    let ink = pixels.iter().filter(|p| delta(rgb(p), color) > INK_DELTA).count();
    let [r, g, b] = color.map(f64::from);
    let level = round(0.2126 * r + 0.7152 * g + 0.0722 * b);
    StripReading { dark: level <= DARK_LEVEL, ink: ink as f64 / pixels.len() as f64 }
}

/// Whether the strip is blank, from readings over time, with some hold so the bar does not blink.
#[derive(Clone, Copy, Debug, Default)]
pub(crate) struct BlankStrip {
    blank: bool,
    run: u32,
}

impl BlankStrip {
    pub(crate) fn blank(&self) -> bool {
        self.blank
    }

    pub(crate) fn push(&mut self, reading: StripReading) {
        let now = reading.dark && reading.ink <= if self.blank { INK_KEEP } else { INK_START };
        if now == self.blank {
            self.run = 0;
            return;
        }
        self.run += 1;
        let plainly_real = self.blank && (!reading.dark || reading.ink > INK_CLEAR);
        if plainly_real || self.run >= TURN_AFTER {
            *self = Self { blank: now, run: 0 };
        }
    }
}

/// What the top of the picture says about the bar to draw.
#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) struct TopRead {
    /// Where the strip ends, as a share of the rows read; `None` when the app's top is the strip's
    /// colour all the way down.
    edge: Option<f64>,
    /// The app's usual colour just under the strip, or the strip's own when it does not end.
    color: Rgb,
    /// That colour fills the band under the strip: an app bar, not a picture.
    uniform: bool,
    strip: Rgb,
}

/// Reads the RGBA top of the picture, `width` wide with the strip in its first `strip_rows` rows:
/// finds the first two rows in a row that differ from the strip's colour, then takes the usual colour
/// of a thin band below them. The row at the edge is skipped, as shrinking blends it.
pub(crate) fn read_top(pixels: &[u8], width: usize, strip_rows: usize) -> TopRead {
    let (pixels, _) = pixels.as_chunks::<4>();
    let rows = pixels.len() / width.max(1);
    let band = |from: usize, to: usize| &pixels[from * width..to * width];
    let strip = median_color(band(0, strip_rows.clamp(1, rows.max(1)).min(rows)));
    let differs = |y: usize| delta(median_color(band(y, y + 1)), strip) > EDGE_DELTA;
    let from = (strip_rows * 3).div_ceil(5).max(1);
    let Some(edge) = (from..rows.saturating_sub(1)).find(|&y| differs(y) && differs(y + 1)) else {
        return TopRead { edge: None, color: strip, uniform: true, strip };
    };
    let start = edge + 1;
    let depth = round(rows as f64 * 0.12).max(2.0) as usize;
    let under = band(start, rows.min(start + depth));
    let color = median_color(under);
    let near = under.iter().filter(|p| delta(rgb(p), color) <= BAND_DELTA).count();
    TopRead { edge: Some(edge as f64 / rows as f64), color, uniform: near as f64 >= under.len() as f64 * BAND_UNIFORM, strip }
}

/// Relative luminance, 0..1, as Android and the web count it.
fn luminance(color: Rgb) -> f64 {
    let [r, g, b] = color.map(|v| {
        let c = f64::from(v) / 255.0;
        if c <= 0.03928 { c / 12.92 } else { ((c + 0.055) / 1.055).powf(2.4) }
    });
    0.2126 * r + 0.7152 * g + 0.0722 * b
}

/// Light text and icons, or dark, as on a phone's status bar.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Ink {
    Light,
    Dark,
}

impl Ink {
    /// White, or a soft black.
    pub const fn rgba(self) -> (Rgb, f64) {
        match self {
            Self::Light => ([255; 3], 1.0),
            Self::Dark => ([0; 3], 0.8),
        }
    }

    /// The ink for a bar of `color`, as Android picks it from what is behind its bars. Near the turn
    /// the `previous` ink stays, so a colour close to it does not flip back and forth.
    fn on(color: Rgb, previous: Self) -> Self {
        match luminance(color) {
            l if l >= 0.56 => Self::Dark,
            l if l <= 0.44 => Self::Light,
            _ => previous,
        }
    }
}

/// How the drawn bar looks. Its colours ease from one look to the next over 240 ms.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct BarLook {
    pub background: Rgb,
    pub ink: Ink,
    /// Over a picture: a soft dark scrim ([`SCRIM_TOP`]), as a phone puts behind its bar there.
    pub scrim: bool,
    /// Its height, as a share of the screen's short side.
    pub share: f64,
}

/// The scrim: black at this alpha at the bar's top, fading to nothing at its bottom.
pub const SCRIM_TOP: f64 = 0.28;

/// The plain dark bar, before anything is read.
pub(crate) const DARK_LOOK: BarLook = BarLook { background: [0; 3], ink: Ink::Light, scrim: false, share: STATUS_BAR_SHARE };

/// The bar for what `top` read: the app bar's own colour and the ink that goes on it; over a picture,
/// its colour darkened, with light ink. The strip's end sets the height when a status bar ends there.
fn bar_look(top: &TopRead, previous: Ink) -> BarLook {
    let end = top.edge.map(|edge| edge * TOP_SHARE);
    let share =
        end.filter(|end| (MIN_BAR_SHARE..=MAX_BAR_SHARE).contains(end)).map_or(STATUS_BAR_SHARE, |end| round(end * 1000.0) / 1000.0);
    let plain = |color| BarLook { background: color, ink: Ink::on(color, previous), scrim: false, share };
    if end.is_some_and(|end| end > MAX_BAR_SHARE) {
        // The strip's colour runs on into the app: the app's top is that colour.
        plain(top.strip)
    } else if top.uniform {
        plain(top.color)
    } else {
        let darker = top.color.map(|v| round(f64::from(v) * 0.55) as u8);
        BarLook { background: darker, ink: Ink::Light, scrim: true, share }
    }
}

/// The look to set for what `top` read, or `None` when it draws the same bar as `stored`, which must
/// be the look the bar has now.
pub(crate) fn next_look(stored: BarLook, top: &TopRead) -> Option<BarLook> {
    let next = bar_look(top, stored.ink);
    let same = BarLook { share: stored.share, ..next } == stored && (next.share - stored.share).abs() < 0.004;
    (!same).then_some(next)
}

#[cfg(test)]
mod tests {
    use super::*;

    const W: usize = 240;
    const STRIP: usize = 18;
    const ROWS: usize = 38;

    /// `rows` rows of the colour each pixel has.
    fn paint(rows: usize, color: impl Fn(usize, usize) -> Rgb) -> Vec<u8> {
        let pixel = |i: usize| {
            let [r, g, b] = color(i % W, i / W);
            [r, g, b, 255]
        };
        (0..W * rows).flat_map(pixel).collect()
    }

    /// Strokes about as thick as a clock's or an icon's once shrunk: x, y, width, height.
    type Stroke = (usize, usize, usize, usize);
    const CLOCK: &[Stroke] = &[(14, 5, 5, 1), (18, 5, 1, 8), (22, 5, 5, 1), (22, 9, 5, 1), (22, 13, 5, 1)];
    const ICONS: &[Stroke] = &[(206, 6, 18, 7), (14, 5, 20, 2)];

    fn strip(base: Rgb, strokes: &[Stroke]) -> StripReading {
        let inked = |x, y| strokes.iter().any(|&(sx, sy, w, h)| (sx..sx + w).contains(&x) && (sy..sy + h).contains(&y));
        read_strip(&paint(STRIP, |x, y| if inked(x, y) { [255; 3] } else { base }))
    }

    /// Pseudo random, the same each run.
    fn noise(x: usize, y: usize, salt: u32) -> u8 {
        let n = (x as u32).wrapping_mul(374_761_393) ^ (y as u32).wrapping_mul(668_265_263) ^ salt.wrapping_mul(2_246_822_519);
        ((n ^ (n >> 13)).wrapping_mul(1_274_126_177) >> 24) as u8
    }

    fn turns_blank(reading: StripReading) -> bool {
        let mut strip = BlankStrip::default();
        (0..5).for_each(|_| strip.push(reading));
        strip.blank()
    }

    #[test]
    fn a_strip_is_blank_only_when_dark_and_plain() {
        for (reading, blank, what) in [
            (strip([0; 3], &[]), true, "solid black"),
            (strip([0x20, 0x21, 0x24], &[]), true, "a dark app bar"),
            (strip([0x30; 3], &[]), true, "dark grey"),
            (strip([90, 10, 10], &[]), true, "deep red"),
            (strip([0; 3], CLOCK), false, "a clock alone"),
            (strip([0x30; 3], ICONS), false, "white icons on grey"),
            (strip([245; 3], &[]), false, "light"),
            (strip([230, 60, 60], &[]), false, "bright red"),
            (read_strip(&[]), false, "nothing"),
        ] {
            assert_eq!(turns_blank(reading), blank, "{what}");
        }
    }

    #[test]
    fn video_noise_and_a_few_stray_pixels_still_read_as_blank() {
        let reading = read_strip(&paint(STRIP, |x, y| if x % 24 == 0 && y == x / 24 { [255; 3] } else { [noise(x, y, 1) / 13; 3] }));
        assert!(reading.ink > 0.0);
        assert!(turns_blank(reading));
    }

    #[test]
    fn the_bar_comes_and_goes_without_blinking() {
        let dark = |ink| StripReading { dark: true, ink };
        let (blank, noisy, faint, real) = (dark(0.0), dark(0.005), dark(0.012), dark(0.04));
        let light = StripReading { dark: false, ink: 0.0 };
        for (readings, ends) in [
            (vec![blank], false),
            (vec![blank, blank], true),
            // A real bar between starts the count again.
            (vec![blank, real, blank], false),
            // Noise keeps it, but does not start it.
            (vec![blank, blank, noisy, noisy, noisy], true),
            (vec![noisy; 6], false),
            // A real or a light bar ends it at once, faint ink only when it stays.
            (vec![blank, blank, real], false),
            (vec![blank, blank, light], false),
            (vec![blank, blank, faint], true),
            (vec![blank, blank, faint, faint], false),
        ] {
            let mut strip = BlankStrip::default();
            readings.iter().for_each(|&r| strip.push(r));
            assert_eq!(strip.blank(), ends, "{readings:?}");
        }
    }

    #[test]
    fn the_top_is_read_deeper_than_the_strip_at_one_scale() {
        let t = top_sample(Size::new(864.0, 1920.0));
        assert_eq!((t.height, t.sample, t.strip_rows), (138.0, Size::new(240.0, 38.0), 18));
        // A small frame is read as it is.
        let t = top_sample(Size::new(200.0, 444.0));
        assert_eq!((t.height, t.sample, t.strip_rows), (32.0, Size::new(200.0, 32.0), 15));
    }

    /// A black strip of `strip` rows, then the app.
    fn top(strip: usize, app: impl Fn(usize, usize) -> Rgb) -> TopRead {
        read_top(&paint(ROWS, |x, y| if y < strip { [0; 3] } else { app(x, y) }), W, STRIP)
    }

    fn look(read: &TopRead) -> BarLook {
        bar_look(read, Ink::Light)
    }

    #[test]
    fn the_bar_takes_the_app_bars_colour_and_the_strips_height() {
        let white = look(&top(20, |_, _| [255; 3]));
        assert_eq!((white.background, white.ink, white.scrim), ([255; 3], Ink::Dark, false));
        assert!((white.share - 20.0 / 38.0 * TOP_SHARE).abs() < 0.001);
        let blue = look(&top(STRIP, |_, _| [25, 103, 210]));
        assert_eq!((blue.background, blue.ink), ([25, 103, 210], Ink::Light));
        assert_eq!(look(&top(STRIP, |_, _| [255, 235, 59])).ink, Ink::Dark);
        // Text on the app bar does not change its colour.
        let text = |x, y| if (25..30).contains(&y) && (21..60).contains(&x) { [30; 3] } else { [240; 3] };
        let read = top(STRIP, text);
        assert_eq!((read.color, read.uniform), ([240; 3], true));
    }

    #[test]
    fn a_picture_under_the_strip_gets_a_scrim_with_light_ink() {
        let look = look(&top(STRIP, |x, y| [noise(x, y, 1), noise(x, y, 2), noise(x, y, 3)]));
        assert!(look.scrim && look.ink == Ink::Light);
    }

    #[test]
    fn a_strip_that_does_not_end_like_a_bar_stays_its_own_colour_and_height() {
        let dark = top(ROWS, |_, _| [0; 3]);
        assert_eq!((dark.edge, look(&dark)), (None, DARK_LOOK));
        // Noise in the black is no edge.
        assert_eq!(top(STRIP, |x, y| [((x * 7 + y) % 9) as u8, ((x * 3) % 7) as u8, 4]).edge, None);
        // An edge far down is the app's own.
        let low = top(35, |_, _| [250; 3]);
        assert!(low.edge.is_some());
        assert_eq!(look(&low), DARK_LOOK);
        assert_eq!(look(&read_top(&[], 0, 0)), DARK_LOOK);
    }

    #[test]
    fn a_look_is_set_only_when_it_differs_from_the_one_the_bar_has() {
        let white = look(&top(20, |_, _| [255; 3]));
        let dark = top(ROWS, |_, _| [0; 3]);
        assert_eq!(next_look(white, &dark), Some(DARK_LOOK));
        assert_eq!(next_look(DARK_LOOK, &dark), None);
        assert_eq!(next_look(BarLook { share: 0.076, ..DARK_LOOK }, &dark), None);
        assert_eq!(next_look(white, &top(20, |_, _| [255; 3])), None);
    }

    #[test]
    fn near_the_turn_the_ink_stays_as_it_was() {
        assert_eq!(Ink::on([245; 3], Ink::Light), Ink::Dark);
        assert_eq!(Ink::on([33, 150, 243], Ink::Dark), Ink::Light);
        for ink in [Ink::Light, Ink::Dark] {
            assert_eq!(Ink::on([188; 3], ink), ink);
        }
    }
}
