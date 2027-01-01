//! The transfers list, and one file at a time sent to the phone or received from it.

use std::io;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::Peer;
use calm_logic::progress::progress_wait;
use calm_types::Millis;
use calm_types::bridge::{Direction, Transfer, TransferState};
use calm_types::protocol::FileOffer;
use serde_json::json;
use tokio::fs::File;
use tokio::task::{AbortHandle, spawn_blocking};
use tokio::time::{Instant, sleep};

use crate::names::{free_path, last_part, mime_of, name_of, text_of};
use crate::receive::{Trash, receive_to, take_place};
use crate::savefolder::SaveFolder;
use crate::stop::{Stop, is_stopped, stopped};
use crate::work::WorkRun;
use crate::{Changed, lock, new_id};

pub const STOPPED: &str = "you stopped it";
pub(crate) const UNREADABLE: &str = "this computer could not read it";
/// The list keeps this many rows.
const ROWS: usize = 20;

/// Shared: a clone is the same list.
#[derive(Clone)]
pub struct Transfers(Arc<Inner>);

struct Inner {
    /// Newest first.
    rows: Mutex<Vec<Transfer>>,
    changed: Changed,
    progressed: Changed,
    folder: SaveFolder,
    /// What a [`Job`]'s times count from.
    began: Instant,
}

/// Why a stream stopped: the phone dropped off, or it ended the stream itself.
pub(crate) fn stop_reason(peer: &Peer) -> &'static str {
    if peer.is_closed() { "the phone went away" } else { "the phone stopped it" }
}

impl Transfers {
    /// `changed` runs after each change of the list, and `progressed` instead when a row only moved on.
    pub fn new(folder: SaveFolder, changed: Changed, progressed: Changed) -> Self {
        Self(Arc::new(Inner { rows: Mutex::default(), changed, progressed, folder, began: Instant::now() }))
    }

    pub fn list(&self) -> Vec<Transfer> {
        lock(&self.0.rows).clone()
    }

    pub fn folder(&self) -> &SaveFolder {
        &self.0.folder
    }

    fn add(&self, transfer: Transfer) {
        {
            let mut rows = lock(&self.0.rows);
            rows.insert(0, transfer);
            rows.truncate(ROWS);
        }
        (self.0.changed)();
    }

    fn patch(&self, id: &str, patch: impl FnOnce(&mut Transfer)) {
        if let Some(row) = lock(&self.0.rows).iter_mut().find(|row| row.id == id) {
            patch(row);
        }
    }

    /// Tells that something on its way only moved on.
    pub(crate) fn progressed(&self) {
        (self.0.progressed)();
    }

    fn now(&self) -> Millis {
        self.0.began.elapsed().as_millis() as Millis
    }

    /// A running transfer, as a row in the list.
    pub fn start(&self, name: &str, size: u64, direction: Direction, path: Option<&Path>) -> Job {
        let id = new_id();
        self.add(Transfer {
            id: id.clone(),
            name: name.into(),
            size,
            done: 0,
            direction,
            state: TransferState::Running,
            path: path.map(text_of),
            reason: None,
        });
        // Far enough back that the first progress goes out at once.
        let shown = Shown { latest: 0, shown: 0, at: Millis::MIN / 2, timer: None, over: false };
        Job { id, size, list: self.clone(), shown: Arc::new(Mutex::new(shown)) }
    }

    /// Sends one file with file.offer, as a row in the list. True once it all went. `stop` ends it
    /// by hand; `progress` hears the bytes sent and the size. An error is a file that can't be read.
    pub async fn send(&self, peer: &Peer, path: &Path, stop: Option<&Stop>, progress: impl FnMut(u64, u64) + Send) -> io::Result<bool> {
        self.send_with(peer, path, stop, |_, _| {}, progress).await
    }

    /// [`Transfers::send`], where `started` hears the stream and the id of the row.
    pub(crate) async fn send_with(
        &self,
        peer: &Peer,
        path: &Path,
        stop: Option<&Stop>,
        started: impl FnOnce(u32, &str) + Send,
        mut progress: impl FnMut(u64, u64) + Send,
    ) -> io::Result<bool> {
        let size = tokio::fs::metadata(path).await?.len();
        let name = name_of(path);
        let job = self.start(&name, size, Direction::Out, Some(path));
        let Ok(file) = open_to_send(path).await else {
            job.finish(false, Finish { reason: Some(UNREADABLE), ..Default::default() });
            return Ok(false);
        };
        let stream = peer.alloc_stream();
        started(stream, job.id());
        let sending = send_file(peer, stream, file, stop, |sent| {
            job.progress(sent);
            progress(sent, size);
        });
        peer.send("file.offer", json!({ "stream": stream, "name": name, "size": size, "mime": mime_of(&name) }));
        let ok = sending.await;
        job.finish(ok, Finish { reason: Some(if is_stopped(stop) { STOPPED } else { stop_reason(peer) }), ..Default::default() });
        Ok(ok)
    }

    /// A file from the phone, into the save folder. `run` follows its progress and can stop it.
    pub async fn receive(&self, peer: &Peer, offer: &FileOffer, run: Option<&WorkRun>) -> Option<PathBuf> {
        let target = free_path(&self.0.folder.dir(), &offer.name);
        let job = self.start(&name_of(&target), offer.size, Direction::In, Some(&target));
        let stop = run.map(WorkRun::stop);
        let ok = {
            let (job, run, size) = (job.clone(), run.cloned(), offer.size);
            let heard = move |bytes| {
                job.progress(bytes);
                if let Some(run) = &run {
                    run.part(0, bytes, size);
                }
            };
            receive_to(peer, offer, &target, stop, heard).await
        };
        job.finish(ok, Finish { reason: Some(if is_stopped(stop) { STOPPED } else { stop_reason(peer) }), ..Default::default() });
        ok.then_some(target)
    }

    /// A stopped send, sent again as a new row. False when it cannot be.
    pub async fn retry(&self, peer: &Peer, id: &str) -> io::Result<bool> {
        let path = {
            let mut rows = lock(&self.0.rows);
            let sent = |row: &Transfer| row.id == id && row.direction == Direction::Out && row.state == TransferState::Failed;
            let Some(at) = rows.iter().position(sent) else { return Ok(false) };
            let Some(path) = rows[at].path.as_ref().map(PathBuf::from).filter(|path| path.exists()) else { return Ok(false) };
            rows.remove(at);
            path
        };
        self.send(peer, &path, None, |_, _| {}).await?;
        Ok(true)
    }

    /// A photo or file already in the cache, copied to the save folder; with `trash`, in place of
    /// one that has its name.
    pub async fn save_copy(&self, source: &Path, name: &str, trash: Option<&Trash>) -> io::Result<PathBuf> {
        let dir = self.0.folder.dir();
        let mut target = free_path(&dir, name);
        let size = {
            let (source, target) = (source.to_owned(), target.clone());
            spawn_blocking(move || std::fs::copy(source, target)).await.map_err(io::Error::other)??
        };
        let wanted = dir.join(last_part(name));
        if let Some(trash) = trash
            && target != wanted
            && take_place(&target, &wanted, trash).await
        {
            target = wanted;
        }
        self.add(Transfer {
            id: new_id(),
            name: name_of(&target),
            size,
            done: size,
            direction: Direction::In,
            state: TransferState::Done,
            path: Some(text_of(&target)),
            reason: None,
        });
        Ok(target)
    }
}

/// Read from disk at once, about what the peer sends in one go.
const READ_BLOCK: usize = 240_000;

/// A local file opened to be sent, so one that can't be read is known before the phone hears of it.
pub(crate) async fn open_to_send(path: &Path) -> io::Result<File> {
    let mut file = File::open(path).await?;
    file.set_max_buf_size(READ_BLOCK);
    Ok(file)
}

/// Streams `file` under `stream`, which counts as running from the call on. False when it can't be
/// read to its end, or either side stopped it.
pub(crate) fn send_file(
    peer: &Peer,
    stream: u32,
    file: File,
    stop: Option<&Stop>,
    progress: impl FnMut(u64) + Send,
) -> impl Future<Output = bool> + Send {
    let sending = peer.send_stream(stream, file, progress);
    let (peer, stop) = (peer.clone(), stop.cloned());
    async move {
        let mut sending = std::pin::pin!(sending);
        let sent = tokio::select! {
            sent = &mut sending => sent,
            () = stopped(stop.as_ref()) => {
                peer.cancel_outgoing(stream);
                sending.await
            }
        };
        sent.unwrap_or_else(|_| {
            // The phone would wait for the rest.
            peer.cancel_outgoing(stream);
            false
        })
    }
}

/// A row that runs. A clone is the same row.
#[derive(Clone)]
pub struct Job {
    id: String,
    size: u64,
    list: Transfers,
    shown: Arc<Mutex<Shown>>,
}

struct Shown {
    latest: u64,
    shown: u64,
    at: Millis,
    timer: Option<AbortHandle>,
    over: bool,
}

/// How a transfer ended, past whether it did.
#[derive(Clone, Debug, Default)]
pub struct Finish<'a> {
    /// The bytes that arrived when it failed; what progress last said without it.
    pub done: Option<u64>,
    /// Why it failed.
    pub reason: Option<&'a str>,
    /// Where it ended up, when not where it was to go.
    pub path: Option<PathBuf>,
}

impl Job {
    pub fn id(&self) -> &str {
        &self.id
    }

    /// Total bytes moved so far. Throttled (see [`progress_wait`]) so the windows are not flooded.
    pub fn progress(&self, done: u64) {
        let now = self.list.now();
        {
            let mut shown = lock(&self.shown);
            shown.latest = done;
            match progress_wait(done, self.size, shown.shown, shown.at, now) {
                _ if shown.over => return,
                None => return,
                Some(0) => {}
                Some(wait) => {
                    if shown.timer.is_none() {
                        let job = self.clone();
                        let later = async move {
                            sleep(Duration::from_millis(wait.unsigned_abs())).await;
                            job.report();
                        };
                        shown.timer = Some(tokio::spawn(later).abort_handle());
                    }
                    return;
                }
            }
        }
        self.report();
    }

    fn report(&self) {
        let latest = {
            let mut shown = lock(&self.shown);
            // A timer that waits is not needed any more; one that got here is over anyway.
            if let Some(timer) = shown.timer.take() {
                timer.abort();
            }
            if shown.over {
                return;
            }
            shown.shown = shown.latest;
            shown.at = self.list.now();
            shown.latest
        };
        self.list.patch(&self.id, |row| row.done = latest);
        self.list.progressed();
    }

    pub fn finish(&self, ok: bool, Finish { done, reason, path }: Finish) {
        let latest = {
            let mut shown = lock(&self.shown);
            shown.over = true;
            if let Some(timer) = shown.timer.take() {
                timer.abort();
            }
            shown.latest
        };
        self.list.patch(&self.id, |row| {
            row.done = if ok { self.size } else { done.unwrap_or(latest) };
            row.state = if ok { TransferState::Done } else { TransferState::Failed };
            row.reason = reason.filter(|_| !ok).map(Into::into);
            if let Some(path) = path {
                row.name = name_of(&path);
                row.path = Some(text_of(&path));
            }
        });
        (self.list.0.changed)();
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicUsize, Ordering};

    use super::*;

    #[tokio::test]
    async fn only_bytes_that_moved_wait_their_turn_and_a_start_or_an_end_does_not() {
        let (told, moved) = (Arc::new(AtomicUsize::new(0)), Arc::new(AtomicUsize::new(0)));
        let count = |of: &Arc<AtomicUsize>| -> Changed {
            let of = of.clone();
            Arc::new(move || {
                of.fetch_add(1, Ordering::Relaxed);
            })
        };
        let list = Transfers::new(SaveFolder::new(None, PathBuf::new()), count(&told), count(&moved));
        let heard = || (told.load(Ordering::Relaxed), moved.load(Ordering::Relaxed));
        let job = list.start("trip.mp4", 100, Direction::In, None);
        assert_eq!(heard(), (1, 0));
        job.progress(100);
        assert_eq!((heard(), list.list()[0].done), ((1, 1), 100));
        job.finish(false, Finish::default());
        assert_eq!((heard(), list.list()[0].state), ((2, 1), TransferState::Failed));
    }
}
