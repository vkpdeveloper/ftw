//! Commands on this computer: their arguments as a list with no shell in between, a time limit and a limit on output.

use std::process::Stdio;
use std::time::Duration;

use tokio::io::{AsyncRead, AsyncReadExt};
use tokio::process::Command;
use tokio::time::timeout;

use crate::port::Ran;

const ADB_OUTPUT: u64 = 16 * 1024 * 1024;

pub async fn run_adb(bin: String, args: Vec<String>, limit: Duration) -> Ran {
    let mut command = Command::new(&bin);
    command.args(&args);
    let mut ran = run(command, limit, ADB_OUTPUT).await;
    if !ran.ok && ran.stderr.is_empty() {
        ran.stderr = format!("Command failed: {bin} {}", args.join(" "));
    }
    ran
}

/// Runs `command`, and ends it when it takes longer than `limit` or says more than `most` bytes.
pub async fn run(mut command: Command, limit: Duration, most: u64) -> Ran {
    command.stdin(Stdio::null()).stdout(Stdio::piped()).stderr(Stdio::piped()).kill_on_drop(true);
    #[cfg(windows)]
    command.creation_flags(0x0800_0000); // CREATE_NO_WINDOW
    let mut child = match command.spawn() {
        Ok(child) => child,
        Err(error) => return Ran { ok: false, stdout: String::new(), stderr: format!("Couldn't run it: {error}") },
    };
    let (Some(out), Some(err)) = (child.stdout.take(), child.stderr.take()) else { return Ran::default() };
    let (mut stdout, mut stderr) = (Vec::new(), Vec::new());
    let work = async {
        // Whichever says too much ends the command, not just its own half.
        tokio::try_join!(read(out, &mut stdout, most), read(err, &mut stderr, most)).ok()?;
        child.wait().await.ok()
    };
    let ok = timeout(limit, work).await.ok().flatten().is_some_and(|status| status.success());
    let text = |bytes: Vec<u8>| String::from_utf8_lossy(&bytes).into_owned();
    Ran { ok, stdout: text(stdout), stderr: text(stderr) }
}

async fn read(from: impl AsyncRead + Unpin, to: &mut Vec<u8>, most: u64) -> Result<(), ()> {
    from.take(most + 1).read_to_end(to).await.map_err(drop)?;
    if to.len() as u64 > most { Err(()) } else { Ok(()) }
}
