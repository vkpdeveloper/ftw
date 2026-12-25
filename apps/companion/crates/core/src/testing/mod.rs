//! Fakes in process for tests, here and in other crates (the `testing` feature): a phone and a
//! relay. Everything stays on loopback or in memory.
//!
//! ```no_run
//! # use calm_core::{Peer, Refused, Side, initiate, testing::FakePhone};
//! # use calm_core::noise::KeyPair;
//! # use serde_json::json;
//! # async fn test() {
//! let phone = FakePhone::new("Fake Pixel");
//! phone.on("sms.threads", |_request| Ok(json!({ "threads": [] })));
//! phone.on_file("files.get", |_request| Ok((json!({ "size": 3, "mime": "text/plain" }), b"abc".to_vec())));
//! let address = phone.listen().await;
//! // .. point the code under test at `address`, with `phone.key()` as the paired phone's key ..
//! let hello = phone.next("hello").await;
//! phone.send("notif.removed", json!({ "key": "a" }));
//! # }
//! ```

mod relay;

use std::collections::HashMap;
use std::convert::Infallible;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use bytes::Bytes;
use serde::Serialize;
use serde_json::{Value, json};
use tokio::io::{AsyncRead, AsyncWrite, duplex};
use tokio::net::TcpListener;
use tokio::sync::{Notify, oneshot};
use tokio::task::AbortHandle;
use tokio::time::timeout;

pub use self::relay::{FakeRelay, REGION};
use crate::noise::{self, Key, KeyPair};
use crate::{AcceptOptions, HandshakeError, Peer, PeerEvent, PeerEvents, Refused, Side, Wire, hex, initiate, lock, respond, sink};

/// Long enough for a busy machine, short enough to fail a test.
const PATIENCE: Duration = Duration::from_secs(10);

/// A computer and a phone connected in memory: `(computer, phone)`.
pub async fn pair() -> ((Peer, PeerEvents), (Peer, PeerEvents)) {
    let (near, far) = duplex(256 * 1024);
    let (computer_key, phone_key) = (KeyPair::generate(), KeyPair::generate());
    let (computer, phone) =
        tokio::join!(initiate(near, &computer_key, |_, _| Ok::<_, Infallible>(b"{}".to_vec())), respond(far, &phone_key, b"{}"),);
    let (computer, phone) = (computer.expect("the handshake works"), phone.expect("the handshake works"));
    (Peer::start(computer, Side::Desktop), Peer::start(phone, Side::Phone))
}

/// Accepts a stream at once and collects it: its bytes when it ends well, `None` otherwise.
pub fn collect(peer: &Peer, stream: u32, options: AcceptOptions) -> impl Future<Output = Option<Vec<u8>>> + Send + use<> {
    let bytes = Arc::new(Mutex::new(Vec::new()));
    let (done, ended) = oneshot::channel();
    let into = bytes.clone();
    let end = move |ok| {
        let _ = done.send(ok);
    };
    peer.accept_stream(stream, sink(move |chunk: Bytes| lock(&into).extend_from_slice(&chunk), end), options);
    async move { ended.await.unwrap_or(false).then(|| std::mem::take(&mut *lock(&bytes))) }
}

/// What came in, kept until a test asks for it.
struct Heard<T> {
    items: Mutex<Vec<T>>,
    news: Notify,
}

impl<T> Default for Heard<T> {
    fn default() -> Self {
        Self { items: Mutex::default(), news: Notify::new() }
    }
}

impl<T> Heard<T> {
    fn push(&self, item: T) {
        lock(&self.items).push(item);
        self.news.notify_waiters();
    }

    /// The oldest item that fits, taken out; waits for it, and panics when it never comes.
    async fn next(&self, what: &str, fits: impl Fn(&T) -> bool) -> T {
        let wait = async {
            loop {
                let mut news = std::pin::pin!(self.news.notified());
                news.as_mut().enable();
                {
                    let mut items = lock(&self.items);
                    if let Some(at) = items.iter().position(&fits) {
                        return items.remove(at);
                    }
                }
                news.await;
            }
        };
        timeout(PATIENCE, wait).await.unwrap_or_else(|_| panic!("{what} never came"))
    }
}

/// A request as a [`FakePhone`] handler gets it, to answer any way and any time.
pub struct Call {
    pub peer: Peer,
    pub request: Wire,
}

impl Call {
    pub fn ok(&self, data: impl Serialize) {
        self.peer.reply_to(&self.request, data);
    }

    pub fn refuse(&self, code: &str, msg: &str) {
        if let Some(id) = self.request.id() {
            self.peer.reply_error(id, &Refused { code: code.into(), msg: msg.into() });
        }
    }

    /// Answers with `data` and a new stream in it, then sends `bytes` there.
    pub fn stream(&self, mut data: Value, bytes: Vec<u8>) {
        let stream = self.peer.alloc_stream();
        data["stream"] = stream.into();
        self.ok(data);
        send_bytes(&self.peer, stream, bytes);
    }

    /// Collects the stream the request announces.
    pub fn collect(&self) -> impl Future<Output = Option<Vec<u8>>> + Send + use<> {
        collect(&self.peer, self.request.stream().expect("the request announces a stream"), AcceptOptions::default())
    }
}

fn send_bytes(peer: &Peer, stream: u32, bytes: Vec<u8>) {
    let sending = peer.send_stream(stream, std::io::Cursor::new(bytes), |_| {});
    tokio::spawn(sending);
}

type Handler = Arc<Mutex<dyn FnMut(Call) + Send>>;

struct Phone {
    key: KeyPair,
    /// What it says in the handshake.
    payload: Mutex<Value>,
    /// Its answer to the computer's hello; null: none.
    hello: Mutex<Value>,
    handlers: Mutex<HashMap<String, Handler>>,
    heard: Heard<Wire>,
    connections: Heard<Value>,
    peer: Mutex<Option<Peer>>,
    listeners: Mutex<Vec<AbortHandle>>,
}

/// A phone that answers requests with closures and can send events and files. It answers the
/// computer's hello with its own, and refuses requests nobody set an answer for as `unsupported`.
/// Only its newest connection is kept. It hangs up when dropped.
pub struct FakePhone(Arc<Phone>);

impl FakePhone {
    pub fn new(name: &str) -> Self {
        Self::with_key(name, KeyPair::generate())
    }

    pub fn with_key(name: &str, key: KeyPair) -> Self {
        let features = ["same", "zjson", "fineAck", "slowPing"];
        Self(Arc::new(Phone {
            key,
            payload: Mutex::new(json!({ "name": name, "platform": "android", "pairing": false })),
            hello: Mutex::new(json!({ "v": 1, "app": "1.0", "features": features })),
            handlers: Mutex::default(),
            heard: Heard::default(),
            connections: Heard::default(),
            peer: Mutex::default(),
            listeners: Mutex::default(),
        }))
    }

    /// Its static public key, by which a computer knows it.
    pub fn key(&self) -> Key {
        self.0.key.public
    }

    pub fn key_hex(&self) -> String {
        hex::encode(&self.key())
    }

    pub fn id(&self) -> String {
        noise::fingerprint(&self.key())
    }

    /// What it says in the handshake from the next connection on, such as `pairing`, `qr` or `confirm`.
    pub fn set_payload(&self, payload: Value) {
        *lock(&self.0.payload) = payload;
    }

    /// The fields of its hello from the next one on; null says none.
    pub fn set_hello(&self, hello: Value) {
        *lock(&self.0.hello) = hello;
    }

    /// Answers requests of type `t`.
    pub fn on(&self, t: &str, mut answer: impl FnMut(&Wire) -> Result<Value, Refused> + Send + 'static) {
        self.on_call(t, move |call| match answer(&call.request) {
            Ok(data) => call.ok(data),
            Err(refused) => call.refuse(&refused.code, &refused.msg),
        });
    }

    /// Answers requests of type `t` with fields and a file, whose stream is put in for it.
    pub fn on_file(&self, t: &str, mut answer: impl FnMut(&Wire) -> Result<(Value, Vec<u8>), Refused> + Send + 'static) {
        self.on_call(t, move |call| match answer(&call.request) {
            Ok((data, bytes)) => call.stream(data, bytes),
            Err(refused) => call.refuse(&refused.code, &refused.msg),
        });
    }

    /// Hands over messages of type `t`, for answers that come late, in parts or not at all.
    pub fn on_call(&self, t: &str, handler: impl FnMut(Call) + Send + 'static) {
        lock(&self.0.handlers).insert(t.to_owned(), Arc::new(Mutex::new(handler)));
    }

    /// The oldest message of type `t` this was not asked for before; waits for it, and panics when
    /// none comes in 10 s.
    pub async fn next(&self, t: &str) -> Wire {
        self.0.heard.next(t, |message| message.t == t).await
    }

    /// How many messages of type `t` came that [`FakePhone::next`] has not handed out.
    pub fn waiting(&self, t: &str) -> usize {
        lock(&self.0.heard.items).iter().filter(|message| message.t == t).count()
    }

    /// Waits for a connection not returned before; what the computer said in its handshake.
    pub async fn next_connection(&self) -> Value {
        self.0.connections.next("a connection", |_| true).await
    }

    /// The connection now, if any.
    pub fn peer(&self) -> Option<Peer> {
        lock(&self.0.peer).clone().filter(|peer| !peer.is_closed())
    }

    /// Sends an event. Panics while no computer is connected.
    pub fn send(&self, t: &str, params: impl Serialize) {
        self.peer().expect("a computer is connected").send(t, params);
    }

    /// Announces a file with an event of type `t` (its stream is put in) and sends it. Returns the stream.
    pub fn send_file(&self, t: &str, mut params: Value, bytes: Vec<u8>) -> u32 {
        let peer = self.peer().expect("a computer is connected");
        let stream = peer.alloc_stream();
        params["stream"] = stream.into();
        peer.send(t, params);
        send_bytes(&peer, stream, bytes);
        stream
    }

    pub fn hang_up(&self) {
        if let Some(peer) = lock(&self.0.peer).take() {
            peer.close();
        }
    }

    /// Listens on a free loopback port until dropped.
    pub async fn listen(&self) -> SocketAddr {
        let listener = TcpListener::bind("127.0.0.1:0").await.expect("a loopback port");
        let address = listener.local_addr().expect("a bound address");
        let phone = self.0.clone();
        let accept = async move {
            while let Ok((socket, _)) = listener.accept().await {
                let _ = socket.set_nodelay(true);
                tokio::spawn(phone.clone().accept(socket));
            }
        };
        lock(&self.0.listeners).push(tokio::spawn(accept).abort_handle());
        address
    }

    /// Answers a computer on any byte stream: one end of `tokio::io::duplex`, a relay socket.
    pub async fn accept<S>(&self, stream: S) -> Result<Peer, HandshakeError>
    where
        S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
    {
        self.0.clone().accept(stream).await
    }
}

impl Drop for FakePhone {
    fn drop(&mut self) {
        for listener in lock(&self.0.listeners).drain(..) {
            listener.abort();
        }
        self.hang_up();
    }
}

impl Phone {
    async fn accept<S>(self: Arc<Self>, stream: S) -> Result<Peer, HandshakeError>
    where
        S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
    {
        let payload = lock(&self.payload).to_string();
        let session = respond(stream, &self.key, payload.as_bytes()).await?;
        let computer = serde_json::from_slice(&session.payload).unwrap_or_default();
        let (peer, mut events) = Peer::start(session, Side::Phone);
        *lock(&self.peer) = Some(peer.clone());
        self.connections.push(computer);
        let answering = self.clone();
        tokio::spawn(async move {
            while let Some(event) = events.recv().await {
                // The peer is reached through the phone, so hanging up is up to it.
                if let PeerEvent::Message(message) = event {
                    answering.heard(message);
                }
            }
        });
        Ok(peer)
    }

    fn heard(&self, message: Wire) {
        self.heard.push(message.clone());
        let Some(peer) = lock(&self.peer).clone() else { return };
        if message.t == "hello" {
            let hello = lock(&self.hello).clone();
            if !hello.is_null() {
                peer.send("hello", hello);
            }
        }
        let handler = lock(&self.handlers).get(&message.t).cloned();
        match (handler, message.id()) {
            (Some(handler), _) => lock(&handler)(Call { peer, request: message }),
            (None, Some(_)) => Call { peer, request: message }.refuse("unsupported", "The fake phone has no answer for this"),
            (None, None) => {}
        }
    }
}
