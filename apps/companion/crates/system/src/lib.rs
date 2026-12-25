//! What the companion does to, and learns from, the computer it runs on: the phone as a remote, the walk-away
//! lock, Unlock and sudo with phone, deep mode's app and site blocking, computer time, start at login, and the
//! computer's own key in the system keychain.
//!
//! Everything that would change this computer goes through [`Machine`], and everything the rest of the app knows
//! through [`App`], so tests run against fakes. [`safe`] does the same for the keychain.

pub mod activity;
pub mod around;
pub mod deep;
pub mod identity;
pub mod lowpower;
pub mod machine;
pub mod nearby;
pub mod oldsecrets;
pub mod profile;
pub mod proximity;
pub mod remote;
pub mod safe;
pub mod system;
pub mod unlock;

#[cfg(test)]
mod fakes;

pub use around::{App, Peer, Phone, Power, Session};
pub use machine::{Machine, ThisMachine};
pub use profile::Profile;

use base64::Engine;
use base64::alphabet::STANDARD;
use base64::engine::{DecodePaddingMode, GeneralPurpose, GeneralPurposeConfig};
use calm_types::bridge::OsName;

/// The system this build is for.
pub const THIS_OS: OsName = if cfg!(target_os = "macos") {
    OsName::Darwin
} else if cfg!(windows) {
    OsName::Win32
} else {
    OsName::Linux
};

/// Standard base64, read with or without its padding, as Node and the phone both do.
const B64: GeneralPurpose = GeneralPurpose::new(
    &STANDARD,
    GeneralPurposeConfig::new().with_decode_padding_mode(DecodePaddingMode::Indifferent).with_decode_allow_trailing_bits(true),
);

pub(crate) fn to_b64(bytes: impl AsRef<[u8]>) -> String {
    B64.encode(bytes)
}

pub(crate) fn from_b64(text: &str) -> Option<zeroize::Zeroizing<Vec<u8>>> {
    B64.decode(text).ok().map(zeroize::Zeroizing::new)
}

/// Bytes nobody can guess. Without them no key, nonce or password here would be safe, so there is no going on.
pub(crate) fn random<const N: usize>() -> [u8; N] {
    let mut bytes = [0; N];
    getrandom::fill(&mut bytes).expect("the system gives random bytes");
    bytes
}

/// A lock that carries on after a panic elsewhere: what it guards here is always whole between statements.
pub(crate) fn lock<T>(mutex: &std::sync::Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
}

/// Stops its task when dropped.
pub(crate) struct Task(tokio::task::JoinHandle<()>);

impl Task {
    pub fn spawn(work: impl Future<Output = ()> + Send + 'static) -> Self {
        Self(tokio::spawn(work))
    }
}

impl Drop for Task {
    fn drop(&mut self) {
        self.0.abort();
    }
}
