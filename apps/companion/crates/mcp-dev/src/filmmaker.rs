//! The step film's pictures: each screenshot scaled into one frame size with its step's caption under it, made a JPEG,
//! then put in a MOV movie as they are. Nothing is recorded in real time, so a film of 100 steps takes a few seconds,
//! not 100.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Mutex, OnceLock};
use std::time::{Duration, Instant};
use std::{fs, thread};

use cosmic_text::fontdb::{Database, Query};
use cosmic_text::{Attrs, Buffer, Color, Family, FontSystem, Metrics, Shaping, SwashCache, Weight, Wrap};
use image::imageops::{self, FilterType};
use image::{DynamicImage, Rgb, RgbImage};
use jpeg_encoder::{ColorType, Encoder, SamplingFactor};

use crate::film::{FilmFrame, FilmLayout, film_layout};
use crate::mov::{MovFrame, jpeg_mov};

/// A film taking longer than this is given up for the flip-book.
const FILM_LIMIT: Duration = Duration::from_secs(60);
/// The most pictures drawn at once: each one under way holds a whole screenshot in memory.
const MAX_WORKERS: usize = 4;

const BACKGROUND: Rgb<u8> = Rgb([0x11; 3]);
const PAD: u32 = 14;
const QUALITY: u8 = 85;

const TEXT_LINE: u32 = 20;

/// What the system draws its own text with: the first that is installed.
#[cfg(target_os = "macos")]
const SYSTEM_FONTS: &[&str] = &[".SF NS", "System Font", "Helvetica Neue"];
#[cfg(windows)]
const SYSTEM_FONTS: &[&str] = &["Segoe UI"];
#[cfg(not(any(target_os = "macos", windows)))]
const SYSTEM_FONTS: &[&str] = &["Noto Sans", "Ubuntu Sans", "Ubuntu", "Cantarell", "DejaVu Sans", "Liberation Sans"];

/// Makes the movie at `out`; false when it can't be made from these.
pub async fn make_film(frames: Vec<FilmFrame>, out: PathBuf) -> bool {
    let until = Instant::now() + FILM_LIMIT;
    // One core stays free for the app itself.
    let workers = thread::available_parallelism().map_or(1, |cores| cores.get() - 1).clamp(1, MAX_WORKERS);
    tokio::task::spawn_blocking(move || draw_film(&frames, &out, until, workers).is_some()).await.unwrap_or(false)
}

/// Leaves no frame to take once a worker ends. Either none was left, or it failed (a panic too), and a film missing one
/// picture isn't made. A frame another worker already took is still drawn.
struct Ends<'a> {
    next: &'a AtomicUsize,
    count: usize,
}

impl Drop for Ends<'_> {
    fn drop(&mut self) {
        self.next.store(self.count, Ordering::Relaxed);
    }
}

fn draw_film(frames: &[FilmFrame], out: &Path, until: Instant, workers: usize) -> Option<()> {
    let size = image::image_dimensions(&frames.first()?.path).ok();
    let layout = film_layout(size);
    let captions = Mutex::new(Captions::new());
    // Each picture has its place, whichever worker finishes first.
    let pictures: Vec<OnceLock<MovFrame>> = frames.iter().map(|_| OnceLock::new()).collect();
    let next = AtomicUsize::new(0);
    let work = || -> Option<()> {
        let _ends = Ends { next: &next, count: frames.len() };
        loop {
            let at = next.fetch_add(1, Ordering::Relaxed);
            let frame = frames.get(at)?;
            if Instant::now() >= until {
                return None;
            }
            // By its bytes, as a screenshot's name only guesses what it is.
            let screenshot = image::load_from_memory(&fs::read(&frame.path).ok()?).ok()?;
            let picture = draw_frame(&screenshot, frame, layout, &captions)?;
            pictures[at].set(MovFrame { jpeg: jpeg(&picture)?, ms: frame.ms }).ok()?;
        }
    };
    thread::scope(|scope| {
        for _ in 0..workers {
            scope.spawn(work);
        }
    });
    let pictures: Vec<_> = pictures.into_iter().map(OnceLock::into_inner).collect::<Option<_>>()?;
    fs::write(out, jpeg_mov(&pictures, layout.width as u16, layout.height as u16)?).ok()
}

fn jpeg(picture: &RgbImage) -> Option<Vec<u8>> {
    let mut bytes = Vec::new();
    let mut encoder = Encoder::new(&mut bytes, QUALITY);
    encoder.set_sampling_factor(SamplingFactor::F_2_2);
    encoder.encode(picture.as_raw(), picture.width() as u16, picture.height() as u16, ColorType::Rgb).ok()?;
    Some(bytes)
}

fn draw_frame(screenshot: &DynamicImage, frame: &FilmFrame, layout: FilmLayout, captions: &Mutex<Captions>) -> Option<RgbImage> {
    let mut picture = RgbImage::from_pixel(layout.width, layout.height, BACKGROUND);
    let (width, height) = (f64::from(screenshot.width()), f64::from(screenshot.height()));
    let scale = (f64::from(layout.pic_width) / width).min(f64::from(layout.pic_height) / height);
    let fit = |side: f64| ((side * scale).round() as u32).max(1);
    let scaled = imageops::resize(&screenshot.to_rgb8(), fit(width), fit(height), FilterType::CatmullRom);
    let (x, y) = ((layout.width - scaled.width()) / 2, (layout.pic_height - scaled.height()) / 2);
    imageops::replace(&mut picture, &scaled, x.into(), y.into());

    // The workers take turns with one set of fonts: loading it can take up to a second.
    let mut captions = captions.lock().ok()?;
    let most = (layout.width - PAD * 2) as f32;
    let (title_style, text_style) = (captions.title, captions.text);
    let title = fit_line(&frame.title, most, &mut |text| captions.width(text, title_style));
    captions.draw(&mut picture, &title, title_style, layout.pic_height + 9);
    let lines = wrap(&frame.text, most, 2, &mut |text| captions.width(text, text_style));
    for (line, y) in lines.iter().zip((layout.pic_height + 29..).step_by(TEXT_LINE as usize)) {
        captions.draw(&mut picture, line, text_style, y);
    }
    Some(picture)
}

/// `text`, cut to an ellipsis when it is wider than `most`.
fn fit_line(text: &str, most: f32, width: &mut dyn FnMut(&str) -> f32) -> String {
    if width(text) <= most {
        return text.to_owned();
    }
    let mut kept = text.to_owned();
    while kept.chars().nth(1).is_some() && width(&format!("{kept}…")) > most {
        kept.pop();
    }
    kept + "…"
}

/// `text` in at most `count` lines, broken between words.
fn wrap(text: &str, most: f32, count: usize, width: &mut dyn FnMut(&str) -> f32) -> Vec<String> {
    let mut lines: Vec<String> = Vec::new();
    for word in text.split(' ') {
        let longer = lines.last().map(|line| format!("{line} {word}"));
        match (longer, lines.last_mut()) {
            (Some(longer), Some(line)) if width(&longer) <= most => *line = longer,
            _ => lines.push(word.to_owned()),
        }
    }
    if lines.len() > count {
        lines.truncate(count);
        if let Some(last) = lines.last_mut() {
            *last = fit_line(&format!("{last} …"), most, width);
        }
    }
    lines.iter().map(|line| fit_line(line, most, width)).collect()
}

#[derive(Clone, Copy)]
struct Style {
    size: f32,
    weight: Weight,
    color: Color,
    /// From the top of the letters' em square down to the line they stand on.
    rise: f32,
}

impl Style {
    /// The nearest weight the sans-serif font has: with none that is exact, cosmic-text would take another font.
    fn new(fonts: &mut FontSystem, size: f32, weight: u16, color: Color) -> Self {
        let wanted = Weight(weight);
        let mut style = Self { size, weight: wanted, color, rise: size * 0.8 };
        let Some(id) = fonts.db().query(&Query { families: &[Family::SansSerif], weight: wanted, ..Query::default() }) else {
            return style;
        };
        let own = fonts.db().face(id).map_or(wanted, |face| face.weight);
        let Some(font) = fonts.get_font(id, wanted) else { return style };
        let font = font.as_swash();
        // A variable font has every weight.
        if font.variations().next().is_none() {
            style.weight = own;
        }
        let metrics = font.metrics(&[]);
        style.rise = size * metrics.ascent / (metrics.ascent + metrics.descent);
        style
    }
}

/// Captions in the system's own font, with other scripts and emoji from the fonts that have them.
struct Captions {
    fonts: FontSystem,
    glyphs: SwashCache,
    title: Style,
    text: Style,
}

impl Captions {
    fn new() -> Self {
        let mut db = Database::new();
        db.load_system_fonts();
        let has = |name: &&str| db.faces().any(|face| face.families.iter().any(|(family, _)| family == name));
        if let Some(family) = SYSTEM_FONTS.iter().copied().find(has) {
            db.set_sans_serif_family(family);
        }
        let mut fonts = FontSystem::new_with_locale_and_db("en-US".into(), db);
        let title = Style::new(&mut fonts, 13., 500, Color::rgb(0x9a, 0x9a, 0x9a));
        let text = Style::new(&mut fonts, 15., 600, Color::rgb(0xf2, 0xf2, 0xf2));
        Self { fonts, glyphs: SwashCache::new(), title, text }
    }

    fn line(&mut self, text: &str, style: Style) -> Buffer {
        // One line, as a canvas draws it.
        let text = text.replace(char::is_control, " ");
        let mut buffer = Buffer::new(&mut self.fonts, Metrics::new(style.size, style.size * 1.5));
        buffer.set_wrap(Wrap::None);
        let attrs = Attrs::new().family(Family::SansSerif).weight(style.weight);
        buffer.set_text(&text, &attrs, Shaping::Advanced, None);
        buffer.shape_until_scroll(&mut self.fonts, false);
        buffer
    }

    fn width(&mut self, text: &str, style: Style) -> f32 {
        self.line(text, style).layout_runs().map(|run| run.line_w).fold(0., f32::max)
    }

    /// Draws one line with the top of its letters' em square at `top`, whichever fonts its other scripts come from.
    fn draw(&mut self, picture: &mut RgbImage, text: &str, style: Style, top: u32) {
        let mut buffer = self.line(text, style);
        let baseline = buffer.layout_runs().next().map_or(0., |run| run.line_y);
        let down = (top as f32 + style.rise - baseline).round() as i32;
        buffer.draw(&mut self.fonts, &mut self.glyphs, style.color, |x, y, width, height, color| {
            for (x, y) in (y..y + height as i32).flat_map(|y| (x..x + width as i32).map(move |x| (x, y))) {
                let (Ok(x), Ok(y)) = (u32::try_from(x + PAD as i32), u32::try_from(y + down)) else { continue };
                if let Some(pixel) = picture.get_pixel_mut_checked(x, y) {
                    blend(pixel, color);
                }
            }
        });
    }
}

fn blend(under: &mut Rgb<u8>, over: Color) {
    let alpha = u32::from(over.a());
    for (under, over) in under.0.iter_mut().zip([over.r(), over.g(), over.b()]) {
        *under = ((u32::from(over) * alpha + u32::from(*under) * (255 - alpha) + 127) / 255) as u8;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Every character is one wide.
    fn count(text: &str) -> f32 {
        text.chars().count() as f32
    }

    #[test]
    fn captions_break_between_words_and_end_with_an_ellipsis_when_cut() {
        let wrap = |text: &str| wrap(text, 10., 2, &mut count);
        assert_eq!(wrap("tap \"Sign in\""), ["tap \"Sign", "in\""]);
        assert_eq!(wrap("one two three four five six"), ["one two", "three fou…"]);
        assert_eq!(wrap("abcdefghijklmnop"), ["abcdefghi…"]);
        assert_eq!(fit_line("fits", 4., &mut count), "fits");
    }

    #[tokio::test]
    async fn a_film_is_drawn_from_screenshots() {
        let dir = tempfile::tempdir().expect("a temporary folder");
        let colors = [Rgb([200, 30, 30]), Rgb([30, 60, 200])];
        let frames: Vec<_> = colors
            .iter()
            .enumerate()
            .map(|(i, color)| {
                let path = dir.path().join(format!("{i}.png"));
                RgbImage::from_pixel(540, 1200, *color).save(&path).expect("saved");
                FilmFrame { path, shot: String::new(), title: format!("Step {}", i + 1), text: "tap \"Sign in\"".into(), ms: 1_000 }
            })
            .collect();
        let out = dir.path().join("film.mov");
        assert!(make_film(frames.clone(), out.clone()).await);
        let movie = fs::read(&out).expect("a film");
        // The last picture, whole, by where stsz and stco put it.
        let number = |name: &[u8; 4], skip: usize| {
            let at = movie.windows(4).rposition(|four| four == name).expect("a box") + 4 + skip;
            u32::from_be_bytes(movie[at..at + 4].try_into().expect("four bytes")) as usize
        };
        let (at, size) = (number(b"stco", 12), number(b"stsz", 16));
        let picture = image::load_from_memory(&movie[at..at + size]).expect("a JPEG").to_rgb8();
        assert_eq!(picture.dimensions(), (540, 796));
        let near = |x, y, color: Rgb<u8>| picture.get_pixel(x, y).0.iter().zip(color.0).all(|(a, b)| a.abs_diff(b) < 12);
        assert!(near(270, 360, colors[1]), "the screenshot in the middle");
        assert!(near(20, 360, BACKGROUND) && near(530, 790, BACKGROUND), "bars at its sides, and the caption's band");

        // A picture that can't be read: no film, and nothing left behind.
        fs::write(&frames[1].path, b"no picture").expect("written");
        fs::remove_file(&out).expect("removed");
        assert!(!make_film(frames, out.clone()).await && !out.exists());
    }

    #[test]
    fn several_workers_make_the_same_film_as_one() {
        let dir = tempfile::tempdir().expect("a temporary folder");
        // The first is the slowest to draw, so later ones are ready before it.
        let frames: Vec<_> = (0..6_u8)
            .map(|i| {
                let path = dir.path().join(format!("{i}.png"));
                let width = if i == 0 { 1_000 } else { 100 };
                RgbImage::from_fn(width, width * 2, |x, y| Rgb([x as u8, y as u8, i * 40])).save(&path).expect("saved");
                let (title, text) = (format!("Step {}", i + 1), format!("tap \"Button {i}\""));
                FilmFrame { path, shot: String::new(), title, text, ms: 1_000 + u32::from(i) }
            })
            .collect();
        let until = Instant::now() + FILM_LIMIT;
        let film = |workers: usize| {
            let out = dir.path().join(format!("{workers}.mov"));
            draw_film(&frames, &out, until, workers).expect("drawn");
            fs::read(out).expect("a film")
        };
        assert!(film(MAX_WORKERS) == film(1), "the same pictures in the same order, byte for byte");

        // Out of time, or with a picture that can't be read: no film, and nothing left behind.
        let out = dir.path().join("none.mov");
        assert!(draw_film(&frames, &out, Instant::now(), MAX_WORKERS).is_none() && !out.exists());
        fs::write(&frames[2].path, b"no picture").expect("written");
        assert!(draw_film(&frames, &out, until, MAX_WORKERS).is_none() && !out.exists());
    }
}
