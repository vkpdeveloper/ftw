//! A fragmented MP4, written front to back and never gone back to: a recording cut short plays up
//! to its last part.

use rune::native_surface::Matrix;

use crate::picture::{Color, Turn};
use crate::unit::{NAL_PPS, NAL_SPS, nal_kind, nal_units};

/// Ticks a second of the picture's times.
pub(crate) const VIDEO_RATE: u64 = 90_000;
/// Samples in one AAC frame.
pub(crate) const AAC_FRAME: u64 = 1024;

const VIDEO_TRACK: u32 = 1;
const SOUND_TRACK: u32 = 2;

/// The phone's sound as it sends it: AAC-LC.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct SoundFormat {
    /// The AudioSpecificConfig.
    pub config: Vec<u8>,
    pub rate: u32,
    pub channels: u16,
}

/// What the file says at its start, before the first picture.
pub(crate) struct Header<'a> {
    pub width: u32,
    pub height: u32,
    pub turn: Turn,
    pub color: Color,
    /// The parameter sets (Annex B) of each kind of picture in the file, in the order of [`Run::entry`].
    pub sets: [&'a [u8]; 2],
    pub sound: Option<&'a SoundFormat>,
}

pub(crate) struct Sample {
    pub data: Vec<u8>,
    pub duration: u32,
    pub key: bool,
}

/// Samples that follow one another.
#[derive(Default)]
pub(crate) struct Run {
    /// Which of the header's parameter sets they were made with.
    pub entry: usize,
    pub start: u64,
    pub samples: Vec<Sample>,
}

#[derive(Default)]
pub(crate) struct Muxer {
    written: u64,
    parts: u32,
    /// Each key frame's time, where its part is, and its place in it, from 1.
    keys: Vec<(u64, u64, u32)>,
}

impl Muxer {
    pub fn header(&mut self, header: &Header) -> Option<Vec<u8>> {
        let mut out = Vec::new();
        atom(&mut out, b"ftyp", |b| b.extend_from_slice(b"iso5\0\0\x02\0iso5iso6mp41avc1"));
        let configs = [avc_config(header.sets[0])?, avc_config(header.sets[1])?];
        atom(&mut out, b"moov", |b| {
            full(b, b"mvhd", 0, 0, |b| {
                words(b, &[0, 0, 1000, 0, 0x10000, 0x0100_0000, 0, 0]);
                words(b, &[0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x4000_0000]);
                words(b, &[0, 0, 0, 0, 0, 0, SOUND_TRACK + 1]);
            });
            atom(b, b"trak", |b| video_track(b, header, &configs));
            if let Some(sound) = header.sound {
                atom(b, b"trak", |b| sound_track(b, sound));
            }
            atom(b, b"mvex", |b| {
                for track in [Some(VIDEO_TRACK), header.sound.map(|_| SOUND_TRACK)].into_iter().flatten() {
                    full(b, b"trex", 0, 0, |b| words(b, &[track, 1, 0, 0, 0]));
                }
            });
        });
        self.written += out.len() as u64;
        Some(out)
    }

    /// One part of the file. A run with no samples is left out.
    pub fn part(&mut self, video: &Run, sound: &Run) -> Vec<u8> {
        self.parts += 1;
        let mut time = video.start;
        for (sample, place) in video.samples.iter().zip(1..) {
            if sample.key {
                self.keys.push((time, self.written, place));
            }
            time += u64::from(sample.duration);
        }
        let runs = [(VIDEO_TRACK, video), (SOUND_TRACK, sound)].into_iter().filter(|(_, run)| !run.samples.is_empty());
        let mut out = Vec::new();
        // Where each run says its bytes start, filled in once the length of what comes before is known.
        let mut offsets = Vec::new();
        atom(&mut out, b"moof", |b| {
            full(b, b"mfhd", 0, 0, |b| words(b, &[self.parts]));
            for (track, run) in runs.clone() {
                atom(b, b"traf", |b| {
                    // Offsets from this part's start, and which sample description.
                    full(b, b"tfhd", 0, 0x02_0002, |b| words(b, &[track, run.entry as u32 + 1]));
                    full(b, b"tfdt", 1, 0, |b| b.extend_from_slice(&run.start.to_be_bytes()));
                    // Each sample with its length in time, its size and its flags.
                    full(b, b"trun", 0, 0x701, |b| {
                        words(b, &[run.samples.len() as u32]);
                        offsets.push(b.len());
                        words(b, &[0]);
                        for sample in &run.samples {
                            let flags = if sample.key { 0x0200_0000 } else { 0x0101_0000 };
                            words(b, &[sample.duration, sample.data.len() as u32, flags]);
                        }
                    });
                });
            }
        });
        let mut at = out.len() + 8;
        for (place, (_, run)) in offsets.into_iter().zip(runs.clone()) {
            out[place..place + 4].copy_from_slice(&(at as u32).to_be_bytes());
            at += run.samples.iter().map(|sample| sample.data.len()).sum::<usize>();
        }
        atom(&mut out, b"mdat", |b| runs.flat_map(|(_, run)| &run.samples).for_each(|sample| b.extend_from_slice(&sample.data)));
        self.written += out.len() as u64;
        out
    }

    /// The end of the file: where its key frames are, so players can skip through it.
    pub fn end(&self) -> Vec<u8> {
        let mut out = Vec::new();
        atom(&mut out, b"mfra", |b| {
            full(b, b"tfra", 1, 0, |b| {
                // One byte for the track and the run, four for the sample.
                words(b, &[VIDEO_TRACK, 3, self.keys.len() as u32]);
                for (time, at, place) in &self.keys {
                    b.extend_from_slice(&time.to_be_bytes());
                    b.extend_from_slice(&at.to_be_bytes());
                    b.extend_from_slice(&[1, 1]);
                    words(b, &[*place]);
                }
            });
            let len = b.len() as u32 + 16;
            full(b, b"mfro", 0, 0, |b| words(b, &[len]));
        });
        out
    }
}

fn atom(out: &mut Vec<u8>, kind: &[u8; 4], fill: impl FnOnce(&mut Vec<u8>)) {
    let start = out.len();
    out.extend_from_slice(&[0; 4]);
    out.extend_from_slice(kind);
    fill(out);
    let len = (out.len() - start) as u32;
    out[start..start + 4].copy_from_slice(&len.to_be_bytes());
}

fn full(out: &mut Vec<u8>, kind: &[u8; 4], version: u8, flags: u32, fill: impl FnOnce(&mut Vec<u8>)) {
    atom(out, kind, |b| {
        words(b, &[u32::from(version) << 24 | flags]);
        fill(b);
    });
}

fn words(out: &mut Vec<u8>, words: &[u32]) {
    out.extend(words.iter().flat_map(|word| word.to_be_bytes()));
}

fn halves(out: &mut Vec<u8>, halves: &[u16]) {
    out.extend(halves.iter().flat_map(|half| half.to_be_bytes()));
}

fn video_track(b: &mut Vec<u8>, header: &Header, configs: &[Vec<u8>; 2]) {
    const ONE: u32 = 0x10000;
    const MINUS: u32 = ONE.wrapping_neg();
    let (width, height) = (header.width << 16, header.height << 16);
    // The turn is a note to the player: the pictures stay as the phone made them.
    let ([a, down], [c, d], [x, y]) = match header.turn {
        Turn::None => ([ONE, 0], [0, ONE], [0, 0]),
        Turn::Right => ([0, ONE], [MINUS, 0], [height, 0]),
        Turn::Half => ([MINUS, 0], [0, MINUS], [width, height]),
        Turn::Left => ([0, MINUS], [ONE, 0], [0, width]),
    };
    full(b, b"tkhd", 0, 3, |b| {
        words(b, &[0, 0, VIDEO_TRACK, 0, 0, 0, 0, 0, 0]);
        words(b, &[a, down, 0, c, d, 0, x, y, 0x4000_0000]);
        words(b, &[width, height]);
    });
    media(b, VIDEO_RATE as u32, b"vide", |b| {
        full(b, b"vmhd", 0, 1, |b| words(b, &[0, 0]));
        tables(b, |b| {
            words(b, &[configs.len() as u32]);
            for config in configs {
                atom(b, b"avc1", |b| {
                    halves(b, &[0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0]);
                    halves(b, &[header.width as u16, header.height as u16]);
                    words(b, &[0x48_0000, 0x48_0000, 0]);
                    halves(b, &[1]);
                    b.extend_from_slice(&[0; 32]);
                    halves(b, &[0x18, 0xffff]);
                    atom(b, b"avcC", |b| b.extend_from_slice(config));
                    atom(b, b"colr", |b| {
                        let [primaries, transfer, matrix] = match header.color.matrix {
                            Matrix::Bt601 => [6, 6, 6],
                            Matrix::Bt709 => [1, 1, 1],
                            Matrix::Bt2020 => [9, 14, 9],
                        };
                        b.extend_from_slice(b"nclx");
                        halves(b, &[primaries, transfer, matrix]);
                        b.push(u8::from(header.color.full_range) << 7);
                    });
                });
            }
        });
    });
}

fn sound_track(b: &mut Vec<u8>, sound: &SoundFormat) {
    full(b, b"tkhd", 0, 3, |b| {
        words(b, &[0, 0, SOUND_TRACK, 0, 0, 0, 0, 0, 0x0100_0000]);
        words(b, &[0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x4000_0000, 0, 0]);
    });
    media(b, sound.rate, b"soun", |b| {
        full(b, b"smhd", 0, 0, |b| words(b, &[0]));
        tables(b, |b| {
            words(b, &[1]);
            atom(b, b"mp4a", |b| {
                halves(b, &[0, 0, 0, 1, 0, 0, 0, 0, sound.channels, 16, 0, 0]);
                // A rate past 16 bits is only in the config.
                words(b, &[u32::from(u16::try_from(sound.rate).unwrap_or(0)) << 16]);
                full(b, b"esds", 0, 0, |b| {
                    let config = &sound.config;
                    let len = config.len() as u8;
                    b.extend_from_slice(&[3, 23 + len, 0, 0, 0]);
                    // AAC, an audio stream, with no word on its buffer or bit rate.
                    b.extend_from_slice(&[4, 15 + len, 0x40, 0x15, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
                    b.extend_from_slice(&[5, len]);
                    b.extend_from_slice(config);
                    b.extend_from_slice(&[6, 1, 2]);
                });
            });
        });
    });
}

fn media(b: &mut Vec<u8>, rate: u32, handler: &[u8; 4], info: impl FnOnce(&mut Vec<u8>)) {
    atom(b, b"mdia", |b| {
        // No duration (it is in the parts), and no language ("und").
        full(b, b"mdhd", 0, 0, |b| words(b, &[0, 0, rate, 0, 0x55c4_0000]));
        full(b, b"hdlr", 0, 0, |b| {
            words(b, &[0]);
            b.extend_from_slice(handler);
            words(b, &[0, 0, 0]);
            b.push(0);
        });
        atom(b, b"minf", info);
    });
}

/// The sample tables: what the samples are, and none of them, as they are all in the parts.
fn tables(b: &mut Vec<u8>, descriptions: impl FnOnce(&mut Vec<u8>)) {
    atom(b, b"dinf", |b| {
        full(b, b"dref", 0, 0, |b| {
            words(b, &[1]);
            full(b, b"url ", 0, 1, |_| {});
        });
    });
    atom(b, b"stbl", |b| {
        full(b, b"stsd", 0, 0, descriptions);
        for (kind, len) in [(b"stts", 1), (b"stsc", 1), (b"stsz", 2), (b"stco", 1)] {
            full(b, kind, 0, 0, |b| words(b, &[0; 2][..len]));
        }
    });
}

/// The decoder configuration of an `avc1` entry, from Annex B parameter sets.
fn avc_config(sets: &[u8]) -> Option<Vec<u8>> {
    let of = |kind| nal_units(sets).filter(move |nal| nal_kind(nal) == kind);
    let first = of(NAL_SPS).next().filter(|sps| sps.len() > 3)?;
    let mut out = vec![1, first[1], first[2], first[3], 0xff];
    for (kind, marker) in [(NAL_SPS, 0xe0), (NAL_PPS, 0)] {
        out.push(marker | of(kind).count() as u8);
        for nal in of(kind) {
            halves(&mut out, &[nal.len() as u16]);
            out.extend_from_slice(nal);
        }
    }
    if [100, 110, 122, 244].contains(&first[1]) {
        // 4:2:0, 8 bits, no SPS extensions.
        out.extend_from_slice(&[0xfd, 0xf8, 0xf8, 0]);
    }
    Some(out)
}

/// An access unit as MP4 holds it: a length before each NAL unit in place of a start code. A key
/// frame has its parameter sets with it, so one that differs a little from the header's still plays.
pub(crate) fn sample_data(unit: &[u8], key: bool, sets: &[u8]) -> Vec<u8> {
    const NAL_DELIMITER: u8 = 9;
    const NAL_FILLER: u8 = 12;
    let mut out = Vec::with_capacity(unit.len() + sets.len() + 16);
    let own = |nal: &&[u8]| !matches!(nal_kind(nal), NAL_SPS | NAL_PPS | NAL_DELIMITER | NAL_FILLER);
    let sets = nal_units(if key { sets } else { &[] });
    for nal in sets.chain(nal_units(unit).filter(own)) {
        out.extend_from_slice(&(nal.len() as u32).to_be_bytes());
        out.extend_from_slice(nal);
    }
    out
}

/// One AAC-LC frame of silence.
pub(crate) fn silent_frame(channels: u16) -> &'static [u8] {
    // Per channel: gain 0, one long block, no bands, and no pulse, TNS or gain control. Around them
    // the element's id (a pair of channels or a single one) and tag, and the end mark.
    match channels {
        1 => &[0x00, 0x00, 0x00, 0x07],
        _ => &[0x20, 0x00, 0x00, 0x00, 0x00, 0x00, 0x0e],
    }
}
