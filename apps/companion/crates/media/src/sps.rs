//! What a sequence parameter set says about the picture: its size and its colours.

use calm_logic_input::lowdelay::unescape_rbsp;
use rune::native_surface::Matrix;

use crate::picture::Color;
use crate::unit::{NAL_SPS, nal_kind, nal_units};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) struct Sps {
    /// As shown, with the encoder's padding cropped off.
    pub width: u32,
    pub height: u32,
    pub color: Color,
}

struct Bits<'a> {
    bytes: &'a [u8],
    at: usize,
}

impl Bits<'_> {
    fn flag(&mut self) -> Option<bool> {
        Some(self.take(1)? == 1)
    }

    fn take(&mut self, n: u32) -> Option<u32> {
        let mut value = 0;
        for _ in 0..n {
            let byte = *self.bytes.get(self.at / 8)?;
            value = value << 1 | u32::from(byte >> (7 - self.at % 8) & 1);
            self.at += 1;
        }
        Some(value)
    }

    /// Exp-Golomb.
    fn ue(&mut self) -> Option<u32> {
        let mut zeros = 0;
        while !self.flag()? {
            zeros += 1;
            if zeros > 31 {
                return None;
            }
        }
        Some(((1u64 << zeros) - 1) as u32 + self.take(zeros)?)
    }

    fn se(&mut self) -> Option<i32> {
        let k = self.ue()?;
        Some(if k % 2 == 1 { k.div_ceil(2) as i32 } else { -((k / 2) as i32) })
    }

    fn scaling_list(&mut self, size: u32) -> Option<()> {
        let (mut last, mut next) = (8, 8);
        for _ in 0..size {
            if next != 0 {
                next = (last + self.se()?).rem_euclid(256);
            }
            if next != 0 {
                last = next;
            }
        }
        Some(())
    }
}

/// Reads the first SPS in Annex B parameter sets. `None` for what no phone sends (more than 8 bits,
/// or colour finer than 4:2:0), which nothing here could show.
pub(crate) fn read(sets: &[u8]) -> Option<Sps> {
    let nal = nal_units(sets).find(|nal| nal_kind(nal) == NAL_SPS)?;
    let rbsp = unescape_rbsp(&nal[1..]);
    let mut b = Bits { bytes: &rbsp, at: 0 };
    let profile = b.take(8)?;
    b.take(16)?; // constraint flags, level
    b.ue()?; // id
    if [100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135].contains(&profile) {
        let (chroma, luma_bits, chroma_bits) = (b.ue()?, b.ue()?, b.ue()?);
        if (chroma, luma_bits, chroma_bits) != (1, 0, 0) {
            return None;
        }
        b.flag()?; // qpprime_y_zero_transform_bypass_flag
        if b.flag()? {
            for i in 0..8 {
                if b.flag()? {
                    b.scaling_list(if i < 6 { 16 } else { 64 })?;
                }
            }
        }
    }
    b.ue()?; // log2_max_frame_num_minus4
    match b.ue()? {
        0 => {
            b.ue()?;
        }
        1 => {
            b.flag()?;
            b.ue()?;
            b.ue()?;
            for _ in 0..b.ue()?.min(255) {
                b.ue()?;
            }
        }
        _ => {}
    }
    b.ue()?; // max_num_ref_frames
    b.flag()?; // gaps_in_frame_num_value_allowed_flag
    let columns = b.ue()?.checked_add(1)?;
    let rows = b.ue()?.checked_add(1)?;
    let frames_only = b.flag()?;
    if !frames_only {
        b.flag()?;
    }
    b.flag()?; // direct_8x8_inference_flag
    let fields = if frames_only { 1 } else { 2 };
    let mut crop = [0; 4];
    if b.flag()? {
        for side in &mut crop {
            *side = b.ue()?;
        }
    }
    let [left, right, top, bottom] = crop;
    let width = columns.checked_mul(16)?.checked_sub(left.checked_add(right)?.checked_mul(2)?)?;
    let height = (rows * fields).checked_mul(16)?.checked_sub(top.checked_add(bottom)?.checked_mul(2 * fields)?)?;
    let (matrix, full_range) = if b.flag()? { signal(&mut b).unwrap_or_default() } else { (None, false) };
    // Left out, the size decides, as it does in every player.
    let matrix = matrix.unwrap_or(if width.min(height) >= 720 { Matrix::Bt709 } else { Matrix::Bt601 });
    (width > 0 && height > 0).then_some(Sps { width, height, color: Color { matrix, full_range } })
}

/// The colour matrix and range in the VUI, as far as it names them.
fn signal(b: &mut Bits) -> Option<(Option<Matrix>, bool)> {
    if b.flag()? && b.take(8)? == 255 {
        b.take(32)?;
    }
    if b.flag()? {
        b.flag()?;
    }
    if !b.flag()? {
        return None;
    }
    b.take(3)?; // video_format
    let full_range = b.flag()?;
    let matrix = if b.flag()? {
        b.take(16)?; // primaries, transfer
        match b.take(8)? {
            1 => Some(Matrix::Bt709),
            4..=6 => Some(Matrix::Bt601),
            9 | 10 => Some(Matrix::Bt2020),
            _ => None,
        }
    } else {
        None
    };
    Some((matrix, full_range))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn read_hex(hex: &str) -> Option<Sps> {
        let mut sets = vec![0, 0, 0, 1];
        sets.extend((0..hex.len()).step_by(2).map(|i| u8::from_str_radix(&hex[i..i + 2], 16).unwrap()));
        read(&sets)
    }

    #[test]
    fn size_and_colours_are_read() {
        let sps = |width, height, matrix| Some(Sps { width, height, color: Color { matrix, full_range: false } });
        // 720x1600 and 1280x720 from Android encoders, neither naming its colours.
        assert_eq!(read_hex("6742c01fda02d03264"), sps(720, 1600, Matrix::Bt709));
        assert_eq!(read_hex("6742801fda014016e806d0a135"), sps(1280, 720, Matrix::Bt709));
        assert_eq!(read_hex("6742c01f"), None);
        assert_eq!(read_hex("68ce3c80"), None);
    }
}
