//! The socket the browser extension (apps/desktop/extension) talks to, on this computer only.

use std::io;
use std::sync::Arc;
use std::time::Duration;

use futures_util::{SinkExt, StreamExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::task::JoinSet;
use tokio::time::timeout;
use tokio_tungstenite::accept_hdr_async_with_config;
use tokio_tungstenite::tungstenite::Message;
use tokio_tungstenite::tungstenite::handshake::server::{ErrorResponse, Request, Response};
use tokio_tungstenite::tungstenite::http::StatusCode;
use tokio_tungstenite::tungstenite::protocol::WebSocketConfig;

use super::{Deep, parse_send};
use crate::{Task, lock};

/// Where the extension looks.
pub const PORT: u16 = 47812;
/// Pings, and Send to phone text.
const MAX_MESSAGE: usize = 1 << 20;

impl Deep {
    /// Opens the extension's socket on `port`, 0 for any free one, and says which it got.
    pub async fn listen(self: &Arc<Self>, port: u16) -> io::Result<u16> {
        let listener = TcpListener::bind(("127.0.0.1", port)).await?;
        let port = listener.local_addr()?.port();
        let deep = Arc::downgrade(self);
        let server = Task::spawn(async move {
            // Dropped with this task, and its clients with it.
            let mut clients = JoinSet::new();
            loop {
                tokio::select! {
                    Ok((stream, _)) = listener.accept() => {
                        let Some(deep) = deep.upgrade() else { return };
                        clients.spawn(async move { deep.serve(stream).await });
                    }
                    Some(_) = clients.join_next() => {}
                    // The system would not give another connection for now.
                    else => tokio::time::sleep(Duration::from_secs(1)).await,
                }
            }
        });
        lock(&self.state).server = Some(server);
        Ok(port)
    }

    pub fn stop(&self) {
        lock(&self.state).server = None;
    }

    /// Web pages can open localhost sockets too: only browser extensions with the key get in.
    #[allow(clippy::result_large_err)] // The library's own signature.
    fn admit(&self, request: &Request, response: Response) -> Result<Response, ErrorResponse> {
        let origin = request.headers().get("origin").and_then(|v| v.to_str().ok()).unwrap_or_default();
        let from_extension = ["chrome-extension://", "moz-extension://"].iter().any(|scheme| origin.starts_with(scheme));
        let token = request.uri().query().unwrap_or_default().split('&').find_map(|pair| pair.strip_prefix("token="));
        let key = &self.app.settings().extension_token;
        if from_extension && !key.is_empty() && token == Some(key) {
            return Ok(response);
        }
        let mut refusal = ErrorResponse::new(None);
        *refusal.status_mut() = StatusCode::UNAUTHORIZED;
        Err(refusal)
    }

    async fn serve(&self, stream: TcpStream) {
        let mut news = self.news.subscribe();
        let key = news.borrow_and_update().key;
        let config = WebSocketConfig::default().max_message_size(Some(MAX_MESSAGE)).max_frame_size(Some(MAX_MESSAGE));
        let admit = |request: &Request, response| self.admit(request, response);
        let greeted = timeout(Duration::from_secs(10), accept_hdr_async_with_config(stream, admit, Some(config))).await;
        let Ok(Ok(mut socket)) = greeted else { return };
        let _here = Here::new(self);
        while socket.send(Message::text(self.message())).await.is_ok() {
            tokio::select! {
                Ok(()) = news.changed() => {
                    if news.borrow_and_update().key != key {
                        let _ = socket.close(None).await;
                        return;
                    }
                }
                sent = next_message(&mut socket) => match sent {
                    Some(Message::Text(text)) => {
                        if let Some(sent) = parse_send(&text) {
                            self.listener.send(sent);
                        }
                    }
                    Some(_) => {}
                    None => return,
                }
            }
        }
    }
}

/// The next message it sent itself; `None` once it left.
async fn next_message(socket: &mut tokio_tungstenite::WebSocketStream<TcpStream>) -> Option<Message> {
    loop {
        match socket.next().await?.ok()? {
            Message::Close(_) => return None,
            message @ (Message::Text(_) | Message::Binary(_)) => return Some(message),
            _ => {}
        }
    }
}

/// Counts one connected extension until it leaves, however it does.
struct Here<'a>(&'a Deep);

impl<'a> Here<'a> {
    fn new(deep: &'a Deep) -> Self {
        lock(&deep.state).clients += 1;
        deep.app.changed();
        Self(deep)
    }
}

impl Drop for Here<'_> {
    fn drop(&mut self) {
        lock(&self.0.state).clients -= 1;
        self.0.app.changed();
    }
}
