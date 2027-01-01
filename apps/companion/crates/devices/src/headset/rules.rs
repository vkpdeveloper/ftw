//! The phone as this computer's headset: the rules, with no I/O.

use calm_types::Millis;
use calm_types::bridge::Check;
use serde_json::{Value, json};

use crate::computer::{MacRecordAccess, short_indexes};
use crate::phone::text_of;

/// What goes to the phone: 48 kHz stereo signed 16-bit little-endian PCM.
pub const HEADSET_RATE: u32 = 48_000;
pub const HEADSET_CHANNELS: u32 = 2;
const BYTES_PER_SECOND: usize = HEADSET_RATE as usize * HEADSET_CHANNELS as usize * 2;

/// 20 ms a chunk: small enough to stay live, few enough frames for the link.
pub const HEADSET_CHUNK_BYTES: usize = BYTES_PER_SECOND / 50;
/// Bytes allowed to wait on the link before new audio is dropped: about 100 ms. Sound stays close
/// to live when Wi-Fi stalls for a moment.
pub const HEADSET_MAX_QUEUED_BYTES: usize = BYTES_PER_SECOND / 10;

/// The output device apps and the Sound menu list, and the hidden device CalmOS records from.
pub const HEADSET_DEVICE_NAME: &str = "CalmOS Phone";
pub const MAC_OUT_UID: &str = "CalmOSPhone_UID";
pub const MAC_TAP_UID: &str = "CalmOSPhone_2_UID";
pub const MAC_OUT_DRIVER: &str = "CalmOSPhone.driver";
/// Linux: the null sink CalmOS loads while the phone plays this computer's sound.
pub const PULSE_SINK: &str = "calmos_phone";

/// Why the Mac's sound can't reach the phone, or `None` when it can (or macOS will ask first).
pub fn mac_record_problem(access: MacRecordAccess) -> Option<&'static str> {
    match access {
        MacRecordAccess::Granted | MacRecordAccess::NotDetermined => None,
        MacRecordAccess::Restricted => {
            Some("This Mac’s settings don’t let apps record sound, so CalmOS can’t pass the Mac’s sound to the phone")
        }
        MacRecordAccess::Denied | MacRecordAccess::Unknown => Some(
            "Allow CalmOS under Privacy & Security > Microphone in System Settings. macOS gives CalmOS only silence without it, so the phone plays nothing",
        ),
    }
}

/// A phone's hello, as "Start when the phone connects" sees it.
#[derive(Clone, Copy, Debug)]
pub struct Hello {
    /// The setting.
    pub auto: bool,
    /// The first hello of this connection.
    pub first: bool,
    /// It lists `headset`.
    pub has: bool,
    /// The hello before it on this connection did.
    pub had: bool,
    /// The sound already plays on a phone.
    pub active: bool,
    /// See [`super::PhoneHeadset::can_start`].
    pub can_start: bool,
}

/// Whether the sound starts by itself: on the hello of a new connection, and on a later one that
/// newly lists `headset`, because "Play the computer's sound" was just turned on for this computer
/// on the phone while it stayed connected.
pub fn auto_start_on_hello(hello: Hello) -> bool {
    hello.auto && hello.has && !hello.active && hello.can_start && (hello.first || !hello.had)
}

/// The check row for whether the connected phone lets this computer play there.
pub fn phone_allows_check(name: &str, allowed: bool) -> Check {
    let detail = "Turn on “Play the computer’s sound” for this computer in Settings > Computers on the phone";
    Check { label: format!("Allowed on {name}"), ok: allowed, detail: (!allowed).then(|| detail.to_owned()) }
}

/// The fields of a `headset.start` request: the stream the sound comes on, and its format.
pub fn headset_start_params(stream: u32) -> Value {
    json!({ "stream": stream, "codec": "pcm", "bits": 16, "rate": HEADSET_RATE, "channels": HEADSET_CHANNELS })
}

/// `pactl load-module` arguments for the CalmOS Phone sink.
pub fn null_sink_args() -> [String; 7] {
    [
        "load-module".to_owned(),
        "module-null-sink".to_owned(),
        format!("sink_name={PULSE_SINK}"),
        "format=s16le".to_owned(),
        format!("rate={HEADSET_RATE}"),
        format!("channels={HEADSET_CHANNELS}"),
        format!("sink_properties=\"device.description='{HEADSET_DEVICE_NAME}'\""),
    ]
}

/// `parec` arguments that record the sink's monitor as raw PCM on stdout.
pub fn parec_args() -> [String; 7] {
    [
        "--raw".to_owned(),
        "--format=s16le".to_owned(),
        format!("--rate={HEADSET_RATE}"),
        format!("--channels={HEADSET_CHANNELS}"),
        "--latency-msec=20".to_owned(),
        "-d".to_owned(),
        format!("{PULSE_SINK}.monitor"),
    ]
}

/// The CalmOS Phone sinks left behind (a crash), from `pactl list short modules`.
pub fn leftover_sinks(list: &str) -> Vec<u32> {
    let name = format!("sink_name={PULSE_SINK}");
    short_indexes(list, |cols| cols.get(1) == Some(&"module-null-sink") && cols.get(2).is_some_and(|args| args.contains(&name)))
}

/// Every stream playing now, from `pactl list short sink-inputs`.
pub fn sink_inputs(list: &str) -> Vec<u32> {
    short_indexes(list, |_| true)
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum HeadsetEvent {
    Stop { reason: Option<String> },
    Call { active: bool },
}

/// The phone's `headset.stop` and `headset.call`.
pub fn headset_event(message: &Value) -> Option<HeadsetEvent> {
    match text_of(message, "t")? {
        "headset.stop" => Some(HeadsetEvent::Stop { reason: text_of(message, "reason").filter(|r| !r.is_empty()).map(str::to_owned) }),
        "headset.call" => Some(HeadsetEvent::Call { active: message.get("active")?.as_bool()? }),
        _ => None,
    }
}

/// The loudest sample in a chunk of s16le PCM, from 0 to 1.
pub fn peak_level(chunk: &[u8]) -> f64 {
    let samples = chunk.as_chunks().0.iter().map(|&s| i16::from_le_bytes(s).unsigned_abs());
    (f64::from(samples.max().unwrap_or(0)) / 32767.0).min(1.0)
}

/// About -48 dBFS: quieter than this is a paused player, not music.
const AUDIBLE_PEAK: f64 = 0.004;
/// Sound within this long counts as still playing, so a quiet bar between songs doesn't.
pub const PLAYING_WITHIN_MS: Millis = 1500;

/// Whether anything played into CalmOS Phone lately, from the audio on its way to the phone.
#[derive(Debug, Default)]
pub struct SoundMeter {
    last_heard: Option<Millis>,
}

impl SoundMeter {
    pub fn heard(&mut self, chunk: &[u8], now: Millis) {
        if peak_level(chunk) >= AUDIBLE_PEAK {
            self.last_heard = Some(now);
        }
    }

    pub fn playing(&self, now: Millis) -> bool {
        self.last_heard.is_some_and(|at| now - at <= PLAYING_WITHIN_MS)
    }
}

/// 2 s, so the gap between two songs is sent as it is.
const SILENT_CHUNKS_SENT: usize = 2 * BYTES_PER_SECOND / HEADSET_CHUNK_BYTES;

/// Keeps a long silence here, so both radios and the phone's sound output can rest while nothing plays.
#[derive(Debug, Default)]
pub struct SilenceGate {
    /// Chunks of silence in a row.
    silent: usize,
}

impl SilenceGate {
    /// Silence is being kept here.
    pub fn resting(&self) -> bool {
        self.silent > SILENT_CHUNKS_SENT
    }

    /// Whether this chunk goes to the phone. Only exact zeros are silence: the quietest sound goes.
    pub fn sends(&mut self, chunk: &[u8]) -> bool {
        let silent = chunk.iter().all(|&byte| byte == 0);
        self.silent = if silent { self.silent + 1 } else { 0 };
        !self.resting()
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum CallAct {
    Pause,
    Resume,
}

/// Pause for a call, resume after. It pauses only what was playing, and resumes only what it
/// paused, so a player the person had stopped stays stopped.
#[derive(Debug, Default)]
pub struct CallPause {
    in_call: bool,
    paused: bool,
}

impl CallPause {
    pub fn calling(&self) -> bool {
        self.in_call
    }

    /// `playing`: sound reached the phone just now.
    pub fn on_call(&mut self, active: bool, playing: bool) -> Option<CallAct> {
        if active == self.in_call {
            return None;
        }
        self.in_call = active;
        if active {
            self.paused = playing;
            return playing.then_some(CallAct::Pause);
        }
        std::mem::take(&mut self.paused).then_some(CallAct::Resume)
    }
}

/// MediaRemote's commands, as the Now Playing controls send them.
#[derive(Clone, Copy, Debug)]
pub enum MediaCommand {
    Play = 0,
    Pause = 1,
}

/// JXA that sends Play or Pause to whatever the Mac's Now Playing controls reach, through
/// MediaRemote, the way Control Center's button does. Unlike the play/pause key it never starts
/// what was stopped.
pub fn media_remote_script(command: MediaCommand) -> String {
    [
        "ObjC.import('Foundation')",
        "var bundle = $.NSBundle.bundleWithPath('/System/Library/PrivateFrameworks/MediaRemote.framework')",
        "if (!bundle.load) throw new Error(\"no MediaRemote\")",
        "ObjC.bindFunction('MRMediaRemoteSendCommand', ['bool', ['int', 'id']])",
        &format!("if (!$.MRMediaRemoteSendCommand({}, null)) throw new Error(\"refused\")", command as u8),
    ]
    .join("\n")
}

/// JXA that presses the Mac's play/pause key, as `main/remote.ts` presses every media key.
pub fn play_pause_key_script() -> String {
    const PLAY_PAUSE: u8 = 16;
    [
        "ObjC.import('Cocoa')",
        "ObjC.import('ApplicationServices')",
        "function press(down) {",
        &format!("  var data1 = ({PLAY_PAUSE} << 16) | ((down ? 0xa : 0xb) << 8)"),
        "  var event = $.NSEvent.otherEventWithTypeLocationModifierFlagsTimestampWindowNumberContextSubtypeData1Data2(14, { x: 0, y: 0 }, down ? 0xa00 : 0xb00, 0, 0, $(), 8, data1, -1)",
        "  $.CGEventPost(0, event.CGEvent)",
        "}",
        "press(true)",
        "press(false)",
    ]
    .join("\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    /// s16le samples as bytes.
    fn pcm(samples: &[i16]) -> Vec<u8> {
        samples.iter().flat_map(|s| s.to_le_bytes()).collect()
    }

    #[test]
    fn reads_the_phones_events_and_nothing_else() {
        let stop = |reason: Option<&str>| Some(HeadsetEvent::Stop { reason: reason.map(str::to_owned) });
        for (message, event) in [
            (json!({ "t": "headset.stop" }), stop(None)),
            (json!({ "t": "headset.stop", "reason": "Earbuds gone" }), stop(Some("Earbuds gone"))),
            (json!({ "t": "headset.call", "active": true }), Some(HeadsetEvent::Call { active: true })),
            (json!({ "t": "headset.call", "active": "yes" }), None),
            (json!({ "t": "mic.stop" }), None),
            (json!(null), None),
        ] {
            assert_eq!(headset_event(&message), event);
        }
    }

    #[test]
    fn finds_its_own_sinks_left_behind_and_the_streams_playing() {
        let list = "12\tmodule-null-sink\tsink_name=calmos_phone format=s16le\n\
                    13\tmodule-pipe-source\tsource_name=calmos_phone_mic\n\
                    14\tmodule-null-sink\tsink_name=other\n";
        assert_eq!(leftover_sinks(list), [12]);
        assert_eq!(sink_inputs("5\t0\t3\tprotocol-native.c\ts16le 2ch 44100Hz\n8\t0\t4\tx\ty\n"), [5, 8]);
        assert_eq!(sink_inputs(""), [0; 0]);
    }

    #[test]
    fn counts_sound_as_playing_for_a_short_while_and_silence_as_paused() {
        assert_eq!(peak_level(&pcm(&[0, 0])), 0.0);
        assert_eq!(peak_level(&pcm(&[100, i16::MIN])), 1.0);
        let mut meter = SoundMeter::default();
        assert!(!meter.playing(0));
        meter.heard(&pcm(&[1, 2, 3]), 1000);
        assert!(!meter.playing(1000));
        meter.heard(&pcm(&[0, 4000, 0]), 1000);
        assert!(meter.playing(1000 + PLAYING_WITHIN_MS));
        assert!(!meter.playing(1001 + PLAYING_WITHIN_MS));
    }

    #[test]
    fn sends_two_seconds_of_silence_then_none_until_the_faintest_sound() {
        let (silence, faint) = (pcm(&[0, 0, 0, 0]), pcm(&[0, 0, 0, 1]));
        let mut gate = SilenceGate::default();
        for _ in 0..2 {
            assert!(gate.sends(&faint));
            for _ in 0..100 {
                assert!(gate.sends(&silence) && !gate.resting());
            }
            assert!(!gate.sends(&silence) && gate.resting());
        }
        // Silence that came short of that left nothing out.
        gate.sends(&faint);
        gate.sends(&silence);
        assert!(!gate.resting() && gate.sends(&faint));
    }

    #[test]
    fn pauses_what_was_playing_for_a_call_and_leaves_a_stopped_player_stopped() {
        let mut calls = CallPause::default();
        assert_eq!(calls.on_call(true, true), Some(CallAct::Pause));
        // Ringing, then answered: one call.
        assert_eq!(calls.on_call(true, false), None);
        assert_eq!(calls.on_call(false, false), Some(CallAct::Resume));
        assert_eq!(calls.on_call(false, false), None);
        assert_eq!(calls.on_call(true, false), None);
        assert_eq!(calls.on_call(false, true), None);
    }

    #[test]
    fn starts_by_itself_on_a_new_connection_or_a_switch_just_turned_on() {
        let base = Hello { auto: true, first: true, has: true, had: false, active: false, can_start: true };
        assert!(auto_start_on_hello(base));
        assert!(auto_start_on_hello(Hello { first: false, ..base }));
        for no in [
            Hello { first: false, had: true, ..base },
            Hello { auto: false, ..base },
            Hello { has: false, ..base },
            Hello { active: true, ..base },
            Hello { can_start: false, ..base },
        ] {
            assert!(!auto_start_on_hello(no), "{no:?}");
        }
    }
}
