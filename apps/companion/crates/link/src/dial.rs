//! Opening a connection to a phone at one address, on each kind of route.

use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::hex;
use calm_core::relay::{RelayError, RelayOpen, RelayRole, RelaySocket, open_relay, relay_room};
use socket2::{SockRef, TcpKeepalive};
use tokio::io::{AsyncRead, AsyncWrite};
use tokio::net::TcpStream;
use tokio::task::JoinSet;
use tokio::time::{Instant, sleep_until, timeout};

use crate::link::Computer;
use crate::lock;
use crate::usb::endpoint_of;

pub(crate) const DIAL_TIMEOUT: Duration = Duration::from_secs(4);
/// Tailscale dials start a fresh connect this often beside the ones under way ([`dial_eager`]).
const REDIAL: Duration = Duration::from_millis(500);
const KEEPALIVE: Duration = Duration::from_secs(15);
/// A dial over the relay has this long to open the WebSocket.
const RELAY_OPEN: Duration = Duration::from_secs(6);
/// Relay connections ping this often, and count as gone with no pong by the next one.
const RELAY_PING: Duration = Duration::from_secs(30);

pub(crate) trait Stream: AsyncRead + AsyncWrite + Unpin + Send {}

impl<T: AsyncRead + AsyncWrite + Unpin + Send> Stream for T {}

pub(crate) type ByteStream = Box<dyn Stream>;

pub(crate) async fn dial(host: &str, port: u16, within: Duration) -> Result<TcpStream, String> {
    // A USB address is the port adb forwards to the phone, on this computer.
    let connect = TcpStream::connect(endpoint_of(host, port));
    let stream = timeout(within, connect).await.map_err(|_| "timed out")?.map_err(|error| error.to_string())?;
    let _ = stream.set_nodelay(true);
    let _ = SockRef::from(&stream).set_tcp_keepalive(&TcpKeepalive::new().with_time(KEEPALIVE));
    Ok(stream)
}

/// [`dial`], with a fresh connect every [`REDIAL`] beside the ones under way, the first to connect
/// winning. A Tailscale route that just came back (the phone changed networks) then answers the next
/// SYN, not the system's next retry, which can be seconds away. They all end at the one deadline, and
/// a refusal ends it at once.
pub(crate) async fn dial_eager(host: &str, port: u16, within: Duration) -> Result<TcpStream, String> {
    let deadline = Instant::now() + within;
    let mut dials = JoinSet::new();
    loop {
        let (host, now) = (host.to_owned(), Instant::now());
        dials.spawn(async move { dial(&host, port, deadline - now).await });
        let again = now + REDIAL;
        tokio::select! {
            Some(first) = dials.join_next() => return first.map_err(|error| error.to_string())?,
            () = sleep_until(again), if again + REDIAL < deadline => {}
        }
    }
}

/// Dials `host`, then `fallback` if `host` does not answer. Gives the address that did.
pub(crate) async fn dial_first<S, F>(host: &str, fallback: Option<&str>, dial: impl Fn(String) -> F) -> Result<(S, String), String>
where
    F: Future<Output = Result<S, String>>,
{
    let error = match dial(host.to_owned()).await {
        Ok(stream) => return Ok((stream, host.to_owned())),
        Err(error) => error,
    };
    let fallback = fallback.filter(|fallback| *fallback != host).ok_or(error)?;
    Ok((dial(fallback.to_owned()).await?, fallback.to_owned()))
}

/// The regions of the rooms where a relay try waits for the phone. A call that went to a connection
/// of the phone's that had just gone is lost, so it can be called there again.
#[derive(Clone, Default)]
pub(crate) struct Rings(Arc<Mutex<Vec<Arc<str>>>>);

impl Rings {
    pub fn regions(&self) -> Vec<Arc<str>> {
        lock(&self.0).clone()
    }
}

struct Ringing(Rings, Arc<str>);

impl Drop for Ringing {
    fn drop(&mut self) {
        lock(&self.0.0).retain(|region| !Arc::ptr_eq(region, &self.1));
    }
}

/// The relay route: opens the room of this computer and the phone with this key (hex), calls the
/// phone there on the account connection once the relay says where the room is, and waits `peer_wait`
/// for it. `pair` asks it to pair.
pub(crate) async fn call_into_room(
    computer: &Computer,
    phone_key: &str,
    peer_wait: Duration,
    pair: bool,
    rings: &Rings,
) -> Result<RelaySocket, String> {
    let signed_in = computer.relay.as_deref().and_then(|relay| Some((relay, relay.access()?.0)));
    let (relay, access) = signed_in.ok_or("signed out of the relay")?;
    let key = hex::decode(phone_key).ok_or("the phone has no key")?;
    let open = RelayOpen {
        room: relay_room(&key, &computer.key.public),
        role: RelayRole::Computer,
        open_within: RELAY_OPEN,
        peer_wait: Some(peer_wait),
        ping_every: RELAY_PING,
    };
    let mut ringing = None;
    let opened = open_relay(&access, open, |region| {
        let region = region.filter(|region| !region.is_empty()).ok_or("the relay did not say where the room is")?;
        if !relay.call(phone_key, &region, pair) {
            return Err("not connected to the account on the relay".into());
        }
        let region: Arc<str> = region.into();
        lock(&rings.0).push(region.clone());
        ringing = Some(Ringing(rings.clone(), region));
        Ok(())
    });
    opened.await.map_err(|error| {
        if error == RelayError::Refused(401) {
            relay.refused();
        }
        error.to_string()
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn pairing_falls_back_to_the_other_address_only_when_the_first_does_not_answer() {
        for (host, fallback, answers, result) in [
            ("lan", Some("tail"), &["lan", "tail"][..], Ok("lan")),
            ("lan", Some("tail"), &["tail"], Ok("tail")),
            ("lan", None, &["tail"], Err("no lan")),
            ("lan", Some("lan"), &[], Err("no lan")),
            ("lan", Some("tail"), &[], Err("no tail")),
        ] {
            let dial = |host: String| async move { if answers.contains(&host.as_str()) { Ok(()) } else { Err(format!("no {host}")) } };
            let won = dial_first(host, fallback, dial).await.map(|((), host)| host);
            assert_eq!(won, result.map(str::to_owned).map_err(str::to_owned));
        }
    }

    #[tokio::test]
    async fn an_eager_dial_ends_at_a_refusal() {
        let port = std::net::TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
        let began = Instant::now();
        let error = dial_eager("127.0.0.1", port, Duration::from_secs(4)).await.unwrap_err();
        assert_ne!(error, "timed out");
        // Windows itself tries a closed port again for two seconds before it says so.
        assert!(began.elapsed() < if cfg!(windows) { Duration::from_secs(4) } else { REDIAL });
    }
}
