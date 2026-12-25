//! A run's step film: the screenshots its steps carried, one after another, each captioned with its step, so a person
//! can watch what the agent did. It is film.mov (see `filmmaker`); where that can't be made, film.html, a flip-book
//! of the same pictures.

use std::path::{Path, PathBuf};

use calm_logic::textmatch::utf16_prefix;
use calm_types::Millis;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use crate::port::DevHost;
use crate::report::{DevReport, DevStep, Verdict};

/// What dev_start's record asks for: nothing, the step film, or a video of the screen (for now the step film too).
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum RecordMode {
    #[default]
    Off,
    Steps,
    Video,
}

const FRAME_MS: u32 = 1_000;
/// The last picture stays a little longer, so the film doesn't end on a blink.
const LAST_MS: u32 = 2_000;
/// The most pictures one film takes; a longer run keeps its first and last and an even spread between.
const MAX_FRAMES: usize = 300;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct FilmFrame {
    /// The screenshot, an absolute path.
    pub path: PathBuf,
    /// The same, relative to the run folder.
    pub shot: String,
    /// "Step 3 of 12 · 0:07".
    pub title: String,
    /// What the step did: `tap "Sign in" (failed)`.
    pub text: String,
    pub ms: u32,
}

/// Minutes and seconds since `start`, as 1:07.
pub fn clock(start: Millis, at: Millis) -> String {
    let seconds = (at - start).max(0) / 1000;
    format!("{}:{:02}", seconds / 60, seconds % 60)
}

/// A step's arguments in a line: the words a person looks for first, else the JSON, cut.
fn args_text(args: &Map<String, Value>) -> String {
    if args.is_empty() {
        return String::new();
    }
    let words = ["text", "app", "what", "name", "query", "url"].iter().find_map(|key| args.get(*key)?.as_str().filter(|s| !s.is_empty()));
    let line = words.map_or_else(|| Value::from(args.clone()).to_string(), |words| format!("\"{words}\""));
    if line.encode_utf16().count() > 90 { format!("{}…", utf16_prefix(&line, 89)) } else { line }
}

/// The title and text under a step's picture.
fn step_caption(step: &DevStep, index: usize, total: usize, started: Millis) -> (String, String) {
    let args = args_text(&step.args);
    let space = if args.is_empty() { "" } else { " " };
    let failed = if step.ok { "" } else { " (failed)" };
    (format!("Step {} of {total} · {}", index + 1, clock(started, step.at)), format!("{}{space}{args}{failed}", step.tool))
}

/// `items` cut to at most `max` (2 or more), keeping the first and the last and an even spread between.
fn spread<T: Clone>(items: Vec<T>, max: usize) -> Vec<T> {
    if items.len() <= max {
        return items;
    }
    let (last, steps) = (items.len() - 1, max - 1);
    (0..max).map(|i| items[(2 * i * last + steps) / (2 * steps)].clone()).collect()
}

/// The film's pictures, in the order the steps happened: every screenshot each step carried, with that step's caption.
/// Screenshots no longer on disk are left out.
pub fn film_frames(report: &DevReport, dir: &Path) -> Vec<FilmFrame> {
    let mut frames = Vec::new();
    for (i, step) in report.steps.iter().enumerate() {
        let (title, text) = step_caption(step, i, report.steps.len(), report.started_at);
        for shot in &step.shots {
            let path = dir.join(shot);
            if path.exists() {
                frames.push(FilmFrame { path, shot: shot.clone(), title: title.clone(), text: text.clone(), ms: FRAME_MS });
            }
        }
    }
    let mut kept = spread(frames, MAX_FRAMES);
    if let Some(last) = kept.last_mut() {
        last.ms = LAST_MS;
    }
    kept
}

/// The film's long side at most, in px, as the phone's own recordings.
const LONG_MAX: f64 = 720.;
/// The film is never narrower than this, so its captions have room; a narrow screen gets bars at its sides.
const MIN_WIDTH: u32 = 540;
/// The caption band under the picture.
const BAND: u32 = 76;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct FilmLayout {
    pub width: u32,
    pub height: u32,
    /// The screen's picture goes at the top of the frame, centred.
    pub pic_width: u32,
    pub pic_height: u32,
}

/// The film's frame for screenshots of this size: the picture scaled to 720 on its long side at most, the caption band
/// under it, every side even. A phone's usual screen when the size isn't known.
pub fn film_layout(size: Option<(u32, u32)>) -> FilmLayout {
    let (width, height) = size.filter(|(w, h)| *w > 0 && *h > 0).unwrap_or((1080, 2400));
    let (width, height) = (f64::from(width), f64::from(height));
    let scale = (LONG_MAX / width.max(height)).min(1.);
    let even = |side: f64| (((side * scale / 2.).round() * 2.) as u32).max(2);
    let (pic_width, pic_height) = (even(width), even(height));
    FilmLayout { width: pic_width.max(MIN_WIDTH), height: pic_height + BAND, pic_width, pic_height }
}

fn escape(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars() {
        if matches!(c, '&' | '<' | '>' | '"' | '\'') {
            out.push_str(&format!("&#{};", c as u32));
        } else {
            out.push(c);
        }
    }
    out
}

/// film.html: the pictures as a flip-book, beside their screenshots: plays by itself, arrows and space to step.
pub fn flip_book(frames: &[FilmFrame], heading: &str) -> String {
    #[derive(Serialize)]
    struct Page<'a> {
        src: &'a str,
        title: &'a str,
        text: &'a str,
        ms: u32,
    }
    let pages: Vec<_> = frames.iter().map(|f| Page { src: &f.shot, title: &f.title, text: &f.text, ms: f.ms }).collect();
    let data = serde_json::to_string(&pages).expect("text and numbers always serialize").replace('<', "\\u003c");
    // The heading first: the pictures' captions may hold anything, the marks too.
    include_str!("flipbook.html").replace("{{heading}}", &escape(heading)).replacen("{{frames}}", &data, 1)
}

/// What became of a run's film.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct Film {
    /// The film, relative to the run folder, when one was made.
    pub file: Option<&'static str>,
    pub frames: usize,
    /// What the answer says about it, when something is worth saying.
    pub note: Option<String>,
}

/// Writes the run's film when it gets one: asked for with `record`, or a failed run, and only with screenshots to
/// show. A film that can't be made never fails the run's finish; the note says why.
pub async fn write_film(host: &dyn DevHost, report: &DevReport, dir: &Path, record: RecordMode) -> Film {
    let frames = film_frames(report, dir);
    let asked = record != RecordMode::Off;
    if frames.is_empty() || !(asked || report.verdict == Verdict::Fail) {
        return Film { note: asked.then(|| "No film: the run took no screenshots.".into()), ..Film::default() };
    }
    let count = frames.len();
    if host.make_film(frames.clone(), dir.join("film.mov")).await {
        return Film { file: Some("film.mov"), frames: count, note: None };
    }
    let heading = format!("{}: {}, run {}", report.package, report.verdict.upper(), report.run);
    match host.write(&dir.join("film.html"), flip_book(&frames, &heading).as_bytes()) {
        Ok(()) => Film {
            file: Some("film.html"),
            frames: count,
            note: Some("The video film couldn't be made on this computer, so the film is a flip-book that opens in a browser.".into()),
        },
        Err(error) => Film { note: Some(format!("The film couldn't be saved: {error}")), ..Film::default() },
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    fn step(tool: &str, at: Millis, args: Value, ok: bool) -> DevStep {
        let args = args.as_object().cloned().unwrap_or_default();
        DevStep { at, tool: tool.into(), args, ok, text: String::new(), shots: Vec::new() }
    }

    #[test]
    fn captions_say_the_step_and_cut_long_arguments() {
        let caption = |step: DevStep| step_caption(&step, 2, 12, 1_000);
        assert_eq!(
            caption(step("tap", 68_000, json!({ "x": 1, "text": "Sign in" }), false)),
            ("Step 3 of 12 · 1:07".into(), "tap \"Sign in\" (failed)".into())
        );
        assert_eq!(caption(step("back", 1_000, Value::Null, true)).1, "back");
        let long = caption(step("swipe", 1_000, json!({ "from": [1, 2], "speed": "x".repeat(200) }), true)).1;
        assert!(long.starts_with("swipe {\"from\":[1,2],") && long.ends_with('…') && long.chars().count() == 6 + 90, "{long}");
    }

    #[test]
    fn a_long_run_keeps_its_first_and_last_pictures_and_an_even_spread() {
        let kept = spread((0..1000).collect(), MAX_FRAMES);
        assert_eq!((kept.len(), kept[0], kept[MAX_FRAMES - 1]), (MAX_FRAMES, 0, 999));
        assert!(kept.windows(2).all(|two| matches!(two[1] - two[0], 3 | 4)));
        assert_eq!(spread(vec![1, 2, 3], 10), [1, 2, 3]);
    }

    #[test]
    fn the_frame_keeps_the_screens_shape_with_room_for_the_caption() {
        let layout = |width, height, pic_width, pic_height| FilmLayout { width, height, pic_width, pic_height };
        assert_eq!(film_layout(Some((1080, 2400))), layout(540, 796, 324, 720));
        assert_eq!(film_layout(Some((2400, 1080))), layout(720, 400, 720, 324));
        assert_eq!(film_layout(None), film_layout(Some((1080, 2400))));
        let small = film_layout(Some((301, 401)));
        assert!([small.width, small.height, small.pic_width, small.pic_height].iter().all(|side| side % 2 == 0));
    }

    #[test]
    fn the_flip_book_holds_every_picture_and_step_text_cannot_close_its_script() {
        let frame = FilmFrame {
            path: "/r/shots/a.jpg".into(),
            shot: "shots/a.jpg".into(),
            title: "Step 1 of 1 · 0:00".into(),
            text: "tap \"</script>{{heading}}\"".into(),
            ms: 2_000,
        };
        let page = flip_book(&[frame], "a.b: <FAIL>");
        for part in [r#""src":"shots/a.jpg""#, "ArrowRight", "<title>a.b: &#60;FAIL&#62;</title>", "{{heading}}"] {
            assert!(page.contains(part), "{part}");
        }
        assert_eq!(page.matches("</script>").count(), 1);
        assert!(!page.contains("{{frames}}"));
    }
}
