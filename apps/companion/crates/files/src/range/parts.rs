use std::pin::Pin;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use bytes::Bytes;
use calm_core::{AcceptOptions, Peer, RequestOptions, sink};
use calm_types::Millis;
use calm_types::bridge::PhoneItem;
use calm_types::protocol::MediaPart;
use serde_json::json;
use tokio::sync::oneshot;

use super::BROKE_OFF;

const ASK_WAIT: Duration = Duration::from_secs(20);

/// Where the bytes of a part come from, and how to stop them.
pub trait Feed: Send + Sync {
    /// Each chunk goes to `data`; then `end` hears whether it all came as it was sent.
    fn take(&self, data: Box<dyn FnMut(Bytes) + Send>, end: Box<dyn FnOnce(bool) + Send>);
    fn cancel(&self);
}

/// What the phone says of the file as it starts sending a part of it.
pub struct PartReply {
    /// The whole file's.
    pub size: u64,
    /// Empty when the phone does not say.
    pub mime: String,
    pub modified: Option<Millis>,
    pub offset: Option<u64>,
    pub length: Option<u64>,
    pub feed: Arc<dyn Feed>,
}

type Asked = Pin<Box<dyn Future<Output = Result<PartReply, String>> + Send>>;

/// Asks the phone for a part: its offset and length.
pub type AskPart = Arc<dyn Fn(u64, u64) -> Asked + Send + Sync>;

/// The phone's connection by now, whatever route it is on; `None` while it is away.
pub type PeerSource = Arc<dyn Fn() -> Option<Peer> + Send + Sync>;

struct PeerFeed {
    peer: Peer,
    stream: u32,
    taken: AtomicBool,
}

impl Feed for PeerFeed {
    fn take(&self, data: Box<dyn FnMut(Bytes) + Send>, end: Box<dyn FnOnce(bool) + Send>) {
        self.taken.store(true, Ordering::Relaxed);
        self.peer.accept_stream(self.stream, sink(data, end), AcceptOptions::default());
    }

    fn cancel(&self) {
        if self.taken.load(Ordering::Relaxed) {
            self.peer.cancel_incoming(self.stream);
        } else {
            self.peer.send("stream.cancel", json!({ "stream": self.stream }));
        }
    }
}

/// Parts of a video or phone file, over whatever route the phone is on when each is asked for.
pub fn phone_parts(item: &PhoneItem, peer: PeerSource) -> AskPart {
    let (t, id) = match item {
        PhoneItem::File(entry) => ("files.get", ("path", entry.path.clone())),
        PhoneItem::Photo { id, .. } | PhoneItem::Video { id, .. } => ("photos.get", ("photoId", id.clone())),
    };
    Arc::new(move |offset, length| {
        let (peer, (field, value)) = (peer(), id.clone());
        Box::pin(async move {
            let peer = peer.ok_or("The phone is away")?;
            let params = json!({ field: value, "offset": offset, "length": length });
            let answer = peer.request(t, params, RequestOptions::timeout(ASK_WAIT)).await.map_err(|refused| refused.msg)?;
            let part: MediaPart = answer.parse().map_err(|_| {
                if let Some(stream) = answer.stream() {
                    peer.send("stream.cancel", json!({ "stream": stream }));
                }
                "The phone sent another part"
            })?;
            let MediaPart { stream, size, mime, offset, length, modified, .. } = part;
            let feed = Arc::new(PeerFeed { peer, stream, taken: AtomicBool::new(false) });
            Ok(PartReply { size, mime, modified, offset, length, feed })
        })
    })
}

/// The first `length` bytes of a file, on their own.
pub async fn first_part(ask: &AskPart, length: u64) -> Result<Vec<u8>, String> {
    let reply = ask(0, length).await?;
    let want = reply.length.unwrap_or(reply.size).min(length);
    let (whole, ended) = oneshot::channel();
    let bytes = Arc::new(std::sync::Mutex::new(Vec::new()));
    let into = bytes.clone();
    reply.feed.take(
        Box::new(move |chunk| crate::lock(&into).extend_from_slice(&chunk)),
        Box::new(move |ok| {
            let _ = whole.send(ok);
        }),
    );
    let ok = ended.await.unwrap_or(false);
    let bytes = std::mem::take(&mut *crate::lock(&bytes));
    if ok && bytes.len() as u64 >= want { Ok(bytes) } else { Err(BROKE_OFF.into()) }
}
