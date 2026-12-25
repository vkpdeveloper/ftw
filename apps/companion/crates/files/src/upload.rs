//! Computer files and folders into a folder on the phone.

use std::collections::HashMap;
use std::io;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::time::Duration;

use calm_core::{Peer, Refused, RequestOptions};
use calm_types::bridge::Direction;
use calm_types::protocol::PhoneEntry;
use calm_types::requests::{FilesMkdir, FilesPut, FilesReplace, Request};
use futures_util::future::join_all;
use tokio::task::spawn_blocking;

use crate::names::{name_of, text_of};
use crate::phonefiles::{FILES_AT_ONCE, Replacing};
use crate::pool::{Lane, ProgressSum};
use crate::stop::{Stop, is_stopped, stopped};
use crate::transfers::{Finish, STOPPED, Transfers, UNREADABLE, open_to_send, send_file};
use crate::work::WorkRun;

const REPLACE_WAIT: Duration = Duration::from_secs(60);
/// The phone refuses a name that is taken with this.
const TAKEN: &str = "busy";

/// Computer files and folders into `folder` on the phone. How many arrived whole. The phone never
/// writes over a file: one that replaces lands under a free name too and takes the old one's place
/// once it is whole.
pub async fn upload_paths(
    peer: &Peer,
    folder: &str,
    paths: &[PathBuf],
    transfers: &Transfers,
    run: Option<&WorkRun>,
    replacing: Option<&Replacing>,
) -> usize {
    let upload = Upload { peer, folder, transfers, run, replacing, putting: Lane::new(FILES_AT_ONCE) };
    let each = paths.iter().enumerate().map(|(part, path)| upload.path(path, part));
    join_all(each).await.into_iter().filter(|sent| *sent).count()
}

struct Upload<'a> {
    peer: &'a Peer,
    folder: &'a str,
    transfers: &'a Transfers,
    run: Option<&'a WorkRun>,
    replacing: Option<&'a Replacing>,
    putting: Lane,
}

impl Upload<'_> {
    fn stop(&self) -> Option<&Stop> {
        self.run.map(WorkRun::stop)
    }

    fn why(&self) -> Option<&'static str> {
        is_stopped(self.stop()).then_some(STOPPED)
    }

    fn part(&self, part: usize, done: u64, size: u64) {
        if let Some(run) = self.run {
            run.part(part, done, size);
        }
    }

    async fn path(&self, path: &Path, part: usize) -> bool {
        match std::fs::metadata(path) {
            Ok(at) if at.is_file() => self.file(path, at.len(), part).await,
            Ok(at) if at.is_dir() => self.folder(path, part).await,
            _ => false,
        }
    }

    /// The end of a replace: `there` is where `path` landed.
    async fn arrived(&self, path: &Path, there: &str) {
        let name = name_of(path);
        let Some(replacing) = self.replacing.filter(|replacing| replacing.has(&text_of(path))) else { return };
        if there.rsplit('/').next() == Some(&name) {
            return;
        }
        let replace = FilesReplace { path: there.to_owned(), name: name.clone() };
        if self.peer.ask_with(replace, RequestOptions::timeout(REPLACE_WAIT)).await.is_err() {
            replacing.keep(&name);
        }
    }

    async fn file(&self, path: &Path, size: u64, part: usize) -> bool {
        self.part(part, 0, size);
        let put = async {
            if is_stopped(self.stop()) {
                return false;
            }
            let job = self.transfers.start(&name_of(path), size, Direction::Out, Some(path));
            let heard = |bytes| {
                job.progress(bytes);
                self.part(part, bytes, size);
            };
            let there = put_file(self.peer, self.folder, path, size, self.stop(), heard).await;
            if let Some(Landed(Some(there))) = &there {
                self.arrived(path, there).await;
            }
            job.finish(there.is_some(), Finish { reason: self.why(), ..Finish::default() });
            there.is_some()
        };
        self.putting.run(put).await
    }

    async fn folder(&self, path: &Path, part: usize) -> bool {
        let name = name_of(path);
        let root = path.to_owned();
        let Ok(Ok(items)) = spawn_blocking(move || walk_local(&root)).await else {
            // Something in it can't be read here, so it could not go whole.
            let job = self.transfers.start(&name, 0, Direction::Out, Some(path));
            job.finish(false, Finish { reason: Some(UNREADABLE), ..Finish::default() });
            return false;
        };
        let total = items.iter().map(|item| item.size).sum();
        let job = self.transfers.start(&name, total, Direction::Out, Some(path));
        self.part(part, 0, total);
        // Folders first, one at a time, so each exists before anything goes into it.
        let mut made = HashMap::new();
        let folders = self.make_folders(&name, &items, &mut made).await.is_ok();
        let sum = Arc::new(ProgressSum::default());
        let files = items.iter().filter(|item| !item.dir).enumerate().map(|(i, item)| {
            let (made, job, sum) = (&made, &job, &sum);
            async move {
                let Some(parent) = made.get(item.parent()) else { return false };
                let heard = |bytes| {
                    let done = sum.update(i, bytes);
                    job.progress(done);
                    self.part(part, done, total);
                };
                let put = async {
                    let sent = put_file(self.peer, parent, &item.path, item.size, self.stop(), heard).await;
                    sum.settle(i, item.size);
                    sent.is_some()
                };
                self.putting.run(put).await
            }
        });
        let sent = join_all(files).await.into_iter().all(|sent| sent);
        let ok = folders && sent;
        if let Some(there) = made.get("").filter(|_| ok) {
            self.arrived(path, there).await;
        }
        job.finish(ok, Finish { done: Some(sum.settled()), reason: self.why(), path: None });
        ok
    }

    /// Makes the folder and those in it on the phone: `made` has where each is, by its path in the folder.
    async fn make_folders(&self, name: &str, items: &[Item], made: &mut HashMap<String, String>) -> Result<(), Refused> {
        made.insert(String::new(), new_folder(self.peer, self.folder, name).await?);
        for item in items.iter().filter(|item| item.dir) {
            if is_stopped(self.stop()) {
                return Err(Refused { code: "failed".into(), msg: "Stopped".into() });
            }
            let there = ensure_folder(self.peer, &made[item.parent()], item.name()).await?;
            made.insert(item.rel.clone(), there);
        }
        Ok(())
    }
}

/// A phone folder for `name` inside `parent`; one that is already there is used as is.
async fn ensure_folder(peer: &Peer, parent: &str, name: &str) -> Result<String, Refused> {
    match peer.ask(FilesMkdir { path: parent.to_owned(), name: name.to_owned() }).await {
        Ok(made) => Ok(made.entry.path),
        Err(refused) if refused.code == TAKEN => Ok(format!("{}/{name}", parent.strip_suffix('/').unwrap_or(parent))),
        Err(refused) => Err(refused),
    }
}

/// A new phone folder inside `parent`, called "name (1)" and so on while `name` is taken: two
/// folders are never mixed.
async fn new_folder(peer: &Peer, parent: &str, name: &str) -> Result<String, Refused> {
    let mut i = 0;
    loop {
        let name = if i == 0 { name.to_owned() } else { format!("{name} ({i})") };
        match peer.ask(FilesMkdir { path: parent.to_owned(), name }).await {
            Ok(made) => return Ok(made.entry.path),
            Err(refused) if refused.code != TAKEN || i >= 999 => return Err(refused),
            Err(_) => i += 1,
        }
    }
}

/// A file the phone has whole, and its path there when the phone said.
struct Landed(Option<String>);

/// One file into a phone folder, and where it is there; `None` when it did not get there. The phone
/// answers once the stream ended and the checksum matched.
async fn put_file(
    peer: &Peer,
    folder: &str,
    path: &Path,
    size: u64,
    stop: Option<&Stop>,
    progress: impl FnMut(u64) + Send,
) -> Option<Landed> {
    if is_stopped(stop) {
        return None;
    }
    let file = open_to_send(path).await.ok()?;
    let stream = peer.alloc_stream();
    // The request goes out before the first chunk, so the phone has the file open when bytes arrive.
    // Up to FILES_AT_ONCE files share the link, so each may go that many times slower.
    let wait = Duration::from_millis(120_000 + size / 20 * FILES_AT_ONCE as u64);
    let put = FilesPut { path: folder.to_owned(), name: name_of(path), size, stream };
    let reply = peer.request(FilesPut::T, put, RequestOptions::timeout(wait));
    // The phone deletes the half it has when the stream is cancelled.
    if !send_file(peer, stream, file, stop, progress).await {
        return None;
    }
    // It has all of it and answers once it checked: a Stop from here on only ends the wait.
    tokio::select! {
        biased;
        () = stopped(stop) => None,
        reply = reply => reply.ok().map(|landed| Landed(landed.get::<PhoneEntry>("entry").map(|entry| entry.path))),
    }
}

/// Something in a local folder.
struct Item {
    path: PathBuf,
    /// Its path in the folder, with `/` between names as the phone has it.
    rel: String,
    dir: bool,
    size: u64,
}

impl Item {
    fn parent(&self) -> &str {
        self.rel.rsplit_once('/').map_or("", |(parent, _)| parent)
    }

    fn name(&self) -> &str {
        self.rel.rsplit_once('/').map_or(&self.rel, |(_, name)| name)
    }
}

/// What is under a local folder, folders first so they exist before their files. Links are left out.
fn walk_local(root: &Path) -> io::Result<Vec<Item>> {
    let mut items = Vec::new();
    let mut waiting = vec![(root.to_owned(), String::new())];
    while let Some((dir, prefix)) = waiting.pop() {
        for entry in std::fs::read_dir(dir)? {
            let entry = entry?;
            let (kind, name) = (entry.file_type()?, entry.file_name());
            if name == ".DS_Store" || !(kind.is_dir() || kind.is_file()) {
                continue;
            }
            let rel = format!("{prefix}{}", name.to_string_lossy());
            if kind.is_dir() {
                waiting.push((entry.path(), format!("{rel}/")));
            }
            let size = if kind.is_file() { entry.metadata()?.len() } else { 0 };
            items.push(Item { path: entry.path(), rel, dir: kind.is_dir(), size });
        }
    }
    Ok(items)
}

#[cfg(test)]
mod tests;
