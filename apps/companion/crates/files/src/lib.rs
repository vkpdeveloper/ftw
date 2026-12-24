//! Files, thumbnails, history and the disk caches.
//!
//! - [`transfers::Transfers`]: the transfers list, files sent to the phone and received from it.
//! - [`work::WorkList`]: the pill above the dock, one [`work::WorkRun`] for each thing asked for.
//! - [`items::ItemCache`]: full-size photos and files fetched to show, drag, copy or open.
//! - [`phonefiles`]: downloads and uploads of phone files and folders.
//! - [`range::StreamedFiles`] and [`serve::ItemServer`]: videos played while they come.
//! - [`cache::DiskCache`]: kept answers, thumbnails and app icons.
//! - [`saver::JsonSaver`]: a JSON file written in the background (`sync-cache.json`).
//! - [`dropsend`]: files dropped on the phone screen window, and APKs put in as test apps.
//! - [`dragout`], [`openwith`], [`sendto`], [`clipimage`]: the file parts of those.
//! - [`history`]: every notification, kept to search.

pub mod cache;
pub mod clipimage;
pub mod dragout;
pub mod dropsend;
pub mod history;
pub mod items;
pub mod names;
pub mod openwith;
pub mod phonefiles;
pub mod pool;
pub mod range;
pub mod receive;
pub mod savefolder;
pub mod saver;
pub mod sendto;
pub mod serve;
pub mod stop;
pub mod transfers;
pub mod upload;
pub mod work;

#[cfg(test)]
mod testing;

use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{SystemTime, UNIX_EPOCH};

use calm_types::Millis;

pub use stop::Stop;

/// Called after a list changed, to tell the windows. It runs with no lock held.
pub type Changed = Arc<dyn Fn() + Send + Sync>;

/// A panic elsewhere never leaves these states half-written, so a poisoned lock is still good.
pub(crate) fn lock<T: ?Sized>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

pub(crate) fn now_ms() -> Millis {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |since| since.as_millis() as Millis)
}

/// An id for a row, as unlikely to come twice as a UUID.
pub(crate) fn new_id() -> String {
    random_hex::<16>()
}

pub(crate) fn random_hex<const N: usize>() -> String {
    let mut bytes = [0; N];
    getrandom::fill(&mut bytes).expect("the system has random bytes");
    calm_core::hex::encode(&bytes)
}
