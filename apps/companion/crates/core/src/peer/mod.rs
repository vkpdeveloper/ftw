//! One connected device: JSON messages, requests with replies, streams and keep-alive over a
//! [`Session`]. Both the computer and the fake phone use it.

mod io;
mod state;
mod streams;
#[cfg(test)]
mod tests;
mod watch;

use std::collections::HashSet;
use std::fmt;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_types::protocol::Feature;
use calm_types::requests::Request;
use serde::Serialize;
use serde_json::json;
use tokio::io::{AsyncRead, AsyncWrite};
use tokio::sync::mpsc::{UnboundedReceiver, unbounded_channel};
use tokio::sync::{Notify, watch as watch_channel};
use tokio::time::{Instant, timeout_at};

pub use self::streams::{
    AcceptOptions, LIVE_ACK_EVERY, LIVE_QUEUED_STREAM_BYTES, MAX_QUEUED_STREAM_BYTES, MAX_STREAM_CHUNK, StreamSink, sink,
};
pub use self::watch::Cadence;

use self::io::{Clock, Out};
use self::state::{Answer, Kept, Pending, State, failed};
use crate::lean::{ReplyCache, same_reply};
use crate::noise::{self, Key};
use crate::session::Session;
use crate::wire::{Encoded, Wire};
use crate::{Refused, lock};

const REQUEST_TIMEOUT: Duration = Duration::from_secs(30);
/// Streaming answers can run long; each delta restarts the clock.
const PROGRESS_TIMEOUT: Duration = Duration::from_secs(60);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Side {
    Desktop,
    Phone,
}

/// What a connection tells its owner, in order. They wait in the channel until read, so nothing is
/// missed while a connection changes hands.
#[derive(Clone, Debug, PartialEq)]
pub enum PeerEvent {
    /// An event or a request from the other side. A request has an [`Wire::id`].
    Message(Wire),
    /// The link turned suspect (a ping went unanswered), or answered again after that.
    Quiet(bool),
    /// The last event, with why unless [`Peer::close`] was called.
    Closed(Option<String>),
}

pub type PeerEvents = UnboundedReceiver<PeerEvent>;

#[derive(Default)]
pub struct RequestOptions {
    /// 30 s when not set.
    pub timeout: Option<Duration>,
    /// Gets the `assistant.delta` and `chats.step` events of this request, each of which gives it
    /// another 60 s. Called while the request is awaited.
    pub on_progress: Option<Box<dyn FnMut(Wire) + Send>>,
    /// The `hash` of the answer the caller still has: when the phone's is the same, only `same: true`
    /// comes back.
    pub have: Option<String>,
}

impl RequestOptions {
    pub fn timeout(timeout: Duration) -> Self {
        Self { timeout: Some(timeout), ..Self::default() }
    }

    pub fn on_progress(self, on_progress: impl FnMut(Wire) + Send + 'static) -> Self {
        Self { on_progress: Some(Box::new(on_progress)), ..self }
    }
}

struct Inner {
    remote_static: Key,
    handshake_hash: [u8; 32],
    clock: Arc<Clock>,
    /// Taken before the lock inside `out`, never after it.
    state: Mutex<State>,
    out: Arc<Out>,
    /// A deadline may have moved.
    changed: Notify,
    closed: watch_channel::Sender<bool>,
}

impl Inner {
    fn close(&self, reason: Option<String>) {
        let Some((mailboxes, events)) = lock(&self.state).close() else { return };
        // Said before `out` wakes whoever waits for room, so they see it.
        self.closed.send_replace(true);
        self.out.close();
        for mailbox in mailboxes {
            mailbox.deliver();
        }
        let _ = events.send(PeerEvent::Closed(reason));
    }
}

struct Handle(Arc<Inner>);

impl Drop for Handle {
    fn drop(&mut self) {
        self.0.close(None);
    }
}

/// A handle to one connection; clones share it, and are equal. The connection closes when the last
/// one is dropped, so a task that only waits for it should not hold one forever.
#[derive(Clone)]
pub struct Peer(Arc<Handle>);

impl PartialEq for Peer {
    fn eq(&self, other: &Self) -> bool {
        Arc::ptr_eq(&self.0, &other.0)
    }
}

impl fmt::Debug for Peer {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "Peer({})", noise::fingerprint(self.remote_static()))
    }
}

/// Takes a request off the books once it is answered, given up or dropped.
struct Waiting {
    inner: Arc<Inner>,
    id: i64,
}

impl Drop for Waiting {
    fn drop(&mut self) {
        lock(&self.inner.state).pending.remove(&self.id);
    }
}

impl Peer {
    /// Starts the tasks of a connection. Must be called inside a tokio runtime.
    pub fn start<S>(session: Session<S>, side: Side) -> (Self, PeerEvents)
    where
        S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
    {
        let Session { stream, reader, keys, .. } = session;
        let (events, receiver) = unbounded_channel();
        let (clock, out) = (Arc::new(Clock::new()), Arc::new(Out::new(keys.send)));
        let inner = Arc::new(Inner {
            remote_static: keys.remote_static,
            handshake_hash: keys.handshake_hash,
            state: Mutex::new(State::new(side, out.clone(), clock.clone(), events)),
            clock,
            out,
            changed: Notify::new(),
            closed: watch_channel::Sender::new(false),
        });
        let (read, write) = tokio::io::split(stream);
        tokio::spawn(io::write(inner.clone(), write));
        tokio::spawn(io::read(inner.clone(), read, reader, keys.receive));
        (Self(Arc::new(Handle(inner))), receiver)
    }

    fn inner(&self) -> &Arc<Inner> {
        &self.0.0
    }

    /// The other side's static public key.
    pub fn remote_static(&self) -> &Key {
        &self.inner().remote_static
    }

    pub fn handshake_hash(&self) -> &[u8; 32] {
        &self.inner().handshake_hash
    }

    /// The 6 digits both screens show while pairing.
    pub fn pairing_code(&self) -> String {
        noise::pairing_code(self.handshake_hash())
    }

    /// Sends a message that wants no answer. `params` are its other fields: a struct, a `json!({..})`,
    /// or `()` for none. Nothing happens once the connection is closed.
    pub fn send(&self, t: &str, params: impl Serialize) {
        self.send_wire(&Wire::new(t, params));
    }

    pub fn send_wire(&self, message: &Wire) {
        let zjson = self.has_feature(Feature::Zjson);
        // Encoded outside the lock: a long reply takes a moment to compress.
        self.inner().out.json(&Encoded::new(message, zjson));
    }

    /// Asks the other side for something. The request goes out now, and stops waiting for its
    /// answer when the future is dropped. The answer comes back whole, with [`Wire::stream`] when
    /// it announces one.
    pub fn request<P: Serialize>(
        &self,
        t: &str,
        params: P,
        options: RequestOptions,
    ) -> impl Future<Output = Result<Wire, Refused>> + Send + use<P> {
        let sent = self.start_request(Wire::new(t, params), options.have);
        let mut deadline = Instant::now() + options.timeout.unwrap_or(REQUEST_TIMEOUT);
        let mut on_progress = options.on_progress;
        async move {
            let (_waiting, mut answers) = sent?;
            let mut late = "The phone did not answer";
            loop {
                match timeout_at(deadline, answers.recv()).await {
                    Ok(Some(Answer::Done(answer))) => return answer,
                    Ok(Some(Answer::Progress(message))) => {
                        deadline = Instant::now() + PROGRESS_TIMEOUT;
                        late = "The phone stopped answering";
                        if let Some(on_progress) = &mut on_progress {
                            on_progress(message);
                        }
                    }
                    Ok(None) => return Err(failed("Phone disconnected")),
                    Err(_) => return Err(failed(late)),
                }
            }
        }
    }

    fn start_request(&self, mut request: Wire, have: Option<String>) -> Result<(Waiting, UnboundedReceiver<Answer>), Refused> {
        let inner = self.inner();
        let mut state = lock(&inner.state);
        if state.is_closed() {
            return Err(failed("Phone is not connected"));
        }
        let interactive = !request.fields.contains_key("stream");
        let cache = state.replies.clone().filter(|_| interactive && state.lists(Feature::Same));
        let kept = cache.map(|cache| {
            let key = ReplyCache::key(&request);
            Kept { held: cache.get(&key), cache, key, have }
        });
        if let Some(held) = kept.as_ref().and_then(|kept| kept.held.as_ref()) {
            request.fields.insert("have".into(), held.hash.clone().into());
        }
        let id = state.next_id;
        state.next_id += 1;
        request.fields.insert("id".into(), id.into());
        let (answers, receiver) = unbounded_channel();
        state.pending.insert(id, Pending { answers, interactive, kept });
        state.send(&request);
        Ok((Waiting { inner: inner.clone(), id }, receiver))
    }

    /// [`Peer::request`] with a request's own type and answer.
    pub fn ask<R: Request>(&self, request: R) -> impl Future<Output = Result<R::Answer, Refused>> + Send + use<R> {
        self.ask_with(request, RequestOptions::default())
    }

    /// An answer that does not fit its type is refused as `failed`.
    pub fn ask_with<R: Request>(
        &self,
        request: R,
        options: RequestOptions,
    ) -> impl Future<Output = Result<R::Answer, Refused>> + Send + use<R> {
        let answer = self.request(R::T, request, options);
        async move { answer.await?.parse().map_err(|_| failed("Something went wrong")) }
    }

    /// Answers the request with this id.
    pub fn reply(&self, id: i64, data: impl Serialize) {
        let mut reply = Wire::new("ok", data);
        reply.fields.insert("re".into(), id.into());
        self.send_wire(&reply);
    }

    /// Answers `request` with `data`. To a side that listed `same`, a list it already holds goes
    /// back as `same: true`, and any other list with its `hash`.
    pub fn reply_to(&self, request: &Wire, data: impl Serialize) {
        let Some(id) = request.id() else { return };
        let data = Wire::new("ok", data).fields;
        self.reply(id, if self.has_feature(Feature::Same) { same_reply(request, data) } else { data });
    }

    pub fn reply_error(&self, id: i64, refused: &Refused) {
        self.send("err", json!({ "re": id, "code": refused.code, "msg": refused.msg }));
    }

    /// Whether the other side's last hello listed `feature`; false until it says hello.
    pub fn has_feature(&self, feature: Feature) -> bool {
        lock(&self.inner().state).lists(feature)
    }

    /// Everything the other side's last hello listed.
    pub fn remote_features(&self) -> HashSet<String> {
        lock(&self.inner().state).features.clone()
    }

    /// Where replies are kept for `have`: one cache per phone, so a new connection keeps them.
    /// Used only once the other side's hello lists `same`.
    pub fn set_replies(&self, replies: ReplyCache) {
        lock(&self.inner().state).replies = Some(replies);
    }

    /// A live stream (the phone's screen) starts or ends on this link: while one runs it is
    /// watched closely, with a ping every half second of quiet and gone after 6 s.
    pub fn set_live(&self, live: bool) {
        let inner = self.inner();
        let mut state = lock(&inner.state);
        state.watch.live = live;
        state.retick(inner.clock.now());
        inner.changed.notify_one();
    }

    pub fn is_live(&self) -> bool {
        lock(&self.inner().state).watch.live
    }

    /// Whether a ping has gone unanswered for too long ([`PeerEvent::Quiet`]).
    pub fn is_quiet(&self) -> bool {
        lock(&self.inner().state).watch.suspect
    }

    /// How many messages came in over this link: a later count that is higher shows the other side
    /// was there in between.
    pub fn inputs(&self) -> u64 {
        lock(&self.inner().state).watch.received
    }

    /// How closely the link is watched now.
    pub fn cadence(&self) -> Cadence {
        let inner = self.inner();
        let state = lock(&inner.state);
        state.watch.cadence(state.traffic(), inner.clock.now())
    }

    /// Something suggests the link may be gone (the phone came back to the relay, this computer's
    /// network changed): a ping now, and the link turns suspect after 750 ms if nothing answers
    /// (longer on a slow route or while a file moves), watched closely or not.
    pub fn probe(&self) {
        let inner = self.inner();
        let mut state = lock(&inner.state);
        if !state.is_closed() && state.watch.pinged_at.is_none() {
            state.ping(inner.clock.now(), true);
            inner.changed.notify_one();
        }
    }

    /// Unknown message types are ignored, logged once each.
    pub fn log_unknown(&self, t: &str) {
        if lock(&self.inner().state).unknown_logged.insert(t.to_owned()) {
            println!("[peer] ignoring unknown message {t}");
        }
    }

    /// Closes the connection. What was sent before still goes out, for up to a second.
    pub fn close(&self) {
        self.inner().close(None);
    }

    /// Closes it with a reason for [`PeerEvent::Closed`].
    pub fn close_with(&self, reason: impl Into<String>) {
        self.inner().close(Some(reason.into()));
    }

    pub fn is_closed(&self) -> bool {
        *self.inner().closed.borrow()
    }

    /// Resolves once the connection is closed, without keeping it open.
    pub fn closed(&self) -> impl Future<Output = ()> + Send + use<> {
        let mut closed = self.inner().closed.subscribe();
        async move {
            let _ = closed.wait_for(|closed| *closed).await;
        }
    }
}
