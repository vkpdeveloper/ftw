//! The phone's sound in the phone screen window: what the phone says about it, what to ask of it,
//! the AAC config the decoder needs, and when each decoded block plays.

use calm_types::protocol::PhoneMuteState;
use calm_types::requests::ScreenAudioSet;
use serde_json::Value;

use crate::util::{flag, number, round, text};

/// Words for the Mute phone choice.
pub const MUTE_LABEL: &str = "Mute phone while its audio plays here";
pub const MUTE_HELP: &str = "Your phone goes quiet while its audio plays here, and its volume comes back when you stop.";
pub const MUTE_UNSUPPORTED: &str = "This phone lowers the shared audio with its own volume, so it keeps playing on the phone.";

/// The volume steps the options menu offers, as gain.
pub const SOUND_LEVELS: [f64; 4] = [0.25, 0.5, 0.75, 1.0];

/// The sound stream is acked this often (bytes), so the phone sees within a quarter second that this
/// side fell behind.
pub const AUDIO_ACK_EVERY: usize = 4 * 1024;

/// A `screen.audio` event or `screen.audio.set` reply, checked.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct AudioState {
    pub on: bool,
    /// Why there is no sound, as the phone says it: `permission`, `failed`, `unsupported`.
    pub reason: Option<String>,
    /// While on: the stream the sound comes on.
    pub stream: Option<u32>,
    pub rate: Option<u32>,
    pub channels: Option<u32>,
}

impl AudioState {
    /// `None` for anything that isn't one. A codec this side does not play is no sound.
    pub fn parse(message: &Value) -> Option<Self> {
        let on = flag(message, "on")?;
        if on && message.get("codec").is_some_and(|codec| codec != "aac") {
            return Some(Self { reason: Some("unsupported".into()), ..Self::default() });
        }
        let within = |key, low: f64, high: f64| number(message, key).filter(|v| on && (low..=high).contains(v)).map(|v| round(v) as u32);
        Some(Self {
            on,
            reason: text(message, "reason").filter(|r| !r.is_empty()).map(str::to_owned),
            stream: message.get("stream").and_then(Value::as_u64).filter(|_| on).and_then(|s| u32::try_from(s).ok()),
            rate: within("rate", 8000.0, 96000.0),
            channels: within("channels", 1.0, 2.0),
        })
    }

    /// What the window says when there is no sound, if it needs a word.
    pub fn note(&self) -> Option<&'static str> {
        let reason = self.reason.as_deref().filter(|_| !self.on)?;
        Some(match reason {
            "permission" => "To hear the phone here, tap the note on the phone and allow audio.",
            "unsupported" => "This phone can't share its audio.",
            _ => "Phone audio stopped.",
        })
    }
}

/// The phone's `screen.audio.mute` event.
pub fn parse_mute(message: &Value) -> Option<PhoneMuteState> {
    PhoneMuteState::parse(text(message, "mute")?)
}

/// What to send the phone for the window's choices, or `None` when it already has them. `mute` is
/// `None` for a phone that can't go quiet. The phone starts with no sound, so nothing goes until the
/// sound is wanted; while it plays, a new mute choice goes again with `on: true`.
pub fn next_sound_ask(last: Option<&ScreenAudioSet>, on: bool, mute: Option<bool>) -> Option<ScreenAudioSet> {
    let next = ScreenAudioSet { on, mute_phone: mute.filter(|_| on) };
    let same = match last {
        None => !on,
        Some(last) => last.on == on && (!on || last.mute_phone == next.mute_phone),
    };
    (!same).then_some(next)
}

/// Which stream carries the sound: one at a time, from the phone whose screen the window shows. `P`
/// names a session with a phone.
#[derive(Debug)]
pub struct SoundStream<P> {
    current: Option<(P, u32)>,
}

impl<P> Default for SoundStream<P> {
    fn default() -> Self {
        Self { current: None }
    }
}

/// What a `screen.audio` asks of the sessions, in this order.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SoundSwitch<P> {
    /// Tell this phone the stream is no longer wanted.
    pub cancel: Option<(P, u32)>,
    /// Take this stream, before its chunks come.
    pub accept: Option<u32>,
}

impl<P: PartialEq> SoundStream<P> {
    /// The phone's `screen.audio` on session `peer`. `showing`: the window is open.
    pub fn state(&mut self, peer: P, state: &AudioState, showing: bool) -> SoundSwitch<P> {
        let accept = state.stream.filter(|_| state.on && showing);
        SoundSwitch { cancel: std::mem::replace(&mut self.current, accept.map(|stream| (peer, stream))), accept }
    }

    /// The stream ended by itself.
    pub fn ended(&mut self, peer: &P, stream: u32) {
        self.current.take_if(|(p, s)| p == peer && *s == stream);
    }

    /// The share ended or the window closed: the stream to cancel, if one still runs.
    pub fn stop(&mut self) -> Option<(P, u32)> {
        self.current.take()
    }
}

/// The sample rates an AudioSpecificConfig names by index.
const RATES: [u32; 13] = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct AacConfig {
    /// 2 is AAC-LC.
    pub object_type: u8,
    pub rate: u32,
    pub channels: u8,
}

impl AacConfig {
    /// The 2 byte AudioSpecificConfig; `None` for a rate it can't name.
    pub fn bytes(self) -> Option<[u8; 2]> {
        let index = RATES.iter().position(|&rate| rate == self.rate)? as u8;
        let fits = (1..=7).contains(&self.channels) && (1..=30).contains(&self.object_type);
        fits.then_some([(self.object_type << 3) | (index >> 1), ((index & 1) << 7) | (self.channels << 3)])
    }

    /// Reads an AudioSpecificConfig; `None` when it is not mono or stereo sound this side plays.
    pub fn parse(bytes: &[u8]) -> Option<Self> {
        let &[a, b, ..] = bytes else { return None };
        let object_type = a >> 3;
        let index = ((a & 0x07) << 1) | (b >> 7);
        let (rate, channels) = if index == 15 {
            // An explicit 24 bit rate follows.
            let &[_, _, c, d, e, ..] = bytes else { return None };
            let rate = (u32::from(b & 0x7f) << 17) | (u32::from(c) << 9) | (u32::from(d) << 1) | u32::from(e >> 7);
            (rate, (e >> 3) & 0x0f)
        } else {
            (*RATES.get(usize::from(index))?, (b >> 3) & 0x0f)
        };
        (!matches!(object_type, 0 | 31) && rate > 0 && matches!(channels, 1 | 2)).then_some(Self { object_type, rate, channels })
    }

    /// `mp4a.40.2` for AAC-LC.
    pub fn codec(self) -> String {
        format!("mp4a.40.{}", self.object_type)
    }
}

/// How far ahead of now a block starts when playback starts or catches up, in seconds.
const LEAD: f64 = 0.08;
/// A block that would start further ahead than this is dropped, so sound never drifts late.
const MAX_AHEAD: f64 = 0.25;
/// Newer phones send nothing in silence and the first sound again at once. Their frames' times run on
/// through it, so a jump past this, in microseconds, is such a gap.
const GAP_US: u64 = 200_000;
/// The output sleeps once nothing has been queued for this long, in seconds, so a silent phone costs
/// this computer no audio work; the next sound wakes it.
const IDLE_S: f64 = 2.0;

/// When each decoded block plays, in seconds on the audio output's own clock: back to back while they
/// keep coming, a little ahead of now after a gap, and not at all while the queue already runs far
/// ahead, so a hiccup on the way costs a moment of sound instead of a lasting delay.
#[derive(Clone, Copy, Debug, Default)]
pub struct AudioSchedule {
    next: f64,
    fresh: bool,
    last_pts_us: Option<u64>,
}

impl AudioSchedule {
    /// A frame stamped `pts_us` came in. After a silence the phone did not send, the next block
    /// starts afresh, never glued to what was queued before.
    pub fn frame(&mut self, pts_us: u64) {
        let last = self.last_pts_us.replace(pts_us);
        self.fresh |= last.is_some_and(|last| pts_us > last + GAP_US);
    }

    /// The start time for a block of `duration` seconds at `now`, or `None` to drop it.
    pub fn place(&mut self, now: f64, duration: f64) -> Option<f64> {
        if std::mem::take(&mut self.fresh) || self.next < now + 0.005 {
            self.next = self.next.max(now + LEAD);
        }
        let at = self.next;
        if at - now > MAX_AHEAD {
            return None;
        }
        self.next += duration.max(0.0);
        Some(at)
    }

    /// How long to wait, in ms, before the output may sleep; 0 once it may.
    pub fn idle_wait(&self, now: f64) -> u64 {
        ((self.next + IDLE_S - now) * 1000.0).ceil().max(0.0) as u64
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    const BLOCK: f64 = 1024.0 / 48000.0;

    fn off(reason: Option<&str>) -> AudioState {
        AudioState { reason: reason.map(str::to_owned), ..AudioState::default() }
    }

    fn close(at: Option<f64>, expected: f64) {
        assert!(at.is_some_and(|at| (at - expected).abs() < 1e-6), "{at:?} is not {expected}");
    }

    #[test]
    fn what_the_phone_says_of_its_sound() {
        let on = AudioState { on: true, ..AudioState::default() };
        for (message, state) in [
            (
                json!({ "t": "screen.audio", "on": true, "stream": 8, "codec": "aac", "rate": 48000, "channels": 2 }),
                Some(AudioState { stream: Some(8), rate: Some(48000), channels: Some(2), ..on.clone() }),
            ),
            (json!({ "on": false, "reason": "permission", "stream": 8 }), Some(off(Some("permission")))),
            (json!({ "on": false }), Some(off(None))),
            (json!({ "on": true, "stream": 8, "codec": "opus" }), Some(off(Some("unsupported")))),
            (json!({ "on": true, "stream": -1, "rate": 5, "channels": 6 }), Some(on)),
            (json!({ "on": "yes" }), None),
            (json!(null), None),
        ] {
            assert_eq!(AudioState::parse(&message), state, "{message}");
        }
    }

    #[test]
    fn a_short_note_only_when_there_is_a_reason() {
        assert!(off(Some("permission")).note().unwrap().contains("allow audio"));
        assert_eq!(off(Some("failed")).note(), Some("Phone audio stopped."));
        assert_eq!(off(Some("something new")).note(), Some("Phone audio stopped."));
        assert_eq!(off(None).note(), None);
        assert_eq!(AudioState { on: true, ..off(Some("failed")) }.note(), None);
    }

    #[test]
    fn mute_states() {
        assert_eq!(parse_mute(&json!({ "mute": "on" })), Some(PhoneMuteState::On));
        assert_eq!(parse_mute(&json!({ "mute": "unsupported" })), Some(PhoneMuteState::Unsupported));
        for other in [json!({ "mute": "loud" }), json!({ "mute": true }), json!({}), json!(null)] {
            assert_eq!(parse_mute(&other), None);
        }
    }

    #[test]
    fn the_phone_is_asked_only_for_what_changed() {
        let set = |on, mute_phone| Some(ScreenAudioSet { on, mute_phone });
        for (last, on, mute, ask) in [
            // Nothing goes until the sound is wanted.
            (None, false, Some(true), None),
            // The mute goes with the sound, to phones that take it.
            (None, true, Some(true), set(true, Some(true))),
            (None, true, None, set(true, None)),
            // A new mute choice goes again while the sound plays, an unchanged one does not.
            (set(true, Some(true)), true, Some(true), None),
            (set(true, Some(true)), true, Some(false), set(true, Some(false))),
            (set(true, None), true, None, None),
            (set(true, None), true, Some(true), set(true, Some(true))),
            // Off sends only off, and the mute choice alone changes nothing then.
            (set(true, Some(true)), false, Some(true), set(false, None)),
            (set(false, None), false, Some(false), None),
            (set(false, None), true, Some(false), set(true, Some(false))),
        ] {
            assert_eq!(next_sound_ask(last.as_ref(), on, mute), ask, "{last:?} {on} {mute:?}");
        }
    }

    #[test]
    fn one_sound_stream_at_a_time() {
        let on = |stream| AudioState { on: true, stream: Some(stream), ..AudioState::default() };
        let mut sound = SoundStream::default();
        assert_eq!(sound.state("a", &on(4), true), SoundSwitch { cancel: None, accept: Some(4) });
        assert_eq!(sound.state("b", &on(4), true), SoundSwitch { cancel: Some(("a", 4)), accept: Some(4) });
        // The old phone's stream ending says nothing of the new one.
        sound.ended(&"a", 4);
        assert_eq!(sound.state("b", &off(None), true), SoundSwitch { cancel: Some(("b", 4)), accept: None });
        assert_eq!(sound.state("b", &on(6), false), SoundSwitch { cancel: None, accept: None });
        sound.state("b", &on(8), true);
        sound.ended(&"b", 8);
        assert_eq!(sound.stop(), None);
    }

    #[test]
    fn aac_configs() {
        let config = |rate, channels| AacConfig { object_type: 2, rate, channels };
        assert_eq!(config(48000, 2).bytes(), Some([0x11, 0x90]));
        assert_eq!(config(44100, 1).bytes(), Some([0x12, 0x08]));
        assert_eq!(config(47000, 2).bytes(), None);
        assert_eq!(config(48000, 0).bytes(), None);
        for rate in RATES {
            assert_eq!(AacConfig::parse(&config(rate, 2).bytes().unwrap()), Some(config(rate, 2)));
        }
        // AAC-LC, index 15, 48000 in 24 bits, stereo.
        let explicit = ((2u64 << 35) | (15 << 31) | (48000 << 7) | (2 << 3)).to_be_bytes();
        assert_eq!(AacConfig::parse(&explicit[3..]), Some(config(48000, 2)));
        // Short, empty and surround.
        for refused in [&[0x11][..], &[0, 0], &[0x11, 0xb0], &explicit[3..6]] {
            assert_eq!(AacConfig::parse(refused), None);
        }
        assert_eq!(config(48000, 2).codec(), "mp4a.40.2");
    }

    #[test]
    fn blocks_play_back_to_back_a_little_ahead_and_again_after_a_gap() {
        let mut s = AudioSchedule::default();
        close(s.place(10.0, BLOCK), 10.0 + LEAD);
        close(s.place(10.001, BLOCK), 10.0 + LEAD + BLOCK);
        close(s.place(10.002, BLOCK), 10.0 + LEAD + 2.0 * BLOCK);
        close(s.place(20.0, BLOCK), 20.0 + LEAD);
    }

    #[test]
    fn a_burst_too_far_ahead_is_dropped_until_the_queue_plays_down() {
        let mut s = AudioSchedule::default();
        let kept: Vec<f64> = (0..20).filter_map(|_| s.place(10.0, BLOCK)).collect();
        assert!(kept.len() < 20);
        let last = kept[kept.len() - 1];
        assert!(last - 10.0 <= MAX_AHEAD);
        assert!(s.place(10.2, BLOCK).unwrap() > last);
    }

    #[test]
    fn a_skipped_silence_starts_afresh_but_never_over_what_is_queued() {
        let frame = (BLOCK * 1e6) as u64;
        let mut s = AudioSchedule::default();
        s.frame(5_000_000);
        s.place(10.0, BLOCK);
        s.frame(5_000_000 + frame);
        close(s.place(10.0, BLOCK), 10.0 + LEAD + BLOCK);
        // Queued sound nearly played out: the block after the silence still gets its lead.
        let now = 10.0 + LEAD + 2.0 * BLOCK - 0.01;
        s.frame(5_000_000 + 2 * frame + GAP_US);
        close(s.place(now, BLOCK), now + LEAD);
        // With more queued than the lead, it follows what is queued.
        let end = (0..4).filter_map(|_| s.place(now, BLOCK)).last().unwrap() + BLOCK;
        s.frame(9_000_000);
        close(s.place(now, BLOCK), end);
    }

    #[test]
    fn the_output_sleeps_after_two_quiet_seconds() {
        let mut s = AudioSchedule::default();
        assert_eq!((s.idle_wait(0.0), s.idle_wait(5.0)), (2000, 0));
        s.place(10.0, 0.42);
        assert_eq!((s.idle_wait(10.0), s.idle_wait(12.0), s.idle_wait(12.5)), (2500, 500, 0));
    }
}
