//! The phone's H.264 sequence parameter set (SPS), told that no frame ever waits to be reordered,
//! so the computer's decoder shows each frame the moment it is decoded.
//!
//! Android's encoders mostly leave out the VUI field that says how many frames may come out of
//! order (max_num_reorder_frames). Without it a decoder must assume the worst and hold back as many
//! frames as its picture buffer takes, 3 to 16 by size and level: hardware decoders (Windows,
//! macOS, VA-API) do exactly that, so a tap shows up several frames late, and on a still screen,
//! where the phone sends a frame only every second (every 200 ms on older phones), seconds late.
//! Baseline profile has no B frames, so an encoder that leaves the field out reorders nothing and
//! 0 is the truth. This is the fix WebRTC applies to the H.264 streams it sends.
//!
//! Only Baseline SPSs are touched, and only where the field is left out (or already 0 with a larger
//! buffer than the reference frames need). An SPS that says frames may be reordered is believed and
//! left alone, as is anything this does not fully understand.

use std::borrow::Cow;

const NAL_SLICE: u8 = 1;
const NAL_IDR: u8 = 5;
const NAL_SPS: u8 = 7;
const PROFILE_BASELINE: u8 = 66;

struct BitReader<'a> {
    bytes: &'a [u8],
    pos: usize,
}

impl BitReader<'_> {
    fn bit(&mut self) -> Option<bool> {
        let byte = self.bytes.get(self.pos >> 3)?;
        let bit = byte >> (7 - (self.pos & 7)) & 1;
        self.pos += 1;
        Some(bit == 1)
    }

    fn bits(&mut self, n: u32) -> Option<u64> {
        (0..n).try_fold(0, |v, _| Some(v << 1 | u64::from(self.bit()?)))
    }

    /// Exp-Golomb; `None` for a code longer than the format allows.
    fn ue(&mut self) -> Option<u64> {
        let mut zeros = 0;
        while !self.bit()? {
            zeros += 1;
            if zeros > 31 {
                return None;
            }
        }
        Some((1 << zeros) - 1 + self.bits(zeros)?)
    }
}

#[derive(Default)]
struct BitWriter {
    out: Vec<u8>,
    used: u32,
}

impl BitWriter {
    fn bit(&mut self, bit: bool) {
        if self.used == 0 {
            self.out.push(0);
        }
        if let Some(last) = self.out.last_mut() {
            *last |= u8::from(bit) << (7 - self.used);
        }
        self.used = (self.used + 1) % 8;
    }

    fn bits(&mut self, n: u32, v: u64) {
        for i in (0..n).rev() {
            self.bit(v >> i & 1 == 1);
        }
    }

    fn ue(&mut self, v: u64) {
        let len = (v + 1).ilog2();
        self.bits(len, 0);
        self.bits(len + 1, v + 1);
    }

    /// rbsp_trailing_bits: a stop bit; the rest of its byte is zeros already.
    fn finish(mut self) -> Vec<u8> {
        self.bit(true);
        self.out
    }
}

/// Reads one field and writes it on, for the fields that stay as they are.
struct Copier<'a> {
    r: BitReader<'a>,
    w: BitWriter,
}

impl Copier<'_> {
    fn bits(&mut self, n: u32) -> Option<u64> {
        let v = self.r.bits(n)?;
        self.w.bits(n, v);
        Some(v)
    }

    fn flag(&mut self) -> Option<bool> {
        Some(self.bits(1)? == 1)
    }

    /// A signed code is the same bits as an unsigned one, so this copies both.
    fn ue(&mut self) -> Option<u64> {
        let v = self.r.ue()?;
        self.w.ue(v);
        Some(v)
    }

    fn hrd(&mut self) -> Option<()> {
        let count = self.ue().filter(|&n| n <= 31)?;
        self.bits(8)?; // bit_rate_scale, cpb_size_scale
        for _ in 0..=count {
            self.ue()?;
            self.ue()?;
            self.flag()?;
        }
        self.bits(20)?; // four 5-bit lengths
        Some(())
    }
}

/// Drops emulation prevention bytes (00 00 03 to 00 00).
pub fn unescape_rbsp(nal: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(nal.len());
    let mut zeros = 0;
    for &b in nal {
        if zeros >= 2 && b == 3 {
            zeros = 0;
            continue;
        }
        out.push(b);
        zeros = if b == 0 { zeros + 1 } else { 0 };
    }
    out
}

/// Adds emulation prevention bytes, so no start code shows up inside the NAL.
pub fn escape_rbsp(rbsp: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(rbsp.len() + 4);
    let mut zeros = 0;
    for &b in rbsp {
        if zeros >= 2 && b <= 3 {
            out.push(3);
            zeros = 0;
        }
        out.push(b);
        zeros = if b == 0 { zeros + 1 } else { 0 };
    }
    out
}

/// Where the stop bit of rbsp_trailing_bits is, which is where the data ends.
fn end_of_data(rbsp: &[u8]) -> Option<usize> {
    let i = rbsp.iter().rposition(|&b| b != 0)?;
    Some(i * 8 + 7 - rbsp[i].trailing_zeros() as usize)
}

/// One SPS NAL (header byte first, emulation prevention bytes in), with its VUI saying that no
/// frame is reordered. `None` when it already says so, says that frames may be reordered, is not
/// Baseline, or holds anything this does not read; the caller then keeps the NAL as it is.
pub fn low_delay_sps(nal: &[u8]) -> Option<Vec<u8>> {
    if nal.len() < 4 || nal[0] & 0x1f != NAL_SPS || nal[1] != PROFILE_BASELINE {
        return None;
    }
    let rbsp = unescape_rbsp(&nal[1..]);
    let mut c = Copier { r: BitReader { bytes: &rbsp, pos: 0 }, w: BitWriter::default() };

    c.bits(24)?; // profile_idc, constraint flags, level_idc
    c.ue()?; // seq_parameter_set_id
    c.ue()?; // log2_max_frame_num_minus4
    match c.ue()? {
        0 => {
            c.ue()?; // log2_max_pic_order_cnt_lsb_minus4
        }
        1 => {
            c.flag()?; // delta_pic_order_always_zero_flag
            c.ue()?; // offset_for_non_ref_pic
            c.ue()?; // offset_for_top_to_bottom_field
            let cycle = c.ue().filter(|&n| n <= 255)?;
            for _ in 0..cycle {
                c.ue()?;
            }
        }
        2 => {}
        _ => return None,
    }
    let max_ref_frames = c.ue().filter(|&n| n <= 16)?;
    c.flag()?; // gaps_in_frame_num_value_allowed_flag
    c.ue()?; // pic_width_in_mbs_minus1
    c.ue()?; // pic_height_in_map_units_minus1
    if !c.flag()? {
        c.flag()?; // not frame_mbs_only: mb_adaptive_frame_field_flag
    }
    c.flag()?; // direct_8x8_inference_flag
    if c.flag()? {
        for _ in 0..4 {
            c.ue()?; // frame cropping offsets
        }
    }

    let buffering = max_ref_frames.max(1);
    // motion_vectors_over_pic_boundaries_flag, then the four limits, at their defaults.
    let mut motion = true;
    let mut limits = [2, 1, 15, 15];
    let vui = c.r.bit()?;
    c.w.bit(true);
    if vui {
        if c.flag()? && c.bits(8)? == 255 {
            c.bits(32)?; // sar_width, sar_height
        }
        if c.flag()? {
            c.flag()?; // overscan_appropriate_flag
        }
        if c.flag()? {
            c.bits(4)?; // video_format, video_full_range_flag
            if c.flag()? {
                c.bits(24)?; // colour description
            }
        }
        if c.flag()? {
            c.ue()?; // chroma sample locations
            c.ue()?;
        }
        if c.flag()? {
            c.bits(32)?; // num_units_in_tick
            c.bits(32)?; // time_scale
            c.flag()?; // fixed_frame_rate_flag
        }
        let nal_hrd = c.flag()?;
        if nal_hrd {
            c.hrd()?;
        }
        let vcl_hrd = c.flag()?;
        if vcl_hrd {
            c.hrd()?;
        }
        if nal_hrd || vcl_hrd {
            c.flag()?; // low_delay_hrd_flag
        }
        c.flag()?; // pic_struct_present_flag
        if c.r.bit()? {
            motion = c.r.bit()?;
            for limit in &mut limits {
                *limit = c.r.ue()?;
            }
            let reorder = c.r.ue()?;
            // An encoder that says frames may come out of order is believed: only a left out field is filled in.
            if reorder != 0 || c.r.ue()? <= buffering {
                return None;
            }
        }
    } else {
        // Aspect ratio, overscan, video signal, chroma location, timing, NAL HRD, VCL HRD, pic struct: none.
        c.w.bits(8, 0);
    }
    // Anything after the VUI is unknown to this reader: leave such an SPS alone.
    if Some(c.r.pos) != end_of_data(&rbsp) {
        return None;
    }
    let mut w = c.w;
    w.bit(true); // bitstream_restriction_flag
    w.bit(motion);
    for limit in limits {
        w.ue(limit);
    }
    w.ue(0); // max_num_reorder_frames: nothing waits
    w.ue(buffering); // max_dec_frame_buffering: just the reference frames
    let mut out = vec![nal[0]];
    out.extend(escape_rbsp(&w.finish()));
    Some(out)
}

/// Where the next start code begins at or after `from`: its first zero, and where its NAL starts.
fn start_code(bytes: &[u8], from: usize) -> Option<(usize, usize)> {
    let at = from + bytes.get(from..)?.windows(3).position(|w| w == [0, 0, 1])?;
    // A leading zero belongs to the code.
    let first = if at > from && bytes[at - 1] == 0 { at - 1 } else { at };
    Some((first, at + 3))
}

/// Annex-B bytes with each SPS before the first slice rewritten by [`low_delay_sps`]; borrowed when
/// nothing changed. Stops at the first slice, so a big key frame costs a few bytes of scanning.
pub fn low_delay_annex_b(annex_b: &[u8]) -> Cow<'_, [u8]> {
    let mut out = Vec::new();
    let mut copied = 0;
    let mut next = start_code(annex_b, 0);
    while let Some((_, body)) = next {
        let Some(kind) = annex_b.get(body).map(|b| b & 0x1f) else { break };
        if matches!(kind, NAL_SLICE | NAL_IDR) {
            break;
        }
        next = start_code(annex_b, body + 1);
        let end = next.map_or(annex_b.len(), |(first, _)| first);
        if kind == NAL_SPS
            && let Some(fixed) = low_delay_sps(&annex_b[body..end])
        {
            out.extend_from_slice(&annex_b[copied..body]);
            out.extend(fixed);
            copied = end;
        }
    }
    if copied == 0 {
        return Cow::Borrowed(annex_b);
    }
    out.extend_from_slice(&annex_b[copied..]);
    Cow::Owned(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    // 720x1600, Baseline, one reference frame, no VUI: how many Android encoders send it.
    const NO_VUI: &str = "6742c01fda02d03264";
    // The same with a VUI that says no frame is reordered and one is buffered (checked with ffmpeg's trace_headers).
    const NO_VUI_FIXED: &str = "6742c01fda02d0326806d0402150";
    // A Qualcomm 1280x720 SPS whose VUI already says no frame is reordered.
    const ALREADY_LOW_DELAY: &str = "6742801fda014016e806d0a135";
    // NO_VUI_FIXED with max_num_reorder_frames 2 and max_dec_frame_buffering 2.
    const REORDERS: &str = "6742c01fda02d0326806d04020dc";
    const PPS: &str = "68ce3c80";
    const IDR: &str = "65888400ffee";

    fn bytes(hex: &str) -> Vec<u8> {
        (0..hex.len()).step_by(2).map(|i| u8::from_str_radix(&hex[i..i + 2], 16).unwrap()).collect()
    }

    fn annex_b(nals: &[&str]) -> Vec<u8> {
        nals.iter().flat_map(|n| [vec![0, 0, 0, 1], bytes(n)].concat()).collect()
    }

    #[test]
    fn a_left_out_field_is_filled_in_and_a_large_buffer_cut_down() {
        assert_eq!(low_delay_sps(&bytes(NO_VUI)), Some(bytes(NO_VUI_FIXED)));
        // NO_VUI_FIXED with max_dec_frame_buffering 4.
        assert_eq!(low_delay_sps(&bytes("6742c01fda02d0326806d040212c")), Some(bytes(NO_VUI_FIXED)));
        // Trailing zero bytes after the SPS do not stop the rewrite.
        assert_eq!(low_delay_sps(&bytes(&format!("{NO_VUI}0000"))), Some(bytes(NO_VUI_FIXED)));
    }

    #[test]
    fn everything_else_is_left_alone() {
        for (nal, why) in [
            (NO_VUI_FIXED, "already says so"),
            (ALREADY_LOW_DELAY, "already says so"),
            (REORDERS, "says frames may be reordered"),
            ("674dc01fda02d03264", "Main"),
            ("6764c01fda02d03264", "High"),
            (PPS, "not an SPS"),
            ("6742", "too short"),
            ("6742c01fda02", "cut short in the middle of the sizes"),
            ("6742c01fda02d03265ff", "extra bits after the last field"),
        ] {
            assert_eq!(low_delay_sps(&bytes(nal)), None, "{why}");
        }
    }

    #[test]
    fn emulation_prevention_bytes_come_out_and_go_back_in() {
        let rbsp = [0x42, 0, 0, 0, 0, 0, 1, 0, 0, 2, 0, 0, 3, 0x80];
        let escaped = escape_rbsp(&rbsp);
        assert_eq!(escaped, [0x42, 0, 0, 3, 0, 0, 3, 0, 1, 0, 0, 3, 2, 0, 0, 3, 3, 0x80]);
        assert_eq!(unescape_rbsp(&escaped), rbsp);
    }

    #[test]
    fn a_unit_gets_its_sps_rewritten_and_keeps_the_rest_byte_for_byte() {
        assert_eq!(*low_delay_annex_b(&annex_b(&[NO_VUI, PPS, IDR])), annex_b(&[NO_VUI_FIXED, PPS, IDR]));
        // Three-byte start codes too.
        let short = |sps: &str| [vec![0, 0, 1], bytes(sps), vec![0, 0, 1], bytes(PPS), annex_b(&[IDR])].concat();
        assert_eq!(*low_delay_annex_b(&short(NO_VUI)), short(NO_VUI_FIXED));
    }

    #[test]
    fn nothing_to_change_is_borrowed_and_nothing_past_the_first_slice_is_read() {
        for unit in [annex_b(&["418a0011", NO_VUI]), annex_b(&[ALREADY_LOW_DELAY, PPS, IDR]), annex_b(&[REORDERS, PPS, IDR]), Vec::new()] {
            assert!(matches!(low_delay_annex_b(&unit), Cow::Borrowed(_)));
        }
    }
}
