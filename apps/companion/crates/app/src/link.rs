//! The way from the windows to the engine, and the newest state on its way back.

use std::sync::{Arc, Mutex, MutexGuard, OnceLock, PoisonError};

use calm_host::{HostHandle, Line, ShellEvent};
use calm_types::{Action, Host, Snapshot, WindowKind};

use crate::frames::CameraFrames;

pub fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The engine, for the parts that are made before it is. What is sent to it earlier waits for it.
#[derive(Clone)]
pub struct Link(Arc<OnceLock<Arc<HostHandle>>>, CameraFrames, Line);

impl Link {
    pub fn new(line: Line) -> Self {
        Self(Arc::default(), CameraFrames::default(), line)
    }

    pub fn join(&self, host: Arc<HostHandle>) {
        assert!(self.0.set(host).is_ok(), "one engine a run");
    }

    /// The engine, waited for: its first state can be here a moment before it is.
    pub fn wait(&self) -> &Arc<HostHandle> {
        self.0.wait()
    }

    pub fn host(&self) -> Option<&Arc<HostHandle>> {
        self.0.get()
    }

    pub fn camera(&self) -> &CameraFrames {
        &self.1
    }

    pub fn tell(&self, event: ShellEvent) {
        self.2.tell(event);
    }

    /// The engine puts everything away, then says `HostEvent::Quit`. False when it is not there yet: the app can
    /// go at once then.
    pub fn quit(&self) -> bool {
        self.tell(ShellEvent::Quit);
        self.0.get().is_some()
    }
}

impl Host for Link {
    fn act(&self, from: WindowKind, action: Action) {
        let action = match action {
            Action::MediaSinks(sinks) if from == WindowKind::Camera => Action::MediaSinks(self.1.tap(sinks)),
            action => action,
        };
        self.2.act(from, action);
    }
}

/// The newest state the engine sent. A busy phone makes many a second; the windows only ever take the last.
#[derive(Default)]
pub struct Newest(Mutex<Option<Arc<Snapshot>>>);

impl Newest {
    /// True when none was waiting, so the windows must be told to take it.
    pub fn put(&self, state: Arc<Snapshot>) -> bool {
        lock(&self.0).replace(state).is_none()
    }

    pub fn take(&self) -> Option<Arc<Snapshot>> {
        lock(&self.0).take()
    }
}
