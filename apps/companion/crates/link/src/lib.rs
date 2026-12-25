//! Finding phones, pairing, routes and keeping the connection.
//!
//! The host makes one [`Discovery`], one [`PhoneLink`] per paired phone, and a [`PairingAttempt`] or
//! [`QrPairing`] while pairing. Each tells its owner what happened over an unbounded channel. All of
//! it runs on the host's one tokio thread; nothing here holds a lock across an `.await`.

pub mod candidates;
mod dial;
pub mod discovery;
pub mod hosts;
mod http;
pub mod interfaces;
pub mod json_saver;
pub mod link;
pub mod live;
mod mdns;
pub mod netwatch;
pub mod pairing;
mod process;
pub mod qr_pairing;
pub mod race;
pub mod relay_auth;
pub mod store;
pub mod sweep;
pub mod tailscale;
#[cfg(test)]
mod testing;
mod timer;
pub mod tsapi;
pub mod usb;

use std::sync::{Mutex, MutexGuard, PoisonError};
use std::time::{SystemTime, UNIX_EPOCH};

use calm_types::Millis;

pub use self::discovery::{Discovery, DiscoveryEvent, Refresh};
pub use self::hosts::LocalNet;
pub use self::json_saver::JsonSaver;
pub use self::link::{Computer, LinkEvent, LinkEvents, LinkHooks, PhoneLink, RelayLocal};
pub use self::netwatch::{NetEvent, NetWatch};
pub use self::pairing::{PairingAttempt, PairingEvent, PairingEvents, PairingTarget};
pub use self::qr_pairing::{QrEvent, QrEvents, QrPairing};
pub use self::relay_auth::{RelayAuth, RelayAuthEvent, Sealer};
pub use self::store::{PairedPhone, Store};

pub(crate) fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The wall clock, in Unix milliseconds.
pub(crate) fn now_ms() -> Millis {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |since| since.as_millis() as Millis)
}
