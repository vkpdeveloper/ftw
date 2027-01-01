//! Full-size photos and phone files fetched to show, drag, copy or open, kept in a temp folder for
//! this run. Each sits in its own folder so it keeps its exact name when dragged out.

use std::collections::{HashMap, HashSet};
use std::fs::Metadata;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::Peer;
use calm_types::bridge::{ItemText, PhoneItem};
use calm_types::protocol::PhoneEntry;
use futures_util::future::join_all;
use serde_json::json;
use tokio::sync::watch;
use tokio::time::sleep;

use crate::lock;
use crate::names::free_path;
use crate::phonefiles::{Lanes, fetch_folder};
use crate::receive::{ask_file, receive_to};
use crate::stop::{Stop, stopped};
use crate::work::WorkRun;

/// A folder's date does not change with what is deep inside it, so its copy only counts for a while.
const FOLDER_FRESH: Duration = Duration::from_secs(5 * 60);
/// Each run's folder, with its process id at the end. The Electron app names its own the same.
const FOLDER: &str = "calmos-items-";
/// What each photo adds to the progress of several items.
const PHOTO_SHARE: u64 = 1 << 20;

/// What tells one photo or file from another; a file that changed is another one.
pub fn item_key(item: &PhoneItem) -> String {
    match item {
        PhoneItem::Photo { id, .. } => format!("photo:{id}"),
        PhoneItem::Video { id, .. } => format!("video:{id}"),
        PhoneItem::File(PhoneEntry { path, modified, size, .. }) => format!("file:{path}:{modified}:{size}"),
    }
}

pub fn item_name(item: &PhoneItem) -> &str {
    match item {
        PhoneItem::Photo { name, .. } | PhoneItem::Video { name, .. } => name,
        PhoneItem::File(entry) => &entry.name,
    }
}

/// Hears the bytes so far and the size.
type Watcher = Box<dyn FnMut(u64, u64) + Send>;

#[derive(Default)]
pub struct FetchOptions {
    /// Hears its bytes, from where it already is when the fetch started earlier.
    pub progress: Option<Watcher>,
    /// Stops this ask: it answers `None` at once, and the fetch itself ends when nobody else waits for it.
    pub stop: Option<Stop>,
    /// Before anyone asked (the hover prefetch): it doesn't count as waiting.
    pub ahead: bool,
    /// The id of the phone it comes from.
    pub phone: String,
    /// Where the files inside a folder wait their turn.
    pub lanes: Lanes,
}

/// Shared: a clone is the same cache.
#[derive(Clone)]
pub struct ItemCache(Arc<Inner>);

struct Inner {
    dir: PathBuf,
    count: AtomicU64,
    state: Mutex<State>,
}

#[derive(Default)]
struct State {
    files: HashMap<String, PathBuf>,
    origins: HashMap<PathBuf, (PhoneItem, String)>,
    inflight: HashMap<String, Arc<Fetching>>,
    /// Opened, copied, shown or dragged: another app may have the file open until the quit.
    kept: HashSet<String>,
}

/// One item on its way.
struct Fetching {
    stop: Stop,
    how_far: Mutex<HowFar>,
    /// `None` until it ended, then its file if it came.
    file: watch::Sender<Option<Option<PathBuf>>>,
}

#[derive(Default)]
struct HowFar {
    watchers: Vec<(u64, Watcher)>,
    next: u64,
    /// Asks that wait for it and were not stopped.
    waiting: usize,
    done: u64,
    size: u64,
}

impl Fetching {
    fn heard(&self, done: u64) {
        let mut far = lock(&self.how_far);
        far.done = done;
        let size = far.size;
        for (_, watcher) in &mut far.watchers {
            watcher(done, size);
        }
    }

    fn sized(&self, size: u64) {
        lock(&self.how_far).size = size;
    }
}

impl Default for ItemCache {
    fn default() -> Self {
        Self::new()
    }
}

impl ItemCache {
    pub fn new() -> Self {
        Self::in_dir(std::env::temp_dir().join(format!("{FOLDER}{}", std::process::id())))
    }

    pub fn in_dir(dir: PathBuf) -> Self {
        Self(Arc::new(Inner { dir, count: AtomicU64::new(0), state: Mutex::default() }))
    }

    pub fn get(&self, item: &PhoneItem) -> Option<PathBuf> {
        lock(&self.0.state).files.get(&item_key(item)).cloned()
    }

    /// Someone uses the item, here already or not: [`Self::forget`] leaves it from now on.
    pub fn keep(&self, item: &PhoneItem) {
        lock(&self.0.state).kept.insert(item_key(item));
    }

    /// Deletes files of this cache that were fetched ahead and never used. They are gone for the next ask at once.
    pub fn forget(&self, files: Vec<PathBuf>) {
        let mut unused = Vec::new();
        {
            let mut state = lock(&self.0.state);
            for file in files {
                let Some(key) = state.origins.get(&file).map(|(item, _)| item_key(item)) else { continue };
                if !state.kept.contains(&key) {
                    state.files.remove(&key);
                    state.origins.remove(&file);
                    unused.push(file);
                }
            }
        }
        tokio::task::spawn_blocking(move || {
            for file in unused {
                let _ = std::fs::remove_file(&file);
                let _ = file.parent().map(std::fs::remove_dir);
            }
        });
    }

    /// The item of `phone` that a file of this cache was fetched for, so a phone file dragged out
    /// and dropped back is known as one.
    pub fn item_at(&self, path: &Path, phone: &str) -> Option<PhoneItem> {
        let state = lock(&self.0.state);
        let (item, from) = state.origins.get(path)?;
        (from == phone).then(|| item.clone())
    }

    /// The item's file, fetched once for everyone who asks while it is on its way. The fetch starts
    /// with the call, and goes on when the future is dropped.
    pub fn fetch(&self, peer: &Peer, item: &PhoneItem, options: FetchOptions) -> impl Future<Output = Option<PathBuf>> + Send + use<> {
        let FetchOptions { progress, stop, ahead, phone, lanes } = options;
        let key = item_key(item);
        let (cached, fetching) = {
            let mut state = lock(&self.0.state);
            match state.files.get(&key) {
                Some(file) => (Some(file.clone()), None),
                None if stop.as_ref().is_some_and(Stop::is_stopped) => (None, None),
                None => {
                    let running = state.inflight.get(&key).cloned();
                    (None, Some(running.unwrap_or_else(|| self.begin(&mut state, peer, key, item.clone(), phone, lanes))))
                }
            }
        };
        let watcher = fetching.as_ref().map(|fetching| {
            let mut far = lock(&fetching.how_far);
            if !ahead {
                far.waiting += 1;
            }
            let id = far.next;
            far.next += 1;
            if let Some(mut progress) = progress {
                if far.size > 0 {
                    progress(far.done, far.size);
                }
                far.watchers.push((id, progress));
            }
            id
        });
        async move {
            let (Some(fetching), Some(watcher)) = (fetching, watcher) else { return cached };
            let mut news = fetching.file.subscribe();
            tokio::select! {
                // Stop wins over a file that came just now.
                biased;
                () = stopped(stop.as_ref()) => {
                    let last = {
                        let mut far = lock(&fetching.how_far);
                        far.watchers.retain(|(id, _)| *id != watcher);
                        if !ahead {
                            far.waiting -= 1;
                        }
                        far.waiting == 0
                    };
                    if last {
                        fetching.stop.stop();
                    }
                    None
                }
                file = news.wait_for(Option::is_some) => file.ok().and_then(|file| file.clone().flatten()),
            }
        }
    }

    /// Ends a fetch that only the hover prefetch asked for.
    pub fn stop_ahead(&self, item: &PhoneItem) {
        let fetching = lock(&self.0.state).inflight.get(&item_key(item)).cloned();
        if let Some(fetching) = fetching
            && lock(&fetching.how_far).waiting == 0
        {
            fetching.stop.stop();
        }
    }

    fn begin(&self, state: &mut State, peer: &Peer, key: String, item: PhoneItem, phone: String, lanes: Lanes) -> Arc<Fetching> {
        let fetching = Arc::new(Fetching { stop: Stop::new(), how_far: Mutex::default(), file: watch::Sender::new(None) });
        state.inflight.insert(key.clone(), fetching.clone());
        let (cache, peer, running) = (self.clone(), peer.clone(), fetching.clone());
        tokio::spawn(async move {
            let file = tokio::select! {
                file = cache.bring(&peer, &item, &running, &lanes) => file,
                // One that waits for the phone's answer has nothing to clean up; one that receives ends by itself.
                () = async { running.stop.stopped().await; lock(&cache.0.state).forget(&key, &running); std::future::pending().await } => None,
            };
            {
                let mut state = lock(&cache.0.state);
                state.forget(&key, &running);
                if let Some(file) = &file {
                    state.files.insert(key.clone(), file.clone());
                    state.origins.insert(file.clone(), (item.clone(), phone));
                }
            }
            running.file.send_replace(Some(file.clone()));
            if let (PhoneItem::File(PhoneEntry { dir: true, .. }), Some(file)) = (&item, file) {
                sleep(FOLDER_FRESH).await;
                let mut state = lock(&cache.0.state);
                if state.files.get(&key) == Some(&file) {
                    state.files.remove(&key);
                }
            }
        });
        fetching
    }

    /// A folder of its own for one item.
    fn holder(&self) -> PathBuf {
        self.0.dir.join((self.0.count.fetch_add(1, Ordering::Relaxed) + 1).to_string())
    }

    async fn bring(&self, peer: &Peer, item: &PhoneItem, fetching: &Arc<Fetching>, lanes: &Lanes) -> Option<PathBuf> {
        let (t, params) = match item {
            PhoneItem::File(entry) if entry.dir => return self.bring_folder(peer, entry, fetching, lanes).await,
            PhoneItem::File(entry) => ("files.get", json!({ "path": entry.path })),
            PhoneItem::Photo { id, .. } | PhoneItem::Video { id, .. } => ("photos.get", json!({ "photoId": id })),
        };
        let offer = ask_file(peer, t, params).await.ok()?;
        let holder = self.holder();
        std::fs::create_dir_all(&holder).ok()?;
        let target = free_path(&holder, if offer.name.is_empty() { item_name(item) } else { &offer.name });
        fetching.sized(offer.size);
        let hears = fetching.clone();
        receive_to(peer, &offer, &target, Some(&fetching.stop), move |bytes| hears.heard(bytes)).await.then_some(target)
    }

    async fn bring_folder(&self, peer: &Peer, entry: &PhoneEntry, fetching: &Arc<Fetching>, lanes: &Lanes) -> Option<PathBuf> {
        let holder = self.holder();
        let target = free_path(&holder, &entry.name);
        let (sizes, hears) = (fetching.clone(), fetching.clone());
        let counted = move |total| sizes.sized(total);
        let came = fetch_folder(peer, &entry.path, &target, lanes, Some(&fetching.stop), counted, move |done| hears.heard(done)).await;
        if !came.ok || fetching.stop.is_stopped() {
            let _ = tokio::fs::remove_dir_all(&holder).await;
            return None;
        }
        Some(target)
    }

    /// Deletes everything fetched, on quit.
    pub fn clear(&self) {
        let _ = std::fs::remove_dir_all(&self.0.dir);
    }
}

impl State {
    /// `fetching` is over; not one that was stopped and asked for again since.
    fn forget(&mut self, key: &str, fetching: &Arc<Fetching>) {
        if self.inflight.get(key).is_some_and(|running| Arc::ptr_eq(running, fetching)) {
            self.inflight.remove(key);
        }
    }
}

/// Every item's file, in the order of `items`, with `run` following along. `fetch` brings one of them, a few at once.
/// `None` when one did not come, which stops the rest, or `run` was stopped.
pub async fn gather<'a, F>(items: &'a [PhoneItem], run: &WorkRun, fetch: impl Fn(&'a PhoneItem, FetchOptions) -> F) -> Option<Vec<PathBuf>>
where
    F: Future<Output = Option<PathBuf>>,
{
    // Phone files say their size; photos only once they start, so there each counts the same.
    let sizes: Option<Vec<u64>> =
        items.iter().map(|item| if let PhoneItem::File(entry) = item { Some(entry.size) } else { None }).collect();
    let sized = sizes.is_some();
    for (i, size) in sizes.unwrap_or_else(|| vec![PHOTO_SHARE; items.len()]).into_iter().enumerate() {
        run.part(i, 0, size);
    }
    let lanes = Lanes::new();
    let (lanes, fetch) = (&lanes, &fetch);
    let each = items.iter().enumerate().map(move |(i, item)| async move {
        let of = run.clone();
        let progress = move |done: u64, size: u64| {
            if sized { of.part(i, done, size) } else { of.part(i, done * PHOTO_SHARE / size.max(1), PHOTO_SHARE) }
        };
        let options = FetchOptions {
            progress: Some(Box::new(progress)),
            stop: Some(run.stop().clone()),
            lanes: lanes.clone(),
            ..FetchOptions::default()
        };
        let ask = async { if run.stop().is_stopped() { None } else { fetch(item, options).await } };
        let file = match item {
            // The files in it take the places. With one each, folders could fill them all and wait forever.
            PhoneItem::File(entry) if entry.dir => ask.await,
            _ => lanes.fetching.run(ask).await,
        };
        match item {
            _ if file.is_none() => run.stop().stop(),
            _ if !sized => run.part(i, PHOTO_SHARE, PHOTO_SHARE),
            // A folder said its size only as it came.
            PhoneItem::File(entry) if !entry.dir => run.part(i, entry.size, entry.size),
            _ => {}
        }
        file
    });
    let files: Option<Vec<PathBuf>> = join_all(each).await.into_iter().collect();
    files.filter(|_| !run.stop().is_stopped())
}

/// Deletes the folders in `temp` of runs that ended without a quit. A folder that is not `mine`, or whose process
/// is still `running`, stays. It may take a while.
pub fn clear_left(temp: &Path, mine: impl Fn(&Metadata) -> bool, running: impl Fn(u32) -> bool) {
    for entry in std::fs::read_dir(temp).into_iter().flatten().flatten() {
        let Some(process) = entry.file_name().to_str().and_then(process_of) else { continue };
        // Of a link this is the link itself, which is no folder.
        if entry.metadata().is_ok_and(|meta| meta.is_dir() && mine(&meta)) && !running(process) {
            let _ = std::fs::remove_dir_all(entry.path());
        }
    }
}

/// Whose folder this is, when it is named exactly as a run names its own.
fn process_of(folder: &str) -> Option<u32> {
    let id = folder.strip_prefix(FOLDER)?;
    id.parse().ok().filter(|process: &u32| process.to_string() == id)
}

/// The viewer shows this much of a text file.
pub const TEXT_LIMIT: u64 = 256 * 1024;

/// The start of a text file that is here.
pub async fn text_start(file: &Path) -> std::io::Result<ItemText> {
    use tokio::io::AsyncReadExt;
    let mut bytes = Vec::new();
    tokio::fs::File::open(file).await?.take(TEXT_LIMIT + 1).read_to_end(&mut bytes).await?;
    let cut = bytes.len() as u64 > TEXT_LIMIT;
    bytes.truncate(TEXT_LIMIT as usize);
    Ok(ItemText { text: String::from_utf8_lossy(&bytes).into_owned(), cut })
}

#[cfg(test)]
mod tests;
