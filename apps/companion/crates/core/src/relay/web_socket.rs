//! A WebSocket to the relay: opened with the token, kept alive with pings.

use std::collections::VecDeque;
use std::future::poll_fn;
use std::io;
use std::net::SocketAddr;
use std::sync::{Arc, OnceLock};
use std::task::{Context, Poll, Waker, ready};
use std::time::Duration;

use bytes::Bytes;
use futures_util::{SinkExt, StreamExt};
use tokio::net::{TcpStream, lookup_host};
use tokio::task::JoinSet;
use tokio::time::{Instant, Interval, MissedTickBehavior, interval_at, sleep, timeout};
use tokio_tungstenite::tungstenite::client::ClientRequestBuilder;
use tokio_tungstenite::tungstenite::error::ProtocolError;
use tokio_tungstenite::tungstenite::http::Uri;
use tokio_tungstenite::tungstenite::protocol::frame::coding::CloseCode;
use tokio_tungstenite::tungstenite::protocol::{CloseFrame, WebSocketConfig};
use tokio_tungstenite::tungstenite::{Error, Message};
use tokio_tungstenite::{Connector, MaybeTlsStream, WebSocketStream, client_async_tls_with_config};

use super::{RelayAccess, RelayError};

/// The next address of a host is tried after this long, beside the ones before it.
const NEXT_ADDRESS: Duration = Duration::from_millis(250);
const NO_CODE: u16 = 1005;
const LOST: u16 = 1006;

/// Mozilla's roots, and always ring: rustls refuses to choose when an app links two providers. Ring
/// is deprecated there for having no post-quantum key exchange, but it needs no C toolchain on any
/// system, and all the relay carries for a pair is encrypted end to end inside.
#[expect(deprecated)]
fn tls() -> Arc<rustls::ClientConfig> {
    static CONFIG: OnceLock<Arc<rustls::ClientConfig>> = OnceLock::new();
    let make = || {
        let roots = rustls::RootCertStore { roots: webpki_roots::TLS_SERVER_ROOTS.to_vec() };
        let config = rustls::ClientConfig::builder_with_provider(Arc::new(rustls::crypto::ring::default_provider()))
            .with_safe_default_protocol_versions()
            .expect("ring has the default TLS versions")
            .with_root_certificates(roots)
            .with_no_client_auth();
        Arc::new(config)
    };
    CONFIG.get_or_init(make).clone()
}

/// The first of a host's addresses that answers, so a network whose IPv6 leads nowhere costs a
/// moment and not the whole wait.
async fn connect(host: &str, port: u16) -> io::Result<TcpStream> {
    let addresses: Vec<SocketAddr> = lookup_host((host, port)).await?.collect();
    let mut attempts = JoinSet::new();
    for (address, turn) in addresses.into_iter().zip(0..) {
        attempts.spawn(async move {
            sleep(NEXT_ADDRESS * turn).await;
            TcpStream::connect(address).await
        });
    }
    let mut failure = io::Error::new(io::ErrorKind::NotFound, "no address for the relay");
    while let Some(attempt) = attempts.join_next().await {
        match attempt? {
            Ok(stream) => {
                stream.set_nodelay(true)?;
                return Ok(stream);
            }
            Err(error) => failure = error,
        }
    }
    Err(failure)
}

pub(super) struct WebSocket {
    ws: WebSocketStream<MaybeTlsStream<TcpStream>>,
    /// Waits for the message before it to leave.
    queue: VecDeque<Message>,
    /// The WebSocket took a message whose bytes may not have left yet.
    unflushed: bool,
    /// Reading writes too (acks, pings, pongs), and the WebSocket remembers only the last task that
    /// did: this wakes the writer when its turn comes.
    writer: Option<Waker>,
    ping: Interval,
    /// Whether the last ping was answered.
    answered: bool,
    closing: bool,
    ended: bool,
    pub close_code: Option<u16>,
}

impl WebSocket {
    /// `path` with its query, on the relay's host.
    pub async fn open(access: &RelayAccess, path: &str, within: Duration, ping_every: Duration) -> Result<Self, RelayError> {
        let failed = |error: &dyn std::fmt::Display| RelayError::Failed(error.to_string());
        let base: Uri = access.url.parse().map_err(|error| failed(&error))?;
        let secure = base.scheme_str() != Some("http");
        let (Some(authority), Some(host)) = (base.authority(), base.host()) else {
            return Err(RelayError::Failed("the relay's address is not a URL".into()));
        };
        let port = base.port_u16().unwrap_or(if secure { 443 } else { 80 });
        let scheme = if secure { "wss" } else { "ws" };
        let uri: Uri = format!("{scheme}://{authority}{path}").parse().map_err(|error| failed(&error))?;
        let request = ClientRequestBuilder::new(uri).with_header("authorization", format!("Bearer {}", access.token));
        let opening = async {
            let stream = connect(host.trim_matches(['[', ']']), port).await.map_err(|error| failed(&error))?;
            // Written straight on, not gathered: what waits here is not seen by the caller.
            let config = WebSocketConfig::default().write_buffer_size(0);
            match client_async_tls_with_config(request, stream, Some(config), Some(Connector::Rustls(tls()))).await {
                Ok((ws, _)) => Ok(ws),
                Err(Error::Http(response)) => Err(RelayError::Refused(response.status().as_u16())),
                Err(error) => Err(failed(&error)),
            }
        };
        let ws = timeout(within, opening).await.unwrap_or(Err(RelayError::TimedOut))?;
        let mut ping = interval_at(Instant::now() + ping_every, ping_every);
        ping.set_missed_tick_behavior(MissedTickBehavior::Delay);
        Ok(Self {
            ws,
            queue: VecDeque::new(),
            unflushed: false,
            writer: None,
            ping,
            answered: true,
            closing: false,
            ended: false,
            close_code: None,
        })
    }

    pub fn queue(&mut self, message: Message) {
        self.queue.push_back(message);
    }

    pub fn queue_close(&mut self) {
        if !std::mem::replace(&mut self.closing, true) {
            self.queue.push_back(Message::Close(Some(CloseFrame { code: CloseCode::Normal, reason: "".into() })));
        }
    }

    pub fn set_writer(&mut self, cx: &Context<'_>) {
        match &mut self.writer {
            Some(writer) => writer.clone_from(cx.waker()),
            None => self.writer = Some(cx.waker().clone()),
        }
    }

    pub fn wake_writer(&self) {
        if let Some(writer) = &self.writer {
            writer.wake_by_ref();
        }
    }

    /// Sends what is queued; ready once all of it left.
    pub fn poll_flush(&mut self, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
        loop {
            if self.unflushed {
                match ready!(self.ws.poll_flush_unpin(cx)) {
                    // A close that crossed the other side's.
                    Ok(()) | Err(Error::ConnectionClosed) => {}
                    Err(error) => return Poll::Ready(Err(io_error(error))),
                }
                self.unflushed = false;
                self.wake_writer();
            }
            if self.queue.is_empty() {
                return Poll::Ready(Ok(()));
            }
            ready!(self.ws.poll_ready_unpin(cx)).map_err(io_error)?;
            if let Some(message) = self.queue.pop_front() {
                self.ws.start_send_unpin(message).map_err(io_error)?;
                self.unflushed = true;
            }
        }
    }

    /// The next text or binary message; `None` once the connection ended.
    pub fn poll_message(&mut self, cx: &mut Context<'_>) -> Poll<Option<io::Result<Message>>> {
        while !self.ended {
            if self.ping.poll_tick(cx).is_ready() {
                if !std::mem::replace(&mut self.answered, false) {
                    self.close_code = Some(LOST);
                    self.ended = true;
                    break;
                }
                self.queue(Message::Ping(Bytes::new()));
                continue;
            }
            match self.ws.poll_next_unpin(cx) {
                Poll::Ready(Some(Ok(message @ (Message::Text(_) | Message::Binary(_))))) => return Poll::Ready(Some(Ok(message))),
                Poll::Ready(Some(Ok(Message::Pong(_)))) => self.answered = true,
                // Both have an answer of their own waiting now.
                Poll::Ready(Some(Ok(Message::Ping(_)))) => self.unflushed = true,
                Poll::Ready(Some(Ok(Message::Close(frame)))) => {
                    self.close_code = Some(frame.map_or(NO_CODE, |frame| frame.code.into()));
                    self.unflushed = true;
                }
                Poll::Ready(Some(Ok(Message::Frame(_)))) => {}
                Poll::Ready(None | Some(Err(Error::ConnectionClosed | Error::AlreadyClosed)))
                | Poll::Ready(Some(Err(Error::Protocol(ProtocolError::ResetWithoutClosingHandshake)))) => {
                    self.close_code.get_or_insert(LOST);
                    self.ended = true;
                }
                Poll::Ready(Some(Err(error))) => {
                    self.close_code.get_or_insert(LOST);
                    self.ended = true;
                    return Poll::Ready(Some(Err(io_error(error))));
                }
                Poll::Pending => {
                    // Nothing more is said after a close, so only a real failure matters here.
                    if let Poll::Ready(Err(error)) = self.poll_flush(cx)
                        && self.close_code.is_none()
                    {
                        self.ended = true;
                        return Poll::Ready(Some(Err(error)));
                    }
                    return Poll::Pending;
                }
            }
        }
        Poll::Ready(None)
    }

    pub async fn next(&mut self) -> Option<io::Result<Message>> {
        poll_fn(|cx| self.poll_message(cx)).await
    }
}

fn io_error(error: Error) -> io::Error {
    match error {
        Error::Io(error) => error,
        error => io::Error::other(error),
    }
}
