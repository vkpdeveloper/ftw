use std::collections::HashMap;
use std::sync::{Arc, Mutex, Weak};
use std::time::Duration;

use tokio::task::AbortHandle;
use tokio::time::sleep;

use super::{AskPart, StreamedFile};
use crate::lock;

const IDLE: Duration = Duration::from_secs(30);
/// A file that failed keeps failing this long: the player asks again a few times before it gives up.
const FAILED: Duration = Duration::from_secs(3);

/// The files being played, each kept a while after the player left, so opening it again is quick.
/// Shared: a clone has the same files.
#[derive(Clone)]
pub struct StreamedFiles(Arc<Inner>);

struct Inner {
    idle: Duration,
    failed: Duration,
    files: Mutex<HashMap<String, Held>>,
}

struct Held {
    file: StreamedFile,
    reading: bool,
    timer: Option<AbortHandle>,
}

impl Drop for Held {
    fn drop(&mut self) {
        if let Some(timer) = &self.timer {
            timer.abort();
        }
    }
}

impl Default for StreamedFiles {
    fn default() -> Self {
        Self::new()
    }
}

impl StreamedFiles {
    pub fn new() -> Self {
        Self::keeping(IDLE, FAILED)
    }

    pub(super) fn keeping(idle: Duration, failed: Duration) -> Self {
        Self(Arc::new(Inner { idle, failed, files: Mutex::default() }))
    }

    pub fn get(&self, key: &str, ask: impl FnOnce() -> AskPart) -> StreamedFile {
        let (file, gone) = {
            let mut files = lock(&self.0.files);
            if let Some(held) = files.get(key) {
                return held.file.clone();
            }
            // One video at a time is watched: the ones before it make room.
            let gone: Vec<_> = files.extract_if(|_, held| !held.reading).collect();
            let file = StreamedFile::new(ask());
            let (files_of, of) = (Arc::downgrade(&self.0), key.to_owned());
            *lock(&file.0.on_readers) = Some(Box::new(move |reading| {
                if let Some(files) = files_of.upgrade() {
                    Self(files).readers(&of, reading > 0);
                }
            }));
            files.insert(key.to_owned(), Held { file: file.clone(), reading: false, timer: None });
            (file, gone)
        };
        for (_, held) in gone {
            held.file.close();
        }
        file
    }

    fn readers(&self, key: &str, reading: bool) {
        let mut files = lock(&self.0.files);
        let Some(held) = files.get_mut(key) else { return };
        held.reading = reading;
        if let Some(timer) = held.timer.take() {
            timer.abort();
        }
        if !reading && let Ok(runtime) = tokio::runtime::Handle::try_current() {
            let after = if held.file.failed().is_some() { self.0.failed } else { self.0.idle };
            let (files, key) = (Arc::downgrade(&self.0), key.to_owned());
            held.timer = Some(runtime.spawn(forget(files, key, after)).abort_handle());
        }
    }
}

async fn forget(files: Weak<Inner>, key: String, after: Duration) {
    sleep(after).await;
    let held = files.upgrade().and_then(|files| lock(&files.files).remove(&key));
    if let Some(held) = held {
        held.file.close();
    }
}
