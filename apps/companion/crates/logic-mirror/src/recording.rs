//! Recording the phone screen's picture to a video: what it is saved as, how each picture is fitted
//! in it, and what the window shows while it runs.

use calm_types::Millis;
use calm_types::bridge::RecordingExt;

use crate::frame::{Rect, Size, Turn};
use crate::summary::elapsed_words;
use crate::util::{LocalTime, round};

/// Enough for a sharp phone screen, text and all, at a size that stays easy to share.
pub const VIDEO_BITRATE: u32 = 8_000_000;
pub const AUDIO_BITRATE: u32 = 128_000;
/// The most frames a second it takes; the phone sends fewer when little moves.
pub const MAX_FPS: u32 = 60;
/// It is written in parts this long, so a long one never sits in memory.
pub const PART_MS: Millis = 1000;
/// A part bigger than this is not a part of a recording.
pub const MAX_PART: usize = 64 * 1024 * 1024;

/// A container with its codecs.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RecordingType {
    pub mime: &'static str,
    pub ext: RecordingExt,
    /// It carries the phone's sound too.
    pub audio: bool,
}

/// MP4 with H.264 first, as every player opens it; WebM when that can't be recorded.
const TYPES: [RecordingType; 8] = {
    const fn of(mime: &'static str, ext: RecordingExt, audio: bool) -> RecordingType {
        RecordingType { mime, ext, audio }
    }
    [
        of("video/mp4;codecs=avc1,mp4a.40.2", RecordingExt::Mp4, true),
        of("video/mp4;codecs=avc1,opus", RecordingExt::Mp4, true),
        of("video/webm;codecs=vp9,opus", RecordingExt::Webm, true),
        of("video/webm;codecs=vp8,opus", RecordingExt::Webm, true),
        of("video/mp4;codecs=avc1", RecordingExt::Mp4, false),
        of("video/webm;codecs=vp9", RecordingExt::Webm, false),
        of("video/webm;codecs=vp8", RecordingExt::Webm, false),
        of("video/webm", RecordingExt::Webm, false),
    ]
};

/// The best type this computer can record. With `audio`, one that carries sound if there is any.
pub fn pick_type(supported: impl Fn(RecordingType) -> bool, audio: bool) -> Option<RecordingType> {
    TYPES.into_iter().filter(|t| audio || !t.audio).find(|&t| supported(t))
}

/// "Phone screen 2026-12-12 at 17.05.32.mp4", named like screenshots, by when it started.
pub fn recording_name(at: LocalTime, ext: RecordingExt) -> String {
    format!("Phone screen {}.{ext}", at.file_stamp())
}

/// The video's size for a picture shown at `shown`: the same shape, its long side 960 to 1920, so a
/// small window still records clearly, and both sides even as encoders need. It stays this size for
/// the whole recording. An unknown size is a common phone shape.
pub fn record_size(shown: Size) -> Size {
    let or = |side: f64, usual| if side > 0.0 { side } else { usual };
    let (w, h) = (or(shown.width, 1080.0), or(shown.height, 2400.0));
    let long = w.max(h);
    let k = long.clamp(960.0, 1920.0) / long;
    let even = |side: f64| (round(side * k / 2.0) * 2.0).max(2.0);
    Size::new(even(w), even(h))
}

/// How a decoded picture is drawn into the video.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct RecordDraw {
    /// Where the picture lands: as large as fits, centred. The rest is black.
    pub to: Rect,
    /// The picture's own size there before it is turned round `to`'s middle.
    pub size: Size,
    pub turn: Turn,
    /// There are bars to paint black first, as the phone turned since the recording started.
    pub bars: bool,
}

/// Fits a picture of `frame` size, turned as the window shows it, into the `video`.
pub fn record_draw(frame: Size, turn: Turn, video: Size) -> RecordDraw {
    let shown = turn.shown(frame);
    let k = (video.width / shown.width).min(video.height / shown.height);
    let fitted = if shown.width > 0.0 && shown.height > 0.0 { Size::new(shown.width * k, shown.height * k) } else { video };
    let to = Rect::new((video.width - fitted.width) / 2.0, (video.height - fitted.height) / 2.0, fitted.width, fitted.height);
    RecordDraw { to, size: turn.shown(fitted), turn, bars: to.x > 0.5 || to.y > 0.5 }
}

/// What the window says when it can't record or save.
pub const CANT_SAVE: &str = "The recording could not be saved.";
pub const CANT_RECORD: &str = "Video recording is not available on this computer.";
pub const CANT_START: &str = "The recording could not start.";

/// How long the note with [`saved_note`] and its Show button stays.
const SAVED_MS: Millis = 6000;

/// "Saved to Downloads/CalmOS".
pub fn saved_note(folder: &str) -> String {
    format!("Saved to {folder}")
}

/// What the timer above the phone is called for screen readers.
pub fn badge_label(elapsed: Millis) -> String {
    format!("Recording, {}. Stop recording", elapsed_words(elapsed))
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
enum Phase {
    #[default]
    Idle,
    Starting,
    On {
        since: Millis,
    },
    Saving {
        closing: bool,
    },
}

/// What to do for a recording.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RecordStep {
    /// Pick a type, open the file and start the recorder, then call [`Recording::started`] or
    /// [`Recording::failed`].
    Start,
    /// Stop the recorder and save the file, then call [`Recording::saved`]. `closing`: the window is
    /// going, so the host says it was saved instead.
    Stop { closing: bool },
}

/// One recording at a time: started and stopped from the menu, its shortcut, or the timer above the
/// phone, and saved by itself when the share ends or the window closes.
#[derive(Clone, Debug, Default)]
pub struct Recording {
    phase: Phase,
    /// The folder the last one went to, until this time.
    note: Option<(String, Millis)>,
}

impl Recording {
    /// The person asked to start or stop. It starts only on a live share with a picture.
    pub fn toggle(&mut self, live: bool, frame: Size) -> Option<RecordStep> {
        if let stop @ Some(_) = self.stop(false) {
            return stop;
        }
        let ready = self.phase == Phase::Idle && live && frame.short() >= 2.0;
        ready.then(|| {
            self.phase = Phase::Starting;
            RecordStep::Start
        })
    }

    /// The share ended, the recorder broke, or the window is `closing`.
    pub fn stop(&mut self, closing: bool) -> Option<RecordStep> {
        matches!(self.phase, Phase::On { .. }).then(|| {
            self.phase = Phase::Saving { closing };
            RecordStep::Stop { closing }
        })
    }

    /// The recorder runs. False when the share ended meanwhile: throw the file away.
    pub fn started(&mut self, live: bool, now: Millis) -> bool {
        self.phase = if live { Phase::On { since: now } } else { Phase::Idle };
        if live {
            self.note = None;
        }
        live
    }

    /// It could not start; the window says why ([`CANT_RECORD`] or [`CANT_START`]).
    pub fn failed(&mut self) {
        self.phase = Phase::Idle;
    }

    /// Saved in `folder`, or not. The words to say, when there are any.
    pub fn saved(&mut self, folder: Option<String>, now: Millis) -> Option<&'static str> {
        let closing = std::mem::take(&mut self.phase) == Phase::Saving { closing: true };
        self.note = folder.filter(|_| !closing).map(|folder| (folder, now + SAVED_MS));
        (self.note.is_none() && !closing).then_some(CANT_SAVE)
    }

    /// How long it has run, while it does. Drawn again twice a second.
    pub fn elapsed(&self, now: Millis) -> Option<Millis> {
        match self.phase {
            Phase::On { since } => Some(now - since),
            _ => None,
        }
    }

    /// The folder of the last recording, while its note shows.
    pub fn note(&self, now: Millis) -> Option<&str> {
        self.note.as_ref().filter(|(_, until)| now < *until).map(|(folder, _)| folder.as_str())
    }

    /// When the note goes.
    pub fn note_until(&self) -> Option<Millis> {
        self.note.as_ref().map(|(_, until)| *until)
    }

    /// Show was pressed.
    pub fn close_note(&mut self) {
        self.note = None;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const PICTURE: Size = Size::new(1080.0, 2400.0);

    #[test]
    fn is_named_like_a_screenshot() {
        let at = LocalTime { year: 2026, month: 1, day: 3, hour: 9, minute: 0, second: 7 };
        assert_eq!(recording_name(at, RecordingExt::Webm), "Phone screen 2026-01-03 at 09.00.07.webm");
    }

    #[test]
    fn mp4_first_with_sound_when_asked_and_possible() {
        for (supported, audio, picked) in [
            (&["mp4", "webm"][..], false, Some("video/mp4;codecs=avc1")),
            (&["vp9", "vp8"], false, Some("video/webm;codecs=vp9")),
            (&["mp4", "webm"], true, Some("video/mp4;codecs=avc1,mp4a.40.2")),
            (&["vp9,opus", "codecs=avc1"], true, Some("video/mp4;codecs=avc1,mp4a.40.2")),
            (&["avc1,opus"], true, Some("video/mp4;codecs=avc1,opus")),
            // Never a type with sound when none is asked for.
            (&["avc1,opus"], false, None),
            (&[], true, None),
        ] {
            let pick = pick_type(|t| supported.iter().any(|s| t.mime.contains(s)), audio);
            assert_eq!(pick.map(|t| t.mime), picked, "{supported:?} {audio}");
        }
        // Without sound when no type carries it.
        assert_eq!(pick_type(|t| !t.audio, true).map(|t| t.mime), Some("video/mp4;codecs=avc1"));
    }

    #[test]
    fn the_video_keeps_the_shape_with_even_sides() {
        for ((w, h), (width, height)) in [
            ((1080.0, 2400.0), (864.0, 1920.0)),
            ((2400.0, 1080.0), (1920.0, 864.0)),
            ((300.0, 667.0), (432.0, 960.0)),
            ((721.0, 1601.0), (722.0, 1602.0)),
            ((0.0, 0.0), (864.0, 1920.0)),
        ] {
            assert_eq!(record_size(Size::new(w, h)), Size::new(width, height));
        }
    }

    #[test]
    fn a_phone_that_turned_sits_in_the_middle_between_bars() {
        let video = Size::new(864.0, 1920.0);
        let same = record_draw(PICTURE, Turn::None, video);
        assert_eq!((same.to, same.size, same.bars), (Rect::new(0.0, 0.0, 864.0, 1920.0), video, false));
        let wide = record_draw(Size::new(2400.0, 1080.0), Turn::None, video);
        assert!(wide.bars && wide.to.x == 0.0 && wide.to.width == 864.0);
        assert!((wide.to.height - 388.8).abs() < 1e-9 && (wide.to.y - (1920.0 - 388.8) / 2.0).abs() < 1e-9);
        // Turned by hand, a wide picture stands up and fills the video again.
        let turned = record_draw(Size::new(2400.0, 1080.0), Turn::Quarter, video);
        assert_eq!((turned.to.size(), turned.size, turned.bars), (video, Size::new(1920.0, 864.0), false));
        assert_eq!(record_draw(Size::new(0.0, 0.0), Turn::None, video).to.size(), video);
    }

    #[test]
    fn a_recording_from_start_to_its_note() {
        let mut r = Recording::default();
        assert_eq!(r.toggle(false, PICTURE), None);
        assert_eq!(r.toggle(true, Size::new(0.0, 0.0)), None);
        assert_eq!(r.toggle(true, PICTURE), Some(RecordStep::Start));
        // One thing at a time.
        assert_eq!(r.toggle(true, PICTURE), None);
        assert!(r.started(true, 1000));
        assert_eq!(r.elapsed(3500), Some(2500));
        assert_eq!(r.toggle(true, PICTURE), Some(RecordStep::Stop { closing: false }));
        assert_eq!((r.elapsed(3500), r.toggle(true, PICTURE), r.stop(true)), (None, None, None));
        assert_eq!(r.saved(Some("Downloads/CalmOS".into()), 4000), None);
        assert_eq!((r.note(9_999), r.note(10_000), r.note_until()), (Some("Downloads/CalmOS"), None, Some(10_000)));
        // The next one takes its place.
        r.toggle(true, PICTURE);
        r.started(true, 5000);
        assert_eq!(r.note(5000), None);
        assert_eq!(r.stop(false), Some(RecordStep::Stop { closing: false }));
        assert_eq!(r.saved(None, 6000), Some(CANT_SAVE));
    }

    #[test]
    fn nothing_is_said_by_a_window_that_is_closing_or_a_share_that_ended_first() {
        let mut r = Recording::default();
        r.toggle(true, PICTURE);
        assert!(!r.started(false, 0));
        assert_eq!((r.elapsed(0), r.stop(false)), (None, None));
        r.toggle(true, PICTURE);
        r.started(true, 0);
        assert_eq!(r.stop(true), Some(RecordStep::Stop { closing: true }));
        assert_eq!((r.saved(None, 10), r.note(10)), (None, None));
    }
}
