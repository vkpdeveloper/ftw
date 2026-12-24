//! A small QR code encoder (ISO/IEC 18004, model 2), byte mode only, for the pairing link.

/// How much of the code may be damaged and still read.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum QrEcc {
    L,
    #[default]
    M,
    Q,
    H,
}

/// The two format bits for each level, in L M Q H order.
const FORMAT_BITS: [u32; 4] = [1, 0, 3, 2];

/// Error correction codewords per block, by level then version 1 to 40.
#[rustfmt::skip]
const ECC_PER_BLOCK: [[usize; 40]; 4] = [
  [7, 10, 15, 20, 26, 18, 20, 24, 30, 18, 20, 24, 26, 30, 22, 24, 28, 30, 28, 28, 28, 28, 30, 30, 26, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30],
  [10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26, 26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28],
  [13, 22, 18, 26, 18, 24, 18, 22, 20, 24, 28, 26, 24, 20, 30, 24, 28, 28, 26, 30, 28, 30, 30, 30, 30, 28, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30],
  [17, 28, 22, 16, 22, 28, 26, 26, 24, 28, 24, 28, 22, 24, 24, 30, 28, 28, 26, 28, 30, 24, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30],
];

/// Error correction blocks, by level then version 1 to 40.
#[rustfmt::skip]
const BLOCKS: [[usize; 40]; 4] = [
  [1, 1, 1, 1, 1, 2, 2, 2, 2, 4, 4, 4, 4, 4, 6, 6, 6, 6, 7, 8, 8, 9, 9, 10, 12, 12, 12, 13, 14, 15, 16, 17, 18, 19, 19, 20, 21, 22, 24, 25],
  [1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16, 17, 17, 18, 20, 21, 23, 25, 26, 28, 29, 31, 33, 35, 37, 38, 40, 43, 45, 47, 49],
  [1, 1, 2, 2, 4, 4, 6, 6, 8, 8, 8, 10, 12, 16, 12, 17, 16, 18, 21, 20, 23, 23, 25, 27, 29, 34, 34, 35, 38, 40, 43, 45, 48, 51, 53, 56, 59, 62, 65, 68],
  [1, 1, 2, 4, 4, 4, 5, 6, 8, 8, 11, 11, 16, 16, 18, 16, 19, 21, 25, 25, 25, 34, 30, 32, 35, 37, 40, 42, 45, 48, 51, 54, 57, 60, 63, 66, 70, 74, 77, 81],
];

fn masked(mask: u32, x: usize, y: usize) -> bool {
    match mask {
        0 => (x + y).is_multiple_of(2),
        1 => y.is_multiple_of(2),
        2 => x.is_multiple_of(3),
        3 => (x + y).is_multiple_of(3),
        4 => (x / 3 + y / 2).is_multiple_of(2),
        5 => x * y % 2 + x * y % 3 == 0,
        6 => (x * y % 2 + x * y % 3).is_multiple_of(2),
        _ => ((x + y) % 2 + x * y % 3).is_multiple_of(2),
    }
}

/// Modules left for data and error correction once the function patterns are drawn.
fn raw_modules(version: usize) -> usize {
    let mut n = (16 * version + 128) * version + 64;
    if version >= 2 {
        let align = version / 7 + 2;
        n -= (25 * align - 10) * align - 55;
        if version >= 7 {
            n -= 36;
        }
    }
    n
}

fn data_codewords(version: usize, level: usize) -> usize {
    raw_modules(version) / 8 - ECC_PER_BLOCK[level][version - 1] * BLOCKS[level][version - 1]
}

fn alignment_centers(version: usize) -> Vec<usize> {
    if version == 1 {
        return Vec::new();
    }
    let count = version / 7 + 2;
    let step = if version == 32 { 26 } else { (version * 4 + 4).div_ceil(count * 2 - 2) * 2 };
    let mut centers: Vec<_> = (0..count - 1).map(|i| version * 4 + 10 - i * step).collect();
    centers.push(6);
    centers.reverse();
    centers
}

/// Multiply in GF(256) with the QR polynomial x^8 + x^4 + x^3 + x^2 + 1.
fn gf_mul(x: u8, y: u8) -> u8 {
    let mut z = 0_u32;
    for i in (0..8).rev() {
        z = (z << 1) ^ ((z >> 7) * 0x11d);
        z ^= u32::from((y >> i) & 1) * u32::from(x);
    }
    z as u8
}

fn rs_divisor(degree: usize) -> Vec<u8> {
    let mut out = vec![0; degree];
    out[degree - 1] = 1;
    let mut root = 1;
    for _ in 0..degree {
        for j in 0..degree {
            out[j] = gf_mul(out[j], root);
            if j + 1 < degree {
                out[j] ^= out[j + 1];
            }
        }
        root = gf_mul(root, 2);
    }
    out
}

fn rs_remainder(data: &[u8], divisor: &[u8]) -> Vec<u8> {
    let mut out = vec![0; divisor.len()];
    for byte in data {
        let factor = byte ^ out[0];
        out.rotate_left(1);
        out[divisor.len() - 1] = 0;
        for (cell, &coefficient) in out.iter_mut().zip(divisor) {
            *cell ^= gf_mul(coefficient, factor);
        }
    }
    out
}

/// Splits the data into blocks, adds each block's error correction and interleaves them.
fn interleave(data: &[u8], version: usize, level: usize) -> Vec<u8> {
    let blocks = BLOCKS[level][version - 1];
    let ecc_len = ECC_PER_BLOCK[level][version - 1];
    let raw = raw_modules(version) / 8;
    let short = blocks - raw % blocks;
    let short_len = raw / blocks - ecc_len;
    let divisor = rs_divisor(ecc_len);
    let mut rest = data;
    let parts: Vec<_> = (0..blocks)
        .map(|i| {
            let (part, after) = rest.split_at(short_len + usize::from(i >= short));
            rest = after;
            (part, rs_remainder(part, &divisor))
        })
        .collect();
    let words = (0..=short_len).flat_map(|i| parts.iter().filter_map(move |(part, _)| part.get(i)));
    let checks = (0..ecc_len).flat_map(|i| parts.iter().map(move |(_, check)| &check[i]));
    words.chain(checks).copied().collect()
}

struct Symbol {
    size: usize,
    dark: Vec<Vec<bool>>,
    /// Function patterns, which carry no data and are never masked.
    fixed: Vec<Vec<bool>>,
}

impl Symbol {
    fn new(version: usize) -> Self {
        let size = version * 4 + 17;
        let mut symbol = Self { size, dark: vec![vec![false; size]; size], fixed: vec![vec![false; size]; size] };
        for i in 0..size {
            symbol.set(6, i, i % 2 == 0);
            symbol.set(i, 6, i % 2 == 0);
        }
        for (cx, cy) in [(3, 3), (size - 4, 3), (3, size - 4)] {
            for y in cy.saturating_sub(4)..=(cy + 4).min(size - 1) {
                for x in cx.saturating_sub(4)..=(cx + 4).min(size - 1) {
                    let distance = x.abs_diff(cx).max(y.abs_diff(cy));
                    symbol.set(x, y, distance != 2 && distance != 4);
                }
            }
        }
        let centers = alignment_centers(version);
        let last = centers.len().saturating_sub(1);
        for (i, &cx) in centers.iter().enumerate() {
            for (j, &cy) in centers.iter().enumerate() {
                // The finders already stand there.
                if [(0, 0), (0, last), (last, 0)].contains(&(i, j)) {
                    continue;
                }
                for y in cy - 2..=cy + 2 {
                    for x in cx - 2..=cx + 2 {
                        symbol.set(x, y, x.abs_diff(cx).max(y.abs_diff(cy)) != 1);
                    }
                }
            }
        }
        if version >= 7 {
            symbol.draw_version(version as u32);
        }
        symbol
    }

    fn set(&mut self, x: usize, y: usize, dark: bool) {
        self.dark[y][x] = dark;
        self.fixed[y][x] = true;
    }

    fn draw_version(&mut self, version: u32) {
        let rem = (0..12).fold(version, |rem, _| (rem << 1) ^ ((rem >> 11) * 0x1f25));
        let bits = (version << 12) | rem;
        for i in 0..18 {
            let dark = (bits >> i) & 1 == 1;
            let (a, b) = (self.size - 11 + i % 3, i / 3);
            self.set(a, b, dark);
            self.set(b, a, dark);
        }
    }

    fn draw_format(&mut self, level: usize, mask: u32) {
        let value = (FORMAT_BITS[level] << 3) | mask;
        let rem = (0..10).fold(value, |rem, _| (rem << 1) ^ ((rem >> 9) * 0x537));
        let bits = ((value << 10) | rem) ^ 0x5412;
        let size = self.size;
        for i in 0..15 {
            let dark = (bits >> i) & 1 == 1;
            match i {
                0..=5 => self.set(8, i, dark),
                6 => self.set(8, 7, dark),
                7 => self.set(8, 8, dark),
                8 => self.set(7, 8, dark),
                _ => self.set(14 - i, 8, dark),
            }
            if i < 8 { self.set(size - 1 - i, 8, dark) } else { self.set(8, size - 15 + i, dark) }
        }
        self.set(8, size - 8, true);
    }

    /// Codewords zigzag up and down two columns at a time from the right, skipping the timing column.
    fn draw_codewords(&mut self, codewords: &[u8]) {
        let mut bits = codewords.iter().flat_map(|byte| (0..8).rev().map(move |i| (byte >> i) & 1 == 1));
        let mut right = self.size - 1;
        loop {
            let upward = (right + 1) & 2 == 0;
            for down in 0..self.size {
                let y = if upward { self.size - 1 - down } else { down };
                for x in [right, right - 1] {
                    if !self.fixed[y][x] {
                        self.dark[y][x] = bits.next().unwrap_or(false);
                    }
                }
            }
            right = match right {
                1 => break,
                8 => 5,
                _ => right - 2,
            };
        }
    }

    /// Flips the mask over the data; a second time takes it off again.
    fn mask(&mut self, mask: u32) {
        for y in 0..self.size {
            for x in 0..self.size {
                self.dark[y][x] ^= !self.fixed[y][x] && masked(mask, x, y);
            }
        }
    }

    /// The ISO/IEC 18004 mask penalty: runs, 2x2 blocks, finder-like patterns, dark balance.
    fn penalty(&self) -> i64 {
        let (size, grid) = (self.size, &self.dark);
        let lines: i64 = (0..size).map(|i| line_penalty(size, |j| grid[i][j]) + line_penalty(size, |j| grid[j][i])).sum();
        let same = |x: usize, y: usize| grid[y][x] == grid[y][x + 1] && grid[y][x] == grid[y + 1][x] && grid[y][x] == grid[y + 1][x + 1];
        let blocks = (0..size - 1).flat_map(|y| (0..size - 1).map(move |x| (x, y))).filter(|&(x, y)| same(x, y)).count() as i64;
        let dark = grid.iter().flatten().filter(|&&dark| dark).count() as i64;
        let total = (size * size) as i64;
        let off = (dark * 20 - total * 10).unsigned_abs().div_ceil(total as u64) as i64;
        lines + blocks * 3 + (off - 1) * 10
    }
}

fn line_penalty(size: usize, at: impl Fn(usize) -> bool) -> i64 {
    // Run lengths, newest first; the quiet zone counts as light on both ends.
    let mut runs = [0_usize; 7];
    let push = |runs: &mut [usize; 7], run: usize| {
        let run = if runs[0] == 0 { run + size } else { run };
        runs.rotate_right(1);
        runs[0] = run;
    };
    let finders = |&[h0, n, h2, h3, h4, h5, h6]: &[usize; 7]| {
        let core = n > 0 && h2 == n && h3 == n * 3 && h4 == n && h5 == n;
        i64::from(core && h0 >= n * 4 && h6 >= n) + i64::from(core && h6 >= n * 4 && h0 >= n)
    };
    let mut score = 0;
    let mut color = false;
    let mut run = 0;
    for i in 0..size {
        if at(i) == color {
            run += 1;
            score += match run {
                5 => 3,
                6.. => 1,
                _ => 0,
            };
        } else {
            push(&mut runs, run);
            if !color {
                score += finders(&runs) * 40;
            }
            color = at(i);
            run = 1;
        }
    }
    if color {
        push(&mut runs, run);
        run = 0;
    }
    push(&mut runs, run + size);
    score + finders(&runs) * 40
}

/// `text` as a QR code in byte mode: rows of modules, true is dark, no quiet zone. `None` when it is too long for one.
pub fn qr_matrix(text: &str, ecc: QrEcc) -> Option<Vec<Vec<bool>>> {
    let level = ecc as usize;
    let bytes = text.as_bytes();
    let length_bits = |version| if version < 10 { 8 } else { 16 };
    let version = (1..=40).find(|&version| 4 + length_bits(version) + bytes.len() * 8 <= data_codewords(version, level) * 8)?;

    // Mode 4, the length and the bytes sit half a byte off, so everything goes in by bits, then padding to capacity.
    let capacity = data_codewords(version, level);
    let mut bits: Vec<bool> = Vec::with_capacity(capacity * 8);
    let mut put = |value: usize, len: usize| bits.extend((0..len).rev().map(|i| (value >> i) & 1 == 1));
    put(4, 4);
    put(bytes.len(), length_bits(version));
    for &byte in bytes {
        put(byte.into(), 8);
    }
    bits.resize((bits.len() + 4).min(capacity * 8).next_multiple_of(8), false);
    let mut data: Vec<u8> = bits.chunks(8).map(|byte| byte.iter().fold(0, |acc, &bit| (acc << 1) | u8::from(bit))).collect();
    let padding = [0xec, 0x11].into_iter().cycle().take(capacity - data.len());
    data.extend(padding);

    let mut symbol = Symbol::new(version);
    symbol.draw_format(level, 0);
    symbol.draw_codewords(&interleave(&data, version, level));
    let best = (0..8).min_by_key(|&mask| {
        symbol.mask(mask);
        symbol.draw_format(level, mask);
        let score = symbol.penalty();
        symbol.mask(mask);
        score
    })?;
    symbol.mask(best);
    symbol.draw_format(level, best);
    Some(symbol.dark)
}

/// An SVG path of the dark modules, one rect per horizontal run, offset by the quiet zone, and the side of its square.
pub fn qr_path(matrix: &[Vec<bool>], quiet: usize) -> (usize, String) {
    let mut path = String::new();
    for (y, row) in matrix.iter().enumerate() {
        let mut x = 0;
        for run in row.chunk_by(|a, b| a == b) {
            if run[0] {
                path.push_str(&format!("M{} {}h{len}v1h-{len}z", x + quiet, y + quiet, len = run.len()));
            }
            x += run.len();
        }
    }
    (matrix.len() + quiet * 2, path)
}

#[cfg(test)]
mod tests {
    //! Expected symbols come from segno 1.6.6 (byte mode, boost_error off, with its padding patched
    //! to the spec's: it adds a 0x00 codeword when the bits are already byte-aligned) and the mask
    //! that scores lowest under an independent Python penalty scorer.

    use super::*;

    /// FNV-1a over the modules, row by row, one byte per module.
    fn fnv(matrix: &[Vec<bool>]) -> u32 {
        matrix.iter().flatten().fold(0x811c_9dc5, |h, &dark| (h ^ u32::from(dark)).wrapping_mul(0x0100_0193))
    }

    const PAIR_URI: &str =
        "calmos://pair?v=1&k=Qm9vdHN0cmFwLWtleS1mb3ItcGFpcmluZy10ZXN0LTA&s=c2Vzc2lvbi1zZWNyZXQtMQ&n=Vaibhav%27s%20MacBook%20Pro&p=macos";

    #[test]
    fn a_short_string_matches_the_reference_module_for_module() {
        let matrix = qr_matrix("Hello, world!", QrEcc::M).unwrap();
        let rows: Vec<_> = matrix.iter().map(|row| row.iter().fold(0_u32, |bits, &dark| (bits << 1) | u32::from(dark))).collect();
        assert_eq!(
            rows,
            [
                0x1fc17f, 0x104a41, 0x17575d, 0x17505d, 0x17595d, 0x105e41, 0x1fd57f, 0x001400, 0x17ce7c, 0x03319d, 0x025dce, 0x0ca7ac,
                0x1bd161, 0x0010f8, 0x1fcde6, 0x1055ae, 0x175bd3, 0x175438, 0x175f64, 0x10459c, 0x1fda52
            ]
        );
    }

    #[test]
    fn longer_symbols_match_the_reference() {
        // Long enough for version 12, which carries version information.
        let long: String = (0..200).map(|i| char::from(33 + (i * 7 % 94) as u8)).collect();
        let cases = [
            (PAIR_URI, QrEcc::L, 41, 0x6449_003f),
            (PAIR_URI, QrEcc::M, 49, 0xc38c_29d5),
            (PAIR_URI, QrEcc::Q, 53, 0xc7cf_9613),
            (PAIR_URI, QrEcc::H, 61, 0xa632_6ed9),
            ("Héllo wörld \u{2014} 日本語 ✓ 🚀", QrEcc::M, 29, 0xca5b_254f),
            (long.as_str(), QrEcc::Q, 65, 0x153e_d6ab),
        ];
        for (text, ecc, size, hash) in cases {
            let matrix = qr_matrix(text, ecc).unwrap();
            assert_eq!((matrix.len(), fnv(&matrix)), (size, hash), "{ecc:?} {text}");
        }
    }

    #[test]
    fn the_largest_payload_fits_and_one_more_byte_does_not() {
        let size = |text: String, ecc| qr_matrix(&text, ecc).map(|matrix| matrix.len());
        assert_eq!(size("a".repeat(2331), QrEcc::M), Some(177));
        assert_eq!(size("a".repeat(2332), QrEcc::M), None);
        assert_eq!(size("日".repeat(778), QrEcc::M), None);
        assert_eq!(size("a".repeat(2954), QrEcc::L), None);
    }

    #[test]
    fn the_path_covers_exactly_the_dark_modules_inside_the_quiet_zone() {
        let matrix = qr_matrix("Hello, world!", QrEcc::M).unwrap();
        let (size, path) = qr_path(&matrix, 4);
        assert_eq!(size, 29);
        assert!(path.starts_with("M4 4h7v1h-7z"));
        let covered: usize = path.split('h').filter_map(|part| part.strip_suffix("v1")?.parse::<usize>().ok()).sum();
        assert_eq!(covered, matrix.iter().flatten().filter(|&&dark| dark).count());
        assert!(qr_path(&matrix, 0).1.starts_with("M0 0h7v1h-7z"));
    }
}
