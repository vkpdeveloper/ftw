//! Windows calls a program back at each change of an address: one that comes, goes, becomes usable
//! a few seconds after it came, or is renewed.

use std::ffi::c_void;
use std::future::pending;
use std::ptr::null_mut;
use std::sync::Arc;
use std::time::Duration;

use tokio::sync::mpsc::UnboundedSender;
use windows_sys::Win32::Foundation::{HANDLE, NO_ERROR};
use windows_sys::Win32::NetworkManagement::IpHelper::{
    CancelMibChangeNotify2, MIB_NOTIFICATION_TYPE, MIB_UNICASTIPADDRESS_ROW, MibParameterNotification, NotifyUnicastIpAddressChange,
};
use windows_sys::Win32::Networking::WinSock::AF_UNSPEC;

use super::{BURST, Lasting, StartMonitor};
use crate::timer::Task;

pub(super) fn notices() -> Option<StartMonitor> {
    Some(Box::new(|told| {
        let notices = Notices::start(told);
        Task::spawn(async move {
            if let Some(_notices) = notices {
                pending::<()>().await;
            }
        })
    }))
}

/// The calls go on until this is dropped.
struct Notices {
    handle: HANDLE,
    _told: Arc<UnboundedSender<Lasting>>,
}

// SAFETY: the handle is not tied to a thread.
unsafe impl Send for Notices {}

impl Notices {
    /// `None` when Windows refuses.
    fn start(told: UnboundedSender<Lasting>) -> Option<Self> {
        let told = Arc::new(told);
        let mut handle = null_mut();
        // SAFETY: what `changed` reads is held until `drop` has ended the calls.
        let error = unsafe { NotifyUnicastIpAddressChange(AF_UNSPEC, Some(changed), Arc::as_ptr(&told).cast(), false, &mut handle) };
        (error == NO_ERROR).then(|| Self { handle, _told: told })
    }
}

impl Drop for Notices {
    fn drop(&mut self) {
        // SAFETY: the handle came with `start` and is given back once. This waits for a call under
        // way, which waits for nothing itself.
        unsafe { CancelMibChangeNotify2(self.handle) };
    }
}

unsafe extern "system" fn changed(told: *const c_void, _: *const MIB_UNICASTIPADDRESS_ROW, kind: MIB_NOTIFICATION_TYPE) {
    // SAFETY: `start` passed it, and it lives for as long as the calls come.
    let told = unsafe { &*told.cast::<UnboundedSender<Lasting>>() };
    // A router may renew an address every few seconds. One look tells that from one that became usable.
    let _ = told.send(Some(if kind == MibParameterNotification { Duration::ZERO } else { BURST }));
}

#[cfg(test)]
mod tests {
    use tokio::sync::mpsc::unbounded_channel;

    use super::*;

    #[test]
    fn windows_takes_the_request_and_the_calls_end_with_it() {
        let (told, mut heard) = unbounded_channel();
        drop(Notices::start(told).expect("Windows tells of addresses"));
        // Ends only once the sender the calls use is gone.
        while heard.blocking_recv().is_some() {}
    }
}
