use std::sync::Arc;

use tokio::sync::watch;

/// Ends a piece of work by hand: whoever does the work holds one, and looks or waits.
#[derive(Clone, Debug)]
pub struct Stop(Arc<watch::Sender<bool>>);

impl Default for Stop {
    fn default() -> Self {
        Self(Arc::new(watch::Sender::new(false)))
    }
}

impl Stop {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn stop(&self) {
        self.0.send_replace(true);
    }

    pub fn is_stopped(&self) -> bool {
        *self.0.borrow()
    }

    /// Resolves once stopped, at once when it is already.
    pub fn stopped(&self) -> impl Future<Output = ()> + Send + use<> {
        let held = self.clone();
        async move {
            let mut news = held.0.subscribe();
            // `held` keeps the sender, so this ends only with a stop.
            let _ = news.wait_for(|stopped| *stopped).await;
        }
    }
}

/// Whether `stop` was given and says so.
pub(crate) fn is_stopped(stop: Option<&Stop>) -> bool {
    stop.is_some_and(Stop::is_stopped)
}

/// Resolves once `stop` says so; never without one.
pub(crate) async fn stopped(stop: Option<&Stop>) {
    match stop {
        Some(stop) => stop.stopped().await,
        None => std::future::pending().await,
    }
}
