use core_foundation::base::{CFType, TCFType};
use core_foundation::boolean::CFBoolean;
use core_foundation::dictionary::{CFDictionary, CFDictionaryRef};
use core_foundation::string::CFString;
use objc2::rc::{Retained, autoreleasepool};
use objc2::runtime::AnyObject;
use objc2::{class, msg_send};

use super::AppRun;

#[link(name = "ApplicationServices", kind = "framework")]
unsafe extern "C" {
    fn AXIsProcessTrustedWithOptions(options: CFDictionaryRef) -> bool;
    fn CGSessionCopyCurrentDictionary() -> CFDictionaryRef;
}

// NSWorkspace lives here.
#[link(name = "AppKit", kind = "framework")]
unsafe extern "C" {}

pub fn end_app(pid: u32) -> bool {
    // 0 and negative numbers would reach whole process groups.
    let Some(pid) = i32::try_from(pid).ok().filter(|pid| *pid > 0) else { return false };
    // SAFETY: kill takes no pointers; it only asks the kernel to send a signal.
    unsafe { libc::kill(pid, libc::SIGTERM) == 0 }
}

/// Whether a process has this id, whoever runs it.
pub fn is_running(pid: u32) -> bool {
    let Some(pid) = i32::try_from(pid).ok().filter(|pid| *pid > 0) else { return false };
    // SAFETY: kill takes no pointers, and signal 0 only asks whether the process is there.
    let may_signal = unsafe { libc::kill(pid, 0) == 0 };
    may_signal || std::io::Error::last_os_error().raw_os_error() != Some(libc::ESRCH)
}

/// Whether the file or folder belongs to the person this app runs as.
pub fn is_mine(meta: &std::fs::Metadata) -> bool {
    // SAFETY: takes nothing and cannot fail.
    std::os::unix::fs::MetadataExt::uid(meta) == unsafe { libc::geteuid() }
}

pub fn may_press_keys(ask: bool) -> bool {
    // The value of kAXTrustedCheckOptionPrompt.
    let prompt = CFString::from_static_string("AXTrustedCheckOptionPrompt");
    let options = CFDictionary::from_CFType_pairs(&[(prompt, CFBoolean::from(ask))]);
    // SAFETY: `options` is a live CFDictionary for the whole call, which only reads it.
    unsafe { AXIsProcessTrustedWithOptions(options.as_concrete_TypeRef()) }
}

/// The key is there, and true, only while the screen is locked.
pub fn locked() -> Option<bool> {
    // SAFETY: takes nothing, and returns a dictionary we own, or null without a window server session.
    let session = unsafe { CGSessionCopyCurrentDictionary() };
    if session.is_null() {
        return None;
    }
    // SAFETY: not null, and the create rule says it is ours to release.
    let session: CFDictionary<CFString, CFType> = unsafe { TCFType::wrap_under_create_rule(session) };
    let locked = session.find(CFString::from_static_string("CGSSessionScreenIsLocked"));
    Some(locked.and_then(|value| value.downcast::<CFBoolean>()).is_some_and(bool::from))
}

/// May be called from any thread: the answer is the one AppKit keeps current on the main thread's run loop.
pub fn front_run() -> Option<AppRun> {
    autoreleasepool(|_| {
        // SAFETY: each message goes to a live object of the class that has it, and is read as the type it returns.
        unsafe {
            let workspace: Retained<AnyObject> = msg_send![class!(NSWorkspace), sharedWorkspace];
            let app: Option<Retained<AnyObject>> = msg_send![&*workspace, frontmostApplication];
            let app = app?;
            // -1 for an app without a process.
            let pid: i32 = msg_send![&*app, processIdentifier];
            let launched: Option<Retained<AnyObject>> = msg_send![&*app, launchDate];
            let started = launched.map_or(0, |date| {
                let seconds: f64 = msg_send![&*date, timeIntervalSinceReferenceDate];
                seconds.to_bits()
            });
            Some(AppRun { pid: u32::try_from(pid).ok()?, started })
        }
    })
}
