//! Pictures on the clipboard: what is sent, how one is told from the next, and when to look.

use std::hash::{DefaultHasher, Hash, Hasher};

use calm_types::Millis;

/// Longest side sent to the phone; bigger images are scaled down.
pub const MAX_EDGE: u32 = 4096;
/// Bigger images are neither sent nor taken. Matches the phone.
pub const MAX_BYTES: usize = 40 * 1024 * 1024;

/// The clipboard format to fingerprint among the system's own names (`public.png`, `image/tiff`,
/// `CF_DIB`): a stored PNG first, else any other picture. Reading these gives the bytes as they lie
/// there, with no decoding, so the 1 s watch stays cheap.
pub fn raw_image_type<'a>(types: &[&'a str]) -> Option<&'a str> {
    let named = |words: &[&str]| {
        types.iter().copied().find(|name| {
            let name = name.to_ascii_lowercase();
            words.iter().any(|word| name.contains(word))
        })
    };
    named(&["png"]).or_else(|| named(&["tiff", "bmp", "dib", "jpg", "jpeg", "gif", "image"]))
}

/// Tells one image from the next without hashing all of it: the length plus up to 64 KB sampled
/// evenly across the bytes. Raw formats are compressed (PNG first), so a different image almost
/// always differs in length or in every sampled window after the first changed pixel. For one run
/// only, never saved.
pub fn sampled_hash(bytes: &[u8]) -> u64 {
    const SAMPLE: usize = 64;
    const COUNT: usize = 1024;
    let mut hash = DefaultHasher::new();
    bytes.len().hash(&mut hash);
    if bytes.len() <= SAMPLE * COUNT {
        hash.write(bytes);
    } else {
        let step = (bytes.len() - SAMPLE) / (COUNT - 1);
        for i in 0..COUNT {
            hash.write(&bytes[i * step..][..SAMPLE]);
        }
    }
    hash.finish()
}

/// The size to scale to so the long side is at most `max`, or `None` when it already fits.
pub fn fit_within(width: u32, height: u32, max: u32) -> Option<(u32, u32)> {
    let long = width.max(height);
    let scaled = |side: u32| ((f64::from(side) * f64::from(max) / f64::from(long)).round() as u32).max(1);
    (long > max).then(|| (scaled(width), scaled(height)))
}

pub fn is_png(bytes: &[u8]) -> bool {
    bytes.starts_with(b"\x89PNG\r\n\x1a\n")
}

/// A copy lands on the clipboard a moment after its key press: input this close before the last look
/// still counts as new.
const INPUT_SLACK_MS: Millis = 2000;
/// With nobody at the keys the clipboard is still looked at this often, for copies no input here made.
pub const IDLE_LOOK_MS: Millis = 30_000;
/// An image whose clipboard formats did not change is read again at most this often after fresh
/// input, and every [`IDLE_LOOK_MS`] without.
pub const IMAGE_RECHECK_MS: Millis = 5000;

/// Whether there may have been keyboard or mouse input since `since`. `idle_s` is the system's idle
/// time in whole seconds, rounded down, so the last input was at most `now - idle_s * 1000`.
pub fn input_since(now: Millis, idle_s: u64, since: Millis) -> bool {
    now - idle_s as Millis * 1000 > since - INPUT_SLACK_MS
}

/// Whether the clipboard watch looks now: after fresh input, or now and then without any.
pub fn clip_look_due(now: Millis, idle_s: u64, last_look: Millis) -> bool {
    input_since(now, idle_s, last_look) || now - last_look >= IDLE_LOOK_MS
}

#[derive(Clone, Copy, Debug)]
pub struct ImageLook {
    /// The cheap signals (the system's count of copies, formats, text) changed.
    pub signals_changed: bool,
    pub has_image: bool,
    pub idle_s: u64,
    pub last_read: Millis,
}

/// Whether to read the image bytes: when the cheap signals changed, or when an image with the same
/// formats has sat there a while and the person has been at the keys since it was last read (a second
/// screenshot keeps the first one's formats), or, with nobody at the keys, once per idle look, for an
/// image another app put there.
pub fn image_read_due(look: ImageLook, now: Millis) -> bool {
    let since = now - look.last_read;
    let again = (since >= IMAGE_RECHECK_MS && input_since(now, look.idle_s, look.last_read)) || since >= IDLE_LOOK_MS;
    look.signals_changed || (look.has_image && again)
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOW: Millis = 1_000_000;

    #[test]
    fn a_stored_png_is_read_before_other_formats() {
        for (types, want) in [
            (&["text/plain", "NeXT TIFF v4.0 pasteboard type", "Apple PNG pasteboard type"][..], Some("Apple PNG pasteboard type")),
            (&["public.utf8-plain-text", "public.tiff"], Some("public.tiff")),
            (&["CF_UNICODETEXT", "CF_DIBV5"], Some("CF_DIBV5")),
            (&["text/plain"], None),
        ] {
            assert_eq!(raw_image_type(types), want);
        }
    }

    #[test]
    fn a_changed_band_in_a_large_image_changes_the_fingerprint() {
        let mut big = vec![7; 30 * 1024 * 1024];
        let before = sampled_hash(&big);
        assert_eq!(sampled_hash(&big), before);
        assert_ne!(sampled_hash(&big[1..]), before);
        // Windows sit about 30 KB apart here, so any 64 KB band crosses one.
        big[12_000_000..12_065_536].fill(9);
        assert_ne!(sampled_hash(&big), before);
    }

    #[test]
    fn only_images_past_the_long_edge_are_scaled_keeping_their_shape() {
        for ((width, height), fit) in
            [((4096, 100), None), ((8192, 2000), Some((4096, 1000))), ((100, 10_000), Some((41, 4096))), ((1, 90_000), Some((1, 4096)))]
        {
            assert_eq!(fit_within(width, height, MAX_EDGE), fit);
        }
    }

    #[test]
    fn the_clipboard_is_looked_at_after_input_and_now_and_then_without() {
        for (idle_s, ago, due) in [
            (0, 1000, true),
            // A key press just before the last look may have copied after it: looked at once more.
            (2, 1000, true),
            (5, 1000, false),
            (60, 1000, false),
            (600, IDLE_LOOK_MS, true),
            // A computer that can't say how long it has been idle (0) is always looked at.
            (0, 1, true),
        ] {
            assert_eq!(clip_look_due(NOW, idle_s, NOW - ago), due, "idle {idle_s} s, looked {ago} ms ago");
        }
    }

    #[test]
    fn image_bytes_are_read_when_they_may_have_changed() {
        for (signals_changed, has_image, idle_s, ago, due) in [
            (true, true, 0, 1000, true),
            (true, false, 900, 1000, true),
            (false, true, 0, 1000, false),
            (false, false, 0, 60_000, false),
            // A second screenshot keeps the first one's formats.
            (false, true, 0, IMAGE_RECHECK_MS, true),
            (false, true, 60, IMAGE_RECHECK_MS, false),
            (false, true, 600, IDLE_LOOK_MS - 1, false),
            (false, true, 600, IDLE_LOOK_MS, true),
        ] {
            let look = ImageLook { signals_changed, has_image, idle_s, last_read: NOW - ago };
            assert_eq!(image_read_due(look, NOW), due, "{look:?}");
        }
    }
}
