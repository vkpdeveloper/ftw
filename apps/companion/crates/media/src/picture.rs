//! Decoded pictures: looked at in the decoder's memory, copied for the screen, scaled and turned.

use rune::native_surface::{ColorInfo, Format, Matrix, Orient, Transfer};

/// A quarter turn clockwise, counted.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub enum Turn {
    #[default]
    None,
    Right,
    Half,
    Left,
}

impl Turn {
    /// From degrees clockwise; anything but a quarter turn is none.
    pub fn from_degrees(degrees: i32) -> Self {
        match degrees.rem_euclid(360) {
            90 => Self::Right,
            180 => Self::Half,
            270 => Self::Left,
            _ => Self::None,
        }
    }

    fn quarters(self) -> i32 {
        self as i32
    }

    /// The turn that takes `from` to this one.
    pub(crate) fn since(self, from: Self) -> Self {
        Self::from_degrees((self.quarters() - from.quarters()) * 90)
    }

    /// Whether width and height change places.
    pub fn swaps(self) -> bool {
        matches!(self, Self::Right | Self::Left)
    }

    pub(crate) fn orient(self) -> Orient {
        match self {
            Self::None => Orient::UP,
            Self::Right => Orient::ROTATE_90_CW,
            Self::Half => Orient::ROTATE_180,
            Self::Left => Orient::ROTATE_270_CW,
        }
    }
}

/// How a picture's numbers become colours.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Color {
    pub matrix: Matrix,
    pub full_range: bool,
}

impl Color {
    pub(crate) fn info(self) -> ColorInfo {
        // Shown as sRGB whatever the stream says, as browsers do: the phone encodes what its screen shows.
        ColorInfo { matrix: self.matrix, transfer: Transfer::Srgb, ..ColorInfo::default() }
    }

    pub(crate) fn format(self) -> Format {
        if self.full_range { Format::Nv12Full } else { Format::Nv12Video }
    }

    fn black(self) -> u8 {
        if self.full_range { 0 } else { 16 }
    }

    /// Luma gain and offset, then what Cr adds to red, Cb and Cr take from green, and Cb adds to
    /// blue, in 1/65536.
    fn to_rgb(self) -> [i32; 6] {
        let (kr, kb) = match self.matrix {
            Matrix::Bt601 => (0.299, 0.114),
            Matrix::Bt709 => (0.2126, 0.0722),
            Matrix::Bt2020 => (0.2627, 0.0593),
        };
        let kg = 1.0 - kr - kb;
        let (luma, chroma, offset) = if self.full_range { (1.0, 1.0, 0) } else { (255.0 / 219.0, 255.0 / 224.0, 16) };
        let fixed = |v: f64| (v * 65536.0).round() as i32;
        [
            fixed(luma),
            offset,
            fixed(2.0 * (1.0 - kr) * chroma),
            fixed(2.0 * (1.0 - kb) * kb / kg * chroma),
            fixed(2.0 * (1.0 - kr) * kr / kg * chroma),
            fixed(2.0 * (1.0 - kb) * chroma),
        ]
    }
}

/// One plane of a picture: `step` bytes from one sample to the next.
#[derive(Clone, Copy)]
pub(crate) struct Plane<'a> {
    pub data: &'a [u8],
    pub stride: usize,
    pub step: usize,
    pub width: usize,
    pub height: usize,
}

impl<'a> Plane<'a> {
    fn row(&self, y: usize) -> &'a [u8] {
        &self.data[y * self.stride..][..(self.width - 1) * self.step + 1]
    }
}

#[derive(Clone, Copy)]
pub(crate) enum Chroma<'a> {
    /// Cb and Cr apart, one stride for both.
    Planar { u: &'a [u8], v: &'a [u8], stride: usize },
    /// Cb and Cr in turn, as graphics cards take them.
    Interleaved { uv: &'a [u8], stride: usize },
}

/// A decoded picture (8-bit 4:2:0) where the decoder keeps it. Both sides are even.
#[derive(Clone, Copy)]
pub(crate) struct View<'a> {
    pub width: usize,
    pub height: usize,
    pub y: &'a [u8],
    pub y_stride: usize,
    pub chroma: Chroma<'a>,
    pub color: Color,
}

impl<'a> View<'a> {
    fn planes(&self) -> [Plane<'a>; 3] {
        let (width, height) = (self.width / 2, self.height / 2);
        let luma = Plane { data: self.y, stride: self.y_stride, step: 1, width: self.width, height: self.height };
        let (u, v, stride, step) = match self.chroma {
            Chroma::Planar { u, v, stride } => (u, v, stride, 1),
            Chroma::Interleaved { uv, stride } => (uv, &uv[1..], stride, 2),
        };
        [luma, Plane { data: u, stride, step, width, height }, Plane { data: v, stride, step, width, height }]
    }

    /// Copies the picture tightly packed into `planes`, reusing their memory.
    pub fn copy_nv12(&self, [y, uv]: &mut [Vec<u8>; 2]) {
        y.clear();
        uv.clear();
        for row in self.y.chunks(self.y_stride).take(self.height) {
            y.extend_from_slice(&row[..self.width]);
        }
        match self.chroma {
            Chroma::Interleaved { uv: from, stride } => {
                for row in from.chunks(stride).take(self.height / 2) {
                    uv.extend_from_slice(&row[..self.width]);
                }
            }
            Chroma::Planar { u, v, stride } => {
                uv.resize(self.width * self.height / 2, 0);
                let rows = u.chunks(stride).zip(v.chunks(stride));
                for (out, (u, v)) in uv.chunks_exact_mut(self.width).zip(rows) {
                    for ((out, &u), &v) in out.as_chunks_mut::<2>().0.iter_mut().zip(u).zip(v) {
                        *out = [u, v];
                    }
                }
            }
        }
    }

    pub fn to_nv12(self) -> Nv12 {
        self.to_nv12_in(Default::default())
    }

    /// The same, in the memory of `planes`.
    pub fn to_nv12_in(self, mut planes: [Vec<u8>; 2]) -> Nv12 {
        self.copy_nv12(&mut planes);
        Nv12 { width: self.width, height: self.height, planes, color: self.color }
    }

    /// The picture as RGBA, no larger than `max_long` on its long side.
    pub fn to_rgba(self, max_long: Option<u32>) -> Picture {
        let long = self.width.max(self.height);
        let Some(max) = max_long.map(|m| m.max(2) as usize).filter(|&m| m < long) else {
            return self.rgba();
        };
        let side = |n: usize| even((n * max) as f64 / long as f64);
        let small = Planar::scaled(&self, side(self.width), side(self.height));
        small.view(self.color).rgba()
    }

    /// Whether every 997th pixel would be near black as RGBA. By its colour too, not by its light alone: a deep blue
    /// is hardly lighter than black.
    pub fn is_dark(&self) -> bool {
        let [luma, u, v] = self.planes();
        let [gain, offset, red_v, green_u, green_v, blue_u] = self.color.to_rgb();
        (0..self.width * self.height).step_by(997).all(|at| {
            let (x, y) = (at % self.width, at / self.width);
            let light = (i32::from(luma.row(y)[x]) - offset) * gain + (1 << 15);
            let cb = i32::from(u.row(y / 2)[x / 2 * u.step]) - 128;
            let cr = i32::from(v.row(y / 2)[x / 2 * v.step]) - 128;
            [red_v * cr, -green_u * cb - green_v * cr, blue_u * cb].iter().all(|tint| light + tint < 24 << 16)
        })
    }

    fn rgba(&self) -> Picture {
        let [luma, u, v] = self.planes();
        let [gain, offset, red_v, green_u, green_v, blue_u] = self.color.to_rgb();
        let mut rgba = vec![255; self.width * self.height * 4];
        for (y, out) in rgba.chunks_exact_mut(self.width * 4).enumerate() {
            let (ys, us, vs) = (luma.row(y), u.row(y / 2), v.row(y / 2));
            for (x, px) in out.as_chunks_mut::<4>().0.iter_mut().enumerate() {
                let light = (i32::from(ys[x]) - offset) * gain + (1 << 15);
                let cb = i32::from(us[x / 2 * u.step]) - 128;
                let cr = i32::from(vs[x / 2 * v.step]) - 128;
                let byte = |n: i32| (n >> 16).clamp(0, 255) as u8;
                px[0] = byte(light + red_v * cr);
                px[1] = byte(light - green_u * cb - green_v * cr);
                px[2] = byte(light + blue_u * cb);
            }
        }
        Picture { width: self.width as u32, height: self.height as u32, rgba }
    }
}

/// A picture kept after its decoder has moved on.
pub(crate) struct Nv12 {
    pub width: usize,
    pub height: usize,
    pub planes: [Vec<u8>; 2],
    pub color: Color,
}

impl Nv12 {
    pub fn view(&self) -> View<'_> {
        let chroma = Chroma::Interleaved { uv: &self.planes[1], stride: self.width };
        View { width: self.width, height: self.height, y: &self.planes[0], y_stride: self.width, chroma, color: self.color }
    }
}

/// One picture of the phone's screen or camera, as RGBA.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Picture {
    pub width: u32,
    pub height: u32,
    /// Four bytes a pixel, row by row, always opaque.
    pub rgba: Vec<u8>,
}

impl Picture {
    /// The picture no larger than `max_long` on its long side.
    pub fn shrunk(self, max_long: u32) -> Self {
        let (width, height) = (self.width as usize, self.height as usize);
        let (long, max) = (width.max(height), max_long.max(2) as usize);
        if max >= long {
            return self;
        }
        let side = |n: usize| even((n * max) as f64 / long as f64);
        let (w, h) = (side(width), side(height));
        let mut rgba = vec![255; w * h * 4];
        for channel in 0..3 {
            let plane = Plane { data: &self.rgba[channel..], stride: width * 4, step: 4, width, height };
            for (px, value) in rgba.as_chunks_mut::<4>().0.iter_mut().zip(resize(&plane, w, h)) {
                px[channel] = value;
            }
        }
        Self { width: w as u32, height: h as u32, rgba }
    }

    pub fn turned(&self, turn: Turn) -> Self {
        let (pixels, _) = self.rgba.as_chunks::<4>();
        let (out, width, height) = turned(pixels, self.width as usize, self.height as usize, turn);
        Self { width: width as u32, height: height as u32, rgba: out.into_flattened() }
    }
}

/// Y, then Cb, then Cr, tightly packed: what the encoder reads.
pub(crate) struct Planar {
    pub width: usize,
    pub height: usize,
    pub planes: [Vec<u8>; 3],
}

impl Planar {
    fn scaled(view: &View, width: usize, height: usize) -> Self {
        let mut chroma = false;
        let planes = view.planes().map(|plane| {
            let half = if std::mem::replace(&mut chroma, true) { 2 } else { 1 };
            resize(&plane, width / half, height / half)
        });
        Self { width, height, planes }
    }

    fn view(&self, color: Color) -> View<'_> {
        let [y, u, v] = &self.planes;
        let chroma = Chroma::Planar { u, v, stride: self.width / 2 };
        View { width: self.width, height: self.height, y, y_stride: self.width, chroma, color }
    }

    /// The picture turned, as large as fits in the box and centred; the rest stays dark.
    pub fn fitted(view: &View, turn: Turn, box_width: usize, box_height: usize) -> Self {
        let (w, h) = if turn.swaps() { (view.height, view.width) } else { (view.width, view.height) };
        let k = (box_width as f64 / w as f64).min(box_height as f64 / h as f64);
        let (w, h) = (even(w as f64 * k).min(box_width), even(h as f64 * k).min(box_height));
        let (left, top) = ((box_width - w) / 4 * 2, (box_height - h) / 4 * 2);
        let small = if turn.swaps() { Self::scaled(view, h, w) } else { Self::scaled(view, w, h) };
        if turn == Turn::None && (w, h) == (box_width, box_height) {
            return small;
        }
        let mut chroma = false;
        let planes = small.planes.map(|plane| {
            let (half, dark) = if std::mem::replace(&mut chroma, true) { (2, 128) } else { (1, view.color.black()) };
            let (plane, w, _) = turned(&plane, small.width / half, small.height / half, turn);
            let mut out = vec![dark; (box_width / half) * (box_height / half)];
            let rows = out.chunks_exact_mut(box_width / half).skip(top / half);
            for (out, row) in rows.zip(plane.chunks_exact(w)) {
                out[left / half..][..w].copy_from_slice(row);
            }
            out
        });
        Self { width: box_width, height: box_height, planes }
    }
}

/// To the nearest even number, at least 2.
fn even(n: f64) -> usize {
    ((n / 2.0).round() as usize * 2).max(2)
}

/// `pixels` turned clockwise, and its new size.
fn turned<T: Copy>(pixels: &[T], width: usize, height: usize, turn: Turn) -> (Vec<T>, usize, usize) {
    let at = |x: usize, y: usize| pixels[y * width + x];
    let (w, h) = if turn.swaps() { (height, width) } else { (width, height) };
    let mut out = Vec::with_capacity(pixels.len());
    for y in 0..h {
        match turn {
            Turn::None => out.extend_from_slice(&pixels[y * width..][..width]),
            Turn::Right => out.extend((0..w).map(|x| at(y, height - 1 - x))),
            Turn::Half => out.extend((0..w).map(|x| at(width - 1 - x, height - 1 - y))),
            Turn::Left => out.extend((0..w).map(|x| at(width - 1 - y, x))),
        }
    }
    (out, w, h)
}

/// For each new sample, where its old ones start and how much each counts, in 1/16384: an average
/// of what it covers going down, a blend of the two nearest going up.
fn weights(from: usize, to: usize) -> Vec<(usize, Vec<u32>)> {
    const ONE: f64 = 16384.0;
    let ratio = from as f64 / to as f64;
    (0..to)
        .map(|i| {
            let (start, mut parts) = if ratio > 1.0 {
                let (a, b) = (i as f64 * ratio, (i + 1) as f64 * ratio);
                let (first, last) = (a as usize, (b.ceil() as usize).min(from));
                let covered = |n: usize| ((n + 1) as f64).min(b) - (n as f64).max(a);
                (first, (first..last).map(|n| (covered(n).max(0.0) / ratio * ONE) as u32).collect::<Vec<_>>())
            } else {
                let at = ((i as f64 + 0.5) * ratio - 0.5).clamp(0.0, (from - 1) as f64);
                let first = (at as usize).min(from.saturating_sub(2));
                let blend = ((at - first as f64) * ONE) as u32;
                (first, if from == 1 { vec![ONE as u32] } else { vec![ONE as u32 - blend, blend] })
            };
            // What rounding lost, so flat areas keep their exact value.
            let sum: u32 = parts.iter().sum();
            let middle = parts.len() / 2;
            parts[middle] = (parts[middle] + ONE as u32).saturating_sub(sum);
            (start, parts)
        })
        .collect()
}

fn resize(plane: &Plane, width: usize, height: usize) -> Vec<u8> {
    let mut out = Vec::with_capacity(width * height);
    if (width, height) == (plane.width, plane.height) {
        for y in 0..height {
            out.extend(plane.row(y).iter().step_by(plane.step));
        }
        return out;
    }
    // Down the columns first: whole rows at a time, and usually the axis that loses the most.
    let across = weights(plane.width, width);
    let mut sums = vec![0u32; plane.width];
    for (start, parts) in weights(plane.height, height) {
        sums.fill(1 << 5);
        for (i, &part) in parts.iter().enumerate() {
            let row = plane.row(start + i);
            if plane.step == 1 {
                sums.iter_mut().zip(row).for_each(|(sum, &v)| *sum += u32::from(v) * part);
            } else {
                sums.iter_mut().zip(row.iter().step_by(plane.step)).for_each(|(sum, &v)| *sum += u32::from(v) * part);
            }
        }
        // 14 bits of weight, 8 of value: 6 go here, so the second pass still fits 32 bits.
        sums.iter_mut().for_each(|sum| *sum >>= 6);
        out.extend(across.iter().map(|(start, parts)| {
            let sum: u32 = parts.iter().zip(&sums[*start..]).map(|(part, v)| part * v).sum();
            ((sum + (1 << 21)) >> 22) as u8
        }));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    const LIMITED_709: Color = Color { matrix: Matrix::Bt709, full_range: false };

    fn flat(width: usize, height: usize, [y, u, v]: [u8; 3], color: Color) -> Nv12 {
        Nv12 { width, height, planes: [vec![y; width * height], [u, v].repeat(width * height / 4)], color }
    }

    #[test]
    fn known_colours_come_out_right() {
        let full_601 = Color { matrix: Matrix::Bt601, full_range: true };
        for (yuv, color, rgb) in [
            ([16, 128, 128], LIMITED_709, [0, 0, 0]),
            ([235, 128, 128], LIMITED_709, [255, 255, 255]),
            ([63, 102, 240], LIMITED_709, [255, 1, 0]),
            ([0, 128, 128], full_601, [0, 0, 0]),
            ([76, 85, 255], full_601, [254, 0, 0]),
        ] {
            let picture = flat(4, 4, yuv, color).view().to_rgba(None);
            let px = &picture.rgba[..3];
            assert!(px.iter().zip(rgb).all(|(a, b): (&u8, u8)| a.abs_diff(b) <= 1), "{yuv:?} gave {px:?}, not {rgb:?}");
            assert_eq!(picture.rgba[3], 255);
        }
    }

    #[test]
    fn dark_is_judged_as_the_rgba_would_be() {
        let full_601 = Color { matrix: Matrix::Bt601, full_range: true };
        for (yuv, color, dark) in [
            ([16, 128, 128], LIMITED_709, true),
            ([36, 128, 128], LIMITED_709, true),
            ([37, 128, 128], LIMITED_709, false),
            ([23, 128, 128], full_601, true),
            ([24, 128, 128], full_601, false),
            // Pure blue, and a dark red: both with less light than the greys above.
            ([32, 240, 118], LIMITED_709, false),
            ([26, 122, 150], LIMITED_709, false),
        ] {
            let picture = flat(100, 60, yuv, color);
            let rgba = picture.view().to_rgba(None).rgba;
            let near_black = rgba.as_chunks::<4>().0.iter().step_by(997).all(|px| px[..3].iter().all(|light| *light < 24));
            assert_eq!((picture.view().is_dark(), near_black), (dark, dark), "{yuv:?}");
        }
        let mut spot = flat(100, 60, [16, 128, 128], LIMITED_709);
        spot.planes[0][997 * 3] = 235;
        assert!(!spot.view().is_dark());
    }

    #[test]
    fn a_small_picture_is_made_smaller_still() {
        let rgba = |px: [u8; 4], count: usize| px.repeat(count);
        // The upper half one colour, the lower half another.
        let halves = |w: usize, h: usize| [rgba([200, 90, 10, 255], w * h / 2), rgba([0, 40, 250, 255], w * h / 2)].concat();
        let picture = Picture { width: 116, height: 256, rgba: halves(116, 256) };
        assert_eq!(picture.clone().shrunk(96), Picture { width: 44, height: 96, rgba: halves(44, 96) });
        assert_eq!(picture.clone().shrunk(256), picture);
    }

    #[test]
    fn scaling_keeps_flat_areas_exact_and_averages_the_rest() {
        let picture = flat(100, 60, [201, 90, 33], LIMITED_709);
        for (w, h) in [(38, 22), (100, 60), (170, 98)] {
            let scaled = Planar::scaled(&picture.view(), w, h);
            assert_eq!(scaled.planes, [vec![201; w * h], vec![90; w * h / 4], vec![33; w * h / 4]], "{w}x{h}");
        }
        let checks: Vec<u8> = (0..64).map(|i| if (i % 8 + i / 8) % 2 == 0 { 0 } else { 200 }).collect();
        let plane = Plane { data: &checks, stride: 8, step: 1, width: 8, height: 8 };
        assert_eq!(resize(&plane, 4, 4), [100; 16]);
    }

    #[test]
    fn a_turned_picture_has_its_corners_where_they_belong() {
        let rgba = |ids: &[u8]| ids.iter().flat_map(|&i| [i, i, i, 255]).collect::<Vec<_>>();
        let picture = Picture { width: 3, height: 2, rgba: rgba(&[1, 2, 3, 4, 5, 6]) };
        for (turn, width, ids) in [
            (Turn::None, 3, [1, 2, 3, 4, 5, 6]),
            (Turn::Right, 2, [4, 1, 5, 2, 6, 3]),
            (Turn::Half, 3, [6, 5, 4, 3, 2, 1]),
            (Turn::Left, 2, [3, 6, 2, 5, 1, 4]),
        ] {
            let out = picture.turned(turn);
            assert_eq!((out.width, &out.rgba), (width, &rgba(&ids)), "{turn:?}");
        }
        assert_eq!(Turn::None.since(Turn::Right), Turn::Left);
    }

    #[test]
    fn a_picture_of_another_shape_is_centred_with_dark_bars() {
        let wide = flat(200, 100, [180, 60, 70], LIMITED_709);
        let out = Planar::fitted(&wide.view(), Turn::None, 100, 200);
        // 100x50 in the middle of 100x200, from row 74 (kept even).
        let rows: Vec<u8> = out.planes[0].chunks(100).map(|row| row[50]).collect();
        assert_eq!((rows[73], rows[74], rows[123], rows[124]), (16, 180, 180, 16));
        assert_eq!((out.planes[1][0], out.planes[1][50 * 50 + 25]), (128, 60));
        // Turned, it fills the box.
        let full = Planar::fitted(&wide.view(), Turn::Left, 100, 200);
        assert!(full.planes[0].iter().all(|&y| y == 180));
    }
}
