//! The phone camera's pictures for the virtual camera. The window's own decoder keeps its pictures to itself, so
//! the stream goes to a second one here, for as long as a meeting app gets the camera.

use std::sync::{Arc, Mutex};

use calm_devices::vcam::feed::{Chroma, Frame, FrameSink, FrameSource};
use calm_host::HostHandle;
use calm_media::{Picture, VideoDecoder, VideoEvent};
use calm_types::action::{ByteSink, MediaSinks};
use calm_types::requests::{CameraKey, Request};
use calm_types::{Action, Host, Reply, WindowKind};

use crate::link::{Link, lock};

/// In a stream chunk's first byte: it holds the parameter sets.
const CONFIG: u8 = 0x02;

#[derive(Clone, Default)]
pub struct CameraFrames(Arc<Mutex<State>>);

#[derive(Default)]
struct State {
    /// The live stream's parameter sets. The phone sends them once, and the watching may start later.
    sets: Vec<u8>,
    decoder: Option<Arc<VideoDecoder>>,
}

impl CameraFrames {
    /// The camera window takes its stream from here on: this listens in.
    pub fn tap(&self, sinks: MediaSinks) -> MediaSinks {
        let mut state = lock(&self.0);
        state.sets.clear();
        if let Some(decoder) = &state.decoder {
            decoder.restart();
        }
        let video = sinks.video.map(|window| -> ByteSink {
            let frames = self.clone();
            Arc::new(move |chunk| {
                window(chunk);
                frames.chunk(chunk);
            })
        });
        MediaSinks { video, ..sinks }
    }

    fn chunk(&self, chunk: &[u8]) {
        let mut state = lock(&self.0);
        if chunk.first().is_some_and(|flags| flags & CONFIG != 0) {
            state.sets = chunk.to_vec();
        }
        let decoder = state.decoder.clone();
        drop(state);
        if let Some(decoder) = decoder {
            decoder.chunk(chunk);
        }
    }

    fn watch(&self, need_key: impl Fn() + Send + Sync + 'static, to: FrameSink) -> Watching {
        let to = Arc::new(Mutex::new(to));
        let decoder = Arc::new_cyclic(|decoder: &std::sync::Weak<VideoDecoder>| {
            let decoder = decoder.clone();
            VideoDecoder::new(move |event| match event {
                VideoEvent::NeedKeyFrame => need_key(),
                VideoEvent::Picture { .. } => {
                    let Some(decoder) = decoder.upgrade() else { return };
                    let to = to.clone();
                    decoder.picture(None, move |picture| {
                        if let Some(picture) = picture {
                            give(&picture, &mut *lock(&to));
                        }
                    });
                }
                VideoEvent::Size { .. } => {}
            })
        });
        let mut state = lock(&self.0);
        if !state.sets.is_empty() {
            decoder.chunk(&state.sets);
        }
        state.decoder = Some(decoder.clone());
        Watching { frames: self.clone(), decoder }
    }
}

struct Watching {
    frames: CameraFrames,
    decoder: Arc<VideoDecoder>,
}

impl Drop for Watching {
    fn drop(&mut self) {
        let mut state = lock(&self.frames.0);
        if state.decoder.as_ref().is_some_and(|decoder| Arc::ptr_eq(decoder, &self.decoder)) {
            state.decoder = None;
        }
    }
}

impl FrameSource for Link {
    fn watch(&self, to: FrameSink) -> Box<dyn Send> {
        let link = self.clone();
        let need_key = move || {
            // Phones too old to know it send one by themselves before long.
            let ask = Action::Request { t: CameraKey::T, params: serde_json::json!({}), tag: None, reply: Reply::none() };
            if let Some(host) = link.host() {
                HostHandle::act(host, WindowKind::Camera, ask);
            }
        };
        Box::new(self.camera().watch(need_key, to))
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

    #[test]
    fn the_window_keeps_its_stream_and_a_late_watcher_gets_the_parameter_sets() {
        let frames = CameraFrames::default();
        let got: Arc<Mutex<Vec<Vec<u8>>>> = Arc::default();
        let window = got.clone();
        let sinks = frames.tap(MediaSinks { video: Some(Arc::new(move |chunk| lock(&window).push(chunk.to_vec()))), audio: None });
        let sink = sinks.video.unwrap();
        // The smallest sets a decoder takes for a stream: 16 by 16, baseline.
        let sets =
            [&[CONFIG, 0, 0, 0, 0, 0, 0, 0][..], &[0, 0, 0, 1, 0x67, 0x42, 0, 0x0a, 0xf8, 0x41, 0xa2, 0, 0, 0, 1, 0x68, 0xce, 0x38, 0x80]]
                .concat();
        let picture = [&[0, 0, 0, 0, 0, 0, 0, 1][..], &[0, 0, 0, 1, 0x41, 0x9a]].concat();
        sink(&sets);
        let (asked, asks) = std::sync::mpsc::channel();
        let watching = frames.watch(move || asked.send(()).unwrap(), Box::new(|_| {}));
        sink(&picture);
        // Only with the sets in place does the decoder know that it lacks a key frame.
        assert!(asks.try_recv().is_ok());
        assert_eq!(*lock(&got), [sets, picture]);
        drop(watching);
        assert!(lock(&frames.0).decoder.is_none());
    }
}
