//! Small things only this computer's own system can answer, that Rune does not.

use std::process::{Command, Stdio};

/// Opens an address in the app for it. Rune only opens web and mail ones, and CalmOS also opens the system's own
/// settings and other apps' links.
pub fn open_url(url: &str) {
    let scheme = url.split_once(':').map_or("", |(scheme, _)| scheme);
    let named = scheme.starts_with(|c: char| c.is_ascii_alphabetic())
        && scheme.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '+' | '-' | '.'));
    // A file must go through `open_path`, which its caller has checked.
    if !named || scheme.eq_ignore_ascii_case("file") {
        return;
    }
    let mut command = if cfg!(target_os = "macos") {
        Command::new("/usr/bin/open")
    } else if cfg!(windows) {
        let mut command = Command::new("rundll32.exe");
        command.arg("url.dll,FileProtocolHandler");
        command
    } else {
        Command::new("xdg-open")
    };
    command.arg(url).stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null());
    if let Ok(mut opening) = command.spawn() {
        std::thread::spawn(move || opening.wait());
    }
}

/// A logout on Linux, `kill` and Ctrl C: CalmOS puts everything away first.
#[cfg(unix)]
pub fn on_terminate(run: impl Fn() + Send + 'static) {
    use tokio::signal::unix::{SignalKind, signal};
    std::thread::spawn(move || {
        let runtime = tokio::runtime::Builder::new_current_thread().enable_io().build().expect("the system gives an event loop");
        runtime.block_on(async {
            let kinds = [SignalKind::terminate(), SignalKind::interrupt(), SignalKind::hangup()];
            let [Ok(mut terminate), Ok(mut interrupt), Ok(mut hangup)] = kinds.map(signal) else { return };
            loop {
                tokio::select! {
                    _ = terminate.recv() => {}
                    _ = interrupt.recv() => {}
                    _ = hangup.recv() => {}
                }
                run();
            }
        });
    });
}

/// Runs `ask` and frees what the system made for it. The engine's thread would otherwise keep that until CalmOS ends.
#[cfg(target_os = "macos")]
pub fn pooled<T>(ask: impl FnOnce() -> T) -> T {
    use std::ffi::c_void;
    #[link(name = "objc")]
    unsafe extern "C" {
        fn objc_autoreleasePoolPush() -> *mut c_void;
        fn objc_autoreleasePoolPop(pool: *mut c_void);
    }
    // SAFETY: the pool is popped on the thread that pushed it, and nothing made in it is used after.
    unsafe {
        let pool = objc_autoreleasePoolPush();
        let answer = ask();
        objc_autoreleasePoolPop(pool);
        answer
    }
}

/// Whether some app opens addresses of this scheme.
#[cfg(target_os = "linux")]
pub fn opens_scheme(scheme: &str) -> bool {
    use std::path::PathBuf;
    let home = std::env::var_os("HOME").map(PathBuf::from).unwrap_or_default();
    let folder = |name: &str, usual: PathBuf| std::env::var_os(name).filter(|set| !set.is_empty()).map_or(usual, PathBuf::from);
    let config = folder("XDG_CONFIG_HOME", home.join(".config"));
    let mut data = vec![folder("XDG_DATA_HOME", home.join(".local/share"))];
    let shared = std::env::var("XDG_DATA_DIRS").ok().filter(|set| !set.is_empty());
    data.extend(shared.as_deref().unwrap_or("/usr/local/share:/usr/share").split(':').map(PathBuf::from));
    let mut lists = vec![config.join("mimeapps.list")];
    for folder in data {
        lists.push(folder.join("applications/mimeapps.list"));
        lists.push(folder.join("applications/mimeinfo.cache"));
    }
    lists.iter().filter_map(|list| std::fs::read_to_string(list).ok()).any(|list| names_app(&list, scheme))
}

/// A `mimeapps.list` or `mimeinfo.cache` with an app for the scheme.
#[cfg(target_os = "linux")]
fn names_app(list: &str, scheme: &str) -> bool {
    let kind = format!("x-scheme-handler/{scheme}");
    let mut removed = false;
    list.lines().any(|line| {
        if line.starts_with('[') {
            removed = line.trim() == "[Removed Associations]";
        }
        !removed && line.split_once('=').is_some_and(|(name, apps)| name.trim() == kind && apps.contains(".desktop"))
    })
}

#[cfg(windows)]
pub fn opens_scheme(scheme: &str) -> bool {
    use std::ffi::c_void;
    #[link(name = "advapi32")]
    unsafe extern "system" {
        fn RegGetValueW(
            key: isize,
            sub: *const u16,
            value: *const u16,
            flags: u32,
            kind: *mut u32,
            data: *mut c_void,
            size: *mut u32,
        ) -> i32;
    }
    /// `HKEY_CLASSES_ROOT`, sign-extended as the header has it.
    const CLASSES: isize = 0x8000_0000_u32 as i32 as isize;
    const ANY: u32 = 0xffff;
    let wide = |text: &str| text.encode_utf16().chain([0]).collect::<Vec<u16>>();
    let (sub, value) = (wide(scheme), wide("URL Protocol"));
    // SAFETY: both names end in a zero and outlive the call; no data is asked for, only whether the value is there.
    let found = unsafe {
        RegGetValueW(CLASSES, sub.as_ptr(), value.as_ptr(), ANY, std::ptr::null_mut(), std::ptr::null_mut(), std::ptr::null_mut())
    };
    found == 0
}

#[cfg(target_os = "macos")]
pub fn opens_scheme(scheme: &str) -> bool {
    use std::ffi::{CString, c_char, c_void};
    #[link(name = "CoreFoundation", kind = "framework")]
    unsafe extern "C" {
        fn CFStringCreateWithCString(allocator: *const c_void, text: *const c_char, encoding: u32) -> *const c_void;
        fn CFRelease(object: *const c_void);
    }
    #[link(name = "CoreServices", kind = "framework")]
    unsafe extern "C" {
        fn LSCopyDefaultHandlerForURLScheme(scheme: *const c_void) -> *const c_void;
    }
    const UTF8: u32 = 0x0800_0100;
    let Ok(scheme) = CString::new(scheme) else { return false };
    // SAFETY: the C string outlives the call that copies it, and each object made here is released once.
    unsafe {
        let name = CFStringCreateWithCString(std::ptr::null(), scheme.as_ptr(), UTF8);
        if name.is_null() {
            return false;
        }
        let app = LSCopyDefaultHandlerForURLScheme(name);
        CFRelease(name);
        if app.is_null() {
            return false;
        }
        CFRelease(app);
        true
    }
}

#[cfg(all(test, target_os = "linux"))]
mod tests {
    use super::names_app;

    #[test]
    fn a_scheme_counts_only_with_an_app_that_was_not_removed() {
        let list = "[Default Applications]\nx-scheme-handler/whatsapp=whatsapp.desktop;\n\
                    [Removed Associations]\nx-scheme-handler/tg=telegram.desktop\n";
        assert!(names_app(list, "whatsapp"));
        assert!(!names_app(list, "tg"));
        assert!(!names_app(list, "whats"));
        assert!(!names_app("x-scheme-handler/whatsapp=\n", "whatsapp"));
    }
}
