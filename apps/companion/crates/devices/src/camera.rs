//! Photos and scans taken on the phone from here, and the phone as a live camera.

#[cfg(test)]
mod tests;

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_logic_host::usage::UsageSource;
use calm_types::action::Answer;
use calm_types::bridge::{PushEvent, Refused, ShotSaved, Toggled, UsageFeature, VirtualCameraStatus};
use calm_types::protocol::{CameraShot, CameraStarted, CameraState, Facing, FileOffer, ShotMode};
use calm_types::requests::{CameraCapture, CameraStart};
use serde_json::Value;

use crate::lock;
use crate::phone::{Boxed, Phone, StreamTo, ask, same_phone, text_of};
use crate::vcam::VirtualCamera;
use crate::vcam::feed::{FrameSource, LoopbackFeed, frame_size};

/// The phone waits up to 5 minutes for the person; this leaves room for the file to arrive.
const SHOT_TIMEOUT: Duration = Duration::from_secs(6 * 60);
/// The phone asks first, so starting can take a while.
const START_TIMEOUT: Duration = Duration::from_secs(90);
/// Live video is acked this often, so the phone sees within a frame or two that this side fell behind.
const LIVE_ACK_EVERY: usize = 32 * 1024;

/// What the camera needs from the rest of the host.
pub trait CameraHost: Send + Sync {
    /// The phone in use, when it is connected.
    fn peer(&self) -> Option<Phone>;
    /// Opens the Phone camera window, or brings it to the front.
    fn show_window(&self);
    /// Takes an offered file into the save folder.
    fn receive(&self, peer: &Phone, offer: FileOffer) -> Boxed<Option<PathBuf>>;
    /// Puts the picture itself on the clipboard. `false` when it can't be read.
    fn copy_image(&self, file: &Path) -> Boxed<bool>;
    /// Puts the file on the clipboard, to paste into a folder.
    fn copy_file(&self, file: &Path) -> Boxed<bool>;
    /// The save folder as a person knows it.
    fn save_folder(&self) -> String;
    /// A notice whose Show button shows `file` in its folder.
    fn notice(&self, title: &str, body: &str, file: &Path);
    fn used(&self, feature: UsageFeature, source: UsageSource);
    /// To the Phone camera window.
    fn push(&self, event: PushEvent);
    /// Encoded video for that window's decoder.
    fn video(&self, bytes: &[u8]);
    /// What that decoder makes of it.
    fn frames(&self) -> Arc<dyn FrameSource>;
}

struct Live {
    id: u64,
    peer: Phone,
    stream: u32,
    size: (u32, u32),
    rotation: i32,
}

#[derive(Default)]
struct State {
    window: bool,
    live: Option<Live>,
    /// With its number, so a feed that failed is told from the one after it.
    feed: Option<(u64, LoopbackFeed)>,
    /// The person turned on the camera for meeting apps in this window.
    virtual_on: bool,
    /// The phone the last camera.start went to, so a stop reaches it even if another phone is in front now.
    asked: Option<Phone>,
    /// The phone a camera.start waits on, while it asks there.
    starting: Option<Phone>,
}

struct Inner {
    host: Arc<dyn CameraHost>,
    camera: VirtualCamera,
    state: Mutex<State>,
    ids: AtomicU64,
}

#[derive(Clone)]
pub struct PhoneCamera(Arc<Inner>);

/// What a photo or scan is saved as: the phone's name, but always ending in the type the computer
/// asked for, so a capture can only ever land in the save folder as a JPEG or a PDF. `None` for any
/// other type.
pub fn capture_file(mode: ShotMode, name: &str, mime: &str) -> Option<String> {
    let ext = match (mime, mode) {
        ("image/jpeg", _) => "jpg",
        ("application/pdf", ShotMode::Document) => "pdf",
        _ => return None,
    };
    let name = Path::new(name).file_stem().unwrap_or_default().to_string_lossy();
    let plain = |c: char| if c.is_alphanumeric() || " ._-".contains(c) { c } else { '_' };
    let stem: String = name.chars().map(plain).collect::<String>().trim_start_matches([' ', '.']).chars().take(80).collect();
    let stem = match (stem.trim(), mode) {
        ("", ShotMode::Document) => "Scan",
        ("", ShotMode::Photo) => "Photo",
        (stem, _) => stem,
    };
    Some(format!("{stem}.{ext}"))
}

fn failed(msg: &str) -> Refused {
    Refused { code: "failed".to_owned(), msg: msg.to_owned() }
}

impl PhoneCamera {
    pub fn new(host: Arc<dyn CameraHost>, camera: VirtualCamera) -> Self {
        Self(Arc::new(Inner { host, camera, state: Mutex::default(), ids: AtomicU64::new(0) }))
    }

    /// Whether `peer` is starting or streaming the live camera, which a route change would end.
    pub fn busy_with(&self, peer: &Phone) -> bool {
        let state = lock(&self.0.state);
        state.live.as_ref().is_some_and(|live| same_phone(&live.peer, peer)) || state.starting.as_ref().is_some_and(|p| same_phone(p, peer))
    }

    pub fn open(&self) {
        lock(&self.0.state).window = true;
        self.0.host.show_window();
    }

    /// The Phone camera window closed.
    pub fn closed(&self) {
        {
            let mut state = lock(&self.0.state);
            state.window = false;
            state.virtual_on = false;
        }
        self.end();
    }

    pub async fn shot(&self, mode: ShotMode, source: UsageSource) -> Answer<ShotSaved> {
        let host = &self.0.host;
        let peer = host.peer().ok_or_else(|| failed("Phone is not connected"))?;
        host.used(if mode == ShotMode::Document { UsageFeature::CameraScan } else { UsageFeature::CameraPhoto }, source);
        let CameraShot { stream, name, size, mime, pages, .. } = ask(&peer, CameraCapture { mode }, SHOT_TIMEOUT).await?;
        let Some(name) = capture_file(mode, &name, &mime) else {
            // Taken so the bytes already here are dropped, then stopped.
            peer.accept_stream(stream, StreamTo { data: Box::new(|_| {}), end: Box::new(|_| {}) }, None);
            peer.cancel_incoming(stream);
            return Err(failed("The phone sent something other than a photo or scan"));
        };
        let photo = mime == "image/jpeg";
        let path = host.receive(&peer, FileOffer { stream, name, size, mime, clip: None }).await;
        let path = path.ok_or_else(|| failed("It did not arrive from the phone"))?;
        let copied = if photo { host.copy_image(&path).await } else { host.copy_file(&path).await };
        let what = match (mode, pages) {
            (ShotMode::Document, Some(pages @ 2..)) => format!("{pages}-page scan"),
            (ShotMode::Document, _) => "Scan".to_owned(),
            (ShotMode::Photo, _) => "Photo".to_owned(),
        };
        let folder = host.save_folder();
        let (done, body) = match (copied, photo) {
            (true, true) => ("copied", format!("Paste it anywhere. It is in {folder} too.")),
            (true, false) => ("saved", format!("In {folder}, and copied to paste into a folder.")),
            (false, _) => ("saved", format!("In {folder}")),
        };
        host.notice(&format!("{what} {done}"), &body, &path);
        Ok(ShotSaved {
            name: path.file_name().unwrap_or_default().to_string_lossy().into_owned(),
            path: path.display().to_string(),
            copied: copied.then(|| if photo { "image" } else { "file" }.to_owned()),
        })
    }

    /// `camera.start` from the camera window; frames go back to that window.
    pub async fn start(&self, facing: Option<Facing>, max_size: Option<u32>, source: UsageSource) -> Answer<CameraStarted> {
        let host = &self.0.host;
        let peer = host.peer().ok_or_else(|| failed("Phone is not connected"))?;
        host.used(UsageFeature::CameraLive, source);
        if lock(&self.0.state).live.is_some() {
            self.end();
        }
        {
            let mut state = lock(&self.0.state);
            state.asked = Some(peer.clone());
            state.starting = Some(peer.clone());
        }
        let facing = if facing == Some(Facing::Front) { Facing::Front } else { Facing::Back };
        let started = ask(&peer, CameraStart { facing: Some(facing), max_size }, START_TIMEOUT).await;
        let mut state = lock(&self.0.state);
        state.starting.take_if(|starting| same_phone(starting, &peer));
        let started = started?;
        if !state.window {
            drop(state);
            // The window closed while the phone asked.
            peer.cancel_incoming(started.stream);
            peer.send("camera.stop");
            return Err(failed("The camera window is closed"));
        }
        let id = self.0.ids.fetch_add(1, Ordering::Relaxed);
        let size = frame_size(started.width, started.height);
        state.live = Some(Live { id, peer: peer.clone(), stream: started.stream, size, rotation: i32::from(started.state.rotation) });
        let virtual_on = state.virtual_on;
        drop(state);
        let (camera, ended) = (self.clone(), self.clone());
        let to = StreamTo {
            data: Box::new(move |chunk| {
                if camera.is_live(id) {
                    camera.0.host.video(chunk);
                }
            }),
            end: Box::new(move |_| {
                if ended.is_live(id) {
                    drop(ended.take_live());
                    ended.0.host.push(PushEvent::VideoStop);
                }
            }),
        };
        peer.accept_stream(started.stream, to, Some(LIVE_ACK_EVERY));
        if virtual_on {
            self.start_feed();
        }
        Ok(started)
    }

    fn is_live(&self, id: u64) -> bool {
        lock(&self.0.state).live.as_ref().is_some_and(|live| live.id == id)
    }

    fn take_live(&self) -> (Option<Live>, Option<(u64, LoopbackFeed)>) {
        let mut state = lock(&self.0.state);
        (state.live.take(), state.feed.take())
    }

    /// `camera.state` and `camera.stop` from the phone; only the phone whose camera this window
    /// shows counts.
    pub fn on_message(&self, peer: &Phone, message: &Value) {
        let mut state = lock(&self.0.state);
        if !state.live.as_ref().map(|live| &live.peer).or(state.asked.as_ref()).is_some_and(|ours| same_phone(ours, peer)) {
            return;
        }
        match text_of(message, "t") {
            Some("camera.state") => {
                let Ok(said) = serde_json::from_value::<CameraState>(message.clone()) else { return };
                let rotation = i32::from(said.rotation);
                if let Some(live) = &mut state.live {
                    live.rotation = rotation;
                }
                if let Some((_, feed)) = &state.feed {
                    feed.set_rotation(rotation);
                }
                drop(state);
                self.0.host.push(PushEvent::CameraState(said));
            }
            Some("camera.stop") => {
                drop(state);
                let (live, feed) = self.take_live();
                drop(feed);
                if let Some(live) = live {
                    live.peer.cancel_incoming(live.stream);
                }
                self.0.host.push(PushEvent::VideoStop);
            }
            _ => {}
        }
    }

    pub async fn status(&self) -> VirtualCameraStatus {
        self.0.camera.status().await
    }

    /// The camera for meeting apps, on or off.
    pub async fn set_virtual(&self, on: bool) -> Toggled {
        if !on {
            let feed = {
                let mut state = lock(&self.0.state);
                state.virtual_on = false;
                state.feed.take()
            };
            drop(feed);
            return Toggled { on: false, pending: None, error: None };
        }
        let status = self.status().await;
        if !status.ready {
            let error = status.reason.unwrap_or_else(|| "Set up the loopback camera first.".to_owned());
            return Toggled { on: false, pending: None, error: Some(error) };
        }
        let start = {
            let mut state = lock(&self.0.state);
            state.virtual_on = true;
            state.live.is_some() && state.feed.is_none()
        };
        if start {
            self.start_feed();
        }
        Toggled { on: true, pending: None, error: None }
    }

    fn start_feed(&self) {
        let Some(target) = self.0.camera.target() else { return };
        let Some((size, rotation)) = lock(&self.0.state).live.as_ref().map(|live| (live.size, live.rotation)) else { return };
        let id = self.0.ids.fetch_add(1, Ordering::Relaxed);
        let camera = self.clone();
        let feed = LoopbackFeed::start(&*self.0.host.frames(), self.0.camera.ffmpeg.clone(), target, size, rotation, move |why| {
            camera.feed_failed(id, why);
        });
        let old = lock(&self.0.state).feed.replace((id, feed));
        drop(old);
    }

    fn feed_failed(&self, id: u64, why: String) {
        let feed = {
            let mut state = lock(&self.0.state);
            let Some(feed) = state.feed.take_if(|(ours, _)| *ours == id) else { return };
            state.virtual_on = false;
            feed
        };
        drop(feed);
        self.0.host.push(PushEvent::VirtualCamera { on: false, error: Some(why) });
    }

    /// Stops the live camera, and tells the phone to stop asking or streaming.
    fn end(&self) {
        let (live, feed) = self.take_live();
        drop(feed);
        let asked = lock(&self.0.state).asked.take();
        if let Some(live) = &live {
            live.peer.cancel_incoming(live.stream);
        }
        if let Some(phone) = live.map(|live| live.peer).or(asked).or_else(|| self.0.host.peer()) {
            phone.send("camera.stop");
        }
    }
}
