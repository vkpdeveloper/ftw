//! Several routes to one phone, dialed side by side until one wins.

use std::collections::HashMap;
use std::fmt;
use std::future::{pending, poll_fn};
use std::net::Ipv4Addr;
use std::pin::{Pin, pin};
use std::sync::{Arc, Mutex};
use std::task::{Context, Poll};
use std::time::Duration;

use calm_types::bridge::PathKind;
use tokio::sync::mpsc::UnboundedReceiver;
use tokio::time::{Instant, sleep_until};

use crate::hosts::{LocalNet, in_subnets, path_of, v6_prefix64};
use crate::lock;

const fn ms(ms: u64) -> Duration {
    Duration::from_millis(ms)
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct RaceTiming {
    /// How long each address dials alone before the next one starts too.
    pub stagger: Duration,
    /// Wi-Fi starts this long after the USB cable at the latest, or as soon as the cable failed.
    pub usb_after: Duration,
    /// Tailscale starts this long after the first Wi-Fi address at the latest, or as soon as every
    /// Wi-Fi address failed.
    pub tailnet_after: Duration,
    /// Tailscale holds off this long for a Wi-Fi address that answered and is mid-handshake.
    pub lan_grace: Duration,
    pub lan_connect: Duration,
    pub tailnet_connect: Duration,
    /// The relay starts this long after Tailscale at the latest, or as soon as every other address
    /// failed.
    pub relay_after: Duration,
}

impl RaceTiming {
    pub const USUAL: Self = Self {
        stagger: ms(250),
        usb_after: ms(500),
        tailnet_after: ms(1000),
        lan_grace: ms(1500),
        lan_connect: ms(2000),
        tailnet_connect: ms(4000),
        relay_after: ms(1500),
    };

    /// The race once a route stopped answering under a session: every route at once, the relay half a
    /// second after Tailscale so a Tailscale that answers opens no room ([`Self::of`] starts the
    /// relay at once with no Tailscale). A Wi-Fi address that connects gets no head start for its
    /// handshake: the Wi-Fi may be what is failing.
    pub const FAILOVER: Self = Self { usb_after: ms(0), tailnet_after: ms(0), lan_grace: ms(0), relay_after: ms(500), ..Self::USUAL };

    /// [`Self::FAILOVER`] once the route `failed` stopped answering: the relay waits for no Tailscale
    /// that just failed.
    pub fn failover(hosts: &[String], failed: PathKind) -> Self {
        let relay_after = if failed == PathKind::Tailscale { ms(0) } else { Self::FAILOVER.relay_after };
        Self { relay_after, ..Self::FAILOVER }.of(hosts, |_| false)
    }

    /// This timing for a dial of `hosts`: away from home, where no Wi-Fi or USB address could be the
    /// phone (`near`), Tailscale starts at once instead of waiting out `tailnet_after` for saved
    /// addresses that cannot answer, and so does the relay when there is no Tailscale address to go
    /// first.
    pub fn of(self, hosts: &[String], near: impl Fn(&str) -> bool) -> Self {
        if hosts.iter().any(|host| matches!(path_of(host), PathKind::Lan | PathKind::Usb) && near(host)) {
            return self;
        }
        let tailnet = hosts.iter().any(|host| path_of(host) == PathKind::Tailscale);
        Self { tailnet_after: ms(0), relay_after: if tailnet { self.relay_after } else { ms(0) }, ..self }
    }
}

/// Whether `host` could be the phone right here: the USB cable, an address mDNS saw it at (`seen`),
/// or one inside this computer's own IPv4 subnets or IPv6 /64s. A saved address from another network
/// is not. An address this cannot place (link-local, a typed name) counts as near, so nothing near is
/// ever judged far.
pub fn near_host(host: &str, seen: &[String], net: &LocalNet) -> bool {
    match path_of(host) {
        PathKind::Usb => return true,
        PathKind::Tailscale | PathKind::Relay => return false,
        PathKind::Lan => {}
    }
    if seen.iter().any(|address| address == host) {
        return true;
    }
    if host.parse::<Ipv4Addr>().is_ok() {
        return in_subnets(host, &net.subnets);
    }
    let link_local = host.to_ascii_lowercase().starts_with("fe80");
    v6_prefix64(host).filter(|_| !link_local).is_none_or(|prefix| net.v6.contains(&prefix))
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum RaceError {
    NoAnswer,
    Cancelled,
    /// The address that won ended so.
    Failed(String),
}

impl fmt::Display for RaceError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::NoAnswer => f.write_str("no address answered"),
            Self::Cancelled => f.write_str("cancelled"),
            Self::Failed(reason) => f.write_str(reason),
        }
    }
}

/// One try's way to win the race.
pub struct Claim {
    winner: Arc<Mutex<Option<usize>>>,
    at: usize,
}

impl Claim {
    /// Must be called once the phone's key checks out, before the last handshake message. False when
    /// another address was first: give up then.
    pub fn take(&self) -> bool {
        let mut winner = lock(&self.winner);
        let first = winner.is_none();
        winner.get_or_insert(self.at);
        first
    }
}

type Step<'a, T> = Pin<Box<dyn Future<Output = Result<T, String>> + Send + 'a>>;

enum State<'a, S, T> {
    Waiting,
    Dialing(Step<'a, S>),
    Handshaking(Instant, Step<'a, T>),
    Failed,
}

impl<S, T> State<'_, S, T> {
    fn is_waiting(&self) -> bool {
        matches!(self, Self::Waiting)
    }

    fn in_flight(&self) -> bool {
        matches!(self, Self::Dialing(_) | Self::Handshaking(..))
    }
}

struct Try<'a, S, T> {
    host: String,
    path: PathKind,
    state: State<'a, S, T>,
}

enum Event<S, T> {
    Connected(S),
    Finished(Result<T, String>),
    Failed,
}

struct Race<'a, S, T> {
    tries: Vec<Try<'a, S, T>>,
    timing: RaceTiming,
    began: Instant,
    /// When each route last started an address.
    last_start: HashMap<PathKind, Instant>,
    winner: Arc<Mutex<Option<usize>>>,
}

/// Dials `hosts` side by side with staggered starts, USB cable first, then the same Wi-Fi: each
/// address gets [`RaceTiming::stagger`] alone, a failure starts the next one at once, Wi-Fi waits for
/// the cable a moment, Tailscale waits for the Wi-Fi addresses a little longer, and the relay comes
/// last. The first handshake to [`Claim::take`] wins; every other try is dropped before it sends its
/// last handshake message, so the phone only ever sees one session. `cancel` calls the race off,
/// unless an address already claimed it.
///
/// Addresses that come over `more` while the race runs join it in their route's turn; ones it has are
/// not dialed again. `timing` is asked anew with them, since a nearer route makes the others wait. The
/// race does not wait for more once every address it has failed.
///
/// `connect` keeps to the time it is given itself. Gives what the winner's handshake did, and its
/// address.
pub async fn race_hosts<S, T, C, H>(
    hosts: &[String],
    mut more: UnboundedReceiver<Vec<String>>,
    timing: impl Fn(&[String]) -> RaceTiming,
    connect: impl Fn(String, Duration) -> C,
    handshake: impl Fn(S, String, Claim) -> H,
    cancel: impl Future<Output = ()>,
) -> Result<(T, String), RaceError>
where
    C: Future<Output = Result<S, String>> + Send,
    H: Future<Output = Result<T, String>> + Send,
{
    let mut race: Race<S, T> =
        Race { tries: Vec::new(), timing: timing(hosts), began: Instant::now(), last_start: HashMap::new(), winner: Arc::default() };
    race.add(hosts);
    let mut cancel = pin!(cancel);
    let mut cancelled = false;
    loop {
        let mut wake = None;
        if !race.claimed() {
            if cancelled {
                return Err(RaceError::Cancelled);
            }
            if race.tries.iter().all(|t| matches!(t.state, State::Failed)) {
                return Err(RaceError::NoAnswer);
            }
            wake = race.start_due(&connect);
        }
        let woken = async {
            match wake {
                Some(at) => sleep_until(at).await,
                None => pending().await,
            }
        };
        let (at, event) = tokio::select! {
            biased;
            // Before the tries, so an address that comes just as the last one fails still joins.
            Some(hosts) = more.recv() => {
                race.add(&hosts);
                let known: Vec<_> = race.tries.iter().map(|t| t.host.clone()).collect();
                race.timing = timing(&known);
                continue;
            }
            event = poll_fn(|cx| race.poll(cx)) => event,
            () = &mut cancel, if !cancelled => {
                cancelled = true;
                continue;
            }
            () = woken => continue,
        };
        match event {
            Event::Connected(stream) => {
                let claim = Claim { winner: race.winner.clone(), at };
                let step = Box::pin(handshake(stream, race.tries[at].host.clone(), claim));
                race.tries[at].state = State::Handshaking(Instant::now(), step);
            }
            Event::Finished(result) => {
                let host = race.tries.swap_remove(at).host;
                return result.map(|value| (value, host)).map_err(RaceError::Failed);
            }
            Event::Failed => {}
        }
    }
}

impl<'a, S, T> Race<'a, S, T> {
    /// Only ever at the end: a [`Claim`] knows its try by its place.
    fn add(&mut self, hosts: &[String]) {
        for host in hosts {
            if self.tries.iter().all(|known| known.host != *host) {
                self.tries.push(Try { host: host.clone(), path: path_of(host), state: State::Waiting });
            }
        }
    }

    fn claimed(&self) -> bool {
        lock(&self.winner).is_some()
    }

    fn on(&self, path: PathKind) -> impl Iterator<Item = &Try<'a, S, T>> {
        self.tries.iter().filter(move |t| t.path == path)
    }

    fn spent(&self, path: PathKind) -> bool {
        self.on(path).all(|t| matches!(t.state, State::Failed))
    }

    /// Starts every address whose time has come, and says when the next one's does.
    fn start_due<C>(&mut self, connect: &impl Fn(String, Duration) -> C) -> Option<Instant>
    where
        C: Future<Output = Result<S, String>> + Send + 'a,
    {
        use PathKind::{Lan, Relay, Tailscale, Usb};
        let now = Instant::now();
        // With no cable, Wi-Fi starts at once.
        let usb_after = if self.on(Usb).next().is_some() { self.timing.usb_after } else { Duration::ZERO };
        let lan_due = self.began + usb_after;
        let tailnet_due = lan_due + self.timing.tailnet_after;
        let relay_due = tailnet_due + self.timing.relay_after;
        let mut wake: Option<Instant> = None;
        for path in [Usb, Lan, Tailscale, Relay] {
            if !self.on(path).any(|t| t.state.is_waiting()) {
                continue;
            }
            // The cable is the fastest route: Wi-Fi gives it a head start, and goes at once when it
            // failed (unplugged). So for each route after it.
            let (due, before): (_, &[PathKind]) = match path {
                Usb => (now, &[]),
                Lan => (lan_due, &[Usb]),
                Tailscale => (tailnet_due, &[Usb, Lan]),
                Relay => (relay_due, &[Usb, Lan, Tailscale]),
            };
            let mut due = if before.iter().all(|&path| self.spent(path)) { now } else { due };
            if matches!(path, Tailscale | Relay) {
                // A Wi-Fi or USB address that answered is the phone right here: give its handshake a
                // moment before Tailscale races it.
                for t in self.on(Usb).chain(self.on(Lan)) {
                    if let State::Handshaking(since, _) = t.state {
                        due = due.max(since + self.timing.lan_grace);
                    }
                }
            }
            let due = if due <= now { self.advance(path, now, connect) } else { Some(due) };
            wake = [wake, due].into_iter().flatten().min();
        }
        wake
    }

    /// Starts the next address of one route, unless the last one still has its time alone. When there is
    /// more to start.
    fn advance<C>(&mut self, path: PathKind, now: Instant, connect: &impl Fn(String, Duration) -> C) -> Option<Instant>
    where
        C: Future<Output = Result<S, String>> + Send + 'a,
    {
        let alone = self.last_start.get(&path).filter(|_| self.on(path).any(|t| t.state.in_flight()));
        if let Some(due) = alone.map(|last| *last + self.timing.stagger).filter(|due| *due > now) {
            return Some(due);
        }
        let within = if matches!(path, PathKind::Lan | PathKind::Usb) { self.timing.lan_connect } else { self.timing.tailnet_connect };
        if let Some(next) = self.tries.iter_mut().find(|t| t.path == path && t.state.is_waiting()) {
            next.state = State::Dialing(Box::pin(connect(next.host.clone(), within)));
            self.last_start.insert(path, now);
        }
        self.on(path).any(|t| t.state.is_waiting()).then(|| now + self.timing.stagger)
    }

    fn poll(&mut self, cx: &mut Context<'_>) -> Poll<(usize, Event<S, T>)> {
        for at in 0..self.tries.len() {
            let event = match &mut self.tries[at].state {
                State::Waiting | State::Failed => continue,
                State::Dialing(step) => match step.as_mut().poll(cx) {
                    Poll::Pending => continue,
                    Poll::Ready(Ok(stream)) => Event::Connected(stream),
                    Poll::Ready(Err(_)) => Event::Failed,
                },
                State::Handshaking(_, step) => {
                    let result = step.as_mut().poll(cx);
                    // The others are dropped as soon as one claims the race, not once it is done.
                    if let Some(winner) = *lock(&self.winner) {
                        for (_, other) in self.tries.iter_mut().enumerate().filter(|(at, _)| *at != winner) {
                            other.state = State::Failed;
                        }
                    }
                    match result {
                        Poll::Pending => continue,
                        Poll::Ready(result) if result.is_ok() || *lock(&self.winner) == Some(at) => Event::Finished(result),
                        Poll::Ready(_) => Event::Failed,
                    }
                }
            };
            if matches!(event, Event::Failed) {
                self.tries[at].state = State::Failed;
            }
            return Poll::Ready((at, event));
        }
        Poll::Pending
    }
}

#[cfg(test)]
mod tests;
