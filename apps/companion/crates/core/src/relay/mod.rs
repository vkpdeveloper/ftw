//! The relay route (docs/companion-protocol-relay.md): a WebSocket to the relay, joined there to
//! the phone's own in the pair's room, carrying the same Noise-encrypted byte stream as a TCP
//! connection. [`RelaySocket`] is that WebSocket as a byte stream, so the handshake and everything
//! after run on it unchanged.

pub mod account;
#[cfg(test)]
mod tests;
mod web_socket;

use std::pin::Pin;
use std::task::{Context, Poll, ready};
use std::time::Duration;
use std::{fmt, io};

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD as BASE64URL;
use bytes::{Buf, Bytes};
use calm_types::Millis;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};
use tokio::time::timeout;
use tokio_tungstenite::tungstenite::Message;

use self::web_socket::WebSocket;
use crate::hex;
use crate::noise::{Key, random, sha256};
use crate::pair_uri::encode_component;

pub const RELAY_URL: &str = "https://calmos-relay.pages.dev";
/// The dial address that means "this phone's room on the relay".
pub const RELAY_HOST: &str = "relay";
/// Most bytes sent and not yet acked by the other side.
pub const RELAY_WINDOW: u64 = 4 << 20;
/// An ack goes back once this much more has arrived since the last one.
pub const RELAY_ACK_EVERY: u64 = 128 << 10;
/// The longest binary message.
const MAX_MESSAGE: u64 = 64 << 10;
/// Close code: the other side left.
pub const PEER_LEFT: u16 = 4000;
/// Close code: another connection of this device took this one's place.
pub const REPLACED: u16 = 4001;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum RelayRole {
    Phone,
    Computer,
}

impl RelayRole {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Phone => "phone",
            Self::Computer => "computer",
        }
    }
}

/// The pair's room: both sides work it out from the two static public keys they swapped when pairing.
pub fn relay_room(phone: &Key, computer: &Key) -> String {
    hex::encode(&sha256(&[b"calmos-relay-room-v1", phone, computer])[..16])
}

/// PKCE S256 (RFC 7636), for signing in.
#[derive(Clone, PartialEq, Eq)]
pub struct Pkce {
    pub verifier: String,
    /// base64url(SHA-256(ASCII verifier)).
    pub challenge: String,
}

impl Pkce {
    pub fn generate() -> Self {
        Self::from_verifier(BASE64URL.encode(random::<32>()))
    }

    pub fn from_verifier(verifier: String) -> Self {
        Self { challenge: BASE64URL.encode(sha256(&[verifier.as_bytes()])), verifier }
    }
}

/// A token is refreshed once it has fewer than 10 days left (`expires_at` in Unix ms).
pub fn needs_refresh(expires_at: Millis, now: Millis) -> bool {
    expires_at - now < 10 * 24 * 60 * 60_000
}

#[derive(Clone, PartialEq, Eq)]
pub struct RelayAccess {
    /// The relay's base URL, `https://..`.
    pub url: String,
    pub token: String,
}

impl fmt::Debug for RelayAccess {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "RelayAccess({})", self.url)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum RelayError {
    /// The relay turned the connection away with this HTTP status. 401: the token is no good, sign
    /// in again.
    Refused(u16),
    /// It closed the WebSocket with this code before the other side came.
    Closed(u16),
    /// `peer_wait` went by.
    NotInRoom,
    TimedOut,
    /// `on_wait` gave up on the room.
    GaveUp(String),
    Failed(String),
}

impl fmt::Display for RelayError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Refused(401) => f.write_str("signed out of the relay"),
            Self::Refused(status) => write!(f, "relay answered {status}"),
            Self::Closed(code) => write!(f, "relay closed {code}"),
            Self::NotInRoom => f.write_str("the phone is not in the room"),
            Self::TimedOut => f.write_str("Opening handshake has timed out"),
            Self::GaveUp(reason) | Self::Failed(reason) => f.write_str(reason),
        }
    }
}

impl std::error::Error for RelayError {}

#[derive(Clone, Debug)]
pub struct RelayOpen {
    pub room: String,
    pub role: RelayRole,
    /// How long the WebSocket may take to open.
    pub open_within: Duration,
    /// How long to wait in the room for the other side; `None` waits until it comes or the
    /// connection ends.
    pub peer_wait: Option<Duration>,
    /// WebSocket pings this often; the connection is gone when no pong came back by the next one.
    pub ping_every: Duration,
}

/// Opens a connection in the room and waits there for the other side. Resolves once it is there,
/// ready for the Noise handshake. Dropping the future gives up on the room.
///
/// `on_wait` hears the relay's `wait`, once: in the room, the other side not yet. It gets the
/// region the room is in (`None` from a relay that does not say), and an error gives up on the room.
pub async fn open_relay(
    access: &RelayAccess,
    open: RelayOpen,
    on_wait: impl FnOnce(Option<String>) -> Result<(), String>,
) -> Result<RelaySocket, RelayError> {
    let path = format!("/v1/connect?room={}&role={}", encode_component(&open.room), open.role.as_str());
    let mut ws = WebSocket::open(access, &path, open.open_within, open.ping_every).await?;
    let mut on_wait = Some(on_wait);
    let joined = async {
        loop {
            let message = match ws.next().await {
                Some(Ok(Message::Text(text))) => serde_json::from_str::<Value>(&text).unwrap_or_default(),
                Some(Ok(_)) => continue,
                Some(Err(error)) => return Err(RelayError::Failed(error.to_string())),
                None => return Err(RelayError::Closed(ws.close_code.unwrap_or_default())),
            };
            match message["t"].as_str() {
                Some("peer") => return Ok(()),
                Some("wait") => {
                    if let Some(on_wait) = on_wait.take() {
                        on_wait(message["region"].as_str().map(str::to_owned)).map_err(RelayError::GaveUp)?;
                    }
                }
                _ => {}
            }
        }
    };
    match open.peer_wait {
        Some(wait) => timeout(wait, joined).await.unwrap_or(Err(RelayError::NotInRoom))?,
        None => joined.await?,
    }
    Ok(RelaySocket { ws, unread: Bytes::new(), received: 0, acked_received: 0, sent: 0, acked: 0 })
}

/// A relay WebSocket after `peer`, as a byte stream like a TCP socket. Binary messages in are the
/// stream; text ones are the relay's or the phone's acks. While [`RELAY_WINDOW`] bytes wait for the
/// other side's acks it takes no more, as a full TCP send buffer would, so what backs off on a slow
/// socket backs off here too.
///
/// Reading is what hears acks and answers pings, so a socket must be read while it is written.
pub struct RelaySocket {
    ws: WebSocket,
    unread: Bytes,
    received: u64,
    acked_received: u64,
    sent: u64,
    acked: u64,
}

impl RelaySocket {
    /// How the WebSocket closed, once it did: [`PEER_LEFT`], [`REPLACED`], 1009 too big, 1006 lost.
    pub fn close_code(&self) -> Option<u16> {
        self.ws.close_code
    }

    fn heard(&mut self, text: &str) {
        let Ok(message) = serde_json::from_str::<Value>(text) else { return };
        let Some(bytes) = message["n"].as_u64().filter(|_| message["t"] == "ack") else { return };
        if bytes > self.acked && bytes <= self.sent {
            self.acked = bytes;
            self.ws.wake_writer();
        }
    }
}

impl AsyncRead for RelaySocket {
    fn poll_read(self: Pin<&mut Self>, cx: &mut Context<'_>, buf: &mut ReadBuf<'_>) -> Poll<io::Result<()>> {
        let this = self.get_mut();
        while this.unread.is_empty() {
            match ready!(this.ws.poll_message(cx)) {
                Some(Ok(Message::Binary(bytes))) => {
                    this.received += bytes.len() as u64;
                    if this.received - this.acked_received >= RELAY_ACK_EVERY {
                        this.acked_received = this.received;
                        this.ws.queue(Message::text(json!({ "t": "ack", "n": this.received }).to_string()));
                    }
                    this.unread = bytes;
                }
                Some(Ok(Message::Text(text))) => this.heard(&text),
                Some(Ok(_)) => {}
                Some(Err(error)) => return Poll::Ready(Err(error)),
                None => return Poll::Ready(Ok(())),
            }
        }
        // The ack goes even if nothing is read for a while.
        if let Poll::Ready(Err(error)) = this.ws.poll_flush(cx) {
            return Poll::Ready(Err(error));
        }
        let size = this.unread.len().min(buf.remaining());
        buf.put_slice(&this.unread[..size]);
        this.unread.advance(size);
        Poll::Ready(Ok(()))
    }
}

impl AsyncWrite for RelaySocket {
    fn poll_write(self: Pin<&mut Self>, cx: &mut Context<'_>, bytes: &[u8]) -> Poll<io::Result<usize>> {
        let this = self.get_mut();
        this.ws.set_writer(cx);
        // One message at a time, so what is not written yet counts as such with the caller.
        ready!(this.ws.poll_flush(cx))?;
        let room = (RELAY_WINDOW - (this.sent - this.acked)).min(MAX_MESSAGE).min(bytes.len() as u64);
        if room == 0 && !bytes.is_empty() {
            // The next ack wakes the writer.
            return Poll::Pending;
        }
        this.ws.queue(Message::Binary(Bytes::copy_from_slice(&bytes[..room as usize])));
        this.sent += room;
        if let Poll::Ready(Err(error)) = this.ws.poll_flush(cx) {
            return Poll::Ready(Err(error));
        }
        Poll::Ready(Ok(room as usize))
    }

    fn poll_flush(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        let this = self.get_mut();
        this.ws.set_writer(cx);
        this.ws.poll_flush(cx)
    }

    fn poll_shutdown(self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        let this = self.get_mut();
        this.ws.set_writer(cx);
        this.ws.queue_close();
        this.ws.poll_flush(cx)
    }
}
