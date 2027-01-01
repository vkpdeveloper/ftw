//! Shows the phone's screen or camera as it comes: every picture is on its way to the screen the
//! moment it is decoded, and when they come faster than they can be shown, the newest wins.

use std::collections::VecDeque;
use std::sync::{Arc, Condvar, Mutex, MutexGuard, PoisonError, Weak};
use std::thread;
use std::time::{Duration, Instant};

use calm_logic_input::lowdelay::low_delay_annex_b;
use rune::native_surface::{ByteFrame, PlaneRecycler};
use rune::{El, Live, NativeSurface, SurfaceFit, el};

use crate::decode::{self, Decoder, KeptPicture, Kind};
use crate::picture::{Nv12, Picture, Turn, View};
use crate::record::Recorder;
use crate::sps;
use crate::unit::{AccessUnit, Assembler, ByteSink, KeyFrameAsker, parameter_sets};

/// With more units than this waiting, the decoder is behind: it starts over from a new key frame.
const MAX_WAITING: usize = 6;
/// With newer units waiting, a picture still goes to the screen when none has for this long.
const SHOW_AT_LEAST_EVERY: Duration = Duration::from_millis(30);
/// Out of sight for this long before decoding rests, so a short look away costs no key frame.
const REST_AFTER: Duration = Duration::from_millis(600);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum VideoEvent {
    /// The picture can't go on without a key frame: ask the phone for one. At most once a second.
    NeedKeyFrame,
    /// The pictures have another size from here on, or their first one. Before any turn.
    Size { width: u32, height: u32 },
    /// A picture went to the screen, with its time on the phone's clock.
    Picture { pts_us: u64 },
}

/// Takes each picture as it goes to the screen, at full size and not turned, on the decoder's thread.
pub type PictureSink = Arc<dyn Fn(&Picture) + Send + Sync>;

/// Counted since the decoder was made.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct VideoStats {
    pub decoded: u64,
    /// Units never decoded: they came before a key frame, or too fast.
    pub dropped: u64,
    /// Decoded, but a newer picture was there already.
    pub skipped: u64,
    /// How long the last picture took to decode, and to decode and hand to the screen.
    pub decode_ms: f64,
    pub show_ms: f64,
    /// Which decoder is at work; empty before the first picture.
    pub decoder: &'static str,
}

/// Decodes one H.264 stream onto a surface, on a thread of its own that ends with it.
pub struct VideoDecoder {
    shared: Arc<Shared>,
}

struct Shared {
    state: Mutex<State>,
    work: Condvar,
    surface: NativeSurface,
    /// Never moves the picture. A window draws again when a `Live` value of its own changes, and does not when
    /// only a surface has a new picture.
    still: Live<[f32; 2]>,
    events: Box<dyn Fn(VideoEvent) + Send + Sync>,
}

#[derive(Default)]
struct State {
    intake: Intake,
    tasks: VecDeque<Task>,
    stats: VideoStats,
    closed: bool,
}

enum Task {
    Read {
        max_long: Option<u32>,
        done: Box<dyn FnOnce(Option<Picture>) + Send>,
    },
    Keep {
        old: Option<KeptPicture>,
        done: Box<dyn FnOnce(Option<KeptPicture>) + Send>,
    },
    Record(Option<Recorder>),
    Turn(Turn),
    /// A new stream: a decoder that failed gets another chance.
    Restart,
}

impl VideoDecoder {
    /// `events` runs on the thread that feeds the decoder or on the decoder's own, and must not wait.
    pub fn new(events: impl Fn(VideoEvent) + Send + Sync + 'static) -> Self {
        Self::with_first(Kind::System, events)
    }

    fn with_first(first: Kind, events: impl Fn(VideoEvent) + Send + Sync + 'static) -> Self {
        let still = Live::new([0.0; 2]);
        let surface = NativeSurface::default();
        let redraw = still.clone();
        surface.set_waker(Arc::new(move || _ = redraw.pulse([0.0; 2], [0.0; 2], Duration::ZERO)));
        let shared = Arc::new(Shared { state: Mutex::default(), work: Condvar::new(), surface, still, events: Box::new(events) });
        let ours = shared.clone();
        let spawned = thread::Builder::new().name("phone video".into()).spawn(move || Worker::new(&ours, first).run());
        if spawned.is_err() {
            shared.lock().closed = true;
        }
        Self { shared }
    }

    /// The pictures, live in the window that draws this, without a view commit for any of them.
    pub fn view(&self, fit: SurfaceFit) -> El {
        el().native_surface(&self.shared.surface, fit).live_offset(&self.shared.still)
    }

    /// One chunk of the phone's stream.
    pub fn chunk(&self, chunk: &[u8]) {
        self.shared.chunk(chunk);
    }

    /// Takes the phone's chunks from any thread, for as long as the decoder lives.
    pub fn sink(&self) -> ByteSink {
        let shared = self.shared.clone();
        Arc::new(move |chunk| shared.chunk(chunk))
    }

    /// One whole access unit, for a stream that does not come in chunks.
    pub fn unit(&self, unit: AccessUnit) {
        self.shared.take([unit]);
    }

    /// A new stream comes next: nothing of the old one matters. Its last picture stays up.
    pub fn restart(&self) {
        let mut state = self.shared.lock();
        state.intake = Intake { unseen: state.intake.unseen, watcher: state.intake.watcher.take(), ..Intake::default() };
        state.tasks.push_back(Task::Restart);
        drop(state);
        self.shared.work.notify_one();
    }

    /// Out of sight for a moment, nothing is decoded and the last picture stays up. Back in sight, a key frame is
    /// asked for at once, so this is only for a phone that sends one when asked, and not while recording.
    pub fn set_seen(&self, seen: bool) {
        let ask = self.shared.lock().intake.set_seen(seen, Instant::now());
        if ask {
            (self.shared.events)(VideoEvent::NeedKeyFrame);
        }
    }

    /// Gives `to` the pictures too, out of sight as well, for as long as the caller holds it. One watches at a time.
    pub fn watch(&self, to: &PictureSink) {
        self.shared.lock().intake.watcher = Some(Arc::downgrade(to));
    }

    /// Turns the picture on screen, and in a recording, from the next moment on.
    pub fn set_turn(&self, turn: Turn) {
        self.shared.task(Task::Turn(turn));
    }

    /// Shows the picture as in a mirror, for a front camera.
    pub fn set_mirrored(&self, mirrored: bool) {
        self.shared.surface.set_mirrored(mirrored);
    }

    /// Records what comes from here on; `None` lets go of the recording, which then needs its `stop`.
    pub fn record(&self, recorder: Option<Recorder>) {
        self.shared.task(Task::Record(recorder));
    }

    /// Reads the picture on screen, not turned: at full size, or no larger than `max_long` on its
    /// long side. `done` runs on the decoder's thread, with `None` before the first picture.
    pub fn picture(&self, max_long: Option<u32>, done: impl FnOnce(Option<Picture>) + Send + 'static) {
        self.shared.task(Task::Read { max_long, done: Box::new(done) });
    }

    /// Keeps the picture on screen, whole and not turned, and leaves its pixels for later: video waits for a read.
    /// The memory of `old` is used again. `done` runs on the decoder's thread, with `None` before the first picture.
    pub fn keep(&self, old: Option<KeptPicture>, done: impl FnOnce(Option<KeptPicture>) + Send + 'static) {
        self.shared.task(Task::Keep { old, done: Box::new(done) });
    }

    pub fn stats(&self) -> VideoStats {
        self.shared.lock().stats
    }
}

impl Drop for VideoDecoder {
    fn drop(&mut self) {
        self.shared.lock().closed = true;
        self.shared.work.notify_one();
    }
}

impl Shared {
    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn task(&self, task: Task) {
        self.lock().tasks.push_back(task);
        self.work.notify_one();
    }

    fn chunk(&self, chunk: &[u8]) {
        let units = self.lock().intake.assembler.push(chunk);
        self.take(units);
    }

    fn take(&self, units: impl IntoIterator<Item = AccessUnit>) {
        for unit in units {
            let mut state = self.lock();
            if state.closed {
                return;
            }
            let State { intake, stats, .. } = &mut *state;
            let ask = intake.admit(unit, Instant::now(), &mut stats.dropped);
            drop(state);
            self.work.notify_one();
            if ask {
                (self.events)(VideoEvent::NeedKeyFrame);
            }
        }
    }
}

/// A unit to decode, with the parameter sets in force. Other sets are a new `Arc`, and need a new decoder.
struct Job {
    unit: AccessUnit,
    sets: Arc<[u8]>,
}

/// What a [`PictureSink`] holds.
type Watcher = dyn Fn(&Picture) + Send + Sync;

/// Decides, unit by unit, what the decoder gets.
struct Intake {
    assembler: Assembler,
    jobs: VecDeque<Job>,
    sets: Option<Arc<[u8]>>,
    /// Pictures build on the ones before, so after a gap nothing decodes until a key frame.
    waiting_for_key: bool,
    asker: KeyFrameAsker,
    /// Since when nobody can see the pictures.
    unseen: Option<Instant>,
    watcher: Option<Weak<Watcher>>,
}

impl Default for Intake {
    fn default() -> Self {
        Self {
            assembler: Assembler::default(),
            jobs: VecDeque::new(),
            sets: None,
            waiting_for_key: true,
            asker: KeyFrameAsker::default(),
            unseen: None,
            watcher: None,
        }
    }
}

impl Intake {
    /// True when the phone should be asked for a key frame.
    fn admit(&mut self, unit: AccessUnit, now: Instant, dropped: &mut u64) -> bool {
        if unit.config {
            let sets = parameter_sets(&unit.data);
            if !sets.is_empty() && self.sets.as_deref() != Some(&sets[..]) {
                self.sets = Some(sets.into());
                self.waiting_for_key = true;
            }
            if !unit.key {
                return false;
            }
        }
        let unseen = self.unseen.is_some_and(|since| now.saturating_duration_since(since) >= REST_AFTER);
        if unseen && self.watcher().is_none() {
            self.waiting_for_key = true;
            return false;
        }
        // The stream always starts with its sets; before them nothing can be decoded or asked for.
        let Some(sets) = &self.sets else { return false };
        if unit.key {
            if self.jobs.len() > MAX_WAITING {
                // What waits would be shown late, and this picture stands on its own.
                *dropped += self.jobs.len() as u64;
                self.jobs.clear();
            }
            self.waiting_for_key = false;
        } else if self.waiting_for_key || self.jobs.len() > MAX_WAITING {
            *dropped += 1;
            self.waiting_for_key = true;
            return self.asker.ask(now);
        }
        self.jobs.push_back(Job { unit, sets: sets.clone() });
        false
    }

    /// True when the phone should be asked for a key frame.
    fn set_seen(&mut self, seen: bool, now: Instant) -> bool {
        if !seen {
            self.unseen = self.unseen.or(Some(now));
            return false;
        }
        let back = self.unseen.take().is_some();
        back && self.waiting_for_key && self.sets.is_some() && self.asker.ask(now)
    }

    fn watcher(&self) -> Option<PictureSink> {
        self.watcher.as_ref()?.upgrade()
    }

    /// A unit failed to decode: only a key frame helps. True when the phone should be asked for one.
    fn failed(&mut self, now: Instant, dropped: &mut u64) -> bool {
        while self.jobs.front().is_some_and(|job| !job.unit.key) {
            self.jobs.pop_front();
            *dropped += 1;
        }
        if !self.jobs.is_empty() {
            return false;
        }
        self.waiting_for_key = true;
        self.asker.ask(now)
    }
}

/// How to open the next decoder. A decoder that never made a picture is not tried the same way again.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Way {
    /// The system's decoder, told that no picture waits for another.
    LowDelay,
    /// The system's decoder with the stream as the phone made it, should it dislike the above.
    AsSent,
    BuiltIn,
}

impl Way {
    fn next(self) -> Self {
        match self {
            Self::LowDelay => Self::AsSent,
            Self::AsSent | Self::BuiltIn => Self::BuiltIn,
        }
    }
}

struct Open {
    decoder: Box<dyn Decoder>,
    sets: Arc<[u8]>,
    made_a_picture: bool,
}

/// Plane buffers on their way back from the screen, so a picture needs no new memory.
#[derive(Default)]
struct Pool(Mutex<Vec<[Vec<u8>; 2]>>);

impl Pool {
    fn lock(&self) -> MutexGuard<'_, Vec<[Vec<u8>; 2]>> {
        self.0.lock().unwrap_or_else(PoisonError::into_inner)
    }
}

impl PlaneRecycler for Pool {
    fn recycle(&self, planes: [Vec<u8>; 2]) {
        let mut pool = self.lock();
        // One in the making, one waiting, one on screen.
        if pool.len() < 3 {
            pool.push(planes);
        }
    }
}

/// The decoder's thread.
struct Worker<'a> {
    shared: &'a Shared,
    first: Way,
    way: Way,
    open: Option<Open>,
    /// The last picture of a decoder that is gone.
    kept: Option<Nv12>,
    size: Option<(u32, u32)>,
    turn: Turn,
    recorder: Option<Recorder>,
    pool: Arc<Pool>,
    frame: u64,
    shown_at: Option<Instant>,
}

impl<'a> Worker<'a> {
    fn new(shared: &'a Shared, first: Kind) -> Self {
        let first = if first == Kind::System { Way::LowDelay } else { Way::BuiltIn };
        Self {
            shared,
            first,
            way: first,
            open: None,
            kept: None,
            size: None,
            turn: Turn::None,
            recorder: None,
            pool: Arc::default(),
            frame: 0,
            shown_at: None,
        }
    }

    fn run(mut self) {
        loop {
            let mut state = self.shared.lock();
            while !state.closed && state.tasks.is_empty() && state.intake.jobs.is_empty() {
                state = self.shared.work.wait(state).unwrap_or_else(PoisonError::into_inner);
            }
            if state.closed {
                return;
            }
            if let Some(task) = state.tasks.pop_front() {
                drop(state);
                self.task(task);
            } else if let Some(job) = state.intake.jobs.pop_front() {
                drop(state);
                self.decode(&job);
            }
        }
    }

    fn task(&mut self, task: Task) {
        match task {
            Task::Read { max_long, done } => {
                let mut picture = None;
                self.look(&mut |view| picture = Some(view.to_rgba(max_long)));
                done(picture);
            }
            Task::Keep { old, done } => done(self.keep(old)),
            Task::Record(recorder) => {
                self.recorder = recorder;
                self.record(None);
            }
            Task::Turn(turn) if turn != self.turn => {
                self.turn = turn;
                self.show();
                self.record(None);
            }
            Task::Turn(_) => {}
            Task::Restart => {
                self.close();
                self.way = self.first;
            }
        }
    }

    fn look(&self, look: &mut dyn FnMut(&View)) {
        match (&self.open, &self.kept) {
            (Some(open), _) if open.made_a_picture => open.decoder.look(look),
            (_, Some(kept)) => look(&kept.view()),
            _ => {}
        }
    }

    fn keep(&self, old: Option<KeptPicture>) -> Option<KeptPicture> {
        #[cfg(target_os = "macos")]
        if let Some(kept) = self.open.as_ref().and_then(|open| open.decoder.kept()) {
            return Some(kept);
        }
        let mut planes = old.map(KeptPicture::into_planes).unwrap_or_default();
        let mut kept = None;
        self.look(&mut |view| kept = Some(KeptPicture::copy(view, std::mem::take(&mut planes))));
        kept
    }

    /// Lets go of the decoder, but not of its last picture.
    fn close(&mut self) {
        if let Some(open) = self.open.take()
            && let Some(picture) = open.decoder.copy()
        {
            self.kept = Some(picture);
        }
    }

    fn decode(&mut self, job: &Job) {
        let started = Instant::now();
        match self.try_decode(job) {
            Ok(false) => {}
            Ok(true) => {
                let decoded = Instant::now();
                self.kept = None;
                let newer = !self.shared.lock().intake.jobs.is_empty();
                let show = !newer || self.shown_at.is_none_or(|at| at.elapsed() >= SHOW_AT_LEAST_EVERY);
                if show {
                    self.announce_size();
                    self.show();
                    self.shown_at = Some(Instant::now());
                }
                let mut state = self.shared.lock();
                let stats = &mut state.stats;
                stats.decoded += 1;
                stats.decode_ms = (decoded - started).as_secs_f64() * 1000.0;
                stats.decoder = self.open.as_ref().map_or("", |open| open.decoder.name());
                if show {
                    stats.show_ms = started.elapsed().as_secs_f64() * 1000.0;
                } else {
                    stats.skipped += 1;
                }
                drop(state);
                if show {
                    (self.shared.events)(VideoEvent::Picture { pts_us: job.unit.pts_us });
                }
                // After the screen, which must not wait for it.
                self.record(Some(&job.unit));
                if show {
                    self.give();
                }
            }
            Err(_) => {
                if self.open.as_ref().is_none_or(|open| !open.made_a_picture) {
                    self.way = self.way.next();
                }
                self.close();
                let mut state = self.shared.lock();
                let State { intake, stats, .. } = &mut *state;
                stats.dropped += 1;
                let ask = intake.failed(Instant::now(), &mut stats.dropped);
                drop(state);
                if ask {
                    (self.shared.events)(VideoEvent::NeedKeyFrame);
                }
            }
        }
    }

    fn try_decode(&mut self, job: &Job) -> Result<bool, String> {
        let unit = &job.unit;
        if self.open.as_ref().is_some_and(|open| !Arc::ptr_eq(&open.sets, &job.sets)) {
            self.close();
        }
        if self.open.is_none() {
            let sps = sps::read(&job.sets).ok_or("a stream no decoder here reads")?;
            let low_delay = low_delay_annex_b(&job.sets);
            let sets = if self.way == Way::LowDelay { &*low_delay } else { &*job.sets };
            let decoder = match self.way {
                Way::BuiltIn => decode::open(Kind::BuiltIn, sets, sps)?,
                // No system decoder at all: the key frame in hand goes to the built-in one.
                Way::LowDelay | Way::AsSent => decode::open(Kind::System, sets, sps).or_else(|_| {
                    self.way = Way::BuiltIn;
                    decode::open(Kind::BuiltIn, sets, sps)
                })?,
            };
            self.open = Some(Open { decoder, sets: job.sets.clone(), made_a_picture: false });
        }
        let Some(open) = &mut self.open else { return Ok(false) };
        let new = if !unit.key {
            open.decoder.decode(&unit.data)?
        } else {
            // A key frame that comes without its sets gets them, as a new decoder needs them.
            let with_sets = if parameter_sets(&unit.data).is_empty() { Some([&job.sets, &unit.data[..]].concat()) } else { None };
            let data = with_sets.as_deref().unwrap_or(&unit.data);
            if self.way == Way::LowDelay { open.decoder.decode(&low_delay_annex_b(data))? } else { open.decoder.decode(data)? }
        };
        open.made_a_picture |= new;
        Ok(new)
    }

    fn announce_size(&mut self) {
        let size = self.open.as_ref().and_then(|open| open.decoder.size());
        if size != self.size
            && let Some((width, height)) = size
        {
            self.size = size;
            (self.shared.events)(VideoEvent::Size { width, height });
        }
    }

    /// Hands the last picture to the screen.
    fn show(&mut self) {
        self.frame += 1;
        #[cfg(target_os = "macos")]
        if let Some(open) = &self.open
            && let Some(buffer) = open.decoder.pixel_buffer()
            && self.shared.surface.push_oriented(buffer, self.frame, self.turn.orient()).is_ok()
        {
            return;
        }
        let mut frame = None;
        let mut planes = self.pool.lock().pop().unwrap_or_default();
        self.look(&mut |view| {
            view.copy_nv12(&mut planes);
            let planes = std::mem::take(&mut planes);
            frame = Some(ByteFrame::new(view.width as u32, view.height as u32, view.color.format(), view.color.info(), planes));
        });
        let Some(frame) = frame else { return };
        // The surface keeps what went wrong (`last_error`); the next picture is a new try.
        let _ = if self.turn == Turn::None {
            self.shared.surface.push_bytes_with_recycler(frame, self.frame, self.pool.clone())
        } else {
            self.shared.surface.push_bytes_oriented(frame, self.frame, self.turn.orient())
        };
    }

    fn give(&self) {
        let watcher = self.shared.lock().intake.watcher();
        if let Some(to) = watcher {
            self.look(&mut |view| to(&view.to_rgba(None)));
        }
    }

    fn record(&self, unit: Option<&AccessUnit>) {
        let (Some(recorder), Some(open)) = (&self.recorder, &self.open) else { return };
        if open.made_a_picture && recorder.picture(unit, &open.sets, self.turn, &*open.decoder) {
            let ask = self.shared.lock().intake.asker.ask(Instant::now());
            if ask {
                (self.shared.events)(VideoEvent::NeedKeyFrame);
            }
        }
    }
}

#[cfg(test)]
mod tests;
