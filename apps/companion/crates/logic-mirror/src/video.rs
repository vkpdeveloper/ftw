//! The screen's video as it comes off the wire: access units out of stream chunks, H.264 parameter
//! sets, and when to ask for a key frame. The sound comes in the same chunks.

use calm_types::Millis;

/// A chunk is 1 byte of flags, 7 bytes of big-endian presentation time in microseconds, then H.264
/// Annex B bytes. A long unit goes on in the next chunks, which have [`CONTINUED`] set.
const KEY: u8 = 0x01;
const CONFIG: u8 = 0x02;
const CONTINUED: u8 = 0x80;
const HEADER: usize = 8;
/// The most bytes a stream chunk takes, less the header.
const ROOM: usize = 60_000 - HEADER;
/// Most bytes held for one access unit; a phone that keeps continuing past this gets it dropped.
const MAX_ACCESS_UNIT: usize = 8 * 1024 * 1024;

/// One encoded frame, or the decoder's config.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AccessUnit {
    pub key: bool,
    pub config: bool,
    pub pts_us: u64,
    pub data: Vec<u8>,
}

impl AccessUnit {
    fn new(flags: u8, pts_us: u64) -> Self {
        Self { key: flags & KEY != 0, config: flags & CONFIG != 0, pts_us, data: Vec::new() }
    }
}

/// Rebuilds access units from a stream's chunks. A chunk shorter than the limit ends its unit right
/// away; a full one waits for either a continuation or the next unit.
#[derive(Debug, Default)]
pub struct AccessUnits {
    held: Option<AccessUnit>,
}

impl AccessUnits {
    /// The units `chunk` completes, oldest first; two at most.
    pub fn push(&mut self, chunk: &[u8]) -> Vec<AccessUnit> {
        let Some((header, body)) = chunk.split_first_chunk::<HEADER>() else { return Vec::new() };
        let flags = header[0];
        let mut out = Vec::new();
        if flags & CONTINUED == 0 {
            let pts_us = u64::from_be_bytes(*header) & 0x00ff_ffff_ffff_ffff;
            out.extend(self.held.replace(AccessUnit::new(flags, pts_us)));
        }
        // A continuation whose start was lost, or was dropped for its size.
        let Some(unit) = &mut self.held else { return out };
        if unit.data.len() + body.len() > MAX_ACCESS_UNIT {
            self.held = None;
            return out;
        }
        unit.data.extend_from_slice(body);
        if body.len() < ROOM {
            out.extend(self.held.take());
        }
        out
    }
}

const SPS: u8 = 7;
const PPS: u8 = 8;

/// The bodies of the NAL units in Annex B bytes, split on 3 and 4 byte start codes.
fn nal_units(annex_b: &[u8]) -> Vec<&[u8]> {
    let mut starts = Vec::new();
    let mut i = 0;
    while i + 3 <= annex_b.len() {
        if annex_b[i..i + 3] == [0, 0, 1] {
            starts.push((if i > 0 && annex_b[i - 1] == 0 { i - 1 } else { i }, i + 3));
            i += 3;
        } else {
            i += 1;
        }
    }
    let ends = starts.iter().skip(1).map(|&(start, _)| start).chain([annex_b.len()]);
    // Two start codes in a row can overlap; there is nothing between them.
    starts.iter().zip(ends).filter_map(|(&(_, body), end)| annex_b.get(body..end)).filter(|nal| !nal.is_empty()).collect()
}

/// `avc1.PPCCLL` from the first SPS in Annex B bytes, which is what a decoder is set up with.
pub fn avc_codec(annex_b: &[u8]) -> Option<String> {
    nal_units(annex_b).into_iter().find_map(|nal| match nal {
        [kind, profile, constraints, level, ..] if kind & 0x1f == SPS => Some(format!("avc1.{profile:02x}{constraints:02x}{level:02x}")),
        _ => None,
    })
}

/// Just the SPS and PPS, each behind a 4 byte start code; `None` without any. They differ from the
/// last ones when the phone turned or changed its stream's size, so the decoder is set up again.
pub fn parameter_sets(annex_b: &[u8]) -> Option<Vec<u8>> {
    let sets = nal_units(annex_b).into_iter().filter(|nal| matches!(nal[0] & 0x1f, SPS | PPS));
    let out = sets.flat_map(|nal| [&[0, 0, 0, 1], nal].concat()).collect::<Vec<u8>>();
    (!out.is_empty()).then_some(out)
}

/// When to ask the phone for a key frame (`screen.key`) while a decoder waits for one: at once, then
/// at most once a second, so a slow decoder never floods the phone.
#[derive(Clone, Copy, Debug, Default)]
pub struct KeyFrameAsker {
    last: Option<Millis>,
}

impl KeyFrameAsker {
    /// A key frame is needed: whether to ask now.
    pub fn ask(&mut self, now: Millis) -> bool {
        let due = self.last.is_none_or(|last| now - last >= 1000);
        if due {
            self.last = Some(now);
        }
        due
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// One access unit as the phone sends it, each chunk filled before the next.
    pub(crate) fn pack(data: &[u8], flags: u8, pts_us: u64) -> Vec<Vec<u8>> {
        let chunk = |(i, part): (usize, &[u8])| {
            let mut out = pts_us.to_be_bytes().to_vec();
            out[0] = if i == 0 { flags } else { flags | CONTINUED };
            out.extend_from_slice(part);
            out
        };
        data.chunks(ROOM).enumerate().map(chunk).collect()
    }

    #[test]
    fn a_long_unit_comes_through_whole_and_an_endless_one_is_dropped() {
        let mut units = AccessUnits::default();
        let whole = vec![5; MAX_ACCESS_UNIT - 1000];
        let out: Vec<_> = pack(&whole, KEY, 7).iter().flat_map(|c| units.push(c)).collect();
        assert_eq!(out.len(), 1);
        assert!(out[0].key && !out[0].config && out[0].pts_us == 7 && out[0].data == whole);

        let endless = pack(&vec![0; MAX_ACCESS_UNIT + 200_000], KEY, 1);
        for chunk in &endless[..endless.len() - 1] {
            assert_eq!(units.push(chunk), []);
        }
        // The next unit comes out on its own.
        let next = units.push(&pack(&[1, 2, 3], 0, 2)[0]);
        assert_eq!(next, [AccessUnit { key: false, config: false, pts_us: 2, data: vec![1, 2, 3] }]);
    }

    #[test]
    fn a_full_chunk_ends_with_the_next_unit_and_a_lost_start_is_skipped() {
        let mut units = AccessUnits::default();
        assert_eq!(units.push(&[1, 2, 3]), []);
        assert_eq!(units.push(&pack(&vec![0; ROOM + 5], 0, 1)[1]), []);
        assert_eq!(units.push(&pack(&vec![9; ROOM], KEY, 1 << 40)[0]), []);
        let out = units.push(&pack(&[4], CONFIG, 3)[0]);
        assert_eq!(out.len(), 2);
        assert!(out[0].key && out[0].pts_us == 1 << 40 && out[0].data.len() == ROOM);
        assert!(out[1].config && out[1].data == [4]);
    }

    #[test]
    fn the_parameter_sets_and_codec_of_a_key_frame() {
        let frame =
            |width: u8| [&[0, 0, 0, 1, 0x67, 0x42, 0xc0, 0x1f, width, 0, 0, 1, 0x68, 0xce, 0x3c, 0x80][..], &[0, 0, 1, 0x65, 9]].concat();
        let sets = parameter_sets(&frame(0x40)).unwrap();
        assert_eq!(sets, [0, 0, 0, 1, 0x67, 0x42, 0xc0, 0x1f, 0x40, 0, 0, 0, 1, 0x68, 0xce, 0x3c, 0x80]);
        assert_ne!(sets, parameter_sets(&frame(0x50)).unwrap());
        assert_eq!(avc_codec(&frame(0x40)).unwrap(), "avc1.42c01f");
        for none in [&[][..], &[0, 0, 1], &[0, 0, 1, 0, 0, 1], &[0, 0, 1, 0x65, 1, 2, 3, 4]] {
            assert_eq!((parameter_sets(none), avc_codec(none)), (None, None));
        }
    }

    #[test]
    fn a_waiting_decoder_asks_at_once_then_once_a_second() {
        let mut keys = KeyFrameAsker::default();
        let asked = [5_000, 5_000, 5_999, 6_000, 6_500].map(|now| keys.ask(now));
        assert_eq!(asked, [true, false, false, true, false]);
    }
}
