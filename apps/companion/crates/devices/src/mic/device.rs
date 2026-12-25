//! Where audio from the phone goes: the platform's input device, fed by a task of its own.

use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::bridge::OsName;
use tokio::io::{AsyncWrite, AsyncWriteExt};
use tokio::sync::{mpsc, oneshot, watch};
use tokio::time::timeout;

use super::rules::{MAC_FEED_UID, MAX_QUEUED_BYTES, pipe_source_args};
use crate::computer::{Computer, last_line, printed};
use crate::{lock, random_hex};

pub(super) const MAC_FEED: &str = "calmos-mic-feed";
const START: Duration = Duration::from_secs(5);

/// Audio on its way to the device. Closing it ends the device.
#[derive(Clone)]
pub(super) struct Device {
    chunks: Arc<Mutex<Option<mpsc::UnboundedSender<Vec<u8>>>>>,
    queued: Arc<AtomicUsize>,
    closed: watch::Sender<bool>,
}

/// Says once whether audio can go in, or why not.
type Ready = oneshot::Receiver<Result<(), String>>;

struct Feed {
    chunks: mpsc::UnboundedReceiver<Vec<u8>>,
    queued: Arc<AtomicUsize>,
    closed: watch::Receiver<bool>,
    ready: Option<oneshot::Sender<Result<(), String>>>,
}

impl Device {
    pub(super) fn open(computer: &Computer) -> (Self, Ready) {
        let (tx, chunks) = mpsc::unbounded_channel();
        let (closing, closed) = watch::channel(false);
        let (ready, is_ready) = oneshot::channel();
        let queued = Arc::new(AtomicUsize::new(0));
        let mut feed = Feed { chunks, queued: queued.clone(), closed, ready: Some(ready) };
        let computer = computer.clone();
        tokio::spawn(async move {
            let done = if computer.os == OsName::Darwin { mac(&computer, &mut feed).await } else { linux(&computer, &mut feed).await };
            if let (Err(why), Some(ready)) = (done, feed.ready.take()) {
                let _ = ready.send(Err(why));
            }
        });
        (Self { chunks: Arc::new(Mutex::new(Some(tx))), queued, closed: closing }, is_ready)
    }

    /// Dropped when the device is behind already: this audio would only add delay.
    pub(super) fn write(&self, chunk: &[u8]) {
        if self.queued.load(Ordering::Relaxed) > MAX_QUEUED_BYTES {
            return;
        }
        if let Some(chunks) = &*lock(&self.chunks) {
            self.queued.fetch_add(chunk.len(), Ordering::Relaxed);
            let _ = chunks.send(chunk.to_vec());
        }
    }

    pub(super) fn close(&self) {
        lock(&self.chunks).take();
        self.closed.send_replace(true);
    }
}

impl Feed {
    async fn until_closed(closed: &mut watch::Receiver<bool>) {
        let _ = closed.wait_for(|closed| *closed).await;
    }

    /// Hands the device its audio until it is closed or stops taking it.
    async fn pump(&mut self, mut out: impl AsyncWrite + Unpin) {
        if let Some(ready) = self.ready.take() {
            let _ = ready.send(Ok(()));
        }
        let write = async {
            while let Some(chunk) = self.chunks.recv().await {
                let written = out.write_all(&chunk).await;
                self.queued.fetch_sub(chunk.len(), Ordering::Relaxed);
                if written.is_err() {
                    break;
                }
            }
        };
        tokio::select! {
            () = write => {}
            () = Self::until_closed(&mut self.closed) => {}
        }
    }
}

/// Mac: calmos-mic-feed opens the driver's hidden feed device by its UID and plays what it reads
/// on stdin into it; the driver loops that into the visible CalmOS Phone Mic input. It prints
/// "ready" once the device runs.
async fn mac(computer: &Computer, feed: &mut Feed) -> Result<(), String> {
    let mut command = computer.command(computer.mic_part(MAC_FEED));
    command.arg(MAC_FEED_UID).stdin(Stdio::piped()).stdout(Stdio::piped()).stderr(Stdio::piped());
    let mut child = command.spawn().map_err(|e| e.to_string())?;
    let (Some(stdin), Some(stdout), Some(stderr)) = (child.stdin.take(), child.stdout.take(), child.stderr.take()) else {
        return Err("The phone mic driver did not start".to_owned());
    };
    let (mut said, mut complaint) = (printed(stdout, 400), printed(stderr, 400));
    let started = tokio::select! {
        started = timeout(START, said.wait_for(|text| text.contains("ready"))) => started.map(|said| said.is_ok()),
        () = Feed::until_closed(&mut feed.closed) => return Err("Stopped".to_owned()),
    };
    match started {
        Ok(true) => {}
        Ok(false) => return Err(last_line(&mut complaint).await.unwrap_or_else(|| "The phone mic driver stopped".to_owned())),
        Err(_) => return Err("The phone mic driver did not start".to_owned()),
    }
    // The helper ends by itself once its stdin closes; the drop kills one that hangs.
    feed.pump(stdin).await;
    let _ = timeout(Duration::from_secs(1), child.wait()).await;
    Ok(())
}

/// A folder only this person can open, for the pipe, gone when dropped.
struct Scratch(PathBuf);

impl Scratch {
    fn new() -> std::io::Result<Self> {
        let dir = std::env::temp_dir().join(format!("calmos-mic-{}", random_hex::<6>()));
        #[cfg(unix)]
        std::os::unix::fs::DirBuilderExt::mode(&mut std::fs::DirBuilder::new(), 0o700).create(&dir)?;
        #[cfg(not(unix))]
        std::fs::create_dir(&dir)?;
        Ok(Self(dir))
    }
}

impl Drop for Scratch {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

/// Linux: a pipe source reading a FIFO, loaded with pactl for the length of the call and unloaded
/// after, so the input is listed only while it works.
async fn linux(computer: &Computer, feed: &mut Feed) -> Result<(), String> {
    let failed = || "Could not add the CalmOS Phone Mic input".to_owned();
    let dir = Scratch::new().map_err(|e| e.to_string())?;
    let fifo = dir.0.join("mic");
    let path = fifo.to_string_lossy();
    computer.run("mkfifo", &["-m", "600", &path]).await?;
    let module: u32 =
        computer.run("pactl", &pipe_source_args(&path).each_ref().map(String::as_str)).await?.parse().map_err(|_| failed())?;
    let opened = tokio::select! {
        opened = timeout(START, open_fifo(&fifo)) => opened.unwrap_or_else(|_| Err(failed())),
        () = Feed::until_closed(&mut feed.closed) => Err("Stopped".to_owned()),
    };
    let done = match opened {
        Ok(out) => {
            feed.pump(out).await;
            Ok(())
        }
        Err(why) => Err(why),
    };
    let _ = computer.run("pactl", &["unload-module", &module.to_string()]).await;
    done
}

/// A pipe opens for writing only once the source reads it.
#[cfg(unix)]
async fn open_fifo(path: &Path) -> Result<tokio::net::unix::pipe::Sender, String> {
    /// "No such device or address": nothing reads the pipe yet.
    const ENXIO: i32 = 6;
    loop {
        match tokio::net::unix::pipe::OpenOptions::new().open_sender(path) {
            Err(e) if e.raw_os_error() == Some(ENXIO) => tokio::time::sleep(Duration::from_millis(20)).await,
            opened => return opened.map_err(|e| e.to_string()),
        }
    }
}

#[cfg(not(unix))]
async fn open_fifo(_: &Path) -> Result<tokio::io::Sink, String> {
    Err("This computer can’t use the phone as a mic yet".to_owned())
}
