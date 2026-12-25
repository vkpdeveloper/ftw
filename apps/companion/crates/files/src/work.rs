//! The copies, downloads and uploads under way, newest first, and for a few seconds how each
//! ended. Kept here rather than in a page, so a copy started on Photos still shows its end on any
//! page, and once only.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::bridge::{FileWork, WorkKind, WorkState};
use tokio::time::{Instant, sleep};

use crate::stop::Stop;
use crate::{Changed, lock, new_id};

/// How long the pill keeps showing how something ended.
const DONE: Duration = Duration::from_millis(4_000);
const DONE_SHOW: Duration = Duration::from_millis(7_000);
const FAILED: Duration = Duration::from_millis(6_000);
const STOPPED: Duration = Duration::from_millis(1_500);
/// Progress reaches the windows at most this often.
const TELL: Duration = Duration::from_millis(100);

/// How a piece of work ended.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Ended {
    pub ok: bool,
    /// With several, how many did not make it.
    pub failed: Option<usize>,
    pub reason: Option<String>,
    pub note: Option<String>,
    pub path: Option<String>,
}

impl Ended {
    /// It worked, or did not for `reason`.
    pub fn new(ok: bool, reason: impl Into<String>) -> Self {
        Self { ok, reason: (!ok).then(|| reason.into()), ..Self::default() }
    }
}

/// Shared: a clone is the same list.
#[derive(Clone)]
pub struct WorkList(Arc<Inner>);

struct Inner {
    state: Mutex<State>,
    changed: Changed,
    ended: Box<dyn Fn(&FileWork) + Send + Sync>,
}

#[derive(Default)]
struct State {
    /// Newest first.
    rows: Vec<FileWork>,
    stops: HashMap<String, Stop>,
}

impl State {
    fn running(&mut self, id: &str) -> Option<&mut FileWork> {
        self.rows.iter_mut().find(|row| row.id == id && row.state == WorkState::Running)
    }
}

impl WorkList {
    /// `changed` runs after each change; `ended` hears how each piece of work ended, once.
    pub fn new(changed: Changed, ended: impl Fn(&FileWork) + Send + Sync + 'static) -> Self {
        Self(Arc::new(Inner { state: Mutex::default(), changed, ended: Box::new(ended) }))
    }

    pub fn list(&self) -> Vec<FileWork> {
        lock(&self.0.state).rows.clone()
    }

    pub fn running(&self) -> bool {
        lock(&self.0.state).rows.iter().any(|row| row.state == WorkState::Running)
    }

    pub fn start(&self, kind: WorkKind, names: &[String], to: Option<String>) -> WorkRun {
        let stop = Stop::new();
        let id = new_id();
        let row = FileWork {
            id: id.clone(),
            kind,
            name: names.first().cloned().unwrap_or_default(),
            count: names.len(),
            progress: 0.0,
            state: WorkState::Running,
            failed: None,
            reason: None,
            note: None,
            path: None,
            to,
        };
        {
            let mut state = lock(&self.0.state);
            // The clipboard holds one copy: a slow one still on its way must not land on top of what
            // was copied after it. And how something earlier ended makes room for what was just asked.
            let keep = |row: &FileWork| row.state == WorkState::Running && !(kind == WorkKind::Copy && row.kind == WorkKind::Copy);
            let State { rows, stops } = &mut *state;
            for gone in rows.extract_if(.., |row| !keep(row)) {
                if let Some(stop) = stops.remove(&gone.id) {
                    stop.stop();
                }
            }
            rows.insert(0, row);
            stops.insert(id.clone(), stop.clone());
        }
        (self.0.changed)();
        WorkRun(Arc::new(Run { id, kind, stop, list: self.clone(), told: Mutex::new(Instant::now()), parts: Mutex::default() }))
    }

    /// Stops it at once; the half that came is deleted by whoever moves it.
    pub fn stop(&self, id: &str) {
        let stop = {
            let mut state = lock(&self.0.state);
            let Some(row) = state.running(id) else { return };
            row.state = WorkState::Stopped;
            state.stops.remove(id)
        };
        (self.0.changed)();
        self.leave(id, STOPPED);
        if let Some(stop) = stop {
            stop.stop();
        }
    }

    /// Takes a row that ended off the list before its time.
    pub fn dismiss(&self, id: &str) {
        if lock(&self.0.state).running(id).is_none() {
            self.drop_row(id);
        }
    }

    fn leave(&self, id: &str, after: Duration) {
        let (list, id) = (self.clone(), id.to_owned());
        tokio::spawn(async move {
            sleep(after).await;
            list.drop_row(&id);
        });
    }

    fn drop_row(&self, id: &str) {
        let gone = {
            let mut state = lock(&self.0.state);
            if let Some(stop) = state.stops.remove(id) {
                stop.stop();
            }
            let before = state.rows.len();
            state.rows.retain(|row| row.id != id);
            state.rows.len() < before
        };
        if gone {
            (self.0.changed)();
        }
    }
}

/// One piece of work while it runs. A clone is the same one.
#[derive(Clone)]
pub struct WorkRun(Arc<Run>);

struct Run {
    id: String,
    kind: WorkKind,
    stop: Stop,
    list: WorkList,
    /// When progress last reached the windows.
    told: Mutex<Instant>,
    parts: Mutex<Parts>,
}

#[derive(Default)]
struct Parts {
    /// What each part has, and its size.
    each: HashMap<usize, (u64, u64)>,
    done: u64,
    size: u64,
}

impl WorkRun {
    pub fn id(&self) -> &str {
        &self.0.id
    }

    /// Stopped when the person presses Stop, or a newer copy takes this one's place.
    pub fn stop(&self) -> &Stop {
        &self.0.stop
    }

    /// 0 to 1. It never goes back, though a folder's size joins the total only once it is counted.
    pub fn progress(&self, fraction: f64) {
        let run = &self.0;
        match lock(&run.list.0.state).running(&run.id) {
            Some(row) if fraction > row.progress => row.progress = fraction.min(1.0),
            _ => return,
        }
        {
            let mut told = lock(&run.told);
            if told.elapsed() < TELL {
                return;
            }
            *told = Instant::now();
        }
        (run.list.0.changed)();
    }

    /// Part `index` has `done` of its `size` bytes; the whole is every part's bytes together.
    pub fn part(&self, index: usize, done: u64, size: u64) {
        let fraction = {
            let mut parts = lock(&self.0.parts);
            let (done_before, size_before) = parts.each.insert(index, (done, size)).unwrap_or_default();
            parts.done = parts.done - done_before + done;
            parts.size = parts.size - size_before + size;
            if parts.size == 0 {
                return;
            }
            parts.done as f64 / parts.size as f64
        };
        self.progress(fraction);
    }

    pub fn end(&self, Ended { ok, failed, reason, note, path }: Ended) {
        let run = &self.0;
        // What the computer opened shows by itself.
        let shows = !(ok && run.kind == WorkKind::Open);
        let work = {
            let mut state = lock(&run.list.0.state);
            let Some(row) = state.running(&run.id) else { return };
            row.state = if ok { WorkState::Done } else { WorkState::Failed };
            if ok {
                row.progress = 1.0;
            }
            (row.failed, row.reason, row.note, row.path) = (failed, reason, note, path);
            row.clone()
        };
        if !shows {
            return run.list.drop_row(&run.id);
        }
        (run.list.0.changed)();
        run.list.leave(
            &run.id,
            if !ok {
                FAILED
            } else if work.path.is_some() {
                DONE_SHOW
            } else {
                DONE
            },
        );
        (run.list.0.ended)(&work);
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicUsize, Ordering};

    use calm_logic::filework::{shown_work, work_notice, work_words};
    use tokio::time::advance;

    use super::*;

    type Heard = (WorkList, Arc<AtomicUsize>, Arc<Mutex<Vec<FileWork>>>);

    fn heard() -> Heard {
        let (told, ended) = (Arc::new(AtomicUsize::new(0)), Arc::new(Mutex::new(Vec::new())));
        let (count, keep) = (told.clone(), ended.clone());
        let changed = Arc::new(move || {
            count.fetch_add(1, Ordering::Relaxed);
        });
        (WorkList::new(changed, move |work| lock(&keep).push(work.clone())), told, ended)
    }

    fn names(names: &[&str]) -> Vec<String> {
        names.iter().map(|name| (*name).to_owned()).collect()
    }

    fn line(work: &FileWork) -> String {
        let words = work_words(work);
        [words.before, words.name, words.after].into_iter().filter(|part| !part.is_empty()).collect::<Vec<_>>().join(" ")
    }

    fn ok() -> Ended {
        Ended { ok: true, ..Default::default() }
    }

    #[tokio::test(start_paused = true)]
    async fn a_copy_shows_the_moment_it_starts_moves_and_says_when_it_is_done() {
        let (list, told, ended) = heard();
        let run = list.start(WorkKind::Copy, &names(&["IMG_1.jpg"]), None);
        assert_eq!((told.load(Ordering::Relaxed), line(&list.list()[0]).as_str()), (1, "Copying IMG_1.jpg"));
        advance(Duration::from_millis(200)).await;
        run.part(0, 45, 100);
        assert_eq!((told.load(Ordering::Relaxed), list.list()[0].progress), (2, 0.45));
        run.end(ok());
        assert_eq!(line(&list.list()[0]), "Copied IMG_1.jpg ready to paste");
        assert_eq!(work_notice(&lock(&ended)[0]).unwrap().title, "Copied IMG_1.jpg");
        assert_eq!(lock(&ended).len(), 1);
        sleep(DONE + TELL).await;
        assert_eq!(list.list(), []);
    }

    #[tokio::test(start_paused = true)]
    async fn progress_reaches_the_windows_ten_times_a_second_at_most_and_never_goes_back() {
        let (list, told, _) = heard();
        let run = list.start(WorkKind::Download, &names(&["a", "b"]), Some("Downloads".into()));
        told.store(0, Ordering::Relaxed);
        for i in 1..=1000 {
            advance(Duration::from_millis(1)).await;
            run.part(0, i, 1000);
        }
        assert_eq!(told.load(Ordering::Relaxed), 10);
        // A folder's size joins the total late.
        advance(Duration::from_secs(1)).await;
        run.part(1, 0, 9000);
        assert_eq!(list.list()[0].progress, 1.0);
    }

    #[tokio::test]
    async fn a_newer_copy_takes_over_so_an_older_one_can_not_land_on_the_clipboard_after_it() {
        let (list, ..) = heard();
        let slow = list.start(WorkKind::Copy, &names(&["big.mp4"]), None);
        let other = list.start(WorkKind::Download, &names(&["c.zip"]), Some("Downloads".into()));
        let quick = list.start(WorkKind::Copy, &names(&["small.jpg"]), None);
        assert!(slow.stop().is_stopped() && !other.stop().is_stopped());
        slow.end(ok());
        quick.end(ok());
        let rows = list.list();
        assert_eq!(
            rows.iter().map(|w| (w.name.as_str(), w.state)).collect::<Vec<_>>(),
            [("small.jpg", WorkState::Done), ("c.zip", WorkState::Running)]
        );
        assert_eq!(shown_work(&rows).unwrap().name, "small.jpg");
        // What was just asked for takes the place of how something earlier ended.
        list.start(WorkKind::Upload, &names(&["b"]), None);
        assert_eq!(list.list().iter().map(|w| w.name.as_str()).collect::<Vec<_>>(), ["b", "c.zip"]);
    }

    #[tokio::test]
    async fn stop_shows_at_once_and_what_it_answers_later_changes_nothing() {
        let (list, _, ended) = heard();
        let run = list.start(WorkKind::Upload, &names(&["a", "b", "c"]), Some("Download".into()));
        list.stop(run.id());
        assert!(run.stop().is_stopped());
        run.end(Ended { failed: Some(3), ..Default::default() });
        assert_eq!(list.list()[0].state, WorkState::Stopped);
        assert!(lock(&ended).is_empty() && !list.running());
        list.dismiss(run.id());
        assert_eq!(list.list(), []);
    }

    #[tokio::test]
    async fn how_it_ended_is_said_in_words() {
        let (list, ..) = heard();
        // Opening leaves no trace when it works.
        list.start(WorkKind::Open, &names(&["a.pdf"]), None).end(ok());
        assert_eq!(list.list(), []);
        list.start(WorkKind::Open, &names(&["b.pdf"]), None).end(Ended::new(false, "The phone is away"));
        assert_eq!(line(&list.list()[0]), "Could not open b.pdf The phone is away");
        let three = || list.start(WorkKind::Download, &names(&["a", "b", "c"]), Some("Downloads".into()));
        three().end(Ended { failed: Some(1), path: Some("/x/a".into()), ..Default::default() });
        assert_eq!(line(&list.list()[0]), "Saved 2 items 1 did not make it");
        three().end(Ended { path: Some("/x/a".into()), ..ok() });
        assert_eq!(line(&list.list()[0]), "Saved 3 items to Downloads");
    }
}
