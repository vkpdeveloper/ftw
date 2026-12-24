//! What this crate's tests share.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};

use calm_core::noise::KeyPair;
use calm_core::relay::RelayAccess;
use calm_types::Millis;
use calm_types::protocol::Platform;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite};
use tokio::sync::mpsc::{UnboundedReceiver, UnboundedSender, unbounded_channel};

use crate::link::{Computer, RelayLocal};
use crate::lock;

/// A folder of its own under the system's temporary one, removed when dropped.
pub(crate) struct TempDir(PathBuf);

impl TempDir {
    pub fn new() -> Self {
        static NEXT: AtomicU64 = AtomicU64::new(0);
        let name = format!("calm-link-{}-{}", std::process::id(), NEXT.fetch_add(1, Ordering::Relaxed));
        let path = std::env::temp_dir().join(name);
        std::fs::create_dir_all(&path).unwrap();
        Self(path)
    }

    pub fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

/// Reads one HTTP request (its body only if it came with the head), answers it, and returns it.
pub(crate) async fn answer_http(mut stream: impl AsyncRead + AsyncWrite + Unpin, status: u16, body: &str) -> String {
    let mut request = Vec::new();
    while !request.windows(4).any(|window| window == b"\r\n\r\n") {
        assert_ne!(stream.read_buf(&mut request).await.unwrap(), 0, "the request was cut");
    }
    crate::http::respond(stream, &format!("{status} X"), "", body).await.unwrap();
    String::from_utf8(request).unwrap()
}

pub(crate) fn computer(relay: Option<Arc<dyn RelayLocal>>) -> Arc<Computer> {
    let features = Box::new(Vec::new);
    Arc::new(Computer { key: KeyPair::generate(), name: "Desk".into(), platform: Platform::Linux, version: "1".into(), features, relay })
}

/// A call to a phone on the account connection.
#[derive(Debug, PartialEq, Eq)]
pub(crate) struct Call {
    pub to: String,
    pub region: String,
    pub pair: bool,
}

/// This computer signed in to a relay, with one phone that may be on the account.
pub(crate) struct Account {
    pub access: Mutex<Option<RelayAccess>>,
    pub since: Mutex<Option<Millis>>,
    calls: UnboundedSender<Call>,
}

impl Account {
    pub fn on(access: RelayAccess) -> (Arc<Self>, UnboundedReceiver<Call>) {
        let (calls, called) = unbounded_channel();
        (Arc::new(Self { access: Mutex::new(Some(access)), since: Mutex::default(), calls }), called)
    }

    pub fn set_since(&self, since: Option<Millis>) {
        *lock(&self.since) = since;
    }
}

impl RelayLocal for Account {
    fn access(&self) -> Option<(RelayAccess, String)> {
        Some((lock(&self.access).clone()?, "acct-1".into()))
    }

    fn refused(&self) {}

    fn since(&self, _key: &str) -> Option<Millis> {
        *lock(&self.since)
    }

    fn call(&self, to: &str, region: &str, pair: bool) -> bool {
        self.calls.send(Call { to: to.into(), region: region.into(), pair }).is_ok()
    }
}
