//! Hands decoded frames to ffmpeg, which turns them upright and writes them to the loopback device.

use std::ffi::OsString;
use std::io::{ErrorKind, Read, Write};
use std::path::{Path, PathBuf};
use std::process::{Child, Command, Stdio};
use std::sync::{Arc, Condvar, Mutex};

use crate::lock;

/// The colour planes of an 8-bit 4:2:0 frame, half as wide and high as the frame.
#[derive(Clone, Copy, Debug)]
pub enum Chroma<'a> {
    /// I420: Cb and Cr apart, with one stride for both.
    Planar { u: &'a [u8], v: &'a [u8], stride: usize },
    /// NV12: Cb and Cr in turn.
    Interleaved { uv: &'a [u8], stride: usize },
}

/// A decoded camera frame as the sensor has it, not turned upright.
#[derive(Clone, Copy, Debug)]
pub struct Frame<'a> {
    pub width: usize,
    pub height: usize,
    pub y: &'a [u8],
    pub y_stride: usize,
    pub chroma: Chroma<'a>,
}

pub type FrameSink = Box<dyn FnMut(&Frame<'_>) + Send>;

/// The live camera's decoded frames. The decoder may start before or after the watching does, and
/// starts again with every new stream.
pub trait FrameSource: Send + Sync {
    /// Calls `to` with every frame, on any thread, until the returned guard is dropped.
    fn watch(&self, to: FrameSink) -> Box<dyn Send>;
}

/// Meeting apps want one landscape size for the whole call, whichever way the phone is held.
pub fn frame_size(width: u32, height: u32) -> (u32, u32) {
    let even = |n: u32| n.next_multiple_of(2).max(2);
    (even(width.max(height)), even(width.min(height)))
}

/// ffmpeg filters that turn the sensor image upright; `rotation` is clockwise degrees.
pub fn rotation_filter(rotation: i32) -> Option<&'static str> {
    match ((f64::from(rotation) / 90.0).round() as i32 * 90).rem_euclid(360) {
        90 => Some("transpose=clock"),
        180 => Some("hflip,vflip"),
        270 => Some("transpose=cclock"),
        _ => None,
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Pixels {
    Nv12,
    I420,
}

/// What a running ffmpeg was started for. Any change starts another.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
struct Input {
    width: usize,
    height: usize,
    pixels: Pixels,
    rotation: i32,
}

/// Raw frames in on stdin, an upright picture letterboxed into `size` out to `target`.
fn ffmpeg_args(target: &Path, input: Input, (width, height): (u32, u32)) -> Vec<OsString> {
    let turn = rotation_filter(input.rotation).map(|turn| format!("{turn},")).unwrap_or_default();
    let filters = format!(
        "{turn}scale={width}:{height}:force_original_aspect_ratio=decrease,pad={width}:{height}:(ow-iw)/2:(oh-ih)/2,format=yuv420p"
    );
    let pixels = if input.pixels == Pixels::Nv12 { "nv12" } else { "yuv420p" };
    let size = format!("{}x{}", input.width, input.height);
    let before = ["-hide_banner", "-loglevel", "error", "-fflags", "nobuffer", "-flags", "low_delay", "-f", "rawvideo"];
    let about = ["-pix_fmt", pixels, "-video_size", &size, "-framerate", "30", "-i", "pipe:0", "-vf", &filters, "-f", "v4l2"];
    before.into_iter().chain(about).map(OsString::from).chain([target.into()]).collect()
}

#[derive(Default)]
struct State {
    /// The newest frame not written yet. A slow ffmpeg skips frames rather than fall behind.
    next: Option<(Input, Vec<u8>)>,
    /// Memory to pack the next frame into.
    spare: Vec<u8>,
    rotation: i32,
    child: Option<Child>,
    stopped: bool,
}

#[derive(Default)]
struct Shared {
    state: Mutex<State>,
    wake: Condvar,
}

impl Shared {
    fn stop(&self) {
        let mut state = lock(&self.state);
        state.stopped = true;
        // Ends a write that hangs too.
        if let Some(child) = &mut state.child {
            let _ = child.kill();
        }
        self.wake.notify_one();
    }

    fn push(&self, frame: &Frame<'_>) {
        let (mut bytes, rotation) = {
            let mut state = lock(&self.state);
            if state.stopped {
                return;
            }
            (std::mem::take(&mut state.spare), state.rotation)
        };
        let Some(pixels) = pack(frame, &mut bytes) else { return };
        let mut state = lock(&self.state);
        let input = Input { width: frame.width, height: frame.height, pixels, rotation };
        if let Some((_, skipped)) = state.next.replace((input, bytes)) {
            state.spare = skipped;
        }
        self.wake.notify_one();
    }
}

/// Copies a frame tightly packed into `out`. `None` for one whose planes are too short for its size.
fn pack(frame: &Frame<'_>, out: &mut Vec<u8>) -> Option<Pixels> {
    fn plane(out: &mut Vec<u8>, data: &[u8], stride: usize, width: usize, height: usize) -> Option<()> {
        for row in 0..height {
            out.extend_from_slice(data.get(row * stride..)?.get(..width)?);
        }
        Some(())
    }
    out.clear();
    let (width, height) = (frame.width.div_ceil(2), frame.height.div_ceil(2));
    plane(out, frame.y, frame.y_stride, frame.width, frame.height)?;
    match frame.chroma {
        Chroma::Planar { u, v, stride } => {
            plane(out, u, stride, width, height)?;
            plane(out, v, stride, width, height)?;
            Some(Pixels::I420)
        }
        Chroma::Interleaved { uv, stride } => {
            plane(out, uv, stride, width * 2, height)?;
            Some(Pixels::Nv12)
        }
    }
}

/// Feeds frames into ffmpeg, which starts with the first one and again when the phone turns.
/// Dropped, it stops.
pub struct LoopbackFeed {
    shared: Arc<Shared>,
    /// Kept to go on getting frames.
    watching: Option<Box<dyn Send>>,
}

impl LoopbackFeed {
    /// `ffmpeg`: the program, and arguments that go before the rest. `on_fail` runs on the feed's
    /// thread when ffmpeg quits on its own, with the end of what it printed.
    pub(crate) fn start(
        frames: &dyn FrameSource,
        ffmpeg: Vec<OsString>,
        target: PathBuf,
        size: (u32, u32),
        rotation: i32,
        on_fail: impl FnOnce(String) + Send + 'static,
    ) -> Self {
        let shared = Arc::new(Shared::default());
        lock(&shared.state).rotation = rotation;
        let writer = shared.clone();
        std::thread::spawn(move || {
            if let Err(why) = write(&writer, &ffmpeg, &target, size)
                && !lock(&writer.state).stopped
            {
                writer.stop();
                on_fail(why);
            }
        });
        let to = shared.clone();
        let watching = Some(frames.watch(Box::new(move |frame| to.push(frame))));
        Self { shared, watching }
    }

    /// The phone turned; ffmpeg starts again at the next frame with the new filter.
    pub fn set_rotation(&self, rotation: i32) {
        lock(&self.shared.state).rotation = rotation;
    }
}

impl Drop for LoopbackFeed {
    fn drop(&mut self) {
        self.watching = None;
        self.shared.stop();
    }
}

/// Writes frames as they come until the feed stops, or says why ffmpeg did.
fn write(shared: &Shared, ffmpeg: &[OsString], target: &Path, size: (u32, u32)) -> Result<(), String> {
    let mut running: Option<Running> = None;
    let done = loop {
        let mut state = shared.wake.wait_while(lock(&shared.state), |s| s.next.is_none() && !s.stopped).unwrap_or_else(|e| e.into_inner());
        if state.stopped {
            break Ok(());
        }
        let Some((input, bytes)) = state.next.take() else { continue };
        drop(state);
        if running.as_ref().is_none_or(|r| r.input != input) {
            if let Some(old) = running.take() {
                old.end(shared);
            }
            match Running::start(shared, ffmpeg, target, input, size) {
                Ok(started) => running = Some(started),
                Err(why) => break Err(why),
            }
        }
        let written = running.as_mut().is_some_and(|r| r.stdin.write_all(&bytes).is_ok());
        lock(&shared.state).spare = bytes;
        if !written {
            let said = running.take().map(|r| r.end(shared)).unwrap_or_default();
            break Err(said.trim().lines().next_back().unwrap_or("ffmpeg stopped.").to_owned());
        }
    };
    if let Some(running) = running {
        running.end(shared);
    }
    done
}

struct Running {
    input: Input,
    stdin: std::process::ChildStdin,
    said: std::thread::JoinHandle<String>,
}

impl Running {
    fn start(shared: &Shared, ffmpeg: &[OsString], target: &Path, input: Input, size: (u32, u32)) -> Result<Self, String> {
        let mut command = Command::new(&ffmpeg[0]);
        command.args(&ffmpeg[1..]).args(ffmpeg_args(target, input, size));
        let started = command.stdin(Stdio::piped()).stdout(Stdio::null()).stderr(Stdio::piped()).spawn();
        let mut child =
            started.map_err(|e| if e.kind() == ErrorKind::NotFound { "ffmpeg is not installed.".to_owned() } else { e.to_string() })?;
        let (Some(stdin), Some(mut stderr)) = (child.stdin.take(), child.stderr.take()) else { return Err("ffmpeg stopped.".to_owned()) };
        let said = std::thread::spawn(move || {
            // Read all along, so ffmpeg never waits for it, and only the end is kept.
            let (mut said, mut buf) = (Vec::new(), [0; 1024]);
            while let Ok(n @ 1..) = stderr.read(&mut buf) {
                said.extend_from_slice(&buf[..n]);
                said.drain(..said.len().saturating_sub(600));
            }
            String::from_utf8_lossy(&said).into_owned()
        });
        let mut state = lock(&shared.state);
        if state.stopped {
            let _ = child.kill();
        }
        state.child = Some(child);
        Ok(Self { input, stdin, said })
    }

    /// Ends ffmpeg, and what it printed last.
    fn end(self, shared: &Shared) -> String {
        drop(self.stdin);
        let child = lock(&shared.state).child.take();
        if let Some(mut child) = child {
            let _ = child.kill();
            let _ = child.wait();
        }
        self.said.join().unwrap_or_default()
    }
}

#[cfg(all(test, unix))]
mod tests {
    use super::*;
    use crate::testing::{FakeFrames, Scratch, until};

    const LOG: &str = "echo \"$*\" >> \"$root/args\"\ncat >> \"$root/frames\"";

    fn frames(dir: &Scratch) -> Vec<u8> {
        std::fs::read(dir.join("frames")).unwrap_or_default()
    }

    fn start(dir: &Scratch, frames: &FakeFrames, script: &str) -> (LoopbackFeed, Arc<Mutex<Vec<String>>>) {
        let camera = super::super::VirtualCamera::fake(dir, script);
        let failures: Arc<Mutex<Vec<String>>> = Arc::default();
        let failed = failures.clone();
        let feed = LoopbackFeed::start(frames, camera.ffmpeg, "/dev/video10".into(), (1280, 720), 0, move |why| lock(&failed).push(why));
        (feed, failures)
    }

    #[test]
    fn the_output_is_always_landscape_and_even() {
        assert_eq!(frame_size(720, 1280), (1280, 720));
        assert_eq!(frame_size(1280, 720), (1280, 720));
        assert_eq!(frame_size(961, 541), (962, 542));
    }

    #[test]
    fn filters_turn_the_picture_clockwise() {
        for (rotation, filter) in [
            (0, None),
            (90, Some("transpose=clock")),
            (180, Some("hflip,vflip")),
            (270, Some("transpose=cclock")),
            (-90, Some("transpose=cclock")),
            (360, None),
        ] {
            assert_eq!(rotation_filter(rotation), filter);
        }
        let input = Input { width: 1920, height: 1080, pixels: Pixels::Nv12, rotation: 90 };
        let args = ffmpeg_args(Path::new("/dev/video10"), input, (1280, 720));
        let args: Vec<_> = args.iter().map(|arg| arg.to_str().unwrap()).collect();
        assert!(args.join(" ").contains("-f rawvideo -pix_fmt nv12 -video_size 1920x1080 -framerate 30 -i pipe:0"));
        let filters = "transpose=clock,scale=1280:720:force_original_aspect_ratio=decrease,pad=1280:720:(ow-iw)/2:(oh-ih)/2,format=yuv420p";
        assert_eq!(args[args.len() - 5..], ["-vf", filters, "-f", "v4l2", "/dev/video10"]);
    }

    #[test]
    fn frames_are_packed_without_padding_and_broken_ones_are_left_out() {
        let mut out = vec![9; 3];
        let y = [1, 1, 0, 1, 1, 0];
        let planar = |y, u| Frame { width: 2, height: 2, y, y_stride: 3, chroma: Chroma::Planar { u, v: &[3, 0], stride: 2 } };
        assert_eq!(pack(&planar(&y, &[2, 0]), &mut out), Some(Pixels::I420));
        assert_eq!(out, [1, 1, 1, 1, 2, 3]);
        assert_eq!(pack(&planar(&y[..4], &[2, 0]), &mut out), None);
        assert_eq!(pack(&planar(&y, &[]), &mut out), None);
    }

    #[tokio::test]
    async fn ffmpeg_starts_with_the_first_frame_and_again_when_the_phone_turns() {
        let (dir, source) = (Scratch::new(), FakeFrames::default());
        let (feed, failures) = start(&dir, &source, LOG);
        source.send(b'a');
        until("a frame", || frames(&dir) == b"aaaaaaaaaaaa").await;
        source.send(b'b');
        until("another", || frames(&dir).len() == 24).await;
        feed.set_rotation(90);
        source.send(b'c');
        until("the turned one", || frames(&dir).len() == 36).await;
        let runs = std::fs::read_to_string(dir.join("args")).unwrap();
        assert_eq!(runs.lines().map(|run| run.contains("transpose=clock,")).collect::<Vec<_>>(), [false, true]);
        drop(feed);
        assert!(!source.watched() && lock(&failures).is_empty());
    }

    #[tokio::test]
    async fn ffmpeg_quitting_is_reported_once_and_a_stop_is_not() {
        let (dir, source) = (Scratch::new(), FakeFrames::default());
        let (feed, failures) = start(&dir, &source, "echo 'First' >&2; echo '/dev/video10: Device or resource busy' >&2; exit 1");
        until("the failure", || {
            source.send(b'a');
            !lock(&failures).is_empty()
        })
        .await;
        source.send(b'b');
        assert_eq!(*lock(&failures), ["/dev/video10: Device or resource busy"]);
        drop(feed);

        let frames = FakeFrames::default();
        let failed: Arc<Mutex<Vec<String>>> = Arc::default();
        let told = failed.clone();
        let feed = LoopbackFeed::start(&frames, vec![dir.join("none").into()], "/x".into(), (2, 2), 0, move |why| lock(&told).push(why));
        frames.send(b'a');
        until("the failure", || !lock(&failed).is_empty()).await;
        assert_eq!(*lock(&failed), ["ffmpeg is not installed."]);
        drop(feed);
    }

    #[tokio::test]
    async fn a_slow_ffmpeg_gets_the_newest_frame_next() {
        let (dir, source) = (Scratch::new(), FakeFrames::default());
        // Takes one frame, then waits for the go.
        let (feed, _) = start(&dir, &source, "head -c 0; while [ ! -e \"$root/go\" ]; do sleep 0.01; done; cat > \"$root/frames\"");
        // More than a pipe holds.
        let y = vec![1; 512 * 512];
        let uv = vec![1; 512 * 256];
        let send = |fill: u8| {
            let (y, uv) = (y.iter().map(|_| fill).collect::<Vec<_>>(), uv.iter().map(|_| fill).collect::<Vec<_>>());
            let to = lock(&source.0).clone().unwrap();
            (lock(&to))(&Frame { width: 512, height: 512, y: &y, y_stride: 512, chroma: Chroma::Interleaved { uv: &uv, stride: 512 } });
        };
        send(1);
        until("the write", || lock(&feed.shared.state).next.is_none()).await;
        for fill in 2..=9 {
            send(fill);
        }
        dir.put("go", "");
        let whole = 512 * 512 * 3 / 2;
        until("two frames", || frames(&dir).len() == whole * 2).await;
        assert_eq!((frames(&dir)[0], frames(&dir)[whole]), (1, 9));
    }
}
