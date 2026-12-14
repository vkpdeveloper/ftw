// The phone's H.264 sequence parameter set (SPS), told that no frame ever
// waits to be reordered, so the computer's decoder shows each frame the
// moment it is decoded.
//
// Android's encoders mostly leave out the VUI field that says how many frames
// may come out of order (max_num_reorder_frames). Without it a decoder must
// assume the worst and hold back as many frames as its picture buffer takes,
// 3 to 16 by size and level: Chromium's hardware decoders (Windows, macOS,
// VA-API) do exactly that, so a tap shows up several frames late, and on a
// still screen, where the phone sends a frame only every second (every 200 ms
// on older phones), seconds late. Baseline profile has no B frames, so an encoder that leaves
// the field out reorders nothing and 0 is the truth. This is the fix WebRTC
// applies to the H.264 streams it sends.
//
// Only Baseline SPSs are touched, and only where the field is left out (or
// already 0 with a larger buffer than the reference frames need). An SPS that
// says frames may be reordered (max_num_reorder_frames above 0) is believed
// and left alone, as is anything this does not fully understand.

/** NAL unit types. */
const NAL_SLICE = 1
const NAL_IDR = 5
const NAL_SPS = 7
const PROFILE_BASELINE = 66

class BitReader {
  private pos = 0

  constructor(private readonly bytes: Uint8Array) {}

  get bitPos(): number {
    return this.pos
  }

  u1(): number {
    if (this.pos >= this.bytes.length * 8) throw new RangeError('past the end')
    const bit = (this.bytes[this.pos >> 3] >> (7 - (this.pos & 7))) & 1
    this.pos++
    return bit
  }

  u(n: number): number {
    let v = 0
    for (let i = 0; i < n; i++) v = v * 2 + this.u1()
    return v
  }

  ue(): number {
    let zeros = 0
    while (this.u1() === 0) {
      if (++zeros > 31) throw new RangeError('bad exp-Golomb code')
    }
    return 2 ** zeros - 1 + this.u(zeros)
  }

  se(): number {
    const k = this.ue()
    return k % 2 === 1 ? (k + 1) / 2 : -(k / 2)
  }
}

class BitWriter {
  private readonly out: number[] = []
  private cur = 0
  private bits = 0

  u1(bit: number): void {
    this.cur = (this.cur << 1) | (bit & 1)
    if (++this.bits === 8) {
      this.out.push(this.cur)
      this.cur = 0
      this.bits = 0
    }
  }

  u(n: number, v: number): void {
    for (let i = n - 1; i >= 0; i--) this.u1(Math.floor(v / 2 ** i) % 2)
  }

  ue(v: number): void {
    const x = v + 1
    const len = Math.floor(Math.log2(x))
    // log2 can round across a power of two for large values; settle it exactly.
    const n = 2 ** (len + 1) <= x ? len + 1 : 2 ** len > x ? len - 1 : len
    for (let i = 0; i < n; i++) this.u1(0)
    this.u(n + 1, x)
  }

  se(v: number): void {
    this.ue(v > 0 ? 2 * v - 1 : -2 * v)
  }

  /** rbsp_trailing_bits: a stop bit, then zeros to the byte. */
  finish(): Uint8Array {
    this.u1(1)
    while (this.bits !== 0) this.u1(0)
    return Uint8Array.from(this.out)
  }
}

/** Drops emulation prevention bytes (00 00 03 → 00 00). */
export function unescapeRbsp(nal: Uint8Array): Uint8Array {
  const out = new Uint8Array(nal.length)
  let n = 0
  let zeros = 0
  for (let i = 0; i < nal.length; i++) {
    const b = nal[i]
    if (zeros >= 2 && b === 3) {
      zeros = 0
      continue
    }
    out[n++] = b
    zeros = b === 0 ? zeros + 1 : 0
  }
  return out.subarray(0, n)
}

/** Adds emulation prevention bytes, so no start code shows up inside the NAL. */
export function escapeRbsp(rbsp: Uint8Array): Uint8Array {
  const out: number[] = []
  let zeros = 0
  for (const b of rbsp) {
    if (zeros >= 2 && b <= 3) {
      out.push(3)
      zeros = 0
    }
    out.push(b)
    zeros = b === 0 ? zeros + 1 : 0
  }
  return Uint8Array.from(out)
}

/** The bit after the stop bit of rbsp_trailing_bits, or -1 when there is no stop bit. */
function endOfData(rbsp: Uint8Array): number {
  for (let i = rbsp.length - 1; i >= 0; i--) {
    const b = rbsp[i]
    if (b === 0) continue
    let bit = 7
    while (((b >> (7 - bit)) & 1) === 0) bit--
    return i * 8 + bit
  }
  return -1
}

function copyHrd(r: BitReader, w: BitWriter): void {
  const count = r.ue()
  if (count > 31) throw new RangeError('bad cpb count')
  w.ue(count)
  w.u(4, r.u(4))
  w.u(4, r.u(4))
  for (let i = 0; i <= count; i++) {
    w.ue(r.ue())
    w.ue(r.ue())
    w.u1(r.u1())
  }
  w.u(5, r.u(5))
  w.u(5, r.u(5))
  w.u(5, r.u(5))
  w.u(5, r.u(5))
}

/**
 * One SPS NAL (header byte first, emulation prevention bytes in), with its
 * VUI saying that no frame is reordered. Null when it already says so, says
 * that frames may be reordered, is not Baseline, or holds anything this does
 * not read; the caller then keeps the NAL as it is.
 */
export function lowDelaySps(nal: Uint8Array): Uint8Array | null {
  if (nal.length < 4 || (nal[0] & 0x1f) !== NAL_SPS || nal[1] !== PROFILE_BASELINE) return null
  try {
    const rbsp = unescapeRbsp(nal.subarray(1))
    const r = new BitReader(rbsp)
    const w = new BitWriter()
    const copy = (n: number) => w.u(n, r.u(n))
    const copyUe = () => {
      const v = r.ue()
      w.ue(v)
      return v
    }
    const copySe = () => w.se(r.se())

    copy(8) // profile_idc
    copy(8) // constraint flags
    copy(8) // level_idc
    copyUe() // seq_parameter_set_id
    copyUe() // log2_max_frame_num_minus4
    const pocType = copyUe()
    if (pocType === 0) {
      copyUe() // log2_max_pic_order_cnt_lsb_minus4
    } else if (pocType === 1) {
      copy(1) // delta_pic_order_always_zero_flag
      copySe() // offset_for_non_ref_pic
      copySe() // offset_for_top_to_bottom_field
      const cycle = copyUe()
      if (cycle > 255) return null
      for (let i = 0; i < cycle; i++) copySe()
    } else if (pocType !== 2) {
      return null
    }
    const maxRefFrames = copyUe()
    if (maxRefFrames > 16) return null
    copy(1) // gaps_in_frame_num_value_allowed_flag
    copyUe() // pic_width_in_mbs_minus1
    copyUe() // pic_height_in_map_units_minus1
    if (r.u1() === 0) {
      w.u1(0) // frame_mbs_only_flag
      copy(1) // mb_adaptive_frame_field_flag
    } else {
      w.u1(1)
    }
    copy(1) // direct_8x8_inference_flag
    if (r.u1() === 1) {
      w.u1(1) // frame_cropping_flag, then its four offsets
      for (let i = 0; i < 4; i++) copyUe()
    } else {
      w.u1(0)
    }

    const vui = r.u1()
    w.u1(1)
    let motion = 1
    let maxBytesDenom = 2
    let maxBitsDenom = 1
    let mvH = 15
    let mvV = 15
    if (vui === 0) {
      // aspect ratio, overscan, video signal, chroma location, timing, NAL HRD, VCL HRD, pic struct: none.
      for (let i = 0; i < 8; i++) w.u1(0)
    } else {
      if (r.u1() === 1) {
        w.u1(1)
        const idc = r.u(8)
        w.u(8, idc)
        if (idc === 255) {
          copy(16) // sar_width
          copy(16) // sar_height
        }
      } else {
        w.u1(0)
      }
      if (r.u1() === 1) {
        w.u1(1)
        copy(1) // overscan_appropriate_flag
      } else {
        w.u1(0)
      }
      if (r.u1() === 1) {
        w.u1(1)
        copy(3) // video_format
        copy(1) // video_full_range_flag
        if (r.u1() === 1) {
          w.u1(1)
          copy(8) // colour_primaries
          copy(8) // transfer_characteristics
          copy(8) // matrix_coefficients
        } else {
          w.u1(0)
        }
      } else {
        w.u1(0)
      }
      if (r.u1() === 1) {
        w.u1(1)
        copyUe() // chroma_sample_loc_type_top_field
        copyUe() // chroma_sample_loc_type_bottom_field
      } else {
        w.u1(0)
      }
      if (r.u1() === 1) {
        w.u1(1)
        copy(32) // num_units_in_tick
        copy(32) // time_scale
        copy(1) // fixed_frame_rate_flag
      } else {
        w.u1(0)
      }
      const nalHrd = r.u1()
      w.u1(nalHrd)
      if (nalHrd) copyHrd(r, w)
      const vclHrd = r.u1()
      w.u1(vclHrd)
      if (vclHrd) copyHrd(r, w)
      if (nalHrd || vclHrd) copy(1) // low_delay_hrd_flag
      copy(1) // pic_struct_present_flag
      if (r.u1() === 1) {
        motion = r.u1()
        maxBytesDenom = r.ue()
        maxBitsDenom = r.ue()
        mvH = r.ue()
        mvV = r.ue()
        const reorder = r.ue()
        const buffering = r.ue()
        // An encoder that says frames may come out of order is believed: only a left out field is filled in.
        if (reorder !== 0) return null
        if (buffering <= Math.max(1, maxRefFrames)) return null
      }
    }
    // Anything after the VUI is unknown to this reader: leave such an SPS alone.
    if (r.bitPos !== endOfData(rbsp)) return null
    w.u1(1) // bitstream_restriction_flag
    w.u1(motion)
    w.ue(maxBytesDenom)
    w.ue(maxBitsDenom)
    w.ue(mvH)
    w.ue(mvV)
    w.ue(0) // max_num_reorder_frames: nothing waits
    w.ue(Math.max(1, maxRefFrames)) // max_dec_frame_buffering: just the reference frames
    const body = escapeRbsp(w.finish())
    const out = new Uint8Array(1 + body.length)
    out[0] = nal[0]
    out.set(body, 1)
    return out
  } catch {
    return null
  }
}

/**
 * Annex-B bytes with each SPS before the first slice rewritten by
 * [lowDelaySps]; the same array when nothing changed. Stops at the first
 * slice, so a big key frame costs a few bytes of scanning.
 */
export function lowDelayAnnexB(annexB: Uint8Array): Uint8Array {
  const parts: Uint8Array[] = []
  let changed = false
  let last = 0
  let i = 0
  const len = annexB.length
  while (i + 3 <= len) {
    if (annexB[i] !== 0 || annexB[i + 1] !== 0 || annexB[i + 2] !== 1) {
      i++
      continue
    }
    const body = i + 3
    if (body >= len) break
    const type = annexB[body] & 0x1f
    if (type === NAL_SLICE || type === NAL_IDR) break
    // The NAL runs to the next start code (its leading zero belongs to that code).
    let end = body + 1
    while (end + 3 <= len && !(annexB[end] === 0 && annexB[end + 1] === 0 && (annexB[end + 2] === 1 || (annexB[end + 2] === 0 && end + 3 < len && annexB[end + 3] === 1)))) end++
    if (end + 3 > len) end = len
    if (type === NAL_SPS) {
      const fixed = lowDelaySps(annexB.subarray(body, end))
      if (fixed) {
        parts.push(annexB.subarray(last, body), fixed)
        last = end
        changed = true
      }
    }
    i = end
  }
  if (!changed) return annexB
  parts.push(annexB.subarray(last))
  const out = new Uint8Array(parts.reduce((sum, p) => sum + p.length, 0))
  let offset = 0
  for (const p of parts) {
    out.set(p, offset)
    offset += p.length
  }
  return out
}
