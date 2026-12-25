//! A MOV movie of still JPEG pictures, for a run's step film: each picture is one sample that shows for its own time.
//! Nothing is decoded or encoded here; the pictures go in as they are, and every one is a key frame. The Mac's own
//! video player and most others open it.

/// The movie's clock: 1000 ticks a second, so durations are in ms.
const TIMESCALE: u32 = 1000;

pub struct MovFrame {
    /// One baseline JPEG, the movie's size.
    pub jpeg: Vec<u8>,
    pub ms: u32,
}

/// The unity matrix every track and movie header carries.
const MATRIX: [u32; 9] = [0x0001_0000, 0, 0, 0, 0x0001_0000, 0, 0, 0, 0x4000_0000];

/// Big-endian fields, one after another.
#[derive(Default)]
struct Bytes(Vec<u8>);

impl Bytes {
    fn u16(mut self, values: &[u16]) -> Self {
        self.0.extend(values.iter().flat_map(|value| value.to_be_bytes()));
        self
    }

    fn u32(mut self, values: impl IntoIterator<Item = u32>) -> Self {
        self.0.extend(values.into_iter().flat_map(u32::to_be_bytes));
        self
    }

    fn raw(mut self, bytes: &[u8]) -> Self {
        self.0.extend_from_slice(bytes);
        self
    }

    fn zeros(mut self, count: usize) -> Self {
        self.0.resize(self.0.len() + count, 0);
        self
    }

    /// Text led by its length and padded to `size` bytes, as MOV names its compressors.
    fn pascal(self, text: &str, size: usize) -> Self {
        self.raw(&[text.len() as u8]).raw(text.as_bytes()).zeros(size - 1 - text.len())
    }

    fn boxed(self, kind: &[u8; 4]) -> Vec<u8> {
        Self::default().u32([self.0.len() as u32 + 8]).raw(kind).raw(&self.0).0
    }
}

fn plain() -> Bytes {
    Bytes::default()
}

/// The start of a full box: version 0 and its flags.
fn full(flags: u32) -> Bytes {
    plain().u32([flags])
}

fn parent(kind: &[u8; 4], children: &[&[u8]]) -> Vec<u8> {
    children.iter().fold(plain(), |all, child| all.raw(child)).boxed(kind)
}

fn is_jpeg(bytes: &[u8]) -> bool {
    bytes.len() > 4 && bytes.starts_with(&[0xff, 0xd8, 0xff])
}

/// The movie: ftyp, then the pictures in mdat, then moov, which says where each one is and how long it shows. `None`
/// with no pictures, with one that isn't a JPEG, or past 4 GB, which a step film never nears.
pub fn jpeg_mov(frames: &[MovFrame], width: u16, height: u16) -> Option<Vec<u8>> {
    if frames.is_empty() || frames.iter().any(|frame| !is_jpeg(&frame.jpeg)) {
        return None;
    }
    let count = u32::try_from(frames.len()).ok()?;
    let mut movie = plain().raw(b"qt  ").u32([0x200]).raw(b"qt  ").boxed(b"ftyp");
    let data: usize = frames.iter().map(|frame| frame.jpeg.len()).sum();
    u32::try_from(movie.len() + 8 + data).ok()?;
    movie.extend(plain().u32([data as u32 + 8]).raw(b"mdat").0);
    let mut offsets = Vec::with_capacity(frames.len());
    for frame in frames {
        offsets.push(movie.len() as u32);
        movie.extend_from_slice(&frame.jpeg);
    }

    let durations = || frames.iter().map(|frame| frame.ms.max(1));
    let total: u32 = durations().sum();
    // Runs of equal durations, as stts keeps them.
    let mut runs: Vec<(u32, u32)> = Vec::new();
    for ms in durations() {
        match runs.last_mut() {
            Some((count, same)) if *same == ms => *count += 1,
            _ => runs.push((1, ms)),
        }
    }

    let mvhd = full(0).u32([0, 0, TIMESCALE, total, 0x0001_0000]).u16(&[0x0100]).zeros(10).u32(MATRIX).zeros(24).u32([2]).boxed(b"mvhd");
    // Enabled, in the movie and in its preview.
    let tkhd = full(7).u32([0, 0, 1, 0, total]).zeros(16).u32(MATRIX).u32([u32::from(width) << 16, u32::from(height) << 16]).boxed(b"tkhd");
    let mdhd = full(0).u32([0, 0, TIMESCALE, total]).u16(&[0x7fff, 0]).boxed(b"mdhd");
    let hdlr = full(0).raw(b"mhlrvide").zeros(12).pascal("VideoHandler", 13).boxed(b"hdlr");
    let vmhd = full(1).zeros(8).boxed(b"vmhd");
    let dhlr = full(0).raw(b"dhlralis").zeros(12).pascal("DataHandler", 12).boxed(b"hdlr");
    // One data reference: this file itself.
    let dinf = parent(b"dinf", &[&full(0).u32([1]).raw(&full(1).boxed(b"alis")).boxed(b"dref")]);
    let jpeg = plain()
        .zeros(6)
        .u16(&[1, 0, 0]) // data reference, version, revision
        .u32([0, 0, 0x200]) // vendor, temporal quality, spatial quality: normal
        .u16(&[width, height])
        .u32([72 << 16, 72 << 16, 0]) // dpi, data size
        .u16(&[1]) // frames per sample
        .pascal("Photo - JPEG", 32)
        .u16(&[24, 0xffff]) // depth, no colour table
        .boxed(b"jpeg");
    let stsd = full(0).u32([1]).raw(&jpeg).boxed(b"stsd");
    let stts = full(0).u32([runs.len() as u32]).u32(runs.iter().flat_map(|&(count, ms)| [count, ms])).boxed(b"stts");
    // Each picture is a chunk of its own.
    let stsc = full(0).u32([1, 1, 1, 1]).boxed(b"stsc");
    let stsz = full(0).u32([0, count]).u32(frames.iter().map(|frame| frame.jpeg.len() as u32)).boxed(b"stsz");
    let stco = full(0).u32([count]).u32(offsets).boxed(b"stco");
    let stbl = parent(b"stbl", &[&stsd, &stts, &stsc, &stsz, &stco]);
    let minf = parent(b"minf", &[&vmhd, &dhlr, &dinf, &stbl]);
    let mdia = parent(b"mdia", &[&mdhd, &hdlr, &minf]);
    let trak = parent(b"trak", &[&tkhd, &mdia]);
    movie.extend(parent(b"moov", &[&mvhd, &trak]));
    Some(movie)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn each_picture_is_a_sample_of_its_own_with_its_time() {
        let picture = |fill: u8, len: usize| [&[0xff, 0xd8, 0xff][..], &vec![fill; len]].concat();
        let pictures = [picture(1, 40), picture(2, 70)];
        let frames: Vec<_> = pictures.iter().zip([1_000, 2_000]).map(|(jpeg, ms)| MovFrame { jpeg: jpeg.clone(), ms }).collect();
        let movie = jpeg_mov(&frames, 540, 796).expect("a movie");
        let u32_at = |at: usize| u32::from_be_bytes(movie[at..at + 4].try_into().expect("four bytes"));

        let mut kinds = Vec::new();
        let mut at = 0;
        while at < movie.len() {
            kinds.push(String::from_utf8_lossy(&movie[at + 4..at + 8]).into_owned());
            at += u32_at(at) as usize;
        }
        assert_eq!((kinds.join(" ").as_str(), at), ("ftyp mdat moov", movie.len()));

        // The `count` numbers `skip` bytes after a box's name.
        let numbers = |name: &[u8; 4], skip: usize, count: usize| -> Vec<u32> {
            let at = movie.windows(4).position(|four| four == name).expect("a box") + 4 + skip;
            (0..count).map(|i| u32_at(at + i * 4)).collect()
        };
        let places = numbers(b"stco", 4, 3);
        assert_eq!(places[0], 2);
        for (place, picture) in places[1..].iter().zip(&pictures) {
            assert!(movie[*place as usize..].starts_with(picture));
        }
        assert_eq!(numbers(b"stts", 4, 5), [2, 1, 1_000, 1, 2_000]);
        assert_eq!(numbers(b"mvhd", 12, 2), [1_000, 3_000]);
        assert_eq!(numbers(b"tkhd", 76, 2), [540 << 16, 796 << 16]);
    }

    #[test]
    fn takes_jpegs_only_and_at_least_one() {
        assert!(jpeg_mov(&[], 2, 2).is_none());
        assert!(jpeg_mov(&[MovFrame { jpeg: b"\x89PNG\r\n".to_vec(), ms: 1 }], 2, 2).is_none());
    }
}
