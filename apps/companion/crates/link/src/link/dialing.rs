//! Dialing a phone that is away, and how long to wait between dials.

use std::collections::HashMap;
use std::future::pending;
use std::pin::Pin;
use std::sync::{Arc, Mutex};
use std::time::Duration;

use calm_core::noise::fingerprint;
use calm_core::relay::RELAY_HOST;
use calm_core::{Peer, Side, hex, initiate};
use calm_logic::routes::{DialStage, RouteResult, dial_report, outcome_of};
use calm_logic_host::address::PHONE_PORT;
use calm_logic_mirror::linktiming::{ConnectKind, ConnectSample};
use calm_types::bridge::PathKind;
use serde_json::json;
use tokio::sync::mpsc::{UnboundedReceiver, unbounded_channel};
use tokio::time::Instant;

use super::{Computer, LinkEvent, Session, Shared};
use crate::dial::{ByteStream, Rings, call_into_room, dial, dial_eager};
use crate::hosts::{Seen, dial_hosts, in_subnets, path_of, same_tailnet_name, unique};
use crate::race::{Claim, RaceTiming, near_host, race_hosts};
use crate::timer::Task;
use crate::{lock, now_ms};

pub(super) const MIN_RETRY: Duration = Duration::from_secs(2);
/// Dials while nothing says the phone is around back off to this. Its coming back is noticed without
/// them: a change of network, a wake, mDNS, the sweep, the tailnet, the cable or Nearby's beacon each
/// dial at once ([`super::PhoneLink::kick`], [`super::PhoneLink::discovered`]).
const MAX_RETRY: Duration = Duration::from_secs(15 * 60);
/// ... and to this while the phone may be around with nothing to say so: seen somewhere but not
/// answering (CalmOS not running on it yet), or last on this Wi-Fi where mDNS has not shown it, so a
/// network that blocks mDNS would not tell of its return.
const NEAR_RETRY: Duration = Duration::from_secs(2 * 60);
/// How long a dial waits in the relay's room for the phone it called.
const RELAY_PEER: Duration = Duration::from_secs(8);

type Dialing = Pin<Box<dyn Future<Output = Result<ByteStream, String>> + Send>>;
/// Opens a connection to one address, within a time.
pub(super) type Dial = Box<dyn Fn(String, Duration) -> Dialing + Send + Sync>;

pub(super) fn real_dial(computer: Arc<Computer>, phone_key: String, rings: Rings) -> Dial {
    Box::new(move |host, within| {
        let (computer, phone_key, rings) = (computer.clone(), phone_key.clone(), rings.clone());
        Box::pin(async move {
            Ok::<ByteStream, _>(match path_of(&host) {
                PathKind::Relay => Box::new(call_into_room(&computer, &phone_key, RELAY_PEER, false, &rings).await?),
                PathKind::Tailscale => Box::new(dial_eager(&host, PHONE_PORT, within).await?),
                PathKind::Lan | PathKind::Usb => Box::new(dial(&host, PHONE_PORT, within).await?),
            })
        })
    })
}

/// The routes a phone was seen on.
#[derive(Clone, Copy, Default)]
pub(super) struct SeenOn {
    pub lan: bool,
    pub tailnet: bool,
    pub usb: bool,
}

impl SeenOn {
    pub fn any(self) -> bool {
        self.lan || self.tailnet || self.usb
    }
}

/// The longest wait between dials for a phone that is away. `visible`: mDNS, the sweep, the tailnet or
/// the cable sees it. `lan_here`: one of its Wi-Fi addresses is on this computer's network.
/// `mdns_seen`: mDNS showed it since this network came up, so mDNS works for it here.
fn retry_cap(visible: bool, lan_here: bool, mdns_seen: bool) -> Duration {
    if visible || (lan_here && !mdns_seen) { NEAR_RETRY } else { MAX_RETRY }
}

/// The wait after a dial that found nothing, and the one after that: 2 s, doubling, never past `cap`.
fn retry_waits(retry: Duration, cap: Duration) -> (Duration, Duration) {
    (retry.min(cap), (retry * 2).min(MAX_RETRY))
}

/// How each address that failed ended.
type Outcomes = Mutex<HashMap<String, RouteResult>>;

impl Shared {
    pub(super) fn kick(self: &Arc<Self>) {
        let dialing = {
            let mut state = self.state();
            if state.peer.is_some() || state.stopped {
                return;
            }
            state.retry = MIN_RETRY;
            state.again |= state.attempting.is_some();
            state.attempting.clone()
        };
        let Some(more) = dialing else { return self.schedule(Duration::ZERO) };
        // In a task of its own: the hosts ask the owner, which may hold its lock during this call.
        let link = self.clone();
        tokio::spawn(async move { more.send(link.hosts()) });
    }

    /// The next dial is this far away.
    pub(super) fn schedule(self: &Arc<Self>, wait: Duration) {
        let weak = Arc::downgrade(self);
        let timer = Task::after(wait, move || {
            let Some(link) = weak.upgrade() else { return };
            let dials = {
                let mut state = link.state();
                state.next_try = None;
                state.attempting.is_none() && state.peer.is_none() && !state.stopped
            };
            // Home words a dial under way as "Trying now" (no next try): publish it as it starts, not only when it ends.
            if dials {
                link.emit(LinkEvent::Changed);
                tokio::spawn(async move { link.attempt().await });
            }
        });
        {
            let mut state = self.state();
            state.next_try = Some(now_ms() + wait.as_millis() as i64);
            state.timer = Some(timer);
        }
        if !wait.is_zero() {
            self.emit(LinkEvent::Changed);
        }
    }

    /// Dials every route once.
    pub(super) async fn attempt(self: &Arc<Self>) {
        let (add, more) = unbounded_channel();
        let failed = {
            let mut state = self.state();
            // A failover under way dials every route already, and dials again when it ends with nothing.
            if state.attempting.is_some() || state.peer.is_some() || state.stopped || state.failover.is_some() {
                return;
            }
            state.attempting = Some(add);
            state.again = false;
            state.dropped.take()
        };
        let hosts = self.hosts();
        let seen = self.seen_on();
        let outcomes = Outcomes::default();
        let began = Instant::now();
        let won = self.race(&hosts, more, failed, &outcomes, pending()).await;
        self.state().attempting = None;
        let Some(((peer, events), host)) = won else {
            let tried: Vec<_> = lock(&outcomes).iter().map(|(host, result)| (path_of(host), *result)).collect();
            let on = |path| match path {
                PathKind::Lan => seen.lan,
                PathKind::Tailscale => seen.tailnet,
                PathKind::Usb => seen.usb,
                PathKind::Relay => false,
            };
            let report = dial_report(&tried, on, now_ms());
            let cap = self.retry_cap();
            let wait = {
                let mut state = self.state();
                if state.peer.is_some() || state.stopped {
                    return;
                }
                state.last_dial = Some(report);
                if state.again {
                    Duration::ZERO
                } else {
                    let (wait, next) = retry_waits(state.retry, cap);
                    state.retry = next;
                    wait
                }
            };
            return self.schedule(wait);
        };
        let taken = {
            let mut state = self.state();
            let taken = state.peer.is_some() || state.stopped;
            if !taken {
                let away_ms = state.lost_at.map(|lost| (now_ms() - lost) as f64);
                state.connects.add(ConnectSample { kind: ConnectKind::Dial, path: path_of(&host), ms: ms(began), away_ms });
            }
            taken
        };
        if taken {
            return peer.close();
        }
        self.adopt(peer, events, &host, false);
    }

    fn retry_cap(&self) -> Duration {
        let net = (self.net)();
        let (id, saved) = {
            let state = self.state();
            let saved = state.phone.addresses.iter().chain(state.phone_lan.iter().flatten());
            (state.phone.id.clone(), saved.filter(|address| path_of(address) == PathKind::Lan).cloned().collect::<Vec<_>>())
        };
        let lan_here = saved.iter().any(|address| near_host(address, &[], &net));
        retry_cap(self.seen_on().any(), lan_here, self.sightings.mdns_saw(&id))
    }

    /// Where the phone is seen now: mDNS or the sweep, the tailnet, the cable.
    pub(super) fn seen_on(&self) -> SeenOn {
        SeenOn {
            lan: !self.seen_lan().is_empty(),
            tailnet: {
                let tailnet = self.sightings.tailnet_phones();
                let (id, name) = self.names();
                tailnet.iter().any(|peer| peer.fingerprint.as_ref() == Some(&id) || is_named(&peer.dns_name, name.as_deref()))
            },
            usb: !self.usb_hosts().is_empty(),
        }
    }

    /// The phone's id and Tailscale name.
    pub(super) fn names(&self) -> (String, Option<String>) {
        let state = self.state();
        (state.phone.id.clone(), state.phone.tailscale_name.clone())
    }

    /// The addresses mDNS or the sweep sees this phone at right now.
    pub(super) fn seen_lan(&self) -> Vec<String> {
        let (id, _) = self.names();
        let phones = self.sightings.lan_phones().into_iter().filter(|phone| phone.fingerprint.as_ref() == Some(&id));
        phones.flat_map(|phone| phone.addresses).collect()
    }

    /// This phone's forwarded USB address, while it is plugged in and its key was read there.
    pub(super) fn usb_hosts(&self) -> Vec<String> {
        let (id, _) = self.names();
        let phones = self.sightings.usb_phones().into_iter().filter(|phone| phone.fingerprint.as_ref() == Some(&id));
        phones.map(|phone| phone.host).collect()
    }

    /// The relay is a route only while signed in and the phone is on the account's device list: it
    /// could not answer a call otherwise.
    fn can_relay(&self, phone_key: &str) -> bool {
        self.computer.relay.as_ref().is_some_and(|relay| relay.access().is_some() && relay.since(phone_key).is_some())
    }

    /// Every address to dial, best first.
    pub(super) fn hosts(&self) -> Vec<String> {
        let net = (self.net)();
        let (phone, own) = {
            let state = self.state();
            (state.phone.clone(), state.phone_lan.clone().unwrap_or_default())
        };
        // The phone's own Wi-Fi addresses, where they are on this computer's network: found even where mDNS is blocked.
        let own = own.into_iter().filter(|address| in_subnets(address, &net.subnets));
        let lan: Vec<String> = self.seen_lan().into_iter().chain(own).collect();
        let tailnet = self.sightings.tailnet_phones();
        let claimed = self.hooks.tailnet_names_of_others();
        let seen = Seen { lan: &lan, usb: &self.usb_hosts(), tailnet: &tailnet, claimed: &claimed };
        let mut hosts = dial_hosts(&phone, seen, &net);
        // The relay last: it works anywhere the phone is on the account.
        if self.can_relay(&phone.public_key) {
            hosts.push(RELAY_HOST.to_owned());
        }
        hosts
    }

    /// Dials `hosts` side by side, and what comes over `more` beside them. `failed` is the route that
    /// just failed, so none goes first. `cancel` calls it off.
    pub(super) async fn race(
        &self,
        hosts: &[String],
        more: UnboundedReceiver<Vec<String>>,
        failed: Option<PathKind>,
        outcomes: &Outcomes,
        cancel: impl Future<Output = ()> + Send,
    ) -> Option<(Session, String)> {
        let timing = |hosts: &[String]| match failed {
            Some(failed) => RaceTiming::failover(hosts, failed),
            None => {
                let (net, seen) = ((self.net)(), unique(self.seen_lan()));
                RaceTiming::USUAL.of(hosts, |host| near_host(host, &seen, &net))
            }
        };
        let failed_on = |host: String, stage: DialStage, error: &str| {
            lock(outcomes).insert(host, outcome_of(stage, error));
        };
        let failed_on = &failed_on;
        let connect = |host: String, within: Duration| {
            let dialing = (self.dial)(host.clone(), within);
            async move { dialing.await.inspect_err(|error| failed_on(host, DialStage::Connect, error)) }
        };
        let handshake = |stream: ByteStream, host: String, claim: Claim| async move {
            self.connect_on(stream, claim).await.inspect_err(|error| failed_on(host, DialStage::Handshake, error))
        };
        race_hosts(hosts, more, timing, connect, handshake, cancel).await.ok()
    }

    /// Runs the handshake as the computer, and checks the phone's key.
    async fn connect_on(&self, stream: ByteStream, claim: Claim) -> Result<Session, String> {
        let (id, key) = {
            let state = self.state();
            (state.phone.id.clone(), state.phone.public_key.clone())
        };
        let session = initiate(stream, &self.computer.key, |_, remote| {
            if fingerprint(remote) != id || hex::encode(remote) != key {
                return Err("a different phone answered");
            }
            if !claim.take() {
                return Err("another address answered first");
            }
            Ok(self.computer.handshake_payload("connect", false))
        });
        Ok(Peer::start(session.await.map_err(|error| error.to_string())?, Side::Desktop))
    }
}

pub(super) fn is_named(dns_name: &str, name: Option<&str>) -> bool {
    name.is_some_and(|name| same_tailnet_name(dns_name, name))
}

pub(super) fn ms(since: Instant) -> f64 {
    since.elapsed().as_millis() as f64
}

impl Computer {
    /// What the last handshake message tells the phone.
    pub(crate) fn handshake_payload(&self, mode: &str, qr: bool) -> Vec<u8> {
        let mut said = json!({ "name": self.name, "platform": self.platform, "mode": mode });
        if qr {
            said["qr"] = true.into();
        }
        said.to_string().into_bytes()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dials_back_off_from_two_seconds_to_the_cap() {
        for (cap, waits) in
            [(NEAR_RETRY, &[2, 4, 8, 16, 32, 64, 120, 120, 120][..]), (MAX_RETRY, &[2, 4, 8, 16, 32, 64, 128, 256, 512, 900, 900])]
        {
            let mut retry = MIN_RETRY;
            for wait in waits {
                let (now, next) = retry_waits(retry, cap);
                assert_eq!(now.as_secs(), *wait);
                retry = next;
            }
        }
    }

    #[test]
    fn a_phone_that_may_be_around_is_dialed_every_two_minutes() {
        for (visible, lan_here, mdns_seen, cap) in [
            (false, false, false, MAX_RETRY),
            (true, false, false, NEAR_RETRY),
            (false, true, false, NEAR_RETRY),
            // mDNS works here, and will tell of its return.
            (false, true, true, MAX_RETRY),
            (true, true, true, NEAR_RETRY),
        ] {
            assert_eq!(retry_cap(visible, lan_here, mdns_seen), cap, "{visible} {lan_here} {mdns_seen}");
        }
    }
}
