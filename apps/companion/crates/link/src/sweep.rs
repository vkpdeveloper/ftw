//! Finds phones on the same Wi-Fi when mDNS can't: networks that block multicast (many office,
//! guest and mesh Wi-Fi), or a computer that never got the mDNS answer.
//!
//! Every address on this computer's own private /24 is tried on the phone port; a host that answers
//! gets a peek at handshake message 2, which carries the phone's name and key. The peek uses a
//! throwaway key and stops before message 3, so this computer's own key never leaves it and the
//! phone shows nothing: it only sees an attempt that times out.

use std::sync::Mutex;
use std::time::Duration;

use calm_core::initiate;
use calm_core::noise::{KeyPair, fingerprint};
use serde_json::Value;
use tokio::net::TcpStream;
use tokio::task::JoinSet;
use tokio::time::timeout;

use crate::hosts::{is_private_v4, unique};
use crate::lock;

const CONNECT_TIMEOUT: Duration = Duration::from_millis(700);
const PEEK_TIMEOUT: Duration = Duration::from_secs(3);
const PARALLEL: usize = 48;
/// Even a computer on several networks sweeps a few at most.
const MAX_SUBNETS: usize = 3;
const MAX_NAME: usize = 80;

/// A phone seen on the same Wi-Fi.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct LanPhone {
    pub name: String,
    pub fingerprint: Option<String>,
    pub addresses: Vec<String>,
    pub port: u16,
}

/// The addresses to try, from this computer's own IPv4 addresses: every other host on the /24 of
/// each private one (Tailscale's 100.64.0.0/10 is not private here, and the tailnet has its own
/// list). Larger networks are cut to the /24 around this computer, which is where a home or office
/// router puts phones.
pub fn sweep_targets(own: &[String]) -> Vec<String> {
    let private = own.iter().filter(|address| is_private_v4(address));
    let prefixes = unique(private.filter_map(|address| Some(address.rsplit_once('.')?.0.to_owned())));
    let all = prefixes.iter().take(MAX_SUBNETS).flat_map(|prefix| (1..=254).map(move |host| format!("{prefix}.{host}")));
    all.filter(|address| !own.contains(address)).collect()
}

/// The phone answering at `host`, from its message 2, or `None` when nothing there speaks the
/// companion protocol.
pub async fn peek_phone(host: String, port: u16) -> Option<LanPhone> {
    let socket = timeout(CONNECT_TIMEOUT, TcpStream::connect((host.as_str(), port))).await.ok()?.ok()?;
    let found = Mutex::new(None);
    let own = KeyPair::generate();
    let peek = initiate(socket, &own, |payload, key| {
        // A phone always sends JSON; anything else is still a key, named by its address.
        let info: Value = serde_json::from_slice(payload).unwrap_or_default();
        let name = info["name"].as_str().filter(|name| !name.is_empty()).unwrap_or(&host);
        *lock(&found) = Some((name.chars().take(MAX_NAME).collect(), fingerprint(key)));
        Err("peeked")
    });
    let _ = timeout(PEEK_TIMEOUT, peek).await;
    let (name, fingerprint) = lock(&found).take()?;
    Some(LanPhone { name, fingerprint: Some(fingerprint), addresses: vec![host], port })
}

/// Every phone found at `targets`, by address.
pub async fn sweep_lan(targets: Vec<String>, port: u16) -> Vec<LanPhone> {
    let mut targets = targets.into_iter();
    let mut peeks: JoinSet<_> = targets.by_ref().take(PARALLEL).map(|host| peek_phone(host, port)).collect();
    let mut found = Vec::new();
    while let Some(peeked) = peeks.join_next().await {
        found.extend(peeked.ok().flatten());
        if let Some(host) = targets.next() {
            peeks.spawn(peek_phone(host, port));
        }
    }
    found.sort_by(|a, b| a.addresses.cmp(&b.addresses));
    found
}

#[cfg(test)]
mod tests {
    use calm_core::testing::FakePhone;

    use super::*;

    #[test]
    fn the_sweep_covers_the_24_of_each_private_address_not_tailscale() {
        let targets = sweep_targets(&["192.168.1.20".into(), "100.72.30.98".into()]);
        assert_eq!(targets.len(), 253);
        assert_eq!((targets[0].as_str(), targets[252].as_str()), ("192.168.1.1", "192.168.1.254"));
        assert!(!targets.contains(&"192.168.1.20".to_owned()));
        assert!(sweep_targets(&["100.72.30.98".into()]).is_empty());
    }

    #[tokio::test]
    async fn a_sweep_reads_name_and_key_and_the_phone_never_gets_a_session() {
        let phone = FakePhone::new("Nord");
        let port = phone.listen().await.port();
        let found = LanPhone { name: "Nord".into(), fingerprint: Some(phone.id()), addresses: vec!["127.0.0.1".into()], port };
        // Nothing listens at the second one.
        assert_eq!(sweep_lan(vec!["127.0.0.1".into(), "127.0.0.2".into()], port).await, [found]);
        // The computer stopped before the last handshake message.
        tokio::time::sleep(Duration::from_millis(50)).await;
        assert!(phone.peer().is_none());
    }
}
