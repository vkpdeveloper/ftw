use windows_sys::Win32::Foundation::{CloseHandle, ERROR_INVALID_PARAMETER, GetLastError};
use windows_sys::Win32::System::Threading::{OpenProcess, PROCESS_QUERY_LIMITED_INFORMATION, PROCESS_TERMINATE, TerminateProcess};

/// CREATE_NO_WINDOW: a console program does not flash one.
pub const NO_WINDOW: u32 = 0x0800_0000;

pub fn end_app(pid: u32) -> bool {
    // SAFETY: the handle is checked before use and closed once.
    unsafe {
        let process = OpenProcess(PROCESS_TERMINATE, 0, pid);
        if process.is_null() {
            return false;
        }
        let ended = TerminateProcess(process, 1) != 0;
        CloseHandle(process);
        ended
    }
}

/// Whether a process has this id, whoever runs it.
pub fn is_running(pid: u32) -> bool {
    // SAFETY: the handle is checked before use and closed once.
    unsafe {
        let process = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, 0, pid);
        if process.is_null() {
            // Any other error is about a process that is there.
            return GetLastError() != ERROR_INVALID_PARAMETER;
        }
        CloseHandle(process);
        true
    }
}

/// Each person has a temp folder of their own here.
pub fn is_mine(_: &std::fs::Metadata) -> bool {
    true
}

pub fn may_press_keys(_ask: bool) -> bool {
    true
}

pub fn locked() -> Option<bool> {
    None
}
