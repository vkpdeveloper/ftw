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

pub fn may_press_keys(_ask: bool) -> bool {
    true
}

pub fn locked() -> Option<bool> {
    None
}
