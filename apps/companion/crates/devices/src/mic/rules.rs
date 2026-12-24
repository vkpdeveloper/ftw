//! The phone's `mic.start` and the devices it feeds, with no I/O.

use serde_json::Value;

use crate::computer::short_indexes;
use crate::phone::text_of;

/// The one format both devices take as is; anything else is refused so nothing plays at the wrong speed.
pub const MIC_RATE: u32 = 48_000;
pub const MIC_CHANNELS: u32 = 1;

/// Bytes waiting to reach the device before new audio is dropped: about 120 ms. Talking stays live
/// when the computer is busy for a moment.
pub const MAX_QUEUED_BYTES: usize = MIC_RATE as usize * 2 * 120 / 1000;

/// The input device every app lists, and the hidden device CalmOS writes into (native/calmos_mic).
pub const MIC_DEVICE_NAME: &str = "CalmOS Phone Mic";
pub const MAC_FEED_UID: &str = "CalmOSPhoneMic_2_UID";
pub const MAC_DRIVER: &str = "CalmOSPhoneMic.driver";
/// Linux: the PulseAudio or PipeWire source CalmOS loads while the mic is on.
const PULSE_SOURCE: &str = "calmos_phone_mic";

/// What a `mic.start` describes: a live stream of 48 kHz mono 16-bit PCM.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PcmStream {
    pub stream: u32,
    /// Held on the phone (hold to talk) rather than left on.
    pub hold: bool,
}

/// A `mic.start`'s stream, or why it can't be taken.
pub fn parse_pcm_stream(message: &Value) -> Result<PcmStream, String> {
    let stream = message.get("stream").and_then(Value::as_u64).and_then(|n| u32::try_from(n).ok()).filter(|n| *n > 0);
    let stream = stream.ok_or("No stream")?;
    if let Some(codec) = message.get("codec").filter(|codec| *codec != "pcm") {
        return Err(format!("This computer can't play {}", codec.as_str().map_or_else(|| codec.to_string(), str::to_owned)));
    }
    let number = |field: &str| message.get(field).and_then(Value::as_f64);
    if message.get("bits").is_some() && number("bits") != Some(16.0) {
        return Err("Only 16-bit audio is supported".to_owned());
    }
    let is = |field: &str, wanted: u32| number(field).is_none_or(|n| n == f64::from(wanted));
    if !is("rate", MIC_RATE) || !is("channels", MIC_CHANNELS) {
        return Err("Only 48 kHz mono is supported".to_owned());
    }
    Ok(PcmStream { stream, hold: message.get("hold") == Some(&Value::Bool(true)) })
}

/// `pactl load-module` arguments for a pipe source reading s16le mono 48 kHz from `fifo`.
pub fn pipe_source_args(fifo: &str) -> [String; 8] {
    [
        "load-module".to_owned(),
        "module-pipe-source".to_owned(),
        format!("source_name={PULSE_SOURCE}"),
        format!("file={fifo}"),
        "format=s16le".to_owned(),
        format!("rate={MIC_RATE}"),
        format!("channels={MIC_CHANNELS}"),
        format!("source_properties=\"device.description='{MIC_DEVICE_NAME}'\""),
    ]
}

/// The pipe sources CalmOS left behind (a crash while the mic was on), from `pactl list short modules`.
pub fn leftover_modules(list: &str) -> Vec<u32> {
    let name = format!("source_name={PULSE_SOURCE}");
    short_indexes(list, |cols| cols.get(1) == Some(&"module-pipe-source") && cols.get(2).is_some_and(|args| args.contains(&name)))
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MicEvent {
    Stop,
    Hold(bool),
}

/// The phone's `mic.stop` and `mic.state`.
pub fn mic_event(message: &Value) -> Option<MicEvent> {
    match text_of(message, "t")? {
        "mic.stop" => Some(MicEvent::Stop),
        "mic.state" => Some(MicEvent::Hold(message.get("hold")?.as_bool()?)),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn takes_the_phones_stream_and_refuses_what_it_would_play_wrong() {
        let whole = json!({ "t": "mic.start", "stream": 7, "codec": "pcm", "bits": 16, "rate": 48000, "channels": 1, "hold": true });
        assert_eq!(parse_pcm_stream(&whole), Ok(PcmStream { stream: 7, hold: true }));
        assert_eq!(parse_pcm_stream(&json!({ "stream": 7 })), Ok(PcmStream { stream: 7, hold: false }));
        for (message, why) in [
            (json!({ "stream": 7, "codec": "opus" }), "This computer can't play opus"),
            (json!({ "stream": 7, "rate": 44100 }), "Only 48 kHz mono is supported"),
            (json!({ "stream": 7, "channels": 2 }), "Only 48 kHz mono is supported"),
            (json!({ "stream": 7, "bits": 24 }), "Only 16-bit audio is supported"),
            (json!({ "codec": "pcm" }), "No stream"),
            (json!(null), "No stream"),
        ] {
            assert_eq!(parse_pcm_stream(&message), Err(why.to_owned()));
        }
    }

    #[test]
    fn finds_only_its_own_leftover_pipe_sources() {
        let list = "12\tmodule-pipe-source\tsource_name=calmos_phone_mic file=/tmp/a/mic format=s16le\t\n\
                    13\tmodule-pipe-source\tsource_name=other file=/tmp/b\t\n\
                    14\tmodule-null-sink\tsink_name=calmos_phone_mic\t";
        assert_eq!(leftover_modules(list), [12]);
        assert_eq!(leftover_modules(""), [0; 0]);
    }

    #[test]
    fn reads_the_phones_events() {
        assert_eq!(mic_event(&json!({ "t": "mic.stop" })), Some(MicEvent::Stop));
        assert_eq!(mic_event(&json!({ "t": "mic.state", "hold": false })), Some(MicEvent::Hold(false)));
        assert_eq!(mic_event(&json!({ "t": "mic.state" })), None);
        assert_eq!(mic_event(&json!({ "t": "camera.stop" })), None);
    }
}
