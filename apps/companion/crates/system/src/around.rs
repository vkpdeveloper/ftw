//! What this crate asks of the app around it: its settings, its phones, and the way to them.

use std::sync::Arc;
use std::time::Duration;

use calm_types::Settings;
use calm_types::bridge::{PathKind, Refused};
use calm_types::protocol::Feature;
use serde_json::Value;

use crate::machine::Boxed;

/// One implementation wires this crate to the app; tests have another. Never called while a lock of this crate is
/// held, so it may take the app's own.
pub trait App: Send + Sync {
    fn settings(&self) -> Arc<Settings>;
    /// Changes settings only this crate decides, and saves them.
    fn edit_settings(&self, edit: Box<dyn FnOnce(&mut Settings) + Send>);
    /// Every feature this build can offer a phone, before [`crate::nearby::Nearby::features`] takes out what is off here.
    fn offers(&self) -> Vec<Feature>;
    /// Something a window shows changed.
    fn changed(&self);
    /// Every paired phone, connected or not.
    fn phones(&self) -> Vec<Phone>;
    /// Sends this computer's hello again: what it offers changed.
    fn say_hello(&self, phone: &str);
    /// The phone is near: dial it now rather than at the next retry.
    fn kick(&self, phone: &str);
    /// A silent notification of the system's own, not one of the app's banners.
    fn notify(&self, title: &str, body: &str);
    /// This computer's fingerprint, which the phone signs into each unlock; "" without a key.
    fn fingerprint(&self) -> String;
    /// Time since the last keyboard or mouse input; `None` when the system does not say.
    fn idle(&self) -> Option<Duration>;
}

/// What the system says about the person's session. The app passes each on to what follows it here.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Power {
    ScreenLocked,
    ScreenUnlocked,
    /// Another person switched in on this computer, or this one came back.
    SessionInactive,
    SessionActive,
    WillSleep,
    DidWake,
}

/// One paired phone as it is now.
#[derive(Clone)]
pub struct Phone {
    pub id: String,
    pub name: String,
    pub session: Option<Session>,
    /// What its hello lists; empty before the first.
    pub features: Vec<Feature>,
    /// How it is connected.
    pub path: Option<PathKind>,
}

impl Phone {
    pub fn offers(&self, feature: Feature) -> bool {
        self.features.contains(&feature)
    }

    pub(crate) fn peer(&self) -> Option<&Arc<dyn Peer>> {
        self.session.as_ref().map(|s| &s.peer)
    }
}

/// One connection to a phone. A new connection has another `id`.
#[derive(Clone)]
pub struct Session {
    pub id: u64,
    pub peer: Arc<dyn Peer>,
}

pub trait Peer: Send + Sync {
    fn request(&self, t: &str, params: Value, timeout: Duration) -> Boxed<Result<Value, Refused>>;
    fn send(&self, message: Value);
    fn reply(&self, id: u64, body: Value);
    fn reply_error(&self, id: u64, code: &str, msg: &str);
}
