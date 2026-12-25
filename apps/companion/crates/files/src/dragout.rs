//! Dragging phone files out before they are here. The drag promises its files: the app they are
//! dropped on says where each goes, and CalmOS writes it there straight from the phone, whatever its
//! size and folders whole. The drag itself is Rune's `drag_out`; this is the rest of it.

use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::Peer;
use calm_types::bridge::{DragOutEnd, WorkKind};
use calm_types::protocol::PhoneEntry;
use tokio::time::sleep;

use crate::lock;
use crate::names::{name_of, text_of};
use crate::phonefiles::{Lanes, Saving, save_entry};
use crate::transfers::Transfers;
use crate::work::{Ended, WorkList, WorkRun};

/// With nothing on its way for this long, a drop that asked for only some of its files is over.
const QUIET: Duration = Duration::from_secs(2);

/// The files of one drag, as they are asked for: any number at once and in any order, all one piece
/// of work. A clone is the same drag.
#[derive(Clone)]
pub struct DropWork(Arc<Inner>);

struct Inner {
    entries: Vec<PhoneEntry>,
    peer: Peer,
    transfers: Transfers,
    work: WorkList,
    lanes: Lanes,
    why: Box<dyn Fn() -> String + Send + Sync>,
    state: Mutex<State>,
}

#[derive(Default)]
struct State {
    run: Option<WorkRun>,
    going: usize,
    landed: Vec<PathBuf>,
    failed: usize,
}

impl DropWork {
    /// `why` words what kept a file from coming.
    pub fn new(
        entries: Vec<PhoneEntry>,
        peer: Peer,
        transfers: Transfers,
        work: WorkList,
        why: impl Fn() -> String + Send + Sync + 'static,
    ) -> Self {
        Self(Arc::new(Inner { entries, peer, transfers, work, lanes: Lanes::new(), why: Box::new(why), state: Mutex::default() }))
    }

    /// Writes entry `index` to exactly `target`, and nothing beside it: macOS lets CalmOS write only the
    /// path it gave. The pill comes with the first of the drop.
    pub async fn write(&self, index: usize, target: &Path) -> bool {
        let Inner { entries, peer, transfers, lanes, .. } = &*self.0;
        let Some(entry) = entries.get(index) else { return false };
        let run = self.begin(target);
        let saving = Saving { lanes: lanes.clone(), run: Some(&run), part: index, exact: true, replace: None };
        let landed = save_entry(peer, entry, target, transfers, saving).await;
        let (over, quiet) = {
            let mut state = lock(&self.0.state);
            state.going -= 1;
            match &landed {
                Some(path) => state.landed.push(path.clone()),
                None => state.failed += 1,
            }
            (state.landed.len() + state.failed >= entries.len(), state.going == 0)
        };
        if over {
            self.end(&run);
        } else if quiet {
            let drop = self.clone();
            tokio::spawn(async move {
                sleep(QUIET).await;
                let quiet = lock(&drop.0.state).going == 0;
                if quiet {
                    drop.end(&run);
                }
            });
        }
        landed.is_some()
    }

    fn begin(&self, target: &Path) -> WorkRun {
        let mut state = lock(&self.0.state);
        state.going += 1;
        if let Some(run) = &state.run {
            return run.clone();
        }
        let entries = &self.0.entries;
        let names: Vec<_> = entries.iter().map(|entry| entry.name.clone()).collect();
        let run = self.0.work.start(WorkKind::Download, &names, target.parent().map(name_of));
        for (i, entry) in entries.iter().enumerate().filter(|(_, entry)| !entry.dir) {
            run.part(i, 0, entry.size);
        }
        state.run = Some(run.clone());
        run
    }

    fn end(&self, run: &WorkRun) {
        let State { landed, failed, .. } = {
            let mut state = lock(&self.0.state);
            if state.run.as_ref().is_none_or(|now| now.id() != run.id()) {
                return;
            }
            let going = state.going;
            std::mem::replace(&mut *state, State { going, ..State::default() })
        };
        let path = landed.first().map(|path| text_of(path));
        run.end(Ended { failed: Some(failed), path, ..Ended::new(failed == 0, (self.0.why)()) });
    }
}

/// What became of the drag: `inside` is a drop on one of CalmOS's own windows.
pub fn drag_end(dropped: bool, inside: bool) -> DragOutEnd {
    match (inside, dropped) {
        (true, _) => DragOutEnd::Inside,
        (false, true) => DragOutEnd::Dropped,
        (false, false) => DragOutEnd::Nowhere,
    }
}

#[cfg(test)]
mod tests;
