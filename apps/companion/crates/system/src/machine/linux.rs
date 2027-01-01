use std::sync::LazyLock;
use std::sync::mpsc::{self, SyncSender};
use std::thread;

use rune_x11::{ConnectionError, ReplyError, XcbConn};
use tokio::sync::oneshot;

use super::Boxed;
use crate::activity::FrontApp;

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
    fn property(&self, window: u32, name: u32, kind: u32) -> Result<Vec<u8>, ConnectionError> {
        match self.conn.get_property(false, window, name, kind, 0, 1024)?.reply() {
            Ok(reply) => Ok(reply.value),
            // The window closed meanwhile.
            Err(ReplyError::X11Error(_)) => Ok(Vec::new()),
            Err(ReplyError::ConnectionError(error)) => Err(error),
        }
    }

    fn number(&self, window: u32, name: u32, kind: u32) -> Result<Option<u32>, ConnectionError> {
        let value = self.property(window, name, kind)?;
        Ok(value.first_chunk().map(|bytes| u32::from_ne_bytes(*bytes)).filter(|number| *number > 0))
    }

    /// An error only when the connection is gone.
    fn front(&self) -> Result<Option<FrontApp>, ConnectionError> {
        let Some(window) = self.number(self.root, self.active_window, WINDOW)? else { return Ok(None) };
        let name = class_name(&self.property(window, WM_CLASS, STRING)?);
        let pid = self.number(window, self.pid, CARDINAL)?;
        Ok(name.zip(pid).map(|(name, pid)| FrontApp { name, pid }))
    }
}

type Question = oneshot::Sender<Option<FrontApp>>;

/// Reads on a thread of its own, so that an X server which hangs holds up nothing else.
struct Reader(SyncSender<Question>);

impl Reader {
    fn start(mut read: impl FnMut() -> Option<FrontApp> + Send + 'static) -> Self {
        let (ask, asked) = mpsc::sync_channel::<Question>(1);
        let answer_all = move || {
            for question in asked {
                // Whoever asked may have stopped waiting.
                let _ = question.send(read());
            }
        };
        // Without the thread nobody takes questions, and every answer is `None`.
        let _ = thread::Builder::new().name("front-window".into()).spawn(answer_all);
        Self(ask)
    }

    /// `None` at once while an earlier question still waits its turn, so they never pile up.
    async fn ask(&self) -> Option<FrontApp> {
        let (question, answer) = oneshot::channel();
        self.0.try_send(question).ok()?;
        answer.await.ok()?
    }
}

/// `None` too without an X server. Takes as long as the server does.
pub fn front_window() -> Boxed<Option<FrontApp>> {
    static READER: LazyLock<Reader> = LazyLock::new(|| {
        let mut server = None;
        Reader::start(move || read(&mut server))
    });
    Box::pin(READER.ask())
}

fn read(server: &mut Option<Server>) -> Option<FrontApp> {
    if let Some(Ok(front)) = server.as_ref().map(Server::front) {
        return front;
    }
    // Not connected yet, or the connection broke.
    *server = Server::connect();
    server.as_ref()?.front().ok()?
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
    use futures_util::FutureExt;

    use super::*;

    #[tokio::test]
    async fn a_server_that_hangs_keeps_one_question_waiting_at_most() {
        let app = |pid| FrontApp { name: "Firefox".into(), pid };
        let (began, begun) = mpsc::channel();
        let (thaw, thawed) = mpsc::channel();
        let reader = Reader::start(move || {
            began.send(()).unwrap();
            thawed.recv().ok()
        });
        assert_eq!(reader.ask().now_or_never(), None);
        begun.recv().unwrap();
        assert_eq!(reader.ask().now_or_never(), None);
        // The third is turned away at once.
        assert_eq!(reader.ask().now_or_never(), Some(None));

        thaw.send(app(1)).unwrap();
        begun.recv().unwrap();
        thaw.send(app(2)).unwrap();
        thaw.send(app(3)).unwrap();
        // The late answers went to the questions nobody waits for any more.
        assert_eq!(reader.ask().await, Some(app(3)));
    }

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
