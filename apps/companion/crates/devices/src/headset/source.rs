//! Where the computer's sound comes from: the tap helper on a Mac, parec on Linux.

use std::process::Stdio;
use std::time::Duration;

use calm_types::bridge::OsName;
use tokio::io::AsyncReadExt;
use tokio::process::{Child, ChildStdout};
use tokio::sync::watch;
use tokio::time::timeout;

use super::rules::{HEADSET_CHUNK_BYTES, MAC_OUT_UID, MAC_TAP_UID, PULSE_SINK, null_sink_args, parec_args, sink_inputs};
use crate::computer::{Computer, last_line, printed};

pub(super) const MAC_TAP: &str = "calmos-phone-tap";

/// The sound has ended.
pub(super) struct Ended;

/// A child that writes PCM on stdout, and what goes back once it is closed.
pub(super) struct Source {
    child: Child,
    sound: ChildStdout,
    complaint: watch::Receiver<String>,
    chunk: [u8; HEADSET_CHUNK_BYTES],
    filled: usize,
    pulse: Option<Pulse>,
}

impl Source {
    pub(super) async fn open(computer: &Computer) -> Result<Self, String> {
        if computer.os == OsName::Darwin { mac(computer).await } else { linux(computer).await }
    }

    fn new(mut command: tokio::process::Command) -> Result<Self, String> {
        let mut child = command.stdout(Stdio::piped()).stderr(Stdio::piped()).spawn().map_err(|e| e.to_string())?;
        let (Some(sound), Some(stderr)) = (child.stdout.take(), child.stderr.take()) else {
            return Err("The phone headset sound did not start".to_owned());
        };
        Ok(Self { child, sound, complaint: printed(stderr, 400), chunk: [0; HEADSET_CHUNK_BYTES], filled: 0, pulse: None })
    }

    /// The next chunk. Safe to drop half way: what was read stays for the next call.
    pub(super) async fn next(&mut self) -> Result<&[u8], Ended> {
        while self.filled < HEADSET_CHUNK_BYTES {
            match self.sound.read(&mut self.chunk[self.filled..]).await {
                Ok(n @ 1..) => self.filled += n,
                _ => return Err(Ended),
            }
        }
        self.filled = 0;
        Ok(&self.chunk)
    }

    /// Reads the sound away until it ends, and why it did.
    pub(super) async fn discard(&mut self) -> String {
        while self.next().await.is_ok() {}
        self.why_ended().await
    }

    pub(super) async fn why_ended(&mut self) -> String {
        last_line(&mut self.complaint).await.unwrap_or_else(|| "The phone headset sound stopped".to_owned())
    }

    /// Ends the sound and puts this computer's own output back.
    pub(super) async fn close(mut self) {
        // The tap puts the Mac's output back when its stdin closes; a kill is only for one that
        // hangs. parec has nothing to put back.
        let waits = if self.child.stdin.take().is_some() { Duration::from_secs(2) } else { Duration::ZERO };
        // One blocked on a full pipe would never see its stdin close, so its sound is read away meanwhile.
        let drain = async {
            let _ = tokio::io::copy(&mut self.sound, &mut tokio::io::sink()).await;
            std::future::pending::<()>().await;
        };
        let ended = async {
            tokio::select! {
                _ = self.child.wait() => {}
                () = drain => {}
            }
        };
        if timeout(waits, ended).await.is_err() {
            let _ = self.child.kill().await;
        }
        if let Some(pulse) = self.pulse {
            pulse.put_back().await;
        }
    }
}

/// Mac: calmos-phone-tap records the driver's hidden tap and makes CalmOS Phone the output while it runs.
async fn mac(computer: &Computer) -> Result<Source, String> {
    let mut command = computer.command(computer.mic_part(MAC_TAP));
    command.args([MAC_TAP_UID, "--switch", MAC_OUT_UID]).stdin(Stdio::piped());
    let mut source = Source::new(command)?;
    let ready = timeout(Duration::from_secs(5), source.complaint.wait_for(|text| text.contains("ready"))).await.map(|said| said.is_ok());
    let why = match ready {
        Ok(true) => return Ok(source),
        Ok(false) => source.why_ended().await,
        Err(_) => "The phone headset sound did not start".to_owned(),
    };
    source.close().await;
    Err(why)
}

/// Linux: what CalmOS changed in PulseAudio or PipeWire.
struct Pulse {
    computer: Computer,
    module: u32,
    /// The output before.
    before: Option<String>,
}

/// Gives every stream playing now to `sink`.
async fn move_all(computer: &Computer, sink: &str) {
    let list = computer.run("pactl", &["list", "short", "sink-inputs"]).await.unwrap_or_default();
    for input in sink_inputs(&list) {
        // One that ended meanwhile can't be moved.
        let _ = computer.run("pactl", &["move-sink-input", &input.to_string(), sink]).await;
    }
}

impl Pulse {
    async fn put_back(self) {
        if let Some(before) = &self.before {
            let _ = self.computer.run("pactl", &["set-default-sink", before]).await;
            move_all(&self.computer, before).await;
        }
        let _ = self.computer.run("pactl", &["unload-module", &self.module.to_string()]).await;
    }
}

/// Linux: a null sink named CalmOS Phone, made the default and given every stream playing now,
/// recorded from its monitor; all put back on close.
async fn linux(computer: &Computer) -> Result<Source, String> {
    let before = computer.run("pactl", &["get-default-sink"]).await.ok().filter(|sink| !sink.is_empty() && sink != PULSE_SINK);
    let loaded = computer.run("pactl", &null_sink_args().each_ref().map(String::as_str)).await?;
    let module = loaded.parse().map_err(|_| "Could not add the CalmOS Phone output")?;
    let pulse = Pulse { computer: computer.clone(), module, before };
    let mut recorder = computer.command("parec");
    recorder.args(parec_args()).stdin(Stdio::null());
    let mut source = match Source::new(recorder) {
        Ok(source) => source,
        Err(why) => {
            pulse.put_back().await;
            return Err(why);
        }
    };
    source.pulse = Some(pulse);
    if let Err(why) = computer.run("pactl", &["set-default-sink", PULSE_SINK]).await {
        source.close().await;
        return Err(why);
    }
    move_all(computer, PULSE_SINK).await;
    Ok(source)
}
