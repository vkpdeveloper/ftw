//! Every phone notification this computer got, kept on this computer only.
//!
//! On disk it is two files of JSON lines in its own folder, the Electron app's: a compacted base, and
//! a log that new entries are appended to in batches a moment apart, each synced to disk before the
//! next. A crash loses at most the last batch, and a line cut short by one is skipped on the next
//! start. Clearing and dropping old entries are lines in the log too, applied in order. Entries that
//! only got too old leave the base at most once a day; what the person asked to be gone leaves it at once.
//!
//! Entries are kept once: one per notification and reading of it (a re-post that reads the same is not
//! kept again, even after a dismissal or a restart), and one per message of a conversation. What was
//! kept stays as it first read. When the app later puts "This message was deleted" in a message's
//! place, or takes the message out of its notification, the entry is marked with that and its text is
//! left alone.
//!
//! All of it lives on a thread of its own, and its files are written on another: a search never holds
//! up the caller, and a write never holds up a search. Calls are done in the order they were made.

mod disk;
mod host;
mod index;
mod privacy;
mod read;
mod store;
#[cfg(test)]
mod tests;

use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{self, RecvTimeoutError};
use std::sync::{Arc, mpsc::Sender};
use std::thread;
use std::time::{Duration, Instant};

use calm_types::Millis;
use calm_types::bridge::{HistoryItem, HistoryPage, HistoryPhone, HistoryQuery, HistoryStats};
use calm_types::protocol::{LoggedNotif, Notif};
use tokio::sync::oneshot;

pub use host::HistoryHost;
use store::Store;

use crate::{Changed, now_ms};

pub struct HistoryOptions {
    /// The folder to keep it in: `notif-history` in the profile.
    pub dir: PathBuf,
    /// Appends wait this long, so a burst is one write.
    pub delay: Duration,
    pub now: Arc<dyn Fn() -> Millis + Send + Sync>,
    /// Something was added, dropped or changed. Called on the history's own thread.
    pub changed: Changed,
}

impl HistoryOptions {
    pub fn new(dir: PathBuf, changed: Changed) -> Self {
        Self { dir, delay: Duration::from_secs(1), now: Arc::new(now_ms), changed }
    }
}

/// How far this computer has taken a phone's own log ([`LoggedNotif`]).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Took {
    pub log: String,
    pub n: i64,
}

type Job = Box<dyn FnOnce(&mut Store) + Send>;

/// Shared: a clone is the same history. What waits is written when the last one goes.
#[derive(Clone)]
pub struct NotifHistory {
    jobs: Sender<Job>,
    loaded: Arc<AtomicBool>,
    dir: Arc<PathBuf>,
}

impl NotifHistory {
    /// Starts reading it from disk; calls made meanwhile wait for that.
    pub fn open(options: HistoryOptions) -> Self {
        let (jobs, todo) = mpsc::channel();
        let loaded = Arc::new(AtomicBool::new(false));
        let history = Self { jobs, loaded: loaded.clone(), dir: Arc::new(options.dir.clone()) };
        let run = move || {
            let changed = options.changed.clone();
            let mut store = Store::load(options);
            loaded.store(true, Ordering::Release);
            changed();
            work(&mut store, &todo, &*changed);
        };
        thread::Builder::new().name("history".into()).spawn(run).expect("a thread starts");
        history
    }

    pub fn is_loaded(&self) -> bool {
        self.loaded.load(Ordering::Acquire)
    }

    /// Keeps what `notif` says and is not kept yet: a plain notification once per key and reading, a
    /// conversation once per message. Sign-in codes in it are hidden first.
    pub fn record(&self, phone: &HistoryPhone, notif: Notif) {
        let (phone, notif) = (phone.clone(), logged(notif));
        self.run(move |store| store.record(&phone, &notif));
    }

    /// How far a phone's own log is kept here; `None` when nothing was taken yet.
    pub async fn took_from(&self, phone_id: &str) -> Option<Took> {
        let phone_id = phone_id.to_owned();
        self.ask(move |store| store.took_from(&phone_id)).await?
    }

    /// Keeps `items` of a phone's own log, up to number `last`, and ends once they are on disk. False
    /// when they could not be written: the phone is asked for them again then.
    pub async fn take(&self, phone: &HistoryPhone, log: String, items: Vec<LoggedNotif>, last: i64) -> bool {
        let (done, written) = oneshot::channel();
        let (from, took) = (phone.clone(), Took { log, n: last });
        let to_write = took.clone();
        self.run(move |store| store.take(&from, to_write, &items, tell(done)));
        if written.await != Ok(true) {
            return false;
        }
        let phone_id = phone.id.clone();
        self.run(move |store| store.set_taken(phone_id, took));
        true
    }

    /// A code the phone just found in an SMS: hidden in what comes next for a while, and in what came
    /// in lately, in case the code came after its notification. Never written down.
    pub fn code_seen(&self, code: &str) {
        let code = code.to_owned();
        self.run(move |store| store.code_seen(&code));
    }

    pub async fn search(&self, query: HistoryQuery) -> HistoryPage {
        let page = self.ask(move |store| store.search(&query)).await;
        page.unwrap_or(HistoryPage { items: Vec::new(), total: 0, ms: 0.0 })
    }

    /// One entry with its whole text, marked for the search `text`.
    pub async fn entry(&self, id: &str, text: &str) -> Option<HistoryItem> {
        let (id, text) = (id.to_owned(), text.to_owned());
        self.ask(move |store| store.entry(&id, &text)).await?
    }

    /// At once while it is still read from disk, with `loading` set.
    pub async fn stats(&self) -> HistoryStats {
        let dir = self.dir.clone();
        let bytes = tokio::task::spawn_blocking(move || disk::size(&dir)).await.unwrap_or(0);
        let loading = HistoryStats { count: 0, bytes, apps: Vec::new(), phones: Vec::new(), loading: true };
        if self.is_loaded() { self.ask(move |store| store.stats(bytes)).await.unwrap_or(loading) } else { loading }
    }

    /// Drops everything, on disk too when it ends.
    pub async fn clear(&self) {
        self.write(Store::clear).await;
    }

    /// Drops everything from one app.
    pub async fn forget(&self, pkg: &str) {
        let pkg = pkg.to_owned();
        self.write(move |store, done| store.forget(pkg, done)).await;
    }

    /// Drops entries first seen more than `days` ago; 0 keeps everything. Their texts are off the disk once
    /// it ends if `at_once`, and with the day's one rewrite if not.
    pub async fn prune(&self, days: u32, at_once: bool) {
        self.write(move |store, done| store.prune(days, at_once, done)).await;
    }

    /// Ends once what came in so far is on disk.
    pub async fn save(&self) {
        self.write(Store::write).await;
    }

    /// Writes every entry to a new base and starts the log over.
    pub async fn compact(&self) {
        self.write(Store::compact).await;
    }

    /// On quit: ends when what waits is on disk, holding up this thread.
    pub fn flush(&self) {
        // Until it is loaded, nothing came in that could be written.
        if self.is_loaded() {
            let (done, written) = mpsc::channel();
            let done = move |ok| {
                let _ = done.send(ok);
            };
            self.run(move |store| store.write(Box::new(done)));
            let _ = written.recv();
        }
    }

    fn run(&self, job: impl FnOnce(&mut Store) + Send + 'static) {
        let _ = self.jobs.send(Box::new(job));
    }

    async fn ask<T: Send + 'static>(&self, job: impl FnOnce(&mut Store) -> T + Send + 'static) -> Option<T> {
        let (answer, answered) = oneshot::channel();
        self.run(move |store| drop(answer.send(job(store))));
        answered.await.ok()
    }

    async fn write(&self, job: impl FnOnce(&mut Store, disk::Done) + Send + 'static) {
        let (done, written) = oneshot::channel();
        self.run(move |store| job(store, tell(done)));
        let _ = written.await;
    }
}

fn tell(done: oneshot::Sender<bool>) -> disk::Done {
    Box::new(move |ok| {
        let _ = done.send(ok);
    })
}

/// Does the jobs in turn, and the store's own work when it is due, until no handle is left.
fn work(store: &mut Store, jobs: &mpsc::Receiver<Job>, changed: &dyn Fn()) {
    loop {
        let job = match store.due() {
            Some(due) => jobs.recv_timeout(due.saturating_duration_since(Instant::now())),
            None => jobs.recv().map_err(|_| RecvTimeoutError::Disconnected),
        };
        match job {
            Ok(job) => job(store),
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
        store.do_due();
        if std::mem::take(&mut store.touched) {
            changed();
        }
    }
    store.write(Box::new(|_| {}));
}

/// The parts of a notification that are kept, as the phone's own log has them.
fn logged(notif: Notif) -> LoggedNotif {
    let Notif { key, pkg, app_name, title, text, time, messages, sub_text, category, conversation, lines, .. } = notif;
    LoggedNotif { n: 0, key, pkg, app_name, title, text, time, messages, sub_text, category, conversation, lines, code_hidden: None }
}
