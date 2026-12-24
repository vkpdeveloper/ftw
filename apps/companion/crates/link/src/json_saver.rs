//! A JSON file written in the background.

use std::fs;
use std::io;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use serde::Serialize;

use crate::lock;
use crate::store::{with_suffix, write_whole};
use crate::timer::Task;

/// How long after the first change a file is written.
pub const SAVE_DELAY: Duration = Duration::from_secs(1);

#[derive(Clone)]
struct Job {
    /// Numbers the writes; an older one that ends later is dropped.
    write: u64,
    text: Arc<str>,
}

#[derive(Default)]
struct State {
    timer: Option<Task>,
    dirty: bool,
    writes: u64,
    /// The newest text not yet on disk, written or about to be.
    unsaved: Option<Job>,
}

struct Inner {
    path: PathBuf,
    delay: Duration,
    text: Box<dyn Fn() -> String + Send + Sync>,
    state: Mutex<State>,
    /// Held by the write under way.
    writing: tokio::sync::Mutex<()>,
}

/// Changes in a row become one write [`SAVE_DELAY`] after the first, made off the host's thread
/// through a temp file and without indentation. [`JsonSaver::flush`] writes what is still waiting
/// at once, for quit. The file stays plain JSON, so any version reads it.
#[derive(Clone)]
pub struct JsonSaver(Arc<Inner>);

impl JsonSaver {
    /// `value` is asked for what to save once per write.
    pub fn new<T: Serialize>(path: PathBuf, delay: Duration, value: impl Fn() -> T + Send + Sync + 'static) -> Self {
        let text = Box::new(move || serde_json::to_string(&value()).expect("saved values are plain data"));
        Self(Arc::new(Inner { path, delay, text, state: Mutex::default(), writing: Default::default() }))
    }

    /// The value changed: it is written soon, once for this and the changes that follow it.
    pub fn later(&self) {
        let mut state = lock(&self.0.state);
        state.dirty = true;
        if state.timer.is_none() {
            let saver = self.clone();
            state.timer = Some(Task::after(self.0.delay, move || drop(saver.save())));
        }
    }

    /// Writes now in the background, if anything changed, awaited or not. The future is ready once
    /// this write and the ones before it are done.
    pub fn save(&self) -> impl Future<Output = ()> + Send + use<> {
        let job = self.0.take();
        let inner = self.0.clone();
        let work = tokio::spawn(async move {
            let _turn = inner.writing.lock().await;
            if let Some(job) = job {
                inner.write(job).await;
            }
        });
        async move { drop(work.await) }
    }

    /// Writes what is not on disk yet now, on this thread, a write still running included; for quit.
    pub fn flush(&self) -> io::Result<()> {
        self.0.take();
        let Some(job) = lock(&self.0.state).unsaved.take() else { return Ok(()) };
        write_whole(&self.0.path, job.text.as_bytes())
    }
}

impl Inner {
    fn take(&self) -> Option<Job> {
        let mut state = lock(&self.state);
        state.timer = None;
        if !std::mem::take(&mut state.dirty) {
            return None;
        }
        state.writes += 1;
        let write = state.writes;
        drop(state);
        let job = Job { write, text: (self.text)().into() };
        lock(&self.state).unsaved = Some(job.clone());
        Some(job)
    }

    async fn write(&self, job: Job) {
        let temp = with_suffix(&self.path, ".saving");
        let (path, to, text) = (self.path.clone(), temp.clone(), job.text);
        let written = tokio::task::spawn_blocking(move || {
            if let Some(dir) = path.parent() {
                fs::create_dir_all(dir)?;
            }
            fs::write(to, text.as_bytes())
        });
        // A failed write stays unsaved: written with the next change, or on quit.
        if let Ok(Ok(())) = written.await {
            // Checked and renamed in one go, so a newer write or a quit flush in between wins.
            let mut state = lock(&self.state);
            if state.unsaved.as_ref().is_some_and(|unsaved| unsaved.write == job.write) && fs::rename(&temp, &self.path).is_ok() {
                state.unsaved = None;
                return;
            }
        }
        let _ = fs::remove_file(temp);
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicUsize, Ordering};

    use serde_json::{Map, Value, json};

    use super::*;
    use crate::testing::TempDir;

    struct Setup {
        dir: TempDir,
        path: PathBuf,
        value: Arc<Mutex<Map<String, Value>>>,
        reads: Arc<AtomicUsize>,
        saver: JsonSaver,
    }

    fn setup() -> Setup {
        let dir = TempDir::new();
        let path = dir.path().join("sync-cache.json");
        let (value, reads) = (Arc::new(Mutex::new(Map::new())), Arc::new(AtomicUsize::new(0)));
        let (held, count) = (value.clone(), reads.clone());
        let saver = JsonSaver::new(path.clone(), Duration::from_millis(20), move || {
            count.fetch_add(1, Ordering::Relaxed);
            lock(&held).clone()
        });
        Setup { dir, path, value, reads, saver }
    }

    impl Setup {
        fn set(&self, key: &str, value: Value) {
            lock(&self.value).insert(key.into(), value);
            self.saver.later();
        }

        fn text(&self) -> String {
            fs::read_to_string(&self.path).unwrap()
        }

        fn files(&self) -> usize {
            fs::read_dir(self.dir.path()).unwrap().count()
        }
    }

    #[tokio::test]
    async fn changes_in_a_row_become_one_compact_write_after_a_moment() {
        let s = setup();
        for kind in ["habits", "notes", "tasks"] {
            s.set(kind, json!([kind]));
        }
        assert!(!s.path.exists());
        tokio::time::sleep(Duration::from_millis(40)).await;
        s.saver.save().await;
        assert_eq!(s.reads.load(Ordering::Relaxed), 1);
        assert_eq!(s.text(), r#"{"habits":["habits"],"notes":["notes"],"tasks":["tasks"]}"#);
    }

    #[tokio::test]
    async fn nothing_changed_nothing_written() {
        let s = setup();
        s.saver.save().await;
        s.saver.flush().unwrap();
        assert!(!s.path.exists());
        assert_eq!(s.reads.load(Ordering::Relaxed), 0);
    }

    #[tokio::test]
    async fn a_quit_flush_writes_what_waits_and_finishes_a_write_still_running() {
        for second in [false, true] {
            let s = setup();
            s.set("a", json!(1));
            let saving = s.saver.save();
            if second {
                s.set("a", json!(2));
            }
            s.saver.flush().unwrap();
            let text = if second { r#"{"a":2}"# } else { r#"{"a":1}"# };
            assert_eq!(s.text(), text);
            saving.await;
            assert_eq!((s.text().as_str(), s.files()), (text, 1), "the background write does not undo it");
        }
    }

    #[tokio::test]
    async fn a_newer_write_wins_over_an_older_one() {
        let s = setup();
        s.set("n", json!(1));
        let first = s.saver.save();
        s.set("n", json!(2));
        let second = s.saver.save();
        first.await;
        second.await;
        assert_eq!((s.text().as_str(), s.files()), (r#"{"n":2}"#, 1));
    }
}
