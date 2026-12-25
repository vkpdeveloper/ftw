//! How sharp a stream the window asks the phone for.

use serde_json::Value;

use crate::frame::Size;
use crate::util::{number, round};

/// Long side, in pixels, the computer may ask for; the phone also caps it at its own screen.
pub const STREAM_MIN: u32 = 480;
pub const STREAM_MAX: u32 = 1920;
const BITRATE_MIN: u64 = 800_000;
const BITRATE_MAX: u64 = 12_000_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct StreamTarget {
    /// Long side in pixels.
    pub max_size: u32,
    /// Bits per second.
    pub bitrate: u64,
}

/// To the nearest 100 kbit/s.
fn even_rate(bits: f64) -> u64 {
    round(bits / 100_000.0) as u64 * 100_000
}

/// The stream that is sharp at `screen` on a display of `scale` device pixels per logical pixel,
/// and no larger: the long side in steps of 16, and a bit rate for that many pixels at 30 fps.
pub fn stream_target(screen: Size, scale: f64) -> StreamTarget {
    let scale = if scale.is_finite() && scale > 0.0 { scale } else { 1.0 };
    let long = screen.long().max(1.0);
    let ratio = screen.short().max(0.0) / long;
    let max_size = ((long * scale / 16.0).ceil() as u32).saturating_mul(16).clamp(STREAM_MIN, STREAM_MAX);
    let pixels = f64::from(max_size) * f64::from(max_size) * ratio;
    StreamTarget { max_size, bitrate: even_rate(pixels * 3.6).clamp(BITRATE_MIN, BITRATE_MAX) }
}

/// The bit rate a share starts at under the `ceiling` it asks for, or `None` to start at it.
///
/// Over a relayed Tailscale path, which often carries only a few Mbit/s, a share starts at the
/// lower of 60% of the ceiling and 2 Mbit/s, so the first key frames do not queue up behind the
/// relay. The ceiling stays, so the phone's adaptive bit rate climbs back as the link keeps up.
pub fn start_bitrate(ceiling: Option<u64>, relayed: bool) -> Option<u64> {
    let ceiling = ceiling.filter(|c| relayed && *c > 0)?;
    let start = even_rate((ceiling as f64 * 0.6).min(2_000_000.0)).max(ceiling.min(BITRATE_MIN));
    (start < ceiling).then_some(start)
}

/// A new stream is worth asking for only when its size differs by 15% or more, so a resize does not
/// ask on every pixel.
pub fn worth_asking(current: Option<StreamTarget>, next: StreamTarget) -> bool {
    current.is_none_or(|now| f64::from(next.max_size.abs_diff(now.max_size)) / f64::from(now.max_size) >= 0.15)
}

/// The `screen.set` reply: the frame size the phone switches to, if it said one that makes sense.
pub fn parse_screen_set(reply: &Value) -> Option<Size> {
    let size = Size::new(number(reply, "width")?, number(reply, "height")?);
    (size.width > 0.0 && size.height > 0.0).then_some(size)
}

/// What the window says once the phone answered a `screen.start` that asked for the low-latency
/// encoder: nothing when it runs, or why it does not. `said` is the reply's `lowLatency`, which
/// phones without the test leave out.
pub fn low_latency_note(asked: bool, said: Option<bool>) -> Option<&'static str> {
    match said {
        _ if !asked => None,
        Some(true) => None,
        Some(false) => Some("The phone's encoder turned down the low-latency settings, so it uses the usual ones."),
        None => Some("This phone has no low-latency encoder yet. Update the app on the phone to try it."),
    }
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;

    #[test]
    fn the_stream_matches_the_window_in_device_pixels_within_its_caps() {
        let cases = [
            ((300.0, 667.0), 2.0, 1344, None),
            ((667.0, 300.0), 2.0, 1344, None),
            ((180.0, 400.0), 1.0, STREAM_MIN, None),
            ((2000.0, 4000.0), 3.0, STREAM_MAX, Some(6_600_000)),
            ((4000.0, 4000.0), 1.0, STREAM_MAX, Some(12_000_000)),
            ((10.0, 20.0), 1.0, STREAM_MIN, Some(800_000)),
            ((300.0, 600.0), f64::NAN, 608, None),
        ];
        for ((w, h), scale, max_size, bitrate) in cases {
            let target = stream_target(Size::new(w, h), scale);
            assert_eq!(target.max_size, max_size, "{w}x{h}");
            assert!(bitrate.is_none_or(|b| b == target.bitrate), "{w}x{h} {}", target.bitrate);
        }
    }

    #[test]
    fn only_a_real_change_is_worth_a_new_stream() {
        let to = |max_size| StreamTarget { max_size, bitrate: 4_000_000 };
        let now = Some(to(1280));
        assert!(worth_asking(None, to(1280)));
        assert!(!worth_asking(now, to(1344)));
        assert!(worth_asking(now, to(960)));
        assert!(worth_asking(now, to(1920)));
    }

    #[test]
    fn a_relayed_share_starts_low_and_any_other_at_its_ceiling() {
        for (ceiling, relayed, start) in [
            (Some(6_000_000), true, Some(2_000_000)),
            (Some(2_000_000), true, Some(1_200_000)),
            (Some(1_000_000), true, Some(800_000)),
            (Some(800_000), true, None),
            (Some(500_000), true, None),
            (Some(6_000_000), false, None),
            (Some(0), true, None),
            (None, true, None),
        ] {
            assert_eq!(start_bitrate(ceiling, relayed), start, "{ceiling:?} {relayed}");
        }
    }

    #[test]
    fn the_screen_set_reply_is_read_only_when_it_makes_sense() {
        assert_eq!(parse_screen_set(&json!({ "width": 576, "height": 1280, "awake": true })), Some(Size::new(576.0, 1280.0)));
        for broken in [json!({ "width": 0, "height": 1280 }), json!({ "width": "576", "height": 1280 }), json!(null), json!({})] {
            assert_eq!(parse_screen_set(&broken), None);
        }
    }

    #[test]
    fn a_phone_without_the_low_latency_test_is_told_apart_from_an_encoder_that_turned_it_down() {
        assert_eq!(low_latency_note(false, Some(false)), None);
        assert_eq!(low_latency_note(true, Some(true)), None);
        assert!(low_latency_note(true, None).unwrap().contains("Update the app"));
        assert!(low_latency_note(true, Some(false)).unwrap().contains("usual ones"));
    }
}
