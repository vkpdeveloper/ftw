use core_foundation::base::{CFType, TCFType};
use core_foundation::boolean::CFBoolean;
use core_foundation::dictionary::{CFDictionary, CFDictionaryRef};
use core_foundation::string::CFString;

#[link(name = "ApplicationServices", kind = "framework")]
unsafe extern "C" {
    fn AXIsProcessTrustedWithOptions(options: CFDictionaryRef) -> bool;
    fn CGSessionCopyCurrentDictionary() -> CFDictionaryRef;
}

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
