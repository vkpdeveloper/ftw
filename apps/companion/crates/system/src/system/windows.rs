use std::io;
use std::path::Path;
use std::time::Duration;

use crate::machine::{Cmd, Machine};

/// Where Electron keeps it: this person's Run key, under the app's id.
const RUN: &str = r"HKCU\Software\Microsoft\Windows\CurrentVersion\Run";
const NAME: &str = "com.vkpdeveloper.calmos";

pub async fn set_start_at_login(machine: &dyn Machine, on: bool, app: &Path) -> io::Result<()> {
    let reg = async |args: &[&str]| machine.run(Cmd::new(args.iter().copied(), Duration::from_secs(10))).await.ok();
    let done = if on {
        let command = format!("\"{}\" --hidden", app.display());
        reg(&["reg.exe", "add", RUN, "/v", NAME, "/t", "REG_SZ", "/d", &command, "/f"]).await
    } else {
        // Not there is off already.
        !reg(&["reg.exe", "query", RUN, "/v", NAME]).await || reg(&["reg.exe", "delete", RUN, "/v", NAME, "/f"]).await
    };
    if done { Ok(()) } else { Err(io::Error::other("the Run key did not change")) }
}
