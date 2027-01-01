//! The one way this crate runs programs and touches the system, so tests can stand in for it.

use std::pin::Pin;
use std::process::Stdio;
use std::time::Duration;

use calm_types::Millis;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::process::Command;
use tokio::sync::mpsc;
use zeroize::Zeroizing;

use crate::Task;
use crate::activity::FrontApp;

#[cfg(target_os = "macos")]
#[path = "machine/mac.rs"]
mod os;
#[cfg(windows)]
#[path = "machine/windows.rs"]
mod os;
#[cfg(not(any(target_os = "macos", windows)))]
#[path = "machine/linux.rs"]
mod os;

pub use os::{is_mine, is_running};

pub type Boxed<T> = Pin<Box<dyn Future<Output = T> + Send>>;

/// A program to run to its end, without a shell.
pub struct Cmd {
    pub argv: Vec<String>,
    /// Written to its input, then closed. How a password gets there: never on a command line.
    pub input: Option<Zeroizing<Vec<u8>>>,
    pub timeout: Duration,
}

impl Cmd {
    pub fn new(argv: impl IntoIterator<Item = impl Into<String>>, timeout: Duration) -> Self {
        Self { argv: argv.into_iter().map(Into::into).collect(), input: None, timeout }
    }

    pub fn input(mut self, bytes: Zeroizing<Vec<u8>>) -> Self {
        self.input = Some(bytes);
        self
    }
}

/// How it ended. `code` is `None` when it did not start, was killed or took too long.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Done {
    pub code: Option<i32>,
    pub stdout: String,
    pub stderr: String,
}

impl Done {
    pub fn ok(&self) -> bool {
        self.code == Some(0)
    }
}

/// A program that keeps running. Dropping `alive` kills it.
pub struct Running {
    /// What it prints, as it comes; ends when the program does.
    pub output: mpsc::Receiver<Vec<u8>>,
    pub input: mpsc::UnboundedSender<Vec<u8>>,
    pub alive: Box<dyn Send + Sync>,
}

/// One run of an app. Its pid alone will not do: once the app ends, the system gives the number to another.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct AppRun {
    pub pid: u32,
    /// When it started, in the system's own terms; 0 when it does not say.
    pub started: u64,
}

pub trait Machine: Send + Sync {
    fn run(&self, cmd: Cmd) -> Boxed<Done>;
    /// Starts a program and leaves it running. One that cannot start has an output that ends at once.
    fn spawn(&self, argv: Vec<String>) -> Running;
    /// Asks an app to close. False when it could not be asked.
    fn end_app(&self, pid: u32) -> bool;
    /// macOS: whether CalmOS is allowed under Accessibility. With `ask`, the system asks the person if not.
    fn may_press_keys(&self, ask: bool) -> bool;
    /// Whether the screen is locked; `None` when the system does not say.
    fn locked(&self) -> Option<bool>;
    /// macOS and Windows: the app in front, by its process.
    fn front_run(&self) -> Option<AppRun> {
        None
    }
    /// X11: the app of the window in front.
    fn front_window(&self) -> Boxed<Option<FrontApp>> {
        Box::pin(async { None })
    }
    fn now(&self) -> Millis {
        now()
    }
}

/// Unix time in milliseconds.
pub fn now() -> Millis {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |t| t.as_millis() as Millis)
}

/// The computer itself.
pub struct ThisMachine;

fn command(argv: &[String]) -> Option<Command> {
    let (program, args) = argv.split_first()?;
    let mut command = Command::new(program);
    command.args(args).kill_on_drop(true);
    #[cfg(windows)]
    command.creation_flags(os::NO_WINDOW);
    Some(command)
}

async fn finish(cmd: &mut Cmd) -> std::io::Result<Done> {
    let Some(mut command) = command(&cmd.argv) else { return Ok(Done::default()) };
    command.stdin(if cmd.input.is_some() { Stdio::piped() } else { Stdio::null() }).stdout(Stdio::piped()).stderr(Stdio::piped());
    let mut child = command.spawn()?;
    if let (Some(mut stdin), Some(input)) = (child.stdin.take(), cmd.input.take()) {
        // It may end without reading; how it ended still counts.
        let _ = stdin.write_all(&input).await;
        let _ = stdin.shutdown().await;
    }
    let out = child.wait_with_output().await?;
    let text = |bytes: Vec<u8>| String::from_utf8_lossy(&bytes).into_owned();
    Ok(Done { code: out.status.code(), stdout: text(out.stdout), stderr: text(out.stderr) })
}

impl Machine for ThisMachine {
    fn run(&self, mut cmd: Cmd) -> Boxed<Done> {
        Box::pin(async move { tokio::time::timeout(cmd.timeout, finish(&mut cmd)).await.ok().and_then(Result::ok).unwrap_or_default() })
    }

    fn spawn(&self, argv: Vec<String>) -> Running {
        let (print, output) = mpsc::channel(16);
        let (input, mut typed) = mpsc::unbounded_channel::<Vec<u8>>();
        let task = Task::spawn(async move {
            let Some(mut command) = command(&argv) else { return };
            command.stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::null());
            let Ok(mut child) = command.spawn() else { return };
            let (Some(mut stdin), Some(mut stdout)) = (child.stdin.take(), child.stdout.take()) else { return };
            let write = async {
                while let Some(bytes) = typed.recv().await {
                    if stdin.write_all(&bytes).await.is_err() || stdin.flush().await.is_err() {
                        break;
                    }
                }
                // Its input stays open while it runs: bluetoothctl leaves when it closes.
                std::future::pending::<()>().await;
            };
            let read = async {
                let mut buffer = [0; 4096];
                while let Ok(n @ 1..) = stdout.read(&mut buffer).await {
                    if print.send(buffer[..n].to_vec()).await.is_err() {
                        break;
                    }
                }
            };
            tokio::select! { () = write => {}, () = read => {} }
        });
        Running { output, input, alive: Box::new(task) }
    }

    fn end_app(&self, pid: u32) -> bool {
        os::end_app(pid)
    }

    fn may_press_keys(&self, ask: bool) -> bool {
        os::may_press_keys(ask)
    }

    fn locked(&self) -> Option<bool> {
        os::locked()
    }

    #[cfg(any(target_os = "macos", windows))]
    fn front_run(&self) -> Option<AppRun> {
        os::front_run()
    }

    #[cfg(not(any(target_os = "macos", windows)))]
    fn front_window(&self) -> Boxed<Option<FrontApp>> {
        os::front_window()
    }
}

/// Splits what a program prints into lines, however it arrives.
#[derive(Default)]
pub(crate) struct Lines(Vec<u8>);

impl Lines {
    pub fn push(&mut self, bytes: &[u8]) -> Vec<String> {
        self.0.extend_from_slice(bytes);
        let Some(end) = self.0.iter().rposition(|b| *b == b'\n') else {
            // Nothing here prints a line this long: drop it rather than grow.
            if self.0.len() > 64 * 1024 {
                self.0.clear();
            }
            return Vec::new();
        };
        let rest = self.0.split_off(end + 1);
        let whole = std::mem::replace(&mut self.0, rest);
        String::from_utf8_lossy(&whole).lines().map(str::to_owned).collect()
    }
}

/// Arguments that run `script` in Windows PowerShell without a profile or a window, encoded, never as text on a
/// command line.
pub fn powershell(script: &str) -> Vec<String> {
    let utf16: Vec<u8> = script.encode_utf16().flat_map(u16::to_le_bytes).collect();
    ["powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-EncodedCommand", &crate::to_b64(utf16)]
        .map(String::from)
        .into()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lines_come_whole_however_they_arrive() {
        let mut lines = Lines::default();
        assert!(lines.push(b"on").is_empty());
        assert_eq!(lines.push(b"e\r\ntwo\nthr"), ["one", "two"]);
        assert_eq!(lines.push(b"ee\n"), ["three"]);
    }

    #[test]
    fn a_powershell_script_is_never_text_on_a_command_line() {
        let script = "Write-Output \"a'b; $x\"\r\n✓";
        let argv = powershell(script);
        let bytes = crate::from_b64(argv.last().unwrap()).unwrap();
        let units: Vec<u16> = bytes.chunks(2).map(|pair| u16::from_le_bytes([pair[0], pair[1]])).collect();
        assert_eq!(String::from_utf16(&units).unwrap(), script);
        assert_eq!(argv[argv.len() - 2], "-EncodedCommand");
    }

    #[test]
    fn a_process_is_running_until_it_ended() {
        assert!(is_running(std::process::id()));
        #[cfg(unix)]
        {
            let mut ends = std::process::Command::new("true").spawn().unwrap();
            ends.wait().unwrap();
            assert!(!is_running(ends.id()));
        }
    }

    /// Only programs that change nothing.
    #[cfg(unix)]
    #[tokio::test]
    async fn programs_run_take_input_and_are_killed_when_let_go() {
        let run = |argv: &[&str], timeout| ThisMachine.run(Cmd::new(argv.iter().copied(), timeout));
        let second = Duration::from_secs(5);
        let cat = ThisMachine.run(Cmd::new(["cat"], second).input(Zeroizing::new(b"typed".to_vec()))).await;
        assert_eq!(cat, Done { code: Some(0), stdout: "typed".into(), stderr: String::new() });
        let failed = run(&["sh", "-c", "echo why >&2; exit 3"], second).await;
        assert_eq!((failed.code, failed.stderr.as_str()), (Some(3), "why\n"));
        assert_eq!(run(&["sleep", "5"], Duration::from_millis(20)).await, Done::default());
        assert_eq!(run(&["/no/such/program"], second).await, Done::default());

        let mut echo = ThisMachine.spawn(vec!["sh".into(), "-c".into(), "echo $$; exec cat".into()]);
        let mut lines = Lines::default();
        let pid = lines.push(&echo.output.recv().await.unwrap()).remove(0);
        echo.input.send(b"hello\n".to_vec()).unwrap();
        assert_eq!(echo.output.recv().await.unwrap(), b"hello\n");
        drop(echo);
        let gone = async {
            while run(&["kill", "-0", &pid], second).await.ok() {
                tokio::time::sleep(Duration::from_millis(10)).await;
            }
        };
        tokio::time::timeout(second, gone).await.unwrap();
        assert!(ThisMachine.spawn(vec!["/no/such/program".into()]).output.recv().await.is_none());
    }
}
