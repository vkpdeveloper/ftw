//! JSON files written in the background, each through a temp file, so the host never waits for the
//! disk and a crash never leaves half a file.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use std::{fs, io};

use serde::Serialize;
use tokio::task::{AbortHandle, spawn_blocking};
use tokio::time::sleep;

use crate::lock;
use crate::names::with_suffix;

/// Makes the file's text, on the thread that writes it.
type Text = Arc<dyn Fn() -> Vec<u8> + Send + Sync>;

/// One file, where the newest text always wins: over a write that ends later, and over one still
/// running when the app quits.
#[derive(Clone)]
pub(crate) struct FileWriter(Arc<Inner>);

struct Inner {
    path: PathBuf,
    newest: Mutex<Newest>,
    /// One write at a time.
    turn: tokio::sync::Mutex<()>,
}

#[derive(Default)]
struct Newest {
    writes: u64,
    /// The newest text not yet on disk, written or about to be, with the number of its write.
    unsaved: Option<(u64, Text)>,
}

impl Newest {
    fn is(&self, write: u64) -> bool {
        self.unsaved.as_ref().is_some_and(|(newest, _)| *newest == write)
    }
}

impl FileWriter {
    pub fn new(path: PathBuf) -> Self {
        Self(Arc::new(Inner { path, newest: Mutex::default(), turn: tokio::sync::Mutex::default() }))
    }

    /// Writes `text` when the future runs; until then [`FileWriter::flush`] would.
    pub fn put(&self, text: Text) -> impl Future<Output = ()> + Send + use<> {
        let write = {
            let mut newest = lock(&self.0.newest);
            newest.writes += 1;
            newest.unsaved = Some((newest.writes, text.clone()));
            newest.writes
        };
        let inner = self.0.clone();
        async move {
            let _turn = inner.turn.lock().await;
            let writing = inner.clone();
            let _ = spawn_blocking(move || writing.write(write, &text)).await;
        }
    }

    /// Once no write runs any more.
    pub async fn settled(&self) {
        drop(self.0.turn.lock().await);
    }

    /// Writes what is not on disk yet now, on this thread. For quit.
    pub fn flush(&self) {
        let mut newest = lock(&self.0.newest);
        let Some((_, text)) = newest.unsaved.take() else { return };
        let temp = with_suffix(&self.0.path, ".tmp");
        // While quitting nothing more can be done about a disk that takes nothing.
        let _ = write_file(&temp, &text()).and_then(|()| fs::rename(&temp, &self.0.path));
    }

    /// Drops what is not on disk yet: a write still running leaves nothing.
    pub fn forget(&self) {
        lock(&self.0.newest).unsaved = None;
    }
}

impl Inner {
    fn write(&self, write: u64, text: &Text) {
        if !lock(&self.newest).is(write) {
            return;
        }
        let temp = with_suffix(&self.path, ".saving");
        let written = write_file(&temp, &text());
        // Looked at and renamed under one lock, so a newer write or a quit in between wins. One that
        // failed stays unsaved: it is written with the next change, or on quit.
        let mut newest = lock(&self.newest);
        if written.is_ok() && newest.is(write) && fs::rename(&temp, &self.path).is_ok() {
            newest.unsaved = None;
            return;
        }
        drop(newest);
        let _ = fs::remove_file(&temp);
    }
}

fn write_file(path: &Path, text: &[u8]) -> io::Result<()> {
    if let Some(folder) = path.parent() {
        fs::create_dir_all(folder)?;
    }
    fs::write(path, text)
}

/// A file kept as plain JSON without indentation, so any version reads it: changes in a row become
/// one write a moment after the first. A clone is the same file.
#[derive(Clone)]
pub struct JsonSaver(Arc<Saver>);

struct Saver {
    file: FileWriter,
    value: Box<dyn Fn() -> Text + Send + Sync>,
    delay: Duration,
    waiting: Mutex<Waiting>,
}

#[derive(Default)]
struct Waiting {
    changed: bool,
    timer: Option<AbortHandle>,
}

impl JsonSaver {
    /// `value` gives a copy of what is to be kept; it is made into JSON on the thread that writes.
    pub fn new<T: Serialize + Send + Sync + 'static>(path: PathBuf, value: impl Fn() -> T + Send + Sync + 'static) -> Self {
        Self::with_delay(path, value, Duration::from_secs(1))
    }

    fn with_delay<T: Serialize + Send + Sync + 'static>(
        path: PathBuf,
        value: impl Fn() -> T + Send + Sync + 'static,
        delay: Duration,
    ) -> Self {
        let value = move || -> Text {
            let value = value();
            Arc::new(move || serde_json::to_vec(&value).unwrap_or_default())
        };
        Self(Arc::new(Saver { file: FileWriter::new(path), value: Box::new(value), delay, waiting: Mutex::default() }))
    }

    /// The value changed: it is written soon, once for this and the changes that follow it.
    pub fn later(&self) {
        let mut waiting = lock(&self.0.waiting);
        waiting.changed = true;
        if waiting.timer.is_none() {
            let saver = self.clone();
            let write = async move {
                sleep(saver.0.delay).await;
                // Not to be ended by the write it starts.
                lock(&saver.0.waiting).timer = None;
                saver.save().await;
            };
            waiting.timer = Some(tokio::spawn(write).abort_handle());
        }
    }

    /// Writes now in the background, if anything changed, and waits until it is written.
    pub fn save(&self) -> impl Future<Output = ()> + Send + use<> {
        let writing = self.take().map(|text| self.0.file.put(text));
        let file = self.0.file.clone();
        async move {
            match writing {
                Some(writing) => writing.await,
                None => file.settled().await,
            }
        }
    }

    /// Writes what is not on disk yet now, on this thread, a write still running included. For quit.
    pub fn flush(&self) {
        if let Some(text) = self.take() {
            drop(self.0.file.put(text));
        }
        self.0.file.flush();
    }

    fn take(&self) -> Option<Text> {
        let changed = {
            let mut waiting = lock(&self.0.waiting);
            if let Some(timer) = waiting.timer.take() {
                timer.abort();
            }
            std::mem::take(&mut waiting.changed)
        };
        changed.then(|| (self.0.value)())
    }
}

#[cfg(test)]
mod tests {
    use std::collections::BTreeMap;
    use std::sync::atomic::{AtomicUsize, Ordering};

    use super::*;

    struct Setup {
        folder: tempfile::TempDir,
        value: Arc<Mutex<BTreeMap<&'static str, i32>>>,
        reads: Arc<AtomicUsize>,
        saver: JsonSaver,
    }

    impl Setup {
        fn new(delay: u64) -> Self {
            let folder = tempfile::tempdir().unwrap();
            let value = Arc::new(Mutex::new(BTreeMap::new()));
            let reads = Arc::new(AtomicUsize::new(0));
            let (kept, counted) = (value.clone(), reads.clone());
            let read = move || {
                counted.fetch_add(1, Ordering::Relaxed);
                lock(&kept).clone()
            };
            let saver = JsonSaver::with_delay(folder.path().join("sync-cache.json"), read, Duration::from_millis(delay));
            Self { folder, value, reads, saver }
        }

        fn change(&self, key: &'static str, value: i32) {
            lock(&self.value).insert(key, value);
            self.saver.later();
        }

        /// Every file in the folder, with its text.
        fn files(&self) -> Vec<(String, String)> {
            let files = fs::read_dir(self.folder.path()).unwrap();
            files
                .map(|file| {
                    let file = file.unwrap();
                    (file.file_name().into_string().unwrap(), fs::read_to_string(file.path()).unwrap())
                })
                .collect()
        }
    }

    fn only(text: &str) -> Vec<(String, String)> {
        vec![("sync-cache.json".into(), text.into())]
    }

    #[tokio::test]
    async fn changes_in_a_row_are_one_compact_write_a_moment_later() {
        let setup = Setup::new(20);
        for (key, value) in [("a", 1), ("b", 2), ("c", 3)] {
            setup.change(key, value);
        }
        assert_eq!(setup.files(), []);
        sleep(Duration::from_millis(60)).await;
        setup.saver.save().await;
        assert_eq!((setup.files(), setup.reads.load(Ordering::Relaxed)), (only(r#"{"a":1,"b":2,"c":3}"#), 1));
    }

    #[tokio::test]
    async fn nothing_changed_nothing_written() {
        let setup = Setup::new(20);
        setup.saver.save().await;
        setup.saver.flush();
        assert_eq!((setup.files(), setup.reads.load(Ordering::Relaxed)), (vec![], 0));
    }

    #[tokio::test]
    async fn quitting_writes_what_waits_and_what_a_running_write_was_going_to() {
        let setup = Setup::new(10_000);
        setup.change("a", 1);
        setup.saver.flush();
        assert_eq!(setup.files(), only(r#"{"a":1}"#));

        setup.change("a", 2);
        let running = tokio::spawn(setup.saver.save());
        setup.saver.flush();
        assert_eq!(setup.files(), only(r#"{"a":2}"#));
        running.await.unwrap();
        assert_eq!(setup.files(), only(r#"{"a":2}"#));
    }

    #[tokio::test]
    async fn the_newest_write_wins_whichever_ends_last() {
        let setup = Setup::new(10_000);
        setup.change("n", 1);
        let older = setup.saver.save();
        setup.change("n", 2);
        let newer = setup.saver.save();
        newer.await;
        older.await;
        assert_eq!(setup.files(), only(r#"{"n":2}"#));

        setup.change("n", 3);
        let running = setup.saver.save();
        setup.change("n", 4);
        setup.saver.flush();
        running.await;
        assert_eq!(setup.files(), only(r#"{"n":4}"#));
    }
}
