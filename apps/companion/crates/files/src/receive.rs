//! One announced file from the phone, written to disk.

use std::fs::File;
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::sync::{Arc, mpsc};
use std::time::Duration;

use bytes::Bytes;
use calm_core::{AcceptOptions, Peer, Refused, RequestOptions, Wire, sink};
use calm_types::protocol::FileOffer;
use serde_json::{Value, json};
use tokio::sync::oneshot;
use tokio::task::spawn_blocking;

use crate::names::with_suffix;
use crate::stop::{Stop, is_stopped, stopped};

/// Largest file a phone may offer: anything bigger is refused rather than written.
pub const MAX_OFFER_BYTES: u64 = 256 * 1024 * 1024 * 1024;

/// How long the phone may take to answer with a file's stream.
const ASK_FILE: Duration = Duration::from_secs(20);

/// A file the phone announced in `message`. One whose size makes no sense is told to stop.
pub fn offer_in(peer: &Peer, message: &Wire) -> Option<FileOffer> {
    let stream = message.stream()?;
    let size = message.fields.get("size").and_then(whole).filter(|size| *size <= MAX_OFFER_BYTES);
    let Some(size) = size else {
        refuse(peer, stream);
        return None;
    };
    let text = |field| message.str(field).unwrap_or_default().to_owned();
    Some(FileOffer { stream, name: text("name"), size, mime: text("mime"), clip: message.bool("clip") })
}

/// A size as JSON has it: 12 and 12.0 are the same number there.
fn whole(value: &Value) -> Option<u64> {
    value.as_u64().or_else(|| value.as_f64().filter(|size| *size >= 0.0 && size.fract() == 0.0).map(|size| size as u64))
}

fn refuse(peer: &Peer, stream: u32) {
    peer.send("stream.cancel", json!({ "stream": stream }));
}

/// Asks for a file with `t`, `photos.get` or `files.get`.
pub(crate) async fn ask_file(peer: &Peer, t: &str, params: Value) -> Result<FileOffer, Refused> {
    let answer = peer.request(t, params, RequestOptions::timeout(ASK_FILE)).await?;
    offer_in(peer, &answer).ok_or_else(|| Refused { code: "failed".into(), msg: "The phone could not send it".into() })
}

/// Writes an announced stream to `target`, through a .part file beside it; true once all of it is
/// there. An offer with no sensible size is refused. A stream that runs past the size it declared,
/// is stopped by `stop`, or can't be written here is cancelled and its .part file deleted.
/// `progress` hears the bytes so far, on the peer's task.
pub async fn receive_to(
    peer: &Peer,
    offer: &FileOffer,
    target: &Path,
    stop: Option<&Stop>,
    progress: impl FnMut(u64) + Send + 'static,
) -> bool {
    receive(peer, offer, target, with_suffix(target, ".part"), stop, progress).await
}

/// [`receive_to`] with no .part file, where only `target` may be written, such as one Finder waits for.
pub async fn receive_exactly(
    peer: &Peer,
    offer: &FileOffer,
    target: &Path,
    stop: Option<&Stop>,
    progress: impl FnMut(u64) + Send + 'static,
) -> bool {
    receive(peer, offer, target, target.to_owned(), stop, progress).await
}

async fn receive(
    peer: &Peer,
    offer: &FileOffer,
    target: &Path,
    part: PathBuf,
    stop: Option<&Stop>,
    mut progress: impl FnMut(u64) + Send + 'static,
) -> bool {
    let FileOffer { stream, size, .. } = *offer;
    if is_stopped(stop) || size > MAX_OFFER_BYTES {
        refuse(peer, stream);
        return false;
    }
    // Written on another thread, so a slow disk never holds up the phone's other messages.
    let (chunks, waiting) = mpsc::channel::<Bytes>();
    let path = part.clone();
    let writing = spawn_blocking(move || write_all(&path, &waiting));
    let (done, mut ended) = oneshot::channel();
    let mut received = 0;
    let canceller = peer.clone();
    let data = move |chunk: Bytes| {
        let after = received + chunk.len() as u64;
        // The writer hung up: it could not write.
        if after > size || chunks.send(chunk).is_err() {
            canceller.cancel_incoming(stream);
            return;
        }
        received = after;
        progress(received);
    };
    let end = move |ok| {
        let _ = done.send(ok);
    };
    peer.accept_stream(stream, sink(data, end), AcceptOptions::default());
    let ok = tokio::select! {
        ok = &mut ended => ok,
        () = stopped(stop) => {
            peer.cancel_incoming(stream);
            ended.await
        }
    };
    let written = writing.await.is_ok_and(|written| written.is_ok());
    // Stop can still come while the last of it is written.
    let fine = ok == Ok(true) && written && !is_stopped(stop);
    if fine && (part == target || tokio::fs::rename(&part, target).await.is_ok()) {
        return true;
    }
    let _ = tokio::fs::remove_file(&part).await;
    false
}

fn write_all(path: &Path, chunks: &mpsc::Receiver<Bytes>) -> io::Result<()> {
    let mut file = File::create(path)?;
    for chunk in chunks {
        file.write_all(&chunk)?;
    }
    Ok(())
}

/// Moves a file to the Trash. It may take a moment: it is called on a blocking thread.
pub type Trash = Arc<dyn Fn(&Path) -> io::Result<()> + Send + Sync>;

/// The Trash of this system.
pub fn system_trash() -> Trash {
    #[allow(unused_mut)]
    let mut bin = trash::TrashContext::new();
    // The crate's own choice scripts Finder, which needs the person's leave.
    #[cfg(target_os = "macos")]
    trash::macos::TrashContextExtMacos::set_delete_method(&mut bin, trash::macos::DeleteMethod::NsFileManager);
    Arc::new(move |path| bin.delete(path).map_err(io::Error::other))
}

/// `arrived`, whole by now, takes the place of `wanted`; what is there goes to the Trash. False
/// when it can't: both are then still here, or the old one is in the Trash and the new one keeps
/// the name it came under.
pub async fn take_place(arrived: &Path, wanted: &Path, trash: &Trash) -> bool {
    let (arrived, wanted, trash) = (arrived.to_owned(), wanted.to_owned(), trash.clone());
    let swap = move || -> io::Result<bool> {
        if wanted.exists() {
            trash(&wanted)?;
        }
        if wanted.exists() {
            return Ok(false);
        }
        std::fs::rename(arrived, wanted)?;
        Ok(true)
    };
    spawn_blocking(swap).await.is_ok_and(|done| done.unwrap_or(false))
}

#[cfg(test)]
mod tests;
