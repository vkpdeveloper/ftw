//! Phone files and folders (the `files.*` messages) to this computer.
//!
//! Folders go as one transfer each, so a big folder is one progress row. A few files move at once,
//! so small files do not each wait a round trip. A [`WorkRun`], when given, follows the whole batch
//! and stops it: the files on their way are cancelled and those still waiting never start.
//! [`crate::upload`] is the other way.

use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::{Peer, RequestOptions};
use calm_types::bridge::Direction;
use calm_types::protocol::PhoneEntry;
use calm_types::requests::FilesList;
use futures_util::future::{join_all, try_join_all};
use serde_json::json;

use crate::lock;
use crate::names::{Taken, free_path, name_of, segment};
use crate::pool::{Lane, ProgressSum};
use crate::receive::{Trash, ask_file, receive_exactly, receive_to, take_place};
use crate::stop::{Stop, is_stopped};
use crate::transfers::{Finish, STOPPED, Transfers};
use crate::work::WorkRun;

pub(crate) const FILES_AT_ONCE: usize = 4;
const LISTS_AT_ONCE: usize = 4;
const LIST_WAIT: Duration = Duration::from_secs(60);

/// How many files and listings go at once, shared by everything that is one piece of work.
#[derive(Clone, Debug)]
pub struct Lanes {
    pub(crate) fetching: Lane,
    listing: Lane,
}

impl Default for Lanes {
    fn default() -> Self {
        Self::new()
    }
}

impl Lanes {
    pub fn new() -> Self {
        Self { fetching: Lane::new(FILES_AT_ONCE), listing: Lane::new(LISTS_AT_ONCE) }
    }
}

/// Something in a phone folder, with its path relative to that folder.
struct Found {
    entry: PhoneEntry,
    rel: PathBuf,
}

/// One walk through a phone folder.
struct Walk<'a> {
    peer: &'a Peer,
    listing: &'a Lane,
    stop: Option<&'a Stop>,
    /// Once one listing fails, the rest of the walk stops asking.
    failed: AtomicBool,
}

impl Walk<'_> {
    async fn list(&self, path: String) -> Option<Vec<PhoneEntry>> {
        let ask = async {
            if self.failed.load(Ordering::Relaxed) || is_stopped(self.stop) {
                return None;
            }
            let listed = self.peer.ask_with(FilesList { path }, RequestOptions::timeout(LIST_WAIT)).await;
            if listed.is_err() {
                self.failed.store(true, Ordering::Relaxed);
            }
            listed.ok().map(|listing| listing.entries)
        };
        self.listing.run(ask).await
    }

    /// Everything under `folder` in listing order; a folder comes before what is in it.
    async fn walk(&self, folder: String, prefix: &Path) -> Option<Vec<Found>> {
        let entries = self.list(folder).await?;
        let parts = entries.into_iter().map(|entry| async move {
            let rel = prefix.join(segment(&entry.name));
            let inside = if entry.dir { Box::pin(self.walk(entry.path.clone(), &rel)).await? } else { Vec::new() };
            let mut all = vec![Found { entry, rel }];
            all.extend(inside);
            Some(all)
        });
        let parts = try_join_all(parts.map(|part| async { part.await.ok_or(()) })).await.ok()?;
        Some(parts.into_iter().flatten().collect())
    }
}

/// How a folder came.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct FolderCame {
    pub ok: bool,
    /// The bytes of what is over, arrived or not.
    pub done: u64,
    /// Why it did not come whole, when this computer is to blame.
    pub reason: Option<&'static str>,
}

/// A phone folder to `target`, which is made. `counted` hears its size once everything in it is
/// listed, before the first byte. What did not come leaves the rest in place.
pub async fn fetch_folder(
    peer: &Peer,
    path: &str,
    target: &Path,
    lanes: &Lanes,
    stop: Option<&Stop>,
    counted: impl FnOnce(u64) + Send,
    progress: impl Fn(u64) + Send + Sync + 'static,
) -> FolderCame {
    let walk = Walk { peer, listing: &lanes.listing, stop, failed: AtomicBool::new(false) };
    let all = walk.walk(path.to_owned(), Path::new("")).await;
    if is_stopped(stop) {
        return FolderCame::default();
    }
    counted(all.iter().flatten().map(|found| found.entry.size).sum());
    let Some(all) = all else { return FolderCame::default() };
    if !make_folder(target) {
        return FolderCame { reason: Some("this computer could not save it"), ..FolderCame::default() };
    }
    let sum = Arc::new(ProgressSum::default());
    let progress = Arc::new(progress);
    let mut taken = Taken::default();
    let each = all.into_iter().enumerate().map(|(i, Found { entry, rel })| {
        let wanted = target.join(rel);
        let holder = wanted.parent().unwrap_or(target).to_owned();
        let dest = if entry.dir { wanted } else { taken.claim(&holder, &name_of(&wanted), |name| holder.join(name)) };
        let (sum, progress) = (sum.clone(), progress.clone());
        async move {
            // An empty folder is part of it too; one with files in it is made with them.
            if entry.dir {
                return make_folder(&dest);
            }
            let bring = async {
                if is_stopped(stop) {
                    return false;
                }
                let hears = sum.clone();
                let heard = move |bytes| progress(hears.update(i, bytes));
                let ok = make_folder(&holder) && fetch_to(peer, &entry.path, &dest, false, stop, heard).await;
                sum.settle(i, entry.size);
                ok
            };
            lanes.fetching.run(bring).await
        }
    });
    let came = join_all(each).await;
    FolderCame { ok: came.into_iter().all(|ok| ok), done: sum.settled(), reason: None }
}

fn make_folder(path: &Path) -> bool {
    std::fs::create_dir_all(path).is_ok()
}

/// One phone file to `target`; `exact`: with no .part file beside it.
async fn fetch_to(
    peer: &Peer,
    path: &str,
    target: &Path,
    exact: bool,
    stop: Option<&Stop>,
    progress: impl FnMut(u64) + Send + 'static,
) -> bool {
    if is_stopped(stop) {
        return false;
    }
    let Ok(offer) = ask_file(peer, "files.get", json!({ "path": path })).await else { return false };
    if exact { receive_exactly(peer, &offer, target, stop, progress).await } else { receive_to(peer, &offer, target, stop, progress).await }
}

/// What takes the place of something with its name.
#[derive(Debug, Default)]
pub struct Replacing {
    /// Paths, on the side they come from, of those that do.
    paths: HashSet<String>,
    /// Names of those that arrived but could not take the place, so both are there.
    kept: Mutex<Vec<String>>,
}

impl Replacing {
    pub fn new(paths: impl IntoIterator<Item = String>) -> Self {
        Self { paths: paths.into_iter().collect(), kept: Mutex::default() }
    }

    pub(crate) fn has(&self, path: &str) -> bool {
        self.paths.contains(path)
    }

    pub(crate) fn keep(&self, name: &str) {
        lock(&self.kept).push(name.to_owned());
    }

    pub fn kept(&self) -> Vec<String> {
        lock(&self.kept).clone()
    }

    /// For the pill, once one could not take the place.
    pub fn note(&self) -> Option<String> {
        match lock(&self.kept).len() {
            0 => None,
            1 => Some("next to the old one, which could not be replaced".into()),
            count => Some(format!("{count} are next to the old ones, which could not be replaced")),
        }
    }
}

/// How [`save_entry`] saves.
#[derive(Default)]
pub struct Saving<'a> {
    /// The lanes of the batch it is part of.
    pub lanes: Lanes,
    pub run: Option<&'a WorkRun>,
    /// Which part of `run` it is.
    pub part: usize,
    /// Only the target itself is written (see [`receive_exactly`]).
    pub exact: bool,
    /// Once whole, it takes the place of what is at this path.
    pub replace: Option<(PathBuf, &'a Replacing, &'a Trash)>,
}

/// One phone file or folder to `target`, as a row in the transfers list. Where it is then, or
/// `None` when it did not arrive whole.
pub async fn save_entry(peer: &Peer, entry: &PhoneEntry, target: &Path, transfers: &Transfers, saving: Saving<'_>) -> Option<PathBuf> {
    let Saving { lanes, run, part, exact, replace } = saving;
    let stop = run.map(WorkRun::stop);
    let name = name_of(replace.as_ref().map_or(target, |(wanted, ..)| wanted));
    let settle = async {
        let (wanted, replacing, trash) = replace?;
        if take_place(target, &wanted, trash).await {
            return Some(wanted);
        }
        replacing.keep(&entry.name);
        None
    };
    let (job, ok, done, reason) = if entry.dir {
        let row = Arc::new(Mutex::new(None));
        let (counting, moving, run) = (row.clone(), row.clone(), run.cloned());
        let counted = |size| {
            *lock(&counting) = Some((transfers.start(&name, size, Direction::In, Some(target)), size));
        };
        let progress = move |done| {
            let Some((job, size)) = lock(&moving).clone() else { return };
            job.progress(done);
            if let Some(run) = &run {
                run.part(part, done, size);
            }
        };
        let came = fetch_folder(peer, &entry.path, target, &lanes, stop, counted, progress).await;
        let (job, _) = lock(&row).take()?;
        (job, came.ok, Some(came.done), came.reason)
    } else {
        let bring = async {
            if is_stopped(stop) {
                return None;
            }
            let job = transfers.start(&name, entry.size, Direction::In, Some(target));
            let (moving, run, size) = (job.clone(), run.cloned(), entry.size);
            let heard = move |bytes| {
                moving.progress(bytes);
                if let Some(run) = &run {
                    run.part(part, bytes, size);
                }
            };
            let ok = fetch_to(peer, &entry.path, target, exact, stop, heard).await;
            Some((job, ok, None, None))
        };
        lanes.fetching.run(bring).await?
    };
    let moved = if ok { settle.await } else { None };
    let reason = reason.or_else(|| is_stopped(stop).then_some(STOPPED));
    job.finish(ok, Finish { done, reason, path: moved.clone() });
    ok.then(|| moved.unwrap_or_else(|| target.to_owned()))
}

/// Phone files and folders into the save folder (Settings > This computer > Save to). Where those
/// that arrived whole are. One that replaces comes in under a free name and takes the old one's
/// place once it is whole; the old one goes to the Trash.
pub async fn download_all(
    peer: &Peer,
    entries: &[PhoneEntry],
    transfers: &Transfers,
    run: Option<&WorkRun>,
    replacing: Option<(&Replacing, &Trash)>,
) -> Vec<PathBuf> {
    let dir = transfers.folder().dir();
    let lanes = Lanes::new();
    // Picked up front: a file still in flight is not on disk yet, so free_path alone would hand its name out twice.
    let mut taken = Taken::default();
    let targets: Vec<_> = entries.iter().map(|entry| taken.claim(&dir, &segment(&entry.name), |name| free_path(&dir, name))).collect();
    if let Some(run) = run {
        for (i, entry) in entries.iter().enumerate().filter(|(_, entry)| !entry.dir) {
            run.part(i, 0, entry.size);
        }
    }
    let each = entries.iter().zip(&targets).enumerate().map(|(part, (entry, target))| {
        let wanted = dir.join(segment(&entry.name));
        let replace = replacing.filter(|(replacing, _)| replacing.has(&entry.path) && *target != wanted);
        let replace = replace.map(|(replacing, trash)| (wanted, replacing, trash));
        save_entry(peer, entry, target, transfers, Saving { lanes: lanes.clone(), run, part, exact: false, replace })
    });
    join_all(each).await.into_iter().flatten().collect()
}

/// One phone file or folder into the save folder; where it landed, or `None` when it didn't arrive whole.
pub async fn download_entry(peer: &Peer, entry: &PhoneEntry, transfers: &Transfers) -> Option<PathBuf> {
    download_all(peer, std::slice::from_ref(entry), transfers, None, None).await.pop()
}

#[cfg(test)]
mod tests;
