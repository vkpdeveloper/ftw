//! What the bar's rows run on: the same quick actions the tray and the shortcuts use.

use std::path::{Path, PathBuf};
use std::time::Duration;

use calm_logic_bar::run::{BarHost, RunPhone};
use calm_logic_host::usage::UsageSource;
use calm_system::machine::Cmd;
use calm_types::action::Answer;
use calm_types::bridge::{OpenWhere, OsName, PhoneItem, Refused, UsageFeature, View};
use calm_types::protocol::{Feature, Notif, PhoneEntry, Photo, Ringer, ShotMode};
use calm_types::requests::Request;
use calm_types::{PushEvent, WindowKind};

use crate::engine::{Here, now};
use crate::outbox::not_connected;

/// The selected files in Finder, one path a line.
const FINDER_SELECTION: [&str; 6] = [
    "tell application \"Finder\" to set picked to selection as alias list",
    "set out to \"\"",
    "repeat with f in picked",
    "set out to out & POSIX path of f & linefeed",
    "end repeat",
    "return out",
];

pub(crate) struct BarRunner {
    pub engine: Here,
    /// The window that asked, for the counts and the streamed answers.
    pub from: WindowKind,
}

impl BarHost for BarRunner {
    fn phone(&self) -> Option<RunPhone> {
        let phone = self.engine.focused()?;
        Some(RunPhone { id: phone.id.clone(), name: phone.name(), connected: phone.peer().is_some(), screen: phone.has(Feature::Screen) })
    }

    fn notifications(&self) -> Vec<Notif> {
        let notifs = self.engine.focused().map(|phone| phone.live().notifications).unwrap_or_default();
        notifs.iter().map(|notif| (**notif).clone()).collect()
    }

    async fn request<R: Request>(&self, request: R) -> Answer<R::Answer> {
        let failed = |_| Refused { code: "failed".into(), msg: "Something went wrong".into() };
        let params = serde_json::to_value(request).map_err(failed)?;
        let answer = self.engine.request_for(self.from, R::T, params, None).await?;
        serde_json::from_value(answer).map_err(failed)
    }

    async fn direct<R: Request>(&self, request: R) -> Answer<R::Answer> {
        let (_, peer) = self.engine.focused_peer().ok_or_else(not_connected)?;
        self.engine.ask(&peer, request).await
    }

    fn ringing(&self, on: bool) {
        self.engine.edit_bar(|bar| bar.set_ringing(on, now()));
    }

    fn dnd_on(&self) -> bool {
        self.engine.dnd_on()
    }

    async fn toggle_dnd(&self) {
        self.engine.toggle_dnd().await;
    }

    async fn set_ringer(&self, mode: Ringer) {
        self.engine.set_ringer(mode).await;
    }

    async fn camera_shot(&self, mode: ShotMode) -> Result<(), String> {
        self.engine.parts().camera.shot(mode, UsageSource::Bar).await.map(drop).map_err(|refused| refused.msg)
    }

    fn show_mirror(&self) {
        self.engine.open_mirror();
    }

    fn show_main(&self, view: View, then: Option<PushEvent>) {
        self.engine.shell.come_forward();
        self.engine.show_main(Some(view), then);
    }

    async fn send_clipboard(&self) {
        self.engine.send_clipboard(UsageSource::Bar).await;
    }

    async fn finder_selection(&self) -> Vec<PathBuf> {
        if self.engine.about.os != OsName::Darwin {
            return Vec::new();
        }
        let lines = FINDER_SELECTION.iter().flat_map(|line| ["-e", line]);
        let done = self.engine.machine.run(Cmd::new(["/usr/bin/osascript"].into_iter().chain(lines), Duration::from_secs(5))).await;
        if !done.ok() {
            return Vec::new();
        }
        done.stdout.lines().map(str::trim).filter(|line| !line.is_empty()).map(PathBuf::from).collect()
    }

    fn send_paths(&self, paths: Vec<PathBuf>) {
        self.engine.used(UsageFeature::SendFiles, UsageSource::Bar);
        let paths = paths.into_iter().map(PathBuf::into_os_string).collect();
        self.engine.parts().send_to.queue_paths(paths, &self.engine.about.folder);
    }

    fn copy_code(&self) {
        self.engine.copy_last_code(UsageSource::Bar);
    }

    async fn save_photo(&self, photo: Photo) -> bool {
        let engine = &self.engine;
        let item = PhoneItem::Photo { id: photo.id, name: photo.name };
        let Some(file) = engine.fetch_item(&item, Default::default()).await else { return false };
        engine.used(UsageFeature::PhotoGet, UsageSource::Bar);
        let parts = engine.parts();
        let name = file.file_name().unwrap_or_default().to_string_lossy().into_owned();
        let Ok(saved) = parts.transfers.save_copy(&file, &name, None).await else { return false };
        engine.copy_picture(file).await;
        engine.saved_notice("Photo saved and copied", &format!("In {}", parts.save_folder.now().label), saved);
        true
    }

    async fn read_clipboard(&self) -> String {
        self.engine.shell.clip_text().await
    }

    fn send_link(&self, url: &str) {
        self.engine.used(UsageFeature::SendText, UsageSource::Bar);
        let peer = self.engine.focused_peer().map(|(_, peer)| peer);
        self.engine.send_text_to(peer.as_ref(), url);
    }

    fn copy(&self, text: &str) {
        self.engine.write_clipboard(text);
    }

    async fn open_notif(&self, phone_id: &str, key: &str) -> bool {
        if self.engine.phone(phone_id).is_none() {
            return false;
        }
        self.engine.used(UsageFeature::NotifOpenPhone, UsageSource::Bar);
        self.engine.open_notif(phone_id, key, OpenWhere::Phone).await
    }

    fn used(&self, what: UsageFeature) {
        self.engine.used(what, UsageSource::Bar);
    }

    fn dialed(&self, number: &str, name: Option<&str>) {
        if let Some(phone) = self.engine.focused() {
            self.engine.remember_call(&phone.id, number, name);
        }
    }

    async fn download_phone_file(&self, entry: &PhoneEntry) -> Option<PathBuf> {
        let (_, peer) = self.engine.focused_peer()?;
        self.engine.used(UsageFeature::FileGet, UsageSource::Bar);
        calm_files::phonefiles::download_entry(&peer, entry, &self.engine.parts().transfers).await
    }

    async fn open_file(&self, path: &Path, reveal: bool) {
        self.engine.open_or_show(path, reveal).await;
    }
}
