//! Other programs this crate runs: adb, the Tailscale CLI, the system's network monitor.

use std::process::Stdio;
use std::time::Duration;

use tokio::io::AsyncReadExt;
use tokio::process::Command;
use tokio::time::timeout;

/// `bin` with only its output connected; it ends with its handle.
pub(crate) fn quiet(bin: &str) -> Command {
    let mut command = Command::new(bin);
    command.stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::null()).kill_on_drop(true);
    #[cfg(windows)]
    {
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        command.creation_flags(CREATE_NO_WINDOW);
    }
    command
}

pub(crate) struct Printed {
    pub ok: bool,
    pub text: String,
}

/// What `command` prints and whether it succeeded; `None` when it could not start, ran longer than
/// `within` or printed more than `most` bytes.
pub(crate) async fn output(mut command: Command, within: Duration, most: u64) -> Option<Printed> {
    let mut child = command.spawn().ok()?;
    let stdout = child.stdout.take()?;
    let run = async {
        let mut bytes = Vec::new();
        stdout.take(most + 1).read_to_end(&mut bytes).await.ok()?;
        if bytes.len() as u64 > most {
            return None;
        }
        let ok = child.wait().await.ok()?.success();
        Some(Printed { ok, text: String::from_utf8_lossy(&bytes).into_owned() })
    };
    timeout(within, run).await.ok()?
}
