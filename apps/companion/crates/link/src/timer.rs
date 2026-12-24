//! A task that ends when its handle is dropped or replaced.

use std::time::Duration;

use tokio::task::JoinHandle;

pub(crate) struct Task(JoinHandle<()>);

impl Task {
    pub fn spawn(work: impl Future<Output = ()> + Send + 'static) -> Self {
        Self(tokio::spawn(work))
    }

    /// Runs `then` once `wait` has passed. A timer that fires may replace or drop its own handle:
    /// `then` is not async, so it always runs to its end.
    pub fn after(wait: Duration, then: impl FnOnce() + Send + 'static) -> Self {
        Self::spawn(async move {
            tokio::time::sleep(wait).await;
            then();
        })
    }
}

impl Drop for Task {
    fn drop(&mut self) {
        self.0.abort();
    }
}
