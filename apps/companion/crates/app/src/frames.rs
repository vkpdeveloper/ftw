//! The phone camera's pictures for the virtual camera, from the decoder of the camera window. That window is open for
//! as long as the camera is live.

use std::sync::{Arc, Mutex};

use calm_devices::vcam::feed::{Chroma, Frame, FrameSink, FrameSource};
use calm_media::{Picture, PictureSink};
use calm_ui::Ui;
use rune::AppHandle;

use crate::link::lock;

pub struct CameraFrames(pub AppHandle<Ui>);

impl FrameSource for CameraFrames {
    fn watch(&self, to: FrameSink) -> Box<dyn Send> {
        let to = Mutex::new(to);
        let to: PictureSink = Arc::new(move |picture: &Picture| give(picture, &mut *lock(&to)));
        let held = to.clone();
        self.0.update_if(move |ui, _| {
            calm_windows::camera::watch(ui, &to);
            false
        });
        Box::new(held)
    }
}

/// BT.601 in video range, which is what a webcam's picture is taken for.
fn give(picture: &Picture, to: &mut dyn FnMut(&Frame<'_>)) {
    let (width, height) = (picture.width as usize, picture.height as usize);
    if width == 0 || height == 0 {
        return;
    }
    let part =
        |[r, g, b]: [i32; 3], [kr, kg, kb]: [i32; 3], zero: i32| (((kr * r + kg * g + kb * b + 128) >> 8) + zero).clamp(0, 255) as u8;
    let y: Vec<u8> = picture
        .rgba
        .as_chunks::<4>()
        .0
        .iter()
        .map(|pixel| part([pixel[0], pixel[1], pixel[2]].map(i32::from), [66, 129, 25], 16))
        .collect();
    let stride = width.div_ceil(2) * 2;
    let mut uv = Vec::with_capacity(stride * height.div_ceil(2));
    for row in picture.rgba.chunks_exact(width * 4).step_by(2) {
        for pixel in row.chunks(8) {
            let color = [pixel[0], pixel[1], pixel[2]].map(i32::from);
            uv.push(part(color, [-38, -74, 112], 128));
            uv.push(part(color, [112, -94, -18], 128));
        }
    }
    to(&Frame { width, height, y: &y, y_stride: width, chroma: Chroma::Interleaved { uv: &uv, stride } });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_picture_becomes_video_range_planes_also_at_odd_sizes() {
        let pixels = [[255, 255, 255, 255], [0, 0, 0, 255], [255, 0, 0, 255]];
        let picture = Picture { width: 3, height: 1, rgba: pixels.concat() };
        let mut seen = None;
        give(&picture, &mut |frame| {
            let Chroma::Interleaved { uv, stride } = frame.chroma else { panic!("NV12") };
            seen = Some((frame.width, frame.y.to_vec(), uv.to_vec(), stride));
        });
        assert_eq!(seen, Some((3, vec![235, 16, 82], vec![128, 128, 90, 240], 4)));
    }
}
