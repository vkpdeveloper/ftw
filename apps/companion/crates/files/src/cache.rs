//! What CalmOS keeps from the phone between runs, under `phone-cache` in the profile: the last answer
//! to each list request, and small images (photo and chat thumbnails, app icons). Screens open on
//! the last copy and only ask the phone for what is new. Settings shows the size and can clear it.

use std::collections::{BTreeMap, BTreeSet, HashMap, VecDeque};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use std::{fs, io};

use calm_logic::items::thumb_id;
use calm_types::action::CachedAnswer;
use calm_types::bridge::ImageId;
use futures_util::future::join_all;
use serde_json::value::{RawValue, to_raw_value};
use serde_json::{Map, Value};
use sha1::{Digest, Sha1};
use tokio::sync::watch;
use tokio::task::{AbortHandle, spawn_blocking};
use tokio::time::sleep;

use crate::pool::{Lane, NewestFirst};
use crate::saver::FileWriter;
use crate::{lock, now_ms};

/// Phone answers worth keeping between runs: the lists screens open with.
const KEPT_ANSWERS: [&str; 11] = [
    "apps.list",
    "files.roots",
    "files.list",
    "photos.recent",
    "sms.threads",
    "sms.messages",
    "calllog.list",
    "chats.list",
    "chats.get",
    "screentime.days",
    // The bar's contacts, while Search contacts from the bar is on.
    "contacts.list",
];

/// Answers kept per phone; the ones used longest ago go first.
const MAX_ANSWERS: usize = 200;
const SAVE_DELAY: Duration = Duration::from_millis(1500);
/// Pictures asked of the phone at once. Icons have a lane of their own, so a page of photos never
/// holds up the app list.
const IMAGES_AT_ONCE: usize = 4;

pub type Picture = Arc<[u8]>;

/// Told once the picture came, or that there is none.
type Coming = watch::Receiver<Option<Option<Picture>>>;

/// Shared: a clone is the same cache.
#[derive(Clone)]
pub struct DiskCache(Arc<Inner>);

struct Inner {
    dir: PathBuf,
    state: Mutex<State>,
    images: Mutex<HashMap<(String, ImageId), Coming>>,
    /// A list that scrolls on leaves some waiting that are out of view. They must not hold up those on screen.
    pictures: NewestFirst,
    icons: Lane,
}

#[derive(Default)]
struct State {
    /// By phone, once read from disk; oldest use first.
    answers: HashMap<String, VecDeque<Arc<CachedAnswer>>>,
    /// By phone, while its file is read. Gone from here, that read counts for nothing.
    loading: HashMap<String, Arc<tokio::sync::Mutex<()>>>,
    /// Handed over but not yet kept.
    queued: Vec<CachedAnswer>,
    dirty: BTreeSet<String>,
    files: HashMap<String, FileWriter>,
    timer: Option<AbortHandle>,
}

/// A slice asked with `after` is merged into its whole list in the window; kept alone it would only push others out.
fn is_kept(t: &str, params: &Value) -> bool {
    KEPT_ANSWERS.contains(&t) && params.get("after").is_none_or(Value::is_null)
}

fn position(answers: &VecDeque<Arc<CachedAnswer>>, t: &str, params: &Value) -> Option<usize> {
    answers.iter().position(|kept| kept.t == t && kept.params == *params)
}

impl DiskCache {
    /// In `phone-cache` of the profile. Not "cache": on macOS and Windows that is the same folder as
    /// the Electron app's "Cache".
    pub fn new(profile: &Path) -> Self {
        let dir = profile.join("phone-cache");
        let (pictures, icons) = (NewestFirst::new(IMAGES_AT_ONCE), Lane::new(IMAGES_AT_ONCE));
        Self(Arc::new(Inner { dir, state: Mutex::default(), images: Mutex::default(), pictures, icons }))
    }

    fn phone_dir(&self, phone_id: &str) -> PathBuf {
        self.0.dir.join(&sha1_hex(phone_id)[..16])
    }

    /// Reads a phone's answers file, once.
    async fn load(&self, phone_id: &str) {
        let loading = {
            let mut state = lock(&self.0.state);
            if state.answers.contains_key(phone_id) {
                return;
            }
            state.loading.entry(phone_id.to_owned()).or_default().clone()
        };
        let _turn = loading.lock().await;
        let current = |state: &State| state.loading.get(phone_id).is_some_and(|now| Arc::ptr_eq(now, &loading));
        if !current(&lock(&self.0.state)) {
            return;
        }
        let path = self.phone_dir(phone_id).join("answers.json");
        let read = spawn_blocking(move || {
            let text = fs::read(path).ok()?;
            let list: Vec<&RawValue> = serde_json::from_slice(&text).ok()?;
            // One that does not read is left out, not the rest with it.
            Some(list.into_iter().filter_map(|answer| serde_json::from_str::<CachedAnswer>(answer.get()).ok()).map(Arc::new).collect())
        });
        let answers = read.await.ok().flatten().unwrap_or_default();
        let mut state = lock(&self.0.state);
        // Cleared or dropped while reading.
        if current(&state) {
            state.loading.remove(phone_id);
            state.answers.insert(phone_id.to_owned(), answers);
        }
    }

    /// Every kept answer for these phones, for the main window to start from. Shared, not copied.
    pub async fn all_answers(&self, phone_ids: &[String]) -> Vec<Arc<CachedAnswer>> {
        join_all(phone_ids.iter().map(|id| self.load(id))).await;
        self.keep_queued();
        let state = lock(&self.0.state);
        phone_ids.iter().filter_map(|id| state.answers.get(id)).flatten().cloned().collect()
    }

    /// Keeps a phone's answer to request `t`, as it came (its `re` and `hash` are left out). The work
    /// waits a turn, so the reply reaches the window first.
    pub fn keep_answer(&self, phone_id: &str, t: &str, params: &Value, data: &Map<String, Value>) {
        if !is_kept(t, params) {
            return;
        }
        // "Nothing changed since the list you hold" says nothing to keep.
        if data.get("unchanged") == Some(&Value::Bool(true)) {
            return;
        }
        let data: BTreeMap<_, _> = data.iter().filter(|(key, _)| !matches!(key.as_str(), "re" | "hash")).collect();
        let Ok(data) = to_raw_value(&data) else { return };
        let answer = CachedAnswer { phone_id: phone_id.into(), t: t.into(), params: params.clone(), at: now_ms(), data };
        let first = {
            let mut state = lock(&self.0.state);
            state.queued.push(answer);
            state.queued.len() == 1
        };
        if first {
            let cache = self.clone();
            tokio::spawn(async move { cache.settle().await });
        }
    }

    /// Whether the answer to this request is worth keeping and not kept yet.
    pub fn lacks(&self, phone_id: &str, t: &str, params: &Value) -> bool {
        is_kept(t, params) && lock(&self.0.state).answers.get(phone_id).is_none_or(|answers| position(answers, t, params).is_none())
    }

    /// The phone said the kept answer still stands: it moves up the list, and that is not worth a write.
    pub fn confirm(&self, phone_id: &str, t: &str, params: &Value) {
        let mut state = lock(&self.0.state);
        let Some(answers) = state.answers.get_mut(phone_id) else { return };
        if let Some(mut answer) = position(answers, t, params).and_then(|at| answers.remove(at)) {
            Arc::make_mut(&mut answer).at = now_ms();
            answers.push_back(answer);
        }
    }

    /// Keeps what is queued, reading the files it belongs in first.
    async fn settle(&self) {
        let phones: BTreeSet<_> = lock(&self.0.state).queued.iter().map(|answer| answer.phone_id.clone()).collect();
        join_all(phones.iter().map(|id| self.load(id))).await;
        self.keep_queued();
    }

    /// Keeps what is queued for the phones whose file was read.
    fn keep_queued(&self) {
        let state = &mut *lock(&self.0.state);
        for answer in std::mem::take(&mut state.queued) {
            let Some(answers) = state.answers.get_mut(&answer.phone_id) else {
                state.queued.push(answer);
                continue;
            };
            let old = position(answers, &answer.t, &answer.params).and_then(|at| answers.remove(at));
            // The same answer again only moves it up the list; that alone is not worth a write.
            let same = old.is_some_and(|old| old.data.get() == answer.data.get());
            let dirty = (!same).then(|| answer.phone_id.clone());
            answers.push_back(Arc::new(answer));
            if answers.len() > MAX_ANSWERS {
                answers.pop_front();
            }
            state.dirty.extend(dirty);
        }
        if !state.dirty.is_empty() && state.timer.is_none() {
            let cache = self.clone();
            let write = async move {
                sleep(SAVE_DELAY).await;
                // Not to be ended by the save it starts.
                lock(&cache.0.state).timer = None;
                cache.save().await;
            };
            state.timer = Some(tokio::spawn(write).abort_handle());
        }
    }

    /// Hands what changed to its writers.
    fn take_dirty(&self) -> Vec<impl Future<Output = ()> + Send + use<>> {
        self.keep_queued();
        let state = &mut *lock(&self.0.state);
        if let Some(timer) = state.timer.take() {
            timer.abort();
        }
        let mut writes = Vec::new();
        for phone_id in std::mem::take(&mut state.dirty) {
            let Some(answers) = state.answers.get(&phone_id) else { continue };
            let answers: Vec<_> = answers.iter().cloned().collect();
            let path = self.phone_dir(&phone_id).join("answers.json");
            let file = state.files.entry(phone_id).or_insert_with(|| FileWriter::new(path));
            writes.push(file.put(Arc::new(move || serde_json::to_vec(&answers).unwrap_or_default())));
        }
        writes
    }

    /// Writes changed answer files in the background, and waits until every write is done.
    pub async fn save(&self) {
        self.settle().await;
        join_all(self.take_dirty()).await;
        let files: Vec<_> = lock(&self.0.state).files.values().cloned().collect();
        join_all(files.iter().map(FileWriter::settled)).await;
    }

    /// Writes changed answer files now, and any whose background write has not finished. For quit.
    pub fn flush(&self) {
        drop(self.take_dirty());
        for file in lock(&self.0.state).files.values() {
            file.flush();
        }
    }

    /// A small image from disk, else from `fetch` and then kept. Concurrent asks for one image share
    /// a fetch; one that failed is not kept, so it is tried again next time. Notification pictures
    /// and album art are only shared, never kept on disk.
    pub fn image<Fetch, F>(
        &self,
        phone_id: &str,
        image: &ImageId,
        fetch: Fetch,
    ) -> impl Future<Output = Option<Picture>> + Send + use<Fetch, F>
    where
        Fetch: FnOnce() -> F + Send + 'static,
        F: Future<Output = Option<Vec<u8>>> + Send,
    {
        let key = (phone_id.to_owned(), image.clone());
        let mut coming = {
            let mut images = lock(&self.0.images);
            images.get(&key).cloned().unwrap_or_else(|| {
                let (tell, coming) = watch::channel(None);
                images.insert(key.clone(), coming.clone());
                let path = kept_name(image).map(|name| self.phone_dir(phone_id).join("img").join(name));
                let cache = self.clone();
                // A task of its own, so everyone waiting still gets it when the first to ask goes away.
                tokio::spawn(async move {
                    let ask = async {
                        let fetch = async { fetch().await };
                        match key.1 {
                            ImageId::AppIcon(_) => cache.0.icons.run(fetch).await,
                            _ => cache.0.pictures.run(fetch).await,
                        }
                    };
                    let picture = bring(path, ask).await;
                    lock(&cache.0.images).remove(&key);
                    tell.send_replace(Some(picture));
                });
                coming
            })
        };
        async move { coming.wait_for(Option::is_some).await.ok()?.clone().flatten() }
    }

    /// Bytes on disk.
    pub async fn size(&self) -> u64 {
        let dir = self.0.dir.clone();
        spawn_blocking(move || size_of(&dir).unwrap_or(0)).await.unwrap_or(0)
    }

    pub async fn clear(&self) {
        {
            let mut state = lock(&self.0.state);
            for file in state.files.values() {
                file.forget();
            }
            if let Some(timer) = state.timer.take() {
                timer.abort();
            }
            *state = State::default();
        }
        self.remove(self.0.dir.clone()).await;
    }

    /// Drops every kept `t` answer of these phones from memory and disk (the bar's contacts, when their
    /// switch goes off).
    pub async fn drop_kind(&self, t: &str, phone_ids: &[String]) {
        lock(&self.0.state).queued.retain(|answer| answer.t != t);
        join_all(phone_ids.iter().map(|id| self.load(id))).await;
        {
            let state = &mut *lock(&self.0.state);
            for (phone_id, answers) in &mut state.answers {
                let before = answers.len();
                answers.retain(|kept| kept.t != t);
                if answers.len() < before {
                    state.dirty.insert(phone_id.clone());
                }
            }
        }
        self.save().await;
    }

    /// An unpaired phone leaves nothing behind.
    pub async fn drop_phone(&self, phone_id: &str) {
        {
            let mut state = lock(&self.0.state);
            state.queued.retain(|answer| answer.phone_id != phone_id);
            state.answers.remove(phone_id);
            state.loading.remove(phone_id);
            state.dirty.remove(phone_id);
            if let Some(file) = state.files.remove(phone_id) {
                file.forget();
            }
        }
        self.remove(self.phone_dir(phone_id)).await;
    }

    async fn remove(&self, dir: PathBuf) {
        let _ = spawn_blocking(move || fs::remove_dir_all(dir)).await;
    }
}

async fn bring(path: Option<PathBuf>, ask: impl Future<Output = Option<Vec<u8>>>) -> Option<Picture> {
    if let Some(path) = &path
        && let Ok(bytes) = tokio::fs::read(path).await
    {
        return Some(bytes.into());
    }
    let picture: Picture = ask.await.filter(|bytes| !bytes.is_empty())?.into();
    if let Some(path) = path {
        let bytes = picture.clone();
        let keep = move || -> io::Result<()> {
            fs::create_dir_all(path.parent().unwrap_or(&path))?;
            fs::write(&path, bytes)
        };
        let _ = spawn_blocking(keep).await;
    }
    Some(picture)
}

/// The file an image is kept in, as the Electron app names it.
fn kept_name(image: &ImageId) -> Option<String> {
    let (kind, id) = match image {
        ImageId::PhotoThumb(id) => ("photo", id),
        ImageId::ChatThumb(id) => ("chat", id),
        ImageId::AppIcon(id) => ("icon", id),
        ImageId::SmsThumb(id) => ("mms", id),
        ImageId::FileThumb { path, size, modified } => ("file", &thumb_id(path, *size, *modified)),
        ImageId::Notif { .. } | ImageId::Art(_) => return None,
    };
    Some(format!("{kind}-{}", sha1_hex(id)))
}

fn sha1_hex(text: &str) -> String {
    calm_core::hex::encode(&Sha1::digest(text))
}

fn size_of(dir: &Path) -> io::Result<u64> {
    let mut total = 0;
    for item in fs::read_dir(dir)?.flatten() {
        // A file that goes meanwhile counts for nothing.
        total += match item.file_type() {
            Ok(kind) if kind.is_dir() => size_of(&item.path()).unwrap_or(0),
            _ => item.metadata().map_or(0, |file| file.len()),
        };
    }
    Ok(total)
}

#[cfg(test)]
mod tests;
