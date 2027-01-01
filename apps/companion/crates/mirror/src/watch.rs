//! What happens to the picture off the UI thread: bytes in, pictures out, and the small reads of them.
//!
//! No picture asks for a view commit. Only what the window shows about the pictures does: the first one, a new
//! size, a black screen, the look of the bar over a blank top, and a timed click while Show delay is on.

use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{SyncSender, sync_channel};
use std::sync::{Arc, Condvar, Mutex, MutexGuard, PoisonError};
use std::thread;
use std::time::{Duration, Instant};

use calm_logic_input::delay::DELAY_WAIT_MS;
use calm_logic_mirror::bar_look::BarLook;
use calm_logic_mirror::diagnostics::MirrorDiagnostics;
use calm_logic_mirror::frame::{Rect, Size};
use calm_logic_mirror::picture::{PictureReader, PictureState, READ_EVERY, ReadPlan};
use calm_media::{KeptPicture, Picture, VideoDecoder, VideoEvent};
use calm_types::Millis;
use calm_types::action::ByteSink;
use calm_ui::state::Later;
use rune::Pixels;

use crate::session;
use crate::state::now;

/// A chunk's data in full; a unit ends with the first chunk that is shorter.
const FULL_CHUNK: usize = 60_000;
const CONFIG: u8 = 2;
const KEY: u8 = 1;

/// The still behind the veil: its long side, how often one is kept.
const STILL_LONG: u32 = 96;
const STILL_EVERY: f64 = 800.0;

/// How long a decoder may take to hand a picture over before a read gives up on it.
const READ_WAIT: Duration = Duration::from_millis(400);

/// The decoder of one share, and what reads its pictures. Dropping it ends its threads.
pub struct Watch {
    pub decoder: Arc<VideoDecoder>,
    shared: Arc<Shared>,
}

struct Shared {
    later: Later,
    /// Tells this decoder's news apart from one of an earlier window.
    visit: u64,
    frames: AtomicU64,
    pictured: AtomicBool,
    timing: AtomicBool,
    /// Until when a timed press waits for its picture, in whole milliseconds.
    press_waits: AtomicU64,
    timed: Mutex<Timed>,
    eyes: Mutex<Eyes>,
    wake: Condvar,
}

/// Kept only while the delay readout shows.
#[derive(Default)]
pub struct Timed {
    pub diag: MirrorDiagnostics,
    /// Stream time and arrival, stream time and drawing, not yet given to the meter.
    pub arrived: Vec<(i64, f64)>,
    pub drawn: Vec<(i64, f64)>,
    units: u64,
    skipped: u64,
    /// What the decoder had counted as the timing began.
    base: (u64, u64),
}

/// What the reader is to look at, and what it saw last.
#[derive(Default)]
struct Eyes {
    look: Look,
    closed: bool,
    /// The last small read, with the count of pictures before it, until a still is made of it.
    small: Option<(u64, Picture)>,
    /// The last good picture, until it has to cover a black one and becomes `kept`.
    good: Option<KeptPicture>,
    kept: Option<Pixels>,
    older: Option<Pixels>,
    newer: Option<Pixels>,
}

/// What of the picture is worth reading now.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Look {
    /// The share is live, on screen, and has a picture.
    pub on: bool,
    /// A status bar may be drawn over the top.
    pub top: bool,
    /// A note covers the screen, so no new still is kept.
    pub veiled: bool,
    pub frame: Size,
}

fn lock<T>(of: &Mutex<T>) -> MutexGuard<'_, T> {
    of.lock().unwrap_or_else(PoisonError::into_inner)
}

impl Watch {
    pub fn new(later: Later, visit: u64) -> Self {
        let shared = Arc::new(Shared {
            later,
            visit,
            frames: AtomicU64::new(0),
            pictured: AtomicBool::new(false),
            timing: AtomicBool::new(false),
            press_waits: AtomicU64::new(0),
            timed: Mutex::default(),
            eyes: Mutex::default(),
            wake: Condvar::new(),
        });
        let tells = shared.clone();
        let decoder = Arc::new(VideoDecoder::new(move |event| tells.heard(event)));
        let (reader, seen) = (shared.clone(), decoder.clone());
        // Without the reader the picture still shows; only the black screen's stand-in and the drawn bar go missing.
        let _ = thread::Builder::new().name("phone picture".into()).spawn(move || reader.read(&seen));
        Self { decoder, shared }
    }

    /// Where the phone's stream goes, from whatever thread it comes on.
    pub fn sink(&self) -> ByteSink {
        let (sink, shared, decoder) = (self.decoder.sink(), self.shared.clone(), Arc::downgrade(&self.decoder));
        Arc::new(move |chunk| {
            if shared.timing.load(Ordering::Relaxed)
                && let Some(decoder) = decoder.upgrade()
            {
                shared.chunk(chunk, &decoder);
            }
            sink(chunk);
        })
    }

    /// A share from a clean start: the next picture is the first one again.
    pub fn restart(&self) {
        self.decoder.restart();
        self.shared.pictured.store(false, Ordering::SeqCst);
        let mut eyes = lock(&self.shared.eyes);
        *eyes = Eyes { look: Look { on: false, ..eyes.look }, ..Eyes::default() };
    }

    pub fn look(&self, look: Look) {
        let mut eyes = lock(&self.shared.eyes);
        if eyes.look != look {
            eyes.look = look;
            self.shared.wake.notify_all();
        }
    }

    /// The last good picture, once the phone sends black.
    pub fn kept(&self) -> Option<Pixels> {
        lock(&self.shared.eyes).kept.clone()
    }

    /// The still for the veil: the older of two, as the newest may already be the phone going dark.
    pub fn still(&self) -> Option<Pixels> {
        let eyes = lock(&self.shared.eyes);
        eyes.older.clone().or_else(|| eyes.newer.clone())
    }

    pub fn time(&self, on: bool) {
        if on {
            let stats = self.decoder.stats();
            *lock(&self.shared.timed) = Timed { base: (stats.decoded, stats.dropped), skipped: stats.skipped, ..Timed::default() };
        }
        self.shared.timing.store(on, Ordering::SeqCst);
        self.press_found();
    }

    /// Each picture tells the window until the press is found, or is too old to be. A little longer than the meter
    /// waits, so a picture after that ends the press there.
    pub fn await_press(&self) {
        self.shared.press_waits.store((now() + DELAY_WAIT_MS * 1.1) as u64, Ordering::SeqCst);
    }

    pub fn press_found(&self) {
        self.shared.press_waits.store(0, Ordering::SeqCst);
    }

    pub fn timed(&self) -> MutexGuard<'_, Timed> {
        lock(&self.shared.timed)
    }
}

impl Drop for Watch {
    fn drop(&mut self) {
        lock(&self.shared.eyes).closed = true;
        self.shared.wake.notify_all();
    }
}

impl Shared {
    fn heard(&self, event: VideoEvent) {
        let visit = self.visit;
        match event {
            VideoEvent::NeedKeyFrame => (self.later)(Box::new(move |ui, tx| session::need_key(ui, tx, visit))),
            VideoEvent::Size { width, height } => {
                let size = Size::new(width.into(), height.into());
                (self.later)(Box::new(move |ui, tx| session::sized(ui, tx, visit, size)));
            }
            VideoEvent::Picture { pts_us } => {
                self.frames.fetch_add(1, Ordering::Relaxed);
                if !self.pictured.swap(true, Ordering::SeqCst) {
                    let at = now();
                    (self.later)(Box::new(move |ui, tx| session::pictured(ui, tx, visit, at)));
                }
                if self.timing.load(Ordering::Relaxed) {
                    let at = now();
                    let mut timed = lock(&self.timed);
                    timed.diag.decoded(at as Millis);
                    keep(&mut timed.drawn, (pts_us as i64, at));
                    drop(timed);
                    if (at as u64) < self.press_waits.load(Ordering::Relaxed) {
                        (self.later)(Box::new(move |ui, tx| session::time_pictures(ui, tx, visit)));
                    }
                }
            }
        }
    }

    fn chunk(&self, chunk: &[u8], decoder: &VideoDecoder) {
        let [flags, pts @ ..] = *chunk.first_chunk::<8>().unwrap_or(&[0; 8]);
        let at = now();
        let mut timed = lock(&self.timed);
        timed.diag.received(chunk.len(), at as Millis);
        if chunk.len() >= FULL_CHUNK || flags & CONFIG != 0 && flags & KEY == 0 {
            return;
        }
        let pts_us = pts.iter().fold(0i64, |pts, byte| pts << 8 | i64::from(*byte));
        keep(&mut timed.arrived, (pts_us, at));
        timed.units += 1;
        let stats = decoder.stats();
        let done = (stats.decoded - timed.base.0) + (stats.dropped - timed.base.1);
        let waiting = timed.units.saturating_sub(done) as usize;
        timed.diag.queued(waiting, at as Millis);
        for _ in timed.skipped..stats.skipped {
            timed.diag.skip();
        }
        timed.skipped = stats.skipped;
    }

    // ---- the reader's thread

    fn read(&self, decoder: &VideoDecoder) {
        let mut reader = PictureReader::default();
        let (mut said, mut still) = ((PictureState::default(), None), (0, 0.0));
        let every = Duration::from_millis(READ_EVERY as u64);
        loop {
            let Some(look) = self.next_look(&mut reader, &mut said) else { return };
            let begun = Instant::now();
            self.read_once(decoder, &mut reader, look);
            let seen = (reader.state(), reader.bar());
            // Before the window hears of the black picture, as it then shows the kept one over it.
            if seen.0.held {
                let good = lock(&self.eyes).good.take();
                if let Some(picture) = good.and_then(|good| good.to_rgba()) {
                    lock(&self.eyes).kept = Some(pixels(picture));
                }
            }
            if seen != said {
                said = seen;
                self.say(seen);
            }
            // A black picture is not kept, and an unchanged one is not copied again.
            if !look.veiled && !seen.0.black && now() - still.1 >= STILL_EVERY {
                let small = lock(&self.eyes).small.take_if(|(frames, _)| *frames != still.0);
                if let Some((frames, picture)) = small {
                    still = (frames, now());
                    let picture = pixels(picture.shrunk(STILL_LONG));
                    let mut eyes = lock(&self.eyes);
                    eyes.older = eyes.newer.replace(picture);
                }
            }
            let mut eyes = lock(&self.eyes);
            while !eyes.closed && eyes.look == look {
                let Some(left) = every.checked_sub(begun.elapsed()) else { break };
                eyes = self.wake.wait_timeout(eyes, left).unwrap_or_else(PoisonError::into_inner).0;
            }
        }
    }

    /// What to read, once there is something to; `None` when the window closed.
    fn next_look(&self, reader: &mut PictureReader, said: &mut (PictureState, Option<BarLook>)) -> Option<Look> {
        let mut eyes = lock(&self.eyes);
        if !eyes.look.on && !eyes.closed {
            reader.stop();
            eyes.small = None;
            eyes.good = None;
            eyes.kept = None;
            *said = (PictureState::default(), None);
            drop(eyes);
            eyes = lock(&self.eyes);
        }
        while !eyes.look.on && !eyes.closed {
            eyes = self.wake.wait(eyes).unwrap_or_else(PoisonError::into_inner);
        }
        (!eyes.closed).then_some(eyes.look)
    }

    fn read_once(&self, decoder: &VideoDecoder, reader: &mut PictureReader, look: Look) {
        let frame = look.frame;
        let frames = self.frames.load(Ordering::Relaxed);
        let plan = reader.plan(frame, frames, look.top);
        let read = plan.and_then(|plan| {
            let picture = answer(|sender| decoder.picture(Some(long_side(&plan, frame)), move |picture| _ = sender.send(picture)))?;
            let copied = copy(&picture, &plan, frame);
            lock(&self.eyes).small = Some((frames, picture));
            Some((plan, copied))
        });
        if !reader.finish(frame, read.as_ref().map(|(plan, copy)| (plan, copy.as_slice())), now() as Millis) {
            return;
        }
        let old = lock(&self.eyes).good.take();
        let good = answer(|sender| decoder.keep(old, move |picture| _ = sender.send(picture)));
        // The picture may have gone black between the two reads.
        match good.filter(|picture| !picture.is_dark()) {
            Some(picture) => {
                let mut eyes = lock(&self.eyes);
                eyes.good = Some(picture);
                eyes.kept = None;
            }
            None => reader.copy_failed(),
        }
    }

    fn say(&self, (picture, bar): (PictureState, Option<BarLook>)) {
        let visit = self.visit;
        (self.later)(Box::new(move |ui, tx| session::saw(ui, tx, visit, picture, bar)));
    }
}

fn keep(list: &mut Vec<(i64, f64)>, item: (i64, f64)) {
    // The meter wants the last few seconds at most, and may not come for them for a while.
    if list.len() >= 512 {
        list.drain(..256);
    }
    list.push(item);
}

/// Waits for what the decoder's thread answers.
fn answer<T>(ask: impl FnOnce(SyncSender<Option<T>>)) -> Option<T> {
    let (sender, answer) = sync_channel(1);
    ask(sender);
    answer.recv_timeout(READ_WAIT).ok().flatten()
}

pub fn pixels(picture: Picture) -> Pixels {
    Pixels::from_rgba(picture.width, picture.height, picture.rgba)
}

/// The smallest picture that has every pixel the plan wants.
fn long_side(plan: &ReadPlan, frame: Size) -> u32 {
    let whole = plan.whole.width / frame.width;
    let top = plan.top.map_or(0.0, |top| top.to.width / frame.width);
    (whole.max(top) * frame.long()).ceil().max(1.0) as u32
}

/// The copy the reader planned, from a picture that may be smaller than the frame.
fn copy(picture: &Picture, plan: &ReadPlan, frame: Size) -> Vec<u8> {
    let width = plan.size.width as usize;
    let mut out = vec![0; width * plan.size.height as usize * 4];
    let scale = (f64::from(picture.width) / frame.width, f64::from(picture.height) / frame.height);
    let mut draw = |from: Size, to: Rect| {
        for y in 0..to.height as usize {
            for x in 0..to.width as usize {
                let part = |at: usize, of: f64, size: f64, scale: f64, most: u32| {
                    let edge = |at: f64| (at / of * size * scale).clamp(0.0, f64::from(most));
                    let first = (edge(at as f64) as usize).min(most.saturating_sub(1) as usize);
                    first..(edge(at as f64 + 1.0).ceil() as usize).max(first + 1)
                };
                let columns = part(x, to.width, from.width, scale.0, picture.width);
                let rows = part(y, to.height, from.height, scale.1, picture.height);
                let count = (columns.len() * rows.len()) as u32;
                let mut sum = [0u32; 4];
                for row in rows {
                    for column in columns.clone() {
                        let at = (row * picture.width as usize + column) * 4;
                        for (sum, byte) in sum.iter_mut().zip(&picture.rgba[at..at + 4]) {
                            *sum += u32::from(*byte);
                        }
                    }
                }
                let at = ((to.y as usize + y) * width + to.x as usize + x) * 4;
                for (out, sum) in out[at..at + 4].iter_mut().zip(sum) {
                    *out = (sum / count) as u8;
                }
            }
        }
    };
    draw(frame, plan.whole);
    if let Some(top) = plan.top {
        draw(Size::new(frame.width, top.from), top.to);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_copy_averages_the_frame_and_its_top_into_their_places() {
        // The left half white, the right half black, 8x16, standing for a 16x32 frame.
        let rgba = (0..8 * 16).flat_map(|at| if at % 8 < 4 { [255; 4] } else { [0, 0, 0, 255] }).collect();
        let picture = Picture { width: 8, height: 16, rgba };
        let frame = Size::new(16.0, 32.0);
        let mut reader = PictureReader::default();
        let plan = reader.plan(frame, 1, true).unwrap();
        let copied = copy(&picture, &plan, frame);
        assert_eq!(copied.len(), (plan.size.width * plan.size.height * 4.0) as usize);
        let at = |x: f64, y: f64| copied[((y * plan.size.width + x) * 4.0) as usize];
        let (whole, top) = (plan.whole, plan.top.unwrap().to);
        for part in [whole, top] {
            assert_eq!(at(part.x, part.y), 255, "{part:?}");
            assert_eq!(at(part.right() - 1.0, part.bottom() - 1.0), 0, "{part:?}");
        }
    }
}
