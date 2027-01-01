//! Many files at once, but only so many, and one progress figure for all of them.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use tokio::sync::{Semaphore, oneshot};

use crate::lock;

/// Runs at most so many tasks at once; the rest wait their turn in the order they came. The
/// semaphore's queue takes from its front in constant time, however long it is.
#[derive(Clone, Debug)]
pub struct Lane(Arc<Semaphore>);

impl Lane {
    pub fn new(limit: usize) -> Self {
        Self(Arc::new(Semaphore::new(limit)))
    }

    /// `task` starts once it has a place, and gives it back when it ends, panics or is dropped.
    pub async fn run<T>(&self, task: impl Future<Output = T>) -> T {
        let _place = self.0.acquire().await;
        task.await
    }
}

/// A [`Lane`] where the newest goes first, for work that may no longer be wanted when its turn comes.
pub struct NewestFirst(Arc<Mutex<Places>>);

struct Places {
    free: usize,
    /// The newest last.
    waiting: Vec<oneshot::Sender<Place>>,
}

/// Given on when dropped.
struct Place(Arc<Mutex<Places>>);

impl NewestFirst {
    pub fn new(limit: usize) -> Self {
        Self(Arc::new(Mutex::new(Places { free: limit, waiting: Vec::new() })))
    }

    /// `task` starts once it has a place, and gives it back when it ends, panics or is dropped.
    pub async fn run<T>(&self, task: impl Future<Output = T>) -> T {
        let (give, given) = oneshot::channel();
        lock(&self.0).waiting.push(give);
        hand_out(&self.0);
        let _place = given.await;
        task.await
    }
}

impl Drop for Place {
    fn drop(&mut self) {
        lock(&self.0).free += 1;
        hand_out(&self.0);
    }
}

fn hand_out(places: &Arc<Mutex<Places>>) {
    let next = {
        let mut places = lock(places);
        if places.free == 0 {
            return;
        }
        let Some(next) = places.waiting.pop() else { return };
        places.free -= 1;
        next
    };
    // One that gave up waiting hands the place back, and it goes to the next.
    drop(next.send(Place(places.clone())));
}

/// One progress figure for many files moving at once: bytes of finished files plus each one in flight.
#[derive(Debug, Default)]
pub struct ProgressSum(Mutex<Sums>);

#[derive(Debug, Default)]
struct Sums {
    settled: u64,
    live: HashMap<usize, u64>,
    /// The sum of `live`, kept so an update costs the same with any number of files.
    moving: u64,
}

impl ProgressSum {
    /// `file` has `bytes` now; the sum of all.
    pub fn update(&self, file: usize, bytes: u64) -> u64 {
        let mut sums = lock(&self.0);
        let before = sums.live.insert(file, bytes).unwrap_or(0);
        sums.moving = sums.moving - before + bytes;
        sums.settled + sums.moving
    }

    pub fn settle(&self, file: usize, size: u64) {
        let mut sums = lock(&self.0);
        let before = sums.live.remove(&file).unwrap_or(0);
        sums.moving -= before;
        sums.settled += size;
    }

    pub fn settled(&self) -> u64 {
        lock(&self.0).settled
    }
}

#[cfg(test)]
mod tests {
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::time::Duration;

    use futures_util::future::join_all;
    use tokio::time::{sleep, timeout};

    use super::*;

    #[tokio::test(start_paused = true)]
    async fn runs_so_many_at_once_in_the_order_they_came() {
        let lane = Lane::new(3);
        let (running, peak) = (AtomicUsize::new(0), AtomicUsize::new(0));
        let started = Mutex::new(Vec::new());
        let tasks = (0..10).map(|i| {
            let (lane, running, peak, started) = (&lane, &running, &peak, &started);
            lane.run(async move {
                lock(started).push(i);
                peak.fetch_max(running.fetch_add(1, Ordering::Relaxed) + 1, Ordering::Relaxed);
                sleep(Duration::from_millis(5)).await;
                running.fetch_sub(1, Ordering::Relaxed);
                i
            })
        });
        assert_eq!(join_all(tasks).await, (0..10).collect::<Vec<_>>());
        assert_eq!(peak.into_inner(), 3);
        assert_eq!(*lock(&started), (0..10).collect::<Vec<_>>());
    }

    #[tokio::test(start_paused = true)]
    async fn a_place_goes_to_the_newest_that_still_waits() {
        let (lane, started) = (NewestFirst::new(1), Mutex::new(Vec::new()));
        let task = |i| {
            let started = &started;
            lane.run(async move {
                lock(started).push(i);
                sleep(Duration::from_millis(5)).await;
            })
        };
        let gives_up = timeout(Duration::from_millis(1), task(6));
        let (_, gave_up) = tokio::join!(join_all((0..6).map(&task)), gives_up);
        assert!(gave_up.is_err());
        assert_eq!(*lock(&started), [0, 5, 4, 3, 2, 1]);
    }

    #[test]
    fn many_files_are_one_figure() {
        let sum = ProgressSum::default();
        assert_eq!(sum.update(0, 10), 10);
        assert_eq!(sum.update(1, 5), 15);
        assert_eq!(sum.update(0, 20), 25);
        sum.settle(0, 30);
        assert_eq!((sum.settled(), sum.update(1, 6)), (30, 36));
        // A failed file is over too, so the rest does not wait on its bytes.
        sum.settle(1, 50);
        assert_eq!(sum.settled(), 80);
    }
}
