//! Plays the phone's sound: AAC frames, decoded and played a moment behind as they come, at the
//! level chosen. `calm_logic_input::sound` says when each block plays and when the output sleeps.

use std::collections::VecDeque;
use std::sync::atomic::{AtomicU32, AtomicUsize, Ordering};
use std::sync::mpsc::{Receiver, RecvTimeoutError, Sender, channel};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::thread;
use std::time::{Duration, Instant};

use calm_logic_input::sound::SoundTiming;
use rune::{AudioOutput, AudioOutputError, AudioOutputSpec, AudioOutputState, AudioRenderInfo, SampleFormat};
use rune_audio::{AacDecoder, AudioSpecificConfig};

use crate::record::{Recorder, SoundFormat};
use crate::unit::{AccessUnit, Assembler, ByteSink};

/// How long a change of level takes to mostly happen, in seconds, so it never clicks.
const LEVEL_GLIDE: f32 = 0.02;
/// The output device's own buffer, on top of the lead each block gets.
const DEVICE_LATENCY: Duration = Duration::from_millis(20);
/// A computer with no working output is asked again this often while sound comes.
const REOPEN_EVERY: Duration = Duration::from_secs(2);

type OpenOutput = fn(AudioOutputSpec) -> Result<AudioOutput, AudioOutputError>;

/// Plays one stream of the phone's sound at a time, on a thread of its own that ends with it.
pub struct AudioPlayer {
    shared: Arc<Shared>,
}

struct Shared {
    /// `None` when the thread could not start.
    intake: Mutex<Option<(Assembler, Sender<Message>)>>,
    waiting: AtomicUsize,
    level: Mutex<Level>,
    /// What the output glides to, as `f32` bits: the level, or 0 while muted.
    gain: Arc<AtomicU32>,
    format: Mutex<Option<SoundFormat>>,
}

struct Level {
    level: f32,
    muted: bool,
}

enum Message {
    Unit(AccessUnit),
    Start { rate: u32, channels: u16 },
    Reset,
    Record(Option<Recorder>),
    Close,
}

impl AudioPlayer {
    /// `on_broken` runs once, on the player's thread, when this computer can't decode the sound at all.
    pub fn new(on_broken: impl FnOnce() + Send + 'static) -> Self {
        Self::with_output(AudioOutput::open, on_broken)
    }

    fn with_output(open: OpenOutput, on_broken: impl FnOnce() + Send + 'static) -> Self {
        let (sender, messages) = channel();
        let shared = Arc::new(Shared {
            intake: Mutex::new(Some((Assembler::default(), sender))),
            waiting: AtomicUsize::new(0),
            level: Mutex::new(Level { level: 1.0, muted: false }),
            gain: Arc::new(AtomicU32::new(1.0f32.to_bits())),
            format: Mutex::default(),
        });
        let player = Player {
            shared: shared.clone(),
            open,
            on_broken: Some(Box::new(on_broken)),
            speaker: None,
            failed_at: None,
            decoder: None,
            timing: SoundTiming::default(),
            heard: false,
            recorder: None,
        };
        if thread::Builder::new().name("phone sound".into()).spawn(move || player.run(&messages)).is_err() {
            *lock(&shared.intake) = None;
        }
        Self { shared }
    }

    /// A new stream, as the phone announced it, until its own config says otherwise.
    pub fn start(&self, rate: u32, channels: u16) {
        self.shared.send(Message::Start { rate, channels });
    }

    /// One chunk of the phone's stream.
    pub fn chunk(&self, chunk: &[u8]) {
        self.shared.chunk(chunk);
    }

    /// Takes the phone's chunks from any thread, for as long as the player lives.
    pub fn sink(&self) -> ByteSink {
        let shared = self.shared.clone();
        Arc::new(move |chunk| shared.chunk(chunk))
    }

    /// The stream ended: what is queued plays out, nothing more comes.
    pub fn reset(&self) {
        if let Some((assembler, _)) = &mut *lock(&self.shared.intake) {
            *assembler = Assembler::default();
        }
        self.shared.send(Message::Reset);
    }

    /// From 0 to 1.
    pub fn set_level(&self, level: f32) {
        self.shared.set_gain(|now| now.level = if level.is_finite() { level.clamp(0.0, 1.0) } else { now.level });
    }

    pub fn set_muted(&self, muted: bool) {
        self.shared.set_gain(|now| now.muted = muted);
    }

    /// What the phone sends now, for [`Recorder::start`]. `None` before a stream.
    pub fn format(&self) -> Option<SoundFormat> {
        lock(&self.shared.format).clone()
    }

    /// Records the sound as the phone sends it, whatever the level here; `None` lets go of the recording.
    pub fn record(&self, recorder: Option<Recorder>) {
        self.shared.send(Message::Record(recorder));
    }
}

impl Drop for AudioPlayer {
    fn drop(&mut self) {
        self.shared.send(Message::Close);
        *lock(&self.shared.intake) = None;
    }
}

impl Shared {
    fn send(&self, message: Message) {
        if let Some((_, sender)) = &*lock(&self.intake) {
            let _ = sender.send(message);
        }
    }

    fn chunk(&self, chunk: &[u8]) {
        let Some((assembler, sender)) = &mut *lock(&self.intake) else { return };
        for unit in assembler.push(chunk) {
            self.waiting.fetch_add(1, Ordering::Relaxed);
            let _ = sender.send(Message::Unit(unit));
        }
    }

    fn set_gain(&self, change: impl FnOnce(&mut Level)) {
        let mut now = lock(&self.level);
        change(&mut now);
        let gain = if now.muted { 0.0 } else { now.level };
        self.gain.store(gain.to_bits(), Ordering::Relaxed);
    }
}

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The AudioSpecificConfig of AAC-LC; `None` for a rate it has no number for, or more than two channels.
fn aac_config(rate: u32, channels: u16) -> Option<Vec<u8>> {
    const RATES: [u32; 13] = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350];
    let index = RATES.iter().position(|&r| r == rate)? as u16;
    (1..=2).contains(&channels).then(|| (2 << 11 | index << 7 | channels << 3).to_be_bytes().to_vec())
}

/// The player's thread.
struct Player {
    shared: Arc<Shared>,
    open: OpenOutput,
    /// Gone once it ran: this computer can't decode the sound.
    on_broken: Option<Box<dyn FnOnce() + Send>>,
    speaker: Option<Speaker>,
    failed_at: Option<Instant>,
    decoder: Option<AacDecoder>,
    timing: SoundTiming,
    heard: bool,
    recorder: Option<Recorder>,
}

impl Player {
    fn run(mut self, messages: &Receiver<Message>) {
        loop {
            let now = self.speaker.as_ref().map(Speaker::now);
            let quiet = now.and_then(|now| Some(self.timing.due()? - now));
            // The output's clock may lag this one by a buffer, so look again rather than spin.
            let wait = quiet.map_or(Duration::MAX, |s| Duration::from_secs_f64(s.max(0.005)));
            match messages.recv_timeout(wait) {
                Ok(Message::Unit(unit)) => {
                    let waiting = self.shared.waiting.fetch_sub(1, Ordering::Relaxed) - 1;
                    self.unit(&unit, waiting);
                }
                Ok(Message::Start { rate, channels }) => {
                    self.reset();
                    if let Some(config) = aac_config(rate, channels) {
                        self.configure(&config);
                    }
                    if let Some(now) = self.speaker().map(|speaker| speaker.now()) {
                        self.timing.start(now);
                        self.play();
                    }
                }
                Ok(Message::Reset) => self.reset(),
                Ok(Message::Record(recorder)) => self.recorder = recorder,
                Ok(Message::Close) | Err(RecvTimeoutError::Disconnected) => return,
                Err(RecvTimeoutError::Timeout) => {}
            }
            if let Some(speaker) = &self.speaker
                && self.timing.tick(speaker.now())
            {
                speaker.output.pause();
            }
        }
    }

    fn reset(&mut self) {
        self.decoder = None;
        self.timing.reset();
    }

    fn play(&self) {
        if let Some(speaker) = &self.speaker {
            speaker.output.play();
        }
    }

    fn configure(&mut self, config: &[u8]) {
        // Two channels at most: that is all the phone sends, and all this lines up with the output.
        let Some(parsed) = AudioSpecificConfig::parse(config).ok().filter(|c| (1..=2).contains(&c.channels)) else { return };
        let format = SoundFormat { config: config.to_vec(), rate: parsed.sample_rate, channels: parsed.channels.into() };
        let mut now = lock(&self.shared.format);
        if now.as_ref() != Some(&format) {
            *now = Some(format);
            self.decoder = None;
        }
    }

    fn unit(&mut self, unit: &AccessUnit, waiting: usize) {
        if unit.config {
            return self.configure(&unit.data);
        }
        if let Some(recorder) = &self.recorder {
            recorder.sound(unit);
        }
        if self.on_broken.is_none() {
            return;
        }
        let Some(now) = self.speaker().map(|speaker| speaker.now()) else { return };
        if self.timing.arrived(now) {
            self.play();
        }
        if !self.timing.frame(unit.pts_us as i64, waiting) {
            return;
        }
        let mut samples = Vec::with_capacity(2048);
        let Some(frames) = self.decode(&unit.data, &mut samples) else { return };
        let Some(speaker) = &self.speaker else { return };
        self.heard = true;
        if frames > 0
            && let Some(at) = self.timing.decoded(speaker.now(), frames as f64 / f64::from(speaker.rate))
        {
            speaker.queue(at, samples);
        }
    }

    /// The frames decoded. A frame that fails is a moment of silence, unless none ever worked.
    fn decode(&mut self, data: &[u8], samples: &mut Vec<f32>) -> Option<usize> {
        if self.decoder.is_none() {
            let format = lock(&self.shared.format).clone()?;
            self.decoder = AacDecoder::from_asc(&format.config).ok();
        }
        let decoded = self.decoder.as_mut().and_then(|decoder| decoder.decode_frame(data, samples).ok());
        if decoded.is_none() {
            self.decoder = None;
            if !self.heard
                && let Some(on_broken) = self.on_broken.take()
            {
                on_broken();
            }
        }
        decoded
    }

    /// The output, as the stream needs it now.
    fn speaker(&mut self) -> Option<&Speaker> {
        let (rate, channels) = lock(&self.shared.format).as_ref().map(|format| (format.rate, format.channels))?;
        let fits = |s: &Speaker| (s.rate, s.channels) == (rate, channels) && !matches!(s.output.state(), AudioOutputState::DeviceLost(_));
        if !self.speaker.as_ref().is_some_and(fits) {
            self.speaker = None;
            // Its clock starts from nothing.
            self.timing = SoundTiming::default();
            if self.failed_at.is_some_and(|at| at.elapsed() < REOPEN_EVERY) {
                return None;
            }
            self.speaker = Speaker::open(self.open, rate, channels, self.shared.gain.clone());
            self.failed_at = self.speaker.is_none().then(Instant::now);
        }
        self.speaker.as_ref()
    }
}

/// An open output, and the blocks placed on its clock.
struct Speaker {
    output: AudioOutput,
    rate: u32,
    channels: u16,
    timeline: Arc<Mutex<Timeline>>,
}

struct Timeline {
    /// Each with the frame it starts at.
    blocks: VecDeque<(u64, Vec<f32>)>,
    /// The first frame not yet handed to the output.
    now: u64,
    gain: f32,
}

impl Speaker {
    fn open(open: OpenOutput, rate: u32, channels: u16, gain: Arc<AtomicU32>) -> Option<Self> {
        let first = f32::from_bits(gain.load(Ordering::Relaxed));
        let timeline = Arc::new(Mutex::new(Timeline { blocks: VecDeque::new(), now: 0, gain: first }));
        let ours = timeline.clone();
        let glide = 1.0 - (-1.0 / (rate as f32 * LEVEL_GLIDE)).exp();
        let render = move |out: &mut [f32], info: AudioRenderInfo| {
            let gain = f32::from_bits(gain.load(Ordering::Relaxed));
            lock(&ours).render(out, usize::from(channels), info.frame_index(), gain, glide)
        };
        let spec = AudioOutputSpec::new(SampleFormat::F32, rate, channels)
            .target_latency(DEVICE_LATENCY)
            .app_name("CalmOS")
            .stream_name("Phone audio")
            .on_render(render);
        Some(Self { output: open(spec).ok()?, rate, channels, timeline })
    }

    /// Seconds on the output's clock.
    fn now(&self) -> f64 {
        lock(&self.timeline).now as f64 / f64::from(self.rate)
    }

    fn queue(&self, at: f64, samples: Vec<f32>) {
        lock(&self.timeline).blocks.push_back(((at * f64::from(self.rate)).round() as u64, samples));
    }
}

impl Timeline {
    /// Fills `out` from frame `start` on, with silence where nothing was placed. The number of frames filled.
    fn render(&mut self, out: &mut [f32], channels: usize, start: u64, gain: f32, glide: f32) -> usize {
        let frames = out.len() / channels;
        let end = start + frames as u64;
        out.fill(0.0);
        self.blocks.retain(|(at, samples)| at + (samples.len() / channels) as u64 > start);
        for (at, samples) in &self.blocks {
            let (skip, place) = (start.saturating_sub(*at) as usize, at.saturating_sub(start) as usize);
            if place >= frames {
                break;
            }
            let from = &samples[skip * channels..];
            out[place * channels..].iter_mut().zip(from).for_each(|(out, sample)| *out = *sample);
        }
        for frame in out.chunks_exact_mut(channels) {
            self.gain += (gain - self.gain) * glide;
            frame.iter_mut().for_each(|sample| *sample *= self.gain);
        }
        self.now = end;
        frames
    }
}

#[cfg(test)]
mod tests;
