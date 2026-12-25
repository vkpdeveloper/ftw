//! Records the phone's screen, and its sound, to MP4.
//!
//! What the phone sends is copied as it is, so recording costs next to nothing and loses nothing.
//! That needs pictures of one shape from a key frame on. The rest is encoded here: the picture on
//! screen when recording starts, until a key frame comes, and pictures of another shape. The video
//! keeps the size it started with; a softer or sharper stream is scaled to it, and a phone that
//! turns is fitted inside, with dark bars.

pub(crate) mod encode;
mod mp4;

use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::mpsc::{Receiver, RecvTimeoutError, Sender, channel};
use std::sync::{Arc, Mutex, PoisonError};
use std::thread;
use std::time::{Duration, Instant};

use encode::PictureEncoder;
pub use mp4::SoundFormat;
use mp4::{AAC_FRAME, Header, Muxer, Run, Sample, VIDEO_RATE, sample_data, silent_frame};

use crate::decode::Decoder;
use crate::picture::{Color, Nv12, Turn};
use crate::unit::AccessUnit;

/// The file comes in parts this long, so a long one never sits in memory.
const PART: Duration = Duration::from_secs(1);
/// Pictures waiting to be encoded past this are left out, rather than fall further behind.
const MAX_WAITING: usize = 3;
/// Times from the phone further than this from the clock here have started over.
const CLOCK_SLIP_US: i64 = 1_000_000;

/// A recording under way. Give it to [`VideoDecoder::record`](crate::VideoDecoder::record), and to
/// [`AudioPlayer::record`](crate::AudioPlayer::record) for sound. Clones are the same recording.
#[derive(Clone)]
pub struct Recorder {
    shared: Arc<Shared>,
}

struct Shared {
    /// `None` once stopped.
    writer: Mutex<Option<Sender<Message>>>,
    feed: Mutex<Feed>,
    healthy: AtomicBool,
    waiting: AtomicUsize,
}

/// What the next picture is compared with.
#[derive(Default)]
struct Feed {
    /// The size and turn the recording started with.
    base: Option<((usize, usize), Turn)>,
    copying: bool,
}

enum Message {
    Start {
        sets: Arc<[u8]>,
        picture: Nv12,
        turn: Turn,
        at: Instant,
    },
    /// A unit as the phone sent it, the first one a key frame.
    Unit {
        data: Vec<u8>,
        key: bool,
        pts_us: u64,
        at: Instant,
    },
    /// A picture to encode, turned from how the recording started.
    Picture {
        picture: Nv12,
        turn: Turn,
        pts_us: Option<u64>,
        at: Instant,
    },
    Sound {
        data: Vec<u8>,
        pts_us: u64,
        at: Instant,
    },
    Stop {
        at: Instant,
        done: Box<dyn FnOnce(bool) + Send>,
    },
}

impl Recorder {
    /// Starts a recording. It begins with the first picture it is given; `sound` is what the phone
    /// sends when there is any, as sound that starts later is for the next recording.
    ///
    /// `sink` gets the file in order, about a part a second, on a thread of its own where it may
    /// wait. When it returns false, or the recording fails, `on_fail` runs once and no more comes.
    pub fn start(
        sound: Option<SoundFormat>,
        sink: impl FnMut(Vec<u8>) -> bool + Send + 'static,
        on_fail: impl FnOnce() + Send + 'static,
    ) -> Self {
        let (sender, messages) = channel();
        let shared = Arc::new(Shared {
            writer: Mutex::new(Some(sender)),
            feed: Mutex::default(),
            healthy: AtomicBool::new(true),
            waiting: AtomicUsize::new(0),
        });
        let ours = shared.clone();
        let run = move || {
            let failed = || {
                ours.healthy.store(false, Ordering::Relaxed);
                on_fail();
            };
            write(&messages, sound, sink, &ours.waiting, failed);
        };
        if thread::Builder::new().name("recording".into()).spawn(run).is_err() {
            shared.healthy.store(false, Ordering::Relaxed);
        }
        Self { shared }
    }

    /// Whether everything so far was written.
    pub fn healthy(&self) -> bool {
        self.shared.healthy.load(Ordering::Relaxed)
    }

    /// Ends the recording. `done` runs once the last part is written, with whether the file is whole.
    pub fn stop(&self, done: impl FnOnce(bool) + Send + 'static) {
        let writer = lock(&self.shared.writer).take();
        let stop = Message::Stop { at: Instant::now(), done: Box::new(done) };
        // The writer is gone after a failure, and after an earlier stop.
        let unheard = match writer {
            Some(writer) => writer.send(stop).err().map(|error| error.0),
            None => Some(stop),
        };
        if let Some(Message::Stop { done, .. }) = unheard {
            done(false);
        }
    }

    /// The picture `decoder` now shows, and the unit it came from unless it was there already.
    /// True when a key frame would let the recording copy again.
    pub(crate) fn picture(&self, unit: Option<&AccessUnit>, sets: &Arc<[u8]>, turn: Turn, decoder: &dyn Decoder) -> bool {
        let at = Instant::now();
        let mut size = None;
        decoder.look(&mut |view| size = Some((view.width, view.height)));
        let Some(size) = size else { return false };
        let mut feed = lock(&self.shared.feed);
        let Some(base) = feed.base else {
            if let Some(picture) = decoder.copy() {
                feed.base = Some((size, turn));
                self.send(Message::Start { sets: sets.clone(), picture, turn, at });
            }
            return true;
        };
        let fits = base == (size, turn);
        if let Some(unit) = unit
            && fits
            && (feed.copying || unit.key)
        {
            feed.copying = true;
            // The unit's own sets when it has them: a stream may start over with others of the same size.
            let data = sample_data(&unit.data, unit.key, sets);
            self.send(Message::Unit { data, key: unit.key, pts_us: unit.pts_us, at });
            return false;
        }
        feed.copying = false;
        if self.shared.waiting.load(Ordering::Relaxed) < MAX_WAITING
            && let Some(picture) = decoder.copy()
        {
            self.shared.waiting.fetch_add(1, Ordering::Relaxed);
            self.send(Message::Picture { picture, turn: turn.since(base.1), pts_us: unit.map(|unit| unit.pts_us), at });
        }
        fits
    }

    /// One AAC frame, with its time on the same clock as the pictures.
    pub(crate) fn sound(&self, unit: &AccessUnit) {
        self.send(Message::Sound { data: unit.data.clone(), pts_us: unit.pts_us, at: Instant::now() });
    }

    fn send(&self, message: Message) {
        if let Some(writer) = &*lock(&self.shared.writer) {
            // After a failure nobody listens, and nothing is owed.
            let _ = writer.send(message);
        }
    }
}

fn lock<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The recording's thread: from the first picture to the stop.
fn write(
    messages: &Receiver<Message>,
    sound: Option<SoundFormat>,
    mut sink: impl FnMut(Vec<u8>) -> bool,
    waiting: &AtomicUsize,
    failed: impl FnOnce(),
) {
    let mut file: Option<File> = None;
    loop {
        let wait = file.as_ref().map_or(PART, File::until_part);
        let message = match messages.recv_timeout(wait) {
            Ok(message) => Some(message),
            Err(RecvTimeoutError::Timeout) => None,
            Err(RecvTimeoutError::Disconnected) => return,
        };
        let mut done = None;
        let result = match (message, &mut file) {
            (Some(Message::Start { sets, picture, turn, at }), None) => {
                File::start(&sets, &picture, turn, sound.clone(), at).map(|(started, header)| {
                    file = Some(started);
                    header
                })
            }
            (Some(Message::Unit { data, key, pts_us, at }), Some(file)) => {
                let time = file.clock.at(Some(pts_us), at);
                Ok(file.add(COPIED, data, key, time))
            }
            (Some(Message::Picture { picture, turn, pts_us, at }), Some(file)) => {
                waiting.fetch_sub(1, Ordering::Relaxed);
                file.encode(&picture, turn, pts_us, at)
            }
            (Some(Message::Sound { data, pts_us, at }), Some(file)) => {
                file.add_sound(data, pts_us, at);
                Ok(Vec::new())
            }
            (Some(Message::Stop { at, done: tell }), file) => {
                done = Some(tell);
                Ok(file.as_mut().map(|file| file.end(at)).unwrap_or_default())
            }
            _ => Ok(Vec::new()),
        };
        let mut result = result;
        if let (Ok(out), Some(file), None) = (&mut result, &mut file, &done)
            && file.until_part().is_zero()
        {
            out.extend(file.part());
        }
        let whole = result.is_ok_and(|out| out.is_empty() || sink(out));
        if !whole {
            failed();
            if let Some(done) = done {
                done(false);
            }
            return;
        }
        if let Some(done) = done {
            return done(true);
        }
    }
}

/// Which of the file's two sample descriptions a picture goes by.
const COPIED: usize = 0;
const ENCODED: usize = 1;

struct File {
    muxer: Muxer,
    clock: Clock,
    encoder: PictureEncoder,
    sets: Arc<[u8]>,
    /// The last picture, until the next says how long it was shown.
    held: Option<(Sample, u64)>,
    video: Run,
    sound: Option<(SoundFormat, Run)>,
    last_part: Instant,
}

impl File {
    fn start(sets: &Arc<[u8]>, picture: &Nv12, turn: Turn, sound: Option<SoundFormat>, at: Instant) -> Result<(Self, Vec<u8>), String> {
        let color: Color = picture.color;
        let mut encoder = PictureEncoder::open(picture.width, picture.height, color)?;
        let (first, key) = encoder.encode(picture, Turn::None, true, 0)?;
        let mut muxer = Muxer::default();
        let header =
            Header { width: picture.width as u32, height: picture.height as u32, turn, color, sets: [sets, &first], sound: sound.as_ref() };
        let header = muxer.header(&header).ok_or("no parameter sets")?;
        let own_sets = crate::unit::parameter_sets(&first);
        let mut file = Self {
            muxer,
            clock: Clock { start: at, offset: None },
            encoder,
            sets: own_sets.into(),
            held: None,
            video: Run::default(),
            sound: sound.map(|format| (format, Run::default())),
            last_part: at,
        };
        let data = sample_data(&first, key, &file.sets);
        file.add(ENCODED, data, key, 0);
        Ok((file, header))
    }

    fn until_part(&self) -> Duration {
        PART.saturating_sub(self.last_part.elapsed())
    }

    fn encode(&mut self, picture: &Nv12, turn: Turn, pts_us: Option<u64>, at: Instant) -> Result<Vec<u8>, String> {
        let time = self.clock.at(pts_us, at);
        // After a copied stretch the encoder's last picture is not the one before this.
        let (unit, key) = self.encoder.encode(picture, turn, self.video.entry != ENCODED, time)?;
        if unit.is_empty() {
            return Ok(Vec::new());
        }
        let data = sample_data(&unit, key, &self.sets);
        Ok(self.add(ENCODED, data, key, time))
    }

    /// Adds a picture shown from `time_us` on. What it returns goes to the file: a part has pictures of one kind.
    fn add(&mut self, entry: usize, data: Vec<u8>, key: bool, time_us: u64) -> Vec<u8> {
        let mut time = time_us * VIDEO_RATE / 1_000_000;
        if let Some((mut sample, since)) = self.held.take() {
            time = time.max(since + 1);
            sample.duration = (time - since) as u32;
            self.video.samples.push(sample);
        }
        let out = if entry == self.video.entry || self.video.samples.is_empty() { Vec::new() } else { self.part() };
        if self.video.samples.is_empty() {
            self.video.start = time;
        }
        self.video.entry = entry;
        self.held = Some((Sample { data, duration: 0, key }, time));
        out
    }

    fn add_sound(&mut self, data: Vec<u8>, pts_us: u64, at: Instant) {
        let Some((format, run)) = &mut self.sound else { return };
        let rate = u64::from(format.rate);
        let time = self.clock.at(Some(pts_us), at) * rate / 1_000_000;
        let end = run.start + run.samples.len() as u64 * AAC_FRAME;
        // From before the recording, or from before a clock that started over.
        if time + rate / 5 < end {
            return;
        }
        let sample = |data| Sample { data, duration: AAC_FRAME as u32, key: true };
        // The phone sends nothing while it is silent. A frame's worth either way is only jitter.
        let missing = time.saturating_sub(end) / AAC_FRAME;
        if missing >= 2 {
            run.samples.extend((0..missing).map(|_| sample(silent_frame(format.channels).to_vec())));
        }
        run.samples.push(sample(data));
    }

    /// Everything so far but the picture still showing.
    fn part(&mut self) -> Vec<u8> {
        self.last_part = Instant::now();
        let video = std::mem::take(&mut self.video);
        self.video.entry = video.entry;
        self.video.start = self.held.as_ref().map_or(0, |(_, since)| *since);
        let mut sound = Run::default();
        if let Some((_, run)) = &mut self.sound {
            let next = run.start + run.samples.len() as u64 * AAC_FRAME;
            sound = std::mem::replace(run, Run { start: next, ..Run::default() });
        }
        if video.samples.is_empty() && sound.samples.is_empty() { Vec::new() } else { self.muxer.part(&video, &sound) }
    }

    /// The last picture holds until the end.
    fn end(&mut self, at: Instant) -> Vec<u8> {
        if let Some((mut sample, since)) = self.held.take() {
            let end = self.clock.at(None, at) * VIDEO_RATE / 1_000_000;
            sample.duration = end.saturating_sub(since).max(VIDEO_RATE / 60) as u32;
            self.video.samples.push(sample);
        }
        let mut out = self.part();
        out.extend(self.muxer.end());
        out
    }
}

/// Places the phone's times on the recording's: microseconds since it started.
struct Clock {
    start: Instant,
    /// What to add to a time from the phone.
    offset: Option<i64>,
}

impl Clock {
    fn at(&mut self, pts_us: Option<u64>, at: Instant) -> u64 {
        let now = at.saturating_duration_since(self.start).as_micros() as i64;
        let Some(pts) = pts_us.map(|pts| pts as i64) else { return now as u64 };
        let offset = match self.offset {
            Some(offset) if (pts + offset - now).abs() <= CLOCK_SLIP_US => offset,
            _ => *self.offset.insert(now - pts),
        };
        (pts + offset).max(0) as u64
    }
}

#[cfg(test)]
mod tests;
