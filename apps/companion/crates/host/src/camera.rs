//! The phone's camera, microphone and headset here, the mirror's recordings and updates: what those
//! parts need of the engine.

use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use calm_devices::camera::CameraHost;
use calm_devices::computer::{MacRecordAccess, SoundHost};
use calm_devices::phone::Phone;
use calm_devices::recording::{RecordingHost, SaveDir};
use calm_devices::updates::UpdateHost;
use calm_devices::vcam::feed::FrameSource;
use calm_logic_host::notices::Notice;
use calm_logic_host::updates::ready_notice;
use calm_logic_host::usage::UsageSource;
use calm_types::bridge::{Outcome, TransferState, UsageFeature};
use calm_types::protocol::FileOffer;
use calm_types::{PushEvent, WindowKind};

use crate::adapters::{Around, Boxed};
use crate::engine::{Engine, Here, lock};
use crate::notices::Click;
use crate::shell::{Clip, Question};

/// The person gets this long to type an administrator's password.
const ADMIN_WAIT: Duration = Duration::from_secs(5 * 60);

impl Engine {
    /// A notice from a part of the app, by title and body.
    pub fn say(self: &Here, title: &str, body: &str) {
        self.notice(Notice::new(title, body));
    }
}

impl CameraHost for Around {
    fn peer(&self) -> Option<Phone> {
        self.0.focused_peer().map(|(_, peer)| self.0.device_phone(&peer))
    }

    fn show_window(&self) {
        self.0.show_camera();
    }

    fn receive(&self, peer: &Phone, offer: FileOffer) -> Boxed<Option<PathBuf>> {
        let peer = lock(&self.0.phones).session(peer.connection());
        let engine = self.0.clone();
        Box::pin(async move { engine.parts().transfers.receive(&peer?, &offer, None).await })
    }

    fn copy_image(&self, file: &Path) -> Boxed<bool> {
        let (engine, file) = (self.0.clone(), file.to_owned());
        Box::pin(async move { engine.copy_picture(file).await })
    }

    fn copy_file(&self, file: &Path) -> Boxed<bool> {
        self.0.shell.set_clip(Clip::Files(vec![file.to_owned()]))
    }

    fn save_folder(&self) -> String {
        self.0.parts().save_folder.now().label
    }

    fn notice(&self, title: &str, body: &str, file: &Path) {
        self.0.saved_notice(title, body, file.to_owned());
    }

    fn used(&self, feature: UsageFeature, source: UsageSource) {
        self.0.used(feature, source);
    }

    fn push(&self, event: PushEvent) {
        self.0.push(WindowKind::Camera, event);
    }

    fn video(&self, bytes: &[u8]) {
        let sink = lock(&self.0.sinks).get(&WindowKind::Camera).and_then(|sinks| sinks.video.clone());
        if let Some(sink) = sink {
            sink(bytes);
        }
    }

    fn frames(&self) -> Arc<dyn FrameSource> {
        self.0.shell.camera_frames()
    }
}

/// The engine as the phone's microphone or its headset sees it, with what Settings hears when that one changes.
pub(crate) struct Sound(pub Here, pub PushEvent);

impl SoundHost for Sound {
    fn changed(&self) {
        self.0.changed();
        self.0.push(WindowKind::Main, self.1.clone());
    }

    fn notice(&self, title: &str, body: &str) {
        self.0.say(title, body);
    }

    fn as_admin(&self, args: Vec<String>) -> Boxed<Outcome> {
        let engine = self.0.clone();
        Box::pin(async move {
            let args: Vec<&str> = args.iter().map(String::as_str).collect();
            calm_system::unlock::as_admin(&*engine.machine, engine.about.os, &args, ADMIN_WAIT).await
        })
    }

    fn record_access(&self) -> MacRecordAccess {
        self.0.shell.record_access()
    }

    fn ask_record_access(&self) -> Boxed<bool> {
        self.0.shell.ask_record_access()
    }

    fn open_url(&self, url: &str) {
        self.0.shell.open_url(url);
    }
}

impl RecordingHost for Around {
    fn save_folder(&self) -> SaveDir {
        let to = self.0.parts().save_folder.make();
        SaveDir { dir: to.path.into(), label: to.label }
    }

    fn notice(&self, title: &str, body: &str, file: &Path) {
        self.0.saved_notice(title, body, file.to_owned());
    }

    fn show_in_folder(&self, file: &Path) {
        self.0.shell.reveal(file.to_owned());
    }
}

impl UpdateHost for Around {
    fn ready(&self, version: &str, by_itself: bool) {
        let first = {
            let mut ready = lock(&self.0.update_ready);
            std::mem::replace(&mut *ready, true)
        };
        self.0.changed();
        if !first {
            let (title, body) = ready_notice(version, by_itself);
            self.0.news(Notice::new(title, body), Some(Click::RestartForUpdate));
        }
    }

    /// Never in the middle of a transfer, a file job, the phone screen, a call or the camera.
    fn busy(&self) -> bool {
        let parts = self.0.parts();
        let seen = |window| self.0.window(window).visible;
        parts.transfers.list().iter().any(|transfer| transfer.state == TransferState::Running)
            || parts.work.running()
            || [WindowKind::Mirror, WindowKind::Call, WindowKind::Camera].into_iter().any(seen)
    }

    fn changed(&self) {
        self.0.changed();
    }

    fn notice(&self, title: &str, body: &str, restarts: bool) {
        let notice = Notice::new(title, body);
        if restarts { self.0.notice_with(notice, Click::RestartForUpdate) } else { self.0.notice(notice) }
    }

    fn idle_seconds(&self) -> u64 {
        self.0.shell.idle_seconds()
    }

    fn locked(&self) -> bool {
        self.0.shell.screen_locked()
    }

    fn offer_move(&self, message: &str, detail: &str) -> Boxed<bool> {
        self.0.shell.confirm(Question { message: message.into(), detail: detail.into(), yes: "Move to Applications", no: "Not now" })
    }

    fn quit(&self) {
        self.0.quit_now.notify_one();
    }
}
