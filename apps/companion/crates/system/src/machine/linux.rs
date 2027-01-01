use std::sync::Mutex;

use rune_x11::XcbConn;

use crate::activity::FrontApp;
use crate::lock;

/// Predefined atoms.
const CARDINAL: u32 = 6;
const STRING: u32 = 31;
const WINDOW: u32 = 33;
const WM_CLASS: u32 = 67;

pub fn end_app(pid: u32) -> bool {
    // 0 and negative numbers would reach whole process groups.
    let Some(pid) = i32::try_from(pid).ok().filter(|pid| *pid > 0) else { return false };
    // SAFETY: kill takes no pointers; it only asks the kernel to send a signal.
    unsafe { libc::kill(pid, libc::SIGTERM) == 0 }
}

pub fn may_press_keys(_ask: bool) -> bool {
    true
}

pub fn locked() -> Option<bool> {
    None
}

struct Server {
    conn: XcbConn,
    root: u32,
    active_window: u32,
    pid: u32,
}

impl Server {
    fn connect() -> Option<Self> {
        let (conn, screen) = rune_x11::connect(None).ok()?;
        let root = conn.setup().roots.get(screen)?.root;
        let active_window = conn.intern_atom(false, b"_NET_ACTIVE_WINDOW").ok()?.reply().ok()?.atom;
        let pid = conn.intern_atom(false, b"_NET_WM_PID").ok()?.reply().ok()?.atom;
        Some(Self { conn, root, active_window, pid })
    }

    /// Empty when the window says no such thing, or says it as another type.
    fn property(&self, window: u32, name: u32, kind: u32) -> Option<Vec<u8>> {
        Some(self.conn.get_property(false, window, name, kind, 0, 1024).ok()?.reply().ok()?.value)
    }

    fn number(&self, window: u32, name: u32, kind: u32) -> Option<u32> {
        let value = self.property(window, name, kind)?;
        value.first_chunk().map(|bytes| u32::from_ne_bytes(*bytes)).filter(|number| *number > 0)
    }

    fn front(&self) -> Option<FrontApp> {
        let window = self.number(self.root, self.active_window, WINDOW)?;
        let name = class_name(&self.property(window, WM_CLASS, STRING)?)?;
        Some(FrontApp { name, pid: self.number(window, self.pid, CARDINAL)? })
    }
}

/// `None` too without an X server.
pub fn front_window() -> Option<FrontApp> {
    static SERVER: Mutex<Option<Server>> = Mutex::new(None);
    let mut server = lock(&SERVER);
    if server.is_none() {
        *server = Server::connect();
    }
    server.as_ref()?.front()
}

/// The class in `WM_CLASS`, which is "instance\0Class\0", spelled the way `xprop` prints it. Days were first kept
/// under the names it printed, and another spelling would split an app's time in two.
fn class_name(value: &[u8]) -> Option<String> {
    let value = value.strip_suffix(b"\0").unwrap_or(value);
    let class = &value[value.iter().position(|byte| *byte == 0)? + 1..];
    let mut name = String::new();
    for &byte in class {
        match byte {
            0 => name.push_str("\", \""),
            b'"' | b'\\' => name.extend(['\\', char::from(byte)]),
            b'\n' => name.push_str("\\n"),
            b'\t' => name.push_str("\\t"),
            b' '..=b'~' => name.push(char::from(byte)),
            _ => name.push_str(&format!("\\{byte:03o}")),
        }
    }
    (!name.is_empty()).then_some(name)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Each name is what xprop 1.2 printed for a window with that class.
    #[test]
    fn a_window_is_called_what_xprop_calls_it() {
        let name = |value: &[u8]| class_name(value).unwrap_or_default();
        assert_eq!(name(b"navigator\0Firefox\0"), "Firefox");
        assert_eq!(name(b"a\0Two Words-1.2\0"), "Two Words-1.2");
        assert_eq!(name(b"\0Class"), "Class");
        assert_eq!(name(b"a\0end \0"), "end ");
        assert_eq!(name("a\0Café\0".as_bytes()), r"Caf\303\251");
        assert_eq!(name(b"a\0Q\"uo\\te\0"), r#"Q\"uo\\te"#);
        assert_eq!(name(b"a\0tab\tnl\nbell\x07del\x7f\0"), r"tab\tnl\nbell\007del\177");
        assert_eq!(name(b"a\0b\0c\0"), r#"b", "c"#);
        for unnamed in [b"only\0".as_slice(), b"only", b"a\0\0", b""] {
            assert_eq!(class_name(unnamed), None);
        }
    }
}
