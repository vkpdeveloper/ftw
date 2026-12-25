//! The phone's stream chunks put back together into access units, and what is inside one.

use std::sync::Arc;
use std::time::{Duration, Instant};

const FLAG_KEY: u8 = 0x01;
const FLAG_CONFIG: u8 = 0x02;
const FLAG_CONTINUED: u8 = 0x80;
const HEADER: usize = 8;
/// Most bytes of a unit in one chunk: a protocol stream chunk less its header.
const ROOM: usize = 60_000 - HEADER;
/// Most bytes held for one access unit; a phone that keeps continuing past this gets the unit dropped.
const MAX_ACCESS_UNIT: usize = 8 * 1024 * 1024;
const KEY_FRAME_EVERY: Duration = Duration::from_secs(1);

pub(crate) const NAL_IDR: u8 = 5;
pub(crate) const NAL_SPS: u8 = 7;
pub(crate) const NAL_PPS: u8 = 8;

/// Takes a stream's bytes from any thread, as `calm_types` has it.
pub type ByteSink = Arc<dyn Fn(&[u8]) + Send + Sync>;

/// One picture as the phone encoded it (H.264, Annex B), or one frame of its sound (AAC).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct AccessUnit {
    pub key: bool,
    /// Holds the decoder's configuration: parameter sets for video, the AudioSpecificConfig for sound.
    pub config: bool,
    /// On the phone's clock, the same one for video and sound.
    pub pts_us: u64,
    pub data: Vec<u8>,
}

/// Rebuilds access units from chunks: 1 byte of flags, 7 bytes of big-endian time in microseconds,
/// then the unit's bytes. A chunk shorter than the limit ends its unit right away; a full one waits
/// for either a continuation or the next unit.
#[derive(Default)]
pub(crate) struct Assembler {
    held: Option<AccessUnit>,
}

impl Assembler {
    /// The units this chunk completes: at most the one held before it, and its own.
    pub fn push(&mut self, chunk: &[u8]) -> impl Iterator<Item = AccessUnit> + use<> {
        let [before, own] = self.take(chunk);
        before.into_iter().chain(own)
    }

    fn take(&mut self, chunk: &[u8]) -> [Option<AccessUnit>; 2] {
        let Some((header, body)) = chunk.split_first_chunk::<HEADER>() else { return [None, None] };
        let flags = header[0];
        let mut before = None;
        if flags & FLAG_CONTINUED == 0 {
            let pts_us = u64::from_be_bytes(*header) & 0x00ff_ffff_ffff_ffff;
            let unit = AccessUnit { key: flags & FLAG_KEY != 0, config: flags & FLAG_CONFIG != 0, pts_us, data: Vec::new() };
            before = self.held.replace(unit);
        }
        // A continuation whose start was lost has nothing to add to.
        let Some(unit) = &mut self.held else { return [before, None] };
        if unit.data.len() + body.len() > MAX_ACCESS_UNIT {
            self.held = None;
            return [before, None];
        }
        unit.data.extend_from_slice(body);
        let own = if body.len() < ROOM { self.held.take() } else { None };
        [before, own]
    }
}

/// The NAL units in Annex B bytes, header byte first, without their start codes.
pub(crate) fn nal_units(annex_b: &[u8]) -> impl Iterator<Item = &[u8]> {
    let mut rest = start_code(annex_b).map(|at| &annex_b[at + 3..]);
    std::iter::from_fn(move || {
        let from = rest?;
        let next = start_code(from);
        rest = next.map(|at| &from[at + 3..]);
        let mut nal = &from[..next.unwrap_or(from.len())];
        // Zeros before a start code belong to the code: a NAL never ends in one.
        while let [head @ .., 0] = nal {
            nal = head;
        }
        Some(nal)
    })
    .filter(|nal| !nal.is_empty())
}

fn start_code(bytes: &[u8]) -> Option<usize> {
    // Stepping by where a 1 can be skips most of a large picture three bytes at a time.
    let mut i = 2;
    while i < bytes.len() {
        match bytes[i] {
            0 => i += 1,
            1 if bytes[i - 1] == 0 && bytes[i - 2] == 0 => return Some(i - 2),
            _ => i += 3,
        }
    }
    None
}

pub(crate) fn nal_kind(nal: &[u8]) -> u8 {
    nal.first().map_or(0, |b| b & 0x1f)
}

/// The SPS and PPS NAL units in Annex B bytes, each behind a 4-byte start code. Empty when there are none.
pub(crate) fn parameter_sets(annex_b: &[u8]) -> Vec<u8> {
    let mut out = Vec::new();
    for nal in nal_units(annex_b) {
        match nal_kind(nal) {
            NAL_SPS | NAL_PPS => {
                out.extend_from_slice(&[0, 0, 0, 1]);
                out.extend_from_slice(nal);
            }
            // Only pictures come after the sets, and a key frame is long.
            1..=NAL_IDR => break,
            _ => {}
        }
    }
    out
}

/// Asks for a key frame at once, then at most once a second while one is still missing.
#[derive(Default)]
pub(crate) struct KeyFrameAsker {
    last: Option<Instant>,
}

impl KeyFrameAsker {
    pub fn ask(&mut self, now: Instant) -> bool {
        let due = self.last.is_none_or(|last| now.saturating_duration_since(last) >= KEY_FRAME_EVERY);
        if due {
            self.last = Some(now);
        }
        due
    }
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// Splits one access unit into chunks the way the phone does.
    pub(crate) fn pack(data: &[u8], flags: u8, pts_us: u64) -> Vec<Vec<u8>> {
        let mut parts: Vec<&[u8]> = data.chunks(ROOM).collect();
        if parts.is_empty() {
            parts.push(&[]);
        }
        parts
            .into_iter()
            .enumerate()
            .map(|(i, part)| {
                let mut chunk = pts_us.to_be_bytes().to_vec();
                chunk[0] = if i == 0 { flags } else { flags | FLAG_CONTINUED };
                chunk.extend_from_slice(part);
                chunk
            })
            .collect()
    }

    fn feed(assembler: &mut Assembler, chunks: &[Vec<u8>]) -> Vec<AccessUnit> {
        chunks.iter().flat_map(|c| assembler.push(c)).collect()
    }

    #[test]
    fn units_come_back_whole_whatever_their_size() {
        for len in [0, 1, ROOM - 1, ROOM + 1, 3 * ROOM + 17] {
            let data: Vec<u8> = (0..len).map(|i| i as u8).collect();
            let units = feed(&mut Assembler::default(), &pack(&data, FLAG_KEY | FLAG_CONFIG, 1 << 40));
            assert_eq!(units, [AccessUnit { key: true, config: true, pts_us: 1 << 40, data }], "{len} bytes");
        }
    }

    #[test]
    fn a_unit_that_fills_its_last_chunk_ends_with_the_next_one() {
        let mut assembler = Assembler::default();
        assert!(feed(&mut assembler, &pack(&vec![7; ROOM], 0, 5)).is_empty());
        let units = feed(&mut assembler, &pack(&[1], 0, 6));
        assert_eq!(units.iter().map(|u| (u.pts_us, u.data.len())).collect::<Vec<_>>(), [(5, ROOM), (6, 1)]);
    }

    #[test]
    fn broken_chunks_are_dropped_and_the_next_unit_is_whole() {
        let mut assembler = Assembler::default();
        assert!(feed(&mut assembler, &[vec![1, 2, 3]]).is_empty());
        // A continuation whose start was lost.
        assert!(feed(&mut assembler, &pack(&vec![1; ROOM + 5], 0, 1)[1..]).is_empty());
        // One that never ends is dropped at the cap, with its later continuations.
        let full = pack(&vec![1; 2 * ROOM], 0, 2);
        assert!(assembler.push(&full[0]).next().is_none());
        for _ in 0..=MAX_ACCESS_UNIT / ROOM {
            assert!(assembler.push(&full[1]).next().is_none());
        }
        assert_eq!(feed(&mut assembler, &pack(&[9], 0, 3)).len(), 1);
    }

    #[test]
    fn nal_units_split_on_both_start_codes() {
        let bytes = [0, 0, 0, 1, 0x67, 1, 2, 0, 0, 1, 0x68, 3, 0, 0, 0, 1, 0x65, 0, 0, 3, 1, 5];
        let nals: Vec<&[u8]> = nal_units(&bytes).collect();
        assert_eq!(nals, [&[0x67, 1, 2][..], &[0x68, 3], &[0x65, 0, 0, 3, 1, 5]]);
        assert_eq!(parameter_sets(&bytes), [0, 0, 0, 1, 0x67, 1, 2, 0, 0, 0, 1, 0x68, 3]);
        assert!(parameter_sets(&bytes[12..]).is_empty());
    }

    #[test]
    fn a_missing_key_frame_is_asked_for_at_once_then_once_a_second() {
        let mut asker = KeyFrameAsker::default();
        let start = Instant::now();
        let asked = [0, 16, 999, 1000, 1500, 2000].map(|ms| asker.ask(start + Duration::from_millis(ms)));
        assert_eq!(asked, [true, false, false, true, false, true]);
    }
}
