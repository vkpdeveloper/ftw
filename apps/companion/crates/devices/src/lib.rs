//! The phone as this computer's microphone, headset and camera, and the host's work with the
//! system: global shortcuts, updates, usage counts, recordings.
//!
//! What a module needs of the rest of the app comes in through a small trait or closure, so tests
//! run on fakes and nothing here knows Rune.

pub mod analytics;
pub mod callaudio;
pub mod camera;
pub mod computer;
pub mod headset;
pub mod mediaart;
pub mod mic;
pub mod phone;
pub mod recording;
pub mod shortcuts;
pub mod updates;
pub mod vcam;

#[cfg(test)]
mod testing;

/// A panic elsewhere never leaves these states half-written, so a poisoned lock is still good.
pub(crate) fn lock<T>(mutex: &std::sync::Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
}

pub(crate) fn now_ms() -> calm_types::Millis {
    let since = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap_or_default();
    i64::try_from(since.as_millis()).unwrap_or(i64::MAX)
}

/// `N` random bytes as lowercase hex.
pub(crate) fn random_hex<const N: usize>() -> String {
    let mut bytes = [0; N];
    getrandom::fill(&mut bytes).expect("the system has random numbers");
    calm_core::hex::encode(&bytes)
}
