//! When each block of the phone's sound plays. The decoder and the output are calm-media's; this
//! says what to decode, when it starts, and when the output may sleep. What the phone is asked for
//! and what it answers is `calm_logic_mirror::audio`.
//!
//! Stream times are µs; audio times are seconds on the output's own clock, which stands still while
//! the output sleeps.

/// How far ahead of now a block starts when playback starts or catches up, in seconds.
pub const AUDIO_LEAD: f64 = 0.08;
/// A block that would start further ahead than this is dropped, so sound never drifts late.
pub const AUDIO_MAX_AHEAD: f64 = 0.25;
/// Newer phones send nothing in silence (after half a second of it) and the first sound again at
/// once. Their frames' times run on through the silence, so a jump in time past this, in µs, is
/// such a gap.
pub const AUDIO_GAP_US: i64 = 200_000;
/// The output is put to sleep once nothing has been queued to play for this long, in seconds, so a
/// silent phone costs this computer no audio work; the next sound wakes it.
pub const AUDIO_IDLE_S: f64 = 2.0;
/// A decoder this many frames behind drops frames instead of playing them late.
pub const MAX_QUEUE: usize = 12;
/// Said once when this computer can't decode the sound at all.
pub const SOUND_BROKEN: &str = "This computer can't play the phone's audio.";

/// The timing of the phone's sound: blocks play back to back while they keep coming, a little ahead
/// of now after a gap, and not at all while the queue already runs [`AUDIO_MAX_AHEAD`] past now, so a
/// hiccup on the way costs a moment of sound instead of a lasting delay.
///
/// In: [`Self::start`] for a new stream, [`Self::arrived`] as bytes come, [`Self::frame`] for each
/// encoded frame, [`Self::decoded`] for each decoded block, [`Self::tick`] at [`Self::due`]. Out:
/// whether to decode, when to start the block, and when to wake the output or put it to sleep.
#[derive(Clone, Debug, Default)]
pub struct SoundTiming {
    /// When the next block starts, right behind the last.
    next: f64,
    /// The phone skipped a silence: the next block starts afresh.
    fresh: bool,
    last_pts: Option<i64>,
    /// When what is queued ends.
    queued_until: f64,
    /// The output runs, and may sleep once it has been quiet.
    awake: bool,
}

impl SoundTiming {
    /// A new stream. The output must run now.
    pub fn start(&mut self, now: f64) {
        self.reset();
        self.awake = true;
        // A phone that is silent from the start sends nothing, so the wait for sleep starts here too.
        self.queued_until = self.queued_until.max(now);
    }

    /// The stream ended: what is queued plays out, nothing more comes.
    pub fn reset(&mut self) {
        self.next = 0.0;
        self.fresh = false;
        self.last_pts = None;
    }

    /// Sound is coming. True when the output sleeps and must be woken; its clock picks up where it
    /// stopped.
    pub fn arrived(&mut self, now: f64) -> bool {
        if self.awake {
            return false;
        }
        self.awake = true;
        self.queued_until = self.queued_until.max(now);
        true
    }

    /// Whether to decode the frame at `pts_us`, with `waiting` frames in the decoder already.
    pub fn frame(&mut self, pts_us: i64, waiting: usize) -> bool {
        // Behind: lose a frame rather than fall further behind.
        if waiting > MAX_QUEUE {
            return false;
        }
        // Everything before a skipped silence was decoded and placed long ago: what comes now starts afresh.
        self.fresh |= self.last_pts.is_some_and(|last| pts_us - last > AUDIO_GAP_US);
        self.last_pts = Some(pts_us);
        true
    }

    /// When a decoded block of `duration` seconds starts, or `None` to drop it.
    pub fn decoded(&mut self, now: f64, duration: f64) -> Option<f64> {
        // Ran dry, the first block, or a skipped silence: start a little ahead, never over what is
        // still queued, so the next ones can line up behind it.
        if std::mem::take(&mut self.fresh) || self.next < now + 0.005 {
            self.next = self.next.max(now + AUDIO_LEAD);
        }
        if self.next - now > AUDIO_MAX_AHEAD {
            return None;
        }
        let at = self.next;
        self.next += duration.max(0.0);
        self.queued_until = self.queued_until.max(self.next);
        Some(at)
    }

    /// When the output has been quiet long enough to sleep, on its clock.
    pub fn due(&self) -> Option<f64> {
        self.awake.then_some(self.queued_until + AUDIO_IDLE_S)
    }

    /// True when the output goes to sleep now.
    pub fn tick(&mut self, now: f64) -> bool {
        let sleeps = self.due().is_some_and(|due| now >= due);
        self.awake &= !sleeps;
        sleeps
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const BLOCK: f64 = 1024.0 / 48000.0;
    const BLOCK_US: i64 = 21_333;

    fn near(at: Option<f64>, want: f64) {
        assert!((at.unwrap() - want).abs() < 1e-9, "{at:?} is not {want}");
    }

    #[test]
    fn blocks_start_a_little_ahead_then_play_back_to_back_and_again_after_running_dry() {
        let mut s = SoundTiming::default();
        near(s.decoded(10.0, BLOCK), 10.0 + AUDIO_LEAD);
        near(s.decoded(10.001, BLOCK), 10.0 + AUDIO_LEAD + BLOCK);
        near(s.decoded(10.002, BLOCK), 10.0 + AUDIO_LEAD + 2.0 * BLOCK);
        near(s.decoded(20.0, BLOCK), 20.0 + AUDIO_LEAD);
        s.reset();
        near(s.decoded(20.0, BLOCK), 20.0 + AUDIO_LEAD);
    }

    #[test]
    fn a_burst_too_far_ahead_is_dropped_until_the_queue_plays_down() {
        let mut s = SoundTiming::default();
        let placed: Vec<_> = (0..20).map(|_| s.decoded(10.0, BLOCK)).collect();
        let last = placed.iter().flatten().copied().fold(0.0, f64::max);
        assert!(placed.contains(&None) && last - 10.0 <= AUDIO_MAX_AHEAD);
        assert!(s.decoded(10.2, BLOCK).unwrap() > last);
        // A decoder that is behind gets no more either.
        assert!(s.frame(0, MAX_QUEUE));
        assert!(!s.frame(BLOCK_US, MAX_QUEUE + 1));
    }

    #[test]
    fn after_a_silence_the_phone_skipped_sound_starts_afresh_but_never_over_what_is_queued() {
        let mut s = SoundTiming::default();
        s.frame(5_000_000, 0);
        s.frame(5_000_000 + BLOCK_US, 0);
        s.decoded(10.0, BLOCK);
        // Queued sound is nearly played out: the block after the silence still gets its lead.
        let end = 10.0 + AUDIO_LEAD + BLOCK;
        let mut skipped = s.clone();
        skipped.frame(5_000_000 + 2 * BLOCK_US + AUDIO_GAP_US, 0);
        near(skipped.decoded(end - 0.01, BLOCK), end - 0.01 + AUDIO_LEAD);
        near(s.decoded(end - 0.01, BLOCK), end);
        // Still a lot queued: the new block follows it.
        let mut s = SoundTiming::default();
        s.frame(0, 0);
        let last = (0..6).filter_map(|_| s.decoded(10.0, BLOCK)).last().unwrap();
        s.frame(1_000_000, 0);
        near(s.decoded(10.01, BLOCK), last + BLOCK);
    }

    #[test]
    fn the_output_sleeps_once_quiet_and_wakes_with_the_next_sound() {
        let mut s = SoundTiming::default();
        assert_eq!(s.due(), None);
        s.start(10.0);
        // A phone silent from the start.
        assert_eq!(s.due(), Some(12.0));
        assert!(!s.arrived(11.0));
        let end = s.decoded(11.0, BLOCK).unwrap() + BLOCK;
        assert!(!s.tick(12.0));
        near(s.due(), end + AUDIO_IDLE_S);
        assert!(s.tick(end + AUDIO_IDLE_S));
        assert_eq!(s.due(), None);
        assert!(s.arrived(end + AUDIO_IDLE_S));
        assert_eq!(s.due(), Some(end + 2.0 * AUDIO_IDLE_S));
    }
}
