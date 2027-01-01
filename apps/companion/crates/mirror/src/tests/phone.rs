//! The phone of these tests: it answers the share, and sends a stream made by ffmpeg in a folder of its own.

use std::path::PathBuf;
use std::process::Command;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use calm_logic_mirror::frame::Rect;
use calm_logic_mirror::prefs::DEFAULT_PREFS;
use calm_types::action::{Action, ByteSink};
use calm_types::bridge::MirrorPrefs;
use calm_types::{PushEvent, WindowKind};
use calm_ui::testing::{Live, Stage};
use rune::render::{Gpu, OFFSCREEN_FORMAT, Offscreen, Renderer};
use rune::{Key, KeyEvent, Mods, Pixels};
use serde_json::{Value, json};

use crate::session;
use crate::state::Mirror;

pub const SIZE: (f32, f32) = (360.0, 760.0);

type Sink = Arc<Mutex<Option<ByteSink>>>;

pub struct Phone {
    pub live: Live,
    video: Sink,
    sent: u64,
    /// One for the whole window, as it keeps the letters it has drawn.
    screen: Option<(Gpu, Renderer)>,
}

/// What the phone says to `screen.start`.
pub fn started(width: u32, height: u32) -> Value {
    json!({ "stream": 1, "width": width, "height": height, "codec": "h264", "control": true, "keyFrames": true, "touch": true, "protection": "off" })
}

pub fn stage(prefs: MirrorPrefs, answer: Value) -> (Stage, Sink) {
    let stage = Stage::window(crate::view).with(crate::install).size(SIZE.0, SIZE.1);
    stage.host.answer_json("screen.start", move |_| Ok(answer.clone()));
    for quiet in ["control.touch", "control.pinch", "control.nav", "control.input", "control.stop", "launcher.open", "device.dnd"] {
        stage.host.answer_json(quiet, |_| Ok(json!({})));
    }
    stage.host.answer_json("launcher.caps", |_| {
        Ok(json!({ "screens": ["notifications", "apps", "search", "tasks", "settings"], "dndAccess": true }))
    });
    stage.host.answer_json("device.volume", |_| Ok(json!({ "level": 9, "min": 0, "max": 25 })));
    stage.host.answer_json("screen.set", |set| Ok(json!({ "width": 320, "height": 704, "paused": set["paused"] })));
    let video: Sink = Arc::default();
    let sink = video.clone();
    stage.host.on(move |from, action| {
        assert!(from == WindowKind::Mirror || matches!(action, Action::Request { .. }));
        match action {
            Action::MediaSinks(sinks) => *sink.lock().unwrap() = sinks.video.clone(),
            Action::MirrorPrefs { reply } => reply.send(prefs.clone()),
            Action::MirrorRecord { reply, .. } | Action::MirrorRecordChunk { reply, .. } => reply.send(true),
            Action::MirrorRecordEnd { keep, reply, .. } => reply.send(keep.then(|| "Videos".to_owned())),
            action => return Some(action),
        }
        None
    });
    (stage, video)
}

impl Phone {
    /// A phone that shares its screen at once, with control.
    pub fn open() -> Self {
        Self::with(quiet_prefs(), started(320, 704))
    }

    pub fn with(prefs: MirrorPrefs, answer: Value) -> Self {
        let (stage, video) = stage(prefs, answer);
        Self::on(stage, video)
    }

    /// The usual phone in a window changed first.
    pub fn staged(change: impl FnOnce(Stage) -> Stage) -> Self {
        let (stage, video) = stage(quiet_prefs(), started(320, 704));
        Self::on(change(stage), video)
    }

    pub fn on(stage: Stage, video: Sink) -> Self {
        let mut live = stage.open();
        live.check_live_only(false);
        Self { live, video, sent: 0, screen: None }
    }

    pub fn page(&self) -> &Mirror {
        self.live.state.page::<Mirror>()
    }

    /// Where the phone's screen is in the window.
    pub fn screen(&self) -> Rect {
        let page = self.page();
        let layout = page.layout(page.win);
        Rect { x: layout.device.x + layout.screen.x, y: layout.device.y + layout.screen.y, ..layout.screen }
    }

    pub fn sink(&self) -> ByteSink {
        self.video.lock().unwrap().clone().expect("the window gave its sink")
    }

    /// Sends units as the phone cuts them, one at a time, and waits for each to be decoded.
    pub fn send(&mut self, units: &[Unit]) {
        let sink = self.sink();
        for unit in units {
            let before = self.pictures();
            unit.chunks(self.sent * 1_000_000 / 60).iter().for_each(|chunk| sink(chunk));
            self.sent += 1;
            let since = Instant::now();
            while self.pictures() == before {
                assert!(since.elapsed() < Duration::from_secs(10), "picture {} never came", self.sent);
                std::thread::sleep(Duration::from_millis(1));
            }
        }
    }

    /// A unit that comes broken.
    pub fn lose(&mut self, unit: &Unit) {
        let mut broken = unit.clone();
        broken.data[5..].fill(0xa5);
        let sink = self.sink();
        broken.chunks(self.sent * 1_000_000 / 60).iter().for_each(|chunk| sink(chunk));
    }

    pub fn has_sink(&self) -> bool {
        self.video.lock().unwrap().is_some()
    }

    pub fn pictures(&self) -> u64 {
        let watch = self.page().watch.as_ref().expect("the window is open");
        watch.decoder.stats().decoded
    }

    /// Lets the threads and the window go on until something holds.
    #[track_caller]
    pub fn until(&mut self, what: &str, holds: impl Fn(&Self) -> bool) {
        let since = Instant::now();
        while !holds(self) {
            assert!(since.elapsed() < Duration::from_secs(10), "never: {what}");
            std::thread::sleep(Duration::from_millis(2));
            self.live.frame(1.0 / 60.0);
        }
        self.live.settle();
    }

    /// Shows the first pictures of a stream, as a share that goes well does.
    pub fn show(&mut self, units: &[Unit]) {
        self.send(units);
        self.until("the first picture is known", |phone| phone.page().share.pictured);
        self.live.settle();
    }

    pub fn push(&mut self, event: PushEvent) {
        self.live.push(WindowKind::Mirror, &event);
    }

    /// The system says whether anything of the window can be seen.
    pub fn seen(&mut self, seen: bool) {
        self.live.rt.update(|ui, tx| session::window_seen(ui, seen, tx));
        self.live.settle();
    }

    /// Changes the window's own state.
    pub fn set(&mut self, change: impl FnOnce(&mut Mirror)) {
        self.live.rt.update(|ui, tx| {
            change(ui.page_mut::<Mirror>());
            session::sync(ui, tx);
            tx.animated();
        });
        self.live.settle();
    }

    /// The pointer comes over the window, away from the phone.
    pub fn near(&mut self) {
        self.live.pointer_move(4.0, 4.0);
        self.live.settle();
    }

    pub fn key(&mut self, key: Key, mods: Mods) {
        self.live.key(KeyEvent { key, mods });
        self.live.settle();
    }

    /// Draws the window as it is, video and all. `None` on a computer with nothing to draw with.
    pub fn draw(&mut self) -> Option<Drawn> {
        if self.screen.is_none() {
            let gpu = Gpu::test_headless()?;
            let renderer = Renderer::new(&gpu.device, OFFSCREEN_FORMAT);
            self.screen = Some((gpu, renderer));
        }
        let (gpu, renderer) = self.screen.as_mut()?;
        let (width, height) = self.live.viewport;
        let (width, height) = ((width * 2.0) as u32, (height * 2.0) as u32);
        let target = Offscreen::new(&gpu.device, width, height);
        // Letters may still be on their way to the first one.
        for _ in 0..2 {
            renderer.render_runtime_to_offscreen(&gpu.device, &gpu.queue, &target, &mut self.live.rt);
        }
        Some(Drawn { width, height, rgba: target.read(&gpu.device) })
    }

    /// Writes the window's picture when `CALMOS_SHOTS` names a folder for it, over a grey desktop.
    pub fn shot(&mut self, name: &str) {
        let Some(folder) = std::env::var_os("CALMOS_SHOTS") else { return };
        let Some(drawn) = self.draw() else { return };
        let mut rgba = drawn.rgba;
        for pixel in rgba.as_chunks_mut::<4>().0 {
            let left = 255 - u32::from(pixel[3]);
            for channel in &mut pixel[..3] {
                *channel = (u32::from(*channel) + 128 * left / 255).min(255) as u8;
            }
            pixel[3] = 255;
        }
        std::fs::create_dir_all(&folder).unwrap();
        std::fs::write(
            PathBuf::from(folder).join(format!("{name}.png")),
            Pixels::from_rgba(drawn.width, drawn.height, rgba).to_png().unwrap(),
        )
        .unwrap();
    }
}

/// The window's pixels, two to a point.
pub struct Drawn {
    width: u32,
    height: u32,
    rgba: Vec<u8>,
}

impl Drawn {
    pub fn at(&self, x: f64, y: f64) -> [u8; 3] {
        let (x, y) = ((x * 2.0) as u32, (y * 2.0) as u32);
        assert!(x < self.width && y < self.height);
        let at = ((y * self.width + x) * 4) as usize;
        [self.rgba[at], self.rgba[at + 1], self.rgba[at + 2]]
    }
}

/// No sound, so no test ever opens this computer's own.
pub fn quiet_prefs() -> MirrorPrefs {
    MirrorPrefs { sound: false, ..DEFAULT_PREFS }
}

// ---- the stream

#[derive(Clone)]
pub struct Unit {
    flags: u8,
    data: Vec<u8>,
}

impl Unit {
    /// Flags, 7 bytes of stream time, then data: 60,000 bytes at most, and a short one ends the unit.
    fn chunks(&self, pts_us: u64) -> Vec<Vec<u8>> {
        const ROOM: usize = 60_000 - 8;
        let mut parts: Vec<&[u8]> = self.data.chunks(ROOM).collect();
        if self.data.len().is_multiple_of(ROOM) {
            parts.push(&[]);
        }
        let chunk = |(at, part): (usize, &&[u8])| {
            let flags = self.flags | if at > 0 { 0x80 } else { 0 };
            [&[flags][..], &pts_us.to_be_bytes()[1..], part].concat()
        };
        parts.iter().enumerate().map(chunk).collect()
    }
}

/// `filter` is what ffmpeg draws, at 60 frames a second. `None` without ffmpeg.
pub fn stream(filter: &str, frames: u32) -> Option<Vec<Unit>> {
    static NEXT: AtomicU32 = AtomicU32::new(0);
    let folder = std::env::temp_dir().join(format!("calm-mirror-{}-{}", std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed)));
    std::fs::create_dir_all(&folder).unwrap();
    let file = folder.join("video.h264");
    let made = Command::new("ffmpeg")
        .args(["-v", "error", "-y", "-f", "lavfi", "-i", filter, "-frames:v", &frames.to_string()])
        .args("-pix_fmt yuv420p -c:v libx264 -profile:v high -preset veryfast -b:v 8M -g 30 -bf 0".split(' '))
        .args(["-x264-params", "aud=1:slices=1:scenecut=0:repeat-headers=1", "-f", "h264"])
        .arg(&file)
        .status();
    let stream = std::fs::read(&file);
    std::fs::remove_dir_all(&folder).unwrap();
    let Ok(status) = made else {
        eprintln!("skipped: no ffmpeg");
        return None;
    };
    assert!(status.success());
    Some(split(&stream.unwrap()))
}

/// Access units, each starting with a delimiter, flagged as the phone flags them.
fn split(stream: &[u8]) -> Vec<Unit> {
    let starts: Vec<usize> = stream.windows(3).enumerate().filter(|(_, bytes)| *bytes == [0, 0, 1]).map(|(at, _)| at + 3).collect();
    let mut units: Vec<Unit> = Vec::new();
    for (i, &start) in starts.iter().enumerate() {
        let end = starts.get(i + 1).map_or(stream.len(), |next| next - 3);
        let mut nal = &stream[start..end];
        while let [rest @ .., 0] = nal {
            nal = rest;
        }
        let kind = nal[0] & 0x1f;
        if kind == 9 {
            units.push(Unit { flags: 0, data: Vec::new() });
            continue;
        }
        let unit = units.last_mut().unwrap();
        unit.flags |= match kind {
            5 => 1,
            7 => 2,
            _ => 0,
        };
        unit.data.extend_from_slice(&[0, 0, 0, 1]);
        unit.data.extend_from_slice(nal);
    }
    units
}
