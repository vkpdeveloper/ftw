//! The phone protocol: Noise, framing, the peer, the relay (docs/companion-protocol.md).
//!
//! A session starts from any byte stream (TCP, a [`relay::RelaySocket`], `tokio::io::duplex`):
//!
//! ```no_run
//! # use calm_core::{Peer, PeerEvent, Side, initiate, noise::KeyPair};
//! # use calm_types::requests::SmsThreads;
//! # async fn dial(key: &KeyPair) -> Result<(), Box<dyn std::error::Error>> {
//! let socket = tokio::net::TcpStream::connect("192.168.1.20:47811").await?;
//! socket.set_nodelay(true)?;
//! let session = initiate(socket, key, |_phone_says, phone_key| match phone_key {
//!     [0, ..] => Err("a different phone answered"),
//!     _ => Ok(br#"{"name":"Desk","platform":"linux","mode":"connect"}"#.to_vec()),
//! })
//! .await?;
//! let (peer, mut events) = Peer::start(session, Side::Desktop);
//! peer.send("hello", serde_json::json!({ "v": 1, "app": "1.0", "features": ["sms"] }));
//! let threads = peer.ask(SmsThreads { limit: Some(60) }).await.map_err(|refused| refused.msg)?.threads;
//! while let Some(event) = events.recv().await {
//!     match event {
//!         PeerEvent::Message(message) => println!("{} {}", message.t, threads.len()),
//!         PeerEvent::Quiet(_) => {}
//!         PeerEvent::Closed(reason) => println!("{reason:?}"),
//!     }
//! }
//! # Ok(()) }
//! ```

pub mod ack_window;
pub mod framing;
pub mod hex;
pub mod lean;
pub mod noise;
pub mod pair_uri;
pub mod peer;
pub mod relay;
pub mod session;
#[cfg(any(test, feature = "testing"))]
pub mod testing;
pub mod wire;

pub use calm_types::bridge::Refused;
pub use lean::ReplyCache;
pub use peer::{AcceptOptions, Peer, PeerEvent, PeerEvents, RequestOptions, Side, StreamSink, sink};
pub use session::{HandshakeError, Session, initiate, respond};
pub use wire::Wire;

/// A panic elsewhere never leaves these states half-written, so a poisoned lock is still good.
pub(crate) fn lock<T: ?Sized>(mutex: &std::sync::Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
}
