//! Moving a session to a better route, and off one that stopped answering.

use std::net::IpAddr;
use std::sync::Arc;
use std::time::Duration;

use calm_core::Peer;
use calm_core::relay::RELAY_HOST;
use calm_logic::routes::on_local_subnet;
use calm_logic_mirror::linktiming::{ConnectKind, ConnectSample};
use calm_types::bridge::PathKind;
use tokio::sync::Notify;
use tokio::sync::mpsc::unbounded_channel;
use tokio::time::Instant;

use super::dialing::{is_named, ms};
use super::{LinkEvent, MOVE_RETRY, MoveFailed, Shared, State};
use crate::hosts::{lan_address_of, path_of, unique};
use crate::tailscale::TailscalePeer;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Moved {
    Done,
    Held,
    Failed,
    Skipped,
}

impl Shared {
    /// This phone's own tailnet peer, at the session's address or by its name.
    pub(super) fn own_peer<'a>(&self, tailnet: &'a [TailscalePeer]) -> Option<&'a TailscalePeer> {
        let (id, name) = self.names();
        let host = self.state().host.clone();
        let at_host = tailnet.iter().find(|peer| host.as_ref().is_some_and(|host| peer.ip.eq_ignore_ascii_case(host)));
        at_host.or_else(|| tailnet.iter().find(|peer| peer.fingerprint.as_ref() == Some(&id) || is_named(&peer.dns_name, name.as_deref())))
    }

    /// The phone's addresses on this computer's own network, as anything here knows them: what mDNS or
    /// the sweep sees now, where Tailscale reaches it directly on this network, and the Wi-Fi addresses
    /// the phone itself said. The handshake checks the phone's key, so a wrong one only fails.
    pub(super) fn lan_routes(&self) -> Vec<String> {
        let net = (self.net)();
        let tailnet = self.sightings.tailnet_phones();
        let near = self.own_peer(&tailnet).and_then(|peer| lan_address_of(peer, &net)).map(str::to_owned);
        let own = self.state().phone_lan.clone().unwrap_or_default();
        // Only addresses discovery sees this phone at right now; old ones may be another network's.
        let mut routes = unique(self.seen_lan().into_iter().chain(near).chain(own));
        let local = net.addresses();
        routes.retain(|host| path_of(host) == PathKind::Lan && on_local_subnet(host, &local));
        routes
    }

    pub(super) fn reroute_soon(self: &Arc<Self>, fresh: bool) -> impl Future<Output = ()> + Send + use<> {
        let link = self.clone();
        let rerouting = tokio::spawn(async move {
            link.reroute(fresh).await;
            // Its failover found nothing, or runs still, without this news: every route is dialed beside it again.
            let quiet = link.state().peer.clone().filter(|peer| fresh && peer.is_quiet());
            if let Some(peer) = quiet {
                link.fail_over_soon(peer);
            }
        });
        async move {
            let _ = rerouting.await;
        }
    }

    /// A USB session whose cable was pulled is dropped now, so the next dial (right away) goes over
    /// Wi-Fi. A Wi-Fi or Tailscale session moves to the cable once the phone is plugged in. A
    /// same-Wi-Fi session whose network this computer has left is dropped now, not after a minute of
    /// silence, so the next dial goes over Tailscale. A Tailscale session moves to the same Wi-Fi once
    /// the phone is found there, which is faster. Either way the new route is dialed and checked like
    /// any reconnect. The two moves are a choice, not a failure: while the session is busy they wait,
    /// and [`Self::release_held`] makes them once it is not.
    async fn reroute(self: &Arc<Self>, fresh: bool) {
        let (peer, host) = {
            let mut state = self.state();
            let (Some(peer), Some(host), false) = (state.peer.clone(), state.host.clone(), state.stopped) else { return };
            if state.rerouting {
                state.reroute_next |= fresh;
                return;
            }
            // What did not answer before the news may now, also once a move held for a share is made.
            if fresh {
                state.lan_failed = None;
                state.tail_failed = None;
            }
            (peer, host)
        };
        let path = path_of(&host);
        let usb = self.usb_hosts();
        if path == PathKind::Usb {
            if !usb.contains(&host) {
                self.end("unplugged");
            }
            return;
        }
        if !usb.is_empty() {
            self.move_to(&peer, &usb, "moved to the USB cable").await;
            if !self.runs_on(&peer) {
                return;
            }
        }
        if path == PathKind::Lan {
            // A phone on this computer itself (the fake one) is on none of its networks, and leaves with none.
            let own = host.parse::<IpAddr>().is_ok_and(|ip| ip.is_loopback());
            if !own && !on_local_subnet(&host, &(self.net)().addresses()) {
                self.end("left that network");
            }
            return;
        }
        let moved = self.try_move(&peer, self.lan_routes(), "moved to the same Wi-Fi", |state| &mut state.lan_failed).await;
        // From the relay, Tailscale is the better route too, once the phone is seen on the tailnet.
        let tries_tailnet = path == PathKind::Relay && matches!(moved, None | Some(Moved::Failed)) && self.runs_on(&peer);
        if tries_tailnet && self.own_peer(&self.sightings.tailnet_phones()).is_some() {
            let mut hosts = self.hosts();
            hosts.retain(|host| path_of(host) == PathKind::Tailscale);
            self.try_move(&peer, hosts, "moved to Tailscale", |state| &mut state.tail_failed).await;
        }
    }

    /// Moves to one of `hosts`, unless there are none or the same ones did not answer a moment ago
    /// (`failed` keeps those).
    async fn try_move(
        self: &Arc<Self>,
        peer: &Peer,
        hosts: Vec<String>,
        why: &str,
        failed: fn(&mut State) -> &mut Option<MoveFailed>,
    ) -> Option<Moved> {
        let mut known = hosts.clone();
        known.sort();
        let refused = failed(&mut self.state()).as_ref().is_some_and(|last| last.hosts == known && last.at.elapsed() < MOVE_RETRY);
        if hosts.is_empty() || refused {
            return None;
        }
        let moved = self.move_to(peer, &hosts, why).await;
        match moved {
            Moved::Failed => *failed(&mut self.state()) = Some(MoveFailed { hosts: known, at: Instant::now() }),
            Moved::Done => *failed(&mut self.state()) = None,
            Moved::Held | Moved::Skipped => {}
        }
        Some(moved)
    }

    pub(super) async fn release_held(self: &Arc<Self>) {
        let peer = {
            let state = self.state();
            state.peer.clone().filter(|_| state.held && !state.rerouting)
        };
        let Some(peer) = peer.filter(|peer| !self.hooks.is_busy(peer)) else { return };
        if self.runs_on(&peer) {
            self.state().held = false;
            self.reroute(false).await;
        }
    }

    fn hold(&self) {
        self.state().held = true;
        self.emit(LinkEvent::Held);
    }

    pub(super) fn move_to_cable_soon(self: &Arc<Self>, peer: Peer) {
        let link = self.clone();
        tokio::spawn(async move {
            if link.runs_on(&peer) {
                link.move_to(&peer, &link.usb_hosts(), "moved to the USB cable").await;
            }
        });
    }

    /// Dials `hosts` beside the session on `peer`, and moves to the new one when it answers. A busy
    /// session is not moved: the move waits ([`Self::release_held`]).
    pub(super) async fn move_to(self: &Arc<Self>, peer: &Peer, hosts: &[String], why: &str) -> Moved {
        if self.state().rerouting {
            return Moved::Skipped;
        }
        if self.hooks.is_busy(peer) {
            self.hold();
            return Moved::Held;
        }
        self.state().rerouting = true;
        let began = Instant::now();
        let won = self.race(hosts, unbounded_channel().1, None, &Default::default(), std::future::pending()).await;
        let moved = match won {
            None => Moved::Failed,
            Some(((next, _), _)) if !self.runs_on(peer) || self.state().stopped => {
                next.close();
                Moved::Skipped
            }
            // A share may have started while the new route was dialed.
            Some(((next, _), _)) if self.hooks.is_busy(peer) => {
                next.close();
                self.hold();
                Moved::Held
            }
            Some(((next, events), host)) => {
                self.end(why);
                let sample = ConnectSample { kind: ConnectKind::Move, path: path_of(&host), ms: ms(began), away_ms: None };
                self.state().connects.add(sample);
                self.adopt(next, events, &host, false);
                Moved::Done
            }
        };
        self.state().rerouting = false;
        // The session went quiet while this dialed, and the failover waited for it: it starts now.
        if self.runs_on(peer) && peer.is_quiet() {
            self.fail_over_soon(peer.clone());
        } else {
            self.reroute_after();
        }
        moved
    }

    /// Runs the reroute that news asked for while a move or a failover ran.
    fn reroute_after(self: &Arc<Self>) {
        let asked = {
            let mut state = self.state();
            std::mem::take(&mut state.reroute_next) && state.peer.is_some()
        };
        if asked {
            drop(self.reroute_soon(true));
        }
    }

    pub(super) fn call_off_failover(&self) {
        if let Some(failover) = &self.state().failover {
            failover.notify_one();
        }
    }

    /// The session on `peer` went quiet: every route is dialed beside it at once, and the first to
    /// answer takes over if the session is still quiet then, so a phone that left the Wi-Fi is reached
    /// over Tailscale or the relay in a second or two. A session that answers first stays, and the
    /// dials are called off. A quiet session is of no use, so unlike [`Self::move_to`] this never waits
    /// for one that is busy.
    pub(super) fn fail_over_soon(self: &Arc<Self>, peer: Peer) {
        let called_off = Arc::new(Notify::new());
        let path = {
            let mut state = self.state();
            if state.peer.as_ref() != Some(&peer) || state.stopped || state.rerouting {
                return;
            }
            state.rerouting = true;
            state.failover = Some(called_off.clone());
            state.path()
        };
        let link = self.clone();
        tokio::spawn(async move { link.fail_over(peer, path, &called_off).await });
    }

    async fn fail_over(self: &Arc<Self>, peer: Peer, path: Option<PathKind>, called_off: &Notify) {
        let mut hosts = self.hosts();
        // Joining the room again ends a relay session there: that is dialed beside only once the phone
        // came back to the account (on a new network) and nothing came in over the session since, so
        // the session is gone anyway.
        let silent_since = self.state().account_change.as_ref().is_some_and(|(on, inputs)| *on == peer && peer.inputs() == *inputs);
        if path == Some(PathKind::Relay) && !silent_since {
            hosts.retain(|host| host != RELAY_HOST);
        }
        let began = Instant::now();
        let won = self.race(&hosts, unbounded_channel().1, path, &Default::default(), called_off.notified()).await;
        if let Some(((next, events), host)) = won {
            let answers = {
                let state = self.state();
                state.stopped || state.peer.as_ref().is_some_and(|now| *now != peer || !peer.is_quiet())
            };
            if answers {
                next.close();
            } else {
                self.end("no reply");
                let sample = ConnectSample { kind: ConnectKind::Failover, path: path_of(&host), ms: ms(began), away_ms: None };
                self.state().connects.add(sample);
                self.adopt(next, events, &host, false);
            }
        }
        let dials = {
            let mut state = self.state();
            state.rerouting = false;
            state.failover = None;
            state.peer.is_none() && !state.stopped
        };
        // The session closed while this dialed and nothing answered: dial as after any drop.
        if dials {
            self.schedule(Duration::ZERO);
        }
        self.reroute_after();
    }
}
