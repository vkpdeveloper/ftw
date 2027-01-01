//! Photos, videos and files of the phone that the pages open, save, copy and drag, fetched once and kept for this run.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::peer::{Peer, RequestOptions};
use calm_files::dropsend::DropSending;
use calm_files::items::{FetchOptions, ItemCache, item_name};
use calm_files::names::mime_of;
use calm_files::openwith::{apps_for, open_with, windows_open_as};
use calm_files::serve::{ItemServer, item_text};
use calm_files::work::{Ended, WorkRun};
use calm_logic::filework::{WorkNotice, work_notice};
use calm_logic::safeopen::safe_to_open;
use calm_types::WindowKind;
use calm_types::bridge::{DropProgress, FileWork, ItemText, OpenWithApp, OsName, PhoneItem, WorkKind};
use calm_types::protocol::FileOffer;
use tokio::sync::OnceCell;
use tokio::time::{Instant, timeout_at};

use crate::adapters::body;
use crate::engine::{Engine, Here, Map, lock};
use crate::pictures::{NotifImages, to_base64};
use crate::shell::{Choose, Clip};

/// The pointer is still down, so a drag waits this long for what is not here yet.
const DRAG_WAIT: Duration = Duration::from_millis(1500);

pub(crate) struct ItemState {
    pub cache: ItemCache,
    /// Plays videos straight off the phone; started with the first one.
    server: OnceCell<Option<ItemServer>>,
    /// Drops on the phone screen that still go out.
    pub drops: Mutex<Vec<Arc<DropSending>>>,
    pub notif_images: Mutex<NotifImages>,
    /// Icons of this computer's apps, as data addresses.
    app_icons: Mutex<Map<Option<String>>>,
}

impl ItemState {
    pub fn new() -> Self {
        Self {
            cache: ItemCache::new(),
            server: OnceCell::new(),
            drops: Mutex::default(),
            notif_images: Mutex::default(),
            app_icons: Mutex::default(),
        }
    }
}

pub(crate) fn names_of(items: &[PhoneItem]) -> Vec<String> {
    items.iter().map(|item| item_name(item).to_owned()).collect()
}

pub(crate) fn base_name(path: &Path) -> String {
    path.file_name().unwrap_or_default().to_string_lossy().into_owned()
}

impl Engine {
    /// The newest drop on the phone screen that is still going.
    pub fn drop_progress(&self) -> Option<DropProgress> {
        lock(&self.items.drops).iter().rev().find_map(|drop| drop.progress())
    }

    /// Why something from the phone did not come, for the pill.
    pub fn why_not(&self) -> &'static str {
        if self.focused_peer().is_some() { "The phone could not send it" } else { "The phone is away" }
    }

    pub async fn fetch_item(&self, item: &PhoneItem, options: FetchOptions) -> Option<PathBuf> {
        if !options.ahead {
            self.items.cache.keep(item);
        }
        if let Some(cached) = self.items.cache.get(item) {
            return Some(cached);
        }
        let (phone, peer) = self.focused_peer()?;
        self.items.cache.fetch(&peer, item, FetchOptions { phone: phone.id.clone(), ..options }).await
    }

    /// Every item on disk, one after the other, with `run` following along. `None` when one did not come or it
    /// was stopped.
    async fn gather(&self, run: &WorkRun, items: &[PhoneItem]) -> Option<Vec<PathBuf>> {
        // Phone files say their size; photos only once they start, so there each counts the same.
        let sizes: Option<Vec<u64>> =
            items.iter().map(|item| if let PhoneItem::File(entry) = item { Some(entry.size) } else { None }).collect();
        for (i, size) in sizes.iter().flatten().enumerate() {
            run.part(i, 0, *size);
        }
        let (sized, count) = (sizes.is_some(), items.len() as f64);
        let mut files = Vec::new();
        for (i, item) in items.iter().enumerate() {
            let of = run.clone();
            let progress = move |done: u64, size: u64| {
                if sized { of.part(i, done, size) } else { of.progress((i as f64 + done as f64 / size.max(1) as f64) / count) }
            };
            let options = FetchOptions { progress: Some(Box::new(progress)), stop: Some(run.stop().clone()), ..FetchOptions::default() };
            let Some(file) = self.fetch_item(item, options).await else {
                run.end(Ended::new(false, self.why_not()));
                return None;
            };
            match item {
                // A folder said its size only as it came.
                PhoneItem::File(entry) if !entry.dir => run.part(i, entry.size, entry.size),
                _ if !sized => run.progress((i as f64 + 1.0) / count),
                _ => {}
            }
            files.push(file);
        }
        (!run.stop().is_stopped()).then_some(files)
    }

    async fn gather_one(&self, kind: WorkKind, item: &PhoneItem) -> Option<(WorkRun, PathBuf)> {
        let one = std::slice::from_ref(item);
        let run = self.parts().work.start(kind, &names_of(one), None);
        let file = self.gather(&run, one).await?.pop()?;
        Some((run, file))
    }

    pub async fn prefetch_item(&self, item: &PhoneItem) -> Option<(PathBuf, u64)> {
        let file = self.fetch_item(item, FetchOptions { ahead: true, ..FetchOptions::default() }).await?;
        let size = tokio::fs::metadata(&file).await.ok()?.len();
        Some((file, size))
    }

    /// The items as files, for a drag that is about to begin. `None` when they come too late for it: a pill then
    /// says how far they are, and when to drag again.
    pub async fn local_items(self: &Here, items: Vec<PhoneItem>) -> Option<Vec<PathBuf>> {
        let until = Instant::now() + DRAG_WAIT;
        let fetching: Vec<_> = items
            .iter()
            .map(|item| {
                self.items.cache.keep(item);
                let (engine, item) = (self.clone(), item.clone());
                tokio::spawn(async move { engine.fetch_item(&item, FetchOptions { ahead: true, ..FetchOptions::default() }).await })
            })
            .collect();
        let mut files = Vec::new();
        for file in fetching {
            files.extend(timeout_at(until, file).await.ok().and_then(Result::ok).flatten());
        }
        if files.len() == items.len() {
            return Some(files);
        }
        let engine = self.clone();
        self.spawn(async move {
            engine.items_ready(&items).await;
        });
        None
    }

    pub async fn items_ready(&self, items: &[PhoneItem]) -> bool {
        let run = self.parts().work.start(WorkKind::Drag, &names_of(items), None);
        let all = self.gather(&run, items).await.is_some();
        if all {
            run.end(Ended { ok: true, ..Ended::default() });
        }
        all
    }

    // ---- saving and copying

    pub async fn save_item(&self, item: &PhoneItem, replace: bool) -> bool {
        let parts = self.parts();
        let label = parts.save_folder.now().label;
        let run = parts.work.start(WorkKind::Save, &names_of(std::slice::from_ref(item)), Some(label.clone()));
        // A video not fetched yet goes straight to the save folder, with its progress on Home.
        if let (PhoneItem::Video { id, .. }, None, Some((_, peer))) = (item, self.items.cache.get(item), self.focused_peer()) {
            let saved = match offered(&peer, "photos.get", serde_json::json!({ "photoId": id })).await {
                Some(offer) => parts.transfers.receive(&peer, &offer, Some(&run)).await,
                None => None,
            };
            let ok = saved.is_some();
            run.end(match saved {
                Some(path) => Ended { ok: true, path: Some(path.to_string_lossy().into_owned()), ..Ended::default() },
                None => Ended::new(false, self.why_not()),
            });
            return ok;
        }
        let Some(file) = self.gather(&run, std::slice::from_ref(item)).await.and_then(|mut files| files.pop()) else { return false };
        match parts.transfers.save_copy(&file, &base_name(&file), replace.then_some(&parts.trash)).await {
            Ok(path) => {
                run.end(Ended { ok: true, path: Some(path.to_string_lossy().into_owned()), ..Ended::default() });
                true
            }
            Err(_) => {
                run.end(Ended::new(false, format!("Could not write to {label}")));
                false
            }
        }
    }

    pub async fn copy_item_image(self: &Here, item: &PhoneItem) -> bool {
        let Some((run, file)) = self.gather_one(WorkKind::Copy, item).await else { return false };
        let ok = self.copy_picture(file).await;
        run.end(Ended::new(ok, "This computer can’t read that picture"));
        ok
    }

    pub async fn copy_items(&self, items: &[PhoneItem]) -> bool {
        if items.is_empty() {
            return false;
        }
        let run = self.parts().work.start(WorkKind::Copy, &names_of(items), None);
        let Some(files) = self.gather(&run, items).await else { return false };
        let ok = self.shell.set_clip(Clip::Files(files)).await;
        run.end(Ended { ok, ..Ended::default() });
        ok
    }

    // ---- opening

    pub async fn open_item(&self, item: &PhoneItem) -> bool {
        let Some((run, file)) = self.gather_one(WorkKind::Open, item).await else { return false };
        let ok = self.shell.open_path(file).await;
        run.end(Ended::new(ok, "No app opened it"));
        ok
    }

    /// The apps on this computer that open it, for Open with.
    pub async fn item_apps(&self, item: &PhoneItem) -> Vec<OpenWithApp> {
        let name = item_name(item);
        let mime = match item {
            PhoneItem::File(entry) => entry.mime.clone().filter(|mime| !mime.is_empty()),
            _ => None,
        };
        let mut apps = Vec::new();
        for app in apps_for(name, mime.as_deref().unwrap_or_else(|| mime_of(name))).await {
            let icon = self.app_icon(&app.id).await;
            apps.push(OpenWithApp { id: app.id, name: app.name, is_default: app.is_default, icon });
        }
        apps
    }

    async fn app_icon(&self, app: &str) -> Option<String> {
        if self.about.os != OsName::Darwin {
            return None;
        }
        if let Some(icon) = lock(&self.items.app_icons).get(app) {
            return icon.clone();
        }
        let icon = self.shell.app_icon(app.into()).await.map(|png| format!("data:image/png;base64,{}", to_base64(&png)));
        lock(&self.items.app_icons).insert(app.into(), icon.clone());
        icon
    }

    /// With the app picked; without one, the system's own way to pick (macOS and Windows).
    pub async fn open_item_with(&self, from: WindowKind, item: &PhoneItem, app: Option<String>) -> bool {
        let mut app = app.filter(|app| !app.is_empty());
        if app.is_none() && self.about.os == OsName::Darwin {
            app = self.shell.choose(from, Choose::App { button: "Open" }).await.map(|path| path.to_string_lossy().into_owned());
            if app.is_none() {
                return true;
            }
        }
        let Some((run, file)) = self.gather_one(WorkKind::Open, item).await else { return false };
        let ok = match app {
            Some(app) => open_with(&file, &app).await,
            None if self.about.os == OsName::Win32 => windows_open_as(&file).await,
            None => false,
        };
        run.end(Ended::new(ok, "That app did not open it"));
        ok
    }

    /// Only kinds that cannot run code open straight away; the rest, and folders, show in their folder.
    pub async fn open_or_show(&self, path: &Path, reveal: bool) {
        if reveal || !safe_to_open(&path.to_string_lossy()) || !self.shell.open_path(path.to_owned()).await {
            self.shell.reveal(path.to_owned());
        }
    }

    // ---- showing

    /// Where the pages play a video from: straight off the phone when it sends parts, else once it is here.
    pub async fn stream_item(self: &Here, item: &PhoneItem) -> Option<String> {
        let phone_id = self.focused()?.id.clone();
        self.items.cache.keep(item);
        let start = async || ItemServer::start(self.items.cache.clone()).await.ok();
        let server = self.items.server.get_or_init(start).await.as_ref()?;
        let (engine, id) = (self.clone(), phone_id.clone());
        server.address(item, &phone_id, Arc::new(move || engine.phone(&id)?.peer())).await
    }

    pub async fn text_of(&self, item: &PhoneItem) -> Option<ItemText> {
        self.items.cache.keep(item);
        if let Some(cached) = self.items.cache.get(item) {
            return calm_files::items::text_start(&cached).await.ok();
        }
        let (phone, peer) = self.focused_peer()?;
        item_text(&self.items.cache, &peer, item, &phone.id).await
    }

    // ---- the pill

    /// File work that ended while nobody looked at CalmOS is told in a notice.
    pub fn work_ended(self: &Here, work: &FileWork) {
        if self.window(WindowKind::Main).focused {
            return;
        }
        let Some(WorkNotice { title, body }) = work_notice(work) else { return };
        match &work.path {
            Some(path) => self.saved_notice(&title, &body, path.into()),
            None => self.say(&title, &body),
        }
    }

    pub fn show_work(&self, id: &str) {
        let work = &self.parts().work;
        if let Some(path) = work.list().into_iter().find(|work| work.id == id).and_then(|work| work.path) {
            self.shell.reveal(path.into());
        }
        work.dismiss(id);
    }
}

/// What the phone answers to a request for one of its files.
pub(crate) async fn offered(peer: &Peer, t: &str, params: serde_json::Value) -> Option<FileOffer> {
    let answer = peer.request(t, params, RequestOptions::timeout(Duration::from_secs(20))).await.ok()?;
    serde_json::from_value(body(answer)).ok()
}
